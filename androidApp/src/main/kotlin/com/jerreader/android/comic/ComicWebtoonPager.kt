package com.jerreader.android.comic

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import com.jerreader.shared.manga.ScreenshotComicRules
import com.jerreader.shared.ui.jerreaderPalette
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.drop

/** Where the vertical comic's list sits on screen, kept without recomposing (2.6.0). */
internal class ComicWebtoonViewport {
    var topInRoot: Float = 0f
}

/**
 * Where one page's slot sits in the vertical comic's list (2.6.0), updated
 * as it scrolls without recomposing the page; the page reads it when its
 * card's text is laid out, so the card avoids the text where it is now.
 */
internal class ComicWebtoonSlot(private val viewport: ComicWebtoonViewport) {
    var topInRoot: Float = 0f

    /** The slot's top below the top of the list (negative once scrolled above it). */
    val top: Float
        get() = topInRoot - viewport.topInRoot
}

/** The plain arithmetic of 竖向条漫 (2.6.0), apart from Compose so JVM tests run it. */
internal object ComicWebtoonLayout {
    /** Height over width of a page whose size could not be read. */
    const val PLACEHOLDER_ASPECT = 1.5f

    /** A page's height at [width]: its stored shape, or [PLACEHOLDER_ASPECT]. */
    fun pageHeight(size: Pair<Int, Int>?, width: Float): Float {
        val (pageWidth, pageHeight) = size ?: return width * PLACEHOLDER_ASPECT
        if (pageWidth <= 0 || pageHeight <= 0) return width * PLACEHOLDER_ASPECT
        return width * pageHeight / pageWidth
    }

    /** One laid-out page: its index, its top below the list's top and its height, in pixels. */
    data class Slot(val page: Int, val offset: Int, val size: Int)

    /**
     * The page across the middle of a viewport [viewportStart]…[viewportEnd]
     * (the page progress and bookmarks go by); between pages, the one below.
     * Null with nothing laid out.
     */
    fun middlePage(slots: List<Slot>, viewportStart: Int, viewportEnd: Int): Int? {
        if (slots.isEmpty()) return null
        val middle = (viewportStart + viewportEnd) / 2
        slots.firstOrNull { it.offset <= middle && middle < it.offset + it.size }?.let { return it.page }
        // Past the last page (a short book): the last one above the middle.
        return slots.filter { it.offset <= middle }.maxByOrNull { it.offset }?.page ?: slots.minByOrNull { it.offset }?.page
    }

    /**
     * The page read now (as iOS `ComicWebtoonLayout.currentPage`): the page
     * across the middle of the screen; but the first page while the list
     * cannot scroll up ([atTop]) and the last while it cannot scroll down
     * ([atBottom]), so both ends are reached however short their pages (the
     * top wins when the whole list fits on the screen). Null with nothing laid out.
     */
    fun currentPage(
        slots: List<Slot>,
        viewportStart: Int,
        viewportEnd: Int,
        pageCount: Int,
        atTop: Boolean,
        atBottom: Boolean
    ): Int? {
        if (slots.isEmpty() || pageCount <= 0) return null
        if (atTop) return 0
        if (atBottom) return pageCount - 1
        return middlePage(slots, viewportStart, viewportEnd)
    }

    /** One page's height in whole pixels (at least 1), as the list lays it out. */
    fun pageHeightPx(size: Pair<Int, Int>?, width: Int): Int =
        pageHeight(size, width.toFloat()).roundToInt().coerceAtLeast(1)

    /** Each page's top in the list and the list's whole height last (`sizes.size + 1` values). */
    fun pageTops(sizes: List<Pair<Int, Int>?>, width: Int): IntArray {
        val tops = IntArray(sizes.size + 1)
        for (page in sizes.indices) tops[page + 1] = tops[page] + pageHeightPx(sizes[page], width)
        return tops
    }

