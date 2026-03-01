/*
 * Copyright (C) 2025 HeliBoard contributors
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Neural swipe-typing integration using the CleverKeys swipetyping-lib ONNX engine.
 * Replaces the stub GestureConsumer with a real neural prediction implementation.
 *
 * Integration steps (summary):
 *   1. Add swipetyping-lib as a Gradle dependency (see README.md)
 *   2. Copy this file into HeliBoard at the same package path
 *   3. Modify GestureConsumer.newInstance() to call NeuralGestureConsumer.create()
 *   4. Wire getNeuralSuggestions() into LatinIME.onImeSuggestionsProcessed()
 *   5. Call shutdownAll() from LatinIME.onDestroy()
 */

package helium314.keyboard.latin.touchinputconsumer

import android.content.Context
import android.graphics.PointF
import android.util.Log
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.latin.common.InputPointers
import io.cleverkeys.swipetyping.KeyboardLayoutConfig
import io.cleverkeys.swipetyping.SwipePath
import io.cleverkeys.swipetyping.SwipeTypingEngine
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Neural gesture consumer that routes completed swipe gestures through
 * the CleverKeys ONNX swipe-typing prediction engine.
 *
 * Lifecycle matches the GestureConsumer lifecycle in LatinIME:
 * - Created per-editor via [GestureConsumer.newInstance] (pass Context from LatinIME)
 * - [onGestureCompleted] → runs ONNX inference on a background thread
 * - [getNeuralSuggestions] → call from LatinIME.onImeSuggestionsProcessed()
 * - [shutdown] cancels any in-flight prediction for this consumer instance
 * - [shutdownAll] shuts down the shared engine; call from LatinIME.onDestroy()
 */
