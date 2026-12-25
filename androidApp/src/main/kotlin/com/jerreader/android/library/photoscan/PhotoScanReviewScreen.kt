package com.jerreader.android.library.photoscan

import com.jerreader.shared.ui.storePanel
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.BoxWithConstraints
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jerreader.shared.scan.PhotoScanPage
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.jerreader.shared.ui.GlassBarTextButton
import com.jerreader.shared.ui.JerreaderCameraGlyph
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderRotateRightGlyph
import com.jerreader.shared.ui.JerreaderActionSheetDialog
import com.jerreader.shared.ui.jerreaderCardClickable
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderPrimaryButton
import com.jerreader.shared.ui.LocalJerreaderColors
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The photo scan's pages over the shelf (2.10.0 R5): 校对照片 and 调整边框, and 添加照片's source choice.
 * Nothing shows while idle. The review page stays under 截图成册's pages once 继续 hands the batch over,
 * so cancelling there lands back on it.
 */
@Composable
fun PhotoScanScreen(
    model: PhotoScanViewModel,
    onContinue: () -> Unit,
    onTakePhoto: () -> Unit,
    onChooseFromAlbum: () -> Unit,
    canTakePhoto: Boolean
) {
    val route = model.route
    if (route == PhotoScanViewModel.Route.Idle) return
    val colors = LocalJerreaderColors.current
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.canvas)
            // Touches stop here; the shelf underneath takes none.
            .pointerInput(Unit) { detectTapGestures { } }
    ) {
        when (route) {
            is PhotoScanViewModel.Route.Frame -> {
                val input = route.input
                if (input == null) {
                    Box(
                        Modifier.fillMaxSize().background(Color.Black).testTag("library-photo-frame"),
                        contentAlignment = Alignment.Center
                    ) { CircularProgressIndicator(color = Color.White) }
                    BackHandler(onBack = model::cancelFrame)
                } else {
                    PhotoScanFrameEditor(input = input, onCancel = model::cancelFrame, onDone = model::finishFrame)
                }
            }
            PhotoScanViewModel.Route.Review -> {
                // While 截图成册's pages are on top they take the back gesture themselves.
                if (!model.isHandedOver) BackHandler(onBack = model::requestBack)
                PhotoScanReviewPage(model, onContinue, canTakePhoto)
            }
            PhotoScanViewModel.Route.Idle -> Unit
        }
    }
    if (model.isChoosingSource) {
        PhotoScanSourceSheet(
            canTakePhoto = canTakePhoto,
            onDismiss = { model.isChoosingSource = false },
            onTakePhoto = { model.isChoosingSource = false; onTakePhoto() },
            onChooseFromAlbum = { model.isChoosingSource = false; onChooseFromAlbum() }
        )
    }
    if (model.isConfirmingDiscard) {
        com.jerreader.shared.ui.JerreaderAlertDialog(
            onDismissRequest = { model.isConfirmingDiscard = false },
            title = { Text("放弃这批照片？") },
            text = { Text("已处理的页面会丢掉，原照片不受影响。") },
            confirmButton = {
                TextButton(onClick = model::discardBatch, modifier = Modifier.testTag("photoScan.discard")) {
                    Text("放弃", color = LocalJerreaderColors.current.destructive)
                }
            },
            dismissButton = { TextButton(onClick = { model.isConfirmingDiscard = false }) { Text("继续编辑") } }
        )
    }
}

