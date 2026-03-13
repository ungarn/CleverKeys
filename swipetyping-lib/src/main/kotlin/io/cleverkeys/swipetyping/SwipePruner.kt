package io.cleverkeys.swipetyping

import android.graphics.PointF
import android.util.Log
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Prunes candidate words for swipe typing based on extremities.
 * Based on FlorisBoard's pruning approach.
 */
class SwipePruner(private val dictionary: Map<String, Int>) {
    companion object {
        private const val TAG = "SwipePruner"

        // Distance threshold for considering a key "close" to a point (in normalized units)
        private const val KEY_PROXIMITY_THRESHOLD = 0.15f

        // Number of closest keys to consider for start/end points
        private const val N_CLOSEST_KEYS = 2
    }

    // Map of first-last letter pairs to words
    private val extremityMap: MutableMap<String, MutableList<String>> = mutableMapOf()

    init {
        buildExtremityMap()
    }

    /**
     * Build a map of first-last letter pairs to words for fast lookup
     */
    private fun buildExtremityMap() {
        for (word in dictionary.keys) {
            if (word.length < 2) continue

            val first = word[0]
            val last = word[word.length - 1]
            val key = "$first$last"

            extremityMap.getOrPut(key) { mutableListOf() }.add(word)
        }

        Log.d(TAG, "Built extremity map with ${extremityMap.size} unique pairs")
    }

    /**
     * Find candidate words based on the start and end characters of a swipe gesture.
     *
     * @param swipePath Raw touch coordinates.
     * @param touchedKeyChars Alphabetic characters of the keys touched during the gesture,
     *   in order.  The first element is treated as the start key; the last as the end key.
     */
    fun pruneByExtremities(
        swipePath: List<PointF>,
        touchedKeyChars: List<Char>
    ): List<String> {
        if (swipePath.size < 2 || touchedKeyChars.isEmpty()) {
            return dictionary.keys.toList()
        }

        val startChar = touchedKeyChars.first().lowercaseChar()
        val endChar = touchedKeyChars.last().lowercaseChar()

        val candidates = mutableListOf<String>()
        extremityMap["$startChar$endChar"]?.let { candidates.addAll(it) }

        // If no candidates found, also try nearest neighbours of the extremity chars
        if (candidates.isEmpty()) {
            Log.d(TAG, "No candidates with extremities, falling back to full dictionary")
        }

        Log.d(TAG, "Pruned to ${candidates.size} candidates from ${dictionary.size}")
        return if (candidates.isEmpty()) dictionary.keys.toList() else candidates
    }

    /**
     * Calculate distance between two points
     */
    private fun distance(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        return sqrt(dx * dx + dy * dy)
    }

    /**
     * Prune candidates by path length similarity.
     * Words that are too different in length from the swipe path are removed.
     */
    fun pruneByLength(
        swipePath: List<PointF>,
        candidates: List<String>,
        keyWidth: Float,
        lengthThreshold: Float
    ): List<String> {
        if (swipePath.size < 2) return candidates

        // Calculate total swipe path length
        var pathLength = 0f
        for (i in 1 until swipePath.size) {
            val p1 = swipePath[i - 1]
            val p2 = swipePath[i]
            pathLength += distance(p1.x, p1.y, p2.x, p2.y)
        }

        val filtered = candidates.filter { word ->
            // Estimate ideal path length for this word
            // Approximate as (word.length() - 1) * average key distance
            val idealLength = (word.length - 1) * keyWidth * 0.8f

            // Check if within threshold
            abs(pathLength - idealLength) < lengthThreshold * keyWidth
        }

        Log.d(TAG, "Length pruning: ${candidates.size} -> ${filtered.size}")

        return if (filtered.isEmpty()) candidates else filtered
    }
}
