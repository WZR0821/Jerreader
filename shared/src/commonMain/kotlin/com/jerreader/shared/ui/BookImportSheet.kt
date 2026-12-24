package com.jerreader.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jerreader.shared.library.ImportFileCheck
import com.jerreader.shared.library.LibraryImportChoice
import com.jerreader.shared.library.LibraryImportRequest
import com.jerreader.shared.library.LibraryShelfKind
import com.jerreader.shared.library.LibraryShelfPolicy

/** The comic formats as the import sheet and the guide name them; iOS `JerreaderFormatCopy.comicFormats`. */
const val JERREADER_COMIC_FORMATS = "AZW3、MOBI、CBZ，以及一页一张图的 EPUB 和扫描版 PDF"

/** The import sheet's footnote for each section (2.5.0); iOS `JerreaderFormatCopy.importFootnote(for:)`. */
fun libraryImportFootnote(shelf: LibraryShelfKind): String = when (shelf) {
    LibraryShelfKind.BOOKS ->
        "支持 EPUB、PDF、DOCX 和 TXT；扫描 PDF 可按需使用本机 OCR。漫画请先切到“漫画”再导入。不支持受 DRM 保护的书籍、旧式 .doc 或整本上传翻译。"
    LibraryShelfKind.COMICS ->
        "支持 $JERREADER_COMIC_FORMATS。在这里导入的 EPUB、PDF 都按漫画阅读；文字书请先切到“小说”再导入。不支持受 DRM 保护的漫画。"
}

/** Shared icon keys; the iOS import sheet uses the same ones. */
val LibraryImportChoice.icon: JerreaderIcon
    get() = when (this) {
        LibraryImportChoice.ALL -> JerreaderIcon.GRID
        LibraryImportChoice.EPUB -> JerreaderIcon.BOOKS
        LibraryImportChoice.PDF -> JerreaderIcon.DOC_PDF
        LibraryImportChoice.WORD -> JerreaderIcon.DOC_WORD
        LibraryImportChoice.TXT -> JerreaderIcon.DOC_PLAIN
        LibraryImportChoice.AZW3, LibraryImportChoice.MOBI -> JerreaderIcon.BOOK_CLOSED
        LibraryImportChoice.CBZ -> JerreaderIcon.PHOTO_FILLED
        LibraryImportChoice.SCREENSHOTS -> JerreaderIcon.PHOTO
    }

/**
 * The line under the format buttons (2.10.0 R2, R1-导入-2). The system picker on Android no longer hides
 * other files (it lists everything that might be the format, plain binary data included), so it no longer
 * says they are greyed out; what is picked is checked and refused with a reason. iOS shows the same line.
 */
const val IMPORT_PICKER_NOTE = "选到不支持的文件时会提示，不会导入。"

/** The note under the transfer methods for 截图／图片 (2.6.0); iOS shows the same. */
const val SCREENSHOT_IMPORT_FOOTNOTE =
    "截图会按截图时间排好，自动裁掉状态栏、工具栏和黑边，跳过完全相同的图，黑屏的图（可能是禁止截图的 App）默认不收。确认后才生成漫画，之后还可以继续加到同一本。"

/**
 * 拍照扫描 (2.10.0 R5): the format button beside 截图／图片, and what it offers. It is not a file format, so it is not a
 * [LibraryImportChoice]; the sheet keeps it as its own selection. iOS shows the same button, cards and note.
 */
const val PHOTO_SCAN_CHOICE_ID = "photoScan"
const val PHOTO_SCAN_CHOICE_TITLE = "拍照扫描"

/** The note under the transfer methods for 拍照扫描; the words are iOS's (it also says what the cloud看图辅助 sends). */
const val PHOTO_SCAN_IMPORT_FOOTNOTE =
    "照片在本机处理，生成漫画后即删。打开“云端看图辅助”后，自动找边拿不准的照片才会发缩小图给你配置的看图模型。"

/** The two ways to bring photos in: the system camera (hidden without a camera) and the album. */
class PhotoScanImportActions(
    val canTakePhoto: Boolean,
    val onTakePhoto: () -> Unit,
    val onChooseFromAlbum: () -> Unit
)

/** Plain binary data: what many providers report for a book whose type they do not know. */
const val IMPORT_MIME_BINARY = "application/octet-stream"
const val IMPORT_MIME_ZIP = "application/zip"
const val IMPORT_MIME_ZIP_WINDOWS = "application/x-zip-compressed"

