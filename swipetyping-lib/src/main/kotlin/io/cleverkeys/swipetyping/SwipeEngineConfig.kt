package io.cleverkeys.swipetyping

/**
 * Neural engine configuration. The defaults match the values the models were
 * trained and tuned with; only change them if you have a specific reason.
 */
data class SwipeEngineConfig(
    /** Number of concurrent beam-search hypotheses. Higher = more accurate but slower. */
    val beamWidth: Int = 5,
    /** Maximum sequence length fed to the model (must match model training). */
    val maxSequenceLength: Int = 250,
    /** Minimum confidence score (0–1) to include a candidate word. */
    val confidenceThreshold: Float = 0.01f,
    /** Length-normalization exponent for beam scores. */
    val beamAlpha: Float = 1.0f,
    /** Minimum score for adaptive beam pruning (0–1). */
    val beamPruneConfidence: Float = 0.3f,
    /** Score-gap threshold for early stopping. */
    val beamScoreGap: Float = 3.0f,
    /** Adaptive-width step size for beam widening. */
    val adaptiveWidthStep: Int = 2,
    /** Score-gap step for early stopping adjustment. */
    val scoreGapStep: Float = 0.5f,
    /** Softmax temperature (1.0 = neutral, <1 = sharper, >1 = flatter). */
    val temperature: Float = 1.0f,
    /** Use NNAPI/XNNPACK hardware acceleration when available. */
    val enableHardwareAcceleration: Boolean = true,
    /** Number of threads for XNNPACK execution provider. 0 = auto. */
    val xnnpackThreads: Int = 0,
    /** Language for vocabulary loading. Two-letter ISO code, e.g. "en". */
    val language: String = "en",
    /** Enable batch-beam processing (experimental). */
    val batchBeams: Boolean = false
)
