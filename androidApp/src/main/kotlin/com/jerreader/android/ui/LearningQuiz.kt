package com.jerreader.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyListScope
import com.jerreader.android.AppGraph
import com.jerreader.android.data.QuizAnswerEntity
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.learning.LearningItemActions
import com.jerreader.android.learning.QuizQuestionView
import com.jerreader.android.learning.QuizRepository
import com.jerreader.android.learning.QuizSession
import com.jerreader.android.learning.QuizSetResult
import com.jerreader.shared.ai.QuizScope
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.LocalJerreaderColors
import com.jerreader.shared.ui.JerreaderSegmentedPicker
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.jerreaderPaperCard
import com.jerreader.shared.ui.jerreaderQuoteBar
import com.jerreader.shared.ui.plainSecondary
import com.jerreader.shared.ui.plainTertiary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/** The stages of 一键出题: pick the range, wait for the set, do the questions, the result. */
private sealed interface QuizStage {
    data object Setup : QuizStage
    data class Waiting(val taskId: String, val since: Long) : QuizStage
    data class Playing(val session: QuizSession) : QuizStage
    data class Done(val result: QuizSetResult, val weak: List<String>) : QuizStage
}

/** What a failed 出题 task says, in words (the task keeps only a category). */
internal fun quizFailureMessage(error: String?): String = when {
    error == null -> "出题没有成功，请再试一次。"
    error.startsWith("notEnoughMaterial") -> "范围里的素材不够（至少 3 个已加入的词或语法点）。先在“今天”里确认几个，或放宽范围。"
    error == "notConfigured" -> "还没有配置 AI。先到设置的“AI 大模型”里配置。"
    error == "dailyLimit" -> "今天的 AI 用量到上限了。"
    error == "quota" -> "服务商说额度用完了。"
    error == "noQuestions" -> "这次没有出成可用的题（格式不对或已被你标过“题有问题”），再试一次。"
    else -> "出题没有成功（${error.take(40)}），请再试一次。"
}

/**
 * 练习 › 一键出题 (2.10.0 R3, PLAN_3.0.0 §3 D): the range card (来源、类型、级别、状态、题量; nothing picked = today's
 * recommendation), the question pages (选择、排序; 看提示 counts as 模糊; 题有问题 removes it (in the feedback row, as on iOS); 答错或犹豫后 讲一下) and
 * the result. The local side picks the material, the AI only makes the questions; without AI the entry stays and says so.
 */
