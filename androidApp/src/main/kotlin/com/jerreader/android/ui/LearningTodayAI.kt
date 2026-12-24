package com.jerreader.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.shared.ai.OrganizePrompt
import com.jerreader.android.learning.OrganizeTaskHandler
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.jerreader.shared.ui.JerreaderRowSeparator
import com.jerreader.shared.ui.JerreaderSheetDialog
import com.jerreader.shared.ui.FormRowMinHeight
import com.jerreader.shared.ui.SettingsActionRow
import com.jerreader.shared.ui.SettingsGroup
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.jerreaderPaperCard
import com.jerreader.shared.ui.plainSecondary
import com.jerreader.shared.ui.plainTertiary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 今天 › 整理结果的确认卡 and 「AI 今日一组」 (2.10.0 R3 界面批, PLAN_3.0.0 §3 B, E). The card appears only when the
 * organiser left suggestions; the AI 整理 row appears only while there are sentences to organise.
 */
@Composable
fun TodayAIBlock(
    graph: AppGraph,
    suggested: List<LearningItemEntity>,
    configured: Boolean,
    proactivity: LearningProactivity,
    consented: Boolean,
    onOpenAISettings: () -> Unit,
    /** The page is the empty guide page: iOS puts 演示 right under the guide there, and after 一组 otherwise. */
    pageEmpty: Boolean = false,
    reading: @Composable () -> Unit,
    shortcuts: @Composable () -> Unit = {}
) {
    val dao = remember(graph) { graph.database.learningAiDao() }
    val actions = remember(graph) { LearningItemActions(dao, graph.learningRecords) }
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<LearningSuggestion>>(emptyList()) }
    var organizeNote by rememberSaveable { mutableStateOf<String?>(null) }
    var organizing by rememberSaveable { mutableStateOf(false) }
    var askConsent by remember { mutableStateOf(false) }
    var book by remember { mutableStateOf("") }
    var recent by remember { mutableStateOf(false) }
    var cutoff by remember { mutableStateOf(0L) }

    LaunchedEffect(suggested, expanded) {
        rows = if (expanded) actions.suggestions(suggested) else emptyList()
    }
    LaunchedEffect(organizing) {
        if (!organizing) return@LaunchedEffect
        while (true) {
            delay(800)
            val task = dao.taskByDedupeKey("organize|manual") ?: continue
            if (task.state == "succeeded") { organizeNote = "整理完成"; organizing = false; return@LaunchedEffect }
            if (task.state == "failed") { organizeNote = "整理失败，已保留原句。"; organizing = false; return@LaunchedEffect }
            if (task.state == "cancelled") { organizing = false; return@LaunchedEffect }
        }
    }

    fun organize() {
        if (!configured) { organizeNote = "整理需要 AI，先去配置。"; return }
        cutoff = System.currentTimeMillis() + 1L
        book = ""
        recent = false
        askConsent = true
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
                Text("整理建议", style = JerreaderLearningType.headline)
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
                    ) { Text(if (grammar == 0) "收藏全部词" else if (words == 0) "全部存入语法库" else "收藏词并存入语法库") }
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

    val tick = learningClock()
    val hasSentences by produceState(false, tick, suggested, organizing, organizeNote) {
        value = dao.unorganizedSentenceCount(null, System.currentTimeMillis() + 1L) > 0
    }
    val organizeCard: @Composable () -> Unit = {
        if (hasSentences || organizeNote != null || organizing) {
            Column(Modifier.fillMaxWidth().testTag("today-organize")) {
                Row(
                    Modifier.fillMaxWidth().jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card)).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        organizeNote ?: "从已译句中提取词和语法点",
                        Modifier.weight(1f), style = JerreaderLearningType.subheadline, color = secondary
                    )
                    LearningButton(
                        onClick = ::organize, enabled = hasSentences && !organizing, kind = LearningButtonKind.OUTLINE, compact = true,
                        modifier = Modifier.testTag("today-organize-button")
                    ) { Text("AI 整理") }
                }
            }
        }
    }

    // 新用户演示 (2.10.0 R3 第一组补齐, iOS `DemoLearningSeed`): offered while nothing was organised and no AI is set up.
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val demo = remember(graph) { DemoLearningSeed(graph.database, PreferencesDemoFlag(appContext)) }
    var demoBusy by remember { mutableStateOf(false) }
    var demoWriteFailed by remember { mutableStateOf(false) }
    var demoRevision by remember { mutableStateOf(0) }
    val demoPresent by produceState(false, suggested.size, demoRevision) { value = demo.hasDemo() }
    val demoOffered by produceState(false, suggested.size, demoRevision, configured) { value = demo.isOffered(configured) }

    var confirmClear by remember { mutableStateOf(false) }
    fun writeDemo(clearing: Boolean) {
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
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("清除演示数据？") },
        text = { Text("演示题组、建议、收藏和复习进度将移除。真实收藏与笔记保留。") },
        confirmButton = { TextButton(onClick = { confirmClear = false; writeDemo(true) }) { Text("确认清除") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } }
    )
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
                        if (demoPresent) confirmClear = true else writeDemo(false)
                    },
                    kind = LearningButtonKind.OUTLINE, compact = true, modifier = Modifier.testTag("today-demo")
                ) { Text(if (demoPresent) "清除演示" else "看演示") }
            }
        }
    }
    if (pageEmpty) demoCard()
    suggestionsCard()
    organizeCard()
    if (!pageEmpty && demoPresent) demoCard()
    if (!pageEmpty) reading()
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        shortcuts()
        if (!pageEmpty && demoOffered && !demoPresent) {
            LearningButton(onClick = { writeDemo(false) }, enabled = !demoBusy, kind = LearningButtonKind.OUTLINE,
                compact = true, modifier = Modifier.testTag("today-demo")) { Text("看演示") }
        }
    }

    if (askConsent) {
        val books by remember(graph) { graph.repository.observeBooks() }.collectAsStateWithLifecycle(emptyList())
        val per = OrganizePrompt.SENTENCES_PER_REQUEST
        val candidates by produceState<List<com.jerreader.android.data.ReadSentenceEntity>?>(null, cutoff) {
            value = dao.unorganizedSentences(null, cutoff, Int.MAX_VALUE).filter {
                it.sourceText.length <= OrganizePrompt.MAX_SENTENCE_CHARS && it.sourceText.any(Char::isLetter)
            }
        }
        val start = java.time.Instant.ofEpochMilli(cutoff - 1).atZone(java.time.ZoneId.systemDefault())
            .toLocalDate().minusDays(6).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val selected = candidates.orEmpty().asSequence().filter {
            (book.isEmpty() || (it.bookId == book && books.any { b -> b.id == book })) && (!recent || it.firstReadAtEpochMillis >= start)
        }.take(per * OrganizeTaskHandler.DEFAULT_MAX_BATCHES).map { it.sentenceKey }.toList()
        val batches = (selected.size + per - 1) / per
        JerreaderSheetDialog(
            title = "AI 整理",
            onDismiss = { askConsent = false },
            allowMedium = false,
            actionLabel = null,
            leadingLabel = "取消"
        ) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
                SettingsGroup("") {
                    OrganizeChoiceRow("书籍") {
                        LearningMenuPicker(selected = book, options = listOf("") + books.map { it.id }, description = "书籍",
                            label = { id -> if (id.isEmpty()) "所有书籍（不限书）" else books.find { it.id == id }?.title ?: "书籍已移除" },
                            onSelect = { book = it })
                    }
                    OrganizeChoiceRow("时间") {
                        LearningMenuPicker(selected = recent, options = listOf(false, true), description = "时间",
                            label = { if (it) "近七天" else "不限时间" }, onSelect = { recent = it })
                    }
                    Text(
                        when {
                            candidates == null -> "正在核对原句…"
                            selected.isEmpty() -> "此范围内没有待整理的译句。"
                            else -> "本次发送 " + selected.size + " 句原文，最多 $batches 批。提取词和语法点，可能产生费用。仅同意本次整理。"
                        },
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    JerreaderRowSeparator(start = 20.dp)
                    SettingsActionRow(
                        "确认发送",
                        onClick = click@{
                            // One sheet, one request: a second tap before the sheet is gone does nothing.
                            if (!askConsent) return@click
                            askConsent = false
                            organizeNote = null
                            scope.launch {
                                try {
                                    graph.learningAutomation.organizeNow(book.ifBlank { null }, batches, cutoff, selected)
                                    organizing = true
                                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                catch (_: Exception) { organizeNote = "未能保存整理任务，请重试。" }
                            }
                        },
                        enabled = batches > 0, showDivider = false, modifier = Modifier.testTag("today-consent-agree")
                    )
                }
            }
        }
    }
}

/** One Form row of the AI 整理 sheet: the name, then the menu at the far end (a long book title is cut there). */
@Composable
private fun OrganizeChoiceRow(title: String, picker: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = FormRowMinHeight).padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Box(Modifier.weight(1f).padding(start = 12.dp), contentAlignment = Alignment.CenterEnd) { picker() }
    }
    JerreaderRowSeparator(start = 20.dp)
}

@Composable
internal fun TodayQuizRow(title: String, detail: String, action: String, tag: String, onClick: () -> Unit) {
    val secondary = MaterialTheme.colorScheme.plainSecondary
    Row(
        Modifier.fillMaxWidth().testTag("today-ai-quiz").jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = JerreaderLearningType.headline)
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
            ) { Text(if (item.kind == "word") "收藏这个词" else "存入语法库") }
            LearningButton(
                onClick = { scope.launch { actions.dismiss(item) } }, kind = LearningButtonKind.TINTED, compact = true, destructive = true,
                modifier = Modifier.testTag("suggestion-dismiss-${item.itemKey}")
            ) { Text("划掉") }
        }
    }
}
