package com.jerreader.android.parity

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.jerreader.android.AppGraph
import com.jerreader.android.data.AIUsageDailyEntity
import com.jerreader.android.data.AIUsageEventEntity
import com.jerreader.android.data.BookEntity
import com.jerreader.android.data.GrammarNoteEntity
import com.jerreader.android.data.QuizAnswerEntity
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.data.QuizSetEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.android.data.ReadingAnnotationEntity
import com.jerreader.android.data.ReadingBookmarkEntity
import com.jerreader.android.data.SOURCE_BOOK
import com.jerreader.android.data.SOURCE_COMIC
import com.jerreader.android.data.TranslationCacheEntity
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.learning.ReadingActivity
import com.jerreader.android.learning.ReadingDay
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.shared.domain.BookFormat
import com.jerreader.shared.learning.ReadSentenceRules
import com.jerreader.shared.learning.ReviewAnswer
import com.jerreader.shared.learning.WordEncounterRules
import com.jerreader.shared.learning.WordReviewState
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** shared/parity/u6-shots-seed.json, the same file iOS `U6ShotsSeed` reads, written into a test's own [AppGraph]. */
internal class U6ShotsSeed(val json: JSONObject) {
    fun rows(name: String): List<JSONObject> = json.getJSONArray(name).objects()

