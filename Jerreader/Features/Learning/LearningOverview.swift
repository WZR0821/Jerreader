import Foundation
import SwiftData
import SwiftUI

// 2.7.0 学习页（今天｜词句本｜练习｜翻译）背后的数据整理。
// 纯规则（可单测）在前，读 SwiftData 的构造器在后。

extension Notification.Name {
    /// Posted after a learning screen changed what 今天 and 词句本 count
    /// (a review answer, a mark, a collected word, a deleted source).
    static let learningDataChanged = Notification.Name("Jerreader.learningDataChanged")
}

@MainActor
enum LearningChange {
    static func post() {
        NotificationCenter.default.post(name: .learningDataChanged, object: nil)
    }
}

/// The colours of a vocabulary status (SPEC §2.2): 已掌握 jade, 学习中 the
/// accent, 熟悉 amber, 新词 ink, 已忽略 grey.
extension VocabularyStatus {
    var tint: Color {
        switch self {
        case .known: return JerreaderTheme.jade
        case .learning: return JerreaderTheme.accent
        case .familiar: return JerreaderTheme.gold
        case .new: return JerreaderTheme.text.opacity(0.62)
        case .ignored: return JerreaderTheme.secondaryText.opacity(0.7)
        }
    }

    /// The four states of the status bar, in its order.
    static let barOrder: [VocabularyStatus] = [.new, .learning, .familiar, .known]
}

// MARK: - 今天

/// What 今天's review card says (SPEC §7.2): the ring is reviewed ÷ (reviewed
/// + due + new still allowed today), the small line 到期 X · 新 Y, and one
/// button that is greyed out at 0.
struct LearningTodaySummary: Equatable, Sendable {
    var reviewed = 0
    var due = 0
    var new = 0
    var sessionCount = 0
    var relearning = 0

    init() {}

    init(counts: LearningStore.TodayCounts, sessionCount: Int) {
        reviewed = counts.reviewedToday
        relearning = counts.relearningToday
        due = counts.dueWords + counts.dueSentences
        new = counts.newWords + counts.newSentences
        self.sessionCount = sessionCount
    }

    var total: Int { LearningSessionRules.total(reviewed, due, new, relearning) }

    var fraction: Double {
        total > 0 ? min(Double(reviewed) / Double(total), 1) : 0
    }

    var hasWork: Bool { sessionCount > 0 }

    var buttonTitle: String {
        hasWork ? "开始复习 · \(sessionCount)" : "今天的做完了"
    }

    var detail: String { "到期 \(due) · 新 \(new)" }
}

/// 最近收下 (SPEC §7.2).
enum LearningRecentRules {
    /// "查过多次、还没收": looked up at two or more different places in the
    /// last 7 days.
    static let repeatedWindowDays = 7
    static let repeatedMinimumPlaces = 2

    struct Sighting: Equatable, Sendable {
        var lookupKey: String
        var lastSeenAt: Date
    }

    /// The keys met at `repeatedMinimumPlaces` or more places (one sighting
    /// per place) in the window, the most places first, then by key.
    static func repeatedKeys(_ sightings: [Sighting], now: Date, calendar: Calendar = .current) -> [String] {
        guard let from = calendar.date(byAdding: .day, value: -repeatedWindowDays, to: now) else { return [] }
        var counts: [String: Int] = [:]
        for sighting in sightings where sighting.lastSeenAt >= from && sighting.lastSeenAt <= now.addingTimeInterval(60) {
            counts[sighting.lookupKey, default: 0] += 1
        }
        return counts.filter { $0.value >= repeatedMinimumPlaces }
            .sorted { $0.value == $1.value ? $0.key < $1.key : $0.value > $1.value }
            .map(\.key)
    }

    struct Candidate: Equatable, Sendable {
        var id: UUID
        /// When the word came into the notebook, as far as it is known: the
        /// later of its first and its last lookup.
        var stamp: Date
        var isNew: Bool
    }

    /// The words collected after the last review: never answered, stamped
    /// after `lastReviewAt` (nil: every new word), the latest first.
    static func newlyCollected(_ candidates: [Candidate], lastReviewAt: Date?) -> [Candidate] {
        candidates
            .filter { $0.isNew && $0.stamp > (lastReviewAt ?? .distantPast) }
            .sorted { $0.stamp == $1.stamp ? $0.id.uuidString > $1.id.uuidString : $0.stamp > $1.stamp }
    }
}

