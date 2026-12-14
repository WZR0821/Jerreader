package com.jerreader.shared.ui

import androidx.compose.runtime.Composable

/** The iOS app is native SwiftUI and uses the system's Liquid Glass; this shared UI only tints. */
@Composable
internal actual fun rememberPlatformGlassLevel(): GlassLevel = GlassLevel.Flat
