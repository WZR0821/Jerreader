package com.jerreader.android.reader

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Process
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalContext
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.MainActivity
import com.jerreader.shared.library.ReaderPaper
import com.jerreader.shared.ui.JerreaderGlassScope
import com.jerreader.shared.ui.surfaceHasBlur
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Four independent preference files so that all four old levels cross one upgrade.
 * The reader still uses its original names, values and Compose save/restore code. */
class ReaderPaperUpgradeTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context get() = runner.targetContext
    private val kinds = listOf("novel", "pdf", "comic")
    private fun suite(level: Int) = "reader.surface.qa95.$level"
    private fun file(level: Int) = File(context.applicationInfo.dataDir, "shared_prefs/${suite(level)}.xml")

    private fun paper(level: Int, index: Int) = ReaderPaper(level = level,
        plain = 63 + 5 * level + index, blurred = 31 + 6 * level + index)

    @Test fun persistentReaderPaper() {
        val args = InstrumentationRegistry.getArguments()
        args.getString("installedPaperLevel")?.let {
            return checkInstalledPaper(it.toInt(), checkNotNull(args.getString("paperPhase")))
        }
        checkStoredPaper(false)
    }

    internal fun checkStoredPaper(reopen: Boolean) {
        @Suppress("DEPRECATION")
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionCode.toLong()
        val marker = context.getSharedPreferences("qa95.paper.pid", 0)
        val pid = Process.myPid()
        val argument = InstrumentationRegistry.getArguments().getString("paperPhase")
        val phase = when {
            version == 95L -> "seed"
            argument != null -> argument
            reopen -> "restart"
            else -> "first"
        }
        require(phase in setOf("seed", "first", "restart"))
        if (argument != null || version == 95L) check(version == if (phase == "seed") 95L else 97L)
        if (phase == "restart") {
            val first = marker.getInt("first", 0)
            check(first > 0 && first != pid) { "Expected a fresh process after $first, got $pid" }
        }
        val writing = phase == "seed"
        if (argument != null) check(marker.getInt("writer", 0) != 0)
        val before = (0..3).map { level ->
            if (!writing && argument == null) {
                // Original, unedited SharedPreferences files emitted by b3bc664. Supply
                // them only on the first launch, before the reader asks for this suite.
                val raw = runner.context.assets.open("reader95/paper-$level.xml").use { it.readBytes() }
                val file = file(level)
                if (phase == "first" && !file.exists()) {
                    file.parentFile!!.mkdirs()
                    check(file.createNewFile())
                    file.writeBytes(raw)
                }
                check(raw.contentEquals(file.readBytes())) { "Changed between reader processes" }
            }
            if (!writing) file(level).readBytes() else byteArrayOf()
        }
        val views = Array(4) { arrayOfNulls<ReaderPaperState>(3) }
        val ready = CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val wrappers = (0..3).map { level ->
                    object : ContextWrapper(activity) {
                        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                            super.getSharedPreferences(if (name == "reader.surface") suite(level) else name, mode)
                    }
                }
                activity.setContent {
                    JerreaderGlassScope {
                        for (level in 0..3) {
                            CompositionLocalProvider(LocalContext provides wrappers[level]) {
                                for ((index, kind) in kinds.withIndex()) {
                                    val available = kind == "comic" && surfaceHasBlur()
                                    val state = rememberReaderPaper(kind, available, null)
                                    SideEffect { views[level][index] = state }
                                }
                            }
                        }
                        SideEffect { ready.countDown() }
                    }
                }
            }
            check(ready.await(20, TimeUnit.SECONDS))
            if (writing) scenario.onActivity {
                for (level in 0..3) for (index in kinds.indices)
                    checkNotNull(views[level][index]).save(paper(level, index))
            }
            runner.waitForIdleSync()
            for (level in 0..3) {
                val preferences = context.getSharedPreferences(suite(level), 0)
                if (writing) check(preferences.edit().commit()) // flush the reader's apply() calls
                val data = preferences.all
                check(data.size == 9)
                val saved = file(level).readBytes()
                if (!writing) check(saved.contentEquals(before[level])) { "Changed on open: $level" }
                val stamp = android.util.Base64.encodeToString(saved, android.util.Base64.NO_WRAP)
                runner.sendStatus(2, Bundle().apply { putString("paperXML", "$phase $version $pid $level $stamp") })
                for ((index, kind) in kinds.withIndex()) {
                    val old = paper(level, index)
                    val actual = checkNotNull(views[level][index])
                    check(data["$kind.level"] == old.level && data["$kind.plain"] == old.plain &&
                        data["$kind.blurred"] == old.blurred) { "Wrong values for $kind: $data" }
                    check(actual.paper == old && !actual.solid && actual.available == (kind == "comic"))
                    val expected = if (kind == "comic" && level > 0) old.blurred else old.plain
                    check(actual.percent == expected && actual.opacity == expected / 100.0)
                    runner.sendStatus(2, Bundle().apply {
                        putString("paperQA", "$phase $version $pid $kind $level ${old.plain} ${old.blurred} ${actual.percent}")
                    })
                }
            }
        }
        if (writing) check(marker.edit().putInt("writer", pid).commit())
        if (phase == "first") check(marker.edit().putInt("first", pid).commit())
    }
}

// Order these two classes in a single guest. The second receipt is valid only
// after the first run has saved the PID, never after seeding fresh preferences.
class ReaderPaperRelaunchTest {
    @Test fun reopeningPersistedReaderPaper() = ReaderPaperUpgradeTest().checkStoredPaper(true)
}
