package com.jerreader.android.learning

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 新用户演示 (2.10.0 R3 第一组补齐): the same data as iOS, offered under the same conditions, and cleared again. */
class DemoLearningSeedTest {
    private class Flag : DemoFlag {
        var on = false
        override fun isSet() = on
        override fun set() { on = true }
    }

    private val dao = FakeLearningAIDao()
    private val flag = Flag()
    private var ids = 0
    private val seed = DemoLearningSeed(dao, flag, transaction = { it() }, clock = { 5_000L }, newId = { "id${++ids}" })

    @Test fun seedMakesSixSentencesEightSuggestedItemsAndThreeQuestions() = runBlocking {
        seed.seed()
        assertEquals(6, dao.sentences.size)
        assertTrue(dao.sentences.values.all { it.providerIdentifier == "demo" && it.bookId == null && it.unknownOrigin })
        assertEquals(8, dao.items.size)
        assertEquals(6, dao.items.values.count { it.kind == "word" })
        assertEquals(2, dao.items.values.count { it.kind == "grammar" })
        assertTrue(dao.items.values.all { it.status == "suggested" && it.sourceCount == 1 })
        assertEquals(listOf("手紙"), dao.items.values.filter { it.isHomograph }.map { it.canonical })
        assertEquals("N2", dao.items.values.single { it.canonical == "〜にもかかわらず" }.level)
        assertEquals("ai", dao.items.values.single { it.canonical == "〜にもかかわらず" }.levelSource)
        assertEquals(8, dao.itemSources.size)
        val set = dao.quizSets.values.single()
        assertEquals("ready", set.status)
        assertEquals(3, set.questionCount)
        assertEquals("{\"source\":\"demo\"}", set.scopeJson)
        val questions = dao.quizQuestions.values.sortedBy { it.position }
        assertEquals(listOf("word_meaning", "cloze", "sentence_order"), questions.map { it.type })
        assertEquals(listOf("demo|word|ja|散歩", "demo|word|ja|約束", "demo|grammar|ja|〜にもかかわらず"), questions.map { it.itemKey })
        // Every stored stem reads as a question the quiz page can play.
        assertTrue(questions.all { QuizQuestionView.parse(it.type, it.payloadJson) != null })
        assertTrue(flag.on)
    }

    @Test fun theButtonIsOfferedOnlyWithNothingOrganisedNoAiAndNoDemoBefore() = runBlocking {
        assertTrue(seed.isOffered(aiConfigured = false))
        assertFalse(seed.isOffered(aiConfigured = true))
        seed.seed()
        assertFalse(seed.isOffered(aiConfigured = false))
        assertTrue(seed.hasDemo())
    }

    @Test fun clearTakesTheDemoAwayAndTheButtonDoesNotComeBack() = runBlocking {
        seed.seed()
        seed.clear()
        assertEquals(0, dao.sentences.size)
        assertEquals(0, dao.items.size)
        assertEquals(0, dao.itemSources.size)
        assertEquals(0, dao.quizSets.size)
        assertEquals(0, dao.quizQuestions.size)
        assertFalse(seed.hasDemo())
        assertFalse(seed.isOffered(aiConfigured = false))
    }

    @Test fun clearLeavesAnythingElseAlone() = runBlocking {
        seed.seed()
        val other = dao.items.values.first().copy(id = "mine", itemKey = "word|ja|犬", canonical = "犬", status = "accepted")
        dao.items[other.id] = other
        seed.clear()
        assertEquals(listOf("word|ja|犬"), dao.items.values.map { it.itemKey })
        assertNotNull(dao.items["mine"])
    }

    @Test fun noDemoCannotDeleteAnotherSourceWithTheSameKey() = runBlocking {
        seed.seed()
        val row = dao.items.values.first { it.canonical == "散歩" }
        dao.sentences.clear()
        dao.quizSets.clear()
        dao.quizQuestions.clear()
        dao.itemSources.clear()
        dao.items.clear()
        dao.items[row.id] = row
        flag.on = false
        seed.seed()
        seed.clear()
        assertEquals(row, dao.items.values.single())
        assertFalse(flag.on)
    }

    @Test fun clearUnderstandsRestoredKeysAndLeavesEditedLinksAlone() = runBlocking {
        seed.seed()
        val sentence = dao.sentences.values.first { it.pageIndex == 0 }
        val key = com.jerreader.shared.learning.ReadSentenceRules.key(null, 0, sentence.sourceText)
        dao.sentences[sentence.id] = sentence.copy(sentenceKey = key)
        val source = dao.itemSources.values.first { it.sentenceKey == sentence.sentenceKey }
        dao.itemSources[source.id] = source.copy(sentenceKey = key)
        val edited = dao.itemSources.values.first { it.itemKey == "demo|word|ja|手紙" }
        dao.itemSources[edited.id] = edited.copy(senseNote = "个人笔记")
        seed.clear()
        assertEquals("个人笔记", dao.itemSources.values.single().senseNote)
        assertEquals("手紙", dao.items.values.single().canonical)
        assertEquals(1, dao.sentences.size)
        assertFalse(seed.hasDemo())
    }
}
