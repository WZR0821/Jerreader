package com.jerreader.shared.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Surface
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.VocabularyCandidatePolicy
import com.jerreader.shared.translation.ReaderCrossPageTranslationResolver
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
 * `subjectMenuEntries` (a comic card's 原文修订, 这不是字…).
 */
sealed interface TranslationMenuEntry {
    /**
     * A line that says something and does nothing (a comic's 只读到部分),
     * cut at [maxLines]; [spokenText] is what TalkBack reads instead, when
     * the line does not read well aloud.
     */
    data class Note(
        val text: String,
        val maxLines: Int = 1,
        val spokenText: String? = null,
        val icon: JerreaderIcon? = null
    ) : TranslationMenuEntry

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

    /** A row the caller draws itself (上次见). */
    class Custom(val content: @Composable () -> Unit) : TranslationMenuEntry
}

/** The entries between two dividers of the menu, under an optional [heading]. */
internal class TranslationMenuGroup(val entries: List<TranslationMenuEntry>, val heading: String? = null)

/** iOS `ReaderTranslationOverlay`: 88 since 2.2.3, with no action row under the text. */
private val CardMinimumHeight = 88.dp

/**
 * The floating translation (2.2.3), as iOS `ReaderTranslationOverlay`: a
 * 44dp header, then only the translation. 2.8.0: the header holds only what
 * is pressed, 原文 on the left, a grabber in the middle, 更多 and 关闭 on the
 * right (a card too narrow for 原文 has 更多 on the left, with 原文 first in
 * it); what the card is about (the direction, who translated, 拟声词 · 词典,
 * 输入原文) heads 更多, in full. What can be done — 收藏,
 * 朗读, AI 解读, 划线与笔记, 加入生词本… — is in the 更多 menu; AI 解读 opens its
 * own sheet, as iOS `ReaderContextExplanationSheet`, and what a comic opens
 * from there (让 AI 看图) shows under the translation. The source sentence is
 * already highlighted on the page, so the card does not repeat it. Like iOS's
 * card, it has no status line: its notices are the reader's toasts and alerts.
 *
 * 2.6.0 (CARD_REDESIGN): the header is a band washed with the accent (6%, 10%
 * on dark; vermilion after a failure, deeper while the reading is revised)
 * over the paper of the body. A card with a reading ([source]) has 原文,
 * which opens a section under the translation with the reading, 注音 and
 * 修订; 修订 edits the reading in that section ([sourceEditor]). Loading is a
 * skeleton, a failure offers ↻ 重新翻译 right under its message, and a
 * translation still being written ends in a pulsing ink dot. 2.8.0: the
 * translation and 原文 are text views that justify Chinese and Japanese to
 * both edges and select any part on a long press ([CardParagraphText]).
 *
 * The caller draws the paper, border and shadow around it
 * ([TranslationCardSurface]). Nothing in here animates its size, because the
 * reader places the card from its measured frame: a new phase only fades its
 * body in. There is no success haptic either; the tap translation controllers
 * already play one when a result lands.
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
    /**
     * The finger let go of the header after a drag (2.10.0): how far it moved
     * in that drag and how fast it was moving when it let go, in dp and dp per
     * second, x then y. The caller decides whether that throws the window
     * away ([com.jerreader.shared.library.ReaderWindowDismissal]).
     */
    onDragEnd: ((Float, Float, Float, Float) -> Unit)? = null,
    translationContent: (@Composable (TranslationCardState.Success) -> Unit)? = null,
    japaneseFuriganaEnabled: Boolean = false,
    onToggleFurigana: (() -> Unit)? = null,
    requestSourceLanguage: LanguageCode? = null,
    requestTargetLanguage: LanguageCode? = null,
    loadingDetail: String = "正在安全请求所选 AI 服务",
    /** The line over [loadingDetail]; a comic sound effect says 正在查询词典… (2.2.2 §6.5), as on iOS. */
    loadingTitle: String = "正在翻译…",
    /**
     * 上次见 (2.7.0): the line under a word's finished translation that opens
     * the word where it was met before. The caller draws it (it reads the
     * learning data); null when the word has no other encounter.
     */
    previousEncounterRow: (@Composable () -> Unit)? = null,
    /**
     * The first part of 更多's heading in place of the direction (a comic
     * sound effect's 拟声词 · 词典, one row each); such a card names no translator.
     */
    directionOverride: String? = null,
    /**
     * What a comic read off the page (2.6.0): 原文 before 关闭 opens it under
     * the translation, with 注音 and 修订. It replaced 2.5.0's 原文：… in the
     * caption (2.8.0: the head of 更多). Null on a book's card.
     */
    source: TranslationCardSource? = null,
    /**
     * 修订 (2.6.0): while set, the 原文 section is open and edits the reading
     * (原文修订, or 输入原文 for 手输, which has no translation to show yet).
     */
    sourceEditor: TranslationSourceEditorState? = null,
    /** The first row of 更多, above its entries (3.0.0: the 透明度 slider). */
    menuHeader: (@Composable () -> Unit)? = null,
    /** The card's own group of 更多, first (a comic's 原文修订, 让 AI 看图, 这不是字…). */
    subjectMenuEntries: List<TranslationMenuEntry> = emptyList(),
    /** 快速划线 and 拷贝原文 of a long press's window, in 其他操作 before 加入生词本, as on iOS. */
    selectionEntries: List<TranslationMenuEntry> = emptyList(),
    /** What was opened from 更多 that belongs under the translation in every phase (a comic's 让 AI 看图). */
    belowTranslation: (@Composable () -> Unit)? = null,
    /** The inline failure panel already includes spacing below its retry button. */
    compactFailure: Boolean = false,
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
    pageEdgeOverride: Boolean? = null,
    /**
     * 2.10.0 操作行: a fixed row under the body that does not scroll (划线 and
     * 拷贝 of a long press's window, as iOS `ReaderWindowActionRow`).
     */
    footer: (@Composable () -> Unit)? = null,
    /**
     * 2.10.0: lets the window's placement read how tall the body would be
     * with no limit, from the body's scroll state (see [TranslationCardScrollProbe]).
     */
    scrollProbe: TranslationCardScrollProbe? = null,
    inkSample: Float? = null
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
    // 输入原文 (手输) has no translation yet: the 原文 section alone.
    val showsPhase = !(sourceEditor?.isManualEntry == true && state.sourceText.isBlank())
    val caption = cardCaptionParts(
        state = state,
        requestSource = requestSourceLanguage,
        requestTarget = requestTargetLanguage,
        directionOverride = directionOverride,
        isTypedEntry = !showsPhase
    )
    // 2.7.0: 加入生词本 is on a word's card itself; only a card too narrow for
    // it (the header's [TranslationCardHeaderMetrics.headerHoldsSourceToggle])
    // keeps it in 更多, as iOS `usesCompactHeader`. The width is known below.
    val menuGroupsFor = { compactHeader: Boolean -> translationMenuGroups(
        state = state,
        subjectEntries = subjectMenuEntries,
        selectionEntries = selectionEntries,
        previousEncounterRow = previousEncounterRow.takeIf { finished != null },
        favorited = favorited,
        favorite = favorite.takeIf { compactHeader },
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
    ) }

    val tone = when {
        sourceEditor != null -> CardBandTone.EDITING
        state is TranslationCardState.Failure -> CardBandTone.FAILURE
        else -> CardBandTone.NORMAL
    }
    // The 原文 section while it is open or in 修订.
    val shownSource = source?.takeIf { it.isExpanded || sourceEditor != null }
        ?: sourceEditor?.let { editor -> TranslationCardSource(text = "", language = editor.language, isExpanded = true) }

    val menuAnchor = if (menuHeader == null) null else remember { ReaderMenuAnchor() }
    val placement = if (menuAnchor == null) Modifier else Modifier.onGloballyPositioned {
        menuAnchor.coordinates = it
    }
    BoxWithConstraints(modifier = modifier.fillMaxWidth().then(placement)) {
        val boundedHeight = constraints.hasBoundedHeight
        val cardMaxHeight: Dp? = if (boundedHeight) maxHeight else null
        val favoriteInHeader = maxWidth >= 288.dp && favorite != null
        val menuGroups = menuGroupsFor(!favoriteInHeader)
        // A size of the reader's own (SPEC 9.8): the card is that tall and the body takes the rest.
        val fills = boundedHeight && LocalReaderWindowSized.current != null
        Column(
            modifier = Modifier.fillMaxWidth()
                .then(if (fills) Modifier.fillMaxHeight() else Modifier)
                .heightIn(min = CardMinimumHeight)
        ) {
            TranslationCardHeader(
                menuGroups = menuGroups,
                menuHeader = menuHeader,
                menuAnchor = menuAnchor,
                favorite = favorite.takeIf { favoriteInHeader },
                favorited = favorited,
                captionParts = caption,
                tone = tone,
                source = source,
                onDismiss = onDismiss,
                onDrag = onDrag,
                onDraggingChange = onDraggingChange,
                onDragEnd = onDragEnd,
                modifier = Modifier.readerWindowRow(0)
            )
            TranslationCardBody(
                state = state,
                inkSample = inkSample,
                loadingDetail = loadingDetail,
                loadingTitle = loadingTitle,
                translationContent = translationContent,
                belowTranslation = belowTranslation,
                compactFailure = compactFailure,
                isRetryCoolingDown = isRetryCoolingDown,
                onRetry = onRetry,
                onOpenSettings = onOpenSettings,
                showsPhase = showsPhase,
                sourceSection = shownSource?.let { shown ->
                    @Composable {
                        TranslationCardSourceSection(
                            source = shown,
                            editor = sourceEditor,
                            cardMaxHeight = cardMaxHeight,
                            showsHairline = showsPhase
                        )
                    }
                },
                // The header keeps its 44dp; the body scrolls in what is
                // left, so a long card fills its maximum.
                scrollProbe = scrollProbe,
                modifier = (if (boundedHeight) Modifier.weight(1f, fill = fills) else Modifier).readerWindowRow(1)
            )
            footer?.let { actions -> Box(Modifier.fillMaxWidth().readerWindowRow(2)) { actions() } }
        }
    }
}

