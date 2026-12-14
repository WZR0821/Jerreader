package com.jerreader.android.learning

import android.content.Context
import com.jerreader.android.lexical.BundledDictionaryStore
import com.jerreader.shared.lexical.ExamTags
import java.text.Normalizer

/** JLPT reference levels by JMdict entry id (`jlpt_levels.tsv`: id TAB 5..1), the same file as shared/data (a test pins the hash). */
class JlptLevelTable(private val levels: Map<Long, Int>) {
    val size: Int get() = levels.size

    /** `N5`..`N1` for a JMdict entry id, or null when the list does not have it. */
    fun level(entryId: Long?): String? = entryId?.let { levels[it] }?.let { "N$it" }

    companion object {
        fun parse(text: String): JlptLevelTable {
            val map = HashMap<Long, Int>()
            for (line in text.lineSequence()) {
                if (line.isBlank() || line.startsWith("#")) continue
                val parts = line.split('\t')
                val id = parts.getOrNull(0)?.trim()?.toLongOrNull() ?: continue
                val level = parts.getOrNull(1)?.trim()?.toIntOrNull()?.takeIf { it in 1..5 } ?: continue
                map[id] = level
            }
            return JlptLevelTable(map)
        }

        fun fromAssets(context: Context): JlptLevelTable =
            context.assets.open(ASSET_NAME).bufferedReader(Charsets.UTF_8).use { parse(it.readText()) }

        const val ASSET_NAME = "jlpt_levels.tsv"
    }
}

/** What the built-in dictionary says about a word: whether it is there (词典确认) and its list level. */
data class WordDictionaryInfo(val confirmed: Boolean, val level: String?)

interface LearningLexicon {
    suspend fun wordInfo(language: String, canonical: String): WordDictionaryInfo
}

/** The bundled JMdict (JLPT by entry id) and ECDICT (exam tags); other languages are not confirmed. */
class BundledLearningLexicon(private val store: BundledDictionaryStore, private val jlpt: JlptLevelTable) : LearningLexicon {
    override suspend fun wordInfo(language: String, canonical: String): WordDictionaryInfo = when (language) {
        "ja" -> store.lookupJapanese(canonical, null)?.let { WordDictionaryInfo(true, jlpt.level(it.entryId)) } ?: WordDictionaryInfo(false, null)
        "en" -> store.lookupEnglish(canonical, null)?.let { WordDictionaryInfo(true, ExamTags.level(it.examTags)) } ?: WordDictionaryInfo(false, null)
        else -> WordDictionaryInfo(false, null)
    }
}

/** Keys of 整理 results (notes/R3-schema.md 第 2、4 节). */
object LearningItemKeys {
    /** NFKC, trimmed; English lower case. */
    fun canonical(language: String, text: String): String {
        val folded = Normalizer.normalize(text, Normalizer.Form.NFKC).trim()
        return if (language == "en") folded.lowercase(java.util.Locale.ROOT) else folded
    }

    fun itemKey(kind: String, language: String, canonical: String) = "$kind|$language|${canonical(language, canonical)}"

    fun grammarKey(language: String, canonical: String) = "$language|${canonical(language, canonical)}"
}
