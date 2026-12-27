import Foundation
import Observation
import OSLog
import UIKit
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
import SwiftData
@preconcurrency import Translation

/// Observed by SwiftUI through the Observation framework: a view redraws only
/// when a property it actually read changes, instead of on every change of
/// any published property as with `ObservableObject`. Bookkeeping state no
/// view reads (tasks, caches, identifiers) is `@ObservationIgnored`, just as
/// it was never published before.
@MainActor
@Observable
final class EPUBReaderViewModel {
    private(set) var loadState: ReaderLoadState = .loading
    private(set) var controller: (any PublicationReaderController)?
    private(set) var outline: [ReaderOutlineItem] = []
    private(set) var chapterTitle: String
    private(set) var progress: Double = 0
    /// Counts the places arrived at, for 回到原处 (3.0.0 SPEC 9.6).
    private(set) var pageTurnCount = 0
    private(set) var bookmarks: [ReadingBookmarkRecord] = []
    private(set) var annotations: [ReadingAnnotationRecord] = []
    private(set) var isCurrentLocationBookmarked = false
    private(set) var bookmarkPageKey = ""
    let searchModel = ReaderSearchModel()
    let companion: ReaderCompanionModel
    var searchResults: [ReaderSearchResult] { searchModel.results }
    var isSearching: Bool { searchModel.isSearching }
    var searchPhase: ReaderSearchPhase { searchModel.phase }
    var searchErrorMessage: String? { searchModel.errorMessage }
    var lastSearchQuery: String { searchModel.lastQuery }
    /// Whether the reader asked for its bars. In the standard layout the bars
    /// never leave the screen, so read `isChromeVisible` to know what shows.
    var controlsVisible = true
    /// Standard keeps the bars and lays the page out between them; immersive
    /// gives the page the whole screen and shows the bars only on request.
    private(set) var layoutMode: ReaderLayoutMode
    var isChromeVisible: Bool {
        layoutMode == .standard || controlsVisible
    }
    var readerAlertMessage: String?
    private(set) var readerActivityMessage: String?

    private(set) var fontSize: Double
    private(set) var theme: ReaderThemeChoice
    private(set) var fontChoice: ReaderFontChoice
    private(set) var lineHeight: Double
    private(set) var paragraphSpacing: Double
    private(set) var pageMargins: Double
    private(set) var customBackgroundHex: String
    private(set) var customSelectionColorHex: String
    private(set) var textOrientation: ReaderTextOrientationChoice
    private(set) var readingMode: ReaderReadingMode
    private(set) var publicationLayout: ReaderPublicationLayout
    private(set) var isPageLocked = true

    private(set) var translationConfiguration: TranslationSession.Configuration?
    private(set) var translationState: ReaderTranslationState = .idle
    /// The translation so far while an AI model streams it (2.1.0). The card
    /// shows it while `translationState` stays `.loading`, so the card's
    /// phase, height animation and success haptic wait for the whole answer.
    private(set) var streamingTranslation: ReaderStreamingText?
    /// The translation card's AI bar (2.1.0).
    let cardAI = ReaderCardAIModel()
    /// A comic's page direction as the reader now has it (2.2.0); nil for
    /// other books.
    private(set) var comicReadingDirection: ComicReadingDirection?
    /// 让 AI 看图 on a comic card (2.2.0), for the card it was asked on.
    private(set) var comicVision: ReaderComicVisionState?
    @ObservationIgnored private var comicVisionTask: Task<Void, Never>?
    /// Sound-effect dictionary lookup shown inline on a comic card (2.2.0).
    private(set) var comicSoundLookup: ReaderComicSoundLookup?
    private(set) var comicSoundLookupPendingRequestID: UUID?
    @ObservationIgnored private var comicSoundLookupTask: Task<Void, Never>?
    private(set) var comicLearnedRevision = 0
    /// The notice above a comic about its 改字 and 这不是字, with 撤销 or
    /// 重试 (2.2.2); `comicStateNoticeSerial` tells two equal notices apart.
    private(set) var comicStateNotice: ComicStateNotice?
    private(set) var comicStateNoticeSerial = 0
    /// A comic tap is being read and has taken a moment: 正在识字… with
    /// 取消, 框选 and 手输 shows (2.2.3 §4).
    private(set) var isComicReading = false
    /// The 手输 dialog: the reader types the text a read could not give.
    /// Since 2.6.0 only a fallback: 手输 opens the card's 输入原文 instead.
    var isComicTypedEntryPresented = false
    /// Whether the text 手输 takes is remembered for the block the tap found.
    private(set) var comicTypedEntryRemembers = false
    /// 原文 on a comic card (2.6.0): the reading shows in a section under
    /// the translation. Closed again when the card closes.
    private(set) var isComicSourceExpanded = false
    /// 注音 in that section: kana over the reading, for this reading session.
    private(set) var comicSourceShowsFurigana = false
    /// 源语言 and 目标语言 chosen in the card's 原文 section (2.9.0): for the
    /// card on screen only, so they never touch 翻译设置. They go with the
    /// card: another card, or none, drops them (`beginNewTranslationCard`),
    /// while 原文修订 and a new reading of the same block keep them.
    private(set) var cardSourceChoiceOverride: TranslationSourceLanguageChoice?
    private(set) var cardTargetLanguageOverride: LanguageCode?
    /// Set while a request for the card on screen is made from that same card
    /// (原文修订, a block read again in another language), so it keeps the two
    /// choices above.
    @ObservationIgnored private var keepsCardLanguageChoices = false
    @ObservationIgnored private var cardRereadTask: Task<Void, Never>?
    /// 修订 in the 原文 section (原文修订, or 输入原文 for 手输, 2.6.0): the
    /// reading is being typed in; nil while it is shown as read.
    private(set) var comicSourceRevision: ReaderComicSourceRevision?
    /// What was typed in 原文修订, by page and block, for this reading: a
    /// draft left by tapping another balloon is there again next time.
    @ObservationIgnored fileprivate var comicSourceDrafts: [String: String] = [:]
    @ObservationIgnored private var comicStateNoticeTask: Task<Void, Never>?
    /// 原文点词对照 (2.10.0): one controller per translation, kept by its text
    /// while the book is open, and the one port they ask through.
    @ObservationIgnored fileprivate var alignmentControllers: [String: TapWordAlignmentController] = [:]
    @ObservationIgnored fileprivate var alignmentAIPort: AlignmentAIPort?
    /// 整页翻译 on a comic (2.5.0): what shows for the page on screen.
    private(set) var comicPageTranslation = ComicPageTranslationStatus()
    /// 整页翻译这一页？: the page it asks about and what it says.
    private(set) var comicPageTranslationConfirmation: ReaderComicPageTranslationConfirmation?
    var isComicPageTranslationConfirmationPresented = false
    /// The service the confirmation names, used once the reader confirms.
    @ObservationIgnored fileprivate var comicPageTranslationPendingProvider: ComicPageTranslationProvider?
    /// Each tap of 整页翻译 gets a number: what its kept translations turn
    /// out to be only counts for the newest one.
    @ObservationIgnored fileprivate var comicPageTranslationAskSerial = 0
    /// The page the newest tap asked about, until it is confirmed or cancelled.
    @ObservationIgnored fileprivate var comicPageTranslationAskedPage: Int?
    /// 重新翻译 on a comic card: its answer replaces the page's translation
    /// of the block (2.5.0).
    @ObservationIgnored fileprivate var comicRetranslationRequestID: UUID?
    /// The system translator's session for 整页翻译, apart from the card's
    /// (`translationConfiguration`), so a page and a card never wait on each other.
    private(set) var pageTranslationConfiguration: TranslationSession.Configuration?
    /// The page the system translator is to translate once its session comes.
    @ObservationIgnored fileprivate var applePageJob: ReaderApplePageJob?
    /// 「第 N 次查 · 上次 MM-dd」 of a one-word card's word (2.1.0 §8); the
    /// card does not draw it, the lookup sheet opened from it does.
    private(set) var currentLookupHint: String?
    /// 上次见 (2.7.0): another place the card's word was met, for the line under its translation.
    private(set) var cardPreviousEncounter: ReaderPreviousEncounter?
    /// How often the one word of this card has been looked up, this card included.
    private(set) var currentLookupCount = 0
    /// 「本章还剩约 N 分钟」 under the progress row (2.1.0 §9); nil shows nothing.
    private(set) var chapterTimeEstimate: String?
    private(set) var translationAnchorFrame: CGRect?
    private(set) var isSpeakingTranslationSource = false
    private(set) var speechRate: Double
    private(set) var isCurrentTranslationFavorite = false
    private(set) var isCurrentSelectionInVocabulary = false
    private(set) var isAddingCurrentSelectionToVocabulary = false
    private(set) var isExpandingCrossPageTranslation = false
    private(set) var isTranslationRetryCoolingDown = false
    private(set) var isCurrentSelectionAnnotated = false
    var presentedAnnotationEditor: ReaderAnnotationEditorDraft?
#if DEBUG
    private(set) var cardServiceAttempts = 0
#endif
    private(set) var contextExplanationState: ReaderContextExplanationState = .idle
    var isShowingContextExplanation = false
    private(set) var isQuickSentenceTranslationEnabled: Bool
    private(set) var isQuickTranslationIndicatorVisible: Bool
    private(set) var quickTranslationUnit: ReaderQuickTranslationUnit
    private(set) var disablesTapPageTurnsDuringQuickTranslation: Bool
    private(set) var isPDFPaperModeEnabled: Bool

    private let initialLocatorJSON: String?
    private let initialComicPage: Int?
    /// 回到原文 from a comic's word or line (2.7.0): the balloon to outline for
    /// about a second once its page is on screen.
    private let initialFlashRegion: LearningRegion?
    let book: BookRecord
    let translationSettings: TranslationSettingsStore
    static let maxTranslationCharacterCount = 2_000

    var presentedTranslationRequest: ReaderTranslationRequest? {
        translationState.request
    }

    var canRetryTranslation: Bool {
        guard !isTranslationRetryCoolingDown else { return false }
        switch translationState {
        case .success:
            return true
        case let .failure(_, error):
            return error.canRetry
        case .idle, .loading:
            return false
        }
    }

    /// The window carries 划线 and 拷贝 (a long press made it).
    var offersSelectionActionRow: Bool {
        ReaderWindowActionRowMetrics.isOffered(for: translationState.request?.trigger)
    }

    var canAnnotateCurrentSelection: Bool {
        guard let request = translationState.request else { return false }
        return request.annotationLocatorJSON != nil
            && request.trigger != .crossPageExpansion
    }

    var canExpandTranslationAcrossPage: Bool {
        guard !isComicBook, let request = translationState.request else { return false }
        return request.trigger != .crossPageExpansion
            && !isExpandingCrossPageTranslation
    }

    /// Whether 更多 offers 扩展跨页句段 (2.5.0): only for a sentence a page
    /// edge seems to cut (`ReaderCrossPageTranslationResolver
    /// .touchesPageEdge`), never for a single word or a passage already
    /// expanded, and greyed out while it expands. Android's card asks the
    /// same of the shared resolver.
    var offersCrossPageExpansion: Bool {
        guard !isComicBook, let request = translationState.request else { return false }
        if isExpandingCrossPageTranslation { return true }
        guard request.trigger != .crossPageExpansion else { return false }
        var language = request.sourceLanguage
        if case let .success(_, result, _) = translationState {
            language = result.sourceLanguage
        }
        let key = [
            request.id.uuidString,
            language?.rawValue ?? "",
        ].joined(separator: "\u{1F}")
        if let cached = crossPageEdgeCache, cached.key == key {
            return cached.touches
        }
        let judged = language
            ?? ReaderLanguageDetector.detect(text: request.sourceText, bookLanguage: book.language)
        // A short fragment such as 「彼はそう言って」 is not a word (2.5.0):
        // the resolver's own rule, the same as Android's.
        let touches = ReaderCrossPageTranslationResolver.offersExpansion(
            sourceText: request.sourceText,
            contextText: expansionContext(for: request),
            language: judged
        )
        crossPageEdgeCache = (key, touches)
        return touches
    }

    /// `offersCrossPageExpansion` of the card shown, worked out once: the
    /// sentence segmenter is too slow to run on every redraw of the menu.
    @ObservationIgnored private var crossPageEdgeCache: (key: String, touches: Bool)?

    var canAddCurrentSelectionToVocabulary: Bool {
        if isComicBook && (recordedLookupCardID != translationCardID || countedCardLookupKey == nil) {
            return false
        }
        guard case let .success(request, _, _) = translationState else {
            return false
        }
        return ReaderVocabularyCandidate.term(
            from: request.sourceText,
            language: request.sourceLanguage
        ) != nil
    }

    /// Whether 更多 offers 查词典 (2.5.0): on a comic's card, and on a book's
    /// card that holds a single word (`ReaderVocabularyCandidate`), whether
    /// or not its translation came; never on a sentence's. Android's card
    /// asks the same.
    var offersDictionaryLookup: Bool {
        guard let request = translationState.request else { return false }
        if comicCardSourceText != nil { return true }
        guard !isComicBook else { return false }
        return ReaderVocabularyCandidate.term(
            from: request.sourceText,
            language: request.sourceLanguage
        ) != nil
    }

    var isJapaneseBook: Bool {
        book.language?.lowercased().hasPrefix("ja") == true
    }

    var isReflowableBook: Bool {
        book.format.usesReflowableReader
    }

    /// A comic (2.2.0): pictures a page, read by `ComicReaderViewController`.
    var isComicBook: Bool {
        book.format == .comic
    }

    var fontPointSize: Double {
        ReaderFontSizing.pointSize(fromScale: fontSize)
    }

    var supportsQuickSentenceTranslation: Bool {
        controller?.supportsQuickSentenceTranslation ?? book.format.usesReflowableReader
    }

    private let modelContext: ModelContext
    private let publicationServiceFactory: () -> any ReaderPublicationOpening
    private let loadTiming: ReaderLoadTiming
    private let translationCache: TranslationCacheStore
    private let translationFavorites: TranslationFavoriteStore
    private let bookmarkStore: ReadingBookmarkStore
    private let annotationStore: ReadingAnnotationStore
    private let speechService: any SpeechService
    private let lexicalLookupService: any LexicalLookupService
    private let translationTiming: ReaderTranslationTiming
    private let quickTranslationIndicatorTiming: ReaderQuickTranslationIndicatorTiming
    private let backendTranslationServiceFactory:
        (BackendTranslationConfiguration) -> any TranslationService
    @ObservationIgnored private var publication: Publication?
    @ObservationIgnored private var activePublicationService: (any ReaderPublicationOpening)?
    @ObservationIgnored private var pendingLocator: Locator?
    @ObservationIgnored private var currentLocator: Locator?
    // The first location reported by the live navigator can differ from
    // the persisted one after reflow. Compare only reading coordinates.
    @ObservationIgnored private var openingLocator: Locator?

    var onOpeningScreen: Bool {
        guard let first = openingLocator, let current = currentLocator else { return true }
        guard first.href.string == current.href.string,
              first.locations.position == current.locations.position else { return false }
        let start = first.locations.progression ?? first.locations.totalProgression ?? 0
        let now = current.locations.progression ?? current.locations.totalProgression ?? 0
        return abs(start - now) < 0.000001
    }
#if DEBUG
    /// When the reader last reported a location, for the selection UI
    /// test's wait for a settled page (2.5.0).
    @ObservationIgnored private var selectionUITestLastLocationAt: Date?
#endif
    @ObservationIgnored private var saveTask: Task<Void, Never>?
    @ObservationIgnored private var backendTranslationTask: Task<Void, Never>?
    @ObservationIgnored private var translationWatchdogTask: Task<Void, Never>?
    @ObservationIgnored private var translationWatchdogRequestID: UUID?
    /// When the card's translation was asked for, so its first streamed text
    /// and its end are logged with how long they took (2.2.3 §4).
    @ObservationIgnored private var translationStopwatch: (requestID: UUID, started: ContinuousClock.Instant, firstText: Bool)?
    /// The deltas of the AI translation in flight, which keep its watchdog waiting.
    @ObservationIgnored private var translationStreamActivity: (requestID: UUID, activity: AIStreamActivity)?
    @ObservationIgnored private var translationThrottle: (requestID: UUID, throttle: AIPartialTextThrottle)?
    @ObservationIgnored private var inFlightTranslationRequestID: UUID?
    @ObservationIgnored private var translationRetryCooldownTask: Task<Void, Never>?
    @ObservationIgnored private var quickTranslationIndicatorAutoExitTask: Task<Void, Never>?
    @ObservationIgnored private var chromeAutoHideTask: Task<Void, Never>?
    /// Tests shorten this; the app always uses the shared default.
    @ObservationIgnored var chromeAutoHideDelay = ReaderInterfaceDefaults.immersiveChromeAutoHideDelay
    @ObservationIgnored private var isChromeAutoHideSuspended = false
    @ObservationIgnored private var contextExplanationTask: Task<Void, Never>?
    @ObservationIgnored private var contextExplanationWatchdogTask: Task<Void, Never>?
    @ObservationIgnored private var crossPageExpansionTask: Task<Void, Never>?
    @ObservationIgnored private var crossPageExpansionRequestID: UUID?
    /// 先接入一个 AI 模型 was opened by 更多 › AI 解读 (2.5.0): once a model is
    /// set up there, the explanation page opens.
    @ObservationIgnored var opensAIReadingAfterSetup = false
    var isShowingContextualLookup = false
    /// The word a short tap looked up. The lookup sheet opens on it instead
    /// of the translation card's text; nil once that sheet has gone.
    private(set) var shortTapLookup: ReaderShortTapLookup?
    /// The word window a short tap on a word opens (2.10.0 SPEC 2.3): the
    /// word card. 详细 opens the lookup sheet from it.
    private(set) var wordWindow: ReaderWordWindowState?
    private(set) var isSpeakingWordWindow = false
    @ObservationIgnored private var wordWindowTask: Task<Void, Never>?
    /// 本句义 (R3 第一组补齐): the call about a second after the card's answer; the answers by word and sentence.
    @ObservationIgnored private var senseFollowTask: Task<Void, Never>?
    @ObservationIgnored private var senseFollowCache: [String: String] = [:]
    /// Tests stand a `MockLearningText` in and shorten the second.
    @ObservationIgnored var senseFollowerOverride: WordSenseFollower?
    @ObservationIgnored var senseFollowDelay: Duration = WordSenseFollower.delay
    @ObservationIgnored private var wordWindowLedger = ReaderWordWindowLedger()
    /// What the window on screen counted its word under.
    @ObservationIgnored private var wordWindowRecord: ReaderWordWindowRecord?
    @ObservationIgnored private var wordWindowEncounter: ReaderEncounterContext?
    @ObservationIgnored private var wordSpeechID: UUID?
    /// The count the window made, handed to the lookup sheet 详细 opens so it
    /// does not count the word again; gone with that sheet.
    @ObservationIgnored private var shortTapCountedLookup: CardCountedLookup?
    @ObservationIgnored private var vocabularyLookupTask: Task<Void, Never>?
    @ObservationIgnored private var speechPlaybackID: UUID?
    @ObservationIgnored private var contextExplanationCache: [String: ContextExplanationResult] = [:]
    @ObservationIgnored private var translationRetryDeadlines:
        [ReaderTranslationRetryIdentity: ContinuousClock.Instant] = [:]
    @ObservationIgnored private var readingSessionStartedAt: Date?
    /// One per translation card: a retry or another source language keeps
    /// it, a new sentence or a closed card replaces it (2.1.0 §8).
    @ObservationIgnored private var translationCardID = UUID()
    @ObservationIgnored private var recordedLookupCardID: UUID?
    /// The lookup key of the word `recordedLookupCardID`'s card counted,
    /// once its lookup has been recorded.
    private var countedCardLookupKey: String?
    /// The card's lookup hint before the status and the review note (2.7.0).
    @ObservationIgnored private var currentLookupBaseHint: String?
    @ObservationIgnored private var currentLookupRelooked = false
    @ObservationIgnored private var lookupWasKnown = false
    /// The card's own dictionary lookup of its word, which 加入生词本 waits
    /// for so the word is counted once.
    @ObservationIgnored private var cardLookupTask: (cardID: UUID, task: Task<Void, Never>)?
    /// Where each reading-order resource starts in the book (2.1.0 §9).
    @ObservationIgnored private var chapterStarts: [Double] = []
    @ObservationIgnored private var chapterEstimateTask: Task<Void, Never>?
    @ObservationIgnored private var loadAttemptID: UUID?
    @ObservationIgnored private var publicationOpenTask: Task<Publication, Error>?
    @ObservationIgnored private var loadWatchdogTask: Task<Void, Never>?
    @ObservationIgnored private var isClosed = false
    @ObservationIgnored private var isReadingSceneActive = false
    @ObservationIgnored private var hasReportedPersistenceFailure = false

    init(
        book: BookRecord,
        modelContext: ModelContext,
        speechService: any SpeechService = SystemSpeechService.shared,
        lexicalLookupService: any LexicalLookupService =
            OfflineFirstLexicalLookupService(),
        translationSettings: TranslationSettingsStore? = nil,
        initialLocatorJSON: String? = nil,
        initialComicPage: Int? = nil,
        flashRegion: LearningRegion? = nil,
        publicationService: (any ReaderPublicationOpening)? = nil,
        loadTiming: ReaderLoadTiming = .standard,
        translationTiming: ReaderTranslationTiming = .standard,
        quickTranslationIndicatorTiming: ReaderQuickTranslationIndicatorTiming = .standard,
        backendTranslationServiceFactory: @escaping
            (BackendTranslationConfiguration) -> any TranslationService = {
                BackendTranslationService(configuration: $0)
            }
    ) {
        self.initialLocatorJSON = initialLocatorJSON
        self.initialComicPage = initialComicPage
        self.initialFlashRegion = flashRegion
        self.book = book
        self.modelContext = modelContext
        self.speechService = speechService
        self.lexicalLookupService = lexicalLookupService
        if let publicationService {
            publicationServiceFactory = { publicationService }
        } else {
            // A retry must not reuse an AssetRetriever/PublicationOpener that
            // may still be unwinding from a timed-out Readium operation.
            publicationServiceFactory = { EPUBPublicationService() }
        }
        self.loadTiming = loadTiming
        self.translationTiming = translationTiming
        self.quickTranslationIndicatorTiming = quickTranslationIndicatorTiming
        let layoutMode = ReaderInterfaceDefaults.layoutMode()
        self.layoutMode = layoutMode
        controlsVisible = layoutMode == .standard
        self.backendTranslationServiceFactory = backendTranslationServiceFactory
        self.translationSettings = translationSettings ?? TranslationSettingsStore()
        let quickTranslationEnabled =
            self.translationSettings.quickSentenceTranslationEnabled
        isQuickSentenceTranslationEnabled = quickTranslationEnabled
        isQuickTranslationIndicatorVisible = quickTranslationEnabled
        quickTranslationUnit = self.translationSettings.quickTranslationUnit
        disablesTapPageTurnsDuringQuickTranslation = self.translationSettings
            .disablesTapPageTurnsDuringQuickTranslation
        isPDFPaperModeEnabled = book.readerPDFPaperModeEnabled
        translationCache = TranslationCacheStore(modelContext: modelContext)
        translationFavorites = TranslationFavoriteStore(modelContext: modelContext)
        bookmarkStore = ReadingBookmarkStore(modelContext: modelContext)
        annotationStore = ReadingAnnotationStore(modelContext: modelContext)
        chapterTitle = book.title
        companion = ReaderCompanionModel(bookID: book.id)
        fontSize = ReaderFontSizing.clampedScale(book.readerFontSize)
        theme = ReaderThemeChoice(rawValue: book.readerTheme) ?? .coolGray
        fontChoice = ReaderFontChoice(rawValue: book.readerFontFamily) ?? .serif
        lineHeight = min(max(book.readerLineHeight, 1.0), 2.2)
        paragraphSpacing = min(max(book.readerParagraphSpacing, 0.0), 2.0)
        pageMargins = min(max(book.readerPageMargins, 0.5), 2.0)
        customBackgroundHex = ReaderCustomBackground.normalizedHex(
            book.readerCustomBackgroundHex
        ) ?? ""
        customSelectionColorHex = ReaderCustomBackground.normalizedHex(
            book.readerCustomSelectionColorHex
        ) ?? ""
        speechRate = min(max(book.readerSpeechRate, 0.5), 2.0)
        textOrientation = ReaderTextOrientationChoice(
            rawValue: book.readerTextOrientation
        ) ?? .publication
        readingMode = ReaderReadingMode(
            scrollEnabled: book.readerScrollEnabled
        )
        publicationLayout = ReaderPublicationLayout(
            rawValue: book.readerDetectedPublicationLayout
        ) ?? .horizontalLTR
    }

    func load() async {
        await load(allowsAutomaticCancellationRetry: true)
    }

#if DEBUG
    func prepareSelectionUITestIfNeeded() async {
        let arguments = ProcessInfo.processInfo.arguments
        guard arguments.contains("--jerreader-selection-ui-test"),
              let publication,
              let controller = controller as? EPUBReaderViewController
        else { return }

        let requestedHref = arguments
            .first(where: { $0.hasPrefix("--jerreader-selection-test-href=") })?
            .split(separator: "=", maxSplits: 1)
            .last
            .map(String.init) ?? "part0005"
        guard let link = publication.readingOrder.first(where: {
            $0.href.localizedCaseInsensitiveContains(requestedHref)
        }) else { return }

        // The SwiftUI full-screen cover can call this while Readium is still
        // creating its pagination view. A single early `go` then returns
        // false even though the requested link is valid. Retry only in this
        // explicit UI-test hook so the physical gesture test waits for the
        // same ready state a user naturally reaches after the opening frame.
        var didNavigate = false
        // 2.10.0: `--jerreader-selection-test-progression=<0...1>` opens the
        // chapter that far in, for the real-book checks that cannot afford
        // to turn the pages before the one they need.
        let requestedProgression = arguments
            .first(where: { $0.hasPrefix("--jerreader-selection-test-progression=") })
            .flatMap { Double($0.dropFirst("--jerreader-selection-test-progression=".count)) }
        for _ in 0 ..< 120 {
            if await controller.navigator.go(to: link, options: .none) {
                didNavigate = true
                break
            }
            try? await Task.sleep(for: .milliseconds(50))
        }
        guard didNavigate else { return }
        controlsVisible = arguments.contains(
            "--jerreader-selection-controls-visible"
        )
        // 2.10.0 R2 (选区矩阵): `--jerreader-test-line-height=<1.0...2.2>` sets 行间距
        // before the page is settled and measured.
        if let spacing = arguments
            .first(where: { $0.hasPrefix("--jerreader-test-line-height=") })
            .flatMap({ Double($0.dropFirst("--jerreader-test-line-height=".count)) }) {
            updateLineHeight(spacing)
            try? await Task.sleep(for: .milliseconds(1500))
        }
        if arguments.contains("--jerreader-offline-translation-ui-test") {
            translationSettings.provider = .apple
            translationSettings.quickSentenceTranslationEnabled = true
            translationSettings.quickTranslationUnit = .sentence
            translationSettings.sourceLanguageChoice = .japanese
            translationSettings.targetLanguage = .simplifiedChinese
            UserDefaults.standard.set(false, forKey: ReaderInterfaceDefaults.japaneseFuriganaKey)
        }
        try? await Task.sleep(for: .milliseconds(300))
        // 2.5.0: a real book is laid out more than once on opening (first in
        // its own direction, then again in the submitted one), and each pass
        // reports a location; `receive(locator:)` closes a card on the next
        // one. A ruby picked, or the overlay test's card shown, before the
        // last pass is gone after it, so both wait for a settled page.
        await waitForSettledLocationForSelectionUITest()
        await controller.waitForSubmittedWritingModeForSelectionUITest()
        await waitForSettledLocationForSelectionUITest()
        // A writing-direction change can recreate the spread and reset its
        // offset. Locate the requested page only after the final layout is
        // ready, before exposing its glyphs to the UI test.
        if let requestedProgression {
            guard let base = await publication.locate(link) else { return }
            let target = base.copy(locations: { $0.progression = requestedProgression })
            guard await controller.navigator.go(to: target, options: .none) else { return }
            await waitForSettledLocationForSelectionUITest()
        }
        await controller.prepareSelectionUITestTarget()
        await waitForSettledLocationForSelectionUITest()
        prepareTranslationOverlayUITestIfNeeded(using: controller)
        // 2.10.0 R2: `--jerreader-select-five-lines` selects five lines of a block with furigana.
        if arguments.contains("--jerreader-select-five-lines") {
            let counts = await controller.selectFiveLinesForUITest {
                await self.waitForSettledLocationForSelectionUITest()
            }
            controller.noteSelectionUITestEvent("five-lines=" + (counts ?? "none"))
        }
    }