/**
 * The MIME types handed to the system document picker for [this] format on
 * [shelf]. Android's picker, like the iOS one, cannot hide other files: it
 * greys out everything whose type is not listed, and providers often report
 * a book as plain binary data, or EPUB, DOCX and CBZ (which are ZIP files) as
 * a ZIP. So every format lists its own types and [IMPORT_MIME_BINARY]; the
 * ZIP formats add the two ZIP types (2.10.0 §2.5). What is picked is then
 * checked by its name and its first bytes ([ImportFileCheck]).
 */
fun LibraryImportChoice.preciseTypes(shelf: LibraryShelfKind): List<String> =
    mimeTypes(shelf).filterNot { it == IMPORT_MIME_BINARY || it == IMPORT_MIME_ZIP || it == IMPORT_MIME_ZIP_WINDOWS }

fun LibraryImportChoice.mimeTypes(shelf: LibraryShelfKind): List<String> = when (this) {
    LibraryImportChoice.ALL -> LibraryShelfPolicy.importChoices(shelf)
        .filter { it.isInAll }
        .flatMap { it.mimeTypes(shelf) }
        .distinct()
    LibraryImportChoice.EPUB -> listOf("application/epub+zip", IMPORT_MIME_BINARY, IMPORT_MIME_ZIP, IMPORT_MIME_ZIP_WINDOWS)
    LibraryImportChoice.PDF -> listOf("application/pdf", IMPORT_MIME_BINARY)
    LibraryImportChoice.WORD -> listOf(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        IMPORT_MIME_BINARY, IMPORT_MIME_ZIP, IMPORT_MIME_ZIP_WINDOWS
    )
    LibraryImportChoice.TXT -> listOf("text/plain", IMPORT_MIME_BINARY)
    LibraryImportChoice.AZW3 -> listOf("application/vnd.amazon.mobi8-ebook", IMPORT_MIME_BINARY)
    LibraryImportChoice.MOBI -> listOf("application/x-mobipocket-ebook", IMPORT_MIME_BINARY)
    LibraryImportChoice.CBZ -> listOf(
        "application/vnd.comicbook+zip", "application/x-cbz",
        IMPORT_MIME_ZIP, IMPORT_MIME_ZIP_WINDOWS, IMPORT_MIME_BINARY
    )
    LibraryImportChoice.SCREENSHOTS -> listOf("image/*")
}

private fun LibraryImportChoice.filePickerTitle(shelf: LibraryShelfKind): String = when (this) {
    LibraryImportChoice.ALL -> if (shelf == LibraryShelfKind.BOOKS) "文档" else "漫画文件"
    else -> " $title 文件"
}

private fun LibraryImportChoice.filePickerDescription(shelf: LibraryShelfKind): String = when (this) {
    LibraryImportChoice.ALL ->
        if (shelf == LibraryShelfKind.BOOKS) "EPUB、PDF、DOCX 或 TXT 文件" else "AZW3、MOBI、CBZ，或一页一张图的 EPUB、PDF"
    LibraryImportChoice.EPUB, LibraryImportChoice.PDF ->
        if (shelf == LibraryShelfKind.COMICS) "$title 漫画" else "$title 文件"
    else -> "$title 文件"
}

private fun LibraryImportChoice.accessibilityTitle(shelf: LibraryShelfKind): String = when {
    this == LibraryImportChoice.SCREENSHOTS -> "截图或图片"
    this != LibraryImportChoice.ALL -> "$title 文件"
    shelf == LibraryShelfKind.BOOKS -> "支持的全部格式"
    else -> "支持的全部漫画格式"
}