@Composable
fun LearningQuizScreen(
    graph: AppGraph,
    autoStartPrepared: Boolean,
    onOpenAISettings: () -> Unit,
    onOpenCloze: () -> Unit,
    modifier: Modifier = Modifier,
    /** The bar title while a question is up ("第 1 / 3 题", as the iOS navigation title); null on every other page. */
    onPlayTitle: (String?) -> Unit = {}
) {
    val dao = remember(graph) { graph.database.learningAiDao() }
    val repository = remember(graph) { QuizRepository(dao, graph.learningRecords, LearningItemActions(dao, graph.learningRecords)) }
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf<QuizStage>(QuizStage.Setup) }
    var range by remember { mutableStateOf(QuizScope()) }
    var count by remember { mutableStateOf(10) }
    var message by remember { mutableStateOf<String?>(null) }
    val configured = remember(graph) { runCatching { graph.translationSettings.isAIFeatureConfigured() }.getOrDefault(false) }
    val books by produceState<List<LibraryBook>>(emptyList(), graph) { graph.repository.observeBooks().collect { value = it } }
    val prepared by produceState<com.jerreader.android.data.QuizSetEntity?>(null, stage) {
        if (stage == QuizStage.Setup) value = dao.preparedSetSince(startOfTodayMs())
    }

    fun open(setId: String) {
        scope.launch {
            val session = repository.open(setId)
            if (session != null && session.questions.all { it.id in session.answered }) {
                val result = repository.finish(setId)
                stage = QuizStage.Done(result, repository.weakLabels(result))
            } else if (session == null) {
                message = "这一组已经做完了，出新的一组吧。"
                stage = QuizStage.Setup
            } else stage = QuizStage.Playing(session)
        }
    }

    fun start() {
        message = null
        scope.launch {
            if (range.isRecommendation) {
                val ready = dao.preparedSetSince(startOfTodayMs())
                if (ready != null) { open(ready.id); return@launch }
            }
            if (!configured) { onOpenAISettings(); return@launch }
            val since = System.currentTimeMillis()
            val task = graph.learningAutomation.prepareQuizNow(count, range)
            stage = QuizStage.Waiting(task.id, since)
        }
    }

    LaunchedEffect(autoStartPrepared) {
        if (autoStartPrepared) dao.preparedSetSince(startOfTodayMs())?.let { open(it.id) }
    }
    val waiting = stage as? QuizStage.Waiting
    LaunchedEffect(waiting) {
        if (waiting == null) return@LaunchedEffect
        while (true) {
            delay(600)
            val task = dao.task(waiting.taskId) ?: continue
            when (task.state) {
                "succeeded" -> {
                    val made = dao.manualSetSince(waiting.since)
                    if (made != null) open(made.id) else { message = quizFailureMessage("noQuestions"); stage = QuizStage.Setup }
                    return@LaunchedEffect
                }
                "failed", "cancelled" -> {
                    message = if (task.state == "cancelled") "已取消。" else quizFailureMessage(task.lastError)
                    stage = QuizStage.Setup
                    return@LaunchedEffect
                }
            }
        }
    }

    LearningTypography {
        when (val current = stage) {
            QuizStage.Setup -> QuizSetup(
                modifier = modifier, range = range, onRange = { range = it }, count = count, onCount = { count = it },
                books = books, configured = configured, preparedReady = prepared != null, message = message,
                onStart = ::start
            )
            is QuizStage.Waiting -> QuizWaiting(modifier) {
                scope.launch { graph.learningTasks.cancel(current.taskId); message = "已取消。"; stage = QuizStage.Setup }
            }
            is QuizStage.Playing -> QuizPlay(
                modifier = modifier, graph = graph, session = current.session, repository = repository, configured = configured,
                onOpenAISettings = onOpenAISettings,
                onPlayTitle = onPlayTitle,
                onFinished = { result ->
                    scope.launch { stage = QuizStage.Done(result, repository.weakLabels(result)) }
                }
            )
            is QuizStage.Done -> QuizResultPage(
                modifier = modifier, result = current.result, weak = current.weak,
                onAgain = { stage = QuizStage.Setup; start() },
                onClose = { stage = QuizStage.Setup }
            )
        }
    }
}

private fun startOfTodayMs(): Long = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

// MARK: 范围

private val QUIZ_LEVELS = listOf("N5", "N4", "N3", "N2", "N1")

/**
 * iOS `QuizSetupView`: 来源、类型、级别、状态 each a header over its own card, the count as a segmented control with
 * the recommendation footnote under it, then 出题; the no-AI line is the footnote at the bottom.
 */
