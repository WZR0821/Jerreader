package com.jerreader.shared.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.VocabularyCandidatePolicy
import com.jerreader.shared.translation.ReaderCrossPageTranslationResolver
import com.jerreader.shared.translation.ReaderTextNormalizer
import com.jerreader.shared.translation.TranslationResult

sealed interface TranslationCardState {
    val sourceText: String

    data class Loading(override val sourceText: String) : TranslationCardState

    data class Success(
        override val sourceText: String,
        val result: TranslationResult,
        /**
         * True while the translation is still being written (2.1.0): the text
         * so far shows, but nothing may save, copy or star it yet, and the AI
         * actions wait for the whole translation.
         */
        val isStreaming: Boolean = false,
        /**
         * The text around the sentence that went with the translation request
         * (2.1.0); the AI actions send the same, as iOS sends its request's
         * context text.
         */
        val context: String? = null
    ) : TranslationCardState

    data class Failure(
        override val sourceText: String,
        val message: String,
        /**
         * False when asking again cannot help, such as a ChatGPT plan out of
         * quota or refused: 重新翻译 is greyed out, as on iOS.
         */
        val canRetry: Boolean = true
    ) : TranslationCardState
}

/**
 * A vocabulary entry only makes sense for a single word (2.2.2 §6.5): the
 * shared rule [VocabularyCandidatePolicy.term], which iOS
 * `ReaderVocabularyCandidate.term` also follows (shared/parity/word_eligibility.json),
 * in the language [VocabularyCandidatePolicy.judgedLanguage] picks from the
 * card's [language] and the text's script.
 */
fun String.isSingleWord(language: LanguageCode? = null): Boolean =
    VocabularyCandidatePolicy.term(this, VocabularyCandidatePolicy.judgedLanguage(this, language)) != null

/**
 * One entry of the card's 更多翻译操作 menu (2.2.3): a line that only says
 * something, or an action. A caller adds its own with [TranslationCard]'s
 * `subjectMenuEntries` (a comic card's 改字, 这不是字…).
 */
sealed interface TranslationMenuEntry {
    /**
     * A line that says something and does nothing (a comic's 只读到部分),
     * cut at [maxLines]; [spokenText] is what TalkBack reads instead, when
     * the line does not read well aloud.
     */
    data class Note(val text: String, val maxLines: Int = 1, val spokenText: String? = null) : TranslationMenuEntry

    /**
     * [checked] makes it a toggle (日语注音), drawn as an iOS menu Toggle: no
     * icon of its own, a check while it is on. [destructive] shows it in
     * vermilion (这不是字). [identifier] is the entry's test tag, the same
     * as its iOS accessibility identifier (2.5.0: AI 解读, 划线与笔记).
     */
    class Action(
        val title: String,
        val icon: JerreaderIcon?,
        val enabled: Boolean = true,
        val checked: Boolean? = null,
        val destructive: Boolean = false,
        val identifier: String? = null,
        val run: () -> Unit
    ) : TranslationMenuEntry
}

/** The entries between two dividers of the menu, under an optional [heading]. */
private class TranslationMenuGroup(val entries: List<TranslationMenuEntry>, val heading: String? = null)

/** iOS `ReaderTranslationOverlay`: 88 since 2.2.3, with no action row under the text. */
private val CardMinimumHeight = 88.dp

/** The text under a failure or an empty translation, pointing at 更多 (2.2.3). */
private const val RetryHint = "可在左上角“更多”里重新翻译。"

/**
 * The floating translation (2.2.3), as iOS `ReaderTranslationOverlay`: a
 * 44dp header with 更多 on the left, a one-line caption in the middle (2.5.0:
 * the direction, who translated, a word's 第 N 次查, a comic's reading) under
 * a grabber, and 关闭 on the right, then only the translation. What can be
 * done — 收藏, 朗读, AI 解读, 划线与笔记, 加入生词本, 重新翻译… — is in the
 * 更多 menu; AI 解读 opens its own sheet, as iOS
 * `ReaderContextExplanationSheet`, and what a comic opens from there
 * (让 AI 看图) shows under the translation. The source sentence is already
 * highlighted on the page, so the card does not repeat it. Like iOS's card,
 * it has no status line: its notices are the reader's toasts and alerts.
 *
 * The caller draws the paper, border and shadow around it. Nothing in here
 * animates its size, because the reader places the card from its measured
 * frame: a new phase only fades its body in. There is no success haptic either;
 * the tap translation controllers already play one when a result lands.
 *
 * [requestSourceLanguage] and [requestTargetLanguage] name the direction while
 * a translation loads (null source: 自动识别); a result names its own.
 */