/** 拍照 / 从相册选择 (`photoScan.source.camera`, `photoScan.source.library`); 拍照 is hidden without a camera. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoScanSourceSheet(
    canTakePhoto: Boolean,
    onDismiss: () -> Unit,
    onTakePhoto: () -> Unit,
    onChooseFromAlbum: () -> Unit
) {
    JerreaderActionSheetDialog(onDismiss = onDismiss) {
        val scroll = rememberScrollState()
        Column(
            // Scrolls only when it must, so a pull on a row still pulls the card down.
            Modifier.fillMaxWidth().verticalScroll(scroll, enabled = scroll.maxValue > 0)
                .padding(bottom = 12.dp).testTag("photoScan.source"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                GlassBarTextButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.CenterStart).testTag("photoScan.source.cancel")
                )
                Text("添加照片", modifier = Modifier.align(Alignment.Center),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
            }
            if (canTakePhoto) {
                PhotoScanChoiceRow(
                    title = "拍照",
                    detail = "用系统相机拍一张，回到这一页后可以继续拍。",
                    icon = JerreaderIcon.PHOTO_FILLED,
                    tag = "photoScan.source.camera",
                    onClick = onTakePhoto,
                    glyph = { tint, mod -> JerreaderCameraGlyph(tint, mod) }
                )
            }
            PhotoScanChoiceRow(
                title = "从相册选择",
                detail = "一次选多张，不需要相册权限。",
                icon = JerreaderIcon.PHOTO,
                tag = "photoScan.source.library",
                onClick = onChooseFromAlbum
            )
        }
    }
}

@Composable
private fun PhotoScanChoiceRow(
    title: String,
    detail: String,
    icon: JerreaderIcon,
    tag: String,
    onClick: () -> Unit,
    glyph: (@Composable (Color, Modifier) -> Unit)? = null
) {
    val colors = LocalJerreaderColors.current
    // iOS `PhotoScanSourceRow`: a light accent wash with no outline, a 36pt icon block.
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .jerreaderCardClickable(onClick = onClick)
            .clip(shape)
            .background(colors.accentFill.copy(alpha = colors.accentFill.alpha * 0.35f))
            .padding(14.dp)
            .testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(36.dp).background(colors.accentFill, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            if (glyph != null) glyph(colors.accent, Modifier.size(20.dp)) else JerreaderGlyph(icon, colors.accent, Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.secondaryText)
        }
        JerreaderGlyph(JerreaderIcon.CHEVRON_RIGHT, colors.secondaryText, Modifier.size(13.dp))
    }
}

/** 校对照片 (page id `library-photo-review`). */
@Composable
private fun PhotoScanReviewPage(model: PhotoScanViewModel, onContinue: () -> Unit, canTakePhoto: Boolean) {
    val colors = LocalJerreaderColors.current
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("library-photo-review")
    ) {
        Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 6.dp)) {
            // 2.10.0 (A2): iOS 26's bar buttons are glass capsules (返回 at the start, 继续 at the end).
            GlassBarTextButton(
                text = "返回",
                onClick = model::requestBack,
                modifier = Modifier.align(Alignment.CenterStart).testTag("photoScan.back")
            )
            Text("校对照片", modifier = Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
            GlassBarTextButton(
                text = "继续",
                onClick = onContinue,
                enabled = model.canContinue,
                emphasized = true,
                modifier = Modifier.align(Alignment.CenterEnd).testTag("photoScan.continue")
            )
        }
        if (model.isRunning && model.total > 0) {
            // iOS: a paper card, the count in semibold body text over a 4-high bar.
            PhotoScanProgressCard(
                text = model.progressLabel,
                fraction = model.fraction
            )
        } else if (model.isReading) {
            // The pictures are being handed over and copied: no "还没有照片", an unfilled bar.
            PhotoScanProgressCard(text = "正在读取照片…", fraction = null)
        }
        val unreadable = model.unreadable
        if (unreadable > 0 || model.notice != null) {
            // The pictures that could not be opened come first, above the 建议调整 banner. They stay on the page
            // like iOS's (no tap to dismiss); the next add or an emptied batch clears them.
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (unreadable > 0) PhotoScanNoticeLine("有 $unreadable 张图片打不开，已跳过。", "photoScan.unreadable")
                model.notice?.let { PhotoScanNoticeLine(it, "photoScan.notice") }
            }
        }
        val attention = model.attentionCount
        if (attention > 0) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.vermilion.copy(alpha = .12f))
                    .padding(12.dp)
                    .testTag("photoScan.attentionBanner"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                JerreaderGlyph(JerreaderIcon.WARNING, colors.vermilion, Modifier.size(16.dp))
                Text(
                    "有 $attention 页建议调整边框或重拍",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.vermilion
                )
            }
        }
        val preview = model.analysisPreview
        if (model.pages.isEmpty() && preview != null) {
            PhotoScanPreview(preview, Modifier.weight(1f))
        } else if (model.pages.isEmpty() && !model.isProcessing) {
            // iOS: at the top of the page, 80 under what is above it.
            Box(Modifier.weight(1f).fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 92.dp), contentAlignment = Alignment.TopCenter) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("还没有照片", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "点下面的“添加照片”，拍照或从相册选书页。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondaryText,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                // iOS: one column at the accessibility text sizes.
                columns = GridCells.Fixed(if (LocalConfiguration.current.fontScale >= 28f / 17f) 1 else 2),
                state = model.reviewGrid,
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("photoScan.grid"),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(model.pages, key = { it.id }) { page ->
                    val number = model.pages.indexOfFirst { it.id == page.id } + 1
                    PhotoScanCard(
                        page = page,
                        number = number,
                        original = if (number <= 2 && page.isProcessing && page.outputPath == null)
                            model.photoForReview(page.photoId)?.file else null,
                        onRotate = { model.rotate(page.id) },
                        onFrame = { model.openFrame(page.id) },
                        onDelete = { model.delete(page.id) }
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            // Like iOS's borderedProminent: the filled accent capsule with “+”.
            JerreaderPrimaryButton(
                text = "添加照片",
                onClick = { model.isChoosingSource = true },
                modifier = Modifier.testTag("photoScan.addMore"),
                icon = JerreaderIcon.PLUS,
                enabled = !model.isFull,
                // iOS: a 48 label frame inside borderedProminent's own padding is 62 high
                // (measured on the 12-11 shot), without a shadow.
                height = 62.dp,
                glow = false
            )
        }
    }
}