    /**
     * Where the screen's top goes to show [page] (as iOS `targetTop`): the
     * page's top when it is at least half a screen tall, else the page
     * centred; never past either end of the list.
     */
    fun targetTop(page: Int, viewportHeight: Int, tops: IntArray): Int {
        val count = tops.size - 1
        if (count <= 0) return 0
        val index = page.coerceIn(0, count - 1)
        val height = tops[index + 1] - tops[index]
        val wanted = if (height * 2 >= viewportHeight) tops[index] else tops[index] + Math.floorDiv(height - viewportHeight, 2)
        return clampTop(wanted, viewportHeight, tops[count])
    }

    /** [top] kept between the list's start and the last position that still fills the screen. */
    fun clampTop(top: Int, viewportHeight: Int, total: Int): Int =
        top.coerceIn(0, maxOf(total - viewportHeight, 0))

    /**
     * The page holding the line [y] of the list (clamped to it) and how far
     * down that page it is: what a lazy list is scrolled to.
     */
    fun locate(y: Int, tops: IntArray): Pair<Int, Int> {
        val count = tops.size - 1
        if (count <= 0) return 0 to 0
        if (y <= 0) return 0 to 0
        var low = 0
        var high = count - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (tops[mid] <= y) low = mid else high = mid - 1
        }
        return low to (y - tops[low]).coerceAtMost(tops[low + 1] - tops[low])
    }

    /** The list position (page, pixels into it) that shows [page] by [targetTop]. */
    fun scrollPosition(page: Int, viewportHeight: Int, tops: IntArray): Pair<Int, Int> =
        locate(targetTop(page, viewportHeight, tops), tops)

    /** A requested page next to the one shown scrolls there; a farther one jumps. */
    fun animatesTo(target: Int, current: Int): Boolean = abs(target - current) == 1
}

/**
 * Whether a comic with no way chosen opens as 竖向条漫 (2.6.0), as iOS
 * `ComicWebtoonDetection`: judged on up to [SAMPLE_LIMIT] pages spread over
 * the book by `ScreenshotComicRules.defaultToWebtoon`.
 */
internal object ComicWebtoonDetection {
    const val SAMPLE_LIMIT = 30

    /**
     * [limit] page numbers spread over [pageCount], in order, the first and
     * last included: page i * (pageCount - 1) / (limit - 1) for i in 0 until
     * [limit]; every page when there are no more than [limit].
     */
    fun sampleIndices(pageCount: Int, limit: Int = SAMPLE_LIMIT): List<Int> {
        if (pageCount <= 0 || limit <= 0) return emptyList()
        if (pageCount <= limit) return (0 until pageCount).toList()
        if (limit == 1) return listOf(0)
        val indices = ArrayList<Int>(limit)
        for (i in 0 until limit) {
            val index = (i.toLong() * (pageCount - 1) / (limit - 1)).toInt()
            if (indices.lastOrNull() != index) indices.add(index)
        }
        return indices
    }

    /** Whether most of the pages whose [sizes] could be read are long strips. */
    fun isWebtoon(sizes: List<Pair<Int, Int>?>): Boolean = ScreenshotComicRules.defaultToWebtoon(sizes.filterNotNull())
}

private fun LazyListItemInfo.slot() = ComicWebtoonLayout.Slot(index, offset, size)

/**
 * 竖向条漫 (2.6.0): the pages one under another at the screen's width,
 * without seams, scrolled with a fling. Each page is the same [ComicPage] as
 * in the pager (识字, selections, highlights, 整页翻译's layer), in its own
 * slot. A tap on text opens the card as before, a tap elsewhere shows or
 * hides the bars, and there are no edges that turn pages. The page across
 * the middle of the screen, as it scrolls, is the page read (the first page
 * at the very top, the last at the very bottom, as on iOS): progress,
 * bookmarks and 整页翻译 go by it. Scrolling closes an open card. A page
 * asked for (the slider, 上一页/下一页, opening the book) is shown by
 * [ComicWebtoonLayout.targetTop]: at its top, or centred when it is shorter
 * than half a screen, never past either end of the list.
 */
