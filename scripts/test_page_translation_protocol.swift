import Foundation

// Host test for the 2.5.0 page translation protocol (整页翻译): the numbered
// request, batches and context, and reading the model's numbered answer,
// against shared/parity/page_translation_protocol.json (the same cases
// Android's PageTranslationProtocolParityTest reads); then the runner that
// sends a page (batches, a retry, follow-ups after a cut, a failure after
// some blocks), the per-block fallback, and how a provider's refusal and any
// failure read (stop, category), with scripted answers. Nothing leaves the Mac.
// Run from the repository root (safe_ios_validation.py host-test does), with
// LanguageCode.swift, ServiceError.swift, ReadingLens.swift,
// ReadingActions.swift, ReadingCompanion.swift and
// MangaPageTranslationProtocol.swift.
// `--print-render` prints the requests the render cases make, for writing
// the fixture.

@main
struct PageTranslationProtocolTests {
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

    static func main() async {
        let url = URL(fileURLWithPath: "shared/parity/page_translation_protocol.json")
        guard let data = try? Data(contentsOf: url),
              let fixture = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else {
            print("FAIL cannot read shared/parity/page_translation_protocol.json (run from the repository root)")
            exit(1)
        }
        if CommandLine.arguments.contains("--print-render") {
            printRender(fixture)
            return
        }
        expect(fixture["version"] as? String == MangaPageTranslationProtocol.version,
               "fixture version \(fixture["version"] ?? "nil") != \(MangaPageTranslationProtocol.version)")
        let render = fixture["render"] as? [[String: Any]] ?? []
        let batches = fixture["batches"] as? [[String: Any]] ?? []
        let parse = fixture["parse"] as? [[String: Any]] ?? []
        let refusals = fixture["providerFailures"] as? [[String: Any]] ?? []
        expect(render.count >= 3, "at least 3 render cases")
        expect(refusals.count >= 20, "at least 20 provider failure cases")
        expect(render.count + batches.count + parse.count >= 20, "at least 20 parity cases")
        render.forEach(checkRender)
        batches.forEach(checkBatches)
        parse.forEach(checkParse)
        refusals.forEach(checkProviderFailure)
        let parityCount = render.count + batches.count + parse.count + refusals.count
        print("parity: \(render.count) render, \(batches.count) batch, \(parse.count) parse, \(refusals.count) refusal cases")

        await runnerTests()
        await perBlockTests()
        policyTests()

        if failures == 0 {
            print("OK page translation protocol: \(parityCount) parity cases, \(checks) checks")
        } else {
            print("\(failures) failure(s) of \(checks) checks")
            exit(1)
        }
    }

    // MARK: Fixture reading

    static func blocks(_ value: Any?) -> [MangaPageTextBlock] {
        (value as? [[String: Any]] ?? []).map {
            MangaPageTextBlock(
                number: $0["number"] as! Int,
                text: $0["text"] as! String,
                isVertical: $0["vertical"] as? Bool ?? false,
                isCaption: $0["caption"] as? Bool ?? false
            )
        }
    }

    static func contextLines(_ value: Any?) -> [MangaPageContextLine] {
        (value as? [[String: Any]] ?? []).map {
            MangaPageContextLine(text: $0["text"] as! String, translation: $0["translation"] as? String)
        }
    }

    static func numberedTexts(_ value: Any?) -> [Int: String] {
        var result: [Int: String] = [:]
        for (key, text) in value as? [String: String] ?? [:] { result[Int(key)!] = text }
        return result
    }

    static func emitted(_ value: Any?) -> [MangaPageBlockTranslation] {
        (value as? [[Any]] ?? []).map { MangaPageBlockTranslation(number: $0[0] as! Int, text: $0[1] as! String) }
    }

    static func input(_ object: [String: Any]) -> MangaPageTranslationInput {
        MangaPageTranslationInput(
            blocks: blocks(object["blocks"]),
            sourceLanguage: LanguageCode(rawValue: object["source"] as! String)!,
            targetLanguage: LanguageCode(rawValue: object["target"] as! String)!,
            bookTitle: object["title"] as? String,
            previousPageTail: contextLines(object["previousPageTail"])
        )
    }

