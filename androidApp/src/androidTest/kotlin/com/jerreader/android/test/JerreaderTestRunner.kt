package com.jerreader.android.test

import android.os.Bundle
import android.util.Log
import androidx.test.runner.AndroidJUnitRunner

/**
 * The instrumentation runner (2.10.0 R2 build stamp). When a run ends it adds one line to the
 * instrumentation output:
 *
 *     JERREADER_TEST_STAMP=<this test package's stamp> APP=<the app package's stamp>
 *
 * scripts/android_device_validation.py compares both with the stamp the build wrote to
 * androidApp/build/outputs/build-stamp.txt, so a run that went to a stale test or app package is
 * refused (STALE_TEST_BINARY) instead of being read as a result of the new code.
 */
class JerreaderTestRunner : AndroidJUnitRunner() {
    override fun finish(resultCode: Int, results: Bundle?) {
        val line = "JERREADER_TEST_STAMP=${BuildConfig.BUILD_STAMP} APP=${com.jerreader.android.BuildConfig.BUILD_STAMP}"
        Log.i("JerreaderTestRunner", line)
        if (results != null) {
            results.putString(android.app.Instrumentation.REPORT_KEY_STREAMRESULT, results.getString(android.app.Instrumentation.REPORT_KEY_STREAMRESULT).orEmpty() + "\n" + line + "\n")
        }
        super.finish(resultCode, results)
    }
}
