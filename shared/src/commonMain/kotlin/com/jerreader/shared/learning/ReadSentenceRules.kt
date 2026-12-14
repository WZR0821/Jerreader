package com.jerreader.shared.learning

import com.jerreader.shared.translation.canonicallyComposed

/**
 * 读过的句子 rules (2.10.0 R3 地基, notes/R3-schema.md 第 1 节), the same on iOS: the key of a sentence and its
 * stored text. A sentence read again in the same book at the same place is the same row.
 */
object ReadSentenceRules {
    /**
     * SHA-256 hex of `bookId|pageIndex|text`: an empty string for a missing bookId or pageIndex, the text in NFC
     * with every white space removed, UTF-8 (the way [WordEncounterRules.key] does it, without a lookupKey).
     */
    fun key(bookId: String?, pageIndex: Int?, text: String): String {
        val squeezed = canonicallyComposed(text).filterNot { it.isWhitespace() }
        val raw = "${bookId.orEmpty()}|${pageIndex?.toString().orEmpty()}|$squeezed"
        return Sha256.hex(raw.encodeToByteArray())
    }

    /** The text as stored: trimmed, NFC, each run of white space one space (as the translation cache normalises). */
    fun storedText(text: String): String {
        val composed = canonicallyComposed(text.trim())
        val out = StringBuilder(composed.length)
        var inSpace = false
        for (ch in composed) {
            if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
                if (!inSpace) out.append(' ')
                inSpace = true
            } else {
                out.append(ch)
                inSpace = false
            }
        }
        return out.toString()
    }
}