/**
 * Android port of the iOS `BookImportOptionsView` (2.5.0): the formats of
 * the section "+" was pressed on, then the system picker limited to the
 * chosen one. Layout, sizes and copy follow iOS; only the two cards that
 * describe platform features say what Android offers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookImportOptionsSheet(
    shelf: LibraryShelfKind,
    isImporting: Boolean,
    onDismiss: () -> Unit,
    /** The picker's types and what was asked for: the section and the format. */
    onChooseFile: (mimeTypes: List<String>, request: LibraryImportRequest) -> Unit,
    /**
     * 截图／图片 (2.6.0): the system photo picker, several pictures at once.
     * Null hides that card (Files is still offered).
     */
    onChoosePhotos: ((LibraryImportRequest) -> Unit)? = null,
    /**
     * 只看指定格式 (2.10.0 §2.5): the app lists the chosen folder's files of
     * the chosen format, so only those can be picked. Null hides the switch.
     */
    onChooseFolder: ((LibraryImportRequest) -> Unit)? = null,
    /** What the folder list above this page is showing; null while it is closed. */
    folderRequest: LibraryImportRequest? = null,
    /** Whether the page opens on 只看指定格式. */
    initialDirectoryMode: () -> Boolean = { false },
    /** 截图／图片: every picture of one folder. Null hides the card. */
    onChooseScreenshotFolder: (() -> Unit)? = null,
    /** 拍照扫描 (2.10.0 R5), on 漫画 only; null hides the button. */
    photoScan: PhotoScanImportActions? = null,
    /**
     * 2.10.0 R2 (R1-导入-1): why the file just picked cannot be imported, said under the formats
     * while this page stays open; null for none. [onClearImportProblem] is told when another format is chosen.
     */
    importProblem: String? = null,
    onClearImportProblem: () -> Unit = {},
    onSelectShelf: ((LibraryShelfKind) -> Unit)? = null
) {
    val colors = LocalJerreaderColors.current
    val choices = LibraryShelfPolicy.importChoices(shelf)
    var selectedId by rememberSaveable(shelf) { mutableStateOf(LibraryImportChoice.ALL.id) }
    var directory by rememberSaveable { mutableStateOf(initialDirectoryMode()) }
    val browsing = directory && onChooseFolder != null
    // A format changed on the folder list is the one selected here too, as on iOS.
    LaunchedEffect(folderRequest) {
        if (folderRequest != null && folderRequest.shelf == shelf) selectedId = folderRequest.choice.id
    }
    val columns = if ((LocalHomeWindowDensity.current ?: LocalDensity.current).fontScale >= 28f / 17f) 1 else 3
    val selected = LibraryImportChoice.fromId(selectedId)?.takeIf { it in choices } ?: LibraryImportChoice.ALL
    val photoScanOffered = photoScan != null && shelf == LibraryShelfKind.COMICS
    val isPhotoScan = photoScanOffered && selectedId == PHOTO_SCAN_CHOICE_ID
    // iOS presents this sheet at the large detent with a visible grabber: the
    // format grid comes first, and at half height it pushed the "选择文档"
    // card below the fold. Skip the half-expanded state here as well.
    JerreaderSheetDialog(
        title = shelf.importTitle,
        onDismiss = onDismiss,
        allowMedium = false,
        actionLabel = null,
        leadingLabel = "取消"
    ) {
        run {
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, top = 6.3.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                // iOS: a plain segmented picker here, without the shelf switch's icons.
                if (onSelectShelf != null) JerreaderPillPicker(
                    options = LibraryShelfKind.entries.map {
                        JerreaderPillOption(it, it.title, testTag = "library.shelfKind.${it.storageValue}")
                    },
                    selected = shelf,
                    onSelect = {
                        onClearImportProblem()
                        onSelectShelf(it)
                    }
                )
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(
                        if (shelf == LibraryShelfKind.BOOKS) "选择文档的传输方式" else "选择漫画的传输方式",
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        if (shelf == LibraryShelfKind.BOOKS) {
                            "所有方式都只会将书籍复制或转换到Jerreader的本地空间，不会自动上传。"
                        } else {
                            "所有方式都只会将漫画复制或转换到Jerreader的本地空间，不会自动上传。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondaryText
                    )
                }

                ImportPaperCard {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (onChooseFolder != null) JerreaderPillPicker(
                        options = listOf(JerreaderPillOption(false, "系统文件"), JerreaderPillOption(true, "只看指定格式")),
                        selected = directory,
                        onSelect = { directory = it }
                    )
                        Text("先选择文件格式", style = MaterialTheme.typography.titleMedium)
                        Text(
                            IMPORT_PICKER_NOTE,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.secondaryText
                        )
                        if (!browsing && !isPhotoScan && selected != LibraryImportChoice.SCREENSHOTS) Text(
                            "可多选文件。多选时逐本导入，完成后显示结果，不自动打开。",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.secondaryText
                        )
                        // A pick that cannot be imported: said here, on the page that stays open for another.
                        if (importProblem != null) Text(
                            importProblem,
                            modifier = Modifier.fillMaxWidth().testTag("import-pick-problem")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.error
                        )
                        // 拍照扫描 goes last, beside 截图／图片.
                        val cells = buildList<LibraryImportChoice?> {
                            addAll(choices)
                            if (photoScanOffered) add(null)
                        }
                        cells.chunked(columns).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                row.forEach { format ->
                                    if (format == null) {
                                        FormatCell(
                                            title = PHOTO_SCAN_CHOICE_TITLE,
                                            icon = JerreaderIcon.PHOTO_FILLED,
                                            description = "只选 $PHOTO_SCAN_CHOICE_TITLE",
                                            isSelected = isPhotoScan,
                                            modifier = Modifier.weight(1f).testTag("import.photoScan"),
                                            // 2.10.0 (A2): iOS draws `camera` here.
                                            glyph = { tint, mod -> JerreaderCameraGlyph(tint, mod) }
                                        ) {
                                            selectedId = PHOTO_SCAN_CHOICE_ID
                                            if (importProblem != null) onClearImportProblem()
                                        }
                                    } else {
                                        FormatButton(format, shelf, format == selected && !isPhotoScan, Modifier.weight(1f)) {
                                            selectedId = format.id
                                            onClearImportProblem()
                                            if (!isImporting && format != LibraryImportChoice.ALL && format != LibraryImportChoice.SCREENSHOTS) {
                                                val request = LibraryImportRequest(shelf, format)
                                                if (browsing) onChooseFolder?.invoke(request)
                                                else onChooseFile(format.preciseTypes(shelf), request)
                                            }
                                        }
                                    }
                                }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }

                if (isPhotoScan) {
                    // 拍照扫描 (2.10.0 R5): the camera and the album; what comes back is checked on 校对照片.
                    if (photoScan.canTakePhoto) {
                        TransferMethodCard(
                            title = "拍照",
                            description = "用系统相机一张张拍书页，拍完回到校对页，可以继续拍。",
                            icon = JerreaderIcon.PHOTO_FILLED,
                            // iOS draws `camera` and `photo.on.rectangle` through its SF fallback, which takes no
                            // accent: both are black (the text colour) there.
                            glyph = { _, mod -> JerreaderCameraGlyph(MaterialTheme.colorScheme.onSurface, mod) },
                            showsDisclosure = true,
                            enabled = !isImporting,
                            tag = "photoScan.source.camera",
                            onClick = photoScan.onTakePhoto
                        )
                    }
                    TransferMethodCard(
                        title = "从相册选择",
                        description = "一次选最多 100 张书页照片，自动找出页面并矫正。不需要相册权限，不会改动原照片。",
                        icon = JerreaderIcon.PHOTO,
                        iconTint = MaterialTheme.colorScheme.onSurface,
                        showsDisclosure = true,
                        enabled = !isImporting,
                        tag = "photoScan.source.library",
                        onClick = photoScan.onChooseFromAlbum
                    )
                } else if (selected == LibraryImportChoice.SCREENSHOTS) {
                    // 截图成册 (2.6.0): several pictures, from the photos or Files.
                    if (onChoosePhotos != null) {
                        TransferMethodCard(
                            title = "从相册选择截图",
                            description = "用系统照片选择器一次选多张，不需要相册权限。Jerreader只读取所选图片，不会改动原图。",
                            icon = JerreaderIcon.PHOTO_FILLED,
                            showsDisclosure = true,
                            enabled = !isImporting,
                            onClick = { onChoosePhotos(LibraryImportRequest(shelf, selected)) }
                        )
                    }
                    TransferMethodCard(
                        title = "从文件选择图片",
                        description = "从“文件”、下载目录或云盘里一次选多张 PNG、JPEG 等图片。",
                        icon = JerreaderIcon.FOLDER,
                        showsDisclosure = true,
                        enabled = !isImporting,
                        onClick = { onChooseFile(selected.mimeTypes(shelf), LibraryImportRequest(shelf, selected)) }
                    )
                    if (onChooseScreenshotFolder != null) {
                        TransferMethodCard(
                            title = "选择整个文件夹",
                            description = "收下文件夹里的全部图片，按文件名排好。只读取，不会改动文件夹里的文件。",
                            icon = JerreaderIcon.FOLDER,
                            showsDisclosure = true,
                            enabled = !isImporting,
                            onClick = onChooseScreenshotFolder
                        )
                    }
                } else {
                    TransferMethodCard(
                        title = if (browsing) "浏览文件夹" else "选择${selected.filePickerTitle(shelf)}",
                        description = if (browsing) {
                            "选择并授权一个文件夹，按格式查找文件。可以包含子文件夹，选中的文件会复制到本机。"
                        } else {
                            "从“文件”、云盘、下载目录或外接存储中选择。系统会交给Jerreader一个只读副本，不会直接打开或写回原文件；当前支持${selected.filePickerDescription(shelf)}；$IMPORT_PICKER_NOTE"
                        },
                        icon = JerreaderIcon.FOLDER,
                        showsDisclosure = true,
                        enabled = !isImporting,
                        onClick = {
                            val request = LibraryImportRequest(shelf, selected)
                            if (browsing) onChooseFolder?.invoke(request)
                            else onChooseFile(selected.preciseTypes(shelf), request)
                        }
                    )
                    TransferMethodCard(
                        title = "兼容模式", description = "包含类型未知的文件，导入前仍会检查格式及内容。",
                        icon = JerreaderIcon.FOLDER, showsDisclosure = true, enabled = !isImporting,
                        onClick = { onChooseFile(listOf("*/*"), LibraryImportRequest(shelf, selected)) }
                    )
                    TransferMethodCard(
                        title = "其他 App 与分享",
                        description = "在微信、浏览器、邮件或文件管理器收到支持的文档后，选择“用其他应用打开”或“分享”，再选 Jerreader 即可导入。",
                        icon = JerreaderIcon.DOWNLOAD
                    )
                    TransferMethodCard(
                        title = "电脑文件共享",
                        description = "用 USB 数据线连接电脑并选择“文件传输”，把文档复制到手机存储，然后在上方从“文件”里选择它。",
                        icon = JerreaderIcon.EXTERNAL_DRIVE
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    JerreaderGlyph(JerreaderIcon.INFO, colors.secondaryText, Modifier.padding(top = 1.dp).size(13.dp))
                    Text(
                        when {
                            isPhotoScan -> PHOTO_SCAN_IMPORT_FOOTNOTE
                            selected == LibraryImportChoice.SCREENSHOTS -> SCREENSHOT_IMPORT_FOOTNOTE
                            else -> libraryImportFootnote(shelf)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.secondaryText
                    )
                }
            }
        }
    }
}

@Composable
private fun FormatButton(
    format: LibraryImportChoice,
    shelf: LibraryShelfKind,
    isSelected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    FormatCell(format.title, format.icon, "只选 ${format.accessibilityTitle(shelf)}", isSelected, modifier, onClick = onClick)
}

@Composable
private fun FormatCell(
    title: String,
    icon: JerreaderIcon,
    description: String,
    isSelected: Boolean,
    modifier: Modifier,
    glyph: (@Composable (Color, Modifier) -> Unit)? = null,
    onClick: () -> Unit
) {
    val colors = LocalJerreaderColors.current
    val tint = if (isSelected) colors.onAccent else colors.accent
    Column(
        modifier.jerreaderCardClickable(onClick = onClick).height(66.dp).clip(RoundedCornerShape(13.dp))
            .background(if (isSelected) colors.accent else colors.accentFill)
            .semantics {
                contentDescription = description
                selected = isSelected
            },
        verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (glyph != null) glyph(tint, Modifier.size(20.dp)) else JerreaderGlyph(icon, tint, Modifier.size(20.dp))
        Text(title, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tint)
    }
}

/** `.jerreaderPaperCard(padding: 16)` from iOS. */
@Composable
private fun ImportPaperCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.fillMaxWidth().jerreaderPaperCard().padding(16.dp)) { content() }
}