@Composable
private fun PhotoScanNoticeLine(text: String, tag: String) {
    val colors = LocalJerreaderColors.current
    Row(Modifier.testTag(tag), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        JerreaderGlyph(JerreaderIcon.INFO, colors.secondaryText, Modifier.padding(top = 1.dp).size(14.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = colors.secondaryText)
    }
}

/** iOS `photoScan.preview`: the first photo, at most 240 high, while its page box is looked for. */
@Composable
private fun PhotoScanPreview(file: File, modifier: Modifier) {
    val colors = LocalJerreaderColors.current
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        // Decoded at the size it is drawn, not the photo's own.
        val longSide = with(density) { maxOf(maxWidth, 240.dp).roundToPx() }
        val bitmap = key(file.path, longSide) {
            produceState<Bitmap?>(initialValue = null) {
                value = withContext(Dispatchers.IO) { PhotoImageIO.decode(file, longSide) }
            }.value
        }
        if (bitmap != null) {
            Column(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }.testTag("photoScan.preview"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Image(
                    bitmap.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.heightIn(max = 240.dp).aspectRatio(bitmap.width / bitmap.height.toFloat()),
                    contentScale = ContentScale.Fit
                )
                Text("原图预览 · 正在查找边框", style = MaterialTheme.typography.bodySmall, color = colors.secondaryText)
            }
        }
    }
}

/** `progressBlock` / `readingBlock` of iOS: a paper card of 14, the line in semibold subheadline, a linear bar. */
@Composable
private fun PhotoScanProgressCard(text: String, fraction: Float?) {
    val colors = LocalJerreaderColors.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .storePanel()
            .padding(14.dp)
            .testTag("photoScan.progress"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth(),
                color = colors.accent,
                trackColor = colors.accentFill,
                gapSize = 0.dp,
                drawStopIndicator = {}
            )
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.accentFill, gapSize = 0.dp)
        }
    }
}

