package com.jerreader.android.library

import android.net.Uri
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jerreader.android.comic.ComicReadingDirection
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.manga.ScreenshotBatchItem
import com.jerreader.shared.ui.GlassBarTextButton
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderPillOption
import com.jerreader.shared.ui.JerreaderPillPicker
import com.jerreader.shared.ui.jerreaderPaperCard
import com.jerreader.shared.ui.storeOpaqueBacking
import com.jerreader.shared.ui.jerreaderCardClickable
import com.jerreader.shared.ui.JerreaderTintedButton
import com.jerreader.shared.ui.LocalJerreaderColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** One picture on the confirmation page: which (index into the analysis's pictures) and whether it goes in. */
data class ScreenshotReviewItem(val picture: Int, val included: Boolean)

/** How 截图成册 ended, for the shelf to say and show. */
sealed interface ScreenshotImportFinish {
    data class Created(val book: LibraryBook) : ScreenshotImportFinish
    data class Appended(val result: ScreenshotAppendResult) : ScreenshotImportFinish
}

/**
 * 截图成册 (2.6.0) from the pick to the shelf: where the pictures go
 * (新建一本 / 加到已有的截图漫画, asked only when there is a screenshot comic
 * to add to), reading them, the confirmation page, and writing. The work
 * runs in the background with its progress, and 取消 stops it with nothing
 * left behind.
 */
class ScreenshotComicImportViewModel(
    internal val service: ScreenshotComicService,
    private val now: () -> Long = System::currentTimeMillis
) : ViewModel() {
    sealed interface Stage {
        data object Idle : Stage
        /** Reading names and metadata, then the pictures themselves. */
        data class Reading(val done: Int, val total: Int) : Stage
        data class ChoosingTarget(val count: Int, val targets: List<ScreenshotComicTarget.Existing>) : Stage
        data object Reviewing : Stage
        /** [done] of [total] pages written; at the end, saving (not cancelled any more). */
        data class Writing(val done: Int, val total: Int) : Stage
        /** The pictures could not be read: said on a page of its own, which ends the flow. */
        data class Failed(val message: String) : Stage
    }

    var stage by mutableStateOf<Stage>(Stage.Idle)
        private set
    /** Why the last step did not work; shown until dismissed. */
    var errorMessage by mutableStateOf<String?>(null)
        private set
    var analysis by mutableStateOf<ScreenshotAnalysis?>(null)
        private set
    /** The pictures in the order they will go in, with whether each does. */
    val items = mutableStateListOf<ScreenshotReviewItem>()

    // 新建一本
    /** 截图 or 拍照 (2.10.0): what the pictures being put together are. */
    var source by mutableStateOf(ScreenshotComicSource.SCREENSHOT)
        private set

    var title by mutableStateOf("")
    var defaultTitle by mutableStateOf("")
        private set
    var language by mutableStateOf(ScreenshotComicPlanning.DEFAULT_LANGUAGE)
    var direction by mutableStateOf(ComicReadingDirection.RIGHT_TO_LEFT)
    // 加到已有的截图漫画
    var position by mutableStateOf(ScreenshotAppendPosition.END)

    /** Pictures past [ScreenshotComicPlanning.MAX_PICTURES], left out of this batch. */
    var leftOut by mutableStateOf(0)
        private set

    private var picks: List<ScreenshotPick> = emptyList()
    /** 放到哪里 is answered while the pictures are still being read, as on iOS. */
    private var picksReady = false
    private var chosenEarly: ScreenshotComicTarget? = null
    /** 拍照导入: what the review page wants done when the flow is left before anything is written. */
    private var onPhotoCancelled: (() -> Unit)? = null
    private var job: Job? = null
    /** Counts runs, so the progress of one cancelled does not show over the next. */
    private var run = 0

    private val finishedChannel = Channel<ScreenshotImportFinish>(Channel.BUFFERED)
    val finished = finishedChannel.receiveAsFlow()

    val isActive: Boolean
        get() = stage != Stage.Idle

    /** Pictures came back from the photo picker or Files. */
    fun begin(uris: List<Uri>) {
        if (uris.isEmpty() || stage != Stage.Idle) return
        val kept = uris.take(ScreenshotComicPlanning.MAX_PICTURES)
        start(ScreenshotComicSource.SCREENSHOT, kept.size, null) {
            leftOut = uris.size - kept.size
            service.readPicks(kept)
        }
    }

    /** 选择整个文件夹: the folder's pictures, by name, the first hundred. */
    fun beginFolder(tree: Uri) {
        if (stage != Stage.Idle) return
        start(ScreenshotComicSource.SCREENSHOT, 0, null) {
            val found = service.folderPictures(tree)
            val kept = found.take(ScreenshotComicPlanning.MAX_PICTURES)
            leftOut = found.size - kept.size
            service.readPicks(kept)
        }
    }

    /**
     * 拍照导入 (2.10.0): [pages] are the review page's output files (flattened
     * PNGs) in the order they go in; they are only read. Then the same steps
     * as for screenshots: 放到哪里 (when there is a comic to add to), the
     * confirmation page, writing. [onCancelled] runs once when the flow is
     * left before anything is written (取消 on those pages, or the pages
     * could not be read), so the review page can come back.
     */
    fun beginPhoto(pages: List<File>, onCancelled: () -> Unit = {}) {
        if (pages.isEmpty() || stage != Stage.Idle) return
        start(ScreenshotComicSource.PHOTO, pages.size, onCancelled) { service.photoPicks(pages) }
    }

    private fun start(
        kind: ScreenshotComicSource,
        total: Int,
        onCancelled: (() -> Unit)?,
        read: suspend () -> List<ScreenshotPick>
    ) {
        source = kind
        onPhotoCancelled = onCancelled
        leftOut = 0
        val current = ++run
        stage = Stage.Reading(0, total)
        picksReady = false
        chosenEarly = null
        job = viewModelScope.launch {
            try {
                val targets = service.targets()
                if (run != current) return@launch
                if (targets.isNotEmpty()) stage = Stage.ChoosingTarget(total, targets)
                picks = read()
                if (run != current) return@launch
                picksReady = true
                val target = if (targets.isEmpty()) ScreenshotComicTarget.New else chosenEarly
                if (target != null) {
                    analyze(target, current)
                } else {
                    stage = Stage.ChoosingTarget(picks.size, targets)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (run == current) fail(error)
            }
        }
    }

    /** 新建一本, or one of the screenshot comics. */
    fun choose(target: ScreenshotComicTarget) {
        val asked = stage as? Stage.ChoosingTarget ?: return
        if (!picksReady) {
            chosenEarly = target
            stage = Stage.Reading(0, asked.count)
            return
        }
        val current = ++run
        job = viewModelScope.launch {
            try {
                analyze(target, current)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (run == current) fail(error)
            }
        }
    }

    private suspend fun analyze(target: ScreenshotComicTarget, current: Int) {
        stage = Stage.Reading(0, picks.size)
        val result = service.analyze(picks, target, source) { done, total ->
            if (run == current) stage = Stage.Reading(done, total)
        }
        if (run != current) {
            result.release()
            return
        }
        analysis?.release()
        analysis = result
        items.clear()
        result.batch.items.forEachIndexed { index, item ->
            items += ScreenshotReviewItem(index, ScreenshotComicPlanning.includedByDefault(item))
        }
        val time = now()
        defaultTitle = ScreenshotComicPlanning.defaultTitle(time, source = source)
        title = ""
        language = (target as? ScreenshotComicTarget.Existing)?.language ?: ScreenshotComicPlanning.DEFAULT_LANGUAGE
        direction = (target as? ScreenshotComicTarget.Existing)?.direction
            ?: ScreenshotComicPlanning.suggestedDirection(false, language)
        // 照片没有条漫。
        if (source == ScreenshotComicSource.PHOTO && direction.isWebtoon) direction = ComicReadingDirection.fallback(language)
        position = ScreenshotAppendPosition.END
        stage = Stage.Reviewing
    }

    internal val edits = EditSession()
    internal suspend fun commitPages(rows: List<Pair<ScreenshotPick, Boolean>>): Boolean {
        val current = analysis ?: return false
        val replacement = service.updated(current, rows.map { it.first })
        if (current !== analysis || stage != Stage.Reviewing) return false
        edits.previous.add(EditSnapshot(current, items.toList()))
        if (edits.previous.size > 8) edits.previous.removeAt(0)
        edits.following.clear()
        analysis = replacement
        items.clear()
        items.addAll(rows.mapIndexed { i, row -> ScreenshotReviewItem(i, row.second) })
        return true
    }

    internal fun restoreEdit(undo: Boolean) {
        val current = analysis ?: return
        val from = if (undo) edits.previous else edits.following
        val to = if (undo) edits.following else edits.previous
        if (from.isEmpty()) return
        to.add(EditSnapshot(current, items.toList()))
        val result = from.removeAt(from.lastIndex)
        analysis = result.analysis
        items.clear()
        items.addAll(result.items)
    }

    fun toggle(picture: Int) {
        val index = items.indexOfFirst { it.picture == picture }
        if (index >= 0) items[index] = items[index].copy(included = !items[index].included)
    }

    /** 删除: the picture leaves the list (the file itself is not touched). */
    fun remove(picture: Int) {
        items.removeAll { it.picture == picture }
    }

    fun move(from: Int, to: Int) {
        if (from == to || from !in items.indices || to !in items.indices) return
        items.add(to, items.removeAt(from))
    }

    fun indexOf(picture: Int): Int = items.indexOfFirst { it.picture == picture }

    val includedCount: Int
        get() = items.count { it.included }

    /** 生成 / 加入: writes the comic. */
    fun confirm() {
        val read = analysis ?: return
        if (stage != Stage.Reviewing) return
        val order = items.filter { it.included }.map { it.picture }
        if (order.isEmpty()) {
            errorMessage = ScreenshotComicException.NothingIncluded.message
            return
        }
        val current = ++run
        stage = Stage.Writing(0, 0)
        val progress: (Int, Int) -> Unit = { done, total -> if (run == current) stage = Stage.Writing(done, total) }
        job = viewModelScope.launch {
            try {
                val finish = when (val target = read.target) {
                    ScreenshotComicTarget.New -> ScreenshotImportFinish.Created(
                        service.create(
                            read,
                            order,
                            ScreenshotComicPlanning.title(title, now(), source = read.source),
                            language,
                            direction,
                            progress
                        )
                    )
                    is ScreenshotComicTarget.Existing -> ScreenshotImportFinish.Appended(
                        service.append(read, order, position, progress)
                    )
                }
                if (run != current) return@launch
                reset()
                finishedChannel.send(finish)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (run == current) writeFailed(error)
            }
        }
    }

    /**
     * 取消: while pages are written, back to the confirmation page (nothing
     * was kept); anywhere else, the whole thing ends.
     */
    fun cancel() {
        val writing = stage as? Stage.Writing
        if (writing != null && writing.total > 0 && writing.done >= writing.total) return // saving: let it finish
        run++
        job?.cancel()
        job = null
        if (writing != null && analysis != null) {
            stage = Stage.Reviewing
        } else {
            reset(cancelled = true)
        }
    }

    fun dismissError() {
        errorMessage = null
    }

    /** 生成没写成：回到确认页说明原因，排好的顺序留着；和 iOS 一样。 */
    private fun writeFailed(error: Throwable) {
        errorMessage = when {
            error == LibraryImportException.InvalidComic -> "有图片或页面没能读出来，没有生成新漫画。请去掉读不出的图片后再试。"
            error is java.io.IOException -> "无法将电子书保存到本机。请检查可用空间后重试。"
            else -> error.message?.takeIf(String::isNotBlank)
        } ?: "没有生成成功，请稍后重试。"
        stage = Stage.Reviewing
    }

    /** 读取失败换成一整页说明，和 iOS 的 `.failed` 一样。 */
    private fun fail(error: Throwable) {
        stage = Stage.Failed(error.message?.takeIf(String::isNotBlank) ?: "没有生成成功，请稍后重试。")
    }

    /** [cancelled]: left without writing anything, so 拍照导入's review page is told to come back. */
    private fun reset(cancelled: Boolean = false) {
        edits.close()
        analysis?.release()
        analysis = null
        items.clear()
        picks = emptyList()
        stage = Stage.Idle
        val back = onPhotoCancelled
        onPhotoCancelled = null
        if (cancelled) back?.invoke()
    }

    override fun onCleared() {
        onPhotoCancelled = null
        job?.cancel()
        analysis?.release()
        edits.close()
        finishedChannel.close()
        super.onCleared()
    }

    companion object {
        fun factory(service: ScreenshotComicService): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ScreenshotComicImportViewModel(service) as T
        }
    }
}

/**
 * 截图成册's pages over the shelf (2.6.0): 放到哪里, 正在读取, the
 * confirmation page (缩略图网格、拖动排序、删除、收与不收、阅读方式、书名、
 * 语言 or where to add), and 正在生成. Nothing shows while idle.
 */
@Composable
fun ScreenshotComicImportScreen(model: ScreenshotComicImportViewModel) {
    val stage = model.stage
    model.errorMessage?.let { message ->
        com.jerreader.shared.ui.JerreaderAlertDialog(
            onDismissRequest = model::dismissError,
            title = { Text(if (model.source == ScreenshotComicSource.PHOTO) "拍照导入" else "截图成册") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = model::dismissError) { Text("好") } }
        )
    }
    if (stage == ScreenshotComicImportViewModel.Stage.Idle) return
    val colors = LocalJerreaderColors.current
    BackHandler(onBack = model::cancel)
    // 2.10.0 (A2): iOS presents this as a large sheet (LibraryView `.sheet` with
    // `.presentationDetents([.large])` and a visible grabber): the shelf (or 校对照片) stays
    // behind it, dimmed, and a pull down cancels, except while it writes
    // (`.interactiveDismissDisabled(isBusy)`). So it is a sheet here too, not a page over everything.
    val busy = stage is ScreenshotComicImportViewModel.Stage.Writing
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val pull = remember { Animatable(0f) }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.20f))
            // Touches stop here; the shelf underneath takes none.
            .pointerInput(Unit) { detectTapGestures { } }
            .testTag("screenshot-comic-import")
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(top = 8.dp)
                .offset { IntOffset(0, pull.value.roundToInt()) }
                .clip(RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp))
                .background(colors.canvas)
                // Only drags nothing inside took (the grid and the form scroll their own)
                // pull the sheet; past 120 it cancels, as a swipe down closes the iOS sheet.
                .pointerInput(busy) {
                    if (busy) return@pointerInput
                    val dismissPx = 120.dp.toPx()
                    detectVerticalDragGestures(
                        onDragEnd = {
                            scope.launch {
                                if (pull.value > dismissPx) {
                                    model.cancel()
                                    pull.snapTo(0f)
                                } else {
                                    pull.animateTo(0f)
                                }
                            }
                        },
                        onDragCancel = { scope.launch { pull.animateTo(0f) } },
                        onVerticalDrag = { change, dy ->
                            change.consume()
                            scope.launch { pull.snapTo((pull.value + dy).coerceAtLeast(0f)) }
                        }
                    )
                }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
        ) {
            Box(Modifier.fillMaxWidth().height(12.dp)) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 6.dp)
                        .size(width = 36.dp, height = 5.dp)
                        .background(colors.secondaryText.copy(alpha = 0.35f), CircleShape)
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                ScreenshotImportStage(stage, model)
            }
        }
    }
}

