import Foundation
import SwiftData

/// Reads and writes for the learning tab (2.7.0): word status and marks, due
/// counts that all go through `WordReviewState.isDue`, favorite-sentence review,
/// and crop files.
@MainActor
enum LearningStore {
    // MARK: Status and marks

    static func state(of word: WordLookupRecord) -> WordReviewState {
        WordReviewState.decode(word.reviewData)
    }

    static func status(of word: WordLookupRecord) -> VocabularyStatus {
        VocabularyStatus.of(state(of: word))
    }

    /// Marks a word 已掌握 ("known") or 已忽略 ("ignored"); nil clears the mark
    /// (恢复自动). The schedule and answers are kept.
    static func setMark(
        _ mark: String?,
        for word: WordLookupRecord,
        in modelContext: ModelContext
    ) throws {
        var review = state(of: word)
        review.mark = mark
        word.reviewData = try JSONEncoder().encode(review)
        try save(modelContext)
    }

    static func clearMark(for word: WordLookupRecord, in modelContext: ModelContext) throws {
        try setMark(nil, for: word, in: modelContext)
    }

    // MARK: Looking a word up again

    /// A word in 词句本 looked up again in a reader (2.7.0 §7.1, fixture `relookup`):
    /// `previousLookupAt` is its `lastLookedUpAt` from before this lookup. Returns
    /// whether the schedule changed, for the card's 已排进今天的复习.
    @discardableResult
    static func applyRelookup(
        to word: WordLookupRecord,
        previousLookupAt: Date?,
        now: Date = Date(),
        calendar: Calendar = .current,
        in modelContext: ModelContext
    ) -> Bool {
        guard word.isFavorite else { return false }
        var review = state(of: word)
        guard review.applyRelookup(previousLookupAt: previousLookupAt, now: now, calendar: calendar),
              let data = try? JSONEncoder().encode(review)
        else { return false }
        word.reviewData = data
        do {
            try modelContext.save()
            return true
        } catch {
            modelContext.rollback()
            return false
        }
    }

    // MARK: Due words

    /// The favorite words due now (answered before, not new), in due order, of a book
    /// (`bookID`, by the rule `belongs`) or of all.
    static func dueWords(
        bookID: UUID? = nil,
        at now: Date = Date(),
        in modelContext: ModelContext
    ) -> [WordLookupRecord] {
        let words: [WordLookupRecord]
        if let bookID {
            words = WordEncounterStore.words(belongingTo: bookID, in: modelContext)
        } else {
            words = (try? modelContext.fetch(FetchDescriptor<WordLookupRecord>(
                predicate: #Predicate { $0.isFavorite }
            ))) ?? []
        }
        let inputs = words.filter { !$0.lookupKey.hasPrefix("demo|") }.map { WordReviewSnapshot.Input(id: $0.id, data: $0.reviewData) }
        guard let snapshot = try? WordReviewSnapshot(inputs: inputs) else { return [] }
        let byID = Dictionary(uniqueKeysWithValues: words.map { ($0.id, $0) })
        return snapshot.dueIDs(at: now).compactMap { byID[$0] }
    }

    static func dueWordCount(bookID: UUID? = nil, at now: Date = Date(), in modelContext: ModelContext) -> Int {
        dueWords(bookID: bookID, at: now, in: modelContext).count
    }

    // MARK: Favorite sentences

    static func state(of favorite: TranslationFavoriteRecord) -> WordReviewState {
        WordReviewState.decode(favorite.reviewData)
    }

    /// The favorite sentences due now (answered before; a never-answered one is new,
    /// not due), the earliest first; of a book or of all.
    static func dueFavorites(
        bookID: UUID? = nil,
        at now: Date = Date(),
        in modelContext: ModelContext
    ) -> [TranslationFavoriteRecord] {
        let all = (try? modelContext.fetch(FetchDescriptor<TranslationFavoriteRecord>())) ?? []
        var due: [(favorite: TranslationFavoriteRecord, review: WordReviewState)] = []
        for favorite in all {
            if let bookID, favorite.bookID != bookID { continue }
            let review = state(of: favorite)
            if review.isDue(at: now) { due.append((favorite, review)) }
        }
        due.sort { lhs, rhs in
            if lhs.review.dueAt != rhs.review.dueAt { return lhs.review.dueAt < rhs.review.dueAt }
            return lhs.favorite.createdAt < rhs.favorite.createdAt
        }
        return due.map { $0.favorite }
    }

