package com.jerreader.android.library.photoscan

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 调整边框's rules (2.10.0 R5, design §6): dragging a corner or an edge, when 完成 is offered, the magnifier's place. */
class QuadEditingTest {
    private val bounds = Size(1000f, 2000f)
    private val frame = listOf(Offset(100f, 200f), Offset(900f, 220f), Offset(880f, 1800f), Offset(120f, 1780f))

    @Test
    fun inferredPointsOutsideThePhotoStayVisibleAndMoveContinuously() {
        val photo = Size(1280f, 1707f)
        val points = listOf(Offset(-434f, -237f), Offset(1290f, -10f), Offset(1280f, 1707f), Offset(0f, 1707f))
        for (canvas in listOf(Size(320f, 410f), Size(740f, 164f))) {
            val view = QuadEditing.viewport(photo, points, canvas, 26f)
            for (i in points.indices) {
                for (p in listOf(points[i], QuadEditing.edgeMidpoint(points, i))) {
                    val s = view.screen(p)
                    assertTrue(s.x in 25.99f..canvas.width - 25.99f && s.y in 25.99f..canvas.height - 25.99f)
                }
            }
            val moved = QuadEditing.dragCorner(points, 0, points[0] + Offset(1f / view.scale, 0f), photo)
            assertOffset(Offset(1f, 0f), view.screen(moved.first()) - view.screen(points.first()))
        }
        assertFalse(QuadEditing.isUsable(listOf(points[0], points[2], points[1], points[3]), photo))
    }

    @Test
    fun aVerticalCaptionDoesNotCancelTheEvidenceFromItsRestackedLine() {
        assertEquals(0.0, horizontalEvidence(3.0, 196.0, 5), 0.0)
        assertEquals(0.0, horizontalEvidence(-4.0, 196.0, 5), 0.0)
        assertEquals(0.0, horizontalEvidence(3.0, 0.0, 5), 0.0)
        assertEquals(-288.0, horizontalEvidence(-288.0, 2.0, 5), 0.0)
        assertEquals(264.0, horizontalEvidence(264.0, -4.0, 5), 0.0)
    }

    private fun assertOffset(expected: Offset, actual: Offset, tolerance: Float = 0.01f) {
        assertEquals("x", expected.x, actual.x, tolerance)
        assertEquals("y", expected.y, actual.y, tolerance)
    }

    @Test
    fun aCornerFollowsTheFingerAndStaysInsideThePicture() {
        val moved = QuadEditing.dragCorner(frame, 2, Offset(850f, 1700f), bounds)
        assertOffset(Offset(850f, 1700f), moved[2])
        assertEquals(frame[0], moved[0]); assertEquals(frame[1], moved[1]); assertEquals(frame[3], moved[3])
        val outside = QuadEditing.dragCorner(frame, 0, Offset(-40f, 2500f), bounds)
        assertOffset(Offset(0f, 2000f), outside[0])
    }

    @Test
    fun anEdgeMovesOnlyAlongItsNormal() {
        // The top edge is nearly horizontal: a finger moving right and down moves it down by the part along the normal only.
        val moved = QuadEditing.dragEdge(frame, 0, Offset(300f, 100f), bounds)
        val before = frame[1] - frame[0]
        val after = moved[1] - moved[0]
        assertOffset(before, after) // same direction and length: a pure shift
        val shift = moved[0] - frame[0]
        assertEquals(0f, shift.x * before.x + shift.y * before.y, 0.5f) // perpendicular to the edge
        assertTrue("moved down by the normal part of (300, 100), about 92", shift.y > 90f && shift.y < 95f)
        assertOffset(frame[2], moved[2]); assertOffset(frame[3], moved[3])
    }

    @Test
    fun tiltedEdgeSpanningPhotoCanSlideWithoutChangingItsLength() {
        val top = QuadEditing.full(bounds).toMutableList().apply { this[1] = Offset(bounds.width, 24f) }
        val moved = QuadEditing.dragEdge(top, 0, Offset(0f, 12f), bounds)
        assertTrue(moved[0].y > 11f && moved[0].x == 0f && moved[1].x == bounds.width)
        assertOffset(top[1] - top[0], moved[1] - moved[0])
        assertEquals(top.drop(2), moved.drop(2))
        val side = QuadEditing.full(bounds).toMutableList().apply { this[0] = Offset(40f, 0f) }
        val shifted = QuadEditing.dragEdge(side, 3, Offset(12f, 0f), bounds)
        assertTrue(shifted[3].x > 11f && shifted[0].y == 0f && shifted[3].y == bounds.height)
        assertOffset(side[0] - side[3], shifted[0] - shifted[3])
    }

