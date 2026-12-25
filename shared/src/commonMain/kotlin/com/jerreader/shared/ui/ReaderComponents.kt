package com.jerreader.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jerreader.shared.library.ReaderAnnotationColor
import com.jerreader.shared.library.ReaderAppearance
import com.jerreader.shared.library.ReaderFontOption
import com.jerreader.shared.library.ReaderTextOrientation
import com.jerreader.shared.library.ReaderThemeOption

data class ReaderChapter(
    val id: String,
    val title: String,
    val depth: Int,
    /** Where the chapter starts in the whole book, 0..1 (iOS `startProgression`); null when not known. */
    val startProgress: Double? = null,
    val navigable: Boolean = true
)

data class ReaderBookmarkItem(
    val id: String,
    val title: String,
    val detail: String?,
    val progress: Double,
    val time: String
)

data class ReaderAnnotationItem(
    val id: String,
    val selectedText: String,
    val noteText: String,
    val color: String,
    val progress: Double,
    val chapterTitle: String
)

data class ReaderSearchResultItem(
    val id: String,
    val excerpt: String,
    val chapterTitle: String?,
    /** iOS: how far into the book the hit is, shown at the row's end. */
    val progress: Double? = null
)

/** Slim reader header: only what has to stay visible while reading. */
@Composable
fun ReaderTopBar(
    title: String,
    isBookmarked: Boolean,
    onBack: () -> Unit,
    onToggleBookmark: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ReaderBarButton("返回", onClick = onBack)
                Text(
                    text = title,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                ReaderBarButton(
                    text = if (isBookmarked) "★ 书签" else "☆ 书签",
                    onClick = onToggleBookmark,
                    highlighted = isBookmarked
                )
            }
            JerreaderDivider()
        }
    }
}

/**
 * Reading controls live at the bottom, like the iOS reader: progress first,
 * then navigation. Nothing here overlaps the first line of the page.
 */
@Composable
fun ReaderBottomBar(
    progress: Double,
    showProgress: Boolean,
    onProgressChange: (Double) -> Unit,
    canGoToPreviousChapter: Boolean,
    canGoToNextChapter: Boolean,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onPreviousPage: () -> Unit,
    onNextPage: () -> Unit,
    onTableOfContents: () -> Unit,
    onAppearance: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column {
            JerreaderDivider()
            if (showProgress) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Slider(
                        value = progress.toFloat().coerceIn(0f, 1f),
                        onValueChange = { onProgressChange(it.toDouble()) },
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "${(progress * 100).toInt()}%",
                        modifier = Modifier.padding(start = 8.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
                    .padding(horizontal = 2.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ReaderBarButton("目录", onClick = onTableOfContents)
                ReaderBarButton("上一章", enabled = canGoToPreviousChapter, onClick = onPreviousChapter)
                ReaderBarButton("上一页", onClick = onPreviousPage)
                ReaderBarButton("下一页", onClick = onNextPage)
                ReaderBarButton("下一章", enabled = canGoToNextChapter, onClick = onNextChapter)
                ReaderBarButton("Aa", onClick = onAppearance)
            }
        }
    }
}

@Composable
private fun ReaderBarButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    highlighted: Boolean = false
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 8.dp,
            vertical = 4.dp
        )
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false,
            color = if (highlighted) {
                MaterialTheme.colorScheme.primary
            } else {
                LocalContentColorOrDefault()
            }
        )
    }
}

@Composable
private fun LocalContentColorOrDefault() = androidx.compose.material3.LocalContentColor.current

/**
 * The body of 划线与笔记 as iOS `ReaderAnnotationEditor` forms it. The host is a
 * [JerreaderSheet] that draws the title, 取消 and 保存, so it holds the draft.
 * [onDelete] is null for a passage that has no saved marker yet.
 */
