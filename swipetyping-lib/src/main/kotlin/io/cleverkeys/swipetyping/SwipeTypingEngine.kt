package io.cleverkeys.swipetyping

import android.content.Context
import android.util.Log
import io.cleverkeys.swipetyping.onnx.SwipePredictorOrchestrator

/**
 * Neural swipe-typing prediction engine backed by ONNX transformer models.
 *
 * ## Lifecycle
 * 1. Construct with a [Context] and optional configs.
 * 2. Call [initialize] once (or [initializeAsync] for non-blocking startup).
 * 3. For each completed swipe gesture, call [predict].
 * 4. Call [shutdown] when the engine is no longer needed (e.g. IME onDestroy).
 *
 * ## HeliBoard integration sketch
 * ```kotlin
 * class MyIME : InputMethodService() {
 *     private lateinit var swipeEngine: SwipeTypingEngine
 *
 *     override fun onCreate() {
 *         super.onCreate()
 *         val layoutConfig = KeyboardLayoutConfig(
 *             keyboardWidthPx    = 1080f,
 *             keyboardHeightPx   = 600f,
 *             qwertyAreaTopPx    = 0f,
 *             qwertyAreaHeightPx = 450f
 *         )
 *         swipeEngine = SwipeTypingEngine(this, layoutConfig)
 *         swipeEngine.initializeAsync()
 *     }
 *
 *     // In your touch-event handler:
 *     fun onGestureCompleted(path: SwipePath) {
 *         val predictions = swipeEngine.predict(path)
 *         showSuggestions(predictions.words)
 *     }
 * }
 * ```
 *
 * @param context       Android context (used for asset loading).
 * @param layoutConfig  Keyboard pixel geometry for coordinate normalization.
 * @param engineConfig  Neural-inference tuning knobs (use defaults if unsure).
 */
class SwipeTypingEngine(
    private val context: Context,
    layoutConfig: KeyboardLayoutConfig,
    private val engineConfig: SwipeEngineConfig = SwipeEngineConfig()
) {
    companion object {
        private const val TAG = "SwipeTypingEngine"
    }

    private val orchestrator = SwipePredictorOrchestrator(context, engineConfig)
    @Volatile private var initialized = false

    init {
        orchestrator.setLayoutConfig(layoutConfig)
    }

    /**
     * Load ONNX models synchronously. Safe to call from a background thread.
     * Returns true on success.
     */
    fun initialize(): Boolean {
        if (initialized) return true
        val ok = orchestrator.initialize()
        initialized = ok
        return ok
    }

    /**
     * Begin loading ONNX models in the background so the first [predict] call
     * is fast. Has no effect if already initialized.
     */
    fun initializeAsync() {
        if (!initialized) orchestrator.initializeAsync()
    }

    /**
     * Predict words for a completed swipe gesture.
     *
     * This call blocks on the inference thread; use an [AsyncPredictionRunner]
     * or a coroutine dispatcher if you need non-blocking behaviour.
     *
     * @return [SwipePredictions] with ranked word candidates, or [SwipePredictions.EMPTY]
     *         if the engine is not yet initialized or prediction fails.
     */
    fun predict(path: SwipePath): SwipePredictions {
        if (!initialized) {
            Log.w(TAG, "Engine not initialized – call initialize() first")
            val ok = initialize()
            if (!ok) return SwipePredictions.EMPTY
        }
        return try {
            val result = orchestrator.predict(path)
            SwipePredictions(result.words, result.scores)
        } catch (e: Exception) {
            Log.e(TAG, "Prediction failed", e)
            SwipePredictions.EMPTY
        }
    }

    /**
     * Update keyboard geometry without recreating the engine (e.g. on rotation).
     */
    fun updateLayoutConfig(layoutConfig: KeyboardLayoutConfig) {
        orchestrator.setLayoutConfig(layoutConfig)
    }

    /** True once [initialize] has succeeded. */
    val isReady: Boolean get() = initialized && orchestrator.isAvailable()

    /**
     * Release ONNX sessions and free native memory.
     * The engine cannot be used after this call.
     */
    fun shutdown() {
        orchestrator.cleanup()
        initialized = false
    }
}