/**
 * The body's scroll state, for the window's placement (2.10.0): a body that
 * scrolls knows how much more it holds than it shows, so the placement can
 * tell the height the text needs from one measurement at a limit
 * (`measured height + maxValue`) instead of measuring twice.
 */
class TranslationCardScrollProbe {
    var state: androidx.compose.foundation.ScrollState? = null

    /** What the body holds beyond what it shows, in pixels; 0 when it fits or nothing was composed. */
    val hiddenPx: Int get() = state?.maxValue ?: 0
}

/** The header band's colour (2.6.0): the accent, vermilion after a failure, a deeper accent in 修订. */
internal enum class CardBandTone { NORMAL, FAILURE, EDITING }

internal fun bandColor(tone: CardBandTone, palette: JerreaderColors): Color {
    val metrics = TranslationCardHeaderMetrics
    // Multiplied with the colour's own alpha, never replacing it (2.5.0 review, item 1).
    fun Color.washed(light: Float, dark: Float) = copy(alpha = alpha * if (palette.isDark) dark else light)
    return when (tone) {
        // 2.10.0: as iOS, the header is the body's own colour, one block; only 修订 and a failure tint it.
        CardBandTone.NORMAL -> Color.Transparent
        CardBandTone.FAILURE -> palette.vermilion.washed(metrics.ERROR_BAND_ALPHA_LIGHT, metrics.ERROR_BAND_ALPHA_DARK)
        CardBandTone.EDITING -> palette.accent.washed(metrics.BAND_ALPHA_EDITING_LIGHT, metrics.BAND_ALPHA_EDITING_DARK)
    }
}

