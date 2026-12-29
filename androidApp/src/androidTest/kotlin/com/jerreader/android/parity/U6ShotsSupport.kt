package com.jerreader.android.parity

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.documentfile.provider.DocumentFile
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.jerreader.android.AppGraph
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.MainActivity
import com.jerreader.android.backup.BackupDirectoryStore
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.settings.AppThemeChoice
import com.jerreader.android.test.AccessibilityDriver
import com.jerreader.android.translation.AIAPIStyle
import com.jerreader.android.translation.AIModelEntry
import com.jerreader.android.translation.AIProviderEntry
import com.jerreader.android.translation.AIProviderKind
import com.jerreader.android.translation.AIProviderSettings
import com.jerreader.android.usage.AIUsageRecording
import com.jerreader.shared.ui.JerreaderAppearanceMode
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before

private const val PREFIX = "u6_"

/**
 * An [Application] whose preferences and files are the test's own (`u6_…` and `…/u6`), so an [AppGraph] built on it
 * cannot read or change what the installed app keeps.
 */
internal class U6Application(private val real: Context) : Application() {
    init { attachBaseContext(real) }

    override fun getApplicationContext(): Context = this
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        real.getSharedPreferences(PREFIX + name, mode)
    override fun deleteSharedPreferences(name: String): Boolean = real.deleteSharedPreferences(PREFIX + name)
    override fun getFilesDir(): File = File(real.filesDir, "u6").apply { mkdirs() }
    override fun getCacheDir(): File = File(real.cacheDir, "u6").apply { mkdirs() }
    override fun getNoBackupFilesDir(): File = File(real.noBackupFilesDir, "u6").apply { mkdirs() }

    /** Empties the test's preferences and folders, nothing else. */
    fun wipe() {
        File(real.applicationInfo.dataDir, "shared_prefs").list().orEmpty()
            .filter { it.startsWith(PREFIX) && it.endsWith(".xml") }
            .forEach { real.deleteSharedPreferences(it.removeSuffix(".xml")) }
        listOf(filesDir, cacheDir, noBackupFilesDir).forEach { directory ->
            directory.walkBottomUp().forEach { it.setWritable(true); if (it != directory) it.delete() }
        }
    }
}

/** The seed's backup folder without a system folder grant. */
private class U6BackupDirectory(context: Context, private val directory: File) : BackupDirectoryStore(context) {
    override fun directory(): DocumentFile? = folder.value?.let { DocumentFile.fromFile(directory) }
}

/**
 * 3.0.0 U6 page-by-page screenshots, the base every area's test class extends. iOS's twin is
 * JerreaderUITests/U6ShotsSupport.swift; how to add a page is written in out/shots/样板说明.md.
 *
 * [launch] builds an [AppGraph] on an in-memory database and [U6Application], writes the seed, puts it in place of the
 * app's own graph and opens the real [MainActivity]. A step that cannot find its control records a miss, the frame is
 * skipped and the walk goes on; the misses fail the test at the end. Frames go to `learning-ui/`.
 */