@Composable
private fun QuizSetup(
    modifier: Modifier,
    range: QuizScope,
    onRange: (QuizScope) -> Unit,
    count: Int,
    onCount: (Int) -> Unit,
    books: List<LibraryBook>,
    configured: Boolean,
    preparedReady: Boolean,
    message: String?,
    onStart: () -> Unit
) {
    val secondary = MaterialTheme.colorScheme.plainSecondary
    LearningPage(modifier) {
        if (preparedReady) {
            item(key = "prepared") {
                LearningCard(Modifier.testTag("quiz-prepared-card")) {
                    Text("今天的一组已经备好", style = JerreaderLearningType.headline)
                    Text("离线也能做。", style = JerreaderLearningType.subheadline, color = secondary)
                    LearningButton(onClick = onStart, kind = LearningButtonKind.FILLED, fullWidth = true, enabled = range.isRecommendation, modifier = Modifier.testTag("quiz-start-prepared")) {
                        Text("开始这一组")
                    }
                }
            }
        }
        item(key = "source") {
            QuizSection("来源", extraTop = 0.dp, verticalPadding = 14.5.dp) {
                Column(Modifier.testTag("quiz-range-card"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    QuizRow("来源") {
                        LearningMenuPicker(
                            selected = range.source,
                            options = listOf(QuizScope.SOURCE_ALL, QuizScope.SOURCE_BOOK, QuizScope.SOURCE_RECENT7, QuizScope.SOURCE_FAVORITES),
                            description = "来源",
                            label = { sourceTitle(it) },
                            onSelect = { picked ->
                                onRange(range.copy(source = picked, bookId = if (picked == QuizScope.SOURCE_BOOK) books.firstOrNull()?.id else null))
                            },
                            modifier = Modifier.testTag("quiz-source"),
                            minHeight = 22.dp, horizontalPadding = 0.dp, chevronSize = 14.dp
                        )
                    }
                    if (range.source == QuizScope.SOURCE_BOOK) {
                        QuizRow("书") {
                            if (books.isEmpty()) Text("书架是空的", style = JerreaderLearningType.subheadline, color = secondary)
                            else LearningMenuPicker(
                                selected = books.firstOrNull { it.id == range.bookId } ?: books.first(),
                                options = books, description = "哪本书", label = { it.title },
                                onSelect = { onRange(range.copy(bookId = it.id)) },
                                modifier = Modifier.testTag("quiz-book"),
                                minHeight = 22.dp, horizontalPadding = 0.dp, chevronSize = 14.dp
                            )
                        }
                    }
                }
            }
        }
        item(key = "kind") {
            QuizSection("类型") {
                QuizChips {
                    QuizChip("词", "word" in range.kinds, "quiz-kind-word") { onRange(range.copy(kinds = range.kinds.toggled("word"))) }
                    QuizChip("语法", "grammar" in range.kinds, "quiz-kind-grammar") { onRange(range.copy(kinds = range.kinds.toggled("grammar"))) }
                }
            }
        }
        item(key = "level") {
            QuizSection("级别") {
                QuizChips {
                    QUIZ_LEVELS.forEach { level ->
                        QuizChip(level, level in range.levels, "quiz-level-$level") { onRange(range.copy(levels = range.levels.toggled(level))) }
                    }
                }
            }
        }
        item(key = "state") {
            QuizSection("状态") {
                QuizChips {
                    QuizChip("新", "new" in range.states, "quiz-state-new") { onRange(range.copy(states = range.states.toggled("new"))) }
                    QuizChip("学习中", "learning" in range.states, "quiz-state-learning") { onRange(range.copy(states = range.states.toggled("learning"))) }
                    QuizChip("到期", "due" in range.states, "quiz-state-due") { onRange(range.copy(states = range.states.toggled("due"))) }
                }
            }
        }
        item(key = "count") {
            Column(Modifier.padding(top = 19.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.fillMaxWidth().quizFormCard().padding(horizontal = 20.dp, vertical = 8.5.dp)) {
                    JerreaderSegmentedPicker(
                        options = listOf(10, 20, 30).map { it to "$it 题" }, selected = count, onSelect = onCount,
                        modifier = Modifier.testTag("quiz-count")
                    )
                }
                Text(
                    if (range.isRecommendation) "什么都不选就是今日推荐：从你接受的词和语法点里挑。" else "只从符合所选范围的词和语法点里出题。",
                    modifier = Modifier.padding(horizontal = 20.dp), style = JerreaderLearningType.footnote, color = secondary
                )
            }
        }
        item(key = "start") {
            // iOS: the button is a Form row set 20 in from the page margin, 48 tall, with the footnote 20 below it.
            Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                LearningButton(
                    onClick = onStart, kind = LearningButtonKind.FILLED, fullWidth = true, height = 48.dp,
                    modifier = Modifier.padding(horizontal = 20.dp).testTag("quiz-start")
                ) { Text("出题") }
                if (message != null) {
                    Text(message, style = JerreaderLearningType.footnote, color = jerreaderPalette.vermilion, modifier = Modifier.testTag("quiz-message"))
                }
                if (!configured) {
                    Text(
                        "还没有配置 AI：点“出题”去配置；也可以用词语复习和原句挖空练习。",
                        style = JerreaderLearningType.footnote, color = secondary, modifier = Modifier.padding(horizontal = 20.dp).testTag("quiz-no-ai")
                    )
                }
            }
        }
    }
}