struct LearningWordTag: Identifiable, Equatable {
    var id: UUID
    var lookupKey: String
    var text: String
}

struct ReadingBookRow: Identifiable {
    let book: BookRecord
    var due: Int
    var total: Int
    /// 练这本 has a card to show.
    var canPractice: Bool

    var id: UUID { book.id }
}

struct LearningOverview {
    var firstCard = ""
    var firstBook = ""
    var summary = LearningTodaySummary()
    var books: [ReadingBookRow] = []
    /// 新收 N: words and favorite sentences collected since the last review.
    var newlyCollectedCount = 0
    var newTags: [LearningWordTag] = []
    var repeatedCount = 0
    var repeatedTags: [LearningWordTag] = []
    var notebookWordCount = 0
    var notebookSentenceCount = 0
    var knownWordCount = 0
    /// Nothing collected at all: 今天 shows its guide card.
    var isEmpty = true
}

@MainActor
enum LearningOverviewBuilder {
    static let maxBooks = 3
    static let maxTags = 6

    static func build(in context: ModelContext, now: Date = Date(), calendar: Calendar = .current) -> LearningOverview {
        var overview = LearningOverview()
        let counts = LearningStore.todayCounts(at: now, calendar: calendar, in: context)
        let session = LearningStore.reviewSession(at: now, calendar: calendar, in: context)
        overview.summary = LearningTodaySummary(counts: counts, sessionCount: session.count)

        let words = ((try? context.fetch(FetchDescriptor<WordLookupRecord>())) ?? []).filter { !$0.lookupKey.hasPrefix("demo|") }
        let favorites = words.filter(\.isFavorite)
        let sentences = (try? context.fetch(FetchDescriptor<TranslationFavoriteRecord>())) ?? []
        if let first = session.first {
            if let word = favorites.first(where: { $0.id == first.id }) {
                overview.firstCard = word.surfaceForm
                overview.firstBook = word.sourceBookTitle ?? ""
            } else if let line = sentences.first(where: { $0.id == first.id }) {
                overview.firstCard = line.sourceText
                overview.firstBook = line.bookTitle ?? ""
            }
        }
        overview.notebookWordCount = favorites.count
        overview.notebookSentenceCount = sentences.count
        overview.isEmpty = favorites.isEmpty && sentences.isEmpty
        var states: [UUID: WordReviewState] = [:]
        for word in favorites { states[word.id] = LearningStore.state(of: word) }
        overview.knownWordCount = favorites.filter {
            VocabularyStatus.of(states[$0.id] ?? WordReviewState()) == .known
        }.count

        // 在读: the books opened last.
        let books = ((try? context.fetch(FetchDescriptor<BookRecord>())) ?? [])
            .filter { $0.lastOpenedAt != nil }
            .sorted { ($0.lastOpenedAt ?? .distantPast) > ($1.lastOpenedAt ?? .distantPast) }
            .prefix(maxBooks)
        overview.books = books.map { book in
            let summary = LearningStore.bookSummary(bookID: book.id, at: now, in: context)
            let practice = !LearningStore.reviewSession(bookID: book.id, at: now, calendar: calendar, in: context).isEmpty
            return ReadingBookRow(book: book, due: summary.due, total: summary.total, canPractice: practice)
        }

        // 最近收下
        let answerTimes = states.values.compactMap { $0.history.last?.at }
            + sentences.compactMap { LearningStore.state(of: $0).history.last?.at }
        let lastReviewAt = answerTimes.max()
        let candidates = favorites.map { word -> LearningRecentRules.Candidate in
            let state = states[word.id] ?? WordReviewState()
            // A word marked known or ignored (or paused) was not "collected" for review.
            return LearningRecentRules.Candidate(
                id: word.id, stamp: max(word.createdAt, word.lastLookedUpAt), isNew: state.isNew && state.isInQueue
            )
        }
        let collected = LearningRecentRules.newlyCollected(candidates, lastReviewAt: lastReviewAt)
        let fresh = sentences.filter { $0.createdAt > (lastReviewAt ?? .distantPast) }.count
        overview.newlyCollectedCount = collected.count + fresh
        let byID = Dictionary(uniqueKeysWithValues: favorites.map { ($0.id, $0) })
        overview.newTags = collected.prefix(maxTags).compactMap { candidate in
            byID[candidate.id].map { LearningWordTag(id: $0.id, lookupKey: $0.lookupKey, text: $0.surfaceForm) }
        }

        let encounters = (try? context.fetch(FetchDescriptor<WordEncounterRecord>())) ?? []
        let notCollected = Dictionary(
            uniqueKeysWithValues: words.filter { !$0.isFavorite }.map { ($0.lookupKey, $0) }
        )
        let repeated = LearningRecentRules.repeatedKeys(
            encounters.filter { notCollected[$0.lookupKey] != nil }
                .map { LearningRecentRules.Sighting(lookupKey: $0.lookupKey, lastSeenAt: $0.lastSeenAt) },
            now: now, calendar: calendar
        )
        overview.repeatedCount = repeated.count
        overview.repeatedTags = repeated.prefix(maxTags).compactMap { key in
            notCollected[key].map { LearningWordTag(id: $0.id, lookupKey: $0.lookupKey, text: $0.surfaceForm) }
        }
        return overview
    }
}