    static func renderedRequest(_ item: [String: Any]) -> MangaPageTranslationRequest {
        let page = input(item["input"] as! [String: Any])
        let sendable = MangaPageTranslationProtocol.sendableBlocks(page.blocks)
        let numbers = item["requestNumbers"] as? [Int] ?? sendable.map(\.number)
        let asked = sendable.filter { numbers.contains($0.number) }
        return MangaPageTranslationProtocol.request(for: page, blocks: asked)
    }

    // MARK: Parity

    static func printRender(_ fixture: [String: Any]) {
        for item in fixture["render"] as? [[String: Any]] ?? [] {
            let request = renderedRequest(item)
            let object: [String: Any] = ["numbers": request.numbers, "system": request.systemInstruction,
                                         "user": request.userContent]
            let json = try! JSONSerialization.data(withJSONObject: object, options: [.sortedKeys, .withoutEscapingSlashes])
            print("\(item["name"] as! String): " + String(decoding: json, as: UTF8.self))
        }
    }

    static func checkRender(_ item: [String: Any]) {
        let name = item["name"] as! String
        let expected = item["expected"] as! [String: Any]
        let request = renderedRequest(item)
        expect(request.numbers == expected["numbers"] as! [Int], "\(name): numbers \(request.numbers)")
        expect(request.systemInstruction == expected["system"] as! String,
               "\(name): system instruction differs:\n\(request.systemInstruction)")
        expect(request.userContent == expected["user"] as! String, "\(name): user content differs:\n\(request.userContent)")
        expect(request.systemInstruction.hasSuffix(AIReadingActionPolicy.guardSentence), "\(name): guard is the last line")
        expect(request.tags == Array(1 ... request.numbers.count), "\(name): tags start at 1")
    }

    static func checkBatches(_ item: [String: Any]) {
        let name = item["name"] as! String
        let expected = item["expected"] as! [String: Any]
        let sendable = MangaPageTranslationProtocol.sendableBlocks(blocks(item["blocks"]))
        expect(sendable.map(\.number) == expected["sendable"] as! [Int], "\(name): sendable \(sendable.map(\.number))")
        if let texts = expected["sendableTexts"] as? [String] {
            expect(sendable.map(\.text) == texts, "\(name): sendable texts \(sendable.map(\.text))")
        }
        let split = MangaPageTranslationProtocol.batches(
            sendable,
            maximumCharacters: item["maximumCharacters"] as? Int ?? MangaPageTranslationProtocol.maximumBatchCharacters,
            maximumBlocks: item["maximumBlocks"] as? Int ?? MangaPageTranslationProtocol.maximumBatchBlocks
        )
        let numbers = split.map { $0.map(\.number) }
        expect(numbers == expected["batches"] as! [[Int]], "\(name): batches \(numbers)")
        let contexts = split.map {
            MangaPageTranslationProtocol.context(before: $0[0].number, in: sendable)
        }
        let wanted = (expected["contexts"] as! [Any]).map(contextLines)
        expect(contexts == wanted, "\(name): contexts \(contexts)")
    }

    static func checkParse(_ item: [String: Any]) {
        let name = item["name"] as! String
        let expected = item["expected"] as! [String: Any]
        let numbers = item["numbers"] as! [Int]
        let cut = item["cutShort"] as? Bool ?? false
        let result: MangaPageParseResult
        if let text = item["text"] as? String {
            result = MangaPageTranslationProtocol.parse(text, numbers: numbers, cutShort: cut)
            // Fed a character at a time, the answer reads the same.
            var parser = MangaPageStreamParser(numbers: numbers)
            var handedOn: [MangaPageBlockTranslation] = []
            for character in text.unicodeScalars { handedOn += parser.feed(String(character)) }
            handedOn += parser.finish(cutShort: cut)
            expect(parser.result(cutShort: cut) == result, "\(name): fed piecemeal reads differently")
            let byNumber = Dictionary(handedOn.map { ($0.number, $0.text) }, uniquingKeysWith: { first, _ in first })
            expect(byNumber == result.translations && handedOn.count == result.translations.count,
                   "\(name): piecemeal hand-on \(handedOn) vs \(result.translations)")
        } else {
            var parser = MangaPageStreamParser(numbers: numbers)
            let wanted = (expected["emitted"] as! [Any]).map(emitted)
            if let fragments = item["fragments"] as? [String] {
                for (index, fragment) in fragments.enumerated() {
                    let got = parser.feed(fragment)
                    expect(got == wanted[index], "\(name): fragment \(index) handed on \(got)")
                }
            } else {
                for (index, text) in (item["fullTexts"] as! [String]).enumerated() {
                    let got = parser.update(fullText: text)
                    expect(got == wanted[index], "\(name): update \(index) handed on \(got)")
                }
            }
            let atEnd = parser.finish(cutShort: cut)
            expect(atEnd == emitted(expected["finishEmitted"]), "\(name): finish handed on \(atEnd)")
            result = parser.result(cutShort: cut)
        }
        expect(result.translations == numberedTexts(expected["translations"]), "\(name): translations \(result.translations)")
        expect(result.tagged == expected["tagged"] as! [Int], "\(name): tagged \(result.tagged)")
        expect(result.missing == expected["missing"] as! [Int], "\(name): missing \(result.missing)")
        expect(result.followsFormat == expected["followsFormat"] as! Bool, "\(name): followsFormat \(result.followsFormat)")
        expect(result.remaining == expected["remaining"] as! [Int], "\(name): remaining \(result.remaining)")
        expect(result.completedCount == expected["completedCount"] as! Int, "\(name): completed \(result.completedCount)")
    }

