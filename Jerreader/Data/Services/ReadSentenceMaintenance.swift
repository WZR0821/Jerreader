import Foundation
import SwiftData

// 2.10.0 (R3 batch 2): 读过的句子 housekeeping, the Swift side of Android's
// ReadSentenceMaintenance: the old translation cache filled in (once, safe to
// run again), the cap of 5000 per book, and the clear calls (per book, all).
// The cap removes the oldest sentences by `lastReadAt` that no 整理 result
// refers to (notes/R3-schema.md section 1).

@MainActor
final class ReadSentenceMaintenance {
    static let backfillFlagKey = "learning.sentenceBackfill.v1"

    private struct Place: Equatable {
        var bookID: UUID?
        var bookTitle: String?
        var sourceKind: String
        var locatorJSON: String?
        var pageIndex: Int?
    }

    private let context: ModelContext

    init(context: ModelContext) {
        self.context = context
    }

    /// Runs the backfill once (the flag is set when it ends) and then keeps the cap.
    func runStartupWork(defaults: UserDefaults = .standard) async {
        if LearningSettings(defaults: defaults).savesHistory, !defaults.bool(forKey: Self.backfillFlagKey) {
            _ = await backfillFromTranslationCache()
            defaults.set(true, forKey: Self.backfillFlagKey)
        }
        _ = trimToLimit()
    }

    /// Only cache translations missing from read history need a backfill row. A text that matches a saved
    /// translation or a word's encounter takes that book (and place); the others are `unknownOrigin` and have no
    /// book. A sentence that is there already (same key) is left alone, so running it again adds nothing.
    /// Returns how many were added.
    @discardableResult
    func backfillFromTranslationCache(pageSize: Int = 200) async -> Int {
        // Use the complete translation identity. The read row may have a legacy key,
        // more than one book, or a page-only origin that must not become a practice card.
        guard let history = try? context.fetch(FetchDescriptor<ReadSentenceRecord>()) else { return 0 }
        let existingTranslations = Set(history.map {
            [$0.sourceText, $0.translatedText, $0.sourceLanguage, $0.targetLanguage, $0.providerIdentifier]
        })
        var known: [String: Place] = [:]
        var ambiguous = Set<String>()
        func remember(_ text: String, _ place: Place) {
            if let old = known[text], old != place { ambiguous.insert(text) }
            known[text] = place
        }
        for encounter in (try? context.fetch(FetchDescriptor<WordEncounterRecord>())) ?? [] {
            let text = TranslationCacheStore.normalizedText(encounter.sentence ?? "")
            if !text.isEmpty, encounter.bookID != nil {
                remember(text, Place(
                    bookID: encounter.bookID, bookTitle: encounter.bookTitle, sourceKind: encounter.sourceKindRawValue,
                    locatorJSON: encounter.locatorJSON, pageIndex: encounter.pageIndex
                ))
            }
        }
        for favorite in (try? context.fetch(FetchDescriptor<TranslationFavoriteRecord>())) ?? [] {
            let text = TranslationCacheStore.normalizedText(favorite.sourceText)
            if !text.isEmpty, favorite.bookID != nil {
                remember(text, Place(
                    bookID: favorite.bookID, bookTitle: favorite.bookTitle, sourceKind: favorite.sourceKindRawValue,
                    locatorJSON: favorite.locatorJSON, pageIndex: favorite.pageIndex
                ))
            }
        }
        var added = 0
        var offset = 0
        while true {
            var descriptor = FetchDescriptor<TranslationCacheRecord>(sortBy: [SortDescriptor(\.cacheKey)])
            descriptor.fetchLimit = pageSize
            descriptor.fetchOffset = offset
            let page = (try? context.fetch(descriptor)) ?? []
            if page.isEmpty { break }
            offset += page.count
            var pending: [String: ReadSentenceRecord] = [:]
            for row in page where !row.providerVersion.contains("|explain|") && row.providerIdentifier != "local-dictionary" {
                guard LanguageCode(rawValue: row.sourceLanguageRawValue) != nil, LanguageCode(rawValue: row.targetLanguageRawValue) != nil
                else { continue }
                let text = TranslationCacheStore.normalizedText(row.sourceText)
                guard !text.isEmpty, !row.translatedText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
                if existingTranslations.contains([text, row.translatedText, row.sourceLanguageRawValue,
                                                  row.targetLanguageRawValue, row.providerIdentifier]) { continue }
                let place = ambiguous.contains(text) ? nil : known[text]
                let pageIndex = place?.sourceKind == LearningSourceKind.comic.rawValue ? place?.pageIndex : nil
                let key = ReadSentenceInput(bookID: place?.bookID, sourceText: text, translatedText: row.translatedText,
                    sourceLanguage: row.sourceLanguageRawValue, targetLanguage: row.targetLanguageRawValue,
                    providerIdentifier: row.providerIdentifier, locatorJSON: place?.locatorJSON, pageIndex: pageIndex).practiceKey
                if pending[key] != nil { continue }
                let record = ReadSentenceRecord(
                    sentenceKey: key, bookID: place?.bookID, bookTitle: place?.bookTitle,
                    sourceKind: place?.sourceKind ?? LearningSourceKind.book.rawValue, origin: "backfill",
                    sourceText: text, translatedText: row.translatedText,
                    sourceLanguage: row.sourceLanguageRawValue, targetLanguage: row.targetLanguageRawValue,
                    providerIdentifier: row.providerIdentifier, locatorJSON: place?.locatorJSON,
                    pageIndex: pageIndex, regionJSON: nil, at: row.createdAt
                )
                record.lastReadAt = max(row.lastAccessedAt, row.createdAt)
                record.unknownOrigin = place == nil
                pending[key] = record
            }
            if !pending.isEmpty {
                let keys = Array(pending.keys)
                let existing = Set(((try? context.fetch(FetchDescriptor<ReadSentenceRecord>(
                    predicate: #Predicate { keys.contains($0.sentenceKey) }
                ))) ?? []).map(\.sentenceKey))
                for (key, record) in pending where !existing.contains(key) {
                    context.insert(record)
                    added += 1
                }
                try? context.save()
            }
            await Task.yield()
        }
        return added
    }

