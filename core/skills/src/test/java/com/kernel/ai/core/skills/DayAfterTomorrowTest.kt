package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.natives.CalendarEventReplies
import com.kernel.ai.core.skills.natives.CalendarRange
import com.kernel.ai.core.skills.natives.resolveCalendarDateReply
import com.kernel.ai.core.skills.natives.resolveCalendarSchedule
import com.kernel.ai.core.skills.slot.bareAlarmTimeSchedule
import com.kernel.ai.core.skills.slot.parseReminderSlotReply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/** #3240: "the day after tomorrow" was set for tomorrow. Monday 14 December, morning and afternoon: the day is Wednesday. */
class DayAfterTomorrowTest {

    private val clocks = listOf("2026-12-14T09:00:00", "2026-12-14T15:00:00").map(LocalDateTime::parse)

    private fun route(text: String, now: LocalDateTime = clocks[1]) = QuickIntentRouter(clock = { now }).route(text)

    private fun params(route: RouteResult): Map<String, String> = when (route) {
        is RouteResult.RegexMatch -> route.intent.params
        is RouteResult.NeedsSlot -> route.intent.params
        else -> emptyMap()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "remind me the day after tomorrow at 8 to pay the rent",
            "remind me the day after tomorrow to pay the rent",
            "remind me to pay the rent the day after tomorrow",
            "remind me to pay the rent at 8am the day after tomorrow",
            "remind me to pay the rent on the day after tomorrow at 8am",
            "Remind me to pay the rent day after tomorrow at 8am.",
            "remind me at 8am the day after tomorrow to pay the rent",
            "set a reminder for the day after tomorrow to pay the rent",
            "remind me to pay the rent in two days",
            "remind me to pay the rent in 2 days at 8am",
            "remind me to pay the rent at 8am in two days' time",
            "remind me in two days to pay the rent",
        ],
    )
    fun `a reminder`(text: String) = clocks.forEach {
        assertEquals("wednesday" to "pay the rent", params(route(text, it)).let { p -> p["day"] to p["item"] })
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "set an alarm for 7am the day after tomorrow",
            "set an alarm for the day after tomorrow at 7am",
            "set an alarm the day after tomorrow at 7am",
            "wake me up at 7 the day after tomorrow",
            "wake me up day after tomorrow at 7am",
            "set an alarm for 7am in two days",
        ],
    )
    fun `an alarm`(text: String) = clocks.forEach {
        assertEquals(mapOf("day" to "wednesday", "hours" to "7", "minutes" to "0", "time" to "7:00"), params(route(text, it)))
    }

    @ParameterizedTest
    @CsvSource(
        "add dentist to my calendar the day after tomorrow at 2pm, Dentist",
        "add dentist to my calendar at 2pm day after tomorrow, Dentist",
        "schedule a meeting with mum the day after tomorrow at 2pm, Meeting With Mum",
        "I want to add dentist to my calendar the day after tomorrow at 2pm, Dentist",
        "add dentist to my calendar in two days at 2pm, Dentist",
    )
    fun `a calendar event`(text: String, title: String) = clocks.forEach {
        assertEquals(listOf("wednesday", title, "2pm"), params(route(text, it)).let { p -> listOf(p["date"], p["title"], p["time"]) })
    }

    /** What expires or closes on that day is part of the item, so only the time is asked. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "renew my licence, it expires in three days", "renew my licence it expires the day after tomorrow",
            "buy milk, it runs out in two days", "hand in the form, that closes the day after tomorrow",
            "pay the bill, it's due in two days", "go to the library, they close the day after tomorrow",
            "use the voucher that expires in two days",
        ],
    )
    fun `the day that something expires`(item: String) = clocks.forEach {
        val ask = route("remind me to $item", it) as RouteResult.NeedsSlot
        assertEquals("time" to mapOf("item" to item), ask.missingSlot.name to ask.intent.params)
        assertEquals(item to emptyMap<String, String>(), parseReminderSlotReply(item, "item", emptyMap(), it).let { r -> r.value to r.schedule })
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "renew my licence, in three days | thursday", "renew my licence in three days | thursday", "pick it up the day after tomorrow | wednesday",
            "pay it off in two days | wednesday", "take it upstairs the day after tomorrow | wednesday", "return that dress in two days | wednesday",
        ],
    )
    fun `the day to do it`(said: String, day: String) = clocks.forEach { assertEquals(day, params(route("remind me to $said", it))["day"]) }

    /** Speech writes "p.m." with dots. */
    @ParameterizedTest
    @CsvSource(
        "Remind me to call Mum the day after tomorrow at 5:30 p.m., 17:30",
        "Remind me to call Mum the day after tomorrow at 8 a.m., 8:00",
        "Remind me to call Mum at 5:30 p.m. the day after tomorrow., 17:30",
        "Remind me the day after tomorrow at 8 a.m. to call Mum, 8:00",
    )
    fun `a time with dots`(text: String, time: String) = clocks.forEach {
        assertEquals(listOf("call mum", "wednesday", time), params(route(text, it)).let { p -> listOf(p["item"]?.lowercase(), p["day"], p["time"]) })
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "I need an alarm for 7am the day after tomorrow", "I'd like an alarm for the day after tomorrow at 7am",
            "could I have an alarm for 7am the day after tomorrow", "could I have an alarm for the day after tomorrow at 7 a.m.",
        ],
    )
    fun `an alarm that I ask for`(text: String) = clocks.forEach {
        val route = route(text, it) as RouteResult.RegexMatch
        assertEquals(listOf("set_alarm", "wednesday", "7:00"), listOf(route.intent.intentName, route.intent.params["day"], route.intent.params["time"]))
    }

    /** With a time already said, "for the day after tomorrow" is about the item. */
    @ParameterizedTest
    @CsvSource(
        "remind me at 5pm to book a table for the day after tomorrow, book a table for the day after tomorrow, 17:00",
        "remind me at 8pm to pack for the day after tomorrow, pack for the day after tomorrow, 20:00",
        "at 8pm remind me to pack for the day after tomorrow, pack for the day after tomorrow, 20:00",
    )
    fun `what is for that day stays in the item`(text: String, item: String, time: String) = clocks.forEach {
        assertEquals(listOf(item, null, time), params(route(text, it)).let { p -> listOf(p["item"], p["day"], p["time"]) })
    }

    @Test
    fun `each part of a joined request`() {
        val both = route("set an alarm for 7am the day after tomorrow and text mum I'll see her the day after tomorrow") as RouteResult.Clauses
        assertEquals("wednesday", params(both.clauses[0].result)["day"])
        assertEquals("I'll see her the day after tomorrow", params(both.clauses[1].result)["message"])
    }

    @ParameterizedTest
    @CsvSource("three, thursday", "3, thursday", "four, friday", "five, saturday", "six, sunday")
    fun `in some days`(count: String, day: String) =
        assertEquals(day, params(route("remind me to pay the rent at 8am in $count days"))["day"])

    @ParameterizedTest
    @CsvSource(
        "What's on my calendar the day after tomorrow?, day_after_tomorrow",
        "what's on my calendar day after tomorrow, day_after_tomorrow",
        "what do I have on the day after tomorrow, day_after_tomorrow",
        "do I have anything on the day after tomorrow, day_after_tomorrow",
        "what's on my calendar in two days, day_after_tomorrow",
        "what's on my calendar tomorrow, tomorrow",
        "what do I have on tomorrow and the day after tomorrow, tomorrow",
        "what's on my calendar next week, next_week",
        "what's on my calendar in three days, 2026-12-17",
    )
    fun `a question about the calendar`(text: String, range: String?) = clocks.forEach {
        val route = route(text, it) as RouteResult.RegexMatch
        assertEquals("read_calendar_events" to range, route.intent.intentName to route.intent.params["range"])
    }

    @Test
    fun `the calendar shows that day only`() {
        val today = LocalDate.parse("2026-12-14")
        val range = CalendarRange.parse("day_after_tomorrow")
        val window = CalendarEventReplies.readWindow(range, false, today, ZoneOffset.UTC, today.atTime(15, 0).toInstant(ZoneOffset.UTC))
        assertEquals(LocalDate.parse("2026-12-16") to LocalDate.parse("2026-12-17"), window.fromDate to window.toDateExclusive)
        assertEquals("Nothing on your calendar the day after tomorrow.", CalendarEventReplies.formatRead(range, null, emptyList(), ZoneOffset.UTC))
    }

    /** Words that are sent, saved or asked keep what the user said. */
    @Test
    fun `other requests keep the words`() {
        assertEquals("I'll see her the day after tomorrow", params(route("text mum I'll see her the day after tomorrow"))["message"])
        assertEquals("the party is the day after tomorrow", params(route("remember that the party is the day after tomorrow"))["content"])
        assertEquals("pay the rent, it's due in two days", params(route("remind me to pay the rent, it's due in two days"))["item"])
        assertEquals("water the plants in two days or less", params(route("remind me to water the plants in two days or less"))["item"])
    }

    /** With a second day in the message it is not clear which one is meant. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "remind me tomorrow and the day after tomorrow at 8am to take my pills",
            "remind me the day after tomorrow at quarter to five this arvo to call mum",
        ],
    )
    fun `two days stay with the model`(text: String) = assertEquals(true, route(text) is RouteResult.FallThrough)

    @Test
    fun `the answer to the time question keeps the day`() {
        val ask = route("remind me to pay the rent the day after tomorrow") as RouteResult.NeedsSlot
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill("c", PendingSlotRequest(ask.intent.intentName, ask.intent.params, ask.missingSlot))
        val done = manager.onUserReply("c", "8am", now = clocks[1]) as SlotFillResult.Completed
        assertEquals("wednesday" to "8:00", done.params["day"] to done.params["time"])
    }

    /** "8am the day after tomorrow" as the answer to "What time …?". */
    @Test
    fun `the day in the answer`() {
        val ask = route("remind me to pay the rent") as RouteResult.NeedsSlot
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill("c", PendingSlotRequest(ask.intent.intentName, ask.intent.params, ask.missingSlot))
        val reply = manager.onUserReply("c", "8am the day after tomorrow", now = clocks[1])
        assertEquals("wednesday" to "8:00", (reply as? SlotFillResult.Completed)?.params.orEmpty().let { it["day"] to it["time"] }, "$reply")
    }

    @Test
    fun `the day in the answer about an alarm`() {
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill("c", PendingSlotRequest("set_alarm", emptyMap(), SlotSpec("time", "What time?")))
        val done = manager.onUserReply("c", "8am the day after tomorrow", now = clocks[1])
        assertEquals("wednesday", (done as? SlotFillResult.Completed)?.params?.get("day"), "$done")
    }

    /** A bare hour is asked, and the day is still there after the answer. */
    @Test
    fun `the day in the answer about an alarm with a bare hour`() {
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill("c", PendingSlotRequest("set_alarm", emptyMap(), SlotSpec("time", "What time?")))
        val asked = manager.onUserReply("c", "8 the day after tomorrow", now = clocks[1])
        val done = if (asked is SlotFillResult.NeedsMore) manager.onUserReply("c", "morning", now = clocks[1]) else asked
        assertEquals("wednesday", (done as? SlotFillResult.Completed)?.params?.get("day"), "$asked $done")
    }

    /** Quick Actions calls this reader directly, so the day has to be read here and not only in the chat's slot filler. */
    @ParameterizedTest
    @CsvSource("8am the day after tomorrow, 8:00", "The day after tomorrow at 7am., 7:00", "8 the day after tomorrow,")
    fun `an answer about an alarm that Quick Actions reads`(reply: String, time: String?) {
        val read = bareAlarmTimeSchedule("set_alarm", "time", reply, clocks[1])
        assertEquals(listOf("wednesday", time, time == null), listOf(read?.get("day"), read?.get("time"), read.orEmpty().containsKey(BARE_TIME_PARAM)), "$read")
    }

    /** Only a whole clock answer is read, and a day that is set already stays. */
    @ParameterizedTest
    @CsvSource("8am the day after tomorrow or maybe later,", "8am the day after tomorrow, friday", "8am in two days,")
    fun `an answer about an alarm that asks again`(reply: String, day: String?) =
        assertEquals(null, bareAlarmTimeSchedule("set_alarm", "time", reply, clocks[1], if (day == null) emptyMap() else mapOf("day" to day)))

    /** Review of #3241: a day that belongs to the item stays there, and the reminder keeps its own time. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "tell mum I'm back in two days", "pack for our trip in two days", "order the cake for the party in three days",
            "study for my exam in four days", "text Sam that we fly out the day after tomorrow", "tell mum we're away the day after tomorrow",
            "ask mum if she's free the day after tomorrow", "tell mum the party is the day after tomorrow",
            "tell mum the flight leaves the day after tomorrow",
        ],
    )
    fun `a day in the item stays in the item`(item: String) = clocks.forEach { now ->
        for (head in listOf("Remind me at 7pm to", "at 7pm remind me to", "set a reminder for 7pm to")) {
            val params = params(route("$head $item", now))
            assertEquals(listOf(item, "19:00", null), listOf(params["item"], params["time"], params["day"]), "$head $item")
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["tell mum I'm back in two days", "let Sam know we're away in three days", "text Sam that we fly out the day after tomorrow"])
    fun `also without a time`(item: String) {
        val ask = route("remind me to $item") as RouteResult.NeedsSlot
        assertEquals(listOf(item, null, "time"), listOf(ask.intent.params["item"], ask.intent.params["day"], ask.missingSlot.name))
    }

    @ParameterizedTest
    @CsvSource(
        "remind me at 5pm to call mum the day after tomorrow, call mum",
        "remind me at 5pm to do that the day after tomorrow, do that",
        "remind me at 5pm to text Sam the day after tomorrow, text Sam",
        "remind me at 5pm in two days to tell mum I'm back, tell mum I'm back",
        "'remind me to call mum the day after tomorrow, at 5pm', call mum",
        "'remind me the day after tomorrow, at 5pm, to call mum', call mum",
    )
    fun `the day of the reminder`(text: String, item: String) = clocks.forEach {
        assertEquals(listOf("wednesday", item, "17:00"), params(route(text, it)).let { p -> listOf(p["day"], p["item"], p["time"]) }, text)
    }

    /** "Tomorrow, at 5pm" kept the day in the item, and the reminder was set for today. */
    @ParameterizedTest
    @CsvSource("tomorrow, tomorrow", "on Friday, friday")
    fun `a comma before the time`(said: String, day: String) = clocks.forEach {
        assertEquals(listOf(day, "call mum", "17:00"), params(route("remind me to call mum $said, at 5pm", it)).let { p -> listOf(p["day"], p["item"], p["time"]) })
        assertEquals("dinner is $said, at 5pm", params(route("remember that dinner is $said, at 5pm", it))["content"])
    }

    /** The reader that Quick Actions, the chat and the model's own call share. */
    @ParameterizedTest
    @CsvSource("the day after tomorrow,", "The day after tomorrow.,", "day after tomorrow at 8am, 8am", "at 8am the day after tomorrow, 8am")
    fun `the answer to What day`(reply: String, time: String?) = clocks.forEach {
        val clock = Clock.fixed(it.toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        assertEquals(LocalDate.parse("2026-12-16"), resolveCalendarDateReply(reply, clock), reply)
        assertEquals(LocalDate.parse("2026-12-16") to time, resolveCalendarSchedule(reply, null, clock), reply)
    }

    @ParameterizedTest
    @CsvSource(
        "ring mum the day after tomorrow at 8am, ring mum, wednesday, 8:00",
        "ring mum the day after tomorrow, ring mum, wednesday,",
        "text Sam that we fly out the day after tomorrow, text Sam that we fly out the day after tomorrow,,",
        "ring mum in two days, ring mum in two days,,",
        "ring mum tomorrow at 8am, ring mum, tomorrow, 8:00",
    )
    fun `the answer to What should I remind you about`(reply: String, item: String, day: String?, time: String?) = clocks.forEach {
        val read = parseReminderSlotReply(reply, "item", now = it)
        assertEquals(listOf(item, day, time), listOf(read.value, read.schedule["day"], read.schedule["time"]), reply)
    }
}
