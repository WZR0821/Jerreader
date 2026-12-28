package com.jerreader.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Velocity
import com.jerreader.shared.learning.LearningLoop
import com.jerreader.shared.ui.LocalJerreaderBackdropGlow
import com.jerreader.shared.ui.LocalJerreaderReduceMotion
import com.jerreader.shared.ui.storeTexture
import kotlin.math.abs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.room.withTransaction
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.android.data.FsrsStateEntity
import com.jerreader.android.learning.FsrsReviewService
import com.jerreader.android.learning.rating
import com.jerreader.shared.review.ReviewForecast
import com.jerreader.android.learning.FsrsRows
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.android.AppGraph
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.MARK_IGNORED
import com.jerreader.shared.learning.MARK_KNOWN
import com.jerreader.shared.learning.ReviewCandidate
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.ReviewItemKind
import com.jerreader.shared.learning.ReviewLimits
import com.jerreader.shared.learning.VocabularyStatus
import com.jerreader.shared.learning.VocabularyStatusRules
import com.jerreader.shared.learning.WordReviewState
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderKindDot
import com.jerreader.shared.ui.JerreaderLearningSectionHeading
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.JerreaderProgressBar
import com.jerreader.shared.ui.JerreaderTintedButton
import com.jerreader.shared.ui.jerreaderBounce
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.jerreaderQuoteBar
import com.jerreader.shared.ui.jerreaderSerifFamily
import com.jerreader.shared.ui.plainSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// 2.7.0 复习 (docs/SPEC_2.7.0.md 7.2), the Android twin of iOS `ReviewSessionView`: the words and sentences of
// `LearningRecordRepository.reviewSession`, one card at a time, each card's front taken from where the reader
// met it. 今天's one button opens it (MIXED); 练习 opens WORDS or SENTENCES with a scope picker; 练这本 opens
// a book's group at once.

/** What a review group is made of; a single kind takes the whole group (SPEC 7.1 item 10). */
enum class ReviewMode(val title: String, val limits: ReviewLimits) {
    /** 今天: words and sentences, by book. */
    MIXED("复习", ReviewLimits()),

    /** 练习 › 词语复习 */
    WORDS("词语复习", ReviewLimits(words = 10, newWords = 10, sentences = 0, newSentences = 0)),

    /** 练习 › 句子与台词复习 */
    SENTENCES("句子与台词复习", ReviewLimits(words = 0, newWords = 0, sentences = 10, newSentences = 5))
}

/** The answers of one group. */
data class ReviewTally(val unknown: Int = 0, val fuzzy: Int = 0, val known: Int = 0) {
    fun add(grade: ReviewGrade): ReviewTally = when (grade) {
        ReviewGrade.UNKNOWN -> copy(unknown = unknown + 1)
        ReviewGrade.FUZZY -> copy(fuzzy = fuzzy + 1)
        ReviewGrade.KNOWN -> copy(known = known + 1)
    }
}

/** The finished page's one line. */
fun reviewResultLine(completed: Int, tally: ReviewTally): String =
    if (completed > 0) "本组 $completed 张 · 认识 ${tally.known} · 模糊 ${tally.fuzzy} · 不认识 ${tally.unknown}"
    else "今天的做完了"

/**
 * 继续读《…》: the book with the most cards in this group that is still on the shelf; a tie goes to the
 * smaller id (iOS takes the smaller UUID string).
 */
fun reviewContinueBookId(votes: Map<String, Int>, shelfIds: Set<String>): String? =
    votes.filterKeys { it in shelfIds }.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .firstOrNull()?.key

/** Neither paused nor marked 已掌握 or 已忽略: the item can be in a review queue (iOS `isInQueue`). */
fun reviewStateInQueue(state: WordReviewState): Boolean =
    !state.paused && state.mark != MARK_KNOWN && state.mark != MARK_IGNORED

/** The card on screen's subject. */
internal sealed interface ReviewSubject {
    data class Word(val word: WordLookupEntity) : ReviewSubject
    data class Sentence(val favorite: TranslationFavoriteEntity) : ReviewSubject
    data class Grammar(val point: LearningItemEntity, val example: ReadSentenceEntity?, val schedule: FsrsStateEntity?) : ReviewSubject
}

/**
 * The card on screen: the word or sentence, the encounter it shows (a word rotates through its encounters by
 * the answers so far, SPEC 7.1 item 8) and the book it counts for.
 */
internal data class ReviewCard(
    val id: String,
    val subject: ReviewSubject,
    val encounter: WordEncounterEntity?,
    val status: VocabularyStatus,
    val bookId: String?,
    val startingCard: com.jerreader.shared.review.FsrsCard? = null
)

/** Where 回到原文 goes: a book, a saved place, and a comic balloon to outline. */
internal data class ReviewOpenTarget(val bookId: String, val locatorJson: String?, val regionJson: String?, val page: Int? = null)

