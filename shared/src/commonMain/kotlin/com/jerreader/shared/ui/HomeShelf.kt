package com.jerreader.shared.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryShelfKind
import kotlin.math.*

@Composable
internal fun homeDensity(): Density {
    val density = LocalHomeWindowDensity.current ?: LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    return if (window.width in 1 until window.height && window.width / density.density < 600)
        Density(window.width / 430f, LocalDensity.current.fontScale)
    else Density(density.density, LocalDensity.current.fontScale)
}

@Composable
internal fun HomeShelf(
    novels: List<LibraryBook>, comics: List<LibraryBook>, book: LibraryBook?, loading: Boolean, reveal: String?,
    info: DeskContent, remaining: String?, choose: (LibraryBook, ShelfOrigin) -> Unit, neighbor: (Int) -> LibraryBook?,
    open: (LibraryBook, Rect?) -> Unit, actions: (LibraryBook, () -> Unit) -> LibraryBookActions, showAll: (LibraryShelfKind) -> Unit,
    add: (LibraryShelfKind?) -> Unit, restore: () -> Unit, load: suspend (LibraryBook) -> SpineArt,
    column: HomeColumnContent, crop: @Composable (String, Float) -> Unit, cover: @Composable (LibraryBook) -> Unit,
    toolbar: @Composable RowScope.() -> Unit
) {
    val bookScroll = rememberSaveable { mutableFloatStateOf(0f) }
    val comicScroll = rememberSaveable { mutableFloatStateOf(0f) }
    var compactKind by rememberSaveable { mutableStateOf(LibraryShelfKind.BOOKS) }
    var source by remember { mutableStateOf<Rect?>(null) }
    val transfer = remember { HomeTransfer() }
    val reduce = LocalJerreaderReduceMotion.current
    val enter: (LibraryBook) -> Unit = { transfer.finish(); open(it, source) }
    val swap: (Int) -> Unit = { step ->
        val next = neighbor(step)
        if (next != null && next.id != book?.id) {
            compactKind = if (comics.any { it.id == next.id }) LibraryShelfKind.COMICS else LibraryShelfKind.BOOKS
            transfer.pending = next.id
        }
    }
    LaunchedEffect(reveal) {
        if (reveal != null) compactKind = if (comics.any { it.id == reveal }) LibraryShelfKind.COMICS else LibraryShelfKind.BOOKS
    }
    CompositionLocalProvider(LocalDensity provides homeDensity()) {
        BoxWithConstraints(Modifier.fillMaxSize().storeScene(home = true)
            .onGloballyPositioned { transfer.root = it.positionInRoot() }) {
            LaunchedEffect(maxWidth, maxHeight, reduce) { transfer.finish() }
            val density = LocalDensity.current
            val w = maxWidth.value
            val h = maxHeight.value
            val sideways = w > h && h < 540
            val pad = w >= 600 && !sideways
            val top = (WindowInsets.statusBars.getTop(density) / density.density).roundToInt()
            val nav = (WindowInsets.navigationBars.getBottom(density) / density.density).roundToInt()
            val page = when { pad -> 300f; sideways -> w * .28f - 12; else -> (w - 40) / 2 }
            val layout = StoreLayout(h.roundToInt(), top, if (pad) 25 else 62 + max(21, nav), page.toDouble(), pad)
            val enlarged = (LocalHomeWindowDensity.current ?: density).fontScale >= 1.5f
            val scroll = enlarged || (!sideways && layout.scrolls)
            val header = (if (pad) 66 else 61) + top
            val shelf = if (sideways && !scroll) (h - header - 152).coerceIn(100f, 176f) else layout.shelf.toFloat()
            val visible = when {
                scroll -> max(132f, page * 1.42f - 40)
                sideways -> min(page * 1.42f - 24, max(123f, h - header - 135))
                else -> layout.desk.toFloat()
            }
            val desk = @Composable { modifier: Modifier ->
                HomeDeskView(book, info, remaining, loading, page, visible, pad,
                    transfer = transfer, open = { book?.let(enter) }, actions = book?.let { b -> actions(b) { enter(b) } }, add = { add(null) },
                    restore = restore, swap = swap, location = { rect ->
                        // PixelCopy also captures overlays. Only expand the portion
                        // of the leaf above the floating dock and the system bar.
                        val bottom = (h - if (pad) 25 else 62 + max(21, nav)) * density.density
                        // The ribbon is on the binding side of the original page.
                        val binding = 14f * density.density
                        source = rect.copy(
                            left = if (info.rtl) rect.left + binding else rect.left,
                            right = if (info.rtl) rect.right else rect.right - binding,
                            bottom = min(rect.bottom, bottom)
                        ).takeIf { it.width > 0 && it.height > 0 }
                    }, column = column, crop = crop, modifier = modifier)
            }
            val row = @Composable { kind: LibraryShelfKind, y: Float ->
                val fiction = kind == LibraryShelfKind.BOOKS
                HomeShelfRow(kind, if (fiction) novels else comics, shelf, enlarged, y, book?.id, reveal,
                    if (fiction) bookScroll else comicScroll, transfer, info.rtl, { next, origin ->
                        transfer.start(origin, book?.id, reduce)
                        choose(next, origin)
                    }, enter, actions, { showAll(kind) }, { add(kind) },
                    load, column, cover)
            }
            Column(Modifier.fillMaxSize()) {
                StoreLintel(StoreTitle.SHELF, home = true, height = header.dp, trailing = toolbar)
                if (sideways && !scroll) {
                    Row(Modifier.fillMaxSize()) {
                        Column(Modifier.weight(.44f)) {
                            // iOS: a plain segmented control here.
                            JerreaderSegmentedPicker(
                                options = LibraryShelfKind.entries.map { it to it.title },
                                selected = compactKind,
                                onSelect = { compactKind = it },
                                modifier = Modifier.padding(horizontal = 20.dp)
                            )
                            row(compactKind, header + 44f)
                        }
                        desk(Modifier.weight(.56f).fillMaxHeight())
                    }
                } else {
                    val scrolling = if (scroll) Modifier.verticalScroll(rememberScrollState()).padding(bottom = 108.dp) else Modifier
                    Column(Modifier.fillMaxSize().then(scrolling)) {
                        row(LibraryShelfKind.BOOKS, header.toFloat())
                        Spacer(Modifier.height(4.dp))
                        row(LibraryShelfKind.COMICS, header + shelf + 68)
                        desk(if (scroll) Modifier.height((page * 1.42f + 32).dp) else Modifier.fillMaxSize())
                    }
                }
            }
            TransferOverlay(transfer, info.rtl, column, cover)
        }
    }
}
