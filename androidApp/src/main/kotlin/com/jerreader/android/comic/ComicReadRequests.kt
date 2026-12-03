package com.jerreader.android.comic

/**
 * The comic reader's reading requests (2.2.3 §4.3): every tap, dragged box,
 * long-press selection (and each drag of its handles) and 手输 is one, numbered in order and tied to its book and page. Only the
 * latest request, still on the page it was made on, may show anything: its
 * result, its 正在识字… and its located lines. Turning the page, tapping a
 * second balloon, closing the card or leaving drops the request under way,
 * so a reading that comes back late opens no card, keeps no 改字 dialog from
 * its text and clears nothing a newer request put on screen. A translation
 * goes on after its text has come out (the card's own id guards it).
 *
 * Plain Kotlin, so the rules are tested without a device.
 */
internal class ComicReadRequests(
    val bookId: String,
    private val clock: () -> Long = { System.nanoTime() }
) {
    enum class Kind { TAP, BOX, SELECTION, MANUAL }

    data class Request(
        val serial: Long,
        val bookId: String,
        val page: Int,
        val kind: Kind,
        /** When the finger touched, [System.nanoTime] (what the tap's timings count from). */
        val touchedAtNanos: Long
    )

    /** The request under way; null once it has ended or was dropped. */
    var current: Request? = null
        private set

    private var lastSerial = 0L

    /** A new request on [page]; the one under way, if any, no longer counts. */
    fun begin(page: Int, kind: Kind, touchedAtNanos: Long = clock()): Request {
        val request = Request(++lastSerial, bookId, page, kind, touchedAtNanos)
        current = request
        return request
    }

    /** Whether [request] is the latest, for this book, on [page] (the page on screen now). */
    fun isCurrent(request: Request, page: Int): Boolean =
        current?.serial == request.serial && request.bookId == bookId && request.page == page

    /** Drops the request under way, which then shows nothing more; returns it. */
    fun invalidate(): Request? {
        val dropped = current
        current = null
        return dropped
    }

    /** [request] came to its end; false (and nothing changes) when it was no longer the latest. */
    fun finish(request: Request): Boolean {
        if (current?.serial != request.serial) return false
        current = null
        return true
    }

    companion object {
        /**
         * What a piece of the screen owned by one request (its 正在识字… or its
         * located lines, by [shown] serial) becomes when [request] ends: gone
         * when it was this request's, untouched when a newer one put it there.
         */
        fun clearing(shown: Long?, request: Request): Long? = if (shown == request.serial) null else shown
    }
}

/**
 * When each step of one tap came (2.2.3 §4.1), in milliseconds after the
 * finger touched, for `adb logcat -s JerreaderComicTap`. The line names the
 * request, page, whether the page and the block were already known and
 * whether 预扫 was on; it never carries what was read.
 */
internal class ComicTapTrace(
    val serial: Long,
    /** Zero-based; the line says the page as the footer does, from 1. */
    val page: Int,
    val kind: ComicReadRequests.Kind,
    val touchedAtNanos: Long,
    val prescanOn: Boolean,
    private val clock: () -> Long = { System.nanoTime() }
) {
    enum class Stage(val key: String) {
        BITMAP("bitmap"),
        /** The window around the finger read before the page was analysed (§4.2). */
        QUICK("quickRead"),
        ANALYSIS("analysis"),
        LOCATED("geometry"),
        OCR_START("ocrStart"),
        OCR_END("ocrEnd"),
        EDITABLE("editable")
    }

    private val marks = linkedMapOf<Stage, Long>()

    /** Whether the page's analysis was there before this tap. */
    var pageCached: Boolean? = null

    /** Whether the block under the tap had been read before (the reader's cache). */
    var blockCached: Boolean? = null

    /** Whether geometry found a block there before reading. */
    var located: Boolean? = null

    /** The window read before the page was analysed: found it (true), not conclusive (false), not tried (null). */
    var quickRead: Boolean? = null

    /** Whether the line has been written, so a request is logged once. */
    var logged = false

    /** Milliseconds from the touch to now. */
    fun elapsedMillis(now: Long = clock()): Long = (now - touchedAtNanos) / 1_000_000

    /** Records [stage] now (the first time only) and returns its milliseconds. */
    fun mark(stage: Stage, now: Long = clock()): Long = marks.getOrPut(stage) { elapsedMillis(now) }

    fun millis(stage: Stage): Long? = marks[stage]

    /** The log line, ending with how the request ended (found, nothing, cancelled…). */
    fun line(outcome: String): String = buildString {
        append("serial=").append(serial)
        append(" kind=").append(kind.name.lowercase())
        append(" page=").append(page + 1)
        append(" prescan=").append(if (prescanOn) "on" else "off")
        append(" pageCached=").append(pageCached.text())
        append(" blockCached=").append(blockCached.text())
        append(" located=").append(located.text())
        append(" quick=").append(
            when (quickRead) {
                true -> "hit"
                false -> "miss"
                null -> "skipped"
            }
        )
        append(" outcome=").append(outcome)
        append(" touch=0")
        for ((stage, ms) in marks) append(' ').append(stage.key).append('=').append(ms)
    }

    /** The separate line once the card's translation (or dictionary entry) is in. */
    fun translationLine(source: String, cardShownMillis: Long?, now: Long = clock()): String = buildString {
        append("serial=").append(serial)
        append(" page=").append(page + 1)
        append(" translation=").append(source)
        append(" translated=").append(elapsedMillis(now))
        if (cardShownMillis != null) append(" sinceEditable=").append(elapsedMillis(now) - cardShownMillis)
    }

    private fun Boolean?.text(): String = when (this) {
        true -> "yes"
        false -> "no"
        null -> "unknown"
    }

    companion object {
        const val TAG = "JerreaderComicTap"
    }
}
