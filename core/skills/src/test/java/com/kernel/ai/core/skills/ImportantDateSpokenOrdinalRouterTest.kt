package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2741: "<occasion> is <month> <spoken ordinal>" routes to save_important_date like the digit form
 * ("my anniversary is december 20th"), instead of falling through to save_memory. The router is built as the app
 * builds it (SkillsModule): the contract registry supplies the required slots.
 */
class ImportantDateSpokenOrdinalRouterTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun importantDateMatchOf(phrase: String): QuickIntentRouter.RouteResult.RegexMatch {
        val result = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route(phrase),
            "route('$phrase')",
        )
        assertEquals("save_important_date", result.intent.intentName, "intent for '$phrase'")
        return result
    }

    @ParameterizedTest(name = "{0} -> save_important_date")
    @CsvSource(
        "my anniversary is december twentieth",
        "my anniversary is december twenty fifth",
        "my birthday is june third",
        "my birthday is may first",
        "my anniversary is may twentieth",
    )
    fun `a month and spoken ordinal routes to save_important_date`(phrase: String) {
        val match = importantDateMatchOf(phrase)
        // Both required slots are captured, so the result is a match, not a NeedsSlot.
        assertEquals(true, match.intent.params["label"]?.isNotBlank(), "label for '$phrase'")
        assertEquals(true, match.intent.params["date"]?.isNotBlank(), "date for '$phrase'")
    }

    @Test
    fun `the spoken form routes like the digit form`() {
        val spoken = importantDateMatchOf("my anniversary is december twentieth")
        val digit = importantDateMatchOf("my anniversary is december 20th")
        assertEquals(digit.intent.params["label"], spoken.intent.params["label"])
        assertEquals("december 20th", digit.intent.params["date"])
        assertEquals("december twentieth", spoken.intent.params["date"])
    }

    @Test
    fun `remember that captures the label and the spoken date`() {
        val match = importantDateMatchOf("remember that my wedding anniversary is june third")
        assertEquals("wedding anniversary", match.intent.params["label"])
        assertEquals("june third", match.intent.params["date"])
    }

    @Test
    fun `save captures the label and the spoken date`() {
        val match = importantDateMatchOf("save my daughter's birthday as may twentieth")
        assertEquals("daughter's birthday", match.intent.params["label"])
        assertEquals("may twentieth", match.intent.params["date"])
    }

    @ParameterizedTest(name = "may as a verb is not an important date: {0}")
    @CsvSource(
        "I may be late",
        "remember that I may be late",
        "she may come first",
    )
    fun `may as a modal verb does not route to save_important_date`(phrase: String) {
        val result = router.route(phrase)
        val intent = when (result) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }
        assertNotEquals("save_important_date", intent, "'$phrase' routed to $result")
    }

    @ParameterizedTest(name = "not a month, so not a date: {0}")
    @ValueSource(
        strings = [
            "my birthday is the first",
            "my next appointment is the fifth",
            "my mum's birthday is the twenty first",
            "my favourite number is twenty first",
            "my favourite is soup fifth",
            "my seat is aisle fourth",
            "my parking spot is level third",
            "my birthday is next first",
        ],
    )
    fun `a word and spoken ordinal that is not a month routes to save_memory`(phrase: String) {
        val result = router.route(phrase)
        val intent = when (result) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }
        assertEquals("save_memory", intent, "'$phrase' routed to $result")
    }

    @Test
    fun `a month the spoken ordinal routes to save_important_date`() {
        val may = importantDateMatchOf("my birthday is may the twentieth")
        assertEquals("may the twentieth", may.intent.params["date"])
        val dec = importantDateMatchOf("my anniversary is december the twentieth")
        assertEquals("december the twentieth", dec.intent.params["date"])
    }
}