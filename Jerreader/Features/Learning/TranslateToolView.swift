import CoreFoundation
import CoreText
import SwiftData
import SwiftUI
import UIKit
@preconcurrency import Translation

enum StandaloneTranslationMode: String, CaseIterable, Identifiable, Sendable {
    case word
    case sentence

    var id: Self { self }

    var title: String {
        switch self {
        case .word: return "词语"
        case .sentence: return "句子"
        }
    }

    var symbol: String {
        switch self {
        case .word: return "textformat.abc"
        case .sentence: return "text.alignleft"
        }
    }

    var placeholder: String {
        switch self {
        case .word: return "输入一个词或短语"
        case .sentence: return "输入或粘贴要翻译的句子"
        }
    }

    var maximumCharacterCount: Int {
        switch self {
        case .word: return 80
        case .sentence: return 2_000
        }
    }

    /// Word mode asks an AI provider for a dictionary-style equivalent rather
    /// than letting it add explanations. Sentence mode respects the prompt the
    /// user configured in Settings.
    func translationPrompt(fallback: String) -> String {
        switch self {
        case .word:
            return """
            你是一部精确的中英日词典。把选中的 {source_language} 词语翻译成最贴合语境的 {target_language} 词或短语。只输出译词，不要解释、例句、标题、引号或备选列表。
            """
        case .sentence:
            return fallback
        }
    }
}

struct StandaloneTranslationRequest: Equatable, Sendable {
    let id: UUID
    let text: String
    let sourceLanguage: LanguageCode
    let targetLanguage: LanguageCode
    let mode: StandaloneTranslationMode
}

enum StandaloneTranslationValidationError: LocalizedError, Equatable {
    case emptyText
    case textTooLong(maximum: Int)
    case languageNotDetected
    case sameLanguage

    var errorDescription: String? {
        switch self {
        case .emptyText:
            return "请输入需要翻译的文字。"
        case let .textTooLong(maximum):
            return "当前模式一次最多翻译 \(maximum) 个字符。"
        case .languageNotDetected:
            return "无法自动识别原文语言，请手动选择中文、英语或日语。"
        case .sameLanguage:
            return "原文和译文不能选择相同的语言。"
        }
    }
}

enum StandaloneTranslationRequestPolicy {
    static func makeRequest(
        text: String,
        sourceChoice: TranslationSourceLanguageChoice,
        targetLanguage: LanguageCode,
        mode: StandaloneTranslationMode,
        id: UUID = UUID()
    ) throws -> StandaloneTranslationRequest {
        let normalized = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty else {
            throw StandaloneTranslationValidationError.emptyText
        }
        guard normalized.count <= mode.maximumCharacterCount else {
            throw StandaloneTranslationValidationError.textTooLong(
                maximum: mode.maximumCharacterCount
            )
        }
        guard let sourceLanguage = sourceChoice.languageCode
                ?? ReaderLanguageDetector.detect(
                    text: normalized,
                    bookLanguage: nil
                )
        else {
            throw StandaloneTranslationValidationError.languageNotDetected
        }
        guard sourceLanguage != targetLanguage else {
            throw StandaloneTranslationValidationError.sameLanguage
        }
        return StandaloneTranslationRequest(
            id: id,
            text: normalized,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage,
            mode: mode
        )
    }
}

enum StandaloneLexicalLookupPolicy {
    static func supports(_ request: StandaloneTranslationRequest) -> Bool {
        request.mode == .word
            && (request.sourceLanguage == .japanese
                || request.sourceLanguage == .english)
    }
}

struct JapaneseRubySegment: Equatable, Sendable {
    let text: String
    let reading: String?
}

/// Builds Japanese ruby locally. No translated text is sent to another
/// service just to obtain readings, and the base string is never rewritten.
enum JapaneseFuriganaFormatter {
    static func segments(for text: String) -> [JapaneseRubySegment] {
        guard !text.isEmpty else { return [] }

        let source = text as CFString
        let fullRange = CFRange(location: 0, length: CFStringGetLength(source))
        guard let tokenizer = CFStringTokenizerCreate(
            kCFAllocatorDefault,
            source,
            fullRange,
            kCFStringTokenizerUnitWordBoundary,
            Locale(identifier: "ja_JP") as CFLocale
        ) else {
            return [JapaneseRubySegment(text: text, reading: nil)]
        }

        let sourceNSString = text as NSString
        var result: [JapaneseRubySegment] = []
        var cursor = 0
        var tokenType = CFStringTokenizerGoToTokenAtIndex(tokenizer, 0)

        while !tokenType.isEmpty {
            let tokenRange = CFStringTokenizerGetCurrentTokenRange(tokenizer)
            guard tokenRange.location != kCFNotFound,
                  tokenRange.length > 0
            else {
                tokenType = CFStringTokenizerAdvanceToNextToken(tokenizer)
                continue
            }

            if tokenRange.location > cursor {
                appendPlain(
                    sourceNSString.substring(
                        with: NSRange(
                            location: cursor,
                            length: tokenRange.location - cursor
                        )
                    ),
                    to: &result
                )
            }

            let token = sourceNSString.substring(
                with: NSRange(
                    location: tokenRange.location,
                    length: tokenRange.length
                )
            )
            if containsKanji(token),
               let latin = CFStringTokenizerCopyCurrentTokenAttribute(
                    tokenizer,
                    kCFStringTokenizerAttributeLatinTranscription
               ) as? String,
               let reading = hiraganaReading(from: latin),
               !reading.isEmpty
            {
                result.append(contentsOf: rubySegments(for: token, reading: reading))
            } else {
                appendPlain(token, to: &result)
            }

            cursor = tokenRange.location + tokenRange.length
            tokenType = CFStringTokenizerAdvanceToNextToken(tokenizer)
        }

        if cursor < sourceNSString.length {
            appendPlain(
                sourceNSString.substring(
                    with: NSRange(
                        location: cursor,
                        length: sourceNSString.length - cursor
                    )
                ),
                to: &result
            )
        }

        return result.isEmpty
            ? [JapaneseRubySegment(text: text, reading: nil)]
            : result
    }

    private struct ScriptRun {
        let text: String
        let isKanji: Bool
    }

    private static func rubySegments(
        for token: String,
        reading: String
    ) -> [JapaneseRubySegment] {
        let runs = scriptRuns(in: token)
        guard runs.contains(where: \.isKanji) else {
            return [JapaneseRubySegment(text: token, reading: nil)]
        }
        if runs.allSatisfy(\.isKanji) {
            return [JapaneseRubySegment(text: token, reading: reading)]
        }

        var output: [JapaneseRubySegment] = []
        var remainingReading = reading
        var pendingKanji: String?

        for (index, run) in runs.enumerated() {
            if run.isKanji {
                if pendingKanji != nil {
                    return [JapaneseRubySegment(text: token, reading: reading)]
                }
                pendingKanji = run.text
                continue
            }

            let kana = normalizedKana(in: run.text)
            if let kanji = pendingKanji {
                let hasLaterKanji = runs
                    .dropFirst(index + 1)
                    .contains(where: \.isKanji)
                guard !kana.isEmpty,
                      let anchorRange = remainingReading.range(
                        of: kana,
                        options: hasLaterKanji ? [] : .backwards
                      )
                else {
                    return [JapaneseRubySegment(text: token, reading: reading)]
                }
                let kanjiReading = String(remainingReading[..<anchorRange.lowerBound])
                guard !kanjiReading.isEmpty else {
                    return [JapaneseRubySegment(text: token, reading: reading)]
                }
                output.append(JapaneseRubySegment(text: kanji, reading: kanjiReading))
                appendPlain(run.text, to: &output)
                remainingReading = String(remainingReading[anchorRange.upperBound...])
                pendingKanji = nil
            } else {
                appendPlain(run.text, to: &output)
                if !kana.isEmpty, remainingReading.hasPrefix(kana) {
                    remainingReading.removeFirst(kana.count)
                } else if kana.isEmpty, !remainingReading.isEmpty {
                    return [JapaneseRubySegment(text: token, reading: reading)]
                }
            }
        }

        if let pendingKanji {
            guard !remainingReading.isEmpty else {
                return [JapaneseRubySegment(text: token, reading: reading)]
            }
            output.append(
                JapaneseRubySegment(text: pendingKanji, reading: remainingReading)
            )
        }
        return output
    }

    private static func scriptRuns(in text: String) -> [ScriptRun] {
        var result: [ScriptRun] = []
        for character in text {
            let isKanji = character.unicodeScalars.contains(where: isKanjiScalar)
            if let last = result.last, last.isKanji == isKanji {
                result[result.count - 1] = ScriptRun(
                    text: last.text + String(character),
                    isKanji: isKanji
                )
            } else {
                result.append(ScriptRun(text: String(character), isKanji: isKanji))
            }
        }
        return result
    }

    private static func containsKanji(_ text: String) -> Bool {
        text.unicodeScalars.contains(where: isKanjiScalar)
    }

    private static func isKanjiScalar(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x3400 ... 0x4DBF,
             0x4E00 ... 0x9FFF,
             0xF900 ... 0xFAFF,
             0x20000 ... 0x2FA1F:
            return true
        default:
            return false
        }
    }

    private static func hiraganaReading(from latin: String) -> String? {
        latin
            .lowercased()
            .applyingTransform(.latinToHiragana, reverse: false)?
            .replacingOccurrences(of: " ", with: "")
    }

    private static func normalizedKana(in text: String) -> String {
        let hiragana = text.applyingTransform(
            .hiraganaToKatakana,
            reverse: true
        ) ?? text
        return String(
            hiragana.unicodeScalars.filter { scalar in
                (0x3040 ... 0x309F).contains(scalar.value)
            }
        )
    }

    private static func appendPlain(
        _ text: String,
        to segments: inout [JapaneseRubySegment]
    ) {
        guard !text.isEmpty else { return }
        if let last = segments.last, last.reading == nil {
            segments[segments.count - 1] = JapaneseRubySegment(
                text: last.text + text,
                reading: nil
            )
        } else {
            segments.append(JapaneseRubySegment(text: text, reading: nil))
        }
    }
}

/// A free-form Chinese, English and Japanese translator. It deliberately owns
/// its direction, mode and provider choices so experimenting here does not
/// silently change the reader's translation settings.
struct TranslationToolDraft {
    var sourceChoice: TranslationSourceLanguageChoice
    var targetLanguage: LanguageCode
    var mode: StandaloneTranslationMode = .sentence
    var provider: TranslationProviderChoice
    var inputText = ""