/**
 * The header (2.8.0): 原文 on the left, a grabber in the middle, 更多 and 关闭
 * on the right; only the grabber and 12 around it drag (2.10.0, as iOS). Everything the caption said
 * since 2.5.0 (the direction, who translated) is the
 * first group of 更多 ([captionGroup]), visible as soon as it opens; TalkBack
 * hears it from one node over the grabber, which draws nothing and takes no
 * touch. The buttons are drawn over the drag zone and take their own taps
 * ([TranslationCardHeaderMetrics]).
 *
 * A card narrower than [TranslationCardHeaderMetrics.sourceToggleLeastCardWidth]
 * (the side card beside a vertical column) has 更多 where 原文 would be, on
 * the left, with 原文 first among its entries ([sourceMenuEntry]), so the
 * grabber clears one 44 target on each side; a wider one with no reading has
 * nothing on the left.
 *
 * 2.6.0: the header is a band of [tone]'s colour, which changes with the
 * same spring as the body. A card with a reading ([source]) has 原文
 * ([TranslationCardSourceToggle]) in the same 44dp. Its text stops growing at
 * [TranslationCardHeaderMetrics.TEXT_SCALE_CAP], so the band keeps its 44dp
 * and its grabber.
 */
private class ReaderMenuAnchor {
    var coordinates: LayoutCoordinates? = null
}

/** A dropdown anchored just to 更多 hides the translation while the slider changes it.
 * Keep the actions on the roomier side of the entire card. Scroll on short screens. */
@Composable
private fun CardActions(
    anchor: ReaderMenuAnchor?,
    expanded: Boolean,
    dismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    if (anchor != null && !expanded) return
    val coordinates = anchor?.coordinates?.takeIf { it.isAttached }
    if (coordinates == null) {
        val pageDensity = LocalDensity.current
        DropdownMenu(expanded = expanded, onDismissRequest = dismiss, shape = RoundedCornerShape(18.dp),
            containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp, shadowElevation = 6.dp) {
            CompositionLocalProvider(LocalDensity provides pageDensity) {
                Column(Modifier.width(248.dp)) { content() }
            }
        }
        return
    }
    val card = coordinates.boundsInWindow()
    val root = coordinates.findRootCoordinates().boundsInWindow()
    val density = LocalDensity.current
    // iOS `ReaderWindowLayout` compact menu: 248 wide, 10 clear of the window, 18 corners.
    val gap = with(density) { 10.dp.roundToPx() }
    val inset = with(density) { 48.dp.roundToPx() }
    val above = card.top - root.top - inset - gap
    val below = root.bottom - inset - card.bottom - gap
    val onTop = above > below
    val height = with(density) { maxOf(above, below).toDp().coerceAtLeast(92.dp) }
    val position = remember(card, onTop, gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                popupContentSize: IntSize
            ): IntOffset {
                val x = card.center.x.toInt() - popupContentSize.width / 2
                val y = if (onTop) card.top.toInt() - gap - popupContentSize.height
                        else card.bottom.toInt() + gap
                return IntOffset(
                    x.coerceIn(gap, maxOf(gap, windowSize.width - popupContentSize.width - gap)),
                    y.coerceIn(gap, maxOf(gap, windowSize.height - popupContentSize.height - gap))
                )
            }
        }
    }
    Popup(popupPositionProvider = position, onDismissRequest = dismiss,
        properties = PopupProperties(focusable = true)) {
        // A popup is a window of its own, which would take the system's density
        // back (see JerreaderDialog); keep the one the card is drawn with.
        CompositionLocalProvider(LocalDensity provides density) {
            Surface(shape = RoundedCornerShape(18.dp), shadowElevation = 6.dp,
                modifier = Modifier.width(248.dp).heightIn(max = height)) {
                Column(Modifier.verticalScroll(rememberScrollState())) { content() }
            }
        }
    }
}

