package com.kernel.ai.feature.settings

import kotlin.math.roundToInt

/** Parses slider-box text. Null for blank, non-numeric or non-finite input, or a decimal in an integer box. */
internal fun parseSliderText(raw: String, isInteger: Boolean): Float? {
    val text = raw.trim()
    return if (isInteger) {
        text.toIntOrNull()?.toFloat()
    } else {
        text.toFloatOrNull()?.takeIf { it.isFinite() }
    }
}

internal fun formatSliderText(value: Float, isInteger: Boolean): String =
    if (isInteger) value.roundToInt().toString() else "%.2f".format(value)

/**
 * Draft value for a typed edit. Only a parsed value already inside [range] counts, snapped.
 * Null leaves the draft unchanged, so out-of-range or partial input never reaches the draft.
 */
internal fun liveSliderValue(
    raw: String,
    isInteger: Boolean,
    range: ClosedFloatingPointRange<Float>,
    snap: (Float) -> Float,
): Float? = parseSliderText(raw, isInteger)?.takeIf { it in range }?.let(snap)

/** Value applied on Done or focus loss: parsed, clamped to [range], then snapped. Null for invalid text. */
internal fun committedSliderValue(
    raw: String,
    isInteger: Boolean,
    range: ClosedFloatingPointRange<Float>,
    snap: (Float) -> Float,
): Float? = parseSliderText(raw, isInteger)?.coerceIn(range.start, range.endInclusive)?.let(snap)

/** Context window snaps to steps of 500 tokens. */
internal fun snapContextWindow(value: Float): Float = (value / 500).roundToInt() * 500f
