package com.jerreader.shared.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.learning.ChapterClosurePlan
import com.jerreader.shared.learning.ChapterClosurePrompt
import com.jerreader.shared.learning.ContinuationRecapPlan
import com.jerreader.shared.learning.ReadingCompanionMode
import com.jerreader.shared.learning.ReadingConfusionMap
import com.jerreader.shared.translation.AIReadingLensMode

/** The inner padding of every companion card, as iOS `jerreaderPaperCard(padding: 18)`. */
private val CompanionCardPadding = 18.dp

/**
 * Android counterpart of the iOS 2.0 ReaderCompanionSheet: the 伴读 mode as
 * pills, a recap of where the reader was, the confusion map for this book and
 * the 90-second chapter loop, the last three rising in one after another.
 * Words have no saved locator, so "back to the text" runs a book search.
 */
@Composable
fun ReaderCompanionPanel(
    mode: ReadingCompanionMode,
    recap: ContinuationRecapPlan,
    confusion: ReadingConfusionMap,
    closureChapterTitle: String,
    onModeChange: (ReadingCompanionMode) -> Unit,
    onSearchTerm: (String) -> Unit,
    onStartClosure: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    CompanionSheet(
        title = "${mode.title}伴读",
        actionTitle = "继续阅读",
        onAction = onDismiss,
        modifier = modifier.testTag("reader_companion_panel")
    ) {
        CompanionModePicker(mode = mode, onModeChange = onModeChange)
        CompanionRecapCard(recap = recap, modifier = Modifier.jerreaderReveal(order = 0))
        ReadingConfusionMapCard(
            confusion = confusion,
            onSearchTerm = onSearchTerm,
            modifier = Modifier.jerreaderReveal(order = 1)
        )
        JerreaderPrimaryButton(
            text = "90 秒章节闭环 · $closureChapterTitle",
            onClick = onStartClosure,
            modifier = Modifier.jerreaderReveal(order = 2).testTag("start_chapter_closure"),
            icon = JerreaderIcon.TIMER
        )
    }
}

