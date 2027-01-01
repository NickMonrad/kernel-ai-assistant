package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.parseReminderSlotReply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** #3322: a reminder or an alarm for a date with its year is set for that date, never silently for today or tomorrow. */
class DateWithYearRouterTest {

    /** Tue 29 Dec 2026 20:00. */
    private val now = LocalDateTime.of(2026, 12, 29, 20, 0)

    /** With the contracts, a value that its validator refuses is asked again, as in the app. */
    private val checkedRouter = QuickIntentRouter(clock = { now }, intentContractRegistry = IntentContractRegistry())

    private fun route(phrase: String) = QuickIntentRouter(clock = { now }).route(phrase)

    private fun params(phrase: String, intent: String): Map<String, String> {
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, route(phrase), phrase).intent
        assertEquals(intent, match.intentName, phrase)
        return match.params
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Remind me to renew my licence on 1 March 2027 at 9am",
            "Remind me to renew my licence on March 1 2027 at 9am",
            "Remind me to renew my licence on March 1st, 2027 at 9am",
            "Remind me to renew my licence on March 1st, 2027, at 9am",
            "Remind me to renew my licence on the 1st of March 2027 at 9am",
            "Remind me to renew my licence 1 March 2027 at 9am",
            "Remind me to renew my licence on 1 March 2027 9am",
            "Remind me to renew my licence at 9am on 1 March 2027.",
            "Remind me to renew my licence at 9am, 1 March 2027",
            "Remind me on 1 March 2027 at 9am to renew my licence",
            "Remind me at 9am on 1 March 2027 to renew my licence",
            "On 1 March 2027 at 9am remind me to renew my licence",
            "Set a reminder for 1 March 2027 at 9am to renew my licence",
            "Set a reminder to renew my licence on 1 March 2027 at 9am",
            "Add a reminder to renew my licence at 9am on 1 March 2027",
            "don't let me forget to renew my licence on 1 March 2027 at 9am",
            "could you remind me to renew my licence on 1 march 2027 at 9am please",
            "remind me to renew my licence on monday, 1 march 2027 at 9am",
            "remind me to renew my licence on monday the 1st of march 2027 at 9am",
            "remind me to renew my licence on the first of march twenty twenty seven at nine am",
            "remind me to renew my licence on 1 Mar 2027 at 9am",
            "remind me to renew my licence on 1 March '27 at 9am",
            "remind me to renew my licence on 1 March next year at 9am",
            "remind me to renew my licence on 1/3/2027 at 9am",
            "remind me to renew my licence on 2027-03-01 at 9am",
        ],
    )
    fun `a reminder keeps the date and its title has no date`(phrase: String) {
        val p = params(phrase, "add_reminder")
        assertEquals("renew my licence", p["item"], phrase)
        assertEquals("1 March 2027", p["day"], phrase)
        assertEquals("9", p["hours"], phrase)
        assertNull(p[DAY_CONFLICT_PARAM], phrase)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Set an alarm for 6:45 am on 2 March 2027",
            "Set an alarm for 6:45 am on 2 March 2027.",
            "Set an alarm for 6:45 am 2 March 2027",
            "Set an alarm for 2 March 2027 at 6:45 am",
            "Set an alarm on 2 March 2027 at 6:45 am",
            "Set an alarm for March 2nd, 2027 at 6:45 am",
            "Set an alarm for 6:45 am on the 2nd of March 2027",
            "Set an alarm for 6:45 am on Tuesday 2 March 2027",
            "Set an alarm for 6:45 am on 2/3/2027",
            "wake me up at 6:45 am on 2 March 2027",
            "wake me up on 2 March 2027 at 6:45 am",
        ],
    )
    fun `an alarm keeps the date`(phrase: String) {
        val p = params(phrase, "set_alarm")
        assertEquals("6:45", p["time"], phrase)
        assertEquals("2 March 2027", p["day"], phrase)
        assertNull(p["label"], phrase)
        // Both screens run this check before the alarm is set: a date it does not accept is asked again.
        assertNull(checkedRouter.pendingSlotFor("set_alarm", p), phrase)
    }

    @Test
    fun `an alarm for a date that does not exist asks the day, and one that has passed goes on to be refused`() {
        for (day in listOf("31 June 2027", "29 February 2027", "1/3/27")) {
            assertEquals("day", checkedRouter.pendingSlotFor("set_alarm", mapOf("time" to "6:45", "day" to day))?.missingSlot?.name, day)
        }
        assertNull(checkedRouter.pendingSlotFor("set_alarm", mapOf("time" to "6:45", "day" to "2 March 2025")))
    }

    @Test
    fun `the label and the morning or evening question keep the date`() {
        assertEquals("flight", params("set an alarm for 6:45 am on 2 March 2027 called flight", "set_alarm")["label"])
        val asked = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, route("set an alarm for 7 on 2 March 2027"))
        assertEquals("2 March 2027", asked.intent.params["day"])
    }

    @ParameterizedTest
    @CsvSource(
        "remind me to renew my licence on 1 March 2025 at 9am,add_reminder,1 March 2025",
        "remind me to renew my licence on 31 June 2027 at 9am,add_reminder,31 June 2027",
        "remind me to renew my licence on 29 February 2027 at 9am,add_reminder,29 February 2027",
        "remind me to renew my licence on 1/3/27 at 9am,add_reminder,1/3/27",
        "set an alarm for 6:45 am on 2 March 2025,set_alarm,2 March 2025",
        "set an alarm for 6:45 am on 31 June 2027,set_alarm,31 June 2027",
    )
    fun `a date that has passed or does not exist reaches the action as said, which refuses it`(phrase: String, intent: String, day: String) {
        assertEquals(day, params(phrase, intent)["day"])
    }

    @Test
    fun `a weekday that does not fit the date is asked`() {
        assertEquals(
            "The 1st of March is a Monday. Did you mean Monday the 1st of March, or Tuesday the 2nd of March?",
            params("remind me to call mum on tuesday 1 march 2027 at 9am", "add_reminder")[DAY_CONFLICT_PARAM],
        )
        assertTrue(DAY_CONFLICT_PARAM in params("set an alarm for 7am on monday 2 march 2027", "set_alarm"))
    }

    @Test
    fun `without a time the date is kept and the time is asked`() {
        val asked = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, route("remind me to renew my licence on 1 March 2027"))
        assertEquals("time", asked.missingSlot.name)
        assertEquals(mapOf("item" to "renew my licence", "day" to "1 March 2027"), asked.intent.params)
        val reply = parseReminderSlotReply("9am", "time", asked.intent.params, now)
        assertEquals("1 March 2027", reply.schedule["day"])
    }

    @ParameterizedTest
    @CsvSource(
        "1 March 2027 at 9am,1 March 2027,09:00",
        "at 9am on 1 March 2027,1 March 2027,09:00",
    )
    fun `a date in the answer to When is that date`(answer: String, day: String, time: String) {
        val reply = parseReminderSlotReply(answer, "time", mapOf("item" to "renew my licence"), now)
        assertNull(reply.value)
        assertEquals(day, reply.schedule["day"])
        assertEquals(time, reply.schedule["time"]?.padStart(5, '0'))
    }

    /** The date is in the task, so the reminder keeps its own day and its words. */
    @ParameterizedTest
    @CsvSource(
        "remind me tomorrow at 9am to book flights for 1 March 2027,book flights for 1 March 2027,tomorrow",
        "remind me to pay the invoice dated 1 March 2025 tomorrow at 9am,pay the invoice dated 1 March 2025,tomorrow",
        "remind me to check the 1 March 2027 booking at 5pm,check the 1 March 2027 booking,",
        "remind me at 5pm to book a table for 1 March 2027,book a table for 1 March 2027,",
        "remind me at 5pm to tell mum I'm back on 1 March 2027,tell mum I'm back on 1 March 2027,",
    )
    fun `a date in the task stays there`(phrase: String, item: String, day: String?) {
        val p = params(phrase, "add_reminder")
        assertEquals(item, p["item"])
        assertEquals(day, p["day"])
    }

    @ParameterizedTest
    @CsvSource(
        "remind me to pay the invoice from 1 March 2025 at 5pm,pay the invoice from 1 March 2025",
        "remind me to book flights for 1 March 2027 at 9am,book flights for 1 March 2027",
    )
    fun `a clock beside the date of the task is asked`(phrase: String, item: String) {
        val asked = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, route(phrase), phrase)
        assertEquals("time" to mapOf("item" to item), asked.missingSlot.name to asked.intent.params)
    }

    @Test
    fun `a date in the reason for an alarm is not its day`() {
        assertNull(params("set an alarm for 7am because the exam is on 1 March 2027", "set_alarm")["day"])
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "set an alarm for 7am on 2 March 2027 and remind me to call mum",
            "remind me to call mum on 1 March 2027 and 5 March 2027 at 9am",
        ],
    )
    fun `a date that is not read as the day goes to the model`(phrase: String) {
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route(phrase), phrase)
    }

    /** Each sentence with its route. The rows date from before #3322; #2826 changed the ones that lost their date or saved a task as a memory. */
    @Test
    fun `a date without a year keeps its route`() {
        val rows = javaClass.getResource("/router/dates_without_year.tsv")!!.readText().trim().lines().map { it.split("\t") }
        assertTrue(rows.size > 200)
        val changed = rows.filter { (phrase, before) -> describe(checkedRouter.route(phrase)) != before }
        assertEquals(emptyList<String>(), changed.map { (phrase, before) -> "$phrase: ${describe(checkedRouter.route(phrase))}, was $before" })
    }

    private fun describe(result: QuickIntentRouter.RouteResult): String {
        val intent = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent ?: (result as? QuickIntentRouter.RouteResult.NeedsSlot)?.intent
        return result::class.simpleName + intent?.let { " ${it.intentName} ${it.params.toSortedMap()}" }.orEmpty()
    }

    /** The date ends a series, or a day or a time comes before the task: these are right without the date, and keep their route. */
    @ParameterizedTest
    @CsvSource(
        "remind me to take my antibiotics every day at 9am until 5 January,take my antibiotics every day,,9:00",
        "remind me to take my antibiotics every day at 9am until 5 January 2027,take my antibiotics every day,,9:00",
        "remind me to take my antibiotics every day at 9am up to 5 January 2027,take my antibiotics every day,,9:00",
        "remind me to take my antibiotics every day at 9am through to 5 January 2027,take my antibiotics every day,,9:00",
        "set a reminder for 9pm to buy a card for mum's birthday on 5 January,buy a card for mum's birthday on 5 January,,21:00",
        "set a reminder for 9pm to buy a card for mum's birthday on 5 January 2027,buy a card for mum's birthday on 5 January 2027,,21:00",
        "set a reminder at 9pm to pay the deposit for the trip on 5 January,pay the deposit for the trip on 5 January,,21:00",
        "remind me tonight at 9 to confirm the booking on 1 March 2027,confirm the booking on 1 March 2027,today,21:00",
        "remind me to confirm the booking on 1 March 2027 tonight at 9,confirm the booking on 1 March 2027,today,21:00",
        "remind me in 20 minutes to check the flight on 1 March 2027,check the flight on 1 March 2027,,20:20",
        "remind me tomorrow at 9 to confirm the booking on 1 March 2027,confirm the booking on 1 March 2027,tomorrow,09:00",
        "remind me at 9am to renew my licence on 1 March 2027,renew my licence on 1 March 2027,,9:00",
        "remind me at 5pm to confirm the booking on 1 March 2027,confirm the booking on 1 March 2027,,17:00",
        "remind me at 9pm to check the photos taken on 5 January 2025,check the photos taken on 5 January 2025,,21:00",
        "remind me to leave the heater on 24/7 at 5pm,leave the heater on 24/7,,17:00",
        quoteCharacter = '"',
    )
    fun `a reminder with a day or a time of its own keeps it`(phrase: String, item: String, day: String?, time: String) {
        val p = params(phrase, "add_reminder")
        assertEquals(listOf(item, day, time), listOf(p["item"], p["day"], p["time"]))
    }

    @ParameterizedTest
    @ValueSource(strings = ["set an alarm for 7am every weekday until 5 January", "set an alarm for 7am every weekday until 5 January 2027"])
    fun `an alarm until a date is not set for that date`(phrase: String) {
        val p = params(phrase, "set_alarm")
        assertEquals("7:00", p["time"])
        assertNull(p["day"])
    }

    @Test
    fun `the answer to what a reminder is about does not change its day or time`() {
        for (given in listOf(mapOf("day" to "tomorrow", "time" to "09:00"), mapOf("day" to "tomorrow"), mapOf("time" to "09:00"))) {
            for (answer in listOf("book flights for 1 March", "book flights for 1 March 2027", "check the photos of 5 March 2027")) {
                val reply = parseReminderSlotReply(answer, "item", given, now)
                assertEquals(answer to emptyMap<String, String>(), reply.value to reply.schedule, "$given")
            }
        }
        val reply = parseReminderSlotReply("ring mum on 5 March 2027 at 9am", "item", emptyMap(), now)
        assertEquals("ring mum" to "5 March 2027", reply.value to reply.schedule["day"])
    }

    @Test
    fun `what is on a date is never set for tomorrow`() {
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route("don't forget the school trip is on 1 March 2027 at 9am"))
        assertEquals("1st March", params("don't forget the school trip is on 1 March at 9am", "add_reminder")["day"])
    }

    @Test
    fun `a long paste is not searched for dates`() {
        val paste = "Remind me about this. " + "The meeting is on 1 March 2027 at 9am. ".repeat(600)
        assertTrue(paste.length > RouterClauses.PASTE_CHARS)
        assertTrue("1 March 2027}" !in describe(route(paste)) && "day=" !in describe(route(paste)), describe(route(paste)).take(200))
    }

    @ParameterizedTest
    @CsvSource(
        "remind me to call mum at 2030,call mum,20:30",
        "remind me to buy a 2027 diary at 5pm,buy a 2027 diary,17:00",
        "remind me to buy 2 mars bars at 5pm,buy 2 mars bars,17:00",
    )
    fun `a number that is no year is not a date`(phrase: String, item: String, time: String) {
        val p = params(phrase, "add_reminder")
        assertEquals(item, p["item"])
        assertEquals(time, p["time"])
        assertNull(p["day"])
    }

    @Test
    fun `other requests with a date keep their route`() {
        assertEquals("1 March 2027", params("add dentist on 1 March 2027 at 3pm to my calendar", "create_calendar_event")["date"])
        assertEquals("dad's birthday", params("don't forget dad's birthday on 5 May 2027", "save_important_date")["label"])
        assertEquals("set an alarm for 7am on 2 March 2027", params("text Sam to set an alarm for 7am on 2 March 2027", "send_sms")["message"])
    }

    /** The day stands before the month, so the number after it is a clock: these were 7 January 2030 and 10 January 2030. */
    @ParameterizedTest
    @CsvSource(
        "remind me to ring mum on 20 january 7 30 pm,20 January",
        "remind me to ring mum on 5 jan 10 30 am,5 January",
        "remind me to ring mum on 5 january 27 at 9am,5 January 2027",
        "remind me to ring mum on january 5 27 at 9am,5 January 2027",
        "remind me to ring mum at 9 january 5 27,5 January 2027",
    )
    fun `a clock after the month is not a year`(phrase: String, day: String) {
        val params = when (val route = route(phrase)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> route.intent.params
            is QuickIntentRouter.RouteResult.NeedsSlot -> route.intent.params
            else -> emptyMap()
        }
        assertEquals(day, params["day"], "$phrase $params")
    }
}