abstract class U6ShotsCase {
    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation
    private val driver by lazy { AccessibilityDriver(instrumentation, "u6-shots") }
    private val app get() = instrumentation.targetContext.applicationContext as JerreaderApplication
    private val output get() = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }

    private val graphField = JerreaderApplication::class.java.getDeclaredField("graph\$delegate").apply { isAccessible = true }
    private var originalGraph: Any? = null
    private lateinit var realGraph: AppGraph
    private lateinit var locale: Locale
    private lateinit var zone: TimeZone

    protected lateinit var graph: AppGraph
    protected var scenario: ActivityScenario<MainActivity>? = null
        private set
    private val misses = mutableListOf<String>()
    private var taken = 0
    private val retake by lazy {
        androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("jerreaderU6Retake") == "true"
    }

    protected val selectedFrames by lazy {
        InstrumentationRegistry.getArguments().getString("jerreaderU6RetakeFrames")?.split(',')?.toSet().orEmpty()
    }

    // The delta pass shares the ordinary offline interactions. Avoid writing
    // an unrelated frame, including transient frames captured outside shot().
    protected fun requested(id: String, name: String, state: String): Boolean {
        if (!retake) return true
        if (selectedFrames.isNotEmpty() && "$id-${name}__$state${if (dark) "-dark" else ""}" !in selectedFrames) return false
        return when (id) {
            "G06" -> state == "service-menu" || state.startsWith("scroll-")
            "G07" -> state in setOf("cap-menu", "model-menu", "reminder")
            "G10", "G12" -> true
            "G16" -> state == "default"
            "H09" -> state == "default"
            "H10", "H10a", "H10b" -> true
            "H03", "H04", "H05", "H06", "H07", "H08", "H11", "H18", "H19", "H20", "H21" -> true
            "S02", "S03", "S08" -> true
            "S06" -> dark
            "S10" -> dark || state == "menu"
            "L04", "L06", "L09" -> true
            "N00" -> state.startsWith("sentences") || state == "words" || state == "grammar"
            "N01" -> state == "filtered"
            "N02" -> state.startsWith("swipe-")
            "N05", "N08", "N10", "N12", "Q01", "Q07", "Q09", "Q10", "Q11", "Q12", "T01", "T02" -> true
            "D00", "D02", "D05", "D06", "D16", "D18", "D19", "D20", "D21", "D24", "D28", "D33", "D41" -> true
            "L12", "L13", "D11", "D26", "D27" -> selectedFrames.isNotEmpty()
            "D08" -> state == "return"
            "D12", "D13", "D15" -> true
            "D25" -> state == "detail" || (state == "card" && selectedFrames.isNotEmpty())
            "D31" -> state == "unknown"
            "D43", "D44", "D45", "D53" -> true
            "D50" -> state == "outside-menu"
            "D51" -> state.startsWith("scroll-")
            "D52" -> name == "settings-learning"
            "D55" -> state == "default"
            "M01" -> state == "missing-key"
            "M02", "M03", "M04", "M06", "M07", "M10", "M11", "M12", "M13" -> true
            "M05" -> state == "added"
            "M08" -> state == "failed"
            else -> false
        }
    }

    /** Set by [eachAppearance]; frames of the dark pass get `-dark` after the state. */
    protected var dark = false
        private set

    internal val seed by lazy {
        U6ShotsSeed(JSONObject(instrumentation.context.assets.open("u6-shots-seed.json").bufferedReader().readText()))
    }

    // ActivityThread can restore the guest's locale between @Before and
    // the first composition. Keep the same zh_CN fixture as the iOS runner.
    private val fixtureLocale = ActivityLifecycleCallback { activity, stage ->
        if (activity is MainActivity && (stage == Stage.PRE_ON_CREATE || stage == Stage.RESUMED)) {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        }
    }

    @Before
    fun isolate() {
        locale = Locale.getDefault()
        zone = TimeZone.getDefault()
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        TimeZone.setDefault(TimeZone.getTimeZone(seed.json.getString("timeZone")))
        realGraph = app.graph
        originalGraph = graphField.get(app)
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(fixtureLocale)
    }

    @After
    fun restore() {
        ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(fixtureLocale)
        scenario?.close()
        scenario = null
        graphField.set(app, originalGraph)
        AIUsageRecording.sink = realGraph.aiUsage
        AIUsageRecording.repository = realGraph.aiUsage
        AIUsageRecording.balance = realGraph.deepSeekBalance
        if (::graph.isInitialized) graph.database.close()
        U6Application(app).wipe()
        Locale.setDefault(locale)
        TimeZone.setDefault(zone)
        val note = "frames $taken; misses ${misses.size}\n" + misses.joinToString("\n")
        File(output, "u6-misses-${javaClass.simpleName}.txt").appendText(note + "\n")
        assertTrue(note, misses.isEmpty())
    }

    protected fun eachAppearance(vararg appearances: Boolean, body: () -> Unit) {
        for (night in (if (appearances.isEmpty()) booleanArrayOf(false, true) else appearances)) {
            dark = night
            body()
        }
    }

    /**
     * A fresh app on the seed, on the shelf. [configure] changes the test's own stores before the activity opens;
     * [directory] is the folder 立即备份 writes to (a missing one makes it fail).
     */
    protected fun launch(directory: File? = null, configure: suspend AppGraph.() -> Unit = {}) {
        scenario?.close()
        if (::graph.isInitialized) graph.database.close()
        val application = U6Application(app)
        application.wipe()
        // The one-time backfills would add rows of their own.
        application.getSharedPreferences("jerreader_learning", Context.MODE_PRIVATE).edit()
            .putBoolean("learning.sentenceBackfill.v1", true).putBoolean("learning.encounterBackfill.v1", true).commit()
        val backups = File(application.filesDir, "备份文件夹").apply { mkdirs() }
        writeBackups(backups)
        application.getSharedPreferences("jerreader_backup_directory", Context.MODE_PRIVATE).edit()
            .putString("tree_uri", Uri.fromFile(backups).toString())
            .putString("display_name", seed.json.getString("backupFolderName")).commit()
        graph = AppGraph(
            application, Room.inMemoryDatabaseBuilder(application, JerreaderDatabase::class.java).build(),
            backupDirectory = U6BackupDirectory(application, directory ?: backups)
        )
        runBlocking {
            withTimeout(20_000) { graph.learningReady.first { it != null } }
            seed.write(graph)
            graph.translationCacheLimit.maxEntries = 5_000
            graph.appSettings.updateTheme(AppThemeChoice.OCEAN)
            graph.appSettings.updateAppearanceMode(if (dark) JerreaderAppearanceMode.DARK else JerreaderAppearanceMode.LIGHT)
            writeProvider()
            graph.configure()
        }
        graphField.set(app, lazyOf(graph))
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor("书架")
    }

    private fun writeProvider() {
        val row = seed.json.getJSONObject("provider")
        val models = row.getJSONArray("models").strings()
        val entry = AIProviderEntry(
            id = row.getString("id"), kind = AIProviderKind.OPENAI_COMPATIBLE, name = row.getString("name"),
            baseURL = row.getString("baseURL"), model = models.first(),
            models = models.map { AIModelEntry(it, AIAPIStyle.CHAT_COMPLETIONS) }
        )
        graph.translationSettings.changeProviders { AIProviderSettings(entry.id, listOf(entry)) }
        graph.translationSettings.saveKey(row.getString("fakeKey"), entry.id)
    }

    /** Files the backup list reads: a manifest first, then padding up to the seed's size. */
    private fun writeBackups(directory: File) {
        seed.rows("backups").forEach { row ->
            val file = File(directory, row.getString("androidName"))
            val manifest = JSONObject().put("format", "jerreader.backup").put("formatVersion", 1)
                .put("createdAt", U6ShotsSeed.millis(row.getString("createdAt")))
                .put("scopes", JSONArray(row.getJSONArray("scopes").strings().map { it.uppercase(Locale.ROOT) }))
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(manifest.toString().toByteArray())
                zip.closeEntry()
            }
            RandomAccessFile(file, "rw").use { it.setLength(row.getLong("sizeBytes")) }
        }
    }

    // ----- finding and moving ----------------------------------------------------------------------

    private fun AccessibilityNodeInfo.said(label: String) = with(driver) { says(label) }

    private fun onScreen(node: AccessibilityNodeInfo): Boolean {
        val bounds = Rect().also(node::getBoundsInScreen)
        return node.isVisibleToUser && !bounds.isEmpty
    }

    /** The control or text saying exactly [label], if it is on screen. Dialogs and menus are searched when in front. */
    protected fun find(label: String): AccessibilityNodeInfo? = driver.findNode { it.said(label) && onScreen(it) }

    protected fun findStarting(label: String): AccessibilityNodeInfo? = driver.findNode {
        (it.text?.startsWith(label) == true || it.contentDescription?.startsWith(label) == true) && onScreen(it)
    }

    private fun poll(seconds: Int, read: () -> AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val end = SystemClock.uptimeMillis() + seconds * 1000L
        while (true) {
            instrumentation.waitForIdleSync()
            read()?.let { return it }
            if (SystemClock.uptimeMillis() > end) return null
            SystemClock.sleep(250)
        }
    }

    protected fun waitFor(label: String, seconds: Int = 20): Boolean {
        if (poll(seconds) { find(label) } != null) return true
        miss(label, "not on screen")
        return false
    }

    // A Compose switch may expose its name on a virtual child and the
    // checkable action on the parent. Keep both tied to the same row.
    protected fun setSwitch(label: String, checked: Boolean): Boolean {
        fun toggle(): AccessibilityNodeInfo? {
            val title = find(label) ?: return null
            val bounds = Rect().also(title::getBoundsInScreen)
            return driver.findNode { candidate ->
                if (!candidate.isCheckable || !candidate.isClickable || !onScreen(candidate)) return@findNode false
                val rect = Rect().also(candidate::getBoundsInScreen)
                candidate.said(label) || (bounds.centerY() in rect.top until rect.bottom &&
                    rect.centerX() >= bounds.centerX())
            }
        }
        val node = reveal(label, ::toggle) ?: return false
        if (node.isChecked == checked) return true
        if (node.isEnabled && node.performAction(AccessibilityNodeInfo.ACTION_CLICK) &&
            poll(5) { toggle()?.takeIf { it.isChecked == checked } } != null) return true
        miss(label, "switch did not change state")
        return false
    }

    /** Scrolls down to [label] if need be, then taps it. A heading with the same words is passed over. */
    protected fun tap(label: String): Boolean = tapFound(label) { findControl { it.said(label) } }

    protected fun tapStarting(label: String): Boolean = tapFound(label) {
        findControl { it.text?.startsWith(label) == true || it.contentDescription?.startsWith(label) == true }
    }

    private fun control(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var item: AccessibilityNodeInfo? = node
        while (item != null && !item.isClickable) item = item.parent
        return item
    }

    private fun findControl(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? =
        driver.findNode { matches(it) && onScreen(it) && control(it) != null }

    private fun tapFound(what: String, read: () -> AccessibilityNodeInfo?): Boolean {
        val node = reveal(what, read)?.let(::control) ?: return false
        if (!node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            miss(what, "could not tap")
            return false
        }
        SystemClock.sleep(600)
        instrumentation.waitForIdleSync()
        return true
    }

    protected fun reveal(what: String, read: () -> AccessibilityNodeInfo? = { find(what) }): AccessibilityNodeInfo? {
        poll(3, read)?.let { return it }
        for (swipe in 0 until 14) {
            if (!scroll()) break
            read()?.let { return it }
        }
        miss(what, "not reachable")
        return null
    }

    private fun send(downTime: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
    }

    /** One drag of under half a screen, held at the end so that it does not fling. False when nothing moved. */
    protected fun scroll(distance: Float = 0.45f): Boolean {
        val before = stableFrame()
        val x = before.width / 2f
        val from = before.height * if (distance >= 0f) 0.72f else 0.27f
        val by = before.height * distance
        val down = SystemClock.uptimeMillis()
        send(down, MotionEvent.ACTION_DOWN, x, from)
        repeat(12) { step ->
            SystemClock.sleep(25)
            send(down, MotionEvent.ACTION_MOVE, x, from - by * (step + 1) / 12f)
        }
        SystemClock.sleep(350)
        send(down, MotionEvent.ACTION_UP, x, from - by)
        instrumentation.waitForIdleSync()
        val after = stableFrame()
        // Ignore the clock, navigation bar and collapsing tab bar when detecting the end.
        fun content(frame: Bitmap) = Bitmap.createBitmap(
            frame, frame.width / 20, frame.height / 5, frame.width * 9 / 10, frame.height * 11 / 20
        )
        val oldContent = content(before)
        val newContent = content(after)
        val moved = !newContent.sameAs(oldContent)
        oldContent.recycle()
        newContent.recycle()
        before.recycle()
        after.recycle()
        return moved
    }

    /** Capture only when another swipe leaves the contents stationary. */
    protected fun dockEnd(id: String, page: String) {
        for (drag in 1..36) {
            if (!scroll(0.52f)) {
                shot(id, page, "dock-end")
                return
            }
        }
        miss(page, "did not reach the last row")
    }

    /** Brings a section's header into the upper third (or as far up as the page goes). */
    protected fun section(title: String, swipes: Int = 16): Boolean {
        val height = instrumentation.targetContext.resources.displayMetrics.heightPixels
        fun top() = find(title)?.let { node -> Rect().also(node::getBoundsInScreen).top }
        var previous: Int? = null
        for (swipe in 0 until swipes) {
            val y = top()
            if (y != null && (y < height * 0.36f || previous?.let { kotlin.math.abs(it - y) < 3 } == true)) return true
            previous = y
            if (!scroll(if (y == null) 0.4f else (y.toFloat() / height - 0.23f).coerceIn(0.13f, 0.42f))) break
        }
        if (top() != null) return true
        miss(title, "section not reached")
        return false
    }

    /** Closes a dialog by its declining button, or a menu by the back key. */
    protected fun cancel() {
        val button = (find("取消") ?: find("先不用"))?.let(::control)
        if (button != null) button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        else instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        SystemClock.sleep(700)
    }

    protected fun back() {
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        SystemClock.sleep(700)
    }

    // ----- frames ----------------------------------------------------------------------------------

    protected fun miss(page: String, why: String) {
        misses += "$page${if (dark) " (dark)" else ""}: $why"
    }

    /** The whole screen, dialogs included, once two captures in a row agree (or after a few tries: a spinner). */
    private fun stableFrame(): Bitmap {
        var last = checkNotNull(automation.takeScreenshot())
        repeat(5) {
            SystemClock.sleep(400)
            val next = checkNotNull(automation.takeScreenshot())
            val same = next.sameAs(last)
            last.recycle()
            last = next
            if (same) return last
        }
        return last
    }

    /**
     * `<id>-<name>__<state>[-dark]__android.png`. The dark pass keeps `default` frames only, unless [darkToo] says
     * the colours of this state differ.
     */
    protected fun shot(id: String, name: String, state: String = "default", darkToo: Boolean = false) {
        if (!requested(id, name, state)) return
        if (dark && state != "default" && !darkToo) return
        // The tab bar shrinks a few seconds after the last touch; open it so that timing does not show.
        driver.findNode { it.contentDescription?.toString() == "展开底栏" }?.let {
            it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            SystemClock.sleep(500)
        }
        instrumentation.waitForIdleSync()
        val bitmap = stableFrame()
        try {
            File(output, "$id-${name}__$state${if (dark) "-dark" else ""}__android.png")
                .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            taken++
        } finally { bitmap.recycle() }
    }
}
