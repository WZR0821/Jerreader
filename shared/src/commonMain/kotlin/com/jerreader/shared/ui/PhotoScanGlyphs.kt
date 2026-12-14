package com.jerreader.shared.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate

/*
 * 2.10.0 (A2): the two SF Symbols the photo-scan pages use that the shared icon set
 * (JerreaderIcons.kt, generated; not edited here) does not draw: `camera` and `rotate.right`.
 * Same 24-unit grid and 1.65 round stroke as the generated icons.
 */

private val cameraPath: Path = Path().apply {
    moveTo(7.5f, 6.5f)
    lineTo(9f, 4.5f)
    lineTo(15f, 4.5f)
    lineTo(16.5f, 6.5f)
    lineTo(19f, 6.5f)
    quadraticTo(21.5f, 6.5f, 21.5f, 9f)
    lineTo(21.5f, 17f)
    quadraticTo(21.5f, 19.5f, 19f, 19.5f)
    lineTo(5f, 19.5f)
    quadraticTo(2.5f, 19.5f, 2.5f, 17f)
    lineTo(2.5f, 9f)
    quadraticTo(2.5f, 6.5f, 5f, 6.5f)
    close()
    addOval(Rect(8.2f, 9.2f, 15.8f, 16.8f))
}

// SF Symbol `rotate.right`, redrawn off the 12-11 iOS shot (about 18 x 20 pt in a 20 pt
// frame): the square sits low and to the right, and the arrow rises on the left of it,
// bends over the top and ends in a filled head pointing right (clockwise). The first
// version had it mirrored: square low-left, arrow on the right ending downwards.
private val rotateRightPath: Path = Path().apply {
    // The square being turned…
    addRoundRect(RoundRect(7.5f, 8.3f, 21.9f, 23.0f, CornerRadius(3f, 3f)))
    // …and the arrow's shaft, rising on its left.
    moveTo(1.9f, 9.8f)
    cubicTo(1.9f, 6.2f, 3.6f, 3.9f, 7.2f, 3.0f)
}

/** The arrow's filled head, drawn with the shaft. */
private val rotateRightHead: Path = Path().apply {
    moveTo(6.9f, 0.4f)
    lineTo(11.0f, 3.0f)
    lineTo(6.9f, 5.6f)
    close()
}

@Composable
private fun StrokedGlyph(path: Path, tint: Color, modifier: Modifier, filled: Path? = null) {
    Canvas(modifier) {
        val iconScale = size.minDimension / 24f
        translate((size.width - size.minDimension) / 2, (size.height - size.minDimension) / 2) {
            scale(iconScale, iconScale, pivot = Offset.Zero) {
                drawPath(path, tint, style = Stroke(1.65f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                if (filled != null) drawPath(filled, tint)
            }
        }
    }
}

/** SF Symbol `camera`. */
@Composable
fun JerreaderCameraGlyph(tint: Color, modifier: Modifier = Modifier) = StrokedGlyph(cameraPath, tint, modifier)

/** SF Symbol `rotate.right`: a square with a clockwise arrow rising on its left. */
@Composable
fun JerreaderRotateRightGlyph(tint: Color, modifier: Modifier = Modifier) = StrokedGlyph(rotateRightPath, tint, modifier, rotateRightHead)