    /// Returns once the reader has reported no location for 1.5 seconds
    /// (at most 20 seconds).
    private func waitForSettledLocationForSelectionUITest() async {
        let start = Date()
        let deadline = start.addingTimeInterval(20)
        while Date() < deadline {
            let last = max(selectionUITestLastLocationAt ?? start, start)
            if Date().timeIntervalSince(last) >= 1.5 { return }
            try? await Task.sleep(for: .milliseconds(100))
        }
    }

    private func prepareTranslationOverlayUITestIfNeeded(
        using controller: EPUBReaderViewController
    ) {
        let arguments = ProcessInfo.processInfo.arguments
        guard let mode = arguments
            .first(where: {
                $0.hasPrefix("--jerreader-translation-overlay-ui-test=")
            })?
            .split(separator: "=", maxSplits: 1)
            .last
            .map(String.init),
            let windowBounds = controller.view.window?.bounds
        else { return }
        let targetFrame = controller.selectionUITestTargetFrameInWindow()
            ?? CGRect(
                x: windowBounds.width * 0.68,
                y: windowBounds.height * 0.34,
                width: 24,
                height: 260
            )

        var sourceFrame: CGRect
        switch mode {
        case "vertical", "vertical-left", "vertical-right":
            let width = max(targetFrame.width, 24)
            let height = min(max(windowBounds.height * 0.60, 420), 520)
            sourceFrame = CGRect(
                x: min(
                    max(targetFrame.midX - width / 2, 18),
                    windowBounds.width - width - 18
                ),
                y: max((windowBounds.height - height) / 2, 74),
                width: width,
                height: min(height, windowBounds.height - 148)
            )
            if mode == "vertical-left" { sourceFrame = CGRect(x: 24, y: 180, width: 24, height: 360) }
            else if mode == "vertical-right" { sourceFrame = CGRect(x: windowBounds.width - 48, y: 180, width: 24, height: 360) }
            publicationLayout = .verticalRTL
            textOrientation = .publication
        case "paragraph", "paragraph-top", "paragraph-bottom":
            sourceFrame = CGRect(
                x: 28,
                y: windowBounds.height * 0.56,
                width: max(windowBounds.width - 56, 1),
                height: min(170, windowBounds.height * 0.22)
            )
            if mode == "paragraph-top" { sourceFrame = CGRect(x: 28, y: 100, width: windowBounds.width - 56, height: 60) }
            else if mode == "paragraph-bottom" { sourceFrame = CGRect(x: 28, y: windowBounds.height - 220, width: windowBounds.width - 56, height: 60) }
            textOrientation = .horizontal
        default:
            return
        }

        let sourceText = String(
            repeating: "これは長い段落の翻译レイアウトを確認するための原文です。",
            count: 6
        )
        let translatedText = String(
            repeating: "这是用于验证长段落翻译浮窗的测试译文，内容超出固定视口后应在窗口内上下滚动，且浮窗不得遮挡原文。",
            count: 7
        )
        let request = ReaderTranslationRequest(
            id: UUID(),
            bookID: book.id,
            sourceText: sourceText,
            contextText: nil,
            sourceLanguage: .japanese,
            targetLanguage: .simplifiedChinese,
            provider: .apple,
            providerIdentifier: "ui-test",
            providerVersion: "1",
            locatorJSON: nil,
            annotationLocatorJSON: nil,
            annotationAnchorJSON: nil,
            selectionFrame: sourceFrame,
            focusFrame: mode.hasPrefix("vertical") ? sourceFrame : nil,
            trigger: .quickSentence,
            createdAt: Date()
        )
        let result = TranslationResult(
            sourceText: sourceText,
            translatedText: translatedText,
            sourceLanguage: .japanese,
            targetLanguage: .simplifiedChinese,
            providerIdentifier: "ui-test",
            providerVersion: "1",
            isFromCache: false
        )

        quickTranslationUnit = .paragraph
        controlsVisible = arguments.contains("--jerreader-selection-controls-visible")
        UserDefaults.standard.set(arguments.contains("--jerreader-furigana-ui-test"), forKey: ReaderInterfaceDefaults.japaneseFuriganaKey)
        translationConfiguration = nil
        translationAnchorFrame = sourceFrame
        translationState = .success(
            request: request,
            result: result,
            source: .mock
        )
        controller.installTranslationUITestSelection(frameInWindow: sourceFrame)
    }

    func installTranslationUITestCard(frameInWindow: CGRect) {
        // SwiftUI can deliver the outgoing frame after dismissTranslation has
        // removed both diagnostic views. Never reattach a dismissed card.
        guard translationState.request != nil,
              let controller = controller as? EPUBReaderViewController else {
            return
        }
        controller.installTranslationUITestCard(frameInWindow: frameInWindow)
    }
#endif

    private func load(allowsAutomaticCancellationRetry: Bool) async {
        // SwiftUI can reuse a presentation's StateObject after onDisappear()
        // has already called close(). Treat a later task as a fresh session
        // instead of leaving the old model permanently in `.loading`.
        if isClosed {
            isClosed = false
        }
        guard controller == nil, loadAttemptID == nil else { return }
        let attemptID = UUID()
        loadAttemptID = attemptID
        loadState = .loading
        startLoadWatchdog(for: attemptID)

        do {
            let publicationService = publicationServiceFactory()
            let openTask = Task { @MainActor [book] in
                try Task.checkCancellation()
                let publication = try await publicationService.open(book: book)
                guard !Task.isCancelled else {
                    publication.close()
                    publicationService.finishBookFileAccess()
                    throw CancellationError()
                }
                publicationService.reassertBookFileMetadata()
                return publication
            }
            publicationOpenTask = openTask
            let publication = try await withTaskCancellationHandler {
                try await openTask.value
            } onCancel: {
                openTask.cancel()
            }
            guard !isClosed, loadAttemptID == attemptID else {
                publication.close()
                publicationService.finishBookFileAccess()
                return
            }
            activePublicationService = publicationService
            let initialLocation: Locator?
            if isComicBook, initialComicPage != nil {
                // A saved page belongs to the selected balloon. The reading cursor may have moved.
                initialLocation = nil
            } else if let json = initialLocatorJSON ?? book.lastReadLocatorJSON {
                let saved = try? Locator(jsonString: json)
                if let saved,
                   publication.readingOrder.contains(where: {
                       $0.url().removingFragment().isEquivalentTo(
                           saved.href.removingFragment()
                       )
                   })
                {
                    initialLocation = saved
                } else {
                    // A stale locator can make Navigator initialization wait
                    // for a spine resource which no longer exists (for
                    // example after reimporting a converted document). Fall
                    // back to the first valid page and discard only the stale
                    // position, never the book itself.
                    initialLocation = nil
                    if initialLocatorJSON == nil {
                        book.lastReadLocatorJSON = nil
                        book.lastReadProgress = 0
                    } else {
                        readerAlertMessage = "保存的原句位置已失效，已打开书籍首页。"
                    }
                }
            } else {
                initialLocation = nil
            }

            if book.format.usesReflowableReader {
                // Re-read the publication styles on open. Older releases can
                // have cached `.horizontalLTR` before vertical CSS detection
                // was complete; trusting that cache forever makes the new
                // adjacent floating-window layout impossible to reach for existing books.
                let detectedLayout =
                    await JapanesePublicationLayoutDetector.detect(
                        in: publication,
                        fallbackLanguage: book.language
                    )
                publicationLayout = detectedLayout
                book.readerDetectedPublicationLayout = detectedLayout.rawValue
#if DEBUG
                // The card-AI frames (2.1.0 §11) want the sample text in
                // vertical columns too, and it has no vertical styles of
                // its own: this launch reads it as a vertical publication
                // in its original layout. The book's record keeps what was
                // detected and its own 排版方向, so the next launch is as
                // before.
                if ProcessInfo.processInfo.arguments.contains("--jerreader-sample-vertical-ui-test") {
                    publicationLayout = .verticalRTL
                    textOrientation = .publication
                }
#endif
            }

            let controller: any PublicationReaderController
            do {
                if book.format == .comic {
                    guard let fileURL = publicationService.openedBookFileURL else {
                        throw ReaderError.missingBookFile
                    }
                    // 竖向条漫 (2.6.0): a comic made as one (截图成册) says so;
                    // another opens as one when most of its pages are tall
                    // strips. The pages are only read, never changed.
                    var detectedComicDirection = ComicReadingDirection(
                        rawValue: book.readerDetectedPublicationLayout
                    )
                    if detectedComicDirection != .webtoon,
                       await ComicReaderViewController.opensAsWebtoon(
                           publication: publication,
                           bookFileURL: fileURL,
                           bookID: book.id,
                           localFileName: book.localFileName
                       )
                    {
                        detectedComicDirection = .webtoon
                    }
                    guard !isClosed, loadAttemptID == attemptID else {
                        throw CancellationError()
                    }
                    controller = try ComicReaderViewController(
                        publication: publication,
                        bookFileURL: fileURL,
                        initialLocation: initialLocation,
                        initialPageIndex: initialComicPage,
                        bookID: book.id,
                        bookLanguage: book.language,
                        detectedDirection: detectedComicDirection,
                        theme: theme,
                        customBackgroundHex: customBackgroundHex,
                        customSelectionColorHex: customSelectionColorHex
                    )
                } else if book.format == .pdf {
                    controller = try PDFReaderViewController(
                        publication: publication,
                        initialLocation: initialLocation,
                        theme: theme,
                        customBackgroundHex: customBackgroundHex,
                        customSelectionColorHex: customSelectionColorHex,
                        bookLanguage: book.language,
                        paperModeEnabled: isPDFPaperModeEnabled
                    )
                } else {
                    controller = try EPUBReaderViewController(
                        publication: publication,
                        initialLocation: initialLocation,
                        fontSize: fontSize,
                        theme: theme,
                        fontChoice: fontChoice,
                        lineHeight: lineHeight,
                        paragraphSpacing: paragraphSpacing,
                        pageMargins: pageMargins,
                        textOrientation: textOrientation,
                        publicationLayout: publicationLayout,
                        readingMode: readingMode,
                        customBackgroundHex: customBackgroundHex,
                        customSelectionColorHex: customSelectionColorHex,
                        bookLanguage: book.language
                    )
                }
            } catch {
                publication.close()
                publicationService.finishBookFileAccess()
                activePublicationService = nil
                if let readerError = error as? ReaderError {
                    throw readerError
                }
                throw ReaderError.navigatorUnavailable
            }
            controller.onLocationChange = { [weak self] locator in
                self?.receive(locator: locator)
            }
            controller.onSelectedText = { [weak self] payload in
                guard self?.presentedAnnotationEditor == nil else { return }
                if payload.trigger == .quickWord {
                    self?.requestWordLookup(for: payload)
                } else {
                    self?.requestTranslation(for: payload)
                }
            }
            controller.onSelectionFrameChange = { [weak self] frame in
                self?.receiveSelectionFrame(frame)
            }
            controller.onContentTap = { [weak self] in
                self?.handleContentTap()
            }
            wireWindowTapGate(on: controller)
            controller.onReaderError = { [weak self] message in
                self?.readerAlertMessage = message
            }
            controller.onReaderActivityChange = { [weak self] message in
                self?.readerActivityMessage = message
            }
            controller.onPaginationModeChange = { [weak self] isPaginated in
                self?.receivePaginationMode(isPaginated)
            }
            controller.onAnnotationActivated = { [weak self] annotationID in
                self?.editAnnotation(withID: annotationID)
            }
            if controller.supportsQuickSentenceTranslation {
                controller.setQuickSentenceTranslationEnabled(
                    isQuickSentenceTranslationEnabled
                )
                controller.setQuickTranslationUnit(quickTranslationUnit)
                controller.setQuickSentenceTapPageTurnsDisabled(
                    disablesTapPageTurnsDuringQuickTranslation
                )
            } else {
                isQuickSentenceTranslationEnabled = false
            }

            comicReadingDirection = (controller as? ComicReaderViewController)?.direction
            (controller as? ComicReaderViewController)?.onComicReadActivityChange = { [weak self] reading in
                self?.isComicReading = reading
            }
            // 这里没认出字 with 手输 (2.6.0).
            (controller as? ComicReaderViewController)?.onUnreadableTap = { [weak self] message in
                self?.showComicStateNotice(.nothingRead(message))
            }
            // 竖向条漫 (2.6.0): dragging the strip closes the card, which
            // would otherwise stay where the block was.
            (controller as? ComicReaderViewController)?.onCardDismissRequest = { [weak self] in
                guard let self, self.translationState.request != nil else { return }
                self.dismissTranslation()
            }
            if let comic = controller as? ComicReaderViewController {
                connectComicPageTranslation(comic)
                if let region = initialFlashRegion {
                    comic.flashLearningRegion(region.rect)
                }
            }
            if let notice = (controller as? ComicReaderViewController)?.stateOpeningNotice {
                showComicStateNotice(notice)
            }
            self.publication = publication
            outline = ReaderOutlineBuilder.build(
                tableOfContents: publication.manifest.tableOfContents,
                readingOrder: publication.readingOrder
            )
            self.controller = controller
            currentLocator = initialLocation ?? controller.currentLocator
            if let currentLocator {
                pendingLocator = currentLocator
                progress = min(
                    max(currentLocator.locations.totalProgression ?? book.lastReadProgress, 0),
                    1
                )
            }
            refreshBookmarks()
            refreshAnnotations()
            receivePaginationMode(controller.isPaginated)
            saveModelChanges()
            activePublicationService?.reassertBookFileMetadata()
            finishLoadAttempt(attemptID)
            loadState = .ready
            if isReadingSceneActive {
                resumeReadingSession()
            }
            // Chapter boundaries are only needed once the book is on screen,
            // so they must never delay the first paint.
            Task { @MainActor [weak self] in
                await self?.resolvePDFPageCount()
                await self?.resolveChapterBoundaries()
                await self?.resolveOutlineProgressions()
                await self?.repairMeaninglessOutlineTitles()
            }
        } catch is CancellationError {
            guard !isClosed, loadAttemptID == attemptID else { return }
            finishLoadAttempt(attemptID)

            if allowsAutomaticCancellationRetry {
                // A SwiftUI presentation task can be cancelled once while the
                // full-screen cover settles. Do not turn that transient event
                // into the generic “operation not completed” error. Retry in
                // an independent task, but only once; closing the reader or a
                // watchdog invalidates the attempt ID and prevents a restart.
                loadState = .loading
                Task { @MainActor [weak self] in
                    await Task.yield()
                    guard let self,
                          !self.isClosed,
                          self.controller == nil,
                          self.loadAttemptID == nil
                    else { return }
                    await self.load(allowsAutomaticCancellationRetry: false)
                }
            } else {
                loadState = .failed(ReaderError.openInterrupted.localizedDescription)
            }
        } catch {
            guard !isClosed, loadAttemptID == attemptID else { return }
            finishLoadAttempt(attemptID)
            loadState = .failed(Self.message(for: error))
        }
    }

    private func startLoadWatchdog(for attemptID: UUID) {
        loadWatchdogTask?.cancel()
        let timeout = loadTiming.openTimeout
        loadWatchdogTask = Task { @MainActor [weak self] in
            do {
                try await Task.sleep(for: timeout)
            } catch {
                return
            }
            guard let self,
                  !self.isClosed,
                  self.controller == nil,
                  self.loadAttemptID == attemptID
            else { return }

            // A late Readium result is no longer allowed to replace a retry.
            // load() closes it as soon as it observes this invalidated ID.
            let openTask = self.publicationOpenTask
            self.loadAttemptID = nil
            self.publicationOpenTask = nil
            self.loadWatchdogTask = nil
            self.loadState = .failed(ReaderError.openTimedOut.localizedDescription)
            openTask?.cancel()
        }
    }

    private func finishLoadAttempt(_ attemptID: UUID) {
        guard loadAttemptID == attemptID else { return }
        loadWatchdogTask?.cancel()
        loadWatchdogTask = nil
        publicationOpenTask = nil
        loadAttemptID = nil
    }

    func goBackward() {
        guard let controller else { return }
        dismissTranslation()
        controller.navigateBackward()
    }

    func goForward() {
        guard let controller else { return }
        dismissTranslation()
        controller.navigateForward()
    }

    func go(to item: ReaderOutlineItem) {
        guard let controller else { return }
        dismissTranslation()
        outlineJump = OutlineJump(itemID: item.id, startedAt: Date(), landing: nil)
        controller.navigate(to: item.link)
        // A jump inside the page already on screen moves nothing, so no new
        // position arrives to relabel the bars.
        if let locator = currentLocator {
            chapterTitle = ReaderChapterTitle.display(
                outlineTitle: currentOutlineItem?.title,
                locatorTitle: locator.title,
                bookTitle: book.title
            )
        }
    }

    /// The entry the reader last jumped to through the contents list or the
    /// chapter buttons. A section that starts halfway down a page shares that
    /// page with the end of the one before it, and a page's position is its
    /// top, so by position alone the jump would land "in" the previous
    /// section: the wrong row marked, and 下一章 stuck on the same page.
    /// The jumped-to entry stays current until the reader moves on.
    private struct OutlineJump {
        let itemID: UUID
        let startedAt: Date
        var landing: Locator?
    }

    @ObservationIgnored private var outlineJump: OutlineJump?
    /// A PDF's page count, known shortly after it opens; nil for other books.
    @ObservationIgnored private var pdfPageCount: Int?

    /// Keeps the jumped-to entry while the navigator settles (it may report
    /// more than once on the way) and drops it at the first move after that.
    private func settleOutlineJump(at locator: Locator) {
        guard var jump = outlineJump else { return }
        if Date().timeIntervalSince(jump.startedAt) < 2 {
            jump.landing = locator
            outlineJump = jump
        } else if let landing = jump.landing,
                  landing.href.string == locator.href.string,
                  abs((landing.locations.progression ?? 0)
                      - (locator.locations.progression ?? 0)) < 0.000_001,
                  landing.locations.position == locator.locations.position {
            return
        } else {
            outlineJump = nil
        }
    }

    /// The outline entry the reader is currently inside, used to highlight and
    /// scroll the contents list and to label the progress scrubber.
    var currentOutlineItem: ReaderOutlineItem? {
        guard !outline.isEmpty else { return nil }
        if let locator = currentLocator {
            let key = ReaderOutlineItem.resourceKey(for: locator.href.string)
            // A resource can hold several entries (`chapter.xhtml#part2`, or
            // every chapter of a PDF).
            let matches = outline.filter { $0.resourceKey == key }
            if !matches.isEmpty {
                if let jump = outlineJump,
                   let target = matches.first(where: { $0.id == jump.itemID }) {
                    return target
                }
                return ReaderOutlinePosition.current(
                    among: matches,
                    resourceProgression: locator.locations.progression,
                    totalProgression: locator.locations.totalProgression
                )
            }
        }
        return outlineItem(atProgression: progress)
    }

    /// The entry containing a given whole-publication progression. Used for the
    /// live chapter preview while the progress bar is being dragged, before any
    /// navigation actually happens.
    func outlineItem(atProgression progression: Double) -> ReaderOutlineItem? {
        let known = outline.filter { $0.startProgression != nil }
        guard !known.isEmpty else { return nil }
        var result = known.first
        for item in known {
            guard let start = item.startProgression else { continue }
            if start <= progression + 0.0005 {
                result = item
            } else {
                break
            }
        }
        return result
    }

    var canGoToAdjacentChapter: Bool {
        outline.count > 1 && controller != nil
    }

    func goToPreviousChapter() {
        guard let index = currentOutlineIndex else { return }
        // Land on the start of the current chapter first; only step back when
        // already at its beginning, which is how page-based readers behave.
        let current = currentOutlineItem
        let atChapterStart = (current != nil && outlineJump?.itemID == current?.id)
            || (current?.startProgression).map { progress <= $0 + 0.005 } ?? false
        let target = atChapterStart ? index - 1 : index
        guard outline.indices.contains(target) else { return }
        go(to: outline[target])
    }

    func goToNextChapter() {
        guard let index = currentOutlineIndex else { return }
        let target = index + 1
        guard outline.indices.contains(target) else { return }
        go(to: outline[target])
    }

    private var currentOutlineIndex: Int? {
        guard let item = currentOutlineItem else { return nil }
        return outline.firstIndex { $0.id == item.id }
    }

    /// Replaces junk chapter labels with the real heading from the document.
    ///
    /// Only entries the publication failed to label usefully are touched, and
    /// only their own resource is read, so a book with a good table of contents
    /// costs nothing here.
    private func repairMeaninglessOutlineTitles() async {
        guard let publication, !outline.isEmpty else { return }
        let needsRepair = outline.indices.filter {
            !ReaderChapterTitle.isMeaningful(
                outline[$0].title,
                bookTitle: book.title
            )
        }
        guard !needsRepair.isEmpty else { return }

        let titleByResource = await ReaderOutlineBuilder.repairedTitles(
            in: publication,
            links: needsRepair.prefix(60).map { outline[$0].link },
            bookTitle: book.title
        )
        guard !isClosed, !Task.isCancelled, !titleByResource.isEmpty else {
            return
        }

        var repaired = outline
        for index in needsRepair {
            if let title = titleByResource[repaired[index].resourceKey] {
                repaired[index].title = title
            }
        }
        outline = repaired
        // The header may currently be showing one of the labels just repaired.
        if let locator = currentLocator {
            chapterTitle = ReaderChapterTitle.display(
                outlineTitle: currentOutlineItem?.title,
                locatorTitle: locator.title,
                bookTitle: book.title
            )
        }
    }

    /// Resolves where each outline entry begins in the whole publication.
    ///
    /// Readium exposes positions per reading-order resource, so the first
    /// position of a resource is the start of an entry pointing at the whole
    /// of it. Entries that share a resource are placed inside it: a PDF
    /// chapter by its page, an EPUB section by where its anchor sits in the
    /// document. This runs once per opened book; the service caches its own
    /// computation.
    private func resolveOutlineProgressions() async {
        guard let publication, !outline.isEmpty else { return }
        guard let positions = await publication.positionsByReadingOrder().getOrNil()
        else { return }

        var startByResource: [String: Double] = [:]
        var endByResource: [String: Double] = [:]
        var positionsByResource: [String: [Locator]] = [:]
        var previousKey: String?
        for (index, resourcePositions) in positions.enumerated() {
            guard let first = resourcePositions.first else { continue }
            let key = ReaderOutlineItem.resourceKey(for: first.href.string)
            let progression = first.locations.totalProgression
                ?? (positions.isEmpty ? 0 : Double(index) / Double(positions.count))
            if startByResource[key] == nil {
                startByResource[key] = progression
                positionsByResource[key] = resourcePositions
                if let previousKey { endByResource[previousKey] = progression }
                previousKey = key
            }
        }
        guard !startByResource.isEmpty else { return }

        // Only documents that hold more than one entry need reading.
        var entriesPerResource: [String: Int] = [:]
        for item in outline {
            entriesPerResource[item.resourceKey, default: 0] += 1
        }
        let anchored = outline.filter { item in
            guard let fragment = item.fragment,
                  entriesPerResource[item.resourceKey, default: 0] > 1
            else { return false }
            return ReaderOutlinePosition.pdfPage(fragment: fragment) == nil
        }
        let anchorFractions = anchored.isEmpty
            ? [:]
            : await ReaderOutlineBuilder.anchorFractions(
                in: publication,
                links: anchored.map(\.link)
            )
        guard !isClosed, !Task.isCancelled else { return }

        var resolved = outline
        for index in resolved.indices {
            let item = resolved[index]
            let key = item.resourceKey
            guard let start = startByResource[key] else { continue }
            if let page = ReaderOutlinePosition.pdfPage(fragment: item.fragment),
               let pages = positionsByResource[key],
               pages.count > 1 {
                // A PDF outline entry: one position per page.
                let target = pages[min(page, pages.count) - 1].locations
                resolved[index].startProgression = target.totalProgression ?? start
                resolved[index].resourceFraction = target.progression
                    ?? Double(min(page, pages.count) - 1) / Double(pages.count)
            } else if let fraction = anchorFractions[item.link.href] {
                let end = max(endByResource[key] ?? 1, start)
                resolved[index].startProgression = start + fraction * (end - start)
                resolved[index].resourceFraction = fraction
            } else {
                resolved[index].startProgression = start
                resolved[index].resourceFraction = 0
            }
        }
        // Entries whose resource is missing from the reading order (rare, but
        // seen with stale NCX files) inherit the previous known start so the
        // scrubber never jumps backwards.
        var lastKnown: Double = 0
        for index in resolved.indices {
            if let start = resolved[index].startProgression {
                lastKnown = start
            } else {
                resolved[index].startProgression = lastKnown
            }
        }
        guard !isClosed else { return }
        outline = resolved
    }

    func go(to result: ReaderSearchResult) {
        navigate(to: result.locator)
    }

    func seek(to totalProgression: Double) {
        guard let publication else { return }
        let clampedProgression = min(max(totalProgression, 0), 1)
        Task { @MainActor [weak self] in
            guard let self,
                  let locator = await publication.locate(
                    progression: clampedProgression
                  ),
                  !Task.isCancelled
            else { return }
            self.navigate(to: locator)
        }
    }

    func go(to bookmark: ReadingBookmarkRecord) {
        guard let locator = try? Locator(jsonString: bookmark.locatorJSON) else {
            readerAlertMessage = "这个书签的位置已经无法读取。"
            return
        }
        navigate(to: locator)
    }

    func search(_ query: String) {
        searchModel.search(query, in: controller)
    }

    func loadMoreSearchResults() {
        searchModel.loadMore(in: controller)
    }

    func cancelSearch() {
        searchModel.cancel()
    }

    /// Runs again the search that closing the panel cut short.
    func resumeInterruptedSearch() {
        guard searchModel.wasInterrupted else { return }
        searchModel.search(searchModel.lastQuery, in: controller)
    }

    func toggleBookmark() {
        guard let locator = currentLocator ?? controller?.currentLocator else {
            readerAlertMessage = "当前位置还没有准备好，请翻一页后再添加书签。"
            return
        }
        do {
            isCurrentLocationBookmarked = try bookmarkStore.toggle(
                book: book,
                locator: locator,
                chapterTitle: chapterTitle
            )
            refreshBookmarks()
        } catch {
            readerAlertMessage = (error as? LocalizedError)?.errorDescription
                ?? "暂时无法更新书签，请稍后重试。"
        }
    }

    func deleteBookmark(_ bookmark: ReadingBookmarkRecord) {
        do {
            try bookmarkStore.delete(bookmark)
            refreshBookmarks()
        } catch {
            readerAlertMessage = "暂时无法删除书签，请稍后重试。"
        }
    }

    func addHighlightForCurrentSelection() {
        guard let draft = annotationDraftForCurrentSelection() else {
            readerAlertMessage = "当前选区暂时无法划线，请重新选择文字后再试。"
            return
        }
        do {
            _ = try annotationStore.save(
                book: book,
                locatorJSON: draft.locatorJSON,
                anchorJSON: draft.anchorJSON,
                selectedText: draft.selectedText,
                noteText: draft.noteText,
                color: draft.color,
                chapterTitle: draft.chapterTitle,
                progress: draft.progress
            )
            refreshAnnotations()
        } catch {
            readerAlertMessage = (error as? LocalizedError)?.errorDescription
                ?? "暂时无法保存划线，请稍后重试。"
        }
    }

    func editCurrentSelectionAnnotation() {
        guard let draft = annotationDraftForCurrentSelection() else {
            readerAlertMessage = "当前选区暂时无法添加笔记，请重新选择文字后再试。"
            return
        }
        presentedAnnotationEditor = draft
    }

    func annotationDraft(
        for annotation: ReadingAnnotationRecord
    ) -> ReaderAnnotationEditorDraft {
        ReaderAnnotationEditorDraft(
            annotationID: annotation.id,
            locatorJSON: annotation.locatorJSON,
            anchorJSON: annotation.anchorJSON,
            selectedText: annotation.selectedText,
            noteText: annotation.noteText,
            color: annotation.color,
            chapterTitle: annotation.chapterTitle,
            progress: annotation.progress
        )
    }

