package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** #2447: "when is" questions about King's Birthday, Labour Day and Matariki route to get_date_diff. */
class NzHolidayRoutingTest {

    private val router = QuickIntentRouter()

    private fun regexMatch(input: String): QuickIntentRouter.RouteResult.RegexMatch {
        val result = router.route(input)
        assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "Expected regex match for '$input', got $result")
        return result as QuickIntentRouter.RouteResult.RegexMatch
    }

    @Test
    fun `when's King's Birthday this year routes with the this year word`() {
        val match = regexMatch("when's King's Birthday this year")
        assertEquals("get_date_diff", match.intent.intentName)
        assertEquals("King's Birthday", match.intent.params["target_date"])
        assertEquals("this", match.intent.params["year"])
    }

    @Test
    fun `when is Matariki next year routes with the next year word`() {
        val match = regexMatch("when is Matariki next year")
        assertEquals("get_date_diff", match.intent.intentName)
        assertEquals("Matariki", match.intent.params["target_date"])
        assertEquals("next", match.intent.params["year"])
    }

    @Test
    fun `when is the labour day this year strips the article`() {
        val match = regexMatch("when is the labour day this year")
        assertEquals("get_date_diff", match.intent.intentName)
        assertEquals("labour day", match.intent.params["target_date"])
        assertEquals("this", match.intent.params["year"])
    }

    @Test
    fun `when's King's Birthday without a year routes with the event as target`() {
        val match = regexMatch("when's King's Birthday")
        assertEquals("get_date_diff", match.intent.intentName)
        assertEquals("King's Birthday", match.intent.params["target_date"])
    }

    @Test
    fun `when is Matariki with an explicit year keeps the year in the target`() {
        val match = regexMatch("when is Matariki 2027")
        assertEquals("get_date_diff", match.intent.intentName)
        assertEquals("Matariki 2027", match.intent.params["target_date"])
    }

    @Test
    fun `when's Queen's Birthday this year routes with the this year word`() {
        val match = regexMatch("when's Queen's Birthday this year")
        assertEquals("get_date_diff", match.intent.intentName)
        assertEquals("Queen's Birthday", match.intent.params["target_date"])
        assertEquals("this", match.intent.params["year"])
    }

    @Test
    fun `when is a non-holiday this year still falls through to the model`() {
        val result = router.route("when is Christmas this year")
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result, "result=$result")
    }
}
