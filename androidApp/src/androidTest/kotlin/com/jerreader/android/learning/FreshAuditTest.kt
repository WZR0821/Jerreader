package com.jerreader.android.learning

import android.content.Context
import com.jerreader.android.data.BookEntity
import com.jerreader.android.data.TranslationCacheEntity
import com.jerreader.android.translation.MockStructuredAI
import com.jerreader.shared.ai.AITask
import com.jerreader.shared.ai.AITaskStatus
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.QuizPlanner
import com.jerreader.shared.ai.QuizScope
import com.jerreader.shared.ai.QuizTextGate
import com.jerreader.shared.ai.StrictJson
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.TranslationResult
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.LearningItemSourceEntity
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.data.QuizSetEntity
import com.jerreader.android.data.ReadSentenceEntity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.10.0 R3 界面批 on the real Room: 确认卡 accept (a WordLookup that is a favorite, `lookupKey` written back) and dismiss,
 * and 做题 (answer rows, the question state, the review entry for a word and for a grammar point, 题目有问题).
 * Needs a device; run after the merge.
 */
class FreshAuditTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: JerreaderDatabase
    private lateinit var records: LearningRecordRepository
    private lateinit var actions: LearningItemActions
    private lateinit var quiz: QuizRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java).build()
        records = LearningRecordRepository(db.learningDao(), media = null, fsrs = FsrsReviewService(db.learningAiDao()), database = db)
        actions = LearningItemActions(db.learningAiDao(), records)
        quiz = QuizRepository(db.learningAiDao(), records, actions)
    }

    @After fun tearDown() { db.close() }

    private val dao get() = db.learningAiDao()
    private fun demo() = DemoLearningSeed(db, object : DemoFlag {
        override fun isSet() = false
        override fun set() {}
    })
    @Test fun revokingAndReopeningSettingsCannotRestoreAutomaticQuiz() {
        val name = "temporary-learning-" + java.util.UUID.randomUUID()
        try {
            val store = LearningAISettingsStore(context, name)
            org.junit.Assert.assertNull(store.sensePermission())
            store.update { it.copy(sentencesConsent = true, autoQuiz = true, wifiOnly = false,
                savesHistory = true, proactivity = com.jerreader.shared.ai.LearningProactivity.Normal) }
            val old = requireNotNull(store.sensePermission())
            assertTrue(store.allowsAutomatic(quiz = true))
            store.update { it.copy(sentencesConsent = false) }
            org.junit.Assert.assertNull(store.sensePermission())
            val restored = LearningAISettingsStore(context, name)
            restored.update { it.copy(sentencesConsent = true) }
            assertTrue(requireNotNull(restored.sensePermission()) > old)
            org.junit.Assert.assertFalse(restored.allowsAutomatic(quiz = true))
            org.junit.Assert.assertFalse(restored.current().autoQuiz)
            restored.update { it.copy(queuePaused = true) }
            org.junit.Assert.assertNull(restored.sensePermission())
        } finally { context.deleteSharedPreferences(name) }
    }

    @Test fun staleDirectGradeSkipsWithoutAnotherAnswer() = runBlocking<Unit> {
        val now = System.currentTimeMillis()
        val result = TranslationResult("雨停了。", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "offline")
        val line = com.jerreader.android.ui.PracticeLine("雨がやんだ。", result)
        val grade = com.jerreader.shared.review.ReviewGrade.Known
        org.junit.Assert.assertFalse(line.grade(db, grade, true, false, null, "missing"))
        dao.upsertFsrsState(FsrsRows.row("direct", line.key, com.jerreader.shared.review.Fsrs.newCard(now - 60000), 0, 0, false, now))
        assertTrue(line.grade(db, grade, true, false, null, "first"))
        val first = requireNotNull(dao.fsrsState("direct|" + line.key))
        assertEquals(1, first.reps)
        org.junit.Assert.assertFalse(line.grade(db, grade, true, false, null, "second"))
        assertEquals(first, dao.fsrsState("direct|" + line.key))
        assertNotNull(dao.quizSet("first"))
        org.junit.Assert.assertNull(dao.quizSet("second"))
        org.junit.Assert.assertNull(dao.quizSet("missing"))
    }

    @Test fun resettingOnlyClearsTheScheduleAndKeepsOneFormalEvent() = runBlocking<Unit> {
        demo().seed()
        val key = requireNotNull(actions.accept(dao.allItems().first { it.canonical == "散歩" }).lookupKey)
        val snapshot = requireNotNull(records.lookupRecord(key))
        val graded = requireNotNull(records.gradeWord(key, com.jerreader.shared.learning.ReviewGrade.UNKNOWN, 1000, expected = snapshot))
        org.junit.Assert.assertNull(records.gradeWord(key, com.jerreader.shared.learning.ReviewGrade.UNKNOWN, 1001, expected = snapshot))
        assertEquals(1, dao.fsrsState("word|$key")!!.reps)
        assertNotNull(graded.answers.single().eventId)
        assertNotNull(dao.fsrsState("word|$key"))
        records.saveReview(key, graded.copy(paused = true, mark = "known"))
        repeat(2) { records.resetSchedule(key) }
        val row = requireNotNull(db.learningDao().word(key))
        val state = WordReviewCodec.decode(row.reviewJson)
        assertTrue(row.isFavorite && state.paused && state.mark == "known")
        assertEquals(graded.answers, state.history)
        assertTrue(state.answers.isEmpty())
        org.junit.Assert.assertNull(dao.fsrsState("word|$key"))
    }

    @Test fun realSourceSurvivesDemoClear() = runBlocking<Unit> {
        val seed = demo()
        seed.seed()
        val key = dao.allQuizQuestions().first { it.position == 0 }.itemKey!!
        dao.insertSentenceIgnoringExisting(ReadSentenceEntity("real", "realKey", "book", "书", "book", "card", "今朝散歩した。", "译", "ja", "zh-Hans", "offline", "p", null, null, null, 1, 1, 1, false, null))
        dao.insertItemSourceIgnoringExisting(LearningItemSourceEntity("realSrc", key, "realKey", "散歩", "散步", 2))
        dao.updateItem(dao.itemByKey(key)!!.copy(sourceCount = 2, status = "accepted"))
        assertEquals(2, dao.sourcesOf(key).size)
        seed.clear()
        assertEquals("real sources after clear", 1, dao.sourcesOf(key).size)
        assertNotNull(dao.itemByKey(key))
    }
    @Test fun dueDemoSurvivesNeitherCleanupNorDatabaseReopening() = runBlocking<Unit> {
        for (sameName in listOf(false, true)) {
            val name = "demo-reopen-" + java.util.UUID.randomUUID()
            val flag = object : DemoFlag {
                var used = false
                override fun isSet() = used
                override fun set() { used = true }
            }
            fun open() = Room.databaseBuilder(context, JerreaderDatabase::class.java, name).build()
            val expected = if (sameName) 1 else 0
            val temp = open()
            try {
                try {
                    val ai = temp.learningAiDao()
                    val words = temp.learningDao()
                    val repo = LearningRecordRepository(words, media = null, fsrs = FsrsReviewService(ai), database = temp)
                    val act = LearningItemActions(ai, repo)
                    val sets = QuizRepository(ai, repo, act, database = temp)
                    val seed = DemoLearningSeed(temp, flag)
                    if (sameName) {
                        // Obtain an isolated real record before creating any demo rows in this store.
                        demo().seed()
                        val sample = dao.allItems().first { it.canonical == "散歩" }
                        val fixtureKey = requireNotNull(actions.accept(sample).lookupKey)
                        val original = requireNotNull(db.learningDao().word(fixtureKey))
                        words.upsertWord(original.copy(lookupKey = "ja|散歩", providerIdentifier = "real", definitionsText = "真实同名收藏",
                            lookupCount = 7, reviewJson = null))
                    }
                    assertTrue(seed.isOffered(false))
                    seed.seed()
                    val key = requireNotNull(act.accept(ai.allItems().first { it.canonical == "散歩" }).lookupKey)
                    val group = requireNotNull(sets.open(ai.allQuizSets().single().id))
                    sets.answer(group.questions.first(), false, false, "wrong", 100, waitForFeedback = true)
                    assertEquals(1, ai.allQuizAnswers().size)
                    assertTrue(temp.sessionDao().answers(DemoLearningSeed.DEMO_SCOPE_JSON).first().isEmpty())
                    val start = System.currentTimeMillis() - 1200000L
                    repo.gradeWord(key, com.jerreader.shared.learning.ReviewGrade.UNKNOWN, start)
                    val due = requireNotNull(ai.fsrsState("word|$key")).dueAtEpochMillis
                    assertTrue(due > start && due < System.currentTimeMillis())
                    assertEquals(expected, repo.reviewCandidates().size)
                    val archive = com.jerreader.android.backup.LearningAIBackup.putInto(org.json.JSONObject(), ai)
                    assertTrue(!archive.toString().contains("demo|"))
                    assertEquals(0, archive.getJSONArray("quizSets").length())
                    seed.clear()
                    seed.clear()
                } finally { temp.close() }
                val reopened = open()
                try {
                    val ai = reopened.learningAiDao()
                    val seed = DemoLearningSeed(reopened, flag)
                    org.junit.Assert.assertFalse(seed.hasDemo())
                    org.junit.Assert.assertFalse(seed.isOffered(false))
                    assertTrue(ai.allSentences().isEmpty() && ai.allItems().isEmpty() && ai.allItemSources().isEmpty())
                    assertTrue(ai.allQuizSets().isEmpty() && ai.allQuizQuestions().isEmpty() && ai.allQuizAnswers().isEmpty())
                    assertTrue(ai.allFsrsStates().isEmpty())
                    val words = reopened.learningDao().allWords()
                    assertEquals(expected, words.size)
                    if (sameName) {
                        assertEquals("真实同名收藏", words.single().definitionsText)
                        assertEquals(7, words.single().lookupCount)
                        assertTrue(words.single().isFavorite)
                    }
                    val exported = com.jerreader.android.backup.LearningAIBackup.putInto(org.json.JSONObject(), ai)
                    assertTrue(!exported.toString().contains("demo|"))
                    assertEquals(0, exported.getJSONArray("quizSets").length())
                } finally { reopened.close() }
            } finally { context.deleteDatabase(name) }
        }
    }

    @Test fun demoDoesNotChangeOrExportARealFavoriteWithTheSameName() = runBlocking<Unit> {
        val seed = demo()
        seed.seed()
        val item = dao.allItems().first { it.canonical == "散歩" }
        val key = checkNotNull(actions.accept(item).lookupKey)
        assertTrue(key.startsWith("demo|"))
        val words = db.learningDao()
        val real = checkNotNull(words.word(key)).copy(lookupKey = "ja|散歩", providerIdentifier = "real",
            definitionsText = "真实收藏", lookupCount = 7)
        words.upsertWord(real)
        records.gradeWord(key, com.jerreader.shared.learning.ReviewGrade.UNKNOWN, 5000)
        assertNotNull(dao.fsrsState("word|$key"))
        val exported = com.jerreader.android.backup.LearningAIBackup.putInto(org.json.JSONObject(), dao)
        assertTrue(!exported.toString().contains("demo|"))
        assertEquals(0, exported.getJSONArray("quizSets").length())
        seed.clear()
        seed.clear()
        assertEquals(listOf(real), words.allWords())
        assertTrue(dao.allFsrsStates().isEmpty())
        assertTrue(dao.allItems().isEmpty())
        assertTrue(dao.allQuizSets().isEmpty())
    }

    @Test fun quizSelectionDueUndoAndRetryKeepTheOriginalSheet() = runBlocking<Unit> {
        val repo = QuizRepository(dao, records, actions, database = db)
        val review = QuizReview(db, com.jerreader.android.lexical.BundledDictionaryStore.get(context))
        val stamp = System.currentTimeMillis()
        val set = QuizSetEntity("original", stamp, "{}", "doing", 3, false, null, null, null)
        val payloads = listOf(
            """{"type":"word_meaning","kind":"w","focus":"任せて","source":"ここは私に任せて。","translation":"明天回去。","options":["回去","飞","跑","睡"],"answer":0,"y":"回到原处。"}""",
            """{"type":"word_meaning","kind":"m","source":"雨が降った。","translation":"下雨了。","options":["下雨了。","晴天","台风","打雷"],"answer":0,"y":"过去式。"}""",
            """{"type":"cloze","kind":"c","source":"本を読んだ。","translation":"读过书。","options":["本","海","天","雲"],"answer":0,"y":"读书。"}"""
        )
        val questions = payloads.mapIndexed { i, payload ->
            QuizQuestionEntity("q$i", set.id, i, if (i == 2) "cloze" else "word_meaning", null, null, payload, "h$i", "pending", stamp)
        }
        dao.insertQuizSetsIgnoringExisting(listOf(set))
        dao.insertQuizQuestionsIgnoringExisting(questions)
        questions.forEach { q -> repo.answer(q, q.position == 2, q.position == 2, "choice", 40) }
        val candidates = review.candidates(set.id)
        assertEquals(3, candidates.size)
        assertEquals("收这个词：任せる", candidates[0].preview)
        assertEquals("收这句：雨が降った。", candidates[1].preview)
        assertNotNull(candidates[0].entry?.reading)
        assertNotNull(candidates[0].entry?.partOfSpeech)
        assertEquals(0, records.reviewCounts().due)
        val undo = review.add(listOf(candidates.first()), stamp)
        assertEquals(1, records.reviewCounts().dueWords)
        assertEquals(0, records.reviewCounts().dueSentences)
        val kept = checkNotNull(db.learningDao().word("ja|任せる"))
        undo.undo()
        org.junit.Assert.assertNull(db.learningDao().word("ja|任せる"))
        assertEquals(0, records.reviewCounts().due)
        val custom = kept.copy(lookupKey = "ja|ルカさん", lemma = null, surfaceForm = "ルカさん", reviewJson = null)
        db.learningDao().upsertWord(custom)
        val linked = candidates.first().copy(word = custom, entry = null)
        assertEquals("收这个词：ルカさん", linked.preview)
        val restore = review.add(listOf(linked), stamp)
        assertEquals(listOf(custom.lookupKey), db.learningDao().allWords().map { it.lookupKey })
        restore.undo()
        assertEquals(custom, db.learningDao().word(custom.lookupKey))
        review.add(listOf(candidates[1]), stamp)
        val key = db.learningDao().allTranslationFavorites().single().favoriteKey
        val before = checkNotNull(records.gradeFavorite(key, com.jerreader.shared.learning.ReviewGrade.KNOWN, stamp))
        val schedule = checkNotNull(dao.fsrsState("sentence|$key"))
        val second = review.add(listOf(candidates[1]), stamp)
        assertEquals(1, records.reviewCounts().dueSentences)
        assertEquals(schedule.stability, dao.fsrsState("sentence|$key")?.stability)
        second.undo()
        assertEquals(before, WordReviewCodec.decode(db.learningDao().translationFavorite(key)?.reviewJson))
        assertEquals(schedule, dao.fsrsState("sentence|$key"))
        val stale = review.add(listOf(candidates[1]), stamp)
        val graded = records.gradeFavorite(key, com.jerreader.shared.learning.ReviewGrade.KNOWN, stamp + 1000)
        val current = dao.fsrsState("sentence|$key")
        stale.undo()
        assertEquals(graded, WordReviewCodec.decode(db.learningDao().translationFavorite(key)?.reviewJson))
        assertEquals(current, dao.fsrsState("sentence|$key"))
        val retry = checkNotNull(repo.retryWrong(set.id))
        assertEquals(2, dao.quizQuestionsOfSet(retry).size)
        assertEquals(payloads, dao.quizQuestionsOfSet(set.id).map { it.payloadJson })
        assertEquals(3, dao.quizAnswersOfSet(set.id).size)
        assertEquals(set.id, db.sessionDao().value("quizRetry:$retry"))
    }

    @Test fun unstartedScreeningAndExplicitReportSurviveBackup() = runBlocking<Unit> {
        val repo = QuizRepository(dao, records, actions, database = db)
        val set = QuizSetEntity("old", 100L, "{}", "doing", 2, false, null, null, null)
        val bad = QuizQuestionEntity("bad", set.id, 0, "word_meaning", null, null,
            """{"type":"word_meaning","sentence":"オレも遅刻w","options":["我也迟到了呀w","我也迟到了w","甲","乙"],"answer":0}""",
            "bad", "pending", 100L)
        val good = bad.copy(id = "good", position = 1, questionHash = "good", payloadJson =
            """{"type":"word_meaning","sentence":"明日は帰る。","options":["明天回去","今天回去","他要睡了","没有回去"],"answer":0}""")
        dao.insertQuizSetsIgnoringExisting(listOf(set))
        dao.insertQuizQuestionsIgnoringExisting(listOf(bad, good))
        assertEquals(2, checkNotNull(repo.open(set.id)).questions.size)
        dao.updateQuizSetStatus(set.id, "ready", null)
        assertEquals(listOf(good.id), checkNotNull(repo.open(set.id)).questions.map { it.id })
        assertTrue(db.sessionDao().blockedSources().isEmpty())
        repo.remove(good)
        val backup = com.jerreader.android.backup.LearningAIBackup
        val exported = backup.putInto(org.json.JSONObject(), dao, db)
        val restored = Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java).build()
        try {
            backup.restore(exported, restored.learningAiDao(), database = restored) { it }
            assertEquals(listOf(com.jerreader.shared.ai.QuizTextGate.blockedKey("明日は帰る。")), restored.sessionDao().blockedSources())
        } finally { restored.close() }
    }

    @Test fun scoreExcludesReportedQuestion() = runBlocking<Unit> {
        demo().seed()
        val session = quiz.open(dao.allQuizSets().single().id)!!
        for (q in session.questions) quiz.answer(q, true, false, "ok", 800)
        quiz.remove(session.questions.first())
        val r = quiz.finish(session.set.id)
        assertEquals("correct=${r.correct}, total=${r.total}", 2, r.correct)
    }
    @Test fun cacheExcludesExplanationAndFollowsLastTap() = runBlocking<Unit> {
        val stored = com.jerreader.android.data.TranslationCacheEntity("1","雨がやんだ。","JAPANESE","CHINESE_SIMPLIFIED",
            "mock","雨停了。","offline",1,2)
        val cache = db.translationCacheDao()
        cache.upsert(stored)
        cache.upsert(stored.copy(cacheKey = "2", normalizedSourceText = "空", translatedText = "天", lastAccessedAtEpochMillis = 4))
        cache.upsert(stored.copy(cacheKey = "3", serviceNamespace = "a|explain|b", lastAccessedAtEpochMillis = 10))
        assertEquals(listOf("2", "1"), dao.practiceCache().first().map { it.cacheKey })
        cache.touch("1", 11)
        assertEquals(listOf("1", "2"), dao.practiceCache().first().map { it.cacheKey })
        assertEquals(0, dao.recentTranslations().first().size)
        cache.clear()
        assertTrue(dao.practiceCache().first().isEmpty())
    }

    @Test fun oldIndependentScheduleFollowsFavoriteAndComesBackWithoutReset() = runBlocking<Unit> {
        val source = ReadSentenceEntity("s", "s", "a", "A", "comic", "card", "雨だ。", "下雨了。",
            "ja", "zh-Hans", "offline", null, 4, null, null, 1, 2, 1, false, null)
        dao.insertSentenceIgnoringExisting(source)
        val old = com.jerreader.android.data.FsrsStateEntity("direct|s", "direct", "s", "review",
            null, 1.0, 5.0, 5500L, 1000L, 2, 0, false, 2000L)
        dao.upsertFsrsState(old)
        upgradeLearning(db)
        val result = TranslationResult("下雨了。", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "offline")
        repeat(2) {
            val key = records.saveTranslationFavorite("雨だ。", result, "a", pageIndex = 4)
            assertEquals("sentence|$key", dao.allFsrsStates().single().stateKey)
            assertEquals(5500L, WordReviewCodec.decode(db.learningDao().translationFavorite(key)!!.reviewJson).dueAt)
            val candidate = records.reviewCandidates().single()
            assertTrue(!candidate.isNew && !candidate.isDue(5499L) && candidate.isDue(5500L))
            records.deleteTranslationFavorite(key)
            assertEquals(old, dao.allFsrsStates().single())
        }
    }

    // Exercise the Android ICU matcher as well as the host quiz_quality.json fixtures.
    @Test fun brokenQuizOnAndroidKeepsOnlyIntactRows() {
        val broken = """{"x":[{"i":0,"a":"a } b"}, {"i":1,"t":broken}, {"i":2,"a":"c"}]}"""
        val expected = checkNotNull(StrictJson.parse("""{"x":[{"i":0,"a":"a } b"},{"i":2,"a":"c"}]}"""))
        for (reply in listOf(broken, "```json\n$broken\n```\n")) {
            assertEquals(expected, QuizTextGate.recover(reply))
        }
        assertNull(QuizTextGate.recover("""{"x":[{"i":1,"t":broken}]}"""))
    }

    @Test fun twoSourcesSendOnlySelectedOriginsAndDoNotRetry() = runBlocking<Unit> {
        val book = BookEntity(id = "a", title = "A", author = null, language = "ja", publicationFileName = "a.cbz",
            coverFileName = null, fingerprint = "a", fileSize = 1, publicationLastModified = 1,
            importedAtEpochMillis = 1, lastOpenedAtEpochMillis = null, locatorJson = null, preferencesJson = null, sourceFormat = "comic")
        db.bookDao().insertIgnoringExisting(listOf(book, book.copy(id = "b", fingerprint = "b", publicationFileName = "b.cbz")))
        val sample = TranslationCacheEntity("1","今朝は雨だ。","JAPANESE","CHINESE_SIMPLIFIED","mock","下雨了。","offline",1,2)
        val cache = db.translationCacheDao()
        cache.upsert(sample)
        cache.upsert(sample.copy(cacheKey = "2", normalizedSourceText = "これは秘密だ。"))
        cache.upsert(sample.copy(cacheKey = "3", normalizedSourceText = "これは無所属。"))
        cache.upsert(sample.copy(cacheKey = "4", normalizedSourceText = "これは整頁。"))
        cache.upsert(sample.copy(cacheKey = "5", normalizedSourceText = "雨だ。"))
        val first = ReadSentenceEntity("x","line-a","a","A","comic","card","今朝は雨だ。","下雨了。","ja","zh-Hans",
            "offline",null,4,null,null,1,2,1,false,null)
        dao.insertSentenceIgnoringExisting(first)
        dao.insertSentenceIgnoringExisting(first.copy(id = "y", sentenceKey = "line-b", bookId = "b", sourceText = "これは秘密だ。"))
        dao.insertSentenceIgnoringExisting(first.copy(id = "z", sentenceKey = "line-page", origin = "page", sourceText = "これは整頁。"))
        upgradeLearning(db)
        assertEquals("line-a", db.sessionDao().value("cache:1:line-a"))
        val pool = QuizSources(db)
        assertEquals(3, pool.seeds(QuizScope(), 100).size)
        assertEquals(2, pool.seeds(QuizScope(), 100, automatic = true).size)
        val scope = QuizScope(bookId = "a")
        assertTrue(pool.seeds(scope.copy(source = "favorites"), 100).isEmpty())
        assertTrue(pool.seeds(scope.copy(bookId = ""), 100).isEmpty())
        val ai = MockStructuredAI { request ->
            if (request.system == com.jerreader.shared.ai.QuizAuthorPrompt.AUDIT) null
            else """{"x":[{"i":0,"t":"w","f":"雨","a":"雨","d":["雪","风","阳光"],"y":"描述天气。"}]}"""
        }
        val rows = com.jerreader.shared.ai.QuizAuthor.plan(pool.seeds(scope, 100), 10, null)
        val request = AITask("t","quiz_prepare","manual",AITrigger.Manual,QuizScopeJson.payload(10,scope,quizDigest(rows)),
            AITaskStatus.Running,1,1,1,lastError = null)
        val worker = QuizPrepareTaskHandler(dao,ai,clock = { 100L },sourceRows = pool::seeds,database = db)
        assertTrue(worker.handle(request).success)
        val sent = ai.requests.first().user
        assertTrue("今朝は雨だ。" in sent && "秘密" !in sent && "無所属" !in sent && "整頁" !in sent)
        assertEquals("line-a", dao.allQuizQuestions().single().sentenceKey)
        cache.clear()
        assertEquals("materialsChanged", worker.handle(request).error)
        assertEquals(2, ai.requests.size)
        val result = TranslationResult("晴天", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "offline")
        val key = records.saveTranslationFavorite("今日も晴れだ。", result, "a", pageIndex = 4)
        assertEquals(key, records.saveTranslationFavorite("今日も晴れだ。", result.copy(translatedText = "晴了"), "a", pageIndex = 4))
        val selected = scope.copy(source = "favorites")
        assertEquals(1, pool.seeds(selected, 100).size)
        assertTrue(pool.seeds(scope, 100).isEmpty())
        val bad = MockStructuredAI { "not json" }
        val malformed = QuizPrepareTaskHandler(dao,bad,sourceRows = pool::seeds,database = db)
        assertTrue(!malformed.handle(request.copy(payload = QuizScopeJson.payload(10,selected))).success)
        assertEquals(1, bad.requests.size)
        assertEquals(1, dao.allQuizSets().size)
    }

    @Test fun simultaneousSubmissionsAndReportedAll() = runBlocking<Unit> {
        demo().seed()
        val session = quiz.open(dao.allQuizSets().single().id)!!
        (1..5).map { async { quiz.answer(session.questions.first(), true, false, "ok", 100) } }.awaitAll()
        assertEquals(1, dao.allQuizAnswers().size)
        val resumed = quiz.open(session.set.id)!!
        resumed.questions.filter { it.id != session.questions.first().id }.forEachIndexed { i, q ->
            quiz.answer(q, i != 0, false, "ok", 100)
        }
        assertEquals(2, quiz.finish(session.set.id).correct)
        session.questions.forEach { quiz.remove(it) }
        assertEquals(0, quiz.finish(session.set.id).total)
    }

    @Test fun removalRollsBackAndRepeatingItCannotDismissNewFeedback() = runBlocking<Unit> {
        demo().seed()
        val repo = QuizRepository(dao, records, actions, database = db)
        val id = dao.allQuizSets().single().id
        val session = checkNotNull(repo.open(id))
        val question = session.questions.first()
        val answer = repo.answer(question, false, false, "wrong", 1, waitForFeedback = true)
        repo.saveNote(answer.id, "原笔记")
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_report BEFORE DELETE ON learning_links WHEN OLD.`key` LIKE 'feedback:%' BEGIN SELECT RAISE(ABORT, 'report full'); END")
        try {
            val error = runCatching { repo.remove(question) }.exceptionOrNull()
            assertTrue(error?.message.orEmpty().contains("report full"))
        } finally { sql.execSQL("DROP TRIGGER fail_report") }
        val unchanged = checkNotNull(repo.open(id))
        assertEquals(3, unchanged.set.questionCount)
        assertEquals(answer.id, unchanged.feedback?.id)
        assertEquals("原笔记", unchanged.feedback?.explanationNote)
        repo.remove(question)
        assertEquals(null, repo.open(id)?.feedback)
        val next = repo.answer(session.questions[1], true, false, "ok", 2, waitForFeedback = true)
        repo.remove(question)
        val after = checkNotNull(repo.open(id))
        assertEquals(2, after.set.questionCount)
        assertEquals(next.id, after.feedback?.id)
        assertEquals("原笔记", dao.quizAnswersOfSet(id).single { it.id == answer.id }.explanationNote)
        assertEquals(1, repo.finish(id).correct)
    }

    @Test fun duplicateSubmitIsIdempotent() = runBlocking<Unit> {
        demo().seed()
        val question = dao.allQuizQuestions().first()
        repeat(2) { quiz.answer(question, true, false, "ok", 900) }
        assertEquals("answers for one question",1,dao.allQuizAnswers().size)
    }
}