    func editAnnotation(_ annotation: ReadingAnnotationRecord) {
        presentedAnnotationEditor = annotationDraft(for: annotation)
    }

    func saveAnnotation(
        _ draft: ReaderAnnotationEditorDraft,
        noteText: String,
        color: ReadingAnnotationColor
    ) {
        do {
            _ = try annotationStore.save(
                book: book,
                locatorJSON: draft.locatorJSON,
                anchorJSON: draft.anchorJSON,
                selectedText: draft.selectedText,
                noteText: noteText,
                color: color,
                chapterTitle: draft.chapterTitle,
                progress: draft.progress
            )
            presentedAnnotationEditor = nil
            refreshAnnotations()
        } catch {
            readerAlertMessage = (error as? LocalizedError)?.errorDescription
                ?? "暂时无法保存笔记，请稍后重试。"
        }
    }

    func deleteAnnotation(_ annotation: ReadingAnnotationRecord) {
        do {
            try annotationStore.delete(annotation)
            if presentedAnnotationEditor?.annotationID == annotation.id {
                presentedAnnotationEditor = nil
            }
            refreshAnnotations()
        } catch {
            readerAlertMessage = "暂时无法删除批注，请稍后重试。"
        }
    }

    func deletePresentedAnnotation() {
        guard let annotationID = presentedAnnotationEditor?.annotationID,
              let annotation = annotations.first(where: { $0.id == annotationID })
        else { return }
        deleteAnnotation(annotation)
    }

    func go(to annotation: ReadingAnnotationRecord) {
        guard let locator = try? Locator(jsonString: annotation.locatorJSON) else {
            readerAlertMessage = "这个批注的位置已经无法读取。"
            return
        }
        navigate(to: locator)
    }

    func updateFontSize(_ value: Double) {
        fontSize = ReaderFontSizing.clampedScale(value)
        book.readerFontSize = fontSize
        applyPreferencesAndSave()
    }

    func updateFontPointSize(_ value: Double) {
        updateFontSize(ReaderFontSizing.scale(fromPointSize: value))
    }

    func updateTheme(_ value: ReaderThemeChoice) {
        theme = value
        book.readerTheme = value.rawValue
        applyPreferencesAndSave()
    }

    func updateFontChoice(_ value: ReaderFontChoice) {
        fontChoice = value
        book.readerFontFamily = value.rawValue
        applyPreferencesAndSave()
    }

    func updateLineHeight(_ value: Double) {
        lineHeight = min(max(value, 1.0), 2.2)
        book.readerLineHeight = lineHeight
        applyPreferencesAndSave()
    }

    func updateParagraphSpacing(_ value: Double) {
        paragraphSpacing = min(max(value, 0.0), 2.0)
        book.readerParagraphSpacing = paragraphSpacing
        applyPreferencesAndSave()
    }

    func updatePageMargins(_ value: Double) {
        pageMargins = min(max(value, 0.5), 2.0)
        book.readerPageMargins = pageMargins
        applyPreferencesAndSave()
    }

    func updateReadingMode(_ value: ReaderReadingMode) {
        readingMode = value
        book.readerScrollEnabled = value.scrollEnabled
        applyPreferencesAndSave()
    }

    func updateCustomBackgroundHex(_ value: String) {
        customBackgroundHex = ReaderCustomBackground.normalizedHex(value) ?? ""
        book.readerCustomBackgroundHex = customBackgroundHex
        applyPreferencesAndSave()
    }

    func updateCustomSelectionColorHex(_ value: String) {
        customSelectionColorHex =
            ReaderCustomBackground.normalizedHex(value) ?? ""
        book.readerCustomSelectionColorHex = customSelectionColorHex
        applyPreferencesAndSave()
    }

    func updateSpeechRate(_ value: Double) {
        speechRate = min(max(value, 0.5), 2.0)
        book.readerSpeechRate = speechRate
        if isSpeakingTranslationSource {
            stopTranslationSpeech()
        }
        saveModelChanges()
    }

    func updateTextOrientation(_ value: ReaderTextOrientationChoice) {
        textOrientation = value
        book.readerTextOrientation = value.rawValue
        applyPreferencesAndSave()
    }

    func setQuickSentenceTranslationEnabled(_ enabled: Bool) {
        guard supportsQuickSentenceTranslation else { return }
        guard isQuickSentenceTranslationEnabled != enabled else { return }
        quickTranslationIndicatorDidDisappear()
        dismissTranslation()
        isQuickSentenceTranslationEnabled = enabled
        isQuickTranslationIndicatorVisible = enabled
        translationSettings.quickSentenceTranslationEnabled = enabled
        controller?.setQuickSentenceTranslationEnabled(enabled)
        // Through the countdown, so the immersive layout still hides its bars.
        showReaderControls()
    }

    func setQuickTranslationUnit(_ unit: ReaderQuickTranslationUnit) {
        guard quickTranslationUnit != unit else { return }
        dismissTranslation()
        quickTranslationUnit = unit
        translationSettings.quickTranslationUnit = unit
        controller?.setQuickTranslationUnit(unit)
        showReaderControls()
    }

    func setPDFPaperModeEnabled(_ enabled: Bool) {
        guard book.format == .pdf,
              isPDFPaperModeEnabled != enabled
        else { return }
        dismissTranslation()
        isPDFPaperModeEnabled = enabled
        book.readerPDFPaperModeEnabled = enabled
        controller?.setPDFPaperModeEnabled(enabled)
        saveModelChanges()
        showReaderControls()
    }

    /// The compact right-edge affordance is intentionally temporary. It is
    /// only a reminder of the active gesture mode; hiding it must not silently
    /// disable point-to-translate.
    func quickTranslationIndicatorDidAppear() {
        guard isQuickSentenceTranslationEnabled,
              isQuickTranslationIndicatorVisible,
              presentedTranslationRequest == nil,
              readerActivityMessage == nil
        else { return }

        quickTranslationIndicatorAutoExitTask?.cancel()
        let delay = quickTranslationIndicatorTiming.autoExitDelay
        // Keep this tiny timer independent from the SwiftUI/MainActor task
        // which presented the affordance. Under heavy simulator or view
        // transitions an inherited task can be cancelled together with that
        // presentation transaction, leaving the reminder visible forever.
        quickTranslationIndicatorAutoExitTask = Task.detached { [weak self] in
            do {
                try await Task.sleep(for: delay)
            } catch {
                return
            }
            guard !Task.isCancelled else { return }
            await self?.hideQuickTranslationIndicatorIfIdle()
        }
    }

    private func hideQuickTranslationIndicatorIfIdle() {
        guard isQuickSentenceTranslationEnabled,
              isQuickTranslationIndicatorVisible,
              presentedTranslationRequest == nil,
              readerActivityMessage == nil
        else {
            quickTranslationIndicatorAutoExitTask = nil
            return
        }
        isQuickTranslationIndicatorVisible = false
        quickTranslationIndicatorAutoExitTask = nil
    }

    func quickTranslationIndicatorDidDisappear() {
        quickTranslationIndicatorAutoExitTask?.cancel()
        quickTranslationIndicatorAutoExitTask = nil
    }

    func setDisablesTapPageTurnsDuringQuickTranslation(_ disabled: Bool) {
        guard disablesTapPageTurnsDuringQuickTranslation != disabled else { return }
        disablesTapPageTurnsDuringQuickTranslation = disabled
        translationSettings.disablesTapPageTurnsDuringQuickTranslation = disabled
        controller?.setQuickSentenceTapPageTurnsDisabled(disabled)
    }

    func showReaderControls() {
        controlsVisible = true
        scheduleChromeAutoHide()
    }

    func setLayoutMode(_ mode: ReaderLayoutMode) {
        guard layoutMode != mode else { return }
        // A mode change resizes the page just like a typography change.
        if translationState.request != nil || wordWindow != nil { dismissTranslation() }
        layoutMode = mode
        cancelChromeAutoHide()
        // Switching happens from the settings sheet: the standard layout brings
        // the bars back for good, the immersive one starts with them away.
        controlsVisible = mode == .standard
    }

    /// A tap on the page that neither turned it nor hit text to translate.
    /// The standard layout keeps its bars, so only the immersive one reacts.
    func handleContentTap() {
        guard layoutMode == .immersive else {
            controlsVisible = true
            return
        }
        controlsVisible.toggle()
        if controlsVisible {
            scheduleChromeAutoHide()
        } else {
            cancelChromeAutoHide()
        }
    }

    /// Any touch on the bars restarts the immersive auto-hide countdown.
    func noteChromeInteraction() {
        guard layoutMode == .immersive, controlsVisible else { return }
        scheduleChromeAutoHide()
    }

    /// Dragging the progress slider must not lose the bars mid-drag.
    func setChromeAutoHideSuspended(_ suspended: Bool) {
        isChromeAutoHideSuspended = suspended
        if suspended {
            cancelChromeAutoHide()
        } else {
            noteChromeInteraction()
        }
    }

    private func scheduleChromeAutoHide() {
        cancelChromeAutoHide()
        guard layoutMode == .immersive,
              controlsVisible,
              !isChromeAutoHideSuspended,
              !isClosed
        else { return }
        let delay = chromeAutoHideDelay
        // Detached for the same reason as the quick-translation reminder: a
        // task inherited from a view transaction can be cancelled with it.
        chromeAutoHideTask = Task.detached { [weak self] in
            do {
                try await Task.sleep(for: delay)
            } catch {
                return
            }
            guard !Task.isCancelled else { return }
            await self?.hideChromeAfterIdle()
        }
    }

    private func hideChromeAfterIdle() {
        chromeAutoHideTask = nil
        guard layoutMode == .immersive, !isChromeAutoHideSuspended else { return }
        controlsVisible = false
    }

    private func cancelChromeAutoHide() {
        chromeAutoHideTask?.cancel()
        chromeAutoHideTask = nil
    }

    func requestTranslation(for payload: ReaderSelectionPayload) {
        // A sentence or a selection takes the window over from a word card.
        closeWordWindow()
        receiveSelectionFrame(payload.frame)
        let sourceText = TranslationCacheStore.normalizedText(payload.text)
        let normalizedContext = payload.contextText
            .map(TranslationCacheStore.normalizedText)
            .flatMap { context in
                context.isEmpty || context == sourceText ? nil : context
            }
        let provider = providerDescriptor()
        // A request the card on screen makes of itself (原文修订, a block
        // read again) keeps the languages chosen on it; any other is a new
        // card and starts from 翻译设置 (2.9.0).
        let sourceChoice = keepsCardLanguageChoices ? cardSourceChoiceOverride : nil
        let targetOverride = keepsCardLanguageChoices ? cardTargetLanguageOverride : nil
        let targetLanguage = targetOverride ?? translationSettings.targetLanguage
        let sourceLanguage = preferredSourceLanguage(for: sourceText, choice: sourceChoice)
        let interactionIdentity = ReaderTranslationInteractionIdentity(
            bookID: book.id,
            sourceText: sourceText,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage,
            providerIdentifier: provider.identifier,
            providerVersion: provider.version,
            locatorJSON: payload.locatorJSON
        )

        switch translationState {
        case let .loading(request)
            where request.interactionIdentity == interactionIdentity
                && translationWatchdogRequestID == request.id:
            return
        case let .success(request, _, _)
            where request.interactionIdentity == interactionIdentity:
            return
        default:
            break
        }

        // Do not cancel an in-flight provider task until the new selection is
        // known to be a genuinely different request. Otherwise an equivalent
        // geometry callback could leave the existing request stuck loading.
        stopTranslationSpeech()
        cancelTranslationWatchdog()
        comicSoundLookupTask?.cancel()
        comicSoundLookupTask = nil
        comicSoundLookup = nil
        comicSoundLookupPendingRequestID = nil
        backendTranslationTask?.cancel()
        backendTranslationTask = nil
        crossPageExpansionTask?.cancel()
        crossPageExpansionTask = nil
        isExpandingCrossPageTranslation = false
        if readerActivityMessage == "正在读取跨页句段…" {
            readerActivityMessage = nil
        }
        beginNewTranslationCard()
        cardRereadTask?.cancel()
        cardRereadTask = nil
        cardSourceChoiceOverride = sourceChoice
        cardTargetLanguageOverride = targetOverride

        let request = ReaderTranslationRequest(
            id: UUID(),
            bookID: book.id,
            sourceText: sourceText,
            contextText: normalizedContext,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage,
            provider: provider.choice,
            providerIdentifier: provider.identifier,
            providerVersion: provider.version,
            locatorJSON: payload.locatorJSON,
            annotationLocatorJSON: payload.annotationLocatorJSON,
            annotationAnchorJSON: payload.annotationAnchorJSON,
            selectionFrame: translationAnchorFrame ?? payload.frame,
            focusFrame: payload.focusFrame,
            trigger: payload.trigger,
            createdAt: Date()
        )
        refreshCurrentAnnotationState(for: request)
        refreshTranslationRetryCooldown(for: request)

        guard !sourceText.isEmpty else {
            translationConfiguration = nil
            inFlightTranslationRequestID = nil
            translationState = .failure(request: request, error: .emptySelection)
            return
        }
        guard sourceText.count <= Self.maxTranslationCharacterCount else {
            translationConfiguration = nil
            inFlightTranslationRequestID = nil
            translationState = .failure(
                request: request,
                error: .textTooLong(limit: Self.maxTranslationCharacterCount)
            )
            return
        }
        guard let sourceLanguage else {
            translationConfiguration = nil
            inFlightTranslationRequestID = nil
            translationState = .failure(request: request, error: .unsupportedLanguage)
            return
        }
        // 像是中文 (2.9.0): not translated as Vision read it; the card offers
        // reading it again in Chinese. A language chosen on the card has
        // been read as chosen and goes ahead.
        if sourceChoice == nil, comicBlockIsPresented,
           comicController?.presentedLanguageJudgement == .likelyChinese {
            translationConfiguration = nil
            inFlightTranslationRequestID = nil
            translationState = .failure(request: request, error: .likelyChinese)
            return
        }
        guard sourceLanguage != targetLanguage else {
            translationConfiguration = nil
            inFlightTranslationRequestID = nil
            translationState = .failure(request: request, error: sameLanguageError(sourceLanguage))
            return
        }

        controlsVisible = false
        isCurrentTranslationFavorite = false
        isCurrentSelectionInVocabulary = false
#if DEBUG
        ReaderOpeningTrace.mark("loading")
#endif
        translationState = .loading(request)
        if isComicBook,
           request.sourceLanguage == .japanese,
           comicController?.presentedShouldTrySoundLookup == true {
            startComicSoundLookupOrTranslate(for: request)
        } else {
            startTranslation(for: request)
        }
    }

    /// Short tap on a word (2.10.0): the word window, the same floating window
    /// as the translation, with the word card from the local dictionaries.
    /// The window counts one lookup of the word when its answer shows; 详细
    /// opens the contextual lookup sheet, which then does not count it again.
    func requestWordLookup(for payload: ReaderSelectionPayload) {
        let word = TranslationCacheStore.normalizedText(payload.text)
        guard !word.isEmpty else { return }
        let context = payload.contextText
            .map(TranslationCacheStore.normalizedText)
            .flatMap { $0.isEmpty ? nil : $0 } ?? word
        // Only an open card is dismissed: dismissing also clears the page
        // highlight, which should stay on the word while the window is up.
        if translationState != .idle {
            dismissTranslation()
        }
        closeWordWindow()
        controlsVisible = false
        let window = ReaderWordWindowState(
            id: UUID(),
            word: word,
            context: context,
            language: preferredSourceLanguage(for: context),
            locatorJSON: payload.locatorJSON,
            selectionFrame: payload.frame,
            focusFrame: payload.focusFrame
        )
        wordWindow = window
        startWordWindowLookup(window)
    }

    /// The word card's answer: the local dictionaries alone, never the
    /// network (SPEC 2.3), so a missing entry shows as such at once and
    /// there is nothing to wait for offline. Online lookup happens only on
    /// the page 详细 opens. A found word is counted once.
    private func startWordWindowLookup(_ window: ReaderWordWindowState) {
        wordWindowTask?.cancel()
        guard let language = window.language else {
            wordWindow?.phase = .notFound
            return
        }
        let term = ReaderVocabularyCandidate.term(from: window.word, language: language) ?? window.word
        let service = lexicalLookupService
        wordWindowTask = Task { @MainActor [weak self] in
            let explanation = await service.localLookup(
                word: term, sentenceContext: nil, language: language
            )
            guard let self, !Task.isCancelled, !self.isClosed,
                  self.wordWindow?.id == window.id
            else { return }
            let phase = ReaderWordWindowState.Phase.resolve(localAnswer: explanation)
            self.wordWindow?.phase = phase
            // Not found: nothing is counted here; 详细 opens the page, which
            // counts the lookup itself.
            if let explanation,
               self.wordWindowLedger.claimLookup(phase: phase, window: window.id) {
                self.recordWordWindowLookup(explanation, window: window)
            }
            if case .loaded = phase { self.scheduleSenseFollow(window) }
        }
    }

