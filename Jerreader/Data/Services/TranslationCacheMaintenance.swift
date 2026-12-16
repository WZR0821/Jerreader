import Foundation
import SwiftData

// 2.10.0 (R3 batch 2): 翻译缓存上限和清理, the Swift side of Android's
// TranslationCacheRepository.trimToLimit / clear and TranslationCacheLimitStore.
// The oldest rows by last use go first, down to 90% of the limit, so the next
// writes do not trim again at once. The limit stays on this device (not in a
// backup, as the cache is not); the settings entry comes with the interface batch.

/// 翻译缓存上限: the most rows the cache keeps, 0 = no limit.
enum TranslationCacheLimitStore {
    static let key = "cache.translation.maxEntries"

    static var maxEntries: Int {
        get {
            let defaults = UserDefaults.standard
            guard defaults.object(forKey: key) != nil else { return LearningLimits.defaultTranslationCacheEntries }
            let value = defaults.integer(forKey: key)
            return value >= 0 ? value : LearningLimits.defaultTranslationCacheEntries
        }
        set { UserDefaults.standard.set(max(0, newValue), forKey: key) }
    }

    /// What the setting offers; 0 is 不限.
    static let options = LearningLimits.translationCacheOptions
}

extension TranslationCacheStore {
    func entryCount() -> Int {
        (try? modelContext.fetchCount(FetchDescriptor<TranslationCacheRecord>())) ?? 0
    }

    /// Removes the rows used longest ago until the cache is at 90% of `limit`. A limit of 0 or less keeps everything.
    /// Returns how many rows went.
    @discardableResult
    func trimToLimit(_ limit: Int = TranslationCacheLimitStore.maxEntries) -> Int {
        var remaining = LearningLimits.cacheRowsToRemove(total: entryCount(), limit: limit)
        var removed = 0
        while remaining > 0 {
            var descriptor = FetchDescriptor<TranslationCacheRecord>(sortBy: [
                SortDescriptor(\.lastAccessedAt), SortDescriptor(\.cacheKey),
            ])
            descriptor.fetchLimit = min(remaining, 400)
            let rows = (try? modelContext.fetch(descriptor)) ?? []
            if rows.isEmpty { break }
            for row in rows { modelContext.delete(row) }
            try? modelContext.save()
            removed += rows.count
            remaining -= rows.count
        }
        return removed
    }

    /// 清空翻译缓存 (the 讲解 rows too: they live in the same table). Returns how many rows went.
    @discardableResult
    func clear() -> Int {
        let count = entryCount()
        do {
            try modelContext.transaction {
                if modelContext.container.schema.entities.contains(where: { $0.name == "LearningLink" }) {
                    for link in try modelContext.fetch(FetchDescriptor<LearningLink>()) where link.key.hasPrefix("cache:") {
                        modelContext.delete(link)
                    }
                }
                try modelContext.delete(model: TranslationCacheRecord.self)
            }
            return count
        } catch {
            modelContext.rollback()
            return 0
        }
    }
}
