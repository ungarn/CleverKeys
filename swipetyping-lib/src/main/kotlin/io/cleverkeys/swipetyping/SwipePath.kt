package io.cleverkeys.swipetyping

import android.graphics.PointF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A swipe gesture path captured from touch events.
 *
 * This is the primary input type for [SwipeTypingEngine]. Build it by collecting
 * touch events between finger-down and finger-up.
 *
 * @param coordinates Touch coordinates in screen pixels, in order of occurrence.
 * @param timestamps  Event timestamps in milliseconds, one per coordinate.
 */
data class SwipePath(
    val coordinates: List<PointF>,
    val timestamps: List<Long>
) {
    /** Total Euclidean distance of the path in pixels. */
    val pathLength: Float by lazy {
        var length = 0f
        for (i in 1 until coordinates.size) {
            val p1 = coordinates[i - 1]; val p2 = coordinates[i]
            val dx = p2.x - p1.x; val dy = p2.y - p1.y
            length += sqrt(dx * dx + dy * dy)
        }
        length
    }

    /** Duration of the gesture in seconds. */
    val duration: Float by lazy {
        if (timestamps.size < 2) 0f
        else (timestamps.last() - timestamps.first()) / 1000f
    }

    /** Count of direction changes > 45° along the path. */
    val directionChanges: Int by lazy {
        var changes = 0
        for (i in 2 until coordinates.size) {
            val p1 = coordinates[i - 2]; val p2 = coordinates[i - 1]; val p3 = coordinates[i]
            val a1 = atan2(p2.y - p1.y, p2.x - p1.x)
            val a2 = atan2(p3.y - p2.y, p3.x - p2.x)
            var diff = abs(a2 - a1).toDouble()
            if (diff > PI) diff = 2 * PI - diff
            if (diff > PI / 4) changes++
        }
        changes
    }

    /** Returns true if this represents a valid swipe (not an accidental touch). */
    fun isValid(): Boolean =
        coordinates.size >= 3 &&
                timestamps.size >= 2 &&
                pathLength > 50f &&
                duration > 0.05f

    companion object {
        /** Build a [SwipePath] from parallel arrays (convenient for Java callers). */
        @JvmStatic
        fun from(xCoords: FloatArray, yCoords: FloatArray, timestamps: LongArray): SwipePath {
            require(xCoords.size == yCoords.size && xCoords.size == timestamps.size)
            val pts = List(xCoords.size) { PointF(xCoords[it], yCoords[it]) }
            return SwipePath(pts, timestamps.toList())
        }
    }
}