    /// 本句义: about a second after the card shows its answer, one plain-text call says what the word means in this
    /// sentence (`WordSenseFollower` holds the gates: not in 安静, not past the day's cap, AI set up). A failure shows
    /// nothing. The same word in the same sentence is not asked twice.
    private func scheduleSenseFollow(_ window: ReaderWordWindowState) {
        senseFollowTask?.cancel()
        senseFollowTask = nil
        guard window.context != window.word else { return }
        let key = SenseFollowRules.cacheKey(word: window.word, sentence: window.context)
        if let cached = senseFollowCache[key] {
            wordWindow?.senseLine = cached
            return
        }
        let follower = senseFollowerOverride
            ?? WordSenseFollower.make(in: modelContext, translationSettings: translationSettings)
        guard let permission = follower.permission else { return }
        let delay = senseFollowDelay
        senseFollowTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: delay)
            guard let self, !Task.isCancelled, self.wordWindow?.id == window.id else { return }
            guard let sense = await follower.follow(word: window.word, sentence: window.context, expected: permission) else { return }
            guard !Task.isCancelled, self.wordWindow?.id == window.id else { return }
            self.senseFollowCache[key] = sense
            self.wordWindow?.senseLine = sense
        }
    }

    /// One lookup per window, counted as the card and the lookup page count
    /// (the sentence goes with the word; looking it up again brings a word
    /// in 词句本 back into review).
    private func recordWordWindowLookup(_ explanation: WordExplanation, window: ReaderWordWindowState) {
        let contextual = explanation.withSentenceContext(window.context)
        let encounter = ReaderEncounterContext(
            bookID: book.id,
            bookTitle: book.title,
            sourceKind: .book,
            sentence: window.context,
            surface: window.word,
            translation: nil,
            locatorJSON: window.locatorJSON
        )
        // 上次：意思 · 原句, read before this lookup is counted (it moves the word's sentence).
        let earlier = Self.earlierSighting(for: contextual, sentence: window.context, in: modelContext)
        do {
            let previous = WordLookupStore.previousLookup(for: contextual, in: modelContext)
            let record = try WordLookupStore.record(
                contextual,
                sourceBookID: book.id,
                sourceBookTitle: book.title,
                in: modelContext
            )
            let wasKnown = LearningStore.state(of: record).mark == WordReviewState.markKnown
            let relooked = LearningStore.applyRelookup(
                to: record, previousLookupAt: previous?.date, in: modelContext
            )
            if let earlier,
               WordCardRules.isPreviousOffered(
                   isFavorite: record.isFavorite, statusRaw: LearningStore.status(of: record).rawValue,
                   hasOtherEncounter: true
               ) {
                wordWindow?.previousLine = WordCardRules.previousLine(meaning: earlier.meaning, sentence: earlier.sentence)
            }
            wordWindow?.isHomograph = Self.isHomograph(lookupKey: record.lookupKey, in: modelContext)
            ReaderEncounterWriter.write(
                encounter, lookupKey: record.lookupKey, wantsCrop: record.isFavorite, in: modelContext
            )
            var hint = LookupHintPolicy.hint(
                lookupCount: record.lookupCount,
                previousLookupAt: previous?.date
            )
            if record.isFavorite, hint != nil {
                hint? += " · " + LearningStore.status(of: record).title
            }
            if relooked {
                let message = wasKnown ? LearningLoop.relookup(known: wasKnown, rescheduled: relooked) : "已排进今天的复习"
                hint = [hint, message].compactMap { $0 }.joined(separator: " · ")
            }
            wordWindowRecord = ReaderWordWindowRecord(
                windowID: window.id, key: record.lookupKey, hint: hint
            )
            wordWindowEncounter = encounter
            wordWindow?.isInVocabulary = record.isFavorite
        } catch {
            Self.lookupLog.notice("A word window's lookup could not be saved.")
        }
    }

    /// The word's meaning on its record and the latest sentence it was met in other than `sentence`, if any.
    private static func earlierSighting(
        for explanation: WordExplanation, sentence: String, in context: ModelContext
    ) -> (meaning: String?, sentence: String)? {
        let key = WordLookupRecord.makeLookupKey(for: explanation)
        guard let record = WordLookupStore.find(key: key, in: context) else { return nil }
        let flat = { (text: String) in text.split(whereSeparator: { $0.isWhitespace || $0.isNewline }).joined(separator: " ") }
        let here = flat(sentence)
        let other = WordEncounterStore.encounters(for: key, in: context)
            .compactMap { $0.sentence.map(flat) }
            .first { !$0.isEmpty && $0 != here }
        guard let other else { return nil }
        return (record.definitions.first, other)
    }

    /// 中日同形异义: the word's 整理 item says so.
    private static func isHomograph(lookupKey: String, in context: ModelContext) -> Bool {
#if DEBUG
        // The picture of the mark (R3 UI tests) has no 整理 item to read it from.
        if ProcessInfo.processInfo.arguments.contains("--jerreader-homograph-ui-test") { return true }
#endif
        var descriptor = FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.lookupKey == lookupKey })
        descriptor.fetchLimit = 1
        return (try? context.fetch(descriptor).first)?.isHomograph ?? false
    }

    /// 详细: the whole contextual lookup sheet, on the word the window is
    /// about. A lookup still on its way is dropped (the sheet counts it).
    func openWordWindowDetail() {
        guard let window = wordWindow else { return }
        shortTapCountedLookup = wordWindowRecord?.countedLookup(forWindow: window.id)
        shortTapLookup = ReaderShortTapLookup(
            word: window.word,
            context: window.context,
            language: window.language
        )
        closeWordWindow()
        isShowingContextualLookup = true
    }

    /// 加入生词本 on the word window: stars the record its lookup counted.
    func addWordWindowToVocabulary() {
        guard let window = wordWindow, !window.isInVocabulary,
              let record = wordWindowRecord, record.windowID == window.id
        else { return }
        do {
            if try WordLookupStore.setFavorite(true, forKey: record.key, in: modelContext) {
                if let encounter = wordWindowEncounter {
                    ReaderEncounterWriter.write(
                        encounter, lookupKey: record.key, countsSighting: false, wantsCrop: true,
                        in: modelContext
                    )
                }
                wordWindow?.isInVocabulary = true
            }
        } catch {
            readerAlertMessage = "暂时无法加入生词本，请稍后重试。"
        }
    }

    /// 发音 on the word window: the reading when there is one, else the word.
    func toggleWordWindowSpeech() {
        guard let window = wordWindow, let language = window.language else { return }
        if isSpeakingWordWindow {
            stopWordWindowSpeech()
            return
        }
        let spoken = window.content.map { $0.reading ?? $0.headword } ?? window.word
        let playbackID = UUID()
        wordSpeechID = playbackID
        let service = speechService
        let rate = speechRate
        Task { @MainActor [weak self] in
            do {
                try await service.speak(
                    spoken,
                    language: language,
                    rate: rate,
                    onRangeChange: { _ in },
                    onFinish: { [weak self] _ in
                        guard let self, self.wordSpeechID == playbackID else { return }
                        self.wordSpeechID = nil
                        self.isSpeakingWordWindow = false
                    }
                )
                guard let self, self.wordSpeechID == playbackID else { return }
                self.isSpeakingWordWindow = true
            } catch {
                guard let self, self.wordSpeechID == playbackID else { return }
                self.wordSpeechID = nil
                self.isSpeakingWordWindow = false
                self.readerAlertMessage = Self.message(for: error)
            }
        }
    }

    private func stopWordWindowSpeech() {
        guard wordSpeechID != nil || isSpeakingWordWindow else { return }
        wordSpeechID = nil
        speechService.stop()
        isSpeakingWordWindow = false
    }

    /// The window goes (or gives way to another); the page highlight stays,
    /// closing the card for good is `dismissTranslation`.
    private func closeWordWindow() {
        wordWindowTask?.cancel()
        wordWindowTask = nil
        senseFollowTask?.cancel()
        senseFollowTask = nil
        stopWordWindowSpeech()
        wordWindowRecord = nil
        wordWindowEncounter = nil
        if wordWindow != nil { wordWindow = nil }
    }

    func contextualLookupDismissed() {
        shortTapCountedLookup = nil
        guard shortTapLookup != nil else { return }
        shortTapLookup = nil
        controller?.clearSelection()
    }

    /// The target language the card on screen goes to: the one chosen in its
    /// 原文 section (2.9.0), else the one in 翻译设置.
    var effectiveTargetLanguage: LanguageCode {
        cardTargetLanguageOverride ?? translationSettings.targetLanguage
    }

    /// What the card's source menu shows as chosen: this card's own choice,
    /// else the one in 翻译设置.
    var cardSourceChoice: TranslationSourceLanguageChoice {
        cardSourceChoiceOverride ?? translationSettings.sourceLanguageChoice
    }

    /// Whether the card's 原文 section has set a language of its own, so the
    /// page's translation of the block (made in 翻译设置' languages) is not
    /// the card's answer.
    private var cardHasOwnLanguages: Bool {
        cardSourceChoiceOverride != nil || cardTargetLanguageOverride != nil
    }

    /// The language the page reader read the card's block in, for the card's
    /// 自动 label and for what knows a block is already in the target
    /// language (2.9.0: the card takes it in; showing 已是中文 comes with the
    /// per-block language of the reading patch). Nil on a book's card.
    var cardRecognizedLanguage: LanguageCode? {
        guard isComicBook, translationState.request != nil else { return nil }
        return comicController?.presentedRecognizedLanguage
    }

    /// 源语言 in the card's 原文 section: this card is translated again from
    /// `choice`. On a comic the block is first read again in that language
    /// (自动: as the book reads it), and only then translated; the languages
    /// of other cards and 翻译设置 stay as they are.
    func chooseCardSourceLanguage(_ choice: TranslationSourceLanguageChoice) {
        guard translationState.request != nil, choice != cardSourceChoice else { return }
        cardSourceChoiceOverride = choice
        if isComicBook, comicCardHasBlock, comicController != nil {
            rereadComicCard(as: choice)
        } else {
            restartCardTranslation(sourceLanguage: preferredSourceLanguage(
                for: translationState.request?.sourceText ?? "",
                choice: choice
            ))
        }
    }

    /// 目标语言 in the card's 原文 section: this card is translated again into
    /// `language`.
    func chooseCardTargetLanguage(_ language: LanguageCode) {
        guard let current = translationState.request, language != effectiveTargetLanguage else { return }
        cardTargetLanguageOverride = language
        restartCardTranslation(sourceLanguage: current.sourceLanguage)
    }

    /// 本书都用这个源语言 (a comic's card, once a language is chosen): the
    /// choice becomes the book's own 语言, which the page is read in from
    /// now on, as 书籍信息 › 语言 sets it.
    func useCardSourceLanguageForWholeBook() {
        guard isComicBook,
              let tag = ReaderCardLanguage.bookLanguageTag(for: cardSourceChoice)
        else { return }
        // The pages keep turning the way they do: the direction is stored
        // before the language changes (2.9.0).
        guard comicController?.keepDirectionBeforeLanguageChange() ?? true else {
            cardAI.showToast("没能先记住这本书的翻页方向，语言没有改。")
            return
        }
        book.language = tag
        saveModelChanges()
        comicController?.setBookLanguage(tag)
        cardAI.showToast("已设为本书的源语言：\(cardSourceChoice.title)")
    }

    /// Whether the card offers 本书都用这个源语言.
    var cardOffersBookWideSourceLanguage: Bool {
        ReaderCardLanguage.offersBookWideSource(
            choice: cardSourceChoice,
            bookLanguageTag: book.language,
            isComic: isComicBook
        )
    }

    /// The failed card's 源语言：… entries in 更多; the choice is the card's own.
    func changeTranslationSource(_ language: LanguageCode?) {
        guard let current = translationState.request else { return }
        let choice: TranslationSourceLanguageChoice
        switch language {
        case .japanese?: choice = .japanese
        case .english?: choice = .english
        case .simplifiedChinese?: choice = .simplifiedChinese
        case nil: choice = .automatic
        }
        cardSourceChoiceOverride = choice
        restartCardTranslation(sourceLanguage: language ?? ReaderLanguageDetector.detect(
            text: current.sourceText,
            bookLanguage: nil
        ))
    }

    /// The card on screen asked again for `sourceLanguage`, into the card's
    /// target: the same text, context and place, a new request.
    private func restartCardTranslation(sourceLanguage resolvedLanguage: LanguageCode?) {
        guard let current = translationState.request else { return }
        let provider = providerDescriptor()
        let request = ReaderTranslationRequest(
            id: UUID(),
            bookID: current.bookID,
            sourceText: current.sourceText,
            contextText: current.contextText,
            sourceLanguage: resolvedLanguage,
            targetLanguage: effectiveTargetLanguage,
            provider: provider.choice,
            providerIdentifier: provider.identifier,
            providerVersion: provider.version,
            locatorJSON: current.locatorJSON,
            annotationLocatorJSON: current.annotationLocatorJSON,
            annotationAnchorJSON: current.annotationAnchorJSON,
            selectionFrame: translationAnchorFrame ?? current.selectionFrame,
            focusFrame: current.focusFrame,
            trigger: current.trigger,
            createdAt: Date()
        )
        refreshTranslationRetryCooldown(for: request)

        stopTranslationSpeech()
        cancelTranslationWatchdog()
        comicSoundLookupTask?.cancel()
        comicSoundLookupTask = nil
        comicSoundLookup = nil
        comicSoundLookupPendingRequestID = nil
        backendTranslationTask?.cancel()
        backendTranslationTask = nil
        // The AI answers went with the old translation.
        cardAI.reset()
        guard let resolvedLanguage else {
            translationConfiguration = nil
            translationState = .failure(request: request, error: .unsupportedLanguage)
            return
        }
        guard resolvedLanguage != request.targetLanguage else {
            translationConfiguration = nil
            translationState = .failure(request: request, error: sameLanguageError(resolvedLanguage))
            return
        }

        isCurrentTranslationFavorite = false
        isCurrentSelectionInVocabulary = false
        translationState = .loading(request)
        startTranslation(for: request)
    }

    /// A comic card's block read again in the language `choice` names, then
    /// translated from it (2.9.0). A block the reader corrected, typed text,
    /// or a reading that finds nothing in that language is translated as it
    /// stands, from the language chosen, with a word on the card saying so.
    private func rereadComicCard(as choice: TranslationSourceLanguageChoice) {
        guard let controller = comicController, let current = translationState.request else { return }
        let cardID = translationCardID
        let language = ReaderCardLanguage.mangaLanguage(for: choice)
        let fallbackLanguage = preferredSourceLanguage(for: current.sourceText, choice: choice)
        cardRereadTask?.cancel()
        let activity = "正在按\(choice == .automatic ? "原来的" : choice.title)重新识字…"
        readerActivityMessage = activity
        cardRereadTask = Task { [weak self] in
            let reread = await controller.rereadPresentedBlock(as: language)
            guard let self, !Task.isCancelled, self.translationCardID == cardID else { return }
            if self.readerActivityMessage == activity { self.readerActivityMessage = nil }
            switch reread {
            case let .read(payload):
                self.keepsCardLanguageChoices = true
                self.requestTranslation(for: payload)
                self.keepsCardLanguageChoices = false
            case .kept:
                self.restartCardTranslation(sourceLanguage: fallbackLanguage)
            case .nothingFound:
                self.cardAI.showToast("按\(choice.title)没有读出字，仍用原来的读法")
                self.restartCardTranslation(sourceLanguage: fallbackLanguage)
            }
        }
    }

    func retryTranslation() {
        guard canRetryTranslation,
              let current = translationState.request
        else { return }
        beginTranslationRetryCooldown(for: current)
        let provider = providerDescriptor()
        let request = ReaderTranslationRequest(
            id: UUID(),
            bookID: current.bookID,
            sourceText: current.sourceText,
            contextText: current.contextText,
            sourceLanguage: current.sourceLanguage,
            targetLanguage: effectiveTargetLanguage,
            provider: provider.choice,
            providerIdentifier: provider.identifier,
            providerVersion: provider.version,
            locatorJSON: current.locatorJSON,
            annotationLocatorJSON: current.annotationLocatorJSON,
            annotationAnchorJSON: current.annotationAnchorJSON,
            selectionFrame: translationAnchorFrame ?? current.selectionFrame,
            focusFrame: current.focusFrame,
            trigger: current.trigger,
            createdAt: Date()
        )
        guard let sourceLanguage = request.sourceLanguage else {
            translationConfiguration = nil
            inFlightTranslationRequestID = nil
            translationState = .failure(request: request, error: .unsupportedLanguage)
            return
        }
        guard sourceLanguage != request.targetLanguage else {
            translationConfiguration = nil
            inFlightTranslationRequestID = nil
            translationState = .failure(request: request, error: sameLanguageError(sourceLanguage))
            return
        }

        stopTranslationSpeech()
        cancelTranslationWatchdog()
        comicSoundLookupTask?.cancel()
        comicSoundLookupTask = nil
        comicSoundLookup = nil
        comicSoundLookupPendingRequestID = nil
        backendTranslationTask?.cancel()
        backendTranslationTask = nil
        // The AI answers went with the old translation.
        cardAI.reset()
        isCurrentTranslationFavorite = false
        isCurrentSelectionInVocabulary = false
        translationState = .loading(request)
        // On a comic, the answer also replaces the page's translation of the block.
        comicRetranslationRequestID = isComicBook ? request.id : nil
        startTranslation(for: request, ignoreCache: true)
    }

    func performPendingTranslation(using service: any TranslationService) async {
        guard case let .loading(request) = translationState,
              request.sourceLanguage != nil,
              inFlightTranslationRequestID != request.id
        else { return }

        let requestID = request.id
        inFlightTranslationRequestID = requestID
        defer {
            if inFlightTranslationRequestID == requestID {
                inFlightTranslationRequestID = nil
            }
            endTranslationStream(for: requestID)
        }

        do {
            let result = try await translateWithAutomaticRetry(
                using: service,
                request: request
            )
            guard isLoadingTranslation(requestID),
                  !Task.isCancelled
            else { return }

            let didCacheResult = translationCache.store(
                result,
                contextText: cacheContext(for: request)
            )
            guard isLoadingTranslation(requestID),
                  await windowHasGrown(for: requestID)
            else { return }
            cancelTranslationWatchdog(matching: requestID)
#if DEBUG
            ReaderOpeningTrace.mark("answer")
#endif
            translationState = .success(
                request: request,
                result: result,
                source: Self.resultSource(for: result)
            )
            refreshFavoriteState(for: result, request: request)
            refreshVocabularyState(for: request)
            recordCardLookupIfNeeded(for: request, translation: result.translatedText)
            recordReadSentence(for: request, result: result)
            if comicRetranslationRequestID == requestID {
                // 重新翻译 on a comic card (2.5.0): the page shows and keeps it too.
                comicRetranslationRequestID = nil
                comicController?.pageTranslationReplacedForPresentedBlock(
                    text: result.translatedText,
                    providerIdentifier: result.providerIdentifier,
                    identity: comicPageTranslationIdentity()
                )
            }
            if !didCacheResult {
                readerAlertMessage = ReaderTranslationDisplayError.persistenceFailed.message
            }
        } catch is CancellationError {
            guard isLoadingTranslation(requestID) else { return }
            cancelTranslationWatchdog(matching: requestID)
            translationState = .failure(request: request, error: .userCancelled)
        } catch {
            guard isLoadingTranslation(requestID) else { return }
            cancelTranslationWatchdog(matching: requestID)
            backendTranslationTask = nil
            if Self.isTransientTranslationError(error),
               beginAutomaticFallback(from: request)
            {
                return
            }
            translationState = .failure(
                request: request,
                error: Self.translationDisplayError(for: error, provider: request.provider)
            )
        }
    }

    func toggleTranslationFavorite() {
        guard case let .success(request, result, _) = translationState else { return }
        let newValue = !isCurrentTranslationFavorite
        do {
            var comic: TranslationFavoriteStore.ComicPlace?
            var place: ComicLearningPlace?
            if isComicBook, let controller = comicController, let found = controller.presentedLearningPlace {
                place = found
                comic = .init(pageIndex: found.pageIndex, regionJSON: found.regionJSON)
            }
            isCurrentTranslationFavorite = try translationFavorites.setFavorite(
                newValue,
                bookID: book.id,
                bookTitle: book.title,
                locatorJSON: request.locatorJSON,
                result: result,
                comic: comic
            )
            // A collected comic line keeps its picture (2.7.0 §2.4), cut in the
            // background; failing only loses the picture.
            if newValue, let place, let controller = comicController {
                let bookID = book.id
                let store = translationFavorites
                Task { @MainActor [weak controller] in
                    guard let jpeg = await controller?.learningCropJPEG(for: place) else {
                        Self.lookupLog.notice("A favorite's learning crop could not be made.")
                        return
                    }
                    store.attachCrop(jpeg, bookID: bookID, result: result, pageIndex: place.pageIndex)
                }
            }
        } catch {
            readerAlertMessage = "暂时无法保存译文收藏，请稍后重试。"
        }
    }

    func addCurrentSelectionToVocabulary() {
        guard case let .success(request, result, _) = translationState,
              let sourceLanguage = request.sourceLanguage,
              let term = ReaderVocabularyCandidate.term(
                  from: request.sourceText,
                  language: sourceLanguage
              )
        else {
            readerAlertMessage = "请先选中一个完整的中、英或日文词语。"
            return
        }
        guard !isCurrentSelectionInVocabulary,
              !isAddingCurrentSelectionToVocabulary
        else { return }

        vocabularyLookupTask?.cancel()
        isAddingCurrentSelectionToVocabulary = true
        let requestID = request.id
        let cardID = translationCardID
        let encounter = encounterContext(for: request, translation: result.translatedText, surface: term)
        let context = encounter.sentence ?? request.contextText ?? request.sourceText
        vocabularyLookupTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer {
                if self.translationState.request?.id == requestID {
                    self.isAddingCurrentSelectionToVocabulary = false
                }
                self.vocabularyLookupTask = nil
            }

            // The card counts its word once (2.1.0 §8). Its own lookup may
            // still be on its way: wait for it, and if it counted the word,
            // only star that record, as Android does.
            if let pending = self.cardLookupTask, pending.cardID == cardID {
                await pending.task.value
            }
            guard !Task.isCancelled,
                  self.translationState.request?.id == requestID
            else { return }
            if let counted = self.cardCountedLookup {
                do {
                    if try WordLookupStore.setFavorite(true, forKey: counted.key, in: self.modelContext) {
                        // The word is collected now: its place gets its crop, and the
                        // card's count stays as it was.
                        ReaderEncounterWriter.write(
                            encounter, lookupKey: counted.key, countsSighting: false, wantsCrop: true,
                            in: self.modelContext
                        )
                        self.refreshHintAfterCollecting(key: counted.key)
                        self.isCurrentSelectionInVocabulary = true
                        self.readerAlertMessage = "“\(term)”已加入生词本。"
                        return
                    }
                } catch {
                    self.readerAlertMessage = "暂时无法加入生词本，请稍后重试。"
                    return
                }
            }

            // Saving a translation is not consent to send a second request for a definition.
            let explanation: WordExplanation
            if let local = await self.lexicalLookupService.localLookup(
                word: term, sentenceContext: context, language: sourceLanguage
            ) {
                explanation = local
            } else {
                explanation = WordExplanation(
                    surfaceForm: term,
                    lemma: nil,
                    reading: nil,
                    language: sourceLanguage,
                    partOfSpeech: nil,
                    definitions: [result.translatedText],
                    usageNote: "从阅读正文加入；释义来自本次译文。",
                    sentenceContext: context
                )
            }

            guard !Task.isCancelled,
                  self.translationState.request?.id == requestID
            else { return }
            do {
                // The card's own lookup counted nothing: this is the
                // card's one lookup, and its 查词 does not count it again.
                let record = try self.recordCardLookup(explanation, cardID: cardID, encounter: encounter)
                if !record.isFavorite {
                    try WordLookupStore.setFavorite(
                        true,
                        for: record,
                        in: self.modelContext
                    )
                }
                ReaderEncounterWriter.write(
                    encounter, lookupKey: record.lookupKey, countsSighting: false, wantsCrop: true,
                    in: self.modelContext
                )
                self.refreshHintAfterCollecting(key: record.lookupKey)
                self.isCurrentSelectionInVocabulary = true
                self.readerAlertMessage = "“\(term)”已加入生词本。"
            } catch {
                self.readerAlertMessage = "暂时无法加入生词本，请稍后重试。"
            }
        }
    }

    /// The word was collected from this card: its hint shows the status now.
    private func refreshHintAfterCollecting(key: String) {
        guard let record = WordLookupStore.find(key: key, in: modelContext) else { return }
        currentLookupHint = lookupHint(record: record)
        refreshPreviousEncounter(key: key)
    }

    /// Neighbouring PDF pages are local evidence for a cut sentence. Keep
    /// them out of both the provider request and the translation cache key.
    private func expansionContext(for request: ReaderTranslationRequest) -> String? {
        guard let pdf = controller as? PDFReaderViewController else { return request.contextText }
        return pdf.expansionContext(for: request.sourceText, localContext: request.contextText)
    }

    func expandTranslationAcrossPage() {
        guard let current = translationState.request,
              current.trigger != .crossPageExpansion,
              !isExpandingCrossPageTranslation
        else { return }

        if let expansion = crossPageExpansion(
            for: current,
            contextText: expansionContext(for: current)
        ) {
            requestTranslation(for: crossPagePayload(expansion, request: current))
            return
        }

        guard let controller, !(controller is PDFReaderViewController) else {
            readerAlertMessage = "当前选区附近没有更多可扩展的完整句段。"
            return
        }
        let requestID = current.id
        crossPageExpansionTask?.cancel()
        crossPageExpansionRequestID = requestID
        isExpandingCrossPageTranslation = true
        readerActivityMessage = "正在读取跨页句段…"
        crossPageExpansionTask = Task { @MainActor [weak self, weak controller] in
            guard let self, let controller else { return }
            defer {
                if self.crossPageExpansionRequestID == requestID {
                    self.crossPageExpansionRequestID = nil
                    self.crossPageExpansionTask = nil
                    self.isExpandingCrossPageTranslation = false
                    if self.readerActivityMessage == "正在读取跨页句段…" {
                        self.readerActivityMessage = nil
                    }
                }
            }
            let context = await controller.crossPageContext(
                for: current.sourceText
            )
            guard !Task.isCancelled,
                  self.translationState.request?.id == requestID
            else { return }

            guard let expansion = self.crossPageExpansion(
                for: current,
                contextText: context
            ) else {
                self.readerAlertMessage = "未找到可确认的跨页完整句段，请在页边界附近重新选择。"
                return
            }
            self.requestTranslation(
                for: self.crossPagePayload(expansion, request: current)
            )
        }
    }

    /// `lensMode` nil is the plain sentence-structure analysis; a mode asks
    /// one of the AI reading lens questions, shaped by the companion mode and
    /// by how this book's lookups and reviews have gone.
    func requestContextExplanation(
        ignoreCache: Bool = false,
        lensMode: AIReadingLensMode? = nil
    ) {
        guard let translationRequest = translationState.request,
              !translationRequest.sourceText.isEmpty
        else {
            contextExplanationState = .failure(
                request: nil,
                error: .invalidSelection
            )
            isShowingContextExplanation = true
            return
        }
        guard let resolved = resolvedContextExplanationService() else {
            contextExplanationState = .failure(
                request: nil,
                error: .configurationMissing
            )
            isShowingContextExplanation = true
            return
        }

        contextExplanationTask?.cancel()
        cancelContextExplanationWatchdog()
        let prepared = ContextExplanationInputPolicy.prepared(
            ContextExplanationRequest(
                focusedText: translationRequest.sourceText,
                contextText: translationRequest.contextText,
                sourceLanguage: translationRequest.sourceLanguage,
                responseLanguage: translationSettings.targetLanguage
            )
        )
        let lens = lensMode.map { mode in
            ReadingLensOptions(
                mode: mode,
                companionMode: companion.mode,
                assist: AdaptiveReadingAssistPolicy.resolve(
                    readingSignals(),
                    mode: companion.mode,
                    bookID: companion.bookID
                )
            )
        }
        let request = ReaderContextExplanationRequest(
            id: UUID(),
            focusedText: prepared.focusedText,
            contextText: prepared.contextText,
            sourceLanguage: prepared.sourceLanguage,
            responseLanguage: prepared.responseLanguage,
            providerIdentifier: resolved.identifier,
            providerVersion: resolved.version,
            lens: lens
        )
        let cacheKey = contextExplanationCacheKey(for: request)
        isShowingContextExplanation = true
        if !ignoreCache, let cached = cachedContextExplanation(cacheKey) {
            contextExplanationState = .success(request: request, result: cached)
            return
        }

        contextExplanationState = .loading(request)
        scheduleContextExplanationWatchdog(for: request)
        contextExplanationTask = Task { @MainActor [weak self] in
            guard let self else { return }
            do {
                // Counted under 讲解 (2.9.0).
                let rawResult = try await AIUsageContext.$feature.withValue(.explain) {
                    try await resolved.service.explain(
                        ContextExplanationRequest(
                            focusedText: request.focusedText,
                            contextText: request.contextText,
                            sourceLanguage: request.sourceLanguage,
                            responseLanguage: request.responseLanguage,
                            lens: request.lens
                        )
                    )
                }
                guard let result = ContextExplanationOutputPolicy.validated(
                    rawResult
                ) else {
                    throw ServiceError.resultNotFound
                }
                guard !Task.isCancelled,
                      case let .loading(active) = contextExplanationState,
                      active.id == request.id
                else { return }
                cancelContextExplanationWatchdog(matching: request.id)
                keepContextExplanation(result, key: cacheKey, request: request)
                contextExplanationState = .success(request: request, result: result)
                contextExplanationTask = nil
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                cancelContextExplanationWatchdog(matching: request.id)
                contextExplanationState = .failure(
                    request: request,
                    error: Self.contextExplanationError(for: error)
                )
                contextExplanationTask = nil
            }
        }
    }

    func grammarNoteDraft(request: ReaderContextExplanationRequest, result: ContextExplanationResult) -> GrammarNoteDraft {
        GrammarNoteDraft(title: String(request.focusedText.prefix(40)), sentence: request.focusedText,
            explanation: result.explanation, language: request.sourceLanguage?.rawValue ?? "auto",
            bookID: book.id, bookTitle: book.title,
            locatorJSON: currentLocator?.readerJSONString)
    }

    func retryContextExplanation() {
        requestContextExplanation(
            ignoreCache: true,
            lensMode: currentContextExplanationRequest?.lens?.mode
        )
    }

    private var currentContextExplanationRequest: ReaderContextExplanationRequest? {
        switch contextExplanationState {
        case .idle:
            return nil
        case let .loading(request), let .success(request, _):
            return request
        case let .failure(request, _):
            return request
        }
    }

    /// What a lens answer was based on, shown under its title.
    func readingLensBasis(for request: ReaderContextExplanationRequest) -> String? {
        guard let lens = request.lens else { return nil }
        var parts = [request.contextText == nil ? "依据：当前选区" : "依据：当前选区 + 有限前后文"]
        if chapterTitle != book.title, !ReadingCompanionText.isBlank(chapterTitle) {
            parts.append(chapterTitle)
        }
        parts.append("按\(lens.companionMode.title)读")
        parts.append(lens.assistLevel.title)
        parts.append("防剧透")
        return parts.joined(separator: " · ")
    }

    /// The reader's lookups and review results; read on demand, never sent anywhere.
    private func readingSignals() -> [ReadingErrorSignal] {
        let records = (try? modelContext.fetch(FetchDescriptor<WordLookupRecord>())) ?? []
        return ReadingCompanionSignals.from(records)
    }

    func dismissContextExplanation() {
        contextExplanationTask?.cancel()
        contextExplanationTask = nil
        cancelContextExplanationWatchdog()
        isShowingContextExplanation = false
        contextExplanationState = .idle
    }

    /// When the window last closed, for the 250 ms after it in which a second
    /// tap does not count (`ReaderTapArbitration`).
    @ObservationIgnored private var windowClosedAtUptime: TimeInterval?

    /// A window is on screen: the translation card (the word window joins it).
    var isWindowOpen: Bool {
        translationState != .idle || wordWindow != nil
    }

    /// 窗口打开时点别处 as the shared arbitration reads it.
    var windowOutsideTapSetting: ReaderTapArbitration.OutsideTapSetting {
        let raw = UserDefaults.standard.string(forKey: ReaderWindowSettings.outsideTapKey)
        return ReaderWindowSettings.OutsideTap.resolved(raw) == .lookupNew ? .lookupNew : .closeOnly
    }

    @ObservationIgnored var touchBeganInReaderMenu = false

    /// Hands a reader surface what it needs to tell a tap away from an open
    /// window (2.10.0 SPEC 2.4).
    func wireWindowTapGate(on controller: AnyObject) {
        guard let gated = controller as? any ReaderWindowTapGated else { return }
        gated.isWindowOpen = { [weak self] in self?.isWindowOpen ?? false }
        gated.windowOutsideTapSetting = { [weak self] in
            guard let self, !self.touchBeganInReaderMenu else { return .closeOnly }
            return self.windowOutsideTapSetting
        }
        gated.millisecondsSinceWindowClosed = { [weak self] in
            guard let at = self?.windowClosedAtUptime else { return nil }
            return (ProcessInfo.processInfo.systemUptime - at) * 1000
        }
        gated.onOutsideTapClose = { [weak self] in
            guard let self, !self.touchBeganInReaderMenu else { return }
            self.dismissTranslation()
        }
    }

    func dismissTranslation() {
        if translationState != .idle || wordWindow != nil {
            windowClosedAtUptime = ProcessInfo.processInfo.systemUptime
        }
        closeWordWindow()
#if DEBUG
        // Who closed an open card, for the selection UI tests (2.5.0).
        if translationState.request != nil,
           ProcessInfo.processInfo.arguments.contains("--jerreader-selection-ui-test")
        {
            let callers = Thread.callStackSymbols.dropFirst().prefix(4).map { frame in
                String(frame.split(separator: " ", omittingEmptySubsequences: true)
                    .dropFirst(3).joined(separator: " ").prefix(140))
            }
            (controller as? EPUBReaderViewController)?
                .noteSelectionUITestEvent("card closed by " + callers.joined(separator: " < "))
        }
#endif
        dismissContextExplanation()
        // The next card opens with its 原文 closed (2.6.0).
        isComicSourceExpanded = false
        comicVisionTask?.cancel()
        comicVisionTask = nil
        comicVision = nil
        comicSoundLookupTask?.cancel()
        comicSoundLookupTask = nil
        comicSoundLookup = nil
        crossPageExpansionTask?.cancel()
        crossPageExpansionTask = nil
        isExpandingCrossPageTranslation = false
        if readerActivityMessage == "正在读取跨页句段…" {
            readerActivityMessage = nil
        }
        cancelTranslationWatchdog()
        backendTranslationTask?.cancel()
        backendTranslationTask = nil
        translationConfiguration = nil
        inFlightTranslationRequestID = nil
        // Pieces of the closed card's answers must not reach the next card.
        beginNewTranslationCard()
        cardRereadTask?.cancel()
        cardRereadTask = nil
        cardSourceChoiceOverride = nil
        cardTargetLanguageOverride = nil
        translationState = .idle
        translationAnchorFrame = nil
        isCurrentTranslationFavorite = false
        isCurrentSelectionInVocabulary = false
        vocabularyLookupTask?.cancel()
        vocabularyLookupTask = nil
        isAddingCurrentSelectionToVocabulary = false
        isCurrentSelectionAnnotated = false
        translationRetryCooldownTask?.cancel()
        translationRetryCooldownTask = nil
        isTranslationRetryCoolingDown = false
        stopTranslationSpeech()
#if DEBUG
        (controller as? EPUBReaderViewController)?.clearTranslationUITestDiagnostics()
#endif
        controller?.clearSelection()
    }

    func toggleTranslationSpeech() {
        guard let request = translationState.request,
              let sourceLanguage = request.sourceLanguage
        else { return }

        if isSpeakingTranslationSource {
            stopTranslationSpeech()
            return
        }

        let requestID = request.id
        let playbackID = UUID()
        let spokenText = request.sourceText.trimmingCharacters(
            in: .whitespacesAndNewlines
        )
        let totalLength = (spokenText as NSString).length
        guard totalLength > 0 else { return }
        speechPlaybackID = playbackID
        Task { @MainActor [weak self] in
            guard let self else { return }
            do {
                try await speechService.speak(
                    spokenText,
                    language: sourceLanguage,
                    rate: speechRate,
                    onRangeChange: { [weak self] range in
                        guard let self,
                              self.speechPlaybackID == playbackID,
                              self.translationState.request?.id == requestID
                        else { return }
                        self.controller?.updateSpeechHighlight(
                            ReaderSpeechHighlight(
                                utf16Range: range,
                                totalLength: totalLength
                            )
                        )
                    },
                    onFinish: { [weak self] _ in
                        guard let self,
                              self.speechPlaybackID == playbackID
                        else { return }
                        self.speechPlaybackID = nil
                        self.isSpeakingTranslationSource = false
                        self.controller?.updateSpeechHighlight(nil)
                    }
                )
                guard translationState.request?.id == requestID,
                      speechPlaybackID == playbackID
                else { return }
                isSpeakingTranslationSource = true
            } catch {
                guard translationState.request?.id == requestID,
                      speechPlaybackID == playbackID
                else { return }
                speechPlaybackID = nil
                isSpeakingTranslationSource = false
                controller?.updateSpeechHighlight(nil)
                readerAlertMessage = Self.message(for: error)
            }
        }
    }

    func flushProgress() {
        saveTask?.cancel()
        saveTask = nil
        pauseReadingSession()
        if let pendingLocator {
            persist(locator: pendingLocator)
        } else {
            saveModelChanges()
            activePublicationService?.reassertBookFileMetadata()
        }
    }

    func close() {
        guard !isClosed else { return }
        isClosed = true
        quickTranslationIndicatorDidDisappear()
        cancelChromeAutoHide()
        chapterEstimateTask?.cancel()
        chapterEstimateTask = nil
        loadAttemptID = nil
        publicationOpenTask?.cancel()
        publicationOpenTask = nil
        loadWatchdogTask?.cancel()
        loadWatchdogTask = nil
        dismissTranslation()
        flushProgress()
        searchModel.cancel()
        controller?.onLocationChange = nil
        controller?.onSelectedText = nil
        controller?.onSelectionFrameChange = nil
        controller?.onContentTap = nil
        controller?.onReaderError = nil
        controller?.onReaderActivityChange = nil
        controller?.onPaginationModeChange = nil
        controller?.onAnnotationActivated = nil
        controller = nil
        readerActivityMessage = nil
        publication?.close()
        publication = nil
        activePublicationService?.finishBookFileAccess()
        activePublicationService = nil
    }

    private func receive(locator: Locator) {
        if openingLocator == nil { openingLocator = locator }
#if DEBUG
        selectionUITestLastLocationAt = Date()
#endif
        // The page moved: an open window's character is gone, so it fades where
        // it is when it closes (3.0.0 SPEC 9.3).
        if pendingLocator != nil {
            ReaderWindowMotion.collapseAnchor = nil
        }
        if pendingLocator != nil, translationState.request != nil {
#if DEBUG
            (controller as? EPUBReaderViewController)?.noteSelectionUITestEvent("card closed by a location change")
#endif
            dismissTranslation()
        }
        if let previous = currentLocator,
           previous.href.string != locator.href.string
               || previous.locations.progression != locator.locations.progression
               || previous.locations.position != locator.locations.position
        {
            pageTurnCount += 1
        }
        pendingLocator = locator
        currentLocator = locator
        settleOutlineJump(at: locator)
        // The outline is checked first because its titles can be repaired from
        // document headings; a raw locator title is whatever the publication's
        // navigation document happened to contain, which is sometimes just a
        // running number.
        chapterTitle = ReaderChapterTitle.display(
            outlineTitle: currentOutlineItem?.title,
            locatorTitle: locator.title,
            bookTitle: book.title
        )
        progress = readingProgress(at: locator, fallback: 0)
        refreshChapterTimeEstimate()
        bookmarkPageKey = ReadingBookmarkStore.key(bookID: book.id, locator: locator)
        isCurrentLocationBookmarked = bookmarkStore.isBookmarked(
            bookID: book.id,
            locator: locator
        )

        saveTask?.cancel()
        saveTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(700))
            guard !Task.isCancelled, let self, let locator = self.pendingLocator else { return }
            self.persist(locator: locator)
        }
    }

    private func receivePaginationMode(_ isPaginated: Bool) {
        isPageLocked = isPaginated
    }

    /// Updates only the pop-up anchor. This deliberately does not create a
    /// translation request, so dragging a handle can move the pop-up at the
    /// display refresh rate without repeatedly contacting a translation
    /// provider.
    func receiveSelectionFrame(_ frame: CGRect?) {
        guard let frame,
              frame.minX.isFinite,
              frame.minY.isFinite,
              frame.width.isFinite,
              frame.height.isFinite,
              !frame.isEmpty
        else {
            guard translationAnchorFrame != nil else { return }
            translationAnchorFrame = nil
            return
        }
        let standardized = frame.standardized
        if let current = translationAnchorFrame,
           abs(current.minX - standardized.minX) < 0.75,
           abs(current.minY - standardized.minY) < 0.75,
           abs(current.width - standardized.width) < 0.75,
           abs(current.height - standardized.height) < 0.75
        {
            return
        }
        translationAnchorFrame = standardized
    }

    private func readingProgress(at locator: Locator, fallback: Double) -> Double {
        ReaderPDFProgress.adjusted(
            min(max(locator.locations.totalProgression ?? fallback, 0), 1),
            position: locator.locations.position,
            pageCount: pdfPageCount
        )
    }

    /// Runs once the PDF is on screen; see `ReaderPDFProgress`.
    private func resolvePDFPageCount() async {
        guard book.format == .pdf, let publication,
              let count = await publication.positions().getOrNil()?.count,
              count > 0, !isClosed
        else { return }
        pdfPageCount = count
        if let currentLocator {
            progress = readingProgress(at: currentLocator, fallback: progress)
        }
    }

    private func persist(locator: Locator) {
        book.lastReadLocatorJSON = locator.readerJSONString
        book.lastReadProgress = readingProgress(at: locator, fallback: progress)
        book.lastOpenedAt = Date()
        saveModelChanges()
        activePublicationService?.reassertBookFileMetadata()
    }

    func setReadingActive(_ active: Bool) {
        isReadingSceneActive = active
        if active {
            resumeReadingSession()
        } else {
            pauseReadingSession()
            flushProgress()
        }
    }

    private func resumeReadingSession() {
        guard case .ready = loadState,
              readingSessionStartedAt == nil,
              !isClosed
        else { return }
        readingSessionStartedAt = Date()
    }

    private func pauseReadingSession() {
        guard let startedAt = readingSessionStartedAt else { return }
        readingSessionStartedAt = nil
        let elapsed = Date().timeIntervalSince(startedAt)
        guard elapsed.isFinite, elapsed > 0 else { return }
        // Scene phase and reader dismissal normally bound a session. The cap
        // prevents an unexpected lifecycle callback gap from inflating stats.
        book.totalReadingSeconds += min(elapsed, 6 * 60 * 60)
        if UserDefaults.standard.object(forKey: ReadingActivity.enabledKey) as? Bool ?? true {
            var activity = ReadingActivity.decode(book.activityData)
            activity.record(from: startedAt, to: Date())
            book.activityData = try? JSONEncoder().encode(activity)
        }
        saveModelChanges()
    }

    private func navigate(to locator: Locator) {
        guard let controller else { return }
        dismissTranslation()
        controller.navigate(to: locator)
    }

    private func refreshBookmarks() {
        bookmarks = bookmarkStore.bookmarks(for: book.id)
        guard let locator = currentLocator ?? controller?.currentLocator else {
            isCurrentLocationBookmarked = false
            bookmarkPageKey = ""
            return
        }
        bookmarkPageKey = ReadingBookmarkStore.key(bookID: book.id, locator: locator)
        isCurrentLocationBookmarked = bookmarkStore.isBookmarked(
            bookID: book.id,
            locator: locator
        )
    }

    private func refreshAnnotations() {
        annotations = annotationStore.annotations(for: book.id)
        controller?.applyAnnotations(annotations.map(ReaderAnnotationPresentation.init))
        refreshCurrentAnnotationState(for: translationState.request)
    }

    private func refreshCurrentAnnotationState(
        for request: ReaderTranslationRequest?
    ) {
        guard let request,
              let locatorJSON = request.annotationLocatorJSON
        else {
            isCurrentSelectionAnnotated = false
            return
        }
        isCurrentSelectionAnnotated = annotationStore.annotation(
            bookID: book.id,
            locatorJSON: locatorJSON,
            selectedText: request.sourceText
        ) != nil
    }

    private func annotationDraftForCurrentSelection() -> ReaderAnnotationEditorDraft? {
        guard let request = translationState.request,
              let locatorJSON = request.annotationLocatorJSON,
              request.trigger != .crossPageExpansion
        else { return nil }
        if let existing = annotationStore.annotation(
            bookID: book.id,
            locatorJSON: locatorJSON,
            selectedText: request.sourceText
        ) {
            return ReaderAnnotationEditorDraft(
                annotationID: existing.id,
                locatorJSON: existing.locatorJSON,
                anchorJSON: request.annotationAnchorJSON ?? existing.anchorJSON,
                selectedText: existing.selectedText,
                noteText: existing.noteText,
                color: existing.color,
                chapterTitle: existing.chapterTitle,
                progress: existing.progress
            )
        }
        let locatorProgress = (try? Locator(jsonString: locatorJSON))?
            .locations.totalProgression
        return ReaderAnnotationEditorDraft(
            annotationID: nil,
            locatorJSON: locatorJSON,
            anchorJSON: request.annotationAnchorJSON,
            selectedText: request.sourceText,
            noteText: "",
            color: .yellow,
            chapterTitle: chapterTitle,
            progress: locatorProgress ?? progress
        )
    }

    private func editAnnotation(withID annotationID: UUID) {
        guard let annotation = annotations.first(where: { $0.id == annotationID }) else {
            return
        }
        // Direct activation on the page owns the whole touch. Leave no
        // pending card underneath the editor, even after a late callback.
        if translationState != .idle || wordWindow != nil { dismissTranslation() }
        editAnnotation(annotation)
    }

    private func applyPreferencesAndSave() {
        if translationState.request != nil {
            dismissTranslation()
        }
        controller?.applyPreferences(
            fontSize: fontSize,
            theme: theme,
            fontChoice: fontChoice,
            lineHeight: lineHeight,
            paragraphSpacing: paragraphSpacing,
            pageMargins: pageMargins,
            textOrientation: textOrientation,
            readingMode: readingMode,
            customBackgroundHex: customBackgroundHex,
            customSelectionColorHex: customSelectionColorHex
        )
        saveModelChanges()
    }

    private func saveModelChanges() {
        do {
            try modelContext.save()
            hasReportedPersistenceFailure = false
        } catch {
            guard !hasReportedPersistenceFailure else { return }
            hasReportedPersistenceFailure = true
            readerAlertMessage = "阅读进度或设置暂时无法保存。请检查本机存储空间；App 会在下一次进度更新时继续尝试。"
        }
    }

    private func startTranslation(
        for request: ReaderTranslationRequest,
        ignoreCache: Bool = false
    ) {
        guard translationState.request?.id == request.id,
              let sourceLanguage = request.sourceLanguage
        else { return }
        // 原文点词对照 (2.10.0): the word tables are built while the card
        // opens, so a tap on the 原文 finds them ready. Idempotent.
        TapWordService.shared.prepare()
        translationStopwatch = (request.id, .now, false)

        // 整页翻译 (2.5.0): a block the page was translated with shows that
        // translation, with no new request.
        if !ignoreCache, isComicBook, !cardHasOwnLanguages,
           let page = comicController?.pageTranslationForPresentedBlock(identity: comicPageTranslationIdentity())
        {
            cancelTranslationWatchdog(matching: request.id)
            translationConfiguration = nil
            let result = TranslationResult(
                sourceText: request.sourceText,
                translatedText: page.text,
                sourceLanguage: sourceLanguage,
                targetLanguage: request.targetLanguage,
                providerIdentifier: page.providerIdentifier,
                providerVersion: page.providerVersion,
                isFromCache: true
            )
            translationState = .success(request: request, result: result, source: .cache)
            refreshFavoriteState(for: result, request: request)
            refreshVocabularyState(for: request)
            recordCardLookupIfNeeded(for: request, translation: result.translatedText)
            recordReadSentence(for: request, result: result)
            return
        }

#if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--jerreader-selection-ui-test") {
            translationConfiguration = nil
            if let frame = request.selectionFrame {
                (controller as? EPUBReaderViewController)?
                    .installTranslationUITestSelection(frameInWindow: frame)
            }
            backendTranslationTask = Task { [weak self] in
                await self?.performPendingTranslation(using: MockTranslationService())
            }
            return
        }
        // The sample-book checks tap a real sentence; the answer comes from
        // the Mock so the run needs neither a network nor a language pack.
        if ProcessInfo.processInfo.arguments.contains("--jerreader-mock-translation-ui-test") {
            translationConfiguration = nil
            // The AI-bar check streams the translation too, and marks where
            // the selection is so it can see the card keep clear of it.
            let streams = Self.isCardAIUITest
            if streams, let frame = request.selectionFrame {
                (controller as? EPUBReaderViewController)?
                    .installTranslationUITestSelection(frameInWindow: frame)
            }
            backendTranslationTask = Task { [weak self] in
                if ProcessInfo.processInfo.arguments.contains("--jerreader-ink-midpoint") ||
                    ProcessInfo.processInfo.arguments.contains("--jerreader-check-ink-selection") {
                    try? await Task.sleep(for: .milliseconds(800))
                    guard !Task.isCancelled else { return }
                }
                await self?.performPendingTranslation(
                    using: MockTranslationService(streamsPartialText: streams)
                )
            }
            return
        }
