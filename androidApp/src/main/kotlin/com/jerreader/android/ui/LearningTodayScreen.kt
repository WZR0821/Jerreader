package com.jerreader.android.ui

import com.jerreader.shared.ui.plain
import com.jerreader.shared.ui.JerreaderProgressBar
import android.widget.Toast
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jerreader.android.AppGraph
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderLearningChip
import com.jerreader.shared.ui.JerreaderLearningType
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.text
import com.jerreader.shared.ui.currentGlassLevel
import com.jerreader.shared.ui.GlassLevel
import com.jerreader.shared.ui.LocalJerreaderReduceMotion
import com.jerreader.shared.ui.LocalJerreaderBackdropGlow
import com.jerreader.shared.ui.StoreShelf
import com.jerreader.shared.ui.StorePanelKind
import com.jerreader.shared.ui.storePanel
import com.jerreader.shared.ui.storeTexture
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.jerreaderPaperCard
import com.jerreader.shared.ui.jerreaderTabularDigits
import com.jerreader.shared.ui.plainSecondary
import com.jerreader.shared.ui.plainTertiary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 学习 › 今天 (SPEC §7.2), the counterpart of iOS `LearningTodayView`: the ring and one filled
 * button, 在读, 最近收下 and a row to 词句本. It is tight enough for one 430×932 phone screen and
 * scrolls on a shorter one. Empty, it shows one guide card with 去书架.
 */