@Composable
private fun ScreenshotImportStage(stage: ScreenshotComicImportViewModel.Stage, model: ScreenshotComicImportViewModel) {
        when (stage) {
            is ScreenshotComicImportViewModel.Stage.Reading -> ScreenshotProgressPage(stage, model)
            is ScreenshotComicImportViewModel.Stage.ChoosingTarget -> ScreenshotTargetPage(stage, model)
            // One call for both, so the page keeps its place under the writing card.
            ScreenshotComicImportViewModel.Stage.Reviewing, is ScreenshotComicImportViewModel.Stage.Writing ->
                ScreenshotReviewPage(model, stage as? ScreenshotComicImportViewModel.Stage.Writing)
            is ScreenshotComicImportViewModel.Stage.Failed -> ScreenshotFailurePage(stage.message, model)
            ScreenshotComicImportViewModel.Stage.Idle -> Unit
        }
}

@Composable
private fun ScreenshotTopBar(title: String, onCancel: () -> Unit, action: String? = null, actionEnabled: Boolean = true, onAction: () -> Unit = {}) {
    // 2.10.0 (A2): iOS 26's bar buttons are glass capsules (取消 at the start, 生成／加入 at the end).
    Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 6.dp)) {
        GlassBarTextButton(text = "取消", onClick = onCancel, modifier = Modifier.align(Alignment.CenterStart))
        Text(title, modifier = Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
        if (action != null) {
            GlassBarTextButton(
                text = action,
                onClick = onAction,
                enabled = actionEnabled,
                emphasized = true,
                modifier = Modifier.align(Alignment.CenterEnd).testTag("screenshot-comic-confirm")
            )
        }
    }
}

