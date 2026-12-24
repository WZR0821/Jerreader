package com.jerreader.android.test

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry

/** A real translation must already be visible. Only touch the current reader's settings. */
internal suspend fun checkReaderPaper(kind: String, card: android.graphics.RectF, checkPlacement: suspend () -> Unit = {}) {
    require(kind == "comic" || kind == "pdf")
    val runner = InstrumentationRegistry.getInstrumentation()
    val prefs = runner.targetContext.getSharedPreferences("reader.surface", 0)
    val keys = listOf("level", "plain", "blurred").map { "$kind.$it" }
    val saved = prefs.all.filterKeys { it in keys }
    fun otherReaders() = prefs.all.filterKeys { it !in keys }
    val others = otherReaders()
    val ui = AccessibilityDriver(runner, "$kind-paper")
    // A known state: blur 中, 75% transparency where it blurs, 8% where it does not. Only a comic
    // page blurs, from Android 12.
    val bank = if (kind == "comic" && Build.VERSION.SDK_INT >= 31) "blurred" else "plain"
    val start = if (bank == "blurred") 75 else 8
    prefs.edit().putInt("$kind.level", 2).putInt("$kind.blurred", 25).putInt("$kind.plain", 92).apply()
    try {
        with(ui) {
            suspend fun slider() = waitForNode("window transparency") { it.rangeInfo != null }
            suspend fun open() {
                click("更多翻译操作")
                slider()
                checkPlacement()
            }
            suspend fun close() {
                check(runner.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                waitForGone("transparency slider") { it.rangeInfo != null && it.mentions("透明度") }
                waitForNode("card retained") { it.says("更多翻译操作") }
                checkPlacement()
            }
            suspend fun value(percent: Int) {
                waitForNode("reported $percent%") { it.says("$percent%") }
                check(prefs.getInt("$kind.$bank", -1) == 100 - percent)
                check(otherReaders() == others)
            }
            suspend fun move(percent: Int) {
                val args = Bundle().apply {
                    putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, percent / 100f)
                }
                check(slider().performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args))
                value(percent)
            }
            open()
            val bounds = Rect().also(slider()::getBoundsInScreen)
            check(!android.graphics.RectF.intersects(card, android.graphics.RectF(bounds))) {
                "$kind slider $bounds covers translation $card"
            }
            value(start)
            capture("android-$kind-paper-before")
            for (percent in listOf(0, 50, 10, 75, 20, 85, 25, 100)) {
                move(percent)
                check(bounds == Rect().also(slider()::getBoundsInScreen))
                capture("android-$kind-paper-open-$percent")
                close()
                capture("android-$kind-paper-closed-$percent")
                open()
                value(percent)
            }
            move(start)
            close()
            capture("android-$kind-paper-after")
        }
    } finally {
        prefs.edit().apply {
            for (key in keys) {
                val prior = saved[key]
                if (prior is Int) putInt(key, prior) else remove(key)
            }
        }.apply()
    }
}