@Composable
internal fun ComicWebtoonPager(session: ComicReaderSession, pageCount: Int) {
    val sizes = session.pageSizes
    if (sizes == null) {
        // The pages are being measured (竖向条漫 just chosen).
        Box(Modifier.fillMaxSize()) {
            CircularProgressIndicator(Modifier.align(Alignment.Center), color = jerreaderPalette.accent)
        }
        return
    }
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth
        val viewportHeight = constraints.maxHeight
        val tops = remember(sizes, width) { ComicWebtoonLayout.pageTops(sizes, width) }
        val opening = remember {
            ComicWebtoonLayout.scrollPosition(
                session.currentPage.coerceIn(0, maxOf(pageCount - 1, 0)),
                viewportHeight,
                tops
            )
        }
        val listState = rememberLazyListState(
            initialFirstVisibleItemIndex = opening.first,
            initialFirstVisibleItemScrollOffset = opening.second
        )
        val viewport = remember { ComicWebtoonViewport() }
        var boxing by remember { mutableStateOf(false) }
        var jumping by remember { mutableStateOf(false) }
        var lastMiddle by remember { mutableIntStateOf(session.currentPage) }
        val latestTops by rememberUpdatedState(tops)
        val latestViewportHeight by rememberUpdatedState(viewportHeight)

        fun currentPageNow(): Int? {
            val info = listState.layoutInfo
            return ComicWebtoonLayout.currentPage(
                slots = info.visibleItemsInfo.map { it.slot() },
                viewportStart = info.viewportStartOffset,
                viewportEnd = info.viewportEndOffset,
                pageCount = pageCount,
                atTop = !listState.canScrollBackward,
                atBottom = !listState.canScrollForward
            )
        }

        // Shown: the page opened on counts as seen, as the pager's first settle does.
        LaunchedEffect(Unit) {
            session.pageSettled(session.currentPage)
        }
        // Scrolling: the page across the middle (or the first or last at an
        // end) is the page read, at once rather than once the list stops.
        LaunchedEffect(listState) {
            snapshotFlow { currentPageNow() }.collect { page ->
                if (page != null && page != lastMiddle) {
                    lastMiddle = page
                    session.pageSettled(page)
                }
            }
        }
        // Any movement closes an open card, so it never points where the text was.
        LaunchedEffect(listState) {
            snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                .drop(1)
                .collect { if (!jumping && session.card != null) session.dismissCard() }
        }
        // A page asked for (the slider, a bookmark, 上一页/下一页): go there.
        LaunchedEffect(session.pageRequest) {
            val target = session.pageRequest ?: return@LaunchedEffect
            jumping = true
            try {
                val (page, offset) = ComicWebtoonLayout.scrollPosition(target, latestViewportHeight, latestTops)
                if (ComicWebtoonLayout.animatesTo(target, session.currentPage)) {
                    listState.animateScrollToItem(page, offset)
                } else {
                    listState.scrollToItem(page, offset)
                }
            } finally {
                jumping = false
                session.pageRequestEnded(target)
            }
            // The page the list landed on is the page read (the target, bar a list end).
            val landed = currentPageNow() ?: target
            lastMiddle = landed
            session.pageSettled(landed)
        }

        LazyColumn(
            state = listState,
            // A box being drawn or 框选模式: the finger draws, the list stays.
            userScrollEnabled = !boxing && !session.boxSelectionMode,
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { viewport.topInRoot = it.positionInRoot().y }
                .testTag("comic-webtoon")
        ) {
            items(count = pageCount, key = { it }) { page ->
                val slot = remember(page) { ComicWebtoonSlot(viewport) }
                val height = with(density) { ComicWebtoonLayout.pageHeightPx(sizes.getOrNull(page), width).toDp() }
                ComicPage(
                    session = session,
                    page = page,
                    isCurrentPage = page == session.currentPage,
                    onZoomChange = {},
                    onBoxing = { boxing = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(height)
                        .onGloballyPositioned { slot.topInRoot = it.positionInRoot().y },
                    webtoon = slot
                )
            }
        }
    }
}