@Composable
fun TranslationCard(
    state: TranslationCardState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onCopy: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onFavorite: ((TranslationResult) -> Unit)? = null,
    /**
     * 更多 › AI 解读 (2.5.0): the explanation sheet on 读懂这段, whose lens row
     * switches to 语境词义, 省略与指代 and 日语语法 (iOS
     * `requestContextExplanation(lensMode: .comprehension)`).
     */
    onLens: ((TranslationResult) -> Unit)? = null,
    /**
     * 更多 › 划线与笔记 (2.5.0, 划线 and 添加笔记 in one): the note editor,
     * where the colour and the note are chosen. The caller passes it only for
     * a selection a note can be kept on (iOS `canAnnotateCurrentSelection`).
     */
    onAnnotate: ((String) -> Unit)? = null,
    onExpandCrossPage: (() -> Unit)? = null,
    onAddToVocabulary: (() -> Unit)? = null,
    isExpandingCrossPage: Boolean = false,
    /**
     * False for a passage 扩展跨页句段 already completed; 更多 then leaves the
     * entry out, as iOS `offersCrossPageExpansion`.
     */
    canExpandCrossPage: Boolean = true,
    /**
     * The 5 seconds after 重新翻译 during which iOS greys it out
     * (`isTranslationRetryCoolingDown`) instead of saying anything.
     */
    isRetryCoolingDown: Boolean = false,
    onDrag: ((Float, Float) -> Unit)? = null,
    onDraggingChange: ((Boolean) -> Unit)? = null,
    translationContent: (@Composable (TranslationCardState.Success) -> Unit)? = null,
    japaneseFuriganaEnabled: Boolean = false,
    onToggleFurigana: (() -> Unit)? = null,
    requestSourceLanguage: LanguageCode? = null,
    requestTargetLanguage: LanguageCode? = null,
    loadingDetail: String = "正在安全请求所选 AI 服务",
    /** The line over [loadingDetail]; a comic sound effect says 正在查询词典… (2.2.2 §6.5), as on iOS. */
    loadingTitle: String = "正在翻译…",
    /** 「第 N 次查 · 上次 MM-dd」 of one word (2.1.0 §8); the caption shows its 第 N 次查 (2.5.0). */
    lookupHint: String? = null,
    /**
     * The caption's first part in place of the direction (拟声词 · 词典 on a
     * comic sound-effect card); such a card names no translator.
     */
    directionOverride: String? = null,
    /** What a comic read off the page, in the caption as 原文：… (2.5.0; it was 更多's first line). */
    captionSubject: String? = null,
    /** The card's own group of 更多, first (a comic's 改字, 让 AI 看图, 这不是字…). */
    subjectMenuEntries: List<TranslationMenuEntry> = emptyList(),
    /** What was opened from 更多 that belongs under the translation in every phase (a comic's 让 AI 看图). */
    belowTranslation: (@Composable () -> Unit)? = null,
    /** Persisted favourite state (matches iOS); null falls back to local state. */
    isFavorited: Boolean? = null,
    /** Whether the source sentence is being read aloud (matches iOS). */
    isSpeaking: Boolean = false,
    /** 朗读当前句段 / 停止朗读 (matches iOS). */
    onToggleSpeak: (() -> Unit)? = null,
    /** Whether the current selection already has an annotation/highlight: 划线与笔记 then shows a pencil (iOS `pencil.line`). */
    hasExistingAnnotation: Boolean = false,
    /** Vocabulary addition in-flight/saved state (matches iOS). */
    isAddingToVocabulary: Boolean = false,
    isInVocabulary: Boolean = false,
    /** Allows switching source language from the card menu after a failure (matches iOS changeTranslationSource). */
    onChangeSourceLanguage: ((LanguageCode?) -> Unit)? = null,
    /**
     * 更多 › 查词典 (2.5.0, as iOS): the contextual lookup sheet on the card's
     * text. Offered on a one-word card, or on any card with
     * [offersLookUpForAnyText] (a comic's); never on a sentence's.
     */
    onLookUpWord: (() -> Unit)? = null,
    offersLookUpForAnyText: Boolean = false,
    /**
     * The context the request was sent with, for deciding on 扩展跨页句段
     * while the translation loads or after it failed (a result carries its
     * own), as iOS.
     */
    requestContext: String? = null,
    /**
     * Where the caller knows by layout whether the passage sits on its page's
     * first or last line (a recognised PDF page): that decides 扩展跨页句段
     * instead of the text. Null: judged from the text and its context.
     */
    pageEdgeOverride: Boolean? = null
) {
    val success = state as? TranslationCardState.Success
    // A translation still being written cannot be starred, copied or asked
    // about yet; it gets those once the whole text is in.
    val finished = success?.takeUnless { it.isStreaming }
    var localFavorited by remember(state.sourceText, success?.result?.translatedText) {
        mutableStateOf(false)
    }
    val favorited = isFavorited ?: localFavorited
    val favorite: (() -> Unit)? = if (finished != null && onFavorite != null) {
        {
            val willBeFavorite = !favorited
            onFavorite(finished.result)
            if (isFavorited == null) localFavorited = willBeFavorite
        }
    } else {
        null
    }
    val activeSourceLanguage = success?.result?.sourceLanguage ?: requestSourceLanguage
    // 扩展跨页句段 only for a sentence a page edge seems to cut (2.5.0), as
    // iOS `offersCrossPageExpansion`; worked out once per passage, never for
    // a single word.
    val passageContext = success?.context ?: requestContext
    val touchesPageEdge = remember(state.sourceText, passageContext, activeSourceLanguage, pageEdgeOverride) {
        // A short fragment such as 「彼はそう言って」 is not a word: the
        // resolver's own rule, the same as iOS.
        !ReaderCrossPageTranslationResolver.isSingleWord(state.sourceText, activeSourceLanguage) && (
            pageEdgeOverride
                ?: ReaderCrossPageTranslationResolver.touchesPageEdge(state.sourceText, passageContext, activeSourceLanguage)
            )
    }
    val caption = captionParts(
        state = state,
        requestSource = requestSourceLanguage,
        requestTarget = requestTargetLanguage,
        directionOverride = directionOverride,
        subject = captionSubject,
        lookupHint = lookupHint
    )
    val menuGroups = translationMenuGroups(
        state = state,
        subjectEntries = subjectMenuEntries,
        favorited = favorited,
        favorite = favorite,
        onCopy = onCopy,
        isSpeaking = isSpeaking,
        onToggleSpeak = onToggleSpeak,
        onLens = onLens,
        hasExistingAnnotation = hasExistingAnnotation,
        onAnnotate = onAnnotate,
        onLookUpWord = onLookUpWord?.takeIf {
            offersLookUpForAnyText || state.sourceText.isSingleWord(activeSourceLanguage)
        },
        onAddToVocabulary = onAddToVocabulary,
        isAddingToVocabulary = isAddingToVocabulary,
        isInVocabulary = isInVocabulary,
        onExpandCrossPage = onExpandCrossPage,
        isExpandingCrossPage = isExpandingCrossPage,
        offersCrossPageExpansion = isExpandingCrossPage || (canExpandCrossPage && touchesPageEdge),
        isRetryCoolingDown = isRetryCoolingDown,
        japaneseFuriganaEnabled = japaneseFuriganaEnabled,
        onToggleFurigana = onToggleFurigana,
        onChangeSourceLanguage = onChangeSourceLanguage,
        activeSourceLanguage = activeSourceLanguage,
        onOpenSettings = onOpenSettings,
        onRetry = onRetry
    )

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val boundedHeight = constraints.hasBoundedHeight
        Column(modifier = Modifier.fillMaxWidth().heightIn(min = CardMinimumHeight)) {
            TranslationCardHeader(
                menuGroups = menuGroups,
                caption = caption,
                onDismiss = onDismiss,
                onDrag = onDrag,
                onDraggingChange = onDraggingChange
            )
            TranslationCardBody(
                state = state,
                loadingDetail = loadingDetail,
                loadingTitle = loadingTitle,
                translationContent = translationContent,
                belowTranslation = belowTranslation,
                // The header keeps its 44dp; the body scrolls in what is
                // left, so a long card fills its maximum.
                modifier = if (boundedHeight) Modifier.weight(1f, fill = false) else Modifier
            )
        }
    }
}

