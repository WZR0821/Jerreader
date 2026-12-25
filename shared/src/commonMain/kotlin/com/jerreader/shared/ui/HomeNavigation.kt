package com.jerreader.shared.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryShelfKind
import kotlinx.coroutines.delay

internal expect fun Modifier.homeBeadExclusion(): Modifier

val LocalHomeDock = staticCompositionLocalOf<DockIdle?> { null }

@Stable
class DockIdle {
    var small by mutableStateOf(false)
    var allowed by mutableStateOf(false)
    var reviewing by mutableStateOf(false)
    var held by mutableStateOf(false)
    var dragging by mutableStateOf(false)
    var lastTouch by mutableLongStateOf(0L)
    var scrollable by mutableStateOf(false)
    fun reset() { small = false; lastTouch++ }
}

@Composable
fun <T> HomeNavigation(tabs: List<T>, selected: T, onSelect: (T) -> Unit, title: (T) -> String,
                       icon: (T) -> JerreaderIcon, search: () -> Unit, session: DockIdle? = null, badge: (T) -> Int = { 0 }) {
    val p = jerreaderPalette.store
    val searchShape = RoundedCornerShape(p.radii.dock.dp)
    val large = (LocalHomeWindowDensity.current ?: LocalDensity.current).fontScale >= 1.3f
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    if (keyboard) return
    val feedback = LocalHapticFeedback.current
    val reduced = LocalJerreaderReduceMotion.current
    val clock = session ?: remember { DockIdle() }
    val selection by rememberUpdatedState(onSelect)
    var over by remember { mutableIntStateOf(-1) }
    val small = clock.allowed && !clock.reviewing && clock.small && over < 0
    LaunchedEffect(clock.lastTouch, clock.allowed, clock.held, clock.dragging, clock.small, clock.reviewing) {
        if (clock.allowed && !clock.reviewing && !clock.held && !clock.dragging && !clock.small) {
            delay(4200)
            clock.small = true
        }
    }
    var hint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(hint) {
        if (hint != null) { delay(1600); hint = null }
    }
    CompositionLocalProvider(LocalDensity provides homeDensity()) {
        val density = LocalDensity.current
        val bottom = maxOf(21.dp, WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
        val track by animateDpAsState(if (small) 0.dp else 74.dp, spring(.76f, 250f))
        val veil = Modifier.drawBehind {
            if (!small && selected != tabs.firstOrNull()) {
                val top = size.height - 108.dp.toPx()
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, p.canvas.copy(alpha = .95f)),
                    top, (size.height - bottom.toPx()).coerceAtLeast(top + 1f)), Offset(0f, top), androidx.compose.ui.geometry.Size(size.width, size.height - top))
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().then(veil).padding(bottom = bottom), contentAlignment = Alignment.BottomCenter) {
        val left = if (clock.small) 21.dp - (maxWidth - minOf(346.dp, maxWidth)) / 2f else 0.dp
        val slide by animateDpAsState(left, spring(.76f, 250f), label = "dock leading")
        Row(Modifier.width(346.dp).height(62.dp).offset(x = if (reduced) left else slide),
            verticalAlignment = Alignment.Bottom) {
            StoreDock(collapsed = small) {
                if (small || over >= 0) {
                    Box((if (small) Modifier.size(50.dp).homeBeadExclusion() else Modifier.fillMaxSize()).semantics {
                        contentDescription = "展开底栏"
                        onClick { clock.reset(); true }
                    }.pointerInput(clock, tabs) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            clock.dragging = true
                            down.consume()
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val touch = event.changes.firstOrNull { it.id == down.id } ?: break
                                    touch.consume()
                                    if (kotlin.math.abs(touch.position.x - down.position.x) > 6.dp.toPx() || over >= 0) {
                                        val index = ((touch.position.x.toDp().value - 5) / (262f / tabs.size)).toInt()
                                            .coerceIn(tabs.indices)
                                        if (index != over) {
                                            over = index
                                            feedback.performHapticFeedback(HapticFeedbackType.Confirm)
                                        }
                                    }
                                    if (!touch.pressed) {
                                        if (over in tabs.indices && tabs[over] != selected) selection(tabs[over])
                                        clock.reset()
                                        break
                                    }
                                }
                            } finally { over = -1; clock.dragging = false }
                        }
                    }, contentAlignment = Alignment.Center) {
                        if (over < 0) {
                            androidx.compose.animation.Crossfade(selected,
                                animationSpec = androidx.compose.animation.core.tween(if (reduced) 0 else 180),
                                label = "active tab") { tab ->
                                JerreaderGlyph(icon(tab), p.accent, Modifier.size(22.dp))
                            }
                        } else Row(Modifier.fillMaxSize().padding(5.dp)) {
                            tabs.forEachIndexed { index, tab ->
                                Box(Modifier.weight(1f).fillMaxHeight().then(if (index == over) Modifier.storeLens() else Modifier),
                                    contentAlignment = Alignment.Center) {
                                    JerreaderGlyph(icon(tab), if (index == over) p.accent else p.text, Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                } else Row(Modifier.fillMaxSize().padding(5.dp).selectableGroup()) {
                    tabs.forEachIndexed { i, tab ->
                        val active = tab == selected
                        val text = title(tab)
                        val due = badge(tab)
                        val ink = if (active) p.accent else p.text
                        Column(Modifier.weight(1f).fillMaxHeight().then(if (active) Modifier.storeLens().then(
                            if (p.sign == StoreSign.STAND && !jerreaderPalette.isDark)
                                Modifier.background(p.text.copy(alpha = .065f), RoundedCornerShape(p.radii.segmentLens.dp))
                            else Modifier
                        ) else Modifier)
                            .semantics {
                                this.selected = active
                                stateDescription = "第 " + (i + 1) + " 个，共 " + tabs.size + " 个" + if (due > 0) "，到期 $due 张" else ""
                            }
                            .combinedClickable(role = Role.Tab,
                                onClick = { if (!active) onSelect(tab) }, onLongClick = { if (large) hint = text }),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
                            Box(Modifier.height(20.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                JerreaderGlyph(icon(tab), ink, Modifier.size(20.dp))
                                if (due > 0) Text(if (due > 99) "99+" else due.toString(),
                                    Modifier.offset(16.dp, (-6).dp).clearAndSetSemantics { }
                                        .background(p.paperText, RoundedCornerShape(50)).padding(horizontal = 5.dp, vertical = 1.dp),
                                    fontSize = with(density) { 10.dp.toSp() }, lineHeight = with(density) { 14.dp.toSp() }, color = p.homePaper)
                            }
                            Text(text, fontSize = with(density) { 11.dp.toSp() }, lineHeight = with(density) { 13.dp.toSp() }, color = p.text)
                        }
                    }
                }
            }
            val room = if (reduced) { if (small) 0.dp else 74.dp } else track
            if (room > 0.dp) Box(Modifier.width(room).height(62.dp), contentAlignment = Alignment.CenterEnd) {
            Box(Modifier.size(minOf(62.dp, room)).graphicsLayer { alpha = (room.value / 74f).coerceIn(0f, 1f) }.glassSurface(searchShape, GlassRole.Pill, p.homePaper, minimumFlatAlpha = .97f)
                .then(if (p.sign == StoreSign.INLAY) Modifier.background(
                    p.homePaper.copy(alpha = if (jerreaderPalette.isDark) .46f else .66f), searchShape) else Modifier)
                .clip(searchShape).semantics { contentDescription = "搜索书籍" }
                .combinedClickable(onClick = search, onLongClick = { if (large) hint = "搜索书籍" }),
                contentAlignment = Alignment.Center) {
                JerreaderGlyph(JerreaderIcon.SEARCH, p.text, Modifier.size(23.dp))
            }
        }
        }
        // Keep the live text in this window's accessibility tree. The
        // non-focusable popup was painted but invisible to some services.
        // A match-parent overlay adds no height to Scaffold's bottom bar.
        hint?.let { label ->
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopCenter) {
                Text(label, Modifier.offset(y = (-84).dp).wrapContentHeight(unbounded = true)
                    .storePanel().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = p.text, fontSize = 20.sp)
            }
        }
        }
    }
}

