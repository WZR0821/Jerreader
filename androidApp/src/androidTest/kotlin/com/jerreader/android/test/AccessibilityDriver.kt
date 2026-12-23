package com.jerreader.android.test

import android.app.Instrumentation
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import kotlinx.coroutines.delay

/**
 * Finds and taps controls through accessibility, the way TalkBack would, so a
 * test goes through the same click handlers as a finger (2.9.0; the same
 * helpers as [com.jerreader.android.reader.ReaderAIActionBarTest] keeps for itself).
 * A failure leaves the screen and the accessibility tree in
 * `learning-ui/<name>-failure*` for the report.
 */
class AccessibilityDriver(private val instrumentation: Instrumentation, private val name: String) {
    fun AccessibilityNodeInfo.says(label: String): Boolean =
        text?.toString()?.lineSequence()?.any { it.trim() == label } == true ||
            contentDescription?.toString() == label ||
            (label in listOf("全部小说", "全部漫画") &&
                contentDescription?.toString()?.matches(Regex(label.removePrefix("全部") + "，[0-9]+ 本")) == true &&
                actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK && it.label?.toString() == label })

    fun AccessibilityNodeInfo.mentions(value: String): Boolean =
        text?.toString()?.contains(value) == true || contentDescription?.toString()?.contains(value) == true

    fun findNode(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (matches(node)) return node
            for (index in 0 until node.childCount) visit(node.getChild(index))?.let { return it }
            return null
        }
        return visit(instrumentation.uiAutomation.rootInActiveWindow)
    }

    fun countNodes(matches: (AccessibilityNodeInfo) -> Boolean): Int {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        fun visit(node: AccessibilityNodeInfo?): Int {
            if (node == null) return 0
            var found = if (matches(node)) 1 else 0
            for (index in 0 until node.childCount) found += visit(node.getChild(index))
            return found
        }
        return visit(instrumentation.uiAutomation.rootInActiveWindow)
    }

    suspend fun waitForNode(what: String, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        repeat(80) {
            instrumentation.waitForIdleSync()
            findNode(matches)?.let { return it }
            delay(100)
        }
        fail("Not on screen: $what")
    }

    suspend fun waitForGone(what: String, matches: (AccessibilityNodeInfo) -> Boolean) {
        repeat(80) {
            instrumentation.waitForIdleSync()
            if (findNode(matches) == null) return
            delay(100)
        }
        fail("Still on screen: $what")
    }

    /** Taps the control named [label]. */
    suspend fun click(label: String) = click("the control $label") { it.says(label) }

    /** Taps the first control [matches] finds (or the nearest clickable parent of it). */
    suspend fun click(what: String, matches: (AccessibilityNodeInfo) -> Boolean) {
        var node: AccessibilityNodeInfo? = waitForNode(what, matches)
        while (node != null && !node.isClickable) node = node.parent
        if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) fail("Could not tap $what")
        com.jerreader.android.test.recordControl(instrumentation, what)
        delay(300)
    }

    suspend fun <T : Any> waitForState(what: String, read: suspend () -> T?): T {
        repeat(100) {
            read()?.let { return it }
            delay(100)
        }
        fail("Timed out waiting for $what")
    }

    /** Leaves the screen and the accessibility tree behind for the report, then fails. */
    fun fail(message: String): Nothing {
        val nodes = mutableListOf<String>()
        fun collect(node: AccessibilityNodeInfo?) {
            if (node == null) return
            nodes += "text=${node.text}; description=${node.contentDescription}; clickable=${node.isClickable}; enabled=${node.isEnabled}; selected=${node.isSelected}; visible=${node.isVisibleToUser}"
            for (index in 0 until node.childCount) collect(node.getChild(index))
        }
        runCatching {
            collect(instrumentation.uiAutomation.rootInActiveWindow)
            File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
                .resolve("$name-failure-accessibility.txt").writeText(nodes.joinToString("\n"))
            capture("$name-failure")
        }
        error(message)
    }

    fun capture(shot: String) {
        instrumentation.waitForIdleSync()
        // An idle main thread is not a drawn frame: the emulator renders in
        // software, at 300 ms to over a second a frame.
        SystemClock.sleep(1_500)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        try { File(directory, "$shot.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }
}

/** Record an accepted accessibility action, independently of the test outcome.
 * Keep input, page text and real book content out of instrumentation reports. */
internal fun recordControl(instrumentation: Instrumentation, control: CharSequence?) {
    val name = control?.toString()?.removePrefix("the control ")?.trim() ?: return
    if (name.isEmpty() || name.length > 30 || '\n' in name || '/' in name || '@' in name) return
    instrumentation.sendStatus(2, android.os.Bundle().apply {
        putString("jerreaderTap", SystemClock.elapsedRealtime().toString() + " " + name)
    })
}
