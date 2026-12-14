package com.jerreader.android.library.photoscan

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 调整边框 (2.10.0 R5, design §6) as plain geometry, kept apart from Compose so it can be tested on the JVM.
 * Everything is in the display's own pixels: the photo set upright, origin top left, [bounds] its size.
 * A frame is four corners clockwise from the top left: 左上, 右上, 右下, 左下. Edge 0–3 is 上, 右, 下, 左
 * (edge i joins corner i and corner i + 1). iOS `PhotoScanFrameGeometry` follows the same rules.
 */
object QuadEditing {
    /** The least a frame may cover for 完成 to be offered. */
    const val MIN_AREA_FRACTION = 0.05f

    /** The frame covering the whole picture (整张). */
    fun full(bounds: Size): List<Offset> = listOf(
        Offset(0f, 0f), Offset(bounds.width, 0f), Offset(bounds.width, bounds.height), Offset(0f, bounds.height)
    )

    data class Viewport(val origin: Offset, val scale: Float) {
        fun screen(p: Offset) = origin + p * scale
    }

    /** Fit the photo and its inferred outline; keep this fixed until finger up. */
    fun viewport(photo: Size, frame: List<Offset>, canvas: Size, padding: Float): Viewport {
        val left = min(0f, frame.minOf { it.x })
        val right = max(photo.width, frame.maxOf { it.x })
        val top = min(0f, frame.minOf { it.y })
        val bottom = max(photo.height, frame.maxOf { it.y })
        val scale = min(max(1f, canvas.width - 2 * padding) / (right - left),
            max(1f, canvas.height - 2 * padding) / (bottom - top))
        return Viewport(Offset((canvas.width - (left + right) * scale) / 2,
            (canvas.height - (top + bottom) * scale) / 2), scale)
    }

    fun clampInside(point: Offset, bounds: Size): Offset =
        Offset(point.x.coerceIn(0f, bounds.width), point.y.coerceIn(0f, bounds.height))

    /** 拖角: the corner follows the finger, held inside the picture, no snapping. */
    fun dragCorner(frame: List<Offset>, corner: Int, target: Offset, bounds: Size): List<Offset> =
        frame.toMutableList().also {
            val p = frame[corner]
            it[corner] = Offset(target.x.coerceIn(min(0f, p.x), max(bounds.width, p.x)),
                target.y.coerceIn(min(0f, p.y), max(bounds.height, p.y)))
        }

    /**
     * 拖边: the whole edge moves by the part of [delta] along its normal. The shift is limited so that both
     * ends stay inside the picture. [start] is the frame when the drag began, [delta] the finger's total move since.
     */
    fun dragEdge(start: List<Offset>, edge: Int, delta: Offset, bounds: Size): List<Offset> {
        val a = start[edge]
        val b = start[(edge + 1) % 4]
        val along = b - a
        val length = hypot(along.x, along.y)
        if (length < 1e-6f) return start
        val normal = Offset(-along.y / length, along.x / length)
        var shift = delta.x * normal.x + delta.y * normal.y
        // Keep a + shift * normal and b + shift * normal inside [0, w] x [0, h].
        var low = -Float.MAX_VALUE
        var high = Float.MAX_VALUE
        for (end in listOf(a, b)) {
            val (l1, h1) = range(end.x, normal.x, bounds.width)
            val (l2, h2) = range(end.y, normal.y, bounds.height)
            low = max(low, max(l1, l2))
            high = min(high, min(h1, h2))
        }
        if (low > high) return start
        shift = shift.coerceIn(low, high)
        return start.toMutableList().also {
            it[edge] = a + normal * shift
            it[(edge + 1) % 4] = b + normal * shift
        }
    }

    /** The shifts t with 0 <= p + t * n <= limit. */
    private fun range(p: Float, n: Float, limit: Float): Pair<Float, Float> {
        if (abs(n) < 1e-6f) return Pair(-Float.MAX_VALUE, Float.MAX_VALUE)
        val t0 = (min(0f, p) - p) / n
        val t1 = (max(limit, p) - p) / n
        return Pair(min(t0, t1), max(t0, t1))
    }

    fun edgeMidpoint(frame: List<Offset>, edge: Int): Offset = (frame[edge] + frame[(edge + 1) % 4]) / 2f

    /** The edge's direction in degrees, for the capsule handle drawn along it. */
    fun edgeAngleDegrees(frame: List<Offset>, edge: Int): Float {
        val d = frame[(edge + 1) % 4] - frame[edge]
        return Math.toDegrees(kotlin.math.atan2(d.y.toDouble(), d.x.toDouble())).toFloat()
    }

    /** Shoelace area (clockwise is positive with y down). */
    fun signedArea(frame: List<Offset>): Float {
        var sum = 0f
        for (i in 0 until 4) {
            val p = frame[i]
            val q = frame[(i + 1) % 4]
            sum += p.x * q.y - q.x * p.y
        }
        return sum / 2f
    }

    /** All four turns go the same way, and none is flat. */
    fun isConvex(frame: List<Offset>): Boolean {
        var sign = 0f
        for (i in 0 until 4) {
            val a = frame[i]
            val b = frame[(i + 1) % 4]
            val c = frame[(i + 2) % 4]
            val z = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (abs(z) < 1e-6f) return false
            if (sign == 0f) sign = z else if (sign * z < 0f) return false
        }
        return true
    }

    /** 完成 is offered only for a convex frame of at least 5% of the picture. */
    fun isUsable(frame: List<Offset>, bounds: Size): Boolean =
        isConvex(frame) && abs(signedArea(frame)) >= MIN_AREA_FRACTION * bounds.width * bounds.height

    /** The part of the picture's area the frame covers, 0–1. */
    fun areaFraction(frame: List<Offset>, bounds: Size): Float =
        abs(signedArea(frame)) / (bounds.width * bounds.height)

    /**
     * Where the magnifier circle's centre goes: [gap] above the finger, below it when there is no room above,
     * and kept inside the screen sideways. All in the same pixels, [screen] the area it may use.
     */
    fun magnifierCenter(finger: Offset, screen: Size, diameter: Float, gap: Float): Offset {
        val radius = diameter / 2f
        val above = finger.y - gap
        val centerY = if (above - radius >= 0f) above else finger.y + gap
        val clampedY = centerY.coerceIn(radius, max(radius, screen.height - radius))
        val clampedX = finger.x.coerceIn(radius, max(radius, screen.width - radius))
        return Offset(clampedX, clampedY)
    }
}