@Composable
fun LearningTodayScreen(
    graph: AppGraph,
    onStartReview: (bookId: String?, bookTitle: String?) -> Unit,
    onPickReview: () -> Unit = {},
    onGuide: () -> Unit = {},
    onOpenWord: (lookupKey: String) -> Unit,
    onOpenNotebook: () -> Unit,
    onGoLibrary: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenQuiz: (setId: String?) -> Unit,
    onOpenPractice: () -> Unit,
    onOpenGrowth: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAISettings: () -> Unit = {}
) {
    // The overview waits for all four sources, so the guide card never flashes before the data.
    val words by produceState<List<WordLookupEntity>?>(null, graph) {
        graph.learningRecords.observeWords().collect { value = it }
    }
    val sentences by produceState<List<TranslationFavoriteEntity>?>(null, graph) {
        graph.learningRecords.observeTranslationFavorites().collect { value = it }
    }
    val encounters by produceState<List<WordEncounterEntity>?>(null, graph) {
        graph.learningRecords.observeEncounters().collect { value = it }
    }
    val books by produceState<List<LibraryBook>?>(null, graph) {
        graph.repository.observeBooks().collect { value = it }
    }
    val tick = learningClock()
    val overview by produceState<LearningOverview?>(null, words, sentences, encounters, books, tick) {
        val loadedWords = words
        val loadedSentences = sentences
        val loadedEncounters = encounters
        val loadedBooks = books
        if (loadedWords == null || loadedSentences == null || loadedEncounters == null || loadedBooks == null) {
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            LearningOverviewBuilder.build(graph.learningRecords, loadedBooks, loadedWords, loadedSentences, loadedEncounters)
        }
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 整理结果 waiting for a yes, the set made ahead, and the AI settings the cards depend on (2.10.0 R3).
    val aiDao = remember(graph) { graph.database.learningAiDao() }
    val suggested by aiDao.observeItemsByStatus("suggested").collectAsStateWithLifecycle(initialValue = emptyList())
    val prepared by remember(graph) { graph.database.sessionDao().openQuiz() }.collectAsStateWithLifecycle(null)
    val totals by produceState<Pair<Int, Int>?>(null, graph, words, sentences, books, tick) {
        if (words == null || sentences == null || books == null) return@produceState
        value = withContext(Dispatchers.Default) {
            val sources = com.jerreader.android.learning.QuizSources(graph.database)
            suspend fun available(scope: com.jerreader.shared.ai.QuizScope): Int {
                val seeds = sources.seeds(scope, tick)
                return com.jerreader.shared.ai.QuizPlanner.plan(seeds, seeds.size).size
            }
            try {
                available(com.jerreader.shared.ai.QuizScope()) to available(
                    com.jerreader.shared.ai.QuizScope(source = com.jerreader.shared.ai.QuizScope.SOURCE_FAVORITES))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { -1 to -1 }
        }
    }
    val aiSettings by graph.learningAISettings.settings.collectAsStateWithLifecycle()
    val aiConfigured = remember(graph) { runCatching { graph.translationSettings.isAIFeatureConfigured() }.getOrDefault(false) }

    LearningTypography {
        BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            // The space left by the tab bar and system navigation varies by device.
            // Tighten gaps only. Keep the touch targets and scrolling for larger text.
            val sectionGap = if (maxHeight < 680.dp) 6.dp else 10.dp
            Column(
                Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 108.dp),
                verticalArrangement = Arrangement.spacedBy(sectionGap)
            ) {
                val data = overview
                if (data != null) {
                    val group = prepared
                    if (group?.status == "doing") TodayResumeRow(group) { onOpenQuiz(group.id) }
                    if (!data.isEmpty) TodayReviewCard(data, onPickReview) { onStartReview(null, null) }
                    if (group?.status == "ready") TodayResumeRow(group) { onOpenQuiz(group.id) }
                    val sizes = totals
                    if (data.isEmpty && sizes == (0 to 0) && group == null) {
                        TodayGuideCard(onGoLibrary, onGuide)
                    } else if (sizes != null || !data.isEmpty) {
                        val detail = when {
                            sizes == null -> "正在核对材料…"
                            sizes.first < 0 -> "材料未能读取，进入出题重新核对"
                            else -> "可用 · 翻译缓存 ${sizes.first} · 收藏 ${sizes.second}"
                        }
                        TodayQuizRow(com.jerreader.shared.learning.LearningLoop.AI, detail, "出题", "today-ai-quiz-make") { onOpenQuiz(null) }
                    }
                    TodayAIBlock(graph, suggested, configured = aiConfigured,
                        proactivity = aiSettings.proactivity, consented = aiSettings.sentencesConsent,
                        onOpenAISettings = onOpenAISettings, pageEmpty = data.isEmpty,
                        reading = {
                            TodayReadingSection(
                                graph = graph,
                                rows = data.books,
                                onContinue = { row ->
                                    scope.launch {
                                        if (!openLearningSource(context, graph, row.book.id, null)) {
                                            Toast.makeText(context, "这本书已不在书架上", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                onPractice = { row -> onStartReview(row.book.id, row.book.title) }
                            )
                            TodayRecentSection(
                                overview = data,
                                onOpenWord = onOpenWord,
                                onCollect = { tag ->
                                    graph.applicationScope.launch { graph.learningRecords.setWordFavorite(tag.lookupKey, true) }
                                }
                            )
                            TodayNotebookRow(data, onOpenNotebook)
                        },
                        shortcuts = {
                            LearningButton(onClick = onOpenPractice, kind = LearningButtonKind.OUTLINE, compact = true) { Text(com.jerreader.shared.learning.LearningLoop.LOCAL) }
                            LearningButton(onClick = onOpenGrowth, kind = LearningButtonKind.OUTLINE, compact = true) { Text("成长报告") }
                            LearningButton(onClick = onOpenSettings, kind = LearningButtonKind.OUTLINE, compact = true) { Text("学习设置") }
                        })
                }
            }
        }
    }
}

// MARK: 复习

@Composable
private fun TodayReviewCard(overview: LearningOverview, onPick: () -> Unit, onStart: () -> Unit) {
    val summary = overview.summary
    val p = jerreaderPalette.store
    if (p.plain) {
        PlainTodayReviewCard(overview, onPick, onStart)
        return
    }
    val reduced = LocalJerreaderReduceMotion.current
    val done = !summary.hasWork && summary.reviewed > 0
    val counts = listOf(summary.due, summary.new, summary.reviewed)
    val titles = listOf("到期", "新", "已复习")
    val colors = listOf(p.accent, p.gold, p.success)
    val large = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f
    val solid = currentGlassLevel() == GlassLevel.Opaque
    val lip = RoundedCornerShape(topStart = p.radii.todayTabs.dp, topEnd = p.radii.todayTabs.dp,
        bottomStart = p.radii.heroPanel.dp, bottomEnd = p.radii.heroPanel.dp)
    val card = RoundedCornerShape(minOf(10f, p.radii.heroPanel).dp)
    val tabHeight = if (large) 64.dp else 34.dp
    @Composable fun rise(index: Int): Modifier {
        val shift = remember(reduced) { Animatable(if (reduced) 0f else 96f) }
        LaunchedEffect(reduced) {
            if (!reduced) shift.animateTo(0f, tween(560, delayMillis = 42 * index, easing = LinearOutSlowInEasing))
        }
        return Modifier.graphicsLayer { translationY = shift.value * density }
    }
    Box(Modifier.fillMaxWidth().then(if (reduced) Modifier else Modifier.animateContentSize(tween(350)))) {
        Box(Modifier.matchParentSize().padding(top = tabHeight - 9.dp).storePanel(StorePanelKind.HERO, raised = true))
        Box(Modifier.matchParentSize().padding(bottom = 13.dp).clipToBounds()
            .testTag("today-due-new").clearAndSetSemantics { text = androidx.compose.ui.text.AnnotatedString(summary.detail) }) {
            for (i in 2 downTo 0) {
                val ink = colors[i]
                val tab = RoundedCornerShape(topStart = p.radii.todayTabs.dp, topEnd = p.radii.todayTabs.dp)
                Column(Modifier.fillMaxSize().padding(horizontal = 17.dp).padding(top = ((2-i)*4).dp).then(rise(2-i))) {
                    Row(Modifier.fillMaxWidth()) {
                        if (i > 0) Box(Modifier.weight(i.toFloat()))
                        Box(Modifier.weight(1f).padding(horizontal = 3.dp).height(tabHeight)
                            .background(p.homePaper, tab).background(ink.copy(alpha = .23f), tab), contentAlignment = Alignment.Center) {
                            Text(titles[i] + " " + counts[i], color = p.paperText, style = JerreaderLearningType.subheadline,
                                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (i < 2) Box(Modifier.weight((2-i).toFloat()))
                    }
                    Box(Modifier.fillMaxSize().shadow(2.dp, card).background(p.homePaper).background(ink.copy(alpha = .23f)))
                }
            }
            val depth = if (done) 1 else summary.sessionCount.coerceIn(1, 3)
            for (i in depth-1 downTo 0) {
                Box(Modifier.fillMaxSize().padding(horizontal = (15 + 2*i).dp)
                    .padding(top = tabHeight + (30 - i*6).dp).then(rise(5-i))
                    .shadow(3.dp, card).background(p.homePaper)
                    .then(if (LocalJerreaderBackdropGlow.current) Modifier.storeTexture("paper", .27f) else Modifier)
                    .border(.6.dp, p.separator, card)) {
                    if (i == 0) {
                        Box(Modifier.align(Alignment.TopStart).offset(14.dp, 49.dp).size(12.dp)
                            .background(p.text.copy(alpha = .32f), CircleShape).border(1.dp, p.separator, CircleShape))
                        Text(overview.firstBook, Modifier.align(Alignment.TopEnd).padding(horizontal = 14.dp, vertical = 8.dp),
                            style = JerreaderLearningType.footnote, color = p.paperSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!done) Text(overview.firstCard, Modifier.align(Alignment.TopCenter)
                            .padding(horizontal = 32.dp).padding(top = 30.dp),
                            style = JerreaderLearningType.title3, fontSize = if (overview.firstCard.length > 8 || large) 21.sp else 38.sp,
                            fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Serif, color = p.paperText,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        repeat(4) { line ->
                            Box(Modifier.padding(horizontal = 20.dp).padding(top = (106 + 24 * line).dp)
                                .fillMaxWidth().height(1.dp).background(p.accent.copy(alpha = .27f)))
                        }
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(top = tabHeight + (if (done) 174.dp else if (large) 166.dp else 138.dp))) {
            Column(Modifier.fillMaxWidth().shadow(5.dp, lip).background(Brush.verticalGradient(listOf(
                p.canvas.copy(alpha = if (solid) 1f else .70f), p.canvas.copy(alpha = if (solid) 1f else .91f))), lip).border(1.dp, p.edge, lip)
                .heightIn(min = if (done) 66.dp else 118.dp).padding(horizontal = 17.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("今天复习", Modifier.weight(1f), style = JerreaderLearningType.headline)
                    Text("已复习 ${summary.reviewed} 张", style = JerreaderLearningType.subheadline)
                }
                androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(7.dp).testTag("today-ring")
                    .clearAndSetSemantics { contentDescription = "今天已复习 ${summary.reviewed} 张，共 ${summary.total} 张" }) {
                    val n = summary.total.coerceIn(1, (size.width / 2.dp.toPx()).toInt().coerceAtLeast(1))
                    val step = size.width / n
                    repeat(n) { i ->
                        drawRoundRect(if (i < summary.fraction * n) p.accent else p.text.copy(alpha = .15f),
                            androidx.compose.ui.geometry.Offset(step * i, 0f),
                            androidx.compose.ui.geometry.Size(step - minOf(step * .2f, 3.dp.toPx()), size.height),
                            androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
                    }
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (large) 1 else 2) {
                    if (summary.hasWork) LearningButton(onClick = onStart,
                        modifier = Modifier.weight(1f).testTag("today-start-review"), kind = LearningButtonKind.FILLED,
                        fullWidth = true) { Text(summary.buttonTitle) }
                    LearningButton(onClick = onPick, kind = LearningButtonKind.TINTED, modifier = Modifier.testTag("today-manual-review")) {
                        Text("自己选")
                    }
                }
            }
        }
        if (done) Text("今天的做完了", Modifier.align(Alignment.TopCenter).padding(top = tabHeight + 84.dp)
            .testTag("today-finished"), color = p.paperText, style = JerreaderLearningType.title3)
    }
}

/** 原生: one card, no card box or dividers. */
@Composable
private fun PlainTodayReviewCard(overview: LearningOverview, onPick: () -> Unit, onStart: () -> Unit) {
    val summary = overview.summary
    val p = jerreaderPalette.store
    val large = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f
    Column(Modifier.fillMaxWidth().storePanel(StorePanelKind.HERO).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("今天复习", Modifier.weight(1f), style = JerreaderLearningType.title3, color = p.text)
            Text("已复习 ${summary.reviewed} 张", style = JerreaderLearningType.subheadline, color = p.secondaryText)
        }
        if (!summary.hasWork && summary.reviewed > 0) Text("今天的做完了", Modifier.testTag("today-finished"),
            style = JerreaderLearningType.title3, color = p.text)
        Row(Modifier.testTag("today-due-new")
            .clearAndSetSemantics { text = androidx.compose.ui.text.AnnotatedString(summary.detail) },
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("到期 ${summary.due}", style = JerreaderLearningType.subheadline, color = p.text)
            Text("新 ${summary.new}", style = JerreaderLearningType.subheadline, color = p.text)
        }
        Box(Modifier.testTag("today-ring")
            .clearAndSetSemantics { contentDescription = "今天已复习 ${summary.reviewed} 张，共 ${summary.total} 张" }) {
            JerreaderProgressBar(summary.fraction.toFloat(), Modifier.fillMaxWidth(), tint = p.accent, track = p.label.first())
        }
        FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (large) 1 else 2) {
            if (summary.hasWork) LearningButton(onClick = onStart,
                modifier = Modifier.weight(1f).testTag("today-start-review"), kind = LearningButtonKind.FILLED,
                fullWidth = true) { Text(summary.buttonTitle) }
            LearningButton(onClick = onPick, kind = LearningButtonKind.TINTED, modifier = Modifier.testTag("today-manual-review")) {
                Text("自己选")
            }
        }
    }
}

@Composable
private fun TodayHeading(title: String) {
    Text(
        title,
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp).semantics { heading() },
        style = if (jerreaderPalette.store.plain) JerreaderLearningType.footnote
            else JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold),
        color = if (jerreaderPalette.store.plain) jerreaderPalette.store.secondaryText else jerreaderPalette.store.text
    )
}

// MARK: 在读

@Composable
private fun TodayReadingSection(
    graph: AppGraph,
    rows: List<ReadingBookRow>,
    onContinue: (ReadingBookRow) -> Unit,
    onPractice: (ReadingBookRow) -> Unit
) {
    if (rows.isEmpty()) return
    val palette = jerreaderPalette
    TodayHeading("在读")
    Column(Modifier.fillMaxWidth().jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card))) {
        rows.forEachIndexed { index, row ->
            if (index > 0) {
                Box(Modifier.padding(start = 58.dp).fillMaxWidth().height(0.5.dp).background(palette.line))
            }
            TodayBookRow(graph, row, onContinue, onPractice)
        }
    }
}

@Composable
private fun TodayBookRow(
    graph: AppGraph,
    row: ReadingBookRow,
    onContinue: (ReadingBookRow) -> Unit,
    onPractice: (ReadingBookRow) -> Unit
) {
    val book = row.book
    val secondary = MaterialTheme.colorScheme.plainSecondary
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            LearningBookCover(graph, book.coverFileName, width = 60.dp, book = book)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    book.title,
                    style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    JerreaderLearningChip(text = if (row.isComic) "漫画" else "书", tint = secondary)
                    Text("${row.progressPercent}%", style = JerreaderLearningType.caption, color = secondary)
                }
                Text(
                    row.summaryLine,
                    style = JerreaderLearningType.caption,
                    color = secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        StoreShelf()
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TodayOutlineButton("继续读", { onContinue(row) }, Modifier.testTag("today-continue-${book.id}"))
            TodayOutlineButton("练这本", { onPractice(row) }, Modifier.testTag("today-practice-${book.id}"), enabled = row.canPractice)
        }
    }
}

/** An outlined capsule: 继续读, 练这本. Disabled it is 40%. */
@Composable
private fun TodayOutlineButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val accent = jerreaderPalette.accent
    Box(
        modifier
            .alpha(if (enabled) 1f else 0.4f)
            .border(1.dp, accent.copy(alpha = 0.55f), CircleShape)
            .clip(CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .heightIn(min = 34.dp)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            style = JerreaderLearningType.footnote.copy(fontWeight = FontWeight.SemiBold),
            color = accent,
            maxLines = 1
        )
    }
}

// MARK: 最近收下

@Composable
private fun TodayRecentSection(
    overview: LearningOverview,
    onOpenWord: (String) -> Unit,
    onCollect: (LearningWordTag) -> Unit
) {
    val secondary = jerreaderPalette.store.text
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("新收 ${overview.newlyCollectedCount}", Modifier.align(Alignment.CenterVertically).testTag("today-new-count"),
                    style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold))
                if (overview.newTags.isEmpty()) {
                    Text("上次复习之后收下的词会出现在这里。", style = JerreaderLearningType.footnote, color = secondary)
                } else {
                    overview.newTags.forEach { tag ->
                        TodayTag(tag.text, plus = false, description = null) { onOpenWord(tag.lookupKey) }
                    }
                }
            }
            if (overview.repeatedCount > 0) {
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(jerreaderPalette.line))
                Text(
                    "查过多次、还没收 ${overview.repeatedCount}",
                    modifier = Modifier.testTag("today-repeated-count"),
                    style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold)
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    overview.repeatedTags.forEach { tag ->
                        TodayTag(tag.text, plus = true, description = "收下 ${tag.text}") { onCollect(tag) }
                    }
                }
            }
        }
    }
}

