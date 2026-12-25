package com.jerreader.android.ui

import com.jerreader.shared.ui.readerAnswerDisplay
import androidx.compose.foundation.background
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import com.jerreader.android.AppGraph
import com.jerreader.android.data.QuizAnswerEntity
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.data.QuizSetEntity
import com.jerreader.android.learning.LearningItemActions
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import com.jerreader.shared.ai.QuizMaterial
import com.jerreader.android.learning.QuizScopeJson
import com.jerreader.android.learning.QuizQuestionView
import com.jerreader.android.learning.QuizRepository
import com.jerreader.android.learning.QuizSession
import com.jerreader.android.learning.QuizSetResult
import com.jerreader.shared.ai.QuizAuthor
import com.jerreader.android.learning.QuizSources
import com.jerreader.android.learning.quizDigest
import com.jerreader.shared.ai.QuizScope
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.LocalJerreaderColors
import com.jerreader.shared.ui.JerreaderSegmentedPicker
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.JerreaderRowSeparator
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.plainSecondary
import com.jerreader.shared.ui.settingsHeaderStyle
import com.jerreader.shared.ui.storePanel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/** The stages of 一键出题: pick the range (the wait stays on the form), do the questions, the result. */
private sealed interface QuizStage {
    data object Setup : QuizStage
    data class Restoring(val setId: String) : QuizStage
    data class Playing(val session: QuizSession) : QuizStage
    data class Done(val setId: String, val result: QuizSetResult) : QuizStage
}

/** What a failed 出题 task says, in words (the task keeps only a category); the iOS `failureText`. */
internal fun quizFailureMessage(error: String?): String {
    val text = error.orEmpty()
    return when {
        "notEnoughMaterial" in text -> "当前范围没有可用材料，请调整筛选。"
        "alreadyAttempted" in text -> "之前的请求结果未知，未自动重发。"
        "materialsChanged" in text -> "材料已变化，请重新核对范围。"
        "noQuestions" in text || "noValidItems" in text -> "没有题目通过材料和选项检查，请换个范围。"
        "dailyLimit" in text -> "今天的用量到上限了，明天再出，或在“学习与 AI”里调高上限。"
        "notConfigured" in text -> "还没有可用的 AI，请先配置。"
        "consent" in text || "Consent" in text -> "发送授权已变更，请重新确认本次范围。"
        "quota" in text -> "AI 额度用完了。"
        else -> "没有收到可用题目，未自动重发。请检查网络或 AI 配置。"
    }
}

/**
 * 练习 › 一键出题 (2.10.0 R3, PLAN_3.0.0 §3 D): the range card (来源、类型、级别、状态、题量; nothing picked = today's
 * recommendation), the question pages (选择、排序; 提示仅用于统计; 题有问题 removes it (in the feedback row, as on iOS); 答错或犹豫后 讲一下) and
 * the result. The local side picks the material, the AI only makes the questions; without AI the entry stays and says so.
 */