/** 回到原文 for a card, when the book is on the shelf and the place is known. */
internal fun reviewOpenTarget(card: ReviewCard, shelfIds: Set<String>): ReviewOpenTarget? {
    val (bookId, locator, region) = when (val subject = card.subject) {
        is ReviewSubject.Word -> {
            val encounter = card.encounter ?: return null
            Triple(encounter.bookId, encounter.locatorJson, encounter.regionJson)
        }
        is ReviewSubject.Grammar -> Triple(subject.example?.bookId, subject.example?.locatorJson, subject.example?.regionJson)
        is ReviewSubject.Sentence -> Triple(subject.favorite.bookId, subject.favorite.locatorJson, subject.favorite.regionJson)
    }
    val page = when (val subject = card.subject) {
        is ReviewSubject.Word -> card.encounter?.pageIndex
        is ReviewSubject.Sentence -> subject.favorite.pageIndex
        is ReviewSubject.Grammar -> subject.example?.pageIndex
    }
    if (bookId == null || !notebookCanOpen(bookId, locator, shelfIds, page)) return null
    return ReviewOpenTarget(bookId, locator, region, page)
}

private enum class ReviewPhase { INTRO, RUNNING, FINISHED }

/** The books by the time they were last opened, the book read most recently first (a review group is grouped in this order). */
private suspend fun reviewBookOrder(graph: AppGraph): List<String> =
    graph.database.bookDao().observeAll().first().map { it.id }

/** null when the record is gone or no longer in a queue (marked, paused, removed from the notebook). */
private suspend fun loadReviewCard(graph: AppGraph, candidate: ReviewCandidate, scopeBookId: String?): ReviewCard? {
    val repository = graph.learningRecords
    return when (candidate.kind) {
        ReviewItemKind.GRAMMAR -> {
            val dao = graph.database.learningAiDao()
            val point = dao.itemByKey(candidate.id)?.takeIf { it.status == "accepted" && it.kind == "grammar" } ?: return null
            val keys = dao.allItemSources().filter { it.itemKey == point.itemKey }.map { it.sentenceKey }
            val examples = keys.chunked(400).flatMap { dao.sentencesByKeys(it) }.sortedByDescending { it.lastReadAtEpochMillis }
            val example = examples.firstOrNull { scopeBookId == null || scopeBookId == it.bookId } ?: examples.firstOrNull()
            val state = dao.fsrsState(FsrsRows.key(FsrsRows.GRAMMAR, point.itemKey))
            ReviewCard(point.itemKey, ReviewSubject.Grammar(point, example, state), null,
                if (state == null) VocabularyStatus.NEW else VocabularyStatus.LEARNING, example?.bookId,
                state?.let(FsrsRows::card))
        }
        ReviewItemKind.WORD -> {
            val word = repository.lookupRecord(candidate.id) ?: return null
            if (!word.isFavorite) return null
            val state = WordReviewCodec.decode(word.reviewJson)
            if (!reviewStateInQueue(state)) return null
            val encounter = repository.reviewEncounter(word.lookupKey, state.answers.size, scopeBookId)
            ReviewCard(
                id = candidate.id,
                subject = ReviewSubject.Word(word),
                encounter = encounter,
                status = VocabularyStatusRules.of(state),
                bookId = encounter?.bookId ?: word.sourceBookId,
                startingCard = FsrsReviewService(graph.database.learningAiDao()).startingCard(FsrsRows.WORD, word.lookupKey, state)
            )
        }
        ReviewItemKind.SENTENCE -> {
            val favorite = graph.database.learningDao().translationFavorite(candidate.id) ?: return null
            val state = WordReviewCodec.decode(favorite.reviewJson)
            if (!reviewStateInQueue(state)) return null
            ReviewCard(
                id = candidate.id,
                subject = ReviewSubject.Sentence(favorite),
                encounter = null,
                status = VocabularyStatusRules.of(state),
                bookId = favorite.bookId,
                startingCard = FsrsReviewService(graph.database.learningAiDao()).startingCard(FsrsRows.SENTENCE, favorite.favoriteKey, state)
            )
        }
    }
}

/**
 * [mode]'s review group, optionally limited to [bookId] (练这本: [bookTitle] is written above the card).
 * [showsIntro] opens on a page that picks the scope (练习); otherwise the group starts at once (今天, 练这本).
 * The queue is taken when the group begins; 词语复习's intro also lists 管理复习 (暂停／恢复, 重置进度).
 */