private fun sourceTitle(source: String) = when (source) {
    QuizScope.SOURCE_BOOK -> "某本书"
    QuizScope.SOURCE_RECENT7 -> "最近 7 天"
    QuizScope.SOURCE_FAVORITES -> "只看收藏"
    else -> "全部"
}

private fun List<String>.toggled(value: String): List<String> = if (value in this) this - value else this + value

@Composable
private fun QuizRow(title: String, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = JerreaderLearningType.body)
        content()
    }
}

/**
 * The card of an iOS `Form` section: the grouped row colour (white; 1C1C1E in dark), no shadow, a hairline.
 * Not the cream paper of the learning cards.
 */
@Composable
private fun Modifier.quizFormCard(): Modifier {
    val shape = RoundedCornerShape(JerreaderRadius.card)
    val ground = if (jerreaderPalette.isDark) Color(0xFF1C1C1E) else Color.White
    return this.background(ground, shape)
}

/**
 * A section's header (subheadline semibold secondary, set 20 in) over its own Form card: header-to-card 12,
 * 12 more than the page's 16 between sections ([extraTop]), card padding h20 and v14.5 ([verticalPadding]).
 */
@Composable
private fun QuizSection(title: String, extraTop: Dp = 12.dp, verticalPadding: Dp = 14.5.dp, content: @Composable () -> Unit) {
    Column(Modifier.padding(top = extraTop), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            title, modifier = Modifier.padding(horizontal = 20.dp),
            style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.plainSecondary
        )
        Column(Modifier.fillMaxWidth().quizFormCard().padding(horizontal = 20.dp, vertical = verticalPadding)) {
            content()
        }
    }
}

@Composable
private fun QuizChips(chips: @Composable () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { chips() }
}

@Composable
private fun QuizChip(text: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    val accent = jerreaderPalette.accent
    Box(
        Modifier
            .testTag(tag)
            .heightIn(min = 34.dp)
            .clip(CircleShape)
            .background(if (selected) accent else accent.copy(alpha = 0.10f), CircleShape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Checkbox, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.Medium),
            color = if (selected) jerreaderPalette.onAccent else MaterialTheme.colorScheme.onSurface, maxLines = 1
        )
    }
}

@Composable
private fun QuizWaiting(modifier: Modifier, onCancel: () -> Unit) {
    LearningPage(modifier) {
        item(key = "waiting") {
            LearningCard(Modifier.testTag("quiz-waiting")) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = jerreaderPalette.accent)
                    Text("正在出题…", style = JerreaderLearningType.headline)
                }
                Text("一般几秒到十几秒。", style = JerreaderLearningType.subheadline, color = MaterialTheme.colorScheme.plainSecondary)
                LearningButton(onClick = onCancel, kind = LearningButtonKind.TINTED, compact = true, modifier = Modifier.testTag("quiz-cancel")) { Text("取消") }
            }
        }
    }
}

// MARK: 做题

