import SwiftData
import SwiftUI
import UIKit

/// Reserve horizontal drags for rating a card or paging a report. Only
/// suspend the iOS 26 content-wide back pan. Edge swipe and Back stay active.
@available(iOS 26.0, *)
struct LearningHorizontalNavigation: UIViewControllerRepresentable {
    final class Controller: UIViewController {
        private weak var suspended: UIGestureRecognizer?

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            guard let pan = navigationController?.interactiveContentPopGestureRecognizer,
                  pan.isEnabled else { return }
            pan.isEnabled = false
            suspended = pan
        }

        override func viewWillDisappear(_ animated: Bool) {
            restore()
            super.viewWillDisappear(animated)
        }

        func restore() {
            suspended?.isEnabled = true
            suspended = nil
        }
    }

    func makeUIViewController(context: Context) -> Controller { Controller() }
    func updateUIViewController(_ controller: Controller, context: Context) {}
    static func dismantleUIViewController(_ controller: Controller, coordinator: ()) {
        controller.restore()
    }
}

/// What one review group is made of (2.7.0): the words and sentences of
/// `LearningStore.reviewSession`, one card at a time, with each card's front
/// taken from where the reader met it (SPEC §7.2 table).
struct ReviewSessionView: View {
    @Environment(\.phoneDockInset) private var dockInset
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
    let selection: [LearningStore.SessionEntry]?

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
    @State private var forecast: ReviewForecast?
    @State private var moreBelow = false
    @State private var locked = false
    @State private var shift = CGSize.zero
    @State private var leaving = false
    @State private var horizontal: Bool?
    @State private var pastLine = false
    @GestureState private var touching = false
    @State private var viewport: CGFloat = 640
    private var appearance = StoreAppearance()
    @State private var moreRemain = false
    @State private var error: String?
    @State private var reader: LearningReaderRequest?
    @State private var gradeEvent = ReviewGradeEvent()
    @State private var celebration = 0
    @State private var started = false
    @State private var resetWord: WordLookupRecord?