    // MARK: Runner

    static func page(_ texts: [String], captions: Set<Int> = [], tail: [MangaPageContextLine] = []) -> MangaPageTranslationInput {
        MangaPageTranslationInput(
            blocks: texts.enumerated().map {
                MangaPageTextBlock(number: $0.offset + 1, text: $0.element, isVertical: true,
                                   isCaption: captions.contains($0.offset + 1))
            },
            sourceLanguage: .japanese,
            targetLanguage: .simplifiedChinese,
            bookTitle: "测试",
            previousPageTail: tail
        )
    }

    /// Plays one scripted answer per request, streaming each in pieces of
    /// `piece` scalars, and keeps the requests.
    final class Script: @unchecked Sendable {
        private let lock = NSLock()
        private var answers: [MangaPageBatchAnswer]
        private var sent: [MangaPageTranslationRequest] = []
        let piece: Int
        let streams: Bool
        /// Thrown once the answers run out.
        let failure: any Error

        init(_ answers: [MangaPageBatchAnswer], piece: Int = 3, streams: Bool = true,
             then failure: any Error = ServiceError.temporarilyUnavailable) {
            self.answers = answers
            self.piece = piece
            self.streams = streams
            self.failure = failure
        }

        var requests: [MangaPageTranslationRequest] { lock.withLock { sent } }

        func send(
            _ request: MangaPageTranslationRequest,
            onText: @escaping @Sendable (String) async -> Void
        ) async throws -> MangaPageBatchAnswer {
            let answer: MangaPageBatchAnswer = try lock.withLock {
                sent.append(request)
                guard !answers.isEmpty else { throw failure }
                return answers.removeFirst()
            }
            if streams {
                let scalars = Array(answer.text.unicodeScalars)
                var end = 0
                while end < scalars.count {
                    end = min(scalars.count, end + piece)
                    var view = String.UnicodeScalarView()
                    view.append(contentsOf: scalars[0 ..< end])
                    await onText(String(view))
                }
            }
            return answer
        }
    }

    actor Partials {
        var items: [MangaPageBlockTranslation] = []
        func add(_ blocks: [MangaPageBlockTranslation]) { items += blocks }
    }

    static func run(
        _ input: MangaPageTranslationInput,
        _ script: Script,
        partials: Partials
    ) async -> Result<MangaPageTranslationOutcome, any Error> {
        do {
            let outcome = try await MangaPageTranslationRunner.run(input, onPartial: { await partials.add($0) }) {
                try await script.send($0, onText: $1)
            }
            return .success(outcome)
        } catch {
            return .failure(error)
        }
    }