@Composable
fun LearningQuizScreen(
    graph: AppGraph,
    autoStartPrepared: Boolean,
    initialSet: String? = null,
    onOpenAISettings: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** The bar title while a question is up ("第 1 / 3 题", as the iOS navigation title); null on every other page. */
    onReview: () -> Unit = {},
    onPlayTitle: (String?) -> Unit = {}
) {
    val dao = remember(graph) { graph.database.learningAiDao() }
    val repository = remember(graph) { QuizRepository(dao, graph.learningRecords, LearningItemActions(dao, graph.learningRecords), database = graph.database) }
    val scope = rememberCoroutineScope()
    // Settings can replace the whole tab. Restore identifiers only, and observe the existing task without submitting it again.
    val stageSaver = remember {
        Saver<QuizStage, String>(
            save = {
                when (it) {
                    QuizStage.Setup -> ""
                    is QuizStage.Playing -> "set:" + it.session.set.id
                    is QuizStage.Done -> "set:" + it.setId
                    is QuizStage.Restoring -> "set:" + it.setId
                }
            },
            restore = {
                when {
                    it.startsWith("set:") -> QuizStage.Restoring(it.removePrefix("set:"))
                    else -> QuizStage.Setup
                }
            }
        )
    }
    val scopeSaver = remember {
        Saver<QuizScope, String>(save = { QuizScopeJson.toJson(it).toString() },
            restore = { QuizScopeJson.parseScope(org.json.JSONObject(it)) })
    }
    var stage by rememberSaveable(stateSaver = stageSaver) {
        mutableStateOf<QuizStage>(initialSet?.let { QuizStage.Restoring(it) } ?: QuizStage.Setup)
    }
    var range by rememberSaveable(stateSaver = scopeSaver) { mutableStateOf(QuizScope()) }
    var count by rememberSaveable { mutableStateOf(10) }
    var message by remember { mutableStateOf<String?>(null) }
    // Nothing translated yet, so the first preview fell back to 收藏 (iOS says so at the top of 来源).
    var fallback by rememberSaveable { mutableStateOf(false) }
    // While a set is being made the form stays up: keep the ids and what was submitted, and only observe after a rebuild.
    var pendingTask by rememberSaveable { mutableStateOf<String?>(null) }
    var madeSet by rememberSaveable { mutableStateOf<String?>(null) }
    var submitted by rememberSaveable { mutableStateOf<String?>(null) }
    var rechecks by remember { mutableStateOf(0) }
    fun rangeKey() = QuizScopeJson.toJson(range.copy(kinds = range.kinds.sorted(), levels = range.levels.sorted(), states = range.states.sorted()))
        .put("count", count).toString()
    val configured = rememberAIConfigured(graph)
    // null until the shelf is read, so a chosen book is not called removed while it loads.
    val shelf by produceState<List<LibraryBook>?>(null, graph) { graph.repository.observeBooks().collect { value = it } }
    val books = shelf.orEmpty()
    val prepared by produceState<QuizSetEntity?>(null, stage, madeSet) {
        if (stage == QuizStage.Setup) value = dao.preparedSetSince(0L)
    }
    val made by produceState<QuizSetEntity?>(null, stage, madeSet) {
        value = null
        val id = madeSet ?: return@produceState
        val set = dao.quizSet(id)
        if (set != null && set.questionCount > 0 && (set.status == "ready" || set.status == "doing")) value = set
        else madeSet = null
    }
    val showingResult = madeSet != null && submitted == rangeKey()
    val ready = made?.takeIf { showingResult && it.id == madeSet }

    var initial by rememberSaveable { mutableStateOf(true) }
    var previewFailed by remember { mutableStateOf(false) }
    val preview by produceState<Pair<List<QuizMaterial>, String>?>(null, range, count, stage, books, rechecks) {
        value = null
        previewFailed = false
        if (stage != QuizStage.Setup) return@produceState
        try {
            val pool = QuizSources(graph.database)
            val now = System.currentTimeMillis()
            val rows = QuizAuthor.plan(pool.seeds(range, now), count, range.questionType)
            if (initial && range.isRecommendation && rows.isEmpty()) {
                val favorites = range.copy(source = QuizScope.SOURCE_FAVORITES)
                if (QuizAuthor.plan(pool.seeds(favorites, now), count, null).isNotEmpty()) {
                    initial = false
                    fallback = true
                    range = favorites
                    return@produceState
                }
            }
            initial = false
            value = rows to quizDigest(rows)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            previewFailed = true
            value = emptyList<QuizMaterial>() to ""
        }
    }

    // iOS `QuizSessionView.load`: a set that cannot be read says so in place of the spinner.
    var openFailed by remember { mutableStateOf(false) }
    fun open(setId: String) {
        openFailed = false
        scope.launch {
            val session = try { repository.open(setId) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) {
                openFailed = true
                stage = QuizStage.Restoring(setId)
                return@launch
            }
            session?.let {
                initial = false
                val saved = runCatching { org.json.JSONObject(it.set.scopeJson) }.getOrNull()
                if (saved != null) {
                    range = QuizScopeJson.parseScope(saved)
                    count = saved.optInt("count", 10).takeIf { size -> size in listOf(10, 20, 30) } ?: 10
                }
            }
            if (session != null && session.feedback == null && session.questions.all { it.id in session.answered }) {
                val result = repository.finish(setId)
                stage = QuizStage.Done(setId, result)
            } else if (session == null) {
                message = "这一组已经做完了，出新的一组吧。"
                stage = QuizStage.Setup
            } else stage = QuizStage.Playing(session)
        }
    }

    var starting by remember { mutableStateOf(false) }
    fun start() {
        if (starting || stage != QuizStage.Setup || pendingTask != null || showingResult) return
        starting = true
        message = null
        scope.launch {
            try {
                if (!configured) { onOpenAISettings(); return@launch }
                val digest = preview?.takeIf { it.first.isNotEmpty() }?.second ?: return@launch
                val key = rangeKey()
                val task = graph.learningAutomation.prepareQuizNow(count, range, digest)
                submitted = key
                madeSet = null
                pendingTask = task.id
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { message = "出题任务未能保存，请重试。" }
            finally { starting = false }
        }
    }

    LaunchedEffect(autoStartPrepared, initialSet) {
        val restoring = stage as? QuizStage.Restoring
        if (restoring != null) open(restoring.setId)
        else if (autoStartPrepared && initial && stage == QuizStage.Setup) dao.preparedSetSince(0L)?.let { open(it.id) }
    }
    LaunchedEffect(pendingTask) {
        val taskId = pendingTask ?: return@LaunchedEffect
        while (true) {
            delay(600)
            val task = dao.task(taskId)
            if (task == null) {
                message = "找不到原任务，未重新发送。请检查练习记录。"
                pendingTask = null
                rechecks++
                return@LaunchedEffect
            }
            when (task.state) {
                "succeeded" -> {
                    val set = graph.database.sessionDao().value("quiz:" + taskId)?.let { dao.quizSet(it) }
                    if (set != null) madeSet = set.id else message = quizFailureMessage("noQuestions")
                    pendingTask = null
                    return@LaunchedEffect
                }
                "failed", "cancelled" -> {
                    message = if (task.state == "cancelled") "已取消。" else quizFailureMessage(task.lastError)
                    pendingTask = null
                    rechecks++
                    return@LaunchedEffect
                }
            }
        }
    }

    LearningTypography {
        when (val current = stage) {
            QuizStage.Setup -> QuizSetup(
                modifier = modifier, range = range, onRange = {
                    message = null
                    if (range.source == QuizScope.SOURCE_FAVORITES && it.source != range.source) fallback = false
                    range = it
                }, count = count, onCount = { count = it },
                books = books, fallback = fallback, onClearFallback = { fallback = false },
                bookRemoved = shelf != null && range.bookId != null && books.none { it.id == range.bookId }, configured = configured, prepared = prepared?.takeIf { !(showingResult && it.id == madeSet) }, message = message,
                materials = preview?.first, materialsUnreadable = previewFailed, onResume = { id -> open(id) }, onStart = ::start,
                waiting = pendingTask != null, showingResult = showingResult, ready = ready,
                onCancel = {
                    pendingTask?.let { id ->
                        scope.launch { graph.learningTasks.cancel(id); message = "已取消。"; pendingTask = null; rechecks++ }
                    }
                }
            )
            is QuizStage.Restoring -> Box(
                modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                if (openFailed) Text("未能读取答卷，请返回重试。", color = jerreaderPalette.vermilion)
                else androidx.compose.material3.CircularProgressIndicator(
                    Modifier.size(20.dp), color = jerreaderPalette.accent, strokeWidth = 2.dp
                )
            }
            is QuizStage.Playing -> QuizPlay(
                modifier = modifier, graph = graph, session = current.session, repository = repository,
                onPlayTitle = onPlayTitle,
                onFinished = { result ->
                    scope.launch { stage = QuizStage.Done(current.session.set.id, result) }
                }
            )
            is QuizStage.Done -> {
                androidx.compose.runtime.DisposableEffect(current.setId) {
                    onPlayTitle("做完了")
                    onDispose { onPlayTitle(null) }
                }
                QuizResultPage(
                    modifier = modifier, result = current.result, graph = graph, setId = current.setId, onReview = onReview,
                    onRetry = { repository.retryWrong(current.setId)?.let { open(it); true } ?: false },
                    onAgain = { stage = QuizStage.Setup },
                    onClose = onClose
                )
            }
        }
    }
}

private fun startOfTodayMs(): Long = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

// MARK: 范围

private val QUIZ_LEVELS = listOf("N5", "N4", "N3", "N2", "N1")
private val QUIZ_TYPES = mapOf("" to "不限题型", "word_meaning" to "词义或句意", "sentence_order" to "排序",
    "kanji_reading" to "读音", "cloze" to "填空", "grammar_choice" to "语法", "context_sense" to "语境辨义")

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
    fallback: Boolean,
    onClearFallback: () -> Unit,
    bookRemoved: Boolean,
    configured: Boolean,
    prepared: QuizSetEntity?,
    materials: List<QuizMaterial>?,
    onResume: (String) -> Unit,
    message: String?,
    materialsUnreadable: Boolean,
    onStart: () -> Unit,
    waiting: Boolean,
    showingResult: Boolean,
    ready: QuizSetEntity?,
    onCancel: () -> Unit
) {
    val secondary = MaterialTheme.colorScheme.plainSecondary
    // The notes outside the cards sit straight on the scene (spec A.1).
    val onScene = MaterialTheme.colorScheme.onSurface
    val available = materials?.size
    var showing by remember(range, count) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    // The status and the finished set appear under the button, possibly off screen (iOS scrolls to them too).
    LaunchedEffect(waiting, ready?.id) {
        if (waiting || ready != null) listState.animateScrollToItem((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
    }
    LearningPage(modifier, listState) {
        if (prepared != null) {
            item(key = "prepared") {
                Box(Modifier.testTag("quiz-prepared-card").fillMaxWidth().quizFormCard()) {
                    Row(
                        Modifier.testTag("quiz-start-prepared").fillMaxWidth()
                            .clickable(role = Role.Button) { onResume(prepared.id) }
                            .heightIn(min = 52.dp).padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        JerreaderGlyph(JerreaderIcon.PLAY_FILLED, jerreaderPalette.accent, Modifier.size(17.dp))
                        Text("继续未完成的题组（${prepared.questionCount} 题）", Modifier.weight(1f), style = JerreaderLearningType.body)
                        com.jerreader.shared.ui.JerreaderNavigationChevron()
                    }
                }
            }
        }
        item(key = "source") {
            QuizSection("来源", extraTop = 0.dp, verticalPadding = 0.dp) {
                Column(Modifier.testTag("quiz-range-card")) {
                    if (fallback && range.source == QuizScope.SOURCE_FAVORITES) {
                        Text("翻译缓存暂无合适材料，已选收藏。", Modifier.padding(vertical = 14.dp), style = JerreaderLearningType.footnote)
                        JerreaderRowSeparator(0.dp)
                    }
                    QuizRow("来源") {
                        LearningMenuPicker(
                            selected = range.source,
                            options = listOf(QuizScope.SOURCE_ALL, QuizScope.SOURCE_FAVORITES),
                            description = "来源",
                            label = { sourceTitle(it) },
                            onSelect = { picked ->
                                onRange(range.copy(source = picked))
                            },
                            modifier = Modifier.testTag("quiz-source"),
                            minHeight = 22.dp, horizontalPadding = 0.dp, chevronSize = 14.dp
                        )
                    }
                    JerreaderRowSeparator(0.dp)
                    QuizRow("书籍") {
                        LearningMenuPicker(selected = range.bookId.orEmpty(), options = listOf("") + books.map { it.id },
                            description = "哪本书", label = { id -> if (id.isEmpty()) "所有书籍（不限书）" else books.find { it.id == id }?.title ?: "书籍已移除" },
                            onSelect = { onRange(range.copy(bookId = it.ifBlank { null })) }, modifier = Modifier.testTag("quiz-book"), minHeight = 22.dp, horizontalPadding = 0.dp, chevronSize = 14.dp)
                    }
                    JerreaderRowSeparator(0.dp)
                    QuizRow("时间") {
                        LearningMenuPicker(selected = range.recent, options = listOf(false, true), description = "时间",
                            label = { if (it) "近七天" else "不限时间" }, onSelect = { onRange(range.copy(recent = it)) }, minHeight = 22.dp, horizontalPadding = 0.dp, chevronSize = 14.dp)
                    }
                    JerreaderRowSeparator(0.dp)
                    QuizRow("语言") {
                        LearningMenuPicker(selected = range.language.orEmpty(), options = listOf("", "ja", "en", "zh-Hans"), description = "语言",
                            label = { when(it) { "ja" -> "日语"; "en" -> "英语"; "zh-Hans" -> "简体中文"; else -> "不限语言" } },
                            onSelect = { onRange(range.copy(language = it.ifBlank { null })) }, minHeight = 22.dp, horizontalPadding = 0.dp, chevronSize = 14.dp)
                    }
                    JerreaderRowSeparator(0.dp)
                    QuizRow("题型") {
                        LearningMenuPicker(selected = range.questionType.orEmpty(), options = QUIZ_TYPES.keys.toList(), description = "题型",
                            label = { QUIZ_TYPES[it].orEmpty() }, onSelect = { onRange(range.copy(questionType = it.ifBlank { null })) }, minHeight = 22.dp, horizontalPadding = 0.dp, chevronSize = 14.dp)
                    }
                }
            }
        }
        item(key = "kind") {
            QuizSection("类型") {
                QuizChips {
                    QuizChip("句子", "sentence" in range.kinds, "quiz-kind-sentence") { onRange(range.copy(kinds = range.kinds.toggled("sentence"))) }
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
                    if (materialsUnreadable) "暂时无法读取材料，请稍后再试。" else when (available) {
                        null -> "正在核对材料…"
                        0 -> "当前范围没有可出题的材料。请调整筛选，或先翻译、收藏。"
                        else -> "将从${sourceTitle(range.source)}发送 $available 条材料的原文及相关释义给所选 AI，最多 ${minOf(count, available)} 题。每次最多发 20 条，选择题另发一次核对，联网可能产生费用。"
                    },
                    modifier = Modifier.padding(horizontal = 20.dp), style = JerreaderLearningType.footnote, color = onScene
                )
                val removed = materials != null && materials.isEmpty() && bookRemoved
                val resettable = !range.isRecommendation || fallback
                if (!materials.isNullOrEmpty() || removed || resettable) Column(
                    Modifier.padding(top = 19.dp).fillMaxWidth().quizFormCard().padding(horizontal = 20.dp, vertical = 4.dp)
                ) {
                    if (!materials.isNullOrEmpty()) {
                        LearningButton(
                            onClick = { showing = !showing },
                            modifier = Modifier.semantics { stateDescription = if (showing) "已展开" else "已收起" },
                            kind = LearningButtonKind.PLAIN
                        ) {
                            Text(
                                if (showing) "收起材料" else "查看将发送的材料（${materials.size} 条）",
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            JerreaderGlyph(
                                if (showing) JerreaderIcon.CHEVRON_DOWN else JerreaderIcon.CHEVRON_RIGHT,
                                secondary, Modifier.size(14.dp)
                            )
                        }
                        if (showing) materials.forEach { row ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(
                                    QUIZ_TYPES[row.type] ?: if (row.type == "auto") "自动选择题型" else row.type,
                                    style = JerreaderLearningType.caption, color = secondary
                                )
                                Text(row.sentence)
                                if (row.fragment.isNotEmpty() && row.fragment != row.sentence) Text("片段　" + row.fragment)
                                val second = row.secondSentence
                                if (row.type == "context_sense" && second != null) Text("第二例句　" + second)
                                if (row.type !in QuizAuthor.legacy) Text("释义　" + row.meaning)
                                val reading = row.reading
                                if (row.type == "kanji_reading" && reading != null) Text("读音　" + reading)
                            }
                        }
                    } else if (removed) {
                        Text("所选书籍已移除，请重新选书。", Modifier.padding(vertical = 12.dp))
                    }
                    if (resettable) {
                        LearningButton(onClick = { onClearFallback(); onRange(QuizScope(source = range.source)) }, kind = LearningButtonKind.PLAIN) { Text("清空筛选") }
                    }
                }
            }
        }
        item(key = "start") {
            // iOS: the button is a Form row set 20 in from the page margin, 48 tall, with the footnote 20 below it.
            Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                if (ready != null) {
                    if (ready.questionCount < count) {
                        Text("这次出了 ${ready.questionCount} 道，另外几句不适合出题。", style = JerreaderLearningType.footnote, color = onScene, modifier = Modifier.padding(horizontal = 20.dp))
                    }
                    LearningButton(
                        onClick = { onResume(ready.id) }, kind = LearningButtonKind.FILLED, fullWidth = true, height = 48.dp,
                        modifier = Modifier.padding(horizontal = 20.dp).testTag("quiz-open-generated")
                    ) { Text(if (ready.status == "doing") "继续答题" else "开始答题（${ready.questionCount} 题）") }
                } else {
                    LearningButton(
                        onClick = onStart, enabled = !waiting && !showingResult && (!configured || (available ?: 0) > 0), kind = LearningButtonKind.FILLED, fullWidth = true, height = 48.dp,
                        modifier = Modifier.padding(horizontal = 20.dp).testTag("quiz-start")
                    ) { Text(if (configured) "确认发送并出题" else "配置 AI") }
                }
                if (waiting) {
                    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LearningButton(onClick = onCancel, kind = LearningButtonKind.PLAIN, modifier = Modifier.testTag("quiz-cancel")) { Text("取消出题") }
                        Text("已发出的请求仍可能计费。", style = JerreaderLearningType.caption, color = onScene)
                        Text("正在出题……可以先离开，出好后回到这里开始。", style = JerreaderLearningType.footnote, color = onScene, modifier = Modifier.testTag("quiz-waiting"))
                    }
                }
                if (message != null) {
                    // iOS `statusText`: a footnote.
                    Text(message, style = JerreaderLearningType.footnote, color = onScene, modifier = Modifier.testTag("quiz-message"))
                    if (message == quizFailureMessage("noQuestions")) {
                        LearningButton(onClick = { onRange(QuizScope(source = if (range.source == QuizScope.SOURCE_FAVORITES)
                            QuizScope.SOURCE_ALL else QuizScope.SOURCE_FAVORITES)) }, kind = LearningButtonKind.PLAIN) { Text("换个范围") }
                    }
                }
                if (!configured) {
                    Text(
                        "也可以回到练习页，选择免费的本机练习。",
                        style = JerreaderLearningType.footnote, color = onScene, modifier = Modifier.padding(horizontal = 20.dp).testTag("quiz-no-ai")
                    )
                }
            }
        }
    }
}

