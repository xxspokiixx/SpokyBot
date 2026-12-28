package com.openmausbot.test

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleMotionTest {
    private val density = 2f

    @Test
    fun snapOffset_hangsOverEdgeForNegativeMargin() {
        assertEquals(20, BubbleMotion.snapOffsetPx(-10f, density))
        assertEquals(-16, BubbleMotion.snapOffsetPx(8f, density))
    }

    @Test
    fun resolveSnap_picksNearestSideAndParksOnEdge() {
        val offset = BubbleMotion.snapOffsetPx(-10f, density)
        val (rightX, onRight) = BubbleMotion.resolveSnap(900.0, 172, 1200, offset)
        assertTrue(onRight)
        assertEquals(1200 - 172 + 20, rightX.toInt())

        val (leftX, onLeft) = BubbleMotion.resolveSnap(200.0, 172, 1200, offset)
        assertFalse(onLeft)
        assertEquals(-20, leftX.toInt())
    }

    @Test
    fun reflow_afterRotation_keepsSideAndClampsY() {
        val offset = BubbleMotion.snapOffsetPx(-10f, density)
        val (x, y, onRight) = BubbleMotion.reflow(900.0, 1900.0, 172, 172, 2400, 1200, offset, true)
        assertTrue(onRight)
        assertEquals(2400 - 172 + 20, x.toInt())
        assertEquals(1200 - 172, y.toInt())
    }

    @Test
    fun expandedRow_fitsOnScreenAgainstBothEdges() {
        val count = 4
        val head = 172
        val padding = 12
        val screen = 1200
        for (onRight in listOf(true, false)) {
            val xs = (0 until count).map { BubbleMotion.expandedRowX(it, count, head, padding, screen, onRight) }
            assertEquals(count, xs.distinct().size)
            assertTrue(xs.min() >= 0.0)
            assertTrue(xs.max() + head <= screen)
            for (i in 1 until count) {
                assertEquals(head + padding, kotlin.math.abs(xs[i] - xs[i - 1]).toInt())
            }
            val atSnapEdge = if (onRight) xs.last() else xs.first()
            assertEquals(
                (if (onRight) screen - head else 0).toDouble(),
                atSnapEdge,
                0.001,
            )
        }
    }

    @Test
    fun stackedPeek_trailsTowardScreenCenter() {
        val topRight = 1048.0
        assertTrue(BubbleMotion.stackedX(topRight, 1, 44, true) < topRight)
        val topLeft = -20.0
        assertTrue(BubbleMotion.stackedX(topLeft, 1, 44, false) > topLeft)
    }

    @Test
    fun spring_settlesOnTarget() {
        val spring = BubbleMotion.Spring(0.0, config = BubbleMotion.NOT_DRAGGING)
        spring.endValue = 500.0
        repeat(180) { spring.step(1.0 / 60.0) }
        assertTrue(spring.isAtRest)
        assertEquals(500.0, spring.position, 0.5)
    }

    @Test
    fun tap_opensChatWhenRowExpandedOrOnlyOneBubble() {
        assertTrue(BubbleMotion.shouldOpenChatOnTap(rowOpen = true, visibleCount = 3))
        assertTrue(BubbleMotion.shouldOpenChatOnTap(rowOpen = false, visibleCount = 1))
        assertFalse(BubbleMotion.shouldOpenChatOnTap(rowOpen = false, visibleCount = 3))
    }

    @Test
    fun flingVelocity_thresholdsAndCaps() {
        assertFalse(BubbleMotion.isFling(3000.0))
        assertTrue(BubbleMotion.isFling(-4000.0))
        val capped = BubbleMotion.flingVelocity(90000.0, 400.0, 172, 1200, 20, BubbleMotion.DRAGGING.friction)
        assertTrue(capped < 90000.0)
        assertEquals(0.0, BubbleMotion.flingVelocity(100.0, 400.0, 172, 1200, 20, BubbleMotion.DRAGGING.friction), 0.001)
    }
}
