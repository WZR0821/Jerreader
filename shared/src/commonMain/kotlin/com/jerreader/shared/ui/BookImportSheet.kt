package com.jerreader.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
        "支持 $JERREADER_COMIC_FORMATS。在这里导入的 EPUB、PDF 都按漫画阅读；文字书请先切到“书籍”再导入。不支持受 DRM 保护的漫画。"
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

/** The note under the transfer methods for 截图／图片 (2.6.0); iOS shows the same. */
const val SCREENSHOT_IMPORT_FOOTNOTE =
    "截图会按截图时间排好，自动裁掉状态栏、工具栏和黑边，跳过完全相同的图，黑屏的图（可能是禁止截图的 App）默认不收。确认后才生成漫画，之后还可以继续加到同一本。"

/**
 * The MIME types handed to the system document picker for [this] format on
 * [shelf] (2.5.0). Android's picker, like the iOS one, cannot hide other
 * files: it greys out everything whose type is not listed. Providers often
 * report AZW3 and MOBI as plain binary data and CBZ as a ZIP, so those are
 * let through too and the file's name decides afterwards
 * ([LibraryShelfPolicy.accepts]).
 */
fun LibraryImportChoice.mimeTypes(shelf: LibraryShelfKind): List<String> = when (this) {
    LibraryImportChoice.ALL -> LibraryShelfPolicy.importChoices(shelf)
        .filter { it.isInAll }
        .flatMap { it.mimeTypes(shelf) }
        .distinct()
    LibraryImportChoice.EPUB -> listOf("application/epub+zip")
    LibraryImportChoice.PDF -> listOf("application/pdf")
    LibraryImportChoice.WORD -> listOf("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    LibraryImportChoice.TXT -> listOf("text/plain")
    LibraryImportChoice.AZW3 -> listOf("application/vnd.amazon.mobi8-ebook", "application/octet-stream")
    LibraryImportChoice.MOBI -> listOf("application/x-mobipocket-ebook", "application/octet-stream")
    LibraryImportChoice.CBZ -> listOf("application/vnd.comicbook+zip", "application/x-cbz", "application/zip")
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
    onChoosePhotos: ((LibraryImportRequest) -> Unit)? = null
) {
    val colors = LocalJerreaderColors.current
    val choices = LibraryShelfPolicy.importChoices(shelf)
    var selectedId by rememberSaveable(shelf) { mutableStateOf(LibraryImportChoice.ALL.id) }
    val selected = LibraryImportChoice.fromId(selectedId)?.takeIf { it in choices } ?: LibraryImportChoice.ALL
    // iOS presents this sheet at the large detent with a visible grabber: the
    // format grid comes first, and at half height it pushed the "选择文档"
    // card below the fold. Skip the half-expanded state here as well.
    val sheetTop = pageSheetTop()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = PageSheetShape,
        // The grabber is drawn over the bar, as iOS does, instead of above it.
        dragHandle = null,
        containerColor = colors.canvas
    ) {
        Column(Modifier.pageSheetHeight(sheetTop)) {
            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                PageSheetGrabber()
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp)) {
                    Text("取消", style = MaterialTheme.typography.bodyLarge)
                }
                Text(shelf.importTitle, modifier = Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium)
            }
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, top = 6.3.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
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
                        Text("先选择文件格式", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "系统文件选择器里，其他格式的文件会变灰、不能选。",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.secondaryText
                        )
                        choices.chunked(3).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                row.forEach { format ->
                                    FormatButton(format, shelf, format == selected, Modifier.weight(1f)) {
                                        selectedId = format.id
                                    }
                                }
                                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }

                if (selected == LibraryImportChoice.SCREENSHOTS) {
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
                        description = "从系统“文件”、下载目录或云盘里一次选多张 PNG、JPEG 等图片。",
                        icon = JerreaderIcon.FOLDER,
                        showsDisclosure = true,
                        enabled = !isImporting,
                        onClick = { onChooseFile(selected.mimeTypes(shelf), LibraryImportRequest(shelf, selected)) }
                    )
                } else {
                    TransferMethodCard(
                        title = "选择${selected.filePickerTitle(shelf)}",
                        description = "从系统“文件”、下载目录、云盘或外接存储中选择。Jerreader只读取并复制一份到本地，不会改动或写回原文件；当前只能选${selected.filePickerDescription(shelf)}，其他格式会变灰。",
                        icon = JerreaderIcon.FOLDER,
                        showsDisclosure = true,
                        enabled = !isImporting,
                        onClick = { onChooseFile(selected.mimeTypes(shelf), LibraryImportRequest(shelf, selected)) }
                    )
                    TransferMethodCard(
                        title = "其他 App 与分享",
                        description = "在微信、浏览器、邮件或文件管理器收到支持的文档后，选择“用其他应用打开”或“分享”，再选Jerreader即可导入。",
                        icon = JerreaderIcon.DOWNLOAD
                    )
                    TransferMethodCard(
                        title = "电脑文件共享",
                        description = "用 USB 数据线连接电脑并选择“文件传输”，把文档复制到手机存储，然后在上方从系统“文件”里选择它。",
                        icon = JerreaderIcon.EXTERNAL_DRIVE
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    JerreaderGlyph(JerreaderIcon.INFO, colors.secondaryText, Modifier.padding(top = 1.dp).size(13.dp))
                    Text(
                        if (selected == LibraryImportChoice.SCREENSHOTS) SCREENSHOT_IMPORT_FOOTNOTE else libraryImportFootnote(shelf),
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
    val colors = LocalJerreaderColors.current
    val tint = if (isSelected) colors.onAccent else colors.accent
    Column(
        modifier.height(66.dp).clip(RoundedCornerShape(13.dp))
            .background(if (isSelected) colors.accent else colors.accentFill)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = "只选 ${format.accessibilityTitle(shelf)}"
                selected = isSelected
            },
        verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        JerreaderGlyph(format.icon, tint, Modifier.size(20.dp))
        Text(format.title, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tint)
    }
}

/** `.jerreaderPaperCard(padding: 16)` from iOS. */
@Composable
private fun ImportPaperCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = LocalJerreaderColors.current
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier.fillMaxWidth().clip(shape).background(colors.paper)
            .border(0.75.dp, colors.line, shape).padding(16.dp)
    ) { content() }
}

@Composable
private fun TransferMethodCard(
    title: String,
    description: String,
    icon: JerreaderIcon,
    showsDisclosure: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null
) {
    val colors = LocalJerreaderColors.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().alpha(if (enabled) 1f else .45f).clip(shape).background(colors.paper)
            .border(0.75.dp, colors.line, shape)
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            Modifier.size(44.dp).background(colors.accentFill, RoundedCornerShape(13.dp)),
            contentAlignment = Alignment.Center
        ) { JerreaderGlyph(icon, colors.accent, Modifier.size(22.dp)) }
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
