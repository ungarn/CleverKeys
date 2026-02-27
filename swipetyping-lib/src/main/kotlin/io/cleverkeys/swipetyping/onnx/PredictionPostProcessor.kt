package io.cleverkeys.swipetyping.onnx

import android.util.Log
import io.cleverkeys.swipetyping.CandidateWord
import io.cleverkeys.swipetyping.FilteredPrediction
import io.cleverkeys.swipetyping.OptimizedVocabulary
import io.cleverkeys.swipetyping.SwipePath
import io.cleverkeys.swipetyping.SwipeStats
import java.util.ArrayList
import java.util.LinkedHashMap
import kotlin.math.min
import kotlin.math.max

/**
 * Post-processor for neural prediction results.
 *
 * Library version: accepts [SwipePath] instead of `SwipeInput` (which was CleverKeys-specific).
 * Path length and velocity are extracted directly from [SwipePath].
 */
class PredictionPostProcessor(
    private val vocabulary: OptimizedVocabulary?,
    private val confidenceThreshold: Float,
    private val showRawOutput: Boolean,
    private val debugLogger: ((String) -> Unit)? = null
) {
    companion object {
        private const val TAG = "PredictionPostProcessor"
    }

    data class Candidate(val word: String, val confidence: Float)

    data class Result(val words: List<String>, val scores: List<Int>)

    fun process(
        candidates: List<Candidate>,
        input: SwipePath?,
        swipeShowRawBeamPredictions: Boolean
    ): Result {
        if (vocabulary != null && vocabulary.isLoaded()) {
            return createOptimizedPredictionResult(candidates, input, swipeShowRawBeamPredictions)
        }

        // Fallback: basic confidence filtering
        val words = ArrayList<String>()
        val scores = ArrayList<Int>()
        for (candidate in candidates) {
            if (candidate.confidence >= confidenceThreshold) {
                words.add(candidate.word)
                scores.add((candidate.confidence * 1000).toInt())
            }
        }
        return Result(words, scores)
    }

    private fun createOptimizedPredictionResult(
        candidates: List<Candidate>,
        input: SwipePath?,
        showRawBeamPredictions: Boolean
    ): Result {
        if (debugLogger != null && candidates.isNotEmpty()) {
            val sb = StringBuilder("🤖 MODEL OUTPUT: ")
            val numToShow = min(3, candidates.size)
            for (i in 0 until numToShow) {
                val c = candidates[i]
                if (i > 0) sb.append(", ")
                sb.append("${c.word}(${"%.2f".format(c.confidence)})")
            }
            debugLogger.invoke(sb.toString())
        }

        val vocabCandidates = candidates.map { CandidateWord(it.word, it.confidence) }

        // Build SwipeStats from SwipePath (no keySequence available; use defaults)
        val swipeStats = SwipeStats(
            keySequenceLength = 0,   // Not available from SwipePath alone
            pathLength = input?.pathLength ?: 0f,
            averageVelocity = if ((input?.duration ?: 0f) > 0f)
                (input!!.pathLength / input.duration) else 0f,
            firstChar = '\u0000',    // Not available from SwipePath alone
            lastChar = '\u0000'      // Not available from SwipePath alone
        )

        val filtered = vocabulary!!.filterPredictions(vocabCandidates, swipeStats)

        data class WordDisplayPair(val displayText: String, val score: Int)
        val wordScoreMap = LinkedHashMap<String, WordDisplayPair>()
        for (pred in filtered) {
            val wordLower = pred.word.lowercase()
            val score = (pred.score * 1000).toInt()
            if (!wordScoreMap.containsKey(wordLower) || score > wordScoreMap[wordLower]!!.score) {
                wordScoreMap[wordLower] = WordDisplayPair(pred.displayText, score)
            }
        }

        val words = ArrayList<String>()
        val scores = ArrayList<Int>()
        for (entry in wordScoreMap.values) {
            words.add(entry.displayText)
            scores.add(entry.score)
        }

        if (showRawBeamPredictions && candidates.isNotEmpty()) {
            val numRawToAdd = min(3, candidates.size)
            for (i in 0 until numRawToAdd) {
                val candidate = candidates[i]
                if (words.none { it.equals(candidate.word, ignoreCase = true) }) {
                    words.add("raw:${candidate.word}")
                    scores.add(1)
                }
            }
        }

        if (debugLogger != null && words.isNotEmpty()) {
            val sb = StringBuilder("\n📤 FINAL OUTPUT:\n")
            words.take(5).forEachIndexed { idx, word ->
                sb.append("  #${idx + 1}: \"$word\" (score=${if (idx < scores.size) scores[idx] else 0})\n")
            }
            debugLogger.invoke(sb.toString())
        }

        return Result(words, scores)
    }
}
