package com.jerreader.android.backup

import com.jerreader.android.data.FsrsStateEntity
import com.jerreader.android.data.GrammarLevelCacheEntity
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.LearningItemSourceEntity
import com.jerreader.android.data.QuizAnswerEntity
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.data.QuizSetEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.android.learning.FakeLearningAIDao
import com.jerreader.android.learning.LearningAISettingsStore
import com.jerreader.shared.ai.LearningAISettings
import com.jerreader.shared.ai.LearningProactivity
import com.jerreader.shared.learning.ReadSentenceRules
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.10.0 备份: the eight learning-AI arrays round-trip, an older backup (none of them) restores as empty, and a restore merges without overwriting. */
class LearningAIBackupTest {
    private fun sentence(id: String, bookId: String? = "book-1", text: String = "彼は走っている。", seen: Int = 1, first: Long = 10, last: Long = 20) =
        ReadSentenceEntity(
            id, ReadSentenceRules.key(bookId, null, text), bookId, "书", "book", "card", text, "他在跑。", "ja", "zh-Hans", "mock",
            """{"href":"a.xhtml"}""", null, null, null, first, last, seen, false, null
        )

    private fun filled(dao: FakeLearningAIDao) {
        val s = sentence("s1")
        dao.sentences[s.id] = s
        dao.items["i1"] = LearningItemEntity(
            "i1", "word|ja|走る", "word", "ja", "走る", "走って", "はしる", "跑", "N5", "list", true, false, "accepted", "ja|走る", null, 1, 5, 6
        )
        dao.itemSources["is1"] = LearningItemSourceEntity("is1", "word|ja|走る", s.sentenceKey, "走って", "在跑", 7)
        dao.grammarLevels["ja|〜ている"] = GrammarLevelCacheEntity("ja|〜ている", "N5", "ai", "deepseek-flash", 8)
        dao.quizSets["q1"] = QuizSetEntity("q1", 9, """{"count":10}""", "done", 1, true, "deepSeek", "deepseek-flash", 11)
        dao.quizQuestions["qq1"] = QuizQuestionEntity("qq1", "q1", 0, "cloze", "word|ja|走る", s.sentenceKey, """{"a":1}""", "hash-1", "answered", 9)
        dao.quizAnswers["qa1"] = QuizAnswerEntity("qa1", "qq1", "q1", 12, true, false, "known", "[1]", 3_500, null, null)
        dao.fsrs["word|ja|走る"] = FsrsStateEntity("word|ja|走る", "word", "ja|走る", "review", null, 3.5, 5.25, 99_000, 50_000, 4, 1, true, 13)
    }

    @Test fun ratingIdsRemainUniqueAfterResetAndThreeRestores() {
        val codec = com.jerreader.android.learning.WordReviewCodec
        fun answer(t: Long) = com.jerreader.shared.learning.ReviewAnswer(t, true, "old", eventId = "e$t")
        val old = com.jerreader.shared.learning.WordReviewState(answers = listOf(answer(1)), mark = "known", paused = true)
        val archive = codec.encode(old.copy(answers = listOf(answer(1), answer(2)), dueAt = 4321))
        var data = codec.encode(old.resetSchedule())
        repeat(3) {
            data = requireNotNull(codec.restored(data, archive) { "mapped" }.first)
            val state = codec.decode(data)
            org.junit.Assert.assertEquals(listOf("e1", "e2"), state.history.map { it.eventId })
            org.junit.Assert.assertEquals("mapped", state.answers.single().bookId)
            org.junit.Assert.assertEquals(4321L, state.dueAt)
            org.junit.Assert.assertEquals("known", state.mark)
            org.junit.Assert.assertTrue(state.paused)
        }
    }

