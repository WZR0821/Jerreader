package com.jerreader.shared.ui

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** Settings.Secure key of 高对比度文字 (hidden from the SDK, stable since Android 5). */
private const val HIGH_TEXT_CONTRAST_KEY = "high_text_contrast_enabled"

/**
 * The API level and the system's 高对比度文字 decide the glass. A setting that
 * cannot be read counts as off; a change is picked up while the screen is up.
 */
@Composable
internal actual fun rememberPlatformGlassLevel(): GlassLevel {
    val resolver = LocalContext.current.contentResolver
    var highContrast by remember(resolver) { mutableStateOf(readHighTextContrast(resolver)) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                highContrast = readHighTextContrast(resolver)
            }
        }
        val registered = runCatching {
            resolver.registerContentObserver(Settings.Secure.getUriFor(HIGH_TEXT_CONTRAST_KEY), false, observer)
        }.isSuccess
        onDispose {
            if (registered) runCatching { resolver.unregisterContentObserver(observer) }
        }
    }
    return glassLevelFor(Build.VERSION.SDK_INT, highContrast)
}

private fun readHighTextContrast(resolver: ContentResolver): Boolean =
    runCatching { Settings.Secure.getInt(resolver, HIGH_TEXT_CONTRAST_KEY, 0) == 1 }.getOrDefault(false)