@Composable
private fun QuizPlay(
    modifier: Modifier,
    graph: AppGraph,
    session: QuizSession,
    repository: QuizRepository,
    configured: Boolean,
    onOpenAISettings: () -> Unit,
    onPlayTitle: (String?) -> Unit,
    onFinished: (QuizSetResult) -> Unit
) {
    val remaining = remember(session.set.id) { mutableStateListOf<QuizQuestionEntity>().apply { addAll(session.questions.filter { it.id !in session.answered }) } }
    var total by remember(session.set.id) { mutableStateOf(session.questions.size) }
    val scope = rememberCoroutineScope()
    val current = remaining.firstOrNull()
    if (current == null) {
        LaunchedEffect(session.set.id) { onFinished(repository.finish(session.set.id)) }
        return
    }
    val view = remember(current.id) { QuizQuestionView.parse(current.type, current.payloadJson) }
    if (view == null) {
        // A payload nobody can show is dropped like 题目有问题.
        LaunchedEffect(current.id) { repository.remove(current); if (remaining.remove(current)) total-- }
        return
    }
    val done = total - remaining.size
    LaunchedEffect(done, total) { onPlayTitle("第 ${done + 1} / $total 题") }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onPlayTitle(null) } }
    androidx.compose.runtime.key(current.id) {
        QuizQuestionPage(
            modifier = modifier, graph = graph, question = current, view = view, position = done + 1, total = total,
            repository = repository, configured = configured, onOpenAISettings = onOpenAISettings,
            onRemove = { scope.launch { repository.remove(current); if (remaining.remove(current)) total-- } },
            onNext = { remaining.remove(current) }
        )
    }
}

