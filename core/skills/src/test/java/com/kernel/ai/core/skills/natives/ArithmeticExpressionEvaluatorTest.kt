package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ArithmeticExpressionEvaluatorTest {
    @Test
    fun `evaluate respects operator precedence`() {
        val result = ArithmeticExpressionEvaluator.evaluate("2 + 3 * 4")

        assertEquals("14", result.value.toPlainString())
        assertFalse(result.isApproximate)
    }

    @Test
    fun `evaluate normalizes percent of phrases`() {
        val result = ArithmeticExpressionEvaluator.evaluate("what is 18.5% of 240")

        assertEquals("44.4", result.value.toPlainString())
        assertFalse(result.isApproximate)
    }

    @Test
    fun `evaluate supports helper functions and modulo`() {
        val result = ArithmeticExpressionEvaluator.evaluate("round(sqrt((25^2)) + abs(-2.6) + (10 % 3), 2)")

        assertEquals("28.60", result.value.toPlainString())
        assertFalse(result.isApproximate)
    }

    @Test
    fun `evaluate marks non terminating division as approximate`() {
        val result = ArithmeticExpressionEvaluator.evaluate("1 / 3")

        assertEquals("0.33333333333333333333333333333333333333333333333333", result.value.toPlainString())
        assertTrue(result.isApproximate)
    }

    @Test
    fun `evaluate supports apostrophe free percentage suffixes`() {
        val result = ArithmeticExpressionEvaluator.evaluate("200 * 10%")

        assertEquals("20", result.value.toPlainString())
        assertFalse(result.isApproximate)
    }

    @Test
    fun `evaluate floors inexact products without dropping whole numbers`() {
        val result = ArithmeticExpressionEvaluator.evaluate("floor(10/3*3)")

        assertEquals("10", result.value.toPlainString())
        assertTrue(result.isApproximate)
    }

    @Test
    fun `evaluate floors and ceils exact halves`() {
        assertEquals("3", ArithmeticExpressionEvaluator.evaluate("floor(7/2)").value.toPlainString())
        assertEquals("-4", ArithmeticExpressionEvaluator.evaluate("floor(-7/2)").value.toPlainString())
        assertEquals("4", ArithmeticExpressionEvaluator.evaluate("ceil(7/2)").value.toPlainString())
    }

    @Test
    fun `evaluate floors and ceils inexact multiples with amplified division noise`() {
        assertEquals("100", ArithmeticExpressionEvaluator.evaluate("floor(1/3*300)").value.toPlainString())
        assertEquals("1000", ArithmeticExpressionEvaluator.evaluate("floor(1/3*3000)").value.toPlainString())
        assertEquals("200", ArithmeticExpressionEvaluator.evaluate("ceil(2/3*300)").value.toPlainString())
        assertEquals("100", ArithmeticExpressionEvaluator.evaluate("ceil(1/7*700)").value.toPlainString())
        assertEquals("100000000000000000000", ArithmeticExpressionEvaluator.evaluate("floor(10^20/3*3)").value.toPlainString())
    }

    @Test
    fun `evaluate floors and ceils large inexact values without snapping genuine fractions`() {
        assertEquals("1000000000000000", ArithmeticExpressionEvaluator.evaluate("floor(10^15+2/3)").value.toPlainString())
        assertEquals("100000000000000000", ArithmeticExpressionEvaluator.evaluate("floor(10^17+2/3)").value.toPlainString())
        assertEquals("100000000000000001", ArithmeticExpressionEvaluator.evaluate("ceil(10^17+1/3)").value.toPlainString())
        assertEquals("33333333333333334", ArithmeticExpressionEvaluator.evaluate("ceil(10^17/3)").value.toPlainString())
        assertEquals("1000000000000000000", ArithmeticExpressionEvaluator.evaluate("floor(10^18+1/3)").value.toPlainString())
        assertEquals("-10", ArithmeticExpressionEvaluator.evaluate("floor(-10/3*3)").value.toPlainString())
    }

    @Test
    fun `evaluate floors and ceils squares of inexact square roots`() {
        assertEquals("2", ArithmeticExpressionEvaluator.evaluate("floor(sqrt(2)^2)").value.toPlainString())
        assertEquals("3", ArithmeticExpressionEvaluator.evaluate("floor(sqrt(3)^2)").value.toPlainString())
        assertEquals("5", ArithmeticExpressionEvaluator.evaluate("floor(sqrt(5)^2)").value.toPlainString())
        assertEquals("7", ArithmeticExpressionEvaluator.evaluate("floor(sqrt(7)^2)").value.toPlainString())
        assertEquals("10", ArithmeticExpressionEvaluator.evaluate("ceil(sqrt(10)^2)").value.toPlainString())
    }

    @Test
    fun `evaluate does not snap genuinely non-integer values to the nearest whole number`() {
        val result = ArithmeticExpressionEvaluator.evaluate("floor(2 - 1/(3*10^13))")

        assertEquals("1", result.value.toPlainString())
        assertTrue(result.isApproximate)
    }

    @Test
    fun `evaluate caps exact fractional results at sixteen significant figures`() {
        val result = ArithmeticExpressionEvaluator.evaluate("2^-50")

        assertEquals("8.881784197001252E-16", result.value.toString())
        assertTrue(result.isApproximate)
    }

    @Test
    fun `evaluate keeps significant figures for quotients below the approximate scale`() {
        val result = ArithmeticExpressionEvaluator.evaluate("1 / (3 * 10^20)")

        assertEquals("3.3333333333333333333333333333333333333333333333333E-21", result.value.toString())
        assertTrue(result.isApproximate)
    }

    @Test
    fun `evaluate rejects malformed expressions cleanly`() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            ArithmeticExpressionEvaluator.evaluate("2 + )")
        }

        assertTrue(error.message!!.contains("Unexpected token") || error.message!!.contains("Missing"))
    }

    @Test
    fun `evaluate rejects division by zero`() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            ArithmeticExpressionEvaluator.evaluate("10 / 0")
        }

        assertEquals("Division by zero is undefined", error.message)
    }
}