    suspend fun write(graph: AppGraph) {
        val db = graph.database
        val now = System.currentTimeMillis()
        val books = rows("books").associateBy { it.getString("id") }
        fun title(id: String) = books.getValue(id).getString("title")

        rows("books").forEachIndexed { index, row ->
            val id = row.getString("id")
            val format = row.getString("format")
            val days = rows("readingDays").filter { it.getString("book") == id }.associate {
                LocalDate.now().minusDays(it.getLong("daysAgo")).toString() to
                    ReadingDay(it.getDouble("seconds"), it.getInt("queries"))
            }
            db.bookDao().insert(
                BookEntity(
                    id = id, activityJson = if (days.isEmpty()) null else ReadingActivity(days).encode(),
                    title = row.getString("title"), author = row.getString("author"), language = row.getString("language"),
                    publicationFileName = "u6-$index.${if (format == "comic") "cbz" else format}", coverFileName = null,
                    fingerprint = "u6-$index", fileSize = 0, publicationLastModified = 0,
                    importedAtEpochMillis = millis(row.getString("addedAt")),
                    lastOpenedAtEpochMillis = row.text("openedAt")?.let { millis(it) },
                    locatorJson = null, preferencesJson = null,
                    sourceFormat = if (format == "comic") BookFormat.COMIC_SOURCE_FORMAT else format,
                    lastReadProgress = row.getDouble("progress"), totalReadingSeconds = row.getDouble("readingSeconds"),
                    category = row.getString("category"), series = row.getString("series"),
                    tagsText = row.getJSONArray("tags").strings().joinToString("\u001F")
                )
            )
        }

        fun lookupKey(surface: String) = "ja|$surface"
        rows("words").forEach { row ->
            val surface = row.getString("surface")
            val review = row.optJSONObject("review")?.let { state ->
                WordReviewCodec.encode(
                    WordReviewState(
                        step = state.getInt("step"), dueAt = state.text("dueAt")?.let { millis(it) } ?: 0L,
                        answers = state.getJSONArray("answers").objects().map {
                            ReviewAnswer(millis(it.getString("at")), it.getBoolean("known"), it.getString("book"))
                        },
                        mark = state.text("mark")
                    )
                )
            }
            val at = millis(row.getString("at"))
            db.learningDao().upsertWord(
                WordLookupEntity(
                    lookupKey = lookupKey(surface), surfaceForm = surface, lemma = surface, reading = row.getString("reading"),
                    language = "ja", partOfSpeech = null, definitionsText = row.getString("meaning"), inflectionNote = null,
                    usageNote = null, aiAnalysis = null, aiProviderIdentifier = null, sentenceContext = row.text("sentence"),
                    sourceBookId = row.getString("book"), sourceBookTitle = title(row.getString("book")),
                    providerIdentifier = "offline", lookupCount = 1, createdAtEpochMillis = at, lastLookedUpAtEpochMillis = at,
                    isFavorite = row.getBoolean("favorite"), isInHistory = true, reviewJson = review
                )
            )
        }
        rows("encounters").forEach { row ->
            val book = row.getString("book")
            val key = lookupKey(row.getString("word"))
            val page = if (row.isNull("page")) null else row.getInt("page")
            val at = millis(row.getString("at"))
            db.learningDao().upsertEncounter(
                WordEncounterEntity(
                    id = row.getString("id"),
                    encounterKey = WordEncounterRules.key(key, book, page, row.getString("sentence")),
                    lookupKey = key, bookId = book, bookTitle = title(book),
                    sourceKind = if (books.getValue(book).getString("format") == "comic") SOURCE_COMIC else SOURCE_BOOK,
                    isSoundEffect = row.getBoolean("sound"), sentence = row.getString("sentence"),
                    translation = row.text("translation"), locatorJson = row.optJSONObject("locator")?.toString(),
                    pageIndex = page, regionJson = row.optJSONObject("region")?.toString(),
                    cropFileName = row.text("crop")?.let { crop(graph, it) }, firstSeenAtEpochMillis = at,
                    lastSeenAtEpochMillis = at, seenCount = row.getInt("seen"), surface = row.getString("surface")
                )
            )
        }

        rows("sentences").forEachIndexed { index, row ->
            val book = row.getString("book")
            val at = millis(row.getString("at"))
            val comic = row.getBoolean("comic")
            db.learningDao().upsertTranslationFavorite(
                TranslationFavoriteEntity(
                    favoriteKey = row.getString("key"), sourceText = row.getString("source"),
                    translatedText = row.getString("translation"), sourceLanguage = row.text("language") ?: "ja",
                    targetLanguage = "zh-Hans", providerIdentifier = "offline", bookId = book, bookTitle = title(book),
                    locatorJson = row.optJSONObject("locator")?.toString() ?: defaultLocator(0.4 + index / 100.0),
                    createdAtEpochMillis = at, updatedAtEpochMillis = at,
                    practiceJson = row.text("practiceAnswer")?.let {
                        JSONObject().put("answer", it).put("prompt", row.getString("practicePrompt")).toString()
                    },
                    sourceKind = if (comic) SOURCE_COMIC else SOURCE_BOOK,
                    pageIndex = if (comic) row.getInt("page") else null,
                    regionJson = if (comic) row.getJSONObject("region").toString() else null,
                    cropFileName = if (comic) crop(graph, row.getString("crop")) else null
                )
            )
        }
        rows("grammar").forEach { row ->
            db.learningDao().upsertGrammarNote(
                GrammarNoteEntity(
                    id = row.getString("id"), title = row.getString("title"), sentence = row.getString("sentence"),
                    explanation = row.getString("explanation"), language = row.getString("language"),
                    tags = row.getString("tags"), bookId = row.getString("book"), bookTitle = title(row.getString("book")),
                    locatorJson = defaultLocator(0.4), updatedAt = millis(row.getString("at"))
                )
            )
        }
        rows("bookmarks").forEach { row ->
            db.readerRecordDao().upsertBookmark(
                ReadingBookmarkEntity(
                    id = row.getString("id"), bookmarkKey = "u6-" + row.getString("id"), bookId = row.getString("book"),
                    bookTitle = title(row.getString("book")), locatorJson = defaultLocator(row.getDouble("progress")),
                    chapterTitle = row.getString("chapter"), excerpt = row.getString("excerpt"),
                    progress = row.getDouble("progress"), createdAtEpochMillis = millis(row.getString("at"))
                )
            )
        }
        rows("annotations").forEach { row ->
            val at = millis(row.getString("at"))
            db.readerRecordDao().upsertAnnotation(
                ReadingAnnotationEntity(
                    id = row.getString("id"), annotationKey = "u6-" + row.getString("id"), bookId = row.getString("book"),
                    bookTitle = title(row.getString("book")), locatorJson = defaultLocator(row.getDouble("progress")),
                    selectedText = row.getString("text"), noteText = row.getString("note"), color = row.getString("color"),
                    chapterTitle = row.getString("chapter"), progress = row.getDouble("progress"),
                    createdAtEpochMillis = at, updatedAtEpochMillis = at
                )
            )
        }
        rows("readSentences").forEach { row ->
            val book = row.getString("book")
            val at = millis(row.getString("at"))
            db.learningAiDao().insertSentenceIgnoringExisting(
                ReadSentenceEntity(
                    id = row.getString("id"), sentenceKey = ReadSentenceRules.key(book, null, row.getString("source")),
                    bookId = book, bookTitle = title(book), sourceKind = "book", origin = "card",
                    sourceText = row.getString("source"), translatedText = row.getString("translation"),
                    sourceLanguage = row.getString("language"), targetLanguage = "zh-Hans", providerIdentifier = "offline",
                    locatorJson = defaultLocator(0.4), pageIndex = null, regionJson = null, cropFileName = null,
                    firstReadAtEpochMillis = at, lastReadAtEpochMillis = at, seenCount = 1, unknownOrigin = false,
                    organizedAtEpochMillis = null
                )
            )
        }
        rows("translationCache").forEach { row ->
            val at = millis(row.getString("at"))
            db.translationCacheDao().upsert(
                TranslationCacheEntity(
                    cacheKey = row.getString("key"), normalizedSourceText = row.getString("source"),
                    sourceLanguage = row.getString("language"), targetLanguage = "zh-Hans", serviceNamespace = "offline",
                    translatedText = row.getString("translation"), providerIdentifier = "offline",
                    createdAtEpochMillis = at, lastAccessedAtEpochMillis = at
                )
            )
        }
        writeQuiz(graph)
        writeUsage(graph, now)
    }

