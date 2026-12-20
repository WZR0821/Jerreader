package com.jerreader.android.test

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry

/** A real translation must already be visible. Only touch the current reader's settings. */
internal suspend fun checkReaderPaper(kind: String, checkPlacement: suspend () -> Unit = {}) {
    require(kind == "comic" || kind == "pdf")
    val runner = InstrumentationRegistry.getInstrumentation()
    val prefs = runner.targetContext.getSharedPreferences("reader.surface", 0)
    val keys = listOf("level", "plain", "blurred").map { "$kind.$it" }
    val saved = prefs.all.filterKeys { it in keys }
    fun otherReaders() = prefs.all.filterKeys { it !in keys }
    val others = otherReaders()
    val ui = AccessibilityDriver(runner, "$kind-paper")
    try {
        with(ui) {
            suspend fun slider() = waitForNode("window opacity") { it.rangeInfo != null }
            suspend fun open() {
                click("更多翻译操作")
                click("窗口不透明度…")
                slider()
                checkPlacement()
            }
            suspend fun close() {
                check(runner.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                waitForGone("opacity slider") { it.rangeInfo != null && it.mentions("窗口不透明度") }
                waitForNode("card retained") { it.says("更多翻译操作") }
                checkPlacement()
            }
            suspend fun value(percent: Int, bank: String) {
                waitForNode("reported $percent%") { it.says("$percent%") }
                check(prefs.getInt("$kind.$bank", -1) == percent)
                check(otherReaders() == others)
            }
            suspend fun move(percent: Int, bank: String = "plain") {
                val args = Bundle().apply {
                    putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, percent / 100f)
                }
                check(slider().performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args))
                value(percent, bank)
            }
            open()
            val bounds = Rect().also(slider()::getBoundsInScreen)
            capture("android-$kind-paper-before")
            click("重置")
            val blur = findNode { it.says("背景模糊") } != null
            if (blur) {
                check(kind == "comic")
                value(25, "blurred")
                capture("android-$kind-paper-reset-blurred")
                click("关")
            } else {
                waitForNode("unsupported material explained") { it.mentions("当前页面不支持背景模糊") }
            }
            value(92, "plain")
            capture("android-$kind-paper-plain")
            for (percent in listOf(0, 50, 10, 75, 20, 85, 25, 100)) {
                move(percent)
                check(bounds == Rect().also(slider()::getBoundsInScreen))
                capture("android-$kind-paper-open-$percent")
                if (blur && (percent == 0 || percent == 25)) {
                    for ((level, label) in listOf("轻", "中", "强", "关").withIndex()) {
                        click(label)
                        if (level == 0) move(percent, "blurred")
                        check(prefs.getInt("$kind.level", -1) == (level + 1) % 4)
                        value(percent, if (level == 3) "plain" else "blurred")
                        capture("android-$kind-paper-$percent-level-${(level + 1) % 4}")
                        capture("android-$kind-paper-$percent-repeat-${(level + 1) % 4}")
                        if (level != 3) {
                            close()
                            capture("android-$kind-paper-$percent-closed-${level + 1}")
                            open()
                            value(percent, "blurred")
                        }
                    }
                }
                if (blur && percent == 100) {
                    waitForNode("solid paper") { it.mentions("降低不透明度后可调节模糊") }
                }
                close()
                capture("android-$kind-paper-closed-$percent")
                open()
                value(percent, "plain")
            }
            click("重置")
            if (blur) value(25, "blurred") else value(92, "plain")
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
