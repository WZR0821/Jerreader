import Foundation

private struct FakeTransportError: Error {}

/// Foundation object -> JerreaderJSONValue by serialising and strict-parsing (also exercises the parser).
func jv(_ obj: Any) throws -> JerreaderJSONValue {
    let data = try JSONSerialization.data(withJSONObject: obj, options: [.fragmentsAllowed])
    return try XCTUnwrap(JerreaderStrictJSON.parse(data))
}

final class StructuredCallParityTests: XCTestCase {
    var doc: [String: Any] = [:]

    override func setUpWithError() throws { doc = try Fixtures.load("structured_call.json") }

    /// Every field of `subset` must be in `value` with the same value (recursively, arrays by position).
    func isSubset(_ subset: JerreaderJSONValue, of value: JerreaderJSONValue?) -> Bool {
        guard let value = value else { return false }
        switch (subset, value) {
        case (.object(let a), .object(let b)):
            return a.allSatisfy { isSubset($0.value, of: b[$0.key]) }
        case (.array(let a), .array(let b)):
            return a.count <= b.count && zip(a, b).allSatisfy { isSubset($0, of: $1) }
        default:
            return subset == value
        }
    }

    func testRequestBodies() throws {
        let req = doc["requests"] as! [String: Any]
        let system = req["system"] as! String, user = req["user"] as! String, model = req["model"] as! String
        let cases = req["cases"] as! [[String: Any]]
        XCTAssertEqual(cases.count, 4)
        for c in cases {
            let format = try XCTUnwrap(JerreaderAPIFormat(rawValue: c["format"] as! String))
            let body = JerreaderStructuredRequestBuilder.body(format: format, model: model, system: system, user: user)
            XCTAssertTrue(isSubset(try jv(c["subset"]!), of: body), "\(format) body subset: \(body.serialized())")
            for key in (c["absent"] as? [String]) ?? [] { XCTAssertNil(body[key], "\(format) must not carry \(key)") }
            // with tuning options the subset must still hold, and the body must round-trip through the strict parser
            let tuned = JerreaderStructuredRequestBuilder.body(format: format, model: model, system: system, user: user,
                                                               maxOutputTokens: 800, temperature: 0)
            XCTAssertTrue(isSubset(try jv(c["subset"]!), of: tuned), "\(format) tuned")
            XCTAssertEqual(JerreaderStrictJSON.parse(tuned.serialized()), tuned)
        }
        // Anthropic needs max_tokens even when the caller gives none
        let a = JerreaderStructuredRequestBuilder.body(format: .anthropicMessages, model: model, system: system, user: user)
        XCTAssertEqual(a["max_tokens"], .int(4096))
    }

    func testTextExtraction() throws {
        let cases = doc["textExtraction"] as! [[String: Any]]
        for c in cases {
            let format = JerreaderAPIFormat(rawValue: c["format"] as! String)!
            let text = JerreaderStructuredText.answerText(format: format, body: try jv(c["body"]!))
            XCTAssertEqual(text, c["text"] as? String, (c["name"] as? String) ?? "")
        }
        XCTAssertEqual(cases.count, 9)
        print("structured textExtraction passed: \(cases.count)")
    }

    func testJSONExtraction() throws {
        let cases = (doc["jsonExtraction"] as! [String: Any])["cases"] as! [[String: Any]]
        for c in cases {
            let got = JerreaderStructuredText.jsonObject(c["text"] as! String)?.text
            XCTAssertEqual(got, c["json"] as? String, (c["name"] as? String) ?? "")
        }
        XCTAssertEqual(cases.count, 16)
        print("structured jsonExtraction passed: \(cases.count)")
    }

