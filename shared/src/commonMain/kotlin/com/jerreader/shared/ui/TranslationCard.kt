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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.VocabularyCandidatePolicy
import com.jerreader.shared.translation.AIAnswerSource
import com.jerreader.shared.translation.AIReadingAction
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
 * `subjectMenuEntries` (a comic card's 原文, 改字, 这不是字…).
 */
sealed interface TranslationMenuEntry {
    /**
     * A line that says something and does nothing (the direction, 原文：…,
     * 只读到部分), cut at [maxLines]; [spokenText] is what TalkBack reads
     * instead, when the line does not read well aloud.
     */
    data class Note(val text: String, val maxLines: Int = 1, val spokenText: String? = null) : TranslationMenuEntry

    /**
     * [checked] makes it a toggle (日语注音), drawn as an iOS menu Toggle: no
     * icon of its own, a check while it is on. [destructive] shows it in
     * vermilion (这不是字).
     */
    class Action(
        val title: String,
        val icon: JerreaderIcon?,
        val enabled: Boolean = true,
        val checked: Boolean? = null,
        val destructive: Boolean = false,
        val run: () -> Unit
    ) : TranslationMenuEntry
}

/** The entries between two dividers of the menu, under an optional [heading] (AI 解读). */
private class TranslationMenuGroup(val entries: List<TranslationMenuEntry>, val heading: String? = null)

/** iOS `ReaderTranslationOverlay`: 88 since 2.2.3, with no action row under the text. */
private val CardMinimumHeight = 88.dp

/** The text under a failure or an empty translation, pointing at 更多 (2.2.3). */
private const val RetryHint = "可在左上角“更多”里重新翻译。"

/**
 * The floating translation (2.2.3), as iOS `ReaderTranslationOverlay`: a
 * 44dp header with 更多 on the left, a grabber in the middle and 关闭 on the
 * right, then only the translation. Everything else — the direction, 收藏,
 * 朗读, the AI actions, 划线, 加入生词本, 重新翻译… — is in the 更多 menu, and
 * what is opened from there (an AI answer, a comic's 让 AI 看图) shows under
 * the translation; AI 阅读透镜 opens its own sheet, as iOS
 * `ReaderContextExplanationSheet`. The source sentence is already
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
    /** AI 阅读透镜 in 更多 › AI 解读: it opens the lens sheet (iOS `requestContextExplanation`). */
    onLens: ((TranslationResult) -> Unit)? = null,
    onAnnotate: ((String) -> Unit)? = null,
    onExpandCrossPage: (() -> Unit)? = null,
    onAddToVocabulary: (() -> Unit)? = null,
    onLookup: (() -> Unit)? = null,
    isExpandingCrossPage: Boolean = false,
    /**
     * False for a passage 扩展跨页句段 already completed, which iOS greys out
     * (`canExpandTranslationAcrossPage`).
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
    /**
     * The card's AI actions (2.1.0 §4), offered in 更多 › AI 解读 under their
     * result titles once the whole translation is in; 查词 is left out, as
     * 语境查词 / 修改词语 does the same.
     */
    aiActions: List<AIReadingAction> = emptyList(),
    /** Opens [AIReadingAction]'s answer under the translation. */
    onAIAction: ((AIReadingAction) -> Unit)? = null,
    /** The open AI answer under a finished translation ([TranslationAIAnswer]); it draws nothing while none is open. */
    aiAnswer: (@Composable (TranslationCardState.Success) -> Unit)? = null,
    /** 「第 N 次查 · 上次 MM-dd」 of one word (2.1.0 §8), a line at the top of 更多. */
    lookupHint: String? = null,
    /** 查看翻译来源: 发送给模型的内容 of a translation a model made (2.1.0 §6). */
    onShowTranslationSource: ((AIAnswerSource) -> Unit)? = null,
    /** The first line of 更多 in place of the direction (拟声词 · 词典 on a comic sound-effect card). */
    directionOverride: String? = null,
    /** The card's own group of 更多, after the direction (a comic's 原文, 改字…). */
    subjectMenuEntries: List<TranslationMenuEntry> = emptyList(),
    /** What was opened from 更多 that belongs under the translation in every phase (a comic's 让 AI 看图). */
    belowTranslation: (@Composable () -> Unit)? = null,
    /** Persisted favourite state (matches iOS); null falls back to local state. */
    isFavorited: Boolean? = null,
    /** Whether the source sentence is being read aloud (matches iOS). */
    isSpeaking: Boolean = false,
    /** 朗读当前句段 / 停止朗读 (matches iOS). */
    onToggleSpeak: (() -> Unit)? = null,
    /** One-tap highlight without opening the note dialog (matches iOS 划线). */
    onHighlight: ((String) -> Unit)? = null,
    /** Whether the current selection already has an annotation/highlight (matches iOS 编辑划线与批注). */
    hasExistingAnnotation: Boolean = false,
    /** Vocabulary addition in-flight/saved state (matches iOS). */
    isAddingToVocabulary: Boolean = false,
    isInVocabulary: Boolean = false,
    /** Allows switching source language from the card menu after a failure (matches iOS changeTranslationSource). */
    onChangeSourceLanguage: ((LanguageCode?) -> Unit)? = null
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
    val menuGroups = translationMenuGroups(
        state = state,
        direction = directionOverride?.let { TranslationMenuEntry.Note(it) }
            ?: directionNote(state, requestSourceLanguage, requestTargetLanguage),
        lookupHint = lookupHint,
        subjectEntries = subjectMenuEntries,
        favorited = favorited,
        favorite = favorite,
        onCopy = onCopy,
        isSpeaking = isSpeaking,
        onToggleSpeak = onToggleSpeak,
        onShowTranslationSource = onShowTranslationSource,
        aiActions = aiActions,
        onAIAction = onAIAction,
        onLens = onLens,
        onHighlight = onHighlight,
        hasExistingAnnotation = hasExistingAnnotation,
        onAnnotate = onAnnotate,
        onLookup = onLookup,
        onAddToVocabulary = onAddToVocabulary,
        isAddingToVocabulary = isAddingToVocabulary,
        isInVocabulary = isInVocabulary,
        onExpandCrossPage = onExpandCrossPage,
        isExpandingCrossPage = isExpandingCrossPage,
        canExpandCrossPage = canExpandCrossPage,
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
                onDismiss = onDismiss,
                onDrag = onDrag,
                onDraggingChange = onDraggingChange
            )
            TranslationCardBody(
                state = state,
                loadingDetail = loadingDetail,
                loadingTitle = loadingTitle,
                translationContent = translationContent,
                aiAnswer = aiAnswer,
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
 * header, and the grabber centred between them. The buttons take their taps;
 * a touch anywhere else in the header reaches the drag zone, so the targets
 * cannot overlap however narrow the card is ([TranslationCardHeaderMetrics]).
 */
@Composable
private fun TranslationCardHeader(
    menuGroups: List<TranslationMenuGroup>,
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
            // The 36×5 grabber that shows the card can be moved.
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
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
            Spacer(Modifier.weight(1f))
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
 * then whatever was opened from 更多 under it. A new phase fades in and grows
 * from 98.5% at the top; the body the card opened with is already covered by
 * the card's own reveal.
 */
@Composable
private fun TranslationCardBody(
    state: TranslationCardState,
    loadingDetail: String,
    loadingTitle: String,
    translationContent: (@Composable (TranslationCardState.Success) -> Unit)?,
    aiAnswer: (@Composable (TranslationCardState.Success) -> Unit)?,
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
                        if (!state.isStreaming) aiAnswer?.invoke(state)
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

/** A group's title (AI 解读), in a caption. */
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
        modifier = action.checked?.let { checked ->
            modifier.semantics { toggleableState = ToggleableState(checked) }
        } ?: modifier,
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
 * 更多翻译操作 (2.2.3), in the order iOS uses, each group only when it has
 * entries:
 * - the direction (翻译未完成 after a failure) and a word's lookup count;
 * - the card's own entries (a comic's 原文, 改字…);
 * - 译文: 收藏, 复制, 朗读, 查看翻译来源;
 * - AI 解读: the AI actions by their result titles, then AI 阅读透镜;
 * - the passage: 划线, 添加笔记, 语境查词, 加入生词本, 扩展跨页句段;
 * - 日语注音, after a failure the other source languages and 翻译设置, then 重新翻译.
 */
private fun translationMenuGroups(
    state: TranslationCardState,
    direction: TranslationMenuEntry.Note?,
    lookupHint: String?,
    subjectEntries: List<TranslationMenuEntry>,
    favorited: Boolean,
    favorite: (() -> Unit)?,
    onCopy: (String) -> Unit,
    isSpeaking: Boolean,
    onToggleSpeak: (() -> Unit)?,
    onShowTranslationSource: ((AIAnswerSource) -> Unit)?,
    aiActions: List<AIReadingAction>,
    onAIAction: ((AIReadingAction) -> Unit)?,
    onLens: ((TranslationResult) -> Unit)?,
    onHighlight: ((String) -> Unit)?,
    hasExistingAnnotation: Boolean,
    onAnnotate: ((String) -> Unit)?,
    onLookup: (() -> Unit)?,
    onAddToVocabulary: (() -> Unit)?,
    isAddingToVocabulary: Boolean,
    isInVocabulary: Boolean,
    onExpandCrossPage: (() -> Unit)?,
    isExpandingCrossPage: Boolean,
    canExpandCrossPage: Boolean,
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
    val about = buildList<TranslationMenuEntry> {
        direction?.let { add(it) }
        lookupHint?.takeIf(String::isNotBlank)?.let { hint -> add(TranslationMenuEntry.Note(hint)) }
    }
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
        // Only a model was sent anything to show.
        val source = finished?.result?.answerSource?.takeIf { it.isAIModel }
        if (source != null && onShowTranslationSource != null) {
            add(TranslationMenuEntry.Action("查看翻译来源", JerreaderIcon.INFO) { onShowTranslationSource(source) })
        }
    }
    val reading = buildList<TranslationMenuEntry> {
        if (finished != null) {
            onAIAction?.let { open ->
                aiActions.filter { it != AIReadingAction.LOOKUP }.forEach { action ->
                    add(TranslationMenuEntry.Action(action.resultTitle ?: action.title, aiActionIcon(action)) { open(action) })
                }
            }
            onLens?.let { lens ->
                add(TranslationMenuEntry.Action("AI 阅读透镜", JerreaderIcon.SPARKLE_MAGNIFYINGGLASS) { lens(finished.result) })
            }
        }
    }
    val passage = buildList<TranslationMenuEntry> {
        // The caller passes 划线 and 添加笔记 only for a selection that can
        // keep a note (iOS `canAnnotateCurrentSelection`).
        onHighlight?.let { highlight ->
            add(
                TranslationMenuEntry.Action(
                    title = if (hasExistingAnnotation) "编辑划线与批注" else "划线",
                    // iOS `pencil.line` / `highlighter`.
                    icon = if (hasExistingAnnotation) JerreaderIcon.PENCIL_LINE else JerreaderIcon.HIGHLIGHTER
                ) { highlight(state.sourceText) }
            )
        }
        onAnnotate?.let { annotate ->
            add(TranslationMenuEntry.Action("添加笔记", JerreaderIcon.NOTE_BADGE_PLUS) { annotate(state.sourceText) })
        }
        onLookup?.let { lookup ->
            add(TranslationMenuEntry.Action("语境查词 / 修改词语", JerreaderIcon.DICTIONARY, run = lookup))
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
        onExpandCrossPage?.let { expand ->
            add(
                TranslationMenuEntry.Action(
                    title = if (isExpandingCrossPage) "正在扩展跨页句段…" else "扩展跨页句段",
                    icon = JerreaderIcon.RECTANGLE_SPLIT,
                    enabled = canExpandCrossPage && !isExpandingCrossPage,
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
        TranslationMenuGroup(about),
        TranslationMenuGroup(subjectEntries),
        TranslationMenuGroup(translation),
        TranslationMenuGroup(reading, heading = "AI 解读"),
        TranslationMenuGroup(passage),
        TranslationMenuGroup(request)
    ).filter { it.entries.isNotEmpty() }
}

/** iOS `menuSymbol(for:)`, drawn after its SF Symbols. */
private fun aiActionIcon(action: AIReadingAction): JerreaderIcon = when (action) {
    AIReadingAction.STRUCTURE -> JerreaderIcon.TEXT_LINE_MAGNIFY
    AIReadingAction.COMPREHENSION -> JerreaderIcon.LIGHTBULB
    AIReadingAction.REFERENCE -> JerreaderIcon.ARROW_UTURN_LEFT
    AIReadingAction.LITERAL -> JerreaderIcon.TEXT_ALIGN_LEFT
    AIReadingAction.LOOKUP -> JerreaderIcon.DICTIONARY
    AIReadingAction.FOLLOW_UP -> JerreaderIcon.BUBBLE_LEFT_AND_RIGHT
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
 * The first line of 更多: "日语 → 简体中文", read as "日语译为简体中文";
 * 翻译未完成 after a failure; nothing while a direction is not known yet.
 */
private fun directionNote(
    state: TranslationCardState,
    requestSource: LanguageCode?,
    requestTarget: LanguageCode?
): TranslationMenuEntry.Note? = when (state) {
    is TranslationCardState.Loading -> requestTarget?.let { target ->
        TranslationMenuEntry.Note(directionText(requestSource, target), spokenText = spokenDirection(requestSource, target))
    }
    is TranslationCardState.Success -> TranslationMenuEntry.Note(
        directionText(state.result.sourceLanguage, state.result.targetLanguage),
        spokenText = spokenDirection(state.result.sourceLanguage, state.result.targetLanguage)
    )
    is TranslationCardState.Failure -> TranslationMenuEntry.Note("翻译未完成")
}

private fun directionText(source: LanguageCode?, target: LanguageCode): String {
    val from = source?.let(::languageName) ?: "自动识别"
    return "$from → ${languageName(target)}"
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