/**
 * 更多 on the left and 关闭 on the right over a drag zone that fills the
 * header, the caption between them (2.5.0) and the grabber at the top
 * centre. The buttons take their taps; a touch anywhere else in the header,
 * the caption included, reaches the drag zone, so the targets cannot overlap
 * however narrow the card is ([TranslationCardHeaderMetrics]).
 */
@Composable
private fun TranslationCardHeader(
    menuGroups: List<TranslationMenuGroup>,
    caption: List<CaptionPart>,
    onDismiss: () -> Unit,
    onDrag: ((Float, Float) -> Unit)?,
    onDraggingChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val metrics = TranslationCardHeaderMetrics
    val palette = jerreaderPalette
    val dragHandler by rememberUpdatedState(onDrag)
    val draggingHandler by rememberUpdatedState(onDraggingChange)
    var menuExpanded by remember { mutableStateOf(false) }
    Box(modifier = modifier.fillMaxWidth().height(metrics.height)) {
        if (onDrag != null) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .pointerInput(Unit) {
                        try {
                            detectDragGestures(
                                onDragStart = { draggingHandler?.invoke(true) },
                                onDragEnd = { draggingHandler?.invoke(false) },
                                onDragCancel = { draggingHandler?.invoke(false) }
                            ) { change, amount ->
                                change.consume()
                                dragHandler?.invoke(amount.x, amount.y)
                            }
                        } finally {
                            // Leaving mid-drag must not keep the shadow off.
                            draggingHandler?.invoke(false)
                        }
                    }
                    .semantics { contentDescription = "移动翻译浮窗" }
            )
            // The 36×5 grabber that shows the card can be moved, at the top
            // since the caption took the middle (2.5.0).
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = metrics.grabberTop)
                    .size(width = metrics.grabberWidth, height = metrics.grabberHeight)
                    .background(
                        MaterialTheme.colorScheme.onSurface.copy(
                            alpha = if (palette.isDark) metrics.GRABBER_DARK_ALPHA else metrics.GRABBER_LIGHT_ALPHA
                        ),
                        CircleShape
                    )
            )
        }
        Row(
            modifier = Modifier
                .matchParentSize()
                .padding(horizontal = metrics.horizontalPadding),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                TranslationCardIconButton(
                    icon = JerreaderIcon.MORE,
                    label = "更多翻译操作",
                    onClick = { menuExpanded = true }
                )
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    TranslationCardMenu(groups = menuGroups, onDone = { menuExpanded = false })
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = metrics.captionInset),
                contentAlignment = Alignment.Center
            ) {
                if (caption.isNotEmpty()) TranslationCardCaption(caption)
            }
            TranslationCardIconButton(
                icon = JerreaderIcon.CLOSE,
                label = "关闭翻译",
                onClick = onDismiss
            )
        }
    }
}

