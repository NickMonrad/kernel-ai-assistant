package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/**
 * #2521: "add X tonight at 3" and "add X this evening at 3", without "to my calendar", route to the calendar handling
 * and ask "3am or 3pm?" for a bare hour 1 to 4 or 12, as the "to my calendar" forms do (#2510). List, reminder, alarm,
 * timer and note phrasing keep their own routes. #2514: "June 5 3" reads its trailing hour as "June 5 at 3" does.
 */
class QuickIntentRouterCalendarTonightTest {

    private val router = QuickIntentRouter(clock = { LocalDateTime.of(2026, 12, 11, 14, 0) })

    /** The intent name the router picks for [input], or null when it falls through. */
    private fun intentOf(input: String): String? = when (val result = router.route(input)) {
        is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
        is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
        is QuickIntentRouter.RouteResult.ClassifierMatch -> result.intent.intentName
        else -> null
    }

    private fun askedAmPm(input: String, hour: String = "3") {
        val result = router.route(input)
        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, "Expected ask for '$input'")
        assertEquals("create_calendar_event", needs.intent.intentName, "Wrong intent for '$input'")
        assertEquals("time", needs.missingSlot.name, "Wrong missing slot for '$input'")
        assertEquals("What time — ${hour}am or ${hour}pm?", needs.missingSlot.promptTemplate, "Wrong prompt for '$input'")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "add dentist tonight at 3",
            "add dentist this evening at 3",
            "add dentist tonight at 1",
            "add dentist this evening at 12",
            "create dentist tonight at 3",
            "schedule dentist this evening at 3",
            "book dentist tonight at 3",
            "add a dentist appointment tonight at 3",
        ],
    )
    fun `tonight or this evening with a bare hour 1 to 4 or 12 asks am or pm`(input: String) {
        askedAmPm(input, hour = input.substringAfterLast(' '))
    }

    @Test
    fun `tonight at 7 is pm without a question, like the to my calendar form`() {
        val result = router.route("add dentist tonight at 7")
        val matched = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("create_calendar_event", matched.intent.intentName)
        assertEquals("19:00", matched.intent.params["time"])
        assertNull(matched.intent.params["ambiguous_time"])
    }

    @Test
    fun `this evening at 7 is pm without a question`() {
        val result = router.route("add dentist this evening at 7")
        val matched = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("19:00", matched.intent.params["time"])
    }

    @Test
    fun `the to my calendar form still asks the same question`() {
        askedAmPm("add dentist tonight at 3 to my calendar")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "add milk to my list tonight at 3",
            "add milk to the shopping list tonight at 3",
            "add dentist to my list tonight at 3",
            "add a reminder tonight at 3",
            "add reminder dentist tonight at 3",
            "add an alarm tonight at 3",
            "add alarm dentist tonight at 3",
            "add a timer tonight at 3",
            "add a note tonight at 3",
        ],
    )
    fun `list reminder alarm timer and note phrasing never becomes a calendar event`(input: String) {
        assertNotEquals("create_calendar_event", intentOf(input), "Calendar route for '$input'")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "remind me tonight at 3",
            "remind me this evening at 3",
            "set an alarm for tonight at 3",
            "set a reminder tonight at 3",
        ],
    )
    fun `reminder and alarm phrasing keeps its own route`(input: String) {
        assertNotEquals("create_calendar_event", intentOf(input), "Calendar route for '$input'")
    }

    @Test
    fun `an add with no bare hour after tonight is not this route`() {
        assertNotEquals("create_calendar_event", intentOf("add milk tonight"), "Calendar route for 'add milk tonight'")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "add memo tonight at 3",
            "add a memo tonight at 3",
            "add a voice memo tonight at 3",
            "create a voice memo tonight at 7",
            "add to-do call mum tonight at 3",
            "add to do call mum tonight at 3",
            "add todo call mum tonight at 3",
            "add task call mum tonight at 3",
            "add tasks call mum tonight at 3",
            "add playlist road trip tonight at 3",
            "add important date tonight at 3",
            "add 3 apples tonight at 4",
            "add R2D2 meetup tonight at 3",
            "add team 5 practice tonight at 7",
        ],
    )
    fun `memo todo task playlist important date and digit titles never become a calendar event`(input: String) {
        assertNotEquals("create_calendar_event", intentOf(input), "Calendar route for '$input'")
    }

    @Test
    fun `a number before tonight is a party size, and the at time is the time`() {
        val table = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("book a table for 4 tonight at 7"),
        ).intent
        assertEquals("create_calendar_event", table.intentName)
        assertEquals("19:00", table.params["time"])
        val dinner = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("add dinner for 2 tonight at 7"),
        ).intent
        assertEquals("19:00", dinner.params["time"])
    }

    @Test
    fun `a number before tonight with a bare at hour still asks am or pm`() {
        askedAmPm("add dinner for 4 tonight at 3", hour = "3")
    }

    // #2514: the trailing hour after a day and month agrees with "at <hour>" after it, both through the router (with
    // the "to my calendar" ending the device test uses) and through the extractor.

    @Test
    fun `june 5 3 and june 5 at 3 both give 15 00 through the router`() {
        val trailing = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("add dentist on June 5 3 to my calendar"),
        ).intent.params
        val atTime = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("add dentist on June 5 at 3 to my calendar"),
        ).intent.params
        assertEquals("15:00", trailing["time"])
        assertEquals("15:00", atTime["time"])
    }

    @Test
    fun `june 5 3 with the day part morning is 03 00, like at 3 in the morning`() {
        val trailing = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("add dentist on June 5 3 in the morning to my calendar"),
        ).intent.params
        assertEquals("03:00", trailing["time"])
    }
}