/** A word as a small tag; [plus] marks one a tap collects. */
@Composable
private fun TodayTag(text: String, plus: Boolean, description: String?, onClick: () -> Unit) {
    val accent = jerreaderPalette.accent
    Row(
        Modifier
            .heightIn(min = 32.dp)
            .background(accent.copy(alpha = 0.10f), CircleShape)
            .clip(CircleShape)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text,
            style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (plus) {
            Text("＋", style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.Bold), color = accent)
        }
    }
}

// MARK: 词句本

/** `词句本 213 · 已掌握 41 ›` */
@Composable
private fun TodayNotebookRow(overview: LearningOverview, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(JerreaderRadius.card)
    Row(
        Modifier
            .fillMaxWidth()
            .jerreaderPaperCard(shape)
            .clip(shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onOpen
            )
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp)
            .testTag("today-notebook-row"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            "词句本 ${overview.notebookTotal} · 已掌握 ${overview.knownWordCount}",
            modifier = Modifier.weight(1f),
            style = JerreaderLearningType.body.copy(fontWeight = FontWeight.SemiBold)
        )
        JerreaderGlyph(JerreaderIcon.CHEVRON_FORWARD, MaterialTheme.colorScheme.plainTertiary, Modifier.size(13.dp))
    }
}

// MARK: 空状态

