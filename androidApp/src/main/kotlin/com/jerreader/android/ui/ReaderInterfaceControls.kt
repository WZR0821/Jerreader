package com.jerreader.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.android.reader.ReaderSheetCard
import com.jerreader.android.reader.ReaderSheetDivider
import com.jerreader.android.reader.ReaderSheetPillRow
import com.jerreader.android.reader.ReaderSheetRows
import com.jerreader.android.reader.ReaderSheetSliderRow
import com.jerreader.android.reader.ReaderSheetToggleRow
import com.jerreader.android.settings.AndroidAppSettingsStore
import com.jerreader.shared.library.ReaderInterfaceDefaults
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.translation.ReaderEdgeMode
import com.jerreader.shared.ui.JerreaderPillOption
import com.jerreader.shared.ui.JerreaderSegmentedPicker
import com.jerreader.shared.ui.jerreaderPalette
import kotlin.math.roundToInt

/**
 * 阅读与翻译 › 阅读界面, as the iOS 2.0 `ReaderSettingsView.interfaceSection`:
 * a card with 翻页效果 and the 界面布局 pills (标准 and 沉浸, tagged `readerLayout-<mode>`
 * like the iOS identifiers) over what the layout does, the status-bar switch
 * (the immersive layout always hides the status bar, so the switch shows in
 * the standard one only, coming and going with the card's spring), the two
 * bar transparencies and 日语注音. These apply to every book. Where the bars are
 * glass ([showsBarTransparency] false) the transparencies are left out, as on
 * iOS; the stored values stay.
 */
@Composable
fun ReaderInterfaceSection(
    store: AndroidAppSettingsStore,
    modifier: Modifier = Modifier,
    showsBarTransparency: Boolean = true
) {
    val state by store.preferences.collectAsStateWithLifecycle()
    ReaderSheetCard(
        title = "阅读界面",
        modifier = modifier,
        footer = if (showsBarTransparency) {
            "只调整控制栏背景，按钮保持清晰。日语注音仅显示在翻译卡片中；这些选项对所有书生效。"
        } else {
            "日语注音仅显示在翻译卡片中；这些选项对所有书生效。"
        }
    ) {
        ReaderSheetPillRow(
            title = "界面布局",
            options = ReaderLayoutMode.entries.map { mode ->
                JerreaderPillOption(mode, mode.title, testTag = "readerLayout-${mode.storageValue}")
            },
            selected = state.layoutMode,
            onSelect = store::updateLayoutMode,
            detail = state.layoutMode.detail
        )
        ReaderSheetDivider()
        TurnEffectRow()
        ReaderSheetRows(visible = state.layoutMode == ReaderLayoutMode.STANDARD) {
            ReaderSheetDivider()
            ReaderSheetToggleRow("隐藏状态栏", state.immersiveReading, store::updateImmersiveReading)
        }
        if (showsBarTransparency) {
            ReaderSheetDivider()
            TransparencyRow("顶部栏透明度", state.topBarTransparency, store::updateTopBarTransparency)
            ReaderSheetDivider()
            TransparencyRow("底部栏透明度", state.bottomBarTransparency, store::updateBottomBarTransparency)
        }
        ReaderSheetDivider()
        ReaderSheetToggleRow("日语注音", state.japaneseFuriganaEnabled, store::updateJapaneseFurigana)
    }
}

/** iOS `ReaderEdgeModePicker`: its name, the system segments and what the choice does. */
@Composable
internal fun ReaderEdgeModeRow(selected: ReaderEdgeMode, onSelect: (ReaderEdgeMode) -> Unit, modifier: Modifier = Modifier) {
    // The picker's 44dp box holds a 32dp track, so 2dp here reads as iOS's 8.
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("边缘轻点翻页", style = MaterialTheme.typography.bodyLarge)
        JerreaderSegmentedPicker(
            options = ReaderEdgeMode.entries.map { it to it.title },
            selected = selected,
            onSelect = onSelect
        )
        Text(
            when (selected) {
                ReaderEdgeMode.OFF -> "轻扫或用上下页按钮翻页。"
                ReaderEdgeMode.BLANK -> "仅点按两侧空白处翻页。点到文字仍可查词或翻译。"
                ReaderEdgeMode.FULL -> "点按两侧翻页，正文中间可查词或翻译。"
            },
            style = MaterialTheme.typography.labelMedium,
            color = jerreaderPalette.secondaryText
        )
    }
}

/** 翻页效果 (3.0.0 §9.5): one choice for comics and for the paged text of a book. */
@Composable
private fun TurnEffectRow() {
    val prefs = LocalContext.current.getSharedPreferences("reader.surface", 0)
    var effect by remember { mutableIntStateOf(prefs.getInt("turnEffect", 1)) }
    ReaderSheetPillRow(
        title = "翻页效果",
        options = listOf("无动画", "滑动", "仿真翻页").mapIndexed { value, name ->
            JerreaderPillOption(value, name, testTag = "readerTurnEffect-$value")
        },
        selected = effect,
        onSelect = {
            effect = it
            prefs.edit().putInt("turnEffect", it).apply()
        },
        modifier = Modifier.testTag("comic-paper-turn"),
        detail = "正文马上生效，漫画和图片 PDF 重开后生效。选“无动画”，点边缘和按钮直接换页，正文用手指拖仍跟手。滚动阅读、条漫和文字版 PDF 不卷页。开了减少动态效果，仿真翻页改为直接换页；内存较小的设备改用滑动。"
    )
}

/** The slider reads as the share of the bar left see-through, in steps of 5%. */
@Composable
private fun TransparencyRow(title: String, value: Float, onChange: (Float) -> Unit) {
    val shown = 1f - ReaderInterfaceDefaults.backgroundOpacity(value)
    ReaderSheetSliderRow(
        title = title,
        valueText = "${(shown * 100).roundToInt()}%",
        value = shown,
        range = 0f..1f,
        steps = 19,
        onValueChange = { onChange((it * 20).roundToInt() / 20f) }
    )
}
