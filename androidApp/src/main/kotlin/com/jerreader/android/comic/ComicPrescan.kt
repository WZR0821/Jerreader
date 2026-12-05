package com.jerreader.android.comic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 预扫 (2.2.2 §6.4): the background work on the page on screen. The page's
 * balloons are always found by geometry, cheaply, so an edge tap knows at once
 * whether it is on one and a tap reads it even with 预扫 off; with 预扫 on they
 * are also read (OCR) and marked with dashed outlines.
 *
 * Every round has a generation. Turning 预扫 off cancels the round under way
 * and clears the markers at once. What a round read is published only while
 * it is still the latest round, for the page now on screen, with 预扫 on: the
 * reader's OCR finishes the crop it is on and returns normally when
 * cancelled, so its late result must not bring markers back.
 *
 * The markers themselves stay in the session's state ([markers]/[publish]),
 * where resetting the book's corrections also clears them.
 *
 * A tap comes first (2.2.3 §4.2): while it is read, [pauseForTap] stops the
 * page's OCR round (what it read stays in the reader's cache), and as soon
 * as that reading ends, however it ends, [resumeAfterTap] reads the page
 * again at once, without the settling delay; the blocks already read come
 * straight from the cache.
 */
internal class ComicPrescan(
    private val scope: CoroutineScope,
    private val worker: Worker,
    private val isEnabled: () -> Boolean,
    private val markers: () -> Map<Int, List<ComicUnitRect>>,
    private val publish: (Map<Int, List<ComicUnitRect>>) -> Unit,
    private val settleDelayMillis: Long = SETTLE_DELAY_MILLIS
) {
    interface Worker {
        /**
         * The cheap part an edge tap needs: decoding the page, its analysis
         * and the balloon outlines. False when the page cannot be prepared.
         */
        suspend fun prepareGeometry(page: Int): Boolean

        /** Reading the page's balloons in the background (OCR). */
        suspend fun scanText(page: Int)

        /**
         * Reading the page in full for 整页翻译 (2.5.0): every balloon and
         * caption box, black ones too. The same as [scanText] unless the
         * reader does more.
         */
        suspend fun scanFullText(page: Int) = scanText(page)

        /**
         * Reading [page] in full for 整页翻译 failed: the page could not be
         * prepared, or its reading threw (2.5.0). Not called for a round that
         * was cancelled or replaced.
         */
        fun fullTextFailed(page: Int) {}

        /** The balloons to mark on [page], from what has been read there. */
        fun markerBounds(page: Int): List<ComicUnitRect>
    }

    /** The latest round; a round whose number is older publishes nothing. */
    var generation = 0
        private set

    /** The page the latest round is for. */
    var page = -1
        private set

    private var job: Job? = null

    /** The round now reading text (OCR); -1 when none is. */
    private var scanningRound = -1

    /** The tap holding the page's reading back: its token and page; null when none is. */
    private var pausedFor: Pair<Long, Int>? = null

    /**
     * The page 整页翻译 needs read in full (2.5.0), even with 预扫 off; null
     * when none is. Its rounds read every box ([Worker.scanFullText]) and
     * give way to taps as any round does.
     */
    var textRequired: Int? = null
        private set

    /** Whether a tap is holding a page's reading back. */
    val isPaused: Boolean get() = pausedFor != null

    /** The pager settled on [page]: a new round for it, after the page has had a moment to show. */
    fun pageSettled(page: Int) {
        start(page, settleDelayMillis)
    }

    /**
     * 预扫 was switched ([isEnabled] already says so). Off: the round under
     * way stops and every marker goes at once; the geometry of [currentPage]
     * is still prepared for edge taps. On: the page is read again.
     */
    fun enabledChanged(enabled: Boolean, currentPage: Int) {
        if (enabled) {
            start(currentPage, settleDelayMillis)
        } else {
            start(currentPage, 0)
            publish(emptyMap())
        }
    }

    /** Markers for [page] from what is known there now; none at all while 预扫 is off. */
    fun refresh(page: Int) {
        publish(if (isEnabled()) markers() + (page to worker.markerBounds(page)) else emptyMap())
    }

    /**
     * 整页翻译 needs [page] read in full (2.5.0): a round for it starts now,
     * whether 预扫 is on or not, unless a tap on it is being read, whose end
     * starts it ([resumeAfterTap]).
     */
    fun requireText(page: Int) {
        textRequired = page
        if (pausedFor?.second == page) return
        start(page, 0)
    }

    /** 整页翻译 no longer needs [page] read; a round under way finishes. */
    fun releaseText(page: Int) {
        if (textRequired == page) textRequired = null
    }

    /** Stops the round under way; whatever it still returns is dropped. */
    fun cancel() {
        job?.cancel()
        job = null
        generation += 1
        scanningRound = -1
        pausedFor = null
    }

    /**
     * A tap on [page] is being read (2.2.3 §4.2), as request [token]: the OCR
     * round reading that page stops (its late result publishes nothing, what
     * it read stays cached), and a round still preparing the page's geometry
     * finishes that but reads nothing. A newer tap takes the pause over.
     */
    fun pauseForTap(page: Int, token: Long) {
        pausedFor = token to page
        if (this.page == page && scanningRound == generation) {
            job?.cancel()
            job = null
            generation += 1
            scanningRound = -1
        }
    }

    /**
     * The reading of request [token] ended (read, failed or cancelled): its
     * page is read again at once. An older tap ending while a newer one reads
     * changes nothing; a page turned to meanwhile was never held back.
     */
    fun resumeAfterTap(token: Long) {
        val paused = pausedFor ?: return
        if (paused.first != token) return
        pausedFor = null
        if (page < 0 || page != paused.second) return
        start(page, 0)
    }

    /** Whether a result of [round] for [page] may still be shown. */
    fun isCurrent(round: Int, page: Int): Boolean =
        round == generation && page == this.page && (isEnabled() || textRequired == page)

    private fun start(page: Int, delayMillis: Long) {
        job?.cancel()
        val round = ++generation
        this.page = page
        job = scope.launch {
            if (delayMillis > 0) delay(delayMillis)
            val prepared = try {
                worker.prepareGeometry(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!prepared) {
                // 整页翻译 waits on this page: say so, or its progress would hang.
                if (currentCoroutineContext().isActive && round == generation && textRequired == page) {
                    worker.fullTextFailed(page)
                }
                return@launch
            }
            if (!currentCoroutineContext().isActive || !isCurrent(round, page)) return@launch
            // A tap on this page is being read: it goes first (2.2.3 §4.2).
            if (pausedFor?.second == page) return@launch
            scanningRound = round
            val full = textRequired == page
            try {
                if (full) worker.scanFullText(page) else worker.scanText(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (full && round == generation && textRequired == page) worker.fullTextFailed(page)
                return@launch
            } finally {
                if (scanningRound == round) scanningRound = -1
            }
            if (!currentCoroutineContext().isActive || !isCurrent(round, page)) return@launch
            refresh(page)
        }
    }

    companion object {
        const val SETTLE_DELAY_MILLIS = 450L

        /** What the page draws: markers only with both 预扫 and 显示标记 on, as on iOS. */
        fun markersToDraw(
            prescans: Boolean,
            showsMarkers: Boolean,
            markers: List<ComicUnitRect>?
        ): List<ComicUnitRect> = if (prescans && showsMarkers) markers.orEmpty() else emptyList()
    }
}
