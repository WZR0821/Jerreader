package com.jerreader.shared.library

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.localizedCompare

@OptIn(ExperimentalForeignApi::class)
internal actual fun compareLibraryText(left: String, right: String): Int =
    NSString.create(string = left).localizedCompare(right).toInt()
