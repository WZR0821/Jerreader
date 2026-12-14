package com.jerreader.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jerreader.shared.library.ReaderAnnotationColor
import androidx.compose.ui.platform.testTag
import kotlin.math.roundToInt

enum class BookSearchPhase { IDLE, SEARCHING, MORE, RESULTS, EMPTY, UNSUPPORTED, FAILED }

private enum class NavigationSection(val title: String, val icon: JerreaderIcon) {
    Contents("目录", JerreaderIcon.TABLE_OF_CONTENTS),
    Search("搜索", JerreaderIcon.SEARCH),
    Bookmarks("书签", JerreaderIcon.BOOKMARK_OUTLINE),
    Annotations("批注", JerreaderIcon.PENCIL_LINE)
}

/**
 * 阅读导航 as iOS `ReaderNavigationSheet` draws it (2.10.0, R2 A4): a segmented
 * 目录｜搜索｜书签｜批注 picker, a hairline, then the chosen list. Hosted in a
 * [JerreaderSheet], which draws the title and the 完成 button. The current
 * chapter has an accent bar at the row's start, accent semibold title and a
 * tinted row, and the contents list opens scrolled to it; nested chapters
 * indent 16dp a level. Empty states are the iOS centred icon, title and line.
 */
@Composable
fun ReaderNavigationPanel(
    chapters: List<ReaderChapter>,
    bookmarks: List<ReaderBookmarkItem>,
    annotations: List<ReaderAnnotationItem>,
    searchQuery: String,
    searchResults: List<ReaderSearchResultItem>,
    isSearching: Boolean,
    searchMessage: String?,
    onSearchQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onSelectSearchResult: (String) -> Unit,
    onSelectChapter: (String) -> Unit,
    onSelectBookmark: (String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onSelectAnnotation: (String) -> Unit,
    onEditAnnotation: (String) -> Unit,
    onDeleteAnnotation: (String) -> Unit,
    modifier: Modifier = Modifier,
    currentChapterTitle: String? = null,
    initialSection: Int = 0,
    currentChapterId: String? = null,
    collapsed: Set<String> = emptySet(),
    onToggleChapter: (String) -> Unit = {},
    phase: BookSearchPhase = BookSearchPhase.IDLE,
    selectedHit: String? = null,
    onLoadMore: () -> Unit = {}
) {
    val colors = jerreaderPalette
    var section by remember { mutableStateOf(NavigationSection.entries[initialSection.coerceIn(0, 3)]) }
    Column(modifier.fillMaxSize()) {
        JerreaderPillPicker(
            options = NavigationSection.entries.map { JerreaderPillOption(it, it.title, it.icon, "navSection-${it.name}") },
            selected = section,
            onSelect = { section = it },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
        )
        HorizontalDivider(color = colors.line, thickness = 0.5.dp)
        val states = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        states.SaveableStateProvider(section.name) {
        when (section) {
            NavigationSection.Contents -> ContentsSection(chapters, currentChapterId, currentChapterTitle, collapsed, onToggleChapter, onSelectChapter)
            NavigationSection.Search -> SearchSection(
                searchQuery, searchResults, isSearching, searchMessage,
                onSearchQueryChange, onSearch, onSelectSearchResult, phase, selectedHit, onLoadMore
            )
            NavigationSection.Bookmarks -> BookmarksSection(bookmarks, onSelectBookmark, onDeleteBookmark)
            NavigationSection.Annotations -> AnnotationsSection(
                annotations, onSelectAnnotation, onEditAnnotation, onDeleteAnnotation
            )
        }
        }
    }
}

@Composable
private fun NavigationEmpty(icon: JerreaderIcon, title: String, description: String) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top
    ) {
        Spacer(Modifier.size(48.dp))
        JerreaderGlyph(icon, jerreaderPalette.secondaryText, Modifier.size(40.dp))
        Spacer(Modifier.size(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.size(6.dp))
        Text(
            description,
            style = MaterialTheme.typography.bodyMedium,
            color = jerreaderPalette.secondaryText,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ContentsSection(
    chapters: List<ReaderChapter>,
    currentChapterId: String?,
    currentChapterTitle: String?,
    collapsed: Set<String>,
    onToggleChapter: (String) -> Unit,
    onSelectChapter: (String) -> Unit
) {
    if (chapters.isEmpty()) {
        NavigationEmpty(
            JerreaderIcon.TABLE_OF_CONTENTS, "这本书没有目录",
            "这份文件既没有目录，也只有一个正文文件。仍可使用页面左右区域、底部按钮或进度条阅读。"
        )
        return
    }
    val colors = jerreaderPalette
    val parents = remember(chapters) {
        chapters.filterIndexed { i, c -> (chapters.getOrNull(i + 1)?.depth ?: -1) > c.depth }
            .mapTo(mutableSetOf()) { it.id }
    }
    val rows = remember(chapters, collapsed) {
        var hiddenBelow = Int.MAX_VALUE
        chapters.filter { item ->
            if (item.depth > hiddenBelow) false
            else {
                hiddenBelow = if (item.id in collapsed) item.depth else Int.MAX_VALUE
                true
            }
        }
    }
    val currentIndex = rows.indexOfFirst { row ->
        if (currentChapterId != null) row.id == currentChapterId else row.title == currentChapterTitle
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0))
    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.runtime.LaunchedEffect(currentChapterId) {
        if (currentIndex >= 0 && listState.firstVisibleItemIndex == currentIndex) {
            androidx.compose.runtime.withFrameNanos { }
            val half = (listState.layoutInfo.viewportSize.height - with(density) { 46.dp.roundToPx() }) / 2
            listState.scrollToItem(currentIndex, -half.coerceAtLeast(0))
        }
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        items(rows.size, key = { rows[it].id }) { index ->
            val chapter = rows[index]
            val isCurrent = index == currentIndex
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(if (isCurrent) colors.accent.copy(alpha = 0.10f) else Color.Transparent)
                    .clickable(enabled = chapter.navigable) { onSelectChapter(chapter.id) }
                    .semantics { selected = isCurrent }
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // A filled bar rather than a check: "you are here", not "done".
                    Box(
                        Modifier.size(3.dp, 22.dp)
                            .background(if (isCurrent) colors.accent else Color.Transparent, RoundedCornerShape(1.5.dp))
                    )
                    Spacer(Modifier.width(10.dp + (chapter.depth.coerceAtMost(5) * 16).dp))
                    if (chapter.id in parents) {
                        val folded = chapter.id in collapsed
                        Box(Modifier.size(44.dp)
                            .clickable(onClickLabel = if (folded) "展开" else "收起") { onToggleChapter(chapter.id) }
                            .semantics { contentDescription = (if (folded) "展开" else "收起") + chapter.title }
                            .testTag("reader-fold-${chapter.id}"), contentAlignment = Alignment.Center) {
                            JerreaderGlyph(if (folded) JerreaderIcon.CHEVRON_RIGHT else JerreaderIcon.CHEVRON_DOWN,
                                colors.secondaryText, Modifier.size(14.dp))
                        }
                    }
                    Text(
                        chapter.title,
                        modifier = Modifier.weight(1f),
                        color = if (isCurrent) colors.accent else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    // iOS: the chapter's start in the book, caption monospaced digits, secondary.
                    chapter.startProgress?.let { start ->
                        Text(
                            "${(start * 100).roundToInt()}%",
                            modifier = Modifier.padding(start = 10.dp).testTag("reader-nav-chapter-percent"),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = colors.secondaryText
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), color = colors.line, thickness = 0.5.dp)
            }
        }
    }
}

@Composable
private fun SearchSection(
    query: String,
    results: List<ReaderSearchResultItem>,
    isSearching: Boolean,
    message: String?,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onSelect: (String) -> Unit,
    phase: BookSearchPhase,
    selectedHit: String?,
    onLoadMore: () -> Unit
) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    fun submit() { focus.clearFocus(); onSearch() }
    val colors = jerreaderPalette
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(14.dp)
                .background(colors.paper, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            JerreaderGlyph(JerreaderIcon.SEARCH, colors.secondaryText, Modifier.size(18.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text("搜索整本书", color = colors.secondaryText, maxLines = 1)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank() && !isSearching) submit() }),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (query.isNotEmpty()) {
                Box(Modifier.size(24.dp).clickable { onQueryChange("") }, contentAlignment = Alignment.Center) {
                    JerreaderGlyph(JerreaderIcon.CLOSE_CIRCLE_FILLED, colors.secondaryText, Modifier.size(18.dp))
                }
            }
            Text(
                if (isSearching) "搜索中…" else "搜索",
                color = if (query.isNotBlank() && !isSearching) colors.accent else colors.secondaryText,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(enabled = query.isNotBlank() && !isSearching) { submit() }
            )
        }
        val state = rememberLazyListState(initialFirstVisibleItemIndex = results.indexOfFirst { it.id == selectedHit }.coerceAtLeast(0))
        androidx.compose.runtime.LaunchedEffect(query) {
            if (results.isEmpty()) state.scrollToItem(0)
        }
        when {
            results.isNotEmpty() -> {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(when (phase) {
                        BookSearchPhase.RESULTS -> "找到 ${results.size} 处匹配"
                        BookSearchPhase.FAILED -> "已显示 ${results.size} 条 · 读取中断"
                        else -> "已显示 ${results.size} 条"
                    }, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = colors.secondaryText)
                    if (isSearching) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else if (phase == BookSearchPhase.MORE || phase == BookSearchPhase.FAILED) {
                        Text(if (phase == BookSearchPhase.MORE) "继续加载" else "重试",
                            Modifier.clickable(onClick = onLoadMore).padding(8.dp), color = colors.accent)
                    }
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state) {
                    items(results, key = ReaderSearchResultItem::id) { result ->
                        Column(Modifier.fillMaxWidth().background(if (result.id == selectedHit) colors.accent.copy(alpha = 0.1f)
                            else Color.Transparent).clickable { onSelect(result.id) }.testTag("hit-${result.id}")) {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                result.chapterTitle?.takeIf(String::isNotBlank)?.let {
                                    Text(it, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                                        color = colors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                val word = query.trim()
                                val excerpt = result.excerpt
                                val text = androidx.compose.ui.text.buildAnnotatedString {
                                    append(excerpt)
                                    if (word.isNotEmpty()) {
                                        var offset = excerpt.indexOf(word, ignoreCase = true)
                                        while (offset >= 0) {
                                            addStyle(androidx.compose.ui.text.SpanStyle(color = colors.accent, fontWeight = FontWeight.Bold),
                                                offset, offset + word.length)
                                            offset = excerpt.indexOf(word, offset + word.length, ignoreCase = true)
                                        }
                                    }
                                }
                                Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            HorizontalDivider(Modifier.padding(start = 16.dp), color = colors.line, thickness = 0.5.dp)
                        }
                    }
                    if (phase == BookSearchPhase.MORE) item {
                        Text("继续加载", Modifier.fillMaxWidth().clickable(onClick = onLoadMore).padding(16.dp),
                            color = colors.accent, textAlign = TextAlign.Center)
                    }
                }
            }
            isSearching -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(28.dp), color = colors.accent, strokeWidth = 2.5.dp)
            }
            phase == BookSearchPhase.EMPTY -> NavigationEmpty(JerreaderIcon.SEARCH, "没有找到匹配结果", "试试更短的词或检查输入。")
            phase == BookSearchPhase.UNSUPPORTED -> NavigationEmpty(JerreaderIcon.SEARCH, "当前内容不支持搜索", message.orEmpty())
            phase == BookSearchPhase.FAILED -> NavigationEmpty(JerreaderIcon.SEARCH, "无法搜索", message.orEmpty())
            else -> NavigationEmpty(JerreaderIcon.TEXT_LINE_MAGNIFY, "搜索书中内容", "输入词语或句子，可从结果直接跳转到原文位置。")
        }
    }
}

