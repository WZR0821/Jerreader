package com.jerreader.shared.library

/**
 * Tags typed into one field: split at a comma (ASCII or full-width), the
 * enumeration comma 、 or a new line, trimmed, blanks dropped. The same
 * separators as iOS (2.10.0: batch organising used to miss 、).
 */
fun splitLibraryTags(text: String): List<String> =
    text.split(',', '，', '、', '\n').map(String::trim).filter(String::isNotBlank)
