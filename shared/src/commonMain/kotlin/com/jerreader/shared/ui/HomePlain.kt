package com.jerreader.shared.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryShelfKind
import kotlin.math.roundToInt

/** 原生's home (3.0.0): one card for the book on the desk and a row of covers
 * per section. No spines, desk, ribbon or pull gestures; covers open the book. */
@Composable
internal fun HomePlain(
    novels: List<LibraryBook>, comics: List<LibraryBook>, book: LibraryBook?, loading: Boolean, reveal: String?,
    info: DeskContent, open: (LibraryBook) -> Unit, actions: (LibraryBook, () -> Unit) -> LibraryBookActions,
    showAll: (LibraryShelfKind) -> Unit, add: (LibraryShelfKind?) -> Unit, restore: () -> Unit,
    cover: @Composable (LibraryBook) -> Unit, toolbar: @Composable RowScope.() -> Unit
) {
    CompositionLocalProvider(LocalDensity provides homeDensity()) {
        BoxWithConstraints(Modifier.fillMaxSize().storeScene(home = true)) {
            val density = LocalDensity.current
            val w = maxWidth.value
            val h = maxHeight.value
            val pad = w >= 600 && !(w > h && h < 540)
            val top = (WindowInsets.statusBars.getTop(density) / density.density).roundToInt()
            Column(Modifier.fillMaxSize()) {
                StoreLintel(StoreTitle.SHELF, home = true, height = ((if (pad) 66 else 61) + top).dp, trailing = toolbar)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(top = 14.dp, bottom = if (pad) 25.dp else 108.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp)) {
                    if (book != null) HomeContinueCard(book, info, open, actions(book) { open(book) }, cover)
                    else if (!loading) HomeEmptyCard({ add(null) }, restore)
                    for (kind in LibraryShelfKind.entries) {
                        HomeCoverRow(kind, if (kind == LibraryShelfKind.BOOKS) novels else comics, reveal,
                            open, actions, { showAll(kind) }, { add(kind) }, cover)
                    }
                }
            }
        }
    }
}

