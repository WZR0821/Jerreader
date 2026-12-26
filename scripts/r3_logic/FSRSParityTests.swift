import Foundation

final class FSRSParityTests: XCTestCase {
    static let tol = 1e-7
    var passed = 0

    func state(_ s: String) -> JerreaderFSRSState { JerreaderFSRSState(rawValue: s)! }

    func grade(_ v: Any?) -> Int {
        if let n = v as? NSNumber { return n.intValue }
        return JerreaderFSRSGrade(rawValue: v as! String)!.rating
    }

    /// Runs reviews from `card` and compares every row of `expected`.
    func runCase(_ name: String, sched: JerreaderFSRSScheduler, start: JerreaderFSRSCard,
                 reviews: [[String: Any]], expected: [[String: Any]]) {
        XCTAssertEqual(reviews.count, expected.count, name)
        var card = start
        for (i, rv) in reviews.enumerated() {
            let t = dbl(rv["atMinutes"])!
            card = sched.review(card, rating: grade(rv["grade"]), atMinutes: t)
            let e = expected[i]
            let tag = "\(name)#\(i)"
            XCTAssertEqual(card.state.rawValue, e["state"] as? String, tag + " state")
            if isNull(e["step"]) { XCTAssertNil(card.step, tag + " step") } else { XCTAssertEqual(card.step, int(e["step"]), tag + " step") }
            XCTAssertEqual(card.stability!, dbl(e["stability"])!, accuracy: Self.tol, tag + " stability")
            XCTAssertEqual(card.difficulty!, dbl(e["difficulty"])!, accuracy: Self.tol, tag + " difficulty")
            XCTAssertEqual(card.dueAtMinutes, dbl(e["dueAtMinutes"])!, accuracy: 1e-6, tag + " due")
            XCTAssertEqual(card.intervalMinutes!, dbl(e["intervalMinutes"])!, accuracy: 1e-6, tag + " interval")
            passed += 1
        }
    }

    func testFormulas() throws {
        let d = try Fixtures.load("fsrs.json")
        let f = d["formulas"] as! [String: Any]
        let s = JerreaderFSRSScheduler.app
        var n = 0
        for c in f["retrievability"] as! [[String: Any]] {
            XCTAssertEqual(s.retrievability(stability: dbl(c["stability"])!, elapsedDays: int(c["elapsedDays"])!), dbl(c["expected"])!, accuracy: Self.tol); n += 1
        }
        for c in f["intervalDays"] as! [[String: Any]] {
            let sc = JerreaderFSRSScheduler(learningStepsMinutes: [10], relearningStepsMinutes: [10], desiredRetention: dbl(c["retention"])!)
            XCTAssertEqual(sc.nextIntervalDays(stability: dbl(c["stability"])!), int(c["expected"])!, "\(c)"); n += 1
        }
        for c in f["initial"] as! [[String: Any]] {
            let r = int(c["rating"])!
            XCTAssertEqual(s.initialStability(rating: r), dbl(c["stability"])!, accuracy: Self.tol)
            XCTAssertEqual(s.initialDifficulty(rating: r), dbl(c["difficulty"])!, accuracy: Self.tol); n += 1
        }
        print("FSRS formulas passed: \(n)")
    }

    func testOfficialVectors() throws {
        let d = try Fixtures.load("fsrs.json")
        let off = d["official"] as! [String: Any]
        let vectors = off["vectors"] as! [[String: Any]]
        XCTAssertEqual(vectors.count, 2)
        for v in vectors {
            let start = dbl(v["startMinutes"])!
            runCase(v["name"] as! String, sched: .libraryDefault, start: .new(atMinutes: start),
                    reviews: v["reviews"] as! [[String: Any]], expected: v["expected"] as! [[String: Any]])
        }
        // the library's own numbers, independent of the fixture rows
        let v0 = vectors[0]
        var card = JerreaderFSRSCard.new(atMinutes: 750)
        var days: [Int] = []
        for rv in v0["reviews"] as! [[String: Any]] {
            card = JerreaderFSRSScheduler.libraryDefault.review(card, rating: grade(rv["grade"]), atMinutes: dbl(rv["atMinutes"])!)
            days.append(Int((card.dueAtMinutes - card.lastReviewAtMinutes!) / 1440))
        }
        XCTAssertEqual(days, [0, 2, 11, 46, 163, 498, 0, 0, 2, 4, 7, 12, 21])
        card = .new(atMinutes: 750)
        for rv in vectors[1]["reviews"] as! [[String: Any]] {
            card = JerreaderFSRSScheduler.libraryDefault.review(card, rating: grade(rv["grade"]), atMinutes: dbl(rv["atMinutes"])!)
        }
        XCTAssertEqual(card.stability!, 53.62691, accuracy: 1e-4)
        XCTAssertEqual(card.difficulty!, 6.3574867, accuracy: 1e-4)
    }

