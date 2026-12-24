package com.jerreader.shared.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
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
import com.jerreader.shared.learning.ReadingCompanionMode
import com.jerreader.shared.translation.AIReadingLensMode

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
 * With [companionMode] a second row chooses 按小说读 or 按非虚构读.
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
    onAnswered: () -> Unit = {},
    companionMode: ReadingCompanionMode? = null,
    onSelectCompanionMode: (ReadingCompanionMode) -> Unit = {}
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
            if (companionMode != null) {
                CompanionModePicker(
                    mode = companionMode,
                    onModeChange = onSelectCompanionMode,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
                )
            }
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

/** 按小说读／按非虚构读, kept per book; it shapes the question. */
@Composable
private fun CompanionModePicker(
    mode: ReadingCompanionMode,
    onModeChange: (ReadingCompanionMode) -> Unit,
    modifier: Modifier = Modifier
) {
    JerreaderPillPicker(
        options = ReadingCompanionMode.entries.map { JerreaderPillOption(it, "按${it.title}读") },
        selected = mode,
        onSelect = onModeChange,
        modifier = modifier.testTag("ai_reading_companion_mode")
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
