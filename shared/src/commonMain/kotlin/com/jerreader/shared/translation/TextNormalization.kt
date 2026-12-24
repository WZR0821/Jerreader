package com.jerreader.shared.translation

/** Unicode NFC, like Swift's `precomposedStringWithCanonicalMapping`. */
expect fun canonicallyComposed(text: String): String

/** Unicode NFKC for width-insensitive quiz choices. */
expect fun compatibilityComposed(text: String): String