#endif

        if UserDefaults.standard.object(forKey: ReadingActivity.enabledKey) as? Bool ?? true {
            var activity = ReadingActivity.decode(book.activityData)
            activity.query(at: Date())
            book.activityData = try? JSONEncoder().encode(activity)
            saveModelChanges()
        }
        if !ignoreCache,
           let result = translationCache.result(
               for: request.sourceText,
               contextText: cacheContext(for: request),
               sourceLanguage: sourceLanguage,
               targetLanguage: request.targetLanguage,
               providerIdentifier: request.providerIdentifier,
               providerVersion: request.providerVersion
           )
        {
            cancelTranslationWatchdog(matching: request.id)
            translationConfiguration = nil
            translationState = .success(
                request: request,
                result: result,
                source: .cache
            )
            refreshFavoriteState(for: result, request: request)
            refreshVocabularyState(for: request)
            recordCardLookupIfNeeded(for: request, translation: result.translatedText)
            recordReadSentence(for: request, result: result)
            return
        }

        switch request.provider {
        case .apple:
            configureAppleTranslation(for: request, forceRestart: false)
            scheduleTranslationWatchdog(for: request)

        case .directAPI:
            translationConfiguration = nil
            guard let configuration = translationSettings.directAPIConfiguration else {
                translationState = .failure(
                    request: request,
                    error: .providerConfigurationInvalid
                )
                return
            }
            let service = DirectAITranslationService(configuration: configuration)
            backendTranslationTask = Task { [weak self] in
                guard let self else { return }
                await self.performPendingTranslation(using: service)
            }
            scheduleTranslationWatchdog(for: request)

        case .backendProxy:
            translationConfiguration = nil
            guard let configuration = translationSettings.backendConfiguration else {
                translationState = .failure(
                    request: request,
                    error: .providerConfigurationInvalid
                )
                return
            }
            let service = backendTranslationServiceFactory(configuration)
            backendTranslationTask = Task { [weak self] in
                guard let self else { return }
                await self.performPendingTranslation(using: service)
            }
            scheduleTranslationWatchdog(for: request)
        }
    }

    private func configureAppleTranslation(
        for request: ReaderTranslationRequest,
        forceRestart: Bool
    ) {
        guard let sourceLanguage = request.sourceLanguage else { return }

        if var configuration = translationConfiguration {
            configuration.source = sourceLanguage.localeLanguage
            configuration.target = request.targetLanguage.localeLanguage
            configuration.invalidate()
            translationConfiguration = configuration
        } else {
            var configuration = TranslationSession.Configuration(
                source: sourceLanguage.localeLanguage,
                target: request.targetLanguage.localeLanguage
            )
            if forceRestart {
                configuration.invalidate()
            }
            translationConfiguration = configuration
        }
    }

    private func scheduleTranslationWatchdog(for request: ReaderTranslationRequest) {
        cancelTranslationWatchdog()
        let requestID = request.id
        translationWatchdogRequestID = requestID
        // Set before either task runs, so the request's first delta finds it.
        let startedAt = ContinuousClock.now
        let activity = AIStreamActivity(now: startedAt)
        if request.provider != .apple {
            translationStreamActivity = (requestID, activity)
        }
        translationWatchdogTask = Task { @MainActor [weak self] in
            guard let self else { return }
            var timeoutError = ReaderTranslationDisplayError.timedOut

            do {
                if request.provider == .apple {
                    try await Task.sleep(for: translationTiming.appleLaunchRetryDelay)
                    guard isLoadingTranslation(requestID) else { return }

                    // SwiftUI can occasionally fail to materialize a new
                    // TranslationSession task after a rapid configuration
                    // change. Invalidate once if the action never entered.
                    if inFlightTranslationRequestID != requestID {
                        configureAppleTranslation(for: request, forceRestart: true)
                        try await Task.sleep(for: translationTiming.appleLaunchTimeout)
                        guard isLoadingTranslation(requestID) else { return }

                        // A session that still has not entered after the
                        // invalidation is a launch failure, not a language-pack
                        // download. Exit quickly instead of showing an endless
                        // loading card.
                        guard inFlightTranslationRequestID == requestID else {
                            finishTranslationTimeout(for: request)
                            return
                        }
                    }
                    try await Task.sleep(for: translationTiming.appleRequestTimeout)
                    guard isLoadingTranslation(requestID) else { return }
                    finishTranslationTimeout(
                        for: request,
                        error: .appleLanguagePreparationTimedOut
                    )
                    return
                } else {
                    // A streamed answer gets the same limit again after each
                    // delta, up to the total cap (2.1.0).
                    let total = translationTiming.streamingTotalTimeout
                    try await activity.waitUntilTimedOut(
                        idle: translationTiming.backendRequestTimeout,
                        total: total
                    )
                    // Still being written at the cap, rather than gone quiet.
                    if ContinuousClock.now >= startedAt + total {
                        timeoutError = .streamTimedOut
                    }
                }
            } catch {
                return
            }

            guard isLoadingTranslation(requestID) else { return }
            finishTranslationTimeout(for: request, error: timeoutError)
        }
    }

    private func finishTranslationTimeout(
        for request: ReaderTranslationRequest,
        error: ReaderTranslationDisplayError = .timedOut
    ) {
        guard isLoadingTranslation(request.id) else { return }
        backendTranslationTask?.cancel()
        backendTranslationTask = nil
        translationConfiguration = nil
        if inFlightTranslationRequestID == request.id {
            inFlightTranslationRequestID = nil
        }
        if translationWatchdogRequestID == request.id {
            translationWatchdogRequestID = nil
            translationWatchdogTask = nil
        }
        if beginAutomaticFallback(from: request) {
            return
        }
        translationState = .failure(request: request, error: error)
    }

    private func cancelTranslationWatchdog(matching requestID: UUID? = nil) {
        guard requestID == nil || translationWatchdogRequestID == requestID else { return }
        translationWatchdogTask?.cancel()
        translationWatchdogTask = nil
        translationWatchdogRequestID = nil
    }

    private func isLoadingTranslation(_ requestID: UUID) -> Bool {
        guard case let .loading(request) = translationState else { return false }
        return request.id == requestID
    }

    private func refreshFavoriteState(
        for result: TranslationResult,
        request: ReaderTranslationRequest
    ) {
        isCurrentTranslationFavorite = translationFavorites.isFavorite(
            bookID: request.bookID,
            sourceText: result.sourceText,
            sourceLanguage: result.sourceLanguage,
            targetLanguage: result.targetLanguage,
            pageIndex: comicController?.presentedLearningPlace?.pageIndex
        )
    }

    private func refreshVocabularyState(for request: ReaderTranslationRequest) {
        guard let language = request.sourceLanguage,
              let term = ReaderVocabularyCandidate.term(
                  from: request.sourceText,
                  language: language
              )
        else {
            isCurrentSelectionInVocabulary = false
            return
        }
        isCurrentSelectionInVocabulary = WordLookupStore.isFavorite(
            word: term,
            language: language,
            in: modelContext
        )
    }

    private func crossPageExpansion(
        for request: ReaderTranslationRequest,
        contextText: String?
    ) -> ReaderCrossPageExpansion? {
        ReaderCrossPageTranslationResolver.expansion(
            sourceText: request.sourceText,
            contextText: contextText,
            language: request.sourceLanguage,
            maximumCharacterCount: Self.maxTranslationCharacterCount
        )
    }

    private func crossPagePayload(
        _ expansion: ReaderCrossPageExpansion,
        request: ReaderTranslationRequest
    ) -> ReaderSelectionPayload {
        ReaderSelectionPayload(
            text: expansion.text,
            contextText: book.format == .pdf ? nil : expansion.contextText,
            locatorJSON: request.locatorJSON,
            annotationLocatorJSON: nil,
            annotationAnchorJSON: nil,
            allowsAnnotation: false,
            frame: translationAnchorFrame ?? request.selectionFrame,
            focusFrame: request.focusFrame,
            trigger: .crossPageExpansion
        )
    }

    /// Apple Translation does not consume the optional context, so including
    /// it in the persistent key would create duplicate cache entries for the
    /// same sentence selected through different interaction layers. AI proxy
    /// translations keep the context in their key because it can affect output.
    private func cacheContext(for request: ReaderTranslationRequest) -> String? {
        switch request.provider {
        case .apple:
            return nil
        case .directAPI, .backendProxy:
            return request.contextText
        }
    }

    private func providerDescriptor() -> (
        choice: TranslationProviderChoice,
        identifier: String,
        version: String
    ) {
        providerDescriptor(for: translationSettings.provider)
    }

    /// `choice` is what the card on screen was set to (2.9.0); nil goes by
    /// 翻译设置.
    private func preferredSourceLanguage(
        for text: String,
        choice: TranslationSourceLanguageChoice? = nil
    ) -> LanguageCode? {
        func code(_ language: MangaTextLanguage) -> LanguageCode {
            switch language {
            case .japanese: return .japanese
            case .english: return .english
            case .chinese: return .simplifiedChinese
            }
        }
        // 2.9.0: a comic block judged another CJK language than the book's
        // (a Chinese balloon in a Japanese book) goes from its own, over the
        // source in 翻译设置; one chosen on the card comes first.
        if choice == nil, comicController?.presentedLanguageJudgement == .script,
           let judged = comicController?.presentedResolvedLanguage {
            return code(judged)
        }
        if let chosen = (choice ?? translationSettings.sourceLanguageChoice).languageCode {
            return chosen
        }
        // A comic without a language tag (2.2.0): the language its reading
        // was tidied and judged in, not a guess from the text alone.
        if let comicLanguage = comicController?.presentedResolvedLanguage {
            return code(comicLanguage)
        }
        return ReaderLanguageDetector.detect(
            text: text,
            bookLanguage: book.language
        )
    }

    /// `ReaderTranslationDisplayError.sourceIsTarget` for the card on screen.
    private func sameLanguageError(_ language: LanguageCode) -> ReaderTranslationDisplayError {
        .sourceIsTarget(language, onComicBlock: comicBlockIsPresented)
    }

    /// A comic's block is what the card being made is about. Unlike
    /// `comicCardHasBlock` this holds before the card's request is stored,
    /// while that request is still being checked.
    private var comicBlockIsPresented: Bool {
        isComicBook && comicController?.presented != nil
    }

    private func resolvedContextExplanationService() -> (
        service: any ContextExplanationService,
        identifier: String,
        version: String
    )? {
#if DEBUG
        // The card-AI UI tests (2.5.0: 更多 › AI 解读 opens this page): the
        // Mock answers in place of a model, as it does for the card's AI.
        if Self.isCardAIUITest {
            return (MockTranslationService(), "mock-explanation", "1.0")
        }
#endif
        func direct() -> (
            service: any ContextExplanationService,
            identifier: String,
            version: String
        )? {
            // An AI feature: a signed-in plan counts (2.1.0 §7).
            guard let configuration = translationSettings.aiFeatureConfiguration else {
                return nil
            }
            let service = DirectAITranslationService(configuration: configuration)
            return (
                service,
                service.providerIdentifier,
                service.providerVersion
            )
        }

        func backend() -> (
            service: any ContextExplanationService,
            identifier: String,
            version: String
        )? {
            guard let configuration = translationSettings.backendConfiguration else {
                return nil
            }
            let translationService = backendTranslationServiceFactory(configuration)
            let service = (translationService as? any ContextExplanationService)
                ?? BackendTranslationService(configuration: configuration)
            return (
                service,
                BackendTranslationService.providerIdentifier,
                BackendTranslationService.providerVersion(for: configuration)
            )
        }

        switch translationSettings.provider {
        case .directAPI:
            return direct() ?? backend()
        case .backendProxy:
            return backend() ?? direct()
        case .apple:
            return direct() ?? backend()
        }
    }

    /// An explanation kept for this request: in memory, else in the table
    /// (2.10.0: it outlives the reader, as on Android).
    private func cachedContextExplanation(_ key: String) -> ContextExplanationResult? {
        if let hit = contextExplanationCache[key] { return hit }
        guard let stored = ExplanationResultStore.result(forIdentity: key, in: modelContext) else { return nil }
        contextExplanationCache[key] = stored
        return stored
    }

    private func keepContextExplanation(
        _ result: ContextExplanationResult, key: String, request: ReaderContextExplanationRequest
    ) {
        contextExplanationCache[key] = result
        ExplanationResultStore.store(
            result, identity: key, focusedText: request.focusedText,
            sourceLanguage: request.sourceLanguage, responseLanguage: request.responseLanguage, in: modelContext
        )
    }

    /// The card's sentence is one the reader has read (2.10.0): kept for the
    /// learning features, with the book, and for a comic its page and balloon.
    /// A single word is not a sentence; its lookup is counted elsewhere.
    private func recordReadSentence(for request: ReaderTranslationRequest, result: TranslationResult) {
        guard result.providerIdentifier != "local-dictionary",
              let language = request.sourceLanguage
        else { return }
        if !isComicBook, ReaderVocabularyCandidate.term(from: request.sourceText, language: language) != nil { return }
        let place = encounterContext(for: request, translation: result.translatedText, surface: nil)
        ReadSentenceStore.record(
            ReadSentenceInput(
                bookID: book.id, bookTitle: book.title, sourceKind: place.sourceKind, origin: "card",
                sourceText: request.sourceText, translatedText: result.translatedText,
                sourceLanguage: language.rawValue, targetLanguage: request.targetLanguage.rawValue,
                providerIdentifier: result.providerIdentifier, locatorJSON: request.locatorJSON,
                pageIndex: place.pageIndex, regionJSON: place.regionJSON
            ),
            in: modelContext
        )
    }


    private func contextExplanationCacheKey(
        for request: ReaderContextExplanationRequest
    ) -> String {
        ContextExplanationInputPolicy.semanticIdentity(
            for: ContextExplanationRequest(
                focusedText: request.focusedText,
                contextText: request.contextText,
                sourceLanguage: request.sourceLanguage,
                responseLanguage: request.responseLanguage,
                lens: request.lens
            ),
            providerIdentifier: request.providerIdentifier,
            providerVersion: request.providerVersion
        )
    }

    private func scheduleContextExplanationWatchdog(
        for request: ReaderContextExplanationRequest
    ) {
        cancelContextExplanationWatchdog()
        let requestID = request.id
        let timeout = translationTiming.contextExplanationRequestTimeout
        // Keep the timer off the main actor. Reader presentation, PDFKit and
        // SwiftData can briefly monopolize the UI executor while a sheet is
        // appearing; a main-actor sleep task may then wake much later than the
        // requested deadline and leave the explanation sheet spinning.
        contextExplanationWatchdogTask = Task.detached { [weak self] in
            do {
                try await Task.sleep(for: timeout)
            } catch {
                return
            }
            guard !Task.isCancelled else { return }
            await self?.finishContextExplanationTimeout(
                requestID: requestID,
                request: request
            )
        }
    }

    private func finishContextExplanationTimeout(
        requestID: UUID,
        request: ReaderContextExplanationRequest
    ) {
        guard !Task.isCancelled,
              case let .loading(active) = contextExplanationState,
              active.id == requestID
        else { return }

        contextExplanationTask?.cancel()
        contextExplanationTask = nil
        contextExplanationWatchdogTask = nil
        contextExplanationState = .failure(
            request: request,
            error: .timedOut
        )
    }

    private func cancelContextExplanationWatchdog(
        matching requestID: UUID? = nil
    ) {
        if let requestID,
           case let .loading(active) = contextExplanationState,
           active.id != requestID
        {
            return
        }
        contextExplanationWatchdogTask?.cancel()
        contextExplanationWatchdogTask = nil
    }

    private func providerDescriptor(
        for choice: TranslationProviderChoice
    ) -> (
        choice: TranslationProviderChoice,
        identifier: String,
        version: String
    ) {
        switch choice {
        case .apple:
            return (
                .apple,
                TranslationCacheStore.appleProviderIdentifier,
                TranslationCacheStore.appleProviderVersion
            )
        case .directAPI:
            let configuration = translationSettings.directAPIConfiguration
            let provider = configuration?.provider ?? translationSettings.directAPIProvider
            let version = configuration.map {
                DirectAITranslationService.providerVersion(for: $0)
            } ?? "unconfigured-v1"
            return (
                .directAPI,
                DirectAITranslationService.providerIdentifier(for: provider),
                version
            )
        case .backendProxy:
            let version = translationSettings.backendConfiguration.map {
                BackendTranslationService.providerVersion(for: $0)
            } ?? "unconfigured-v1"
            return (
                .backendProxy,
                BackendTranslationService.providerIdentifier,
                version
            )
        }
    }

    private func translateWithAutomaticRetry(
        using service: any TranslationService,
        request: ReaderTranslationRequest
    ) async throws -> TranslationResult {
        var didRetry = false
        while true {
            do {
                let rawResult: TranslationResult
#if DEBUG
                // Count at the service boundary, after the page/cache fast
                // paths. A retry is another attempt.
                cardServiceAttempts += 1
#endif
                if let streaming = service as? any StreamingTranslationService {
                    // Each attempt starts its partial text afresh.
                    // Counted under 翻译 (2.9.0); every try of a retry is a request.
                    let onPartialText = beginTranslationStream(for: request.id)
                    rawResult = try await AIUsageContext.$feature.withValue(.translate) {
                        try await streaming.translate(
                            text: request.sourceText,
                            context: request.contextText,
                            sourceLanguage: request.sourceLanguage,
                            targetLanguage: request.targetLanguage,
                            onPartialText: onPartialText
                        )
                    }
                } else {
                    rawResult = try await AIUsageContext.$feature.withValue(.translate) {
                        try await service.translate(
                            text: request.sourceText,
                            context: request.contextText,
                            sourceLanguage: request.sourceLanguage,
                            targetLanguage: request.targetLanguage
                        )
                    }
                }
                guard let result = TranslationOutputPolicy.validated(rawResult) else {
                    throw ServiceError.resultNotFound
                }
                return result
            } catch {
                guard translationSettings.automaticRetryEnabled,
                      !didRetry,
                      Self.isTransientTranslationError(error),
                      !Task.isCancelled
                else {
                    throw error
                }
                didRetry = true
                try await Task.sleep(for: .milliseconds(450))
            }
        }
    }

    /// The handler a streamed translation reports to (2.1.0). Text reaches
    /// the card at most every 50 ms and only while the card still waits for
    /// this request; every delta also tells the watchdog the model is alive.
    private func beginTranslationStream(for requestID: UUID) -> AIPartialTextHandler {
        translationThrottle?.throttle.cancel()
        if streamingTranslation?.requestID == requestID {
            streamingTranslation = nil
        }
        let throttle = AIPartialTextThrottle { [weak self] text in
            guard let self, self.isLoadingTranslation(requestID) else { return }
#if DEBUG
            ReaderOpeningTrace.mark("stream")
#endif
            self.streamingTranslation = ReaderStreamingText(requestID: requestID, text: text)
            if let timing = self.translationStopwatch, timing.requestID == requestID, !timing.firstText {
                self.translationStopwatch?.firstText = true
                self.logTranslationTiming(requestID: requestID, "first text", since: timing.started)
            }
        }
        throttle.heldUntil = { ReaderWindowMotion.growthEnds }
        translationThrottle = (requestID, throttle)
        let activity = translationStreamActivity?.requestID == requestID
            ? translationStreamActivity?.activity
            : nil
        return { text in
            activity?.touch()
#if DEBUG
            await ReaderOpeningTrace.mark("partialArrived")
#endif
            await throttle.submit(text)
        }
    }

    /// Waits for a window still growing out of its character (3.0.0 SPEC
    /// 9.3) before the whole answer goes in. False when the card has moved
    /// on, or was closed, meanwhile.
    private func windowHasGrown(for requestID: UUID) async -> Bool {
        guard ReaderWindowMotion.isGrowing else { return true }
        // Partial text held back until then has nothing to add any more.
        if translationThrottle?.requestID == requestID {
            translationThrottle?.throttle.cancel()
        }
        await ReaderWindowMotion.grown()
        return isLoadingTranslation(requestID) && !Task.isCancelled
    }

    /// Drops the partial text of a request that has ended, whichever way.
    private func endTranslationStream(for requestID: UUID) {
        if translationThrottle?.requestID == requestID {
            translationThrottle?.throttle.cancel()
            translationThrottle = nil
        }
        if streamingTranslation?.requestID == requestID {
            streamingTranslation = nil
        }
        if translationStreamActivity?.requestID == requestID {
            translationStreamActivity = nil
        }
    }

    /// A new sentence or a closed card: the AI answers, the lookup count and
    /// any partial text belonged to the card before (2.1.0).
    private func beginNewTranslationCard() {
        translationCardID = UUID()
        // Another card, or none: 原文修订 ends; its draft stays (2.6.0).
        comicSourceRevision = nil
        currentLookupHint = nil
        cardPreviousEncounter = nil
        currentLookupBaseHint = nil
        currentLookupRelooked = false
        lookupWasKnown = false
        currentLookupCount = 0
        cardAI.reset()
        translationThrottle?.throttle.cancel()
        translationThrottle = nil
        translationStreamActivity = nil
        streamingTranslation = nil
    }

    /// The word the card on screen has counted, for the lookup page its 查词
    /// opens: that page does not count it again (2.1.0 §8). Nil for a short
    /// tap's lookup, which has no card.
    var cardCountedLookup: CardCountedLookup? {
        // The word window's 详细 (2.10.0): the window counted the word.
        if shortTapLookup != nil { return shortTapCountedLookup }
        guard translationState.request != nil,
              recordedLookupCardID == translationCardID,
              let key = countedCardLookupKey
        else { return nil }
        return CardCountedLookup(key: key, hint: currentLookupHint)
    }

    /// A card for one word counts one lookup of it, once per card, as the
    /// lookup page does (2.1.0 §8); a retry or a redraw does not count again.
    /// As Android's `recordTranslatedWord`, the reader's dictionary looks the
    /// word up first, without its sentence, so the card counts it under the
    /// key 查词 uses (the lemma when the dictionary knows it). A lookup that
    /// fails counts nothing.
    private func recordCardLookupIfNeeded(for request: ReaderTranslationRequest, translation: String?) {
        guard recordedLookupCardID != translationCardID else { return }
        guard let language = request.sourceLanguage,
              let term = ReaderVocabularyCandidate.term(
                  from: request.sourceText,
                  language: language
              )
        else {
            currentLookupHint = nil
            currentLookupCount = 0
            return
        }
        let cardID = translationCardID
        recordedLookupCardID = cardID
        countedCardLookupKey = nil
        // Where the card's text is, taken now: the card may move on before the
        // dictionary answers.
        let encounter = encounterContext(for: request, translation: translation, surface: term)
        let service = lexicalLookupService
        // Not cancelled by the next card: the lookup counts either way, and
        // only the card that asked shows the count.
        let task = Task { [weak self] in
            // A background tally can never fall through to the online dictionary.
            guard let explanation = await service.localLookup(
                word: term, sentenceContext: nil, language: language
            ) else { return }
            guard let self, !self.isClosed else { return }
            do {
                try self.recordCardLookup(explanation, cardID: cardID, encounter: encounter)
            } catch {
                Self.lookupLog.notice("A translation card's word lookup could not be saved.")
            }
        }
        cardLookupTask = (cardID, task)
    }

    /// Records the card's lookup under the dictionary's key, reading 上次
    /// first. While that card is still on screen it shows 第 N 次查, and its
    /// 查词 does not count the word again.
    @discardableResult
    private func recordCardLookup(
        _ explanation: WordExplanation,
        cardID: UUID,
        encounter: ReaderEncounterContext
    ) throws -> WordLookupRecord {
        // The card's sentence goes with the word (2.7.0 §1.2), and where it
        // was met is written as an encounter.
        let contextual = explanation.withSentenceContext(encounter.sentence ?? explanation.sentenceContext)
        let previous = WordLookupStore.previousLookup(for: contextual, in: modelContext)
        let record = try WordLookupStore.record(
            contextual,
            sourceBookID: book.id,
            sourceBookTitle: book.title,
            in: modelContext
        )
        let wasKnown = LearningStore.state(of: record).mark == WordReviewState.markKnown
        let relooked = LearningStore.applyRelookup(
            to: record, previousLookupAt: previous?.date, in: modelContext
        )
        ReaderEncounterWriter.write(
            encounter, lookupKey: record.lookupKey, wantsCrop: record.isFavorite, in: modelContext
        )
        guard translationCardID == cardID, recordedLookupCardID == cardID else { return record }
        countedCardLookupKey = WordLookupRecord.makeLookupKey(for: explanation)
        currentLookupCount = record.lookupCount
        currentLookupBaseHint = LookupHintPolicy.hint(
            lookupCount: record.lookupCount,
            previousLookupAt: previous?.date
        )
        currentLookupRelooked = relooked
        lookupWasKnown = wasKnown
        currentLookupHint = lookupHint(record: record)
        refreshPreviousEncounter(key: record.lookupKey)
        return record
    }

    /// 上次见: the word's latest encounter other than the card's own place.
    private func refreshPreviousEncounter(key: String) {
        guard let place = cardEncounterContext else { cardPreviousEncounter = nil; return }
        let own = WordEncounterRules.key(
            lookupKey: key, bookID: place.bookID?.uuidString, pageIndex: place.pageIndex, sentence: place.sentence
        )
        let others = WordEncounterStore.encounters(for: key, in: modelContext).filter { $0.encounterKey != own }
        cardPreviousEncounter = others.first.map { ReaderPreviousEncounter($0) }
    }

    /// 第 N 次查 · 上次 …, with the word's status when it is in 词句本 and a note
    /// when looking it up again put it into today's review (2.7.0 §1.2, §7.1).
    private func lookupHint(record: WordLookupRecord) -> String? {
        let returned = LearningLoop.relookup(known: lookupWasKnown, rescheduled: currentLookupRelooked)
        guard var text = currentLookupBaseHint else { return returned.isEmpty ? nil : returned }
        if record.isFavorite { text += " · " + LearningStore.status(of: record).title }
        if currentLookupRelooked { text += " · " + (returned.isEmpty ? "已排进今天的复习" : returned) }
        return text
    }

    /// Where the card's text was met, for the encounter and the favorite
    /// (2.7.0 §2.1): a book's sentence and location; a comic's balloon with its
    /// page, region and a way to cut the crop from the original page.
    private func encounterContext(
        for request: ReaderTranslationRequest,
        translation: String?,
        surface: String?
    ) -> ReaderEncounterContext {
        if isComicBook, let controller = comicController, let place = controller.presentedLearningPlace {
            return ReaderEncounterContext(
                bookID: book.id,
                bookTitle: book.title,
                sourceKind: .comic,
                sentence: request.sourceText,
                surface: surface,
                translation: translation,
                locatorJSON: request.locatorJSON,
                pageIndex: place.pageIndex,
                regionJSON: place.regionJSON,
                makeCrop: { [weak controller] in await controller?.learningCropJPEG(for: place) }
            )
        }
        return ReaderEncounterContext(
            bookID: book.id,
            bookTitle: book.title,
            sourceKind: .book,
            sentence: request.contextText ?? request.sourceText,
            surface: surface,
            // Word cards translate the selection only, not the surrounding sentence.
            translation: surface == nil && (request.contextText == nil || request.contextText == request.sourceText) ? translation : nil,
            locatorJSON: request.locatorJSON
        )
    }

    /// The context of the card on screen, for the lookup page its 查词 opens.
    var cardEncounterContext: ReaderEncounterContext? {
        guard shortTapLookup == nil, case let .success(request, result, _) = translationState else { return nil }
        return encounterContext(for: request, translation: result.translatedText, surface: nil)
    }

    private static let lookupLog = Logger(
        subsystem: Bundle.main.bundleIdentifier ?? "Jerreader",
        category: "WordLookup"
    )

    /// How long the card's translations take (2.2.3 §4), beside the comic
    /// tap's own stages in `ComicTap`.
    private static let translationTimingLog = Logger(
        subsystem: Bundle.main.bundleIdentifier ?? "Jerreader",
        category: "TranslationTiming"
    )

    /// The card calls this as its phase changes: a translation that ended,
    /// or a card closed before it did, is logged with its time since it was
    /// asked for.
    func noteTranslationPhase() {
        guard let timing = translationStopwatch else { return }
        let outcome: String
        switch translationState {
        case .loading:
            return
        case .idle:
            outcome = "card closed before the translation"
        case let .success(request, _, source):
            guard request.id == timing.requestID else { return }
            outcome = "translated (\(String(describing: source)))"
        case let .failure(request, error):
            guard request.id == timing.requestID else { return }
            outcome = "failed (\(String(describing: error)))"
        }
        translationStopwatch = nil
        logTranslationTiming(requestID: timing.requestID, outcome, since: timing.started)
    }

    private func logTranslationTiming(requestID: UUID, _ stage: String, since started: ContinuousClock.Instant) {
        let elapsed = ContinuousClock.now - started
        let milliseconds = elapsed.components.seconds * 1_000 + elapsed.components.attoseconds / 1_000_000_000_000_000
        let kind = isComicBook ? "comic" : "text"
        let provider = translationState.request.map { String(describing: $0.provider) } ?? "-"
        let id = String(requestID.uuidString.prefix(8))
        Self.translationTimingLog.info("\(kind, privacy: .public) translation \(id, privacy: .public) via \(provider, privacy: .public): \(stage, privacy: .public) at \(milliseconds) ms")
    }

    /// The AI-bar UI test: the Mock streams its answers and stands in for an
    /// AI model, so the chips run without any provider set up.
    static var isCardAIUITest: Bool {
#if DEBUG
        ProcessInfo.processInfo.arguments.contains("--jerreader-card-ai-ui-test")
#else
        false
#endif
    }

    /// Where each reading-order resource starts in the book, for
    /// 本章还剩约 N 分钟 (2.1.0 §9, EPUB only); the estimate then follows the
    /// reading time every 30 seconds.
    private func resolveChapterBoundaries() async {
        guard isReflowableBook, let publication, !isClosed else { return }
        guard let positions = await publication.positionsByReadingOrder().getOrNil(),
              !isClosed
        else { return }
        var starts: [Double] = []
        for (index, resourcePositions) in positions.enumerated() {
            guard let first = resourcePositions.first else { continue }
            starts.append(
                first.locations.totalProgression
                    ?? Double(index) / Double(positions.count)
            )
        }
        chapterStarts = starts.sorted()
        refreshChapterTimeEstimate()
        chapterEstimateTask?.cancel()
        chapterEstimateTask = Task { @MainActor [weak self] in
            while true {
                do {
                    try await Task.sleep(for: .seconds(30))
                } catch {
                    return
                }
                guard let self, !self.isClosed else { return }
                self.refreshChapterTimeEstimate()
            }
        }
    }

    /// 本章还剩约 N 分钟 from this reader's pace so far; also keeps where the
    /// chapter ends for the shelf's 继续阅读 card.
    private func refreshChapterTimeEstimate() {
        guard isReflowableBook, !chapterStarts.isEmpty else {
            if chapterTimeEstimate != nil { chapterTimeEstimate = nil }
            return
        }
        let position = progress
        let chapterEnd = chapterStarts.first { $0 > position + 0.000_001 } ?? 1.0
        var readingSeconds = book.totalReadingSeconds
        if let startedAt = readingSessionStartedAt {
            let elapsed = Date().timeIntervalSince(startedAt)
            if elapsed.isFinite, elapsed > 0 {
                readingSeconds += min(elapsed, 6 * 60 * 60)
            }
        }
        let text = ChapterTimeEstimatePolicy.text(
            readingSeconds: readingSeconds,
            progression: position,
            chapterEnd: chapterEnd
        )
        if chapterTimeEstimate != text {
            chapterTimeEstimate = text
        }
        let key = ChapterTimeEstimatePolicy.chapterEndKey(bookID: book.id)
        if UserDefaults.standard.object(forKey: key) as? Double != chapterEnd {
            UserDefaults.standard.set(chapterEnd, forKey: key)
        }
    }

    private func beginAutomaticFallback(from request: ReaderTranslationRequest) -> Bool {
        guard !request.didUseFallback,
              let fallback = translationSettings.fallbackProvider.provider,
              fallback != request.provider,
              isProviderConfigured(fallback)
        else {
            return false
        }

        let provider = providerDescriptor(for: fallback)
        let fallbackRequest = ReaderTranslationRequest(
            id: UUID(),
            bookID: request.bookID,
            sourceText: request.sourceText,
            contextText: request.contextText,
            sourceLanguage: request.sourceLanguage,
            targetLanguage: request.targetLanguage,
            provider: provider.choice,
            providerIdentifier: provider.identifier,
            providerVersion: provider.version,
            locatorJSON: request.locatorJSON,
            annotationLocatorJSON: request.annotationLocatorJSON,
            annotationAnchorJSON: request.annotationAnchorJSON,
            selectionFrame: translationAnchorFrame ?? request.selectionFrame,
            focusFrame: request.focusFrame,
            trigger: request.trigger,
            createdAt: Date(),
            didUseFallback: true
        )
        translationConfiguration = nil
        isCurrentTranslationFavorite = false
        translationState = .loading(fallbackRequest)
        refreshTranslationRetryCooldown(for: fallbackRequest)
        startTranslation(for: fallbackRequest)
        return true
    }

    private func beginTranslationRetryCooldown(for request: ReaderTranslationRequest) {
        let clock = ContinuousClock()
        translationRetryDeadlines[request.retryIdentity] = clock.now.advanced(
            by: translationTiming.manualRetryCooldown
        )
        refreshTranslationRetryCooldown(for: request)
    }

    private func refreshTranslationRetryCooldown(
        for request: ReaderTranslationRequest?
    ) {
        translationRetryCooldownTask?.cancel()
        translationRetryCooldownTask = nil

        let clock = ContinuousClock()
        let now = clock.now
        translationRetryDeadlines = translationRetryDeadlines.filter { $0.value > now }
        guard let request,
              let deadline = translationRetryDeadlines[request.retryIdentity],
              deadline > now
        else {
            isTranslationRetryCoolingDown = false
            return
        }

        isTranslationRetryCoolingDown = true
        let retryIdentity = request.retryIdentity
        translationRetryCooldownTask = Task { @MainActor [weak self] in
            do {
                try await clock.sleep(until: deadline)
            } catch {
                return
            }
            guard let self,
                  self.translationState.request?.retryIdentity == retryIdentity
            else { return }
            self.translationRetryDeadlines.removeValue(forKey: retryIdentity)
            self.translationRetryCooldownTask = nil
            self.isTranslationRetryCoolingDown = false
        }
    }

    private func isProviderConfigured(_ provider: TranslationProviderChoice) -> Bool {
        switch provider {
        case .apple:
            return true
        case .directAPI:
            return translationSettings.directAPIConfiguration != nil
        case .backendProxy:
            return translationSettings.backendConfiguration != nil
        }
    }

    private static func isTransientTranslationError(_ error: Error) -> Bool {
        if let serviceError = error as? ServiceError {
            return serviceError == .temporarilyUnavailable
                || serviceError == .translationUnavailable
                || serviceError == .resultNotFound
        }
        let value = error as NSError
        guard value.domain == NSURLErrorDomain else { return false }
        return [
            NSURLErrorTimedOut,
            NSURLErrorCannotFindHost,
            NSURLErrorCannotConnectToHost,
            NSURLErrorNetworkConnectionLost,
            NSURLErrorNotConnectedToInternet,
            NSURLErrorDNSLookupFailed,
        ].contains(value.code)
    }

    private func stopTranslationSpeech() {
        speechPlaybackID = nil
        speechService.stop()
        isSpeakingTranslationSource = false
        controller?.updateSpeechHighlight(nil)
    }

    private static func resultSource(
        for result: TranslationResult
    ) -> ReaderTranslationResultSource {
        if result.isFromCache {
            return .cache
        }
        if result.providerIdentifier == "mock" {
            return .mock
        }
        if result.providerIdentifier.hasPrefix("direct-ai-") {
            return .directAPI
        }
        if result.providerIdentifier == BackendTranslationService.providerIdentifier {
            return .backendProxy
        }
        return .appleTranslation
    }

    private static func translationDisplayError(
        for error: Error,
        provider: TranslationProviderChoice
    ) -> ReaderTranslationDisplayError {
        if error is CancellationError {
            return .userCancelled
        }
        // 2.5.0: a balance, quota or rate used up says so, not 暂时无法连接.
        if let configuration = error as? AIProviderConfigurationError {
            return .providerPlanRejected(configuration.reason)
        }
        if let limit = error as? AIProviderLimitError {
            return .providerPlanRejected(limit.errorDescription ?? "")
        }

        switch error as? ServiceError {
        case .emptyText:
            return .emptySelection
        case .textTooLong:
            return .textTooLong(limit: maxTranslationCharacterCount)
        case .unsupportedLanguage:
            return .unsupportedLanguage
        case .languageDownloadDeclined:
            return .languageDownloadDeclined
        case .invalidConfiguration:
            return .providerConfigurationInvalid
        case .authenticationFailed:
            return .providerAuthenticationFailed
        case .planUsageLimitReached:
            return .providerPlanUsageLimit
        case .planSignInRequired:
            return .providerPlanSignInRequired
        case let .planRequestRejected(message):
            return .providerPlanRejected(message)
        case .temporarilyUnavailable where provider.isNetworkProvider:
            return .providerUnavailable
        case .resultNotFound where provider.isNetworkProvider:
            return .providerUnavailable
        case .translationUnavailable, .temporarilyUnavailable, .resultNotFound:
            return .translationUnavailable
        case .voiceUnavailable:
            return .unknown
        case nil:
            return provider.isNetworkProvider ? .providerUnavailable : .unknown
        }
    }

    static func contextExplanationError(
        for error: Error
    ) -> ReaderContextExplanationError {
        if let configuration = error as? AIProviderConfigurationError {
            return .planRejected(configuration.reason)
        }
        if let limit = error as? AIProviderLimitError {
            return .planRejected(limit.errorDescription ?? "")
        }
        switch error as? ServiceError {
        case .invalidConfiguration:
            return .configurationInvalid
        case .authenticationFailed:
            return .authenticationFailed
        case .planUsageLimitReached:
            return .planUsageLimit
        case .planSignInRequired:
            return .planSignInRequired
        case let .planRequestRejected(message):
            return .planRejected(message)
        case .emptyText, .textTooLong, .unsupportedLanguage:
            return .invalidSelection
        case .resultNotFound:
            return .emptyResponse
        case .languageDownloadDeclined, .temporarilyUnavailable,
             .translationUnavailable, .voiceUnavailable, nil:
            return .unavailable
        }
    }

    private static func message(for error: Error) -> String {
        (error as? LocalizedError)?.errorDescription
            ?? "操作没有完成，请稍后重试。"
    }
}