/** Where the reader was: a title over bullets that each start with an accent arrow. */
@Composable
private fun CompanionRecapCard(recap: ContinuationRecapPlan, modifier: Modifier = Modifier) {
    val accent = jerreaderPalette.accent
    Column(
        modifier = modifier
            .fillMaxWidth()
            .jerreaderPaperCard()
            .padding(CompanionCardPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(recap.title, style = MaterialTheme.typography.titleLarge)
        recap.bullets.forEach { bullet ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RecapBulletGlyph(tint = accent, modifier = Modifier.padding(top = 1.dp))
                Text(bullet, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/**
 * The iOS bullet `arrow.forward.circle`, which the drawn icon set lacks: a
 * ring around a forward arrow, sized to the subheadline's first line.
 */
@Composable
private fun RecapBulletGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(16.dp)) {
        val stroke = 1.25.dp.toPx()
        val extent = size.minDimension
        drawCircle(tint, radius = (extent - stroke) / 2f, style = Stroke(stroke))
        val half = extent * 0.21f
        val head = extent * 0.16f
        val tip = Offset(center.x + half, center.y)
        drawLine(tint, Offset(center.x - half, center.y), tip, stroke, StrokeCap.Round)
        drawLine(tint, tip, Offset(tip.x - head, tip.y - head), stroke, StrokeCap.Round)
        drawLine(tint, tip, Offset(tip.x - head, tip.y + head), stroke, StrokeCap.Round)
    }
}

/**
 * The confusion map, shared by the reader panel and the learning page. With
 * [showBookTitle] each item names its book, for the page that lists them all.
 */
@Composable
fun ReadingConfusionMapCard(
    confusion: ReadingConfusionMap,
    onSearchTerm: ((String) -> Unit)? = null,
    showBookTitle: Boolean = false,
    modifier: Modifier = Modifier
) {
    // The iOS 2.0 card: an 18dp paper card whose parts are all 10dp apart. It
    // sets its own ink, as the learning page puts it on no Surface.
    val colors = jerreaderPalette
    val type = MaterialTheme.typography
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .jerreaderPaperCard()
                .padding(CompanionCardPadding)
                .testTag("reading_confusion_map"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                JerreaderGlyph(JerreaderIcon.SPARKLES, colors.accent, Modifier.size(16.dp))
                Text("困惑地图", style = type.titleLarge)
            }
            Text(confusion.summary, style = type.bodyMedium, color = colors.secondaryText)
            confusion.items.forEach { item ->
                JerreaderDivider(Modifier.padding(vertical = 2.dp), color = colors.line)
                // SwiftUI puts its 8pt spacing on both sides of the 8pt minimum spacer.
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Text(
                        item.displayTerm,
                        modifier = Modifier.weight(1f).alignByBaseline(),
                        style = type.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        item.kind.title,
                        modifier = Modifier
                            .alignByBaseline()
                            .background(colors.accentFill, CircleShape)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        style = type.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accent
                    )
                }
                Text(
                    if (showBookTitle && item.sourceBookTitle.isNotBlank()) {
                        "《${item.sourceBookTitle}》 · ${item.reason}"
                    } else {
                        item.reason
                    },
                    style = type.labelMedium,
                    color = colors.secondaryText
                )
                if (item.sentenceContext.isNotBlank()) {
                    // The original sentence, set off like a quotation.
                    Text(
                        item.sentenceContext,
                        modifier = Modifier
                            .quotationBar(colors.accent.copy(alpha = 0.35f))
                            .padding(start = 10.dp),
                        style = type.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (onSearchTerm != null) {
                    JerreaderTintedButton(
                        text = "在书中查找",
                        onClick = { onSearchTerm(item.displayTerm) },
                        icon = JerreaderIcon.SEARCH,
                        height = 34.dp
                    )
                }
            }
            Text(
                "只根据重复查词、真实原句和复习结果生成，不调用网络。",
                modifier = Modifier.padding(top = 2.dp),
                style = type.labelSmall,
                color = colors.secondaryText
            )
        }
    }
}

/** A 2dp rounded bar down the leading edge, as the iOS quotation capsule. */
private fun Modifier.quotationBar(color: Color): Modifier = this.drawBehind {
    val width = 2.dp.toPx()
    drawRoundRect(color, size = Size(width, size.height), cornerRadius = CornerRadius(width / 2f))
}

/** Android counterpart of the iOS 2.0 ReaderChapterClosureSheet. */
@Composable
fun ReaderChapterClosurePanel(
    plan: ChapterClosurePlan,
    onSearchTerm: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    CompanionSheet(
        title = "${plan.estimatedSeconds} 秒章节闭环",
        actionTitle = "完成",
        onAction = onDismiss,
        modifier = modifier.testTag("reader_chapter_closure_panel"),
        spacing = 14.dp
    ) {
        Text(
            "${plan.chapterTitle} · 每步 30 秒，先回想，再回到原文验证。",
            style = MaterialTheme.typography.bodyMedium,
            color = jerreaderPalette.secondaryText
        )
        plan.prompts.forEachIndexed { index, prompt ->
            ClosurePromptCard(
                step = index + 1,
                prompt = prompt,
                onSearchTerm = onSearchTerm,
                modifier = Modifier.jerreaderReveal(order = index)
            )
        }
    }
}

/** One step of the loop: its number on an accent disc, the prompt, and a search back into the book. */
@Composable
private fun ClosurePromptCard(
    step: Int,
    prompt: ChapterClosurePrompt,
    onSearchTerm: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = jerreaderPalette
    Column(
        modifier = modifier
            .fillMaxWidth()
            .jerreaderPaperCard()
            .padding(CompanionCardPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // The step number: a 24dp accent disc on the title's baseline, silent to TalkBack.
            Text(
                "$step",
                modifier = Modifier
                    .alignByBaseline()
                    .sizeIn(minWidth = 24.dp, minHeight = 24.dp)
                    .background(colors.accentFill, CircleShape)
                    .wrapContentSize()
                    .clearAndSetSemantics { },
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                color = colors.accent
            )
            Text(
                prompt.title,
                modifier = Modifier.alignByBaseline(),
                style = MaterialTheme.typography.titleMedium,
                color = colors.accent
            )
        }
        Text(prompt.prompt, style = MaterialTheme.typography.bodyLarge)
        prompt.searchTerm?.let { term ->
            JerreaderTintedButton(
                text = "在书中查找“$term”",
                onClick = { onSearchTerm(term) },
                modifier = Modifier.padding(top = 2.dp),
                icon = JerreaderIcon.SEARCH,
                height = 36.dp
            )
        }
    }
}

/**
 * iOS `contextExplanationState` of the AI 阅读透镜 sheet. [id] is the request,
 * as iOS's `explanationPhaseIdentity`: each request fades in on its own.
 */
sealed interface AIReadingLensSheetState {
    val id: Long
    /** The lens asked; null when no request could be made, as iOS `failure(request: nil)`. */
    val mode: AIReadingLensMode?

    data class Loading(override val id: Long, override val mode: AIReadingLensMode, val focusedText: String) :
        AIReadingLensSheetState

    data class Success(
        override val id: Long,
        override val mode: AIReadingLensMode,
        val focusedText: String,
        val explanation: String,
        /** iOS `readingLensBasis`: 依据：当前选区 · … · 防剧透. */
        val basis: String
    ) : AIReadingLensSheetState

    data class Failure(
        override val id: Long,
        override val mode: AIReadingLensMode?,
        val message: String,
        val canRetry: Boolean
    ) : AIReadingLensSheetState
}

private val AIReadingLensSheetState.phaseKey: String
    get() = when (this) {
        is AIReadingLensSheetState.Loading -> "loading-$id"
        is AIReadingLensSheetState.Success -> "success-$id"
        is AIReadingLensSheetState.Failure -> "failure-$id"
    }

/**
 * iOS `ReaderContextExplanationSheet` as AI 解读 (2.5.0; AI 阅读透镜 before),
 * opened from the translation card's 更多: the inline title with
 * 完成, the lens capsules over a hairline, then the request's loading card,
 * answer or failure card, each fading in with a slight scale from the top.
 * [saveGrammarNote] is the 保存到语法知识库 button, shown for 日语语法 only;
 * [onAnswered] is the success haptic of iOS `sensoryFeedback(.success)`.
 */
@Composable
fun AIReadingLensSheet(
    state: AIReadingLensSheetState,
    onSelectMode: (AIReadingLensMode) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    saveGrammarNote: (@Composable (AIReadingLensSheetState.Success) -> Unit)? = null,
    onAnswered: () -> Unit = {}
) {
    val colors = jerreaderPalette
    val phase = state.phaseKey
    val answered by rememberUpdatedState(onAnswered)
    var lastPhase by remember { mutableStateOf(phase) }
    LaunchedEffect(phase) {
        if (phase != lastPhase && state is AIReadingLensSheetState.Success) answered()
        lastPhase = phase
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            // iOS opens the sheet at its medium detent.
            .fillMaxHeight(LensSheetHeightFraction)
            .jerreaderCanvasBackground()
            .testTag("ai_reading_lens_sheet")
    ) {
        CompanionSheetBar(
            title = if (state.mode == null) "AI 句子结构分析" else "AI 解读",
            actionTitle = "完成",
            onAction = onDismiss
        )
        state.mode?.let { active ->
            LensSelector(active = active, onSelect = onSelectMode)
            JerreaderDivider(color = colors.line)
        }
        AnimatedContent(
            targetState = state,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentKey = { it.phaseKey },
            transitionSpec = {
                (fadeIn(readerTransitionSpec()) +
                    scaleIn(readerTransitionSpec(), initialScale = 0.985f, transformOrigin = TransformOrigin(0.5f, 0f))) togetherWith
                    (fadeOut(readerTransitionSpec()) +
                        scaleOut(readerTransitionSpec(), targetScale = 0.985f, transformOrigin = TransformOrigin(0.5f, 0f)))
            },
            label = "aiReadingLens"
        ) { shown ->
            when (shown) {
                is AIReadingLensSheetState.Loading -> LensLoading(shown)
                is AIReadingLensSheetState.Success -> LensAnswer(shown, saveGrammarNote)
                is AIReadingLensSheetState.Failure -> LensFailure(shown, onRetry)
            }
        }
    }
}

/** How much of the window the sheet takes, as iOS's medium detent. */
private const val LensSheetHeightFraction = 0.62f

/** iOS `lensSelector`: switching lens asks the same passage another question. */
@Composable
private fun LensSelector(active: AIReadingLensMode, onSelect: (AIReadingLensMode) -> Unit) {
    val colors = jerreaderPalette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AIReadingLensMode.entries.forEach { mode ->
            val isActive = mode == active
            val source = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .testTag("ai_reading_lens_${mode.storageId}")
                    .jerreaderPressScale(source)
                    .heightIn(min = 36.dp)
                    .background(if (isActive) colors.accent else colors.paper, CircleShape)
                    .then(if (isActive) Modifier else Modifier.border(0.75.dp, colors.line, CircleShape))
                    .clip(CircleShape)
                    .clickable(interactionSource = source, indication = null, role = Role.Button) {
                        if (!isActive) onSelect(mode)
                    }
                    .semantics { selected = isActive }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    mode.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isActive) colors.onAccent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                    maxLines = 1
                )
            }
        }
    }
}

