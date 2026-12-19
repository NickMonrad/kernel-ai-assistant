package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** #2829: stray trailing punctuation and spacing must not block the worded arithmetic route. */
class QuickIntentRouterArithmeticTrailingPunctuationTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    @ParameterizedTest
    @CsvSource(
        "What is 17 times 3 ., 17 times 3",
        "What is 17 times 3., 17 times 3",
        "What is 17 times 3?, 17 times 3",
        "what is 17 times 3, 17 times 3",
        "what's 17 times 3, 17 times 3",
        "17 times 3, 17 times 3",
        "What is 17 times 3 please, 17 times 3",
    )
    fun `worded arithmetic with trailing punctuation routes to calculate_arithmetic`(input: String, expression: String) {
        val result = router.route(input) as? QuickIntentRouter.RouteResult.RegexMatch
        assertTrue(result != null, "expected a regex match for '$input'")
        assertEquals("calculate_arithmetic", result!!.intent.intentName, input)
        assertEquals(expression, result.intent.params["expression"], input)
    }
}
