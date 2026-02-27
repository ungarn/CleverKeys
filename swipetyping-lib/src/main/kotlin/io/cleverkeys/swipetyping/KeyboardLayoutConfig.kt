package io.cleverkeys.swipetyping

/**
 * Describes the pixel geometry of the keyboard for coordinate normalization.
 *
 * The neural model expects touch coordinates normalized to [0,1] over the QWERTY
 * key area. Provide accurate values so normalization matches the training data.
 *
 * Typical usage (HeliBoard example):
 * ```kotlin
 * val config = KeyboardLayoutConfig(
 *     keyboardWidthPx   = keyboardView.width.toFloat(),
 *     keyboardHeightPx  = keyboardView.height.toFloat(),
 *     marginLeftPx      = 0f,
 *     marginRightPx     = 0f,
 *     qwertyAreaTopPx   = findKey('q')!!.y - findKey('q')!!.height / 2f,
 *     qwertyAreaHeightPx = 3f * rowHeightPx,
 *     touchYOffsetPx    = 74f   // default finger-occlusion compensation
 * )
 * ```
 */
data class KeyboardLayoutConfig(
    /** Total width of the keyboard view in pixels. */
    val keyboardWidthPx: Float,
    /** Total height of the keyboard view in pixels. */
    val keyboardHeightPx: Float,
    /** Left padding (pixels) that is NOT part of the key area. Default 0. */
    val marginLeftPx: Float = 0f,
    /** Right padding (pixels) that is NOT part of the key area. Default 0. */
    val marginRightPx: Float = 0f,
    /**
     * Y pixel where the top alpha-key row (Q row) starts.
     * Typically the top of the keyboard view minus any suggestion strip.
     */
    val qwertyAreaTopPx: Float = 0f,
    /**
     * Height in pixels of the three alpha rows combined (Q, A, Z rows).
     * Set to 0 to use the full keyboard height (less accurate).
     */
    val qwertyAreaHeightPx: Float = 0f,
    /**
     * Pixels to add to raw Y touch coordinates to compensate for finger occlusion.
     * Users typically touch ~74 px above the key center because the fingertip
     * covers the target. Default 74.
     */
    val touchYOffsetPx: Float = 74f
)