    @Test
    fun anEdgeStopsWhereAnEndReachesTheBorder() {
        val moved = QuadEditing.dragEdge(frame, 3, Offset(-500f, 0f), bounds)
        assertTrue(moved[3].x >= -0.01f && moved[0].x >= -0.01f)
        assertTrue("one end reaches the border", moved[3].x < 0.5f || moved[0].x < 0.5f)
        // The other two corners did not move.
        assertOffset(frame[1], moved[1]); assertOffset(frame[2], moved[2])
    }

    @Test
    fun anEdgeFollowsTheTotalMoveSoGoingBackReturnsIt() {
        val out = QuadEditing.dragEdge(frame, 1, Offset(-120f, 0f), bounds)
        val back = QuadEditing.dragEdge(frame, 1, Offset(0f, 0f), bounds)
        assertTrue(out[1].x < frame[1].x)
        assertOffset(frame[1], back[1]); assertOffset(frame[2], back[2])
    }

    @Test
    fun fullCoversThePictureAndIsUsable() {
        val full = QuadEditing.full(bounds)
        assertEquals(1f, QuadEditing.areaFraction(full, bounds), 1e-4f)
        assertTrue(QuadEditing.isUsable(full, bounds))
    }

    @Test
    fun doneNeedsAConvexFrameOfAtLeastFivePercent() {
        assertTrue(QuadEditing.isUsable(frame, bounds))
        // A bowtie: the right two corners swapped.
        val bowtie = listOf(frame[0], frame[2], frame[1], frame[3])
        assertFalse(QuadEditing.isConvex(bowtie))
        assertFalse(QuadEditing.isUsable(bowtie, bounds))
        // A concave dent.
        val dent = listOf(Offset(0f, 0f), Offset(1000f, 0f), Offset(100f, 100f), Offset(0f, 2000f))
        assertFalse(QuadEditing.isConvex(dent))
        // 4.9% and 5.1% of the picture.
        val small = listOf(Offset(0f, 0f), Offset(1000f, 0f), Offset(1000f, 98f), Offset(0f, 98f))
        val enough = listOf(Offset(0f, 0f), Offset(1000f, 0f), Offset(1000f, 102f), Offset(0f, 102f))
        assertFalse(QuadEditing.isUsable(small, bounds))
        assertTrue(QuadEditing.isUsable(enough, bounds))
        // Three corners on a line.
        val flat = listOf(Offset(0f, 0f), Offset(500f, 0f), Offset(1000f, 0f), Offset(500f, 1000f))
        assertFalse(QuadEditing.isConvex(flat))
    }

    @Test
    fun edgeMidpointAndAngle() {
        assertOffset(Offset(500f, 210f), QuadEditing.edgeMidpoint(frame, 0))
        assertEquals(0f, QuadEditing.edgeAngleDegrees(QuadEditing.full(bounds), 0), 0.01f)
        assertEquals(90f, QuadEditing.edgeAngleDegrees(QuadEditing.full(bounds), 1), 0.01f)
        assertEquals(180f, kotlin.math.abs(QuadEditing.edgeAngleDegrees(QuadEditing.full(bounds), 2)), 0.01f)
    }

    @Test
    fun theMagnifierSitsAboveTheFingerBelowWhenThereIsNoRoomAndInsideTheScreen() {
        val screen = Size(1000f, 2000f)
        // Diameter 120 and gap 80 (in the same pixels).
        assertOffset(Offset(500f, 920f), QuadEditing.magnifierCenter(Offset(500f, 1000f), screen, 120f, 80f))
        // Too close to the top: below the finger.
        assertOffset(Offset(500f, 160f), QuadEditing.magnifierCenter(Offset(500f, 80f), screen, 120f, 80f))
        // Too close to the sides: held inside.
        assertOffset(Offset(60f, 920f), QuadEditing.magnifierCenter(Offset(5f, 1000f), screen, 120f, 80f))
        assertOffset(Offset(940f, 920f), QuadEditing.magnifierCenter(Offset(1000f, 1000f), screen, 120f, 80f))
    }
}