    init(mode: Mode, bookID: UUID? = nil, bookTitle: String? = nil, showsIntro: Bool,
         selection: [LearningStore.SessionEntry]? = nil) {
        self.selection = selection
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
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { viewport = $0 }
        .background {
            if #available(iOS 26.0, *), phase == .running {
                LearningHorizontalNavigation().allowsHitTesting(false).accessibilityHidden(true)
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
        if let item = current {
            VStack(alignment: .leading, spacing: 12) {
                Text("本组已完成 \(completed) / \(planned)")
                    .font(.caption.weight(.semibold)).foregroundStyle(JerreaderTheme.secondaryText)
                    .accessibilityIdentifier("review-progress")
                JerreaderProgressBar(progress: planned > 0 ? Double(completed) / Double(planned) : 0)
                deck(item)
                pinnedControls(item)
            }
            // Let the last grade scroll fully above the floating dock after the drag settles.
            .padding(.bottom, dockInset)
            .id(item.id)
            .disabled(locked)
        }
    }

    private var paper: some View {
        let shape = RoundedRectangle(cornerRadius: appearance.palette.radii.reviewCard, style: .continuous)
        return shape.fill(JerreaderTheme.paper)
            .overlay { if appearance.scenes { StoreTexture(name: "paper").opacity(0.26).clipShape(shape) } }
            .overlay { shape.strokeBorder(JerreaderTheme.color(\.separator), lineWidth: 0.7) }
            .shadow(color: .black.opacity(appearance.dark ? 0.26 : 0.12), radius: 6, y: 4)
            .accessibilityHidden(true)
    }

    private func deck(_ item: ReviewCardContext) -> some View {
        let depth = min(max(queue.count - 1, 0), 2)
        let tilt = leaving ? (shift.width > 0 ? 24.0 : shift.width < 0 ? -24.0 : 0.0) : shift.width * 0.045
        return ZStack {
            ForEach(Array((0..<depth).reversed()), id: \.self) { index in
                let level = CGFloat(index + 1) - (leaving && !reduceMotion ? 1 : 0)
                paper.scaleEffect(1 - 0.055 * level).offset(y: 25 * level)
            }
            ScrollView {
                card(for: item)
                    .foregroundStyle(JerreaderTheme.color(\.paperText))
                    .frame(maxWidth: .infinity, alignment: .leading).padding(20)
                    .animation(stateAnimation, value: revealed)
            }
            .onScrollGeometryChange(for: Bool.self) { g in
                g.visibleRect.maxY + 1 < g.contentSize.height
            } action: { _, more in moreBelow = more }
            .overlay(alignment: .bottom) {
                if moreBelow {
                    LinearGradient(colors: [.clear, JerreaderTheme.paper], startPoint: .top, endPoint: .bottom)
                        .frame(height: 16).allowsHitTesting(false).accessibilityHidden(true)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: appearance.palette.radii.reviewCard, style: .continuous))
            .scrollDisabled(horizontal == true || locked)
            .background { paper }
            .contentShape(Rectangle())
            .overlay(alignment: .top) {
                if pastLine, let forecast, !locked {
                    let grade: ReviewGrade = shift.width > 0 ? .known : .unknown
                    Text("\(grade.title) · \(forecast.label(FSRSRows.grade(grade)))")
                        .font(.subheadline.bold()).padding(.horizontal, 14).padding(.vertical, 8)
                        .background(.regularMaterial, in: Capsule()).padding(.top, 8)
                        .allowsHitTesting(false)
                }
            }
            .accessibilityIdentifier("review-sheet")
            .simultaneousGesture(swipe, isEnabled: revealed && !locked)
            .onChange(of: touching) { _, active in
                if !active && !locked && horizontal != nil { returnToDeck() }
            }
            .rotationEffect(.degrees(reduceMotion ? 0 : tilt))
            .offset(reduceMotion ? .zero : shift)
            .opacity(leaving && (reduceMotion || shift.height > 0) ? 0 : 1)
        }
        .frame(height: min(460, max(240, viewport - dockInset - (bookTitle == nil ? 262 : 298))))
        .padding(.bottom, 14 * CGFloat(depth))
    }

    private var swipe: some Gesture {
        DragGesture(minimumDistance: 12, coordinateSpace: .global)
            .updating($touching) { _, active, _ in active = true }
            .onChanged { event in
                guard revealed && !locked else { return }
                let x = event.translation.width, y = event.translation.height
                if horizontal == nil {
                    guard max(abs(x), abs(y)) > 12 else { return }
                    horizontal = LearningLoop.horizontal(x: x, y: y)
                }
                guard horizontal == true else { return }
                shift.width = x
                if abs(x) > 80 && !pastLine { UISelectionFeedbackGenerator().selectionChanged() }
                pastLine = abs(x) > 80
            }
            .onEnded { event in
                guard !locked else { return }
                let direction = LearningLoop.swipe(open: revealed && horizontal == true,
                    x: event.translation.width, y: event.translation.height, velocity: event.velocity.width)
                horizontal = nil
                pastLine = false
                if direction == 0 { returnToDeck() }
                else { answer(direction > 0 ? .known : .unknown) }
            }
    }

    private func returnToDeck() {
        horizontal = nil
        pastLine = false
        withAnimation(reduceMotion ? nil : .interpolatingSpring(stiffness: 200, damping: 21)) { shift = .zero }
    }

    @ViewBuilder
    private func pinnedControls(_ item: ReviewCardContext) -> some View {
        if revealed {
            switch item.subject {
            case let .grammar(point, example, _):
                answerActions(item, speakWord: nil, speakSentence: example?.sourceText,
                              language: LanguageCode(rawValue: point.language) ?? .japanese)
            case let .word(word):
                answerActions(item, speakWord: word.language == .japanese ? word.surfaceForm : nil,
                              speakSentence: item.encounter?.sentence, language: word.language)
            case let .sentence(favorite):
                answerActions(item, speakWord: nil, speakSentence: favorite.sourceText,
                              language: favorite.sourceLanguage ?? .japanese)
            }
            if let forecast { ForecastButtons(forecast: forecast, pick: answer) }
        } else if case .sentence = item.subject { revealButton("显示译文") }
        else { revealButton("显示释义") }
    }

    @ViewBuilder
    private func card(for item: ReviewCardContext) -> some View {
        switch item.subject {
        case let .word(word): wordCard(word, item)
        case let .sentence(favorite): sentenceCard(favorite, item)
        case let .grammar(point, example, _):
            VStack(alignment: .leading, spacing: 12) {
                LearningChip(text: item.status.title, tint: item.status.tint)
                Text(point.canonical).font(.title.weight(.semibold))
                if let example {
                    Text(example.sourceText)
                    if let title = example.bookTitle, !title.isEmpty { bookCaption(title) }
                }
                if revealed {
                    labelled("用法", point.meaning)
                    if let example { labelled("译文", example.translatedText) }
                }
            }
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
                    if let title = encounter.bookTitle, !title.isEmpty { bookCaption(title) }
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
                    ForEach(Array(word.definitions.enumerated()), id: \.offset) { i, text in
                        Text(word.definitions.count > 1 ? "\(i + 1). \(text)" : text)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if let encounter = item.encounter {
                        if encounter.cropFileName != nil, let text = encounter.sentence {
                            labelled("识字原文", text)
                        }
                        if let translation = LearningSessionRules.sentenceTranslation(encounter.translation, word.definitions) {
                            labelled("译文", translation)
                        }
                    }
                }
                .transition(answerTransition)
            }
        }
    }

