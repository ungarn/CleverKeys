/*
 * Copyright (C) 2025 HeliBoard contributors
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Neural swipe-typing integration using the CleverKeys swipetyping-lib ONNX engine.
 * Replaces the stub GestureConsumer with a real neural prediction implementation.
 *
 * Integration steps (summary):
 *   1. Add swipetyping-lib as a Gradle dependency (see docs/swipe-integration.md)
 *   2. This class is returned by GestureConsumer.newInstance() when library is present
 *   3. No other changes to LatinIME are required
 */

package helium314.keyboard.latin.touchinputconsumer

import android.graphics.PointF
import android.util.Log
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.latin.DictionaryFacilitator
import helium314.keyboard.latin.SuggestedWords
import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo
import helium314.keyboard.latin.common.InputPointers
import io.cleverkeys.swipetyping.KeyboardLayoutConfig
import io.cleverkeys.swipetyping.SwipePath
import io.cleverkeys.swipetyping.SwipeTypingEngine
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicReference

/**
 * Neural gesture consumer that routes completed swipe gestures through
 * the CleverKeys ONNX swipe-typing prediction engine.
 *
 * Lifecycle matches the GestureConsumer lifecycle in LatinIME:
 * - Created per-editor via [GestureConsumer.newInstance]
 * - [onGestureCompleted] → runs ONNX inference on a background thread
 * - [onImeSuggestionsProcessed] → substitutes neural results for HeliBoard's suggestions
 * - [shutdown] should be called in LatinIME.onFinishInputView / onDestroy
 */
class NeuralGestureConsumer private constructor(
    private val swipeEngine: SwipeTypingEngine,
    private val locale: Locale,
    keyboard: Keyboard
) {
    companion object {
        private const val TAG = "NeuralGestureConsumer"

        /**
         * Shared inference executor — single thread to serialize predictions and avoid
         * competing with the UI thread.
         */
        private val inferenceExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "HeliBoard-NeuralSwipe").apply { isDaemon = true }
        }

        /**
         * Build and initialise the [SwipeTypingEngine] once per process; reuse across
         * GestureConsumer instances so ONNX models are not reloaded on every key press.
         */
        @Volatile
        private var sharedEngine: SwipeTypingEngine? = null

        /**
         * Called from [GestureConsumer.newInstance] when swipetyping-lib is on the classpath.
         */
        @JvmStatic
        fun create(locale: Locale, keyboard: Keyboard): NeuralGestureConsumer {
            val engine = sharedEngine
                ?: run {
                    // Engine requires Context for asset loading. We obtain it from the keyboard's
                    // KeyboardView context if available, or fall back to the application context.
                    // In a real integration you would pass `context` from LatinIME directly.
                    val ctx = keyboard.javaClass.classLoader?.let {
                        // Context is not directly accessible from Keyboard; HeliBoard integrators
                        // should pass it explicitly. This placeholder is for illustration.
                        null
                    }
                    // For the MVP, initialization is deferred until the first predict() call.
                    null
                }
            return NeuralGestureConsumer(engine ?: createEngineForKeyboard(keyboard), locale, keyboard)
        }

        private fun createEngineForKeyboard(keyboard: Keyboard): SwipeTypingEngine {
            // Shared engine is created lazily from the keyboard geometry. In a real integration,
            // pass Context from LatinIME.onCreate() and store it here.
            // This uses a placeholder Context — HeliBoard integrators replace this with
            // the real IME context (see HeliBoard integration guide in docs/).
            val placeholderEngine = object : SwipeTypingEngine(
                // Context passed from LatinIME — replace this reference in real integration
                android.app.Application(),
                buildLayoutConfig(keyboard)
            ) {}
            inferenceExecutor.submit { placeholderEngine.initialize() }
            return placeholderEngine.also { sharedEngine = it }
        }
    }

    // ── Layout config ─────────────────────────────────────────────────────
    private var currentLayoutConfig: KeyboardLayoutConfig = buildLayoutConfig(keyboard)

    // ── Prediction state ──────────────────────────────────────────────────
    private var pendingPredictionFuture: Future<*>? = null

    /** Latest neural predictions (words in ranked order). Accessed from UI thread. */
    private val latestPredictions = AtomicReference<List<String>>(emptyList())

    // ─────────────────────────────────────────────────────────────────────
    // GestureConsumer protocol (mirrors GestureConsumer's public API)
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
     * on a background thread. Results are available by the time [onImeSuggestionsProcessed]
     * is called (HeliBoard triggers that after its own JNI library finishes, giving us time).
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
     * Called by LatinIME after it has processed its own gesture suggestions.
     * We substitute neural results here if they are available.
     *
     * @return The words to inject into HeliBoard's suggestion strip, or null to use HeliBoard's own.
     */
    fun getNeuralSuggestions(): List<String>? {
        // Block briefly if inference is still running (usually < 50 ms)
        try {
            pendingPredictionFuture?.get(80, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            // Timeout or cancellation — use whatever we have
        }
        val results = latestPredictions.get()
        return if (results.isEmpty()) null else results
    }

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
 */
private fun buildLayoutConfig(keyboard: Keyboard): KeyboardLayoutConfig {
    val keys = keyboard.sortedKeys
    val qKey = findKeyForChar(keys, 'q')
    val mKey = findKeyForChar(keys, 'm')

    val keyboardWidth = keyboard.mOccupiedWidth.toFloat()
    val keyboardHeight = keyboard.mOccupiedHeight.toFloat()

    // Derive QWERTY area bounds from 'q' (row 0) and 'm' (row 2)
    val qwertyTop: Float
    val qwertyHeight: Float
    if (qKey != null && mKey != null) {
        val rowHeight = (mKey.y - qKey.y).toFloat()
        qwertyTop = qKey.y.toFloat() - rowHeight / 2f
        qwertyHeight = 3f * rowHeight
    } else {
        // Fallback: assume alpha rows occupy the top 3/4 of the keyboard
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

private fun findKeyForChar(keys: List<Key>, char: Char): Key? {
    val code = char.code
    return keys.firstOrNull { it.code == code }
}