@Composable
private fun TranslationCardHeader(
    menuGroups: List<TranslationMenuGroup>,
    menuHeader: (@Composable () -> Unit)?,
    menuAnchor: ReaderMenuAnchor?,
    favorite: (() -> Unit)?,
    favorited: Boolean,
    captionParts: List<CardCaptionPart>,
    tone: CardBandTone,
    source: TranslationCardSource?,
    onDismiss: () -> Unit,
    onDrag: ((Float, Float) -> Unit)?,
    onDraggingChange: ((Boolean) -> Unit)?,
    onDragEnd: ((Float, Float, Float, Float) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val metrics = TranslationCardHeaderMetrics
    val palette = jerreaderPalette
    val reduceMotion = LocalJerreaderReduceMotion.current
    var menuExpanded by remember { mutableStateOf(false) }
    val band by animateColorAsState(
        targetValue = bandColor(tone, palette),
        animationSpec = if (reduceMotion) JerreaderMotion.reduced() else JerreaderMotion.stateChange(),
        label = "cardBand"
    )
    val density = LocalDensity.current
    val capped = remember(density) { Density(density.density, minOf(density.fontScale, metrics.TEXT_SCALE_CAP)) }
    CompositionLocalProvider(LocalDensity provides capped) {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxWidth()
                .height(metrics.height)
                .drawBehind { drawRect(band) }
        ) {
            val reading = source?.takeIf { it.hasReading }
            val wide = metrics.headerHoldsSourceToggle(maxWidth)
            // 2.6.1: a card too narrow for 原文 in the header offers it first in 更多.
            val handleOffset = if (favorite == null) 0.dp else (-22).dp
            val main = buildList {
                if (reading != null && !wide) add(sourceMenuEntry(reading))
                addAll(menuGroups.first().entries)
            }
            val secondary = buildList {
                addAll(menuGroups.drop(1))
                captionGroup(captionParts.filterNot { it.isDirection && source?.hasReading == true })?.let { add(it) }
            }
            if (onDrag != null) {
                WindowDragZone(
                    label = "移动翻译浮窗",
                    onDrag = onDrag,
                    onDraggingChange = onDraggingChange,
                    onDragEnd = onDragEnd,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(x = handleOffset)
                        .size(width = metrics.dragZoneWidth, height = metrics.dragZoneHeight)
                )
                // The 36×5 grabber that shows the card can be moved, centred
                // both ways in the header (2.8.0; the caption no longer needs
                // the middle).
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(x = handleOffset)
                        .size(width = metrics.grabberWidth, height = metrics.grabberHeight)
                        .background(
                            MaterialTheme.colorScheme.onSurface.copy(
                                alpha = if (palette.isDark) metrics.GRABBER_DARK_ALPHA else metrics.GRABBER_LIGHT_ALPHA
                            ),
                            CircleShape
                        )
                )
            }
            // What the card is about, for TalkBack, which does not open 更多 to
            // find it: one node at the grabber that draws nothing and has no
            // pointer input, so a drag through it reaches the drag zone.
            if (captionParts.isNotEmpty()) {
                val spoken = captionSpoken(captionParts)
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(x = handleOffset)
                        .size(width = metrics.grabberWidth, height = metrics.captionNodeHeight)
                        .testTag("translation-card-caption")
                        .clearAndSetSemantics { contentDescription = spoken }
                )
            }
            Row(
                modifier = Modifier
                    .matchParentSize()
                    // 2.9.0: 原文 reaches to the card's edge (its capsule is
                    // inset 10 inside its target); the narrow header's 更多
                    // keeps the 2.
                    .padding(
                        start = if (wide) 0.dp else metrics.horizontalPadding,
                        end = metrics.horizontalPadding
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val moreButton = @Composable {
                    Box {
                        TranslationCardIconButton(
                            icon = JerreaderIcon.MORE,
                            label = "更多翻译操作",
                            onClick = { menuExpanded = true },
                            tag = "translation-card-more"
                        )
                        CardActions(menuAnchor, menuExpanded, { menuExpanded = false }) {
                            var more by remember { mutableStateOf(false) }
                            if (more) {
                                TranslationCardMenuRow(
                                    title = "返回",
                                    icon = JerreaderIcon.CHEVRON_LEFT,
                                    onClick = { more = false }
                                )
                                JerreaderDivider(color = palette.line)
                                TranslationCardMenu(secondary) { menuExpanded = false }
                            } else {
                                // A fixed width: a menu sizes itself to its widest row, and a slider has none.
                                if (menuHeader != null) Box(Modifier.width(248.dp)) { menuHeader() }
                                TranslationCardMenu(listOf(TranslationMenuGroup(main))) { menuExpanded = false }
                                if (secondary.isNotEmpty()) {
                                    TranslationCardMenuRow(
                                        title = "其他操作",
                                        icon = null,
                                        trailing = JerreaderIcon.CHEVRON_FORWARD,
                                        modifier = Modifier.testTag("translation-menu-other"),
                                        onClick = { more = true }
                                    )
                                }
                            }
                        }
                    }
                }
                if (wide) {
                    if (reading != null) {
                        TranslationCardSourceToggle(
                            isExpanded = reading.isExpanded,
                            onToggle = reading.onToggleExpanded,
                            leadingInset = metrics.sourceToggleVisualInset
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (favorite != null) {
                        TranslationCardIconButton(
                            icon = if (favorited) JerreaderIcon.STAR_FILLED else JerreaderIcon.STAR_OUTLINE,
                            label = if (favorited) "取消收藏译文" else "收藏译文",
                            onClick = favorite,
                            tag = "translation-favorite",
                            // iOS: the symbol at body size, the others at 15.
                            glyph = 18.dp
                        )
                    }
                    moreButton()
                } else {
                    moreButton()
                    Spacer(Modifier.weight(1f))
                }
                TranslationCardIconButton(
                    icon = JerreaderIcon.CLOSE,
                    label = "关闭翻译",
                    onClick = onDismiss,
                    tag = "translation-card-close",
                    circle = metrics.closeCircle
                )
            }
        }
    }
}

/**
 * 原文 in 更多 (2.6.1) on a card too narrow to hold it in the header: 展开原文
 * or 收起原文, as iOS's menu.
 */
private fun sourceMenuEntry(source: TranslationCardSource) = TranslationMenuEntry.Action(
    title = if (source.isExpanded) "收起原文" else "展开原文",
    icon = JerreaderIcon.QUOTE_OPENING,
    identifier = "translation-menu-source-toggle",
    run = source.onToggleExpanded
)

/**
 * The translation, or the loading or failure state, with its iOS padding,
 * then whatever a comic opened from 更多 under it (让 AI 看图; AI answers open
 * in their own sheet since 2.5.0). A new phase fades in and grows from 98.5%
 * at the top; the body the card opened with is already covered by the
 * card's own reveal.
 *
 * 2.6.0: loading is [TranslationSkeleton]; a failure or an empty translation
 * offers ↻ 重新翻译 (or 翻译设置) right under its message
 * ([TranslationFailureContent]); a translation still being written ends in
 * the ink dot of [TranslationCardText]. A comic's open 原文 ([sourceSection])
 * comes between the translation and 让 AI 看图; [showsPhase] false (输入原文)
 * leaves only it.
 */
@Composable
private fun TranslationCardBody(
    state: TranslationCardState,
    loadingDetail: String,
    loadingTitle: String,
    translationContent: (@Composable (TranslationCardState.Success) -> Unit)?,
    belowTranslation: (@Composable () -> Unit)?,
    compactFailure: Boolean,
    isRetryCoolingDown: Boolean,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    showsPhase: Boolean = true,
    sourceSection: (@Composable () -> Unit)? = null,
    scrollProbe: TranslationCardScrollProbe? = null,
    inkSample: Float? = null
) {
    val phase = phaseIdentity(state)
    var pending by remember { mutableStateOf<String?>(null) }
    val hasInk = state is TranslationCardState.Success && state.result.translatedText.isNotBlank()
    SideEffect {
        pending = if (state is TranslationCardState.Loading && showsPhase) state.sourceText
            else if (hasInk || state is TranslationCardState.Failure) null else pending
    }
    val openingPhase = remember { phase }
    val reduceMotion = LocalJerreaderReduceMotion.current
    // A new phase starts at the top again, as when the whole body was keyed;
    // not while 原文 is open, which keeps its place (and 修订 its field) in view.
    val scrollState = key(if (sourceSection != null) SourceSectionScrollKey else phase) { rememberScrollState() }
    if (scrollProbe != null) SideEffect { scrollProbe.state = scrollState }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .windowFootFade(scrollState)
            .verticalScroll(scrollState)
            .steppedWindowText(LocalReaderWindowSized.current)
            .padding(
                start = JerreaderSpacing.md, end = JerreaderSpacing.md, top = 2.dp,
                bottom = when {
                    compactFailure -> 0.dp
                    sourceSection == null && belowTranslation == null && state is TranslationCardState.Success &&
                        (state.isStreaming || state.result.translatedText.isNotBlank()) -> 8.dp
                    else -> 14.dp
                }
            ),
        verticalArrangement = Arrangement.spacedBy(if (compactFailure) 4.dp else 10.dp)
    ) {
        if (showsPhase) key(phase) {
            // A streaming success keeps its phase. Capture the preceding loading
            // request only once and never restart on later chunks.
            val reveal = remember(hasInk) { hasInk && pending == state.sourceText && !reduceMotion }
            val ink = remember(hasInk) { Animatable(if (reveal) inkSample ?: 0f else 1f) }
            val entrance = remember { Animatable(if (phase == openingPhase || reveal || reduceMotion) 1f else 0f) }
            LaunchedEffect(hasInk, reduceMotion) {
                if (reduceMotion) {
                    ink.snapTo(1f)
                    entrance.snapTo(1f)
                } else if (reveal && inkSample == null) {
                    ink.animateTo(1f, androidx.compose.animation.core.tween(240, easing = androidx.compose.animation.core.LinearEasing))
                } else if (entrance.value < 1f) {
                    entrance.animateTo(1f, JerreaderMotion.stateChange())
                }
            }
            Column(
                modifier = Modifier
                    .graphicsLayer {
                        val value = entrance.value
                        alpha = value.coerceIn(0f, 1f)
                        if (!reduceMotion) {
                            val scale = 0.985f + 0.015f * value
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0.5f, 0f)
                        }
                    }
                    .fillMaxWidth()
                    .then(if (ink.value < 1f && !reduceMotion) translationInk(ink.value) else Modifier),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (state) {
                    is TranslationCardState.Loading -> TranslationSkeleton(detail = loadingDetail, title = loadingTitle)

                    is TranslationCardState.Success -> {
                        if (!state.isStreaming && state.result.translatedText.isBlank()) {
                            TranslationFailureContent(
                                message = "译文内容为空。",
                                canRetry = true,
                                retryEnabled = !isRetryCoolingDown,
                                onRetry = onRetry,
                                onOpenSettings = onOpenSettings
                            )
                        } else if (translationContent != null) {
                            translationContent(state)
                        } else {
                            TranslationCardText(
                                text = state.result.translatedText,
                                isStreaming = state.isStreaming,
                                language = state.result.targetLanguage
                            )
                        }
                    }

                    is TranslationCardState.Failure -> TranslationFailureContent(
                        message = state.message,
                        canRetry = state.canRetry,
                        retryEnabled = !isRetryCoolingDown,
                        onRetry = onRetry,
                        onOpenSettings = onOpenSettings
                    )
                }
            }
        }
        // Not part of the phase: they keep their place and do not fade in
        // again when the translation arrives.
        sourceSection?.invoke()
        belowTranslation?.invoke()
    }
}