/** A cover that opens its book on a tap and shows the home menu on a long press. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomePlainCover(
    book: LibraryBook, width: Int, height: Int, label: String, tag: String, open: () -> Unit,
    actions: LibraryBookActions, cover: @Composable (LibraryBook) -> Unit
) {
    var menuVisible by remember(book.id) { mutableStateOf(false) }
    Box(Modifier.size(width.dp, height.dp).testTag(tag)
        .clearAndSetSemantics {
            role = Role.Button
            contentDescription = label
            onClick("打开") { open(); true }
            onLongClick("管理书籍") { menuVisible = true; true }
            customActions = actions.spoken()
        }
        .combinedClickable(onClick = open, onLongClick = { menuVisible = true })) {
        Box(Modifier.fillMaxSize().jerreaderBookCover(elevated = false)) { cover(book) }
        if (menuVisible) LibraryBookMenu(true, { menuVisible = false }, actions)
    }
}

/** 接着读: the same book, sentence and progress the desk shows. */
@Composable
private fun HomeContinueCard(
    book: LibraryBook, info: DeskContent, open: (LibraryBook) -> Unit, actions: LibraryBookActions,
    cover: @Composable (LibraryBook) -> Unit
) {
    val p = jerreaderPalette.store
    val progress = if (book.lastOpenedAtEpochMillis == null) 0f else book.lastReadProgress.toFloat().coerceIn(0f, 1f)
    Row(Modifier.padding(horizontal = 20.dp).fillMaxWidth().storePanel(StorePanelKind.HERO).padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        HomePlainCover(book, 92, 132, book.homeVolume.button, "home-primary", { open(book) }, actions, cover)
        Column(Modifier.weight(1f).heightIn(min = 132.dp).clickable { open(book) },
            verticalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(book.title, Modifier.testTag("home-title"), color = p.text, fontSize = 18.sp, lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val detail = info.chapter?.takeIf { it.isNotEmpty() } ?: book.author
                if (!detail.isNullOrEmpty()) Text(detail, Modifier.padding(top = 2.dp), color = p.secondaryText,
                    fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (info.source != null) Text(info.source, Modifier.padding(top = 6.dp).testTag("home-quote"),
                    color = p.text, fontFamily = FontFamily.Serif, fontSize = 14.sp, lineHeight = 22.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (book.lastOpenedAtEpochMillis == null || book.homeVolume.finished) {
                Text(if (book.lastOpenedAtEpochMillis == null) "还没开始" else "已读完",
                    color = p.secondaryText, fontSize = 13.sp)
            } else Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                JerreaderProgressBar(progress, Modifier.weight(1f), tint = p.accent, track = p.label.first())
                Text((progress * 100).roundToInt().toString() + "%", color = p.secondaryText, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun HomeEmptyCard(add: () -> Unit, restore: () -> Unit) {
    val p = jerreaderPalette.store
    Column(Modifier.padding(horizontal = 20.dp).fillMaxWidth().storePanel(StorePanelKind.HERO).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("把第一本书放进来", color = p.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text("EPUB、PDF、TXT、DOCX、漫画", color = p.text, fontSize = 14.sp)
        Text("本机保存，不会上传", color = p.secondaryText, fontSize = 14.sp)
        Box(Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 46.dp).storeButtonFill()
            .testTag("home-primary").clickable(onClick = add), contentAlignment = Alignment.Center) {
            Text("导入书籍", color = p.buttonText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClick = restore),
            contentAlignment = Alignment.Center) {
            Text("从备份恢复", color = p.accent, fontSize = 15.sp)
        }
    }
}

/** One section: its count, 全部, and every cover in a sideways row. */
@Composable
private fun HomeCoverRow(
    kind: LibraryShelfKind, books: List<LibraryBook>, reveal: String?, open: (LibraryBook) -> Unit,
    actions: (LibraryBook, () -> Unit) -> LibraryBookActions, showAll: () -> Unit, add: () -> Unit,
    cover: @Composable (LibraryBook) -> Unit
) {
    val p = jerreaderPalette.store
    val state = rememberLazyListState()
    // A new import scrolls into view, as on the shelf.
    LaunchedEffect(reveal) {
        val index = books.indexOfFirst { it.id == reveal }
        if (index >= 0) state.scrollToItem(index)
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(kind.title, Modifier.alignByBaseline().semantics { heading() }, color = p.text,
                fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(books.size.toString(), Modifier.alignByBaseline().padding(start = 6.dp),
                color = p.secondaryText, fontSize = 15.sp)
            Spacer(Modifier.weight(1f))
            Box(Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 32.dp)
                .clearAndSetSemantics {
                    role = Role.Button
                    contentDescription = kind.title + "，" + books.size + " 本"
                    onClick(kind.allItemsTitle) { showAll(); true }
                }
                .clickable(onClick = showAll), contentAlignment = Alignment.CenterEnd) {
                Text("全部", color = p.accent, fontSize = 15.sp)
            }
        }
        if (books.isEmpty()) {
            Box(Modifier.padding(horizontal = 20.dp).size(112.dp, 160.dp).storePanel().clickable(onClick = add),
                contentAlignment = Alignment.Center) {
                Text("＋\n" + kind.importTitle, color = p.text, fontSize = 13.sp, textAlign = TextAlign.Center)
            }
        } else {
            LazyRow(state = state, contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(books, key = { it.id }) { book ->
                    val percent = (book.lastReadProgress.coerceIn(0.0, 1.0) * 100).roundToInt()
                    val status = when {
                        book.lastOpenedAtEpochMillis == null -> "还没读"
                        book.lastReadProgress >= .995 -> "已读完"
                        else -> "读到 " + percent + "%"
                    }
                    Column(Modifier.width(112.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        HomePlainCover(book, 112, 160, book.title + "，" + status, "home-book-" + book.id,
                            { open(book) }, actions(book) { open(book) }, cover)
                        Text(book.title, Modifier.clearAndSetSemantics { }, color = p.text, fontSize = 13.sp,
                            lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