    @Test fun everyTableSurvivesAWriteAndARead() = runBlocking<Unit> {
        val source = FakeLearningAIDao().also(::filled)
        val json = LearningAIBackup.putInto(JSONObject(), source)
        assertEquals(LearningAIBackup.ARRAY_KEYS.toSet(), json.keys().asSequence().toSet())
        // Through text, as a zip entry would carry it.
        val target = FakeLearningAIDao()
        val restored = LearningAIBackup.restore(JSONObject(json.toString()), target) { it }
        assertEquals(1, restored.sentences)
        assertEquals(1, restored.items)
        assertEquals(6, restored.others)
        assertEquals(source.sentences.values.toList(), target.sentences.values.toList())
        assertEquals(source.items.values.toList(), target.items.values.toList())
        assertEquals(source.itemSources.values.toList(), target.itemSources.values.toList())
        assertEquals(source.grammarLevels.values.toList(), target.grammarLevels.values.toList())
        assertEquals(source.quizSets.values.toList(), target.quizSets.values.toList())
        assertEquals(source.quizQuestions.values.toList(), target.quizQuestions.values.toList())
        assertEquals(source.quizAnswers.values.toList(), target.quizAnswers.values.toList())
        assertEquals(source.fsrs.values.toList(), target.fsrs.values.toList())
        // The queue is temporary: nothing of it is written.
        assertTrue(!json.has("learningTasks"))
    }

    @Test fun anOlderBackupWithNoneOfTheArraysRestoresAsEmpty() = runBlocking<Unit> {
        val target = FakeLearningAIDao()
        val restored = LearningAIBackup.restore(JSONObject("""{"grammarNotes":[],"words":[],"favorites":[],"encounters":[]}"""), target) { it }
        assertEquals(LearningAIBackup.Restored(), restored)
        assertTrue(target.allSentences().isEmpty())
    }

    @Test fun aSentenceThatIsHereKeepsItsRowAndTakesTheLargerCountAndWiderTimes() = runBlocking<Unit> {
        val here = FakeLearningAIDao()
        val local = sentence("local-1", seen = 2, first = 100, last = 300)
        here.sentences[local.id] = local.copy(translatedText = "本机译文")
        val archive = JSONObject().put(
            LearningAIBackup.READ_SENTENCES,
            org.json.JSONArray().put(LearningAIBackup.sentenceJson(sentence("from-archive", seen = 5, first = 50, last = 200)))
        )
        val restored = LearningAIBackup.restore(archive, here) { it }
        assertEquals(0, restored.sentences)
        val row = here.allSentences().single()
        assertEquals("local-1", row.id)
        assertEquals("本机译文", row.translatedText)
        assertEquals(5, row.seenCount)
        assertEquals(50L, row.firstReadAtEpochMillis)
        assertEquals(300L, row.lastReadAtEpochMillis)
    }

    @Test fun aBookThatHasAnotherIdHereMovesItsSentencesAndTheRowsThatNameThem() = runBlocking<Unit> {
        val source = FakeLearningAIDao().also(::filled)
        val json = LearningAIBackup.putInto(JSONObject(), source)
        val target = FakeLearningAIDao()
        LearningAIBackup.restore(json, target) { if (it == "book-1") "book-local" else it }
        val moved = target.allSentences().single()
        assertEquals("book-local", moved.bookId)
        assertEquals(ReadSentenceRules.key("book-local", null, "彼は走っている。"), moved.sentenceKey)
        assertEquals(moved.sentenceKey, target.allItemSources().single().sentenceKey)
        assertEquals(moved.sentenceKey, target.allQuizQuestions().single().sentenceKey)
    }