@Composable
fun ReaderAnnotationEditor(
    selectedText: String,
    note: String,
    color: String,
    onNoteChange: (String) -> Unit,
    onColorChange: (String) -> Unit,
    onDelete: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val colors = jerreaderPalette
    Column(
        modifier = modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 14.6.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(PlainFormGroupSpacing)
    ) {
        CompositionLocalProvider(LocalGroupedFormSpacing provides PlainFormSpacing, LocalSettingsHeader provides true) {
            SettingsGroup("原文") {
                SelectionContainer {
                    Text(
                        selectedText, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }
            SettingsGroup("划线颜色") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ReaderAnnotationColor.entries.forEach { option ->
                        val selected = color == option.id
                        Box(
                            Modifier.size(44.dp)
                                .selectable(selected = selected, role = Role.RadioButton) { onColorChange(option.id) }
                                .semantics { contentDescription = option.title },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier.size(30.dp)
                                    .background(Color(option.tintArgb).copy(alpha = 1f), CircleShape)
                                    .border(
                                        2.dp,
                                        if (selected) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f) else Color.Transparent,
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) JerreaderGlyph(JerreaderIcon.CHECK, Color.White, Modifier.size(14.dp))
                            }
                        }
                    }
                }
            }
            SettingsGroup("笔记") {
                BasicTextField(
                    value = note,
                    onValueChange = onNoteChange,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 130.dp)
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                        .semantics { contentDescription = "笔记内容" },
                    // The whole 130-high box takes the tap, not only the first line.
                    decorationBox = { field -> Box(Modifier.heightIn(min = 102.dp)) { field() } }
                )
            }
            if (onDelete != null) {
                SettingsGroup("") {
                    Box(
                        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onDelete)
                            .heightIn(min = FormRowMinHeight).padding(horizontal = 20.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text("删除划线与笔记", style = MaterialTheme.typography.bodyLarge, color = colors.vermilion)
                    }
                }
            }
        }
    }
}

