import SwiftUI
import SwiftData
import UIKit

/// Shared layout for the five learning tools: page margins of 20, paper
/// cards, bounded reading width, lazy rows, on the canvas with its wash.
struct LearningPage<Content: View>: View {
    @Environment(\.phoneDockInset) private var dockInset
    var embedded = false
    var lazyRows = true
    @ViewBuilder var content: Content

    @ViewBuilder private var rows: some View {
        if lazyRows {
            LazyVStack(alignment: .leading, spacing: JerreaderSpacing.md) { content }
        } else {
            VStack(alignment: .leading, spacing: JerreaderSpacing.md) { content }
        }
    }

    var body: some View {
        ScrollView {
            rows
                .padding(.horizontal, JerreaderTheme.pagePadding)
                .padding(.top, JerreaderSpacing.md)
                // The scroll view gets the system inset. Reserve the rest of
                // the floating dock and 25 pt of clearance inside the content.
                .padding(.bottom, dockInset + JerreaderSpacing.xl + 1)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
        }
        .background { if !embedded { JerreaderCanvasBackground() } }
        .scrollDismissesKeyboard(.interactively)
        .navigationBarTitleDisplayMode(.inline)
        .buttonStyle(LearningActionStyle())
    }
}

/// A paper card: radius 20, inner padding 16, e1 in light mode and a 1pt
/// edge in dark mode.
struct LearningCard<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.sm) { content }
            .frame(maxWidth: .infinity, alignment: .leading)
            .jerreaderPaperCard(padding: JerreaderSpacing.md, radius: JerreaderRadius.card)
    }
}

struct LearningHint: View {
    let text: String
    var body: some View {
        Text(text)
            .font(.subheadline)
            .foregroundStyle(JerreaderTheme.text)
            .fixedSize(horizontal: false, vertical: true)
    }
}

struct LearningActions<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: JerreaderSpacing.xs) { content }.fixedSize(horizontal: true, vertical: false)
            VStack(alignment: .leading, spacing: JerreaderSpacing.xs) { content }
        }
    }
}

/// Match the shared controls while preserving destructive roles.
struct LearningActionStyle: ButtonStyle {
    enum Kind { case plain, filled, tinted }
    var kind: Kind = .plain
    var horizontalInset: CGFloat = 18
    var minHeight: CGFloat = 44
    var appearance = StoreAppearance()
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        let destructive = configuration.role == .destructive
        let tint = destructive ? JerreaderTheme.vermilion : JerreaderTheme.accent
        let pressed = configuration.isPressed
        let ink: Color = switch kind {
        case .filled: destructive ? JerreaderTheme.onPrimaryAction : appearance.palette.buttonText.storeColor
        case .tinted: destructive ? tint : JerreaderTheme.text
        case .plain: tint
        }
        return configuration.label
            .font(font)
            .foregroundStyle(ink)
            .padding(.horizontal, kind == .plain ? 0 : horizontalInset)
            .padding(.vertical, 8)
            .frame(minHeight: minHeight)
            .background {
                switch kind {
                case .filled:
                    if destructive { Capsule().fill(tint) }
                    else { StoreButtonFill() }
                case .tinted:
                    if destructive { Capsule().fill(tint.opacity(0.12)) }
                    else { StorePanel(kind: .secondary) }
                case .plain:
                    Color.clear
                }
            }
            .contentShape(Rectangle())
            .scaleEffect(kind != .plain && pressed ? 0.97 : 1)
            .opacity(enabled ? (kind == .plain && pressed ? 0.6 : 1) : 0.45)
            .animation(
                reduceMotion ? nil : (pressed ? JerreaderMotion.press : JerreaderMotion.release),
                value: pressed
            )
    }

    private var font: Font {
        switch kind {
        case .filled: return .headline
        case .tinted: return .subheadline.weight(.semibold)
        case .plain: return .body
        }
    }
}

/// A text field on mutedSurface, radius 14, optionally with a leading icon
/// (a magnifying glass for a search field).
struct LearningTextField: View {
    let title: String
    @Binding var text: String
    var systemImage: String?
    var body: some View {
        TextField(title, text: $text)
            .font(.body).textInputAutocapitalization(.never).autocorrectionDisabled()
            .padding(.leading, systemImage == nil ? 14 : 38)
            .padding(.trailing, 14)
            .padding(.vertical, 10).frame(minHeight: 44)
            .background(alignment: .leading) {
                if let systemImage {
                    JerreaderSymbol(name: systemImage, size: 16)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                        .padding(.leading, 14)
                }
            }
            .background(JerreaderTheme.mutedSurface, in: RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous))
            .accessibilityLabel(title)
    }
}

