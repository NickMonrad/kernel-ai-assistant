package com.kernel.ai.core.memory.usecase

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SummaryNumbersTest {

    @Test
    fun `numbers are compared by value`() {
        val same = listOf(
            "4,827" to "4827", "$1,234,567." to "1234567", "two" to "2", "Twenty-five" to "25", "forty two" to "42",
            "2.50" to "2.5", "5.00" to "5", "3rd" to "third", "10km" to "ten km", "a dozen" to "12", "zero" to "0",
            "two hundred" to "200", "two hundred and five" to "205", "3.5 million" to "3500000",
            "three thousand four hundred and twenty one" to "3,421", "twenty third" to "23rd", "a hundred" to "100",
        )
        for ((a, b) in same) assertEquals(SummaryNumbers.inText(b), SummaryNumbers.inText(a), "$a = $b")
    }

    @Test
    fun `each number is found on its own`() {
        assertEquals(setOf("7", "9"), SummaryNumbers.inText("My kids are 7 and nine."))
        assertEquals(setOf("7", "9"), SummaryNumbers.inText("seven and 9, not someone or tenants"))
        assertEquals(setOf("4", "827"), SummaryNumbers.inText("4, 827"))
        assertEquals(emptySet<String>(), SummaryNumbers.inText("The user's first car was a second-hand wagon"))
    }

    @Test
    fun `what is no single value stands for itself`() {
        assertEquals(setOf("7:30"), SummaryNumbers.inText("up at 7:30am"))
        assertEquals(setOf("021"), SummaryNumbers.inText("021"))
        assertEquals(setOf("12/03/2026"), SummaryNumbers.inText("on 12/03/2026."))
        assertEquals(setOf("nineteen eighty four"), SummaryNumbers.inText("in nineteen eighty four"))
        assertEquals(setOf("two three"), SummaryNumbers.inText("two three"))
    }
}
