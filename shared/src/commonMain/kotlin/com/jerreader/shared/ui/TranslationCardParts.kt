package com.jerreader.shared.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.library.ReaderWindowSettings
import com.jerreader.shared.translation.ReaderTextNormalizer
import kotlinx.coroutines.delay

// The foreground alone may need contrast when the page remains legible
// through it. Do not tint the space between glyphs or clamp the paper.
internal val LocalCardInkEdge = compositionLocalOf { Color.Transparent }

// The 2.6.0 pieces of the floating translation card (docs: CARD_REDESIGN):
// the frame both readers share, a comic's 原文 (the header's toggle and the
// section under the translation, with 注音 and 修订), the skeleton, the
// failure with its own 重新翻译, the streaming ink dot and 原文修订 in that
// section. iOS draws the same in ReaderTranslationOverlay and
// ComicCardViews.swift (ReaderComicSourceSection, ReaderComicSourceEditor).

/**
 * What a comic card read off the page (2.6.0). The header keeps a book
 * card's caption and gets 原文 before 关闭 ([onToggleExpanded]); open, a
 * section under the translation shows the reading over as many lines as it
 * takes, with its 拟声词 / 部分 / 已修订 labels, then 注音 and 修订
 * ([onRevise], 原文修订, which edits it in that section). A book card has none.
 * 2.9.0: [languages] adds the 语言 row under the reading (a book's card has
 * 原文 too, since 2.6.1).
 */
class TranslationCardSource(
    val text: String,
    /** The language it was read in: its glyphs follow it (Japanese kanji, not Chinese forms). */
    val language: LanguageCode?,
    /** Only part of the block was read: 部分 on a gold wash. */
    val isPartial: Boolean = false,
    /** The text is the reader's 原文修订 kept for this book: 已修订 on a jade wash. */
    val isRevised: Boolean = false,
    /** A sound effect looked up in the dictionary: 拟声词. */
    val isSoundEffect: Boolean = false,
    /** Whether the section is open; 修订 opens it too. The caller closes it with the card. */
    val isExpanded: Boolean = false,
    /** 原文 in the header: opens or closes the section. */
    val onToggleExpanded: () -> Unit = {},
    /** 注音 is on: [furigana] in place of the plain reading. */
    val showsFurigana: Boolean = false,
    /** 注音; null where it is not offered. */
    val onToggleFurigana: (() -> Unit)? = null,
    /** The reading with kana over it, drawn by the app from its dictionary. */
    val furigana: (@Composable () -> Unit)? = null,
    /** 修订; null when the reading cannot be revised. */
    val onRevise: (() -> Unit)? = null,
    /**
     * The 语言 row (2.9.0), between the reading and 注音 / 修订: the source and
     * target language of this card, changed for this card alone. Null shows none.
     */
    val languages: TranslationCardLanguages? = null,
    /** 点词对照 (2.10.0): taps on the reading, the washes, the one-line hint. Null (修订, 输入原文) leaves the reading plain. */
    val alignment: SourceAlignment? = null
) {
    /** 原文 shows in the header only for a reading (输入原文 has none yet). */
    val hasReading: Boolean get() = text.isNotBlank()

    /** 注音 is for a Japanese reading, with a way to draw it. */
    val offersFurigana: Boolean
        get() = hasReading && language == LanguageCode.JAPANESE && furigana != null && onToggleFurigana != null
}

/**
 * 点词对照 on a card (2.10.0): [highlights] are UTF-16 ranges of the reading as the card shows it
 * ([ReaderTextNormalizer.normalized] of the source text), [onTap] gets a tapped offset, [onCompare] the
 * selected range from the menu's 对照, [noCorrespondenceLine] is the small line under the reading
 * ("这个词在译文里没有单独对应"), shown once per card.
 */
class SourceAlignment(
    val highlights: List<IntRange>,
    val onTap: (Int) -> Unit,
    val onCompare: (Int, Int) -> Unit,
    val noCorrespondenceLine: String? = null
)

/**
 * 修订 in the 原文 section (2.6.0): while it is passed, the section's title
 * row offers 取消 and the reading gives way to the block's picture, the
 * field, what becomes of it and 重新翻译 (输入原文 and 翻译 for 手输). The
 * caller keeps [draft]; the card only reports changes.
 */
