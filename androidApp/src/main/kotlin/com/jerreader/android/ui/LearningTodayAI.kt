package com.jerreader.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jerreader.android.AppGraph
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.learning.DemoLearningSeed
import com.jerreader.android.learning.LearningItemActions
import com.jerreader.android.learning.PreferencesDemoFlag
import com.jerreader.android.learning.LearningSuggestion
import com.jerreader.shared.ai.LearningProactivity
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderLearningChip
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.jerreaderPaperCard
import com.jerreader.shared.ui.plainSecondary
import com.jerreader.shared.ui.plainTertiary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a failed 整理 task says; the task keeps a category only. */
internal fun organizeFailureMessage(error: String?): String = when {
    error == null -> "整理没有成功，请再试一次。"
    error == "noConsent" -> "还没有同意把读过的句子发给模型。"
    error == "notConfigured" -> "还没有配置 AI。"
    error == "dailyLimit" -> "今天的 AI 用量到上限了。"
    error == "quota" -> "服务商说额度用完了。"
    else -> "整理没有成功（${error.take(40)}），请再试一次。"
}

/**
 * 今天 › 整理结果的确认卡 and 「AI 今日一组」 (2.10.0 R3 界面批, PLAN_3.0.0 §3 B, E). The card appears only when the
 * organiser left suggestions; 安静 shows a 整理 button; without AI the cards turn into one line of guidance.
 */