@Composable
private fun ScreenshotFailurePage(message: String, model: ScreenshotComicImportViewModel) {
    val colors = LocalJerreaderColors.current
    Column(Modifier.fillMaxSize()) {
        ScreenshotTopBar(title = if (model.source == ScreenshotComicSource.PHOTO) "拍照成册" else "截图成册", onCancel = model::cancel)
        Column(
            Modifier.fillMaxSize().padding(20.dp).testTag("screenshot-comic-failed"),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            JerreaderGlyph(JerreaderIcon.WARNING, colors.secondaryText, Modifier.size(34.dp))
            Text(message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Button(onClick = model::cancel) { Text("好") }
        }
    }
}

/** Reading the pictures: iOS's plain spinner and one line under the bar. */
@Composable
private fun ScreenshotProgressPage(stage: ScreenshotComicImportViewModel.Stage.Reading, model: ScreenshotComicImportViewModel) {
    val colors = LocalJerreaderColors.current
    Column(Modifier.fillMaxSize()) {
        ScreenshotTopBar(title = if (model.source == ScreenshotComicSource.PHOTO) "拍照成册" else "截图成册", onCancel = model::cancel)
        Column(
            Modifier.fillMaxSize().padding(20.dp).semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // iOS tints the sheet, its spinner included.
            CircularProgressIndicator(Modifier.size(20.dp), color = colors.accent, strokeWidth = 2.dp)
            Text(
                if (stage.total > 0) "正在读取图片 ${stage.done} / ${stage.total}" else "正在读取图片",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.secondaryText,
                textAlign = TextAlign.Center
            )
        }
    }
}

/** 正在生成漫画 (取消 goes back to the page under it), then 正在保存…, which is not cancelled. */
@Composable
private fun ScreenshotWritingOverlay(stage: ScreenshotComicImportViewModel.Stage.Writing, onCancel: () -> Unit) {
    val colors = LocalJerreaderColors.current
    val saving = stage.total > 0 && stage.done >= stage.total
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.16f)).pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center
    ) {
        Column(
            // iOS: 280 for the content, the card's 24 around it, raised.
            Modifier.padding(32.dp).widthIn(max = 328.dp).fillMaxWidth().storeOpaqueBacking()
                .jerreaderPaperCard(raised = true).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (saving) {
                CircularProgressIndicator(Modifier.size(20.dp), color = colors.accent, strokeWidth = 2.dp)
            } else {
                LinearProgressIndicator(
                    progress = { if (stage.total > 0) (stage.done.toFloat() / stage.total).coerceIn(0f, 1f) else 0f },
                    modifier = Modifier.width(200.dp),
                    color = colors.accent,
                    trackColor = colors.accentFill
                )
            }
            Text(if (saving) "正在保存…" else "正在生成漫画", style = MaterialTheme.typography.titleMedium)
            if (!saving) JerreaderTintedButton(text = "取消", onClick = onCancel, modifier = Modifier.testTag("screenshot-import-stop"))
        }
    }
}

