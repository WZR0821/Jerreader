package com.jerreader.android.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * One in-process handoff between two activities. Never put a page in a
 * Bundle, a saved state or on disk. A cold launch uses the normal reader.
 */
internal class DeskTransition private constructor(
    private val owner: Activity, snapshot: Snapshot, private val paper: () -> Int,
    private val ready: () -> Boolean
) : View(owner) {
    private class Snapshot(val id: String, val image: Bitmap, val page: Rect, val at: Long, val night: Int, val entryPaper: Int)
    private val saved = DeskReturnImage(snapshot, snapshot.image.width, snapshot.image.height, snapshot.night)
    companion object {
        private var staged: Snapshot? = null

        suspend fun capture(activity: Activity, id: String, source: androidx.compose.ui.geometry.Rect, entryPaper: Int): Boolean {
            staged = null
            if (Build.VERSION.SDK_INT < 26 || !ValueAnimator.areAnimatorsEnabled() ||
                Settings.Global.getFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0f) return false
            val decor = activity.window.decorView
            if (decor.width < 1 || decor.height < 1 || activity.isFinishing || !decor.isAttachedToWindow) return false
            val page = Rect(source.left.roundToInt(), source.top.roundToInt(), source.right.roundToInt(), source.bottom.roundToInt())
            if (!page.intersect(0, 0, decor.width, decor.height) || page.width() < 2 || page.height() < 2) return false
            val night = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val image = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
            val done = CompletableDeferred<Boolean>()
            try {
                PixelCopy.request(activity.window, image, { done.complete(it == PixelCopy.SUCCESS) }, Handler(Looper.getMainLooper()))
            } catch (_: IllegalArgumentException) { return false }
            if (withTimeoutOrNull(300) { done.await() } != true || activity.isDestroyed || activity.isFinishing) return false
            val stamp = SystemClock.uptimeMillis()
            staged = Snapshot(id, image, page, stamp, night, entryPaper)
            decor.postDelayed({ if (staged?.at == stamp) staged = null }, 3000)
            return true
        }

        fun attach(owner: Activity, id: String?, paper: () -> Int, ready: () -> Boolean): DeskTransition? {
            val handoff = staged ?: return null
            if (id != handoff.id) return null
            staged = null
            if (SystemClock.uptimeMillis() - handoff.at > 3000) return null
            val frame = DeskTransition(owner, handoff, paper, ready)
            val decor = owner.window.decorView as ViewGroup
            decor.addView(frame, ViewGroup.LayoutParams(-1, -1))
            frame.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            return frame
        }
    }

    private val brush = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val frame = RectF()
    private val full = RectF()
    private val leaf = RectF()
    private val edge = Rect()
    private var fraction = 0f
    private var closing = false
    private var animator: ValueAnimator? = null
    private var completion: (() -> Unit)? = null
    private var started = 0L
    private var scheduled = false

    // A cold activity can spend the whole animation budget preparing its
    // window. Paint the exact desk first, then start on the next display tick.
    private val begin = Runnable {
        if (!closing && isAttachedToWindow && saved.value != null) {
            started = SystemClock.uptimeMillis()
            animateFrom(0f, 1f, 640L, PathInterpolator(.3f, .75f, .1f, 1f))
        }
    }

    fun discardReturnImage() {
        if (visibility == GONE && saved.value == null) return
        saved.discard()
        removeCallbacks(begin)
        removeCallbacks(reveal)
        if (!closing) {
            animator?.cancel()
            animate().cancel()
            visibility = GONE
        }
        invalidate()
    }

    private fun matches(w: Int, h: Int, config: Configuration) =
        saved.validate(w, h, config.uiMode and Configuration.UI_MODE_NIGHT_MASK)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val decor = owner.window.decorView
        if (!matches(decor.width, decor.height, newConfig)) discardReturnImage()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!matches(w, h, resources.configuration)) discardReturnImage()
    }

    override fun onDraw(canvas: Canvas) {
        val snapshot = saved.value ?: return
        if (!scheduled && !closing) {
            scheduled = true
            postOnAnimation(begin)
        }
        val p = fraction
        full.set(0f, 0f, width.toFloat(), height.toFloat())
        val from = snapshot.page
        brush.alpha = 255
        canvas.drawBitmap(snapshot.image, null, full, brush)
        frame.set(from.left * (1 - p), from.top * (1 - p),
            from.right + (width - from.right) * p, from.bottom + (height - from.bottom) * p)
        // Open and return use the same aspect-preserving path. Only the
        // bottom two paper rows can extend into a taller frame.
        val layer = canvas.save()
        canvas.clipRect(frame)
        val bottom = frame.top + deskLeafHeight(from.width(), from.height(), frame.width())
        leaf.set(frame.left, frame.top, frame.right, bottom)
        canvas.drawBitmap(snapshot.image, from, leaf, brush)
        if (bottom < frame.bottom) {
            edge.set(from.left, from.bottom - 2, from.right, from.bottom)
            leaf.set(frame.left, bottom, frame.right, frame.bottom)
            canvas.drawBitmap(snapshot.image, edge, leaf, brush)
        }
        canvas.restoreToCount(layer)
        // The reader initially has its default appearance until Room resolves
        // the book. Use the same decoded preferences as Readium from frame one.
        // Keep the source text visible until the reader or loading card appears.
        brush.color = if (closing) paper() else snapshot.entryPaper
        brush.alpha = (210f * p).roundToInt().coerceIn(0, 210)
        canvas.drawRect(frame, brush)
    }

    private val reveal = object : Runnable {
        override fun run() {
            if (closing || !isAttachedToWindow) return
            if (ready() || SystemClock.uptimeMillis() - started >= 900) {
                animate().alpha(0f).setDuration(170).withEndAction { if (!closing) visibility = GONE }.start()
            } else postOnAnimation(this)
        }
    }

    private fun animateFrom(from: Float, to: Float, ms: Long, curve: PathInterpolator) {
        animator?.removeAllUpdateListeners()
        animator?.cancel()
        animator = ValueAnimator.ofFloat(from, to).apply {
            duration = ms
            interpolator = curve
            addUpdateListener {
                fraction = it.animatedValue as Float
                invalidate()
                if (it.animatedFraction >= 1f) {
                    it.removeAllUpdateListeners()
                    if (closing) complete() else postOnAnimation(reveal)
                }
            }
            start()
        }
    }

    private fun complete(exitAnimation: Int = 0) {
        val done = completion ?: return
        completion = null
        done()
        @Suppress("DEPRECATION")
        owner.overridePendingTransition(0, exitAnimation)
    }

    fun close(sameScreen: Boolean, done: () -> Unit) {
        if (closing) return
        closing = true
        completion = done
        removeCallbacks(begin)
        removeCallbacks(reveal)
        animate().cancel()
        if (!isAttachedToWindow || !owner.hasWindowFocus()) { complete(); return }
        val decor = owner.window.decorView
        if (!sameScreen || !matches(decor.width, decor.height, resources.configuration)) {
            animator?.cancel()
            visibility = GONE
            saved.discard()
            // Fade the whole window over the real library. Fading its
            // content first exposes the bare window background on slow opens.
            complete(com.jerreader.android.R.anim.reader_return)
            return
        }
        val partial = fraction < 1f
        visibility = VISIBLE
        if (!partial) animate().alpha(1f).setDuration(95).start() else alpha = 1f
        animateFrom(fraction, 0f, if (partial) maxOf(1L, (640 * fraction / 1.35f).toLong()) else 470L,
            PathInterpolator(.4f, 0f, .15f, 1f))
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(begin)
        saved.discard()
        removeCallbacks(reveal)
        animator?.cancel()
        animate().cancel()
        super.onDetachedFromWindow()
    }
}