@Composable
fun ReviewSessionScreen(
    graph: AppGraph,
    mode: ReviewMode,
    bookId: String?,
    bookTitle: String?,
    showsIntro: Boolean,
    selection: List<ReviewCandidate>? = null
) {
    val repository = graph.learningRecords
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val palette = jerreaderPalette
    val secondary = MaterialTheme.colorScheme.plainSecondary
    val books by remember(graph) { graph.database.bookDao().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val shelfIds = remember(books) { books.map { it.id }.toSet() }
    val bookTitles = remember(books) { books.associate { it.id to it.title } }

    var phase by remember { mutableStateOf(if (showsIntro) ReviewPhase.INTRO else ReviewPhase.RUNNING) }
    var scopeBookId by remember { mutableStateOf(bookId) }
    var plannedForIntro by remember { mutableIntStateOf(0) }
    var introTick by remember { mutableIntStateOf(0) }
    var queue by remember { mutableStateOf(emptyList<ReviewCandidate>()) }
    var planned by remember { mutableIntStateOf(0) }
    var completed by remember { mutableIntStateOf(0) }
    var tally by remember { mutableStateOf(ReviewTally()) }
    var votes by remember { mutableStateOf(emptyMap<String, Int>()) }
    var current by remember { mutableStateOf<ReviewCard?>(null) }
    var revealed by remember { mutableStateOf(false) }
    var forecast by remember { mutableStateOf<ReviewForecast?>(null) }
    var moreRemain by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val reduced = LocalJerreaderReduceMotion.current
    val exit = remember { Animatable(0f) }
    var leaving by remember { mutableStateOf<ReviewGrade?>(null) }
    var saveFailures by remember { mutableIntStateOf(0) }
    var started by remember { mutableStateOf(false) }
    var celebration by remember { mutableIntStateOf(0) }

    suspend fun plan(): List<ReviewCandidate> =
        repository.reviewSession(scopeBookId, reviewBookOrder(graph), limits = mode.limits)

    /** The next card that can still be shown: a word marked 已掌握 or 已忽略 since, or one deleted, is passed over. */
    suspend fun loadNext() {
        current = null
        while (queue.isNotEmpty()) {
            val loaded = loadReviewCard(graph, queue.first(), scopeBookId)
            if (loaded != null) {
                current = loaded
                return
            }
            queue = queue.drop(1)
            planned = maxOf(planned - 1, completed)
        }
    }

    suspend fun finish() {
        moreRemain = selection == null && plan().isNotEmpty()
        phase = ReviewPhase.FINISHED
        celebration++
    }

    fun begin() {
        if (busy) return
        busy = true
        started = true
        scope.launch {
            try {
                error = null
                val session = selection ?: plan()
                queue = session
                planned = session.size
                completed = 0
                tally = ReviewTally()
                votes = emptyMap()
                revealed = false
                loadNext()
                phase = ReviewPhase.RUNNING
                if (current == null) finish()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "未能载入复习内容。"
            } finally {
                busy = false
            }
        }
    }

    fun answer(grade: ReviewGrade) {
        val card = current ?: return
        if (busy || !revealed) return
        val prepared = forecast ?: return
        busy = true
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val saved = when (val subject = card.subject) {
                    is ReviewSubject.Word -> {
                        // 2.10.0: the next due time comes from FSRS (the repository decides); the record keeps the answer as before.
                        repository.gradeWord(subject.word.lookupKey, grade, now, card.bookId, subject.word, prepared)
                    }
                    is ReviewSubject.Grammar -> graph.database.withTransaction {
                        val dao = graph.database.learningAiDao()
                        val key = subject.point.itemKey
                        if (dao.itemByKey(key)?.status != "accepted" ||
                            dao.fsrsState(FsrsRows.key(FsrsRows.GRAMMAR, key)) != subject.schedule) null
                        else FsrsReviewService(dao).grade(FsrsRows.GRAMMAR, key, WordReviewState(
                            lastScheduledAt = subject.schedule?.updatedAtEpochMillis), grade, now, card.bookId, prepared)
                    }
                    is ReviewSubject.Sentence -> repository.gradeFavorite(subject.favorite.favoriteKey, grade, now, subject.favorite, prepared)
                }
                if (saved == null) {
                    queue = queue.drop(1)
                    planned = maxOf(planned - 1, completed)
                    revealed = false
                    loadNext()
                    if (current == null) finish()
                    error = "这张卡已更新或已移出复习，已跳过。"
                    return@launch
                }
                error = null
                leaving = grade
                exit.animateTo(1f, tween(if (reduced) 180 else 430, easing = FastOutLinearInEasing))
                if (queue.isNotEmpty()) queue = queue.drop(1)
                completed++
                tally = tally.add(grade)
                card.bookId?.let { id -> votes = votes + (id to ((votes[id] ?: 0) + 1)) }
                revealed = false
                loadNext()
                leaving = null
                exit.snapTo(0f)
                // Success for 认识 and for the answer that ends the group, a warning for 不认识.
                val finishesGroup = current == null
                when {
                    finishesGroup || grade == ReviewGrade.KNOWN -> haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    grade == ReviewGrade.UNKNOWN -> haptics.performHapticFeedback(HapticFeedbackType.Reject)
                    else -> Unit
                }
                if (finishesGroup) finish()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                leaving = null
                saveFailures++
                error = "复习进度未能保存，请重试。"
            } finally {
                busy = false
            }
        }
    }

    fun speak(text: String, language: LanguageCode) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        scope.launch {
            try {
                graph.speechService.speak(trimmed, language)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "系统语音暂时不可用，请根据读音继续复习。"
            }
        }
    }

    fun openSource(target: ReviewOpenTarget) {
        scope.launch {
            if (!openLearningSource(context, graph, target.bookId, target.locatorJson, target.regionJson, target.page)) {
                error = "这本书已不在书架上。"
            }
        }
    }

    DisposableEffect(Unit) { onDispose { graph.speechService.stop() } }
    // 今天 and 练这本 start at once; 练习 shows the intro first.
    LaunchedEffect(Unit) {
        if (!started && !showsIntro) begin()
    }
    LaunchedEffect(scopeBookId, introTick, phase, books) {
        if (showsIntro && phase == ReviewPhase.INTRO) {
            plannedForIntro = try {
                plan().size
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                0
            }
        }
    }

    // 管理复习: the words in the notebook, only on 词语复习's intro with no book chosen.
    val showsManage = mode == ReviewMode.WORDS && showsIntro && scopeBookId == null && phase == ReviewPhase.INTRO
    val manageWords by remember(graph) { repository.observeWords() }.collectAsStateWithLifecycle(emptyList())
    val manageRows by produceState(emptyList<Pair<WordLookupEntity, WordReviewState>>(), manageWords, showsManage) {
        value = if (showsManage) {
            withContext(Dispatchers.Default) {
                manageWords.filter { it.isFavorite && !it.lookupKey.startsWith("demo|") }.sortedBy { it.createdAtEpochMillis }
                    .map { it to WordReviewCodec.decode(it.reviewJson) }
            }
        } else {
            emptyList()
        }
    }
    fun saveManaged(word: WordLookupEntity, state: WordReviewState?) {
        scope.launch {
            try {
                if (state == null) repository.resetSchedule(word.lookupKey) else repository.saveReview(word.lookupKey, state)
                error = null
                introTick++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "复习进度未能保存，请重试。"
            }
        }
    }

    var resetting by remember { mutableStateOf<WordLookupEntity?>(null) }
    resetting?.let { word ->
        com.jerreader.shared.ui.JerreaderAlertDialog(onDismissRequest = { resetting = null }, title = { Text("重置复习进度？") },
            text = { Text("“" + word.surfaceForm + "”会从新词开始，保留收藏、历史评级、手动标记和暂停状态。") },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { resetting = null }) { Text("取消") } },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { resetting = null; saveManaged(word, null) }) { Text("确认重置", color = com.jerreader.shared.ui.jerreaderPalette.destructive) } })
    }
    val continueBookId = remember(votes, shelfIds) { reviewContinueBookId(votes, shelfIds) }

    LearningPage {
        if (bookTitle != null) {
            item(key = "book-title", contentType = "book-title") {
                Text("《$bookTitle》", style = JerreaderLearningType.headline, modifier = Modifier.testTag("review-book-title"))
            }
        }
        error?.let { message ->
            item(key = "error", contentType = "error") {
                Text(message, style = JerreaderLearningType.subheadline, color = palette.vermilion)
            }
        }
        when (phase) {
            ReviewPhase.INTRO -> item(key = "intro", contentType = "review-card") {
                LearningCard {
                    Text(
                        text = if (mode == ReviewMode.SENTENCES) {
                            "收藏的原句和漫画台词按 1、3、7、14、30、60 天的间隔复习；每组最多 10 句。"
                        } else {
                            "每组最多 10 个词。先回忆原句中的意思，再查看释义。"
                        },
                        style = JerreaderLearningType.subheadline,
                        color = secondary
                    )
                    // iOS's Menu row is 44 tall (the tap target): 范围 sits 42-43 below the blurb and above the count.
                    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "范围",
                            Modifier.weight(1f),
                            style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold)
                        )
                        LearningMenuPicker<String?>(
                            selected = scopeBookId,
                            options = listOf<String?>(null) + books.map { it.id },
                            description = "范围",
                            label = { id -> if (id == null) "全部" else bookTitles[id] ?: "全部" },
                            onSelect = { scopeBookId = it },
                            modifier = Modifier.testTag("review-scope"),
                            showsChevron = false
                        )
                    }
                    Text(
                        text = if (plannedForIntro > 0) "本组 $plannedForIntro 张" else "现在没有到期的，也没有新的可学。",
                        style = JerreaderLearningType.subheadline,
                        color = secondary,
                        modifier = Modifier.testTag("review-intro-count")
                    )
                    LearningButton(
                        onClick = { begin() },
                        modifier = Modifier.testTag("review-begin"),
                        enabled = plannedForIntro > 0 && !busy,
                        kind = LearningButtonKind.FILLED,
                        fullWidth = true
                    ) { Text("开始复习") }
                }
            }
            ReviewPhase.RUNNING -> current?.let { card ->
                item(key = "card", contentType = "review-card") {
                    key(card.id) {
                        ReviewRunningCard(
                            graph = graph,
                            card = card,
                            completed = completed,
                            planned = planned,
                            revealed = revealed,
                            saving = busy,
                            leaving = leaving,
                            progress = { exit.value },
                            saveFailures = saveFailures,
                            shelfIds = shelfIds,
                            forecast = forecast.takeIf { revealed },
                            onReveal = {
                                forecast = ReviewForecast(card.startingCard, System.currentTimeMillis())
                                revealed = true
                            },
                            onGrade = ::answer,
                            onSpeak = ::speak,
                            onOpenSource = ::openSource
                        )
                    }
                }
            }
            ReviewPhase.FINISHED -> item(key = "finished", contentType = "review-card") {
                LearningCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        JerreaderGlyph(JerreaderIcon.CHECK_CIRCLE_FILLED, palette.jade, Modifier.size(36.dp).jerreaderBounce(celebration))
                        Text(
                            text = reviewResultLine(completed, tally),
                            modifier = Modifier.weight(1f).testTag("review-result"),
                            style = JerreaderLearningType.headline
                        )
                    }
                    continueBookId?.let { id ->
                        LearningButton(
                            onClick = {
                                scope.launch {
                                    if (!openLearningSource(context, graph, id, null)) error = "这本书已不在书架上。"
                                }
                            },
                            modifier = Modifier.testTag("review-continue"),
                            kind = LearningButtonKind.FILLED,
                            fullWidth = true
                        ) { Text("继续读《${bookTitles[id].orEmpty()}》") }
                    }
                    if (moreRemain) {
                        LearningButton(onClick = { begin() }, modifier = Modifier.testTag("review-again"), enabled = !busy) {
                            Text("再来一组")
                        }
                    }
                }
            }
        }
        if (showsManage && manageRows.isNotEmpty()) {
            item(key = "manage-heading", contentType = "heading") { JerreaderLearningSectionHeading(title = "管理复习") }
            items(manageRows, key = { "manage:${it.first.lookupKey}" }, contentType = { "manage" }) { (word, state) ->
                LearningCard {
                    Text(word.surfaceForm, style = JerreaderLearningType.headline)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        JerreaderKindDot(VocabularyStatusRules.of(state).tint())
                        Text(manageStatusText(state), style = JerreaderLearningType.caption, color = secondary)
                    }
                    LearningActions {
                        LearningButton(
                            onClick = { saveManaged(word, state.copy(paused = !state.paused)) },
                            kind = LearningButtonKind.TINTED
                        ) { Text(if (state.paused) "恢复" else "暂停") }
                        // 重置进度 keeps a mark: only the schedule starts over.
                        LearningButton(
                            onClick = { resetting = word },
                            kind = LearningButtonKind.TINTED
                        ) { Text("重置进度") }
                    }
                }
            }
        }
    }
}

