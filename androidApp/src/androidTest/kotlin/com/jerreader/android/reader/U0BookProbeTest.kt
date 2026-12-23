package com.jerreader.android.reader

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.*
import android.os.*
import android.view.*
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.test.U0Movie
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Test
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

/** Instrumentation-only. One real, externally staged EPUB per run. */
@OptIn(ExperimentalReadiumApi::class)
class U0BookProbeTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val app get() = runner.targetContext.applicationContext as Application
    private val output get() = File(app.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }

    @Test fun japanese() = runBlocking<Unit> { runBook("ja") }
    @Test fun english() = runBlocking<Unit> { runBook("en") }
    @Test fun cold() = runBlocking<Unit> { runBook("large") }

    private fun screen(name: String) {
        val bitmap = checkNotNull(runner.uiAutomation.takeScreenshot())
        try { output.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }

    private class Opening : Application.ActivityLifecycleCallbacks {
        lateinit var paper: FrameLayout
        lateinit var stage: FrameLayout
        val started = CompletableDeferred<ReaderActivity>()
        val destroyed = CompletableDeferred<Unit>()
        val zoomEnded = CompletableDeferred<Unit>()
        var waiting = true
        var start = 0L
        val samples = mutableListOf("elapsedMs,scaleX,paperColor")
        override fun onActivityCreated(activity: Activity, state: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {
            if (activity !is ReaderActivity || ::paper.isInitialized) return
            start = SystemClock.elapsedRealtime()
            paper = FrameLayout(activity)
            val page = TextView(activity).apply {
                text = "「ちょっと待って！」\n\n東京駅で12分待つ。"
                setTextColor(Color.DKGRAY)
                textSize = 30f
                gravity = Gravity.CENTER
            }
            paper.setBackgroundColor(0xfffdfcf8.toInt())
            paper.addView(page, FrameLayout.LayoutParams(-1, -1))
            stage = FrameLayout(activity).apply {
                setBackgroundColor(0xffebe6d6.toInt())
                addView(paper, FrameLayout.LayoutParams(-1, -1))
            }
            activity.addContentView(stage, ViewGroup.LayoutParams(-1, -1))
            paper.scaleX = .37f
            paper.scaleY = .37f
            paper.translationX = 60 * activity.resources.displayMetrics.density
            paper.translationY = 145 * activity.resources.displayMetrics.density
            // Start on the first committed source frame, not before the
            // cold activity has a window. Keep real elapsed time throughout.
            fun zoom() {
                paper.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                    .setDuration(460).withEndAction { zoomEnded.complete(Unit) }.start()
                page.animate().alpha(0f).setDuration(460).start()
                android.animation.ValueAnimator.ofArgb(0xfffdfcf8.toInt(), 0xfff9f6eb.toInt()).apply {
                    duration = 460
                    addUpdateListener {
                        val color = it.animatedValue as Int
                        paper.setBackgroundColor(color)
                        samples.add("${SystemClock.elapsedRealtime() - start},${paper.scaleX},${Integer.toHexString(color)}")
                    }
                    start()
                }
                paper.postDelayed({
                    if (waiting && paper.isAttachedToWindow) {
                        paper.addView(ProgressBar(activity), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                    }
                }, 900)
            }
            paper.post {
                if (Build.VERSION.SDK_INT >= 29 && paper.isHardwareAccelerated) {
                    paper.viewTreeObserver.registerFrameCommitCallback { zoom() }
                    paper.invalidate()
                } else paper.postOnAnimation { zoom() }
            }
            started.complete(activity)
        }
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {
            if (activity is ReaderActivity) destroyed.complete(Unit)
        }
    }

    private suspend fun runBook(kind: String) {
        val expected = checkNotNull(InstrumentationRegistry.getArguments().getString("jerreaderRealRubyBytes")?.toLong())
        val file = File.createTempFile("u0-", ".epub", app.cacheDir)
        val opening = Opening().takeIf { kind == "large" }
        try {
            val fd = runner.uiAutomation.executeShellCommand("cat /data/local/tmp/JerreaderRealRubyBook.epub")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { input -> file.outputStream().use { input.copyTo(it) } }
            check(file.length() == expected)
            check(file.setReadOnly())
            val before = PublicationIntegrity.capture(file)
            val intent = Intent(app, ReaderActivity::class.java)
                .putExtra(ReaderActivity.EXTRA_PUBLICATION_PATH, before.path)
                .putExtra(ReaderActivity.EXTRA_EXPECTED_SHA256, before.sha256)
                .putExtra(ReaderActivity.EXTRA_EXPECTED_LAST_MODIFIED, before.lastModified)
            if (opening != null) {
                coldLaunch(intent, opening)
            } else ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                lateinit var activity: ReaderActivity
                scenario.onActivity { activity = it }
                val nav = navigator(activity)
                awaitPage(nav)
                val link = withContext(Dispatchers.Main) {
                    checkNotNull(activity.openedPublication).readingOrder[if (kind == "ja") 4 else 2]
                }
                withContext(Dispatchers.Main) { check(nav.go(link, animated = false)) }
                withTimeout(12000L) {
                    while (nav.currentLocator.value.href.toString().substringBefore('#') != link.url().toString().substringBefore('#')) delay(100)
                }
                awaitPage(nav)
                delay(450)
                val mode = withContext(Dispatchers.Main) { nav.evaluateJavascript("getComputedStyle(document.documentElement).writingMode") }
                check(mode.orEmpty().contains(if (kind == "ja") "vertical-rl" else "horizontal-tb")) { "Unexpected writing mode $mode" }
                turns(activity, nav, kind)
            }
            check(PublicationIntegrity.isUnchanged(before))
        } finally {
            if (opening != null) app.unregisterActivityLifecycleCallbacks(opening)
            file.setWritable(true)
            file.delete()
        }
    }

    private suspend fun navigator(activity: ReaderActivity): EpubNavigatorFragment = withTimeout(35000L) {
        var current: EpubNavigatorFragment? = null
        while (current == null) {
            current = withContext(Dispatchers.Main) {
                activity.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>()
                    .firstOrNull { it.view != null }
            }
            if (current == null) delay(80)
        }
        checkNotNull(current)
    }

    // The indeterminate loading indicator can keep an idle-based launch
    // waiting. Observe this activity directly, including its destruction.
    private suspend fun coldLaunch(intent: Intent, opening: Opening) {
        val trace = output.resolve("u0-cold-events.txt")
        val film = U0Movie("u0-zoom", seconds = 24)
        delay(1100)
        app.registerActivityLifecycleCallbacks(opening)
        val launch = SystemClock.elapsedRealtime()
        fun mark(label: String) { trace.appendText("${SystemClock.elapsedRealtime() - launch} $label\n") }
        mark("launch")
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val activity = withTimeout(20000L) { opening.started.await() }
        try {
            mark("started")
            val nav = navigator(activity)
            mark("navigator")
            awaitFixedImage(nav)
            val ms = SystemClock.elapsedRealtime() - opening.start
            mark("image ready")
            output.resolve("android-zoom.txt").writeText("readyMs=$ms")
            withTimeout(10000L) { opening.zoomEnded.await() }
            screen("android-zoom-ready")
            withContext(Dispatchers.Main) {
                opening.waiting = false
                opening.stage.animate().alpha(0f).setDuration(220).start()
            }
            delay(110)
            screen("android-zoom-blend")
            delay(600)
            screen("android-zoom-end")
            mark("revealed")
        } finally {
            val samples = withContext(Dispatchers.Main) {
                opening.waiting = false
                activity.finish()
                opening.samples.toList()
            }
            output.resolve("u0-zoom.csv").writeText(samples.joinToString("\n"))
            withTimeout(15000L) { opening.destroyed.await() }
            mark("destroyed")
            film.finish()
        }
    }

    // Readium 3.4's navigator.evaluateJavascript targets reflowable pages.
    // For this image-only fixed EPUB wait for the visible page's own WebView,
    // its decoded image and the WebView visual-state callback.
    private suspend fun awaitFixedImage(nav: EpubNavigatorFragment) = withTimeout(30000L) {
        while (true) {
            val ready = CompletableDeferred<Boolean>()
            withContext(Dispatchers.Main) {
                val visible = mutableListOf<Pair<WebView, Int>>()
                fun visit(view: View) {
                    val rect = Rect()
                    if (!view.isShown || !view.getGlobalVisibleRect(rect)) return
                    if (view is WebView) visible.add(view to rect.width() * rect.height())
                    else if (view is ViewGroup) repeat(view.childCount) { visit(view.getChildAt(it)) }
                }
                nav.view?.let { visit(it) }
                val page = visible.maxByOrNull { it.second }?.first
                if (page == null || page.progress < 100 || page.url.isNullOrBlank() || page.url == "about:blank") {
                    ready.complete(false)
                } else {
                    val url = page.url
                    page.evaluateJavascript(
                        "document.readyState === 'complete' && Array.from(document.images).some(i => i.complete && i.naturalWidth > 0 && i.naturalHeight > 0)"
                    ) { value ->
                        if (value != "true" || !page.isAttachedToWindow) ready.complete(false)
                        else page.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) {
                                ready.complete(page.url == url && page.isShown && page.getGlobalVisibleRect(Rect()))
                            }
                        })
                    }
                }
            }
            if (withTimeoutOrNull(1800L) { ready.await() } == true) break
            delay(120)
        }
    }

    private suspend fun awaitPage(nav: EpubNavigatorFragment) {
        withTimeout(15000L) {
            while (withContext(Dispatchers.Main) {
                runCatching {
                    nav.evaluateJavascript("""
                        (() => {
                          const ready = d => d && d.readyState === 'complete' && !!d.body &&
                            (!!d.body.innerText.trim() || [...d.images].some(i=>i.naturalWidth>0) || !!d.querySelector('svg image'));
                          return !!(ready(document) || [...document.querySelectorAll('iframe')].some(f=>ready(f.contentDocument)));
                        })()
                    """.trimIndent())
                }.getOrNull()
            } != "true") delay(120)
        }
    }

    private class Paper(
        activity: ReaderActivity,
        val shot: Bitmap,
        val rtl: Boolean,
        val firstFold: () -> Unit
    ) : View(activity) {
        var t0 = 0L
        var first = 0L
        val ready = CountDownLatch(1)
        val done = CountDownLatch(1)
        @Volatile var submitted = 0L
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fold = Path()

        override fun onDraw(canvas: Canvas) {
            if (t0 == 0L) {
                canvas.drawBitmap(shot, 0f, 0f, null)
                if (!isHardwareAccelerated || Build.VERSION.SDK_INT < 29) ready.countDown()
                return
            }
            val elapsed = System.nanoTime() - t0
            val p = (elapsed / 300000000f).coerceIn(.015f, 1f)
            if (p >= 1f) {
                done.countDown()
                return
            }
            canvas.drawBitmap(shot, (if (rtl) 1 else -1) * width * p, 0f, null)
            canvas.save()
            if (!rtl) canvas.scale(-1f, 1f, width / 2f, height / 2f)
            val x = width * p
            val w = width * .12f * kotlin.math.sin(Math.PI * p).toFloat()
            val tip = x + w
            fold.reset()
            fold.moveTo(x, 0f)
            fold.lineTo(tip, .035f * height)
            fold.cubicTo(tip - w * .42f, height * .33f, tip - w * .42f, height * .67f, tip, .965f * height)
            fold.lineTo(x, height.toFloat())
            fold.close()
            paint.shader = LinearGradient(x - w, 0f, x, 0f, Color.TRANSPARENT, 0x3d000000, Shader.TileMode.CLAMP)
            canvas.drawRect(x - w, 0f, x, height.toFloat(), paint)
            paint.shader = LinearGradient(x, 0f, tip, 0f,
                intArrayOf(0xe6ffffff.toInt(), 0xb8f7f3ed.toInt(), 0xe6ffffff.toInt(), 0x38000000), null, Shader.TileMode.CLAMP)
            canvas.drawPath(fold, paint)
            canvas.restore()
            if (first == 0L) {
                first = System.nanoTime()
                // Queue Readium work behind this draw, keeping the original time origin.
                post { firstFold() }
            }
            postInvalidateOnAnimation()
        }
    }

    private suspend fun snapshot(activity: Activity, rect: Rect): Bitmap {
        val bitmap = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
        val code = CompletableDeferred<Int>()
        withContext(Dispatchers.Main) {
            PixelCopy.request(activity.window, rect, bitmap, { code.complete(it) }, Handler(Looper.getMainLooper()))
        }
        check(withTimeout(5000L) { code.await() } == PixelCopy.SUCCESS)
        return bitmap
    }

    private suspend fun turns(activity: ReaderActivity, nav: EpubNavigatorFragment, kind: String) {
        val root = withContext(Dispatchers.Main) { activity.window.decorView as ViewGroup }
        val area = withContext(Dispatchers.Main) {
            val location = IntArray(2)
            val view = checkNotNull(nav.publicationView)
            view.getLocationInWindow(location)
            Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
        }
        val cache = ArrayDeque<Bitmap>()
        val report = mutableListOf("turn,firstDrawMs,copyMs,pssKiB")
        val commits = mutableListOf("turn,submitCallbackMs")
        val start = Debug.getPss()
        var peak = start
        try {
            repeat(20) { index ->
                val before = nav.currentLocator.value
                val request = System.nanoTime()
                val shot = snapshot(activity, area)
                val copy = System.nanoTime() - request
                cache.lastOrNull()?.let { check(!shot.sameAs(it)) { "Repeated page at $index" } }
                val overlay = withContext(Dispatchers.Main) {
                    Paper(activity, shot, kind == "ja") { activity.turnPageForTesting(true) }.also {
                        if (Build.VERSION.SDK_INT >= 29 && root.isHardwareAccelerated) {
                            val ready = it.ready
                            root.viewTreeObserver.registerFrameCommitCallback { ready.countDown() }
                        }
                        it.layout(area.left, area.top, area.right, area.bottom)
                        root.overlay.add(it)
                    }
                }
                check(overlay.ready.await(4, TimeUnit.SECONDS)) { "Paper did not become ready on turn ${index + 1}" }
                withContext(Dispatchers.Main) {
                    overlay.t0 = System.nanoTime()
                    if (Build.VERSION.SDK_INT >= 29 && root.isHardwareAccelerated) {
                        root.viewTreeObserver.registerFrameCommitCallback {
                            if (overlay.first != 0L) overlay.submitted = System.nanoTime()
                        }
                    }
                    overlay.invalidate()
                }
                if (index == 0) repeat(3) {
                    delay(55)
                    screen("android-curl-$kind-" + ((System.nanoTime() - overlay.t0) / 1000000))
                }
                check(overlay.done.await(4, TimeUnit.SECONDS))
                withContext(Dispatchers.Main) { root.overlay.remove(overlay) }
                check(overlay.first > overlay.t0) { "No moving frame for page $index" }
                withTimeout(8500L) { while (nav.currentLocator.value == before) delay(100) }
                awaitPage(nav)
                delay(280)
                if (cache.size == 2) cache.removeFirst().recycle()
                cache.addLast(shot)
                val memory = Debug.getPss()
                peak = maxOf(peak, memory)
                val submitted = overlay.submitted.takeIf { it > 0 }?.let { (it - overlay.t0) / 1e6 }
                commits += "${index + 1},${submitted ?: ""}"
                report += "${index+1},${(overlay.first - overlay.t0) / 1e6},${copy / 1e6},$memory"
            }
        } finally {
            cache.forEach { it.recycle() }
            cache.clear()
            delay(2000)
            report += "before=$start peak=$peak after=${Debug.getPss()}"
            output.resolve("u0-submit-$kind.csv").writeText(commits.joinToString("\n"))
            output.resolve("u0-curl-$kind.csv").writeText(report.joinToString("\n"))
        }
    }
}
