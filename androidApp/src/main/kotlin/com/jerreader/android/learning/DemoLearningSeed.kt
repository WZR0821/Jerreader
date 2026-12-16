package com.jerreader.android.learning

import androidx.room.withTransaction
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.LearningAIDao
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.LearningItemSourceEntity
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.data.QuizSetEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.shared.learning.ReadSentenceRules
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * 新用户演示 (2.10.0 R3 第一组补齐): our own sample sentences (not from any book), word for word the iOS
 * `DemoLearningData` and `DemoLearningSeed` (Data/Services/LearningItemActions.swift): six sentences, eight suggested
 * items (six words, two grammar points) and a ready set of three questions. 清除演示 removes only demo-owned data; the flag
 * stays so the button does not come back.
 */
object DemoLearningData {
    const val FLAG_KEY = "learning.demoSeeded"
    const val LANGUAGE = "ja"
    const val BOOK_TITLE = "演示"

    /** The provider the demo's sentences carry; [DemoLearningSeed.clear] finds them by it. */
    const val PROVIDER = "demo"

    data class Sentence(val text: String, val translation: String)
    data class Item(
        val kind: String, val canonical: String, val surface: String, val reading: String?, val meaning: String,
        val level: String, val levelSource: String, val homograph: Boolean, val sentenceIndex: Int
    )

    val sentences: List<Sentence> = listOf(
        Sentence("朝早く起きて、公園を散歩した。", "早上早起，在公园里散了步。"),
        Sentence("彼は約束を守る人だと思う。", "我觉得他是个守约的人。"),
        Sentence("雨が降っているにもかかわらず、試合は続いた。", "尽管下着雨，比赛仍在继续。"),
        Sentence("この問題は簡単そうに見えて、実は難しい。", "这个问题看起来简单，其实很难。"),
        Sentence("新しい仕事に慣れるまで、少し時間がかかった。", "适应新工作花了一些时间。"),
        Sentence("手紙を書くのは久しぶりだ。", "好久没写信了。")
    )

    val items: List<Item> = listOf(
        Item("word", "散歩", "散歩", "さんぽ", "散步", "N4", "list", false, 0),
        Item("word", "約束", "約束", "やくそく", "约定、约会", "N4", "list", false, 1),
        Item("word", "守る", "守る", "まもる", "遵守、保护", "N3", "list", false, 1),
        Item("word", "試合", "試合", "しあい", "比赛", "N4", "list", false, 2),
        Item("word", "手紙", "手紙", "てがみ", "信（不是厕纸）", "N4", "list", true, 5),
        Item("word", "慣れる", "慣れる", "なれる", "习惯、适应", "N3", "list", false, 4),
        Item("grammar", "〜にもかかわらず", "にもかかわらず", null, "尽管……仍然……", "N2", "ai", false, 2),
        Item("grammar", "〜そうに見える", "そうに見えて", null, "看起来好像……", "N4", "ai", false, 3)
    )
}

/** Where "the demo was made before" is kept (a preference in the app; a variable in tests). */
interface DemoFlag {
    fun isSet(): Boolean
    fun set()
}