class NeuralGestureConsumer private constructor(
    private val swipeEngine: SwipeTypingEngine,
    private val locale: Locale,
    keyboard: Keyboard
) {
    companion object {
        private const val TAG = "NeuralGestureConsumer"

        /**
         * Shared inference executor — single thread serialises predictions and avoids
         * competing with the UI thread. Daemon so it doesn't prevent process exit.
         */
        private val inferenceExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "HeliBoard-NeuralSwipe").apply { isDaemon = true }
        }

        /**
         * Shared ONNX engine — loaded once per process; reused across GestureConsumer
         * instances so models are not reloaded on every key press.
         */
        @Volatile private var sharedEngine: SwipeTypingEngine? = null

        /**
         * Factory. Call from [GestureConsumer.newInstance], passing the real IME context.
         *
         * Example in GestureConsumer.java:
         *   return NeuralGestureConsumer.create(context, locale, keyboard);
         *
         * @param context The IME's service context (e.g. `LatinIME.this` or
         *   `LatinIME.this.applicationContext`). Must not be a stub or uninitialized
         *   Application instance — the engine loads ONNX models from this context's assets.
         */
        @JvmStatic
        fun create(context: Context, locale: Locale, keyboard: Keyboard): NeuralGestureConsumer {
            val engine = sharedEngine ?: createEngine(context, keyboard)
            return NeuralGestureConsumer(engine, locale, keyboard)
        }

        private fun createEngine(context: Context, keyboard: Keyboard): SwipeTypingEngine {
            val layout = buildLayoutConfig(keyboard)
            val engine = SwipeTypingEngine(context.applicationContext, layout)
            inferenceExecutor.submit { engine.initialize() }
            return engine.also { sharedEngine = it }
        }

        /**
         * Shuts down the shared engine and the inference executor.
         * Call from LatinIME.onDestroy() to release ONNX session resources.
         */
        @JvmStatic
        fun shutdownAll() {
            sharedEngine?.shutdown()
            sharedEngine = null
            inferenceExecutor.shutdownNow()
        }
    }

    // ── Layout config ─────────────────────────────────────────────────────
    private var currentLayoutConfig: KeyboardLayoutConfig = buildLayoutConfig(keyboard)

    // ── Prediction state ──────────────────────────────────────────────────
    private var pendingPredictionFuture: Future<*>? = null

    /** Latest neural predictions (words in ranked order). Accessed from the UI thread. */
    private val latestPredictions = AtomicReference<List<String>>(emptyList())

    // ─────────────────────────────────────────────────────────────────────
    // GestureConsumer protocol
    // ─────────────────────────────────────────────────────────────────────

    fun willConsume(): Boolean = swipeEngine.isReady

    /**
     * Called once on gesture start. Cancels any in-flight prediction from the previous gesture.
     */
    fun onGestureStarted(locale: Locale, keyboard: Keyboard) {
        pendingPredictionFuture?.cancel(false)
        latestPredictions.set(emptyList())
        currentLayoutConfig = buildLayoutConfig(keyboard)
        swipeEngine.updateLayoutConfig(currentLayoutConfig)
    }

    fun onGestureCanceled() {
        pendingPredictionFuture?.cancel(false)
        latestPredictions.set(emptyList())
    }

    /**
     * Receives all touch points for the completed gesture and kicks off neural inference
     * on a background thread. Results are available by the time [getNeuralSuggestions]
     * is called (HeliBoard triggers that after its own JNI library finishes, giving
     * typically 50-200 ms of compute time).
     */
    fun onGestureCompleted(inputPointers: InputPointers) {
        val path = buildSwipePath(inputPointers) ?: return
        if (!path.isValid()) {
            Log.d(TAG, "Gesture too short for neural prediction (${path.coordinates.size} points)")
            return
        }

        pendingPredictionFuture = inferenceExecutor.submit {
            try {
                val predictions = swipeEngine.predict(path)
                if (predictions.hasResults) {
                    latestPredictions.set(predictions.words)
                    Log.d(TAG, "Neural predictions: ${predictions.words.take(3)}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Neural prediction failed", e)
            }
        }
    }

    /**
     * Returns neural predictions for the most recent gesture, or null if none are ready.
     *
     * Blocks up to 80 ms waiting for inference to finish. That budget is generous on
     * modern devices (ONNX inference typically takes 30-80 ms) and is intentionally
     * kept small to avoid stalling the UI thread.
     *
     * Call from LatinIME.onImeSuggestionsProcessed().
     */
    fun getNeuralSuggestions(): List<String>? {
        try {
            pendingPredictionFuture?.get(80, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            // Timeout or cancellation — return whatever partial result we have
        }
        val results = latestPredictions.get()
        return if (results.isEmpty()) null else results
    }

    /**
     * Cancels any in-flight prediction for this consumer instance.
     * Call this when the current input session ends (LatinIME.onFinishInputView).
     * To also release the ONNX engine, call [shutdownAll] from onDestroy.
     */
    fun shutdown() {
        pendingPredictionFuture?.cancel(true)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Helpers
    // ─────────────────────────────────────────────────────────────────────

    private fun buildSwipePath(pointers: InputPointers): SwipePath? {
        val n = pointers.size
        if (n < 2) return null
        val xs = pointers.xCoordinates
        val ys = pointers.yCoordinates
        val ts = pointers.times
        val pts = ArrayList<PointF>(n)
        val tsList = ArrayList<Long>(n)
        for (i in 0 until n) {
            pts.add(PointF(xs[i].toFloat(), ys[i].toFloat()))
            tsList.add(ts[i].toLong())
        }
        return SwipePath(pts, tsList)
    }
}

// ─────────────────────────────────────────────────────────────────────────
// Extension on InputPointers for Kotlin ergonomics
// ─────────────────────────────────────────────────────────────────────────

private val InputPointers.size: Int get() = xCoordinates.size
private val InputPointers.xCoordinates: IntArray get() = getXCoordinates()
private val InputPointers.yCoordinates: IntArray get() = getYCoordinates()
private val InputPointers.times: IntArray get() = getTimes()

// ─────────────────────────────────────────────────────────────────────────
// Keyboard → KeyboardLayoutConfig conversion
// ─────────────────────────────────────────────────────────────────────────

/**
 * Build a [KeyboardLayoutConfig] from HeliBoard's [Keyboard] object.
 *
 * The ONNX model normalizes coordinates to the QWERTY alpha key area.
 * We extract that area from the positions of the 'q' and 'm' keys.
 * If those keys are absent (non-QWERTY layout), the alpha area is estimated
 * as the top 75% of the keyboard — predictions may be less accurate in that case.
 */
private fun buildLayoutConfig(keyboard: Keyboard): KeyboardLayoutConfig {
    val keys = keyboard.sortedKeys
    val qKey = findKeyForChar(keys, 'q')
    val mKey = findKeyForChar(keys, 'm')

    val keyboardWidth = keyboard.mOccupiedWidth.toFloat()
    val keyboardHeight = keyboard.mOccupiedHeight.toFloat()

    val qwertyTop: Float
    val qwertyHeight: Float
    if (qKey != null && mKey != null) {
        // Row height = distance between 'q' row centre and 'm' row centre
        val rowHeight = (mKey.y - qKey.y).toFloat()
        qwertyTop = qKey.y.toFloat() - rowHeight / 2f
        qwertyHeight = 3f * rowHeight   // Q row + A row + M row
    } else {
        // Fallback for non-QWERTY layouts
        Log.w("NeuralGestureConsumer", "Could not locate 'q'/'m' keys; using estimated layout bounds")
        qwertyTop = 0f
        qwertyHeight = keyboardHeight * 0.75f
    }

    return KeyboardLayoutConfig(
        keyboardWidthPx = keyboardWidth,
        keyboardHeightPx = keyboardHeight,
        marginLeftPx = 0f,
        marginRightPx = 0f,
        qwertyAreaTopPx = qwertyTop.coerceAtLeast(0f),
        qwertyAreaHeightPx = qwertyHeight,
        touchYOffsetPx = 74f  // Standard finger-occlusion compensation
    )
}

private fun findKeyForChar(keys: List<Key>, char: Char): Key? =
    keys.firstOrNull { it.code == char.code }
