import SwiftData
import SwiftUI

/// What one review group is made of (2.7.0): the words and sentences of
/// `LearningStore.reviewSession`, one card at a time, with each card's front
/// taken from where the reader met it (SPEC §7.2 table).
struct ReviewSessionView: View {
    @Environment(\.dockSession) private var dockSession
    enum Mode {
        /// 今天: words and sentences, by book.
        case mixed
        /// 练习 › 词语复习
        case words
        /// 练习 › 句子与台词复习
        case sentences

        var title: String {
            switch self {
            case .mixed: return "复习"
            case .words: return "词语复习"
            case .sentences: return "句子与台词复习"
            }
        }

        /// The group's limits (SPEC §7.1 item 10); a single kind takes the whole group.
        var limits: ReviewSessionRules.Limits {
            switch self {
            case .mixed: return .init()
            case .words: return .init(words: 10, newWords: 10, sentences: 0, newSentences: 0)
            case .sentences: return .init(words: 0, newWords: 0, sentences: 10, newSentences: 5)
            }
        }
    }

    let mode: Mode
    /// 练这本: the book the group is limited to.
    var bookID: UUID?
    var bookTitle: String?
    /// 练习 opens on a page that picks the scope; 今天 starts at once.
    var showsIntro: Bool

    @Environment(\.modelContext) private var context
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Query(sort: \BookRecord.title) private var books: [BookRecord]
    @Query(filter: #Predicate<WordLookupRecord> { $0.isFavorite }, sort: \WordLookupRecord.createdAt)
    private var manageWords: [WordLookupRecord]

    private enum Phase { case intro, running, finished }

    @State private var phase: Phase = .intro
    @State private var scopeBookID: UUID?
    @State private var plannedForIntro = 0
    @State private var queue: [LearningStore.SessionEntry] = []
    @State private var planned = 0
    @State private var completed = 0
    @State private var tally = ReviewTally()
    @State private var bookVotes: [UUID: Int] = [:]
    @State private var current: ReviewCardContext?
    @State private var revealed = false
    @State private var moreRemain = false
    @State private var error: String?
    @State private var reader: LearningReaderRequest?
    @State private var gradeEvent = ReviewGradeEvent()
    @State private var celebration = 0
    @State private var started = false
    @State private var resetWord: WordLookupRecord?

    init(mode: Mode, bookID: UUID? = nil, bookTitle: String? = nil, showsIntro: Bool) {
        self.mode = mode
        self.bookID = bookID
        self.bookTitle = bookTitle
        self.showsIntro = showsIntro
        _scopeBookID = State(initialValue: bookID)
    }

    private var shelfIDs: Set<UUID> { Set(books.map(\.id)) }

    private var stateAnimation: Animation {
        JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion)
    }

    private var answerTransition: AnyTransition {
        reduceMotion
            ? AnyTransition.opacity
            : AnyTransition.opacity.combined(with: .scale(scale: 0.96, anchor: .top))
    }

    var body: some View {
        LearningPage {
            if let bookTitle {
                Text("《\(bookTitle)》")
                    .font(.headline)
                    .accessibilityIdentifier("review-book-title")
            }
            if let error { Text(error).font(.subheadline).foregroundStyle(JerreaderTheme.vermilion) }
            switch phase {
            case .intro: intro
            case .running: running
            case .finished: finished
            }
            if showsIntro, mode == .words, phase == .intro, scopeBookID == nil {
                manageSection
            }
        }
        .jerreaderFocusPage()
        .navigationTitle(bookTitle == nil ? mode.title : "练这本")
        .learningReaderCover($reader)
        .alert("重置复习进度？", isPresented: Binding(get: { resetWord != nil }, set: { if !$0 { resetWord = nil } }),
               presenting: resetWord) { word in
            Button("取消", role: .cancel) {}
            Button("确认重置", role: .destructive) {
                guard word.isFavorite, word.modelContext != nil else { return }
                saveManaged(WordReviewState.decode(word.reviewData).resetSchedule(), word: word, reset: true)
            }
        } message: { word in
            Text("“\(word.surfaceForm)”会从新词开始，保留收藏、历史评级、手动标记和暂停状态。")
        }
        .sensoryFeedback(trigger: gradeEvent) { _, event in event.feedback }
        .onAppear { dockSession?.reviewing = true }
        .onDisappear { dockSession?.reviewing = false; SystemSpeechService.shared.stop() }
        .task {
            guard !started else { return }
            if showsIntro {
                refreshIntro()
            } else {
                begin()
            }
        }
    }