    @MainActor init(settings: TranslationSettingsStore) {
        sourceChoice = settings.sourceLanguageChoice
        targetLanguage = settings.targetLanguage
        provider = settings.provider
    }
}

struct TranslateToolView: View {
    @AppStorage(ReaderInterfaceDefaults.japaneseFuriganaKey)
    private var japaneseFuriganaEnabled = false
    @Environment(\.modelContext) private var modelContext
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Query private var lookupRecords: [WordLookupRecord]
    @ObservedObject var translationSettings: TranslationSettingsStore

    @Binding private var sourceChoice: TranslationSourceLanguageChoice
    @Binding private var targetLanguage: LanguageCode
    @Binding private var mode: StandaloneTranslationMode
    @Binding private var provider: TranslationProviderChoice
    @Binding private var inputText: String
    @State private var result: TranslationResult?
    @State private var errorMessage: String?
    @State private var isTranslating = false
    @State private var translateTask: Task<Void, Never>?
    @State private var appleConfiguration: TranslationSession.Configuration?
    @State private var pendingAppleRequest: StandaloneTranslationRequest?
    @State private var activeRequestID: UUID?
    @State private var translationWatchdog = StandaloneTranslationWatchdog()
    @State private var didCopy = false
    @State private var didSaveFavorite = false
    @State private var wordLookupResultID: UUID?
    @State private var wordLookupRequestID: UUID?
    @State private var wordLookupTask: Task<Void, Never>?
    @State private var wordLookupWatchdog = StandaloneTranslationWatchdog(timing: .init(network: .seconds(15)))
    @State private var wordLookupRetryRequest: StandaloneTranslationRequest?
    @State private var isLookingUpWord = false
    @State private var wordLookupErrorMessage: String?
    @State private var referenceDictionaryTerm: ReferenceDictionaryTerm?
    @State private var learningAlert: LearningAlert?
    @State private var addedToVocabulary = false
    @State private var analysis: String?
    @State private var isAnalyzing = false
    @State private var analysisTask: Task<Void, Never>?
    @State private var analysisRequestID: UUID?
    @State private var analysisWatchdog = StandaloneTranslationWatchdog(timing: .init(network: .seconds(70)))
    /// Held by the page, not the button: the card is rebuilt when an iPad
    /// turns, and the editor must stay open.
    @State private var grammarDraft: GrammarNoteDraft?
    /// How far the swap arrows have turned, in degrees.
    @State private var swapTurn: Double = 0
    @State private var leaf = ""
    @State private var sweep = 1.0
    @State private var outputVisible = true
    @State private var receipt = 0
    @Environment(\.phoneDockInset) private var dockInset
    private var storeLook = StoreAppearance()
    @FocusState private var isInputFocused: Bool

    private let lexicalLookupService: any LexicalLookupService

    static let standaloneBookID = UUID(
        uuidString: "00000000-0000-0000-0000-00000000A17E"
    ) ?? UUID()

    init(
        translationSettings: TranslationSettingsStore,
        draft: Binding<TranslationToolDraft>,
        lexicalLookupService: any LexicalLookupService =
            OfflineFirstLexicalLookupService()
    ) {
        self.translationSettings = translationSettings
        self.lexicalLookupService = lexicalLookupService
        _sourceChoice = draft.sourceChoice
        _targetLanguage = draft.targetLanguage
        _provider = draft.provider
        _mode = draft.mode
        _inputText = draft.inputText
    }