#if DEBUG
/// The learning UI-test seed (SPEC §5): a book and a comic; one word each in
/// 新词 / 学习中 / 熟悉 / 已掌握 / 已忽略 (the new ones: a sound effect on a
/// comic page with its crop, and a word met twice in the book); a book source
/// and a comic source with a crop image; a favorite sentence of each; one
/// grammar note; and a word only in the lookup history.
@MainActor
enum LearningUIFixture {
    static let bookTitle = "中日阅读练习"
    static let comicTitle = "漫画练习"

    /// The UI test owns the recording. The app receives just the rows and the recorded response.
    static func replay(_ input: String, in context: ModelContext) async throws {
        if input == "source-write" || input == "source-read" {
            guard let name = ProcessInfo.processInfo.environment["JERREADER_QUIZ_STORE"], UUID(uuidString: name) != nil
            else { throw CocoaError(.fileReadCorruptFile) }
            let terms = ["青空", "朝日", "月見", "夜空"]
            let options = LibraryBackupOptions(scopes: [.learning])
            if input == "source-write" {
                let schema = Schema(versionedSchema: JerreaderSchemaV7.self)
                let source = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
                let start = Date(timeIntervalSince1970: 1_780_000_000)
                for term in terms {
                    let word = WordExplanation(surfaceForm: term, lemma: nil, reading: nil, language: .japanese,
                        partOfSpeech: nil, definitions: ["测试"], usageNote: nil, sentenceContext: nil)
                    source.mainContext.insert(WordLookupRecord(explanation: word, createdAt: start,
                                                             lastLookedUpAt: start, isFavorite: true))
                }
                try source.mainContext.save()
                let a = try LibraryBackupService.snapshot(context: source.mainContext, options: options).records
                var b = a
                for i in b.words.indices {
                    b.words[i].id = UUID()
                    b.words[i].createdAt = start.addingTimeInterval(100)
                    b.words[i].lastLookedUpAt = start.addingTimeInterval(109)
                    b.words[i].lookupCount = 10
                }
                _ = try LibraryBackupService.merge(records: b, scopes: [.learning], into: source.mainContext)
                try source.mainContext.save()
                let joined = try LibraryBackupService.snapshot(context: source.mainContext, options: options).records
                var target = BackupRecords()
                target.words = a.words.filter { $0.surfaceForm == "朝日" }
                for var part in b.words where ["月見", "夜空"].contains(part.surfaceForm) {
                    if part.surfaceForm == "月見" { part.lookupCount = 1; part.lastLookedUpAt = part.createdAt }
                    target.words.append(part)
                }
                for records in [target, joined, joined] {
                    _ = try LibraryBackupService.merge(records: records, scopes: [.learning], into: context)
                    try context.save()
                }
            }
            // On relaunch the first operation is a read of the existing persistent store.
            let rows = try LibraryBackupService.snapshot(context: context, options: options).records.words
            guard rows.count == 4, Set(rows.map(\.surfaceForm)) == Set(terms),
                  rows.allSatisfy({ $0.lookupCount == 11 && $0.lookupParts?.count == 1 })
            else { throw CocoaError(.fileReadCorruptFile) }
            return
        }
        if input == "lookup" {
            // Verify the persisted grade before using the same dictionary and relookup services as the reader.
            let favorites = try context.fetch(FetchDescriptor<WordLookupRecord>()).filter(\.isFavorite)
            guard favorites.count == 1, let word = favorites.first, word.lemma == "任せる",
                  !LearningStore.state(of: word).answers.isEmpty, LearningStore.dueWordCount(in: context) == 0,
                  let hit = await QuizReviewCandidate.lookup("任せて", language: .japanese, source: word.sentenceContext ?? "") else {
                throw CocoaError(.fileReadCorruptFile)
            }
            let previous = Date().addingTimeInterval(-86_400)
            let record = try WordLookupStore.record(hit, sourceBookID: word.sourceBookID, sourceBookTitle: word.sourceBookTitle, in: context)
            guard record.id == word.id, LearningStore.applyRelookup(to: record, previousLookupAt: previous, in: context),
                  LearningStore.dueWordCount(in: context) == 1 else { throw CocoaError(.fileReadCorruptFile) }
            return
        }
        struct Recording: Decodable {
            struct Row: Decodable { let source: String; let translation: String }
            let rows: [Row]
            let raw: String
            let accepted: [Int]
        }
        let recording = try JSONDecoder().decode(Recording.self, from: Data(input.utf8))
        let now = Date()
        let book = BookRecord(title: bookTitle, author: "Jerreader", language: "ja",
            localFileName: "replay.epub", fileFingerprint: "replay", lastOpenedAt: now)
        context.insert(book)
        for (index, item) in recording.rows.enumerated() {
            let date = now.addingTimeInterval(-Double(index))
            let cache = TranslationCacheRecord(cacheKey: "replay-\(index)", sourceText: item.source, translatedText: item.translation,
                sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "offline", providerVersion: "1")
            cache.lastAccessedAt = date
            context.insert(cache)
            ReadSentenceStore.record(ReadSentenceInput(bookID: book.id, bookTitle: bookTitle, sourceText: item.source,
                translatedText: item.translation, sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "offline",
                locatorJSON: #"{"href":"fixture-chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.4}}"#, date: date), in: context)
        }
        try context.save()
        let raw = recording.raw
        let mock = MockLearningAI { $0.system == QuizAuthorPrompt.audit ? nil : raw }
        let worker = QuizPrepareTaskHandler(context: context, ai: mock)
        let queue = LearningTaskQueue(context: context, onWiFi: { false })
        let payload = #"{"count":10,"prepared":true,"scope":{"type":"word_meaning"}}"#
        let task = queue.enqueue(kind: .quizPrepare, dedupeKey: "offline", payloadJson: payload, auto: false)
        _ = await queue.runNext { try await worker.handle($0) }
        guard task?.state == "succeeded",
              try context.fetchCount(FetchDescriptor<QuizQuestionRecord>()) == recording.accepted.count else {
            throw CocoaError(.fileReadCorruptFile)
        }
    }

    static func seed(_ context: ModelContext) throws {
        let longCards = ProcessInfo.processInfo.arguments.contains("--jerreader-long-review")
        let now = Date()
        let day: TimeInterval = 86_400
        let book = BookRecord(title: bookTitle, author: "Jerreader", language: "ja",
            localFileName: "ui-fixture-not-a-publication.epub", fileFingerprint: "ui-fixture",
            lastOpenedAt: now.addingTimeInterval(-600), lastReadProgress: 0.42)
        book.activityData = try JSONEncoder().encode(ReadingActivity(days: [ReadingActivity.key(now): ReadingDay(seconds: 1200, queries: 4)]))
        let comic = BookRecord(title: comicTitle, author: "Jerreader", language: "ja",
            sourceFormat: BookFormat.comic.rawValue, localFileName: "ui-fixture-comic.cbz",
            fileFingerprint: "ui-fixture-comic", lastOpenedAt: now.addingTimeInterval(-7_200), lastReadProgress: 0.15)
        context.insert(book)
        context.insert(comic)
        if ProcessInfo.processInfo.arguments.contains("--jerreader-store-many") {
            let titles = ["银河铁道之夜", "山月记", "坊っちゃん", "风之又三郎", "雪国", "浮云",
                          "草枕", "竹取物语", "故乡", "月光下", "海边来信", "林间手记", "旅途", "夜行", "春天的河流"]
            if ProcessInfo.processInfo.arguments.contains("--jerreader-store-comics") {
                let comics = ["夏日信箱", "风的颜色", "夜班列车", "海边小镇", "山间邮局", "雪国日记", "月光船", "雨后"]
                for (i, title) in comics.enumerated() {
                    context.insert(BookRecord(title: title, author: "样书", language: "ja",
                        sourceFormat: BookFormat.comic.rawValue, localFileName: "fixture-\(i).cbz",
                        fileFingerprint: "comic-\(i)", importedAt: now.addingTimeInterval(-86_400 - Double(i + 1))))
                }
            }
            let count = ProcessInfo.processInfo.arguments.contains("--jerreader-store-300") ? 299 : titles.count
            for i in 0..<count {
                let title = i < titles.count ? titles[i] : titles[i % titles.count] + " · " + String(i + 1)
                let author = ProcessInfo.processInfo.arguments.contains("--jerreader-search-rows") ? "Jerreader 样书" : "样书"
                context.insert(BookRecord(title: title, author: author, language: "ja",
                    localFileName: "fixture-\(i).epub", fileFingerprint: "shelf-\(i)",
                    importedAt: now.addingTimeInterval(-86_400 - Double(i + 1))))
            }
        }

        let bookLocator = "{\"href\":\"fixture-chapter.xhtml\",\"type\":\"application/xhtml+xml\",\"locations\":{\"progression\":0.4}}"
        let comicLocator = "{\"href\":\"page-3.jpg\",\"type\":\"image/jpeg\",\"locations\":{\"position\":3}}"
        let region = LearningRegion(x: 0.12, y: 0.30, w: 0.10, h: 0.25).jsonString

        if ProcessInfo.processInfo.arguments.contains("--jerreader-learning-locations") {
            for (volume, locator, isComic) in [(book, bookLocator, false), (comic, comicLocator, true)] {
                let text = "雨がやんだ。"
                let page = isComic ? 2 : nil
                let key = ReadSentenceRules.key(bookID: volume.id.uuidString, pageIndex: page, text: text)
                context.insert(ReadSentenceRecord(sentenceKey: key, bookID: volume.id, bookTitle: volume.title,
                    sourceKind: isComic ? "comic" : "book", sourceText: text, translatedText: "雨停了。",
                    sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "offline",
                    locatorJSON: locator, pageIndex: page, regionJSON: isComic ? region : nil))
                if !isComic {
                    let name = "〜がやむ"
                    let itemKey = LearningItemRules.itemKey(kind: "grammar", language: "ja", canonical: name)
                    let item = LearningItemRecord(itemKey: itemKey, kind: "grammar", language: "ja", canonical: name)
                    item.meaning = "雨等自然现象停止"
                    context.insert(item)
                    context.insert(LearningItemSourceRecord(itemKey: itemKey, sentenceKey: key, fragment: "やんだ"))
                }
            }
        }

        func word(
            _ surface: String, reading: String, meaning: String, sentence: String?, review: WordReviewState?,
            favorite: Bool = true, history: Bool = true
        ) throws -> WordLookupRecord {
            let record = WordLookupRecord(
                explanation: WordExplanation(surfaceForm: surface, lemma: surface, reading: reading,
                    language: .japanese, partOfSpeech: nil, definitions: ProcessInfo.processInfo.environment["JERREADER_REVIEW_STRESS"] == "word" ?
                        (1...6).map { "第" + String($0) + "义。用餐，引申为依靠某种工作维持生活。たとえば小説を書いて食べる。另一个例句是「この町ではみんな農業で食べている」。这里指靠务农谋生。" } :
                        longCards && surface == "食べる" ? [
                        "吃，进食。朝ご飯を食べる，吃早饭。", "品尝，尝一尝刚端上来的菜肴。", "用餐，和朋友一起在车站附近的小店吃饭。",
                        "靠某种工作维持生活。小説を書いて食べる。", "消耗，耗费时间、金钱等资源。", "日常口语里也用于说吃点心或吃水果。"
                    ] : [meaning], usageNote: nil, sentenceContext: sentence),
                sourceBookID: book.id, sourceBookTitle: book.title, isFavorite: favorite, isInHistory: history)
            if let review { record.reviewData = try JSONEncoder().encode(review) }
            context.insert(record)
            return record
        }
        func encounter(
            _ word: WordLookupRecord, in source: BookRecord, sentence: String, surface: String,
            translation: String? = nil, locator: String?, page: Int? = nil, region: String? = nil,
            crop: String? = nil, sound: Bool = false, firstSeen: Date, seen: Int = 1
        ) {
            let key = WordEncounterRules.key(
                lookupKey: word.lookupKey, bookID: source.id.uuidString, pageIndex: page, sentence: sentence)
            let record = WordEncounterRecord(
                encounterKey: key, lookupKey: word.lookupKey, bookID: source.id, bookTitle: source.title,
                sourceKind: source.format == .comic ? .comic : .book, isSoundEffect: sound, sentence: sentence,
                surface: surface, translation: translation, locatorJSON: locator, pageIndex: page,
                regionJSON: region, cropFileName: crop, at: firstSeen)
            record.seenCount = seen
            context.insert(record)
        }

        if let exercise = ProcessInfo.processInfo.environment["JERREADER_REVIEW_STRESS"],
           ["word", "line", "comic"].contains(exercise) {
            let crop = exercise == "comic" ? try makeCrop("ドキドキ", tall: true) : nil
            let text = String(repeating: "朝の駅で電車を待ちながら、毎日少しずつ日本語の本を読む。", count: 4)
            for index in 1...20 {
                if exercise == "line" {
                    context.insert(TranslationFavoriteRecord(favoriteKey: "stress-\(index)", sourceText: text + String(index),
                        translatedText: String(repeating: "我每天等车时都会读一会儿书。", count: 18),
                        sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "UI fixture",
                        bookID: book.id, bookTitle: bookTitle, locatorJSON: bookLocator))
                } else if exercise == "comic" {
                    let term = "ドキドキ" + String(index)
                    let row = try word(term, reading: "どきどき", meaning: String(repeating: "扑通，扑通。", count: 31),
                                       sentence: term, review: nil)
                    row.sourceBookID = comic.id
                    row.sourceBookTitle = comic.title
                    encounter(row, in: comic, sentence: term, surface: term, translation: "（心跳声）",
                        locator: comicLocator, page: 2, region: region, crop: crop, sound: true, firstSeen: now)
                } else {
                    _ = try word("食べる" + String(index), reading: "たべる", meaning: "吃", sentence: text, review: nil)
                }
            }
            try context.save()
            return
        }

        // 学习中, due today: answered once two days ago.
        let eat = try word("食べる", reading: "たべる", meaning: "吃", sentence: "毎朝、ご飯を食べる。",
            review: WordReviewState(step: 1, dueAt: now.addingTimeInterval(-day),
                answers: [ReviewAnswer(at: now.addingTimeInterval(-2 * day), known: true, bookID: book.id)]))
        encounter(eat, in: book, sentence: "毎朝、ご飯を食べる。", surface: "食べる", translation: "每天早上吃饭。",
            locator: bookLocator, firstSeen: now.addingTimeInterval(-3 * day))
        // 新词: met twice in the book.
        let hesitate = try word("躊躇う", reading: "ためらう", meaning: "犹豫；踌躇", sentence: nil, review: nil)
        encounter(hesitate, in: book, sentence: "彼は躊躇うことなく扉を開けた。", surface: "躊躇う", translation: "他毫不犹豫地打开了门。",
            locator: bookLocator, firstSeen: now.addingTimeInterval(-5 * day), seen: 2)
        encounter(hesitate, in: book, sentence: "躊躇わず走り出した。", surface: "躊躇わ", translation: "毫不犹豫地跑了出去。",
            locator: bookLocator, firstSeen: now.addingTimeInterval(-3_600))
        // 熟悉
        let quiet = try word("静か", reading: "しずか", meaning: "安静", sentence: "静かな夜だった。",
            review: WordReviewState(step: 2, dueAt: now.addingTimeInterval(5 * day),
                answers: [ReviewAnswer(at: now.addingTimeInterval(-day), known: true, bookID: book.id)]))
        encounter(quiet, in: book, sentence: "静かな夜だった。", surface: "静か", locator: bookLocator,
            firstSeen: now.addingTimeInterval(-4 * day))
        // 已掌握
        let school = try word("学校", reading: "がっこう", meaning: "学校", sentence: "学校へ行く。",
            review: WordReviewState(step: 4, dueAt: now.addingTimeInterval(20 * day),
                answers: [ReviewAnswer(at: now.addingTimeInterval(-10 * day), known: true, bookID: book.id)]))
        encounter(school, in: book, sentence: "学校へ行く。", surface: "学校", locator: bookLocator,
            firstSeen: now.addingTimeInterval(-10 * day))
        // 已忽略
        let cat = try word("猫", reading: "ねこ", meaning: "猫", sentence: "猫がいる。", review: {
            var state = WordReviewState(); state.mark = WordReviewState.markIgnored; return state
        }())
        encounter(cat, in: book, sentence: "猫がいる。", surface: "猫", locator: bookLocator,
            firstSeen: now.addingTimeInterval(-6 * day))
        // 新词: a sound effect on a comic page, with its crop.
        let heartbeat = try word("ドキドキ", reading: "どきどき", meaning: "（心）扑通扑通跳", sentence: "ドキドキ", review: nil)
        heartbeat.sourceBookID = comic.id
        heartbeat.sourceBookTitle = comic.title
        let heartbeatCrop = try makeCrop("ドキドキ")
        encounter(heartbeat, in: comic, sentence: "ドキドキ", surface: "ドキドキ", translation: "（心跳声）",
            locator: comicLocator, page: 2, region: region, crop: heartbeatCrop, sound: true,
            firstSeen: now.addingTimeInterval(-2 * day))
        // Only in the lookup history.
        _ = try word("図書館", reading: "としょかん", meaning: "图书馆", sentence: nil, review: nil, favorite: false)

        let sentence = TranslationFavoriteRecord(favoriteKey: "ui-sentence", sourceText: longCards ?
            String(repeating: "朝の駅で電車を待ちながら、毎日少しずつ日本語の本を読む。", count: 4) : "毎日、日本語の本を読む。",
            translatedText: "每天读日语书。", sourceLanguage: .japanese, targetLanguage: .simplifiedChinese,
            providerIdentifier: "UI fixture", bookID: book.id, bookTitle: book.title, locatorJSON: bookLocator)
        sentence.practiceData = try JSONEncoder().encode(SentencePractice(answer: "読む", prompt: "毎日、日本語の本を［____］。"))
        if ProcessInfo.processInfo.arguments.contains("--jerreader-learning-locations") {
            sentence.sourceText = "駅を出た。\n橋を渡った。\n森を抜けた。\n丘を登った。\nやっと海が見えた。"
            sentence.translatedText = "出站过桥，穿过树林，爬上山坡，终于看见了海。"
            sentence.practiceData = nil
            hesitate.aiAnalysis = "动词原形在这里表示犹豫。"
            hesitate.sentenceContext = "決断を躊躇う。"
            hesitate.examplesData = try JSONEncoder().encode([WordExample(sourceText: "彼は一瞬躊躇った。", translatedText: "他犹豫了一下。")])
        }
        context.insert(sentence)
        let line = TranslationFavoriteRecord(favoriteKey: "ui-comic-line", sourceText: "胸が高鳴る…！",
            translatedText: "心怦怦直跳……！", sourceLanguage: .japanese, targetLanguage: .simplifiedChinese,
            providerIdentifier: "UI fixture", bookID: comic.id, bookTitle: comic.title, locatorJSON: comicLocator,
            createdAt: now.addingTimeInterval(-60), updatedAt: now.addingTimeInterval(-60))
        line.sourceKindRawValue = LearningSourceKind.comic.rawValue
        line.pageIndex = 2
        line.regionJSON = region
        line.cropFileName = try makeCrop("胸が高鳴る…！")
        context.insert(line)
        context.insert(GrammarNoteRecord(GrammarNoteDraft(title: "〜ながら：同时进行的动作", sentence: "音楽を聞きながら、本を読む。",
            explanation: "动词ます形去掉ます后接「ながら」，表示同一个人同时进行两个动作，重点通常在后面的动作。",
            language: "ja", tags: "同时进行，接续", bookID: book.id, bookTitle: book.title, locatorJSON: bookLocator)))
        try context.save()
    }

    /// A comic balloon drawn as a JPEG in the learning media folder.
    private static func makeCrop(_ text: String, tall: Bool = false) throws -> String {
        let size = CGSize(width: 320, height: tall ? 360 : 180)
        let image = UIGraphicsImageRenderer(size: size).image { renderer in
            UIColor(white: 0.93, alpha: 1).setFill()
            renderer.fill(CGRect(origin: .zero, size: size))
            if tall { renderer.cgContext.translateBy(x: 0, y: 90) }
            UIColor.white.setFill()
            UIColor.black.setStroke()
            let bubble = UIBezierPath(ovalIn: CGRect(x: 30, y: 24, width: 260, height: 132))
            bubble.lineWidth = 3
            bubble.fill()
            bubble.stroke()
            let paragraph = NSMutableParagraphStyle()
            paragraph.alignment = .center
            (text as NSString).draw(
                in: CGRect(x: 40, y: 70, width: 240, height: 50),
                withAttributes: [.font: UIFont.boldSystemFont(ofSize: 26), .foregroundColor: UIColor.black, .paragraphStyle: paragraph]
            )
        }
        guard let data = image.jpegData(compressionQuality: 0.8) else { throw CocoaError(.fileWriteUnknown) }
        return try LearningMediaStore.shared.write(data)
    }
}
#endif