    // MARK: 开始前

    private var intro: some View {
        LearningCard {
            Text(mode == .sentences
                ? "收藏的原句和漫画台词按 1、3、7、14、30、60 天的间隔复习；每组最多 10 句。"
                : "每组最多 10 个词。先回忆原句中的意思，再查看释义。")
                .font(.subheadline)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .fixedSize(horizontal: false, vertical: true)
            HStack {
                Text("范围").font(.subheadline.weight(.semibold))
                Spacer(minLength: 8)
                Menu {
                    Button("全部") { scopeBookID = nil }
                    ForEach(books) { book in
                        Button(book.title) { scopeBookID = book.id }
                    }
                } label: {
                    Text(scopeTitle).font(.subheadline)
                }
                .accessibilityIdentifier("review-scope")
            }
            Text(plannedForIntro > 0 ? "本组 \(plannedForIntro) 张" : "现在没有到期的，也没有新的可学。")
                .font(.subheadline)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .accessibilityIdentifier("review-intro-count")
            Button {
                begin()
            } label: {
                Text("开始复习").frame(maxWidth: .infinity)
            }
            .buttonStyle(LearningActionStyle(kind: .filled))
            .disabled(plannedForIntro == 0)
            .accessibilityIdentifier("review-begin")
        }
        .onChange(of: scopeBookID) { _, _ in refreshIntro() }
    }

    private var scopeTitle: String {
        guard let scopeBookID, let book = books.first(where: { $0.id == scopeBookID }) else { return "全部" }
        return book.title
    }

    private func refreshIntro() {
        plannedForIntro = LearningStore.reviewSession(bookID: scopeBookID, limits: mode.limits, in: context).count
    }

    // MARK: 复习中

    @ViewBuilder
    private var running: some View {
        if let current {
            LearningCard {
                VStack(alignment: .leading, spacing: 8) {
                    Text("本组已完成 \(completed) / \(planned)")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(JerreaderTheme.secondaryText)
                        .accessibilityIdentifier("review-progress")
                    JerreaderProgressBar(progress: planned > 0 ? Double(completed) / Double(planned) : 0)
                }
                card(for: current)
            }
            .id(current.id)
            .animation(stateAnimation, value: revealed)
        }
    }

    @ViewBuilder
    private func card(for item: ReviewCardContext) -> some View {
        switch item.subject {
        case let .word(word): wordCard(word, item)
        case let .sentence(favorite): sentenceCard(favorite, item)
        }
    }

