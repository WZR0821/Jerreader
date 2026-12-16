import CryptoKit
import Foundation
import SwiftData

@MainActor
final class TranslationFavoriteStore {
    private let modelContext: ModelContext
    private let media: LearningMediaStore

    init(modelContext: ModelContext, media: LearningMediaStore = .shared) {
        self.modelContext = modelContext
        self.media = media
    }

    /// The comic balloon a favorite sentence was saved from (2.7.0 §2.3).
    struct ComicPlace: Equatable, Sendable {
        var pageIndex: Int
        var regionJSON: String?
    }

    func isFavorite(
        bookID: UUID,
        sourceText: String,
        sourceLanguage: LanguageCode,
        targetLanguage: LanguageCode,
        pageIndex: Int? = nil
    ) -> Bool {
        let key = Self.favoriteKey(
            bookID: bookID,
            sourceText: sourceText,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage
        )
        return matching(key, bookID, sourceText, sourceLanguage, pageIndex) != nil
    }

    @discardableResult
    func setFavorite(
        _ isFavorite: Bool,
        bookID: UUID,
        bookTitle: String,
        locatorJSON: String?,
        result: TranslationResult,
        comic: ComicPlace? = nil
    ) throws -> Bool {
        let legacyKey = Self.favoriteKey(
            bookID: bookID,
            sourceText: result.sourceText,
            sourceLanguage: result.sourceLanguage,
            targetLanguage: result.targetLanguage
        )

        if isFavorite {
            if let record = matching(legacyKey, bookID, result.sourceText, result.sourceLanguage, comic?.pageIndex) {
                record.sourceText = result.sourceText
                record.translatedText = result.translatedText
                record.providerIdentifier = result.providerIdentifier
                record.bookTitle = bookTitle
                record.locatorJSON = locatorJSON ?? record.locatorJSON
                if let comic {
                    record.sourceKindRawValue = LearningSourceKind.comic.rawValue
                    record.pageIndex = comic.pageIndex
                    record.regionJSON = comic.regionJSON ?? record.regionJSON
                }
                record.updatedAt = Date()
            } else {
                let identity = Self.identity(bookID, result.sourceText, result.sourceLanguage, comic?.pageIndex)
                let resume = Self.resumeKey(bookID, result.sourceText, result.sourceLanguage, comic?.pageIndex)
                let alias = supportsLinks ? try LearningUpgrade.link(resume, in: modelContext)?.value : nil
                let key = alias ?? (result.sourceText.count <= 8 && comic != nil ? identity : legacyKey)
                let created = TranslationFavoriteRecord(
                        favoriteKey: key,
                        sourceText: result.sourceText,
                        translatedText: result.translatedText,
                        sourceLanguage: result.sourceLanguage,
                        targetLanguage: result.targetLanguage,
                        providerIdentifier: result.providerIdentifier,
                        bookID: bookID,
                        bookTitle: bookTitle,
                        locatorJSON: locatorJSON
                )
                if let comic {
                    created.sourceKindRawValue = LearningSourceKind.comic.rawValue
                    created.pageIndex = comic.pageIndex
                    created.regionJSON = comic.regionJSON
                }
                if supportsLinks, let saved = try LearningUpgrade.link("paused:" + key, in: modelContext) {
                    created.reviewData = Data(base64Encoded: saved.value)
                    modelContext.delete(saved)
                }
                modelContext.insert(created)
                if supportsLinks { try LearningUpgrade.reconcileIndependent(in: modelContext, card: created) }
            }
        } else if let record = matching(legacyKey, bookID, result.sourceText, result.sourceLanguage, comic?.pageIndex) {
            let crop = record.cropFileName
            try suspend(record)
            modelContext.delete(record)
            try modelContext.save()
            if let crop { WordEncounterStore.releaseCrops([crop], media: media, in: modelContext) }
            return isFavorite
        }

        try modelContext.save()
        return isFavorite
    }

    /// Removes a favorite sentence and its crop.
    func delete(_ record: TranslationFavoriteRecord) throws {
        let crop = record.cropFileName
        try suspend(record)
        modelContext.delete(record)
        try modelContext.save()
        if let crop { WordEncounterStore.releaseCrops([crop], media: media, in: modelContext) }
    }