// MARK: - 词句本

/// One word of 词语, with what the list, the filters and the shelf read.
struct NotebookWordItem: Identifiable, Equatable {
    var id: UUID
    var lookupKey: String
    var surface: String
    var reading: String?
    var definition: String
    var status: VocabularyStatus
    var isFavorite: Bool
    var isInHistory: Bool
    var lastLookedUpAt: Date
    var bookIDs: Set<UUID>
    var hasSoundEffect: Bool
    var bookCount: Int
    var seenTotal: Int
    /// The latest crop among its sources; the list branches on this, not on
    /// whether the source is a comic.
    var cropFileName: String?
    var isDue: Bool
    var activityAt: Date
    var haystack: String
    /// When it was last met in each book, for the shelf's order.
    var bookActivity: [UUID: Date] = [:]
    /// 2.10.0 (R3 第一组补齐): `N3`, `CET4` …, and whether 整理 put the word in; filled by the list, for the filters.
    var levelLabel: String?
    var fromAI = false
}

/// 来源 filter of 词语 (the same four as Android): collected by hand, put in by 整理, or only looked up.
enum NotebookWordSource: String, CaseIterable, Identifiable {
    case all, favorite, ai, lookedUp

    var id: Self { self }

    var title: String {
        switch self {
        case .all: return "全部"
        case .favorite: return "收藏"
        case .ai: return "AI 整理"
        case .lookedUp: return "查过"
        }
    }

    var next: NotebookWordSource {
        let all = Self.allCases
        return all[((all.firstIndex(of: self) ?? 0) + 1) % all.count]
    }
}

/// The menu on the right of 词语's status bar.
enum NotebookWordMenuFilter: String, CaseIterable, Identifiable {
    case none, ignored, recent, soundEffect

    var id: Self { self }

    var title: String {
        switch self {
        case .none: return "全部"
        case .ignored: return "已忽略"
        case .recent: return "最近查过"
        case .soundEffect: return "拟声词"
        }
    }
}

struct NotebookWordQuery: Equatable {
    var bookID: UUID?
    /// One of the status bar's four; nil is all (without 已忽略).
    var status: VocabularyStatus?
    var menu: NotebookWordMenuFilter = .none
    var search = ""
    /// 2.10.0: `N3`, `CET4` …; nil is every level.
    var level: String?
    var source: NotebookWordSource = .all
}

enum NotebookWordFilter {
    /// The rows of 词语 for a query. 最近查过 lists the words in the lookup
    /// history, newest first; every other view lists the notebook's words.
    static func apply(_ items: [NotebookWordItem], _ query: NotebookWordQuery) -> [NotebookWordItem] {
        let term = query.search.trimmingCharacters(in: .whitespacesAndNewlines)
        var result = items.filter { item in
            if let bookID = query.bookID, !item.bookIDs.contains(bookID) { return false }
            switch query.menu {
            case .recent:
                return item.isInHistory
            case .ignored:
                return item.isFavorite && item.status == .ignored
            case .soundEffect:
                guard item.isFavorite, item.hasSoundEffect, item.status != .ignored else { return false }
                return query.status.map { item.status == $0 } ?? true
            case .none:
                guard item.isFavorite, item.status != .ignored else { return false }
                return query.status.map { item.status == $0 } ?? true
            }
        }
        if let level = query.level { result = result.filter { $0.levelLabel == level } }
        switch query.source {
        case .all: break
        case .favorite: result = result.filter { $0.isFavorite && !$0.fromAI }
        case .ai: result = result.filter(\.fromAI)
        case .lookedUp: result = result.filter(\.isInHistory)
        }
        if !term.isEmpty {
            result = result.filter { $0.haystack.localizedCaseInsensitiveContains(term) }
        }
        if query.menu == .recent {
            return result.sorted { $0.lastLookedUpAt > $1.lastLookedUpAt }
        }
        return result.sorted { $0.activityAt == $1.activityAt ? $0.id.uuidString < $1.id.uuidString : $0.activityAt > $1.activityAt }
    }

