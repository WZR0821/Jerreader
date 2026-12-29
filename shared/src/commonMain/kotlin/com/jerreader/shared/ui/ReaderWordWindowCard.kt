package com.jerreader.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.animateColorAsState
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.ai.WordCardRules
import com.jerreader.shared.domain.LanguageCode

/**
 * The drag zone of a floating window's header (2.10.0): a touch that starts on
 * it moves the window, and when the finger lifts [onDragEnd] is told how far
 * and how fast (dp, dp per second) for the throw-to-dismiss rule. The window
 * moves under the finger, so the distance and the speed come from the movement
 * added up, not from the touch's own position. Shared by the translation
 * window and the word window.
 */
@Composable
internal fun WindowDragZone(
    label: String,
    onDrag: (Float, Float) -> Unit,
    onDraggingChange: ((Boolean) -> Unit)?,
    onDragEnd: ((Float, Float, Float, Float) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val dragHandler by rememberUpdatedState(onDrag)
    val draggingHandler by rememberUpdatedState(onDraggingChange)
    val dragEndHandler by rememberUpdatedState(onDragEnd)
    val density = LocalDensity.current
    Box(
        modifier = modifier
            .pointerInput(Unit) {
                val tracker = VelocityTracker()
                var moved = Offset.Zero
                try {
                    detectDragGestures(
                        onDragStart = {
                            moved = Offset.Zero
                            tracker.resetTracking()
                            draggingHandler?.invoke(true)
                        },
                        onDragEnd = {
                            draggingHandler?.invoke(false)
                            val speed = tracker.calculateVelocity()
                            dragEndHandler?.invoke(
                                moved.x / density.density, moved.y / density.density,
                                speed.x / density.density, speed.y / density.density
                            )
                        },
                        onDragCancel = { draggingHandler?.invoke(false) }
                    ) { change, amount ->
                        change.consume()
                        moved += amount
                        tracker.addPosition(change.uptimeMillis, moved)
                        dragHandler.invoke(amount.x, amount.y)
                    }
                } finally {
                    // Leaving mid-drag must not keep the shadow off.
                    draggingHandler?.invoke(false)
                }
            }
            .semantics { contentDescription = label }
    )
}

/**
 * The word window (2.10.0), what a tap on a word opens in place of the full
 * lookup sheet; iOS `ReaderWordWindowCard`. It shares the translation window's
 * shell (a header with the grabber that drags it, 更多 and 关闭; paper, edge
 * and shadow from the caller's [TranslationCardSurface]) and holds only what
 * the local dictionary answers at once: the word (a Japanese word in its
 * dictionary form), its reading and part of speech, one or two meanings, and
 * 发音, 加入生词本 and 详细 (the sheet with all of it). A word the dictionary
 * does not have says so and offers 详细 alone; nothing here goes online. The
 * meanings are a text view, so a long press selects any part of them.
 *
 * R3 第一组补齐: [previousLine] (上次：意思 · 原句), [senseLine] (本句里：…, one AI line about a
 * second after the answer) and the 中日同形异义 mark; each is drawn only when it has something to say,
 * never as an empty row.
 *
 * [onShowMenu] opens 更多 in the reader's free space. A null action hides it. [scrollProbe] tells the placement how much more the body holds than it
 * shows, as the translation window's does.
 */
@Composable
fun ReaderWordWindowCard(
    state: WordLookupCardState,
    isInVocabulary: Boolean,
    isSpeaking: Boolean,
    onDismiss: () -> Unit,
    onSpeak: (() -> Unit)?,
    onAddToVocabulary: () -> Unit,
    onDetail: () -> Unit,
    onShowMenu: (() -> Unit)?,
    onDrag: ((Float, Float) -> Unit)?,
    onDraggingChange: ((Boolean) -> Unit)?,
    onDragEnd: ((Float, Float, Float, Float) -> Unit)?,
    modifier: Modifier = Modifier,
    scrollProbe: TranslationCardScrollProbe? = null,
    /** 上次：意思 · 原句 of a word being learned (2.10.0 R3 第一组补齐); null draws nothing. */
    previousLine: String? = null,
    /** 本句里：… , one line from the AI after about a second; null draws nothing. */
    senseLine: String? = null,
    /** 中日同形异义: the word's 整理 item says so. */
    isHomograph: Boolean = false,
    actionsInMenu: Boolean = false
) {
    val phase = ReaderWordWindowPhase.of(state)
    // A size of the reader's own (SPEC 9.8): the card fills it and the meanings scroll in what is left.
    val sized = LocalReaderWindowSized.current
    Column(
        modifier = modifier.fillMaxWidth()
            .then(if (sized != null) Modifier.fillMaxHeight() else Modifier)
            .testTag("word-window")
    ) {
        ReaderWordWindowHeader(
            onShowMenu = onShowMenu,
            onDismiss = onDismiss,
            onDrag = onDrag,
            onDraggingChange = onDraggingChange,
            onDragEnd = onDragEnd,
            modifier = Modifier.readerWindowRow(0)
        )
        val scrollState = key(phase, state.analysis.surfaceForm) { rememberScrollState() }
        if (scrollProbe != null) SideEffect { scrollProbe.state = scrollState }
        // A phase is a window of its own: the old phase's content leaves as one piece, not node by node
        // (R6-T1-android-1: the dictionary answering a next word while the window of the last stood).
        key(phase) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = sized != null)
                    .readerWindowRow(1)
                    .fillMaxWidth()
                    .windowFootFade(scrollState)
                    .verticalScroll(scrollState)
                    .steppedWindowText(sized)
                    .padding(
                        start = JerreaderSpacing.md, end = JerreaderSpacing.md, top = 2.dp,
                        bottom = if (ReaderWordWindowFooter.isOffered(phase)) 4.dp else 12.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (phase) {
                    ReaderWordWindowPhase.LOADING -> WordWindowLoading(state.analysis.surfaceForm)
                    ReaderWordWindowPhase.LOADED -> WordWindowEntry(
                        content = ReaderWordWindowContent.of(
                            (state as WordLookupCardState.Success).analysis, state.explanation
                        ),
                        previousLine = previousLine,
                        senseLine = senseLine,
                        isHomograph = isHomograph
                    )
                    ReaderWordWindowPhase.NOT_FOUND -> WordWindowNotFound(
                        word = state.analysis.surfaceForm,
                        message = (state as? WordLookupCardState.Failure)?.message
                            ?.takeIf { it != ReaderWordWindowText.NOT_FOUND && it.isNotBlank() }
                            ?: ReaderWordWindowText.NOT_FOUND
                    )
                }
            }
            // 2.10.0 R2 (R1-窗口-4): the actions are a fixed row under the body, 44 high, as the translation
            // window's footer: a long meaning scrolls above them and 详细 is never pushed below the fold.
            // While the dictionary is still asked there is nothing to act on, so no row.
            if (ReaderWordWindowFooter.isOffered(phase) && !actionsInMenu) {
                Box(Modifier.fillMaxWidth().readerWindowRow(2)) { WordWindowFooter(
                    phase = phase,
                    isInVocabulary = isInVocabulary,
                    isSpeaking = isSpeaking,
                    onSpeak = onSpeak,
                    onAddToVocabulary = onAddToVocabulary,
                    onDetail = onDetail
                ) }
            }
        }
    }
}