    func testAppModeSequences() throws {
        let d = try Fixtures.load("fsrs.json")
        let examples = d["preview"] as! [String: Any]
        let preview = ReviewForecast(nil, atMinutes: 123)
        for (key, label) in examples["new"] as! [String: String] {
            let choice = JerreaderFSRSGrade(rawValue: key)!
            XCTAssertEqual(preview.label(choice), label)
            XCTAssertEqual(preview.answer(choice, atMinutes: 124),
                           JerreaderFSRSScheduler.app.review(.new(atMinutes: 124), grade: choice, atMinutes: 124))
        }
        for value in examples["units"] as! [[String: Any]] {
            XCTAssertEqual(ReviewForecast.intervalLabel(minutes: int(value["minutes"])!), value["label"] as! String)
        }
        let app = d["app"] as! [String: Any]
        let cases = app["cases"] as! [[String: Any]]
        for c in cases {
            var card = JerreaderFSRSCard.new(atMinutes: dbl(c["startMinutes"])!)
            for row in c["reviews"] as! [[String: Any]] {
                let t = dbl(row["atMinutes"])!
                let prepared = ReviewForecast(card, atMinutes: t)
                for choice in [JerreaderFSRSGrade.unknown, .fuzzy, .known] {
                    let expected = JerreaderFSRSScheduler.app.review(card, grade: choice, atMinutes: t)
                    XCTAssertEqual(prepared.answer(choice, atMinutes: t), expected)
                    let saved = prepared.answer(choice, atMinutes: t + 1441)
                    XCTAssertEqual(saved.dueAtMinutes - (t + 1441), expected.dueAtMinutes - t, accuracy: 1e-6)
                }
                card = JerreaderFSRSScheduler.app.review(card, rating: grade(row["grade"]), atMinutes: t)
            }
            runCase(c["name"] as! String, sched: .app, start: .new(atMinutes: dbl(c["startMinutes"])!),
                    reviews: c["reviews"] as! [[String: Any]], expected: c["expected"] as! [[String: Any]])
        }
        print("FSRS app cases: \(cases.count), reviews \(passed)")
        XCTAssertEqual(cases.count, 12)
    }

    func testLegacyConversion() throws {
        let d = try Fixtures.load("fsrs.json")
        let leg = d["legacy"] as! [String: Any]
        let cases = leg["cases"] as! [[String: Any]]
        let s = JerreaderFSRSScheduler.app
        for c in cases {
            let name = c["name"] as! String
            let inp = c["input"] as! [String: Any]
            let conv = s.convertLegacy(step: int(inp["step"])!, answerCount: int(inp["answerCount"])!,
                                       lastAnswerAtMinutes: dbl(inp["lastAnswerAtMinutes"]), dueAtMinutes: dbl(inp["dueAtMinutes"]))
            var start = JerreaderFSRSCard.new(atMinutes: 0)
            if let e = c["expectedConverted"] as? [String: Any] {
                guard let conv = conv else { XCTFail("\(name): no conversion"); continue }
                XCTAssertEqual(conv.state.rawValue, e["state"] as? String, name)
                XCTAssertNil(conv.step, name)
                XCTAssertEqual(conv.stability!, dbl(e["stability"])!, accuracy: Self.tol, name)
                XCTAssertEqual(conv.difficulty!, dbl(e["difficulty"])!, accuracy: Self.tol, name)
                XCTAssertEqual(conv.lastReviewAtMinutes!, dbl(e["lastReviewAtMinutes"])!, accuracy: 1e-6, name)
                XCTAssertEqual(conv.dueAtMinutes, dbl(e["dueAtMinutes"])!, accuracy: 1e-6, name)
                start = conv
            } else {
                XCTAssertNil(conv, name)
            }
            runCase(name, sched: s, start: start, reviews: c["reviews"] as! [[String: Any]], expected: c["expected"] as! [[String: Any]])
        }
        XCTAssertEqual(cases.count, 15)
        print("FSRS legacy cases: \(cases.count)")
    }
}