/** The body's scroll while 原文 is open, kept across the phases. */
private const val SourceSectionScrollKey = "translation-card-source-scroll"

/**
 * One line of what the card is about (2.8.0): [text] as 更多 shows it, in
 * full, and [spoken] as TalkBack reads it (the direction 「日语 → 简体中文」
 * is read 「日语译为简体中文」).
 */
internal class CardCaptionPart(
    val text: String,
    val spoken: String,
    /** The language direction, which 更多 leaves out on a card with a reading (iOS `translate`). */
    val isDirection: Boolean = false,
    /** The row's icon, iOS `CaptionPart.systemImage`. */
    val icon: JerreaderIcon? = null
)

/**
 * The caption's parts (2.5.0 as a line in the header, since 2.8.0 the first
 * group of 更多), as iOS `captionParts`: the direction (翻译未完成 after a
 * failure, the pieces of [directionOverride] on a comic's sound effect,
 * 输入原文 for 手输 before anything is translated) and who translated once
 * the whole translation is in. How often a word was looked up is in 词条详情,
 * not here (as iOS). A comic's reading is in its 原文 section since 2.6.0 ([TranslationCardSource]).
 */
internal fun cardCaptionParts(
    state: TranslationCardState,
    requestSource: LanguageCode?,
    requestTarget: LanguageCode?,
    directionOverride: String?,
    isTypedEntry: Boolean = false
): List<CardCaptionPart> {
    if (isTypedEntry) return listOf(CardCaptionPart("输入原文", "输入原文", icon = JerreaderIcon.KEYBOARD))
    return buildList {
        if (directionOverride != null) {
            // 「拟声词 · 词典」: one row each, and nothing else (as iOS: the
            // sound card says only what it is).
            directionOverride.split(" · ").map(String::trim).filter(String::isNotEmpty).forEach { piece ->
                val icon = when (piece) {
                    "拟声词" -> JerreaderIcon.WAVEFORM
                    "词典" -> JerreaderIcon.DICTIONARY
                    else -> JerreaderIcon.TRANSLATE
                }
                add(CardCaptionPart(piece, piece, icon = icon))
            }
            return@buildList
        } else {
            directionPart(state, requestSource, requestTarget)?.let { add(it) }
            val finished = (state as? TranslationCardState.Success)?.takeUnless { it.isStreaming }
            finished?.result?.answerSource?.modelName?.trim()?.takeIf(String::isNotEmpty)?.let { name ->
                add(CardCaptionPart("来源：$name", "来源：$name", icon = JerreaderIcon.CPU))
            }
        }
    }
}