    /// Gives a comic favorite saved without a crop its crop, made in the
    /// background (2.7.0 §2.4). Failing only logs: the favorite is saved.
    func attachCrop(_ jpeg: Data, bookID: UUID, result: TranslationResult, pageIndex: Int? = nil) {
        let key = Self.favoriteKey(
            bookID: bookID,
            sourceText: result.sourceText,
            sourceLanguage: result.sourceLanguage,
            targetLanguage: result.targetLanguage
        )
        guard let record = matching(key, bookID, result.sourceText, result.sourceLanguage, pageIndex), record.cropFileName == nil,
              let name = try? media.write(jpeg)
        else { return }
        record.cropFileName = name
        do {
            try modelContext.save()
        } catch {
            modelContext.rollback()
            media.delete(name)
        }
    }

    nonisolated static func favoriteKey(
        bookID: UUID,
        sourceText: String,
        sourceLanguage: LanguageCode,
        targetLanguage: LanguageCode
    ) -> String {
        let value = [
            bookID.uuidString.lowercased(),
            sourceLanguage.rawValue,
            targetLanguage.rawValue,
            TranslationCacheStore.normalizedText(sourceText),
        ].joined(separator: "\u{001F}")
        let digest = SHA256.hash(data: Data(value.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    // Keep the book ID outside the hash so a backup can remap it without retaining cancelled text.
    static func resumeKey(_ book: UUID, _ text: String, _ language: LanguageCode, _ page: Int?) -> String {
        let normalized = TranslationCacheStore.normalizedText(text)
        let digest = ReadSentenceRules.key(bookID: nil, pageIndex: normalized.count <= 8 ? page : nil,
                                           text: language.rawValue + "|" + normalized)
        return "resume:" + book.uuidString + ":" + digest
    }

    static func identity(_ book: UUID, _ text: String, _ language: LanguageCode, _ page: Int?) -> String {
        ReadSentenceRules.key(bookID: book.uuidString, pageIndex: text.count <= 8 ? page : nil,
                              text: language.rawValue + "|" + TranslationCacheStore.normalizedText(text))
    }

    private func matching(_ key: String, _ id: UUID, _ source: String, _ language: LanguageCode, _ page: Int?) -> TranslationFavoriteRecord? {
        let code = language.rawValue
        let query = FetchDescriptor<TranslationFavoriteRecord>(predicate: #Predicate {
            $0.bookID == id && $0.sourceLanguageRawValue == code
        })
        let text = TranslationCacheStore.normalizedText(source)
        let candidates = ((try? modelContext.fetch(query)) ?? []).filter {
            TranslationCacheStore.normalizedText($0.sourceText) == text && (text.count > 8 || page == nil || $0.pageIndex == page)
        }
        // Older callers have no page. Never attach a crop or remove a card by guessing between balloons.
        if page == nil, text.count <= 8, candidates.count != 1 { return nil }
        return candidates.first { $0.favoriteKey == key } ?? candidates.first
    }

    private var supportsLinks: Bool {
        modelContext.container.schema.entities.contains { $0.name == "LearningLink" }
    }

    private func suspend(_ row: TranslationFavoriteRecord) throws {
        guard supportsLinks else { return }
        if let id = row.bookID, let language = row.sourceLanguage {
            let resume = Self.resumeKey(id, row.sourceText, language, row.pageIndex)
            try LearningUpgrade.put(resume, row.favoriteKey, in: modelContext)
        }
        try LearningUpgrade.returnIndependent(row.favoriteKey, in: modelContext)
        guard let data = row.reviewData else { return }
        try LearningUpgrade.put("paused:" + row.favoriteKey, data.base64EncodedString(), in: modelContext)
    }

    private func record(for key: String) -> TranslationFavoriteRecord? {
        let descriptor = FetchDescriptor<TranslationFavoriteRecord>(
            predicate: #Predicate { record in
                record.favoriteKey == key
            }
        )
        return try? modelContext.fetch(descriptor).first
    }
}


// V6 links keep identities and suspended review snapshots. Cache provenance is
// rechecked against live records whenever a scoped exercise is built.
@MainActor
enum LearningUpgrade {
    static func link(_ key: String, in context: ModelContext) throws -> LearningLink? {
        var query = FetchDescriptor<LearningLink>(predicate: #Predicate { $0.key == key })
        query.fetchLimit = 1
        return try context.fetch(query).first
    }

    static func put(_ key: String, _ value: String, in context: ModelContext) throws {
        if let row = try link(key, in: context) { row.value = value }
        else { context.insert(LearningLink(key, value)) }
    }

    static func run(in context: ModelContext) throws {
        guard try link("upgrade.v6", in: context) == nil else { return }
        do {
            let rows = try context.fetch(FetchDescriptor<ReadSentenceRecord>())
            let history = Dictionary(grouping: rows.filter {
                $0.origin == "card" && $0.bookID != nil && !$0.unknownOrigin && $0.providerIdentifier != "demo"
            }, by: \.sourceText)
            for row in try context.fetch(FetchDescriptor<TranslationCacheRecord>())
                where !row.providerVersion.contains("|explain|") {
                for origin in history[row.sourceText] ?? [] where
                    origin.sourceLanguage == row.sourceLanguageRawValue &&
                    origin.targetLanguage == row.targetLanguageRawValue &&
                    origin.translatedText == row.translatedText && origin.providerIdentifier == row.providerIdentifier {
                    context.insert(LearningLink("cache:" + row.cacheKey + ":" + origin.sentenceKey, origin.sentenceKey))
                }
            }
            try reconcileIndependent(in: context)
            context.insert(LearningLink("upgrade.v6", "done"))
            try context.save()
        } catch {
            context.rollback()
            throw error
        }
    }

    static func reconcileIndependent(in context: ModelContext, card: TranslationFavoriteRecord? = nil) throws {
        let active = try context.fetch(FetchDescriptor<FSRSStateRecord>(predicate: #Predicate { $0.itemKind == "direct" }))
        guard !active.isEmpty else { return }
        let favorites = try card.map { [$0] } ?? context.fetch(FetchDescriptor<TranslationFavoriteRecord>())
        let rows = try context.fetch(FetchDescriptor<ReadSentenceRecord>())
        let byText = Dictionary(grouping: favorites, by: \.sourceText)
        let states = try context.fetch(FetchDescriptor<FSRSStateRecord>(predicate: #Predicate { $0.itemKind == "sentence" }))
        let byKey = Dictionary(uniqueKeysWithValues: rows.map { ($0.sentenceKey, $0) })
        var scheduled = Set(states.filter { $0.itemKind == "sentence" }.map(\.itemKey))
        for old in active.sorted(by: { $0.updatedAt > $1.updatedAt }) {
            guard let source = byKey[old.itemKey], source.providerIdentifier != "demo", source.origin != "page" else { continue }
            let matches = (byText[source.sourceText] ?? []).filter {
                $0.bookID == source.bookID && $0.sourceLanguageRawValue == source.sourceLanguage &&
                ($0.pageIndex == source.pageIndex || $0.locatorJSON != nil && $0.locatorJSON == source.locatorJSON)
            }
            guard matches.count == 1, let card = matches.first else { continue }
            let key = card.favoriteKey
            try put("legacy:" + old.itemKey, key, in: context)
            let marker = try link("returning:" + key, in: context)
            let returning = marker?.value == old.itemKey
            if returning, let marker { context.delete(marker) }
            var review = WordReviewState.decode(card.reviewData)
            if (review.answers.isEmpty || returning) && scheduled.insert(key).inserted {
                old.itemKind = "sentence"
                old.itemKey = key
                old.stateKey = "sentence|" + key
                if let last = old.lastReviewAt, old.reps > 0 {
                    // Only a date is known. Keep scheduling without inventing a grade.
                    review.dueAt = old.dueAt
                    review.lastScheduledAt = last
                    card.reviewData = try JSONEncoder().encode(review)
                }
            } else {
                old.itemKind = "archivedDirect"
                old.stateKey = "archivedDirect|" + old.itemKey
            }
        }
    }

    static func returnIndependent(_ key: String, in context: ModelContext) throws {
        let links = try context.fetch(FetchDescriptor<LearningLink>(predicate: #Predicate { $0.value == key }))
        let sources = Set(links.filter { $0.key.hasPrefix("legacy:") }.map { String($0.key.dropFirst(7)) })
        guard !sources.isEmpty, let row = FSRSRows.row(kind: "sentence", key: key, in: context),
              let source = try context.fetch(FetchDescriptor<ReadSentenceRecord>(
                  sortBy: [SortDescriptor(\.lastReadAt, order: .reverse)]
              )).first(where: { sources.contains($0.sentenceKey) }),
              FSRSRows.row(kind: "direct", key: source.sentenceKey, in: context) == nil else { return }
        row.itemKind = "direct"
        row.itemKey = source.sentenceKey
        row.stateKey = "direct|" + source.sentenceKey
        try put("returning:" + key, source.sentenceKey, in: context)
    }
}