    private suspend fun writeQuiz(graph: AppGraph) {
        val quiz = json.getJSONObject("quiz")
        val provider = json.getJSONObject("provider")
        val setId = quiz.getString("setId")
        val created = millis(quiz.getString("createdAt"))
        val finished = millis(quiz.getString("finishedAt"))
        val questions = quiz.getJSONArray("questions").objects()
        val dao = graph.database.learningAiDao()
        dao.insertQuizSetsIgnoringExisting(
            listOf(
                QuizSetEntity(
                    id = setId, createdAtEpochMillis = created, scopeJson = """{"type":"word_meaning"}""", status = "done",
                    questionCount = questions.size, prepared = true, providerId = provider.getString("id"),
                    model = provider.getJSONArray("models").getString(0), finishedAtEpochMillis = finished
                )
            )
        )
        dao.insertQuizQuestionsIgnoringExisting(questions.mapIndexed { position, row ->
            QuizQuestionEntity(
                id = row.getString("id"), setId = setId, position = position, type = "word_meaning", itemKey = null,
                sentenceKey = row.getString("sentenceKey"),
                payloadJson = JSONObject().put("type", "word_meaning").put("prompt", row.getString("prompt"))
                    .put("sentence", row.getString("sentence")).put("options", row.getJSONArray("options"))
                    .put("answer", row.getInt("answer")).put("y", row.optString("y")).toString(),
                questionHash = "u6-$position", status = "answered", createdAtEpochMillis = created
            )
        })
        dao.insertQuizAnswersIgnoringExisting(questions.map { row ->
            val correct = row.getBoolean("correct")
            QuizAnswerEntity(
                id = row.getString("answerId"), questionId = row.getString("id"), setId = setId,
                answeredAtEpochMillis = finished, correct = correct, usedHint = false,
                grade = if (correct) "known" else "unknown",
                chosenJson = JSONObject.quote(row.getJSONArray("options").getString(row.getInt("chosen"))),
                elapsedMs = null, explanationText = null, explanationNote = null
            )
        })
    }

    private suspend fun writeUsage(graph: AppGraph, now: Long) {
        val dao = graph.database.aiUsageDao()
        rows("usageDays").forEach { row ->
            dao.insertDailyIfMissing(
                AIUsageDailyEntity(
                    day = LocalDate.now().minusDays(row.getLong("daysAgo")).toString(), providerId = row.getString("provider"),
                    providerName = row.getString("providerName"), model = row.getString("model"),
                    feature = row.getString("feature"), requests = row.getLong("requests"), failures = row.getLong("failures"),
                    estimatedRequests = row.getLong("estimated"), inputTokens = row.getLong("input"),
                    cachedInputTokens = row.getLong("cached"), outputTokens = row.getLong("output"),
                    reasoningTokens = row.getLong("reasoning")
                )
            )
        }
        rows("usageEvents").forEach { row ->
            val time = now - row.getLong("minutesAgo") * 60_000
            dao.insertEvent(
                AIUsageEventEntity(
                    timeMillis = time, day = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().toString(),
                    providerId = row.getString("provider"), providerName = row.getString("providerName"),
                    model = row.getString("model"), feature = row.getString("feature"), inputTokens = row.getLong("input"),
                    cachedInputTokens = row.getLong("cached"), outputTokens = row.getLong("output"),
                    reasoningTokens = if (row.isNull("reasoning")) null else row.getLong("reasoning"),
                    estimated = row.getBoolean("estimated"), success = row.getBoolean("success")
                )
            )
        }
    }

    /** A comic balloon drawn as a JPEG, as iOS `U6ShotsSeed.crop`. */
    private fun crop(graph: AppGraph, text: String): String {
        val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(237, 237, 237))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val bubble = RectF(30f, 24f, 290f, 156f)
        canvas.drawOval(bubble, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        paint.color = Color.BLACK
        canvas.drawOval(bubble, paint)
        paint.style = Paint.Style.FILL
        paint.textSize = 26f
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(text, 160f, 100f, paint)
        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output)
        bitmap.recycle()
        return graph.learningMedia.write(output.toByteArray())
    }

    private fun defaultLocator(progress: Double) =
        """{"href":"fixture-chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":$progress}}"""

    companion object {
        fun millis(text: String): Long = OffsetDateTime.parse(text).toInstant().toEpochMilli()
    }
}

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)
internal fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)
/** The string at [name], null when it is absent or JSON null. */
internal fun JSONObject.text(name: String): String? = if (isNull(name)) null else getString(name)