/** What TalkBack reads from the node over the grabber: every part, one line. */
internal fun captionSpoken(parts: List<CardCaptionPart>): String = parts.joinToString("，") { it.spoken }

/**
 * The first group of 更多 (2.8.0): one line a part, full text, not pressable;
 * null when the card has nothing to say yet.
 */
private fun captionGroup(parts: List<CardCaptionPart>): TranslationMenuGroup? =
    parts.takeIf { it.isNotEmpty() }?.let { shown ->
        TranslationMenuGroup(shown.map { TranslationMenuEntry.Note(it.text, maxLines = 2, spokenText = it.spoken, icon = it.icon) })
    }

/**
 * What a word's [hint] says after its 第 N 次查 (2.7.0):
 * 「上次 昨天 · 学习中 · 已排进今天的复习」 out of 「第 3 次查 · 上次 昨天 · 学习中 ·
 * 已排进今天的复习」, which the caption does not show. Null when there is no more.
 */
internal fun lookupHintTail(hint: String?): String? {
    val parts = hint?.split(" · ") ?: return null
    if (parts.size < 2) return null
    return parts.drop(1).joinToString(" · ").trim().takeIf(String::isNotEmpty)
}

/**
 * A round icon button of the header (iOS `ReaderCardIconButtonStyle`, circle
 * 28): the text colour at 6% (12% pressed) behind a high-contrast glyph, in a
 * 44dp target. Pressing shrinks it to 0.9.
 */