@Composable
fun TodayAIBlock(
    graph: AppGraph,
    suggested: List<LearningItemEntity>,
    preparedReady: Boolean,
    configured: Boolean,
    proactivity: LearningProactivity,
    consented: Boolean,
    onOpenQuiz: (preparedFirst: Boolean) -> Unit,
    onOpenAISettings: () -> Unit,
    /** The page is the empty guide page: iOS puts 演示 right under the guide there, and after 一组 otherwise. */
    pageEmpty: Boolean = false
) {
    val dao = remember(graph) { graph.database.learningAiDao() }
    val actions = remember(graph) { LearningItemActions(dao, graph.learningRecords) }
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<LearningSuggestion>>(emptyList()) }
    var organizeNote by remember { mutableStateOf<String?>(null) }
    var organizing by remember { mutableStateOf(false) }
    var askConsent by remember { mutableStateOf(false) }

    LaunchedEffect(suggested, expanded) {
        rows = if (expanded) actions.suggestions(suggested) else emptyList()
    }
    LaunchedEffect(organizing) {
        if (!organizing) return@LaunchedEffect
        while (true) {
            delay(800)
            val task = dao.taskByDedupeKey("organize|manual") ?: continue
            if (task.state == "succeeded") { organizeNote = "整理完成。"; organizing = false; return@LaunchedEffect }
            if (task.state == "failed" || task.state == "cancelled") {
                organizeNote = organizeFailureMessage(task.lastError); organizing = false; return@LaunchedEffect
            }
        }
    }

    fun organize() {
        if (!configured) { organizeNote = "整理需要 AI，先去配置。"; return }
        if (!consented) { askConsent = true; return }
        organizeNote = null
        scope.launch { graph.learningAutomation.organizeNow(); organizing = true }
    }

    val words = suggested.count { it.kind == "word" }
    val grammar = suggested.count { it.kind == "grammar" }
    val secondary = MaterialTheme.colorScheme.plainSecondary

    val suggestionsCard: @Composable () -> Unit = {
        if (suggested.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().testTag("today-suggestions").jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("昨天读到的", style = JerreaderLearningType.headline)
                Text(
                    suggestionSummary(words, grammar),
                    modifier = Modifier.testTag("today-suggestions-count"),
                    style = JerreaderLearningType.subheadline, color = secondary
                )
                if (expanded) rows.forEach { row -> SuggestionRow(row, actions) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LearningButton(
                        onClick = { graph.applicationScope.launch { actions.acceptAll(suggested) } },
                        kind = LearningButtonKind.OUTLINE, compact = true, modifier = Modifier.testTag("today-suggestions-accept-all")
                    ) { Text("全部加入") }
                    LearningButton(
                        onClick = { expanded = !expanded },
                        kind = LearningButtonKind.OUTLINE, compact = true, modifier = Modifier.testTag("today-suggestions-toggle")
                    ) { Text(if (expanded) "收起" else "查看") }
                    if (expanded) LearningButton(
                        onClick = { graph.applicationScope.launch { actions.dismissAll(suggested) } },
                        kind = LearningButtonKind.OUTLINE, compact = true, destructive = true, modifier = Modifier.testTag("today-suggestions-dismiss-all")
                    ) { Text("全部划掉") }
                }
                if (expanded) Text("划掉的不会再提。级别是参考值。", style = JerreaderLearningType.caption2, color = secondary)
            }
        }
    }

    val organizeCard: @Composable () -> Unit = {
        if (proactivity == LearningProactivity.Quiet || organizeNote != null || organizing) {
            Column(Modifier.fillMaxWidth().testTag("today-organize")) {
                Row(
                    Modifier.fillMaxWidth().jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card)).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        when {
                            organizing -> "正在整理读过的句子…"
                            organizeNote != null -> organizeNote.orEmpty()
                            else -> "把读过的句子整理成词和语法点"
                        },
                        Modifier.weight(1f), style = JerreaderLearningType.subheadline, color = secondary
                    )
                    LearningButton(
                        onClick = ::organize, enabled = !organizing, kind = LearningButtonKind.OUTLINE, compact = true,
                        modifier = Modifier.testTag("today-organize-button")
                    ) { Text("整理") }
                }
            }
        }
    }

    // AI 今日一组 (iOS `quizCard`: nothing on an empty page, a ready set first, no AI = one line of guidance, 3+ accepted = make)
    val acceptedCount by produceState(0, suggested.size) { value = dao.observeItemsByStatus("accepted").first().size }
    // 新用户演示 (2.10.0 R3 第一组补齐, iOS `DemoLearningSeed`): offered while nothing was organised and no AI is set up.
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val demo = remember(graph) { DemoLearningSeed(graph.database, PreferencesDemoFlag(appContext)) }
    var demoBusy by remember { mutableStateOf(false) }
    var demoWriteFailed by remember { mutableStateOf(false) }
    var demoRevision by remember { mutableStateOf(0) }
    val demoPresent by produceState(false, suggested.size, demoRevision) { value = demo.hasDemo() }
    val demoOffered by produceState(false, suggested.size, demoRevision, configured) { value = demo.isOffered(configured) }

    if (demoWriteFailed) {
        AlertDialog(
            onDismissRequest = { demoWriteFailed = false },
            title = { Text("演示数据未能保存") },
            text = { Text("本次操作未完成，原有学习记录已保留。请稍后重试。") },
            confirmButton = { TextButton(onClick = { demoWriteFailed = false }) { Text("好") } }
        )
    }
    val demoCard: @Composable () -> Unit = {
        if (demoOffered || demoPresent) {
            Row(
                Modifier.fillMaxWidth().testTag("today-demo-card").jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    if (demoPresent) "演示数据（自写样句）" else "没有配置 AI？先看看整理出来是什么样",
                    Modifier.weight(1f), style = JerreaderLearningType.subheadline, color = secondary
                )
                LearningButton(
                    enabled = !demoBusy,
                    onClick = {
                        val clearing = demoPresent
                        if (!demoBusy) {
                            demoBusy = true
                            scope.launch {
                                try {
                                    if (clearing) demo.clear() else demo.seed()
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    demoWriteFailed = true
                                } finally {
                                    demoRevision += 1
                                    demoBusy = false
                                }
                            }
                        }
                    },
                    kind = LearningButtonKind.OUTLINE, compact = true, modifier = Modifier.testTag("today-demo")
                ) { Text(if (demoPresent) "清除演示" else "看演示") }
            }
        }
    }
    val quizCardShown = !pageEmpty || demoPresent
    val quizCard: @Composable () -> Unit = {
        when {
            !quizCardShown -> Unit
            preparedReady -> TodayQuizRow("有一组题备好了", "开始", "today-ai-quiz-start") { onOpenQuiz(true) }
            !configured -> Row(
                Modifier.fillMaxWidth().testTag("today-ai-quiz-guide").heightIn(min = 40.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onOpenAISettings)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("配置 AI 后可一键出题", Modifier.weight(1f), style = JerreaderLearningType.subheadline, color = secondary)
                JerreaderGlyph(JerreaderIcon.CHEVRON_FORWARD, MaterialTheme.colorScheme.plainTertiary, Modifier.size(12.dp))
            }
            acceptedCount >= 3 -> TodayQuizRow("用你接受的词出一组题", "出一组", "today-ai-quiz-make") { onOpenQuiz(false) }
            else -> Unit
        }
    }

    // iOS order: empty page = 演示, 昨天读到的, 一组; otherwise 昨天读到的, 一组, 演示.
    if (pageEmpty) { demoCard(); suggestionsCard(); organizeCard(); quizCard() } else { suggestionsCard(); organizeCard(); quizCard(); demoCard() }

    if (askConsent) {
        AlertDialog(
            onDismissRequest = { askConsent = false },
            title = { Text("把读过的句子发给模型？") },
            text = { Text("整理会把你读过的句子（不是整章，不含书的文件）发给你配置的模型，让它挑出值得学的词和语法点。可以随时在设置的“学习与 AI”里关掉。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        askConsent = false
                        graph.learningAISettings.update { it.copy(sentencesConsent = true) }
                        organizeNote = null
                        scope.launch { graph.learningAutomation.organizeNow(); organizing = true }
                    },
                    modifier = Modifier.testTag("today-consent-agree")
                ) { Text("同意并整理") }
            },
            dismissButton = { TextButton(onClick = { askConsent = false }) { Text("不了") } }
        )
    }
}