// MARK: - Translation card AI (2.1.0 §4–§7)

extension EPUBReaderViewModel {
    /// The models a chip asks: the explanation service for 结构, 读懂 and 指代,
    /// the action service for 直译 and 追问, and the name the badge shows.
    private struct CardAIProvider {
        let explanation: any ContextExplanationService
        let action: any AIActionService
        let identifier: String
        let version: String
        let modelName: String
    }

    /// The sentence and translation the chips answer about; nil unless the
    /// card shows a translation. Another card, or a retry that gives another
    /// translation, starts the chips afresh, as on Android.
    var cardAIKey: String? {
        guard case let .success(request, result, _) = translationState else { return nil }
        return [
            translationCardID.uuidString,
            request.sourceText,
            request.contextText ?? "",
            result.translatedText,
            result.sourceLanguage.rawValue,
            request.targetLanguage.rawValue,
        ].joined(separator: "\u{1F}")
    }

    var cardAIActions: [AIReadingAction] {
        AIReadingActionPolicy.actions(for: cardAISourceLanguage)
    }

    var cardAIPresets: [String] {
        AIReadingActionPolicy.presets(for: cardAISourceLanguage)
    }

    /// Whether an AI model is set up (2.1.0 §7); the chips show either way,
    /// and without one an AI chip opens 先接入一个 AI 模型.
    var isCardAIConfigured: Bool {
        Self.isCardAIUITest || Self.hasAIFeatureProvider(translationSettings)
    }

    /// Whether the AI features have a model to call (2.1.0 §7): an AI
    /// provider that can be used, a signed-in ChatGPT plan, or the AI proxy.
    /// Which service translates does not enter into it.
    static func hasAIFeatureProvider(_ settings: TranslationSettingsStore) -> Bool {
        settings.aiFeatureConfiguration != nil || settings.backendConfiguration != nil
    }

    /// Why 存为笔记 is greyed: the selection has no anchor (across pages,
    /// or a PDF without one).
    var cardAINoteUnavailableReason: String? {
        canAnnotateCurrentSelection ? nil : ReaderCardAICopy.noteUnavailable
    }

    /// A chip's result area is open: the card may then take up to half the
    /// screen (2.1.0 §4).
    var isCardAIResultShowing: Bool {
        guard cardAI.isShowing(card: cardAIKey) else { return false }
        return cardAI.selectedAction?.resultTitle != nil
    }

    /// The solid 加入生词本 of a one-word card, from its third lookup (2.1.0 §8).
    var showsPrimaryAddToVocabulary: Bool {
        guard case .success = translationState else { return false }
        return canAddCurrentSelectionToVocabulary
            && !isCurrentSelectionInVocabulary
            && LookupHintPolicy.addToVocabularyIsPrimary(lookupCount: currentLookupCount)
    }

    /// The badge under the translation (2.1.0 §6): the model that wrote it,
    /// or 「Apple 翻译」. The offline Mock has none, except in the AI-bar UI
    /// test, where it stands in for a model.
    var translationAnswerSource: ReaderAIAnswerSource? {
        guard case let .success(request, _, source) = translationState else { return nil }
        // A comic sound effect the local lexicon knew (2.2.2 §6.5): no model
        // or translator wrote it, whatever the request's provider says.
        if currentComicSoundLookup != nil {
            return ReaderAIAnswerSource(
                modelName: ReaderComicSoundLookup.sourceBadge,
                isAIModel: false,
                sentSource: request.sourceText,
                sentContext: nil
            )
        }
        let provider: TranslationProviderChoice?
        switch source {
        case .appleTranslation:
            provider = .apple
        case .directAPI:
            provider = .directAPI
        case .backendProxy:
            provider = .backendProxy
        case .cache:
            provider = request.provider
        case .mock:
            provider = nil
        }
        let model: String?
        switch provider {
        case .apple?:
            return ReaderAIAnswerSource(
                modelName: "Apple 翻译",
                isAIModel: false,
                sentSource: request.sourceText,
                sentContext: nil
            )
        case .directAPI?:
            model = cardAIDirectModelName
        case .backendProxy?:
            model = cardAIBackendModelName
        case nil:
            model = Self.isCardAIUITest ? "Mock" : nil
        }
        guard let model else { return nil }
        return ReaderAIAnswerSource(
            modelName: model,
            isAIModel: true,
            sentSource: request.sourceText,
            sentContext: request.contextText
        )
    }

    /// A chip: 查词 opens the lookup sheet; the open chip closes its answer;
    /// another opens its answer, asking the model unless it has answered on
    /// this card already. 追问 only opens its conversation.
    func openContextualLookupFromCard() {
        // Avoid double-counting when the user opens 查词 while the card's
        // background lookup task is still in flight and hasn't recorded yet.
        // Keep `recordedLookupCardID` pinned to `translationCardID` so retrying
        // or changing source language on this card will not count it again.
        if let pending = cardLookupTask,
           pending.cardID == translationCardID,
           countedCardLookupKey == nil
        {
            pending.task.cancel()
            cardLookupTask = nil
            recordedLookupCardID = translationCardID
        }
        isShowingContextualLookup = true
    }

    func selectCardAIAction(_ action: AIReadingAction) {
        guard action.needsAI else {
            openContextualLookupFromCard()
            return
        }
        guard let key = cardAIKey else { return }
        cardAI.adopt(key)
        // Chosen again from 更多 while open, it stays open (2.2.3; 收起
        // on the answer closes it), as Android's.
        if cardAI.selectedAction == action {
            return
        }
        guard isCardAIConfigured, resolvedCardAIProvider() != nil else {
            cardAI.requestSetup(for: action)
            return
        }
        cardAI.open(action)
        guard action != .followUp, !cardAI.hasCompletedAnswer(for: action) else { return }
        startCardAIAnswer(action)
    }

    /// Asks `question` about the card's sentence, after the questions answered.
    func sendCardAIFollowUp(_ question: String) {
        let asked = question.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !asked.isEmpty, let key = cardAIKey else { return }
        cardAI.adopt(key)
        guard case let .success(request, result, _) = translationState,
              let provider = resolvedCardAIProvider()
        else {
            cardAI.requestSetup(for: .followUp)
            return
        }
        let material = cardAIMaterial(request: request, result: result)
        let requestID = UUID()
        cardAI.beginFollowUp(
            question: asked,
            requestID: requestID,
            source: cardAIAnswerSource(provider, material: material)
        )
        startCardAIFollowUp(
            requestID: requestID,
            provider: provider,
            material: material,
            translation: result.translatedText
        )
    }

    /// 停止: the answer keeps the text it has and can be asked again.
    func stopCardAI() {
        cardAI.stop()
    }

    /// 重试 of the open chip, or of the newest question when it failed.
    func retryCardAI() {
        guard cardAI.isShowing(card: cardAIKey),
              let selected = cardAI.selectedAction
        else { return }
        switch selected {
        case .lookup:
            return
        case .followUp:
            guard case let .success(request, result, _) = translationState,
                  let provider = resolvedCardAIProvider()
            else { return }
            let material = cardAIMaterial(request: request, result: result)
            let requestID = UUID()
            guard cardAI.restartLastFollowUp(
                requestID: requestID,
                source: cardAIAnswerSource(provider, material: material)
            ) else { return }
            startCardAIFollowUp(
                requestID: requestID,
                provider: provider,
                material: material,
                translation: result.translatedText
            )
        case .structure, .comprehension, .reference, .literal:
            cardAI.open(selected)
            startCardAIAnswer(selected)
        }
    }

    /// 更多 › AI 解读 (2.5.0): the explanation page on 读懂这段. With no AI
    /// model set up it first opens 先接入一个 AI 模型, as the AI chips do,
    /// rather than a page that only says nothing is set up; once a model is
    /// set up there, the page opens by itself.
    func requestAIReadingFromCard() {
        guard resolvedContextExplanationService() == nil else {
            requestContextExplanation(lensMode: .comprehension)
            return
        }
        guard let key = cardAIKey else {
            requestContextExplanation(lensMode: .comprehension)
            return
        }
        cardAI.adopt(key)
        opensAIReadingAfterSetup = true
        cardAI.requestSetup(for: .comprehension)
    }

