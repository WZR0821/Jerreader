package com.jerreader.shared.library

import com.jerreader.shared.domain.BookFormat

/**
 * The shelf's two sections (2.5.0): 书籍 and 漫画. A book's section follows its
 * `sourceFormat` alone, so nothing in the database or on disk moves when a PDF
 * switches 按漫画阅读. iOS `LibraryShelfKind`; both sides run the cases in
 * shared/parity/library_shelf.json.
 */
enum class LibraryShelfKind(val storageValue: String) {
    BOOKS("books"),
    COMICS("comics");

    val other: LibraryShelfKind
        get() = if (this == BOOKS) COMICS else BOOKS

    /** The shelf switch: 书籍 / 漫画. */
    val title: String
        get() = if (this == BOOKS) "书籍" else "漫画"

    /** The grid's section title. */
    val allItemsTitle: String
        get() = if (this == BOOKS) "所有书籍" else "所有漫画"

    /** The first folder chip and the menu's "no folder" entry. */
    val allFolderTitle: String
        get() = if (this == BOOKS) "全部书籍" else "全部漫画"

    val noMatchTitle: String
        get() = if (this == BOOKS) "没有匹配的书籍" else "没有匹配的漫画"

    /** The empty shelf's button and the import sheet's title. */
    val importTitle: String
        get() = if (this == BOOKS) "导入书籍" else "导入漫画"

    val batchTitle: String
        get() = if (this == BOOKS) "批量整理书籍" else "批量整理漫画"

    val batchSelectionTitle: String
        get() = if (this == BOOKS) "选择书籍" else "选择漫画"

    val emptyTitle: String
        get() = if (this == BOOKS) "把下一本书放进来" else "把下一本漫画放进来"

    val emptyMessage: String
        get() = if (this == BOOKS) {
            "导入 EPUB、PDF、DOCX 或 TXT。"
        } else {
            "导入 AZW3、MOBI、CBZ，或一页一张图的 EPUB、PDF。"
        }

    companion object {
        /** Where the shelf remembers the section it showed last; the iOS UserDefaults key too. */
        const val STORAGE_KEY = "library.shelfKind"

        fun of(sourceFormat: String): LibraryShelfKind =
            if (sourceFormat.trim().equals(BookFormat.COMIC_SOURCE_FORMAT, ignoreCase = true)) COMICS else BOOKS

        fun fromStorage(raw: String?): LibraryShelfKind = entries.firstOrNull { it.storageValue == raw } ?: BOOKS
    }
}

/** A format button of the import sheet (2.5.0). iOS `LibraryImportChoice`. */
enum class LibraryImportChoice(val id: String, val title: String) {
    ALL("all", "全部"),
    EPUB("epub", "EPUB"),
    PDF("pdf", "PDF"),
    WORD("docx", "DOCX"),
    TXT("txt", "TXT"),
    AZW3("azw3", "AZW3"),
    MOBI("mobi", "MOBI"),
    CBZ("cbz", "CBZ"),
    /**
     * 截图成册 (2.6.0): pictures (several at a time, from the photos or
     * Files) made into a comic or added to one. Not a file format, so 全部
     * leaves it out.
     */
    SCREENSHOTS("screenshots", "截图／图片");

    /** Whether 全部 takes this format's files. */
    val isInAll: Boolean
        get() = this != ALL && this != SCREENSHOTS

    companion object {
        fun fromId(id: String): LibraryImportChoice? = entries.firstOrNull { it.id == id }
    }
}

/** What "+" was pressed for: the section it was on and the format chosen in the sheet. */
data class LibraryImportRequest(
    val shelf: LibraryShelfKind,
    val choice: LibraryImportChoice
) {
    /** An EPUB or PDF imported on 漫画 is read as a comic, as 漫画 did before 2.5.0. */
    val asComic: Boolean
        get() = LibraryShelfPolicy.importsAsComic(shelf)
}

/**
 * The shelf and import rules of 2.5.0 that both apps must agree on, kept free
 * of UI so shared/parity/library_shelf.json can run them on both sides.
 */
object LibraryShelfPolicy {
    /** The 格式 key of a comic whose library copy is the PDF itself. */
    const val COMIC_PDF_KEY = "comic-pdf"

    /** The 格式 key of a comic made into pictures (from AZW3, MOBI, CBZ or EPUB). */
    const val COMIC_IMAGES_KEY = "comic-images"

    private val formatOrder = listOf("epub", "pdf", "docx", "txt", COMIC_IMAGES_KEY, COMIC_PDF_KEY)

    /** The import sheet's buttons on [shelf], in order. */
    fun importChoices(shelf: LibraryShelfKind): List<LibraryImportChoice> = when (shelf) {
        LibraryShelfKind.BOOKS -> listOf(
            LibraryImportChoice.ALL,
            LibraryImportChoice.EPUB,
            LibraryImportChoice.PDF,
            LibraryImportChoice.WORD,
            LibraryImportChoice.TXT
        )
        LibraryShelfKind.COMICS -> listOf(
            LibraryImportChoice.ALL,
            LibraryImportChoice.EPUB,
            LibraryImportChoice.PDF,
            LibraryImportChoice.AZW3,
            LibraryImportChoice.MOBI,
            LibraryImportChoice.CBZ,
            LibraryImportChoice.SCREENSHOTS
        )
    }

