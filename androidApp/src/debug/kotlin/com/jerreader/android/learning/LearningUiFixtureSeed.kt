package com.jerreader.android.learning

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.room.withTransaction
import com.jerreader.android.AppGraph
import com.jerreader.android.data.BookEntity
import com.jerreader.android.data.GrammarNoteEntity
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.SOURCE_BOOK
import com.jerreader.android.data.SOURCE_COMIC
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.shared.domain.BookFormat
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.MARK_IGNORED
import com.jerreader.shared.learning.ReviewAnswer
import com.jerreader.shared.learning.WordEncounterRules
import com.jerreader.shared.learning.WordReviewState
import java.io.ByteArrayOutputStream
import java.time.LocalDate

/**
 * The learning UI-test seed (SPEC §5), the Android twin of iOS `LearningUIFixture.seed`: the same books, words,
 * encounters, sentences and timestamps (all relative to `now`), so both platforms show the same numbers.
 *
 * A book 中日阅读练习 (opened 10 minutes ago, 42%) and a comic 漫画练习 (2 hours ago, 15%); one word each in
 * 新词 / 学习中 / 熟悉 / 已掌握 / 已忽略 (the new ones: 躊躇う met twice in the book, and ドキドキ, a sound effect on
 * a comic page with its crop), a word only in the lookup history; a favorite sentence of each book (the comic's
 * with its crop); one grammar note. Today it gives 开始复习 · 5, 到期 1 · 新 4, 词句本 8 · 已掌握 1.
 */
internal object LearningUiFixtureSeed {
    const val BOOK_ID = "ui-book"
    const val COMIC_ID = "ui-comic"
    const val BOOK_TITLE = "中日阅读练习"
    const val COMIC_TITLE = "漫画练习"
    const val BOOK_LOCATOR = """{"href":"fixture-chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.4}}"""
    const val COMIC_LOCATOR = """{"href":"page-3.jpg","type":"image/jpeg","locations":{"position":3}}"""
    const val REGION = """{"x":0.12,"y":0.30,"w":0.10,"h":0.25}"""

    private const val DAY = 86_400_000L

    fun key(surface: String) = "${LanguageCode.JAPANESE.tag}|$surface"