    static func dueFavoriteCount(bookID: UUID? = nil, at now: Date = Date(), in modelContext: ModelContext) -> Int {
        dueFavorites(bookID: bookID, at: now, in: modelContext).count
    }

    /// Answers one favorite sentence on the same 1/3/7/14/30/60-day ladder as words.
    static func grade(
        _ favorite: TranslationFavoriteRecord,
        _ grade: ReviewGrade,
        at now: Date = Date(),
        forecast: ReviewForecast? = nil,
        in modelContext: ModelContext
    ) throws {
        // 2.10.0: FSRS decides the next due time; the old record keeps the answers and the same due time.
        let review = FSRSReviewService(context: modelContext).grade(
            itemKind: FSRSRows.sentence, itemKey: favorite.favoriteKey, legacy: state(of: favorite),
            grade: grade, at: now, bookID: favorite.bookID, forecast: forecast
        )
        favorite.reviewData = try JSONEncoder().encode(review)
        try save(modelContext)
    }

    /// Answers one favorite word (2.10.0): FSRS decides the next due time; the old record keeps the answers, the
    /// ladder step and the same due time.
    static func gradeWord(
        _ word: WordLookupRecord,
        _ grade: ReviewGrade,
        at now: Date = Date(),
        forecast: ReviewForecast? = nil,
        bookID: UUID? = nil,
        in modelContext: ModelContext
    ) throws {
        let review = FSRSReviewService(context: modelContext).grade(
            itemKind: FSRSRows.word, itemKey: word.lookupKey, legacy: state(of: word),
            grade: grade, at: now, bookID: bookID, forecast: forecast
        )
        word.reviewData = try JSONEncoder().encode(review)
        try save(modelContext)
    }