    private func sentenceCard(_ favorite: TranslationFavoriteRecord, _ item: ReviewCardContext) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            LearningChip(text: item.status.title, tint: item.status.tint)
            if let crop = favorite.cropFileName {
                LearningCropImage(fileName: crop, maxHeight: 260, identifier: "review-crop")
                if let title = favorite.bookTitle, !title.isEmpty { bookCaption(title) }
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
                }
                .transition(answerTransition)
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
        Button {
            guard let current else { return }
            forecast = ReviewForecast(current.startingCard(in: context), atMinutes: JerreaderFSRSScheduler.minutes(from: Date()))
            revealed = true
        } label: {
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
        ViewThatFits(in: .horizontal) {
            answerRow(item, word: speakWord, sentence: speakSentence, language: language)
                .labelStyle(.titleOnly).fixedSize(horizontal: true, vertical: false)
            answerRow(item, word: speakWord, sentence: speakSentence, language: language)
                .labelStyle(.iconOnly)
        }
        .buttonStyle(LearningActionStyle(kind: .tinted, horizontalInset: 8))
    }

    private func answerRow(_ item: ReviewCardContext, word: String?, sentence: String?, language: LanguageCode) -> some View {
        HStack(spacing: JerreaderSpacing.xs) {
            if language == .japanese, SpeechFeatureAvailability.learningReviewIsEnabled {
                if let word {
                    Button { speak(word, language: language) } label: {
                        Label("朗读单词", systemImage: "speaker.wave.2").frame(minWidth: 28)
                    }
                }
                if let sentence, !ReadingCompanionText.isBlank(sentence) {
                    Button { speak(sentence, language: language) } label: {
                        Label("朗读原句·跟读", systemImage: "waveform").frame(minWidth: 28)
                    }
                }
            }
            if let request = item.openRequest(shelfIDs: shelfIDs) {
                Button { reader = request } label: {
                    Label("回到原文", systemImage: "book").frame(minWidth: 28)
                }
                .accessibilityIdentifier("review-open-source")
            }
        }
    }

    // MARK: 流程