    /// 先接入一个 AI 模型 closed: the chip that opened it runs once a model is set up.
    func cardAISetupDismissed() {
        if opensAIReadingAfterSetup {
            // Opened by 更多 › AI 解读: its page, not a chip's answer.
            opensAIReadingAfterSetup = false
            cardAI.clearPendingAction()
            guard resolvedContextExplanationService() != nil, translationState.request != nil else { return }
            requestContextExplanation(lensMode: .comprehension)
            return
        }
        guard let action = cardAI.takePendingAction(),
              isCardAIConfigured,
              cardAIKey != nil
        else { return }
        selectCardAIAction(action)
    }

    /// 存为笔记 (2.1.0 §6): adds the result to the sentence's note, or makes
    /// a highlight in the default colour with it as the note.
    func saveCardAIResultAsNote(title: String, body: String) {
        guard let draft = annotationDraftForCurrentSelection() else {
            readerAlertMessage = ReadingAnnotationError.invalidSelection.errorDescription
            return
        }
        do {
            try annotationStore.appendNote(
                book: book,
                locatorJSON: draft.locatorJSON,
                anchorJSON: draft.anchorJSON,
                selectedText: draft.selectedText,
                title: title,
                body: body,
                color: draft.color,
                chapterTitle: draft.chapterTitle,
                progress: draft.progress
            )
            refreshAnnotations()
            cardAI.showToast(ReaderCardAICopy.noteSaved)
        } catch let error as ReadingAnnotationError {
            readerAlertMessage = error.errorDescription
        } catch {
            readerAlertMessage = ReaderCardAICopy.noteFailed
        }
    }

    /// 展开看全文: the explanation page for 结构, 读懂 and 指代, which shows
    /// the answer as its own; a sheet with the whole text for 直译.
    func showCardAIFullText(for action: AIReadingAction) {
        guard let answer = cardAI.answers[action],
              let text = answer.phase.completedText
        else { return }
        if let explanation = answer.explanation {
            contextExplanationTask?.cancel()
            contextExplanationTask = nil
            cancelContextExplanationWatchdog()
            contextExplanationState = .success(
                request: explanation.request,
                result: explanation.result
            )
            isShowingContextExplanation = true
            return
        }
        cardAI.presentedFullText = ReaderCardAIFullText(
            title: action.resultTitle ?? action.title,
            text: text
        )
    }

    /// The card's text for a failed AI answer, and whether 重试 can help.
    /// Nil for a cancellation, which shows nothing.
    static func cardAIFailure(for error: Error) -> (message: String, canRetry: Bool)? {
        if error is CancellationError { return nil }
        if let configuration = error as? AIProviderConfigurationError {
            return (configuration.reason, false)
        }
        if let limit = error as? AIProviderLimitError {
            return (limit.errorDescription ?? ReaderCardAICopy.unavailable, true)
        }
        guard let serviceError = error as? ServiceError else {
            return (ReaderCardAICopy.unavailable, true)
        }
        switch serviceError {
        case .planUsageLimitReached:
            return (ReaderContextExplanationError.planUsageLimit.message, false)
        case .planSignInRequired:
            return (ReaderContextExplanationError.planSignInRequired.message, false)
        case let .planRequestRejected(message):
            let reason = message.trimmingCharacters(in: .whitespacesAndNewlines)
            return (reason.isEmpty ? ReaderCardAICopy.unavailable : reason, false)
        case .authenticationFailed:
            return (ReaderContextExplanationError.authenticationFailed.message, true)
        case .invalidConfiguration:
            return (serviceError.errorDescription ?? ReaderCardAICopy.unavailable, true)
        case .emptyText, .textTooLong, .unsupportedLanguage:
            return (serviceError.errorDescription ?? ReaderCardAICopy.unavailable, false)
        case .resultNotFound, .temporarilyUnavailable, .translationUnavailable,
             .languageDownloadDeclined, .voiceUnavailable:
            return (ReaderCardAICopy.unavailable, true)
        }
    }

    /// The language the chips are offered for: the one the translation
    /// detected, as Android's card takes it.
    private var cardAISourceLanguage: LanguageCode? {
        switch translationState {
        case let .success(_, result, _):
            return result.sourceLanguage
        case let .loading(request), let .failure(request, _):
            return request.sourceLanguage
        case .idle:
            return nil
        }
    }

    /// The model that translates when the AI provider does.
    private var cardAIDirectModelName: String? {
        translationSettings.directAPIConfiguration.map(cardAIModelName(of:))
    }

    /// A plan model by the name the account gives it, others by their id.
    private func cardAIModelName(of configuration: DirectAITranslationConfiguration) -> String {
        configuration.provider.usesAccountSignIn
            ? translationSettings.chatGPTPlanModelName(configuration.model)
            : configuration.model
    }

    private var cardAIBackendModelName: String? {
        guard let configuration = translationSettings.backendConfiguration else { return nil }
        let model = configuration.model?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return model.isEmpty ? "AI 代理" : model
    }

    /// The AI model in use, in the order the translation service prefers;
    /// with Apple translating, the direct model first, as for the
    /// sentence-structure analysis.
    private func resolvedCardAIProvider() -> CardAIProvider? {
#if DEBUG
        if Self.isCardAIUITest {
            let mock = MockTranslationService(streamsPartialText: true, pieceDelay: .milliseconds(700))
            return CardAIProvider(
                explanation: mock,
                action: mock,
                identifier: "mock-explanation",
                version: "1.0",
                modelName: "Mock"
            )
        }
#endif
        func direct() -> CardAIProvider? {
            // A signed-in plan serves the AI buttons even while another AI
            // provider is in use without a key (2.1.0 §7).
            guard let configuration = translationSettings.aiFeatureConfiguration else { return nil }
            let service = DirectAITranslationService(configuration: configuration)
            return CardAIProvider(
                explanation: service,
                action: service,
                identifier: service.providerIdentifier,
                version: service.providerVersion,
                modelName: cardAIModelName(of: configuration)
            )
        }

        func backend() -> CardAIProvider? {
            guard let configuration = translationSettings.backendConfiguration else { return nil }
            let made = backendTranslationServiceFactory(configuration)
            let fallback = BackendTranslationService(configuration: configuration)
            return CardAIProvider(
                explanation: (made as? any ContextExplanationService) ?? fallback,
                action: (made as? any AIActionService) ?? fallback,
                identifier: BackendTranslationService.providerIdentifier,
                version: BackendTranslationService.providerVersion(for: configuration),
                modelName: cardAIBackendModelName ?? "AI 代理"
            )
        }

        switch translationSettings.provider {
        case .backendProxy:
            return backend() ?? direct()
        case .directAPI, .apple:
            return direct() ?? backend()
        }
    }

    /// What every chip sends: the sentence and its context as the
    /// explanation page prepares them.
    private func cardAIMaterial(
        request: ReaderTranslationRequest,
        result: TranslationResult
    ) -> ContextExplanationRequest {
        ContextExplanationInputPolicy.prepared(
            ContextExplanationRequest(
                focusedText: request.sourceText,
                contextText: request.contextText,
                sourceLanguage: result.sourceLanguage,
                responseLanguage: request.targetLanguage
            )
        )
    }

    private func cardAIAnswerSource(
        _ provider: CardAIProvider,
        material: ContextExplanationRequest
    ) -> ReaderAIAnswerSource {
        ReaderAIAnswerSource(
            modelName: provider.modelName,
            isAIModel: true,
            sentSource: material.focusedText,
            sentContext: material.contextText
        )
    }

    /// Asks the model for the answer of a chip. 结构, 读懂 and 指代 share the
    /// explanation page's cache, which keeps only whole, checked answers.
    private func startCardAIAnswer(_ action: AIReadingAction) {
        guard case let .success(request, result, _) = translationState,
              let provider = resolvedCardAIProvider()
        else { return }
        let material = cardAIMaterial(request: request, result: result)
        let requestID = UUID()
        cardAI.begin(
            action,
            requestID: requestID,
            source: cardAIAnswerSource(provider, material: material)
        )

        guard action.usesExplanationService else {
            let actionRequest = AIActionRequest.literal(
                source: material.focusedText,
                translation: result.translatedText,
                context: material.contextText,
                sourceLanguage: material.sourceLanguage,
                responseLanguage: material.responseLanguage
            )
            let service = provider.action
            runCardAIRequest(requestID) { onPartialText in
                // Counted under 直译与追问 (2.9.0).
                let completion = try await AIUsageContext.$feature.withValue(.action) {
                    try await service.respond(to: actionRequest, onPartialText: onPartialText)
                }
                guard let text = TranslationOutputPolicy.displayText(completion.text) else {
                    throw ServiceError.resultNotFound
                }
                return (text, nil)
            }
            return
        }

        let lens = action.lensMode.map { mode in
            ReadingLensOptions(
                mode: mode,
                companionMode: companion.mode,
                assist: AdaptiveReadingAssistPolicy.resolve(
                    readingSignals(),
                    mode: companion.mode,
                    bookID: companion.bookID
                )
            )
        }
        let explanationRequest = ReaderContextExplanationRequest(
            id: requestID,
            focusedText: material.focusedText,
            contextText: material.contextText,
            sourceLanguage: material.sourceLanguage,
            responseLanguage: material.responseLanguage,
            providerIdentifier: provider.identifier,
            providerVersion: provider.version,
            lens: lens
        )
        let cacheKey = contextExplanationCacheKey(for: explanationRequest)
        if let cached = cachedContextExplanation(cacheKey) {
            cardAI.complete(
                requestID: requestID,
                text: cached.explanation,
                explanation: ReaderCardAIExplanation(request: explanationRequest, result: cached)
            )
            return
        }
        let serviceRequest = ContextExplanationRequest(
            focusedText: explanationRequest.focusedText,
            contextText: explanationRequest.contextText,
            sourceLanguage: explanationRequest.sourceLanguage,
            responseLanguage: explanationRequest.responseLanguage,
            lens: lens
        )
        let service = provider.explanation
        runCardAIRequest(requestID) { [weak self] onPartialText in
            let raw: ContextExplanationResult
            // 结构, 读懂, 指代 and the lenses: counted under 讲解 (2.9.0).
            if let streaming = service as? any StreamingContextExplanationService {
                raw = try await AIUsageContext.$feature.withValue(.explain) {
                    try await streaming.explain(serviceRequest, onPartialText: onPartialText)
                }
            } else {
                raw = try await AIUsageContext.$feature.withValue(.explain) {
                    try await service.explain(serviceRequest)
                }
            }
            guard let validated = ContextExplanationOutputPolicy.validated(raw) else {
                throw ServiceError.resultNotFound
            }
            try Task.checkCancellation()
            self?.keepContextExplanation(validated, key: cacheKey, request: explanationRequest)
            return (
                validated.explanation,
                ReaderCardAIExplanation(request: explanationRequest, result: validated)
            )
        }
    }

    /// The newest question, with the answered ones before it as the conversation.
    private func startCardAIFollowUp(
        requestID: UUID,
        provider: CardAIProvider,
        material: ContextExplanationRequest,
        translation: String
    ) {
        let actionRequest = AIActionRequest.followUp(
            source: material.focusedText,
            translation: translation,
            context: material.contextText,
            sourceLanguage: material.sourceLanguage,
            responseLanguage: material.responseLanguage,
            turns: cardAI.followUpTurns()
        )
        let service = provider.action
        runCardAIRequest(requestID) { onPartialText in
            // Counted under 直译与追问 (2.9.0).
            let completion = try await AIUsageContext.$feature.withValue(.action) {
                try await service.respond(to: actionRequest, onPartialText: onPartialText)
            }
            guard let text = TranslationOutputPolicy.displayText(completion.text) else {
                throw ServiceError.resultNotFound
            }
            return (text, nil)
        }
    }

    /// Runs one AI answer of the card. Its text so far reaches the card at
    /// most every 50 ms and only while it is still the request in flight;
    /// every delta tells the watchdog the model is alive. After 70 seconds
    /// without one, or 3 minutes in all, the answer fails with its text so far.
    private func runCardAIRequest(
        _ requestID: UUID,
        work: @escaping @MainActor @Sendable (
            @escaping AIPartialTextHandler
        ) async throws -> (text: String, explanation: ReaderCardAIExplanation?)
    ) {
        let cardAI = self.cardAI
        let startedAt = ContinuousClock.now
        let activity = AIStreamActivity(now: startedAt)
        let throttle = AIPartialTextThrottle { [weak cardAI] text in
            cardAI?.show(partial: text, for: requestID)
        }
        let onPartialText: AIPartialTextHandler = { text in
            activity.touch()
            await throttle.submit(text)
        }
        let task = Task { @MainActor [weak self] in
            do {
                let answer = try await work(onPartialText)
                guard let self, !Task.isCancelled else { return }
                self.cardAI.complete(
                    requestID: requestID,
                    text: answer.text,
                    explanation: answer.explanation
                )
            } catch {
                guard let self, !Task.isCancelled,
                      let failure = Self.cardAIFailure(for: error)
                else { return }
                self.cardAI.fail(
                    requestID: requestID,
                    message: failure.message,
                    canRetry: failure.canRetry
                )
            }
        }
        let idle = translationTiming.contextExplanationRequestTimeout
        let total = translationTiming.streamingTotalTimeout
        // Off the main actor, as the explanation page's watchdog is: a busy
        // UI executor must not make the timeout late.
        let watchdog = Task.detached { [weak self] in
            do {
                try await activity.waitUntilTimedOut(idle: idle, total: total)
            } catch {
                return
            }
            guard !Task.isCancelled else { return }
            let wentQuiet = ContinuousClock.now < startedAt + total
            await self?.finishCardAITimeout(requestID: requestID, wentQuiet: wentQuiet)
        }
        cardAI.attach(requestID: requestID, task: task, watchdog: watchdog, throttle: throttle)
    }

    private func finishCardAITimeout(requestID: UUID, wentQuiet: Bool) {
        cardAI.fail(
            requestID: requestID,
            message: wentQuiet ? ReaderCardAICopy.quiet : ReaderCardAICopy.tooLong,
            canRetry: true
        )
    }
}

private extension String {
    var nilIfEmpty: String? {
        isEmpty ? nil : self
    }
}

// MARK: - Comics (2.2.0)

/// 让 AI 看图's answer for one card.
struct ReaderComicVisionState: Equatable {
    enum Phase: Equatable {
        case loading
        case answer(ComicVisionAnswer)
        case failure(String)
    }

    /// The translation request of the card it was asked on.
    let requestID: UUID
    var phase: Phase
}

/// 原文修订 or 输入原文 on a comic card (2.6.0, docs/DESIGN_2.0.md §9.8):
/// 修订 in the card's 原文 section; the section shows the editor in place
/// of the reading until 重新翻译 or 取消.
struct ReaderComicSourceRevision: Equatable, Identifiable {
    enum Kind: Equatable {
        /// The card's reading, corrected (原文修订).
        case revise
        /// 手输: text typed where nothing was read (输入原文).
        case typedEntry
    }

    let id = UUID()
    let kind: Kind
    /// The page and block the draft is kept under for this reading.
    let draftKey: String
    /// What the card showed; "" for 输入原文.
    let original: String
    /// Saved for this book's block, so the next tap there uses it.
    let remembers: Bool
    /// The block was read only in part: the note asks for the missing text.
    let isPartial: Bool
    /// A vertical block: its picture strip is taller (80 rather than 56).
    let isVertical: Bool
    /// The block's picture can be shown above the field.
    let hasPicture: Bool

    /// 重新翻译 is offered for text that is there and differs from the reading.
    static func canCommit(_ text: String, original: String) -> Bool {
        let typed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return !typed.isEmpty && typed != original.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// The line under the field (the words of the 2.2.3 dialogs).
    var note: String {
        switch (kind, remembers) {
        case (.typedEntry, true):
            return "这里没认出字。输入的原文会记在这本书里，下次点到这里直接用。"
        case (_, false):
            return "只翻译这次输入的文字，不会记在这本书里。"
        case (.revise, true):
            return isPartial
                ? "只读到部分，把缺的字补上。改好的原文会记在这本书里。"
                : "改好的原文会记在这本书里，下次点到这里直接用。"
        }
    }

    var title: String {
        kind == .typedEntry ? "输入原文" : "原文修订"
    }

    var commitTitle: String {
        kind == .typedEntry ? "翻译" : "重新翻译"
    }
}

extension ComicReaderViewController.StateEditResult {
    /// The same result, its translation carrying `context` when it came
    /// without one (撤销 of a 原文修订 translates with the card's context).
    func withContext(_ context: String?) -> Self {
        guard let payload, payload.contextText == nil, let context else { return self }
        return Self(
            notice: notice,
            payload: ReaderSelectionPayload(
                text: payload.text,
                contextText: context,
                locatorJSON: payload.locatorJSON,
                annotationLocatorJSON: payload.annotationLocatorJSON,
                annotationAnchorJSON: payload.annotationAnchorJSON,
                allowsAnnotation: payload.annotationLocatorJSON != nil,
                frame: payload.frame,
                focusFrame: payload.focusFrame,
                trigger: payload.trigger
            ),
            closesCard: closesCard
        )
    }
}

/// Dictionary entry shown inline on a comic sound-effect card.
struct ReaderComicSoundLookup: Equatable {
    /// The source badge of a hit (2.2.2 §6.5), as Android `ComicSoundLookupFlow.SOURCE_BADGE`;
    /// a miss is translated and carries that service's own badge.
    static let sourceBadge = "本地词典"

    let requestID: UUID
    let headword: String
    let reading: String?
    let definitions: [String]
}

extension EPUBReaderViewModel {
    var comicController: ComicReaderViewController? {
        controller as? ComicReaderViewController
    }

    /// Compact `第 X 页` label for the bottom progress slider on a comic.
    /// While dragging it names the page the seek will land on.
    func comicPageLabel(at targetProgress: Double?) -> String {
        let count = max(comicController?.pageCount ?? 1, 1)
        let index: Int
        if let targetProgress {
            index = ComicPageProgress.landingIndex(progression: targetProgress, pageCount: count)
        } else {
            index = min(max(comicController?.currentIndex ?? 0, 0), count - 1)
        }
        return "第 \(index + 1) 页"
    }

    var currentComicSoundLookup: ReaderComicSoundLookup? {
        guard let comicSoundLookup, comicSoundLookup.requestID == translationState.request?.id else { return nil }
        return comicSoundLookup
    }

    var isComicSoundCard: Bool {
        if currentComicSoundLookup != nil { return true }
        guard let pending = comicSoundLookupPendingRequestID,
              case let .loading(request) = translationState
        else { return false }
        return pending == request.id
    }

    var comicHasLearnedChanges: Bool {
        _ = comicLearnedRevision
        return comicController?.hasLearnedChanges ?? false
    }

    func resetComicLearnedChanges() {
        guard let comicController else { return }
        let result = comicController.resetLearnedChanges()
        comicLearnedRevision += 1
        showComicStateNotice(result.notice)
    }

    func startComicSoundLookupOrTranslate(for request: ReaderTranslationRequest) {
        comicSoundLookupTask?.cancel()
        comicSoundLookup = nil
        comicSoundLookupPendingRequestID = request.id
        let lookupWord = MangaTextPolicy.soundEffectLookupForm(request.sourceText)
        let context = request.contextText ?? request.sourceText
        // The balloon the sound effect is in, taken before the dictionary answers.
        let encounter: ReaderEncounterContext = {
            var context = encounterContext(for: request, translation: nil, surface: lookupWord)
            context.isSoundEffect = true
            return context
        }()
        comicSoundLookupTask = Task { [weak self] in
            // Only query the local dictionaries so a miss falls back to full
            // translation immediately instead of waiting on online Wiktionary
            // outside the translation watchdog: the bundled JMdict first
            // (2.2.3), then the offline Japanese-Chinese lexicon.
            let bundled = await OfflineFirstLexicalLookupService.bundledExplanation(
                word: lookupWord,
                sentenceContext: context,
                language: .japanese
            )
            let localEntry: JapaneseChineseLexicon.Entry? = bundled != nil ? nil : await Task.detached(priority: .userInitiated) {
                let candidates = WiktionaryLexicalLookupService.lookupCandidates(
                    for: lookupWord,
                    language: .japanese
                )
                return JapaneseChineseLexicon.shared.japanese(lookupWord, candidates: candidates)
            }.value
            guard let self, !Task.isCancelled, self.translationState.request?.id == request.id else { return }
            self.comicSoundLookupPendingRequestID = nil
            let explanation: WordExplanation
            let finalDefinitions: [String]
            if let bundled {
                explanation = bundled
                finalDefinitions = bundled.definitions
            } else {
                guard let localEntry else {
                    self.startTranslation(for: request)
                    return
                }
                let definitions = localEntry.definition
                    .components(separatedBy: CharacterSet(charactersIn: "；;\n"))
                    .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                    .filter { !$0.isEmpty }
                finalDefinitions = definitions.isEmpty
                    ? [localEntry.definition.trimmingCharacters(in: .whitespacesAndNewlines)].filter { !$0.isEmpty }
                    : definitions
                guard !finalDefinitions.isEmpty else {
                    self.startTranslation(for: request)
                    return
                }
                explanation = WordExplanation(
                    surfaceForm: lookupWord,
                    lemma: localEntry.term,
                    reading: localEntry.reading.isEmpty ? nil : localEntry.reading,
                    language: .japanese,
                    partOfSpeech: localEntry.partOfSpeech.isEmpty ? nil : localEntry.partOfSpeech,
                    definitions: finalDefinitions,
                    inflectionNote: JapaneseChineseLexicon.shared.inflectionNote(lookupWord, entry: localEntry),
                    usageNote: localEntry.attribution + " · 离线释义",
                    sentenceContext: context
                )
            }
            let previous = WordLookupStore.previousLookup(for: explanation, in: self.modelContext)
            if let record = try? WordLookupStore.record(
                explanation,
                sourceBookID: self.book.id,
                sourceBookTitle: self.book.title,
                in: self.modelContext
            ) {
                LearningStore.applyRelookup(to: record, previousLookupAt: previous?.date, in: self.modelContext)
                ReaderEncounterWriter.write(
                    encounter, lookupKey: record.lookupKey, wantsCrop: record.isFavorite, in: self.modelContext
                )
                // This card has counted its word: 加入生词本 only stars it (2.7.0).
                self.recordedLookupCardID = self.translationCardID
                self.countedCardLookupKey = record.lookupKey
                self.currentLookupCount = record.lookupCount
                self.isCurrentSelectionInVocabulary = record.isFavorite
            }
            let headword = explanation.lemma ?? explanation.surfaceForm
            self.comicSoundLookup = ReaderComicSoundLookup(
                requestID: request.id,
                headword: headword,
                reading: explanation.reading,
                definitions: finalDefinitions
            )
            let summaryLines = [
                // A kana headword (ドキドキ) is its own reading: name it once.
                explanation.reading.flatMap { reading -> String? in
                    reading == headword ? nil : "\(headword)（\(reading)）"
                } ?? headword,
                finalDefinitions.map { "· \($0)" }.joined(separator: "\n")
            ]
            let result = TranslationResult(
                sourceText: request.sourceText,
                translatedText: summaryLines.joined(separator: "\n"),
                sourceLanguage: .japanese,
                targetLanguage: request.targetLanguage,
                providerIdentifier: "local-dictionary",
                providerVersion: "2.2",
                isFromCache: true
            )
            self.translationState = .success(request: request, result: result, source: .cache)
            if let key = self.countedCardLookupKey { self.refreshPreviousEncounter(key: key) }
        }
    }

    /// The reading the comic card translates: what Jerreader read off the
    /// page, or what the reader corrected it to.
    var comicCardSourceText: String? {
        guard isComicBook, let request = translationState.request else { return nil }
        return request.sourceText
    }

    /// What a card's 原文 section shows: a comic's reading, or on a book's
    /// card the passage it translates (2.6.1: books have 原文 and 修订 too).
    var cardSourceText: String? {
        translationState.request?.sourceText
    }

    // MARK: 原文点词对照 (2.10.0)

    /// One controller per translation, kept by its text while the book is
    /// open: closing the card and opening it again shows the words found and
    /// sends nothing.
    /// The 原文点词对照 of the card on screen: nil until it has a translation
    /// and a reading to point at, and for a sound-effect answer.
    var alignmentController: TapWordAlignmentController? {
        guard case let .success(request, result, _) = translationState,
              let sourceLanguage = request.sourceLanguage,
              !isComicSoundCard
        else { return nil }
        let source = TranslationCacheStore.normalizedText(request.sourceText)
        guard !source.isEmpty, !result.translatedText.isEmpty else { return nil }
        let isAI = Self.alignmentTranslationIsAI(result)
        let card = TapWordAlignmentController.Card(
            source: source,
            translation: result.translatedText,
            sourceLanguage: TapWordLanguage(sourceLanguage),
            translationIsAI: isAI
        )
        let key = "\(sourceLanguage.rawValue)|\(source)|\(result.translatedText)|\(isAI ? 1 : 0)"
        if let existing = alignmentControllers[key] { return existing }
        if alignmentControllers.count >= 40 { alignmentControllers.removeAll() }
        let context = modelContext
        let controller = TapWordAlignmentController(
            card: card,
            ai: alignmentAI(),
            tokensToday: { LearningUsageToday.tokens(in: context) },
            dailyCap: { LearningSettings(defaults: .standard).dailyTokenCap }
        )
        alignmentControllers[key] = controller
        return controller
    }

    fileprivate func alignmentAI() -> AlignmentAIPort {
        if let alignmentAIPort { return alignmentAIPort }
        let port: AlignmentAIPort
#if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--jerreader-mock-alignment-ui-test") {
            port = MockAlignmentAI.forUITest()
        } else {
            port = AlignmentAIService()
        }
#else
        port = AlignmentAIService()
#endif
        alignmentAIPort = port
        return port
    }

    /// Whether a model made the translation: any other (the system's, the
    /// device's, a cached copy of those) is matched from the dictionary.
    static func alignmentTranslationIsAI(_ result: TranslationResult) -> Bool {
#if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--jerreader-mock-alignment-ui-test") { return true }
#endif
        return result.providerIdentifier.hasPrefix("direct-ai-")
            || result.providerIdentifier == BackendTranslationService.providerIdentifier
    }

    /// 让 AI 看图's state for the card that shows now.
    var currentComicVision: ReaderComicVisionState? {
        guard let comicVision, comicVision.requestID == translationState.request?.id else { return nil }
        return comicVision
    }

    func setComicDirection(_ direction: ComicReadingDirection) {
        guard let comicController else { return }
        dismissTranslation()
        let failure = comicController.setDirection(direction)
        comicReadingDirection = comicController.direction
        if let failure { showComicStateNotice(failure) }
    }

    func comicMarkersChanged() {
        comicController?.balloonMarkersChanged()
    }

    /// 这不是字: remembered for this book; a tap there turns the page or
    /// shows the bars from now on.
    /// 2.2.2: only once that is saved; a failed save keeps the card and
    /// offers 重试, a saved one offers 撤销.
    func markComicBlockNotText() {
        guard let comicController else { return }
        let result = comicController.markPresentedBlockNotText()
        comicLearnedRevision += 1
        handleComicStateEdit(result)
    }

    /// 原文修订 (改字 before 2.6.0): the corrected reading is remembered for
    /// this book and translated, once it is saved (2.2.2).
    func correctComicReading(_ text: String) {
        guard let comicController else { return }
        let context = translationState.request?.contextText
        let result = comicController.correctPresentedBlock(text, context: context)
        comicLearnedRevision += 1
        handleComicStateEdit(result)
    }

    /// 撤销, 重试 or 手输 on the comic notice. 手输 opens 输入原文 on the
    /// card (`inCard`), or the dialog with accessibility text sizes.
    func performComicStateNoticeAction(inCard: Bool = true) {
        guard let action = comicStateNotice?.action, let comicController else { return }
        switch action {
        case .undo:
            // 2.6.0: 撤销 takes back a 原文修订 too; the block's earlier text
            // is translated again, with the card's context.
            let context = translationState.request?.contextText
            if let undo = comicController.stateEditor.undoableCorrection,
               undo.restoredText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
               let presented = comicController.presented,
               presented.page == undo.page,
               undo.made.bounds.matches(presented.block.bounds)
            {
                // Text typed where nothing was read: once it is taken back
                // there is nothing to show, so the card goes.
                dismissTranslation()
            }
            let result = comicController.undoLastNotText()
            comicLearnedRevision += 1
            handleComicStateEdit(result.withContext(context))
        case .retry:
            let result = comicController.retryStateEdits(context: translationState.request?.contextText)
            comicLearnedRevision += 1
            handleComicStateEdit(result)
        case .typeIn:
            dismissComicStateNotice()
            beginComicTypedEntry(inCard: inCard)
        }
    }