class TranslationSourceEditorState(
    val draft: String,
    /** What the card read when the edit began; empty for 手输. */
    val original: String,
    /** Whether what is sent is kept as this block's 原文修订 (the block has a place). */
    val remembers: Boolean,
    /** 手输: nothing was read, the reader types it. */
    val isManualEntry: Boolean,
    /** Only part of the block was read: the note asks for the missing characters. */
    val isPartial: Boolean = false,
    val language: LanguageCode? = null,
    /** Whether the block has a picture at all (a place on the page). */
    val hasPicture: Boolean = false,
    /** The block's picture; null until it is cut out. */
    val picture: ImageBitmap? = null,
    /** A vertical block gets a taller strip (80 against 56). */
    val isVerticalBlock: Boolean = false,
    /** Opens the block's picture full size (原图). */
    val onShowPicture: (() -> Unit)? = null,
    val onChange: (String) -> Unit,
    val onCommit: () -> Unit,
    val onCancel: () -> Unit
) {
    /** 重新翻译 waits for text, and for something other than what was read. */
    val canCommit: Boolean
        get() = draft.isNotBlank() && draft.trim() != original.trim()

    val title: String get() = if (isManualEntry) "输入原文" else "原文修订"

    val commitTitle: String get() = if (isManualEntry) "翻译" else "重新翻译"

    /** The line under the field: what becomes of what is typed. */
    val note: String
        get() {
            // The same lines as iOS `ReaderComicSourceRevision.note`.
            return when {
                !remembers -> "只翻译这次输入的文字，不会记在这本书里。"
                isManualEntry -> "这里没认出字。输入的原文会记在这本书里，下次点到这里直接用。"
                isPartial -> "只读到部分，把缺的字补上。改好的原文会记在这本书里。"
                else -> "改好的原文会记在这本书里，下次点到这里直接用。"
            }
        }
}

/**
 * The surface under the floating cards (2.6.0, shared by the book and comic
 * readers): radius 20, since 2.9.0 liquid glass in the paper colour
 * ([GlassRole.Card]) with its own 0.5dp edge, the whole card (its buttons stay
 * solid, not glass on glass). The book reader's card has no backdrop to blur
 * (the page is a WebView), so there it is the paper at 92%; the comic
 * reader's blurs the page, under the paper at 25% (2.10.0 窗口不透明度, [windowOpacity]). On light paper it keeps the e3 shadow (none while
 * dragged); on dark the raised paper #20242A. It appears with
 * [jerreaderReveal], rising by [rise] (negative: coming down towards what it
 * is about).
 */
@Composable
fun TranslationCardSurface(
    modifier: Modifier,
    dragging: Boolean = false,
    rise: Dp = 12.dp,
    /**
     * 窗口不透明度 (2.10.0): the stored number, null when it was never moved. The
     * paper is laid over the blur (or, where nothing blurs, over the page) at
     * [ReaderWindowSettings.resolvedOpacity] of it; the text is always opaque.
     */
    windowOpacity: Double? = null,
    blurLevel: Int = 2,
    /** The reader's own window size (3.0.0 SPEC 9.8), told to the card inside; null: automatic. */
    sized: ReaderWindowSized? = null,
    /** Drawn over the card and not clipped by it: the corners that resize the window. */
    corners: (@Composable BoxScope.() -> Unit)? = null,
    /**
     * 3.0.0 SPEC 9.3: the tapped character, px in the root of this composition. Given, the window
     * grows out of it in place of the plain reveal.
     */
    origin: (() -> Offset?)? = null,
    content: @Composable () -> Unit
) {
    val palette = jerreaderPalette
    val appear = if (origin != null) rememberReaderWindowAppear() else null
    val shape = RoundedCornerShape(JerreaderRadius.card)
    val row = remember(appear) { { index: Int -> appear?.row(index) ?: 1f } }
    val blurred = blurLevel > 0 && surfaceHasBlur()
    val paper = translationCardPaper(palette)
    val alpha = ReaderWindowSettings.resolvedOpacity(windowOpacity, blurred).toFloat()
    val edge = if (blurred || alpha >= 0.75f) Color.Transparent
        else paper.copy(alpha = 1f - alpha / 0.75f)
    Box(
        modifier = if (appear != null && origin != null) modifier.readerWindowAppear(appear, origin)
            else modifier.jerreaderReveal(order = 0, rise = rise),
        propagateMinConstraints = true
    ) {
        // dropShadow also paints the inside of the shape. With a clear
        // card this used to tint even a white page. Clip only the shadow
        // sibling, leaving the backdrop, paper, ink and controls untouched.
        if (!palette.isDark && !dragging) {
            Box(
                Modifier.matchParentSize()
                    .drawWithCache {
                        val outline = shape.createOutline(size, layoutDirection, this)
                        val interior = Path().apply { addOutline(outline) }
                        onDrawWithContent {
                            clipPath(interior, ClipOp.Difference) {
                                this@onDrawWithContent.drawContent()
                            }
                        }
                    }
                    .jerreaderOutsideShadow(JerreaderGlassShadow.WINDOW, shape)
            )
        }
        Surface(
            modifier = Modifier.glassSurface(
                shape,
                GlassRole.Card,
                paper,
                paperAlpha = alpha,
                blurLevel = blurLevel
            ),
            shape = shape,
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface
        ) {
            CompositionLocalProvider(
                LocalCardInkEdge provides edge, LocalReaderWindowSized provides sized,
                LocalReaderWindowRow provides row, content = content
            )
        }
        // The box above hands its minimum size on to what it holds, and a 44dp target would
        // be stretched over the whole card (its buttons and its text with it).
        if (corners != null) Box(Modifier.matchParentSize(), content = corners)
    }
}

