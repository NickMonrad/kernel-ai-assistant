package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/**
 * #2536: calendar and list slot bugs found in the #2535 review. "add eggs to the list" is not a list called "eggs to the";
 * "June 5 3pm" keeps its time; "for 2 hours" is a duration, not a time; "June 5 3 tonight" keeps the date and asks the
 * am or pm question. Negatives keep the existing list-create and calendar routes.
 */
class QuickIntentRouterCalendarListSlotsTest {

    private val router = QuickIntentRouter(clock = { LocalDateTime.of(2026, 12, 11, 14, 0) })

    private fun intentOf(input: String): String? = when (val result = router.route(input)) {
        is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
        is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
        is QuickIntentRouter.RouteResult.ClassifierMatch -> result.intent.intentName
        else -> null
    }

    private fun paramsOf(input: String): Map<String, String> = when (val result = router.route(input)) {
        is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.params
        is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.params
        else -> emptyMap()
    }

    @Test
    fun `add to the list with no time asks which list, as before (#2536)`() {
        val needs = assertInstanceOf(
            QuickIntentRouter.RouteResult.NeedsSlot::class.java,
            router.route("add eggs to the list"),
        )
        assertEquals("add_to_list", needs.intent.intentName)
        assertEquals("eggs", needs.intent.params["item"])
    }

    @Test
    fun `add to the list with a time is not a create_list named to the list, and falls through to the model (#2536)`() {
        // Not routed by regex: no add_to_list pattern takes a trailing time, and adding one would drop the time.
        // The model handles it (FallThrough), so the phrase never becomes create_list.
        val input = "add eggs to the list tonight at 3"
        assertEquals(null, intentOf(input), "regex route for '$input'")
        assertFalse(paramsOf(input).values.any { it.contains("to the") }, "list name from 'to the' for '$input'")
    }

    @Test
    fun `create_list still routes when a to the phrase follows the list noun (#2536)`() {
        assertEquals("create_list", intentOf("make a packing list for the trip to the beach"))
        assertEquals("create_list", intentOf("create a shopping list to take to the bach"))
    }

    @Test
    fun `create a list and make a shopping list keep their create_list route (#2536)`() {
        assertEquals("create_list", intentOf("create a grocery list"))
        assertEquals("create_list", intentOf("make a shopping list for my meal plan"))
        assertEquals("create_list", intentOf("create a list called groceries"))
    }

    @Test
    fun `june 5 3pm keeps the 3pm time through the router (#2536)`() {
        val needs = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("add dentist on June 5 3pm to my calendar"),
        ).intent
        assertEquals("create_calendar_event", needs.intentName)
        assertEquals("3pm", needs.params["time"])
        assertEquals("5 June", needs.params["date"])
    }

    @Test
    fun `june 5 3 for 2 hours is 15 00, not 14 00 (#2536)`() {
        val params = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("add dentist on June 5 3 for 2 hours to my calendar"),
        ).intent.params
        assertEquals("15:00", params["time"])
    }

    @Test
    fun `june 5 3 tonight keeps the date and asks am or pm (#2536)`() {
        val needs = assertInstanceOf(
            QuickIntentRouter.RouteResult.NeedsSlot::class.java,
            router.route("add dentist on June 5 3 tonight to my calendar"),
        )
        assertEquals("create_calendar_event", needs.intent.intentName)
        assertEquals("time", needs.missingSlot.name)
        assertEquals("5 June", needs.intent.params["date"])
    }

    @Test
    fun `great 8 at 3 is a 3pm event, not an 8am one (#2536)`() {
        val result = router.route("create an event called great 8 at 3 tomorrow")
        val params = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result).intent.params
        assertEquals("15:00", params["time"])
    }
}