private fun manageStatusText(state: WordReviewState): String = when {
    state.paused -> "已暂停"
    state.mark != null -> VocabularyStatusRules.of(state).title
    state.answers.isEmpty() && state.lastScheduledAt == null -> "新词"
    else -> "下次：${SimpleDateFormat("yyyy年M月d日 H:mm", Locale.CHINA).format(Date(state.dueAt))}"
}

/** One card of the group: the progress, the front, then 显示释义／显示译文 or the back with the three grades. */
@Composable
private fun ReviewRunningCard(
    graph: AppGraph,
    card: ReviewCard,
    completed: Int,
    planned: Int,
    revealed: Boolean,
    saving: Boolean,
    leaving: ReviewGrade?,
    progress: () -> Float,
    saveFailures: Int,
    shelfIds: Set<String>,
    forecast: ReviewForecast?,
    onReveal: () -> Unit,
    onGrade: (ReviewGrade) -> Unit,
    onSpeak: (String, LanguageCode) -> Unit,
    onOpenSource: (ReviewOpenTarget) -> Unit
) {
    val palette = jerreaderPalette
    val secondary = MaterialTheme.colorScheme.plainSecondary
    val openTarget = reviewOpenTarget(card, shelfIds)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "本组已完成 $completed / $planned",
                style = JerreaderLearningType.caption.copy(fontWeight = FontWeight.SemiBold),
                color = secondary,
                modifier = Modifier.testTag("review-progress")
            )
            JerreaderProgressBar(progress = if (planned > 0) completed.toFloat() / planned else 0f)
        }
        ReviewDeck((planned - completed - 1).coerceIn(0, 2), revealed, saving, leaving, progress, saveFailures, forecast, onGrade) {
            when (val subject = card.subject) {
                is ReviewSubject.Grammar -> {
                    LearningStatusChip(card.status)
                    // iOS `.title` semibold.
                    Text(subject.point.canonical, style = JerreaderLearningType.title2.copy(
                        fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold))
                    subject.example?.let {
                        Text(it.sourceText)
                        it.bookTitle?.takeIf(String::isNotBlank)?.let { title -> ReviewBookCaption(title) }
                    }
                    if (revealed) {
                        ReviewLabelled("用法", subject.point.meaning)
                        subject.example?.let { ReviewLabelled("译文", it.translatedText) }
                    }
                }
                is ReviewSubject.Word -> {
                    val word = subject.word
                    val encounter = card.encounter
                    val crop = encounter?.cropFileName
                    val sentence = encounter?.sentence
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = word.surfaceForm,
                            modifier = Modifier.weight(1f),
                            style = JerreaderLearningType.largeTitle.copy(fontFamily = jerreaderSerifFamily(word.surfaceForm))
                        )
                        LearningStatusChip(card.status)
                    }
                    if (encounter != null) {
                        if (crop != null) {
                            LearningCropImage(graph, crop, modifier = Modifier.testTag("review-crop"), maxHeight = 260.dp)
                            encounter.bookTitle?.takeIf(String::isNotBlank)?.let { ReviewBookCaption(it) }
                        } else if (sentence != null) {
                            Text(
                                text = learningHighlighted(sentence, encounter.surface, word.surfaceForm, tint = palette.accent),
                                modifier = Modifier.fillMaxWidth().jerreaderQuoteBar(palette.accent.copy(alpha = 0.35f)),
                                style = JerreaderLearningType.body.copy(fontFamily = jerreaderSerifFamily(sentence))
                            )
                            encounter.bookTitle?.takeIf(String::isNotBlank)?.let { ReviewBookCaption(it) }
                        }
                    }
                    if (revealed) {
                        word.reviewReading?.let { Text(it, style = JerreaderLearningType.title3, color = secondary) }
                        val definitions = word.definitionsText.split(LearningRecordRepository.DEFINITION_SEPARATOR).filter(String::isNotBlank)
                        definitions.forEachIndexed { index, text ->
                            Text(if (definitions.size == 1) text else (index + 1).toString() + ". " + text,
                                style = JerreaderLearningType.body)
                        }
                        if (encounter != null) {
                            if (crop != null && !sentence.isNullOrBlank()) ReviewLabelled("识字原文", sentence)
                            com.jerreader.shared.learning.LearningSessionRules.sentenceTranslation(
                                encounter.translation, word.definitionsText.split(LearningRecordRepository.DEFINITION_SEPARATOR)
                            )?.let { ReviewLabelled("译文", it) }
                        }
                    }
                }
                is ReviewSubject.Sentence -> {
                    LearningStatusChip(card.status)
                    val favorite = subject.favorite
                    val crop = favorite.cropFileName
                    val title = favorite.bookTitle?.takeIf(String::isNotBlank)
                    if (crop != null) {
                        LearningCropImage(graph, crop, modifier = Modifier.testTag("review-crop"), maxHeight = 260.dp)
                        title?.let { ReviewBookCaption(it) }
                    } else {
                        Text(
                            text = favorite.sourceText,
                            modifier = Modifier.fillMaxWidth(),
                            style = JerreaderLearningType.title3.copy(
                                fontFamily = jerreaderSerifFamily(favorite.sourceText),
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                        title?.let { ReviewBookCaption(it) }
                    }
                    if (revealed) {
                        if (crop != null) ReviewLabelled("识字原文", favorite.sourceText)
                        ReviewLabelled("译文", favorite.translatedText)
                    }
                }
            }
        }
        if (!revealed) {
            LearningButton(onClick = onReveal, modifier = Modifier.testTag("review-reveal"),
                kind = LearningButtonKind.FILLED, fullWidth = true) {
                Text(if (card.subject is ReviewSubject.Sentence) "显示译文" else "显示释义")
            }
        } else {
            when (val subject = card.subject) {
                is ReviewSubject.Word -> {
                    val language = LanguageCode.fromTag(subject.word.language) ?: LanguageCode.JAPANESE
                    ReviewAnswerActions(subject.word.surfaceForm.takeIf { language == LanguageCode.JAPANESE },
                        card.encounter?.sentence.takeIf { language == LanguageCode.JAPANESE },
                        language, openTarget, onSpeak, onOpenSource, saving)
                }
                is ReviewSubject.Sentence -> {
                    val language = LanguageCode.fromTag(subject.favorite.sourceLanguage) ?: LanguageCode.JAPANESE
                    ReviewAnswerActions(null, subject.favorite.sourceText.takeIf { language == LanguageCode.JAPANESE },
                        language, openTarget, onSpeak, onOpenSource, saving)
                }
                is ReviewSubject.Grammar ->
                    ReviewAnswerActions(null, subject.example?.sourceText, LanguageCode.fromTag(subject.point.language)
                        ?: LanguageCode.JAPANESE, openTarget, onSpeak, onOpenSource, saving)
            }
            forecast?.let { ReviewGradeButtons(saving, it, onGrade) }
        }
    }
}