/** The card's paper: DESIGN_2.0's raised paper in the dark, where it floats over the page. */
internal fun translationCardPaper(palette: JerreaderColors): Color =
    if (palette.isDark) palette.raisedPaper else palette.paper

/** The glyph forms a text in [language] is drawn with. */
internal fun cardLocale(language: LanguageCode?): LocaleList? = when (language) {
    LanguageCode.JAPANESE -> LocaleList("ja")
    LanguageCode.CHINESE_SIMPLIFIED -> LocaleList("zh-CN")
    LanguageCode.ENGLISH -> LocaleList("en")
    null -> null
}

/**
 * The translation in the card's body (17sp on a 25.5 line), with an accent
 * ink dot after the last character while it is still being written (2.6.0):
 * it pulses 0.35↔1 over 0.9 s and fades out in 0.18 s once the text is
 * whole; with reduced motion it stays still. TalkBack reads 译文：…. 2.8.0:
 * Chinese and Japanese are justified to both edges and a long press selects
 * any part ([CardParagraphText]); [language] is the translation's.
 */
@Composable
fun TranslationCardText(
    text: String,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
    language: LanguageCode? = null,
    /** 点词对照: where the tapped word of 原文 is in this text (UTF-16 ranges), washed in the accent. */
    highlights: List<IntRange> = emptyList(),
    /** 点词对照 is waiting for the model: a small spinner at the top right. */
    waiting: Boolean = false
) {
    val reduceMotion = LocalJerreaderReduceMotion.current
    val presence by animateFloatAsState(
        targetValue = if (isStreaming) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "inkDotPresence"
    )
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(isStreaming, reduceMotion) {
        pulse.snapTo(1f)
        if (!isStreaming || reduceMotion) return@LaunchedEffect
        // A repeating animation at a zero duration scale would flicker every frame.
        if ((coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) <= 0f) return@LaunchedEffect
        pulse.animateTo(
            targetValue = 0.35f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = FastOutSlowInEasing), RepeatMode.Reverse)
        )
    }
    val showsDot = isStreaming || presence > 0f
    Box(modifier) {
        CardParagraphText(
            text = text,
            language = language,
            accessibilityText = "译文：$text",
            modifier = Modifier,
            isTranslation = true,
            // Read where the dot is drawn, so a pulse redraws the dot and nothing else.
            inkDotAlpha = if (showsDot) ({ (pulse.value * presence).coerceIn(0f, 1f) }) else null,
            highlights = highlights
        )
        if (waiting) {
            androidx.compose.material3.CircularProgressIndicator(
                modifier = Modifier.align(Alignment.TopEnd).size(12.dp).testTag("translation-card-align-spinner"),
                strokeWidth = 1.5.dp,
                color = jerreaderPalette.accent
            )
        }
    }
}

/**
 * While the translation loads (2.6.0), as iOS `ReaderCardSkeleton`: two
 * skeleton lines the shape of a translation (100% and 62%, 12 high) in a 44
 * box, a sweep of light across them only after 0.5 s, and [detail] in their
 * place after 2 s. TalkBack reads [title].
 */
@Composable
internal fun TranslationSkeleton(detail: String, title: String, modifier: Modifier = Modifier) {
    val palette = jerreaderPalette
    val reduceMotion = LocalJerreaderReduceMotion.current
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = if (palette.isDark) 0.10f else 0.07f)
    val paper = translationCardPaper(palette)
    var sweeping by remember { mutableStateOf(false) }
    var showsDetail by remember { mutableStateOf(false) }
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(500)
        sweeping = !reduceMotion && (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f
        delay(1_500)
        showsDetail = detail.isNotBlank()
    }
    LaunchedEffect(sweeping) {
        if (!sweeping) return@LaunchedEffect
        sweep.animateTo(1f, infiniteRepeatable(tween(durationMillis = 1_200, easing = LinearEasing), RepeatMode.Restart))
    }
    val detailAlpha by animateFloatAsState(
        targetValue = if (showsDetail) 1f else 0f,
        animationSpec = tween(durationMillis = if (reduceMotion) 180 else 240),
        label = "skeletonDetail"
    )

    @Composable
    fun SkeletonLine(fraction: Float) {
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .height(SkeletonLineHeight)
                .drawBehind {
                    val corner = CornerRadius(size.height / 2f, size.height / 2f)
                    drawRoundRect(line, cornerRadius = corner)
                    if (sweeping) {
                        val band = size.width * 0.45f
                        val x = -band + sweep.value * (size.width + band)
                        drawRoundRect(
                            brush = Brush.linearGradient(
                                colors = listOf(paper.copy(alpha = 0f), paper.copy(alpha = 0.55f), paper.copy(alpha = 0f)),
                                start = Offset(x, 0f),
                                end = Offset(x + band, size.height)
                            ),
                            cornerRadius = corner
                        )
                    }
                }
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = SkeletonHeight)
            .clearAndSetSemantics { contentDescription = title.trimEnd('…') },
        contentAlignment = Alignment.CenterStart
    ) {
        if (showsDetail) {
            Text(
                detail,
                modifier = Modifier.graphicsLayer { alpha = detailAlpha },
                style = MaterialTheme.typography.labelMedium,
                color = palette.secondaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            Column(Modifier.fillMaxWidth().align(Alignment.TopStart)) {
                Spacer(Modifier.height(SkeletonLeading))
                SkeletonLine(1f)
                Spacer(Modifier.height(SkeletonGap))
                SkeletonLine(0.62f)
            }
        }
    }
}