    static func runnerTests() async {
        // One request; blocks are handed on while the answer streams.
        do {
            let script = Script([MangaPageBatchAnswer(text: "[1] 喂，等等！\n[2] 干什么啊\n[3] 那天夜里……")])
            let partials = Partials()
            let result = await run(page(["おい、\n待てよ！", "なんだよ", "その夜……"], captions: [3]), script, partials: partials)
            let outcome = try? result.get()
            expect(outcome?.translations == [1: "喂，等等！", 2: "干什么啊", 3: "那天夜里……"], "runner one request: \(result)")
            expect(outcome?.missing == [] && outcome?.requestCount == 1, "runner one request count/missing")
            let handed = await partials.items
            expect(handed.map(\.number) == [1, 2, 3], "runner streamed hand-on order \(handed)")
            let request = script.requests.first
            expect(request?.userContent.contains("[1] おい、待てよ！") == true, "runner request joins columns")
            expect(request?.userContent.contains("其中 [3] 是旁白或说明框") == true, "runner request marks the caption")
        }
        // A tag left out keeps its block in the original; nothing is handed on for it.
        do {
            let script = Script([MangaPageBatchAnswer(text: "[1] 甲\n[2] 乙\n[4] 丁")])
            let partials = Partials()
            let outcome = try? await run(page(["あ", "い", "う", "え"]), script, partials: partials).get()
            expect(outcome?.translations == [1: "甲", 2: "乙", 4: "丁"] && outcome?.missing == [3],
                   "runner missing tag: \(String(describing: outcome))")
            let handed = await partials.items
            expect(!handed.contains { $0.number == 3 }, "runner hands nothing on for a missing tag")
        }
        // An answer that ignores the numbering is asked once more.
        do {
            let script = Script([
                MangaPageBatchAnswer(text: "以下是译文：甲乙丙"),
                MangaPageBatchAnswer(text: "[1] 甲\n[2] 乙\n[3] 丙"),
            ])
            let outcome = try? await run(page(["あ", "い", "う"]), script, partials: Partials()).get()
            expect(outcome?.translations.count == 3 && outcome?.requestCount == 2, "runner format retry: \(String(describing: outcome))")
            expect(script.requests.count == 2 && script.requests[0] == script.requests[1], "runner retries the same request")
        }
        // Twice: 格式不符, which may be retried by the reader.
        do {
            let script = Script([MangaPageBatchAnswer(text: "甲乙丙"), MangaPageBatchAnswer(text: "[1] 甲\n丙")])
            let result = await run(page(["あ", "い", "う"]), script, partials: Partials())
            expect(isError(result, MangaPageTranslationError.formatMismatch), "runner format mismatch: \(result)")
            expect(script.requests.count == 2, "runner format mismatch after two requests")
        }
        // A cut answer: only the blocks after the last finished tag are asked
        // again, tagged from [1], with only preceding OCR text as context.
        do {
            let script = Script([
                MangaPageBatchAnswer(text: "[1] 甲\n[2] 乙\n[3] 丙", cutShort: true),
                MangaPageBatchAnswer(text: "[1] 丙丙\n[2] 丁"),
            ])
            let partials = Partials()
            let outcome = try? await run(page(["あ", "い", "う", "え"]), script, partials: partials).get()
            expect(outcome?.translations == [1: "甲", 2: "乙", 3: "丙丙", 4: "丁"] && outcome?.requestCount == 2,
                   "runner cut follow-up: \(String(describing: outcome))")
            let follow = script.requests.last
            expect(follow?.numbers == [3, 4], "runner follow-up numbers \(String(describing: follow?.numbers))")
            expect(follow?.userContent.contains("あ\nい\n</context>") == true,
                   "runner follow-up context: \(follow?.userContent ?? "")")
            expect(follow?.userContent.hasSuffix("[1] う\n[2] え") == true, "runner follow-up tags from 1")
            let handed = await partials.items
            expect(handed.map(\.number) == [1, 2, 3, 4], "runner follow-up hand-on \(handed)")
        }
        // Cut before the first block finished: asking again would be cut again.
        do {
            let script = Script([MangaPageBatchAnswer(text: "[1] 甲甲甲", cutShort: true)])
            let result = await run(page(["あ", "い"]), script, partials: Partials())
            expect(isError(result, MangaPageTranslationError.cutShort), "runner cut without progress: \(result)")
            expect(script.requests.count == 1, "runner does not repeat a cut without progress")
        }
        // Cut again and again: three follow-ups at most, then the rest keep the original.
        do {
            let script = Script([
                MangaPageBatchAnswer(text: "[1] 一\n[2] 二", cutShort: true),
                MangaPageBatchAnswer(text: "[1] 二\n[2] 三", cutShort: true),
                MangaPageBatchAnswer(text: "[1] 三\n[2] 四", cutShort: true),
                MangaPageBatchAnswer(text: "[1] 四\n[2] 五", cutShort: true),
            ])
            let outcome = try? await run(page(["a", "b", "c", "d", "e", "f"]), script, partials: Partials()).get()
            expect(outcome?.translations == [1: "一", 2: "二", 3: "三", 4: "四"] && outcome?.missing == [5, 6]
                && outcome?.requestCount == 4, "runner follow-up limit: \(String(describing: outcome))")
        }
        // A long page goes in batches; the second uses only source text from this page.
        do {
            let texts = (1 ... 32).map { "第\($0)句" }
            let first = (1 ... 30).map { "[\($0)] 句\($0)" }.joined(separator: "\n")
            let script = Script([MangaPageBatchAnswer(text: first), MangaPageBatchAnswer(text: "[1] 句31\n[2] 句32")],
                                piece: 40)
            let outcome = try? await run(page(texts, tail: [MangaPageContextLine(text: "前", translation: "前译")]),
                                         script, partials: Partials()).get()
            expect(outcome?.translations.count == 32 && outcome?.requestCount == 2, "runner batches: \(String(describing: outcome))")
            expect(script.requests.first?.userContent.hasPrefix("[1] 第1句") == true,
                   "runner first batch excludes title and previous page")
            expect(script.requests.last?.numbers == [31, 32], "runner second batch numbers")
            expect(script.requests.last?.userContent.contains("第28句\n第29句\n第30句") == true,
                   "runner second batch context")
        }
        // A service that does not stream: every block is handed on with the answer.
        do {
            let script = Script([MangaPageBatchAnswer(text: "[1] 甲\n[2] 乙")], streams: false)
            let partials = Partials()
            _ = await run(page(["あ", "い"]), script, partials: partials)
            let handed = await partials.items
            expect(handed == [MangaPageBlockTranslation(number: 1, text: "甲"), MangaPageBlockTranslation(number: 2, text: "乙")],
                   "runner hands on a whole answer \(handed)")
        }
        // Blank blocks are not sent and stay missing; a page with nothing to
        // send, or into its own language, is refused before any request.
        do {
            let script = Script([MangaPageBatchAnswer(text: "[1] 乙")])
            let outcome = try? await run(page([" ", "い", "\n"]), script, partials: Partials()).get()
            expect(outcome?.translations == [2: "乙"] && outcome?.missing == [1, 3], "runner blank blocks: \(String(describing: outcome))")
            let empty = Script([])
            expect(isError(await run(page(["  "]), empty, partials: Partials()), ServiceError.emptyText), "runner empty page")
            let same = MangaPageTranslationInput(blocks: page(["あ"]).blocks, sourceLanguage: .japanese, targetLanguage: .japanese)
            expect(isError(await run(same, empty, partials: Partials()), ServiceError.unsupportedLanguage), "runner same language")
            expect(empty.requests.isEmpty, "runner sends nothing for a refused page")
        }
        // A failure of the service itself reaches the caller as it is.
        do {
            let script = Script([])
            expect(isError(await run(page(["あ"]), script, partials: Partials()), ServiceError.temporarilyUnavailable),
                   "runner passes the service's error on")
        }
        // A failure after some blocks keeps them (2.5.0): the second batch
        // ignores the numbering twice, so the page ends with the first batch's
        // blocks, the rest missing and the failure kept.
        do {
            let texts = (1 ... 32).map { "第\($0)句" }
            let first = (1 ... 30).map { "[\($0)] 句\($0)" }.joined(separator: "\n")
            let script = Script([
                MangaPageBatchAnswer(text: first), MangaPageBatchAnswer(text: "甲乙"), MangaPageBatchAnswer(text: "乙甲"),
            ], piece: 40)
            let result = await run(page(texts), script, partials: Partials())
            let outcome = try? result.get()
            expect(outcome?.translations.count == 30 && outcome?.missing == [31, 32] && outcome?.requestCount == 3,
                   "runner keeps the first batch: \(result)")
            expect(outcome?.failure as? MangaPageTranslationError == .formatMismatch,
                   "runner keeps the second batch's failure: \(String(describing: outcome?.failure))")
        }
        // A cut answer's follow-up refused for a used-up balance: the blocks of
        // the cut answer stay; nothing more is sent.
        do {
            let limit = AIProviderLimitError(statusCode: 429, code: "insufficient_quota")
            let script = Script([MangaPageBatchAnswer(text: "[1] 甲\n[2] 乙\n[3] 丙", cutShort: true)], then: limit)
            let outcome = try? await run(page(["あ", "い", "う", "え"]), script, partials: Partials()).get()
            expect(outcome?.translations == [1: "甲", 2: "乙"] && outcome?.missing == [3, 4] && outcome?.requestCount == 2,
                   "runner keeps a cut answer's blocks: \(String(describing: outcome))")
            expect(outcome?.failure as? AIProviderLimitError == limit, "runner keeps the refusal \(String(describing: outcome?.failure))")
            expect(script.requests.count == 2, "runner sends nothing after the refusal")
        }
        // The third of three batches fails: the first two are kept, in order.
        do {
            let texts = (1 ... 61).map { "第\($0)句" }
            let first = (1 ... 30).map { "[\($0)] 句\($0)" }.joined(separator: "\n")
            let second = (1 ... 30).map { "[\($0)] 句\($0 + 30)" }.joined(separator: "\n")
            let script = Script([MangaPageBatchAnswer(text: first), MangaPageBatchAnswer(text: second)], piece: 60,
                                then: ServiceError.authenticationFailed)
            let outcome = try? await run(page(texts), script, partials: Partials()).get()
            expect(outcome?.translations.count == 60 && outcome?.translations[60] == "句60" && outcome?.missing == [61],
                   "runner keeps two batches: \(String(describing: outcome?.missing))")
            expect(outcome?.failure as? ServiceError == .authenticationFailed, "runner third batch failure")
        }
        // Everything went through: no failure.
        do {
            let outcome = try? await run(page(["あ"]), Script([MangaPageBatchAnswer(text: "[1] 甲")]), partials: Partials()).get()
            expect(outcome != nil && outcome?.failure == nil, "runner success has no failure")
            let result = outcome?.result(providerIdentifier: "p", providerVersion: "v")
            expect(result?.failure == nil && result?.translations == [1: "甲"], "result of a success")
            let failed = MangaPageTranslationOutcome(translations: [1: "甲"], missing: [2], requestCount: 2,
                                                     failure: ServiceError.temporarilyUnavailable)
            expect(failed.result(providerIdentifier: "p", providerVersion: "v").failure as? ServiceError == .temporarilyUnavailable,
                   "result carries the failure")
            expect(failed != MangaPageTranslationOutcome(translations: [1: "甲"], missing: [2], requestCount: 2),
                   "a failure makes another outcome")
        }
        // The confirmation's numbers.
        do {
            let input = page((1 ... 32).map { _ in "あい" } + ["  "])
            let whole = MangaPageTranslationProtocol.plan(for: input, mode: .wholePage)
            expect(whole == MangaPageTranslationPlan(mode: .wholePage, requestCount: 2, blockCount: 32, characterCount: 64),
                   "plan whole page \(whole)")
            let perBlock = MangaPageTranslationProtocol.plan(for: input, mode: .perBlock)
            expect(perBlock.requestCount == 32, "plan per block \(perBlock)")
        }
    }