@Composable
private fun ScreenshotTargetPage(
    stage: ScreenshotComicImportViewModel.Stage.ChoosingTarget,
    model: ScreenshotComicImportViewModel
) {
    val colors = LocalJerreaderColors.current
    Column(Modifier.fillMaxSize()) {
        ScreenshotTopBar(title = "放到哪里", onCancel = model::cancel)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("放到哪里", style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold))
                Text(
                    // A folder is not counted until it has been read.
                    if (stage.count == 0) "正在读取图片" else if (model.source == ScreenshotComicSource.PHOTO) "共 ${stage.count} 页。" else "选了 ${stage.count} 张图片。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.secondaryText
                )
            }
            ScreenshotChoiceRow(
                title = "新建一本",
                detail = if (model.source == ScreenshotComicSource.PHOTO) "排成一本新的拍照漫画" else "排成一本新的截图漫画",
                icon = JerreaderIcon.PLUS,
                tag = "screenshot-target-new",
                onClick = { model.choose(ScreenshotComicTarget.New) }
            )
            Text(
                if (model.source == ScreenshotComicSource.PHOTO) "加到已有的截图／拍照漫画" else "加到已有的截图漫画",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 8.dp)
            )
            stage.targets.forEach { target ->
                ScreenshotChoiceRow(
                    title = target.title,
                    detail = "${target.pageCount} 页 · ${target.direction.shortTitle}",
                    icon = JerreaderIcon.PHOTO_FILLED,
                    tag = "screenshot-target-${target.bookId}",
                    onClick = { model.choose(target) }
                )
            }
        }
    }
}

