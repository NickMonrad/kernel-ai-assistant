package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** pattern:money_arithmetic (#2759): money sums route to calculate_arithmetic as decimals, with a money reply. */
class QuickIntentRouterMoneyArithmeticTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun match(input: String): QuickIntentRouter.RouteResult.RegexMatch? =
        router.route(input) as? QuickIntentRouter.RouteResult.RegexMatch

    private fun assertMoneySum(input: String, expression: String) {
        val result = match(input)
        assertTrue(result != null, "expected a regex match for '$input'")
        assertEquals("calculate_arithmetic", result!!.intent.intentName, input)
        assertEquals(expression, result.intent.params["expression"], input)
        assertEquals("money", result.intent.params["output"], input)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "\$4.50 plus \$1.25",
            "NZ\$4.50 minus NZ\$3.99",
            "4 dollars 50 plus 1 dollar 25",
            "4 dollars and 50 cents times 2",
            "3 dollars 99 cents divided by 3",
            "99 cents plus 1 dollar",
            "what's \$4.50 minus \$3.99",
            "how much is \$2 times 3",
            "what's 15 percent of \$80",
        ],
    )
    fun `money amounts route to calculate_arithmetic as decimals with a money reply`(input: String) {
        val expected = mapOf(
            "\$4.50 plus \$1.25" to "4.50 plus 1.25",
            "NZ\$4.50 minus NZ\$3.99" to "4.50 minus 3.99",
            "4 dollars 50 plus 1 dollar 25" to "4.50 plus 1.25",
            "4 dollars and 50 cents times 2" to "4.50 times 2",
            "3 dollars 99 cents divided by 3" to "3.99 divided by 3",
            "99 cents plus 1 dollar" to "0.99 plus 1",
            "what's \$4.50 minus \$3.99" to "4.50 minus 3.99",
            "how much is \$2 times 3" to "2 times 3",
            "what's 15 percent of \$80" to "15 percent of 80",
        )
        assertMoneySum(input, expected.getValue(input))
    }

    @Test
    fun `a number times money gives a money reply, the same as money times a number (#2759 review)`() {
        assertMoneySum("2 times \$4.50", "2 times 4.50")
    }

    @Test
    fun `a money sum keeps its decimal operands for the evaluator`() {
        assertMoneySum("\$4.5 plus \$1", "4.5 plus 1")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            // Currency conversion is not arithmetic.
            "convert 50 NZD to USD",
            "how much is 50 dollars in euros",
            // Prices inside list items and reminders are not sums.
            "add milk \$4.50 to my list",
            "remind me to pay \$20 to Sam",
            // Dictated payloads are never rewritten.
            "text Sam that \$4.50 plus \$1.25 is the total",
            "remember that \$4.50 plus \$1.25 is my budget",
        ],
    )
    fun `money that is a conversion, a list or reminder price, or a payload does not route as money arithmetic`(input: String) {
        val result = router.route(input)
        val isMoneyArithmetic = result is QuickIntentRouter.RouteResult.RegexMatch &&
            result.intent.intentName == "calculate_arithmetic" &&
            result.intent.params.containsKey("output")
        assertFalse(isMoneyArithmetic, "'$input' must not route as money arithmetic, got $result")
    }

    @Test
    fun `a money ratio keeps the plain arithmetic reply, not a money reply (#2759 review)`() {
        val result = match("\$2 over \$3")
        assertTrue(result != null, "expected the calculator route for a money ratio")
        assertEquals("calculate_arithmetic", result!!.intent.intentName)
        assertEquals("2 over 3", result.intent.params["expression"])
        assertFalse(result.intent.params.containsKey("output"))
    }

    @Test
    fun `a phone-number shape still routes as before, with no money reply`() {
        val result = match("555-1234")
        assertTrue(result != null, "expected the existing calculator route for 555-1234")
        assertEquals("calculate_arithmetic", result!!.intent.intentName)
        assertEquals("555-1234", result.intent.params["expression"])
        assertFalse(result.intent.params.containsKey("output"))
    }

    @Test
    fun `a plain calculator phrase is unchanged and has no money reply`() {
        val result = match("12 divided by 3")
        assertTrue(result != null, "expected the existing calculator route")
        assertEquals("calculate_arithmetic", result!!.intent.intentName)
        assertFalse(result.intent.params.containsKey("output"))
    }
}