@Composable
fun HomeBookSearch(books: List<LibraryBook>, dismiss: () -> Unit, open: (String) -> Unit,
                   cover: @Composable (LibraryBook) -> Unit) {
    val p = jerreaderPalette.store
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    var text by rememberSaveable { mutableStateOf("") }
    val query = text.trim()
    val groups = remember(books, query) {
        if (query.isEmpty()) listOf("在读" to books.filter { it.lastOpenedAtEpochMillis != null && !it.homeVolume.finished }
            .sortedByDescending { it.lastOpenedAtEpochMillis })
        else LibraryShelfKind.entries.map { kind -> kind.title to books.filter {
            LibraryShelfKind.of(it.sourceFormat) == kind && it.matchesShelfSearch(query)
        } }
    }
    var drag by remember { mutableFloatStateOf(0f) }
    LocalJerreaderBackGesture.current?.Observe(enabled = true, onStart = {}, onProgress = { drag = it },
        onCommit = { dismiss() }, onCancel = { drag = 0f })
    val release = remember(keyboard) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0) keyboard?.hide()
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    Column(Modifier.fillMaxSize().graphicsLayer { translationX = size.width * .28f * drag; alpha = 1f - .3f * drag }
        .storeScene(home = false).statusBarsPadding().imePadding().navigationBarsPadding()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp).nestedScroll(release),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (query.isNotEmpty() && groups.all { it.second.isEmpty() }) item {
                CompositionLocalProvider(LocalContentColor provides p.text) {
                    LibraryNoMatchView(
                        Modifier.padding(top = JerreaderSpacing.xl).storePanel().padding(horizontal = JerreaderSpacing.md),
                        title = "没有匹配的书籍", message = "请清除搜索文字，或换一个词。")
                }
            }
            groups.forEach { (title, rows) ->
                // 在读 keeps its heading with nothing under it, as on iOS.
                if (query.isEmpty() || rows.isNotEmpty()) {
                    item {
                        Text(title, Modifier.padding(vertical = 4.dp), color = p.text,
                            style = MaterialTheme.typography.titleMedium)
                    }
                    if (rows.isEmpty()) item { Text("还没有在读的书", Modifier.padding(16.dp), color = p.text) }
                    items(rows, key = { it.id }) { book ->
                        val row = RoundedCornerShape(p.radii.searchRow.dp)
                        val coverRadius = JerreaderRadius.inner(p.radii.searchRow, 5f, p.theme)
                        Row(Modifier.fillMaxWidth().storePanel(customShape = row).clip(row)
                            .clickable { open(book.id) }.padding(5.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.size(31.dp, 44.dp).clip(RoundedCornerShape(coverRadius.dp))) { cover(book) }
                            Column(Modifier.weight(1f)) {
                                Text(book.title, maxLines = 1, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = p.text,
                                    overflow = TextOverflow.Ellipsis)
                                Text(book.author.orEmpty(), maxLines = 1, fontSize = 12.sp, color = p.text.copy(alpha = .88f), overflow = TextOverflow.Ellipsis)
                            }
                            JerreaderGlyph(JerreaderIcon.CHEVRON_RIGHT, p.text, Modifier.size(14.dp))
                        }
                    }
                }
            }
        }
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 46.dp)
                .storePanel(customShape = RoundedCornerShape(p.radii.searchField.dp)).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                JerreaderGlyph(JerreaderIcon.SEARCH, p.text, Modifier.size(18.dp))
                BasicTextField(text, { text = it }, Modifier.weight(1f).focusRequester(focus).testTag("home-search"),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    singleLine = true, cursorBrush = SolidColor(p.accent), textStyle = TextStyle(color = p.text, fontSize = 17.sp)) { field ->
                    Box {
                        if (text.isEmpty()) Text("搜索书名、作者、系列、文件夹或标签", maxLines = 1,
                            color = p.secondaryText, fontSize = 17.sp, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                }
                if (text.isNotEmpty()) Box(Modifier.size(32.dp).clickable { text = "" }
                    .semantics { contentDescription = "清除搜索" }, contentAlignment = Alignment.Center) {
                    JerreaderGlyph(JerreaderIcon.CLOSE_CIRCLE, p.text, Modifier.size(20.dp))
                }
            }
            TextButton(onClick = dismiss, contentPadding = PaddingValues(start = 8.dp),
                modifier = Modifier.widthIn(min = 44.dp).heightIn(min = 44.dp)) {
                Text("取消", color = p.text, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}
