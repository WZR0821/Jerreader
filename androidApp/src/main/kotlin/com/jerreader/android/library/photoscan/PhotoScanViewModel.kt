package com.jerreader.android.library.photoscan

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jerreader.shared.scan.PhotoScanPage
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 拍照导入 (2.10.0 R5) from the entrance to the hand-over to 截图成册: which page is open (the source
 * choice for 添加照片, 校对照片, 调整边框), the session that holds the photos, and what the buttons ask of it.
 * The photos live only in this session (a folder in the app's cache, removed when the batch is written or
 * given up); nothing is kept between launches. iOS `PhotoScanFlow` has the same steps.
 */
class PhotoScanViewModel(
    private val createSession: () -> PhotoScanSession
) : ViewModel() {
    /** What is on screen. */
    sealed interface Route {
        data object Idle : Route
        /** 校对照片. */
        data object Review : Route
        /** 调整边框 for [pageId]; [input] is null while the photo is being prepared. */
        data class Frame(val pageId: String, val input: PhotoScanFrameInput?) : Route
    }

    // The batch owns the keyed list, including its pixel offset. No delayed
    // scrollToItem on rescan: by then the reader may already have moved on.
    internal var reviewGrid = androidx.compose.foundation.lazy.grid.LazyGridState()
        private set

    var route by mutableStateOf<Route>(Route.Idle)
        private set

    /** The pages as the session last published them. */
    var pages by mutableStateOf<List<PhotoScanPage>>(emptyList())
        private set

    /** The count and bar refer to the visible phase, first analysis and then scanned or skipped photos. */
    var processed by mutableIntStateOf(0)
        private set
    var total by mutableIntStateOf(0)
        private set
    var progressLabel by mutableStateOf("")
        private set
    var fraction by mutableStateOf<Float?>(0f)
        private set
    var isRunning by mutableStateOf(false)
        private set

    /**
     * Photos were just handed over and the session has not started its first step yet (the copy of the first picture,
     * or the gate still held by an earlier job): the page says "正在读取照片…" instead of showing "还没有照片".
     */
    private var imports by mutableIntStateOf(0)
    private var occupied by mutableIntStateOf(0)
    val isReading: Boolean get() = imports > 0 && !isRunning

    /** Pictures that could not be read or made, over the batch: "有 N 张图片打不开，已跳过。" above the banner. */
    var unreadable by mutableIntStateOf(0)
        private set

    /** The first photo as it is, shown large until there is a card. */
    var analysisPreview by mutableStateOf<File?>(null)
        private set

    /** 添加照片 asks where from. */
    var isChoosingSource by mutableStateOf(false)

    /** 放弃这批照片？ is open. */
    var isConfirmingDiscard by mutableStateOf(false)

    /** A line under the page for the last thing that did not work or was cut short; null for none. */
    var notice by mutableStateOf<String?>(null)
        private set

    /** The pages were handed to 截图成册 and that flow is on top; the review page stays under it. */
    var isHandedOver by mutableStateOf(false)
        private set

    /**
     * UI-test fixtures, set by MainActivity from debug-only intent extras (release builds never set them):
     * [fixtureMagnifierOnFirstCorner] keeps 调整边框's magnifier up on the first corner (iOS `--jerreader-photo-frame-magnifier`);
     * [fixtureFakeAiQuad] gives the first page an AI suggestion, the automatic frame 3% in (iOS `--jerreader-photo-scan-fake-ai-quad`).
     */
    var fixtureMagnifierOnFirstCorner = false
    var fixtureFakeAiQuad = false

    private var session: PhotoScanSession? = null

    internal fun photoForReview(photoId: String) = session?.photo(photoId)

    private var collecting: Job? = null
    private var frameJob: Job? = null

    val isActive: Boolean get() = route != Route.Idle

    /** Photos in the batch, counted by the pages (a photo may give two pages). */
    val hasPhotos: Boolean get() = pages.isNotEmpty() || isRunning || isReading

    val attentionCount: Int get() = pages.count { it.needsAttention && !it.isProcessing }

    val isProcessing: Boolean get() = isRunning || isReading || pages.any { it.isProcessing }

    /** 继续 can be tapped: a page was made and nothing is still being made. */
    val canContinue: Boolean get() = !isProcessing && pages.any { it.outputPath != null }

    /** The batch holds the most photos it can: 添加照片 is dimmed (same as iOS). */
    val isFull: Boolean get() = occupied >= MAX_PHOTOS

    private fun ensureSession(): PhotoScanSession {
        session?.let { return it }
        val created = createSession()
        reviewGrid = androidx.compose.foundation.lazy.grid.LazyGridState()
        session = created
        collecting = viewModelScope.launch {
            launch { created.occupiedPhotos.collect { occupied = it } }
            launch { created.pages.collect { pages = it } }
            launch {
                created.progress.collect {
                    processed = if (it.analyzing) it.analyzed else it.processed
                    total = it.total
                    progressLabel = it.text
                    fraction = when {
                        it.check != null || processed == 0 -> null
                        it.total == 0 -> 0f
                        else -> processed.toFloat() / it.total
                    }
                    isRunning = it.running
                }
            }
            launch { created.unreadablePhotos.collect { unreadable = it } }
            launch { created.analysisPreview.collect { analysisPreview = it } }
        }
        return created
    }

    /** Photos came back from the album, the camera or the folder hook: they go on the page and are made one at a time. */
    fun addPhotos(uris: List<Uri>, afterwards: () -> Unit = {}) {
        if (uris.isEmpty()) {
            afterwards()
            return
        }
        val room = MAX_PHOTOS - (session?.occupiedPhotos?.value ?: 0)
        val taken = if (uris.size > room) uris.take(maxOf(room, 0)) else uris
        notice = if (taken.size < uris.size) "一批最多 $MAX_PHOTOS 张，多出的 ${uris.size - taken.size} 张没有加入。" else null
        if (taken.isEmpty()) {
            afterwards()
            return
        }
        val active = ensureSession()
        isHandedOver = false
        if (route == Route.Idle) route = Route.Review
        imports++
        val task = active.addPhotos(taken)
        occupied = active.occupiedPhotos.value
        viewModelScope.launch {
            try {
                task.join()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                notice = error.message?.takeIf(String::isNotBlank) ?: "照片没有处理完，请稍后重试。"
            } finally {
                if (session === active) imports--
                afterwards()
            }
        }
    }

    /**
     * Debug builds only (UI tests, `MainActivity.EXTRA_PHOTO_IMPORT_DIR`): the pictures in [directory], by file
     * name, as if they were picked from the album. The caller checks the build type.
     */
    fun importDirectory(directory: File) {
        val pictures = directory.listFiles { file -> file.isFile && file.extension.lowercase() in PICTURE_EXTENSIONS }
            ?.sortedBy { it.name }
            ?: return
        addPhotos(pictures.map(Uri::fromFile))
    }

    /** One photo from the camera: made like any other, and the picture the camera wrote is not kept. */
    fun addCaptured(file: File) {
        addPhotos(listOf(Uri.fromFile(file))) { file.delete() }
    }

    // 校对照片 -------------------------------------------------------------------------------------

    fun rotate(pageId: String) {
        session?.rotate(pageId)
    }

    fun delete(pageId: String) {
        val active = session ?: return
        // The last page going leaves an empty page: 继续 is off, 添加照片 is still there.
        active.delete(pageId)
    }

    /** The back arrow, the system's back and the swipe: with photos on the page, ask first. */
    fun requestBack() {
        when {
            route is Route.Frame -> cancelFrame()
            route == Route.Idle -> Unit
            hasPhotos -> isConfirmingDiscard = true
            else -> closeBatch()
        }
    }

    /** 放弃: the batch and its folder go. */
    fun discardBatch() {
        isConfirmingDiscard = false
        closeBatch()
    }

    private fun closeBatch() {
        frameJob?.cancel()
        collecting?.cancel()
        session?.discard()
        session = null
        collecting = null
        pages = emptyList()
        processed = 0
        total = 0
        fraction = 0f
        isRunning = false
        imports = 0
        occupied = 0
        unreadable = 0
        analysisPreview = null
        notice = null
        isHandedOver = false
        isChoosingSource = false
        route = Route.Idle
    }

    /** 继续: the pages, in order, for 截图成册 to take; null when there is nothing to hand over. */
    fun takePagesForImport(): List<File>? {
        val active = session ?: return null
        if (!canContinue) return null
        val files = active.orderedOutputFiles()
        if (files.isEmpty()) return null
        isHandedOver = true
        return files
    }

    /** 截图成册 was cancelled before it wrote anything: back on the page with everything as it was. */
    fun importCancelled() {
        isHandedOver = false
    }

    /** The comic was written: the batch's folder goes. */
    fun importFinished() {
        if (!isHandedOver) return
        closeBatch()
    }

    // 调整边框 -------------------------------------------------------------------------------------

    fun openFrame(pageId: String) {
        val active = session ?: return
        val page = pages.firstOrNull { it.id == pageId } ?: return
        if (page.isProcessing) return
        route = Route.Frame(pageId, null)
        frameJob?.cancel()
        frameJob = viewModelScope.launch {
            try {
                val input = PhotoScanFrameInput.prepare(
                    active, page,
                    fakeAiFrame = fixtureFakeAiQuad && pages.firstOrNull()?.id == pageId,
                    holdFirstCorner = fixtureMagnifierOnFirstCorner
                )
                if ((route as? Route.Frame)?.pageId == pageId) route = Route.Frame(pageId, input)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (active !== session || (route as? Route.Frame)?.pageId != pageId) return@launch
                route = Route.Review
                notice = "这张照片打不开，请稍后重试。"
            }
        }
    }

    fun cancelFrame() {
        frameJob?.cancel()
        route = Route.Review
    }

    /** 完成: the page is made again from the frame, and the card turns while it is. */
    fun finishFrame(frame: List<Offset>) {
        val current = route as? Route.Frame ?: return
        val input = current.input ?: return
        val active = session ?: return
        val quad = input.toPhotoQuad(frame)
        val orientation = input.orientation
        route = Route.Review
        input.release()
        // The card turns while the page is made again (the session marks it at once).
        active.rescan(current.pageId, quad, orientation)
    }

    override fun onCleared() {
        collecting?.cancel()
        frameJob?.cancel()
        session?.discard()
    }

    companion object {
        /** The most photos in one batch (design §6). */
        const val MAX_PHOTOS = 100

        private val PICTURE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif")

        fun factory(createSession: () -> PhotoScanSession): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = PhotoScanViewModel(createSession) as T
        }
    }
}