private fun sourceTitle(source: String) = when (source) {
    QuizScope.SOURCE_BOOK -> "某本书"
    QuizScope.SOURCE_RECENT7 -> "最近 7 天"
    QuizScope.SOURCE_FAVORITES -> "收藏"
    else -> "翻译缓存"
}

private fun List<String>.toggled(value: String): List<String> = if (value in this) this - value else this + value

@Composable
private fun QuizRow(title: String, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = JerreaderLearningType.body)
        content()
    }
}

/** The board of a group, as every settings page has it. */
@Composable
private fun Modifier.quizFormCard(): Modifier = storePanel()

/**
 * A section's title (the one of the settings pages, set 20 in) over its own board, 12 more than the page's 16
 * between sections ([extraTop]), padding h20 and v14.5 ([verticalPadding]).
 */
@Composable
private fun QuizSection(title: String, extraTop: Dp = 12.dp, verticalPadding: Dp = 14.5.dp, content: @Composable () -> Unit) {
    Column(Modifier.padding(top = extraTop), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title, modifier = Modifier.padding(horizontal = 20.dp).semantics { heading() },
            style = settingsHeaderStyle, color = MaterialTheme.colorScheme.onSurface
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
private fun QuizChip(text: String, selected: Boolean, tag: String, minHeight: Dp = 34.dp, padding: Dp = 12.dp, onClick: () -> Unit) {
    val accent = jerreaderPalette.accent
    Box(
        Modifier
            .testTag(tag)
            .heightIn(min = minHeight)
            .clip(CircleShape)
            .background(if (selected) accent else accent.copy(alpha = 0.10f), CircleShape)
            .semantics { toggleableState = if (selected) ToggleableState.On else ToggleableState.Off }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Checkbox, onClick = onClick)
            .padding(horizontal = padding),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.Medium),
            color = if (selected) jerreaderPalette.onAccent else MaterialTheme.colorScheme.onSurface, maxLines = 1
        )
    }
}