    /// Keeps at most `maxPerBook` sentences per book (and in the group without a book). Returns how many were removed.
    @discardableResult
    func trimToLimit(maxPerBook: Int = LearningLimits.maxSentencesPerBook) -> Int {
        // No book can be over the cap while the whole table is not.
        guard ((try? context.fetchCount(FetchDescriptor<ReadSentenceRecord>())) ?? 0) > maxPerBook else { return 0 }
        let all = (try? context.fetch(FetchDescriptor<ReadSentenceRecord>(sortBy: [SortDescriptor(\.lastReadAt)]))) ?? []
        var referenced = Set(((try? context.fetch(FetchDescriptor<LearningItemSourceRecord>())) ?? []).map(\.sentenceKey))
        guard let quiz = try? context.fetch(FetchDescriptor<QuizQuestionRecord>()),
              let saved = try? context.fetch(FetchDescriptor<TranslationFavoriteRecord>()),
              let states = try? context.fetch(FetchDescriptor<FSRSStateRecord>()) else { return 0 }
        referenced.formUnion(quiz.compactMap(\.sentenceKey))
        referenced.formUnion(states.filter { $0.itemKind == "direct" }.map(\.itemKey))
        let retained = Set(saved.map { ($0.bookID?.uuidString ?? "") + "|" + $0.sourceText })
        var groups: [UUID?: [ReadSentenceRecord]] = [:]
        for row in all { groups[row.bookID, default: []].append(row) }
        var removed = 0
        for (_, rows) in groups {
            var excess = LearningLimits.sentencesToRemove(count: rows.count, maxPerBook: maxPerBook)
            guard excess > 0 else { continue }
            for row in rows where excess > 0 && !referenced.contains(row.sentenceKey) && !retained.contains((row.bookID?.uuidString ?? "") + "|" + row.sourceText) {
                context.delete(row)
                excess -= 1
                removed += 1
            }
        }
        if removed > 0 { try? context.save() }
        return removed
    }

    /// 清空 this book's sentences.
    @discardableResult
    func clearBook(_ bookID: UUID) -> Int {
        let count = (try? context.fetchCount(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate { $0.bookID == bookID }))) ?? 0
        return remove(bookID, count: count)
    }

    /// 清空 all.
    @discardableResult
    func clearAll() -> Int {
        let count = (try? context.fetchCount(FetchDescriptor<ReadSentenceRecord>())) ?? 0
        return remove(nil, count: count)
    }

    private func remove(_ book: UUID?, count: Int) -> Int {
        do {
            try ReadSentenceStore.clear(bookID: book, in: context)
            UserDefaults.standard.set(true, forKey: Self.backfillFlagKey)
            return count
        } catch {
            context.rollback()
            return -1
        }
    }
}