@Composable
private fun TransferMethodCard(
    title: String,
    description: String,
    icon: JerreaderIcon,
    showsDisclosure: Boolean = false,
    enabled: Boolean = true,
    tag: String? = null,
    onClick: (() -> Unit)? = null,
    /** Replaces [icon]'s glyph (a picture the shared set lacks); gets the icon box's tint. */
    glyph: (@Composable (Color, Modifier) -> Unit)? = null,
    /** The glyph's colour when it is not the accent. */
    iconTint: Color? = null
) {
    val colors = LocalJerreaderColors.current
    Row(
        Modifier.fillMaxWidth().then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .then(if (onClick != null) Modifier.jerreaderCardClickable(enabled = enabled, onClick = onClick) else Modifier)
            .alpha(if (enabled) 1f else .45f).jerreaderPaperCard()
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            Modifier.size(44.dp).background(colors.accentFill, RoundedCornerShape(13.dp)),
            contentAlignment = Alignment.Center
        ) {
            val glyphTint = iconTint ?: colors.accent
            if (glyph != null) glyph(glyphTint, Modifier.size(22.dp)) else JerreaderGlyph(icon, glyphTint, Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText)
        }
        if (showsDisclosure) {
            JerreaderGlyph(
                JerreaderIcon.CHEVRON_RIGHT,
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f),
                Modifier.padding(top = 15.dp).size(13.dp)
            )
        }
    }
}