@Composable
private fun ReviewDeck(
    depth: Int, revealed: Boolean, saving: Boolean, leaving: ReviewGrade?, progress: () -> Float,
    saveFailures: Int, forecast: ReviewForecast?, onGrade: (ReviewGrade) -> Unit, content: @Composable () -> Unit
) {
    val paper = jerreaderPalette.store
    val shape = RoundedCornerShape(paper.radii.reviewCard.dp)
    val reduced = LocalJerreaderReduceMotion.current
    val haptics = LocalHapticFeedback.current
    val grade by rememberUpdatedState(onGrade)
    var drag by remember { mutableFloatStateOf(0f) }
    var reset by remember { mutableIntStateOf(0) }
    var tracking by remember { mutableStateOf(false) }
    LaunchedEffect(reset, saveFailures, tracking) {
        if (!tracking && drag != 0f) {
            if (reduced) drag = 0f
            else Animatable(drag).animateTo(0f, spring(dampingRatio = 0.74246f, stiffness = 200f)) { drag = value }
        }
    }
    val face = Modifier.fillMaxSize().shadow(6.dp, shape).clip(shape).background(paper.homePaper)
        .then(if (LocalJerreaderBackdropGlow.current) Modifier.storeTexture("paper", 0.26f) else Modifier)
        .border(0.7.dp, paper.separator, shape)
    val touch = Modifier.pointerInput(revealed, saving) {
        if (!revealed || saving) return@pointerInput
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val tracker = VelocityTracker()
            tracker.addPosition(first.uptimeMillis, first.position)
            var past = false
            var accepted = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.singleOrNull()?.takeIf { it.id == first.id && !it.isConsumed } ?: break
                    val x = (pointer.position.x - first.position.x) / density
                    val y = (pointer.position.y - first.position.y) / density
                    tracker.addPosition(pointer.uptimeMillis, pointer.position)
                    if (!tracking && maxOf(abs(x), abs(y)) > 12f) {
                        if (!LearningLoop.horizontal(x, y)) break
                        tracking = true
                    }
                    if (tracking) {
                        pointer.consume()
                        drag = x
                        if (!past && abs(x) > 80f) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        past = abs(x) > 80f
                    }
                    if (!pointer.pressed) {
                        val direction = LearningLoop.swipe(tracking, x, y, tracker.calculateVelocity().x / density)
                        if (direction != 0) {
                            accepted = true
                            grade(if (direction > 0) ReviewGrade.KNOWN else ReviewGrade.UNKNOWN)
                        }
                        break
                    }
                }
            } finally {
                if (tracking && !accepted) { tracking = false; reset++ }
            }
        }
    }
    LaunchedEffect(saveFailures) { if (saveFailures > 0) tracking = false }
    val scroll = rememberScrollState()
    // A long card owns the whole vertical gesture, including any travel
    // left at its edge. Short cards still let a compact page scroll.
    val cardScroll = remember(scroll) {
        object : NestedScrollConnection {
            private val overflows get() = scroll.canScrollForward || scroll.canScrollBackward

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (overflows) Offset(0f, available.y) else Offset.Zero

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                if (overflows) Velocity(0f, available.y) else Velocity.Zero
        }
    }
    val screen = LocalConfiguration.current
    val controls = if (screen.fontScale >= 1.3f) 450 else 370
    val height = (screen.screenHeightDp - controls).coerceIn(240, 460).dp
    Box(Modifier.fillMaxWidth().padding(bottom = (depth * 14).dp).height(height).then(touch)) {
        for (i in depth downTo 1) {
            Box(Modifier.graphicsLayer {
                val level = i - if (reduced) 0f else progress()
                scaleX = 1f - 0.055f * level
                scaleY = scaleX
                translationY = 25f * density * level
            }.then(face))
        }
        CompositionLocalProvider(LocalContentColor provides paper.paperText) {
            Column(Modifier.testTag("review-sheet").graphicsLayer {
                val p = progress()
                val direction = when (leaving) { ReviewGrade.KNOWN -> 1; ReviewGrade.UNKNOWN -> -1; else -> 0 }
                if (reduced) alpha = 1f - p
                else {
                    translationX = drag * density * (1f - p) + direction * (size.width + 200f * density) * p
                    rotationZ = drag * 0.045f * (1f - p) + direction * 24f * p
                    if (leaving == ReviewGrade.FUZZY) { translationY = 440f * density * p; alpha = 1f - p }
                }
            }.then(face).drawWithContent {
                drawContent()
                if (scroll.canScrollForward) {
                    val top = (size.height - 16.dp.toPx()).coerceAtLeast(0f)
                    drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(paper.homePaper.copy(alpha = 0f), paper.homePaper), top, size.height))
                }
            }.nestedScroll(cardScroll).verticalScroll(scroll, enabled = !saving).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        }
        if (tracking && kotlin.math.abs(drag) > 80f && forecast != null && !saving) {
            val choice = if (drag > 0) ReviewGrade.KNOWN else ReviewGrade.UNKNOWN
            Text(choice.title + " · " + forecast.label(choice.rating()), style = MaterialTheme.typography.labelLarge,
                color = paper.paperText, modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                    .background(paper.homePaper, RoundedCornerShape(24.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
        }
    }
}

/** 朗读单词, 朗读原句·跟读 (Japanese) and 回到原文. */
@Composable
private fun ReviewAnswerActions(
    speakWord: String?,
    speakSentence: String?,
    language: LanguageCode,
    openTarget: ReviewOpenTarget?,
    onSpeak: (String, LanguageCode) -> Unit,
    onOpenSource: (ReviewOpenTarget) -> Unit,
    saving: Boolean
) {
    LearningActions {
        if (speakWord != null) {
            LearningButton(enabled = !saving, onClick = { onSpeak(speakWord, language) }, kind = LearningButtonKind.TINTED) { Text("朗读单词") }
        }
        if (!speakSentence.isNullOrBlank()) {
            LearningButton(enabled = !saving, onClick = { onSpeak(speakSentence, language) }, kind = LearningButtonKind.TINTED) { Text("朗读原句·跟读") }
        }
        if (openTarget != null) {
            LearningButton(
                enabled = !saving, onClick = { onOpenSource(openTarget) },
                modifier = Modifier.testTag("review-open-source"),
                kind = LearningButtonKind.TINTED
            ) { Text("回到原文") }
        }
    }
}

@Composable
internal fun ReviewGradeButtons(saving: Boolean, forecast: ReviewForecast, onGrade: (ReviewGrade) -> Unit) {
    val palette = jerreaderPalette
    ReviewGradeLayout {
        ReviewGrade.entries.forEach { grade ->
            JerreaderTintedButton(
                text = grade.title,
                subtitle = forecast.label(grade.rating()),
                onClick = { onGrade(grade) },
                modifier = Modifier.testTag(
                    when (grade) {
                        ReviewGrade.UNKNOWN -> "review-grade-unknown"
                        ReviewGrade.FUZZY -> "review-grade-fuzzy"
                        ReviewGrade.KNOWN -> "review-grade-known"
                    }
                ),
                enabled = !saving,
                tint = when (grade) {
                    ReviewGrade.UNKNOWN -> palette.vermilion
                    ReviewGrade.FUZZY -> palette.gold
                    ReviewGrade.KNOWN -> palette.jade
                },
                height = 58.dp,
                fullWidth = true
            )
        }
    }
}

@Composable
private fun ReviewBookCaption(title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        JerreaderGlyph(JerreaderIcon.BOOK_CLOSED, MaterialTheme.colorScheme.plainSecondary, Modifier.size(12.dp))
        Text(title, style = JerreaderLearningType.caption, color = MaterialTheme.colorScheme.plainSecondary)
    }
}

