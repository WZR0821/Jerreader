package com.jerreader.shared.parity

import com.jerreader.shared.lexical.KanjiWordJoin
import com.jerreader.shared.lexical.TapWordLexicon
import java.io.File
import java.text.Normalizer
import kotlin.test.Test
import kotlin.test.assertEquals

/** Kanji words a platform tokenizer cut go back together; scripts/test_tap_words.swift runs the same cases on iOS. */
class KanjiWordJoinParityTest {
    @Test
    fun cutKanjiWordsComeBackWhole() {
        val lexicon = TapWordLexicon.parse(lexiconText()) { Normalizer.normalize(it, Normalizer.Form.NFKC) }
        for (case in Fixtures.load("kanji_word_join.json").getJSONArray("cases").objects()) {
            val tokens = case.getString("tokens").split("|")
            val text = tokens.joinToString("")
            var at = 0
            val spans = tokens.map { token -> (at to at + token.length).also { at += token.length } }
            val words = KanjiWordJoin.join(text, spans) { lexicon.lookup(it) != 0L }
            assertEquals(
                case.getString("words"),
                words.joinToString("|") { text.substring(it.first, it.second) },
                case.getString("tokens")
            )
        }
    }

    private fun lexiconText(): String {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (path in listOf("data/ja_lexicon.tsv", "shared/data/ja_lexicon.tsv")) {
                val file = File(dir, path)
                if (file.isFile) return file.readText(Charsets.UTF_8)
            }
            dir = dir.parentFile
        }
        error("ja_lexicon.tsv not found")
    }
}