/** Centres [content] in the space left, and scrolls it when the sheet is too short. */
@Composable
private fun LensCentered(content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            content = content
        )
    }
}

/** iOS `explanationLoading`: the breathing sparkles over 正在生成“…”…. */
@Composable
private fun LensLoading(state: AIReadingLensSheetState.Loading) {
    val colors = jerreaderPalette
    LensCentered {
        Column(
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 616.dp)
                .fillMaxWidth()
                .jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card), raised = true)
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            ReaderChromeLoadingGlyph(JerreaderIcon.SPARKLES, 72.dp)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "正在生成“${state.mode.title}”…",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center
                )
                Text(
                    "只依据选中文字和有限前后文，不剧透",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.secondaryText,
                    textAlign = TextAlign.Center
                )
            }
            LensFocusedText(state.focusedText)
        }
    }
}

/** iOS `explanationResult`: the passage, the answer card and the privacy pill. */
@Composable
private fun LensAnswer(
    state: AIReadingLensSheetState.Success,
    saveGrammarNote: (@Composable (AIReadingLensSheetState.Success) -> Unit)?
) {
    val colors = jerreaderPalette
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            LensFocusedText(state.focusedText)
            // Only grammar answers belong in the grammar notebook.
            if (state.mode == AIReadingLensMode.GRAMMAR) saveGrammarNote?.invoke(state)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .jerreaderReveal(order = 1)
                    .jerreaderPaperCard()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .background(colors.accent, RoundedCornerShape(JerreaderRadius.small)),
                        contentAlignment = Alignment.Center
                    ) {
                        JerreaderGlyph(JerreaderIcon.SPARKLES, colors.onAccent, Modifier.size(18.dp))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(state.mode.title, style = MaterialTheme.typography.titleMedium)
                        Text(state.mode.detail, style = MaterialTheme.typography.labelSmall, color = colors.secondaryText)
                    }
                }
                Text(state.basis, style = MaterialTheme.typography.labelSmall, color = colors.secondaryText)
                SelectionContainer {
                    Text(
                        remember(state.explanation) { readerAnswerDisplay(state.explanation) },
                        modifier = Modifier.fillMaxWidth(),
                        // iOS body with lineSpacing(6).
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.5.sp)
                    )
                }
            }
            // iOS `JerreaderStatusPill(title:systemImage: "lock.shield")`.
            Row(
                modifier = Modifier
                    .heightIn(min = 30.dp)
                    .background(colors.accent.copy(alpha = 0.10f), CircleShape)
                    .border(0.75.dp, colors.accent.copy(alpha = 0.14f), CircleShape)
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                JerreaderGlyph(JerreaderIcon.SHIELD, colors.accent, Modifier.size(12.dp))
                Text(
                    "只发送所选文字与有限前后文",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent
                )
            }
        }
    }
}

