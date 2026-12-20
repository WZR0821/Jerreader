import Foundation
import Observation

// 2.10.0 (R3 batch 3b): 原文点词对照 of one translation card. Wires the prebuilt
// pieces (`TapWordService` for the unit under the finger, `JerreaderWordAlignmentDecision`,
// the per-card `JerreaderWordAlignmentCard` with its 250 ms debounce and cache,
// `AlignmentAIPort` for the one request, the dictionary fallback) to the card's
// two text areas. One controller per card; the book model keeps them by the
// card's cache key, so closing and reopening a card sends nothing again.

@MainActor
@Observable
final class TapWordAlignmentController {
    /// What the controller needs to know about its card.
    struct Card: Equatable {
        var source: String
        var translation: String
        var sourceLanguage: TapWordLanguage
        /// The translation came from a model; any other translation uses the dictionary alone.
        var translationIsAI: Bool
    }

    private(set) var card: Card
    /// The tapped unit in the 原文 (UTF-16), highlighted at once.
    private(set) var sourceRange: JerreaderUTF16Range?
    /// The corresponding words of the translation.
    private(set) var translationRanges: [JerreaderUTF16Range] = []
    /// The small spinner at the top right of the translation area.
    private(set) var isWaiting = false
    /// 这个词在译文里没有单独对应, shown once per card.
    private(set) var noCorrespondenceHint: String?
    /// For the UI test's diagnostic element.
    private(set) var requestCount = 0
    private(set) var lastUserMessage = ""
    private(set) var lastSource = ""
    /// 修订 of the 原文 area: taps do nothing.
    var isRevisionState = false {
        didSet { if isRevisionState && !oldValue { tapEmpty() } }
    }
    @ObservationIgnored private var generation = 0

    @ObservationIgnored private var state: JerreaderWordAlignmentCard
    @ObservationIgnored private let ai: AlignmentAIPort?
    private let tokensToday: () -> Int
    private let dailyCap: () -> Int
    private let nowMs: () -> Int
    private let unitProvider: @Sendable (String, TapWordLanguage, Int) -> TapWordUnit?
    private let glossProvider: (String, TapWordLanguage) async -> String?
    @ObservationIgnored private var timer: Task<Void, Never>?
    @ObservationIgnored private var tapSequence = 0
    @ObservationIgnored private var activeRange: JerreaderUTF16Range?

    init(
        card: Card,
        ai: AlignmentAIPort?,
        tokensToday: @escaping () -> Int = { 0 },
        dailyCap: @escaping () -> Int = { 0 },
        nowMs: @escaping () -> Int = { Int(DispatchTime.now().uptimeNanoseconds / 1_000_000) },
        unitProvider: @escaping @Sendable (String, TapWordLanguage, Int) -> TapWordUnit? = { text, language, offset in
            TapWordService.shared.unitAt(text: text, language: language, utf16Offset: offset)
        },
        glossProvider: @escaping (String, TapWordLanguage) async -> String? = TapWordAlignmentController.dictionaryGloss
    ) {
        self.card = card
        self.state = JerreaderWordAlignmentCard(translation: card.translation)
        self.ai = ai
        self.tokensToday = tokensToday
        self.dailyCap = dailyCap
        self.nowMs = nowMs
        self.unitProvider = unitProvider
        self.glossProvider = glossProvider
    }

    /// The same card again (the text changed under it): start over.
    func reset(card: Card) {
        guard card != self.card else { return }
        timer?.cancel()
        tapSequence += 1
        generation += 1
        self.card = card
        state = JerreaderWordAlignmentCard(translation: card.translation)
        clearSelection()
    }

    // MARK: entry points

    /// A tap in the 原文 area at a UTF-16 offset; nil or a miss of the text taps empty space.
    func tapSource(utf16Offset: Int?) {
        guard !isRevisionState else { return }
        guard let offset = utf16Offset, offset >= 0, offset < card.source.utf16.count else {
            tapEmpty()
            return
        }
        tapSequence += 1
        let sequence = tapSequence
        let source = card.source, language = card.sourceLanguage, provider = unitProvider
        Task { @MainActor [weak self] in
            // The table may still be building: a wait of at most 1.5 s, off the main thread.
            let unit = await Task.detached { provider(source, language, offset) }.value
            guard let self, sequence == self.tapSequence else { return }
            self.handle(unit: unit, kind: .tap)
        }
    }

    func tapEmpty() {
        tapSequence += 1
        timer?.cancel()
        _ = state.tapEmpty(atMs: nowMs())
        clearSelection()
    }

    /// 对照 from the long-press menu: the selected words are a content request, whatever they are.
    func compare(selection range: NSRange) {
        guard !isRevisionState, range.length > 0, range.location >= 0,
              range.location <= card.source.utf16.count - range.length else { return }
        tapSequence += 1
        handle(unit: TapWordUnit(start: range.location, end: range.location + range.length, isFunction: false), kind: .selection)
    }

    // MARK: flow

