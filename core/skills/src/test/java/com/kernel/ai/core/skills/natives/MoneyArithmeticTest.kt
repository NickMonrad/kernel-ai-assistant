package com.kernel.ai.core.skills.natives

import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** pattern:money_arithmetic (#2759): the money helper, without the router. */
class MoneyArithmeticTest {

    @Test
    fun `money amounts become decimals`() {
        assertEquals("4.50 plus 1.25", MoneyArithmetic.normalizeOperands("\$4.50 plus \$1.25"))
        assertEquals("4.5", MoneyArithmetic.normalizeOperands("\$4.5"))
        assertEquals("4.50 minus 3.99", MoneyArithmetic.normalizeOperands("NZ\$4.50 minus NZ\$3.99"))
        assertEquals("4.50 times 2", MoneyArithmetic.normalizeOperands("4 dollars and 50 cents times 2"))
        assertEquals("4.50 times 2", MoneyArithmetic.normalizeOperands("4 dollars 50 times 2"))
        assertEquals("4 plus 0.05", MoneyArithmetic.normalizeOperands("4 dollars plus 5 cents"))
        assertEquals("0.99 plus 1", MoneyArithmetic.normalizeOperands("99 cents plus 1 dollar"))
    }

    @Test
    fun `bare numbers and operators are left as typed`() {
        assertEquals("12 divided by 3", MoneyArithmetic.normalizeOperands("12 divided by 3"))
        assertEquals("15 percent of 80", MoneyArithmetic.normalizeOperands("15 percent of \$80"))
    }

    @Test
    fun `the expression regex needs a money word and an operator`() {
        assertTrue(MoneyArithmetic.EXPRESSION_RE.matches("\$4.50 plus \$1.25"))
        // A bare calculator phrase has no money word, so the existing patterns keep it.
        assertTrue(!MoneyArithmetic.EXPRESSION_RE.matches("15 percent of 80"))
        assertTrue(!MoneyArithmetic.EXPRESSION_RE.matches("12 divided by 3"))
        // Percent is not cents: the word "percent" holds "cent" but not as a word.
        assertTrue(!MoneyArithmetic.EXPRESSION_RE.matches("15 percent of 80"))
        // A single amount is not a sum.
        assertTrue(!MoneyArithmetic.EXPRESSION_RE.matches("\$4.50"))
    }

    @Test
    fun `under one dollar the reply is cents`() {
        assertEquals("The result is 51 cents.", MoneyArithmetic.reply(BigDecimal("0.51"), isApproximate = false))
        assertEquals("The result is 0 cents.", MoneyArithmetic.reply(BigDecimal("0"), isApproximate = false))
        assertEquals("The result is -25 cents.", MoneyArithmetic.reply(BigDecimal("-0.25"), isApproximate = false))
    }

    @Test
    fun `one dollar or more the reply is dollars`() {
        assertEquals("The result is \$3.75.", MoneyArithmetic.reply(BigDecimal("3.75"), isApproximate = false))
        assertEquals("The result is \$12.00.", MoneyArithmetic.reply(BigDecimal("12"), isApproximate = false))
        assertEquals("The result is -\$1.50.", MoneyArithmetic.reply(BigDecimal("-1.5"), isApproximate = false))
    }

    @Test
    fun `an inexact money result is rounded to the cent and marked approximate`() {
        assertEquals("The result is approximately \$3.33.", MoneyArithmetic.reply(BigDecimal("3.3333"), isApproximate = true))
        assertEquals("The result is approximately 33 cents.", MoneyArithmetic.reply(BigDecimal("0.3333"), isApproximate = true))
    }

    @Test
    fun `a sum, a difference, a product or quotient by a plain number, and percent of take a money reply`() {
        assertTrue(MoneyArithmetic.isMoneyResult("\$4.50 plus \$1.25"))
        assertTrue(MoneyArithmetic.isMoneyResult("\$4.50 minus \$3.99"))
        assertTrue(MoneyArithmetic.isMoneyResult("\$4.50 times 2"))
        // Money on the right of a product is money too: number times money (review #2783).
        assertTrue(MoneyArithmetic.isMoneyResult("2 times \$4.50"))
        assertTrue(MoneyArithmetic.isMoneyResult("2 multiplied by \$4.50"))
        assertTrue(MoneyArithmetic.isMoneyResult("\$10 divided by 4"))
        assertTrue(MoneyArithmetic.isMoneyResult("\$10 over 4"))
        assertTrue(MoneyArithmetic.isMoneyResult("15 percent of \$80"))
    }

    @Test
    fun `a money ratio, product or power, or a mod keeps the plain arithmetic reply`() {
        assertFalse(MoneyArithmetic.isMoneyResult("\$2 over \$3"))
        assertFalse(MoneyArithmetic.isMoneyResult("\$10 divided by \$2"))
        assertFalse(MoneyArithmetic.isMoneyResult("\$4.50 times \$2"))
        assertFalse(MoneyArithmetic.isMoneyResult("\$4.50 multiplied by \$2"))
        assertFalse(MoneyArithmetic.isMoneyResult("\$2 mod 3"))
        assertFalse(MoneyArithmetic.isMoneyResult("\$2 to the power of 3"))
        assertFalse(MoneyArithmetic.isMoneyResult("\$2 raised to 3"))
    }
}