@Composable
private fun BookmarksSection(
    bookmarks: List<ReaderBookmarkItem>,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    if (bookmarks.isEmpty()) {
        NavigationEmpty(JerreaderIcon.BOOKMARK_OUTLINE, "还没有书签", "回到正文后，点按顶部书签按钮即可保存当前页。")
        return
    }
    val colors = jerreaderPalette
    LazyColumn(Modifier.fillMaxSize()) {
        items(bookmarks, key = ReaderBookmarkItem::id) { bookmark ->
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().clickable { onSelect(bookmark.id) }.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                bookmark.title, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${(bookmark.progress * 100).roundToInt()}%",
                                style = MaterialTheme.typography.labelMedium, color = colors.secondaryText
                            )
                        }
                        Text(
                            bookmark.detail, style = MaterialTheme.typography.bodySmall,
                            color = colors.secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        "删除", color = colors.vermilion, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clickable { onDelete(bookmark.id) }.padding(12.dp)
                    )
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), color = colors.line, thickness = 0.5.dp)
            }
        }
    }
}

@Composable
private fun AnnotationsSection(
    annotations: List<ReaderAnnotationItem>,
    onSelect: (String) -> Unit,
    onEdit: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    if (annotations.isEmpty()) {
        NavigationEmpty(
            JerreaderIcon.HIGHLIGHTER, "还没有划线或笔记", "选择正文后，从译文浮窗的更多菜单添加划线或笔记。"
        )
        return
    }
    val colors = jerreaderPalette
    LazyColumn(Modifier.fillMaxSize()) {
        items(annotations, key = ReaderAnnotationItem::id) { annotation ->
            val tint = ReaderAnnotationColor.entries.firstOrNull { it.id == annotation.color }
                ?.let { Color(it.tintArgb) } ?: colors.accent
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().clickable { onSelect(annotation.id) }.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Box(Modifier.padding(top = 7.dp).size(9.dp).background(tint, CircleShape))
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            annotation.selectedText, style = MaterialTheme.typography.bodyMedium,
                            maxLines = 3, overflow = TextOverflow.Ellipsis
                        )
                        if (annotation.noteText.isNotBlank()) {
                            Text(
                                annotation.noteText, style = MaterialTheme.typography.bodySmall,
                                color = colors.secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            "编辑", color = colors.accent, style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.clickable { onEdit(annotation.id) }.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                        Text(
                            "删除", color = colors.vermilion, style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.clickable { onDelete(annotation.id) }.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), color = colors.line, thickness = 0.5.dp)
            }
        }
    }
}