    private func handle(unit: TapWordUnit?, kind: JerreaderTapKind) {
        let decision = JerreaderWordAlignmentDecision.decide(
            isRevisionState: isRevisionState, hasUnit: unit != nil, isFunctionWord: unit?.isFunction ?? false,
            kind: kind, translationIsAI: card.translationIsAI && (ai?.isAvailable ?? false)
        )
        if decision.ignoresTap { return }
        guard let unit, decision.highlightsSource else { tapEmpty(); return }
        let range = JerreaderUTF16Range(unit.start, unit.end)
        timer?.cancel()
        let now = nowMs()
        if decision.showsNoCorrespondenceLine {
            if sourceRange == range { tapEmpty(); return }
            // A function word: highlight it, say there is nothing, send nothing.
            _ = state.tapEmpty(atMs: now)
            sourceRange = range
            activeRange = nil
            translationRanges = []
            isWaiting = false
            noCorrespondenceHint = state.takeNoCorrespondenceHint() ? JerreaderWordAlignment.noCorrespondenceHint : nil
            return
        }
        noCorrespondenceHint = nil
        let due = state.tap(range, atMs: now)
        _ = due
        if state.selection == nil {
            clearSelection()
            return
        }
        sourceRange = range
        activeRange = range
        if unit.isFallback {
            // The word tables were not ready in time: highlight only, nothing is sent.
            drop(range)
            isWaiting = false
            translationRanges = []
            return
        }
        if let cached = state.cached(range) {
            show(cached, for: range)
            return
        }
        if !card.translationIsAI || decision.usesFallback || !mayAsk() {
            drop(range)
            requestGloss(range)
            return
        }
        isWaiting = true
        translationRanges = []
        timer = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(JerreaderWordAlignment.debounceMs) * 1_000_000)
            guard !Task.isCancelled else { return }
            self?.fire()
        }
    }

    private func mayAsk() -> Bool {
        !JerreaderWordAlignmentCapGate.holds(tokensToday: tokensToday(), cap: dailyCap())
    }

    /// Takes the card's pending request off its books (the answer came from the dictionary instead).
    private func drop(_ range: JerreaderUTF16Range) {
        _ = state.advance(toMs: Int.max)
        state.requestFailed(range: range)
    }

    private func fire() {
        for request in state.advance(toMs: nowMs() + JerreaderWordAlignment.debounceMs) {
            send(request.range)
        }
    }

    private func send(_ range: JerreaderUTF16Range) {
        guard let ai, let user = JerreaderWordAlignmentPrompt.user(
            translation: card.translation, source: card.source, start: range.start, end: range.end
        ) else {
            state.requestFailed(range: range)
            requestGloss(range)
            return
        }
        requestCount += 1
        lastUserMessage = user
        lastSource = card.source
        let issued = generation
        Task { @MainActor [weak self] in
            let reply = await ai.run(
                system: JerreaderWordAlignmentPrompt.system, user: user,
                maxOutputTokens: JerreaderWordAlignment.maxOutputTokens, temperature: JerreaderWordAlignment.temperature
            )
            guard let self, issued == self.generation else { return }
            if let reply {
                _ = self.state.receive(range: range, reply: reply, atMs: self.nowMs())
                if self.activeRange == range, let result = self.state.cached(range) { self.show(result, for: range) }
            } else {
                self.state.requestFailed(range: range)
                await self.answerFromDictionary(range)
            }
        }
    }

    private func requestGloss(_ range: JerreaderUTF16Range) {
        let issued = generation
        Task { @MainActor [weak self] in
            guard let self, self.generation == issued else { return }
            await self.answerFromDictionary(range)
        }
    }

    private func answerFromDictionary(_ range: JerreaderUTF16Range) async {
        let issued = generation
        let u = Array(card.source.utf16)
        guard range.start >= 0, range.start < range.end, range.end <= u.count else { return }
        let surface = String(decoding: u[range.start ..< range.end], as: UTF16.self)
        let gloss = await glossProvider(surface, card.sourceLanguage)
        guard issued == generation else { return }
        var result = JerreaderAlignmentResult.none
        if let gloss {
            let match = JerreaderWordAlignmentFallback.match(
                entryZh: gloss, language: card.sourceLanguage.rawValue, translation: card.translation,
                sourceLength: u.count, tapStart: range.start, tapEnd: range.end
            )
            if let found = match.range { result = JerreaderAlignmentResult(correspondence: true, ranges: [found]) }
        }
        _ = state.receive(range: range, result: result, atMs: nowMs())
        if activeRange == range { show(result, for: range) }
    }

    private func show(_ result: JerreaderAlignmentResult, for range: JerreaderUTF16Range) {
        isWaiting = false
        translationRanges = result.ranges
        if !result.correspondence {
            noCorrespondenceHint = state.takeNoCorrespondenceHint() ? JerreaderWordAlignment.noCorrespondenceHint : nil
        }
    }

    private func clearSelection() {
        sourceRange = nil
        activeRange = nil
        translationRanges = []
        noCorrespondenceHint = nil
        isWaiting = false
    }

    // MARK: dictionary

    /// The first entry's gloss of the unit, from the bundled dictionaries (ja: the Chinese gloss; en: ECDICT).
    static func dictionaryGloss(_ surface: String, _ language: TapWordLanguage) async -> String? {
        switch language {
        case .ja:
            guard let entry = await BundledDictionaryStore.shared.japanese(surface) else { return nil }
            return entry.definitions.joined(separator: "；")
        case .en:
            guard let entry = await BundledDictionaryStore.shared.english(surface) else { return nil }
            return entry.definitions.joined(separator: "\n")
        case .zh:
            return nil
        }
    }

    /// Diagnostic line for the UI test: "ranges=…;requests=N;sent=…".
    var diagnostic: String {
        let ranges = translationRanges.map { "\($0.start)-\($0.end)" }.joined(separator: ",")
        let tapped = sourceRange.map { "\($0.start)-\($0.end)" } ?? "-"
        return "source=\(tapped);translation=\(ranges);requests=\(requestCount);waiting=\(isWaiting ? 1 : 0);hint=\(noCorrespondenceHint == nil ? 0 : 1);sent=\(lastUserMessage)"
    }
}

/// The day's cap seen by a tap-for-correspondence request.
enum JerreaderWordAlignmentCapGate {
    static func holds(tokensToday: Int, cap: Int) -> Bool {
        LearningUsageCap.holdsTapAlignment(tokensToday: tokensToday, cap: cap)
    }
}
