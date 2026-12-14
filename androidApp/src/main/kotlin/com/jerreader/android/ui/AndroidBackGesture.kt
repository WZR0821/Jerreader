package com.jerreader.android.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.Composable
import com.jerreader.shared.ui.JerreaderBackGesture
import kotlin.coroutines.cancellation.CancellationException

/**
 * The Android side of [JerreaderBackGesture] (2.10.0, R2 A5): the system back
 * gesture (API 34+ predictive back, older versions get one jump to 1) reports
 * its progress to the sheet, which sinks with the finger.
 */
object AndroidBackGesture : JerreaderBackGesture {
    @Composable
    override fun Observe(
        enabled: Boolean,
        onProgress: suspend (Float) -> Unit,
        onStart: () -> Unit,
        onCommit: suspend () -> Unit,
        onCancel: suspend () -> Unit
    ) {
        PredictiveBackHandler(enabled = enabled) { events ->
            onStart()
            try {
                events.collect { event -> onProgress(event.progress) }
                onCommit()
            } catch (cancelled: CancellationException) {
                onCancel()
            }
        }
    }
}
