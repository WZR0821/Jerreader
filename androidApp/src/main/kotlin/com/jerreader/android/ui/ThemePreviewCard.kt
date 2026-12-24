package com.jerreader.android.ui

import androidx.compose.ui.graphics.Color
import com.jerreader.shared.library.ReaderThemeOption

internal fun readerPaper(theme: ReaderThemeOption): Color = when (theme) {
    ReaderThemeOption.LIGHT -> Color(0xFFFFFFFF)
    ReaderThemeOption.SEPIA -> Color(0xFFFAF4E8)
    ReaderThemeOption.COOL_GRAY -> Color(0xFFEEF3F8)
    ReaderThemeOption.DARK -> Color(0xFF000000)
}
