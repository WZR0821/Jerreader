package com.jerreader.android.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.jerreader.shared.library.ReaderWindowSettings
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.TranslationCardTextButton
import kotlin.math.roundToInt

/**
 * 更多 › 窗口不透明度… (2.10.0, as iOS `ReaderWindowOpacityPopover`): the same
 * slider as the one in the reading settings, over the same stored value, in a
 * small panel so the window behind can be seen changing while it moves.
 */
@Composable
internal fun ReaderWindowOpacityPanel(
    stored: Double?,
    hasBlur: Boolean,
    onChange: (Double) -> Unit,
    onDismiss: () -> Unit
) {
    val opacity = ReaderWindowSettings.resolvedOpacity(stored, hasBlur)
    val range = ReaderWindowSettings.range(hasBlur)
    Popup(
        alignment = Alignment.BottomCenter,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true)
    ) {
        Box(Modifier.padding(bottom = 72.dp, start = 16.dp, end = 16.dp)) {
            com.jerreader.shared.ui.TranslationCardSurface(
                modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().testTag("window-opacity-panel"),
                dragging = false,
                windowOpacity = 1.0
            ) {
                Column {
                ReaderSheetSliderRow(
                    title = "窗口不透明度",
                    valueText = "${(opacity * 100).roundToInt()}%",
                    value = opacity.toFloat(),
                    range = range.start.toFloat()..range.endInclusive.toFloat(),
                    steps = ReaderWindowSettings.sliderSteps(hasBlur),
                    onValueChange = { onChange(roundedToStep(it.toDouble())) },
                    modifier = Modifier.testTag("window-opacity-slider")
                )
                ReaderBlurControl(hasBlur) { onChange(ReaderWindowSettings.defaultOpacity(hasBlur)) }
                }
            }
        }
    }
}

/**
 * The row under the body of a window a long press opened (2.10.0, as iOS
 * `ReaderWindowActionRow`): 划线 and 拷贝, 44dp high and not scrolling with the
 * text. 划线 reads 已划线 and is off for a passage that already has one; a
 * window with nothing to mark (a PDF page without a locator) passes null.
 */
@Composable
internal fun ReaderWindowActionRow(
    alreadyHighlighted: Boolean,
    onHighlight: (() -> Unit)?,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(ReaderWindowActionRowMetrics.HEIGHT_DP.dp)
            .padding(horizontal = 12.dp)
            .testTag("translation-window-actions"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (onHighlight != null) {
            TranslationCardTextButton(
                title = if (alreadyHighlighted) "已划线" else "划线",
                icon = JerreaderIcon.HIGHLIGHTER,
                onClick = onHighlight,
                enabled = !alreadyHighlighted,
                tag = "translation-window-highlight"
            )
        }
        TranslationCardTextButton(
            title = "拷贝",
            icon = JerreaderIcon.COPY,
            onClick = onCopy,
            tag = "translation-window-copy"
        )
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

@Composable
internal fun ReaderBlurControl(available: Boolean, reset: () -> Unit) {
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("reader.surface", 0)
    val level = com.jerreader.shared.ui.readerBlurLevel
    fun select(value: Int) {
        level.value = value
        prefs.edit().putInt("blur", value).apply()
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("背景模糊", Modifier.weight(1f))
            androidx.compose.material3.TextButton({ select(2); reset() }) { Text("重置") }
        }
        Row(Modifier.fillMaxWidth().testTag("reader-blur")) {
            listOf("关", "轻", "中", "强").forEachIndexed { i, label ->
                androidx.compose.material3.FilterChip(selected = level.value == i, onClick = { select(i) },
                    label = { Text(label) }, modifier = Modifier.weight(1f))
            }
        }
        if (!available && level.value > 0) Text("当前页面不支持模糊，已使用实底保护文字。", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
    }
}