    private var trimmedInput: String {
        inputText.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var canTranslate: Bool {
        !trimmedInput.isEmpty
            && !isTranslating
            && trimmedInput.count <= mode.maximumCharacterCount
    }

    private var wordLookupResult: WordLookupRecord? {
        guard let wordLookupResultID else { return nil }
        return lookupRecords.first { $0.id == wordLookupResultID }
    }

    /// The page fills the room between the section bar and the tab bar
    /// exactly: the translator card takes whatever height is left over, and a
    /// long result or dictionary entry scrolls inside the card, so the page
    /// itself never moves. With the keyboard up, large text or a short screen
    /// it scrolls as usual.
    var body: some View {
        OneScreenPage(identifier: "standalone-translation-page") { room in
            FillStack {
                modeAndProviderBar
                translatorCard(wide: room.width >= 720 && !dynamicTypeSize.isAccessibilitySize)
                    .padding(.top, 12)
                    .stretch(.infinity)
                    .squeezes()
                if let errorMessage {
                    errorCard(errorMessage)
                        .padding(.top, 12)
                }
                // Keeps both its lines; the card above gives up the height.
                providerHelp
                    .padding(.top, 12)
            }
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.top, 12)
            .padding(.bottom, 16 + dockInset)
            .frame(maxWidth: 1040)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .translationTask(appleConfiguration) { session in
            await performAppleTranslation(
                using: AppleTranslationService(session: session)
            )
        }
        .sheet(item: $referenceDictionaryTerm) { item in
            SystemDictionaryView(term: item.term)
                .presentationSizing(.page)
        }
        .sheet(item: $grammarDraft) { GrammarNoteEditor(draft: $0) }
        .alert(item: $learningAlert) { item in
            Alert(
                title: Text(item.title),
                message: Text(item.message),
                dismissButton: .default(Text("好"))
            )
        }
        .onChange(of: mode) { cancelTranslation(clearResult: true) }
        .onChange(of: provider) { clearStaleOutput() }
        .onChange(of: inputText) { clearStaleOutput() }
        .onChange(of: sourceChoice) { clearStaleOutput() }
        .onChange(of: targetLanguage) { clearStaleOutput() }
        .onDisappear {
            isInputFocused = false
            cancelTranslation(clearResult: false)
            cancelWordLookup(clearResult: false)
        }
    }

    private var modeAndProviderBar: some View {
        VStack(alignment: .leading, spacing: 8) {
            Picker("翻译模式", selection: $mode) {
                ForEach(StandaloneTranslationMode.allCases) { option in
                    Label(option.title, systemImage: option.symbol)
                        .tag(option)
                }
            }
            .pickerStyle(.segmented)
            .frame(maxWidth: .infinity, minHeight: 44)
            .accessibilityIdentifier("standalone-translation-mode")

            Menu {
                ForEach(TranslationProviderChoice.allCases) { choice in
                    Button {
                        provider = choice
                    } label: {
                        if provider == choice {
                            Label(choice.title, systemImage: "checkmark")
                        } else {
                            Text(choice.title)
                        }
                    }
                }
            } label: {
                HStack(spacing: 6) {
                    Label("服务", systemImage: providerSymbol)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(JerreaderTheme.text)
                    Spacer(minLength: 8)
                    Text(provider.shortTitle)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(JerreaderTheme.text)
                        .lineLimit(1)
                    JerreaderSymbol(name: "chevron.down", size: 13)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                }
                .padding(.horizontal, 16)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .background(
                    JerreaderTheme.mutedSurface,
                    in: RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous)
                )
                .contentShape(RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous))
            }
            .buttonStyle(.plain)
            .accessibilityLabel("翻译服务：\(provider.title)")
            .accessibilityIdentifier("standalone-translation-provider")
        }
    }

    /// The language bar, the input and the result are three paper cards, 8
    /// points apart. Spare height goes mostly to the result: the input grows
    /// a little, the output takes the rest. When height is short, the output
    /// gives way.
    private func sourcePaper(wide: Bool) -> some View {
        let r = storeLook.palette.radii
        let shape = UnevenRoundedRectangle(topLeadingRadius: r.translateOuter,
            bottomLeadingRadius: wide ? r.translateOuter : r.translateInner,
            bottomTrailingRadius: r.translateInner, topTrailingRadius: wide ? r.translateInner : r.translateOuter)
        return sourceInput
            .foregroundStyle(JerreaderTheme.color(\.paperText))
            .background {
                ZStack {
                    JerreaderTheme.paper
                    if storeLook.scenes { StoreTexture(name: "paper").opacity(0.24) }
                }.clipShape(shape)
            }
            .overlay { shape.strokeBorder(JerreaderTheme.line, lineWidth: 0.7) }
            .overlay {
                if !reduceMotion {
                    GeometryReader { proxy in
                        LinearGradient(colors: [.clear, JerreaderTheme.accent.opacity(0.14), .clear],
                                       startPoint: .leading, endPoint: .trailing)
                            .frame(width: proxy.size.width * 0.38)
                            .offset(x: proxy.size.width * (1.38 * sweep - 0.38))
                    }.clipShape(shape).allowsHitTesting(false).accessibilityHidden(true)
                }
            }
    }

    private func glassPage(wide: Bool) -> some View {
        let r = storeLook.palette.radii
        let shape = UnevenRoundedRectangle(topLeadingRadius: r.translateInner,
            bottomLeadingRadius: wide ? r.translateInner : r.translateOuter, bottomTrailingRadius: r.translateOuter,
            topTrailingRadius: wide ? r.translateOuter : r.translateInner)
        return translationOutput.background(StorePanel(kind: .hero, radius: 0).clipShape(shape))
            .overlay {
                if !reduceMotion {
                    TranslationLeaf(degrees: swapTurn, text: leaf, wide: wide)
                        .allowsHitTesting(false).accessibilityHidden(true)
                }
            }
    }

    @ViewBuilder private func translatorCard(wide: Bool) -> some View {
        FillStack {
            languageBar
            if wide {
                HStack(spacing: -14) {
                    sourcePaper(wide: true).padding(.trailing, 14).frame(maxWidth: .infinity)
                        .background(JerreaderTheme.paper.padding(.leading, 24))
                    translationBar(vertical: true).padding(.vertical, 8).zIndex(1)
                    glassPage(wide: true).padding(.leading, 14).frame(maxWidth: .infinity)
                        .background(JerreaderTheme.paper.opacity(0.74).padding(.trailing, 24))
                }.padding(.top, 8).frame(minHeight: 310, maxHeight: .infinity).stretch(.infinity)
            } else {
                sourcePaper(wide: false).padding(.top, 6).stretch(110)
                translationBar(vertical: false).padding(.horizontal, 8)
                    .background {
                        VStack(spacing: 0) { JerreaderTheme.paper; JerreaderTheme.paper.opacity(0.74) }
                    }.zIndex(1)
                glassPage(wide: false).stretch(.infinity).squeezes()
            }
        }
        .task(id: receipt) {
            guard receipt > 0 && !reduceMotion && result != nil else { outputVisible = true; return }
            sweep = 0
            withAnimation(.easeInOut(duration: 0.46)) { sweep = 1 }
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled else { return }
            withAnimation(.easeOut(duration: 0.34)) { outputVisible = true }
        }
    }

    /// Shown under the result, inside the card's scrolling output.
    @ViewBuilder
    private var wordLookupContent: some View {
        if mode == .word, isLookingUpWord {
            HStack(spacing: 10) {
                ProgressView().controlSize(.small)
                Text("正在补充词典形、读音和释义…")
            }
                .font(.subheadline)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(14)
                .background(
                    JerreaderTheme.mutedSurface.opacity(0.72),
                    in: RoundedRectangle(cornerRadius: 14, style: .continuous)
                )
        } else if mode == .word, let wordLookupResult {
            VStack(alignment: .leading, spacing: 10) {
                Label("词典详情", systemImage: "character.book.closed")
                    .font(.headline)
                    .foregroundStyle(JerreaderTheme.accent)

                WordRecordCard(
                    record: wordLookupResult,
                    onSpeak: { speakWordRecord(wordLookupResult) },
                    onCopy: { copyWordRecord(wordLookupResult) },
                    onToggleFavorite: {
                        toggleWordFavorite(wordLookupResult)
                    }
                )

                Text("词典结果已自动记入历史；收藏后会保留在生词本。")
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.text)
                    .padding(.horizontal, 4)
            }
        } else if mode == .word, let wordLookupErrorMessage {
            VStack(alignment: .leading, spacing: 10) {
                Label(wordLookupErrorMessage, systemImage: "book.closed")
                    .font(.subheadline)
                    .foregroundStyle(JerreaderTheme.secondaryText)

                if let request = wordLookupRetryRequest {
                    Button("查询在线词典") { beginWordLookup(for: request, online: true) }
                        .font(.subheadline.weight(.semibold))
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("standalone-retry-dictionary")
                }

                if UIReferenceLibraryViewController.dictionaryHasDefinition(
                    forTerm: trimmedInput
                ) {
                    Button {
                        referenceDictionaryTerm = ReferenceDictionaryTerm(
                            term: trimmedInput
                        )
                    } label: {
                        Label("打开 iOS 系统词典", systemImage: "books.vertical")
                    }
                    .font(.subheadline.weight(.semibold))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(
                JerreaderTheme.mutedSurface.opacity(0.72),
                in: RoundedRectangle(cornerRadius: 14, style: .continuous)
            )
        }
    }

    private var languageBar: some View {
        HStack(spacing: 8) {
            languageMenu(
                title: sourceChoice.title,
                accessibilityLabel: "原文语言"
            ) {
                ForEach(TranslationSourceLanguageChoice.allCases) { choice in
                    Button {
                        sourceChoice = choice
                    } label: {
                        if sourceChoice == choice {
                            Label(choice.title, systemImage: "checkmark")
                        } else {
                            Text(choice.title)
                        }
                    }
                }
            }

            Image(systemName: "arrow.right").foregroundStyle(JerreaderTheme.secondaryText).accessibilityHidden(true)
            languageMenu(
                title: targetLanguage.displayName,
                accessibilityLabel: "译文语言"
            ) {
                ForEach(LanguageCode.allCases, id: \.self) { language in
                    Button {
                        targetLanguage = language
                    } label: {
                        if targetLanguage == language {
                            Label(language.displayName, systemImage: "checkmark")
                        } else {
                            Text(language.displayName)
                        }
                    }
                }
            }
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 4)
        .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
    }

    private func translationBar(vertical: Bool) -> some View {
        let column = vertical || dynamicTypeSize.isAccessibilitySize
        let layout = column ? AnyLayout(VStackLayout(spacing: 10)) : AnyLayout(HStackLayout(spacing: 8))
        let shape = RoundedRectangle(cornerRadius: storeLook.palette.radii.translateBar)
        return layout {
            Button {
                swapLanguages()
            } label: {
                JerreaderSymbol(name: "arrow.left.arrow.right", size: 18)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(
                        canSwapLanguages ? JerreaderTheme.accent : JerreaderTheme.secondaryText
                    )
                    .rotationEffect(.degrees(swapTurn))
                    .frame(width: 44, height: 44)
                    .background(
                        canSwapLanguages ? JerreaderTheme.accentFill : JerreaderTheme.mutedSurface,
                        in: Circle()
                    )
            }
            .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.9))
            .disabled(!canSwapLanguages)
            .accessibilityLabel("互换原文与译文语言")

            inputCount
            if !column { Spacer(minLength: 0) }
            inputActions(vertical: column)
        }
        .padding(7)
        .frame(maxWidth: vertical ? 112 : .infinity, maxHeight: vertical ? .infinity : nil)
        .background(.regularMaterial, in: shape)
        .overlay { shape.strokeBorder(JerreaderTheme.line, lineWidth: 0.7) }
    }

    private func languageMenu<Content: View>(
        title: String,
        accessibilityLabel: String,
        @ViewBuilder content: () -> Content
    ) -> some View {
        Menu(content: content) {
            HStack(spacing: 5) {
                Text(title)
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
                JerreaderSymbol(name: "chevron.down", size: 12)
            }
            .foregroundStyle(JerreaderTheme.text)
            .frame(maxWidth: .infinity)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(accessibilityLabel)：\(title)")
    }

    private var sourceInput: some View {
        VStack(alignment: .leading, spacing: 12) {
            TextField(mode.placeholder, text: $inputText, prompt: Text(mode.placeholder).foregroundColor(JerreaderTheme.color(\.placeholder)), axis: .vertical)
                .lineLimit(mode == .word ? 2 ... 4 : 3 ... 10)
                .focused($isInputFocused)
                .font(.body)
                .accessibilityIdentifier("standalone-translation-input")

            Spacer(minLength: 0)

        }
        .padding(16)
        .frame(
            maxWidth: .infinity,
            minHeight: mode == .word ? 62 : 86,
            maxHeight: .infinity,
            alignment: .top
        )
        .background {
            // A tap on the empty part of the area starts typing, as a tap on
            // the field would. The field and the buttons sit in front of it.
            Color.clear
                .contentShape(Rectangle())
                .onTapGesture { isInputFocused = true }
                .accessibilityHidden(true)
        }
    }

    private var translationOutput: some View {
        VStack(alignment: .leading, spacing: 10) {
            outputHeader
                .padding(.horizontal, 16)

            // A long result or dictionary entry scrolls here; the page stays
            // put. The scroll area spans the card's width so the dictionary
            // card's shadow is not cut off at its sides.
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    outputText
                    if let result, !isTranslating {
                        learningActions(result)
                    }
                    wordLookupContent
                }.opacity(outputVisible || result == nil ? 1 : 0)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 16)
                .padding(.bottom, 4)
            }
            .scrollBounceBehavior(.basedOnSize)

            if let result {
                resultActions(result)
                    .padding(.horizontal, 16)
            }
        }
        .padding(.top, 12)
        .padding(.bottom, 16)
        .frame(
            maxWidth: .infinity,
            minHeight: mode == .word ? 104 : 126,
            maxHeight: .infinity,
            alignment: .topLeading
        )
        .animation(
            reduceMotion ? nil : JerreaderMotion.stateChange,
            value: result?.translatedText
        )
    }

    /// The result's header: its language, the ChatGPT plan indicator while
    /// that plan translates, and the furigana toggle. It keeps one height
    /// whichever of them show, so nothing under it moves; only when the
    /// indicator and the toggle cannot share the line with the language
    /// (a narrow phone, large text) does the indicator take a line of its own.
    private var outputHeader: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                outputLanguageLabel
                Spacer(minLength: 8)
                planIndicator
                furiganaToggle
            }
            HStack(spacing: 8) {
                Spacer(minLength: 0)
                planIndicator
                furiganaToggle
            }
            VStack(alignment: .trailing, spacing: 6) {
                HStack(spacing: 8) {
                    outputLanguageLabel
                    Spacer(minLength: 8)
                    furiganaToggle
                }
                planIndicator
            }
        }
        .frame(minHeight: 28)
    }

    private var outputLanguageLabel: some View {
        JerreaderLabel(title: targetLanguage.displayName, icon: "text.bubble", size: 13)
            .font(.caption.weight(.semibold))
            .tracking(0.6)
            .foregroundStyle(JerreaderTheme.text)
            .lineLimit(1)
    }

    /// Only while the active AI provider is the ChatGPT plan.
    @ViewBuilder
    private var planIndicator: some View {
        if provider == .directAPI,
           translationSettings.aiProviders.active.kind.usesAccountSignIn
        {
            ChatGPTPlanIndicator()
        }
    }

    @ViewBuilder
    private var furiganaToggle: some View {
        if result?.sourceLanguage == .japanese || targetLanguage == .japanese {
            Toggle("日语注音", isOn: $japaneseFuriganaEnabled)
                .toggleStyle(.button)
                .buttonBorderShape(.capsule)
                .controlSize(.small)
                .font(.caption)
                .accessibilityIdentifier("japanese-furigana-toggle")
        }
    }

    @ViewBuilder
    private var outputText: some View {
        if let result {
            if japaneseFuriganaEnabled, result.sourceLanguage == .japanese {
                Text("原文注音").font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                JapaneseFuriganaText(text: result.sourceText, identifier: "japanese-source-furigana")
            }
            if japaneseFuriganaEnabled, targetLanguage == .japanese {
                JapaneseFuriganaText(text: result.translatedText, identifier: "standalone-translation-result")
                    .frame(maxWidth: .infinity, alignment: .leading)
            } else {
                Text(result.translatedText)
                    .font(.body)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("standalone-translation-result")
            }
        } else if isTranslating {
            HStack(spacing: 9) {
                ProgressView().controlSize(.small)
                Text(
                    mode == .word
                        ? "正在查词或准备翻译…"
                        : provider == .apple
                        ? "正在准备 Apple 翻译…"
                        : "正在请求 AI 翻译…"
                )
                .foregroundStyle(JerreaderTheme.secondaryText)
            }
            .font(.subheadline)
        } else {
            Text("译文会显示在这里")
                .font(.body)
                .foregroundStyle(JerreaderTheme.secondaryText)
        }
    }

    private var inputCount: some View {
        Text("\(trimmedInput.count) / \(mode.maximumCharacterCount)")
            .font(.caption.monospacedDigit())
            .foregroundStyle(
                trimmedInput.count > mode.maximumCharacterCount
                    ? JerreaderTheme.vermilion
                    : JerreaderTheme.secondaryText
            )
    }

    private func inputActions(vertical: Bool) -> some View {
        let layout = vertical
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6))
            : AnyLayout(HStackLayout(spacing: 10))
        return layout {
            if !inputText.isEmpty {
                Button("清空") {
                    inputText = ""
                    cancelTranslation(clearResult: true)
                }
                .foregroundStyle(JerreaderTheme.accent)
                .font(.subheadline)
                .frame(minHeight: 44)
            }

            Button(action: translate) {
                HStack(spacing: 6) {
                    if isTranslating {
                        ProgressView()
                            .controlSize(.small)
                            .tint(JerreaderTheme.onPrimaryAction)
                    }
                    Text(isTranslating ? "翻译中" : "翻译")
                }
            }
            // The screen's one filled accent action.
            .buttonStyle(JerreaderPrimaryButtonStyle(height: 44, fullWidth: false))
            .disabled(!canTranslate)
            .accessibilityIdentifier("standalone-translate-button")
        }
        .fixedSize(horizontal: true, vertical: false)
    }

    private func resultActions(_ result: TranslationResult) -> some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6))
            : AnyLayout(HStackLayout(spacing: 18))
        return HStack(spacing: 8) {
            layout {
                Button {
                    UIPasteboard.general.string = result.translatedText
                    didCopy = true
                } label: {
                    Label {
                        Text(didCopy ? "已复制" : "复制")
                    } icon: {
                        Image(systemName: didCopy ? "checkmark" : "doc.on.doc")
                            .foregroundStyle(JerreaderTheme.accent)
                    }
                    .font(.subheadline.weight(.semibold))
                    .contentTransition(.opacity)
                    .frame(minHeight: 44)
                }

                Button {
                    saveToFavorites(result)
                } label: {
                    Label {
                        Text(didSaveFavorite ? "已收藏" : "收藏")
                    } icon: {
                        Image(systemName: didSaveFavorite ? "star.fill" : "star")
                            .foregroundStyle(JerreaderTheme.accent)
                            .jerreaderBounce(trigger: didSaveFavorite)
                    }
                    .font(.subheadline.weight(.semibold))
                    .frame(minHeight: 44)
                }
                .accessibilityIdentifier("standalone-translation-favorite")
                .disabled(didSaveFavorite)
            }

            Spacer(minLength: 0)

            // Moved here from the header, which now keeps one height.
            if result.isFromCache {
                Text("缓存")
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(JerreaderTheme.mutedSurface, in: Capsule())
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .buttonStyle(.plain)
        .foregroundStyle(JerreaderTheme.text)
    }

    /// 加入生词本（只在词语模式）、AI 结构分析和分析结果，在译文下面（同安卓）。
    @ViewBuilder
    private func learningActions(_ result: TranslationResult) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 18) { learningButtons(result) }
            VStack(alignment: .leading, spacing: 4) { learningButtons(result) }
        }
        if let analysis {
            VStack(alignment: .leading, spacing: 8) {
                Text("语法与结构分析")
                    .font(.headline)
                    .accessibilityAddTraits(.isHeader)
                // 长按可以选中其中一部分，和译文卡同一个排版。
                JerreaderParagraphText(
                    text: String(readerAnswerDisplay(analysis).characters),
                    language: .simplifiedChinese,
                    identifier: "standalone-translation-analysis"
                )
                Button("保存到语法知识库", systemImage: "bookmark") {
                    grammarDraft = StandaloneResultActions.grammarNoteDraft(for: result, explanation: analysis)
                }
                .buttonStyle(JerreaderTintedButtonStyle())
                .accessibilityIdentifier("standalone-translation-save-grammar")
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    @ViewBuilder
    private func learningButtons(_ result: TranslationResult) -> some View {
        if mode == .word {
            let added = addedToVocabulary || wordLookupResult?.isFavorite == true
            learningButton(added ? "已加入生词本" : "加入生词本", symbol: "bookmark", enabled: !added) {
                addToVocabulary(result)
            }
            .accessibilityIdentifier("standalone-translation-add")
        }
        learningButton(isAnalyzing ? "解析中…" : "AI 结构分析", symbol: "chart.line.uptrend.xyaxis", enabled: !isAnalyzing) {
            requestAnalysis(result)
        }
        .accessibilityIdentifier("standalone-translation-analyse")
    }

    /// The look of 复制 and 收藏 under the result.
    private func learningButton(
        _ title: String, symbol: String, enabled: Bool, action: @escaping @MainActor () -> Void
    ) -> some View {
        Button(action: action) {
            Label {
                Text(title).lineLimit(1)
            } icon: {
                Image(systemName: symbol)
                    .foregroundStyle(enabled ? JerreaderTheme.accent : JerreaderTheme.secondaryText)
            }
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(enabled ? JerreaderTheme.text : JerreaderTheme.secondaryText)
            .frame(minHeight: 44)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
    }

    private func addToVocabulary(_ result: TranslationResult) {
        errorMessage = nil
        do {
            try StandaloneResultActions.addToVocabulary(result, looked: wordLookupResult, in: modelContext)
            addedToVocabulary = true
        } catch {
            errorMessage = "加入生词本失败：" + ((error as? LocalizedError)?.errorDescription ?? "请稍后重试。")
        }
    }

    /// Only on a tap. The same sentence asked of the same model again is
    /// answered from the kept explanations, as in the reader.
    private func requestAnalysis(_ result: TranslationResult) {
        cancelAnalysis(clearResult: false)
        errorMessage = nil
        guard let resolved = translationSettings.explanationService else {
            errorMessage = ReaderContextExplanationError.configurationMissing.message
            return
        }
        let request = ContextExplanationInputPolicy.prepared(ContextExplanationRequest(
            focusedText: result.sourceText, contextText: nil,
            sourceLanguage: result.sourceLanguage, responseLanguage: .simplifiedChinese
        ))
        let identity = ContextExplanationInputPolicy.semanticIdentity(
            for: request, providerIdentifier: resolved.identifier, providerVersion: resolved.version
        )
        if let kept = ExplanationResultStore.result(forIdentity: identity, in: modelContext) {
            analysis = kept.explanation
            return
        }

        let currentRequestID = UUID()
        analysisRequestID = currentRequestID
        isAnalyzing = true
        analysisWatchdog.start(id: currentRequestID, systemTranslation: false, restart: {}) { _ in
            guard analysisRequestID == currentRequestID else { return }
            cancelAnalysis(clearResult: false)
            errorMessage = ReaderContextExplanationError.timedOut.message
        }
        analysisTask = Task { @MainActor in
            defer {
                if analysisRequestID == currentRequestID {
                    analysisWatchdog.complete(id: currentRequestID)
                    isAnalyzing = false
                    analysisRequestID = nil
                    analysisTask = nil
                }
            }
            do {
                // Counted under 讲解 (2.9.0).
                let raw = try await AIUsageContext.$feature.withValue(.explain) {
                    try await resolved.service.explain(request)
                }
                guard !Task.isCancelled, analysisRequestID == currentRequestID else { return }
                guard let valid = ContextExplanationOutputPolicy.validated(raw) else {
                    throw ServiceError.resultNotFound
                }
                ExplanationResultStore.store(
                    valid, identity: identity, focusedText: request.focusedText,
                    sourceLanguage: request.sourceLanguage, responseLanguage: request.responseLanguage,
                    in: modelContext
                )
                analysis = valid.explanation
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled, analysisRequestID == currentRequestID else { return }
                errorMessage = EPUBReaderViewModel.contextExplanationError(for: error).message
            }
        }
    }

    private func cancelAnalysis(clearResult: Bool) {
        analysisWatchdog.cancel()
        analysisTask?.cancel()
        analysisTask = nil
        analysisRequestID = nil
        isAnalyzing = false
        if clearResult { analysis = nil }
    }

    private var providerHelp: some View {
        Label(providerDescription, systemImage: providerSymbol)
            .font(.caption)
            .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 2)
            .minimumScaleFactor(0.8)
            .fixedSize(horizontal: false, vertical: true)
            .foregroundStyle(JerreaderTheme.text)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 2)
            .accessibilityIdentifier("standalone-translation-provider-help")
    }

    private func errorCard(_ message: String) -> some View {
        Label(message, systemImage: "exclamationmark.triangle")
            .font(.subheadline)
            .foregroundStyle(JerreaderTheme.vermilion)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(
                JerreaderTheme.vermilion.opacity(0.10),
                in: RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous)
            )
    }

    private var canSwapLanguages: Bool {
        sourceChoice.languageCode != nil
    }

    private func swapLanguages() {
        guard let source = sourceChoice.languageCode else { return }
        let next = result?.translatedText ?? inputText
        clearStaleOutput()
        leaf = next
        withAnimation(reduceMotion ? nil : .timingCurve(0.45, 0.05, 0.2, 1, duration: 0.62)) {
            if !reduceMotion { swapTurn += 180 }
            sourceChoice = TranslationSourceLanguageChoice.allCases.first {
                $0.languageCode == targetLanguage
            } ?? .automatic
            targetLanguage = source
            inputText = next
        }
    }

    private var providerSymbol: String {
        switch provider {
        case .apple: return "apple.logo"
        case .directAPI: return "sparkles"
        case .backendProxy: return "network"
        }
    }

    private var providerDescription: String {
        switch provider {
        case .apple:
            return "Apple 系统翻译；首次使用某个语言方向时会提示下载语言包，下载后可离线使用。"
        case .directAPI:
            let entry = translationSettings.aiProviders.active
            let model = entry.model.trimmingCharacters(in: .whitespacesAndNewlines)
            let name = model.isEmpty ? entry.displayName : "\(entry.displayName) · \(model)"
            return "AI 大模型 · \(name)；可在「设置 → AI 大模型」换模型或添加供应商。"
        case .backendProxy:
            return "AI 代理；使用你在「设置 → 翻译与 AI」中配置的 HTTPS 服务。"
        }
    }

    /// Two local lookups can finish within one SwiftUI update. Equal results
    /// then produce no onChange event even though a new lookup cleared the star.
    private func presentTranslation(_ value: TranslationResult) {
        didSaveFavorite = TranslationFavoriteStore(modelContext: modelContext).isFavorite(
            bookID: Self.standaloneBookID, sourceText: value.sourceText,
            sourceLanguage: value.sourceLanguage, targetLanguage: value.targetLanguage
        )
        outputVisible = reduceMotion
        receipt += 1
        result = value
        guard mode != .word, TranslationOutputPolicy.validated(value) != nil else { return }
        let input = ReadSentenceInput(sourceText: value.sourceText, translatedText: value.translatedText,
            sourceLanguage: value.sourceLanguage.rawValue, targetLanguage: value.targetLanguage.rawValue,
            providerIdentifier: value.providerIdentifier)
        ReadSentenceStore.record(input, in: modelContext)
    }

    private func translate() {
        isInputFocused = false
        cancelTranslation(clearResult: true)

        let request: StandaloneTranslationRequest
        do {
            request = try StandaloneTranslationRequestPolicy.makeRequest(
                text: inputText,
                sourceChoice: sourceChoice,
                targetLanguage: targetLanguage,
                mode: mode
            )
        } catch {
            errorMessage = (error as? LocalizedError)?.errorDescription
                ?? "无法开始翻译，请检查输入和语言方向。"
            return
        }

        result = nil
        activeRequestID = request.id
        isTranslating = true
        translateTask = Task { @MainActor in
            if request.mode == .word, provider == .apple {
                // 2.2.3: the bundled JMdict / ECDICT answer first, one sense a
                // line, as on Android; the lexicon and the downloaded package
                // below stay for the words they lack.
                if request.targetLanguage == .simplifiedChinese,
                   request.sourceLanguage == .japanese || request.sourceLanguage == .english,
                   let bundled = await OfflineFirstLexicalLookupService.bundledExplanation(
                       word: request.text, sentenceContext: nil, language: request.sourceLanguage) {
                    guard !Task.isCancelled, activeRequestID == request.id else { return }
                    let japanese = request.sourceLanguage == .japanese
                    presentTranslation(TranslationResult(sourceText: request.text,
                        translatedText: bundled.definitions.joined(separator: "\n"),
                        sourceLanguage: request.sourceLanguage, targetLanguage: .simplifiedChinese,
                        providerIdentifier: japanese ? "中日词典 · 离线" : "ECDICT 离线词库",
                        providerVersion: japanese ? JapaneseChineseLexicon.version : OfflineDictionaryManifest.version,
                        isFromCache: false))
                    isTranslating = false; activeRequestID = nil
                    beginWordLookup(for: request)
                    return
                }
                let lexicon: JapaneseChineseLexicon?
                if (request.sourceLanguage == .japanese && request.targetLanguage == .simplifiedChinese) ||
                   (request.sourceLanguage == .simplifiedChinese && request.targetLanguage == .japanese) {
                    lexicon = await Task.detached(priority: .userInitiated) { JapaneseChineseLexicon.shared }.value
                    guard !Task.isCancelled, activeRequestID == request.id else { return }
                } else { lexicon = nil }
                let translated: String?
                if request.sourceLanguage == .japanese, request.targetLanguage == .simplifiedChinese {
                    translated = lexicon?.japanese(request.text,
                        candidates: WiktionaryLexicalLookupService.lookupCandidates(for: request.text, language: .japanese))?.definition
                } else if request.sourceLanguage == .simplifiedChinese, request.targetLanguage == .japanese {
                    translated = lexicon?.chinese(request.text)
                } else { translated = nil }
                if let translated {
                    guard !Task.isCancelled, activeRequestID == request.id else { return }
                    presentTranslation(TranslationResult(sourceText: request.text, translatedText: translated,
                        sourceLanguage: request.sourceLanguage, targetLanguage: request.targetLanguage,
                        providerIdentifier: "中日词典 · 离线", providerVersion: JapaneseChineseLexicon.version, isFromCache: false))
                    isTranslating = false; activeRequestID = nil
                    beginWordLookup(for: request)
                    return
                }
            }
            if request.mode == .word, provider == .apple, request.sourceLanguage == .english,
               request.targetLanguage == .simplifiedChinese {
                let candidates = WiktionaryLexicalLookupService.lookupCandidates(for: request.text, language: .english)
                let entry = await OfflineDictionaryPackageStore.shared.lookup(candidates: candidates)
                guard !Task.isCancelled, activeRequestID == request.id else { return }
                if let entry {
                    presentTranslation(TranslationResult(sourceText: request.text, translatedText: entry.definition,
                        sourceLanguage: .english, targetLanguage: .simplifiedChinese,
                        providerIdentifier: "ECDICT 离线词库", providerVersion: OfflineDictionaryManifest.version, isFromCache: false))
                    isTranslating = false; activeRequestID = nil
                    beginWordLookup(for: request)
                    return
                }
            }
            guard !Task.isCancelled, activeRequestID == request.id else { return }
#if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--jerreader-offline-result-actions") {
                // Sentence fixtures need no downloaded system language pack.
                // Words above must still come from the bundled dictionary.
                guard request.mode == .sentence else {
                    cancelTranslation(clearResult: true)
                    errorMessage = "测试词未命中本机词典"
                    return
                }
                await performTranslation(request, using: MockTranslationService())
                return
            }
#endif
            startConfiguredTranslation(request)
        }
    }

    private func startConfiguredTranslation(_ request: StandaloneTranslationRequest) {
        translationWatchdog.start(
            id: request.id,
            systemTranslation: provider == .apple,
            restart: {
                guard activeRequestID == request.id else { return }
                appleConfiguration?.invalidate()
            },
            timedOut: { timeout in
                guard activeRequestID == request.id else { return }
                cancelTranslation(clearResult: true)
                errorMessage = timeout.message
            }
        )

        switch provider {
        case .apple:
            pendingAppleRequest = request
            appleConfiguration = TranslationSession.Configuration(
                source: request.sourceLanguage.localeLanguage,
                target: request.targetLanguage.localeLanguage
            )

        case .directAPI, .backendProxy:
            guard let service = resolvedAIService(for: provider, mode: mode) else {
                translationWatchdog.complete(id: request.id)
                isTranslating = false
                activeRequestID = nil
                errorMessage = provider == .directAPI
                    ? "AI 大模型还没设置好，请先到「设置 → AI 大模型」填写 API Key 并选择模型。"
                    : "AI 代理尚未配置完成，请先到「设置 → 翻译与 AI」填写 HTTPS 地址。"
                return
            }
            translateTask = Task { @MainActor in
                await performTranslation(request, using: service)
            }
        }
    }

    private func resolvedAIService(
        for provider: TranslationProviderChoice,
        mode: StandaloneTranslationMode
    ) -> (any TranslationService)? {
        switch provider {
        case .apple:
            return nil
        case .directAPI:
            guard let base = translationSettings.directAPIConfiguration else {
                return nil
            }
            let configuration = DirectAITranslationConfiguration(
                provider: base.provider,
                endpoint: base.endpoint,
                model: base.model,
                apiKey: base.apiKey,
                style: base.style,
                reasoning: base.reasoning,
                translationPromptTemplate: mode.translationPrompt(
                    fallback: base.translationPromptTemplate
                ),
                grammarAnalysisPromptTemplate:
                    base.grammarAnalysisPromptTemplate,
                entryID: base.entryID
            )
            return DirectAITranslationService(configuration: configuration)
        case .backendProxy:
            guard let base = translationSettings.backendConfiguration else {
                return nil
            }
            let configuration = BackendTranslationConfiguration(
                endpoint: base.endpoint,
                model: base.model,
                accessToken: base.accessToken,
                translationPromptTemplate: mode.translationPrompt(
                    fallback: base.translationPromptTemplate
                ),
                grammarAnalysisPromptTemplate:
                    base.grammarAnalysisPromptTemplate
            )
            return BackendTranslationService(configuration: configuration)
        }
    }

    private func performAppleTranslation(
        using service: any TranslationService
    ) async {
        guard let request = pendingAppleRequest,
              activeRequestID == request.id
        else { return }
        translationWatchdog.sessionDidStart(id: request.id)
        await performTranslation(request, using: service)
        if pendingAppleRequest?.id == request.id {
            pendingAppleRequest = nil
            appleConfiguration = nil
        }
    }

    private func performTranslation(
        _ request: StandaloneTranslationRequest,
        using service: any TranslationService
    ) async {
        defer {
            translationWatchdog.complete(id: request.id)
            if activeRequestID == request.id {
                isTranslating = false
                activeRequestID = nil
            }
        }
        do {
            // Counted under 翻译 (2.9.0).
            let output = try await AIUsageContext.$feature.withValue(.translate) {
                try await service.translate(
                    text: request.text,
                    sourceLanguage: request.sourceLanguage,
                    targetLanguage: request.targetLanguage
                )
            }
            guard !Task.isCancelled, activeRequestID == request.id else {
                return
            }
            withAnimation(reduceMotion ? nil : JerreaderMotion.stateChange) {
                presentTranslation(output)
            }
            errorMessage = nil
            beginWordLookup(for: request)
        } catch is CancellationError {
            return
        } catch {
            guard !Task.isCancelled, activeRequestID == request.id else {
                return
            }
            errorMessage = (error as? LocalizedError)?.errorDescription
                ?? "翻译没有完成，请稍后重试。"
        }
    }

    private func clearStaleOutput() {
        cancelTranslation(clearResult: true)
        errorMessage = nil
    }

    private func cancelTranslation(clearResult: Bool) {
        translationWatchdog.cancel()
        translateTask?.cancel()
        translateTask = nil
        pendingAppleRequest = nil
        appleConfiguration = nil
        activeRequestID = nil
        isTranslating = false
        errorMessage = nil
        cancelAnalysis(clearResult: clearResult)
        if clearResult {
            result = nil
            didCopy = false
            didSaveFavorite = false
            addedToVocabulary = false
            cancelWordLookup(clearResult: true)
        }
    }

    private func beginWordLookup(for request: StandaloneTranslationRequest, online: Bool = false) {
        cancelWordLookup(clearResult: true)
        guard StandaloneLexicalLookupPolicy.supports(request) else { return }

        let currentRequestID = UUID()
        wordLookupRequestID = currentRequestID
        wordLookupRetryRequest = request
        isLookingUpWord = true
        let service = lexicalLookupService
        wordLookupWatchdog.start(id: currentRequestID, systemTranslation: false, restart: {}) { _ in
            guard wordLookupRequestID == currentRequestID else { return }
            cancelWordLookup(clearResult: false)
            wordLookupErrorMessage = "词典查询等待超时，可重试；已有译文仍可使用。"
        }

        wordLookupTask = Task { @MainActor in
            defer {
                wordLookupWatchdog.complete(id: currentRequestID)
                if wordLookupRequestID == currentRequestID {
                    isLookingUpWord = false
                    wordLookupTask = nil
                    wordLookupRequestID = nil
                }
            }
            do {
                let explanation: WordExplanation
                if online {
                    explanation = try await service.lookup(
                        word: request.text, sentenceContext: nil, language: request.sourceLanguage
                    )
                } else if let local = await service.localLookup(
                    word: request.text, sentenceContext: nil, language: request.sourceLanguage
                ) {
                    explanation = local
                } else {
                    guard !Task.isCancelled, wordLookupRequestID == currentRequestID else { return }
                    wordLookupErrorMessage = "本机词典未收录，已有译文仍可使用。"
                    return
                }
                try Task.checkCancellation()
                guard wordLookupRequestID == currentRequestID else { return }
                let record = try WordLookupStore.record(
                    explanation,
                    in: modelContext
                )
                wordLookupResultID = record.id
                wordLookupErrorMessage = nil
            } catch is CancellationError {
                return
            } catch {
                guard wordLookupRequestID == currentRequestID else { return }
                wordLookupErrorMessage =
                    (error as? LocalizedError)?.errorDescription
                    ?? "暂时无法获取词典详情，译文仍可正常使用。"
            }
        }
    }

    private func cancelWordLookup(clearResult: Bool) {
        wordLookupWatchdog.cancel()
        wordLookupTask?.cancel()
        wordLookupTask = nil
        wordLookupRequestID = nil
        isLookingUpWord = false
        if clearResult {
            wordLookupRetryRequest = nil
            wordLookupResultID = nil
            wordLookupErrorMessage = nil
        }
    }

    private func copyWordRecord(_ record: WordLookupRecord) {
        UIPasteboard.general.string = record.copyText
        learningAlert = LearningAlert(
            title: "已复制",
            message: "词典详情已复制到剪贴板。"
        )
    }

    private func speakWordRecord(_ record: WordLookupRecord) {
        Task { @MainActor in
            do {
                try await SystemSpeechService.shared.speak(
                    record.reading ?? record.surfaceForm,
                    language: record.language
                )
            } catch {
                learningAlert = LearningAlert(
                    title: "无法播放发音",
                    message: (error as? LocalizedError)?.errorDescription
                        ?? "系统语音暂时不可用。"
                )
            }
        }
    }

    private func toggleWordFavorite(_ record: WordLookupRecord) {
        do {
            // Unstarring on the card offers 加入生词本 again.
            if record.isFavorite { addedToVocabulary = false }
            try WordLookupStore.setFavorite(
                !record.isFavorite,
                for: record,
                in: modelContext
            )
        } catch {
            learningAlert = LearningAlert(
                title: "无法更新收藏",
                message: (error as? LocalizedError)?.errorDescription
                    ?? "请稍后重试。"
            )
        }
    }

    private func saveToFavorites(_ result: TranslationResult) {
        let store = TranslationFavoriteStore(modelContext: modelContext)
        do {
            _ = try store.setFavorite(
                true,
                bookID: Self.standaloneBookID,
                bookTitle: "翻译工具",
                locatorJSON: nil,
                result: result
            )
            didSaveFavorite = true
            UINotificationFeedbackGenerator().notificationOccurred(.success)
        } catch {
            errorMessage = (error as? LocalizedError)?.errorDescription
                ?? "收藏没有保存成功，请稍后重试。"
        }
    }
}

