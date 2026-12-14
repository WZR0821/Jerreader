package com.jerreader.shared.ui

import androidx.compose.runtime.Composable

/**
 * Sets how dark the window behind a Compose `Dialog` is dimmed (2.10.0, R2 A2). The Compose dialog window dims by
 * about 60%; iOS dims the page behind a sheet or an alert by about 20%. Call it inside the dialog's content.
 * Android sets the dialog window's dim amount; iOS draws no dialog window, so the actual does nothing.
 */
@Composable
internal expect fun DialogDimAmount(amount: Float)

/** iOS dims the page behind a sheet or an alert by about 20% (measured from the iOS screenshots, 2.10.0). */
internal const val IOS_DIALOG_DIM = 0.20f
