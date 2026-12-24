package com.jerreader.android.test

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Keep the encoder's presentation timestamps. Only the disposable QA guest is recorded. */
internal class U0Movie(name: String, private val seconds: Int = 12) {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val destination = File(runner.targetContext.getExternalFilesDir(null), "learning-ui/$name.mp4")
    private val path = "/data/local/tmp/jerreader-$name.mp4"
    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(runner.uiAutomation.executeShellCommand(command))

    private val task = FutureTask {
        try {
            val message = shell("screenrecord --time-limit $seconds --bit-rate 5000000 $path")
                .bufferedReader().use { it.readText() }
            destination.parentFile?.mkdirs()
            shell("cat $path").use { src -> destination.outputStream().use { src.copyTo(it) } }
            check(destination.length() > 1024) { "No QA movie recorded: $message" }
        } finally {
            shell("rm -f $path").close()
        }
    }

    init {
        require(name.matches(Regex("u[034]-[a-z]+")))
        Thread(task, "U0 movie").start()
    }

    fun finish() { task.get(seconds + 10L, TimeUnit.SECONDS) }
}
