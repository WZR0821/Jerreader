package com.jerreader.shared.domain

enum class BookFormat(val fileExtension: String) {
    EPUB("epub"),
    PDF("pdf"),
    DOCX("docx"),
    TXT("txt"),
    /** Comics (2.2.0): imported into a CBZ of their pages, as on iOS. */
    AZW3("azw3"),
    MOBI("mobi"),
    CBZ("cbz");

    /** AZW3, MOBI and CBZ are always comics; EPUB and PDF can be chosen as one. */
    val isComicFile: Boolean get() = this == AZW3 || this == MOBI || this == CBZ

    companion object {
        /** `sourceFormat` of a comic, as iOS `BookFormat.comic`. */
        const val COMIC_SOURCE_FORMAT = "comic"

        fun fromFileName(fileName: String): BookFormat? {
            val extension = fileName.substringAfterLast('.', missingDelimiterValue = "")
            return entries.firstOrNull { format ->
                format.fileExtension.equals(extension, ignoreCase = true)
            }
        }
    }
}
