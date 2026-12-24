package com.jerreader.android.library.photoscan

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import com.jerreader.shared.scan.FlattenModel
import com.jerreader.shared.scan.PhotoScanBatch
import com.jerreader.shared.scan.PhotoScanOrientationVote
import com.jerreader.shared.scan.PhotoScanPage
import com.jerreader.shared.scan.PhotoScanPhoto
import com.jerreader.shared.scan.PhotoScanProgress
import com.jerreader.shared.scan.PhotoScanRules
import com.jerreader.shared.scan.Pt
import com.jerreader.shared.scan.Quad
import com.jerreader.shared.scan.RGBImage
import com.jerreader.shared.scan.ScanOptions
import com.jerreader.shared.scan.ScanResult
import com.jerreader.shared.scan.TextRecognizer
import com.jerreader.shared.scan.UprightTransform
import com.jerreader.shared.scan.reviewQuad
import com.jerreader.shared.scan.scanPhoto
import java.io.File
import kotlin.math.max
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Cloud suggestion for the page box (2.10.0 R5, design section 4); the settings and the request live elsewhere (R5 A2).
 * [suggest] gets the photo turned upright and cut to at most 1024 on the long side (JPEG) and returns the four corners it
 * sees, normalised to 0–1 of that picture, in the order top-left, top-right, bottom-right, bottom-left; null when there is
 * no suggestion or the request failed (the review keeps its previous frame). The session checks the corners (convex, at least 10 % of the
 * picture, no corner more than 2 % outside) and turns them back into photo coordinates itself.
 */
fun interface PhotoScanCloudAssist {
    suspend fun suggest(jpeg: ByteArray, width: Int, height: Int): List<Pt>?
}

/** The photo turned upright for the frame editor, and the conversion between photo and display coordinates. */
class PhotoScanUpright(val bitmap: Bitmap, val transform: UprightTransform)

/** The output PNG of a page, or null while it is being made. */
val PhotoScanPage.outputFile: File? get() = outputPath?.let(::File)

/** The copied original of a photo. */
val PhotoScanPhoto.file: File get() = File(path)

/**
 * One batch of photos being proofread before they become a comic (2.10.0 R5). The review page holds it.
 *
 * Everything heavy runs on a background thread, one photo at a time, and operations run in the order they were asked
 * for. The calls below return at once; watch [pages] and [progress]:
 *
 * - [addPhotos] copies the photos into this batch's folder, finds a page box in each, estimates the page proportions,
 *   then scans them in capture order and fills in the orientation of the ones with no text evidence from the majority.
 * - [rescan] makes one page again from a box the user dragged (and the orientation the frame editor showed).
 * - [rotate] turns the output page a quarter clockwise.
 * - [delete] drops a page at once (and the photo with it when it was the last page).
 * - [uprightPhoto] decodes the photo upright for the frame editor.
 * - [orderedOutputFiles] is what goes into the comic: the page PNGs in reading order.
 * - [discard] stops the work and deletes the folder; call it when the batch is written or abandoned.
 *
 * Photos and pages are not saved across launches; [cleanupLeftovers] removes folders a killed app left behind.
 */