/// Japanese with its readings over the kanji (日语注音): a
/// `JerreaderParagraphText` with furigana, at most 19pt.
struct JapaneseFuriganaText: View {
    let text: String
    var identifier: String? = nil
    /// 原文点词对照 (2.10.0): see `JerreaderParagraphText`.
    var highlightRanges: [NSRange] = []
    var scrollsHighlightIntoView = false
    var onTapOffset: ((Int?) -> Void)? = nil
    var onCompare: ((NSRange) -> Void)? = nil

    var body: some View {
        JerreaderParagraphText(
            text: text,
            furigana: true,
            language: .japanese,
            maximumPointSize: 19,
            accessibilityText: text,
            identifier: identifier,
            highlightRanges: highlightRanges,
            scrollsHighlightIntoView: scrollsHighlightIntoView,
            onTapOffset: onTapOffset,
            onCompare: onCompare
        )
    }
}

// MARK: - Paragraphs set by UIKit (2.8.0)

/// A paragraph of the translate card (and the translator's 日语注音) set by
/// UIKit, so that it reads like a printed page and can still be picked
/// apart:
/// - Chinese and Japanese are justified to both edges (a paragraph's last
///   line keeps its natural end), and no line gives its last characters
///   away to spare the next line a lone one: the system's push-out left
///   some first lines short of the edge. Latin text keeps a ragged edge,
///   as justified across a card's width it opens wide gaps.
/// - A long press selects any part of it (拷贝, 查询, 翻译, 共享). An
///   update that changes nothing keeps the selection.
/// - With furigana every line is equally tall, with a band over it for
///   the readings, so a reading never touches the line above.
/// - While a model streams it, an accent dot pulses after the last
///   character (2.6.0), still with Reduce Motion.
struct JerreaderParagraphText: UIViewRepresentable {
    let text: String
    var furigana = false
    /// Sets the text in the language's glyphs and line breaks; none: the
    /// system's.
    var language: LanguageCode? = nil
    var isStreaming = false
    /// The largest size the body style grows to, in points; none: no limit.
    var maximumPointSize: CGFloat? = nil
    var lineSpacing: CGFloat = 5
    /// What VoiceOver reads (and UI tests find it by); none: the text.
    var accessibilityText: String? = nil
    var identifier: String? = nil
    /// 原文点词对照 (2.10.0): the words of this text painted in the accent
    /// colour (UTF-16 ranges), over the paragraph's own text so a selection,
    /// the readings and the streaming dot are left alone.
    var highlightRanges: [NSRange] = []
    /// A highlight that lies below the scroll view's window is scrolled in.
    var scrollsHighlightIntoView = false
    /// A single tap on the text with nothing selected: the UTF-16 offset of
    /// the character under the finger, nil on empty space. Not set: taps are
    /// not watched.
    var onTapOffset: ((Int?) -> Void)? = nil
    /// 对照 in the long-press menu, with the selected range. Not set: no entry.
    var onCompare: ((NSRange) -> Void)? = nil

