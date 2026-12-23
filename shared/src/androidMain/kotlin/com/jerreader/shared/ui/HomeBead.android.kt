package com.jerreader.shared.ui

import androidx.compose.ui.Modifier
import androidx.compose.foundation.systemGestureExclusion

// Only the compact 50 dp target competes with the system back gesture.
internal actual fun Modifier.homeBeadExclusion(): Modifier = systemGestureExclusion()