/** A 12-high line centred on the 25.5 line of a translation: 6.75 above it, 13.5 to the next. */
private val SkeletonHeight = 44.dp
private val SkeletonLineHeight = 12.dp
private val SkeletonLeading = 6.dp
private val SkeletonGap = 13.5.dp

/**
 * A failure or an empty translation (2.6.0): the message in 15sp, then the
 * way out right under it — ↻ 重新翻译 when asking again can help, otherwise
 * 翻译设置 — instead of a line pointing at 更多. 4 apart, as iOS.
 */
@Composable
internal fun TranslationFailureContent(
    message: String,
    canRetry: Boolean,
    retryEnabled: Boolean,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(message, style = MaterialTheme.typography.bodyMedium)
        if (canRetry) {
            TranslationCardTextButton(
                title = "重新翻译",
                icon = JerreaderIcon.ARROW_CLOCKWISE,
                onClick = onRetry,
                enabled = retryEnabled,
                tag = "translation-card-retry"
            )
        } else {
            TranslationCardTextButton(
                title = "翻译设置",
                icon = null,
                onClick = onOpenSettings,
                tag = "translation-card-settings"
            )
        }
    }
}

/**
 * A text action in the card (2.6.0): 15sp semibold in the accent after a
 * 13dp glyph, pressed down to 0.97; 40% while it cannot be used. Compose
 * widens its touch target to the platform minimum around it. A switch that
 * is on ([isOn], 注音) sits on an accent-tint capsule drawn just outside the
 * label (8 either side, 3 above and below), so turning it on moves nothing.
 * [contentDescription] is what TalkBack reads instead of [title].
 */
