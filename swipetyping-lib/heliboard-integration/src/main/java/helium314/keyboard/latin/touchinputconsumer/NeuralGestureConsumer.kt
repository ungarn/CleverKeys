/*
 * Copyright (C) 2025 HeliBoard contributors
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Neural swipe-typing gesture consumer backed by the CleverKeys ONNX engine.
 */

package helium314.keyboard.latin.touchinputconsumer

import android.content.Context
import android.graphics.PointF
import android.util.Log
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Neural swipe-typing gesture consumer backed by the CleverKeys ONNX engine.
 *
 * Extends [GestureConsumer] so it fits into LatinIME's existing [mGestureConsumer] field
 * without changing the declared type.
 *
 * Lifecycle:
 * - Created per-editor via [GestureConsumer.newInstance] (which delegates here)
 * - [onGestureCompleted] dispatches ONNX inference to a background thread
 * - [getNeuralSuggestedWords] is called by LatinIME in [LatinIME.onTailBatchInputResultShown]
 * - [shutdown] in [LatinIME.onFinishInputView]; [shutdownAll] in [LatinIME.onDestroy]
 */
class NeuralGestureConsumer private constructor(
    private val swipeEngine: SwipeTypingEngine,
    keyboard: Keyboard
) : GestureConsumer() {

    companion object {
        private const val TAG = "NeuralGestureConsumer"

        /** Single-thread executor — serialises predictions without competing with the UI thread. */
        private val inferenceExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "HeliBoard-NeuralSwipe").apply { isDaemon = true }
        }

        /** Shared ONNX engine — loaded once per process, reused across editor sessions. */
        @Volatile private var sharedEngine: SwipeTypingEngine? = null

        /**
         * Called from [GestureConsumer.newInstance].
         * @param context The IME's service context (LatinIME passes `this`).
         */
        @JvmStatic
        fun create(context: Context, locale: Locale, keyboard: Keyboard): NeuralGestureConsumer {
            val engine = sharedEngine ?: SwipeTypingEngine(
                context.applicationContext,
                buildLayoutConfig(keyboard)
            ).also { e ->
                inferenceExecutor.submit { e.initialize() }
                sharedEngine = e
            }
            return NeuralGestureConsumer(engine, keyboard)
        }

        /**
         * Pre-warms the shared ONNX engine at keyboard service start, before any editor opens.
         *
         * Begins loading ONNX models asynchronously using screen dimensions as a placeholder
         * layout config. The real layout is applied in [onGestureStarted] when the keyboard
         * is first shown. Call from [LatinIME.onCreate] so the engine is ready before the
         * user's first swipe gesture.
         */
        @JvmStatic
        fun preWarm(context: Context) {
            if (sharedEngine != null) return
            val dm = context.resources.displayMetrics
            val placeholder = KeyboardLayoutConfig(
                keyboardWidthPx = dm.widthPixels.toFloat(),
                keyboardHeightPx = dm.heightPixels.toFloat() * 0.3f
            )
            sharedEngine = SwipeTypingEngine(context.applicationContext, placeholder).also { engine ->
                inferenceExecutor.submit { engine.initialize() }
                Log.d(TAG, "Neural engine pre-warming started")
            }
        }

        /**
         * Shuts down the shared ONNX engine and inference thread.
         * Call from [LatinIME.onDestroy].
         */
        @JvmStatic
        fun shutdownAll() {
            sharedEngine?.shutdown()
            sharedEngine = null
            inferenceExecutor.shutdownNow()
        }
    }

    private var currentLayoutConfig: KeyboardLayoutConfig = buildLayoutConfig(keyboard)
    private var pendingPredictionFuture: Future<*>? = null
    private val latestPredictions = AtomicReference<List<String>>(emptyList())

    // ── GestureConsumer overrides ─────────────────────────────────────────

    override fun willConsume(): Boolean = swipeEngine.isReady

    override fun onGestureStarted(locale: Locale, keyboard: Keyboard) {
        pendingPredictionFuture?.cancel(false)
        latestPredictions.set(emptyList())
        currentLayoutConfig = buildLayoutConfig(keyboard)
        swipeEngine.updateLayoutConfig(currentLayoutConfig)
    }

    override fun onGestureCanceled() {
        pendingPredictionFuture?.cancel(false)
        latestPredictions.set(emptyList())
    }

    /** Kicks off ONNX inference on the background thread. */
    override fun onGestureCompleted(inputPointers: InputPointers) {
        val path = buildSwipePath(inputPointers) ?: return
        if (!path.isValid()) {
            Log.d(TAG, "Gesture too short for prediction (${path.coordinates.size} points)")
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
                Log.e(TAG, "Prediction failed", e)
            }
        }
    }

    override fun onImeSuggestionsProcessed(
        suggestedWords: SuggestedWords,
        composingStart: Int,
        composingLength: Int,
        dictionaryFacilitator: DictionaryFacilitator
    ) {
        // Neural results are fetched by LatinIME via getNeuralSuggestedWords()
        // immediately after this call in LatinIME.onTailBatchInputResultShown().
    }

    // ── Public API for LatinIME ───────────────────────────────────────────

    /**
     * Returns a [SuggestedWords] containing neural predictions, or `null` if none are ready.
     *
     * Waits up to 80 ms for the background inference to finish. Call immediately after
     * [onImeSuggestionsProcessed] in [LatinIME.onTailBatchInputResultShown].
     */
    fun getNeuralSuggestedWords(): SuggestedWords? {
        try {
            pendingPredictionFuture?.get(80, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            // Timeout or cancellation — return whatever is available
        }
        val words = latestPredictions.get()
        if (words.isEmpty()) return null

        val infos = ArrayList<SuggestedWordInfo>(words.size)
        words.forEachIndexed { i, word ->
            infos.add(SuggestedWordInfo(
                word, "",
                SuggestedWordInfo.MAX_SCORE - i,
                SuggestedWordInfo.KIND_CORRECTION,
                null,
                SuggestedWordInfo.NOT_AN_INDEX,
                SuggestedWordInfo.NOT_A_CONFIDENCE
            ))
        }
        return SuggestedWords(
            infos, null, infos.first(),
            false, false, false,
            SuggestedWords.INPUT_STYLE_TAIL_BATCH,
            SuggestedWords.NOT_A_SEQUENCE_NUMBER
        )
    }

    /**
     * Cancels the in-flight prediction for this input session.
     * Call from [LatinIME.onFinishInputView]; for full teardown call [shutdownAll].
     */
    fun shutdown() {
        pendingPredictionFuture?.cancel(true)
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private fun buildSwipePath(pointers: InputPointers): SwipePath? {
        val n = pointers.pointerSize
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

// ── Keyboard → KeyboardLayoutConfig ──────────────────────────────────────────

private fun buildLayoutConfig(keyboard: Keyboard): KeyboardLayoutConfig {
    val keys = keyboard.sortedKeys
    val qKey = keys.firstOrNull { it.code == 'q'.code }
    val mKey = keys.firstOrNull { it.code == 'm'.code }

    val kbWidth = keyboard.mOccupiedWidth.toFloat()
    val kbHeight = keyboard.mOccupiedHeight.toFloat()

    val qwertyTop: Float
    val qwertyHeight: Float
    if (qKey != null && mKey != null) {
        val rowHeight = (mKey.y - qKey.y).toFloat()
        qwertyTop = qKey.y.toFloat() - rowHeight / 2f
        qwertyHeight = 3f * rowHeight
    } else {
        Log.w("NeuralGestureConsumer", "q/m keys not found; using estimated keyboard bounds")
        qwertyTop = 0f
        qwertyHeight = kbHeight * 0.75f
    }

    return KeyboardLayoutConfig(
        keyboardWidthPx = kbWidth,
        keyboardHeightPx = kbHeight,
        marginLeftPx = 0f,
        marginRightPx = 0f,
        qwertyAreaTopPx = qwertyTop.coerceAtLeast(0f),
        qwertyAreaHeightPx = qwertyHeight,
        touchYOffsetPx = 74f
    )
}