@Composable
fun ReaderTableOfContents(
    chapters: List<ReaderChapter>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.padding(vertical = 10.dp)) {
        Text(
            "目录",
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold
        )
        if (chapters.isEmpty()) {
            Text("该 EPUB 没有可用目录。", modifier = Modifier.padding(20.dp))
        } else {
            LazyColumn(modifier = Modifier.heightIn(max = 520.dp)) {
                items(chapters, key = ReaderChapter::id) { chapter ->
                    TextButton(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (chapter.depth * 18).dp),
                        onClick = { onSelect(chapter.id) }
                    ) {
                        Text(
                            text = chapter.title,
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * Reading settings. The panel scrolls: text direction and the PDF paper switch
 * used to sit below the fold of a non-scrolling dialog, which made 横排/竖排
 * unreachable on a phone.
 */
@Composable
fun ReaderAppearancePanel(
    appearance: ReaderAppearance,
    onChange: (ReaderAppearance) -> Unit,
    isPdf: Boolean = false,
    /** Set when the panel sits inside a page that already scrolls. */
    embedded: Boolean = false,
    interfaceControls: @Composable () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Column(
        modifier = if (embedded) {
            modifier.fillMaxWidth()
        } else {
            modifier.fillMaxWidth().heightIn(max = 560.dp)
        }
    ) {
        if (!embedded) {
            Text(
                "阅读设置",
                modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 10.dp),
                style = MaterialTheme.typography.titleLarge
            )
        }
        Column(
            modifier = Modifier
                .then(
                    if (embedded) Modifier else Modifier.verticalScroll(rememberScrollState())
                )
                .padding(horizontal = if (embedded) 0.dp else 14.dp)
                .padding(bottom = if (embedded) 0.dp else 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            interfaceControls()
            if (isPdf) {
                Text(
                    "PDF 保留原文件版式，字号、行距和字体由 PDF 页面决定。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            } else JerreaderSection("版式") {
                JerreaderRow("字号") {
                    JerreaderStepper(
                        value = "${(appearance.fontScale * 100).toInt()}%",
                        canDecrease = appearance.fontScale > 0.8,
                        canIncrease = appearance.fontScale < 2.0,
                        onDecrease = {
                            onChange(
                                appearance.copy(
                                    fontScale = (appearance.fontScale - 0.1).coerceAtLeast(0.8)
                                )
                            )
                        },
                        onIncrease = {
                            onChange(
                                appearance.copy(
                                    fontScale = (appearance.fontScale + 0.1).coerceAtMost(2.0)
                                )
                            )
                        }
                    )
                }
                NumericAppearanceRow("行距", appearance.lineHeight, 1.0, 2.0) {
                    onChange(appearance.copy(lineHeight = it))
                }
                NumericAppearanceRow("段间距", appearance.paragraphSpacing, 0.0, 2.0) {
                    onChange(appearance.copy(paragraphSpacing = it))
                }
                NumericAppearanceRow("左右边距", appearance.pageMargins, 0.5, 2.0) {
                    onChange(appearance.copy(pageMargins = it))
                }
                JerreaderRow("字体") {
                    JerreaderSegmented(
                        options = listOf(
                            ReaderFontOption.PUBLICATION to "原书",
                            ReaderFontOption.SERIF to "衬线",
                            ReaderFontOption.SANS_SERIF to "黑体"
                        ),
                        selected = appearance.font,
                        onSelect = { onChange(appearance.copy(font = it)) }
                    )
                }
            }

            JerreaderSection(
                title = "翻页与方向",
                footnote = if (isPdf) {
                    "PDF 的翻页方向由原文件决定。"
                } else {
                    "「原书」保留出版物声明的横竖排与翻页方向；「横排」强制章节间与章节内都从左向右。"
                }
            ) {
                if (!isPdf) {
                    JerreaderRow("阅读方式") {
                        JerreaderSegmented(
                            options = listOf(false to "分页", true to "滚动"),
                            selected = appearance.scroll,
                            onSelect = { onChange(appearance.copy(scroll = it)) }
                        )
                    }
                    JerreaderRow("文字方向") {
                        JerreaderSegmented(
                            options = listOf(
                                ReaderTextOrientation.PUBLICATION to "原书",
                                ReaderTextOrientation.HORIZONTAL to "横排",
                                ReaderTextOrientation.VERTICAL to "竖排"
                            ),
                            selected = appearance.orientation,
                            onSelect = { onChange(appearance.copy(orientation = it)) }
                        )
                    }
                }
                if (isPdf) {
                    JerreaderRow(
                        label = "论文双栏模式",
                        detail = "点按识别只使用所点的左栏或右栏。"
                    ) {
                        Switch(
                            checked = appearance.pdfPaperModeEnabled,
                            onCheckedChange = {
                                onChange(appearance.copy(pdfPaperModeEnabled = it))
                            }
                        )
                    }
                }
            }

            JerreaderSection("主题与配色") {
                JerreaderRow("阅读主题") {
                    JerreaderSegmented(
                        options = listOf(
                            ReaderThemeOption.LIGHT to "浅色",
                            ReaderThemeOption.SEPIA to "护眼",
                            ReaderThemeOption.COOL_GRAY to "冷灰",
                            ReaderThemeOption.DARK to "深色"
                        ),
                        selected = appearance.theme,
                        onSelect = { onChange(appearance.copy(theme = it)) }
                    )
                }
                OutlinedTextField(
                    value = appearance.customBackgroundHex,
                    onValueChange = { value ->
                        onChange(appearance.copy(customBackgroundHex = normalizedHexInput(value)))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("自定义背景色 #RRGGBB", style = MaterialTheme.typography.bodySmall) },
                    textStyle = MaterialTheme.typography.bodyMedium,
                    singleLine = true
                )
                OutlinedTextField(
                    value = appearance.customSelectionColorHex,
                    onValueChange = { value ->
                        onChange(
                            appearance.copy(customSelectionColorHex = normalizedHexInput(value))
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("自定义选区色 #RRGGBB", style = MaterialTheme.typography.bodySmall) },
                    textStyle = MaterialTheme.typography.bodyMedium,
                    singleLine = true
                )
            }
        }
    }
}

private fun normalizedHexInput(value: String): String {
    val trimmed = value.trim().uppercase()
    if (trimmed.isEmpty()) return ""
    val digits = trimmed.removePrefix("#").take(6).filter { it in "0123456789ABCDEF" }
    return "#$digits"
}

@Composable
private fun NumericAppearanceRow(
    label: String,
    value: Double,
    minimum: Double,
    maximum: Double,
    onChange: (Double) -> Unit
) {
    JerreaderRow(label) {
        JerreaderStepper(
            value = value.toString().take(3),
            canDecrease = value > minimum,
            canIncrease = value < maximum,
            onDecrease = { onChange((value - 0.1).coerceAtLeast(minimum)) },
            onIncrease = { onChange((value + 0.1).coerceAtMost(maximum)) }
        )
    }
}