@Composable
fun TranslationCardTextButton(
    title: String,
    icon: JerreaderIcon?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tag: String? = null,
    isOn: Boolean? = null,
    contentDescription: String? = null
) {
    val palette = jerreaderPalette
    val accent = palette.accent
    val reduceMotion = LocalJerreaderReduceMotion.current
    val source = remember { MutableInteractionSource() }
    val onness by animateFloatAsState(
        targetValue = if (isOn == true) 1f else 0f,
        animationSpec = if (reduceMotion) JerreaderMotion.reduced() else JerreaderMotion.stateChange(),
        label = "cardTextButtonOn"
    )
    val fill = palette.accentFill
    val spokenLabel = contentDescription
    Row(
        modifier = modifier
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .then(
                if (isOn == null) Modifier
                else Modifier.drawBehind {
                    if (onness <= 0f) return@drawBehind
                    val dx = 8.dp.toPx()
                    val dy = 3.dp.toPx()
                    val height = size.height + dy * 2
                    drawRoundRect(
                        color = fill.copy(alpha = fill.alpha * onness),
                        topLeft = Offset(-dx, -dy),
                        size = Size(size.width + dx * 2, height),
                        cornerRadius = CornerRadius(height / 2f, height / 2f)
                    )
                }
            )
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .semantics {
                spokenLabel?.let { this.contentDescription = it }
                if (isOn != null) stateDescription = if (isOn) "已打开" else "已关闭"
            }
            .clickable(
                interactionSource = source,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .jerreaderPressScale(source),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        icon?.let { JerreaderGlyph(it, accent, Modifier.size(13.dp)) }
        Text(
            title,
            color = accent,
            fontSize = 15.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

/** 翻译未完成's mark: a 12dp vermilion disc with a white "!" (iOS `exclamationmark.circle.fill`). */
@Composable
internal fun TranslationFailureMark(modifier: Modifier = Modifier) {
    val vermilion = jerreaderPalette.vermilion
    Canvas(modifier.size(12.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        drawCircle(vermilion, radius = size.minDimension / 2f, center = center)
        val stroke = size.width * 0.14f
        drawLine(
            Color.White,
            start = Offset(center.x, size.height * 0.26f),
            end = Offset(center.x, size.height * 0.56f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawCircle(Color.White, radius = stroke * 0.62f, center = Offset(center.x, size.height * 0.75f))
    }
}

/**
 * A small label of the 原文 section (2.6.0): 11sp semibold in the text colour
 * at 75% on a [fill] capsule 18 high, so even a gold wash keeps its contrast.
 * TalkBack reads [spoken] when it says more than [text] (部分: 只读到部分).
 */
@Composable
internal fun TranslationCardTag(text: String, fill: Color, modifier: Modifier = Modifier, spoken: String? = null) {
    Box(
        modifier = modifier
            .height(18.dp)
            .background(fill, CircleShape)
            .then(if (spoken != null) Modifier.clearAndSetSemantics { contentDescription = spoken } else Modifier)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
            fontSize = 11.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

/**
 * 原文 before 关闭 on a comic's card (2.6.0): 原文 and ⌄ (⌃ while open) in a
 * capsule [TranslationCardHeaderMetrics.sourceToggleHeight] high — the text
 * colour at 6% (12% pressed, as the 更多 and 关闭 circles) behind primary
 * words while closed, the accent tint behind the accent while open — in a 44
 * target. It sits in the header's row, so the card is no taller for it.
 *
 * 2.9.0: the capsule's left edge is [leadingInset] (10) from the card's edge,
 * as 关闭's circle is from the right one. The header gives the toggle the card's
 * own edge, so the target starts there and the first 8 of it is room around the
 * capsule. TalkBack reads 原文, 已展开 or 已收起.
 */
@Composable
internal fun TranslationCardSourceToggle(
    isExpanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    leadingInset: Dp = 0.dp
) {
    val metrics = TranslationCardHeaderMetrics
    val palette = jerreaderPalette
    val reduceMotion = LocalJerreaderReduceMotion.current
    val haptics = LocalHapticFeedback.current
    val toggle by rememberUpdatedState(onToggle)
    val source = remember { MutableInteractionSource() }
    val spec = if (reduceMotion) JerreaderMotion.reduced<Color>() else JerreaderMotion.stateChange<Color>()
    val tint by animateColorAsState(
        targetValue = if (isExpanded) palette.accent else MaterialTheme.colorScheme.onSurface,
        animationSpec = spec,
        label = "sourceToggleTint"
    )
    val pressed by source.collectIsPressedAsState()
    val fill by animateColorAsState(
        targetValue = if (isExpanded) {
            palette.accentFill
        } else {
            MaterialTheme.colorScheme.onSurface.copy(
                alpha = if (pressed) metrics.BUTTON_PRESSED_WASH_ALPHA else metrics.BUTTON_WASH_ALPHA
            )
        },
        animationSpec = spec,
        label = "sourceToggleFill"
    )
    Box(
        modifier = modifier
            .testTag("translation-card-source-toggle")
            .height(metrics.buttonHitSize)
            .widthIn(min = metrics.buttonHitSize + leadingInset)
            .clickable(interactionSource = source, indication = null, role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                toggle()
            }
            .clearAndSetSemantics {
                contentDescription = "原文"
                stateDescription = if (isExpanded) "已展开" else "已收起"
                role = Role.Button
                onClick(label = if (isExpanded) "收起原文" else "展开原文，可加注音、修订") {
                    toggle()
                    true
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            modifier = Modifier
                .padding(start = leadingInset)
                .height(metrics.sourceToggleHeight)
                .jerreaderPressScale(source, pressedScale = 0.92f)
                .drawBehind {
                    drawRoundRect(fill, cornerRadius = CornerRadius(size.height / 2f, size.height / 2f))
                }
                .padding(horizontal = metrics.sourceTogglePadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                "原文",
                style = MaterialTheme.typography.labelMedium.copy(lineHeight = 16.sp),
                fontWeight = FontWeight.SemiBold,
                color = tint,
                maxLines = 1,
                softWrap = false
            )
            JerreaderGlyph(
                if (isExpanded) JerreaderIcon.CHEVRON_UP else JerreaderIcon.CHEVRON_DOWN,
                tint,
                Modifier.size(9.dp)
            )
        }
    }
}

/**
 * 原文 under a comic card's translation (2.6.0), while 原文 is open or the
 * reading is being revised: a hairline ([showsHairline]: not over 输入原文,
 * which has no translation above it), the small title 原文 with 拟声词 /
 * 部分 / 已修订, the reading in its own glyphs over as many lines as it takes
 * (kana over it while 注音 is on), then 注音 and 修订. In 修订 the reading
 * gives way to [editor] and the title row offers 取消; the old content fades
 * out in 0.12 s and the new one in over 0.2 s from 6 lower, the size jumping
 * (the reader places the card from its measured frame). Opening it scrolls
 * it into view, 修订 the field and its 重新翻译, again when the keyboard
 * makes the card shorter. [cardMaxHeight]: the most the card may be.
 */
@Composable
internal fun TranslationCardSourceSection(
    source: TranslationCardSource,
    editor: TranslationSourceEditorState?,
    cardMaxHeight: Dp?,
    showsHairline: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = jerreaderPalette
    val reduceMotion = LocalJerreaderReduceMotion.current
    val enterRise = with(LocalDensity.current) { 6.dp.roundToPx() }
    val sectionRequester = remember { BringIntoViewRequester() }
    val editorRequester = remember { BringIntoViewRequester() }
    val editing = editor != null
    LaunchedEffect(editing, if (editing) cardMaxHeight else null) {
        // Once it is laid out (and the new content has started to fade in).
        delay(60)
        if (editing) editorRequester.bringIntoView() else sectionRequester.bringIntoView()
    }
    // The section fades in when it opens; it closes at once.
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        entrance.animateTo(1f, tween(durationMillis = if (reduceMotion) 180 else 200))
    }
    // The editor last shown, so it can still fade out once the caller has dropped it.
    val lastEditor = remember { arrayOfNulls<TranslationSourceEditorState>(1) }
    if (editor != null) lastEditor[0] = editor
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("translation-card-source-section")
            .bringIntoViewRequester(sectionRequester)
            .graphicsLayer { alpha = entrance.value.coerceIn(0f, 1f) }
            // The body's items are 10 apart; iOS has the hairline 8 under the translation.
    ) {
        if (showsHairline) {
            JerreaderDivider(color = palette.line)
            Spacer(Modifier.height(10.dp))
        }
        if (!editing) {
            TranslationCardSourceTitle(source)
            Spacer(Modifier.height(8.dp))
        }
        AnimatedContent(
            targetState = editing,
            transitionSpec = {
                val content = if (reduceMotion) {
                    fadeIn(tween(durationMillis = 180)) togetherWith fadeOut(tween(durationMillis = 180))
                } else {
                    (fadeIn(tween(durationMillis = 200, easing = LinearOutSlowInEasing)) +
                        slideInVertically(tween(durationMillis = 200, easing = LinearOutSlowInEasing)) { enterRise }) togetherWith
                        fadeOut(tween(durationMillis = 120, easing = FastOutLinearInEasing))
                }
                content using SizeTransform(clip = false) { _, _ -> snap() }
            },
            contentKey = { it },
            label = "cardSourceMode"
        ) { revising ->
            val shownEditor = lastEditor[0]
            if (revising && shownEditor != null) {
                TranslationSourceEditor(
                    editor = shownEditor,
                    cardMaxHeight = cardMaxHeight,
                    bottomRequester = editorRequester
                )
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TranslationCardSourceReading(source)
                    source.languages?.let { languages -> TranslationCardLanguageRow(languages) }
                    TranslationCardSourceActions(source)
                }
            }
        }
    }
}

/** 原文 and its labels while it is not being revised. */
@Composable
private fun TranslationCardSourceTitle(source: TranslationCardSource) {
    val palette = jerreaderPalette
    val tagWash = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "原文",
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.labelMedium.copy(lineHeight = 16.sp),
            fontWeight = FontWeight.SemiBold,
            color = palette.secondaryText,
            maxLines = 1
        )
        if (source.isSoundEffect) {
            Spacer(Modifier.width(6.dp))
            TranslationCardTag("拟声词", tagWash)
        }
        if (source.isPartial) {
            Spacer(Modifier.width(6.dp))
            TranslationCardTag(
                "只读到部分",
                palette.gold.copy(alpha = palette.gold.alpha * if (palette.isDark) 0.20f else 0.16f),
                spoken = "只读到部分"
            )
        }
        if (source.isRevised) {
            Spacer(Modifier.width(6.dp))
            TranslationCardTag(
                "已修订",
                palette.jade.copy(alpha = palette.jade.alpha * if (palette.isDark) 0.18f else 0.14f)
            )
        }
    }
}

/**
 * The reading (17sp on a 25.5 line, as the translation), selectable, in its
 * language's glyphs (Japanese when it is not known, a comic's default),
 * justified as the translation is (2.8.0, [CardParagraphText]); with 注音 on,
 * [TranslationCardSource.furigana] instead. TalkBack reads 原文：….
 */
@Composable
private fun TranslationCardSourceReading(source: TranslationCardSource) {
    val text = remember(source.text) { ReaderTextNormalizer.normalized(source.text) }
    val furigana = source.furigana
    if (source.showsFurigana && source.offersFurigana && furigana != null) {
        Box(Modifier.fillMaxWidth().testTag("translation-card-source-furigana")) { furigana() }
    } else {
        val alignment = source.alignment
        CardParagraphText(
            text = text,
            // Japanese when it is not known, a comic's default.
            language = source.language ?: LanguageCode.JAPANESE,
            accessibilityText = "原文：$text",
            modifier = Modifier.fillMaxWidth().testTag("translation-card-source-text"),
            // iOS: 3 between the reading's lines, the translation has 5.
            lineHeightSp = CardBodyText.READING_LINE_HEIGHT_SP,
            highlights = alignment?.highlights.orEmpty(),
            onTapOffset = alignment?.onTap,
            onCompareSelection = alignment?.onCompare
        )
        alignment?.noCorrespondenceLine?.let { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.labelMedium,
                color = jerreaderPalette.secondaryText,
                modifier = Modifier.padding(top = 4.dp).testTag("translation-card-align-none")
            )
        }
    }
}

/** 注音 (a switch, Japanese readings only) and 修订, 20 apart. */
@Composable
private fun TranslationCardSourceActions(source: TranslationCardSource) {
    val toggleFurigana = source.onToggleFurigana
    val revise = source.onRevise
    if (!source.offersFurigana && revise == null) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        if (source.offersFurigana && toggleFurigana != null) {
            TranslationCardTextButton(
                title = "注音",
                icon = JerreaderIcon.TEXTFORMAT_SIZE_SMALLER,
                onClick = toggleFurigana,
                tag = "translation-card-source-furigana-toggle",
                isOn = source.showsFurigana,
                contentDescription = "注音，给原文加上假名注音"
            )
        }
        if (revise != null) {
            TranslationCardTextButton(
                title = "修订",
                icon = JerreaderIcon.PENCIL,
                onClick = revise,
                tag = "translation-card-source-revise",
                contentDescription = "原文修订，改正识别错的字，改好后重新翻译"
            )
        }
    }
}

/**
 * What 修订 shows for the room it has (2.6.0, iOS `ReaderComicSourceEditorPlan`):
 * the card is at most its maximum height, and the 原文 section in 修订 has to
 * fit in it under the 44 header (the translation above scrolls away). Per
 * card height: the header 44, the section's hairline, title row and gaps
 * 36.5 and the card's bottom 14, then the strip and 8, the field (2 lines 64,
 * 1 line 42), 查看原图 and 8, 8 and the 32 row with 重新翻译. With less room
 * than [ONE_LINE] the reader uses the dialog.
 */
data class TranslationSourceEditorPlan(
    /** The picture strip's height; null without one. */
    val pictureHeight: Dp?,
    /** 查看原图 under the field, for a picture with no room for its strip. */
    val showsPictureLink: Boolean,
    val minLines: Int,
    val maxLines: Int
) {
    companion object {
        /** The card with the strip (56 high). */
        val WITH_PICTURE: Dp = 264.dp

        /** A vertical block's taller strip (80 high). */
        val WITH_TALL_PICTURE: Dp = 288.dp

        /** The link to the picture under a two-line field. */
        val TWO_LINES_WITH_LINK: Dp = 228.dp

        /** A two-line field and nothing above it. */
        val TWO_LINES: Dp = 200.dp

        /** A one-line field; below this, the dialog. */
        val ONE_LINE: Dp = 178.dp

        val smallest = TranslationSourceEditorPlan(pictureHeight = null, showsPictureLink = false, minLines = 1, maxLines = 1)

        /**
         * The plan for a card at most [cardMaxHeight] high (null: as tall as
         * it needs), the field's lines [lineHeight] apart; null when even a
         * one-line field does not fit.
         */
        fun make(cardMaxHeight: Dp?, lineHeight: Dp, hasPicture: Boolean, isVertical: Boolean): TranslationSourceEditorPlan? {
            if (cardMaxHeight == null) {
                return TranslationSourceEditorPlan(
                    pictureHeight = if (!hasPicture) null else if (isVertical) 80.dp else 56.dp,
                    showsPictureLink = false,
                    minLines = 2,
                    maxLines = 5
                )
            }
            // Each extra line the field may grow to beyond its first two.
            fun lines(above: Dp): Int {
                val extra = ((cardMaxHeight - above).coerceAtLeast(0.dp) / lineHeight.coerceAtLeast(1.dp)).toInt()
                return minOf(5, 2 + extra)
            }
            return when {
                hasPicture && isVertical && cardMaxHeight >= WITH_TALL_PICTURE ->
                    TranslationSourceEditorPlan(80.dp, false, 2, lines(WITH_TALL_PICTURE))
                hasPicture && cardMaxHeight >= WITH_PICTURE ->
                    TranslationSourceEditorPlan(56.dp, false, 2, lines(WITH_PICTURE))
                hasPicture && cardMaxHeight >= TWO_LINES_WITH_LINK ->
                    TranslationSourceEditorPlan(null, true, 2, lines(TWO_LINES_WITH_LINK))
                cardMaxHeight >= TWO_LINES ->
                    TranslationSourceEditorPlan(null, false, 2, lines(TWO_LINES))
                cardMaxHeight >= ONE_LINE -> smallest
                else -> null
            }
        }
    }
}

/**
 * 修订 in the 原文 section (2.6.0): the block's picture (56 high, 80 for a
 * vertical block; a tap opens it full size), the field (17sp, 2–5 lines),
 * 查看原图 when the strip has no room, then what becomes of the text beside
 * the one filled button, by [TranslationSourceEditorPlan]. The field takes
 * the focus once the editor has faded in; [bottomRequester] keeps the field
 * and 重新翻译 in view.
 */
@Composable
internal fun TranslationSourceEditor(
    editor: TranslationSourceEditorState,
    cardMaxHeight: Dp?,
    bottomRequester: BringIntoViewRequester,
    modifier: Modifier = Modifier
) {
    val palette = jerreaderPalette
    val lineHeight = with(LocalDensity.current) { SourceFieldLineHeight.toDp() }
    // The reader moves the edit to the dialog below the smallest plan; until
    // it has, the smallest one.
    val plan = TranslationSourceEditorPlan.make(
        cardMaxHeight = cardMaxHeight,
        lineHeight = lineHeight,
        hasPicture = editor.hasPicture,
        isVertical = editor.isVerticalBlock
    ) ?: TranslationSourceEditorPlan.smallest
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(200)
        runCatching { focus.requestFocus() }
    }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val stripHeight = plan.pictureHeight
        if (stripHeight != null) {
            val shape = RoundedCornerShape(JerreaderRadius.small)
            val open = editor.onShowPicture
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(stripHeight)
                    .testTag("translation-card-source-picture")
                    .clip(shape)
                    .background(palette.mutedSurface)
                    .then(
                        if (open != null) Modifier.clickable(role = Role.Button, onClickLabel = "查看原图", onClick = open)
                        else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                editor.picture?.let { picture ->
                    Image(
                        bitmap = picture,
                        contentDescription = "这一块的原图",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        TranslationSourceField(editor = editor, minLines = plan.minLines, maxLines = plan.maxLines, focus = focus)
        val open = editor.onShowPicture
        if (plan.showsPictureLink && open != null) {
            TranslationCardTextButton(
                title = "查看原图",
                icon = JerreaderIcon.PHOTO,
                onClick = open,
                tag = "translation-card-source-picture-link"
            )
        }
        // iOS: the note on a line of its own, then 取消 and 重新翻译 at the end of the row, 16 apart.
        Text(editor.note, style = MaterialTheme.typography.labelMedium, color = palette.secondaryText)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 32.dp)
                .bringIntoViewRequester(bottomRequester),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End)
        ) {
            TranslationCardTextButton(
                title = "取消",
                icon = null,
                onClick = editor.onCancel,
                tag = "translation-card-source-cancel",
                contentDescription = if (editor.isManualEntry) "取消输入原文" else "取消修订"
            )
            TranslationSourceCommitButton(
                title = editor.commitTitle,
                enabled = editor.canCommit,
                onClick = editor.onCommit
            )
        }
    }
}

/** The field's line: 17sp on 22, as iOS body. */
private val SourceFieldLineHeight = 22.sp

/**
 * The field of 原文修订: its own inner paper, a hairline that turns 1.5
 * accent while it has the focus; [minLines] to [maxLines] lines. A reading is
 * one line: a line break pasted in becomes a space.
 */
@Composable
private fun TranslationSourceField(editor: TranslationSourceEditorState, minLines: Int, maxLines: Int, focus: FocusRequester) {
    val palette = jerreaderPalette
    var focused by remember { mutableStateOf(false) }
    val oneLine = maxLines <= 1
    val style = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 17.sp,
        lineHeight = SourceFieldLineHeight,
        color = MaterialTheme.colorScheme.onSurface,
        localeList = cardLocale(editor.language ?: LanguageCode.JAPANESE)
    )
    val shape = RoundedCornerShape(JerreaderRadius.control)
    // DESIGN_2.0's inner field: raised paper on light; on dark the card is
    // already raised, so the field sinks to the paper.
    val fieldColor = if (palette.isDark) palette.paper else palette.raisedPaper
    val commit by rememberUpdatedState(editor)
    // Place the caret once on entry. Selection-only changes and IME composition stay local.
    var field by remember { mutableStateOf(TextFieldValue(editor.draft, TextRange(editor.draft.length))) }
    BasicTextField(
        value = field.copy(text = editor.draft),
        onValueChange = { typed ->
            val draft = typed.text.replace("\r\n", " ").replace('\n', ' ')
            field = typed.copy(text = draft)
            if (draft != editor.draft) editor.onChange(draft)
        },
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focus)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = "原文" }
            .testTag("translation-card-source-editor"),
        textStyle = style,
        // iOS `.submitLabel(.go)`.
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { if (commit.canCommit) commit.onCommit() }),
        singleLine = oneLine,
        maxLines = maxOf(maxLines, 1),
        minLines = minLines.coerceIn(1, maxOf(maxLines, 1)),
        cursorBrush = SolidColor(palette.accent),
        decorationBox = { inner ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(fieldColor, shape)
                    .border(
                        width = if (focused) 1.5.dp else 1.dp,
                        color = if (focused) palette.accent else palette.line,
                        shape = shape
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                if (editor.draft.isEmpty()) {
                    Text("输入气泡里的字", style = style.copy(color = MaterialTheme.colorScheme.plainTertiary), maxLines = 1)
                }
                inner()
            }
        }
    )
}

/** The edit's one filled button: an accent capsule 32 high, 40% while it cannot be used. */
@Composable
private fun TranslationSourceCommitButton(title: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = jerreaderPalette
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .testTag("translation-card-source-commit")
            .height(32.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .jerreaderPressScale(source)
            .background(palette.accent, CircleShape)
            .clickable(
                interactionSource = source,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            title,
            color = palette.onAccent,
            fontSize = 15.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}