    static func isError<E: Error & Equatable>(_ result: Result<MangaPageTranslationOutcome, any Error>, _ wanted: E) -> Bool {
        guard case let .failure(error) = result else { return false }
        return (error as? E) == wanted
    }

    // MARK: Per block

    final class Calls: @unchecked Sendable {
        private let lock = NSLock()
        private var items: [(MangaPageTextBlock, String)] = []
        func add(_ block: MangaPageTextBlock, _ context: String) { lock.withLock { items.append((block, context)) } }
        var all: [(MangaPageTextBlock, String)] { lock.withLock { items } }
    }

    static func perBlockTests() async {
        let input = page(["おい、\n待てよ！", "なんだよ", "  ", "その夜"])
        // Each block with the whole page as context; a passing failure leaves one block out.
        do {
            let calls = Calls()
            let partials = Partials()
            let outcome = try await MangaPagePerBlockTranslator.run(input, onPartial: { await partials.add($0) }) { block, context in
                calls.add(block, context)
                if block.number == 2 { throw ServiceError.temporarilyUnavailable }
                return " 译\(block.number)\n"
            }
            expect(outcome.translations == [1: "译1", 4: "译4"] && outcome.missing == [2, 3] && outcome.requestCount == 3,
                   "per block outcome \(outcome)")
            expect(outcome.failure as? ServiceError == .temporarilyUnavailable, "per block keeps the passing failure")
            expect(calls.all.map(\.1) == Array(repeating: "おい、待てよ！\nなんだよ\nその夜", count: 3), "per block context")
            let handed = await partials.items
            expect(handed.map(\.number) == [1, 4], "per block hand-on")
        } catch {
            fail("per block threw \(error)")
        }
        // A failure that stops continuous translation ends the page at once.
        do {
            let calls = Calls()
            _ = try await MangaPagePerBlockTranslator.run(input, onPartial: nil) { block, context in
                calls.add(block, context)
                throw ServiceError.authenticationFailed
            }
            fail("per block should stop at an authentication failure")
        } catch {
            expect(error as? ServiceError == .authenticationFailed, "per block stop error \(error)")
        }
        // A stop after a block was translated (2.5.0): that block is kept,
        // nothing more is sent, and the stop is the failure.
        do {
            let calls = Calls()
            let limit = AIProviderLimitError(statusCode: 402, code: nil)
            let outcome = try await MangaPagePerBlockTranslator.run(input, onPartial: nil) { block, context in
                calls.add(block, context)
                if block.number == 1 { return "译1" }
                throw limit
            }
            expect(outcome.translations == [1: "译1"] && outcome.missing == [2, 3, 4] && outcome.requestCount == 2,
                   "per block stop keeps what was done \(outcome)")
            expect(outcome.failure as? AIProviderLimitError == limit, "per block stop failure")
            expect(calls.all.count == 2, "per block sends nothing after a stop")
        } catch {
            fail("per block stop after a block threw \(error)")
        }
        // Everything translated: no failure.
        do {
            let outcome = try await MangaPagePerBlockTranslator.run(input, onPartial: nil) { block, _ in "译\(block.number)" }
            expect(outcome.failure == nil && outcome.missing == [3], "per block success has no failure")
        } catch {
            fail("per block success threw \(error)")
        }
        // Every block failing passes the last failure on.
        do {
            _ = try await MangaPagePerBlockTranslator.run(input, onPartial: nil) { _, _ in throw ServiceError.resultNotFound }
            fail("per block should fail when nothing was translated")
        } catch {
            expect(error as? ServiceError == .resultNotFound, "per block all failed \(error)")
        }
    }

