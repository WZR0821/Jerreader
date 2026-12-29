package com.jerreader.android.reader

import android.content.SharedPreferences
import android.graphics.RectF
import androidx.core.content.edit
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.PopupPositionProvider
import com.jerreader.shared.library.ReaderPaper
import com.jerreader.shared.ui.GlassLevel
import com.jerreader.shared.ui.currentGlassLevel
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.jerreader.shared.library.ReaderWindowSettings
import kotlin.math.roundToInt

internal class ReaderPaperState(
    val paper: ReaderPaper,
    val available: Boolean,
    val solid: Boolean,
    val save: (ReaderPaper) -> Unit
) {
    val percent = if (solid) 100 else paper.percent(available)
    val opacity = percent / 100.0
    /** The blur is always 中 (3.0.0 规格 9.9); a stored level only says which number was in use. */
    val level = if (available && !solid) 2 else 0
}

@Composable
internal fun rememberReaderPaper(kind: String, available: Boolean, legacy: Double?): ReaderPaperState {
    val prefs = LocalContext.current.getSharedPreferences("reader.surface", 0)
    fun read(): ReaderPaper {
        val values = prefs.all
        val level = values["$kind.level"] as? Int
            ?: return ReaderPaper.initial(available, values["blur"] as? Int ?: 2, legacy)
        return ReaderPaper(level.coerceIn(0, 3),
            (values["$kind.blurred"] as? Int ?: 25).coerceIn(0, 100),
            (values["$kind.plain"] as? Int ?: 92).coerceIn(0, 100))
    }
    var paper by remember(kind, legacy, available) { mutableStateOf(read()) }
    DisposableEffect(prefs, kind, legacy, available) {
        val observer = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key.startsWith("$kind.")) paper = read()
        }
        prefs.registerOnSharedPreferenceChangeListener(observer)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(observer) }
    }
    val solid = currentGlassLevel() == GlassLevel.Opaque
    return ReaderPaperState(paper, available, solid) { next ->
        if (!solid) {
            paper = next
            prefs.edit {
                putInt("$kind.level", next.level)
                putInt("$kind.plain", next.plain)
                putInt("$kind.blurred", next.blurred)
            }
        }
    }
}

/** [onTop]: the panel sits over the window, so its foot is the fixed edge of [panel]. */
internal class ReaderPanelArea(val card: RectF, val panel: RectF?, val onTop: Boolean = false)

@Composable
internal fun rememberPanelArea(
    open: Boolean, layout: ReaderWindowLayoutState, width: Float, top: Float, bottom: Float,
    selection: RectF?, extraHeightDp: Int = 0
): ReaderPanelArea {
    val d = LocalDensity.current.density
    // Snapshot the free side when opening. Slider updates must not move it.
    return remember(open, layout, width, top, bottom, d, selection, extraHeightDp) {
        val safe = RectF(0f, top, width, bottom)
        if (!open || bottom <= top) return@remember ReaderPanelArea(safe, null)
        // iOS `ReaderWindowLayout`'s compact menu: 248 wide, 10 from the window.
        val margin = 8 * d
        val gap = 10 * d
        val panelWidth = minOf(248 * d, width - 2 * margin).coerceAtLeast(1f)
        var panelHeight = minOf((96 + extraHeightDp) * d, (bottom - top - 108 * d - gap)).coerceAtLeast(1f)
        val midX = layout.placedX + layout.placedWidthPx / 2f
        val midY = layout.placedY + layout.placedHeightPx / 2f
        var onTop = false
        val panel = if (width >= 600 * d) {
            val left = midX > width / 2
            val start = if (left) margin else width - panelWidth - margin
            if (left) safe.left = start + panelWidth + gap else safe.right = start - gap
            val y = (midY - panelHeight / 2).coerceIn(top, maxOf(top, bottom - panelHeight))
            RectF(start, y, start + panelWidth, y + panelHeight)
        } else {
            val x = (midX - panelWidth / 2).coerceIn(margin, maxOf(margin, width - panelWidth - margin))
            onTop = midY > (top + bottom) / 2
            var upper = layout.placedY.toFloat()
            var lower = (layout.placedY + layout.placedHeightPx).toFloat()
            // The word counts as taken too: in a narrow gap the panel scrolls instead of covering it.
            if (selection != null && RectF.intersects(safe, selection) &&
                selection.right > x && selection.left < x + panelWidth) {
                upper = minOf(upper, selection.top)
                lower = maxOf(lower, selection.bottom)
                val above = upper - top - gap
                val below = bottom - lower - gap
                if (maxOf(above, below) >= 48 * d) {
                    onTop = above >= below
                    panelHeight = minOf(panelHeight, maxOf(above, below))
                }
            }
            val y = (if (onTop) upper - gap - panelHeight else lower + gap)
                .coerceIn(top, maxOf(top, bottom - panelHeight))
            if (onTop) safe.top = top + panelHeight + gap else safe.bottom = bottom - panelHeight - gap
            RectF(x, y, x + panelWidth, y + panelHeight)
        }
        ReaderPanelArea(safe, panel, onTop)
    }
}