@Composable
private fun TodayGuideCard(onGoLibrary: () -> Unit, onGuide: () -> Unit) {
    LearningCard {
        Text(
            "点译后可从翻译缓存出题。收藏词句后，在这里复习。",
            modifier = Modifier.testTag("today-empty-guide"),
            style = JerreaderLearningType.body
        )
        LearningButton(
            onClick = onGoLibrary,
            modifier = Modifier.testTag("today-go-library"),
            kind = LearningButtonKind.FILLED,
            fullWidth = true
        ) { Text("去书架") }
        androidx.compose.material3.TextButton(onClick = onGuide, modifier = Modifier.testTag("today-learning-guide")) {
            Text("学习怎么用", style = JerreaderLearningType.footnote)
        }
    }
}

@Composable
private fun TodayResumeRow(group: com.jerreader.android.data.OpenQuiz, open: () -> Unit) {
    val doing = group.status == "doing"
    val title = when {
        group.scopeJson == com.jerreader.android.learning.DemoLearningSeed.DEMO_SCOPE_JSON -> "演示题组"
        runCatching { org.json.JSONObject(group.scopeJson).optString("source") }.getOrNull() == "favorites" -> "收藏题组"
        else -> "翻译缓存题组"
    }
    val position = minOf(group.questionCount, group.answered + if (group.feedback) 0 else 1)
    val detail = if (doing) "第 $position/${group.questionCount} 题 · 已答 ${group.answered} 题"
        else "共 ${group.questionCount} 题 · 离线可做"
    TodayQuizRow(title, detail, if (doing) "继续答题" else "开始已备题", "today-ai-quiz-start", open)
}