    static func policyTests() {
        let stops: [any Error] = [ServiceError.planUsageLimitReached, ServiceError.planSignInRequired,
                                  ServiceError.planRequestRejected("x"), ServiceError.authenticationFailed,
                                  ServiceError.invalidConfiguration, ServiceError.unsupportedLanguage,
                                  ServiceError.translationUnavailable, ServiceError.languageDownloadDeclined,
                                  AIProviderLimitError(statusCode: 429, code: nil)]
        let passes: [any Error] = [ServiceError.temporarilyUnavailable, ServiceError.resultNotFound,
                                   ServiceError.textTooLong, ServiceError.emptyText,
                                   MangaPageTranslationError.formatMismatch, MangaPageTranslationError.cutShort,
                                   CancellationError(), URLError(.timedOut)]
        for error in stops {
            expect(MangaPageTranslationPolicy.stopsContinuousTranslation(error), "policy stops at \(error)")
        }
        for error in passes {
            expect(!MangaPageTranslationPolicy.stopsContinuousTranslation(error), "policy goes on after \(error)")
        }
        struct ComicPageTranslationTimedOut: Error {}
        struct SomethingElse: Error {}
        let categories: [(any Error, String)] = [
            (ServiceError.authenticationFailed, "auth"), (ServiceError.planSignInRequired, "auth"),
            (ServiceError.planUsageLimitReached, "quota"), (AIProviderLimitError(statusCode: nil, code: "x"), "quota"),
            (ServiceError.invalidConfiguration, "config"), (ServiceError.planRequestRejected("HTTP 400 req_123"), "config"),
            (ServiceError.unsupportedLanguage, "language"), (ServiceError.languageDownloadDeclined, "language"),
            (ServiceError.translationUnavailable, "language"),
            (ServiceError.temporarilyUnavailable, "unavailable"), (ServiceError.resultNotFound, "unavailable"),
            (ServiceError.emptyText, "other"), (ServiceError.textTooLong, "other"), (ServiceError.voiceUnavailable, "other"),
            (MangaPageTranslationError.formatMismatch, "format"), (MangaPageTranslationError.cutShort, "format"),
            (URLError(.timedOut), "timeout"), (URLError(.notConnectedToInternet), "network"),
            (URLError(.networkConnectionLost), "network"),
            (NSError(domain: NSURLErrorDomain, code: NSURLErrorTimedOut), "timeout"),
            (NSError(domain: NSURLErrorDomain, code: NSURLErrorCannotFindHost), "network"),
            (ComicPageTranslationTimedOut(), "timeout"),
            (CancellationError(), "other"), (SomethingElse(), "other"),
        ]
        for (error, category) in categories {
            let got = MangaPageTranslationPolicy.failureCategory(error)
            expect(got == category, "category of \(error): \(got), wanted \(category)")
        }
        // The same failure twice is the same category, whatever its text says.
        expect(MangaPageTranslationPolicy.failureCategory(ServiceError.planRequestRejected("HTTP 400 at 10:01"))
               == MangaPageTranslationPolicy.failureCategory(ServiceError.planRequestRejected("HTTP 403 at 10:02")),
               "category ignores the text")

        // The code a refused request's body names.
        let bodies: [(String, String?)] = [
            (#"{"error":{"message":"m","type":"insufficient_quota","param":null,"code":"insufficient_quota"}}"#, "insufficient_quota"),
            (#"{"error":{"message":"Insufficient Balance","type":"unknown_error","code":"invalid_request_error"}}"#, "invalid_request_error"),
            (#"{"type":"error","error":{"type":"rate_limit_error","message":"m"}}"#, "rate_limit_error"),
            (#"{"error":{"code":429,"message":"m","status":"RESOURCE_EXHAUSTED"}}"#, "RESOURCE_EXHAUSTED"),
            (#"{"error":{"code":"","type":"","message":"m"}}"#, nil),
            (#"{"code":"billing_not_active","message":"m"}"#, "billing_not_active"),
            (#"{"error":"Too many requests"}"#, nil),
            (#"{"detail":"x"}"#, nil),
            ("<html>502 Bad Gateway</html>", nil),
            ("", nil),
        ]
        for (body, code) in bodies {
            let got = AIProviderFailureKind.errorCode(fromBody: Data(body.utf8))
            expect(got == code, "body code of \(body): \(got ?? "nil")")
        }
        let rejected = Data(#"[{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"Thinking level MINIMAL unsupported, Bearer private_echo"}}]"#.utf8)
        let detail = AIProviderFailureKind.error(statusCode: 400, body: rejected)
        expect(AIProviderFailureKind.errorCode(fromBody: rejected) == "INVALID_ARGUMENT", "array refusal")
        expect(detail.localizedDescription.contains("MINIMAL") && !detail.localizedDescription.contains("private_echo"), "redacted reason")
        expect(MangaPageTranslationPolicy.failureCategory(detail) == "config", "reason retains classification")
        // A refused request becomes the error its kind says.
        expect(AIProviderFailureKind.error(statusCode: 401, body: Data()) as? ServiceError == .authenticationFailed, "401 error")
        expect(AIProviderFailureKind.error(statusCode: 404, body: Data()) as? ServiceError == .invalidConfiguration, "404 error")
        expect(AIProviderFailureKind.error(statusCode: 503, body: Data()) as? ServiceError == .temporarilyUnavailable, "503 error")
        expect(AIProviderFailureKind.error(statusCode: 402, body: Data()) as? AIProviderLimitError
               == AIProviderLimitError(statusCode: 402, code: nil), "402 error")
        expect(AIProviderFailureKind.error(statusCode: 400, body: Data(#"{"error":{"code":"insufficient_quota"}}"#.utf8))
               as? AIProviderLimitError == AIProviderLimitError(statusCode: 400, code: "insufficient_quota"), "400 quota error")
        expect(AIProviderLimitError(statusCode: 429, code: nil).errorDescription?.contains("上限") == true, "limit message")
    }

    // MARK: Provider refusals

    static func checkProviderFailure(_ item: [String: Any]) {
        let name = item["name"] as! String
        let status = item["status"] as? Int
        let code = item["code"] as? String
        let kind = AIProviderFailureKind.classify(statusCode: status, code: code)
        expect(kind.rawValue == item["kind"] as! String, "\(name): kind \(kind.rawValue)")
        let error = AIProviderFailureKind.error(statusCode: status, code: code)
        let category = MangaPageTranslationPolicy.failureCategory(error)
        expect(category == item["category"] as! String, "\(name): category \(category)")
        let stops = MangaPageTranslationPolicy.stopsContinuousTranslation(error)
        expect(stops == item["stops"] as! Bool, "\(name): stops \(stops)")
    }
}
