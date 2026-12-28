package com.openmausbot.test

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Spring physics, edge snapping and Messenger-style row placement for floating bubbles.
 * Pure Kotlin so the motion rules can be unit tested without an Android runtime. */
internal object BubbleMotion {

    data class SpringConfig(val tension: Double, val friction: Double) {
        companion object {
            fun fromOrigami(tension: Double, friction: Double): SpringConfig = SpringConfig(
                if (tension == 0.0) 0.0 else (tension - 30.0) * 3.62 + 194.0,
                if (friction == 0.0) 0.0 else (friction - 8.0) * 3.0 + 25.0,
            )
        }
    }

    val DRAGGING = SpringConfig.fromOrigami(0.0, 5.0)
    val NOT_DRAGGING = SpringConfig.fromOrigami(60.0, 7.5)
    val CAPTURING = SpringConfig(900.0, 45.0)

    const val FLING_THRESHOLD = 3500.0
    private const val CAP_MARGIN = 5000.0
    private const val TARGET_MARGIN = 500.0

    class Spring(
        var position: Double,
        var velocity: Double = 0.0,
        var endValue: Double = position,
        var config: SpringConfig = NOT_DRAGGING,
    ) {
        val isAtRest: Boolean
            get() = abs(endValue - position) < 0.5 && abs(velocity) < 0.5

        fun step(dt: Double) {
            if (isAtRest) {
                position = endValue
                velocity = 0.0
                return
            }
            val h = min(dt, 0.032)
            val k = config.tension
            val c = config.friction
            val x1 = position
            val v1 = velocity
            val a1 = k * (endValue - x1) - c * v1
            val x2 = x1 + v1 * h * 0.5
            val v2 = v1 + a1 * h * 0.5
            val a2 = k * (endValue - x2) - c * v2
            val x3 = x1 + v2 * h * 0.5
            val v3 = v1 + a2 * h * 0.5
            val a3 = k * (endValue - x3) - c * v3
            val x4 = x1 + v3 * h
            val v4 = v1 + a3 * h
            val a4 = k * (endValue - x4) - c * v4
            position = x1 + h / 6.0 * (v1 + 2.0 * v2 + 2.0 * v3 + v4)
            velocity = v1 + h / 6.0 * (a1 + 2.0 * a2 + 2.0 * a3 + a4)
        }
    }

    /** Offset from the screen edge for a snap margin in dp; a negative margin hangs the bubble over the edge. */
    fun snapOffsetPx(marginDp: Float, density: Float): Int =
        if (marginDp < 0) (abs(marginDp) * density).toInt() else -(marginDp * density).toInt()

    fun sideX(onRight: Boolean, width: Int, screenWidth: Int, offset: Int): Double =
        if (onRight) (screenWidth - width + offset).toDouble() else (-offset).toDouble()

    fun resolveSnap(x: Double, width: Int, screenWidth: Int, offset: Int): Pair<Double, Boolean> {
        val onRight = x + width / 2.0 >= screenWidth / 2.0
        return sideX(onRight, width, screenWidth, offset) to onRight
    }

    /** Keeps a resting bubble on its snapped side and inside the vertical bounds after resize/rotation. */
    fun reflow(
        x: Double,
        y: Double,
        width: Int,
        height: Int,
        screenWidth: Int,
        screenHeight: Int,
        offset: Int,
        onRight: Boolean,
    ): Triple<Double, Double, Boolean> {
        val newY = y.coerceIn(0.0, maxOf(0, screenHeight - height).toDouble())
        return Triple(sideX(onRight, width, screenWidth, offset), newY, onRight)
    }

    /** X of the bubble at [index] in a horizontal row of [count] against the snapped edge. */
    fun expandedRowX(
        index: Int,
        count: Int,
        headSize: Int,
        padding: Int,
        screenWidth: Int,
        onRight: Boolean,
    ): Double = if (onRight) {
        (screenWidth - headSize - (count - 1 - index) * (headSize + padding)).toDouble()
    } else {
        (index * (headSize + padding)).toDouble()
    }

    /** X of trailing bubble [index] peeking out from behind the top bubble in the collapsed stack. */
    fun stackedX(topX: Double, index: Int, peek: Int, onRight: Boolean): Double =
        topX + (if (onRight) -1 else 1) * index * peek.toDouble()

    /** A tap opens the chat when the row is already expanded or there is only one bubble. */
    fun shouldOpenChatOnTap(rowOpen: Boolean, visibleCount: Int): Boolean = rowOpen || visibleCount <= 1

    fun isFling(xVelocity: Double): Boolean = xVelocity < -FLING_THRESHOLD || xVelocity > FLING_THRESHOLD

    /** Bounds a release velocity so a flung bubble cannot outrun its spring target. */
    fun flingVelocity(
        xVelocity: Double,
        x: Double,
        width: Int,
        screenWidth: Int,
        outOfScreen: Int,
        friction: Double,
    ): Double {
        var velocity = xVelocity
        var cap = 0.0
        if (xVelocity < -FLING_THRESHOLD) {
            val target = (-x - outOfScreen) * friction
            cap = target - CAP_MARGIN
            if (velocity > cap) velocity = target - TARGET_MARGIN
        } else if (xVelocity > FLING_THRESHOLD) {
            val target = (screenWidth - x - width + outOfScreen) * friction
            cap = target + CAP_MARGIN
            if (cap > velocity) velocity = target + TARGET_MARGIN
        }
        return if (velocity < 0) max(velocity, cap) else min(velocity, cap)
    }
}
