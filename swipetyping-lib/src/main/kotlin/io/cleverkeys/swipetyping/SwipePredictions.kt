package io.cleverkeys.swipetyping

/**
 * Ranked list of word predictions produced by [SwipeTypingEngine].
 *
 * @param words  Candidate words, best match first.
 * @param scores Confidence scores in 0–1000 range, parallel to [words].
 */
data class SwipePredictions(
    val words: List<String>,
    val scores: List<Int>
) {
    companion object {
        val EMPTY = SwipePredictions(emptyList(), emptyList())
    }

    /** True if at least one prediction is available. */
    val hasResults: Boolean get() = words.isNotEmpty()

    /** The best prediction, or null if no results. */
    val topWord: String? get() = words.firstOrNull()
}
