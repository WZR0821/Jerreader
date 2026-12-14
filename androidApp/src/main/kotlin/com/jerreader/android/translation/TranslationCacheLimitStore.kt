package com.jerreader.android.translation

import android.content.Context

/**
 * 翻译缓存上限 (2.10.0 R3 第二批): the most rows the translation cache keeps; the oldest by last use go first
 * ([TranslationCacheRepository.trimToLimit]). Kept on this device only (not in a backup, as the cache is not).
 * The settings entry comes with the interface batch; this is its storage.
 */
class TranslationCacheLimitStore(context: Context) {
    private val preferences = context.getSharedPreferences("jerreader_translation_cache", Context.MODE_PRIVATE)

    var maxEntries: Int
        get() = preferences.getInt(KEY, DEFAULT).takeIf { it >= 0 } ?: DEFAULT
        set(value) { preferences.edit().putInt(KEY, value.coerceAtLeast(0)).apply() }

    companion object {
        const val KEY = "cache.translation.maxEntries"
        const val DEFAULT = 20_000

        /** What the setting offers; 0 is 不限. */
        val OPTIONS: List<Int> = listOf(5_000, 20_000, 50_000, 0)
    }
}
