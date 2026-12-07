package com.kernel.ai.feature.settings

import kotlin.math.roundToInt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ModelSettingsSliderInputTest {

    private val contextRange = 4000f..32000f
    private val temperatureRange = 0.1f..2.0f
    private val temperatureSnap: (Float) -> Float = { (it * 10).roundToInt() / 10f }

    @Test
    fun `integer parse rejects blank, decimal and non-numeric text`() {
        assertNull(parseSliderText("", isInteger = true))
        assertNull(parseSliderText("4000.5", isInteger = true))
        assertNull(parseSliderText("abc", isInteger = true))
        assertEquals(4000f, parseSliderText(" 4000 ", isInteger = true))
    }

    @Test
    fun `decimal parse rejects NaN and infinity`() {
        assertNull(parseSliderText("NaN", isInteger = false))
        assertNull(parseSliderText("Infinity", isInteger = false))
        assertEquals(0.95f, parseSliderText("0.95", isInteger = false))
        assertEquals(0.95f, parseSliderText("0,95", isInteger = false))
        assertNull(parseSliderText("4,000", isInteger = true))
    }

    @Test
    fun `live edit applies a valid in-range value snapped to 500 tokens`() {
        assertEquals(4000f, liveSliderValue("4100", true, contextRange, ::snapContextWindow, 8000f))
        assertEquals(32000f, liveSliderValue("31900", true, contextRange, ::snapContextWindow, 8000f))
    }

    @Test
    fun `live edit reverts partial, blank and malformed context input to the edit-start draft`() {
        // "4" and "40" are partial values on the way to "4000".
        for (text in listOf("4", "40", "400", "", "4,000", "-4000", "abc")) {
            assertEquals(8000f, liveSliderValue(text, true, contextRange, ::snapContextWindow, 8000f), "'$text'")
        }
    }

    @Test
    fun `live edit above the range takes the maximum, as Done does`() {
        for (text in listOf("40000", "50000", "99999")) {
            assertEquals(32000f, liveSliderValue(text, true, contextRange, ::snapContextWindow, 8000f), "'$text'")
            assertEquals(committedSliderValue(text, true, contextRange, ::snapContextWindow),
                liveSliderValue(text, true, contextRange, ::snapContextWindow, 8000f))
        }
    }

    @Test
    fun `draft depends only on the final text, not on earlier keystrokes`() {
        val keystrokes = listOf("9", "99", "999", "9999", "99999")
        val last = keystrokes.map { liveSliderValue(it, true, contextRange, ::snapContextWindow, 8000f) }.last()
        assertEquals(32000f, last)
        // Backspacing 5000 to 500 is below the range again: back to the edit-start draft.
        assertEquals(8000f, liveSliderValue("500", true, contextRange, ::snapContextWindow, 8000f))
    }

    @Test
    fun `live edit on a decimal row snaps to the row step`() {
        assertEquals(1.5f, liveSliderValue("1.5", false, temperatureRange, temperatureSnap, 1.0f))
        assertEquals(2.0f, liveSliderValue("2.5", false, temperatureRange, temperatureSnap, 1.0f))
        assertEquals(2.0f, liveSliderValue("10", false, temperatureRange, temperatureSnap, 1.0f))
        assertEquals(1.0f, liveSliderValue("0.0", false, temperatureRange, temperatureSnap, 1.0f))
    }

    @Test
    fun `commit clamps out-of-range values and then snaps`() {
        assertEquals(32000f, committedSliderValue("99999", true, contextRange, ::snapContextWindow))
        assertEquals(4000f, committedSliderValue("3000", true, contextRange, ::snapContextWindow))
        assertEquals(4000f, committedSliderValue("4100", true, contextRange, ::snapContextWindow))
        assertEquals(2.0f, committedSliderValue("2.5", false, temperatureRange, temperatureSnap))
    }

    @Test
    fun `commit rejects invalid text so the caller reverts`() {
        assertNull(committedSliderValue("", true, contextRange, ::snapContextWindow))
        assertNull(committedSliderValue("x", false, temperatureRange, temperatureSnap))
    }

    @Test
    fun `format keeps integers whole and decimals at two places`() {
        assertEquals("8000", formatSliderText(8000f, isInteger = true))
        assertEquals("0.95", formatSliderText(0.95f, isInteger = false))
    }
}