    func dismissComicStateNotice() {
        comicStateNoticeTask?.cancel()
        comicStateNotice = nil
    }

    // MARK: Comic reads (2.2.3 §4)

    /// 取消 on 正在识字….
    func cancelComicReading() {
        comicController?.cancelRead()
    }

    /// 框选 on 正在识字…, or 调整范围 on a card read only in part: the next
    /// drag on the page draws the box to read.
    func armComicBoxSelection() {
        dismissTranslation()
        comicController?.armBoxSelection()
    }

    /// 手输 on 正在识字… or on 这里没认出字: the read stops and the reader
    /// types the text. 2.6.0: on a card of its own whose 原文 section is in
    /// 修订 (输入原文), the same place as 原文修订; the dialog is left for
    /// accessibility text sizes (`inCard` false) and for screens with no
    /// room above the keyboard.
    func beginComicTypedEntry(inCard: Bool = true) {
        comicController?.beginTypedEntry()
        let remembers = comicController?.typedEntryRemembers ?? false
        comicTypedEntryRemembers = remembers
        guard inCard, isComicBook else {
            comicSourceRevision = nil
            isComicTypedEntryPresented = true
            return
        }
        // A card still open is about another balloon: it goes first. The
        // block the read located stays for what is typed.
        if translationState.request != nil {
            dismissTranslation()
        }
        let page = comicController?.currentIndex ?? 0
        isComicSourceExpanded = true
        comicSourceRevision = ReaderComicSourceRevision(
            kind: .typedEntry,
            draftKey: "typed|\(page)",
            original: "",
            remembers: remembers,
            isPartial: false,
            isVertical: false,
            hasPicture: false
        )
    }

    /// 原文修订 (2.6.0): 修订 in the card's 原文 section, which opens if it
    /// was closed. Also from 更多 › 原文修订, or by 填入原文修订 with what
    /// 让 AI 看图 read (`prefill`, kept only once confirmed).
    ///
    /// 2.6.1: on a book's card too (a scanned page's recognised text, or a
    /// passage to correct); it has no block, so it is not remembered.
    func beginComicSourceRevision(prefill: String? = nil) {
        guard let source = cardSourceText else { return }
        isComicSourceExpanded = true
        let presented = comicController?.presented
        let key = presented.map { Self.comicDraftKey(page: $0.page, bounds: $0.block.bounds) }
            ?? "card|\(TranslationCacheStore.normalizedText(source))"
        if let prefill {
            comicSourceDrafts[key] = prefill
        }
        comicSourceRevision = ReaderComicSourceRevision(
            kind: .revise,
            draftKey: key,
            original: TranslationCacheStore.normalizedText(source),
            remembers: presented != nil,
            isPartial: comicCardIsPartial,
            isVertical: presented?.block.isVertical ?? false,
            hasPicture: presented != nil
        )
    }

    /// 取消 in 修订: the reading shows as it was; what was typed is
    /// dropped. 输入原文 has nothing to go back to, so its card closes.
    func cancelComicSourceRevision() {
        guard let revision = comicSourceRevision else { return }
        comicSourceDrafts[revision.draftKey] = nil
        comicSourceRevision = nil
        if revision.kind == .typedEntry, translationState.request == nil {
            isComicSourceExpanded = false
        }
    }

    /// 原文 on the card's header (2.6.0): opens or closes the 原文 section.
    /// Closing it in 修订 keeps what was typed, for the next 修订 there.
    func toggleComicSourceExpanded() {
        if isComicSourceExpanded {
            comicSourceRevision = nil
            isComicSourceExpanded = false
        } else {
            isComicSourceExpanded = true
        }
    }

    /// 注音 in the 原文 section: kana over the reading, kept for this
    /// reading session.
    func toggleComicSourceFurigana() {
        comicSourceShowsFurigana.toggle()
    }

    /// 原文修订 moves to the system dialog (accessibility text sizes, or no
    /// room above the keyboard); the draft stays for it. 输入原文 opens the
    /// reader's 手输 dialog instead, as the card has no translation to keep.
    func moveComicSourceRevisionToDialog() {
        guard let revision = comicSourceRevision else { return }
        comicSourceRevision = nil
        if revision.kind == .typedEntry {
            if translationState.request == nil {
                isComicSourceExpanded = false
            }
            isComicTypedEntryPresented = true
        }
    }

    /// The text 原文修订 starts with: the draft left for this block (or
    /// what `prefill` brought), else the reading on the card.
    func comicSourceStartingText(for revision: ReaderComicSourceRevision) -> String {
        comicSourceDrafts[revision.draftKey] ?? revision.original
    }

    /// 重新翻译 in the 原文修订 dialog: the draft it started from is done with.
    func forgetComicSourceDraft(_ key: String) {
        comicSourceDrafts[key] = nil
    }

    /// Keeps what is typed in 原文修订 for this reading.
    func updateComicSourceDraft(_ text: String) {
        guard let revision = comicSourceRevision else { return }
        comicSourceDrafts[revision.draftKey] = text
    }

    /// 重新翻译 (翻译 for 输入原文) in 原文修订: the card leaves the editor at
    /// once and translates the text; it is remembered for the block once
    /// saved, with 撤销 on the notice. A save that failed keeps the text as
    /// the draft beside 重试.
    func commitComicSourceRevision(_ text: String) {
        guard let revision = comicSourceRevision,
              ReaderComicSourceRevision.canCommit(text, original: revision.original)
        else { return }
        let typed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        comicSourceRevision = nil
        comicSourceDrafts[revision.draftKey] = nil
        switch revision.kind {
        case .typedEntry:
            translateComicTypedText(typed)
        case .revise:
            reviseComicSource(typed)
        }
        if comicStateNotice?.action == .retry {
            comicSourceDrafts[revision.draftKey] = typed
        }
    }

    /// The card's reading corrected: remembered for its block, or for typed
    /// text with no block only translated. A book's passage is translated
    /// as corrected (2.6.1).
    func reviseComicSource(_ text: String) {
        guard isComicBook else {
            reviseBookSource(text)
            return
        }
        if comicCardHasBlock {
            correctComicReading(text)
        } else {
            translateComicTypedText(text)
        }
    }

    var isRevisingComicSource: Bool {
        comicSourceRevision != nil
    }

    /// 原文修订 on a book's card (2.6.1): the corrected passage is translated
    /// in place of the card's, with its context and place on the page. It is
    /// not kept in the book, and it cannot be highlighted, as the page does
    /// not read so; 原文 stays open on the new card.
    func reviseBookSource(_ text: String) {
        guard !isComicBook, let request = translationState.request else { return }
        let typed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !typed.isEmpty else { return }
        keepsCardLanguageChoices = true
        requestTranslation(for: ReaderSelectionPayload(
            text: typed,
            contextText: request.contextText,
            locatorJSON: request.locatorJSON,
            allowsAnnotation: false,
            frame: request.selectionFrame,
            focusFrame: request.focusFrame,
            trigger: request.trigger
        ))
        keepsCardLanguageChoices = false
    }

    /// The card's reading is a 原文修订 the book keeps (2.6.0: 已修订).
    var comicCardIsRevised: Bool {
        _ = comicLearnedRevision
        guard isComicBook, translationState.request != nil,
              let comicController, let presented = comicController.presented
        else { return false }
        return comicController.stateEditor.state.correction(
            page: presented.page,
            bounds: presented.block.bounds
        ) == presented.block.text
    }

    /// The language the card's reading is set in (2.6.0), so kanji take
    /// their Japanese forms: the translation's source, else the book's.
    var comicSourceLanguage: LanguageCode? {
        if let language = translationState.request?.sourceLanguage {
            return language
        }
        guard isComicBook else { return nil }
        let tag = book.language?.lowercased() ?? "ja"
        if tag.hasPrefix("en") { return .english }
        if tag.hasPrefix("zh") { return .simplifiedChinese }
        return .japanese
    }

    fileprivate static func comicDraftKey(page: Int, bounds: CGRect) -> String {
        let rounded = [bounds.minX, bounds.minY, bounds.width, bounds.height]
            .map { String(format: "%.3f", Double($0)) }
            .joined(separator: ",")
        return "block|\(page)|\(rounded)"
    }

    /// The text typed for 手输: translated, and remembered for the block the
    /// tap had found, once that is saved.
    func translateComicTypedText(_ text: String) {
        guard let comicController else { return }
        let result = comicController.translateTypedText(text)
        comicLearnedRevision += 1
        handleComicStateEdit(result)
    }

    /// The card's reading is a block on the page (not typed text), which
    /// 让 AI 看图 can look at and 这不是字 can mark.
    var comicCardHasBlock: Bool {
        guard isComicBook, translationState.request != nil else { return false }
        return comicController?.presented != nil
    }

    /// The card's reading covers only part of what was found there (2.2.3 §5.1).
    var comicCardIsPartial: Bool {
        guard isComicBook, translationState.request != nil else { return false }
        return comicController?.presentedIsPartial ?? false
    }

    /// The card's block cut from the page, for a closer look.
    func comicCardBlockImage() -> UIImage? {
        comicController?.presentedBlockImage()
    }

    private func handleComicStateEdit(_ result: ComicReaderViewController.StateEditResult) {
        showComicStateNotice(result.notice)
        if result.closesCard {
            dismissTranslation()
        }
        guard let payload = result.payload else { return }
        comicSoundLookupTask?.cancel()
        comicSoundLookupTask = nil
        comicSoundLookup = nil
        comicSoundLookupPendingRequestID = nil
        // The same card, corrected or typed again: its languages stay.
        keepsCardLanguageChoices = true
        requestTranslation(for: payload)
        keepsCardLanguageChoices = false
    }

    /// Shows `notice` for a while: longer when it offers 撤销 or 重试.
    private func showComicStateNotice(_ notice: ComicStateNotice?) {
        comicStateNoticeTask?.cancel()
        comicStateNotice = notice
        guard let notice else { return }
        comicStateNoticeSerial += 1
        let serial = comicStateNoticeSerial
        let seconds: Double
        switch notice.action {
        case .retry?: seconds = 8
        case .undo?, .typeIn?: seconds = 5
        case nil: seconds = 2.5
        }
        comicStateNoticeTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(seconds))
            guard let self, !Task.isCancelled, self.comicStateNoticeSerial == serial else { return }
            self.comicStateNotice = nil
        }
    }

    /// 让 AI 看图: the block's picture goes to the AI model set up, on this
    /// request only.
    func askAIToReadComicBlock() {
        guard let request = translationState.request else { return }
        let requestID = request.id
        comicVisionTask?.cancel()
        guard let configuration = translationSettings.aiFeatureConfiguration else {
            let error: ComicVisionError = translationSettings.backendConfiguration == nil
                ? .noModel
                : .unsupportedProvider
            comicVision = ReaderComicVisionState(
                requestID: requestID,
                phase: .failure(error.errorDescription ?? "")
            )
            return
        }
        let service = ComicVisionAIService(configuration: configuration)
        comicVision = ReaderComicVisionState(requestID: requestID, phase: .loading)
        comicVisionTask = Task { [weak self] in
            guard let self else { return }
            guard let jpeg = await self.comicController?.loadPresentedBlockJPEG() else {
                guard !Task.isCancelled, self.comicVision?.requestID == requestID else { return }
                self.comicVision?.phase = .failure("这块图已经不在屏幕上了，请重新点一下这里的字。")
                return
            }
            let phase: ReaderComicVisionState.Phase
            do {
                let answer = try await service.read(
                    imageJPEG: jpeg,
                    recognized: request.sourceText,
                    context: request.contextText,
                    targetLanguage: request.targetLanguage
                )
                phase = .answer(answer)
            } catch is CancellationError {
                return
            } catch {
                phase = .failure(
                    (error as? LocalizedError)?.errorDescription
                        ?? ComicVisionError.failed.errorDescription ?? ""
                )
            }
            guard !Task.isCancelled, self.comicVision?.requestID == requestID else { return }
            self.comicVision?.phase = phase
        }
    }
}

// MARK: - 整页翻译 (2.5.0)

/// 整页翻译这一页？ for `page`; `message` gains the plan once the page has
/// been read (the sheet shows it as it changes).
struct ReaderComicPageTranslationConfirmation: Equatable {
    let page: Int
    var message: String
    /// Said under the message while there is no plan: 正在识字… (`isReading`)
    /// or that the page could not be read.
    var hint: String?
    var isReading = false
}

/// A page waiting for the system translator's session.
struct ReaderApplePageJob {
    let id: UUID
    let input: MangaPageTranslationInput
    let onPartial: MangaPagePartialHandler?
    let continuation: CheckedContinuation<MangaPageTranslationResult, any Error>
}

/// 整页翻译 with the system translator: each page waits for the reader's own
/// `.translationTask` (`pageTranslationConfiguration`) to hand it a session,
/// then goes one block at a time, as the AI 代理 does.
private struct ApplePageTranslationBridge: PageTranslationService {
    let run: @Sendable (MangaPageTranslationInput, MangaPagePartialHandler?) async throws -> MangaPageTranslationResult

    func pageTranslationPlan(for input: MangaPageTranslationInput) -> MangaPageTranslationPlan {
        MangaPageTranslationProtocol.plan(for: input, mode: .perBlock)
    }

    func translatePage(
        _ input: MangaPageTranslationInput,
        onPartial: MangaPagePartialHandler?
    ) async throws -> MangaPageTranslationResult {
        try await run(input, onPartial)
    }
}

/// An AI service that is not set up: a page fails as a card would, which
/// turns 本次阅读一直开着 off and says why.
private struct UnconfiguredPageTranslationService: PageTranslationService {
    let mode: MangaPageTranslationPlan.Mode

    func pageTranslationPlan(for input: MangaPageTranslationInput) -> MangaPageTranslationPlan {
        MangaPageTranslationProtocol.plan(for: input, mode: mode)
    }

    func translatePage(
        _ input: MangaPageTranslationInput,
        onPartial: MangaPagePartialHandler?
    ) async throws -> MangaPageTranslationResult {
        throw ServiceError.invalidConfiguration
    }
}

extension EPUBReaderViewModel {
    /// The comic reader reports to the model what 整页翻译 shows.
    fileprivate func connectComicPageTranslation(_ comic: ComicReaderViewController) {
        comic.onPageTranslationStatusChange = { [weak self] status in
            guard let self, self.comicPageTranslation != status else { return }
            self.comicPageTranslation = status
        }
        comic.onPageTranslationScanned = { [weak self] page in
            self?.refreshComicPageTranslationConfirmation(page: page)
        }
        comic.onPageTranslationScanFailed = { [weak self] page in
            self?.comicPageTranslationScanFailed(page: page)
        }
        comic.describePageTranslationError = { [weak self] error in
            let provider = self?.translationSettings.provider ?? .directAPI
            return Self.translationDisplayError(for: error, provider: provider).message
        }
        comic.makePageTranslationProvider = { [weak self] in
            self?.makeComicPageTranslationProvider()
        }
        comic.pageTranslationIdentity = { [weak self] in
            self?.comicPageTranslationIdentity()
        }
        comic.onPageSentenceTranslated = { [weak self] page, source, region, translated, provider, language in
            guard let self else { return }
            ReadSentenceStore.record(
                ReadSentenceInput(
                    bookID: self.book.id, bookTitle: self.book.title, sourceKind: .comic, origin: "page",
                    sourceText: source, translatedText: translated, sourceLanguage: language.rawValue,
                    targetLanguage: self.translationSettings.targetLanguage.rawValue, providerIdentifier: provider,
                    locatorJSON: nil, pageIndex: page, regionJSON: region
                ),
                in: self.modelContext
            )
        }
    }

    /// 整页翻译 on the top bar. While 本次阅读一直开着 it turns that off at
    /// once. Otherwise the page starts being read and its kept translations
    /// are read from the device first: a page whose every block is kept is
    /// shown with nothing asked; otherwise the reader is asked, the plan
    /// counting only what is still to send, and nothing is sent until the
    /// reader confirms. While the page is being translated (its progress
    /// shows 停止) it does nothing.
    func requestComicPageTranslation() {
        guard let comicController else { return }
        if comicPageTranslation.isContinuous {
            comicController.endContinuousPageTranslation()
            return
        }
        guard comicPageTranslation.progress == nil else { return }
        let provider = makeComicPageTranslationProvider()
        comicPageTranslationPendingProvider = provider
        comicPageTranslationAskSerial += 1
        let serial = comicPageTranslationAskSerial
        let page = comicController.pageTranslationRequested()
        comicPageTranslationAskedPage = page
        Task { [weak self, weak comicController] in
            guard let comicController else { return }
            let ask = await comicController.pageTranslationAsk(page: page, provider: provider)
            self?.answerComicPageTranslationAsk(ask, page: page, serial: serial)
        }
    }

    /// 只翻这一页 (`continuous` false) or 本次阅读一直开着.
    func confirmComicPageTranslation(continuous: Bool) {
        guard let asked = comicPageTranslationConfirmation, let comicController else { return }
        let provider = comicPageTranslationPendingProvider ?? makeComicPageTranslationProvider()
        closeComicPageTranslationConfirmation()
        comicController.startPageTranslation(page: asked.page, provider: provider, continuous: continuous)
    }

    /// 取消, or the sheet pulled down: nothing is sent.
    func cancelComicPageTranslation() {
        guard let asked = comicPageTranslationConfirmation else { return }
        closeComicPageTranslationConfirmation()
        comicController?.pageTranslationCancelled(page: asked.page)
    }

    /// 停止 on the progress pill: the page stops; what it finished stays.
    func stopComicPageTranslation() {
        comicController?.stopPageTranslation()
    }

    /// 原图／译文.
    func toggleComicPageTranslationOriginal() {
        comicController?.togglePageTranslationOriginal()
    }

    /// 重试 on 这一页没翻成.
    func retryComicPageTranslation() {
        comicController?.retryPageTranslation()
    }

    /// The reader's translation settings may have changed (the reading
    /// settings sheet closed): a comic page shows only the translations made
    /// with the settings it names now.
    func comicPageTranslationSettingsMayHaveChanged() {
        comicController?.pageTranslationSettingsChanged()
    }

    /// The service and language 整页翻译 keeps and shows a page's
    /// translations under, as the settings name them now.
    func comicPageTranslationIdentity() -> ComicPageTranslationIdentity {
        ComicPageTranslationIdentity(
            providerVersion: comicPageTranslationProviderVersion(),
            targetLanguage: translationSettings.targetLanguage
        )
    }

    private func comicPageTranslationProviderVersion() -> String {
#if DEBUG
        if Self.usesMockPageTranslation { return Self.mockPageTranslationVersion }
#endif
        return providerDescriptor().version
    }

#if DEBUG
    /// UI tests: the Mock answers 整页翻译 through the real numbered protocol.
    static var usesMockPageTranslation: Bool {
        ProcessInfo.processInfo.arguments.contains("--jerreader-mock-translation-ui-test")
            || ProcessInfo.processInfo.arguments.contains("--jerreader-selection-ui-test")
    }

    static let mockPageTranslationVersion = "mock-1.0"
#endif

    private func closeComicPageTranslationConfirmation() {
        comicPageTranslationConfirmation = nil
        comicPageTranslationPendingProvider = nil
        comicPageTranslationAskedPage = nil
        isComicPageTranslationConfirmationPresented = false
    }

    /// Acts on what tapping 整页翻译 found (`ComicPageTranslationAsk`), for
    /// the newest tap still waiting for its answer.
    private func answerComicPageTranslationAsk(_ ask: ComicPageTranslationAsk, page: Int, serial: Int) {
        guard serial == comicPageTranslationAskSerial,
              comicPageTranslationAskedPage == page,
              let provider = comicPageTranslationPendingProvider,
              let comicController
        else { return }
        let base = ComicPageTranslationPolicy.confirmationMessage(providerName: provider.name, plan: nil)
        switch ask {
        case .busy:
            closeComicPageTranslationConfirmation()
        case .kept:
            // Translated before: shown from the device, nothing asked or sent.
            closeComicPageTranslationConfirmation()
            comicController.showKeptPageTranslation(page: page)
        case .nothing:
            closeComicPageTranslationConfirmation()
            comicController.pageTranslationNotNeeded(page: page, message: ComicPageTranslationPolicy.nothingToTranslate)
        case .sameLanguage:
            closeComicPageTranslationConfirmation()
            comicController.pageTranslationNotNeeded(page: page, message: ComicPageTranslationPolicy.sameLanguage)
        case .reading:
            presentComicPageTranslationConfirmation(ReaderComicPageTranslationConfirmation(
                page: page,
                message: base,
                hint: provider.name == nil ? nil : ComicPageTranslationPolicy.readingHint,
                isReading: true
            ))
        case .unreadable:
            presentComicPageTranslationConfirmation(ReaderComicPageTranslationConfirmation(
                page: page,
                message: base,
                hint: ComicPageTranslationPolicy.unreadableHint
            ))
        case let .plan(plan):
            presentComicPageTranslationConfirmation(ReaderComicPageTranslationConfirmation(
                page: page,
                message: ComicPageTranslationPolicy.confirmationMessage(providerName: provider.name, plan: plan)
            ))
        }
    }

    private func presentComicPageTranslationConfirmation(_ confirmation: ReaderComicPageTranslationConfirmation) {
        if comicPageTranslationConfirmation != confirmation {
            comicPageTranslationConfirmation = confirmation
        }
        if !isComicPageTranslationConfirmationPresented {
            isComicPageTranslationConfirmationPresented = true
        }
    }

    /// The page asked about has been read: its kept translations are read
    /// from the device, and the confirmation names what is left to send, or
    /// goes when nothing is.
    private func refreshComicPageTranslationConfirmation(page: Int) {
        guard comicPageTranslationAskedPage == page,
              let provider = comicPageTranslationPendingProvider, let comicController
        else { return }
        let serial = comicPageTranslationAskSerial
        Task { [weak self, weak comicController] in
            guard let comicController else { return }
            let ask = await comicController.pageTranslationAsk(page: page, provider: provider)
            self?.answerComicPageTranslationAsk(ask, page: page, serial: serial)
        }
    }

    /// The page asked about could not be read: the confirmation stops waiting for a plan.
    private func comicPageTranslationScanFailed(page: Int) {
        guard comicPageTranslationAskedPage == page, comicPageTranslationConfirmation?.isReading != false else { return }
        answerComicPageTranslationAsk(.unreadable, page: page, serial: comicPageTranslationAskSerial)
    }

    /// The service 整页翻译 sends pages to: the translation service in use.
    private func makeComicPageTranslationProvider() -> ComicPageTranslationProvider {
        let target = translationSettings.targetLanguage
        let source = translationSettings.sourceLanguageChoice.languageCode
        let title = book.title
#if DEBUG
        // UI tests: the Mock answers through the real numbered protocol.
        if Self.usesMockPageTranslation {
            return ComicPageTranslationProvider(
                name: "Mock",
                providerVersion: Self.mockPageTranslationVersion,
                targetLanguage: target,
                sourceLanguage: source,
                bookTitle: title,
                idleTimeout: .seconds(30),
                // `--jerreader-comic-ui-test-slow`: slow enough for 停止 to be tapped.
                service: MockTranslationService(
                    streamsPartialText: true,
                    pieceDelay: ProcessInfo.processInfo.arguments.contains(ComicPageTranslationUITest.slowArgument)
                        ? .seconds(2) : .milliseconds(80)
                )
            )
        }
#endif
        let descriptor = providerDescriptor()
        switch descriptor.choice {
        case .apple:
            let bridge = ApplePageTranslationBridge { [weak self] input, onPartial in
                guard let self else { throw CancellationError() }
                return try await self.translatePageWithApple(input, onPartial: onPartial)
            }
            return ComicPageTranslationProvider(
                name: nil,
                providerVersion: descriptor.version,
                targetLanguage: target,
                sourceLanguage: source,
                bookTitle: title,
                idleTimeout: translationTiming.appleRequestTimeout,
                service: bridge
            )
        case .directAPI:
            let service: any PageTranslationService
            if let configuration = translationSettings.directAPIConfiguration {
                service = DirectAITranslationService(configuration: configuration)
            } else {
                service = UnconfiguredPageTranslationService(mode: .wholePage)
            }
            return ComicPageTranslationProvider(
                name: translationSettings.aiProviders.active.displayName,
                providerVersion: descriptor.version,
                targetLanguage: target,
                sourceLanguage: source,
                bookTitle: title,
                idleTimeout: translationTiming.contextExplanationRequestTimeout,
                service: service
            )
        case .backendProxy:
            let service: any PageTranslationService
            if let configuration = translationSettings.backendConfiguration {
                if let made = backendTranslationServiceFactory(configuration) as? any PageTranslationService {
                    service = made
                } else {
                    service = BackendTranslationService(configuration: configuration)
                }
            } else {
                service = UnconfiguredPageTranslationService(mode: .perBlock)
            }
            return ComicPageTranslationProvider(
                name: TranslationProviderChoice.backendProxy.title,
                providerVersion: descriptor.version,
                targetLanguage: target,
                sourceLanguage: source,
                bookTitle: title,
                idleTimeout: translationTiming.contextExplanationRequestTimeout,
                service: service
            )
        }
    }

    // MARK: The system translator

    /// Waits for `.translationTask(pageTranslationConfiguration)` to bring a
    /// session (`performApplePageTranslation`), then for the page. A newer
    /// page, or the task being cancelled, ends the wait.
    private func translatePageWithApple(
        _ input: MangaPageTranslationInput,
        onPartial: MangaPagePartialHandler?
    ) async throws -> MangaPageTranslationResult {
        endApplePageJob(nil, with: .failure(CancellationError()))
        let id = UUID()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                applePageJob = ReaderApplePageJob(id: id, input: input, onPartial: onPartial, continuation: continuation)
                if var configuration = pageTranslationConfiguration {
                    configuration.source = input.sourceLanguage.localeLanguage
                    configuration.target = input.targetLanguage.localeLanguage
                    configuration.invalidate()
                    pageTranslationConfiguration = configuration
                } else {
                    pageTranslationConfiguration = TranslationSession.Configuration(
                        source: input.sourceLanguage.localeLanguage,
                        target: input.targetLanguage.localeLanguage
                    )
                }
            }
        } onCancel: {
            Task { @MainActor in
                self.endApplePageJob(id, with: .failure(CancellationError()))
            }
        }
    }

    /// The page translation's session: translates the waiting page one block
    /// at a time.
    func performApplePageTranslation(using service: AppleTranslationService) async {
        guard let job = applePageJob else { return }
        let input = job.input
        do {
            let outcome = try await MangaPagePerBlockTranslator.run(input, onPartial: job.onPartial) { @MainActor block, _ in
                try await service.translate(
                    text: block.text,
                    sourceLanguage: input.sourceLanguage,
                    targetLanguage: input.targetLanguage
                ).translatedText
            }
            endApplePageJob(job.id, with: .success(outcome.result(
                providerIdentifier: TranslationCacheStore.appleProviderIdentifier,
                providerVersion: TranslationCacheStore.appleProviderVersion
            )))
        } catch {
            endApplePageJob(job.id, with: .failure(error))
        }
    }

    /// Hands the waiting page (`id`, or whichever waits) its result.
    private func endApplePageJob(_ id: UUID?, with result: Result<MangaPageTranslationResult, any Error>) {
        guard let job = applePageJob, id == nil || job.id == id else { return }
        applePageJob = nil
        if case .failure = result {
            // The session that may still be working for it goes too.
            pageTranslationConfiguration = nil
        }
        job.continuation.resume(with: result)
    }
}


/// The other place a card's word was met (SPEC §7.2 上次见): its sentence cut to
/// 20 characters, the book, and a comic's crop for a thumbnail.
struct ReaderPreviousEncounter: Equatable {
    var lookupKey: String
    var snippet: String
    var bookTitle: String?
    var cropFileName: String?

    @MainActor
    init(_ record: WordEncounterRecord) {
        lookupKey = record.lookupKey
        let text = (record.sentence ?? "").replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        snippet = text.count > 20 ? String(text.prefix(20)) + "…" : text
        bookTitle = record.bookTitle
        cropFileName = record.cropFileName
    }
}