    final class Coordinator: NSObject, UITextViewDelegate, UIGestureRecognizerDelegate {
        var shown: Shown?
        var appliedHighlights: [NSRange] = []
        var onTapOffset: ((Int?) -> Void)?
        var onCompare: ((NSRange) -> Void)?
        weak var view: JerreaderParagraphTextView?
        private var tapStartedWithoutSelection = false

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
            true
        }

        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            tapStartedWithoutSelection = (view?.selectedRange.length ?? 0) == 0
            return onTapOffset != nil
        }

        @objc func handleTap(_ recognizer: UITapGestureRecognizer) {
            guard recognizer.state == .ended, tapStartedWithoutSelection, let view, let onTapOffset else { return }
            onTapOffset(view.characterOffset(at: recognizer.location(in: view)))
        }

        func textView(
            _ textView: UITextView,
            editMenuForTextIn range: NSRange,
            suggestedActions: [UIMenuElement]
        ) -> UIMenu? {
            guard let onCompare, range.length > 0 else { return nil }
            let compare = UIAction(title: "对照", image: UIImage(systemName: "arrow.left.arrow.right")) { [weak textView] _ in
                textView?.selectedTextRange = nil
                onCompare(range)
            }
            return UIMenu(children: [compare] + suggestedActions)
        }
    }

    struct Shown: Equatable {
        let text: String
        let furigana: Bool
        let language: LanguageCode?
        let isStreaming: Bool
        let pointSize: CGFloat
        let lineSpacing: CGFloat
    }

    func makeCoordinator() -> Coordinator {
        Coordinator()
    }

    func makeUIView(context: Context) -> JerreaderParagraphTextView {
        let view = JerreaderParagraphTextView()
        let coordinator = context.coordinator
        coordinator.view = view
        view.delegate = coordinator
        let tap = UITapGestureRecognizer(target: coordinator, action: #selector(Coordinator.handleTap(_:)))
        tap.cancelsTouchesInView = false
        tap.delegate = coordinator
        view.addGestureRecognizer(tap)
#if DEBUG
        view.exposesCharacterGeometry = ProcessInfo.processInfo.arguments.contains("--jerreader-mock-alignment-ui-test")
#endif
        return view
    }

    func updateUIView(_ view: JerreaderParagraphTextView, context: Context) {
        let font = JerreaderParagraphLayout.font(
            for: context.environment.dynamicTypeSize,
            maximumPointSize: maximumPointSize
        )
        let shown = Shown(
            text: text,
            furigana: furigana,
            language: language,
            isStreaming: isStreaming,
            pointSize: font.pointSize,
            lineSpacing: lineSpacing
        )
        if context.coordinator.shown != shown {
            context.coordinator.shown = shown
            context.coordinator.appliedHighlights = []
            view.attributedText = JerreaderParagraphLayout.attributedText(
                text,
                font: font,
                furigana: furigana,
                language: language,
                lineSpacing: lineSpacing,
                reservesStreamingDot: isStreaming
            )
            view.dotFont = font
            view.setNeedsLayout()
        }
        context.coordinator.onTapOffset = onTapOffset
        context.coordinator.onCompare = onCompare
        view.applyHighlights(
            highlightRanges,
            color: UIColor(JerreaderTheme.accent).withAlphaComponent(0.28),
            coordinator: context.coordinator,
            scrollsIntoView: scrollsHighlightIntoView
        )
        view.pulsesDot = !context.environment.accessibilityReduceMotion
        view.showsStreamingDot = isStreaming
        view.tintColor = UIColor(JerreaderTheme.accent)
        view.dotColor = UIColor(JerreaderTheme.accent)
        view.accessibilityLabel = accessibilityText ?? text
        view.accessibilityIdentifier = identifier
    }

    func sizeThatFits(
        _ proposal: ProposedViewSize,
        uiView: JerreaderParagraphTextView,
        context: Context
    ) -> CGSize? {
        guard let width = proposal.width, width.isFinite else { return nil }
        let fittingSize = uiView.sizeThatFits(
            CGSize(width: width, height: .greatestFiniteMagnitude)
        )
        return CGSize(width: width, height: ceil(fittingSize.height))
    }
}

