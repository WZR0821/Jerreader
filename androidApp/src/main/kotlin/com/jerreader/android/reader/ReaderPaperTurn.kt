package com.jerreader.android.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.webkit.WebView
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 仿真翻页 for a paged book (3.0.0 SPEC 9.5, A.5). The numbers are the same as
 * iOS's `ReaderPaperTurnPolicy`; distances here are in dp.
 */
internal object ReaderPaperTurnPolicy {
    enum class Mode { OFF, INSTANT, CURL }

    /** Touches that start this close to a side belong to the system's back. */
    const val SYSTEM_EDGE = 20f
    const val STIFFNESS = 62f
    const val DAMPING = 15.5f
    const val GAIN = 1.5f
    const val FORWARD_SHARE = 0.16f
    const val BACKWARD_SHARE = 0.18f
    const val FLING_VELOCITY = 650f
    const val FLING_TRAVEL = 18f

    fun share(travel: Float, width: Float): Float =
        if (width <= 1f) 0f else (travel * GAIN / width).coerceIn(0f, 1f)

    /** [travel] and [velocity] count towards the turn. */
    fun commits(travel: Float, velocity: Float, width: Float, forward: Boolean): Boolean = when {
        velocity <= -FLING_VELOCITY -> false
        velocity >= FLING_VELOCITY && travel >= FLING_TRAVEL -> true
        else -> share(travel, width) >= if (forward) FORWARD_SHARE else BACKWARD_SHARE
    }
}

/**
 * Turns the pages of a paged book as sheets of paper. The picture of the
 * resting page is taken beforehand; when a finger moves the page below jumps
 * at once and the picture curls off it. The way back uses the picture kept from
 * the way there. Whatever has no picture ready is left to the ordinary turn.
 */
