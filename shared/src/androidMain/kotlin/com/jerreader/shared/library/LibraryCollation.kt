package com.jerreader.shared.library

import java.text.Collator
import java.util.Locale

// A Collator is mutable and not thread safe. Sorting can happen on both
// the scanner thread and the UI thread; follow app language changes.
private val collators = ThreadLocal<Pair<Locale, Collator>>()

internal actual fun compareLibraryText(left: String, right: String): Int {
    val locale = Locale.getDefault()
    val collator = collators.get()?.takeIf { it.first == locale }?.second
        ?: Collator.getInstance(locale).also { collators.set(locale to it) }
    // Apple and Android's zh-Hans ICU put Han before Latin. The JVM's
    // zh_CN provider does not, so make this script priority explicit.
    if (locale.language == "zh") {
        val order = scriptGroup(left) - scriptGroup(right)
        if (order != 0) return order
    }
    return collator.compare(left, right)
}

private fun scriptGroup(value: String): Int {
    val c = value.codePointAt(0)
    return when {
        !Character.isLetter(c) -> 0
        Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN -> 1
        Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN -> 2
        else -> 3
    }
}