@Composable
private fun QuizQuestionPage(
    modifier: Modifier,
    graph: AppGraph,
    question: QuizQuestionEntity,
    view: QuizQuestionView,
    position: Int,
    total: Int,
    repository: QuizRepository,
    configured: Boolean,
    onOpenAISettings: () -> Unit,
    onRemove: () -> Unit,
    onNext: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val secondary = MaterialTheme.colorScheme.plainSecondary
    val startedAt = remember { System.currentTimeMillis() }
    var answer by remember { mutableStateOf<QuizAnswerEntity?>(null) }
    var picked by remember { mutableStateOf<Int?>(null) }
    var hidden by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var hinted by remember { mutableStateOf(false) }
    var ordered by remember { mutableStateOf<List<Int>>(emptyList()) }
    var explanation by remember { mutableStateOf<String?>(null) }
    var explaining by remember { mutableStateOf(false) }
    var explainFailed by remember { mutableStateOf(false) }
    var noteSaved by remember { mutableStateOf(false) }

    var submitting by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    fun finish(correct: Boolean, chosen: String) {
        if (submitting || answer != null) return
        submitting = true
        failure = null
        scope.launch {
            try {
                answer = repository.answer(question, correct, hinted, chosen, (System.currentTimeMillis() - startedAt).toInt())
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failure = "未能保存答卷，请重新作答。"; picked = null }
            finally { submitting = false }
        }
    }

    LearningPage(modifier) {
        failure?.let { text -> item { Text(text, color = jerreaderPalette.vermilion) } }
        item(key = "stem") {
            LearningCard(Modifier.testTag("quiz-stem")) {
                Text(view.prompt, style = JerreaderLearningType.headline)
                if (view is QuizQuestionView.Choice) {
                    view.sentence?.let { sentence ->
                        // iOS QuizSessionView shows the sentence plain (no quote bar; only the word review card has one).
                        Text(sentence, style = JerreaderLearningType.body)
                    }
                    view.reading?.let { Text(it, style = JerreaderLearningType.footnote, color = secondary) }
                }
            }
        }
        when (view) {
            is QuizQuestionView.Choice -> choiceItems(view, picked, hidden, answer != null) { index ->
                if (answer == null && !submitting) {
                    picked = index
                    finish(index == view.answer, view.options[index])
                }
            }
            is QuizQuestionView.Order -> orderItems(
                view, ordered, answer != null || submitting,
                onPick = { index -> if (answer == null && index !in ordered) ordered = ordered + index },
                onUndo = { index -> if (answer == null) ordered = ordered - index },
                onConfirm = { finish(view.isCorrect(ordered), ordered.mapNotNull { view.parts.getOrNull(it) }.joinToString("")) }
            )
        }
        val given = answer
        if (given == null) {
            item(key = "pre-actions") {
                LearningActions {
                    LearningButton(
                        onClick = {
                            hinted = true
                            when (view) {
                                is QuizQuestionView.Choice -> hidden = view.options.indices.filter { it != view.answer }.shuffled().take(2).toSet()
                                is QuizQuestionView.Order -> if (ordered.isEmpty()) ordered = listOf(view.order.first())
                            }
                        },
                        enabled = !hinted && !submitting, kind = LearningButtonKind.PLAIN, modifier = Modifier.testTag("quiz-hint")
                    ) { Text(if (hinted) "已看提示" else "看提示") }
                }
            }
        } else {
            item(key = "result") {
                val right = given.correct
                LearningCard(Modifier.testTag("quiz-feedback")) {
                    Text(
                        if (right) (if (hinted) "答对了（看过提示，记为模糊）" else "答对了") else "答错了",
                        style = JerreaderLearningType.headline, color = if (right) jerreaderPalette.jade else jerreaderPalette.vermilion
                    )
                    if (!right) {
                        val correct = when (view) { is QuizQuestionView.Choice -> view.correctText; is QuizQuestionView.Order -> view.correctText }
                        Text("正确答案：$correct", style = JerreaderLearningType.body)
                    }
                    if (!right || hinted) {
                        val shown = explanation
                        if (shown != null) {
                            Text(shown, style = JerreaderLearningType.body, modifier = Modifier.testTag("quiz-explanation"))
                            LearningButton(
                                onClick = { scope.launch {
                                    try { repository.saveNote(given.id, shown); noteSaved = true; failure = null }
                                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                    catch (_: Exception) { failure = "笔记未保存，请重试。" }
                                } },
                                enabled = !noteSaved, kind = LearningButtonKind.TINTED, compact = true, modifier = Modifier.testTag("quiz-save-note")
                            ) { Text(if (noteSaved) "已存成笔记" else "存成笔记") }
                        } else if (!configured) {
                            Text("讲一下需要 AI。", style = JerreaderLearningType.subheadline, color = secondary)
                            LearningButton(onClick = onOpenAISettings, kind = LearningButtonKind.TINTED, compact = true) { Text("去配置 AI") }
                        } else {
                            if (explainFailed) Text("没讲成，再试一次。", style = JerreaderLearningType.subheadline, color = jerreaderPalette.vermilion)
                            LearningButton(
                                onClick = {
                                    explaining = true; explainFailed = false
                                    scope.launch {
                                        val chosen = QuizRepository.chosenText(given)
                                        val text = try { repository.explain(graph.structuredAI, given.id, view, chosen) }
                                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                        catch (_: Exception) { null }
                                        explanation = text; explainFailed = text == null; explaining = false
                                    }
                                },
                                enabled = !explaining, kind = LearningButtonKind.TINTED, compact = true, modifier = Modifier.testTag("quiz-explain")
                            ) { Text(if (explaining) "正在讲…" else "讲一下") }
                        }
                    }
                }
            }
            item(key = "post-actions") {
                // iOS: the plain "题有问题" on the left, the filled "下一题" on the right, both in the feedback row.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    LearningButton(onClick = onRemove, kind = LearningButtonKind.PLAIN, modifier = Modifier.testTag("quiz-remove")) { Text("题有问题") }
                    LearningButton(onClick = onNext, kind = LearningButtonKind.FILLED, modifier = Modifier.testTag("quiz-next")) { Text(if (position >= total) "看结果" else "下一题") }
                }
            }
        }
    }
}

private fun LazyListScope.choiceItems(
    view: QuizQuestionView.Choice, picked: Int?, hidden: Set<Int>, answered: Boolean, onPick: (Int) -> Unit
) {
    item(key = "options") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            view.options.forEachIndexed { index, option ->
                if (index in hidden) return@forEachIndexed
                val mark = when {
                    !answered -> OptionMark.IDLE
                    index == view.answer -> OptionMark.CORRECT
                    index == picked -> OptionMark.WRONG
                    else -> OptionMark.DIM
                }
                QuizOption(option, mark, "quiz-option-$index") { onPick(index) }
            }
        }
    }
}

