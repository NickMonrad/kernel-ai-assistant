package com.kernel.ai.feature.settings

import kotlin.math.roundToInt

/** Parses slider-box text. Null for blank, non-numeric or non-finite input, or a decimal in an integer box. */
internal fun parseSliderText(raw: String, isInteger: Boolean): Float? {
    val text = raw.trim()
    return if (isInteger) {
        text.toIntOrNull()?.toFloat()
    } else {
        text.replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() }
    }
}

internal fun formatSliderText(value: Float, isInteger: Boolean): String =
    if (isInteger) value.roundToInt().toString() else "%.2f".format(value)

/**
 * Draft value for the text currently in the box, so the draft never depends on earlier keystrokes.
 * In range: snapped. Above the range: the snapped maximum, as Done would commit; appending digits to a
 * non-negative number never brings it back into range. Blank, non-numeric or below the range (possibly
 * a partial entry such as "4" on the way to "4500"): [fallback], the draft from before this edit.
 */
internal fun liveSliderValue(
    raw: String,
    isInteger: Boolean,
    range: ClosedFloatingPointRange<Float>,
    snap: (Float) -> Float,
    fallback: Float,
): Float {
    val parsed = parseSliderText(raw, isInteger) ?: return fallback
    return when {
        parsed > range.endInclusive -> snap(range.endInclusive)
        parsed < range.start -> fallback
        else -> snap(parsed)
    }
}

/** Value applied on Done or focus loss: parsed, clamped to [range], then snapped. Null for invalid text. */
internal fun committedSliderValue(
    raw: String,
    isInteger: Boolean,
    range: ClosedFloatingPointRange<Float>,
    snap: (Float) -> Float,
): Float? = parseSliderText(raw, isInteger)?.coerceIn(range.start, range.endInclusive)?.let(snap)

/** Context window snaps to steps of 500 tokens. */
internal fun snapContextWindow(value: Float): Float = (value / 500).roundToInt() * 500f
