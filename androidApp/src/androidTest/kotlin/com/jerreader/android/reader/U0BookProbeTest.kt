package com.jerreader.android.reader

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.*
import android.os.*
import android.view.*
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
            activity.addContentView(paper, ViewGroup.LayoutParams(-1, -1))
            paper.scaleX = .37f
            paper.scaleY = .37f
            paper.translationX = 60 * activity.resources.displayMetrics.density
            paper.translationY = 145 * activity.resources.displayMetrics.density
            paper.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f).setDuration(460).start()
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
                if (paper.isAttachedToWindow) paper.addView(ProgressBar(activity), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            }, 900)
        }
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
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
            val film = if (opening != null) U0Movie("u0-zoom", seconds = 24) else null
            if (opening != null) {
                delay(1100)
                app.registerActivityLifecycleCallbacks(opening)
            }
            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                lateinit var activity: ReaderActivity
                scenario.onActivity { activity = it }
                val nav = withTimeout(35000L) {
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
                awaitPage(nav)
                if (opening != null) {
                    val ms = SystemClock.elapsedRealtime() - opening.start
                    output.resolve("android-zoom.txt").writeText("readyMs=$ms")
                    delay((460 - ms).coerceAtLeast(0))
                    withContext(Dispatchers.Main) {
                        output.resolve("u0-zoom.csv").writeText(opening.samples.joinToString("\n"))
                    }
                    screen("android-zoom-ready")
                    withContext(Dispatchers.Main) { opening.paper.animate().alpha(0f).setDuration(220).start() }
                    delay(110)
                    screen("android-zoom-blend")
                    delay(600)
                    screen("android-zoom-end")
                    film?.finish()
                } else {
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
            }
            check(PublicationIntegrity.isUnchanged(before))
        } finally {
            if (opening != null) app.unregisterActivityLifecycleCallbacks(opening)
            file.setWritable(true)
            file.delete()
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
