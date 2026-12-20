package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.slot.parseReminderSlotReply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * #2164 phrasings: word hours with a day part, "night at 12", "<hour> tomorrow night", item day parts,
 * "wake up" exclusion, "on <day> at <time> to <task>", "this evening at N to <task>", and "N to H" times.
 * The clock is Friday 2026-11-27, so tomorrow is 2026-11-28 and the day after tomorrow is 2026-11-29.
 */
class QuickIntentRouterReminderPhrasingTest {

    private val date = LocalDate.of(2026, 11, 27)

    /** Morning, afternoon, evening, and just before midnight: the same phrase must read the same at each. */
    private val clocks = listOf("09:00", "14:00", "19:30", "23:50")

    private fun routerAt(clock: String): QuickIntentRouter {
        val (hour, minute) = clock.split(":").map { it.toInt() }
        return QuickIntentRouter(clock = { date.atTime(hour, minute) })
    }

    private fun route(router: QuickIntentRouter, text: String): QuickIntentRouter.MatchedIntent {
        val result = router.route(text)
        return assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "route('$text')").intent
    }

    /** #2863: a remind-me turn is a reminder, whether it is complete or asks its item; its time and day params are kept. */
    private fun reminderOf(router: QuickIntentRouter, text: String): QuickIntentRouter.MatchedIntent {
        val intent = when (val result = router.route(text)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent
            else -> throw AssertionError("route('$text') ==> $result")
        }
        assertEquals("add_reminder", intent.intentName, text)
        return intent
    }

    private fun askedSlot(
        router: QuickIntentRouter,
        text: String,
        slot: String,
    ): QuickIntentRouter.RouteResult.NeedsSlot {
        val result = router.route(text)
        val needsSlot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, "route('$text')")
        assertEquals("add_reminder", needsSlot.intent.intentName)
        assertEquals(slot, needsSlot.missingSlot.name)
        return needsSlot
    }

    @Test
    fun `word hour after a day part reads the day part, not a morning or evening question`() {
        clocks.forEach { clock ->
            val evening = route(routerAt(clock), "remind me to ring mum tomorrow evening at seven")
            assertEquals("ring mum", evening.params["item"], "at $clock")
            assertEquals("tomorrow", evening.params["day"], "at $clock")
            assertEquals("19:00", evening.params["time"], "at $clock")
            assertNull(evening.params["bare_time"], "at $clock")

            val morning = route(routerAt(clock), "remind me to ring mum tomorrow morning at seven")
            assertEquals("7:00", morning.params["time"], "at $clock")
            assertNull(morning.params["bare_time"], "at $clock")

            val before = route(routerAt(clock), "remind me tomorrow evening at seven to ring mum")
            assertEquals("ring mum", before.params["item"], "at $clock")
            assertEquals("19:00", before.params["time"], "at $clock")
        }
    }

    @Test
    fun `night at 12 is midnight, and tomorrow night at 12 is midnight at the end of tomorrow`() {
        clocks.forEach { clock ->
            val tomorrowNight = route(routerAt(clock), "remind me to ring mum tomorrow night at 12")
            assertEquals("0:00", tomorrowNight.params["time"], "at $clock")
            assertEquals("2026-11-29", tomorrowNight.params["day"], "at $clock")

            val wordTwelve = route(routerAt(clock), "remind me to ring mum tomorrow night at twelve")
            assertEquals("0:00", wordTwelve.params["time"], "at $clock")
            assertEquals("2026-11-29", wordTwelve.params["day"], "at $clock")

            val bare = route(routerAt(clock), "remind me to ring mum at night at 12")
            assertEquals("0:00", bare.params["time"], "at $clock")
            assertNull(bare.params["day"], "at $clock")
        }
    }

    @Test
    fun `tomorrow night at 1 to 4 asks morning or night and keeps the day`() {
        clocks.forEach { clock ->
            (1..4).forEach { hour ->
                val needsSlot = askedSlot(
                    routerAt(clock),
                    "remind me to ring mum tomorrow night at $hour",
                    "time_of_day",
                )
                assertEquals("ring mum", needsSlot.intent.params["item"], "$hour at $clock")
                assertEquals("tomorrow", needsSlot.intent.params["day"], "$hour at $clock")
                assertEquals("0$hour:00", needsSlot.intent.params["bare_time"], "$hour at $clock")
                assertEquals("Morning or night?", needsSlot.missingSlot.promptTemplate, "$hour at $clock")
            }
        }
    }

    @Test
    fun `hour then tomorrow night reads pm for reminders`() {
        clocks.forEach { clock ->
            val before = route(routerAt(clock), "remind me at 9 tomorrow night to ring mum")
            assertEquals("add_reminder", before.intentName, "at $clock")
            assertEquals("ring mum", before.params["item"], "at $clock")
            assertEquals("21:00", before.params["time"], "at $clock")
            assertEquals("tomorrow", before.params["day"], "at $clock")

            val after = route(routerAt(clock), "remind me to ring mum at 9 tomorrow night")
            assertEquals("ring mum", after.params["item"], "at $clock")
            assertEquals("21:00", after.params["time"], "at $clock")
            assertEquals("tomorrow", after.params["day"], "at $clock")
        }
    }

    @Test
    fun `hour then tomorrow night reads pm for alarms, and a remind-me turn is never an alarm`() {
        clocks.forEach { clock ->
            val alarm = route(routerAt(clock), "set an alarm for 9 tomorrow night")
            assertEquals("set_alarm", alarm.intentName, "at $clock")
            assertEquals("21:00", alarm.params["time"], "at $clock")
            assertEquals("tomorrow", alarm.params["day"], "at $clock")

            // #2863: a remind-me turn with a trailing day has no task to place, so it falls through and never sets an alarm.
            val remind = routerAt(clock).route("remind me at 9 tomorrow night")
            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, remind, "at $clock")
        }
    }

    @Test
    fun `night at 12 for an alarm on a named day is midnight at the end of that night`() {
        clocks.forEach { clock ->
            val alarm = route(routerAt(clock), "set an alarm for 12 tomorrow night")
            assertEquals("0:00", alarm.params["time"], "at $clock")
            assertEquals("2026-11-29", alarm.params["day"], "at $clock")
        }
    }

    @Test
    fun `item keeps no day words and the day part is carried to the time question`() {
        clocks.forEach { clock ->
            val evening = askedSlot(routerAt(clock), "remind me to ring mum tomorrow evening", "time")
            assertEquals("ring mum", evening.intent.params["item"], "at $clock")
            assertEquals("tomorrow", evening.intent.params["day"], "at $clock")
            assertEquals("evening", evening.intent.params["day_part"], "at $clock")

            val friday = askedSlot(routerAt(clock), "remind me to book a table for friday night", "time")
            assertEquals("book a table", friday.intent.params["item"], "at $clock")
            assertEquals("friday", friday.intent.params["day"], "at $clock")
            assertEquals("night", friday.intent.params["day_part"], "at $clock")
        }
    }

    @Test
    fun `wake up and get up with a day part and time are not reminders`() {
        clocks.forEach { clock ->
            listOf(
                "remind me to wake up tomorrow morning at 7",
                "remind me to get up tomorrow morning at 7",
            ).forEach { text ->
                val result = routerAt(clock).route(text)
                assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result, "'$text' at $clock")
            }
        }
    }

    @Test
    fun `remind me on a day at a time to a task is a reminder, not an alarm`() {
        clocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me on friday at 3pm to call sam")
            assertEquals("add_reminder", intent.intentName, "at $clock")
            assertEquals("call sam", intent.params["item"], "at $clock")
            assertEquals("friday", intent.params["day"], "at $clock")
            assertEquals("15:00", intent.params["time"], "at $clock")
        }
    }

    @Test
    fun `N to H before the task is the time, not part of the item`() {
        clocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me tomorrow at 10 to 12 to ring mum")
            assertEquals("ring mum", intent.params["item"], "at $clock")
            assertEquals("tomorrow", intent.params["day"], "at $clock")
            assertEquals("11:50", intent.params["time"], "at $clock")
        }
    }

    @Test
    fun `this evening at a bare hour before the task is pm today`() {
        clocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me this evening at 7 to ring mum")
            assertEquals("add_reminder", intent.intentName, "at $clock")
            assertEquals("ring mum", intent.params["item"], "at $clock")
            assertEquals("19:00", intent.params["time"], "at $clock")
            assertEquals("today", intent.params["day"], "at $clock")
            assertEquals("tonight", intent.params["day_cue"], "at $clock")
        }
    }

    @Test
    fun `tomorrow night at 12 30 is 00 30 on the day after, not tomorrow`() {
        clocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to ring mum tomorrow night at 12:30")
            assertEquals("0:30", intent.params["time"], "at $clock")
            assertEquals("2026-11-29", intent.params["day"], "at $clock")
        }
    }

    @Test
    fun `tomorrow night at half past twelve is 00 30 on the day after`() {
        clocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to ring mum tomorrow night at half past twelve")
            assertEquals("0:30", intent.params["time"], "at $clock")
            assertEquals("2026-11-29", intent.params["day"], "at $clock")
        }
    }

    @Test
    fun `an am time keeps its named day when night is in the alarm label`() {
        clocks.forEach { clock ->
            val alarm = route(routerAt(clock), "set an alarm for 12am tomorrow for the night shift")
            assertEquals("set_alarm", alarm.intentName, "at $clock")
            assertEquals("0:00", alarm.params["time"], "at $clock")
            assertEquals("tomorrow", alarm.params["day"], "at $clock")
            val wake = route(routerAt(clock), "wake me up at 12:15am tomorrow for night shift")
            assertEquals("set_alarm", wake.intentName, "at $clock")
            assertEquals("0:15", wake.params["time"], "at $clock")
            assertEquals("tomorrow", wake.params["day"], "at $clock")
        }
    }

    @Test
    fun `an am time in a reminder keeps its named day when night is in the task`() {
        clocks.forEach { clock ->
            val midnight = route(routerAt(clock), "remind me to ring mum at 12am tomorrow for night shift")
            assertEquals("add_reminder", midnight.intentName, "at $clock")
            assertEquals("0:00", midnight.params["time"], "at $clock")
            assertEquals("tomorrow", midnight.params["day"], "at $clock")
            val quarterPast = route(routerAt(clock), "remind me to ring mum at 12:15am tomorrow for night shift")
            assertEquals("0:15", quarterPast.params["time"], "at $clock")
            assertEquals("tomorrow", quarterPast.params["day"], "at $clock")
        }
    }

    @Test
    fun `tomorrow night at 2 in a reminder asks morning or night`() {
        clocks.forEach { clock ->
            val needsSlot = askedSlot(routerAt(clock), "remind me to ring mum at 2 tomorrow night", "time_of_day")
            assertEquals("ring mum", needsSlot.intent.params["item"], "at $clock")
            assertEquals("tomorrow", needsSlot.intent.params["day"], "at $clock")
            assertEquals("02:00", needsSlot.intent.params["bare_time"], "at $clock")
        }
    }

    @Test
    fun `a night shift label after a bare hour on a named day follows the calendar rule on that day`() {
        clocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to ring mum tomorrow at 2 for the night shift")
            assertEquals("tomorrow", intent.params["day"], "at $clock")
            assertEquals("14:00", intent.params["time"], "at $clock")
            assertNull(intent.params["day_part"], "at $clock")
        }
    }

    @Test
    fun `a before-the-night-shift trailing phrase on a named day follows the calendar rule on that day`() {
        clocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to ring mum tomorrow at 2 before the night shift")
            assertEquals("tomorrow", intent.params["day"], "at $clock")
            assertEquals("14:00", intent.params["time"], "at $clock")
            assertNull(intent.params["day_part"], "at $clock")
        }
    }

    @Test
    fun `night in the task after a day and a bare hour does not move the day`() {
        clocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to pack the car on friday at 3 for date night")
            assertEquals("friday", intent.params["day"], "at $clock")
            assertEquals("15:00", intent.params["time"], "at $clock")
            assertNull(intent.params["day_part"], "at $clock")
        }
    }



    @Test
    fun `afternoon after the night shift trailing text is 14 00 on the named day, with no question`() {
        // Restored (#2615): the named-day bare hour no longer asks morning or evening, so the trailing night-shift
        // text gives the calendar time directly (owner 17 Dec).
        clocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to ring mum tomorrow at 2 for the night shift")
            assertEquals("14:00", intent.params["time"], "at $clock")
            assertEquals("tomorrow", intent.params["day"], "at $clock")
        }
    }

    @Test
    fun `today night at 12 is midnight on the day after on the reminder and alarm paths`() {
        clocks.forEach { clock ->
            val reminder = route(routerAt(clock), "remind me to ring mum today night at 12")
            assertEquals("2026-11-28", reminder.params["day"], "reminder at $clock")
            assertEquals("0", reminder.params["hours"], "reminder at $clock")
            val alarm = route(routerAt(clock), "set an alarm for today night at 12")
            assertEquals("2026-11-28", alarm.params["day"], "alarm at $clock")
            assertEquals("0", alarm.params["hours"], "alarm at $clock")
        }
    }

    @Test
    fun `night shift before tomorrow after a bare hour is the calendar time on that day`() {
        clocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to ring mum at 2 for the night shift tomorrow")
            assertEquals("tomorrow", intent.params["day"], "at $clock")
            assertEquals("14:00", intent.params["time"], "at $clock")
            assertNull(intent.params["day_part"], "at $clock")
        }
    }

    @Test
    fun `night shift label on an alarm keeps the bare hour on the named day`() {
        clocks.forEach { clock ->
            val result = routerAt(clock).route("set an alarm for 2 tomorrow for the night shift")
            val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, "at $clock")
            assertEquals("set_alarm", needs.intent.intentName, "at $clock")
            assertEquals("02:00", needs.intent.params["bare_time"], "at $clock")
            assertEquals("tomorrow", needs.intent.params["day"], "at $clock")
        }
    }

    /** The round-3 table: a day part after the hour, with "this" or "on/next <day>" between them (#2164). */
    private val partClocks = listOf("06:00", "09:00", "16:00", "23:50")

    @Test
    fun `at 7 this morning is 7 00 with no question at every clock`() {
        partClocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to ring mum at 7 this morning")
            assertEquals("7:00", intent.params["time"], "at $clock")
        }
    }

    @Test
    fun `at 3 this afternoon is 15 00 at every clock`() {
        partClocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to ring mum at 3 this afternoon")
            assertEquals("15:00", intent.params["time"], "at $clock")
        }
    }

    @Test
    fun `at 7 on saturday morning and at 7 next tuesday morning ask nothing`() {
        partClocks.forEach { clock ->
            val saturday = route(routerAt(clock), "remind me to ring mum at 7 on saturday morning")
            assertEquals("7:00", saturday.params["time"], "saturday at $clock")
            val tuesday = route(routerAt(clock), "remind me to ring mum at 7 next tuesday morning")
            assertEquals("7:00", tuesday.params["time"], "tuesday at $clock")
        }
    }

    @Test
    fun `at 9 on friday evening is 21 00 on friday`() {
        partClocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to ring mum at 9 on friday evening")
            assertEquals("21:00", intent.params["time"], "at $clock")
            assertEquals("friday", intent.params["day"], "at $clock")
        }
    }

    @Test
    fun `at 3 on sunday afternoon is 15 00 on sunday`() {
        partClocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to ring mum at 3 on sunday afternoon")
            assertEquals("15:00", intent.params["time"], "at $clock")
            assertEquals("sunday", intent.params["day"], "at $clock")
        }
    }

    @Test
    fun `at 10 on saturday night is 22 00 on saturday`() {
        partClocks.forEach { clock ->
            val intent = route(routerAt(clock), "remind me to ring mum at 10 on saturday night")
            assertEquals("22:00", intent.params["time"], "at $clock")
            assertEquals("saturday", intent.params["day"], "at $clock")
        }
    }

    @Test
    fun `at 2 on friday night asks morning or night`() {
        partClocks.forEach { clock ->
            val needsSlot = askedSlot(routerAt(clock), "remind me to ring mum at 2 on friday night", "time_of_day")
            assertEquals("Morning or night?", needsSlot.missingSlot.promptTemplate, "at $clock")
            assertEquals("friday", needsSlot.intent.params["day"], "at $clock")
        }
    }

    /** #2615 (owner 17 Dec): a bare hour in reminder phrasing reads by the calendar's rule, 1 to 7 pm, 8 to 11 am, 12 noon. */
    @Test
    fun `bare hour on a named future day in a reminder reads by the calendar rule`() {
        val tomorrowAt2 = reminderOf(routerAt("09:00"), "remind me tomorrow at 2")
        assertEquals("14:00", tomorrowAt2.params["time"])
        assertEquals("tomorrow", tomorrowAt2.params["day"])

        val fridayAt9 = reminderOf(routerAt("09:00"), "remind me on Friday at 9")
        assertEquals("09:00", fridayAt9.params["time"])
        assertEquals("friday", fridayAt9.params["day"])
    }

    @Test
    fun `bare hour with no day that has passed today rolls to tomorrow at the calendar time`() {
        val intent = reminderOf(routerAt("17:00"), "remind me at 4")
        assertEquals("16:00", intent.params["time"])
        assertEquals("tomorrow", intent.params["day"])
    }

    @Test
    fun `am or pm on a reminder time always wins over the calendar rule`() {
        val intent = reminderOf(routerAt("17:00"), "remind me tomorrow at 2am")
        assertEquals("2:00", intent.params["time"])
        assertEquals("tomorrow", intent.params["day"])
    }

    @Test
    fun `set an alarm for a bare hour still asks for the time of day`() {
        val result = routerAt("17:00").route("set an alarm for 6")
        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)
        assertEquals("set_alarm", needs.intent.intentName)
        assertEquals("06:00", needs.intent.params["bare_time"])
    }

    @Test
    fun `wake me at a bare hour stays at that hour in the morning`() {
        val intent = route(routerAt("17:00"), "wake me at 7")
        assertEquals("7:00", intent.params["time"])
    }
}
