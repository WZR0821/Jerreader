import Foundation

private func rng(_ v: Any?) -> JerreaderUTF16Range? {
    guard let a = v as? [NSNumber], a.count == 2 else { return nil }
    return JerreaderUTF16Range(a[0].intValue, a[1].intValue)
}

private struct StubLookup: JerreaderGlossLookup {
    var entry: String?
    var expectedSurface: String
    func firstEntryGloss(forSurface surface: String, language: String) -> String? {
        surface == expectedSurface ? entry : nil
    }
}

final class WindowWordAlignmentParityTests: XCTestCase {
    var doc: [String: Any] = [:]
    override func setUpWithError() throws { doc = try Fixtures.load("window_word_alignment.json") }

    func testPromptAssembly() throws {
        let p = doc["prompt"] as! [String: Any]
        XCTAssertEqual(JerreaderWordAlignmentPrompt.system, p["system"] as? String)
        XCTAssertEqual(Array(JerreaderWordAlignmentPrompt.system.utf8), Array((p["system"] as! String).utf8), "byte for byte")
        let cases = p["cases"] as! [[String: Any]]
        for c in cases {
            let got = JerreaderWordAlignmentPrompt.user(translation: c["translation"] as! String, source: c["source"] as! String,
                                                        start: int(c["start"])!, end: int(c["end"])!)
            XCTAssertEqual(got, c["expectedUser"] as? String, c["name"] as? String ?? "")
        }
        XCTAssertGreaterThanOrEqual(cases.count, 11)
        // out-of-range and surrogate-splitting ranges are refused
        XCTAssertNil(JerreaderWordAlignmentPrompt.user(translation: "t", source: "ab", start: 1, end: 3))
        XCTAssertNil(JerreaderWordAlignmentPrompt.user(translation: "t", source: "ab", start: 1, end: 1))
        XCTAssertNil(JerreaderWordAlignmentPrompt.user(translation: "t", source: "𠮷野", start: 1, end: 3))
        XCTAssertNil(JerreaderWordAlignmentPrompt.user(translation: "t", source: "𠮷野", start: 0, end: 1))
        // several taps on one card: everything before the 【 is identical
        let src = "私は好きだ、彼も好きだ。", tr = "我喜欢你，你也喜欢我。"
        let a = JerreaderWordAlignmentPrompt.user(translation: tr, source: src, start: 8, end: 10)!
        let b = JerreaderWordAlignmentPrompt.user(translation: tr, source: src, start: 8, end: 9)!
        XCTAssertEqual(a.prefix(while: { $0 != "【" }), b.prefix(while: { $0 != "【" }))
        print("window prompt cases passed: \(cases.count)")
    }

    func testReplyParsing() throws {
        let cases = (doc["parse"] as! [String: Any])["cases"] as! [[String: Any]]
        for c in cases {
            let exp = c["expected"] as! [String: Any]
            let got = JerreaderWordAlignmentParser.parse(reply: c["reply"] as! String, translation: c["translation"] as! String)
            let name = c["name"] as? String ?? ""
            XCTAssertEqual(got.correspondence, exp["correspondence"] as? Bool, name)
            XCTAssertEqual(got.ranges, (exp["ranges"] as! [Any]).map { rng($0)! }, name)
        }
        print("window parse cases passed: \(cases.count)")
        XCTAssertGreaterThanOrEqual(cases.count, 24)
    }

    func testNoRequestDecisions() throws {
        let cases = (doc["noRequest"] as! [String: Any])["cases"] as! [[String: Any]]
        for c in cases {
            let name = c["name"] as? String ?? ""
            let kindText = c["kind"] as! String
            let hasUnit = !isNull(c["start"])
            let fw = (c["unitIsFunctionWord"] as? Bool) ?? false
            let d = JerreaderWordAlignmentDecision.decide(
                isRevisionState: kindText == "revisionState", hasUnit: hasUnit, isFunctionWord: fw,
                kind: kindText == "selection" ? .selection : .tap, translationIsAI: kindText != "nonAITranslation")
            let exp = c["expected"] as! [String: Any]
            let table: [String: Bool] = ["ignoresTap": d.ignoresTap, "sendsRequest": d.sendsRequest,
                                          "showsNoCorrespondenceLine": d.showsNoCorrespondenceLine,
                                          "highlightsSource": d.highlightsSource, "usesFallback": d.usesFallback]
            for (k, v) in exp { XCTAssertEqual(table[k], v as? Bool, "\(name): \(k)") }
            // keys the fixture does not list must be false
            for (k, v) in table where exp[k] == nil && !["highlightsSource", "showsNoCorrespondenceLine"].contains(k) {
                XCTAssertFalse(v, "\(name): unlisted \(k)")
            }
        }
        print("window noRequest cases passed: \(cases.count)")
        XCTAssertGreaterThanOrEqual(cases.count, 11)
    }