class DemoLearningSeed internal constructor(
    private val dao: LearningAIDao,
    private val flag: DemoFlag,
    private val transaction: suspend (suspend () -> Unit) -> Unit,
    private val session: com.jerreader.android.data.LearningSessionDao? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString().lowercase() }
) {
    constructor(database: JerreaderDatabase, flag: DemoFlag) : this(
        database.learningAiDao(), flag, session = database.sessionDao(), transaction = { write -> database.withTransaction { write() } }
    )

    /** The button shows when nothing was organised yet, no AI is set up, and the demo was not made before. */
    suspend fun isOffered(aiConfigured: Boolean): Boolean {
        if (aiConfigured || flag.isSet()) return false
        return dao.itemCount() == 0
    }

    suspend fun hasDemo(): Boolean = dao.quizSetIdsByScope(DEMO_SCOPE_JSON).isNotEmpty() ||
        samples().any { row -> dao.sourcesForSentence(row.sentenceKey).any { match(it, row) != null } }

    /** Our own sample sentences (not from a book): eight suggested items, their sentences, and a ready quiz set. */
    suspend fun seed() {
        var inserted = false
        transaction {
            if (!flag.isSet() && dao.itemCount() == 0 && !hasDemo()) {
                insertSamples(clock())
                inserted = true
            }
        }
        if (inserted) flag.set()
    }

    private suspend fun insertSamples(stamp: Long) {
        val keys = DemoLearningData.sentences.mapIndexed { index, sentence ->
            val key = ReadSentenceRules.key(null, index, "demo|" + sentence.text)
            check(dao.insertSentenceIgnoringExisting(
                ReadSentenceEntity(
                    id = newId(), sentenceKey = key, bookId = null, bookTitle = DemoLearningData.BOOK_TITLE, sourceKind = "book",
                    origin = "card", sourceText = sentence.text, translatedText = sentence.translation, sourceLanguage = "ja",
                    targetLanguage = "zh-Hans", providerIdentifier = DemoLearningData.PROVIDER, locatorJson = null, pageIndex = index,
                    regionJson = null, cropFileName = null, firstReadAtEpochMillis = stamp, lastReadAtEpochMillis = stamp,
                    seenCount = 1, unknownOrigin = true, organizedAtEpochMillis = null
                )
            ) >= 0L)
            key
        }
        val itemKeys = DemoLearningData.items.map { demo ->
            val itemKey = "demo|" + LearningItemKeys.itemKey(demo.kind, DemoLearningData.LANGUAGE, demo.canonical)
            check(dao.insertItemIgnoringExisting(
                LearningItemEntity(
                    id = newId(), itemKey = itemKey, kind = demo.kind, language = DemoLearningData.LANGUAGE, canonical = demo.canonical,
                    surface = demo.surface, reading = demo.reading, meaning = demo.meaning, level = demo.level,
                    levelSource = demo.levelSource, dictConfirmed = demo.kind == "word", isHomograph = demo.homograph,
                    status = "suggested", lookupKey = null, grammarNoteIdsJson = null, sourceCount = 1,
                    createdAtEpochMillis = stamp, updatedAtEpochMillis = stamp
                )
            ) >= 0L)
            check(dao.insertItemSourceIgnoringExisting(
                LearningItemSourceEntity(
                    id = newId(), itemKey = itemKey, sentenceKey = keys[demo.sentenceIndex], fragment = demo.surface,
                    senseNote = demo.meaning, createdAtEpochMillis = stamp
                )
            ) >= 0L)
            itemKey
        }
        makeDemoSet(itemKeys, keys, stamp)
    }

    /**
     * The set is stored as one made ahead (`prepared`), unlike iOS (which finds any open set): Android's Today card and
     * 一键出题 start the set made ahead, which is how the demo's three questions are reached without an AI.
     */
    private suspend fun makeDemoSet(itemKeys: List<String>, sentenceKeys: List<String>, stamp: Long) {
        val setId = newId()
        val drafts = listOf(
            0 to JSONObject()
                .put("type", "word_meaning").put("prompt", "「散歩」在这句里是什么意思？")
                .put("sentence", DemoLearningData.sentences[0].text)
                .put("options", JSONArray(listOf("散步", "跑步", "买东西", "搬家"))).put("answer", 0),
            1 to JSONObject()
                .put("type", "cloze").put("prompt", "选出填入空格的词")
                .put("sentence", "彼は＿＿を守る人だと思う。").put("blank", "約束")
                .put("options", JSONArray(listOf("約束", "試合", "手紙", "散歩"))).put("answer", 0),
            2 to JSONObject()
                .put("type", "sentence_order").put("prompt", "把这些小段排回原句")
                .put("parts", JSONArray(listOf("試合は続いた", "雨が降っているにも", "かかわらず、")))
                .put("order", JSONArray(listOf(1, 2, 0)))
        )
        val questions = drafts.mapIndexed { position, (kind, payload) ->
            QuizQuestionEntity(
                id = newId(), setId = setId, position = position, type = payload.getString("type"),
                itemKey = itemKeys[if (kind == 0) 0 else if (kind == 1) 1 else 6],
                sentenceKey = sentenceKeys[minOf(position, sentenceKeys.size - 1)],
                payloadJson = payload.toString(), questionHash = "demo-$position", status = "pending", createdAtEpochMillis = stamp
            )
        }
        check(dao.insertQuizSetsIgnoringExisting(
            listOf(
                QuizSetEntity(
                    id = setId, createdAtEpochMillis = stamp, scopeJson = DEMO_SCOPE_JSON, status = "ready",
                    questionCount = questions.size, prepared = true, providerId = null, model = null, finishedAtEpochMillis = null
                )
            )
        ).single() >= 0L)
        check(dao.insertQuizQuestionsIgnoringExisting(questions).all { it >= 0L })
    }

    // Restore in 2.10.0 rehashed sentences without the demo prefix. Match
    // both encodings, but never assume a provider name alone proves ownership.
    private suspend fun samples(): List<ReadSentenceEntity> {
        val keysByPage = DemoLearningData.sentences.mapIndexed { index, sample ->
            listOf("demo|" + sample.text, sample.text).map { ReadSentenceRules.key(null, index, it) }
        }
        return dao.sentencesByKeys(keysByPage.flatten()).filter { row ->
            val index = row.pageIndex ?: return@filter false
            val sample = DemoLearningData.sentences.getOrNull(index) ?: return@filter false
            row.providerIdentifier == DemoLearningData.PROVIDER && row.bookId == null && row.unknownOrigin &&
                row.bookTitle == DemoLearningData.BOOK_TITLE && row.origin == "card" &&
                row.locatorJson == null && row.regionJson == null && row.cropFileName == null &&
                row.sourceText == sample.text && row.translatedText == sample.translation &&
                row.sentenceKey in keysByPage[index]
        }
    }

    private fun match(link: LearningItemSourceEntity, row: ReadSentenceEntity): DemoLearningData.Item? =
        DemoLearningData.items.firstOrNull { sample ->
            sample.sentenceIndex == row.pageIndex && link.createdAtEpochMillis == row.firstReadAtEpochMillis &&
                link.itemKey.removePrefix("demo|") == LearningItemKeys.itemKey(sample.kind, DemoLearningData.LANGUAGE, sample.canonical) &&
                link.fragment == sample.surface && (link.senseNote.isEmpty() || link.senseNote == sample.meaning)
        }

    private suspend fun untouched(item: LearningItemEntity, sample: DemoLearningData.Item, stamp: Long): Boolean {
        if (item.itemKey.startsWith("demo|") && item.createdAtEpochMillis == stamp &&
            item.meaning == sample.meaning && item.grammarNoteIdsJson == null &&
            (item.lookupKey == null || item.lookupKey.startsWith("demo|"))) {
            if (item.status == "accepted" && item.kind == "word" && item.lookupKey == null) return false
            return dao.fsrsState("grammar|${item.itemKey}") == null
        }
        if (item.createdAtEpochMillis != stamp || item.updatedAtEpochMillis != stamp || item.status != "suggested" ||
            item.sourceCount != 1 || item.lookupKey != null || item.grammarNoteIdsJson != null ||
            item.kind != sample.kind || item.language != DemoLearningData.LANGUAGE || item.canonical != sample.canonical ||
            item.surface != sample.surface || item.reading != sample.reading || item.meaning != sample.meaning ||
            item.level != sample.level || item.levelSource != sample.levelSource || item.isHomograph != sample.homograph ||
            item.dictConfirmed != (sample.kind == "word")) return false
        val lookup = "${item.language}|${item.canonical}"
        if (dao.fsrsState("grammar|${item.itemKey}") != null || dao.fsrsState("word|$lookup") != null) return false
        return if (sample.kind == "word") !dao.isFavoriteWord(lookup) else dao.grammarLevel(lookup)?.source != "user"
    }

    /** Detach only the seed's own links. The item key is shared with real books. */
    suspend fun clear() = transaction {
        val removed = mutableMapOf<String, Pair<DemoLearningData.Item, Long>>()
        for (sentence in samples()) {
            val key = sentence.sentenceKey
            var keepSentence = false
            for (source in dao.sourcesForSentence(key)) {
                val sample = match(source, sentence)
                if (sample == null) {
                    keepSentence = true
                } else {
                    check(dao.deleteSourceById(source.id) == 1)
                    removed[source.itemKey] = sample to source.createdAtEpochMillis
                }
            }
            if (!keepSentence && !dao.sentenceUsedOutsideDemo(key, DEMO_SCOPE_JSON)) {
                check(dao.deleteSentencesByKeys(listOf(key)) == 1)
            }
        }
        for ((key, origin) in removed) {
            val item = dao.itemByKey(key) ?: continue
            val count = dao.sourcesOf(key).size
            if (count == 0 && !dao.itemUsedOutsideDemo(key, DEMO_SCOPE_JSON) && untouched(item, origin.first, origin.second)) {
                check(dao.deleteItemsByKeys(listOf(key)) == 1)
            } else {
                check(dao.updateItem(item.copy(sourceCount = count)) == 1)
            }
        }
        session?.clearDemoWordProgress()
        session?.clearDemoPauses()
        session?.clearDemoWords()
        for (setId in dao.quizSetIdsByScope(DEMO_SCOPE_JSON)) {
            session?.remove("feedback:$setId")
            dao.deleteQuizAnswersOfSet(setId)
            dao.deleteQuizQuestionsOfSet(setId)
            check(dao.deleteQuizSet(setId) == 1)
        }
    }

    companion object {
        const val DEMO_SCOPE_JSON = "{\"source\":\"demo\"}"
    }
}

/** The flag in a preference file of its own. */
class PreferencesDemoFlag(context: android.content.Context) : DemoFlag {
    private val prefs = context.applicationContext.getSharedPreferences("jerreader_learning_demo", android.content.Context.MODE_PRIVATE)
    override fun isSet(): Boolean = prefs.getBoolean(DemoLearningData.FLAG_KEY, false)
    override fun set() { prefs.edit().putBoolean(DemoLearningData.FLAG_KEY, true).apply() }
}