    private func begin() {
        started = true
        error = nil
        queue = selection ?? LearningStore.reviewSession(bookID: scopeBookID, limits: mode.limits, in: context)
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
        guard revealed, !locked, let item = current else { return }
        locked = true
        horizontal = nil
        pastLine = false
        do {
            guard try item.applyIfCurrent(grade, forecast: forecast, in: context) else {
                locked = false
                shift = .zero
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
            locked = false
            returnToDeck()
            self.error = "复习进度未能保存，请重试。"
            return
        }
        error = nil
        let duration = reduceMotion ? 0.18 : 0.43
        withAnimation(.easeIn(duration: duration), completionCriteria: .logicallyComplete) {
            leaving = true
            switch grade {
            case .fuzzy: shift = CGSize(width: 0, height: 440)
            case .known: shift = CGSize(width: 1150, height: 0)
            case .unknown: shift = CGSize(width: -1150, height: 0)
            }
        } completion: {
            guard locked, current?.id == item.id else { return }
            var reset = Transaction()
            reset.disablesAnimations = true
            withTransaction(reset) {
                leaving = false
                shift = .zero
                locked = false
                advance(item, grade)
            }
            if current == nil { finish() }
        }
    }

    private func advance(_ item: ReviewCardContext, _ grade: ReviewGrade) {
        if !queue.isEmpty { queue.removeFirst() }
        completed += 1
        tally.add(grade)
        if let id = item.bookID { bookVotes[id, default: 0] += 1 }
        revealed = false
        loadCurrent()
        gradeEvent = ReviewGradeEvent(count: gradeEvent.count + 1, grade: grade, finishesGroup: current == nil)
        LearningChange.post()
    }

    private func finish() {
        moreRemain = selection == nil && !LearningStore.reviewSession(bookID: scopeBookID, limits: mode.limits, in: context).isEmpty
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

    @ViewBuilder
    private var manageSection: some View {
        let words = manageWords.filter { !$0.lookupKey.hasPrefix("demo|") }
        if !words.isEmpty {
            VStack(alignment: .leading, spacing: JerreaderSpacing.md) {
                LearningSectionHeading(title: "管理复习")
                ForEach(words) { word in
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
        case grammar(LearningItemRecord, ReadSentenceRecord?, Date?)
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
        case .grammar: presentedReview = nil
        }
        self.encounter = encounter
        self.status = status
        self.bookID = bookID
    }

    // The model instances are live. Compare with the data captured when the card was shown.
    func startingCard(in context: ModelContext) -> JerreaderFSRSCard? {
        switch subject {
        case let .word(word):
            return FSRSRows.startingCard(kind: FSRSRows.word, key: word.lookupKey, legacy: LearningStore.state(of: word), in: context)
        case let .sentence(sentence):
            return FSRSRows.startingCard(kind: FSRSRows.sentence, key: sentence.favoriteKey, legacy: LearningStore.state(of: sentence), in: context)
        case let .grammar(point, _, _):
            return FSRSRows.scheduledCard(kind: FSRSRows.grammar, key: point.itemKey, in: context)
        }
    }

    func applyIfCurrent(_ grade: ReviewGrade, forecast: ReviewForecast? = nil, in context: ModelContext) throws -> Bool {
        if let forecast, forecast.original != startingCard(in: context) { return false }
        let recordID = id
        switch subject {
        case .word:
            let request = FetchDescriptor<WordLookupRecord>(predicate: #Predicate { $0.id == recordID })
            guard let word = try context.fetch(request).first, word.isFavorite,
                  word.reviewData == presentedReview, LearningStore.state(of: word).isInQueue else { return false }
            try LearningStore.gradeWord(word, grade, forecast: forecast, bookID: bookID, in: context)
        case .sentence:
            let request = FetchDescriptor<TranslationFavoriteRecord>(predicate: #Predicate { $0.id == recordID })
            guard let sentence = try context.fetch(request).first, sentence.reviewData == presentedReview,
                  LearningStore.state(of: sentence).isInQueue else { return false }
            try LearningStore.grade(sentence, grade, forecast: forecast, in: context)
        case let .grammar(point, _, revision):
            guard let current = try context.fetch(FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.id == recordID })).first,
                  current.status == "accepted", current.kind == "grammar",
                  FSRSRows.row(kind: FSRSRows.grammar, key: point.itemKey, in: context)?.updatedAt == revision else { return false }
            QuizAnswering(context: context).gradeGrammar(itemKey: point.itemKey, grade: grade, at: Date(), forecast: forecast)
            try context.save()
        }
        return true
    }

    /// nil when the record is gone or no longer in a queue.
    static func load(
        _ entry: LearningStore.SessionEntry, scopeBookID: UUID?, in context: ModelContext
    ) -> ReviewCardContext? {
        let id = entry.id
        switch entry.kind {
        case .grammar:
            guard let point = try? context.fetch(FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.id == id })).first,
                  point.status == "accepted", point.kind == "grammar" else { return nil }
            let key = point.itemKey
            let sources = (try? context.fetch(FetchDescriptor<LearningItemSourceRecord>(
                predicate: #Predicate { $0.itemKey == key }, sortBy: [SortDescriptor(\.createdAt, order: .reverse)]))) ?? []
            let examples = sources.compactMap { source -> ReadSentenceRecord? in
                let sentenceKey = source.sentenceKey
                return try? context.fetch(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate { $0.sentenceKey == sentenceKey })).first
            }
            let example = examples.first { scopeBookID == nil || $0.bookID == scopeBookID } ?? examples.first
            let state = FSRSRows.row(kind: FSRSRows.grammar, key: key, in: context)
            return ReviewCardContext(id: id, subject: .grammar(point, example, state?.updatedAt), encounter: nil,
                status: state == nil ? .new : .learning, bookID: example?.bookID)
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
        case let .grammar(_, example, _):
            guard let example, let bookID = example.bookID, shelfIDs.contains(bookID),
                  example.locatorJSON != nil || example.pageIndex != nil else { return nil }
            return LearningReaderRequest(bookID: bookID, locatorJSON: example.locatorJSON, pageIndex: example.pageIndex,
                                         region: LearningRegion.decode(example.regionJSON))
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

/// A manual group uses the same card and grade path as the daily queue, without the daily due cutoff.
struct ReviewPickerView: View {
    @Environment(\.phoneDockInset) private var dockInset
    @Environment(\.modelContext) private var context
    @Query(sort: \BookRecord.title) private var shelf: [BookRecord]
    @State private var rows: [Pick] = []
    @State private var book = ""
    @State private var kind = ""
    @State private var filter = "all"
    @State private var chosen = Set<UUID>()
    @State private var failed = false

    struct Pick: Identifiable {
        let entry: LearningStore.SessionEntry
        let name: String
        let books: Set<String>
        let due: Bool
        let learning: Bool
        var id: UUID { entry.id }
    }
    private var visible: [Pick] {
        rows.filter {
            LearningLoop.matches(book: book, books: $0.books, kind: $0.entry.kind.rawValue, want: kind,
                                 filter: filter, due: $0.due, learning: $0.learning)
        }
    }
    var body: some View {
        let options = visible
        let selected = chosen.isEmpty ? options : rows.filter { chosen.contains($0.id) }
        return List {
            VStack(alignment: .leading, spacing: 10) {
                Picker("按书", selection: $book) {
                    Text("全部书籍").tag("")
                    ForEach(shelf) { Text($0.title).tag($0.id.uuidString) }
                }
                .pickerStyle(.menu)
                .menuIndicator(.visible)
                Picker("内容", selection: $kind) {
                    Text("全部").tag("")
                    Text("词").tag("word")
                    Text("句子").tag("sentence")
                    Text("语法").tag("grammar")
                }.pickerStyle(.segmented)
                Picker("进度", selection: $filter) {
                    Text("到期").tag("due")
                    Text("学习中").tag("learning")
                    Text("全部").tag("all")
                }.pickerStyle(.segmented)
                Text("可跨筛选勾选。不勾时复习当前筛选的全部卡片。")
                    .font(.footnote).foregroundStyle(JerreaderTheme.secondaryText)
            }
            .padding(12).background(StorePanel()).padding(.vertical, 12)
            .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
            .listRowSeparator(.hidden).listRowBackground(Color.clear)
            Section {
                if failed || options.isEmpty {
                    Group {
                        if failed { Text("未能载入复习内容。").foregroundStyle(JerreaderTheme.vermilion) }
                        else { Text("这个范围内还没有卡片。") }
                    }
                    .listRowInsets(EdgeInsets(top: 12, leading: 28, bottom: 12, trailing: 28))
                    .listRowBackground(StoreGroupPanel(top: true, bottom: true, paper: true).padding(.horizontal, 16))
                    .listRowSeparator(.hidden)
                }
                ForEach(options) { row in
                    Button {
                        if !chosen.insert(row.id).inserted { chosen.remove(row.id) }
                    } label: {
                        HStack {
                            Image(systemName: chosen.contains(row.id) ? "checkmark.circle.fill" : "circle")
                            Text(row.name).foregroundStyle(JerreaderTheme.text).lineLimit(3)
                            Spacer()
                            if row.due { Text("到期").font(.caption) }
                        }
                        .contentShape(Rectangle())
                    }.buttonStyle(.plain)
                    .listRowInsets(EdgeInsets(top: 10, leading: 28, bottom: 10, trailing: 28))
                    .listRowBackground(StoreGroupPanel(top: row.id == options.first?.id,
                                                       bottom: row.id == options.last?.id,
                                                       paper: true).padding(.horizontal, 16))
                    .listRowSeparator(row.id == options.last?.id ? .hidden : .visible, edges: .bottom)
                }
            }
            .listSectionSeparator(.hidden)
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(JerreaderCanvasBackground())
        .navigationTitle("自己选")
        .safeAreaInset(edge: .bottom) {
            HStack {
                if !chosen.isEmpty { Button("清空勾选") { chosen.removeAll() } }
                NavigationLink {
                    ReviewSessionView(mode: .mixed, bookID: UUID(uuidString: book), showsIntro: false, selection: selected.prefix(LearningLoop.batchSize(selected.count)).map(\.entry))
                } label: {
                    Text(selected.count > LearningLoop.batchSize(selected.count) ? "先复习前 50 张" : "开始复习 · \(selected.count) 张")
                        .frame(maxWidth: .infinity)
                }
                    .buttonStyle(LearningActionStyle(kind: .filled)).disabled(selected.isEmpty)
                    .accessibilityIdentifier("review-manual-start")
            }.padding(.horizontal, 16).padding(.vertical, 12)
                .frame(maxWidth: .infinity).background(.regularMaterial)
                // Pushed destinations lay out this inset above the home indicator,
                // inside the tab's reserved space. Keep the action above the dock.
                .padding(.bottom, dockInset)
        }
        .onAppear { load() }
    }

    private func load() {
        do {
            let now = Date()
            let encounters = Dictionary(grouping: try context.fetch(FetchDescriptor<WordEncounterRecord>()), by: \.lookupKey)
            var result: [Pick] = []
            for word in try context.fetch(FetchDescriptor<WordLookupRecord>()) where word.isFavorite && !word.lookupKey.hasPrefix("demo|") {
                let state = LearningStore.state(of: word)
                guard state.isInQueue else { continue }
                var books = Set((encounters[word.lookupKey] ?? []).compactMap { $0.bookID?.uuidString })
                if let book = word.sourceBookID { books.insert(book.uuidString) }
                result.append(Pick(entry: .init(kind: .word, id: word.id), name: word.displayTerm, books: books,
                                   due: state.isDue(at: now), learning: VocabularyStatus.of(state) == .learning))
            }
            for row in try context.fetch(FetchDescriptor<TranslationFavoriteRecord>()) where !row.favoriteKey.hasPrefix("demo|") {
                let state = LearningStore.state(of: row)
                guard state.isInQueue else { continue }
                result.append(Pick(entry: .init(kind: .sentence, id: row.id), name: row.sourceText,
                    books: Set([row.bookID?.uuidString].compactMap { $0 }), due: state.isDue(at: now),
                    learning: VocabularyStatus.of(state) == .learning))
            }
            let sources = Dictionary(grouping: try context.fetch(FetchDescriptor<LearningItemSourceRecord>()), by: \.itemKey)
            let byKey = Dictionary(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).map { ($0.sentenceKey, $0) },
                                   uniquingKeysWith: { first, _ in first })
            let schedules = Dictionary(try context.fetch(FetchDescriptor<FSRSStateRecord>()).filter { $0.itemKind == "grammar" }
                .map { ($0.itemKey, $0) }, uniquingKeysWith: { first, _ in first })
            for point in try context.fetch(FetchDescriptor<LearningItemRecord>()) where
                point.kind == "grammar" && point.status == "accepted" && !point.itemKey.hasPrefix("demo|") {
                let books = Set((sources[point.itemKey] ?? []).compactMap { byKey[$0.sentenceKey]?.bookID?.uuidString })
                let schedule = schedules[point.itemKey]
                result.append(Pick(entry: .init(kind: .grammar, id: point.id), name: point.canonical, books: books,
                    due: (schedule?.dueAt ?? .distantFuture) <= now, learning: schedule != nil && schedule?.state != "review"))
            }
            rows = result.sorted { $0.due != $1.due ? $0.due : $0.name.localizedCompare($1.name) == .orderedAscending }
            chosen.formIntersection(rows.map(\.id))
            failed = false
        } catch { failed = true }
    }
}

struct ForecastButtons: View {
    let forecast: ReviewForecast
    let pick: (ReviewGrade) -> Void
    @ScaledMetric(relativeTo: .subheadline) private var height: CGFloat = 58

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) { buttons }
            VStack(spacing: 8) { buttons }
        }
    }

    private var buttons: some View {
        ForEach(ReviewGrade.allCases, id: \.rawValue) { grade in
            let delay = forecast.label(FSRSRows.grade(grade))
            Button { pick(grade) } label: {
                VStack(spacing: 2) {
                    Text(grade.title)
                    Text(delay).font(.caption)
                }
                .lineLimit(nil).fixedSize(horizontal: false, vertical: true)
                .padding(.vertical, 6)
            }
            .buttonStyle(JerreaderTintedButtonStyle(height: height, fullWidth: true, tint: tint(grade)))
            .accessibilityLabel(grade.title)
            .accessibilityValue(delay)
        }
    }

    private func tint(_ grade: ReviewGrade) -> Color {
        switch grade {
        case .unknown: return JerreaderTheme.vermilion
        case .fuzzy: return JerreaderTheme.gold
        case .known: return JerreaderTheme.jade
        }
    }
}