    private func wordCard(_ word: WordLookupRecord, _ item: ReviewCardContext) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(word.surfaceForm)
                    .font(.system(.largeTitle, design: .serif, weight: .bold))
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 8)
                LearningChip(text: item.status.title, tint: item.status.tint)
            }
            if let encounter = item.encounter {
                if let crop = encounter.cropFileName {
                    LearningCropImage(fileName: crop, maxHeight: 260, identifier: "review-crop")
                } else if let sentence = encounter.sentence {
                    LearningSentenceText(sentence: sentence, surface: encounter.surface, word: word.surfaceForm)
                    if let title = encounter.bookTitle, !title.isEmpty { bookCaption(title) }
                }
            }
            if revealed {
                VStack(alignment: .leading, spacing: 12) {
                    if let reading = word.reviewReading, !reading.isEmpty {
                        Text(reading).font(.title3).foregroundStyle(JerreaderTheme.secondaryText)
                    }
                    Text(word.definitions.joined(separator: "；"))
                        .fixedSize(horizontal: false, vertical: true)
                    if let encounter = item.encounter {
                        if encounter.cropFileName != nil, let text = encounter.sentence {
                            labelled("识字原文", text)
                        }
                        if let translation = LearningSessionRules.sentenceTranslation(encounter.translation, word.definitions) {
                            labelled("译文", translation)
                        }
                    }
                    answerActions(
                        item,
                        speakWord: word.language == .japanese ? word.surfaceForm : nil,
                        speakSentence: item.encounter?.sentence,
                        language: word.language
                    )
                    gradeButtons()
                }
                .transition(answerTransition)
            } else {
                revealButton("显示释义")
            }
        }
    }

    private func sentenceCard(_ favorite: TranslationFavoriteRecord, _ item: ReviewCardContext) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            if let crop = favorite.cropFileName {
                LearningCropImage(fileName: crop, maxHeight: 300, identifier: "review-crop")
            } else {
                Text(favorite.sourceText)
                    .font(.system(.title3, design: .serif, weight: .semibold))
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if let title = favorite.bookTitle, !title.isEmpty { bookCaption(title) }
            }
            if revealed {
                VStack(alignment: .leading, spacing: 12) {
                    if favorite.cropFileName != nil { labelled("识字原文", favorite.sourceText) }
                    labelled("译文", favorite.translatedText)
                    if favorite.cropFileName != nil, let title = favorite.bookTitle, !title.isEmpty { bookCaption(title) }
                    answerActions(
                        item, speakWord: nil, speakSentence: favorite.sourceText,
                        language: favorite.sourceLanguage ?? .japanese
                    )
                    gradeButtons()
                }
                .transition(answerTransition)
            } else {
                revealButton("显示译文")
            }
        }
    }

    private func bookCaption(_ title: String) -> some View {
        HStack(spacing: 6) {
            JerreaderSymbol(name: "book.closed", size: 12)
            Text(title)
        }
        .font(.caption)
        .foregroundStyle(JerreaderTheme.secondaryText)
    }

    private func labelled(_ title: String, _ text: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.caption.weight(.semibold)).foregroundStyle(JerreaderTheme.secondaryText)
            Text(text).fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func revealButton(_ title: String) -> some View {
        Button { revealed = true } label: {
            Text(title).frame(maxWidth: .infinity)
        }
        .buttonStyle(LearningActionStyle(kind: .filled))
        .accessibilityIdentifier("review-reveal")
        .transition(.opacity)
    }

    /// 朗读 and 回到原文.
    private func answerActions(
        _ item: ReviewCardContext, speakWord: String?, speakSentence: String?, language: LanguageCode
    ) -> some View {
        LearningActions {
            if language == .japanese, SpeechFeatureAvailability.learningReviewIsEnabled {
                if let speakWord { Button("朗读单词") { speak(speakWord, language: language) } }
                if let speakSentence, !ReadingCompanionText.isBlank(speakSentence) {
                    Button("朗读原句·跟读") { speak(speakSentence, language: language) }
                }
            }
            if let request = item.openRequest(shelfIDs: shelfIDs) {
                Button("回到原文") { reader = request }
                    .accessibilityIdentifier("review-open-source")
            }
        }
        .buttonStyle(LearningActionStyle(kind: .tinted))
    }

    private func gradeButtons() -> some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) { gradeButtonList }
            VStack(spacing: 8) { gradeButtonList }
        }
    }

    private var gradeButtonList: some View {
        ForEach(ReviewGrade.allCases, id: \.rawValue) { grade in
            Button(grade.title) { answer(grade) }
                .buttonStyle(JerreaderTintedButtonStyle(height: 48, fullWidth: true, tint: tint(for: grade)))
        }
    }

    private func tint(for grade: ReviewGrade) -> Color {
        switch grade {
        case .unknown: return JerreaderTheme.vermilion
        case .fuzzy: return JerreaderTheme.gold
        case .known: return JerreaderTheme.jade
        }
    }

    // MARK: 流程

    private func begin() {
        started = true
        error = nil
        queue = LearningStore.reviewSession(bookID: scopeBookID, limits: mode.limits, in: context)
        planned = queue.count
        completed = 0
        tally = ReviewTally()
        bookVotes = [:]
        revealed = false
        loadCurrent()
        withAnimation(stateAnimation) { phase = .running }
        if current == nil { finish() }
    }

    /// The next card that can still be shown: a word marked 已掌握 or 已忽略
    /// since, or one deleted, is passed over.
    private func loadCurrent() {
        current = nil
        while let entry = queue.first {
            if let loaded = ReviewCardContext.load(entry, scopeBookID: scopeBookID, in: context) {
                current = loaded
                return
            }
            queue.removeFirst()
            planned = max(planned - 1, completed)
        }
    }

    private func answer(_ grade: ReviewGrade) {
        guard revealed, let item = current else { return }
        do {
            guard try item.applyIfCurrent(grade, in: context) else {
                if !queue.isEmpty { queue.removeFirst() }
                planned = max(planned - 1, completed)
                revealed = false
                error = "这张卡已更新或已移出复习，已跳过。"
                loadCurrent()
                if current == nil { finish() }
                return
            }
        } catch {
            context.rollback()
            self.error = "复习进度未能保存，请重试。"
            return
        }
        error = nil
        if !queue.isEmpty { queue.removeFirst() }
        completed += 1
        tally.add(grade)
        if let id = item.bookID { bookVotes[id, default: 0] += 1 }
        revealed = false
        loadCurrent()
        gradeEvent = ReviewGradeEvent(count: gradeEvent.count + 1, grade: grade, finishesGroup: current == nil)
        LearningChange.post()
        if current == nil { finish() }
    }

    private func finish() {
        moreRemain = !LearningStore.reviewSession(bookID: scopeBookID, limits: mode.limits, in: context).isEmpty
        withAnimation(stateAnimation) { phase = .finished }
        celebration += 1
    }

    // MARK: 结束页

    /// The book with the most cards in this group that is still on the shelf.
    private var continueBook: BookRecord? {
        let ids = shelfIDs
        let best = bookVotes.filter { ids.contains($0.key) }
            .max { $0.value == $1.value ? $0.key.uuidString > $1.key.uuidString : $0.value < $1.value }
        return best.flatMap { vote in books.first { $0.id == vote.key } }
    }

    private var finished: some View {
        LearningCard {
            HStack(spacing: 12) {
                JerreaderSymbol(name: "checkmark.circle.fill", size: 36)
                    .foregroundStyle(JerreaderTheme.jade)
                    .jerreaderBounce(trigger: celebration)
                Text(completed > 0
                    ? "本组 \(completed) 张 · 认识 \(tally.known) · 模糊 \(tally.fuzzy) · 不认识 \(tally.unknown)"
                    : "今天的做完了")
                    .font(.headline)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("review-result")
            }
            .transition(answerTransition)
            if let book = continueBook {
                Button {
                    reader = LearningReaderRequest(bookID: book.id)
                } label: {
                    Text("继续读《\(book.title)》").frame(maxWidth: .infinity)
                }
                .buttonStyle(LearningActionStyle(kind: .filled))
                .accessibilityIdentifier("review-continue")
            }
            if moreRemain {
                Button("再来一组") { begin() }
                    .accessibilityIdentifier("review-again")
            }
        }
    }

    // MARK: 管理复习（词语）

    private var manageSection: some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.md) {
            LearningSectionHeading(title: "管理复习")
            ForEach(manageWords.filter { !$0.lookupKey.hasPrefix("demo|") }) { word in
                let state = LearningStore.state(of: word)
                LearningCard {
                    Text(word.surfaceForm).font(.headline)
                    HStack(spacing: 6) {
                        LearningKindDot(tint: VocabularyStatus.of(state).tint)
                        Text(manageStatusText(state))
                            .font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                    }
                    LearningActions {
                        Button(state.paused ? "恢复" : "暂停") {
                            var updated = state
                            updated.paused.toggle()
                            saveManaged(updated, word: word)
                        }
                        Button("重置进度") {
                            resetWord = word
                        }
                    }.buttonStyle(LearningActionStyle(kind: .tinted))
                }
            }
        }
    }

    private func manageStatusText(_ state: WordReviewState) -> String {
        if state.paused { return "已暂停" }
        if state.mark != nil { return VocabularyStatus.of(state).title }
        if state.isNew { return "新词" }
        return "下次：\(state.dueAt.formatted(date: .abbreviated, time: .shortened))"
    }

    private func saveManaged(_ state: WordReviewState, word: WordLookupRecord, reset: Bool = false) {
        do {
            if reset, let row = FSRSRows.row(kind: FSRSRows.word, key: word.lookupKey, in: context) {
                context.delete(row)
            }
            word.reviewData = try JSONEncoder().encode(state)
            try context.save()
            error = nil
            refreshIntro()
            LearningChange.post()
        } catch {
            context.rollback()
            self.error = "复习进度未能保存，请重试。"
        }
    }

    private func speak(_ text: String, language: LanguageCode) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        Task { @MainActor in
            do {
                try await SystemSpeechService.shared.speak(trimmed, language: language)
            } catch is CancellationError {
                return
            } catch {
                self.error = "系统语音暂时不可用，请根据读音继续复习。"
            }
        }
    }
}

