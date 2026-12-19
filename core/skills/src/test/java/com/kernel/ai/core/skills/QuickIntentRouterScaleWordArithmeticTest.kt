package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** pattern:number_scale_word (#2781): scaled operands in a calculator sum route to calculate_arithmetic as exact numbers. */
class QuickIntentRouterScaleWordArithmeticTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun match(input: String): QuickIntentRouter.RouteResult.RegexMatch? =
        router.route(input) as? QuickIntentRouter.RouteResult.RegexMatch

    @ParameterizedTest
    @CsvSource(
        "10 million divided by 3, 10000000 divided by 3",
        "what's 2.5 billion times 4, 2500000000 times 4",
        "3 thousand plus 500, 3000 plus 500",
        "1.2 million minus 200 thousand, 1200000 minus 200000",
        "half a million plus 1, 500000 plus 1",
        "a million plus 1, 1000000 plus 1",
        "what is 10 million divided by 3, 10000000 divided by 3",
        "how much is 3 thousand times 2, 3000 times 2",
        "what's 15 percent of 2 million, 15 percent of 2000000",
        "calculate 2 million over 4, 2000000 over 4",
    )
    fun `scaled operands route to calculate_arithmetic as exact plain numbers`(input: String, expression: String) {
        val result = match(input)
        assertTrue(result != null, "expected a regex match for '$input'")
        assertEquals("calculate_arithmetic", result!!.intent.intentName, input)
        assertEquals(expression, result.intent.params["expression"], input)
        assertEquals(null, result.intent.params["output"], "a plain number sum keeps the plain reply: $input")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "a million things to do",
            "set a timer for 3 thousand seconds",
            "remind me in 2 thousand years",
            "convert 2 million yen to NZD",
            "add 3 thousand steps to my note",
            "text Sam that 2 million plus 1 is the total",
            "remember that 10 million divided by 3 is the answer",
            "what happened 2 million years ago",
            "call 021 555 0199 plus 2 thousand",
        ],
    )
    fun `scale words that are not a calculator sum do not route to calculate_arithmetic`(input: String) {
        val result = router.route(input)
        val isArithmetic = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName == "calculate_arithmetic"
        assertFalse(isArithmetic, "'$input' must not route to calculate_arithmetic")
    }
}