/** The translation window's header without 原文: a band, the grabber over a drag zone, 更多 and 关闭. */
@Composable
private fun ReaderWordWindowHeader(
    onShowMenu: (() -> Unit)?,
    onDismiss: () -> Unit,
    onDrag: ((Float, Float) -> Unit)?,
    onDraggingChange: ((Boolean) -> Unit)?,
    onDragEnd: ((Float, Float, Float, Float) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val metrics = TranslationCardHeaderMetrics
    val palette = jerreaderPalette
    val band = bandColor(CardBandTone.NORMAL, palette)
    val density = LocalDensity.current
    val capped = remember(density) { Density(density.density, minOf(density.fontScale, metrics.TEXT_SCALE_CAP)) }
    CompositionLocalProvider(LocalDensity provides capped) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(metrics.height)
                .drawBehind { drawRect(band) }
        ) {
            if (onDrag != null) {
                WindowDragZone(
                    label = "移动查词浮窗",
                    onDrag = onDrag,
                    onDraggingChange = onDraggingChange,
                    onDragEnd = onDragEnd,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(width = metrics.dragZoneWidth, height = metrics.dragZoneHeight)
                        .testTag("word-window-drag-handle")
                )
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
                Spacer(Modifier.weight(1f))
                if (onShowMenu != null) {
                    TranslationCardIconButton(
                        icon = JerreaderIcon.MORE,
                        label = "更多操作",
                        onClick = onShowMenu,
                        tag = "word-window-more"
                    )
                }
                TranslationCardIconButton(
                    icon = JerreaderIcon.CLOSE,
                    label = "关闭查词",
                    onClick = onDismiss,
                    tag = "word-window-close",
                    circle = metrics.closeCircle
                )
            }
        }
    }
}

