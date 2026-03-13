package io.cleverkeys.swipetyping.onnx

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import io.cleverkeys.swipetyping.KeyboardLayoutConfig
import io.cleverkeys.swipetyping.OptimizedVocabulary
import io.cleverkeys.swipetyping.SwipeEngineConfig
import io.cleverkeys.swipetyping.SwipePath
import io.cleverkeys.swipetyping.SwipeResampler
import io.cleverkeys.swipetyping.SwipeTokenizer
import io.cleverkeys.swipetyping.SwipeTrajectoryProcessor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Orchestrates the full neural swipe prediction pipeline for the library.
 *
 * Differences from the CleverKeys SwipePredictorOrchestrator:
 * - No singleton; callers manage the lifecycle via [SwipeTypingEngine].
 * - No [Config]/[Defaults] dependency; reads from [SwipeEngineConfig] data class.
 * - No [DirectBootAwarePreferences], [ModelVersionManager], [NeuralModelMetadata], or [LanguagePackManager].
 * - [predict] accepts [SwipePath] (coordinates + timestamps only).
 */
class SwipePredictorOrchestrator(
    private val context: Context,
    private val config: SwipeEngineConfig = SwipeEngineConfig()
) {
    companion object {
        private const val TAG = "SwipePredictorOrchestrator"
        private const val TRAJECTORY_FEATURES = 6
    }

    // ── ONNX infrastructure ───────────────────────────────────────────────
    private val ortEnvironment: OrtEnvironment = OrtEnvironment.getEnvironment()

    // ── Pipeline components ───────────────────────────────────────────────
    private val tokenizer = SwipeTokenizer()
    private val vocabulary = OptimizedVocabulary(context)
    private val modelLoader = ModelLoader(context, ortEnvironment)
    private val trajectoryProcessor = SwipeTrajectoryProcessor()
    private val prefixBoostTrie = PrefixBoostTrie(context)

    private var tensorFactory: TensorFactory? = null
    private var encoderWrapper: EncoderWrapper? = null
    private var decoderWrapper: DecoderWrapper? = null

    // ── State ─────────────────────────────────────────────────────────────
    @Volatile private var isInitialized = false
    @Volatile private var isModelLoaded = false
    private var encoderSession: OrtSession? = null
    private var decoderSession: OrtSession? = null

    // ── Debug ─────────────────────────────────────────────────────────────
    private var debugLogger: ((String) -> Unit)? = null
    @Volatile private var debugModeActive = false

    // ── Threading ─────────────────────────────────────────────────────────
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SwipeTypingLib-Inference").apply { priority = Thread.NORM_PRIORITY + 1 }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Layout configuration
    // ─────────────────────────────────────────────────────────────────────

    fun setLayoutConfig(layout: KeyboardLayoutConfig) {
        trajectoryProcessor.keyboardWidth = layout.keyboardWidthPx
        trajectoryProcessor.keyboardHeight = layout.keyboardHeightPx
        trajectoryProcessor.setMargins(layout.marginLeftPx, layout.marginRightPx)
        trajectoryProcessor.setQwertyAreaBounds(layout.qwertyAreaTopPx, layout.qwertyAreaHeightPx)
        trajectoryProcessor.setTouchYOffset(layout.touchYOffsetPx)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Initialization
    // ─────────────────────────────────────────────────────────────────────

    fun initializeAsync() {
        if (!isInitialized) executor.submit { initialize() }
    }

    @Synchronized
    fun initialize(): Boolean {
        if (isInitialized) return isModelLoaded

        Log.d(TAG, "Initializing SwipePredictorOrchestrator...")
        val startTime = System.currentTimeMillis()

        try {
            // Tokenizer & Vocabulary
            tokenizer.loadFromAssets(context)
            if (!vocabulary.isLoaded()) {
                vocabulary.loadVocabulary(config.language)
            }

            // Model paths (bundled in library assets)
            val encoderPath = "models/swipe_encoder_android.onnx"
            val decoderPath = "models/swipe_decoder_android.onnx"

            val xnnpackThreads = config.xnnpackThreads
            val encResult = modelLoader.loadModel(
                encoderPath, "Encoder",
                config.enableHardwareAcceleration, xnnpackThreads
            )
            val decResult = modelLoader.loadModel(
                decoderPath, "Decoder",
                config.enableHardwareAcceleration, xnnpackThreads
            )

            encoderSession = encResult.session
            decoderSession = decResult.session

            val maxSeq = config.maxSequenceLength
            tensorFactory = TensorFactory(ortEnvironment, maxSeq, TRAJECTORY_FEATURES)
            encoderWrapper = EncoderWrapper(
                encoderSession!!, tensorFactory!!, ortEnvironment, false
            )
            decoderWrapper = DecoderWrapper(
                decoderSession!!, tensorFactory!!, ortEnvironment,
                broadcastEnabled = true, verboseLogging = false
            )

            isModelLoaded = true
            Log.i(TAG, "✅ Initialized in ${System.currentTimeMillis() - startTime}ms")

        } catch (e: Exception) {
            Log.e(TAG, "Initialization failed", e)
            isModelLoaded = false
        }

        isInitialized = isModelLoaded
        return isModelLoaded
    }

    // ─────────────────────────────────────────────────────────────────────
    // Prediction
    // ─────────────────────────────────────────────────────────────────────

    fun predict(path: SwipePath): PredictionPostProcessor.Result {
        if (!isModelLoaded) return PredictionPostProcessor.Result(emptyList(), emptyList())

        val startTime = System.currentTimeMillis()
        try {
            // 1. Feature extraction
            val featureStartTime = System.currentTimeMillis()
            val features = trajectoryProcessor.extractFeatures(path, config.maxSequenceLength)
            val featureTime = System.currentTimeMillis() - featureStartTime

            // 2. Encoder
            val encoderStart = System.currentTimeMillis()
            val encoderResult = encoderWrapper!!.encode(features)
            val memory = encoderResult.memory
            val encoderTime = System.currentTimeMillis() - encoderStart

            // 3. Decoder (beam search)
            val decoderStart = System.currentTimeMillis()

            val trie = vocabulary.getVocabularyTrie()
            val decoderAdapter = OrtDecoderSession(decoderSession!!, ortEnvironment)
            decoderAdapter.setMemory(memory)

            val firstDetectedKey: Char? = features.nearestKeys
                .firstOrNull { it in 4..29 }
                ?.let { 'a' + (it - 4) }

            val engine = BeamSearchEngine(
                decoderAdapter, tokenizer,
                trie,
                config.beamWidth,
                config.maxSequenceLength,
                config.confidenceThreshold,
                config.beamAlpha,
                config.beamPruneConfidence,
                config.beamScoreGap,
                config.adaptiveWidthStep,
                config.scoreGapStep,
                config.temperature,
                if (debugModeActive) debugLogger else null,
                prefixBoostTrie = if (prefixBoostTrie.hasBoosts()) prefixBoostTrie else null,
                prefixBoostMultiplier = 1.0f,
                prefixBoostMax = 3.0f,
                maxCumulativeBoost = 15.0f,
                strictStartChar = false,
                firstDetectedKey = firstDetectedKey
            )
            val candidates = engine.search(features.actualLength, config.batchBeams)
                .map { PredictionPostProcessor.Candidate(it.word, it.confidence) }

            val decoderTime = System.currentTimeMillis() - decoderStart

            // 4. Post-processing
            val postStart = System.currentTimeMillis()
            val postProcessor = PredictionPostProcessor(
                vocabulary, config.confidenceThreshold, false,
                if (debugModeActive) debugLogger else null
            )
            val result = postProcessor.process(candidates, path, false)
            val postTime = System.currentTimeMillis() - postStart

            if (debugModeActive) {
                val total = System.currentTimeMillis() - startTime
                logDebug("⏱️ Inference: ${total}ms (feat=${featureTime}, enc=${encoderTime}, dec=${decoderTime}, post=${postTime})")
            }

            return result

        } catch (e: Exception) {
            Log.e(TAG, "Prediction failed", e)
            return PredictionPostProcessor.Result(emptyList(), emptyList())
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Misc
    // ─────────────────────────────────────────────────────────────────────

    fun isAvailable(): Boolean = isModelLoaded

    fun setDebugLogger(logger: ((String) -> Unit)?) { debugLogger = logger }
    fun setDebugModeActive(active: Boolean) {
        debugModeActive = active
        trajectoryProcessor.setDebugModeActive(active)
    }

    fun cleanup() {
        try {
            encoderSession?.close()
            decoderSession?.close()
            tensorFactory?.close()
            ortEnvironment.close()
            executor.shutdownNow()
        } catch (e: Exception) {
            Log.w(TAG, "Cleanup error", e)
        }
        isInitialized = false
        isModelLoaded = false
    }

    private fun logDebug(msg: String) { debugLogger?.invoke(msg) }
}