    @Test fun legacyLinksSurviveWhileOtherLocationsRemainDistinct() = runBlocking<Unit> {
        val target = FakeLearningAIDao().also(::filled)
        val row = sentence("remote")
        suspend fun restore(at: String, id: String) {
            val key = com.jerreader.android.learning.locatedSentenceKey(row.bookId, null, row.sourceText, "ja", "zh-Hans", at, null)
            val from = FakeLearningAIDao()
            from.sentences[id] = row.copy(id = id, sentenceKey = key, locatorJson = at)
            from.fsrs["direct|" + key] = FsrsStateEntity("direct|" + key, "direct", key, "review", null, 3.5, 5.25, 99_000, 50_000, 4, 1, true, 13)
            LearningAIBackup.restore(LearningAIBackup.putInto(JSONObject(), from), target) { it }
        }
        restore(checkNotNull(row.locatorJson), "near")
        assertEquals(1, target.allSentences().size)
        assertTrue(target.fsrs.containsKey("direct|" + row.sentenceKey))
        repeat(2) { restore("""{"href":"b.xhtml"}""", "far") }
        assertEquals(2, target.allSentences().size)
        assertEquals(2, target.allFsrsStates().count { it.itemKind == "direct" })
    }

    @Test fun aRowThatCannotBeReadIsSkippedAndTheRestGoesIn() = runBlocking<Unit> {
        val archive = JSONObject().put(
            LearningAIBackup.QUIZ_SETS,
            org.json.JSONArray().put(JSONObject().put("noId", true)).put(LearningAIBackup.quizSetJson(QuizSetEntity("q9", 1, "{}", "done", 0, false, null, null, null)))
        )
        val target = FakeLearningAIDao()
        LearningAIBackup.restore(archive, target) { it }
        assertEquals(listOf("q9"), target.allQuizSets().map { it.id })
    }

    // 学习与 AI 设置 in the 设置 scope (flat keys, section 11)

    @Test fun theSettingsKeysAreFlatAndHaveTheDocumentedDefaults() {
        val json = LearningAISettingsStore.putInto(JSONObject(), LearningAISettings())
        assertEquals("normal", json.getString("learning.proactivity"))
        assertEquals(200_000L, json.getLong("learning.dailyTokenCap"))
        assertTrue(json.getBoolean("learning.wifiOnly"))
        assertEquals(false, json.getBoolean("learning.queuePaused"))
        assertEquals("", json.getString("learning.modelProviderId"))
        assertEquals("", json.getString("learning.model"))
        assertEquals(false, json.has("learning.sentencesConsent"))
        assertEquals(false, json.getBoolean("review.reminder.enabled"))
        assertEquals(20, json.getInt("review.reminder.hour"))
        assertEquals(0, json.getInt("review.reminder.minute"))
        assertEquals(9, json.length())
    }

    @Test fun settingsRoundTripAndAnOlderBackupLeavesTheCurrentValues() {
        val chosen = LearningAISettings(
            LearningProactivity.Active, 0L, wifiOnly = false, queuePaused = true, modelProviderId = "deepSeek", model = "deepseek-flash",
            sentencesConsent = true, reminderEnabled = true, reminderHour = 7, reminderMinute = 30
        )
        assertEquals(chosen.copy(sentencesConsent = false),
            LearningAISettingsStore.fromBackup(LearningAISettingsStore.putInto(JSONObject(), chosen).put("learning.sentencesConsent", true)))
        // A backup from before 2.10.0 has none of the keys: nothing changes.
        assertEquals(chosen, LearningAISettingsStore.fromBackup(JSONObject("""{"theme":"DARK"}"""), chosen))
        // Out-of-range values are brought back into range.
        val clamped = LearningAISettingsStore.fromBackup(
            JSONObject().put("learning.dailyTokenCap", -5).put("review.reminder.hour", 99).put("review.reminder.minute", -1)
        )
        assertEquals(0L, clamped.dailyTokenCap)
        assertEquals(23, clamped.reminderHour)
        assertEquals(0, clamped.reminderMinute)
        // A proactivity nobody knows (a later version's) is the default.
        assertEquals(LearningProactivity.Normal, LearningAISettingsStore.fromBackup(JSONObject().put("learning.proactivity", "frantic")).proactivity)
    }
}