@Composable
private fun ScreenshotChoiceRow(title: String, detail: String, icon: JerreaderIcon, tag: String, onClick: () -> Unit) {
    val colors = LocalJerreaderColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .jerreaderCardClickable(onClick = onClick)
            .jerreaderPaperCard()
            .padding(16.dp)
            .testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(44.dp).background(colors.accentFill, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
            JerreaderGlyph(icon, colors.accent, Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText)
        }
        JerreaderGlyph(JerreaderIcon.CHEVRON_RIGHT, colors.secondaryText.copy(alpha = 0.6f), Modifier.size(13.dp))
    }
}

@Composable
private fun ScreenshotReviewPage(model: ScreenshotComicImportViewModel, writing: ScreenshotComicImportViewModel.Stage.Writing?) {
    val read = model.analysis ?: return
    val colors = LocalJerreaderColors.current
    val target = read.target
    val gridState = rememberLazyGridState()
    var editing by remember { mutableStateOf(false) }
    if (editing && model.items.isNotEmpty()) PageEditor(model) { editing = false }
    var dragged by remember { mutableStateOf<Int?>(null) }
    var dragDelta by remember { mutableStateOf(Offset.Zero) }

    fun itemAt(point: Offset): LazyGridItemInfo? = gridState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
        info.key is Int &&
            point.x >= info.offset.x && point.x <= info.offset.x + info.size.width &&
            point.y >= info.offset.y && point.y <= info.offset.y + info.size.height
    }

    Column(Modifier.fillMaxSize()) {
        ScreenshotTopBar(
            title = if (model.source == ScreenshotComicSource.PHOTO) "确认照片" else "确认截图",
            onCancel = model::cancel,
            action = if (target is ScreenshotComicTarget.Existing) "加入" else "生成",
            actionEnabled = model.includedCount > 0 && writing == null,
            onAction = model::confirm
        )
        val largeText = LocalConfiguration.current.fontScale >= 28f / 17f
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        // iOS: at most 720 wide; one column at accessibility sizes, two under 310.
        val side = maxOf(20.dp, (maxWidth - 720.dp) / 2)
        val columns = if (largeText) 1 else if (maxWidth - side * 2 < 310.dp) 2 else 3
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            // A picture being dragged moves; the page does not scroll under it.
            userScrollEnabled = dragged == null,
            contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .testTag("screenshot-comic-grid")
                .pointerInput(Unit) {
                    val edge = 64.dp.toPx()
                    val step = 18.dp.toPx()
                    detectDragGesturesAfterLongPress(
                        onDragStart = { point ->
                            val key = itemAt(point)?.key as? Int
                            dragged = key
                            dragDelta = Offset.Zero
                        },
                        onDragEnd = {
                            dragged = null
                            dragDelta = Offset.Zero
                        },
                        onDragCancel = {
                            dragged = null
                            dragDelta = Offset.Zero
                        },
                        onDrag = { change, amount ->
                            val key = dragged
                            if (key != null) {
                                change.consume()
                                dragDelta += amount
                                val info = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
                                if (info != null) {
                                    val center = Offset(
                                        info.offset.x + info.size.width / 2f,
                                        info.offset.y + info.size.height / 2f
                                    ) + dragDelta
                                    val over = itemAt(center)
                                    val overKey = over?.key as? Int
                                    if (over != null && overKey != null && overKey != key) {
                                        val from = model.indexOf(key)
                                        val to = model.indexOf(overKey)
                                        if (from >= 0 && to >= 0) {
                                            model.move(from, to)
                                            // The picture takes the other's place; keep it under the finger.
                                            dragDelta += Offset(
                                                (info.offset.x - over.offset.x).toFloat(),
                                                (info.offset.y - over.offset.y).toFloat()
                                            )
                                        }
                                    }
                                }
                                // Near the top or bottom the page scrolls on.
                                val height = size.height.toFloat()
                                when {
                                    change.position.y < edge -> gridState.dispatchRawDelta(-step)
                                    change.position.y > height - edge -> gridState.dispatchRawDelta(step)
                                }
                            }
                        }
                    )
                }
        ) {
            item(key = "summary", span = { GridItemSpan(maxLineSpan) }) {
                val lines = ScreenshotComicPlanning.summary(
                    model.items.map { read.batch.items[it.picture] },
                    model.items.map { it.included },
                    read.source
                )
                // iOS: the count line is a headline, the lines under it subheadlines in grey; it comes first.
                Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    lines.forEachIndexed { index, line ->
                        Text(
                            line,
                            style = if (index == 0) {
                                MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                            } else {
                                MaterialTheme.typography.bodyMedium
                            },
                            color = if (index == 0) MaterialTheme.colorScheme.onSurface else colors.secondaryText
                        )
                    }
                }
            }
            item(key = "edit", span = { GridItemSpan(maxLineSpan) }) {
                Row {
                    TextButton({ editing = true }, enabled = model.items.isNotEmpty(), modifier = Modifier.testTag("picture-editor")) { Text("编辑页面") }
                    TextButton({ model.restoreEdit(true) }, enabled = model.edits.previous.isNotEmpty()) { Text("撤销编辑") }
                    TextButton({ model.restoreEdit(false) }, enabled = model.edits.following.isNotEmpty()) { Text("重做") }
                }
            }
            val notices = listOfNotNull(
                "有 ${read.unreadable} 张读不出来，没有列出。".takeIf { read.unreadable > 0 },
                ScreenshotComicPlanning.TOO_MANY_NOTICE.takeIf { model.leftOut > 0 }
            )
            if (notices.isNotEmpty()) item(key = "notices", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    Modifier.padding(bottom = 8.dp).fillMaxWidth().jerreaderPaperCard().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    notices.forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            JerreaderGlyph(JerreaderIcon.INFO, colors.secondaryText, Modifier.padding(top = 1.dp).size(14.dp))
                            Text(line, style = MaterialTheme.typography.bodySmall, color = colors.secondaryText)
                        }
                    }
                }
            }
            items(model.items, key = { it.picture }) { item ->
                val isDragged = item.picture == dragged
                val number = model.items.indexOf(item) + 1
                ScreenshotTile(
                    picture = read.pictures[item.picture],
                    batchItem = read.batch.items[item.picture],
                    source = read.source,
                    number = number,
                    included = item.included,
                    interactive = dragged == null,
                    onToggle = { model.toggle(item.picture) },
                    onRemove = { model.remove(item.picture) },
                    modifier = if (isDragged) {
                        Modifier
                            .zIndex(1f)
                            .graphicsLayer {
                                translationX = dragDelta.x
                                translationY = dragDelta.y
                                scaleX = 1.06f
                                scaleY = 1.06f
                                shadowElevation = 12f
                            }
                    } else {
                        Modifier.animateItem()
                    }
                )
            }
            // 2.10.0 (A2): iOS lists the pages first and the settings after them (往下滚才见).
            item(key = "settings", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.padding(top = 8.dp)) { ScreenshotReviewSettings(model, read) }
            }
        }
        if (writing != null) ScreenshotWritingOverlay(writing, model::cancel)
        }
    }
}

