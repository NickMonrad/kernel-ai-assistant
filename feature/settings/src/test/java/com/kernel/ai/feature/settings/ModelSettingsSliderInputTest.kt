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
    }

    @Test
    fun `live edit applies a valid in-range value snapped to 500 tokens`() {
        assertEquals(4000f, liveSliderValue("4100", true, contextRange, ::snapContextWindow))
        assertEquals(32000f, liveSliderValue("31900", true, contextRange, ::snapContextWindow))
    }

    @Test
    fun `live edit ignores partial and out-of-range context input`() {
        // "4" and "40" are partial values on the way to "4000"; "40000" is past the range.
        assertNull(liveSliderValue("4", true, contextRange, ::snapContextWindow))
        assertNull(liveSliderValue("40", true, contextRange, ::snapContextWindow))
        assertNull(liveSliderValue("40000", true, contextRange, ::snapContextWindow))
        assertNull(liveSliderValue("", true, contextRange, ::snapContextWindow))
    }

    @Test
    fun `live edit on a decimal row snaps to the row step`() {
        assertEquals(1.5f, liveSliderValue("1.5", false, temperatureRange, temperatureSnap))
        assertNull(liveSliderValue("2.5", false, temperatureRange, temperatureSnap))
        assertNull(liveSliderValue("0.0", false, temperatureRange, temperatureSnap))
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
