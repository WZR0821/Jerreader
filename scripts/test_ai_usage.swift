import Foundation

// Host test for the 2.9.0 AI usage counting: how a response's token usage is
// read for each wire format (a whole body and a stream), which providers a chat
// stream is asked for usage, the estimate used when nothing is reported, the
// DeepSeek balance, against shared/parity/ai_usage.json (the same cases the
// Android ParityFixturesTest reads); then the record a request leaves, the
// numbers' wording and how stored days are added up. Nothing leaves the Mac.
// Run from the repository root (safe_ios_validation.py host-test does), with the
// sources listed for the "ai-usage" suite there.

@main
struct AIUsageTests {
    nonisolated(unsafe) static var failures = 0
    nonisolated(unsafe) static var checks = 0

    static func fail(_ message: String) {
        failures += 1
        print("FAIL " + message)
    }

    static func expect(_ condition: Bool, _ message: @autoclosure () -> String) {
        checks += 1
        if !condition { fail(message()) }
    }

    static func main() {
        let url = URL(fileURLWithPath: "shared/parity/ai_usage.json")
        guard let data = try? Data(contentsOf: url),
              let fixture = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else {
            print("FAIL cannot read shared/parity/ai_usage.json (run from the repository root)")
            exit(1)
        }
        let bodies = fixture["bodies"] as? [[String: Any]] ?? []
        let streams = fixture["streams"] as? [[String: Any]] ?? []
        let options = (fixture["streamOptions"] as? [String: Any])?["cases"] as? [[String: Any]] ?? []
        let estimate = (fixture["estimate"] as? [String: Any])?["cases"] as? [[String: Any]] ?? []
        let balance = fixture["balance"] as? [String: Any] ?? [:]
        let balanceURLs = balance["urls"] as? [[String: Any]] ?? []
        let balanceCases = balance["cases"] as? [[String: Any]] ?? []
        let numberCases = (fixture["numberFormat"] as? [String: Any])?["cases"] as? [[String: Any]] ?? []
        expect(fixture["recording"] is [String: Any], "the fixture's recording rules are present")
        expect(bodies.count >= 6, "at least 6 body cases")
        expect(streams.count >= 8, "at least 8 stream cases")
        expect(options.count == 11, "a stream option case for each of the 11 providers")
        expect(estimate.count >= 6, "at least 6 estimate cases")
        expect(balanceURLs.count >= 4 && balanceCases.count >= 3, "balance cases")
        expect(numberCases.count >= 11, "at least 11 number format cases")

        bodies.forEach(checkBody)
        streams.forEach(checkStream)
        options.forEach(checkStreamOption)
        estimate.forEach(checkEstimate)
        balanceURLs.forEach(checkBalanceURL)
        balanceCases.forEach(checkBalance)
        numberCases.forEach(checkNumberFormat)
        checkFeatures(fixture["features"] as? [[String: Any]] ?? [])
        checkDecoderEdges()
        checkRecords()
        checkNumbers()
        checkSummaries()

        let parity = bodies.count + streams.count + options.count + estimate.count + balanceURLs.count + balanceCases.count + numberCases.count
        if failures == 0 {
            print("OK ai usage: \(parity) parity cases, \(checks) checks")
        } else {
            print("\(failures) failure(s) of \(checks) checks")
            exit(1)
        }
    }

    // MARK: Fixture reading

    static func format(_ name: String?) -> AIStreamFormat {
        switch name {
        case "responses": return .responses
        case "chatCompletions": return .chatCompletions
        case "anthropicMessages": return .anthropicMessages
        case "geminiNative": return .gemini
        default:
            fail("unknown format \(name ?? "nil")")
            return .chatCompletions
        }
    }