/// How `JerreaderParagraphText` sets its text (2.8.0); unit tests measure it.
enum JerreaderParagraphLayout {
    /// The readings' size against the text's, as before 2.8.0.
    static let rubySizeFactor: CGFloat = 0.48
    /// Room under the band of readings, above the line before it.
    static let rubyClearance: CGFloat = 2
    /// Between two lines of furigana text, under the next line's band.
    static let furiganaLineSpacing: CGFloat = 2
    static let streamingDotSize: CGFloat = 6

    /// The body style at the given Dynamic Type size (17pt at the default
    /// size), held at `maximumPointSize` when there is one.
    static func font(for size: DynamicTypeSize, maximumPointSize: CGFloat?) -> UIFont {
        let traits = UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(size))
        let metrics = UIFontMetrics(forTextStyle: .body)
        let base = UIFont.systemFont(ofSize: 17)
        if let maximumPointSize {
            return metrics.scaledFont(for: base, maximumPointSize: maximumPointSize, compatibleWith: traits)
        }
        return metrics.scaledFont(for: base, compatibleWith: traits)
    }

    /// The band over each line that holds the readings.
    static func rubyBand(for font: UIFont) -> CGFloat {
        ceil(font.lineHeight * rubySizeFactor) + rubyClearance
    }

    /// The height of every line of furigana text: the line and its band.
    static func furiganaLineHeight(for font: UIFont) -> CGFloat {
        ceil(font.lineHeight + rubyBand(for: font))
    }

    /// Whether the text is mostly Chinese, Japanese or Korean, which is
    /// justified: it has at least as many kanji, kana and hangul as Latin
    /// words, so 「DeepSeek 翻译的中文」 is and an English sentence with one
    /// kanji in it is not. Digits, punctuation and spaces do not count.
    static func isMostlyCJK(_ text: String) -> Bool {
        var cjk = 0
        var words = 0
        var inWord = false
        for scalar in text.unicodeScalars {
            switch scalar.value {
            case 0x3040 ... 0x30FF, 0x31F0 ... 0x31FF, 0x3400 ... 0x4DBF, 0x4E00 ... 0x9FFF,
                 0xF900 ... 0xFAFF, 0xFF66 ... 0xFF9F, 0xAC00 ... 0xD7AF, 0x20000 ... 0x3134F:
                cjk += 1
                inWord = false
            default:
                if scalar.properties.isAlphabetic {
                    if !inWord { words += 1 }
                    inWord = true
                } else {
                    inWord = false
                }
            }
        }
        return cjk > 0 && cjk >= words
    }

    static func paragraphStyle(
        font: UIFont,
        furigana: Bool,
        justified: Bool,
        lineSpacing: CGFloat
    ) -> NSParagraphStyle {
        let style = NSMutableParagraphStyle()
        if justified {
            style.alignment = .justified
            style.lineBreakStrategy = []
            // Preserve punctuation rules and Latin word boundaries in mixed CJK paragraphs.
            style.lineBreakMode = .byWordWrapping
        } else {
            style.alignment = .natural
        }
        if furigana {
            // Every line as tall: the extra height goes over the text, so
            // each line, the first one too, has the band for its readings.
            let height = furiganaLineHeight(for: font)
            style.minimumLineHeight = height
            style.maximumLineHeight = height
            style.lineSpacing = furiganaLineSpacing
            style.paragraphSpacing = 3
        } else {
            style.lineSpacing = lineSpacing
        }
        return style
    }

    static func attributedText(
        _ text: String,
        font: UIFont,
        furigana: Bool,
        language: LanguageCode?,
        lineSpacing: CGFloat,
        reservesStreamingDot: Bool
    ) -> NSAttributedString {
        // Reserve the ruby band only when a reading will actually be drawn.
        // Use the same segmentation for sizing and rendering the paragraph.
        let segments = furigana ? JapaneseFuriganaFormatter.segments(for: text) : []
        let hasReadings = segments.contains { !$0.text.isEmpty && $0.reading?.isEmpty == false }
        let style = paragraphStyle(
            font: font,
            furigana: hasReadings,
            justified: isMostlyCJK(text),
            lineSpacing: lineSpacing
        )
        var attributes: [NSAttributedString.Key: Any] = [
            .font: font,
            .foregroundColor: UIColor.label,
            .paragraphStyle: style,
        ]
        if let language {
            attributes[NSAttributedString.Key(kCTLanguageAttributeName as String)] = language.rawValue
        }
        let output = NSMutableAttributedString()
        if hasReadings {
            for segment in segments where !segment.text.isEmpty {
                let piece = NSMutableAttributedString(string: segment.text, attributes: attributes)
                if let reading = segment.reading, !reading.isEmpty {
                    piece.addAttribute(
                        NSAttributedString.Key(kCTRubyAnnotationAttributeName as String),
                        value: rubyAnnotation(reading),
                        range: NSRange(location: 0, length: piece.length)
                    )
                }
                output.append(piece)
            }
        } else {
            output.append(NSAttributedString(string: text, attributes: attributes))
        }
        if reservesStreamingDot {
            // A thin space and a clear 6pt mark where the dot is drawn.
            output.append(NSAttributedString(string: "\u{2009}", attributes: attributes))
            let mark = NSTextAttachment()
            mark.image = clearMark
            mark.bounds = CGRect(x: 0, y: 0, width: streamingDotSize, height: streamingDotSize)
            let reserved = NSMutableAttributedString(attachment: mark)
            reserved.addAttributes(attributes, range: NSRange(location: 0, length: reserved.length))
            output.append(reserved)
        }
        return output
    }

    private static func rubyAnnotation(_ reading: String) -> CTRubyAnnotation {
        let rubyString = reading as CFString
        var rubyText = [Unmanaged<CFString>?](repeating: nil, count: 4)
        rubyText[Int(CTRubyPosition.before.rawValue)] = Unmanaged.passUnretained(rubyString)
        // The annotation copies the reading; it has to live until then.
        return withExtendedLifetime(rubyString) {
            CTRubyAnnotationCreate(.auto, .auto, rubySizeFactor, &rubyText)
        }
    }

    private static let clearMark = UIGraphicsImageRenderer(
        size: CGSize(width: streamingDotSize, height: streamingDotSize)
    ).image { _ in }
}

