package com.jerreader.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap

// The production iOS app loads Storefront through SwiftUI and ImageIO.
@Composable
internal actual fun storeImage(p: StorePalette, dark: Boolean, desk: Boolean, home: Boolean): ImageBitmap? = null

@Composable
internal actual fun storeTile(name: String): ImageBitmap? = null

@Composable
internal actual fun storeGlyphs(theme: String): Map<String, String>? = emptyMap()