@Composable
private fun WordWindowHeadword(word: String, modifier: Modifier = Modifier) {
    Text(
        text = word,
        modifier = modifier.semantics { heading() }.testTag("word-window-headword"),
        style = JerreaderLearningType.title2.copy(fontWeight = FontWeight.Bold)
    )
}

@Composable
private fun WordWindowLoading(word: String) {
    WordWindowHeadword(word)
    // iOS: a small spinner alone, read as 正在查词.
    CircularProgressIndicator(
        modifier = Modifier.size(16.dp).testTag("word-window-loading")
            .semantics { contentDescription = "正在查词" },
        color = jerreaderPalette.secondaryText,
        strokeWidth = 2.dp
    )
}

@Composable
private fun WordWindowNotFound(word: String, message: String) {
    WordWindowHeadword(word)
    Text(
        text = message,
        modifier = Modifier.testTag("word-window-unknown"),
        style = JerreaderLearningType.subheadline,
        color = jerreaderPalette.secondaryText
    )
}

@Composable
private fun WordWindowEntry(
    content: ReaderWordWindowContent,
    previousLine: String? = null,
    senseLine: String? = null,
    isHomograph: Boolean = false
) {
    val palette = jerreaderPalette
    // iOS `titleBlock`: the reading row 3 under the headword.
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
    WordWindowHeadword(content.headword)
    if (content.reading != null || content.partOfSpeech != null || isHomograph) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            content.reading?.let { reading ->
                Text(
                    text = reading,
                    modifier = Modifier.weight(1f, fill = false).testTag("word-window-reading"),
                    style = JerreaderLearningType.subheadline,
                    color = palette.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // iOS: caption semibold in the accent, on the accent wash, 8 x 2 around it (R6 乙: was a grey tag).
            content.partOfSpeech?.let { pos ->
                Text(
                    text = pos,
                    modifier = Modifier
                        .background(palette.accentFill, CircleShape)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .testTag("word-window-pos"),
                    color = palette.accent,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            if (isHomograph) {
                JerreaderLearningChip(
                    text = WordCardRules.HOMOGRAPH_LABEL,
                    tint = palette.vermilion,
                    modifier = Modifier.testTag("word-window-homograph")
                )
            }
        }
    }
    }
    // A text view: a long press selects any part of the meanings, with the system's own menu.
    CardParagraphText(
        text = content.meaningsText,
        // The meanings are the dictionary's Chinese.
        language = LanguageCode.CHINESE_SIMPLIFIED,
        accessibilityText = "词义：${content.meaningsText}",
        modifier = Modifier.testTag("word-window-meanings")
    )
    // 本句里：… arrives about a second later; nothing is drawn while it has not (the window shows no empty row).
    if (senseLine != null) {
        Text(
            text = WordCardRules.senseLine(senseLine),
            modifier = Modifier.testTag("word-window-sense"),
            style = JerreaderLearningType.subheadline
        )
    }
    // 上次：意思 · 原句 of a word being learned.
    if (previousLine != null) {
        Text(
            text = previousLine,
            modifier = Modifier.testTag("word-window-previous"),
            style = JerreaderLearningType.footnote,
            color = palette.secondaryText,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** What the word window's fixed action row is (2.10.0 R2, R1-窗口-4). */
object ReaderWordWindowFooter {
    /** The row's height: the touch target, and the extra height the window may have (SPEC 2.3, iOS the same). */
    const val HEIGHT_DP = 44

    /** Not while the dictionary is still being asked: nothing to pronounce, save or open yet. */
    fun isOffered(phase: ReaderWordWindowPhase): Boolean = phase != ReaderWordWindowPhase.LOADING
}

/**
 * 发音 · 加入生词本 · 详细 (a word the dictionary does not have: 详细 alone) in one row 44 high that does
 * not scroll with the meanings, as iOS `footerRow` (R6 乙, 1:1): 发音 is a round icon button (32 in a 44
 * target), 加入生词本 an accent-wash capsule, 详细 ›  a grey capsule held to the right edge; 8 apart. When the
 * buttons do not fit with their icons (a narrow side window beside a vertical column, a large system
 * font) the icons are dropped for the rest of this window, and then the gap closes up; a row never wraps
 * to a second line.
 */
@Composable
fun WordWindowFooter(
    phase: ReaderWordWindowPhase,
    isInVocabulary: Boolean,
    isSpeaking: Boolean,
    onSpeak: (() -> Unit)?,
    onAddToVocabulary: () -> Unit,
    onDetail: () -> Unit,
    modifier: Modifier = Modifier,
    menuWidth: Dp? = null
) {
    var compact by remember { mutableStateOf(false) }
    // A size of the reader's own (SPEC 9.8): icons alone when the row with its words does not fit.
    // 200, the narrowest, always holds the three.
    val addTitle = if (isInVocabulary) "已加入" else "加入生词本"
    val wordsFit = wordFooterWordsFit(menuWidth ?: LocalReaderWindowSized.current?.width, addTitle, onSpeak != null)
    val iconOnly = phase == ReaderWordWindowPhase.LOADED && !wordsFit
    // Measuring only notes that the buttons do not fit; the state is written after the pass (onGloballyPositioned),
    // never inside it: a composition requested while the card is being measured, in the pass of a window that
    // is swapping its content (the dictionary answering the next word), crashed Compose's node removal
    // (R6-T1-android-1).
    val tooWide = remember { BooleanArray(1) }
    Layout(
        content = {
            if (phase == ReaderWordWindowPhase.LOADED) {
                if (onSpeak != null) {
                    WordWindowSpeakButton(isSpeaking = isSpeaking, onClick = onSpeak)
                }
                WordWindowCapsule(
                    title = addTitle,
                    showsTitle = !iconOnly,
                    spoken = if (isInVocabulary) "已加入生词本" else "加入生词本",
                    icon = if (compact && !iconOnly) null else if (isInVocabulary) JerreaderIcon.BOOKMARK_FILLED else JerreaderIcon.BOOKMARK_OUTLINE,
                    iconSize = 13.dp,
                    iconGap = 5.dp,
                    accented = true,
                    onClick = onAddToVocabulary,
                    enabled = !isInVocabulary,
                    tag = "word-window-add"
                )
            }
            WordWindowCapsule(
                title = "详细",
                showsTitle = !iconOnly,
                spoken = "详细",
                icon = if (compact && !iconOnly) null else JerreaderIcon.CHEVRON_FORWARD,
                iconSize = 10.dp,
                iconGap = 3.dp,
                accented = false,
                onClick = onDetail,
                tag = "word-window-detail"
            )
        },
        modifier = modifier
            .fillMaxWidth()
            .height(ReaderWordWindowFooter.HEIGHT_DP.dp)
            .padding(horizontal = JerreaderSpacing.md)
            .testTag("word-window-actions")
            .onGloballyPositioned { if (tooWide[0] && !compact) compact = true }
    ) { measurables, constraints ->
        val wanted = 8.dp.roundToPx()
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val widths = placeables.sumOf { it.width }
        val gaps = (placeables.size - 1).coerceAtLeast(0)
        // The next pass draws the icon-less buttons (the flag is turned into state after this pass).
        tooWide[0] = widths + wanted * gaps > constraints.maxWidth
        val gap = if (gaps == 0) 0 else minOf(wanted, ((constraints.maxWidth - widths) / gaps).coerceAtLeast(0))
        val height = constraints.maxHeight
        layout(constraints.maxWidth, height) {
            var offset = 0
            placeables.forEachIndexed { index, placeable ->
                // 详细 is the last and is held to the right edge (iOS: a Spacer before it).
                val x = if (index == placeables.lastIndex) maxOf(offset, constraints.maxWidth - placeable.width) else offset
                placeable.placeRelative(x, (height - placeable.height) / 2)
                offset = x + placeable.width + gap
            }
        }
    }
}

/**
 * Whether the footer's buttons fit [width] with their words; always true for a window that sizes
 * itself ([width] null), which keeps its own narrowing rule.
 */
@Composable
private fun wordFooterWordsFit(width: Dp?, addTitle: String, speaks: Boolean): Boolean {
    if (width == null) return true
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.merge(
        TextStyle(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
    )
    val words = with(LocalDensity.current) {
        (measurer.measure(addTitle, style).size.width + measurer.measure("详细", style).size.width).toDp()
    }
    // Each capsule 12 either side of its icon and words, 8 between, 16 either side of the row.
    val add = (12 + 13 + 5 + 12).dp
    val detail = (12 + 3 + 10 + 12).dp
    val speak = if (speaks) (44 + 8).dp else 0.dp
    return speak + add + detail + words + 8.dp + 32.dp <= width
}

/**
 * 发音 as iOS `ReaderCardIconButtonStyle(isOn: speaking, circle: 32)`: a 32 circle in a 44 target, the text
 * colour at 6% (12% pressed) behind a glyph in the text colour; while speaking the accent wash behind an accent stop.
 */
@Composable
private fun WordWindowSpeakButton(isSpeaking: Boolean, onClick: () -> Unit) {
    val palette = jerreaderPalette
    val wash = MaterialTheme.colorScheme.onSurface
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val fill by animateColorAsState(
        targetValue = when {
            isSpeaking -> palette.accentFill
            pressed -> wash.copy(alpha = 0.12f)
            else -> wash.copy(alpha = 0.06f)
        },
        animationSpec = if (pressed) JerreaderMotion.press() else JerreaderMotion.stateChange(),
        label = "wordWindowSpeakFill"
    )
    Box(
        modifier = Modifier
            .size(44.dp)
            .testTag("word-window-speak")
            .semantics { contentDescription = if (isSpeaking) "停止发音" else "发音" }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .jerreaderPressScale(source, pressedScale = 0.9f)
                .drawBehind { drawCircle(fill) },
            contentAlignment = Alignment.Center
        ) {
            JerreaderGlyph(
                icon = if (isSpeaking) JerreaderIcon.STOP else JerreaderIcon.SPEAKER,
                tint = if (isSpeaking) palette.accent else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

/**
 * A capsule button as iOS `addButton` / `detailButton`: footnote semibold, 12 either side, 36 high in a
 * 44 target; the accent on the accent wash ([accented]), or the text colour on its own 6%.
 * [spoken] is what TalkBack reads (the title may be shorter: 已加入).
 */
@Composable
private fun WordWindowCapsule(
    title: String,
    spoken: String,
    icon: JerreaderIcon?,
    iconSize: Dp,
    iconGap: Dp,
    accented: Boolean,
    onClick: () -> Unit,
    tag: String,
    enabled: Boolean = true,
    showsTitle: Boolean = true
) {
    val palette = jerreaderPalette
    val source = remember { MutableInteractionSource() }
    val tint = if (accented) palette.accent else MaterialTheme.colorScheme.onSurface
    val fill = if (accented) palette.accentFill else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .then(if (showsTitle) Modifier else Modifier.widthIn(min = 44.dp))
            .testTag(tag)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .semantics(mergeDescendants = true) { contentDescription = spoken }
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 36.dp)
                .jerreaderPressScale(source, pressedScale = 0.96f)
                .background(fill, CircleShape)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(iconGap)
        ) {
            // The detail button's chevron follows its title; the add button's bookmark leads.
            if (icon != null && accented) JerreaderGlyph(icon, tint, Modifier.size(iconSize))
            if (showsTitle) Text(
                text = title,
                modifier = Modifier.clearAndSetSemantics { },
                color = tint,
                fontSize = 13.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            if (icon != null && !accented) JerreaderGlyph(icon, tint, Modifier.size(iconSize))
        }
    }
}
