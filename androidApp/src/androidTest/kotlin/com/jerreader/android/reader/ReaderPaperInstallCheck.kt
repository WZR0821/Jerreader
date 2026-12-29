package com.jerreader.android.reader

import android.os.Bundle
import android.os.Process
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.MainActivity
import com.jerreader.shared.library.ReaderPaper
import com.jerreader.shared.ui.JerreaderGlassScope
import com.jerreader.shared.ui.surfaceHasBlur
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs only for the in-place installation check. No remapped context, fixture or preference injection. */
internal fun checkInstalledPaper(level: Int, phase: String) {
    require(level in 0..3 && phase in listOf("seed", "first", "restart"))
    val runner = InstrumentationRegistry.getInstrumentation()
    val context = runner.targetContext
    val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
    val writing = phase == "seed"
    @Suppress("DEPRECATION")
    val build = pkg.versionCode
    check(build == if (writing) 95 else 97)
    val file = File(context.applicationInfo.dataDir, "shared_prefs/reader.surface.xml")
    val id = "$level/${Process.myUid()}/${pkg.firstInstallTime}"
    val pid = Process.myPid()
    val marker = File(context.filesDir, "paper-upgrade-$level")
    val prior = if (writing) emptyList() else marker.readLines()
    val before = if (writing) null else file.readBytes()
    if (!writing) {
        check(prior.size == (if (phase == "first") 2 else 3) && prior[0] == id)
        check(pid.toString() !in prior.drop(1))
    }
    val readers = listOf("novel", "pdf", "comic")
    val states = arrayOfNulls<ReaderPaperState>(3)
    fun expected(i: Int) = ReaderPaper(level = level, plain = 63 + 5 * level + i, blurred = 31 + 6 * level + i)
    val ready = CountDownLatch(1)
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
            activity.setContent {
                JerreaderGlassScope {
                    for ((i, kind) in readers.withIndex()) {
                        val state = rememberReaderPaper(kind, kind == "comic" && surfaceHasBlur(), null)
                        SideEffect { states[i] = state }
                    }
                    SideEffect { ready.countDown() }
                }
            }
        }
        check(ready.await(20, TimeUnit.SECONDS))
        if (writing) scenario.onActivity {
            for (i in readers.indices) checkNotNull(states[i]).save(expected(i))
        }
        runner.waitForIdleSync()
        if (writing) check(context.getSharedPreferences("reader.surface", 0).edit().commit())
        val data = file.readBytes()
        if (!writing) check(data.contentEquals(before))
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val out = readers.mapIndexed { i, kind ->
            val state = checkNotNull(states[i])
            val paper = expected(i)
            check(!state.solid && state.available == (kind == "comic") && state.paper == paper)
            val value = if (kind == "comic" && level > 0) paper.blurred else paper.plain
            check(state.percent == value && state.opacity == value / 100.0)
            "$kind=${paper.plain},${paper.blurred},${state.percent}"
        }
        if (writing) {
            check(marker.createNewFile())
            marker.writeText("$id\n$pid\n")
        } else if (phase == "first") marker.appendText("$pid\n")
        runner.sendStatus(2, Bundle().apply {
            putString("installedPaper", "$phase $build $id $pid $hash " + out.joinToString(" "))
        })
    }
}