/** iOS `explanationFailure`: the warning tile, why, and 重新生成 when asking again can help. */
@Composable
private fun LensFailure(state: AIReadingLensSheetState.Failure, onRetry: () -> Unit) {
    val colors = jerreaderPalette
    LensCentered {
        Column(
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.hero), raised = true)
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .background(colors.vermilion.copy(alpha = 0.12f), RoundedCornerShape(JerreaderRadius.card)),
                contentAlignment = Alignment.Center
            ) {
                JerreaderGlyph(JerreaderIcon.WARNING, colors.vermilion, Modifier.size(32.dp))
            }
            Text(
                if (state.mode == null) "暂时无法完成语法分析" else "AI 解读暂不可用",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                state.message,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.secondaryText,
                textAlign = TextAlign.Center
            )
            if (state.mode != null && state.canRetry) {
                JerreaderPrimaryButton(
                    text = "重新生成",
                    onClick = onRetry,
                    icon = JerreaderIcon.ARROW_CLOCKWISE,
                    height = 44.dp,
                    fullWidth = false
                )
            }
        }
    }
}

/** iOS `focusedText`: the passage behind an opening quote, at most five lines. */
@Composable
private fun LensFocusedText(text: String) {
    val colors = jerreaderPalette
    val shape = RoundedCornerShape(15.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.accentFill.copy(alpha = colors.accentFill.alpha * 0.58f), shape)
            .border(0.75.dp, colors.accent.copy(alpha = 0.12f), shape)
            .padding(15.dp)
            .clearAndSetSemantics { contentDescription = "所选原文：$text" },
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.Top
    ) {
        JerreaderGlyph(JerreaderIcon.QUOTE_OPENING, colors.accent, Modifier.padding(top = 2.dp).size(12.dp))
        Text(
            text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.secondaryText,
            maxLines = 5,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 小说伴读 and 非虚构伴读 as 2.0 pills, which tick their own selection haptic. */
@Composable
private fun CompanionModePicker(
    mode: ReadingCompanionMode,
    onModeChange: (ReadingCompanionMode) -> Unit,
    modifier: Modifier = Modifier
) {
    JerreaderPillPicker(
        options = ReadingCompanionMode.entries.map { JerreaderPillOption(it, "${it.title}伴读") },
        selected = mode,
        onSelect = onModeChange,
        modifier = modifier
    )
}

/**
 * The frame of a companion sheet, as the iOS NavigationStack sheets: an
 * inline title with its action, then the content scrolling on the canvas with
 * 20dp margins, no wider than 720dp.
 */
@Composable
internal fun CompanionSheet(
    title: String,
    actionTitle: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    actionCancels: Boolean = false,
    spacing: Dp = JerreaderSpacing.md,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 720.dp)
            .jerreaderCanvasBackground()
    ) {
        CompanionSheetBar(title = title, actionTitle = actionTitle, onAction = onAction, actionCancels = actionCancels)
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .padding(JerreaderSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(spacing),
                content = content
            )
        }
    }
}

/**
 * The inline bar: the centred title, a confirming action at the end in
 * semibold accent, or a cancelling one at the start in regular weight, as
 * SwiftUI places `confirmationAction` and `cancellationAction`.
 */
@Composable
private fun CompanionSheetBar(
    title: String,
    actionTitle: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    actionCancels: Boolean = false
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = JerreaderSpacing.xs)
    ) {
        Text(
            title,
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = 200.dp)
                .semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Box(
            modifier = Modifier
                .align(if (actionCancels) Alignment.CenterStart else Alignment.CenterEnd)
                .heightIn(min = 44.dp)
                .clickable(role = Role.Button, onClick = onAction)
                .padding(horizontal = JerreaderSpacing.xs),
            contentAlignment = Alignment.Center
        ) {
            Text(
                actionTitle,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (actionCancels) FontWeight.Normal else FontWeight.SemiBold,
                color = jerreaderPalette.accent,
                maxLines = 1
            )
        }
    }
}