@Composable
internal fun TranslationCardIconButton(
    icon: JerreaderIcon,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** The test tag, the same as the iOS accessibility identifier (2.6.0). */
    tag: String? = null,
    circle: Dp = TranslationCardHeaderMetrics.buttonCircle,
    glyph: Dp = TranslationCardHeaderMetrics.buttonGlyph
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
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .size(metrics.buttonHitSize)
            .semantics { contentDescription = label }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(circle)
                .jerreaderPressScale(source, pressedScale = 0.9f)
                .drawBehind { drawCircle(fill) },
            contentAlignment = Alignment.Center
        ) {
            // iOS keeps the saved star in the text colour, like the other header buttons.
            JerreaderGlyph(icon, MaterialTheme.colorScheme.onSurface, Modifier.size(glyph))
        }
    }
}

/** The groups of 更多翻译操作, with a divider between each two. */
@Composable
internal fun TranslationCardMenu(groups: List<TranslationMenuGroup>, onDone: () -> Unit) {
    val line = jerreaderPalette.line
    groups.forEachIndexed { index, group ->
        if (index > 0) JerreaderDivider(color = line)
        group.heading?.let { title -> TranslationCardMenuHeading(title) }
        group.entries.forEach { entry ->
            when (entry) {
                is TranslationMenuEntry.Note -> TranslationCardMenuNote(entry)
                is TranslationMenuEntry.Action -> TranslationCardMenuItem(action = entry, onDone = onDone)
                is TranslationMenuEntry.Custom -> entry.content()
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

/** A line that only says something: footnote, secondary, its icon first (iOS `cardCaptionMenuSection`). */
@Composable
private fun TranslationCardMenuNote(note: TranslationMenuEntry.Note) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 280.dp)
            .heightIn(min = 28.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        note.icon?.let { JerreaderGlyph(it, jerreaderPalette.secondaryText, Modifier.size(16.dp)) }
        Text(
            text = note.text,
            modifier = note.spokenText?.let { spoken -> Modifier.semantics { contentDescription = spoken } } ?: Modifier,
            style = MaterialTheme.typography.bodySmall,
            color = jerreaderPalette.secondaryText,
            maxLines = note.maxLines,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * One row of 更多 (iOS `ReaderWindowMenuButtonStyle`): 44 high, 16 in from the
 * sides, the icon (when there is one) and the title in body text; [trailing]
 * sits at the far end.
 */
@Composable
private fun TranslationCardMenuRow(
    title: String,
    icon: JerreaderIcon?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    trailing: JerreaderIcon? = null
) {
    val ink = if (enabled) tint else MaterialTheme.colorScheme.plainTertiary
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        icon?.let { JerreaderGlyph(it, ink, Modifier.size(20.dp)) }
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = ink)
        trailing?.let { JerreaderGlyph(it, ink, Modifier.size(16.dp)) }
    }
}

@Composable
private fun TranslationCardMenuItem(action: TranslationMenuEntry.Action, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val tagged = (action.identifier?.let { modifier.testTag(it) } ?: modifier).let { tagged ->
        action.checked?.let { checked ->
            tagged.semantics { toggleableState = ToggleableState(checked) }
        } ?: tagged
    }
    TranslationCardMenuRow(
        title = action.title,
        // A toggle has no icon, as an iOS menu Toggle; it gets a check while it is on.
        icon = action.icon,
        onClick = {
            onDone()
            action.run()
        },
        modifier = tagged,
        enabled = action.enabled,
        tint = if (action.destructive) jerreaderPalette.vermilion else MaterialTheme.colorScheme.onSurface,
        trailing = if (action.checked == true) JerreaderIcon.CHECK else null
    )
}

/**
 * 更多翻译操作 (2.5.0: at most eight entries on a book's card, down from
 * seventeen), in the order iOS uses, each group only when it has entries:
 * - the card's own entries (a comic's 原文修订, 只读到部分 with 查看这一块原图 and
 *   调整范围, 让 AI 看图, 这不是字);
 * - 译文: 收藏, 复制, 朗读;
 * - the passage: AI 解读, 划线与笔记, 查词典 (a word's or a comic's card),
 *   加入生词本 and, for a sentence a page edge cut, 扩展跨页句段;
 * - 日语注音, after a failure the other source languages and 翻译设置, then 重新翻译.
 *
 * What the card is about (the direction, who translated) is
 * the group above them (2.8.0). 句子结构, 读懂这段, 省略与指代 and
 * AI 阅读透镜 became AI 解读, which opens the explanation sheet; 直译对照,
 * 追问, 语境查词 / 修改词语 and 查看翻译来源 are gone.
 */
private fun translationMenuGroups(
    state: TranslationCardState,
    subjectEntries: List<TranslationMenuEntry>,
    selectionEntries: List<TranslationMenuEntry>,
    previousEncounterRow: (@Composable () -> Unit)?,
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
                        // iOS `star.fill` / `star`.
                        icon = if (favorited) JerreaderIcon.STAR_FILLED else JerreaderIcon.STAR_OUTLINE,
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
    }
    val speech = buildList<TranslationMenuEntry> {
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
    }
    val learning = buildList<TranslationMenuEntry> {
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
        previousEncounterRow?.let { add(TranslationMenuEntry.Custom(it)) }
    }
    val expansion = buildList<TranslationMenuEntry> {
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
                    title = "译文注音",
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
            add(TranslationMenuEntry.Action("翻译设置", JerreaderIcon.GEAR_OUTLINE, run = onOpenSettings))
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
    fun TranslationMenuEntry.id() = (this as? TranslationMenuEntry.Action)?.identifier
    val main = translation + passage.filterNot {
        it.id() == "translation-menu-annotate" && onLookUpWord != null
    }
    // 其他操作 in iOS's order (`secondaryActions`), with its dividers: what is
    // done with the passage, then what is asked for again, then the comic's block.
    val extra = passage.filterNot { it in main } + selectionEntries + learning + speech + expansion
    return listOf(TranslationMenuGroup(main)) +
        listOf(extra, request, subjectEntries).filter { it.isNotEmpty() }.map { TranslationMenuGroup(it) }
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
): CardCaptionPart? = when (state) {
    is TranslationCardState.Loading -> requestTarget?.let { target ->
        CardCaptionPart(directionText(requestSource, target), spokenDirection(requestSource, target), true, JerreaderIcon.TRANSLATE)
    }
    is TranslationCardState.Success -> CardCaptionPart(
        directionText(state.result.sourceLanguage, state.result.targetLanguage),
        spokenDirection(state.result.sourceLanguage, state.result.targetLanguage),
        true,
        JerreaderIcon.TRANSLATE
    )
    is TranslationCardState.Failure -> CardCaptionPart("翻译未完成", "翻译未完成", icon = JerreaderIcon.EXCLAMATION_CIRCLE)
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
private fun languageName(language: LanguageCode): String = TranslationCardLanguagePolicy.name(language)


/**
 * 底部渐隐 (2.10.0, as iOS `ReaderWindowFootFade`): while there is more below
 * what the body shows, its last 22dp fade out, so a line cut by the window's
 * edge reads as "more below" and not as a clipped last line. Nothing fades
 * once the end is in view.
 */
internal fun Modifier.windowFootFade(scrollState: androidx.compose.foundation.ScrollState): Modifier =
    this
        .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            if (scrollState.canScrollForward) {
                val fade = 22.dp.toPx().coerceAtMost(size.height)
                drawRect(
                    brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                        colors = listOf(Color.Black, Color.Transparent),
                        startY = size.height - fade,
                        endY = size.height
                    ),
                    topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - fade),
                    size = androidx.compose.ui.geometry.Size(size.width, fade),
                    blendMode = androidx.compose.ui.graphics.BlendMode.DstIn
                )
            }
        }


/** Clip only while the first letters replace the bars. The existing selectable
 * paragraph stays mounted; no drawing or input layer survives the transition. */
@Composable
private fun translationInk(fraction: Float): Modifier {
    val shade = MaterialTheme.colorScheme.onSurface.copy(alpha = if (jerreaderPalette.isDark) 0.10f else 0.07f)
    return Modifier.drawWithContent {
        val edge = minOf(51.dp.toPx(), size.height)
        val x = size.width * fraction
        val visible = Path().apply {
            moveTo(0f, 0f)
            lineTo(x, 0f)
            lineTo(x, edge)
            lineTo(size.width, edge)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        clipPath(visible) { this@drawWithContent.drawContent() }
        val radius = CornerRadius(6.dp.toPx())
        for (index in 0..1) {
            val width = size.width * (if (index == 0) 1f else 0.62f) - x
            if (width > 0) drawRoundRect(shade, Offset(x, (6f + index * 25.5f).dp.toPx()),
                Size(width, 12.dp.toPx()), radius)
        }
    }.layout { child, limits ->
        val text = child.measure(limits)
        // Loading has a 44 dp body and 6 dp more bottom padding than a result.
        val initial = 50.dp.toPx()
        val height = (initial + (text.height - initial) * fraction).toInt().coerceIn(limits.minHeight, limits.maxHeight)
        layout(text.width, height) { text.placeRelative(0, 0) }
    }
}