/// The text view behind `JerreaderParagraphText`: read-only, selectable,
/// sized by its text, with the streaming dot over the clear mark the text
/// ends in while it streams.
final class JerreaderParagraphTextView: UITextView {
    var dotFont = UIFont.preferredFont(forTextStyle: .body)
    var dotColor: UIColor = .tintColor {
        didSet { dot.backgroundColor = dotColor }
    }
    var pulsesDot = true {
        didSet { if pulsesDot != oldValue { updateDotAnimation() } }
    }
    var showsStreamingDot = false {
        didSet {
            if showsStreamingDot != oldValue {
                setNeedsLayout()
                updateDotAnimation()
            }
        }
    }

    private let dot = UIView()

    /// Sets a first paragraph out of sight, once: the first text view of the
    /// process also loads what every later one shares.
    static func warmUp() {
        guard !isWarm else { return }
        isWarm = true
        let view = JerreaderParagraphTextView()
        view.attributedText = JerreaderParagraphLayout.attributedText(
            "译文",
            font: view.dotFont,
            furigana: false,
            language: .simplifiedChinese,
            lineSpacing: 5,
            reservesStreamingDot: true
        )
        view.frame.size = view.sizeThatFits(CGSize(width: 320, height: CGFloat.greatestFiniteMagnitude))
        view.layoutIfNeeded()
    }

    private static var isWarm = false

    convenience init() {
        self.init(frame: .zero, textContainer: nil)
    }