// MARK: 做题

@Composable
private fun QuizPlay(
    modifier: Modifier,
    graph: AppGraph,
    session: QuizSession,
    repository: QuizRepository,
    onPlayTitle: (String?) -> Unit,
    onFinished: (QuizSetResult) -> Unit
) {
    val remaining = remember(session.set.id) { mutableStateListOf<QuizQuestionEntity>().apply { session.questions.firstOrNull { it.id == session.feedback?.questionId }?.let { add(it) }
        addAll(session.questions.filter { it.id !in session.answered }) } }
    var total by remember(session.set.id) { mutableStateOf(session.questions.size) }
    val scope = rememberCoroutineScope()
    val current = remaining.firstOrNull()
    var busy by remember(session.set.id) { mutableStateOf(false) }
    var failure by remember(session.set.id) { mutableStateOf<String?>(null) }
    fun perform(message: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failure = null
        scope.launch {
            try { action() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failure = message }
            finally { busy = false }
        }
    }
    fun finish() = perform("成绩未保存，请重试。") { onFinished(repository.finish(session.set.id)) }
    if (current == null) {
        LaunchedEffect(session.set.id) { finish() }
        failure?.let { message ->
            LearningPage(modifier) {
                item { Text(message) }
                item { LearningButton(onClick = { finish() }) { Text("重试") } }
            }
        }
        return
    }
    fun advance(remove: Boolean) {
        if (remaining.firstOrNull()?.id != current.id) return
        perform(if (remove) "未能移除，请重试。" else "进度未保存，请重试。") {
            if (remove) repository.remove(current) else repository.acknowledge(current.setId)
            if (remaining.remove(current) && remove) total--
        }
    }
    val view = remember(current.id) { QuizQuestionView.parse(current.type, current.payloadJson) }
    if (view == null) {
        // iOS asks before a question that cannot be read leaves the set.
        var confirmRemoval by remember(current.id) { mutableStateOf(false) }
        if (confirmRemoval) com.jerreader.shared.ui.JerreaderAlertDialog(onDismissRequest = { confirmRemoval = false },
            title = { Text("移除此题？") }, text = { Text("此题将从当前题组和成绩中移除。已保存的笔记会保留。") },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { confirmRemoval = false; advance(true) }) { Text("确认移除", color = com.jerreader.shared.ui.jerreaderPalette.destructive) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmRemoval = false }) { Text("取消") } })
        LearningPage(modifier) {
            failure?.let { message -> item { Text(message, color = jerreaderPalette.vermilion) } }
            item { Text("这道题无法读取。") }
            item { LearningButton(onClick = { confirmRemoval = true }, kind = LearningButtonKind.PLAIN) { Text("题有问题") } }
        }
        return
    }
    val done = total - remaining.size
    LaunchedEffect(done, total) { onPlayTitle("第 ${done + 1} / $total 题") }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onPlayTitle(null) } }
    androidx.compose.runtime.key(current.id) {
        QuizQuestionPage(
            modifier = modifier, graph = graph, question = current, view = view, position = done + 1, total = total,
            repository = repository,
            feedback = session.feedback?.takeIf { it.questionId == current.id },
            transitionFailure = failure,
            onRemove = { advance(true) },
            onNext = { advance(false) }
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
    feedback: QuizAnswerEntity?,
    transitionFailure: String?,
    onRemove: () -> Unit,
    onNext: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val secondary = MaterialTheme.colorScheme.plainSecondary
    var confirmRemoval by remember { mutableStateOf(false) }
    if (confirmRemoval) com.jerreader.shared.ui.JerreaderAlertDialog(onDismissRequest = { confirmRemoval = false },
        title = { Text("移除此题？") }, text = { Text("此题将从当前题组和成绩中移除。已保存的笔记会保留。") },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { confirmRemoval = false; onRemove() }) { Text("确认移除", color = com.jerreader.shared.ui.jerreaderPalette.destructive) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmRemoval = false }) { Text("取消") } })
    val startedAt = remember { System.currentTimeMillis() }
    var answer by remember { mutableStateOf(feedback) }
    var picked by remember {
        mutableStateOf(feedback?.let { (view as? QuizQuestionView.Choice)?.options?.indexOf(QuizRepository.chosenText(it)) })
    }
    var hidden by rememberSaveable(question.id, stateSaver = Saver<Set<Int>, IntArray>(
        save = { it.toIntArray() }, restore = { it.toSet() }
    )) { mutableStateOf<Set<Int>>(emptySet()) }
    var hinted by rememberSaveable(question.id) { mutableStateOf(feedback?.usedHint == true) }
    var ordered by rememberSaveable(question.id) { mutableStateOf<List<Int>>(emptyList()) }
    var explanation by remember { mutableStateOf(feedback?.explanationText) }
    var explaining by remember { mutableStateOf(false) }
    // Read only this set, including its demo answers. The general notebook excludes demos.
    val rows by remember(graph, question.setId) {
        graph.database.sessionDao().answers(com.jerreader.android.learning.DemoLearningSeed.DEMO_SCOPE_JSON, question.setId)
    }.collectAsStateWithLifecycle(emptyList())
    val detail = rows.firstOrNull { it.answer.id == answer?.id }
    val noteSaved = if (detail != null) detail.answer.explanationNote != null else feedback?.explanationNote != null
    var editing by remember { mutableStateOf(false) }

    var submitting by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    fun finish(correct: Boolean, chosen: String) {
        if (submitting || answer != null) return
        submitting = true
        failure = null
        scope.launch {
            try {
                answer = repository.answer(question, correct, hinted, chosen, (System.currentTimeMillis() - startedAt).toInt(), waitForFeedback = true)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failure = "答卷未保存，请重新作答。"; picked = null }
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
                        val mark = jerreaderPalette.store.highlight
                        val annotated = androidx.compose.ui.text.buildAnnotatedString {
                            append(sentence)
                            var from = 0
                            val focus = if (view.type == "cloze") "＿＿" else view.focus.orEmpty()
                            for (part in focus.split('…', '～').filter { it.isNotEmpty() }) {
                                val at = sentence.indexOf(part, from)
                                if (at < 0) break
                                from = at + part.length
                                addStyle(androidx.compose.ui.text.SpanStyle(background = mark), at, from)
                            }
                        }
                        Text(annotated, style = JerreaderLearningType.body)
                    }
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
                        // A used hint only stops taking taps; its words stay readable.
                        onClick = hint@{
                            if (hinted) return@hint
                            hinted = true
                            when (view) {
                                is QuizQuestionView.Choice -> hidden = view.options.indices.filter { it != view.answer }.shuffled().take(2).toSet()
                                is QuizQuestionView.Order -> if (ordered.isEmpty()) ordered = listOf(view.order.first())
                            }
                        },
                        enabled = !submitting, kind = LearningButtonKind.TINTED, modifier = Modifier.testTag("quiz-hint")
                    ) { Text(if (hinted) "已看提示" else "看提示", color = if (hinted) secondary else Color.Unspecified) }
                }
            }
        } else {
            item(key = "result") {
                val right = given.correct
                LearningCard(Modifier.testTag("quiz-feedback")) {
                    Text(
                        if (right) (if (hinted) "答对了（使用了提示）" else "答对了") else "答错了",
                        style = JerreaderLearningType.headline, color = if (right) jerreaderPalette.jade else jerreaderPalette.vermilion
                    )
                    // Only Android: the tray cannot be refilled from the stored answer, so say what was chosen.
                    if (feedback != null && view is QuizQuestionView.Order) Text("我的回答：" + QuizRepository.chosenText(given), style = JerreaderLearningType.subheadline)
                    if (view is QuizQuestionView.Order) Text(view.correctText, style = JerreaderLearningType.subheadline, color = secondary)
                    detail?.let { AnswerOrigin(graph, it) }
                    val reason = (view as? QuizQuestionView.Choice)?.explanation
                    if (reason != null) Text(readerAnswerDisplay(reason), style = JerreaderLearningType.subheadline, modifier = Modifier.testTag("quiz-reason"))
                    if (!right || hinted || reason != null) {
                        val shown = explanation
                        fun explain() {
                            if (explaining) return
                            explaining = true; failure = null
                            scope.launch {
                                val chosen = QuizRepository.chosenText(given)
                                val text = try { repository.explain(graph.structuredAI, given.id, view, chosen) }
                                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                catch (_: Exception) { null }
                                if (text != null) explanation = text else failure = "讲解失败，请检查 AI 配置或重试。"
                                explaining = false
                            }
                        }
                        if (shown != null) {
                            Text(readerAnswerDisplay(shown), style = JerreaderLearningType.subheadline, modifier = Modifier.testTag("quiz-explanation"))
                            LearningButton(
                                onClick = { scope.launch {
                                    try { repository.saveNote(given.id, shown); failure = null }
                                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                    catch (_: Exception) { failure = "笔记未保存，请重试。" }
                                } },
                                enabled = !noteSaved, kind = LearningButtonKind.TINTED, modifier = Modifier.testTag("quiz-save-note")
                            ) { Text(if (noteSaved) "已存成笔记" else "存成笔记") }
                            if (noteSaved) LearningButton(onClick = { editing = true }, kind = LearningButtonKind.PLAIN) { Text("查看笔记") }
                            Text("重讲会再次发送本题、答案和所选项，可能产生费用。原笔记保留。", style = JerreaderLearningType.footnote, color = secondary)
                            LearningButton(onClick = { explain() }, enabled = !explaining, kind = LearningButtonKind.PLAIN) {
                                Text(if (explaining) "正在讲……" else "重新讲解")
                            }
                        } else {
                            Text("发送本题、答案和所选项给 AI，可能产生费用。", style = JerreaderLearningType.footnote, color = secondary)
                            LearningButton(
                                onClick = { explain() }, enabled = !explaining, kind = LearningButtonKind.TINTED, modifier = Modifier.testTag("quiz-explain")
                            ) { Text(if (explaining) "正在讲……" else if (reason != null) "讲细一点" else "讲一下") }
                        }
                    }
                    // iOS: the plain "题有问题" on the left, the filled "下一题" on the right, both in the feedback row.
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        LearningButton(onClick = { confirmRemoval = true }, kind = LearningButtonKind.PLAIN, modifier = Modifier.testTag("quiz-remove")) { Text("题有问题") }
                        LearningButton(onClick = onNext, kind = LearningButtonKind.FILLED, modifier = Modifier.testTag("quiz-next")) { Text(if (position >= total) "看结果" else "下一题") }
                    }
                }
            }
            transitionFailure?.let { message -> item(key = "transition-error") { Text(message, color = jerreaderPalette.vermilion) } }
        }
    }
    // Over the question, which keeps its place (iOS pushes the note page).
    if (editing) detail?.let { QuizNoteEditor(graph, it) { editing = false } }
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
    val wash = when (mark) {
        OptionMark.CORRECT -> jerreaderPalette.jade.copy(alpha = 0.14f)
        OptionMark.WRONG -> jerreaderPalette.vermilion.copy(alpha = 0.14f)
        else -> Color.Transparent
    }
    Row(
        Modifier
            .testTag(tag)
            .fillMaxWidth()
            .background(LocalJerreaderColors.current.mutedSurface, shape)
            .background(wash, shape)
            .clip(shape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text, modifier = Modifier.weight(1f), style = JerreaderLearningType.body,
            color = if (mark == OptionMark.DIM) MaterialTheme.colorScheme.plainSecondary else MaterialTheme.colorScheme.onSurface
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
        LearningCard {
            Text(
                if (ordered.isEmpty()) "点下面的小段，按原句顺序排。" else ordered.joinToString("") { view.parts[it] },
                style = JerreaderLearningType.body,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(jerreaderPalette.accent.copy(alpha = 0.08f), RoundedCornerShape(JerreaderRadius.control))
                    .heightIn(min = 44.dp)
                    .padding(12.dp)
                    .testTag("quiz-order-line")
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                view.parts.forEachIndexed { index, part ->
                    val used = index in ordered
                    QuizChip(part, used, "quiz-part-$index", minHeight = 32.dp, padding = 10.dp) { if (used) onUndo(index) else onPick(index) }
                }
            }
            if (!answered) {
                LearningButton(
                    onClick = onConfirm, enabled = ordered.size == view.parts.size, kind = LearningButtonKind.FILLED,
                    modifier = Modifier.testTag("quiz-order-confirm")
                ) { Text("确定") }
            }
        }
    }
}