/// The answers of one group.
struct ReviewTally: Equatable {
    var unknown = 0
    var fuzzy = 0
    var known = 0

    mutating func add(_ grade: ReviewGrade) {
        switch grade {
        case .unknown: unknown += 1
        case .fuzzy: fuzzy += 1
        case .known: known += 1
        }
    }
}

/// The card on screen: the word or sentence, the source it shows (words
/// rotate through theirs by answers so far, SPEC §7.1 item 8) and the book it
/// counts for.
@MainActor
final class ReviewCardContext: Identifiable {
    enum Subject {
        case word(WordLookupRecord)
        case sentence(TranslationFavoriteRecord)
    }

    let id: UUID
    let subject: Subject
    private let presentedReview: Data?
    let encounter: WordEncounterRecord?
    let status: VocabularyStatus
    let bookID: UUID?

    private init(id: UUID, subject: Subject, encounter: WordEncounterRecord?, status: VocabularyStatus, bookID: UUID?) {
        self.id = id
        self.subject = subject
        switch subject {
        case let .word(word): presentedReview = word.reviewData
        case let .sentence(sentence): presentedReview = sentence.reviewData
        }
        self.encounter = encounter
        self.status = status
        self.bookID = bookID
    }

    // The model instances are live. Compare with the data captured when the card was shown.
    func applyIfCurrent(_ grade: ReviewGrade, in context: ModelContext) throws -> Bool {
        let recordID = id
        switch subject {
        case .word:
            let request = FetchDescriptor<WordLookupRecord>(predicate: #Predicate { $0.id == recordID })
            guard let word = try context.fetch(request).first, word.isFavorite,
                  word.reviewData == presentedReview, LearningStore.state(of: word).isInQueue else { return false }
            try LearningStore.gradeWord(word, grade, bookID: bookID, in: context)
        case .sentence:
            let request = FetchDescriptor<TranslationFavoriteRecord>(predicate: #Predicate { $0.id == recordID })
            guard let sentence = try context.fetch(request).first, sentence.reviewData == presentedReview,
                  LearningStore.state(of: sentence).isInQueue else { return false }
            try LearningStore.grade(sentence, grade, in: context)
        }
        return true
    }

    /// nil when the record is gone or no longer in a queue.
    static func load(
        _ entry: LearningStore.SessionEntry, scopeBookID: UUID?, in context: ModelContext
    ) -> ReviewCardContext? {
        let id = entry.id
        switch entry.kind {
        case .word:
            var descriptor = FetchDescriptor<WordLookupRecord>(predicate: #Predicate { $0.id == id })
            descriptor.fetchLimit = 1
            guard let word = try? context.fetch(descriptor).first else { return nil }
            let state = LearningStore.state(of: word)
            guard word.isFavorite, state.isInQueue else { return nil }
            let encounter = WordEncounterStore.reviewEncounter(
                for: word.lookupKey, answers: state.answers.count, bookID: scopeBookID, in: context
            )
            return ReviewCardContext(
                id: id, subject: .word(word), encounter: encounter, status: VocabularyStatus.of(state),
                bookID: encounter?.bookID ?? word.sourceBookID
            )
        case .sentence:
            var descriptor = FetchDescriptor<TranslationFavoriteRecord>(predicate: #Predicate { $0.id == id })
            descriptor.fetchLimit = 1
            guard let favorite = try? context.fetch(descriptor).first else { return nil }
            let state = LearningStore.state(of: favorite)
            guard state.isInQueue else { return nil }
            return ReviewCardContext(
                id: id, subject: .sentence(favorite), encounter: nil, status: VocabularyStatus.of(state),
                bookID: favorite.bookID
            )
        }
    }

    /// 回到原文 for this card, when the book is on the shelf and the place is known.
    func openRequest(shelfIDs: Set<UUID>) -> LearningReaderRequest? {
        switch subject {
        case .word:
            guard let encounter,
                  LearningSourceAccess.canOpen(
                      bookID: encounter.bookID, locatorJSON: encounter.locatorJSON, pageIndex: encounter.pageIndex, shelfIDs: shelfIDs),
                  let bookID = encounter.bookID
            else { return nil }
            return LearningReaderRequest(
                bookID: bookID, locatorJSON: encounter.locatorJSON, pageIndex: encounter.pageIndex,
                region: LearningRegion.decode(encounter.regionJSON)
            )
        case let .sentence(favorite):
            guard LearningSourceAccess.canOpen(
                bookID: favorite.bookID, locatorJSON: favorite.locatorJSON, pageIndex: favorite.pageIndex, shelfIDs: shelfIDs),
                let bookID = favorite.bookID
            else { return nil }
            return LearningReaderRequest(
                bookID: bookID, locatorJSON: favorite.locatorJSON, pageIndex: favorite.pageIndex,
                region: LearningRegion.decode(favorite.regionJSON)
            )
        }
    }
}

/// One answer in a review group, as the trigger of its haptic: success for
/// 认识, a warning for 不认识, and success for the answer that ends the group.
private struct ReviewGradeEvent: Equatable {
    var count = 0
    var grade: ReviewGrade?
    var finishesGroup = false

    var feedback: SensoryFeedback? {
        if finishesGroup { return .success }
        switch grade {
        case .known?: return .success
        case .unknown?: return .warning
        default: return nil
        }
    }
}