    /// The numbers on the status bar for a book (or all): the notebook's words
    /// by status, without 已忽略.
    static func statusCounts(_ items: [NotebookWordItem], bookID: UUID?) -> [VocabularyStatus: Int] {
        var counts: [VocabularyStatus: Int] = [:]
        for item in items where item.isFavorite {
            if let bookID, !item.bookIDs.contains(bookID) { continue }
            counts[item.status, default: 0] += 1
        }
        return counts
    }
}

/// How sentences of 句子与台词 are told apart (the 来源 menu).
enum NotebookSentenceSource: String, CaseIterable, Identifiable {
    case all, book, comic

    var id: Self { self }

    var title: String {
        switch self {
        case .all: return "全部"
        case .book: return "小说原句"
        case .comic: return "漫画台词"
        }
    }
}

struct NotebookSentenceItem: Identifiable, Equatable {
    var id: UUID
    var favoriteKey: String = ""
    var sourceText: String
    var translatedText: String
    var bookID: UUID?
    var bookTitle: String?
    var sourceKind: LearningSourceKind
    var cropFileName: String?
    var locatorJSON: String?
    var pageIndex: Int?
    var regionJSON: String?
    var isDue: Bool
    var updatedAt: Date
    var haystack: String
}

enum NotebookSentenceFilter {
    static func apply(
        _ items: [NotebookSentenceItem], bookID: UUID?, source: NotebookSentenceSource, search: String
    ) -> [NotebookSentenceItem] {
        let term = search.trimmingCharacters(in: .whitespacesAndNewlines)
        return items.filter { item in
            if let bookID, item.bookID != bookID { return false }
            switch source {
            case .all: break
            case .book: if item.sourceKind != .book { return false }
            case .comic: if item.sourceKind != .comic { return false }
            }
            return term.isEmpty || item.haystack.localizedCaseInsensitiveContains(term)
        }.sorted { $0.updatedAt > $1.updatedAt }
    }
}

/// One cover of the shelf strip.
struct NotebookShelfEntry: Identifiable, Equatable {
    var bookID: UUID
    var title: String
    var wordCount: Int
    var sentenceCount: Int
    var due: Int
    var activityAt: Date

    var id: UUID { bookID }
    var count: Int { wordCount + sentenceCount }

    /// 《书名》 48 词 · 7 句 · 待复习 6
    var summaryLine: String {
        "《\(title)》 \(wordCount) 词 · \(sentenceCount) 句 · 待复习 \(due)"
    }
}

enum NotebookShelfBuilder {
    /// The books that have words or sentences in the notebook, the most recent
    /// activity first.
    static func entries(
        words: [NotebookWordItem], sentences: [NotebookSentenceItem], books: [UUID: String]
    ) -> [NotebookShelfEntry] {
        var result: [UUID: NotebookShelfEntry] = [:]
        func entry(for id: UUID) -> NotebookShelfEntry? {
            if let existing = result[id] { return existing }
            guard let title = books[id] else { return nil }
            return NotebookShelfEntry(bookID: id, title: title, wordCount: 0, sentenceCount: 0, due: 0, activityAt: .distantPast)
        }
        for word in words where word.isFavorite {
            for id in word.bookIDs {
                guard var current = entry(for: id) else { continue }
                current.wordCount += 1
                if word.isDue { current.due += 1 }
                current.activityAt = max(current.activityAt, word.bookActivity[id] ?? word.activityAt)
                result[id] = current
            }
        }
        for sentence in sentences {
            guard let id = sentence.bookID, var current = entry(for: id) else { continue }
            current.sentenceCount += 1
            if sentence.isDue { current.due += 1 }
            current.activityAt = max(current.activityAt, sentence.updatedAt)
            result[id] = current
        }
        return result.values.sorted {
            $0.activityAt == $1.activityAt ? $0.title < $1.title : $0.activityAt > $1.activityAt
        }
    }
}