    func testStrictParser() {
        let bad = ["{'a':1}", "{\"a\":1,}", "[1,]", "{a:1}", "{\"a\":NaN}", "{\"a\":Infinity}", "{\"a\":01}", "{\"a\":.5}", "{\"a\":1.}",
                   "{\"a\":+1}", "{\"a\":\"x\ny\"}", "{\"a\":1} x", "{\"a\":1}{\"b\":2}", "", " ", "{\"a\"", "{\"a\":\"\\x\"}", "{\"a\":tru}",
                   "{\"a\":1 // c\n}", "/*c*/{}", "{\"a\":\"\\u12G4\"}"]
        for s in bad { XCTAssertNil(JerreaderStrictJSON.parse(s), s) }
        XCTAssertEqual(JerreaderStrictJSON.parse("{\"a\":1,\"a\":2}"), .object(["a": .int(2)]))
        XCTAssertEqual(JerreaderStrictJSON.parse(" {\"a\":[1,1.0,1e2,-0,true,null,\"\\u00e9\\ud83d\\ude00\"]}\n")?["a"],
                       .array([.int(1), .double(1.0), .double(100), .int(0), .bool(true), .null, .string("é😀")]))
        XCTAssertEqual(JerreaderStrictJSON.parse("[]"), .array([]))
    }

    func testFlowCases() async throws {
        let cases = doc["cases"] as! [[String: Any]]
        var passed = 0, failed = 0
        for c in cases {
            let name = c["name"] as! String
            let format = JerreaderAPIFormat(rawValue: c["format"] as! String)!
            XCTAssertEqual(c["validator"] as? String, "terms", name)
            let sentences = c["sentences"] as! [String]
            let responses = c["responses"] as! [[String: Any]]
            let exp = c["expected"] as! [String: Any]
            let system = "S", user = (doc["requests"] as! [String: Any])["user"] as! String

            var sent: [JerreaderStructuredRequest] = []
            let result = await JerreaderStructuredCall.run(
                format: format, model: "test-model", system: system, user: user, validator: JerreaderTermsValidator(sentences: sentences)
            ) { req in
                sent.append(req)
                guard sent.count <= responses.count else { throw FakeTransportError() }
                let r = responses[sent.count - 1]
                let data = try JSONSerialization.data(withJSONObject: r["body"]!)
                return JerreaderHTTPResult(status: int(r["status"])!, body: data)
            }
            let before = failed
            func check(_ cond: Bool, _ what: String) { if !cond { failed += 1; XCTFail("\(name): \(what)") } }
            check(result.outcome.rawValue == exp["outcome"] as? String, "outcome \(result.outcome)")
            check(result.requestCount == int(exp["requestCount"]), "requestCount \(result.requestCount)")
            check(sent.count == responses.count, "sent \(sent.count) of \(responses.count)")
            check(result.retryReason?.rawValue == exp["retryReason"] as? String, "retryReason \(String(describing: result.retryReason))")
            check(result.degradedReason?.rawValue == exp["degradedReason"] as? String, "degradedReason \(String(describing: result.degradedReason))")
            if let expResult = exp["result"] as? [[String: Any]] {
                let items = result.items ?? []
                check(items.count == expResult.count, "items \(items.count)")
                for (g, e) in zip(items, expResult) {
                    check(g.sentence == int(e["sentence"]) && g.surface == e["surface"] as? String
                          && g.reading == e["reading"] as? String, "item \(g)")
                }
            } else { check(result.items == nil, "result must be null") }
            let expDropped = exp["dropped"] as? [[String: Any]] ?? []
            check(result.dropped.count == expDropped.count, "dropped \(result.dropped)")
            for (g, e) in zip(result.dropped, expDropped) {
                check(g.index == int(e["index"]) && g.reason == e["reason"] as? String, "dropped item \(g)")
            }
            if let second = exp["secondUserMessage"] as? String {
                check(sent.count == 2 && sent[1].user == second, "secondUserMessage")
                check(sent.count == 2 && sent[1].system == system, "retry keeps the system message")
            } else { check(sent.count == 1, "no retry expected") }
            // the request that was sent carries the user message in the format's own field
            if let first = sent.first {
                let field: String? = {
                    switch format {
                    case .chatCompletions: return first.body["messages"]?[1]?["content"]?.stringValue
                    case .responses: return first.body["input"]?.stringValue
                    case .anthropicMessages: return first.body["messages"]?[0]?["content"]?.stringValue
                    case .geminiNative: return first.body["contents"]?[0]?["parts"]?[0]?["text"]?.stringValue
                    }
                }()
                check(field == user, "body carries the user message")
            }
            if failed == before { passed += 1 }
        }
        XCTAssertGreaterThanOrEqual(cases.count, 40)
        print("structured flow cases: passed \(passed), failed \(failed), total \(cases.count)")
    }
}
