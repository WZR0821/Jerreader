package com.jerreader.shared.learning

import kotlin.test.Test
import kotlin.test.assertEquals

/** 读过的句子 key: the three values notes/R3-schema.md 第 15 节 pins for both ends. */
class ReadSentenceRulesTest {
    private val book = "11111111-2222-3333-4444-555555555555"

    @Test fun theKeysMatchTheValuesBothEndsAgreedOn() {
        assertEquals("f7d20825636d08aa62988a44ecd89fede44da5fe194c8a1db2e9fce7799f61be", ReadSentenceRules.key(book, null, "猫が 好き。"))
        assertEquals("a0d97ba69362de60aab240f70673c5696245aced34da41244a0440781f87e937", ReadSentenceRules.key(null, 3, "Hello,  world"))
        // e + combining acute is é once composed, and the key is the composed text's.
        assertEquals("34a720524b4b6ff1eff2389e1738c9e1c69cf389ad785a321a9672b015703b86", ReadSentenceRules.key(book, null, "é"))
        assertEquals(ReadSentenceRules.key(book, null, "é"), ReadSentenceRules.key(book, null, "é"))
    }

    @Test fun whiteSpaceDoesNotChangeTheKeyButTheBookAndThePageDo() {
        val key = ReadSentenceRules.key(book, null, "猫が好き。")
        assertEquals(key, ReadSentenceRules.key(book, null, " 猫が\n好き。 "))
        assertEquals(key, ReadSentenceRules.key(book, null, "猫が　好き。"))
        assert(key != ReadSentenceRules.key("other", null, "猫が好き。"))
        assert(key != ReadSentenceRules.key(book, 0, "猫が好き。"))
    }

    @Test fun theStoredTextIsTrimmedComposedAndFolded() {
        assertEquals("彼は 走っている。", ReadSentenceRules.storedText("  彼は \n\t 走っている。 "))
        assertEquals("é", ReadSentenceRules.storedText("é"))
        assertEquals("", ReadSentenceRules.storedText(" \n "))
    }
}
