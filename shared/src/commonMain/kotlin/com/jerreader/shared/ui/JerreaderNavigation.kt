package com.jerreader.shared.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Shared app navigation geometry. System status/navigation insets stay platform owned.
 * 2.10.0 (iOS 26): the back button is a 44 round glass button holding only a chevron
 * (20 from the left edge, level with the title), the title is 17 semibold and centred,
 * and [trailing] (a text button or icon) sits in a glass capsule at least 44 round, 20 from
 * the right edge. [backTitle] is kept for the callers that still pass it; iOS draws no
 * parent page name, so it is not drawn here either.
 */
@Composable
fun JerreaderNavigationBar(
    title: String,
    backTitle: String = "",
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    val density = LocalDensity.current
    val barFontSize = with(density) { 17.dp.toSp() }
    val barLineHeight = with(density) { 22.dp.toSp() }
    val paper = jerreaderPalette.paper
    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(44.dp)) {
            // Keep the title clear of the buttons on both sides: 44 + 20 each way, plus a 8 gap.
            val titleMax = maxWidth - (44.dp + 20.dp + 8.dp) * 2
            Text(title, fontSize = barFontSize, lineHeight = barLineHeight, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).widthIn(max = titleMax.coerceAtLeast(120.dp)))
            Box(
                Modifier.align(Alignment.CenterStart).padding(start = 20.dp).size(44.dp)
                    .glassSurface(CircleShape, GlassRole.Pill, paper)
                    .clip(CircleShape)
                    .semantics { contentDescription = "返回" }
                    .clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                JerreaderGlyph(JerreaderIcon.CHEVRON_LEFT, MaterialTheme.colorScheme.onBackground, Modifier.size(22.dp))
            }
            if (trailing != null) {
                Box(
                    Modifier.align(Alignment.CenterEnd).padding(end = 20.dp)
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .glassSurface(CircleShape, GlassRole.Pill, paper)
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center
                ) { trailing() }
            }
        }
    }
}

/**
 * The app's tab bar as iOS 26 draws it (2.10.0): a floating glass capsule, 274 x 62
 * at 430 wide (78 from each side, 21 above the screen bottom, or above the system
 * navigation bar where that is taller), never collapsing. The selected tab sits on
 * a smaller capsule that springs to a tapped tab ([JerreaderMotion.selection],
 * no visible overshoot), grows a little while pressed, and can be dragged: it
 * follows the finger, and on release it settles on the nearest tab and selects it
 * with one selection tick. The block's position is read in the layout phase only,
 * so a drag recomposes nothing. Measurements: R2-i1.md section 2 (iOS screenshots).
 * Idea of the draggable liquid tab block after Kyant0/AndroidLiquidGlass
 * (catalog LiquidBottomTabs, Apache-2.0); the code here is written for this app.
 *
 * The bar's slot is as tall as capsule plus gap; the shelf pads itself by that
 * height and scrolls under it, where the glass shows it through.
 */