@Composable
private fun ScreenshotReviewSettings(model: ScreenshotComicImportViewModel, read: ScreenshotAnalysis) {
    val colors = LocalJerreaderColors.current
    Column(
        Modifier.fillMaxWidth().jerreaderPaperCard().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        when (val target = read.target) {
            ScreenshotComicTarget.New -> {
                // iOS: 阅读方式, 书名, 语言, each a semibold subheadline over its control.
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("阅读方式", style = MaterialTheme.typography.titleSmall)
                JerreaderPillPicker(
                    options = (if (read.source == ScreenshotComicSource.PHOTO) ScreenshotComicPlanning.photoDirections else ScreenshotComicPlanning.directions).map {
                        JerreaderPillOption(it, it.shortTitle, testTag = "screenshot-direction-${it.storageValue}")
                    },
                    selected = model.direction,
                    onSelect = { model.direction = it }
                )
                Text(
                    when {
                        read.source == ScreenshotComicSource.PHOTO -> "每张照片按页面边框裁正，一页一张，不再裁边。"
                        model.direction.isWebtoon -> "竖向条漫：把截图上下拼成一条，去掉相邻截图重复的部分，再按空白处切页。"
                        else -> "每张截图一页，裁掉状态栏和黑边、白边。"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.secondaryText
                )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("书名", style = MaterialTheme.typography.titleSmall)
                // No floating label: the grey placeholder is the default title, as iOS's rounded field.
                OutlinedTextField(
                    value = model.title,
                    onValueChange = { model.title = it },
                    placeholder = { Text(model.defaultTitle) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().testTag("screenshot-comic-title")
                )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("语言", style = MaterialTheme.typography.titleSmall)
                JerreaderPillPicker(
                    options = ScreenshotComicPlanning.languages.map { JerreaderPillOption(it.code, it.title) },
                    selected = model.language,
                    onSelect = { model.language = it }
                )
                }
            }
            is ScreenshotComicTarget.Existing -> {
                Text("加到《${target.title}》", style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        read.source == ScreenshotComicSource.PHOTO -> "每张照片一页，原有的页不变。"
                        target.direction.isWebtoon -> "这本是竖向条漫：新截图接在条漫后面，和前一页重复的部分会去掉，再按空白处切页。原有的页不变。"
                        else -> "每张截图一页，原有的页不变。"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.secondaryText
                )
                // Only when the page being read is not the last: otherwise both places are the same.
                if (target.positionKnown && target.currentPage + 1 < target.pageCount) {
                    JerreaderPillPicker(
                        options = ScreenshotAppendPosition.entries.map { JerreaderPillOption(it, it.title) },
                        selected = model.position,
                        onSelect = { model.position = it }
                    )
                }
            }
        }
    }
}

@Composable
private fun ScreenshotTile(
    picture: ScreenshotPicture,
    batchItem: ScreenshotBatchItem,
    source: ScreenshotComicSource,
    number: Int,
    included: Boolean,
    interactive: Boolean,
    onToggle: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalJerreaderColors.current
    val shape = RoundedCornerShape(10.dp)
    val explanation = ScreenshotComicPlanning.explanation(batchItem, source)
    val unit = if (source == ScreenshotComicSource.PHOTO) "页" else "张"
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Box(
        Modifier
            // 2.10.0 (A2): iOS's cell is a 150-high grey rounded square with no outline.
            .fillMaxWidth()
            .height(150.dp)
            .clip(shape)
            .background(colors.mutedSurface)
            .clickable(enabled = interactive, role = Role.Checkbox, onClick = onToggle)
            .semantics {
                contentDescription = buildString {
                    append("第 $number $unit，")
                    append(if (included) "收入" else "不收")
                    explanation?.let { append("，").append(it) }
                }
            }
            .testTag("screenshot-tile-${picture.pick.selectionIndex}")
    ) {
        val thumbnail = picture.thumbnail
        val pictureWidth = picture.signature.width.toFloat()
        val pictureHeight = picture.signature.height.toFloat()
        if (thumbnail != null) {
            Image(
                bitmap = thumbnail.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(3.dp)
            )
        }
        // What is cut away (status bar, tool bars, black edges), dimmed.
        val box = batchItem.box
        Canvas(Modifier.fillMaxSize().padding(3.dp)) {
            val fit = minOf(size.width / pictureWidth, size.height / pictureHeight)
            val drawnWidth = pictureWidth * fit
            val drawnHeight = pictureHeight * fit
            val left = (size.width - drawnWidth) / 2f
            val top = (size.height - drawnHeight) / 2f
            val shade = Color.Black.copy(alpha = 0.42f)
            val boxTop = top + box.y0 * fit
            val boxBottom = top + box.y1 * fit
            val boxLeft = left + box.x0 * fit
            val boxRight = left + box.x1 * fit
            if (box.y0 > 0) drawRect(shade, Offset(left, top), Size(drawnWidth, boxTop - top))
            if (box.y1 < pictureHeight) drawRect(shade, Offset(left, boxBottom), Size(drawnWidth, top + drawnHeight - boxBottom))
            if (box.x0 > 0) drawRect(shade, Offset(left, boxTop), Size(boxLeft - left, boxBottom - boxTop))
            if (box.x1 < pictureWidth) drawRect(shade, Offset(boxRight, boxTop), Size(left + drawnWidth - boxRight, boxBottom - boxTop))
        }
        if (!included) {
            Box(Modifier.fillMaxSize().background(colors.canvas.copy(alpha = 0.62f)), contentAlignment = Alignment.Center) {
                Text(
                    "不收",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .background(colors.paper.copy(alpha = 0.9f), CircleShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
        Text(
            "$number",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = colors.onAccent,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(5.dp)
                .widthIn(min = 20.dp)
                .background(if (included) colors.accent else colors.secondaryText, CircleShape)
                .padding(horizontal = 6.dp, vertical = 2.dp)
        )
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(3.dp)
                .size(28.dp)
                .clip(CircleShape)
                .clickable(enabled = interactive, role = Role.Button, onClick = onRemove)
                .semantics { contentDescription = "删除第 $number $unit" },
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier.size(20.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                JerreaderGlyph(JerreaderIcon.CLOSE, Color.White, Modifier.size(10.dp))
            }
        }
    }
    Text(
        explanation ?: " ",
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = if (batchItem.kept) colors.gold else colors.secondaryText,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
    }
}