@Composable
private fun ReviewLabelled(title: String, text: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            title,
            style = JerreaderLearningType.caption.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.plainSecondary
        )
        Text(text, style = JerreaderLearningType.body)
    }
}

/**
 * iOS `ViewThatFits` around the grades: side by side 8 apart and equally wide
 * when their natural widths fit, otherwise stacked 8 apart at full width.
 */
@Composable
private fun ReviewGradeLayout(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val gap = 8.dp.roundToPx()
        val gaps = gap * (measurables.size - 1).coerceAtLeast(0)
        val ideal = (measurables.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0) * measurables.size + gaps
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else ideal
        if (measurables.isNotEmpty() && ideal <= width) {
            val each = (width - gaps) / measurables.size
            val placeables = measurables.map { it.measure(Constraints.fixedWidth(each)) }
            val height = placeables.maxOf { it.height }
            layout(width, height) {
                placeables.forEachIndexed { index, placeable ->
                    placeable.placeRelative(index * (each + gap), (height - placeable.height) / 2)
                }
            }
        } else {
            val placeables = measurables.map { it.measure(Constraints.fixedWidth(width)) }
            val height = placeables.sumOf { it.height } + gaps
            layout(width, height) {
                var y = 0
                placeables.forEach { placeable ->
                    placeable.placeRelative(0, y)
                    y += placeable.height + gap
                }
            }
        }
    }
}