    override init(frame: CGRect, textContainer: NSTextContainer?) {
        super.init(frame: frame, textContainer: textContainer)
        backgroundColor = .clear
        isEditable = false
        isSelectable = true
        isScrollEnabled = false
        textContainerInset = .zero
        self.textContainer.lineFragmentPadding = 0
        adjustsFontForContentSizeCategory = false
        dataDetectorTypes = []
        // A long press selects; it does not pick the text up to drag.
        textDragInteraction?.isEnabled = false
        setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        dot.isUserInteractionEnabled = false
        dot.isHidden = true
        dot.layer.cornerRadius = JerreaderParagraphLayout.streamingDotSize / 2
        dot.backgroundColor = dotColor
        dot.isAccessibilityElement = false
        addSubview(dot)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

#if DEBUG
    private var copiedSelectionLength = 0
    override func copy(_ sender: Any?) {
        let probing = ProcessInfo.processInfo.arguments.contains("--jerreader-resize-selection")
        guard probing, let range = selectedTextRange, let part = text(in: range), !part.isEmpty else {
            super.copy(sender)
            return
        }
        let count = UIPasteboard.general.changeCount
        super.copy(sender)
        if UIPasteboard.general.changeCount != count && UIPasteboard.general.string == part {
            copiedSelectionLength = part.utf16.count
        }
    }

    // Expose only geometry and lengths for the generated test sample. Use
    // UITextInput to avoid changing the text engine when reading geometry.
    private func windowSelectionReport() -> String {
        var viewport = bounds
        var parent = superview
        while let container = parent {
            if container.clipsToBounds || container is UIScrollView {
                viewport = viewport.intersection(convert(container.bounds, from: container))
            }
            parent = container.superview
        }
        let full = textStorage.length - (showsStreamingDot ? 2 : 0)
        let rects = selectedTextRange.map { selectionRects(for: $0) } ?? []
        let handles = [rects.contains { $0.containsStart }, rects.contains { $0.containsEnd }].filter { $0 }.count
        var point = CGPoint.zero
        let meaning = accessibilityIdentifier == "word-window-meanings"
        if !viewport.isNull && viewport.height >= (meaning ? 16 : 6),
           let pos = closestPosition(to: CGPoint(x: viewport.minX + 23, y: viewport.minY + min(meaning ? 24 : 9, viewport.height * 0.5))) {
            let caret = caretRect(for: pos)
            let line = viewport.intersection(caret.insetBy(dx: -4, dy: 0))
            if !line.isNull && line.height >= (meaning ? 14 : 4) {
                point = convert(CGPoint(x: line.midX, y: line.midY), to: nil)
            }
        }
        return [full, selectedRange.length, handles, copiedSelectionLength,
                Int(point.x.rounded()), Int(point.y.rounded()), showsStreamingDot ? 1 : 0]
            .map { String($0) }.joined(separator: ",")
    }
#endif

    /// The label carries the text; the value would read it a second time.
    /// (A UI test of 原文点词对照 asks for where each character is instead.)
    override var accessibilityValue: String? {
        get {
#if DEBUG
            let arguments = ProcessInfo.processInfo.arguments
            if arguments.contains("--jerreader-resize-selection") {
                return windowSelectionReport()
            }
            if arguments.contains("--jerreader-d26-layout"),
               arguments.contains("--jerreader-mock-translation-ui-test"),
               arguments.contains("--jerreader-mock-long-translation"),
               textStorage.string.contains("译文，不出自任何书籍，只用来让浮窗") {
                return d26LayoutReport()
            }
            if arguments.contains("--jerreader-check-ink-selection") {
                let selected = selectedRange
                return selected.location != NSNotFound && selected.length > 0 && selected.length < textStorage.length
                    ? "partial-\(selected.length)" : "no-partial-selection"
            }
#endif
            return exposesCharacterGeometry ? characterGeometry() : nil
        }
        set {}
    }

#if DEBUG
    /// Read the live, settled view. Accessing UITextView.layoutManager here would
    /// switch a TextKit 2 view to TextKit 1 and invalidate the observation.
    private func d26LayoutReport() -> String {
        let source = textStorage.string as NSString
        let all = NSRange(location: 0, length: source.length)
        let languageKey = NSAttributedString.Key(kCTLanguageAttributeName as String)
        let rubyKey = NSAttributedString.Key(kCTRubyAnnotationAttributeName as String)
        let padding = textContainer.lineFragmentPadding
        var log = [
            "E4 container=\(textContainer.size.width) usable=\(textContainer.size.width - 2 * padding) "
                + "bounds=\(bounds.width) inset=\(textContainerInset) padding=\(padding) "
                + "exclusions=\(textContainer.exclusionPaths.count) TextKit=\(textLayoutManager == nil ? 1 : 2)",
            "selection=\(selectedRange) detectors=\(dataDetectorTypes.rawValue) "
                + "preferred=\(Locale.preferredLanguages.first ?? "-") UTF16=\(source.length)",
            "streaming=\(showsStreamingDot) dotHidden=\(dot.isHidden) dotFrame=\(dot.frame) "
                + "thinSpace=\(source.range(of: "\u{2009}")) attachment=\(source.range(of: "\u{FFFC}"))"
        ]
        textStorage.enumerateAttributes(in: all, options: []) { attributes, run, _ in
            let font = attributes[.font] as? UIFont
            let style = attributes[.paragraphStyle] as? NSParagraphStyle
            let keys = attributes.keys.map(\.rawValue).sorted().joined(separator: ",")
            let language = attributes[languageKey] as? String ?? "unspecified"
            let mode = style.map { String($0.lineBreakMode.rawValue) } ?? "-"
            log.append("run=\(run) lang=\(language) font=\(font?.fontName ?? "-")@\(font?.pointSize ?? 0) "
                + "mode=\(mode) strategy=\(style?.lineBreakStrategy.rawValue ?? 0) "
                + "highlight=\(attributes[.backgroundColor] != nil) link=\(attributes[.link] != nil) "
                + "ruby=\(attributes[rubyKey] != nil) keys=\(keys)")
        }

        // UITextInput's word spans are evidence about its tokenizer, not a claim
        // about private line-break rules. Report the rendered lines independently.
        func unit(at index: Int, _ granularity: UITextGranularity) -> String {
            guard let pos = position(from: beginningOfDocument, offset: index),
                  let range = tokenizer.rangeEnclosingPosition(pos, with: granularity, inDirection: .storage(.forward))
            else { return "unavailable" }
            let start = offset(from: beginningOfDocument, to: range.start)
            let end = offset(from: beginningOfDocument, to: range.end)
            return "\(start)..<\(end) \(text(in: range) ?? "")"
        }
        func glyphOrigin(at index: Int) -> String {
            guard let start = position(from: beginningOfDocument, offset: index),
                  let end = position(from: start, offset: 1),
                  let range = textRange(from: start, to: end) else { return "unavailable" }
            return String(describing: firstRect(for: range).origin)
        }
        var search = all
        while search.length > 0 {
            let match = source.range(of: "浮窗", options: [], range: search)
            guard match.location != NSNotFound else { break }
            let i = match.location
            let before = unit(at: max(0, i - 1), .line)
            let after = unit(at: i, .line)
            log.append("浮窗@\(i) 让=\(glyphOrigin(at: max(0, i - 1))) 浮=\(glyphOrigin(at: i)) 窗=\(glyphOrigin(at: i + 1)) "
                + "words=[\(unit(at: i, .word))][\(unit(at: i + 1, .word))] "
                + "line=\(before)" + (before == after ? "" : " | \(after)"))
            search = NSRange(location: NSMaxRange(match), length: source.length - NSMaxRange(match))
        }
        return log.joined(separator: "\n")
    }
#endif

    /// Debug builds with `--jerreader-mock-alignment-ui-test`: the value is
    /// "index:x,y,w,h;..." of every character in screen points.
    var exposesCharacterGeometry = false

    private func characterGeometry() -> String {
        var parts: [String] = []
        let count = textStorage.length
        for index in 0 ..< count {
            guard let start = position(from: beginningOfDocument, offset: index),
                  let end = position(from: start, offset: 1),
                  let range = textRange(from: start, to: end)
            else { continue }
            let rect = convert(firstRect(for: range), to: nil)
            guard rect.width.isFinite, !rect.isEmpty else { continue }
            parts.append(String(format: "%d:%.0f,%.0f,%.0f,%.0f", index, rect.minX, rect.minY, rect.width, rect.height))
        }
        return parts.joined(separator: ";")
    }

    /// The UTF-16 offset of the character under `point` (this view's own
    /// coordinates); nil on empty space: past the end of a line, between
    /// paragraphs, or outside the text.
    func characterOffset(at point: CGPoint) -> Int? {
        guard let range = characterRange(at: point), !range.isEmpty else { return nil }
        let rect = firstRect(for: range)
        guard rect.width.isFinite, rect.insetBy(dx: -3, dy: -6).contains(point) else { return nil }
        return offset(from: beginningOfDocument, to: range.start)
    }

    /// Paints `ranges` as the background of those characters. The text's
    /// attributes are changed in place, never reset, so a selection stays.
    func applyHighlights(
        _ ranges: [NSRange],
        color: UIColor,
        coordinator: JerreaderParagraphText.Coordinator,
        scrollsIntoView: Bool
    ) {
        let length = textStorage.length
        let wanted = ranges.compactMap { range -> NSRange? in
            guard range.location >= 0, range.length > 0, range.location < length else { return nil }
            return NSRange(location: range.location, length: min(range.length, length - range.location))
        }
        if wanted == coordinator.appliedHighlights { return }
        coordinator.appliedHighlights = wanted
        let whole = NSRange(location: 0, length: length)
        textStorage.beginEditing()
        if length > 0 { textStorage.removeAttribute(.backgroundColor, range: whole) }
        for range in wanted { textStorage.addAttribute(.backgroundColor, value: color, range: range) }
        textStorage.endEditing()
        guard scrollsIntoView, let first = wanted.first else { return }
        revealWhenLaidOut(first)
    }

    /// Brings `range` into the window of the scroll view this text sits in,
    /// once the text has its size (the card scrolls its translation).
    private func revealWhenLaidOut(_ range: NSRange) {
        DispatchQueue.main.async { [weak self] in
            guard let self, window != nil,
                  let start = position(from: beginningOfDocument, offset: range.location),
                  let end = position(from: start, offset: range.length),
                  let textRange = textRange(from: start, to: end)
            else { return }
            var scroller: UIView? = superview
            while let candidate = scroller, !(candidate is UIScrollView) { scroller = candidate.superview }
            guard let scrollView = scroller as? UIScrollView else { return }
            let rect = convert(firstRect(for: textRange), to: scrollView).insetBy(dx: 0, dy: -12)
            guard rect.width.isFinite, rect.height.isFinite else { return }
            scrollView.scrollRectToVisible(rect, animated: true)
        }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        placeDot()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        updateDotAnimation()
    }

    /// Over the clear mark at the end of the text, sitting on the baseline.
    private func placeDot() {
        guard showsStreamingDot,
              let start = position(from: endOfDocument, offset: -1),
              let range = textRange(from: start, to: endOfDocument),
              let mark = selectionRects(for: range).map(\.rect).first(where: { !$0.isEmpty && $0.minX.isFinite })
        else {
            dot.isHidden = true
            return
        }
        let size = JerreaderParagraphLayout.streamingDotSize
        let baseline = mark.minY + dotFont.ascender
        dot.frame = CGRect(x: mark.midX - size / 2, y: baseline - size, width: size, height: size)
        dot.isHidden = false
        bringSubviewToFront(dot)
    }

    /// 0.35 → 1 → 0.35, 0.9s each way, eased in and out; still and whole
    /// with Reduce Motion.
    private func updateDotAnimation() {
        dot.layer.removeAnimation(forKey: "pulse")
        guard showsStreamingDot, pulsesDot, window != nil else {
            dot.layer.opacity = 1
            return
        }
        let pulse = CABasicAnimation(keyPath: "opacity")
        pulse.fromValue = 0.35
        pulse.toValue = 1
        pulse.duration = 0.9
        pulse.autoreverses = true
        pulse.repeatCount = .infinity
        pulse.timingFunction = CAMediaTimingFunction(name: .easeInEaseOut)
        pulse.isRemovedOnCompletion = false
        dot.layer.add(pulse, forKey: "pulse")
    }
}

/// Only the turning sheet is decorative. The original selectable output stays mounted.
private nonisolated struct TranslationLeaf: View, Animatable {
    var degrees: Double
    let text: String
    let wide: Bool
    var animatableData: Double { get { degrees } set { degrees = newValue } }
    var body: some View {
        let angle = degrees.truncatingRemainder(dividingBy: 180)
        let axis = (x: CGFloat(wide ? 0 : 1), y: CGFloat(wide ? 1 : 0), z: CGFloat.zero)
        Text(text).font(.body).foregroundStyle(JerreaderTheme.color(\.paperText))
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading).padding(16)
            .background(JerreaderTheme.paper, in: RoundedRectangle(cornerRadius: 12))
            .rotation3DEffect(.degrees(angle > 90 ? 180 : 0), axis: axis, perspective: 0)
            .rotation3DEffect(.degrees(wide ? angle : -angle), axis: axis, anchor: wide ? .leading : .top, perspective: 0.45)
            .opacity(min(1, angle / 12, (180 - angle) / 22))
    }
}
