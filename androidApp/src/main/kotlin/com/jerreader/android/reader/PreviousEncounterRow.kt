package com.jerreader.android.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.jerreaderPalette
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The 上次见 line of a word card (2.7.0 spec 7.2): [PreviousEncounterLine.text]
 * in the secondary colour, and for a place with a crop ([cropFile], a comic's
 * balloon) a small thumbnail before it, decoded off the main thread. A tap
 * calls [onClick], which opens the word's detail.
 */
@Composable
fun PreviousEncounterRow(
    line: PreviousEncounterLine,
    cropFile: File?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val thumbnail by produceState<ImageBitmap?>(null, cropFile?.path) {
        value = cropFile?.let { file ->
            withContext(Dispatchers.IO) { decodePreviousEncounterThumbnail(file)?.asImageBitmap() }
        }
    }
    val text = line.text
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = text }
            .testTag("card-previous-encounter"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        thumbnail?.let { image ->
            Image(
                bitmap = image,
                contentDescription = null,
                modifier = Modifier.size(32.dp).clip(RoundedCornerShape(4.dp)),
                contentScale = ContentScale.Crop
            )
        }
        Text(
            text = text,
            style = JerreaderLearningType.footnote,
            color = jerreaderPalette.secondaryText,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** A crop shrunk to about [THUMBNAIL_PIXELS] on its long side; null when the file cannot be read. */
internal fun decodePreviousEncounterThumbnail(file: File): Bitmap? = runCatching<Bitmap?> {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMBNAIL_PIXELS) sample *= 2
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

private const val THUMBNAIL_PIXELS = 96