    static func json(_ object: Any) -> Data {
        (try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys])) ?? Data()
    }

    /// The expected usage of a case: nil for `null`.
    static func expectedUsage(_ value: Any?) -> AIUsage? {
        guard let fields = value as? [String: Any] else { return nil }
        return AIUsage(
            inputTokens: fields["inputTokens"] as? Int,
            cachedInputTokens: fields["cachedInputTokens"] as? Int,
            outputTokens: fields["outputTokens"] as? Int,
            reasoningTokens: fields["reasoningTokens"] as? Int,
            providerTotalTokens: fields["providerTotalTokens"] as? Int,
            toolInputTokens: fields["toolInputTokens"] as? Int
        )
    }

    static func describe(_ usage: AIUsage?) -> String {
        guard let usage else { return "nil" }
        return "in=\(usage.inputTokens.map(String.init) ?? "nil") cached=\(usage.cachedInputTokens.map(String.init) ?? "nil") "
            + "out=\(usage.outputTokens.map(String.init) ?? "nil") reasoning=\(usage.reasoningTokens.map(String.init) ?? "nil")"
    }

    // MARK: Bodies and streams

    static func checkBody(_ item: [String: Any]) {
        let name = item["name"] as? String ?? "?"
        let usage = AIUsageAccumulator.usage(
            inBody: json(item["body"] ?? [:]), format: format(item["format"] as? String)
        )
        let expected = expectedUsage(item["expected"])
        expect(usage == expected, "body \(name): got \(describe(usage)), expected \(describe(expected))")
    }

    static func checkStream(_ item: [String: Any]) {
        let name = item["name"] as? String ?? "?"
        let wire = format(item["format"] as? String)
        let expected = expectedUsage(item["expected"])
        var decoder = AIStreamDecoder(format: wire)
        for event in item["events"] as? [Any] ?? [] {
            decoder.feed("data: " + String(decoding: json(event), as: UTF8.self))
            decoder.feed("")
        }
        let usage: AIUsage? = decoder.usage.isEmpty ? nil : decoder.usage
        expect(usage == expected, "stream \(name): got \(describe(usage)), expected \(describe(expected))")
        // The same stream, read as one whole event body, ends the same way for
        // the formats the decoder reads in `AIStreamReader` too.
        var reader = AIStreamReader(format: wire)
        for event in item["events"] as? [Any] ?? [] {
            reader.read("data: " + String(decoding: json(event), as: UTF8.self))
            reader.read("")
        }
        let viaReader: AIUsage? = reader.decoder.usage.isEmpty ? nil : reader.decoder.usage
        expect(viaReader == expected, "stream (reader) \(name): got \(describe(viaReader))")
    }

    // MARK: Stream options, estimate, features

    static func checkStreamOption(_ item: [String: Any]) {
        let name = item["provider"] as? String ?? "?"
        guard let provider = DirectAIProviderChoice(rawValue: name) else {
            fail("stream option: unknown provider \(name)")
            return
        }
        let expected = item["sendsIncludeUsage"] as? Bool ?? false
        expect(
            AIStreamOptions.sendsIncludeUsage(provider: provider, style: .chatCompletions) == expected,
            "stream option \(name): expected \(expected)"
        )
        // Only the chat-completions format is asked; the others report without asking.
        for style in [AIAPIStyle.responses, .anthropicMessages, .geminiNative] {
            expect(!AIStreamOptions.sendsIncludeUsage(provider: provider, style: style), "\(name) \(style) is never asked")
        }
    }

    static func checkEstimate(_ item: [String: Any]) {
        let text = item["text"] as? String ?? ""
        let expected = item["tokens"] as? Int ?? -1
        let got = AIUsageEstimate.tokens(for: text)
        expect(got == expected, "estimate \(text.debugDescription): got \(got), expected \(expected)")
    }

    static func checkFeatures(_ items: [[String: Any]]) {
        expect(items.map { $0["id"] as? String ?? "" } == AIUsageFeature.allCases.map(\.rawValue), "feature ids and their order")
        for item in items {
            let id = item["id"] as? String ?? ""
            expect(AIUsageFeature(rawValue: id)?.title == item["title"] as? String, "feature title of \(id)")
        }
        expect(AIUsageFeature(storedID: "not-a-feature") == .other, "an unknown stored feature reads as other")
    }

    // MARK: Balance

    /// One `numberFormat` case of the fixture: the count and the words on screen.
    static func checkNumberFormat(_ item: [String: Any]) {
        guard let value = item["value"] as? Int, let text = item["text"] as? String else {
            fail("number format case without value or text: \(item)")
            return
        }
        let got = AIUsageNumber.text(value)
        expect(got == text, "number format \(value): got \(got), expected \(text)")
    }

    static func checkBalanceURL(_ item: [String: Any]) {
        let base = item["baseURL"] as? String ?? ""
        let expected = item["expected"] as? String
        expect(AIBalance.url(forBaseURL: base)?.absoluteString == expected, "balance url of \(base)")
        if let expected, let request = AIBalance.request(baseURL: base, apiKey: "sk-test") {
            expect(request.url?.absoluteString == expected, "balance request url of \(base)")
            expect(request.httpMethod == "GET", "balance request is a GET")
            expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer sk-test", "balance request bearer")
            expect(request.value(forHTTPHeaderField: "Accept") == "application/json", "balance request accept")
        } else if expected == nil {
            expect(AIBalance.request(baseURL: base, apiKey: "k") == nil, "no balance request for \(base)")
        }
    }

    static func checkBalance(_ item: [String: Any]) {
        let name = item["name"] as? String ?? "?"
        let expected = item["expected"] as? [String: Any] ?? [:]
        guard let balance = AIBalance.parse(json(item["body"] ?? [:])) else {
            fail("balance \(name): not read")
            return
        }
        expect(balance.available == expected["available"] as? Bool, "balance \(name): available")
        expect(balance.display == expected["display"] as? String, "balance \(name): display \(balance.display)")
        expect(balance.note == expected["note"] as? String, "balance \(name): note \(balance.note ?? "nil")")
        let entries = (expected["entries"] as? [[String: Any]] ?? []).map {
            AIBalance.Entry(
                currency: $0["currency"] as? String ?? "", total: $0["total"] as? String ?? "",
                granted: $0["granted"] as? String ?? "", toppedUp: $0["toppedUp"] as? String ?? ""
            )
        }
        expect(balance.entries == entries, "balance \(name): entries")
    }

    // MARK: Beyond the fixture

    static func checkDecoderEdges() {
        // A stream that breaks keeps the usage it had said, and the text.
        var cut = AIStreamDecoder(format: .chatCompletions)
        cut.feed(#"data: {"choices":[{"delta":{"content":"ab"}}],"usage":{"prompt_tokens":9,"completion_tokens":1}}"#)
        expect(cut.finish() == .interrupted, "a stream with no end is interrupted")
        expect(cut.usage == AIUsage(inputTokens: 9, outputTokens: 1), "usage kept when the stream breaks")
        expect(cut.answer == "ab", "text kept when the stream breaks")

        // A failed Responses stream may still say what it used.
        var failed = AIStreamDecoder(format: .responses)
        failed.feed(#"data: {"type":"response.failed","response":{"error":{"code":"server_error","message":"x"},"usage":{"input_tokens":7,"output_tokens":0}}}"#)
        expect(failed.usage == AIUsage(inputTokens: 7, outputTokens: 0), "usage of response.failed")

        // Anthropic: a later delta that repeats the input does not drop the cache part.
        var anthropic = AIStreamDecoder(format: .anthropicMessages)
        anthropic.feed(#"data: {"type":"message_start","message":{"usage":{"input_tokens":5,"cache_creation_input_tokens":10,"cache_read_input_tokens":20,"output_tokens":1}}}"#)
        anthropic.feed(#"data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":4}}"#)
        expect(anthropic.usage == AIUsage(inputTokens: 35, cachedInputTokens: 20, outputTokens: 4), "anthropic input stays whole")

        // The whole body of a service with no usage, and a body that is not JSON.
        expect(AIUsageAccumulator.usage(inBody: Data("nope".utf8), format: .responses) == nil, "no usage in text")
        expect(AIUsageAccumulator.usage(inBody: json(["usage": NSNull()]), format: .chatCompletions) == nil, "null usage")

        // The Responses stream of the ChatGPT plan reads the same usage.
        var plan = ChatGPTPlanStreamDecoder()
        for line in [
            #"data: {"type":"response.output_text.delta","delta":"Hi"}"#, "",
            #"data: {"type":"response.completed","response":{"usage":{"input_tokens":30,"input_tokens_details":{"cached_tokens":4},"output_tokens":5,"output_tokens_details":{"reasoning_tokens":2}}}}"#, "",
        ] { plan.feed(line) }
        expect(plan.usage == AIUsage(inputTokens: 30, cachedInputTokens: 4, outputTokens: 5, reasoningTokens: 2), "plan usage on completed")
        var planCut = ChatGPTPlanStreamDecoder()
        for line in [
            #"data: {"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"},"usage":{"input_tokens":30,"output_tokens":64}}}"#, "",
        ] { planCut.feed(line) }
        expect(planCut.usage == AIUsage(inputTokens: 30, outputTokens: 64), "plan usage on incomplete")
        var planFailed = ChatGPTPlanStreamDecoder()
        for line in [
            #"data: {"type":"response.failed","response":{"error":{"code":"x"},"usage":{"input_tokens":3,"output_tokens":0}}}"#, "",
        ] { planFailed.feed(line) }
        expect(planFailed.usage == AIUsage(inputTokens: 3, outputTokens: 0), "plan usage on failed")
        expect(ChatGPTPlanStreamDecoder().usage.isEmpty, "a plan stream with no event has no usage")
    }

    static func checkRecords() {
        let totalOnly = AIUsageRecord.make(
            feature: .quiz, providerID: "p", model: "m", reported: AIUsage(providerTotalTokens: 87),
            inputText: "未报告分项", outputText: "", succeeded: false, cancelled: true
        )
        expect(!totalOnly.estimated && totalOnly.inputTokens == 0 && totalOnly.outputTokens == 0, "total without sides")
        expect(totalOnly.accounting.unknown == 87 && totalOnly.accounting.cancelled == 1, "cancelled with known total")
        var accounting = totalOnly.accounting
        let conflict = AIUsageRecord.make(
            feature: .quiz, providerID: "p", model: "m",
            reported: AIUsage(inputTokens: 9, outputTokens: 8, providerTotalTokens: 15, toolInputTokens: 4),
            inputText: "", outputText: "ok", succeeded: true
        )
        accounting.add(conflict.accounting)
        expect(accounting.unknown == 87 && accounting.conflicts == 1 && accounting.tools == 4 &&
               accounting.adjustment + 17 == 102, "negative gap never consumes another request's unknown tokens")
        let date = Date(timeIntervalSince1970: 1_800_000_000)
        // Reported: taken as it is, not marked estimated.
        let reported = AIUsageRecord.make(
            feature: .translate, providerID: "deepSeek", model: "m",
            reported: AIUsage(inputTokens: 10, cachedInputTokens: 4, outputTokens: 8, reasoningTokens: 2),
            inputText: "ignored", outputText: "ignored", succeeded: true, at: date
        )
        expect(reported.inputTokens == 10 && reported.cachedInputTokens == 4 && reported.outputTokens == 8
               && reported.reasoningTokens == 2 && !reported.estimated && reported.succeeded, "reported usage kept")
        // Nothing reported: both sides from the text, marked.
        let silent = AIUsageRecord.make(
            feature: .action, providerID: "x", model: "m", reported: nil,
            inputText: "今日は" + "良い", outputText: "abcd", succeeded: false, at: date
        )
        expect(silent.inputTokens == 5 && silent.outputTokens == 1 && silent.estimated && !silent.succeeded
               && silent.cachedInputTokens == 0 && silent.reasoningTokens == 0, "estimated from the text: \(silent)")
        // Only the output missing: the input stays as reported.
        let half = AIUsageRecord.make(
            feature: .other, providerID: "x", model: "m", reported: AIUsage(inputTokens: 12),
            inputText: "ignored", outputText: "abcdefgh", succeeded: true, at: date
        )
        expect(half.inputTokens == 12 && half.outputTokens == 2 && half.estimated, "half-reported usage")
        // An empty usage reads as nothing reported.
        let empty = AIUsageRecord.make(
            feature: .other, providerID: "x", model: "m", reported: AIUsage(),
            inputText: "", outputText: "", succeeded: true, at: date
        )
        expect(empty.inputTokens == 0 && empty.outputTokens == 0 && empty.estimated, "empty usage is estimated")
        // A refused request (non-2xx): a failure with no tokens, nothing estimated.
        let refused = AIUsageRecord.refused(feature: .translate, providerID: "deepSeek", model: "m", at: date)
        expect(!refused.succeeded && !refused.estimated && refused.inputTokens == 0 && refused.outputTokens == 0
               && refused.cachedInputTokens == 0 && refused.reasoningTokens == 0, "a refused request is zero and not estimated")
        // A length cut-off that reported its usage is a success and is not estimated.
        let cut = AIUsageRecord.make(
            feature: .translate, providerID: "x", model: "m", reported: AIUsage(inputTokens: 30, outputTokens: 64),
            inputText: "ignored", outputText: "ignored", succeeded: true, at: date
        )
        expect(cut.succeeded && !cut.estimated && cut.outputTokens == 64, "a length cut-off counts as a success")
        // A broken stream that reported only its input: the output is estimated from the text so far, marked.
        let broken = AIUsageRecord.make(
            feature: .translate, providerID: "x", model: "m", reported: AIUsage(inputTokens: 9),
            inputText: "ignored", outputText: "abcdefgh", succeeded: false, at: date
        )
        expect(!broken.succeeded && broken.estimated && broken.inputTokens == 9 && broken.outputTokens == 2,
               "a broken stream keeps what it reported and estimates the rest")
        expect(AIUsageContext.feature == .other, "a request nobody declared is other")
        expect(AIUsageRecord.proxyID == "ai-backend-proxy", "proxy id")
    }

    static func checkNumbers() {
        let cases: [(Int, String)] = [
            (0, "0"), (1, "1"), (9_999, "9999"), (10_000, "1 万"), (12_345, "1.2 万"), (15_000, "1.5 万"),
            (340_000, "34 万"), (345_000, "34.5 万"), (99_999, "10 万"), (9_999_999, "1000 万"),
            (99_990_000, "9999 万"), (99_999_999, "1 亿"), (100_000_000, "1 亿"), (130_000_000, "1.3 亿"),
            (-5, "0"),
        ]
        for (count, text) in cases {
            expect(AIUsageNumber.text(count) == text, "number \(count): got \(AIUsageNumber.text(count)), expected \(text)")
        }
        expect(AIUsageNumber.tokens(12_345) == "1.2 万 tokens", "tokens wording")
        // The ideographic space is in the CJK range and counts 4 (Android does the same); a plain space is 0.
        expect(AIUsageEstimate.tokens(for: "\u{3000}") == 1, "U+3000 counts 4 units")
        expect(AIUsageEstimate.tokens(for: " \t\n") == 0, "plain whitespace counts nothing")
        // Only https, with no user name, and only DeepSeek's host.
        expect(AIBalance.url(forBaseURL: "http://api.deepseek.com") == nil, "http is not asked")
        expect(AIBalance.url(forBaseURL: "https://evil@api.deepseek.com/v1") == nil, "a user name is not asked")
        expect(AIBalance.url(forBaseURL: "https://api.deepseek.com.evil.test/v1") == nil, "a look-alike host is not asked")
    }

    static func checkSummaries() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Shanghai")!
        let now = calendar.date(from: DateComponents(year: 2026, month: 12, day: 8, hour: 21, minute: 30))!
        expect(AIUsageDay.key(for: now, calendar: calendar) == "2026-12-08", "day key")
        // 23:59 and 00:00 are two days in the local calendar.
        let late = calendar.date(from: DateComponents(year: 2026, month: 12, day: 8, hour: 23, minute: 59))!
        let early = calendar.date(from: DateComponents(year: 2026, month: 12, day: 9, hour: 0, minute: 0))!
        expect(AIUsageDay.key(for: late, calendar: calendar) != AIUsageDay.key(for: early, calendar: calendar), "local midnight")

        func row(_ day: String, _ provider: String = "p", _ model: String = "m", _ feature: String = "translate",
                 requests: Int = 1, input: Int = 10, output: Int = 5, estimates: Int = 0, failures: Int = 0) -> AIUsageDayRow {
            AIUsageDayRow(day: day, providerID: provider, model: model, feature: feature, requests: requests,
                          failures: failures, estimates: estimates, inputTokens: input, cachedInputTokens: 0,
                          outputTokens: output, reasoningTokens: 0)
        }
        let rows = [
            row("2026-12-08"), row("2026-12-07", input: 100), row("2026-12-02", "q", "n", "explain", input: 1000),
            row("2026-12-01", input: 20), row("2026-11-30"), row("2026-11-09", input: 7), row("2026-11-08", input: 7),
            row("2026-01-01", input: 50_000),
        ]
        func total(_ range: AIUsageRange) -> Int { AIUsageSummary.totals(rows, in: range, now: now, calendar: calendar).totalTokens }
        expect(total(.today) == 15, "today \(total(.today))")
        expect(total(.week) == 15 + 105 + 1005, "7 days \(total(.week)): 12-02 is the 7th day, 12-01 is not")
        expect(total(.thisMonth) == 15 + 105 + 1005 + 25, "this month \(total(.thisMonth))")
        expect(total(.thirtyDays) == 15 + 105 + 1005 + 25 + 15 + 12, "30 days \(total(.thirtyDays)): 11-09 is the 30th day, 11-08 is not")
        expect(total(.all) == 15 + 105 + 1005 + 25 + 15 + 12 + 12 + 50_005, "all \(total(.all))")
        expect(AIUsageRange.today.firstDay(now: now, calendar: calendar) == "2026-12-08", "first day of today")
        expect(AIUsageRange.week.firstDay(now: now, calendar: calendar) == "2026-12-02", "first day of 7 days")
        expect(AIUsageRange.thisMonth.firstDay(now: now, calendar: calendar) == "2026-12-01", "first day of the month")
        expect(AIUsageRange.all.firstDay(now: now, calendar: calendar) == nil, "all has no first day")
        expect(AIUsageRange.pageRanges.map(\.title) == ["今天", "7 天", "30 天", "全部"], "the page's ranges")

        let byModel = AIUsageSummary.byModel(rows)
        expect(byModel.first?.model == "m" && byModel.first?.totals.requests == 7, "by model, the biggest first")
        expect(byModel.count == 2, "two provider and model groups")
        let byFeature = AIUsageSummary.byFeature(rows)
        expect(byFeature.first?.feature == .translate && byFeature.count == 2, "by feature")
        var totals = AIUsageTotals()
        totals.add(row("2026-12-08", estimates: 1, failures: 1))
        expect(totals.estimates == 1 && totals.failures == 1 && !totals.isEmpty, "totals add estimates and failures")
    }
}
