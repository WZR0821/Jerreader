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
        targetLanguage: LanguageCode
    ) -> Bool {
        let key = Self.favoriteKey(
            bookID: bookID,
            sourceText: sourceText,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage
        )
        return record(for: key) != nil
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
        let key = Self.favoriteKey(
            bookID: bookID,
            sourceText: result.sourceText,
            sourceLanguage: result.sourceLanguage,
            targetLanguage: result.targetLanguage
        )

        if isFavorite {
            if let record = record(for: key) {
                record.sourceText = result.sourceText
                record.translatedText = result.translatedText
                record.providerIdentifier = result.providerIdentifier
                record.bookTitle = bookTitle
                record.locatorJSON = locatorJSON
                if let comic {
                    record.sourceKindRawValue = LearningSourceKind.comic.rawValue
                    record.pageIndex = comic.pageIndex
                    record.regionJSON = comic.regionJSON ?? record.regionJSON
                }
                record.updatedAt = Date()
            } else {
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
                modelContext.insert(created)
            }
        } else if let record = record(for: key) {
            let crop = record.cropFileName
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
        modelContext.delete(record)
        try modelContext.save()
        if let crop { WordEncounterStore.releaseCrops([crop], media: media, in: modelContext) }
    }

    /// Gives a comic favorite saved without a crop its crop, made in the
    /// background (2.7.0 §2.4). Failing only logs: the favorite is saved.
    func attachCrop(_ jpeg: Data, bookID: UUID, result: TranslationResult) {
        let key = Self.favoriteKey(
            bookID: bookID,
            sourceText: result.sourceText,
            sourceLanguage: result.sourceLanguage,
            targetLanguage: result.targetLanguage
        )
        guard let record = record(for: key), record.cropFileName == nil,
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

    private func record(for key: String) -> TranslationFavoriteRecord? {
        let descriptor = FetchDescriptor<TranslationFavoriteRecord>(
            predicate: #Predicate { record in
                record.favoriteKey == key
            }
        )
        return try? modelContext.fetch(descriptor).first
    }
}