@Composable
internal fun ReaderWindowOpacityPanel(
    state: ReaderPaperState,
    area: ReaderPanelArea,
    onDismiss: () -> Unit,
    actions: @Composable (androidx.compose.ui.unit.Dp) -> Unit = {}
) {
    val panel = area.panel ?: return
    val density = LocalDensity.current
    // Over the window the panel hangs from its foot, so its real height leaves no extra gap.
    val position = remember(panel, area.onTop) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                popupContentSize: IntSize
            ) = IntOffset(
                anchorBounds.left + panel.left.roundToInt(),
                anchorBounds.top + if (area.onTop) panel.bottom.roundToInt() - popupContentSize.height
                    else panel.top.roundToInt()
            )
        }
    }
    Popup(
        popupPositionProvider = position,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true)
    ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides density) {
            com.jerreader.shared.ui.TranslationCardSurface(
                modifier = Modifier.width(with(density) { panel.width().toDp() })
                    .heightIn(max = with(density) { panel.height().toDp() }).testTag("window-opacity-panel"),
                windowOpacity = 1.0, blurLevel = 0
            ) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ReaderPaperControls(state, true)
                    actions(with(density) { panel.width().toDp() })
                }
            }
        }
    }
}

object ReaderWindowActionRowMetrics {
    const val HEIGHT_DP = 44

    /** Only a window a long press opened has the row (iOS `isOffered`). */
    fun isOffered(trigger: ReaderWindowTrigger): Boolean = trigger == ReaderWindowTrigger.SELECTION
}

/** How a window came to be: a tap on a sentence, or a selection the reader made (a long press and its handles). */
enum class ReaderWindowTrigger { TAP, SELECTION }

/** What the window does when its request changes while it is open (as iOS `ReaderWindowFollow`). */
object ReaderWindowFollow {
    /**
     * A reader who dragged the window keeps it where it is while the handles
     * of a selection change what it shows: the old and the new request are
     * both from a selection. Anything else (another tap, a closed and
     * reopened window) puts it back at its computed place.
     */
    fun keepsManualPosition(previous: ReaderWindowTrigger?, next: ReaderWindowTrigger): Boolean =
        previous == ReaderWindowTrigger.SELECTION && next == ReaderWindowTrigger.SELECTION
}

/** 透明度 (3.0.0 规格 9.9): 100 minus the stored opacity, to the right is clearer. The settings add 恢复默认. */
@Composable
internal fun ReaderPaperControls(state: ReaderPaperState, quick: Boolean) {
    val transparency = 100 - state.percent
    ReaderSheetSliderRow(
        title = "透明度",
        valueText = "$transparency%",
        value = transparency / 100f,
        range = 0f..1f,
        steps = 0,
        enabled = !state.solid,
        onValueChange = { state.save(state.paper.changed(state.available, 100 - (it * 100).roundToInt())) },
        modifier = Modifier.testTag(if (quick) "window-opacity-slider" else "reader-window-opacity"),
        detail = if (state.solid) "系统设置了降低透明度" else null,
        compact = true,
        // In 更多 and the word window's panel: iOS pads the slider 14 and 8.
        rowModifier = if (quick) Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
            else Modifier.readerSheetRow()
    )
    if (!quick) {
        androidx.compose.material3.TextButton(
            onClick = { state.save(ReaderPaper()) },
            modifier = Modifier.padding(horizontal = 4.dp),
            enabled = !state.solid
        ) { Text("恢复默认") }
    }
}