@Composable
fun <T> JerreaderTabBar(
    tabs: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    title: (T) -> String,
    icon: (T) -> JerreaderIcon,
    modifier: Modifier = Modifier
) {
    val colors = jerreaderPalette
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val count = tabs.size.coerceAtLeast(1)
    val selectedIndex = tabs.indexOf(selected).coerceAtLeast(0)
    // iOS tab titles are 10 pt medium and keep their size at large text settings.
    val captionSize = with(density) { 10.dp.toSp() }
    val captionLineHeight = with(density) { 12.dp.toSp() }
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomGap = maxOf(TabBarMetrics.DistanceFromBottom, navInset)
    val shape = RoundedCornerShape(TabBarMetrics.Height / 2)
    val dark = colors.isDark
    BoxWithConstraints(modifier.fillMaxWidth().padding(bottom = bottomGap), contentAlignment = Alignment.Center) {
        BoxWithConstraints(
            Modifier
                .width(minOf(maxWidth, TabBarMetrics.widthFor(count)))
                .height(TabBarMetrics.Height)
        ) {
            val barWidthPx = with(density) { maxWidth.toPx() }
            val padPx = with(density) { TabBarMetrics.InnerPadding.toPx() }
            val itemWidthPx = (barWidthPx - 2 * padPx) / count
            val blockWidthPx = with(density) { TabBarMetrics.SelectedWidth.toPx() }
            val blockHeightPx = with(density) { TabBarMetrics.SelectedHeight.toPx() }
            val barHeightPx = with(density) { TabBarMetrics.Height.toPx() }
            val travelPx = itemWidthPx * (count - 1)
            // The block's centre, in pixels from the first tab's centre.
            val centre = remember { Animatable(selectedIndex * itemWidthPx) }
            var dragging by remember { mutableStateOf(false) }
            var dragCentre by remember { mutableFloatStateOf(0f) }
            var pressed by remember { mutableStateOf(false) }
            LaunchedEffect(selectedIndex, itemWidthPx) {
                if (!dragging) centre.animateTo(selectedIndex * itemWidthPx, JerreaderMotion.selection())
            }
            val litIndex by remember(count, itemWidthPx) {
                derivedStateOf {
                    if (dragging && itemWidthPx > 0f) (dragCentre / itemWidthPx).roundToInt().coerceIn(0, count - 1)
                    else selectedIndex
                }
            }
            val blockScale by animateFloatAsState(
                if (pressed) 1.12f else 1f,
                if (pressed) JerreaderMotion.press() else JerreaderMotion.release(),
                label = "tabBlockScale"
            )
            fun indexAt(x: Float): Int = ((x - padPx) / itemWidthPx).toInt().coerceIn(0, count - 1)
            Box(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (dark) Modifier else Modifier.shadow(
                            14.dp, shape, clip = false,
                            ambientColor = Color(0x331B2433), spotColor = Color(0x331B2433)
                        )
                    )
                    .glassSurface(shape, GlassRole.Pill, if (dark) Color(0xFF1E2024) else Color(0xFFFFFFF6))
                    .pointerInput(count, itemWidthPx) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            pressed = true
                            val slop = viewConfiguration.touchSlop
                            var upX = down.position.x
                            var lifted = false
                            while (!lifted) {
                                val change = awaitPointerEvent().changes.firstOrNull() ?: break
                                upX = change.position.x
                                if (!dragging && kotlin.math.abs(upX - down.position.x) > slop) {
                                    dragging = true
                                    dragCentre = centre.value
                                }
                                if (dragging) {
                                    dragCentre = (upX - padPx - itemWidthPx / 2).coerceIn(0f, travelPx)
                                    change.consume()
                                }
                                lifted = !change.pressed
                            }
                            val target = if (dragging) (dragCentre / itemWidthPx).roundToInt().coerceIn(0, count - 1) else indexAt(upX)
                            val from = if (dragging) dragCentre else centre.value
                            dragging = false
                            pressed = false
                            scope.launch {
                                centre.snapTo(from)
                                centre.animateTo(target * itemWidthPx, JerreaderMotion.selection())
                            }
                            if (target != selectedIndex) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onSelect(tabs[target])
                            }
                        }
                    }
            ) {
                // The selected block: read only in the layout/draw phases.
                Box(
                    Modifier
                        .offset {
                            val c = if (dragging) dragCentre else centre.value
                            IntOffset((padPx + itemWidthPx / 2 + c - blockWidthPx / 2).roundToInt(), ((barHeightPx - blockHeightPx) / 2).roundToInt())
                        }
                        .graphicsLayer { scaleX = blockScale; scaleY = blockScale }
                        .size(TabBarMetrics.SelectedWidth, TabBarMetrics.SelectedHeight)
                        .background(
                            if (dark) Color.White.copy(alpha = 0.14f) else Color(0xFFECE9DF),
                            RoundedCornerShape(TabBarMetrics.SelectedHeight / 2)
                        )
                )
                Row(Modifier.fillMaxSize().padding(horizontal = TabBarMetrics.InnerPadding).selectableGroup()) {
                    tabs.forEachIndexed { index, tab ->
                        val isSelected = tab == selected
                        // 2.10.0 D3: the unselected tab is the primary text colour, as iOS's .primary (not the grey secondary).
                        val tint = if (index == litIndex) colors.accent else MaterialTheme.colorScheme.onSurface
                        val label = title(tab)
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .semantics(mergeDescendants = true) {
                                    role = Role.Tab
                                    this.selected = isSelected
                                    onClick(label = label) { if (!isSelected) onSelect(tab); true }
                                }
                                .padding(top = TabBarMetrics.IconTop, bottom = TabBarMetrics.CaptionBottom),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            JerreaderGlyph(icon = icon(tab), tint = tint, modifier = Modifier.size(TabBarMetrics.IconSize))
                            Text(
                                text = label,
                                color = tint,
                                fontSize = captionSize,
                                lineHeight = captionLineHeight,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The iOS 26 tab bar's measured geometry, pt = dp at the 430 wide reference (R2-i1.md section 2). */
object TabBarMetrics {
    val Height = 62.dp
    val DistanceFromBottom = 21.dp
    /** 274 for three tabs; the capsule grows by one tab's width per extra tab. */
    fun widthFor(count: Int): Dp = (274f / 3f * count).dp
    val InnerPadding = 8.75.dp
    val SelectedWidth = 93.3.dp
    val SelectedHeight = 39.3.dp
    val IconSize = 22.dp
    val IconTop = 13.dp
    val CaptionBottom = 11.dp
}