    /** The file name extensions [choice] takes on [shelf], lower case. */
    fun acceptedExtensions(choice: LibraryImportChoice, shelf: LibraryShelfKind): List<String> = when (choice) {
        LibraryImportChoice.ALL -> importChoices(shelf)
            .filter { it.isInAll }
            .flatMap { acceptedExtensions(it, shelf) }
        LibraryImportChoice.EPUB -> listOf("epub")
        LibraryImportChoice.PDF -> listOf("pdf")
        LibraryImportChoice.WORD -> listOf("docx")
        LibraryImportChoice.TXT -> listOf("txt", "text")
        LibraryImportChoice.AZW3 -> listOf("azw3")
        LibraryImportChoice.MOBI -> listOf("mobi")
        LibraryImportChoice.CBZ -> listOf("cbz")
        LibraryImportChoice.SCREENSHOTS -> listOf("png", "jpg", "jpeg", "webp", "heic", "heif", "gif", "bmp")
    }

    /**
     * Whether a picked file's name fits [choice]. Android's picker can only
     * let AZW3 and MOBI through as unknown binary data, so the name decides;
     * iOS asks the same question of a file its picker already filtered.
     */
    fun accepts(choice: LibraryImportChoice, shelf: LibraryShelfKind, fileName: String): Boolean {
        val extension = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return extension.isNotEmpty() && extension in acceptedExtensions(choice, shelf)
    }

    /** "这不是 AZW3 文件，请重新选择。" */
    fun wrongFileMessage(choice: LibraryImportChoice, shelf: LibraryShelfKind): String {
        if (choice == LibraryImportChoice.SCREENSHOTS) return "这不是图片文件，请重新选择。"
        val names = if (choice == LibraryImportChoice.ALL) {
            val titles = importChoices(shelf).filter { it.isInAll }.map { it.title }
            titles.dropLast(1).joinToString("、") + " 或 " + titles.last()
        } else {
            choice.title
        }
        return "这不是 $names 文件，请重新选择。"
    }

    /** An EPUB or PDF picked on 漫画 is read as a comic. */
    fun importsAsComic(shelf: LibraryShelfKind): Boolean = shelf == LibraryShelfKind.COMICS

    /** The key of the ⋯ menu's 格式 filter for a book. */
    fun formatKey(sourceFormat: String, libraryFileName: String): String {
        val format = sourceFormat.trim().lowercase()
        if (format == BookFormat.COMIC_SOURCE_FORMAT) {
            return if (libraryFileName.lowercase().endsWith(".pdf")) COMIC_PDF_KEY else COMIC_IMAGES_KEY
        }
        return if (format == "text") "txt" else format
    }

    fun formatLabel(key: String): String = when (key) {
        "epub" -> "EPUB"
        "pdf", COMIC_PDF_KEY -> "PDF"
        "docx" -> "DOCX"
        "txt" -> "TXT"
        COMIC_IMAGES_KEY -> "AZW3、MOBI、CBZ、EPUB"
        else -> key.uppercase()
    }

    /**
     * The 格式 group of the ⋯ menu: the keys this section holds, in a fixed
     * order, and none at all when there are fewer than two to choose between.
     */
    fun formatOptions(keys: Collection<String>): List<String> {
        val distinct = keys.toSet()
        if (distinct.size < 2) return emptyList()
        return distinct.sortedWith(
            compareBy<String>({ key -> formatOrder.indexOf(key).let { if (it < 0) Int.MAX_VALUE else it } }, { it })
        )
    }

    /** 漫画里有 N 个结果: shown only when this section found nothing and the other did. */
    fun searchHint(shelf: LibraryShelfKind, currentCount: Int, otherCount: Int): String? =
        if (currentCount == 0 && otherCount > 0) "${shelf.other.title}里有 $otherCount 个结果" else null

    /**
     * 这本是图片版，已放进漫画: an EPUB imported on 书籍, not chosen as a comic,
     * that the importer found to be one page per picture.
     */
    fun importNotice(
        shelfAtImport: LibraryShelfKind,
        chosenAsComic: Boolean,
        sourceFileName: String,
        importedSourceFormat: String
    ): String? {
        val extension = sourceFileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        val becameComic = LibraryShelfKind.of(importedSourceFormat) == LibraryShelfKind.COMICS
        return if (shelfAtImport == LibraryShelfKind.BOOKS && !chosenAsComic && extension == "epub" && becameComic) {
            "这本是图片版，已放进漫画"
        } else {
            null
        }
    }

    /** 已移到漫画 / 已移到书籍, once 按漫画阅读 moved a PDF to the other section. */
    fun moveNotice(fromSourceFormat: String, toSourceFormat: String): String? {
        val to = LibraryShelfKind.of(toSourceFormat)
        return if (LibraryShelfKind.of(fromSourceFormat) == to) null else "已移到${to.title}"
    }
}