    /// Save together with the answer. A stale card produces neither a schedule update nor an answer.
    static func advanceDirectIfDue(_ key: String, grade: ReviewGrade, at stamp: Date, forecast: ReviewForecast? = nil, in context: ModelContext) throws -> Bool {
        let stateKey = "direct|" + key
        let request = FetchDescriptor<FSRSStateRecord>(predicate: #Predicate { $0.stateKey == stateKey })
        guard let row = try context.fetch(request).first, row.dueAt <= stamp else { return false }
        let minutes = JerreaderFSRSScheduler.minutes(from: stamp)
        let start = row.reps == 0 ? JerreaderFSRSCard.new(atMinutes: minutes) : FSRSRows.card(row)
        if let forecast, forecast.original != (row.reps == 0 ? nil : start) { return false }
        let next = forecast?.answer(FSRSRows.grade(grade), atMinutes: minutes)
            ?? JerreaderFSRSScheduler.app.review(start, grade: FSRSRows.grade(grade), atMinutes: minutes)
        FSRSRows.apply(next, to: row)
        row.reps += 1; row.updatedAt = stamp
        if grade == .unknown { row.lapses += 1 }
        return true
    }

    // MARK: Review sessions

    /// What a review group holds.
    struct SessionEntry: Equatable, Sendable {
        var kind: ReviewSessionRules.Kind
        var id: UUID
    }

    /// Today's counts for the today page.
    struct TodayCounts: Equatable, Sendable {
        var dueWords = 0
        var dueSentences = 0
        /// New words that may still be introduced today (allowance, and how many exist).
        var newWords = 0
        var newSentences = 0
        var introducedWords = 0
        var introducedSentences = 0
        /// Items first or again answered today, for the ring.
        var reviewedToday = 0
        var relearningToday = 0
    }

    private struct SessionMaterial {
        var items: [ReviewSessionRules.Item]
        /// Every word's and sentence's state, whatever the book: the daily
        /// allowance counts them all.
        var wordStates: [WordReviewState]
        var sentenceStates: [WordReviewState]
        var bookOrder: [String]
    }

    /// Deleting a favorite removes its queue slot, not the ratings already made.
    /// Never add a second copy of a rating that is still attached to a live record.
    static func retiredReviews(_ links: [LearningLink], words: [WordLookupRecord],
                               favorites: [TranslationFavoriteRecord]) -> (words: [Data], sentences: [Data]) {
        let activeWords = Set(words.map(\.lookupKey))
        let activeCards = Set(favorites.map(\.favoriteKey))
        var oldWords: [Data] = [], oldSentences: [Data] = []
        for link in links {
            if link.key.hasPrefix("pausedWord:"), !link.key.hasPrefix("pausedWord:demo|"),
               !activeWords.contains(String(link.key.dropFirst(11))), let data = Data(base64Encoded: link.value) {
                oldWords.append(data)
            } else if link.key.hasPrefix("paused:"), !link.key.hasPrefix("paused:demo|"),
                      !activeCards.contains(String(link.key.dropFirst(7))), let data = Data(base64Encoded: link.value) {
                oldSentences.append(data)
            }
        }
        return (oldWords, oldSentences)
    }

    private static func sessionMaterial(
        bookID: UUID?,
        in modelContext: ModelContext
    ) -> SessionMaterial {
        let books = ((try? modelContext.fetch(FetchDescriptor<BookRecord>())) ?? [])
            .sorted { ($0.lastOpenedAt ?? .distantPast) > ($1.lastOpenedAt ?? .distantPast) }
        let allWords = (try? modelContext.fetch(FetchDescriptor<WordLookupRecord>())) ?? []
        let favorites = (try? modelContext.fetch(FetchDescriptor<TranslationFavoriteRecord>())) ?? []
        var links: [LearningLink] = []
        if modelContext.container.schema.entities.contains(where: { $0.name == "LearningLink" }) {
            links = (try? modelContext.fetch(FetchDescriptor<LearningLink>(
                predicate: #Predicate { $0.key.starts(with: "paused") }))) ?? []
        }
        let retired = retiredReviews(links, words: allWords, favorites: favorites)
        let encounters = (try? modelContext.fetch(FetchDescriptor<WordEncounterRecord>())) ?? []
        // A word belongs to the book of its latest encounter, else its old source book.
        var latest: [String: WordEncounterRecord] = [:]
        for encounter in encounters where encounter.bookID != nil {
            if let current = latest[encounter.lookupKey], current.lastSeenAt >= encounter.lastSeenAt { continue }
            latest[encounter.lookupKey] = encounter
        }
        var items: [ReviewSessionRules.Item] = []
        var wordStates: [WordReviewState] = []
        var sentenceStates: [WordReviewState] = []
        let belongingKeys: Set<String>? = bookID.map { id in
            Set(WordEncounterStore.words(belongingTo: id, in: modelContext).map(\.lookupKey))
        }
        for word in allWords where !word.lookupKey.hasPrefix("demo|") {
            let review = state(of: word)
            wordStates.append(review)
            guard word.isFavorite else { continue }
            if let belongingKeys, !belongingKeys.contains(word.lookupKey) { continue }
            let owner = (latest[word.lookupKey]?.bookID ?? word.sourceBookID)?.uuidString
            items.append(.init(id: word.id.uuidString, kind: .word, bookID: owner, state: review, createdAt: word.createdAt))
        }
        wordStates += retired.words.map { WordReviewState.decode($0) }
        sentenceStates += retired.sentences.map { WordReviewState.decode($0) }
        for favorite in favorites where !favorite.favoriteKey.hasPrefix("demo|") {
            let review = state(of: favorite)
            sentenceStates.append(review)
            if let bookID, favorite.bookID != bookID { continue }
            items.append(.init(
                id: favorite.id.uuidString, kind: .sentence, bookID: favorite.bookID?.uuidString,
                state: review, createdAt: favorite.createdAt
            ))
        }
        return SessionMaterial(
            items: items, wordStates: wordStates, sentenceStates: sentenceStates,
            bookOrder: books.map { $0.id.uuidString }
        )
    }

    /// The next review group (fixture `session`): due, then new within today's
    /// allowance; words up to 10 and sentences up to 5, by book (most recently read
    /// first), words before sentences. `bookID` limits it to one book (练这本).
    static func reviewSession(
        bookID: UUID? = nil,
        at now: Date = Date(),
        calendar: Calendar = .current,
        limits: ReviewSessionRules.Limits = .init(),
        in modelContext: ModelContext
    ) -> [SessionEntry] {
        let material = sessionMaterial(bookID: bookID, in: modelContext)
        let introduced = (
            ReviewSessionRules.introducedToday(material.wordStates, now: now, calendar: calendar),
            ReviewSessionRules.introducedToday(material.sentenceStates, now: now, calendar: calendar)
        )
        let kinds = Dictionary(uniqueKeysWithValues: material.items.map { ($0.id, $0.kind) })
        return ReviewSessionRules.session(
            items: material.items, limits: limits, introducedToday: introduced,
            bookOrder: material.bookOrder, now: now
        ).compactMap { id in
            guard let kind = kinds[id], let uuid = UUID(uuidString: id) else { return nil }
            return SessionEntry(kind: kind, id: uuid)
        }
    }

    /// Due and new counts for the today page; `bookID` limits them to one book.
    static func todayCounts(
        bookID: UUID? = nil,
        at now: Date = Date(),
        calendar: Calendar = .current,
        limits: ReviewSessionRules.Limits = .init(),
        in modelContext: ModelContext
    ) -> TodayCounts {
        let material = sessionMaterial(bookID: bookID, in: modelContext)
        let words = material.items.filter { $0.kind == .word }
        let sentences = material.items.filter { $0.kind == .sentence }
        let introducedWords = ReviewSessionRules.introducedToday(
            material.wordStates, now: now, calendar: calendar)
        let introducedSentences = ReviewSessionRules.introducedToday(
            material.sentenceStates, now: now, calendar: calendar)
        var counts = TodayCounts()
        counts.dueWords = words.filter { $0.state.isDue(at: now) }.count
        counts.dueSentences = sentences.filter { $0.state.isDue(at: now) }.count
        counts.introducedWords = introducedWords
        counts.introducedSentences = introducedSentences
        counts.newWords = min(
            words.filter { $0.state.isNew && $0.state.isInQueue }.count,
            ReviewSessionRules.newAllowance(limit: limits.newWords, introducedToday: introducedWords))
        counts.newSentences = min(
            sentences.filter { $0.state.isNew && $0.state.isInQueue }.count,
            ReviewSessionRules.newAllowance(limit: limits.newSentences, introducedToday: introducedSentences))
        let start = calendar.startOfDay(for: now)
        counts.relearningToday = material.items.filter {
            $0.state.isDue(at: now) && ($0.state.history.last?.at ?? .distantPast) >= start
        }.count
        let reviewed = bookID == nil ? material.wordStates + material.sentenceStates : material.items.map(\.state)
        counts.reviewedToday = reviewed.filter { ($0.history.last?.at ?? .distantPast) >= start }.count
        return counts
    }

    /// The favorites of a book, for 词句 counts.
    static func favoriteCount(bookID: UUID, in modelContext: ModelContext) -> Int {
        let descriptor = FetchDescriptor<TranslationFavoriteRecord>(predicate: #Predicate { $0.bookID == bookID })
        return (try? modelContext.fetchCount(descriptor)) ?? 0
    }

    /// What a book's row on the today page shows: `待复习 N · 词句 M`.
    static func bookSummary(
        bookID: UUID,
        at now: Date = Date(),
        in modelContext: ModelContext
    ) -> (due: Int, total: Int) {
        let due = dueWordCount(bookID: bookID, at: now, in: modelContext)
            + dueFavoriteCount(bookID: bookID, at: now, in: modelContext)
        let total = WordEncounterStore.words(belongingTo: bookID, in: modelContext).count
            + favoriteCount(bookID: bookID, in: modelContext)
        return (due, total)
    }

    // MARK: Crops

    /// Where a crop file is stored, for `Image(uiImage:)` and the like.
    static func cropURL(forFileName fileName: String, media: LearningMediaStore = .shared) -> URL {
        media.url(for: fileName)
    }

    private static func save(_ modelContext: ModelContext) throws {
        do {
            try modelContext.save()
        } catch {
            modelContext.rollback()
            throw WordLookupStoreError.persistenceFailed
        }
    }
}