/**
 * The translation, or the loading or failure state, with its iOS padding,
 * then whatever a comic opened from 更多 under it (让 AI 看图; AI answers open
 * in their own sheet since 2.5.0). A new phase fades in and grows from 98.5%
 * at the top; the body the card opened with is already covered by the
 * card's own reveal.
 */
@Composable
private fun TranslationCardBody(
    state: TranslationCardState,
    loadingDetail: String,
    loadingTitle: String,
    translationContent: (@Composable (TranslationCardState.Success) -> Unit)?,
    belowTranslation: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier
) {
    val phase = phaseIdentity(state)
    val openingPhase = remember { phase }
    // A new phase starts at the top again, as when the whole body was keyed.
    val scrollState = key(phase) { rememberScrollState() }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(scrollState)
            .padding(start = JerreaderSpacing.md, end = JerreaderSpacing.md, top = 2.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        key(phase) {
            val entrance = remember { Animatable(if (phase == openingPhase) 1f else 0f) }
            LaunchedEffect(Unit) { entrance.animateTo(1f, JerreaderMotion.stateChange()) }
            Column(
                modifier = Modifier
                    .graphicsLayer {
                        val value = entrance.value
                        alpha = value.coerceIn(0f, 1f)
                        val scale = 0.985f + 0.015f * value
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0.5f, 0f)
                    }
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (state) {
                    is TranslationCardState.Loading -> TranslationLoadingContent(loadingDetail, loadingTitle)

                    is TranslationCardState.Success -> {
                        if (!state.isStreaming && state.result.translatedText.isBlank()) {
                            TranslationStatusContent(message = "译文内容为空。", showsRetryHint = true)
                        } else if (translationContent != null) {
                            translationContent(state)
                        } else {
                            Text(
                                text = state.result.translatedText,
                                modifier = Modifier.semantics {
                                    contentDescription = "译文：${state.result.translatedText}"
                                },
                                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.5.sp)
                            )
                        }
                    }

                    is TranslationCardState.Failure -> TranslationStatusContent(
                        message = state.message,
                        showsRetryHint = state.canRetry
                    )
                }
            }
        }
        // Not part of the phase: it keeps its place and does not fade in
        // again when the translation arrives.
        belowTranslation?.invoke()
    }
}

@Composable
private fun TranslationLoadingContent(detail: String, title: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = title.trimEnd('…') },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(JerreaderSpacing.sm)
    ) {
        ReaderChromeLoadingGlyph(JerreaderIcon.TRANSLATION_BUBBLE_FILLED, 38.dp)
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.labelSmall, color = jerreaderPalette.secondaryText)
        }
    }
}

/**
 * A failure's message, or 译文内容为空。, with a caption pointing at 重新翻译
 * in 更多 when asking again can help (2.2.3); the buttons are in 更多 now.
 * 4 apart, as iOS's `VStack(spacing: 4)`.
 */
@Composable
private fun TranslationStatusContent(message: String, showsRetryHint: Boolean, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(message, style = MaterialTheme.typography.bodyMedium)
        if (showsRetryHint) {
            Text(RetryHint, style = MaterialTheme.typography.labelMedium, color = jerreaderPalette.secondaryText)
        }
    }
}

/**
 * One part of the caption: what shows, what TalkBack reads, and a [priority];
 * a lower one is cut first. [short] (the direction's 日→中) shows instead of
 * [text] when there is not room for all of [text]; TalkBack still reads [spoken].
 */
private class CaptionPart(val text: String, val spoken: String, val priority: Int, val short: String? = null)