    func testDictionaryFallback() throws {
        let fb = doc["fallback"] as! [String: Any]
        XCTAssertEqual(JerreaderWordAlignment.noCorrespondenceHint, fb["hint"] as? String)
        let cases = fb["cases"] as! [[String: Any]]
        for c in cases {
            let name = c["name"] as? String ?? ""
            let lang = c["language"] as! String
            let source = c["source"] as! String
            let start = int(c["start"])!, end = int(c["end"])!
            let exp = c["expected"] as! [String: Any]
            // through the dictionary protocol, the way the host calls it
            let surface = String(decoding: Array(source.utf16)[start..<end], as: UTF16.self)
            let stub = StubLookup(entry: c["entryZh"] as? String, expectedSurface: surface)
            let got = try XCTUnwrap(JerreaderWordAlignmentFallback.match(lookup: stub, language: lang, translation: c["translation"] as! String,
                                                                         source: source, start: start, end: end), name)
            XCTAssertEqual(got.candidates, exp["candidates"] as? [String], name)
            XCTAssertEqual(got.matched, exp["matched"] as? String, name)
            XCTAssertEqual(got.range, rng(exp["range"]), name)
            XCTAssertEqual(got.matched == nil, exp["showsNoCorrespondenceLine"] as? Bool, name)
        }
        print("window fallback cases passed: \(cases.count)")
        XCTAssertGreaterThanOrEqual(cases.count, 15)
        // word not in the dictionary: no entry at all
        XCTAssertNil(JerreaderWordAlignmentFallback.match(lookup: StubLookup(entry: nil, expectedSurface: "x"), language: "ja",
                                                          translation: "t", source: "x", start: 0, end: 1))
    }

    func testTapSequences() throws {
        let ts = doc["tapSequences"] as! [String: Any]
        XCTAssertEqual(JerreaderWordAlignment.debounceMs, int(ts["debounceMs"]))
        let cases = ts["cases"] as! [[String: Any]]
        for c in cases {
            let name = c["name"] as? String ?? ""
            var card = JerreaderWordAlignmentCard(translation: "彼は毎朝コーヒーを飲む。")  // translation is irrelevant to the timing
            var sent: [JerreaderAlignmentRequest] = []
            for e in c["events"] as! [[String: Any]] {
                let t = int(e["atMs"])!
                switch e["type"] as! String {
                case "tap": sent += card.tap(rng(e["range"])!, atMs: t)
                case "tapEmpty": sent += card.tapEmpty(atMs: t)
                case "response":
                    let r = rng(e["range"])!
                    sent += card.receive(range: r, reply: e["reply"] as! String, atMs: t)
                    XCTAssertEqual(card.displayedResult != nil, card.selection == r, "\(name): shown only for the current selection")
                case "requestFailed": card.requestFailed(range: rng(e["range"])!)
                default: XCTFail("event type")
                }
            }
            sent += card.advance(toMs: Int.max / 2)
            let exp = c["expected"] as! [String: Any]
            let expSent = (exp["requestsSent"] as! [[String: Any]]).map { JerreaderAlignmentRequest(atMs: int($0["atMs"])!, range: rng($0["range"])!) }
            XCTAssertEqual(sent, expSent, name)
            XCTAssertEqual(card.cacheKeys.sorted(), (exp["cacheKeysAtEnd"] as! [Any]).map { rng($0)! }.sorted(), name)
            XCTAssertEqual(card.selection, rng(exp["selectionAtEnd"]), name)
        }
        print("window tapSequences passed: \(cases.count)")
        XCTAssertGreaterThanOrEqual(cases.count, 6)
    }

    // not in the fixture: own behaviour tests
    func testHintOnceAndInFlight() {
        var card = JerreaderWordAlignmentCard(translation: "他回头看了看。")
        XCTAssertTrue(card.takeNoCorrespondenceHint())
        XCTAssertFalse(card.takeNoCorrespondenceHint())
        let a = JerreaderUTF16Range(0, 2), b = JerreaderUTF16Range(3, 5)
        XCTAssertEqual(card.tap(a, atMs: 0), [])
        XCTAssertEqual(card.nextTimerMs, 250)
        XCTAssertTrue(card.isWaiting)
        XCTAssertEqual(card.advance(toMs: 250), [JerreaderAlignmentRequest(atMs: 250, range: a)])
        XCTAssertEqual(card.tap(b, atMs: 300), [])
        // a is in flight: tapping it again sends nothing
        XCTAssertEqual(card.tap(a, atMs: 400), [])
        XCTAssertNil(card.nextTimerMs)
        // a failed request can be asked again
        card.requestFailed(range: a)
        XCTAssertEqual(card.tap(b, atMs: 500), [])    // select b (its request was pending then dropped)
        XCTAssertEqual(card.tap(a, atMs: 600), [])
        XCTAssertEqual(card.nextTimerMs, 850)
    }

    func testGlossRules() {
        XCTAssertEqual(JerreaderWordAlignmentFallback.candidates(entryZh: "n. 图书馆, 藏书室\nv. 借书", language: "en"), ["图书馆", "藏书室", "借书"])
        XCTAssertEqual(JerreaderWordAlignmentFallback.candidates(entryZh: "n. 图书馆", language: "ja"), ["n. 图书馆"])
        XCTAssertEqual(JerreaderWordAlignmentFallback.candidates(entryZh: "vt. & vi. 工作", language: "en"), ["& vi. 工作"])
        XCTAssertEqual(JerreaderWordAlignmentFallback.candidates(entryZh: "饮（用；喝", language: "ja"), ["饮（用"])
    }
}