struct NotebookData {
    var words: [NotebookWordItem] = []
    var sentences: [NotebookSentenceItem] = []
    var shelf: [NotebookShelfEntry] = []
}

@MainActor
enum NotebookDataBuilder {
    static func build(in context: ModelContext, now: Date = Date()) -> NotebookData {
        var data = NotebookData()
        let books = (try? context.fetch(FetchDescriptor<BookRecord>())) ?? []
        let titles = Dictionary(uniqueKeysWithValues: books.map { ($0.id, $0.title) })
        let encounters = (try? context.fetch(FetchDescriptor<WordEncounterRecord>())) ?? []
        let byKey = Dictionary(grouping: encounters, by: \.lookupKey)
        let words = (try? context.fetch(FetchDescriptor<WordLookupRecord>())) ?? []
        for word in words where word.isFavorite || word.isInHistory {
            let sources = byKey[word.lookupKey] ?? []
            let state = LearningStore.state(of: word)
            var bookIDs = Set(sources.compactMap(\.bookID))
            if let legacy = word.sourceBookID { bookIDs.insert(legacy) }
            let crop = sources.filter { $0.cropFileName != nil }.max { $0.lastSeenAt < $1.lastSeenAt }?.cropFileName
            let titlesText = sources.compactMap(\.bookTitle) + [word.sourceBookTitle].compactMap { $0 }
            var haystackParts: [String] = [word.surfaceForm]
            haystackParts += [word.lemma, word.reading, word.sentenceContext].compactMap { $0 }
            haystackParts += word.definitions
            haystackParts += titlesText
            haystackParts += sources.compactMap(\.sentence)
            let haystack = haystackParts.joined(separator: "\n")
            let activity = ([word.lastLookedUpAt] + sources.map(\.lastSeenAt)).max() ?? word.lastLookedUpAt
            var bookActivity: [UUID: Date] = [:]
            for source in sources {
                guard let id = source.bookID else { continue }
                bookActivity[id] = max(bookActivity[id] ?? .distantPast, source.lastSeenAt)
            }
            if let legacy = word.sourceBookID, bookActivity[legacy] == nil { bookActivity[legacy] = word.lastLookedUpAt }
            data.words.append(NotebookWordItem(
                id: word.id, lookupKey: word.lookupKey, surface: word.surfaceForm, reading: word.surfaceReading,
                definition: word.definitions.joined(separator: "；"),
                status: VocabularyStatus.of(state),
                isFavorite: word.isFavorite, isInHistory: word.isInHistory,
                lastLookedUpAt: word.lastLookedUpAt, bookIDs: bookIDs,
                hasSoundEffect: sources.contains(where: \.isSoundEffect),
                bookCount: Set(sources.compactMap(\.bookID)).count,
                seenTotal: sources.reduce(0) { $0 + $1.seenCount },
                cropFileName: crop, isDue: state.isDue(at: now), activityAt: activity, haystack: haystack,
                bookActivity: bookActivity
            ))
        }
        let favorites = (try? context.fetch(FetchDescriptor<TranslationFavoriteRecord>())) ?? []
        data.sentences = favorites.map { favorite in
            NotebookSentenceItem(
                id: favorite.id, favoriteKey: favorite.favoriteKey, sourceText: favorite.sourceText, translatedText: favorite.translatedText,
                bookID: favorite.bookID, bookTitle: favorite.bookTitle, sourceKind: favorite.sourceKind,
                cropFileName: favorite.cropFileName, locatorJSON: favorite.locatorJSON,
                pageIndex: favorite.pageIndex, regionJSON: favorite.regionJSON,
                isDue: LearningStore.state(of: favorite).isDue(at: now), updatedAt: favorite.updatedAt,
                haystack: [favorite.sourceText, favorite.translatedText, favorite.bookTitle ?? ""].joined(separator: "\n")
            )
        }
        data.shelf = NotebookShelfBuilder.entries(words: data.words, sentences: data.sentences, books: titles)
        return data
    }
}

/// "在 X 本书里见过 Y 次", or nil when the word has no encounters.
func learningSeenLine(bookCount: Int, seenTotal: Int) -> String? {
    guard seenTotal > 0 else { return nil }
    return "在 \(max(bookCount, 1)) 本书里见过 \(seenTotal) 次"
}