class PhotoScanSession(
    context: Context,
    /** Read before each scan: the "本机模型展平" setting. Off: no model is loaded and deepFlatten is false. */
    private val localModelFlatten: () -> Boolean = { true },
    /** Spreads are cut in two with the right page first (Japanese comics). */
    private val rightToLeft: Boolean = true,
    /** Read after a batch: non-null when the "云端看图辅助" setting is on. */
    private val cloudAssist: () -> PhotoScanCloudAssist? = { null },
    private val flattenModel: FlattenModel? = OnnxFlattenModel(context.applicationContext),
    private val recognizer: TextRecognizer = MlKitTextRecognizer(),
) {
    private val appContext = context.applicationContext
    val batchId: String = UUID.randomUUID().toString().take(8)

    /** The folder holding the copied photos and the page PNGs of this batch. */
    val directory: File = File(File(appContext.cacheDir, ROOT), batchId)

    private val batch = PhotoScanBatch()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Default)
    private val gate = Mutex()
    private val photoCounter = AtomicInteger(0)
    private val versionCounter = AtomicInteger(0)
    private val discarded = AtomicBoolean(false)

    private val pagesState = MutableStateFlow<List<PhotoScanPage>>(emptyList())
    private val progressState = MutableStateFlow(PhotoScanProgress())
    private val unreadableState = MutableStateFlow(0)
    private val previewState = MutableStateFlow<File?>(null)

    // Includes queued picks. Replacing a reservation with a photo must never expose a free slot.
    private var pendingPhotos = 0
    private val occupiedState = MutableStateFlow(0)
    internal val occupiedPhotos: StateFlow<Int> get() = occupiedState

    private fun updateCountLocked() {
        occupiedState.value = if (discarded.get()) 0 else batch.photos.size + pendingPhotos
    }

    /** The pages in reading order (capture time, then pick order, then the order the core gave inside a photo). */
    val pages: StateFlow<List<PhotoScanPage>> get() = pagesState

    /** The two stages each display their completed count; [PhotoScanProgress.running] is false when no addPhotos is under way. */
    val progress: StateFlow<PhotoScanProgress> get() = progressState

    /** The first photo as it is, while its page box is looked for and there is no card yet (iOS `analysisPreview`). */
    val analysisPreview: StateFlow<File?> get() = previewState

    /** How many picked files could not be read or made at all (not images, too big to decode, a scan that failed); they are skipped, no card. Cumulative. */
    val unreadablePhotos: StateFlow<Int> get() = unreadableState

    val isDiscarded: Boolean get() = discarded.get()

    fun photo(photoId: String): PhotoScanPhoto? = synchronized(batch) { batch.photo(photoId) }

    fun page(pageId: String): PhotoScanPage? = synchronized(batch) { batch.page(pageId) }

    /** The pages that need a look (the banner "有 N 页建议调整边框或重拍"). */
    val attentionCount: Int get() = pagesState.value.count { it.needsAttention }

    /** The page PNGs in reading order, for the comic. Pages still being made are left out. */
    fun orderedOutputFiles(): List<File> =
        synchronized(batch) { batch.orderedPages() }.filter { !it.isProcessing }.mapNotNull { it.outputFile }

    /** Adds photos (content or file URIs) and processes them; the returned job completes when the batch is done. */
    fun addPhotos(uris: List<Uri>): Job {
        if (uris.isEmpty() || discarded.get()) return completedJob()
        synchronized(batch) {
            pendingPhotos += uris.size
            updateCountLocked()
        }
        var remaining = uris.size
        return scope.launch {
            gate.withLock {
                runAdd(uris) { photo ->
                    synchronized(batch) {
                        remaining--
                        pendingPhotos--
                        if (photo != null && !discarded.get()) {
                            batch.addPhoto(photo)
                            batch.setPhotoPages(photo.id, listOf(PhotoScanRules.processingPlaceholder(photo)))
                        }
                        updateCountLocked()
                    }
                }
            }
        }.also { task ->
            task.invokeOnCompletion {
                // Also runs on cancellation while waiting for the previous import.
                synchronized(batch) {
                    pendingPhotos -= remaining
                    updateCountLocked()
                }
            }
        }
    }

    /**
     * Makes one page again from [quad] (photo coordinates, photo orientation) and [orientation], the quarter turns that
     * put the photo upright in the frame editor ([PhotoScanPage.uprightQuarters] unless the editor changed it).
     * The page shows as processing until it is done. A page of a two-page photo becomes a single page of its own.
     */
    fun rescan(pageId: String, quad: Quad, orientation: Int): Job {
        val marked = synchronized(batch) { batch.updatePage(pageId) { it.copy(isProcessing = true) } }
        if (marked == null || discarded.get()) return completedJob()
        publish()
        return scope.launch { gate.withLock { runRescan(pageId, quad, orientation) } }
    }

    /** Turns the output page a quarter clockwise (the file is rewritten). Ignored for a page with no output. */
    fun rotate(pageId: String): Job {
        val marked = synchronized(batch) {
            val p = batch.page(pageId)
            if (p == null || p.outputPath == null || p.isProcessing) null else batch.updatePage(pageId) { it.copy(isProcessing = true) }
        }
        if (marked == null || discarded.get()) return completedJob()
        publish()
        return scope.launch { gate.withLock { runRotate(pageId) } }
    }

    /** Drops a page now. The photo goes too when this was its last page. A page being scanned is dropped when it finishes. */
    fun delete(pageId: String) {
        val removed = synchronized(batch) { batch.removePage(pageId).also { updateCountLocked() } } ?: return
        removed.page.outputFile?.delete()
        removed.photo?.file?.delete()
        publish()
    }

    /**
     * The photo upright for the frame editor. [quarters] defaults to the turn the photo's first page was judged to need
     * (orientation plus the user's turns). The picture is at most [maxLong] on the long side; the transform converts
     * photo-coordinate boxes to the picture's pixels and back.
     */
    suspend fun uprightPhoto(photoId: String, quarters: Int? = null, maxLong: Int = DISPLAY_LONG): PhotoScanUpright? =
        withContext(Dispatchers.Default) {
            val (photo, q) = synchronized(batch) {
                val p = batch.photo(photoId) ?: return@withContext null
                Pair(p, quarters ?: batch.pagesOf(photoId).firstOrNull()?.uprightQuarters ?: 0)
            }
            val decoded = PhotoImageIO.decode(photo.file, maxLong) ?: return@withContext null
            val scale = decoded.width.toDouble() / photo.width.toDouble()
            val turned = PhotoImageIO.rotated(decoded, q)
            PhotoScanUpright(turned, UprightTransform(photo.width, photo.height, q, scale))
        }

    /** Stops the work, releases the model and the recognizer, and deletes the folder. Safe to call twice. */
    fun discard() {
        if (!discarded.compareAndSet(false, true)) return
        job.cancel()
        synchronized(batch) { batch.orderedPages().forEach { batch.removePage(it.id) } }
        occupiedState.value = 0
        previewState.value = null
        pagesState.value = emptyList()
        progressState.value = PhotoScanProgress()
        // The worker may still be inside native code for a moment; the folder goes once it has let go.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { job.join() }
            (flattenModel as? AutoCloseable)?.let { runCatching { it.close() } }
            (recognizer as? AutoCloseable)?.let { runCatching { it.close() } }
            directory.deleteRecursively()
        }
    }

    // MARK: Operations (run one at a time under the gate)

    private inline fun traceTiming(message: () -> String) {
        if (com.jerreader.android.BuildConfig.DEBUG) Log.d(LOG_TAG, message())
    }

    private fun traceStep(photo: PhotoScanPhoto, step: String, started: Long) = traceTiming {
        val seconds = (System.nanoTime() - started) / 1e9
        val pages = synchronized(batch) {
            batch.orderedPages().withIndex().filter { it.value.photoId == photo.id }
                .joinToString(",") { "${it.index + 1}/${it.value.uprightQuarters}/${if (it.value.needsAttention) 1 else 0}" }
        }
        "ScanTiming pick=${photo.pickIndex} step=$step seconds=$seconds pages=$pages"
    }

    private suspend fun runAdd(uris: List<Uri>, prepared: (PhotoScanPhoto?) -> Unit) {
        val total = uris.size
        progressState.value = PhotoScanProgress.analyzing(0, total)
        try {
            val added = ArrayList<PhotoScanPhoto>()
            var unreadable = 0
            // 1. Copy, read the capture time, find the box, estimate the proportions. (processed stays 0 here, as on iOS.)
            for ((i, uri) in uris.withIndex()) {
                currentCoroutineContext().ensureActive()
                val started = System.nanoTime()
                val photo = prepare(uri, showsPreview = pagesState.value.isEmpty())
                prepared(photo)
                if (photo == null) {
                    unreadable += 1
                    unreadableState.value = unreadableState.value + 1
                } else {
                    added.add(photo)
                    traceStep(photo, "analyze", started)
                    publish()
                }
                // After the card is there, so the page never goes blank between the two.
                previewState.value = null
                progressState.value = PhotoScanProgress.analyzing(i + 1, total)
            }
            // 2.–3. One page proportion for the whole batch (every photo so far, earlier adds included), then each new photo
            // in the batch's order (capture time only when every photo has one, else pick order; same as iOS).
            val aspect = synchronized(batch) { batch.batchAspect() }
            val addedIds = added.mapTo(HashSet()) { it.id }
            val order = synchronized(batch) { batch.photos }.map { it.id }.filter { it in addedIds }
            // The count carries on from the unreadable files, so the numbers and the bar never go back.
            var processed = unreadable
            progressState.value = PhotoScanProgress.scanning(processed, total)
            for (id in order) {
                currentCoroutineContext().ensureActive()
                val photo = synchronized(batch) { batch.photo(id) }
                if (photo != null) {
                    val started = System.nanoTime()
                    processPhoto(photo, aspect, override = null, rerun = false)
                    traceStep(photo, "scan", started)
                }
                processed += 1
                progressState.value = PhotoScanProgress.scanning(processed, total)
            }
            // 4. Photos with no text evidence take the batch's majority orientation (new photos only).
            val targets = synchronized(batch) { batch.backfillTargets(order) }
            val majority = synchronized(batch) { batch.majorityOrientation() }
            if (majority != null && targets.isNotEmpty()) {
                progressState.value = progressState.value.copy(check = PhotoScanProgress.Check.ORIENTATION)
                for (id in targets) {
                    currentCoroutineContext().ensureActive()
                    val photo = synchronized(batch) { batch.photo(id) } ?: continue
                    synchronized(batch) { batch.pagesOf(id).forEach { p -> batch.updatePage(p.id) { it.copy(isProcessing = true) } } }
                    publish()
                    val started = System.nanoTime()
                    processPhoto(photo, aspect, override = majority, rerun = true)
                    traceStep(photo, "fallback", started)
                }
            }
            // 5. Cloud box suggestions for the pages that need a look.
            val assist = cloudAssist()
            if (assist != null) {
                progressState.value = progressState.value.copy(check = PhotoScanProgress.Check.SUGGESTIONS)
                for (id in order) {
                    currentCoroutineContext().ensureActive()
                    suggestBox(id, assist)
                }
            }
        } finally {
            previewState.value = null
            progressState.value = PhotoScanProgress.finished(total)
        }
    }

    /** The long side new photos are decoded to; follows the heap, and goes down when a photo ran out of memory (see [PhotoScanMemory]). */
    @Volatile private var decodeLong: Int = PhotoScanMemory.decodeLong()

    private fun prepare(uri: Uri, showsPreview: Boolean): PhotoScanPhoto? {
        val id = "p" + photoCounter.incrementAndGet()
        val file = File(directory, "$id.photo")
        return try {
            directory.mkdirs()
            val input = appContext.contentResolver.openInputStream(uri) ?: return null
            input.use { source -> file.outputStream().use { source.copyTo(it) } }
            if (showsPreview && !discarded.get()) previewState.value = file
            val meta = PhotoImageIO.readMeta(file)
            var long = decodeLong
            var made: PhotoScanPhoto? = null
            while (made == null) {
                try {
                    val bitmap = PhotoImageIO.decodeOrThrowOom(file, long)
                    if (bitmap == null) {
                        file.delete()
                        return null
                    }
                    val image = try { PhotoImageIO.toImage(bitmap) } finally { bitmap.recycle() }
                    val options = PhotoScanMemory.fit(ScanOptions(), long)
                    val guess = reviewQuad(
                        image, options, PhotoScanMemory.alternateLong(image.width, image.height, options.workLong),
                        prepareNext = true
                    )
                    val aspect = guess.aspectEstimate
                    val pick = synchronized(batch) { batch.takePickIndex() }
                    made = PhotoScanPhoto(id, file.path, meta.captureTime, pick, meta.focal35, image.width, image.height, guess, aspect)
                } catch (error: OutOfMemoryError) {
                    // The page search of this photo does not fit: try a smaller picture, and keep to it for the rest of the batch.
                    val next = PhotoScanMemory.smaller(long) ?: throw error
                    Log.w(LOG_TAG, "photo $id ran out of memory at $long px, trying $next", error)
                    long = next
                    if (long < decodeLong) decodeLong = long
                }
            }
            made
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.w(LOG_TAG, "photo $id could not be prepared", error)
            file.delete()
            null
        }
    }

    /** The long side [photo] was decoded to when it was added: every later decode of it uses the same, so its box and pages share one frame. */
    private fun PhotoScanPhoto.longSide(): Int = max(width, height)

    private fun scanOptions(photo: PhotoScanPhoto, aspect: Double?): ScanOptions = ScanOptions().apply {
        rightToLeft = this@PhotoScanSession.rightToLeft
        focal35 = photo.focal35
        pageAspect = aspect
        deepFlatten = localModelFlatten()
        // The work and output sizes follow the heap budget, not this photo (a small photo costs little anyway).
        PhotoScanMemory.fit(this, decodeLong)
        photo.autoGuess.chosenWorkLong?.let { workLong = it }
    }

    private suspend fun scan(image: RGBImage, options: ScanOptions): ScanResult {
        // This is only the no-evidence default. OCR and a manual override
        // still win. The final vote can still replace an early default.
        val fallback = synchronized(batch) { batch.majorityOrientation() } ?: 0
        return scanPhoto(image, options, fallback, if (options.deepFlatten) flattenModel else null, recognizer)
    }

    /** Scans one photo and commits its pages. A failure drops the photo (no card) and counts it in [unreadablePhotos]. */
    private suspend fun processPhoto(photo: PhotoScanPhoto, aspect: Double?, override: Int?, rerun: Boolean) {
        var written: List<File> = emptyList()
        try {
            val bitmap = PhotoImageIO.decode(photo.file, photo.longSide()) ?: throw IllegalStateException("photo ${photo.id} cannot be decoded")
            val image = try { PhotoImageIO.toImage(bitmap) } finally { bitmap.recycle() }
            val options = scanOptions(photo, aspect).apply {
                orientationOverride = override
                preservePrintedEdges = true
                if (!rerun) preparedDetection = photo.autoGuess.prepared
            }
            val result = scan(image, options)
            traceTiming {
                val stages = result.timings.entries.joinToString(",") { it.key + "=" + it.value.toLong() }
                "ScanStageMs pick=" + photo.pickIndex + " " + stages +
                    " confident=" + result.orientation.confident + " split=" + (result.spreadSplitX != null)
            }
            val version = versionCounter.incrementAndGet()
            val files = result.pages.indices.map { File(directory, "${PhotoScanRules.pageId(photo.id, it)}-v$version.png") }
            written = files
            for ((i, p) in result.pages.withIndex()) PhotoImageIO.writePng(p.image, files[i])
            val pages = PhotoScanRules.pagesFromResult(photo, result, files.map { it.path }, rerunDoubtful = rerun)
            val vote = PhotoScanOrientationVote(
                result.orientation.quarters, result.orientation.confident, result.orientation.scores.filterNotNull().maxOrNull() ?: 0.0
            )
            val old = synchronized(batch) {
                if (batch.photo(photo.id) == null) null
                else {
                    val previous = batch.pagesOf(photo.id)
                    batch.setPhotoPages(photo.id, pages)
                    if (!rerun) batch.recordVote(photo.id, vote)
                    previous
                }
            }
            if (old == null) files.forEach { it.delete() } else old.forEach { p -> p.outputFile?.let { f -> if (f !in files) f.delete() } }
            publish()
        } catch (error: CancellationException) {
            written.forEach { it.delete() }
            throw error
        } catch (error: Throwable) {
            Log.w(LOG_TAG, "photo ${photo.id} could not be scanned", error)
            written.forEach { it.delete() }
            if (rerun) {
                // A rerun that fails keeps what the first pass made.
                synchronized(batch) { batch.pagesOf(photo.id).forEach { p -> batch.updatePage(p.id) { it.copy(isProcessing = false) } } }
            } else {
                // No card for a photo that cannot be made: it is dropped and counted ("有 N 张图片打不开，已跳过", as on iOS).
                val dropped = synchronized(batch) {
                    batch.pagesOf(photo.id).mapNotNull { batch.removePage(it.id) }.also { updateCountLocked() }
                }
                if (dropped.isNotEmpty()) {
                    photo.file.delete()
                    unreadableState.value = unreadableState.value + 1
                }
            }
            publish()
        }
    }

    private suspend fun runRescan(pageId: String, quad: Quad, orientation: Int) {
        var output: File? = null
        try {
            val (page, photo, aspect) = synchronized(batch) {
                val p = batch.page(pageId)
                val ph = p?.let { batch.photo(it.photoId) }
                Triple(p, ph, batch.batchAspect())
            }
            if (page == null || photo == null) return
            val bitmap = PhotoImageIO.decode(photo.file, photo.longSide()) ?: throw IllegalStateException("photo ${photo.id} cannot be decoded")
            val image = try { PhotoImageIO.toImage(bitmap) } finally { bitmap.recycle() }
            val options = scanOptions(photo, aspect).apply {
                userQuad = quad
                orientationOverride = ((orientation % 4) + 4) % 4
                splitSpreads = false
            }
            val result = scan(image, options)
            val version = versionCounter.incrementAndGet()
            val file = File(directory, "$pageId-v$version.png")
            output = file
            PhotoImageIO.writePng(result.pages.first().image, file)
            val updated = synchronized(batch) {
                batch.updatePage(pageId) { PhotoScanRules.pageAfterRescan(it, quad, orientation, result, file.path) }
            }
            if (updated == null) file.delete() else page.outputFile?.delete()
            publish()
        } catch (error: CancellationException) {
            output?.delete()
            throw error
        } catch (error: Throwable) {
            Log.w(LOG_TAG, "page $pageId could not be scanned again", error)
            output?.delete()
            synchronized(batch) { batch.updatePage(pageId) { it.copy(isProcessing = false) } }
            publish()
        }
    }

    private suspend fun runRotate(pageId: String) {
        var output: File? = null
        try {
            val page = synchronized(batch) { batch.page(pageId) } ?: return
            val source = page.outputFile ?: return
            val dest = File(directory, "$pageId-v${versionCounter.incrementAndGet()}.png")
            output = dest
            val size = PhotoImageIO.rotatePng(source, dest) ?: throw IllegalStateException("page $pageId cannot be turned")
            val updated = synchronized(batch) {
                batch.updatePage(pageId) {
                    it.copy(
                        rotationSteps = (it.rotationSteps + 1) % 4, outputPath = dest.path,
                        outputWidth = size.first, outputHeight = size.second, isProcessing = false,
                    )
                }
            }
            if (updated == null) dest.delete() else source.delete()
            publish()
        } catch (error: CancellationException) {
            output?.delete()
            throw error
        } catch (error: Throwable) {
            Log.w(LOG_TAG, "page $pageId could not be turned", error)
            output?.delete()
            synchronized(batch) { batch.updatePage(pageId) { it.copy(isProcessing = false) } }
            publish()
        }
    }

    /** One cloud suggestion for a photo with a single page that needs a look; every failure is silent. */
    private suspend fun suggestBox(photoId: String, assist: PhotoScanCloudAssist) {
        val (photo, page) = synchronized(batch) {
            batch.photo(photoId) to batch.pagesOf(photoId).singleOrNull()
        }
        if (photo == null || page == null || !page.needsAttention ||
            page.userQuad != null || page.aiQuad != null || page.isProcessing) return
        val q = page.uprightQuarters
        val box = try {
            PhotoImageIO.uprightJpeg(photo.file, q, PhotoScanRules.CLOUD_LONG)?.let { jpeg ->
                assist.suggest(jpeg.first, jpeg.second, jpeg.third)?.let { points ->
                    PhotoScanRules.validatedAiQuad(points, UprightTransform(photo.width, photo.height, q))
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(LOG_TAG, "Cloud suggestion unavailable")
            null
        }
        synchronized(batch) {
            // A rotation, a new crop or a split replaces this immutable page.
            if (discarded.get() || batch.pagesOf(photoId).singleOrNull() !== page) return
            batch.updatePage(page.id) {
                if (box != null) it.copy(aiQuad = box)
                else it.copy(hints = (listOf("建议无效，已保留原框") + it.hints).distinct())
            }
        }
        publish()
    }

    private fun publish() {
        if (discarded.get()) return
        pagesState.value = synchronized(batch) { batch.orderedPages() }
    }

    private fun completedJob(): Job = Job().also { it.complete() }

    companion object {
        private const val LOG_TAG = "PhotoScanSession"
        private const val ROOT = "photo-scan"

        /** The longest side of the picture [uprightPhoto] returns by default. */
        const val DISPLAY_LONG = 2048

        /** Folders of batches nobody holds any more (drafts are not kept across launches). Call it before opening a new batch. */
        fun cleanupLeftovers(context: Context, keep: PhotoScanSession? = null) {
            val root = File(context.applicationContext.cacheDir, ROOT)
            root.listFiles()?.forEach { if (keep == null || it != keep.directory) it.deleteRecursively() }
        }
    }
}