    /**
     * Writes the seed. [extraWords] > 1 adds new notebook words 単語2 ... 単語N (for the large-list test).
     * Returns the crop files it wrote under learning_media, so the caller can remove them.
     */
    suspend fun seed(graph: AppGraph, db: JerreaderDatabase, now: Long, extraWords: Int, longCards: Boolean = false, stress: String? = null): List<String> {
        val crops = mutableListOf<String>()
        val dao = db.learningDao()

        db.bookDao().insert(
            BookEntity(
                id = BOOK_ID, title = BOOK_TITLE, author = "Jerreader", language = "ja",
                publicationFileName = "ui-fixture-not-a-publication.epub", coverFileName = null, fingerprint = "ui-fixture",
                fileSize = 0, publicationLastModified = 0, importedAtEpochMillis = now,
                lastOpenedAtEpochMillis = now - 600_000L, locatorJson = null, preferencesJson = null,
                lastReadProgress = 0.42,
                activityJson = ReadingActivity(mapOf(LocalDate.now().toString() to ReadingDay(1200.0, 4))).encode()
            )
        )
        db.bookDao().insert(
            BookEntity(
                id = COMIC_ID, title = COMIC_TITLE, author = "Jerreader", language = "ja",
                publicationFileName = "ui-fixture-comic.cbz", coverFileName = null, fingerprint = "ui-fixture-comic",
                fileSize = 0, publicationLastModified = 0, importedAtEpochMillis = now,
                lastOpenedAtEpochMillis = now - 7_200_000L, locatorJson = null, preferencesJson = null,
                sourceFormat = BookFormat.COMIC_SOURCE_FORMAT, lastReadProgress = 0.15
            )
        )

        suspend fun word(
            surface: String, reading: String, meaning: String, sentence: String?, review: WordReviewState?,
            favorite: Boolean = true, history: Boolean = true,
            bookId: String = BOOK_ID, bookTitle: String = BOOK_TITLE
        ): String {
            val lookupKey = key(surface)
            dao.upsertWord(
                WordLookupEntity(
                    lookupKey = lookupKey, surfaceForm = surface, lemma = surface, reading = reading,
                    language = LanguageCode.JAPANESE.tag, partOfSpeech = null, definitionsText = meaning,
                    inflectionNote = null, usageNote = null, aiAnalysis = null, aiProviderIdentifier = null,
                    sentenceContext = sentence, sourceBookId = bookId, sourceBookTitle = bookTitle,
                    providerIdentifier = "ui-fixture", lookupCount = 1,
                    createdAtEpochMillis = now, lastLookedUpAtEpochMillis = now,
                    isFavorite = favorite, isInHistory = history,
                    reviewJson = review?.let(WordReviewCodec::encode)
                )
            )
            return lookupKey
        }

        suspend fun encounter(
            id: String, lookupKey: String, bookId: String, bookTitle: String, sentence: String, surface: String,
            translation: String? = null, locator: String?, page: Int? = null, region: String? = null,
            crop: String? = null, sound: Boolean = false, firstSeen: Long, seen: Int = 1
        ) {
            dao.upsertEncounter(
                WordEncounterEntity(
                    id = id,
                    encounterKey = WordEncounterRules.key(lookupKey, bookId, page, sentence),
                    lookupKey = lookupKey, bookId = bookId, bookTitle = bookTitle,
                    sourceKind = if (bookId == COMIC_ID) SOURCE_COMIC else SOURCE_BOOK,
                    isSoundEffect = sound, sentence = sentence, translation = translation,
                    locatorJson = locator, pageIndex = page, regionJson = region, cropFileName = crop,
                    firstSeenAtEpochMillis = firstSeen, lastSeenAtEpochMillis = firstSeen, seenCount = seen,
                    surface = surface
                )
            )
        }

        if (stress in listOf("word", "line", "comic")) {
            val crop = if (stress == "comic") makeCrop(graph, "ドキドキ", tall = true).also { crops += it } else null
            val text = "朝の駅で電車を待ちながら、毎日少しずつ日本語の本を読む。".repeat(4)
            for (index in 1..20) {
                when (stress) {
                    "line" -> dao.upsertTranslationFavorite(TranslationFavoriteEntity(
                        favoriteKey = "stress-" + index, sourceText = text + index, translatedText = "我每天等车时都会读一会儿书。".repeat(18),
                        sourceLanguage = "ja", targetLanguage = "zh-Hans", providerIdentifier = "ui-fixture",
                        bookId = BOOK_ID, bookTitle = BOOK_TITLE, locatorJson = BOOK_LOCATOR,
                        createdAtEpochMillis = now - index, updatedAtEpochMillis = now - index))
                    "comic" -> {
                        val surface = "ドキドキ" + index
                        val k = word(surface, "どきどき", "扑通，扑通。".repeat(31), surface, null, bookId = COMIC_ID, bookTitle = COMIC_TITLE)
                        encounter("stress-" + index, k, COMIC_ID, COMIC_TITLE, surface, surface, "（心跳声）",
                            COMIC_LOCATOR, page = 2, region = REGION, crop = crop, sound = true, firstSeen = now - DAY)
                    }
                    else -> word("食べる" + index, "たべる", (1..6).joinToString(LearningRecordRepository.DEFINITION_SEPARATOR) {
                        "第" + it + "义。用餐，引申为依靠某种工作维持生活。たとえば小説を書いて食べる。另一个例句是「この町ではみんな農業で食べている」。这里指靠务农谋生。"
                    }, text, null)
                }
            }
            return crops
        }
        // 学习中, due today: answered once two days ago.
        val eat = word(
            "食べる", "たべる", if (!longCards) "吃" else listOf(
                "吃，进食。朝ご飯を食べる，吃早饭。", "品尝，尝一尝刚端上来的菜肴。", "用餐，和朋友一起在车站附近的小店吃饭。",
                "靠某种工作维持生活。小説を書いて食べる。", "消耗，耗费时间、金钱等资源。", "日常口语里也用于说吃点心或吃水果。"
            ).joinToString(com.jerreader.android.learning.LearningRecordRepository.DEFINITION_SEPARATOR), "毎朝、ご飯を食べる。",
            WordReviewState(
                step = 1, dueAt = now - DAY,
                answers = listOf(ReviewAnswer(now - 2 * DAY, true, BOOK_ID))
            )
        )
        encounter(
            "ui-enc-eat", eat, BOOK_ID, BOOK_TITLE, "毎朝、ご飯を食べる。", "食べる", "每天早上吃饭。",
            BOOK_LOCATOR, firstSeen = now - 3 * DAY
        )
        // 新词: met twice in the book.
        val hesitate = word("躊躇う", "ためらう", "犹豫；踌躇", null, null)
        encounter(
            "ui-enc-hesitate-1", hesitate, BOOK_ID, BOOK_TITLE, "彼は躊躇うことなく扉を開けた。", "躊躇う",
            "他毫不犹豫地打开了门。", BOOK_LOCATOR, firstSeen = now - 5 * DAY, seen = 2
        )
        encounter(
            "ui-enc-hesitate-2", hesitate, BOOK_ID, BOOK_TITLE, "躊躇わず走り出した。", "躊躇わ",
            "毫不犹豫地跑了出去。", BOOK_LOCATOR, firstSeen = now - 3_600_000L
        )
        // 熟悉
        val quiet = word(
            "静か", "しずか", "安静", "静かな夜だった。",
            WordReviewState(
                step = 2, dueAt = now + 5 * DAY,
                answers = listOf(ReviewAnswer(now - DAY, true, BOOK_ID))
            )
        )
        encounter(
            "ui-enc-quiet", quiet, BOOK_ID, BOOK_TITLE, "静かな夜だった。", "静か", null,
            BOOK_LOCATOR, firstSeen = now - 4 * DAY
        )
        // 已掌握
        val school = word(
            "学校", "がっこう", "学校", "学校へ行く。",
            WordReviewState(
                step = 4, dueAt = now + 20 * DAY,
                answers = listOf(ReviewAnswer(now - 10 * DAY, true, BOOK_ID))
            )
        )
        encounter(
            "ui-enc-school", school, BOOK_ID, BOOK_TITLE, "学校へ行く。", "学校", null,
            BOOK_LOCATOR, firstSeen = now - 10 * DAY
        )
        // 已忽略
        val cat = word("猫", "ねこ", "猫", "猫がいる。", WordReviewState(mark = MARK_IGNORED))
        encounter(
            "ui-enc-cat", cat, BOOK_ID, BOOK_TITLE, "猫がいる。", "猫", null,
            BOOK_LOCATOR, firstSeen = now - 6 * DAY
        )
        // 新词: a sound effect on a comic page, with its crop.
        val heartbeat = word(
            "ドキドキ", "どきどき", "（心）扑通扑通跳", "ドキドキ", null,
            bookId = COMIC_ID, bookTitle = COMIC_TITLE
        )
        val heartbeatCrop = makeCrop(graph, "ドキドキ").also { crops += it }
        encounter(
            "ui-enc-heartbeat", heartbeat, COMIC_ID, COMIC_TITLE, "ドキドキ", "ドキドキ", "（心跳声）",
            COMIC_LOCATOR, page = 2, region = REGION, crop = heartbeatCrop, sound = true, firstSeen = now - 2 * DAY
        )
        // Only in the lookup history.
        word("図書館", "としょかん", "图书馆", null, null, favorite = false)

        dao.upsertTranslationFavorite(
            TranslationFavoriteEntity(
                favoriteKey = "ui-sentence", sourceText = if (longCards) "朝の駅で電車を待ちながら、毎日少しずつ日本語の本を読む。".repeat(4) else "毎日、日本語の本を読む。", translatedText = "每天读日语书。",
                sourceLanguage = LanguageCode.JAPANESE.tag, targetLanguage = LanguageCode.CHINESE_SIMPLIFIED.tag,
                providerIdentifier = "ui-fixture", bookId = BOOK_ID, bookTitle = BOOK_TITLE, locatorJson = BOOK_LOCATOR,
                createdAtEpochMillis = now, updatedAtEpochMillis = now,
                practiceJson = """{"answer":"読む","prompt":"毎日、日本語の本を［____］。"}"""
            )
        )
        val lineCrop = makeCrop(graph, "胸が高鳴る…！").also { crops += it }
        dao.upsertTranslationFavorite(
            TranslationFavoriteEntity(
                favoriteKey = "ui-comic-line", sourceText = "胸が高鳴る…！", translatedText = "心怦怦直跳……！",
                sourceLanguage = LanguageCode.JAPANESE.tag, targetLanguage = LanguageCode.CHINESE_SIMPLIFIED.tag,
                providerIdentifier = "ui-fixture", bookId = COMIC_ID, bookTitle = COMIC_TITLE, locatorJson = COMIC_LOCATOR,
                createdAtEpochMillis = now - 60_000L, updatedAtEpochMillis = now - 60_000L,
                sourceKind = SOURCE_COMIC, pageIndex = 2, regionJson = REGION, cropFileName = lineCrop
            )
        )
        graph.learningRecords.saveGrammarNote(
            GrammarNoteEntity(
                title = "〜ながら：同时进行的动作", sentence = "音楽を聞きながら、本を読む。",
                explanation = "动词ます形去掉ます后接「ながら」，表示同一个人同时进行两个动作，重点通常在后面的动作。",
                language = "ja", tags = "同时进行，接续", bookId = BOOK_ID, bookTitle = BOOK_TITLE, locatorJson = BOOK_LOCATOR
            )
        )

        if (extraWords > 1) {
            db.withTransaction {
                for (number in 2..extraWords.coerceAtMost(2000)) {
                    val surface = "単語$number"
                    dao.upsertWord(
                        WordLookupEntity(
                            lookupKey = key(surface), surfaceForm = surface, lemma = surface, reading = "たんご",
                            language = LanguageCode.JAPANESE.tag, partOfSpeech = null, definitionsText = "单词$number",
                            inflectionNote = null, usageNote = null, aiAnalysis = null, aiProviderIdentifier = null,
                            sentenceContext = "毎日、$surface を読む。", sourceBookId = BOOK_ID, sourceBookTitle = BOOK_TITLE,
                            providerIdentifier = "ui-fixture", lookupCount = 1,
                            createdAtEpochMillis = now - number * 1000L, lastLookedUpAtEpochMillis = now - number * 1000L,
                            isFavorite = true, isInHistory = true
                        )
                    )
                }
            }
        }
        return crops
    }

    /** A comic balloon drawn as a JPEG in the learning media folder (iOS `makeCrop`). */
    private fun makeCrop(graph: AppGraph, text: String, tall: Boolean = false): String {
        val bitmap = Bitmap.createBitmap(320, if (tall) 360 else 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(237, 237, 237))
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 3f }
        val bubble = RectF(30f, 24f, 290f, 156f)
        if (tall) canvas.translate(0f, 90f)
        canvas.drawOval(bubble, fill)
        canvas.drawOval(bubble, stroke)
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(text, 160f, 105f, label)
        val out = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)) { "The fixture crop could not be encoded" }
        bitmap.recycle()
        return graph.learningMedia.write(out.toByteArray())
    }
}