@Composable
private fun TodayQuizRow(detail: String, action: String, tag: String, onClick: () -> Unit) {
    val secondary = MaterialTheme.colorScheme.plainSecondary
    Row(
        Modifier.fillMaxWidth().testTag("today-ai-quiz").jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("AI 今日一组", style = JerreaderLearningType.headline)
            Text(detail, style = JerreaderLearningType.footnote, color = secondary)
        }
        LearningButton(onClick = onClick, kind = LearningButtonKind.OUTLINE, compact = true, modifier = Modifier.testTag(tag)) { Text(action) }
    }
}

/** iOS `LearningTodayCards.suggestionSummary`. */
internal fun suggestionSummary(words: Int, grammar: Int): String = when {
    words > 0 && grammar > 0 -> "找到 $words 个词、$grammar 个语法点"
    grammar == 0 -> "找到 $words 个词"
    else -> "找到 $grammar 个语法点"
}

/** One suggestion: the piece as read, reading, meaning in this sentence, level, 同形异义, the sentence; 加入 or 划掉. */
@Composable
private fun SuggestionRow(row: LearningSuggestion, actions: LearningItemActions) {
    val scope = rememberCoroutineScope()
    val item = row.item
    val secondary = MaterialTheme.colorScheme.plainSecondary
    Column(
        Modifier.fillMaxWidth().testTag("suggestion-${item.itemKey}"),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(jerreaderPalette.line))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                item.canonical, style = JerreaderLearningType.body.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            item.reading?.takeIf { it.isNotBlank() && it != item.canonical }?.let { Text(it, style = JerreaderLearningType.footnote, color = secondary, maxLines = 1) }
            JerreaderLearningChip(if (item.kind == "grammar") "语法" else "词", tint = secondary)
            LearningItemActions.levelText(item)?.let { JerreaderLearningChip(it) }
            if (item.isHomograph) JerreaderLearningChip("中日同形异义", tint = jerreaderPalette.gold)
        }
        Text(row.senseNote.ifBlank { item.meaning }, style = JerreaderLearningType.subheadline)
        row.sentence?.let {
            Text(
                it, style = JerreaderLearningType.footnote, color = secondary, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
        LearningActions {
            LearningButton(
                onClick = { scope.launch { actions.accept(item) } }, kind = LearningButtonKind.TINTED, compact = true,
                modifier = Modifier.testTag("suggestion-accept-${item.itemKey}")
            ) { Text("加入") }
            LearningButton(
                onClick = { scope.launch { actions.dismiss(item) } }, kind = LearningButtonKind.TINTED, compact = true, destructive = true,
                modifier = Modifier.testTag("suggestion-dismiss-${item.itemKey}")
            ) { Text("划掉") }
        }
    }
}