internal class ReaderPaperTurn(
    private val scope: CoroutineScope,
    private val sheet: ReaderPaperView,
    private val host: Host
) {
    enum class Reach { NONE, PAGE, CHAPTER }

    /** What lies one page back and one page on, and which page of its chapter a vertical page is. */
    data class Around(val back: Reach, val on: Reach, val page: Int = 0)

    interface Host {
        val mode: ReaderPaperTurnPolicy.Mode
        /** A selection, its handles or a window: the paper stays put. */
        val blocked: Boolean
        /** Nothing but the page itself is drawn where the page is. */
        val showsPlainPage: Boolean
        val rightToLeft: Boolean
        val paperColor: Int
        fun web(): WebView?
        suspend fun picture(web: WebView): Bitmap?
        /** Null when the page cannot say. */
        suspend fun reach(web: WebView): Around?
        /** One page on or back, without animation. */
        fun jump(forward: Boolean, chapter: Boolean)
        /** Back to exactly the page left by a jump inside the same chapter. */
        fun back(to: Place, page: Int)
        /** Returns once the page jumped to has been drawn. */
        suspend fun drawn()
        /** The page under the paper is the one that stays. */
        fun decided()
    }

    data class Place(val url: String?, val x: Int, val width: Int, val height: Int) {
        fun matches(other: Place?): Boolean = other != null && url == other.url && abs(x - other.x) <= 1 &&
            width == other.width && height == other.height
    }

    class Shot(
        val bitmap: Bitmap,
        val left: Float,
        val top: Float,
        val place: Place,
        val around: Around
    ) {
        /** The page this one was turned over to. */
        var following: Place? = null
    }

    private class Turn(val forward: Boolean, val chapter: Boolean, val shot: Shot, val origin: Place) {
        var committed: Boolean? = null
    }

    private sealed interface Plan {
        data object Ignore : Plan
        data class Instant(val forward: Boolean) : Plan
        data class Curl(val forward: Boolean, val chapter: Boolean, val shot: Shot) : Plan
    }

    private val density = sheet.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(sheet.context).scaledTouchSlop

    /** The page on screen, and the last two pages before it. Three pictures at most. */
    private var current: Shot? = null
    private val trail = ArrayDeque<Shot>()
    private val pictures = mutableListOf<Shot>()
    private var turn: Turn? = null
    private var decision: CompletableDeferred<Unit>? = null
    private var capture: Job? = null
    private var jobs: Job? = null
    private var pending = 0

    private var plan: Plan = Plan.Ignore
    private var owner = false
    private var moving = false
    private var watching = false
    private var downX = 0f
    private var downY = 0f
    private var startX = 0f
    private var tracker: VelocityTracker? = null

    /** A finger holds a page it has not turned yet: its position is not the reader's. */
    val undecided: Boolean get() = decision != null

    /** The page on screen has its picture. */
    val pictured: Boolean get() = current?.place?.matches(here()) == true

    suspend fun awaitDecision() {
        decision?.await()
    }

    // MARK: Pictures

    /** The page may have come to rest: take its picture once it has. */
    fun pageSettled(after: Long = 300L) {
        capture?.cancel()
        capture = null
        if (host.mode != ReaderPaperTurnPolicy.Mode.CURL) return
        capture = scope.launch {
            delay(after)
            // A page still being laid out or a finger on it: look again soon, so
            // the picture is there by the next turn.
            repeat(48) {
                if (takePicture()) return@launch
                delay(250L)
            }
        }
    }

    /** The pages look different now (type, paper, highlights, size). */
    fun forget() {
        drop()
        pageSettled(after = 700L)
    }

    /** Lets every picture go. */
    fun drop() {
        capture?.cancel()
        capture = null
        turn?.let { falling ->
            turn = null
            sheet.clear()
            if (decision == null) return@let
            enqueue {
                if (falling.committed != true) putBack(falling)
                decide()
            }
        }
        current = null
        trail.clear()
        sweep()
    }

    private fun decide() {
        val waiting = decision ?: return
        decision = null
        waiting.complete(Unit)
        host.decided()
    }

    private fun sweep() {
        val iterator = pictures.iterator()
        while (iterator.hasNext()) {
            val shot = iterator.next()
            if (shot === current || shot === turn?.shot || shot in trail || sheet.uses(shot)) continue
            iterator.remove()
            shot.bitmap.recycle()
        }
    }

    private val resting: Boolean get() = turn == null && !moving && !host.blocked && host.showsPlainPage

    /** The picture is a copy of the window: let the last sheet leave it first. */
    private suspend fun sheetGone() {
        repeat(3) {
            val frame = CompletableDeferred<Unit>()
            sheet.postOnAnimation { frame.complete(Unit) }
            frame.await()
        }
    }

    /** True when there is nothing more to try. */
    private suspend fun takePicture(): Boolean {
        if (host.mode != ReaderPaperTurnPolicy.Mode.CURL) return true
        if (!resting) return false
        val web = host.web() ?: return false
        val place = placeOf(web) ?: return false
        if (current?.place?.matches(place) == true) return true
        val around = host.reach(web) ?: return false
        sheetGone()
        if (!resting) return false
        val webAt = IntArray(2).also(web::getLocationInWindow)
        val sheetAt = IntArray(2).also(sheet::getLocationInWindow)
        val bitmap = host.picture(web) ?: return false
        if (host.mode != ReaderPaperTurnPolicy.Mode.CURL || !resting || !place.matches(here())) {
            bitmap.recycle()
            return false
        }
        val shot = Shot(
            bitmap, (webAt[0] - sheetAt[0]).toFloat(), (webAt[1] - sheetAt[1]).toFloat(), place, around
        )
        bitmap.prepareToDraw()
        pictures += shot
        current = shot
        sweep()
        return true
    }

    private fun placeOf(web: WebView): Place? =
        if (web.width <= 1 || web.height <= 1) null else Place(web.url, web.scrollX, web.width, web.height)

    private fun here(): Place? = host.web()?.let(::placeOf)

    /** Waits for the page to have moved; a slow page takes its time. */
    private suspend fun until(limit: Long, done: () -> Boolean) {
        withTimeoutOrNull(limit) { while (!done()) delay(16L) }
    }

    /** The finger let the page fall back: the book returns to the page it was on. */
    private suspend fun putBack(falling: Turn) {
        repeat(3) {
            val at = here() ?: return
            val origin = falling.origin
            // Turned to landscape meanwhile: the old place means nothing any more.
            if (origin.matches(at) || at.url != origin.url || at.width != origin.width || at.height != origin.height) return
            host.back(falling.origin, falling.shot.around.page)
            until(800L) { falling.origin.matches(here()) }
        }
    }

    private fun curl(forward: Boolean): Plan.Curl? {
        val at = here() ?: return null
        val shown = current?.takeIf { it.place.matches(at) } ?: return null
        val reach = if (forward) shown.around.on else shown.around.back
        if (reach == Reach.NONE) return null
        if (forward) return Plan.Curl(true, reach == Reach.CHAPTER, shown)
        val last = trail.lastOrNull()?.takeIf { it.following?.matches(at) == true } ?: return null
        return Plan.Curl(false, reach == Reach.CHAPTER, last)
    }

    // MARK: Turning

    /** A tap or a button. False leaves it to the ordinary turn, which has no animation here. */
    fun turnPage(forward: Boolean): Boolean {
        if (host.mode != ReaderPaperTurnPolicy.Mode.CURL) return false
        if (!finishEarly()) return true
        val next = curl(forward) ?: return false
        begin(next)
        settle(commit = true, velocity = 0f)
        return true
    }

    /** Clears a sheet that is still falling and photographs the page under it. False while the page below moves. */
    private fun finishEarly(): Boolean {
        val falling = turn ?: return true
        if (falling.committed != true || pending > 0) return false
        close(falling)
        return true
    }

    private fun begin(next: Plan.Curl) {
        val origin = here() ?: return
        capture?.cancel()
        val started = Turn(next.forward, next.chapter, next.shot, origin)
        turn = started
        sheet.show(next.shot, host.paperColor, host.rightToLeft, if (next.forward) 0f else 1f)
        if (!next.forward) return
        // Plain paper until the next page has been drawn. A new chapter is only
        // opened once the turn is decided: there is no exact way back.
        sheet.cover(null)
        if (next.chapter) return
        decision = CompletableDeferred()
        enqueue {
            host.jump(forward = true, chapter = false)
            // Until it has left there is nothing to go back from either.
            until(2_500L) { !origin.matches(here()) }
            host.drawn()
            if (turn === started) sheet.uncover()
        }
    }

    /** [velocity] in turned shares a second. */
    private fun settle(commit: Boolean, velocity: Float) {
        val falling = turn?.takeIf { it.committed == null } ?: return
        falling.committed = commit
        if (commit && falling.forward) {
            trail.addLast(falling.shot)
            if (trail.size > 2) trail.removeFirst()
            current = null
            sweep()
            if (falling.chapter) {
                enqueue {
                    host.jump(forward = true, chapter = true)
                    host.drawn()
                    if (turn === falling) sheet.uncover()
                }
            } else {
                decide()
            }
            enqueue {
                val at = here() ?: return@enqueue
                val last = trail.lastOrNull() ?: return@enqueue
                if (last !== falling.shot || at.matches(falling.origin)) return@enqueue
                last.following = at
            }
        } else if (commit) {
            // The page left keeps showing from its picture while the book goes
            // back underneath.
            sheet.cover(current)
            current = null
            enqueue {
                host.jump(forward = false, chapter = falling.chapter)
                until(if (falling.chapter) 0L else 2_500L) { falling.shot.place.matches(here()) }
                host.drawn()
                if (falling.shot.place.matches(here()) && trail.lastOrNull() === falling.shot) {
                    trail.removeLast()
                    current = falling.shot
                }
            }
        }
        sheet.settle(if (falling.forward == commit) 1f else 0f, velocity) { landed(falling) }
    }

    private fun landed(falling: Turn) {
        if (turn !== falling) return
        enqueue {
            if (falling.forward && falling.committed == false && !falling.chapter) {
                if (!falling.origin.matches(here())) {
                    putBack(falling)
                    host.drawn()
                }
                if (turn === falling) decide()
            }
            close(falling)
        }
    }

    private fun close(falling: Turn) {
        if (turn !== falling) return
        turn = null
        sheet.clear()
        sweep()
        pageSettled(after = 0L)
    }

    /** The book's moves run one after another, whatever the finger does. */
    private fun enqueue(work: suspend () -> Unit) {
        val before = jobs
        pending++
        jobs = scope.launch {
            try {
                before?.join()
                work()
            } finally {
                pending--
            }
        }
    }

    // MARK: Finger

    /**
     * Sees every touch before the page does. True once the paper has it;
     * [cancelPage] then takes the touch away from the page.
     */
    fun touch(e: MotionEvent, cancelPage: () -> Unit): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            endTracking()
            owner = false
            moving = false
            watching = host.mode != ReaderPaperTurnPolicy.Mode.OFF
            if (watching) {
                downX = e.x
                downY = e.y
                tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                // The rest of a falling sheet is skipped, so the page under it
                // has its picture by the time this finger moves. A page that
                // changed without a word gets one as well.
                if (finishEarly() && capture?.isActive != true) pageSettled()
            }
            return false
        }
        tracker?.addMovement(e)
        if (abs(e.x - downX) > slop || abs(e.y - downY) > slop) moving = true
        val ends = e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL
        if (owner) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> drag(e.x)
                MotionEvent.ACTION_UP -> release(e.x, cancelled = false)
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> release(e.x, cancelled = true)
            }
        } else if (watching) {
            claim(e, cancelPage)
        }
        val taken = owner
        if (ends) {
            endTracking()
            owner = false
            moving = false
            watching = false
        }
        return taken
    }

    private fun claim(e: MotionEvent, cancelPage: () -> Unit) {
        val dx = e.x - downX
        val dy = e.y - downY
        if (e.actionMasked != MotionEvent.ACTION_MOVE || e.pointerCount != 1 ||
            e.eventTime - e.downTime >= ViewConfiguration.getLongPressTimeout() ||
            abs(dy) > slop && abs(dy) >= abs(dx) || host.blocked) {
            watching = false
            return
        }
        if (abs(dx) <= slop || abs(dx) < abs(dy) * 1.25f) return
        val edge = ReaderPaperTurnPolicy.SYSTEM_EDGE * density
        val forward = (dx > 0) == host.rightToLeft
        plan = when {
            downX < edge || downX > sheet.width - edge -> Plan.Ignore
            host.mode == ReaderPaperTurnPolicy.Mode.INSTANT -> Plan.Instant(forward)
            !finishEarly() -> Plan.Ignore
            else -> curl(forward) ?: run {
                watching = false
                return
            }
        }
        owner = true
        startX = e.x
        cancelPage()
        (plan as? Plan.Curl)?.let(::begin)
    }

    private fun towards(forward: Boolean): Float = if (forward == host.rightToLeft) 1f else -1f

    private fun drag(x: Float) {
        val curl = plan as? Plan.Curl ?: return
        if (turn?.committed != null) return
        val share = ReaderPaperTurnPolicy.share(
            (x - startX) * towards(curl.forward) / density, sheet.width / density
        )
        sheet.progress = if (curl.forward) share else 1f - share
    }

    private fun release(x: Float, cancelled: Boolean) {
        val released = plan
        plan = Plan.Ignore
        val forward = when (released) {
            Plan.Ignore -> return
            is Plan.Instant -> released.forward
            is Plan.Curl -> released.forward
        }
        tracker?.computeCurrentVelocity(1000)
        val velocity = (tracker?.xVelocity ?: 0f) * towards(forward) / density
        val width = sheet.width / density
        val commit = !cancelled && ReaderPaperTurnPolicy.commits(
            (x - startX) * towards(forward) / density, velocity, width, forward
        )
        if (released is Plan.Instant) {
            if (commit) host.jump(forward, chapter = false)
        } else {
            val shares = velocity * ReaderPaperTurnPolicy.GAIN / width.coerceAtLeast(1f)
            settle(commit, if (forward) shares else -shares)
        }
    }

    private fun endTracking() {
        tracker?.recycle()
        tracker = null
    }
}