@Composable
private fun PhotoScanCard(
    page: PhotoScanPage,
    number: Int,
    original: File?,
    onRotate: () -> Unit,
    onFrame: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalJerreaderColors.current
    val busy = page.isProcessing
    val thumbnail = rememberPageThumbnail(page.outputPath?.let(::File) ?: original, original != null)
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("photoScan.page.$number"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(10.dp))
                .background(colors.secondaryText.copy(alpha = .12f)),
            contentAlignment = Alignment.Center
        ) {
            thumbnail?.let {
                Image(
                    it.asImageBitmap(),
                    contentDescription = "第 $number 页",
                    modifier = Modifier.fillMaxSize().padding(4.dp).clip(RoundedCornerShape(8.dp))
                        .alpha(if (busy) .45f else 1f),
                    contentScale = ContentScale.Fit
                )
            }
            if (busy || thumbnail == null) {
                CircularProgressIndicator(Modifier.size(28.dp), color = colors.accent, strokeWidth = 2.5.dp)
            }
            Text(
                "$number",
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp)
                    .background(colors.accent, CircleShape)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum"
                ),
                color = colors.onAccent
            )
            if (page.needsAttention && !busy) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(5.dp).size(30.dp)
                        .background(colors.paper.copy(alpha = .85f), CircleShape)
                        .semantics { contentDescription = "第 $number 页需要确认" },
                    contentAlignment = Alignment.Center
                ) { JerreaderGlyph(JerreaderIcon.WARNING, colors.vermilion, Modifier.size(18.dp)) }
            }
        }
        Text(
            when {
                busy && original != null && thumbnail != null -> "原图预览 · 正在处理…"
                busy -> "正在处理…"
                else -> page.displayHint
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (page.needsAttention && !busy) colors.vermilion else colors.secondaryText,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().heightIn(min = 28.dp)
        )
        Row(Modifier.fillMaxWidth()) {
            // iOS draws `rotate.right` and `crop` through its SF fallback, which takes no accent: black.
            CardButton(
                JerreaderIcon.ARROW_CLOCKWISE, "转 90 度，第 $number 页", "photoScan.rotate.$number", !busy, onRotate,
                glyph = { tint, mod -> JerreaderRotateRightGlyph(tint, mod) }
            )
            CardButton(JerreaderIcon.CROP, "调整边框，第 $number 页", "photoScan.frame.$number", !busy, onFrame, plainInk = true)
            CardButton(JerreaderIcon.TRASH, "删除，第 $number 页", "photoScan.delete.$number", !busy, onDelete, destructive = true)
        }
    }
}

@Composable
private fun RowScope.CardButton(
    icon: JerreaderIcon,
    label: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
    destructive: Boolean = false,
    /** Black (the text colour) instead of the accent, as iOS's un-tinted SF symbols. */
    plainInk: Boolean = false,
    glyph: (@Composable (Color, Modifier) -> Unit)? = null
) {
    val colors = LocalJerreaderColors.current
    val ink = when {
        destructive -> colors.vermilion
        plainInk || glyph != null -> MaterialTheme.colorScheme.onSurface
        else -> colors.accent
    }
    Box(
        Modifier
            .weight(1f)
            .heightIn(min = 44.dp)
            .alpha(if (enabled) 1f else .4f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag(tag)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        if (glyph != null) glyph(ink, Modifier.size(20.dp)) else JerreaderGlyph(icon, ink, Modifier.size(20.dp))
    }
}

/** The page's picture at card size, read off the main thread; null while it loads. */
@Composable
private fun rememberPageThumbnail(file: File?, original: Boolean): Bitmap? {
    if (file == null) return null
    val stamp = file.lastModified()
    return key(file.path, stamp, original) {
        produceState<Bitmap?>(initialValue = null) {
            value = withContext(Dispatchers.IO) {
                if (original) PhotoImageIO.decode(file, THUMBNAIL_LONG_SIDE)
                else decodeThumbnail(file, THUMBNAIL_LONG_SIDE)
            }
        }.value
    }
}

private const val THUMBNAIL_LONG_SIDE = 640

internal fun decodeThumbnail(file: File, longSide: Int): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= longSide) sample *= 2
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()