private enum class OptionMark { IDLE, CORRECT, WRONG, DIM }

@Composable
private fun QuizOption(text: String, mark: OptionMark, tag: String, onClick: () -> Unit) {
    // iOS: a mutedSurface tile of radius 14 without an edge; once answered a check or an x closes the row.
    val shape = RoundedCornerShape(JerreaderRadius.control)
    Row(
        Modifier
            .testTag(tag)
            .fillMaxWidth()
            .background(LocalJerreaderColors.current.mutedSurface, shape)
            .clip(shape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text, modifier = Modifier.weight(1f), style = JerreaderLearningType.body,
            color = if (mark == OptionMark.DIM) MaterialTheme.colorScheme.plainTertiary else MaterialTheme.colorScheme.onSurface
        )
        when (mark) {
            OptionMark.CORRECT -> JerreaderGlyph(JerreaderIcon.CHECK_CIRCLE_FILLED, jerreaderPalette.jade, Modifier.size(20.dp))
            OptionMark.WRONG -> JerreaderGlyph(JerreaderIcon.CLOSE_CIRCLE_FILLED, jerreaderPalette.vermilion, Modifier.size(20.dp))
            else -> Unit
        }
    }
}

private fun LazyListScope.orderItems(
    view: QuizQuestionView.Order, ordered: List<Int>, answered: Boolean,
    onPick: (Int) -> Unit, onUndo: (Int) -> Unit, onConfirm: () -> Unit
) {
    item(key = "order") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (ordered.isEmpty()) "点下面的小段，按原句顺序排。" else ordered.joinToString("") { view.parts[it] },
                style = JerreaderLearningType.body,
                modifier = Modifier
                    .fillMaxWidth()
                    .jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.control))
                    .padding(14.dp)
                    .testTag("quiz-order-line")
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                view.parts.forEachIndexed { index, part ->
                    val used = index in ordered
                    QuizChip(part, used, "quiz-part-$index") { if (used) onUndo(index) else onPick(index) }
                }
            }
            if (!answered) {
                LearningButton(
                    onClick = onConfirm, enabled = ordered.size == view.parts.size, kind = LearningButtonKind.FILLED, fullWidth = true,
                    modifier = Modifier.testTag("quiz-order-confirm")
                ) { Text("确定") }
            }
        }
    }
}

// MARK: 结果

@Composable
private fun QuizResultPage(modifier: Modifier, result: QuizSetResult, weak: List<String>, onAgain: () -> Unit, onClose: () -> Unit) {
    val secondary = MaterialTheme.colorScheme.plainSecondary
    LearningPage(modifier) {
        item(key = "result") {
            LearningCard(Modifier.testTag("quiz-result")) {
                Text("这一组做完了", style = JerreaderLearningType.headline)
                Text(if (result.total == 0) "无有效题" else "对了 ${result.correct} / ${result.total} 道", style = JerreaderLearningType.title3.copy(fontWeight = FontWeight.Bold), modifier = Modifier.testTag("quiz-result-score"))
                if (result.hinted > 0) Text("其中 ${result.hinted} 道看了提示", style = JerreaderLearningType.footnote, color = secondary)
                if (weak.isNotEmpty()) {
                    Text("最薄弱的点", style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold))
                    weak.forEach { Text("· $it", style = JerreaderLearningType.body) }
                } else Text("没有答错的点。", style = JerreaderLearningType.subheadline, color = secondary)
                Text("答对记为认识，答错记为不认识，看了提示记为模糊，已记入复习。", style = JerreaderLearningType.footnote, color = secondary)
            }
        }
        item(key = "actions") {
            LearningActions {
                LearningButton(onClick = onAgain, kind = LearningButtonKind.FILLED, modifier = Modifier.testTag("quiz-again")) { Text("再来一组") }
                LearningButton(onClick = onClose, kind = LearningButtonKind.TINTED, modifier = Modifier.testTag("quiz-done")) { Text("完成") }
            }
        }
    }
}