/**
 * The caption between 更多 and 关闭 (2.5.0), as iOS `cardCaption`: its parts
 * on one line, apart by " · ", in labelSmall (iOS caption2) and the
 * secondary text colour. It never wraps and never makes the header taller:
 * room goes to the parts by priority, so a narrow card cuts who translated
 * first, then a comic's reading, then the lookup count, each ending in "…";
 * a part left too little room to show anything is left out. The direction
 * itself, when even it does not fit, is shortened to 「日→中」 rather than cut.
 * TalkBack reads the whole caption as one line, the direction as 「日语译为简体中文」.
 */
@Composable
private fun TranslationCardCaption(parts: List<CaptionPart>, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.labelSmall
    val color = jerreaderPalette.secondaryText
    val spoken = parts.joinToString("，") { it.spoken }
    // The parts with a short form have it as one more child after all the
    // parts, in this order; it is measured only when the long one cannot fit.
    val shortened: List<Int> = parts.indices.filter { parts[it].short != null }
    Layout(
        content = {
            parts.forEachIndexed { index, part ->
                Text(
                    text = if (index == 0) part.text else " · ${part.text}",
                    style = style,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            shortened.forEach { index ->
                val short = parts[index].short.orEmpty()
                Text(
                    text = if (index == 0) short else " · $short",
                    style = style,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        modifier = modifier
            .testTag("translation-card-caption")
            .clearAndSetSemantics { contentDescription = spoken }
    ) { measurables, constraints ->
        val available = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE
        val least = CaptionLeastPartWidth.roundToPx()
        val placeables = arrayOfNulls<Placeable>(parts.size)
        var remaining = available
        // The most important part is measured first and gets the room it
        // needs; each next one gets what is left.
        parts.indices.sortedByDescending { parts[it].priority }.forEach { index ->
            if (remaining < least) return@forEach
            val shortAt = shortened.indexOf(index)
            val measurable = if (
                shortAt >= 0 && measurables[index].maxIntrinsicWidth(Constraints.Infinity) > remaining
            ) {
                measurables[parts.size + shortAt]
            } else {
                measurables[index]
            }
            val placeable = measurable.measure(Constraints(maxWidth = remaining))
            placeables[index] = placeable
            remaining -= placeable.width
        }
        val width = placeables.sumOf { it?.width ?: 0 }
            .coerceIn(constraints.minWidth, maxOf(constraints.minWidth, constraints.maxWidth))
        val height = (placeables.maxOfOrNull { it?.height ?: 0 } ?: 0)
            .coerceIn(constraints.minHeight, maxOf(constraints.minHeight, constraints.maxHeight))
        layout(width, height) {
            var x = 0
            placeables.forEach { placeable ->
                if (placeable != null) {
                    placeable.placeRelative(x, (height - placeable.height) / 2)
                    x += placeable.width
                }
            }
        }
    }
}

/**
 * Less room than this and a caption part is left out rather than shown as a
 * sliver: room for " · " and about two characters of labelSmall, so a narrow
 * card never ends in a lone separator (iOS `CardCaptionLayout.leastWidth`).
 */
private val CaptionLeastPartWidth = 36.dp

/**
 * The caption's parts (2.5.0), as iOS `captionParts`: the direction (翻译未完成
 * after a failure, [directionOverride] on a comic sound effect), a comic's
 * reading, who translated once the whole translation is in, and a word's
 * 第 N 次查 out of [lookupHint].
 */
private fun captionParts(
    state: TranslationCardState,
    requestSource: LanguageCode?,
    requestTarget: LanguageCode?,
    directionOverride: String?,
    subject: String?,
    lookupHint: String?
): List<CaptionPart> = buildList {
    if (directionOverride != null) {
        add(CaptionPart(directionOverride, directionOverride, priority = 3))
    } else {
        directionPart(state, requestSource, requestTarget)?.let { add(it) }
    }
    ReaderTextNormalizer.normalized(subject).takeIf(String::isNotEmpty)?.let { reading ->
        add(CaptionPart("原文：$reading", "原文：$reading", priority = 1))
    }
    if (directionOverride == null) {
        val finished = (state as? TranslationCardState.Success)?.takeUnless { it.isStreaming }
        finished?.result?.answerSource?.modelName?.trim()?.takeIf(String::isNotEmpty)?.let { name ->
            add(CaptionPart(name, "来源：$name", priority = 0))
        }
    }
    lookupHint?.substringBefore(" · ")?.trim()?.takeIf(String::isNotEmpty)?.let { count ->
        add(CaptionPart(count, count, priority = 2))
    }
}

/**
 * A round icon button of the header (iOS `ReaderCardIconButtonStyle`, circle
 * 28): the text colour at 6% (12% pressed) behind a secondary glyph, in a
 * 44dp target. Pressing shrinks it to 0.9.
 */
@Composable
private fun TranslationCardIconButton(
    icon: JerreaderIcon,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val metrics = TranslationCardHeaderMetrics
    val wash = MaterialTheme.colorScheme.onSurface
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val fill by animateColorAsState(
        targetValue = wash.copy(alpha = if (pressed) metrics.BUTTON_PRESSED_WASH_ALPHA else metrics.BUTTON_WASH_ALPHA),
        animationSpec = if (pressed) JerreaderMotion.press() else JerreaderMotion.stateChange(),
        label = "cardIconFill"
    )
    Box(
        modifier = modifier
            .size(metrics.buttonHitSize)
            .semantics { contentDescription = label }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(metrics.buttonCircle)
                .jerreaderPressScale(source, pressedScale = 0.9f)
                .drawBehind { drawCircle(fill) },
            contentAlignment = Alignment.Center
        ) {
            JerreaderGlyph(icon, jerreaderPalette.secondaryText, Modifier.size(metrics.buttonGlyph))
        }
    }
}

/** The groups of 更多翻译操作, with a divider between each two. */
@Composable
private fun TranslationCardMenu(groups: List<TranslationMenuGroup>, onDone: () -> Unit) {
    val line = jerreaderPalette.line
    groups.forEachIndexed { index, group ->
        if (index > 0) JerreaderDivider(color = line)
        group.heading?.let { title -> TranslationCardMenuHeading(title) }
        group.entries.forEach { entry ->
            when (entry) {
                is TranslationMenuEntry.Note -> TranslationCardMenuNote(entry)
                is TranslationMenuEntry.Action -> TranslationCardMenuItem(action = entry, onDone = onDone)
            }
        }
    }
}

/** A group's title, in a caption. */
@Composable
private fun TranslationCardMenuHeading(title: String) {
    Text(
        text = title,
        modifier = Modifier
            .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 2.dp)
            .semantics { heading() },
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = jerreaderPalette.secondaryText
    )
}

/** A line that only says something, in secondary text, no wider than a menu item. */
@Composable
private fun TranslationCardMenuNote(note: TranslationMenuEntry.Note) {
    Text(
        text = note.text,
        modifier = Modifier
            .widthIn(max = 280.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .then(
                note.spokenText?.let { spoken -> Modifier.semantics { contentDescription = spoken } } ?: Modifier
            ),
        style = MaterialTheme.typography.labelMedium,
        color = jerreaderPalette.secondaryText,
        maxLines = note.maxLines,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun TranslationCardMenuItem(action: TranslationMenuEntry.Action, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val palette = jerreaderPalette
    val danger = action.destructive && action.enabled
    val iconTint = when {
        !action.enabled -> MaterialTheme.colorScheme.plainTertiary
        danger -> palette.vermilion
        else -> MaterialTheme.colorScheme.onSurface
    }
    DropdownMenuItem(
        text = { Text(action.title, color = if (danger) palette.vermilion else Color.Unspecified) },
        onClick = {
            onDone()
            action.run()
        },
        modifier = (action.identifier?.let { modifier.testTag(it) } ?: modifier).let { tagged ->
            action.checked?.let { checked ->
                tagged.semantics { toggleableState = ToggleableState(checked) }
            } ?: tagged
        },
        leadingIcon = {
            // A toggle has no icon, as an iOS menu Toggle; the empty slot
            // keeps its title in line with the others.
            action.icon?.let { icon -> JerreaderGlyph(icon, iconTint, Modifier.size(18.dp)) }
                ?: Spacer(Modifier.size(18.dp))
        },
        trailingIcon = if (action.checked == true) {
            { JerreaderGlyph(JerreaderIcon.CHECK, palette.accent, Modifier.size(16.dp)) }
        } else {
            null
        },
        enabled = action.enabled
    )
}

/**
 * 更多翻译操作 (2.5.0: at most eight entries on a book's card, down from
 * seventeen), in the order iOS uses, each group only when it has entries:
 * - the card's own entries (a comic's 改字, 只读到部分 with 查看这一块原图 and
 *   调整范围, 让 AI 看图, 这不是字);
 * - 译文: 收藏, 复制, 朗读;
 * - the passage: AI 解读, 划线与笔记, 查词典 (a word's or a comic's card),
 *   加入生词本 and, for a sentence a page edge cut, 扩展跨页句段;
 * - 日语注音, after a failure the other source languages and 翻译设置, then 重新翻译.
 *
 * What the card is about (the direction, who translated, the lookup count, a
 * comic's reading) is its caption instead. 句子结构, 读懂这段, 省略与指代 and
 * AI 阅读透镜 became AI 解读, which opens the explanation sheet; 直译对照,
 * 追问, 语境查词 / 修改词语 and 查看翻译来源 are gone.
 */
private fun translationMenuGroups(
    state: TranslationCardState,
    subjectEntries: List<TranslationMenuEntry>,
    favorited: Boolean,
    favorite: (() -> Unit)?,
    onCopy: (String) -> Unit,
    isSpeaking: Boolean,
    onToggleSpeak: (() -> Unit)?,
    onLens: ((TranslationResult) -> Unit)?,
    hasExistingAnnotation: Boolean,
    onAnnotate: ((String) -> Unit)?,
    onLookUpWord: (() -> Unit)?,
    onAddToVocabulary: (() -> Unit)?,
    isAddingToVocabulary: Boolean,
    isInVocabulary: Boolean,
    onExpandCrossPage: (() -> Unit)?,
    isExpandingCrossPage: Boolean,
    offersCrossPageExpansion: Boolean,
    isRetryCoolingDown: Boolean,
    japaneseFuriganaEnabled: Boolean,
    onToggleFurigana: (() -> Unit)?,
    onChangeSourceLanguage: ((LanguageCode?) -> Unit)?,
    activeSourceLanguage: LanguageCode?,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit
): List<TranslationMenuGroup> {
    // While the translation is still being written there is nothing whole to
    // star, copy or ask about, and asking again waits for it to finish.
    val streaming = (state as? TranslationCardState.Success)?.isStreaming == true
    val finished = (state as? TranslationCardState.Success)?.takeUnless { it.isStreaming }
    val translation = buildList<TranslationMenuEntry> {
        if (finished != null) {
            favorite?.let { toggle ->
                add(
                    TranslationMenuEntry.Action(
                        title = if (favorited) "取消收藏译文" else "收藏译文",
                        // iOS `star.slash` / `star`.
                        icon = if (favorited) JerreaderIcon.STAR_SLASH else JerreaderIcon.STAR_OUTLINE,
                        run = toggle
                    )
                )
            }
            // iOS offers 复制译文 only when there is a translation to copy.
            if (finished.result.translatedText.isNotBlank()) {
                add(TranslationMenuEntry.Action("复制译文", JerreaderIcon.COPY) { onCopy(finished.result.translatedText) })
            }
        }
        // iOS reads aloud only a passage whose language is known.
        onToggleSpeak?.takeIf { activeSourceLanguage != null }?.let { speak ->
            add(
                TranslationMenuEntry.Action(
                    title = if (isSpeaking) "停止朗读" else "朗读当前句段",
                    icon = if (isSpeaking) JerreaderIcon.STOP else JerreaderIcon.SPEAKER,
                    run = speak
                )
            )
        }
    }
    val passage = buildList<TranslationMenuEntry> {
        // The explanation sheet on 读懂这段, once the whole translation is in
        // (iOS `sparkle.magnifyingglass`).
        if (finished != null) {
            onLens?.let { lens ->
                add(
                    TranslationMenuEntry.Action(
                        title = "AI 解读",
                        icon = JerreaderIcon.SPARKLE_MAGNIFYINGGLASS,
                        identifier = "translation-menu-ai-reading"
                    ) { lens(finished.result) }
                )
            }
        }
        // The caller passes it only for a selection that can keep a note
        // (iOS `canAnnotateCurrentSelection`).
        onAnnotate?.let { annotate ->
            add(
                TranslationMenuEntry.Action(
                    title = "划线与笔记",
                    // iOS `pencil.line` / `highlighter`.
                    icon = if (hasExistingAnnotation) JerreaderIcon.PENCIL_LINE else JerreaderIcon.HIGHLIGHTER,
                    identifier = "translation-menu-annotate"
                ) { annotate(state.sourceText) }
            )
        }
        // 查词典 (2.5.0, as iOS): a word's card or a comic's, before 加入生词本.
        onLookUpWord?.let { lookUp ->
            add(
                TranslationMenuEntry.Action(
                    title = "查词典",
                    icon = JerreaderIcon.DICTIONARY,
                    identifier = "translation-menu-dictionary",
                    run = lookUp
                )
            )
        }
        // Once the whole translation is in, as iOS `canAddCurrentSelectionToVocabulary`.
        onAddToVocabulary?.takeIf { finished != null && state.sourceText.isSingleWord(activeSourceLanguage) }?.let { addWord ->
            val label = when {
                isAddingToVocabulary -> "正在查询词形…"
                isInVocabulary -> "已加入生词本"
                else -> "加入生词本"
            }
            add(
                TranslationMenuEntry.Action(
                    title = label,
                    // iOS `hourglass` / `bookmark.fill` / `bookmark`.
                    icon = when {
                        isAddingToVocabulary -> JerreaderIcon.HOURGLASS
                        isInVocabulary -> JerreaderIcon.BOOKMARK_FILLED
                        else -> JerreaderIcon.BOOKMARK_OUTLINE
                    },
                    enabled = !isAddingToVocabulary && !isInVocabulary,
                    run = addWord
                )
            )
        }
        // Only for a sentence a page edge cut (iOS `offersCrossPageExpansion`).
        onExpandCrossPage?.takeIf { offersCrossPageExpansion }?.let { expand ->
            add(
                TranslationMenuEntry.Action(
                    title = if (isExpandingCrossPage) "正在扩展跨页句段…" else "扩展跨页句段",
                    icon = JerreaderIcon.RECTANGLE_SPLIT,
                    enabled = !isExpandingCrossPage,
                    run = expand
                )
            )
        }
    }
    val request = buildList<TranslationMenuEntry> {
        onToggleFurigana?.let { toggle ->
            add(
                TranslationMenuEntry.Action(
                    title = "日语注音",
                    icon = null,
                    checked = japaneseFuriganaEnabled,
                    run = toggle
                )
            )
        }
        if (state is TranslationCardState.Failure) {
            onChangeSourceLanguage?.let { change ->
                val options = listOf(
                    LanguageCode.JAPANESE to "源语言：日语",
                    LanguageCode.ENGLISH to "源语言：英语",
                    LanguageCode.CHINESE_SIMPLIFIED to "源语言：简体中文"
                )
                options.forEach { (code, title) ->
                    if (code != activeSourceLanguage) {
                        add(TranslationMenuEntry.Action(title, JerreaderIcon.SWAP) { change(code) })
                    }
                }
            }
            add(TranslationMenuEntry.Action("翻译设置", JerreaderIcon.GEAR, run = onOpenSettings))
        }
        // iOS `canRetryTranslation`: a whole translation or a failure that
        // asking again can help, never while it loads, nor in the 5 seconds
        // after the last 重新翻译.
        val canRetry = !isRetryCoolingDown && when (state) {
            is TranslationCardState.Loading -> false
            is TranslationCardState.Success -> !streaming
            is TranslationCardState.Failure -> state.canRetry
        }
        add(TranslationMenuEntry.Action("重新翻译", JerreaderIcon.ARROW_CLOCKWISE, enabled = canRetry, run = onRetry))
    }
    return listOf(
        TranslationMenuGroup(subjectEntries),
        TranslationMenuGroup(translation),
        TranslationMenuGroup(passage),
        TranslationMenuGroup(request)
    ).filter { it.entries.isNotEmpty() }
}

private fun phaseIdentity(state: TranslationCardState): String {
    val phase = when (state) {
        is TranslationCardState.Loading -> "loading"
        is TranslationCardState.Success -> "success"
        is TranslationCardState.Failure -> "failure"
    }
    return "$phase:${state.sourceText}"
}

/**
 * The caption's first part: "日语 → 简体中文", read as "日语译为简体中文";
 * 翻译未完成 after a failure; nothing while a direction is not known yet.
 */
private fun directionPart(
    state: TranslationCardState,
    requestSource: LanguageCode?,
    requestTarget: LanguageCode?
): CaptionPart? = when (state) {
    is TranslationCardState.Loading -> requestTarget?.let { target ->
        CaptionPart(
            directionText(requestSource, target),
            spokenDirection(requestSource, target),
            priority = 3,
            short = shortDirectionText(requestSource, target)
        )
    }
    is TranslationCardState.Success -> CaptionPart(
        directionText(state.result.sourceLanguage, state.result.targetLanguage),
        spokenDirection(state.result.sourceLanguage, state.result.targetLanguage),
        priority = 3,
        short = shortDirectionText(state.result.sourceLanguage, state.result.targetLanguage)
    )
    is TranslationCardState.Failure -> CaptionPart("翻译未完成", "翻译未完成", priority = 3)
}

private fun directionText(source: LanguageCode?, target: LanguageCode): String {
    val from = source?.let(::languageName) ?: "自动识别"
    return "$from → ${languageName(target)}"
}

/** The direction in a card too narrow for [directionText]: 「日→中」 (自动→中 before the source is known). */
private fun shortDirectionText(source: LanguageCode?, target: LanguageCode): String {
    val from = source?.let(::shortLanguageName) ?: "自动"
    return "$from→${shortLanguageName(target)}"
}

/** One character a language, for [shortDirectionText]: 日, 英, 中. */
private fun shortLanguageName(language: LanguageCode): String = when (language) {
    LanguageCode.JAPANESE -> "日"
    LanguageCode.ENGLISH -> "英"
    LanguageCode.CHINESE_SIMPLIFIED -> "中"
}

private fun spokenDirection(source: LanguageCode?, target: LanguageCode): String =
    if (source == null) {
        "自动识别语言，译为${languageName(target)}"
    } else {
        "${languageName(source)}译为${languageName(target)}"
    }

/** The iOS `LanguageCode.displayName`. */
private fun languageName(language: LanguageCode): String = when (language) {
    LanguageCode.JAPANESE -> "日语"
    LanguageCode.ENGLISH -> "英语"
    LanguageCode.CHINESE_SIMPLIFIED -> "简体中文"
}