/**
 * One sheet curling about an upright fold. [progress] is 0 lying flat and 1
 * turned away. Shadows are gradients, never live ones.
 */
internal class ReaderPaperView(context: Context) : View(context) {
    private var shot: ReaderPaperTurn.Shot? = null
    private var under: ReaderPaperTurn.Shot? = null
    private var covered = false
    private var paper = Color.WHITE
    private var rightToLeft = false
    private var velocity = 0f
    private var target = 0f
    private var clock = 0L
    private var landed: (() -> Unit)? = null

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint()
    private val placing = Matrix()
    private val shadow = LinearGradient(0f, 0f, 1f, 0f, 0x42000000, 0, Shader.TileMode.CLAMP)
    private var gloss = glossFor(Color.WHITE)

    var progress = 0f
        set(value) {
            field = value
            invalidate()
        }

    init {
        // Laid out from the start, so a page's place on it can be measured.
        visibility = INVISIBLE
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show(page: ReaderPaperTurn.Shot, paperColor: Int, rtl: Boolean, from: Float) {
        shot = page
        under = null
        covered = false
        if (paper != paperColor) gloss = glossFor(paperColor)
        paper = paperColor
        rightToLeft = rtl
        landed = null
        progress = from
        visibility = VISIBLE
    }

    /** Hides the book below: a kept page, or plain paper. */
    fun cover(page: ReaderPaperTurn.Shot?) {
        under = page
        covered = true
        invalidate()
    }

    fun uncover() {
        under = null
        covered = false
        invalidate()
    }

    fun clear() {
        shot = null
        under = null
        covered = false
        landed = null
        visibility = INVISIBLE
    }

    fun uses(page: ReaderPaperTurn.Shot): Boolean = page === shot || page === under

    fun settle(to: Float, speed: Float, onLanded: () -> Unit) {
        target = to
        velocity = speed
        clock = System.nanoTime()
        landed = onLanded
        invalidate()
    }

    private fun step() {
        val done = landed ?: return
        val now = System.nanoTime()
        var left = ((now - clock) / 1e9f).coerceIn(0f, 0.05f)
        clock = now
        var value = progress
        while (left > 0f) {
            val slice = minOf(left, 1f / 240f)
            left -= slice
            velocity += (-ReaderPaperTurnPolicy.STIFFNESS * (value - target) -
                ReaderPaperTurnPolicy.DAMPING * velocity) * slice
            value += velocity * slice
        }
        val arrived = abs(value - target) * width < resources.displayMetrics.density ||
            if (target > 0.5f) value >= 1f else value <= 0f
        progress = if (arrived) target else value
        if (arrived) {
            landed = null
            post(done)
        } else {
            postInvalidateOnAnimation()
        }
    }

    private fun draw(canvas: Canvas, page: ReaderPaperTurn.Shot, alpha: Int) {
        if (page.bitmap.isRecycled) return
        paint.alpha = alpha
        canvas.drawBitmap(page.bitmap, page.left, page.top, paint)
    }

    /** Fills [across] pixels from [x], counted from the spine, with [shader] running away from the spine. */
    private fun fill(canvas: Canvas, shader: Shader, x: Float, across: Float, alpha: Float, reversed: Boolean = false) {
        if (across < 0.5f || alpha <= 0f) return
        val start = if (rightToLeft) width - x - across else x
        // The gradient's own start is on the right when it runs leftwards.
        if (rightToLeft != reversed) {
            placing.setScale(-across, 1f)
            placing.postTranslate(start + across, 0f)
        } else {
            placing.setScale(across, 1f)
            placing.postTranslate(start, 0f)
        }
        shader.setLocalMatrix(placing)
        shade.shader = shader
        shade.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        canvas.drawRect(start, 0f, start + across, height.toFloat(), shade)
    }

    override fun onDraw(canvas: Canvas) {
        val page = shot ?: return
        step()
        val turned = progress.coerceIn(0f, 1f)
        val fold = width * (1f - turned)
        val roll = width * minOf(turned, ROLL)
        val high = height.toFloat()
        if (covered) {
            canvas.drawColor(paper)
            under?.let { draw(canvas, it, 255) }
        }
        val flat = if (rightToLeft) width - fold else 0f
        canvas.save()
        canvas.clipRect(flat, 0f, flat + fold, high)
        canvas.drawColor(paper)
        draw(canvas, page, 255)
        canvas.restore()

        val depth = minOf(1f, turned * 10f, (1f - turned) * 6f)
        fill(canvas, shadow, fold, width * 0.09f, depth)
        fill(canvas, shadow, fold - roll - width * 0.05f, width * 0.05f, depth * 0.7f, reversed = true)
        if (roll < 0.5f) return
        val curl = if (rightToLeft) width - fold else fold - roll
        canvas.save()
        canvas.clipRect(curl, 0f, curl + roll, high)
        canvas.drawColor(paper)
        // The print shows through faintly, mirrored about the fold.
        canvas.scale(-1f, 1f, if (rightToLeft) width - fold else fold, 0f)
        draw(canvas, page, 36)
        canvas.restore()
        fill(canvas, gloss, fold - roll, roll, 1f)
    }

    private companion object {
        const val ROLL = 0.28f

        fun glossFor(paper: Int): LinearGradient {
            val light = (Color.red(paper) * 0.299f + Color.green(paper) * 0.587f + Color.blue(paper) * 0.114f) / 255f
            val shine = if (light < 0.4f) 0x1affffff else 0x73ffffff
            return LinearGradient(
                0f, 0f, 1f, 0f, intArrayOf(0x1f000000, shine, 0x00ffffff, 0x3d000000),
                floatArrayOf(0f, 0.3f, 0.62f, 1f), Shader.TileMode.CLAMP
            )
        }
    }
}