// MARK: 结果

@Composable
private fun QuizResultPage(modifier: Modifier, result: QuizSetResult, graph: AppGraph, setId: String, onReview: () -> Unit, onRetry: suspend () -> Boolean, onAgain: () -> Unit, onClose: () -> Unit) {
    var history by remember { mutableStateOf(false) }
    val secondary = MaterialTheme.colorScheme.plainSecondary
    LearningPage(modifier) {
        item(key = "result") {
            LearningCard(Modifier.testTag("quiz-result")) {
                Text(if (result.total == 0) "本组已无有效题" else "答对 ${result.correct} / ${result.total}", style = JerreaderLearningType.title2.copy(fontWeight = FontWeight.Bold), modifier = Modifier.testTag("quiz-result-score"))
                if (result.total > 0 && result.total == result.correct) Text("这组没有错题。", color = secondary)
            }
        }
        item(key = "next") {
            QuizReviewResult(graph, setId, result.total - result.correct, onReview, onRetry)
        }
        item(key = "actions") {
            LearningActions {
                LearningButton(onClick = { history = true }, kind = LearningButtonKind.PLAIN) { Text("查看答卷") }
                LearningButton(onClick = onAgain, kind = LearningButtonKind.TINTED, modifier = Modifier.testTag("quiz-again")) { Text(if (result.total == 0) "换个范围" else "再来一组") }
                LearningButton(onClick = onClose, kind = LearningButtonKind.TINTED, modifier = Modifier.testTag("quiz-done")) { Text("完成") }
            }
        }
    }
    if (history) QuizAnswerSheet(graph, setId) { history = false }
}
