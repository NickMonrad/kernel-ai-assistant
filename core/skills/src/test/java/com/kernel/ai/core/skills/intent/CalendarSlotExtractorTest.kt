package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.skills.slot.SlotSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CalendarSlotExtractorTest {

    private val extractor = CalendarSlotExtractor()
    private val contract = IntentContract(
        intentName = "create_calendar_event",
        capability = "Create Calendar Event",
        requiredSlots = mapOf(
            "title" to SlotSpec("title", "What should I call the event?"),
            "date" to SlotSpec("date", "What day is {title} for?"),
        ),
        riskLevel = IntentRiskLevel.MEDIUM,
        mutates = true,
        kind = IntentKind.CLOCK,
    )

    /** Friday 11 December 2026, so the year bounds (2026 to 2036) are fixed. */
    private val clock = java.time.Clock.fixed(
        java.time.Instant.parse("2026-12-11T01:00:00Z"),
        java.time.ZoneId.of("Pacific/Auckland"),
    )

    private fun extractParams(input: String): Map<String, String> {
        val result = extractor.extract(input, contract, clock)
        val extracted = assertInstanceOf(ExtractionResult.Extracted::class.java, result)
        return extracted.params
    }

    @Test
    fun `supportsCalendarEventIntent`() {
        assertTrue(extractor.supports("create_calendar_event"))
    }

    @Test
    fun `verbTitleWinsWhenBothVerbAndForMatch`() {
        // #1100: when both verb-title and for-title match, verb-title wins.
        // "for marketing" could be context/attendee — not the event title.
        val params = extractParams("Can you set up a meeting for marketing at 3pm?")
        assertEquals("Meeting", params["title"])
        assertEquals("3pm", params["time"])
    }

    @Test
    fun `forTitleFallbackWhenVerbTitleIsAbsent`() {
        // No verb-title match — for-title is the best signal.
        val params = extractParams("for dentist next Tuesday at 2pm")
        assertEquals("Dentist", params["title"])
        assertEquals("next tuesday", params["date"])
    }

    @Test
    fun `forTitleFallbackWhenVerbTitleIsGenericAndNoForMatch`() {
        // Only verb-title matched but it's generic (meeting) — no title extracted.
        // The dataset is not complete enough to use a generic title.
        val result = extractor.extract("schedule a meeting for next Friday", contract)
        val extracted = assertInstanceOf(ExtractionResult.Extracted::class.java, result)
        // Title should not be extracted since "Meeting" is generic
        assertEquals(null, extracted.params["title"])
        assertEquals("next friday", extracted.params["date"])
    }

    @Test
    fun `extractsRelativeDate`() {
        val params = extractParams("schedule a meeting for next Friday")
        assertEquals("next friday", params["date"])
    }

    @Test
    fun `extractsOrdinalDate`() {
        val params = extractParams("book appointment for 9th of June")
        assertEquals("9 June", params["date"])
    }

    @Test
    fun `extractsTimeFromAtPhrasing`() {
        val params = extractParams("schedule meeting at 3pm")
        assertEquals("3pm", params["time"])
    }

    @Test
    fun `returnsNotActionableForNonCalendarWeatherQuery`() {
        // "what's the weather today" is a capability question, not a calendar event
        val result = extractor.extract("what's the weather today", contract)
        assertInstanceOf(ExtractionResult.NotActionable::class.java, result)
    }

    @Test
    fun `doesNotExtractFullyForCapabilityQuery`() {
        // P1 guard: capability questions return NotActionable to prevent recovery
        val result = extractor.extract("do you know how to create calendar events", contract)
        assertInstanceOf(ExtractionResult.NotActionable::class.java, result)
    }

    @Test
    fun `ambiguousQueryWithDateOnlyReturnsNotActionable`() {
        // "can you" + temporal token but no calendar verb/title evidence → NotActionable
        val result = extractor.extract("can you tell me what's the weather today", contract)
        assertInstanceOf(ExtractionResult.NotActionable::class.java, result)
    }

    @Test
    fun `politeActionRequestWithDateExtracts`() {
        // "can you" + date with title/verb evidence → Extracted (polite calendar request)
        val params = extractParams("Can you chuck dinner with Sam in for next Friday night?")
        assertEquals("next friday", params["date"])
    }

    @Test
    fun `extractsWeekdayDate`() {
        val params = extractParams("add gym session for Thursday")
        assertEquals("thursday", params["date"])
    }

    @Test
    fun `extractsTomorrowDate`() {
        val params = extractParams("schedule lunch tomorrow")
        assertEquals("tomorrow", params["date"])
    }

    @Test
    fun `extractsMonthFirstDate`() {
        val params = extractParams("book appointment June 15")
        assertEquals("15 June", params["date"])
    }

    @Test
    fun `extractsTimeWithMinutes`() {
        val params = extractParams("meeting at 10:30am")
        assertEquals("10:30am", params["time"])
    }

    @Test
    fun `extractsNoonTime`() {
        val params = extractParams("lunch at noon")
        assertEquals("12:00pm", params["time"])
    }

    @Test
    fun `extractsMidnightTime`() {
        val params = extractParams("party at midnight")
        assertEquals("12:00am", params["time"])
    }

    @Test
    fun `extractsBareHourTime`() {
        val params = extractParams("meeting at 10")
        assertEquals("10:00", params["time"])
    }

    // #2478: a year after a day and month is kept; a bare hour after it is the time.

    @Test
    fun `keeps a four digit year after month and day`() {
        val params = extractParams("add dentist on Dec 25 2027")
        assertEquals("25 Dec 2027", params["date"])
        assertEquals(null, params["time"])
    }

    @Test
    fun `keeps a four digit year after day and month`() {
        assertEquals("25 Dec 2027", extractParams("add dentist on 25 Dec 2027")["date"])
    }

    @Test
    fun `reads a two digit year from 24 up after day and month`() {
        assertEquals("25 Dec 2027", extractParams("add dentist on 25 Dec 27")["date"])
        assertEquals("25 Dec 2030", extractParams("add dentist on 25 Dec 30")["date"])
    }

    @Test
    fun `reads an apostrophe year after day and month`() {
        assertEquals("25 Dec 2027", extractParams("add dentist on 25 Dec '27")["date"])
    }

    @Test
    fun `reads a bare hour after day and month as the time`() {
        val june = extractParams("add dentist on June 5 3")
        assertEquals("5 June", june["date"])
        assertEquals("15:00", june["time"])
        val fiveJune = extractParams("add dentist on 5 June 10")
        assertEquals("5 June", fiveJune["date"])
        assertEquals("10:00", fiveJune["time"])
    }

    @Test
    fun `a trailing bare hour agrees with the same hour after at (#2514)`() {
        assertEquals(extractParams("add dentist on June 5 at 3")["time"], extractParams("add dentist on June 5 3")["time"])
        assertEquals(extractParams("add dentist on 5 June at 3")["time"], extractParams("add dentist on 5 June 3")["time"])
        assertEquals("15:00", extractParams("add dentist on June 5 3")["time"])
        assertEquals("12:00", extractParams("add dentist on June 5 12")["time"])
        assertEquals("08:00", extractParams("add dentist on June 5 8")["time"])
    }

    @Test
    fun `an explicit for time with am or pm beats an at address number (#2521 review)`() {
        assertEquals("7pm", extractParams("add dinner on June 5 for 7pm at 12 Queen St to my calendar")["time"])
        assertEquals("7pm", extractParams("add dinner for 7pm at 12 Queen St to my calendar")["time"])
        assertEquals("12:00pm", extractParams("add lunch for noon at 3 Queen St")["time"])
    }

    @Test
    fun `a bare for number before at keeps the at time (#2521 review)`() {
        assertEquals("19:00", extractParams("book a table for 4 tonight at 7")["time"])
        assertEquals("15:00", extractParams("schedule a meeting tomorrow for 30 minutes at 3")["time"])
    }

    @Test
    fun `the day part next to a trailing bare hour decides it (#2514)`() {
        assertEquals("03:00", extractParams("add dentist on June 5 3 in the morning")["time"])
        assertEquals("15:00", extractParams("add dentist on June 5 3 in the afternoon")["time"])
        // An evening cue with 1 to 4 is asked, not guessed (#2510), as it is after "at 3".
        val evening = extractParams("add dentist on June 5 3 in the evening")
        assertEquals("true", evening[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY])
        assertEquals(null, evening["time"])
    }

    @Test
    fun `a two digit hour from 0 to 23 is a time, not a year`() {
        assertEquals("23:00", extractParams("add dentist on Dec 25 23")["time"])
        assertEquals("25 Dec", extractParams("add dentist on Dec 25 23")["date"])
    }

    @Test
    fun `an am or pm after the number is a time, not a bare hour (#2536)`() {
        val params = extractParams("add dentist on June 5 3pm")
        assertEquals("5 June", params["date"])
        assertEquals("3pm", params["time"])
        assertEquals("3:30 pm", extractParams("add dentist on 5 June 3:30 pm")["time"])
        assertEquals("3pm", extractParams("add dentist on June 5 3pm to my calendar")["time"])
    }

    @Test
    fun `a trailing number with no am or pm and no at time is still a bare hour (#2536)`() {
        assertEquals("15:00", extractParams("add dentist on June 5 3")["time"])
        assertEquals("5 June", extractParams("add dentist on June 5 3")["date"])
    }

    @Test
    fun `tonight after a day and month is a day part, not the date (#2536)`() {
        val params = extractParams("add dentist on June 5 3 tonight")
        assertEquals("5 June", params["date"])
        assertEquals("true", params[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY])
        assertEquals(null, params["time"])
    }

    @Test
    fun `tonight with no day and month stays a relative date (#2536)`() {
        assertEquals("tonight", extractParams("add dentist tonight at 7")["date"])
        assertEquals("19:00", extractParams("add dentist tonight at 7")["time"])
    }

    @Test
    fun `a for duration is not a time, so the trailing hour keeps its time (#2536)`() {
        val params = extractParams("add dentist on June 5 3 for 2 hours")
        assertEquals("5 June", params["date"])
        assertEquals("15:00", params["time"])
        assertEquals("15:00", extractParams("add dentist tomorrow for 2 hours at 3")["time"])
        assertEquals("15:00", extractParams("schedule a meeting tomorrow for 30 minutes at 3")["time"])
    }

    @Test
    fun `dotted and colon clock times are times, not all day (#2536)`() {
        assertEquals("19:30", extractParams("add dentist at 7.30 tomorrow to my calendar")["time"])
        assertEquals("09:15", extractParams("add dentist tomorrow at 9.15")["time"])
        assertEquals("19:30", extractParams("add dentist at 7:30 tomorrow")["time"])
    }

    @Test
    fun `a decimal before a duration unit is still not a time, and June 5 3 keeps 15 00 (#2536)`() {
        assertEquals("15:00", extractParams("add dentist on June 5 3 for 1.5 hours")["time"])
        assertEquals("15:00", extractParams("add stay on June 5 3 for 1.5 nights")["time"])
    }

    @Test
    fun `this evening after a day and month is a day part (#2536)`() {
        val asked = extractParams("add dentist on June 5 3 this evening")
        assertEquals("5 June", asked["date"])
        assertEquals("true", asked[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY])
        assertEquals("19:00", extractParams("add dentist on June 5 7 this evening")["time"])
        assertEquals("5 June", extractParams("add dentist on June 5 7 this evening")["date"])
    }

    @Test
    fun `a day part word after a bare hour is not an ordinal suffix (#2536)`() {
        assertEquals("19:00", extractParams("add dentist at 7 this evening to my calendar")["time"])
        assertEquals("07:00", extractParams("add dentist at 7 this morning to my calendar")["time"])
        assertEquals("15:00", extractParams("add dentist at 3 thursday to my calendar")["time"])
    }

    @Test
    fun `ordinal suffixes still read as ordinals, not as times (#2536)`() {
        val june = extractParams("add dentist on June 5th at 3 to my calendar")
        assertEquals("5 June", june["date"])
        assertEquals("15:00", june["time"])
        assertEquals("15:00", extractParams("add dentist on the 7th at 3 to my calendar")["time"])
    }

    @Test
    fun `a comma decimal before a duration unit is not a time (#2536)`() {
        assertEquals("15:00", extractParams("add dentist on June 5 3 for 1,5 hours")["time"])
        assertEquals("15:00", extractParams("add stay on June 5 3 for 1,5 nights")["time"])
    }

    @Test
    fun `a day and month in the title does not replace tonight (#2536)`() {
        assertEquals("tonight", extractParams("add football tonight at 7 may be cancelled to my calendar")["date"])
        assertEquals("19:00", extractParams("add football tonight at 7 may be cancelled to my calendar")["time"])
        assertEquals("tonight", extractParams("add 4th of July party tonight at 8")["date"])
        assertEquals("tonight", extractParams("add June 5 reunion planning tonight at 8")["date"])
    }

    @Test
    fun `decimal and short duration units are not times (#2536)`() {
        assertEquals("15:00", extractParams("add dentist on June 5 3 for 1.5 hours")["time"])
        assertEquals("5 June", extractParams("add dentist on June 5 3 for 1.5 hours")["date"])
        assertEquals("15:00", extractParams("add dentist on June 5 3 for 2h")["time"])
        assertEquals("15:00", extractParams("add stay on June 5 3 for 3 nights")["time"])
    }

    @Test
    fun `p m with no final dot is read as pm (#2536)`() {
        assertEquals("3 p.m", extractParams("add dentist on June 5 at 3 p.m")["time"])
        assertEquals("3 p.m", extractParams("add dentist on June 5 3 p.m")["time"])
        assertEquals("3 p.m.", extractParams("add dentist on June 5 at 3 p.m.")["time"])
    }

    @Test
    fun `a for head count is not a time (#2536)`() {
        assertEquals("19:00", extractParams("book a table for 4 people at 7")["time"])
        assertEquals(null, extractParams("book a table for 4 people")["time"])
    }

    @Test
    fun `at inside a word is not a time (#2536)`() {
        assertEquals("15:00", extractParams("create an event called great 8 at 3 tomorrow")["time"])
        assertEquals("08:00", extractParams("meet at 8 tomorrow")["time"])
        assertEquals("15:00", extractParams("add dentist at 3 tomorrow")["time"])
    }

    @Test
    fun `an at time phrase still wins and keeps its own time`() {
        assertEquals("3pm", extractParams("add dentist on Dec 25 2027 at 3pm")["time"])
        assertEquals("3pm", extractParams("add dentist June 5 at 3pm")["time"])
    }

    @Test
    fun `reads a four digit clock time after a day and month`() {
        val params = extractParams("add dentist on June 5 1530")
        assertEquals("5 June", params["date"])
        assertEquals("15:30", params["time"])
        assertEquals("09:30", extractParams("add dentist on Dec 25 0930")["time"])
        assertEquals("23:59", extractParams("add dentist on Dec 25 2359")["time"])
        assertEquals("19:30", extractParams("add dentist on 25 Dec 1930")["time"])
    }

    @Test
    fun `a four digit number that is neither a year nor a time is ignored`() {
        val params = extractParams("add dentist on Dec 25 9999")
        assertEquals("25 Dec", params["date"])
        assertEquals(null, params["time"])
    }

    @Test
    fun `reads a four digit year from now to ten years on`() {
        assertEquals("25 Dec 2027", extractParams("add dentist on Dec 25 2027")["date"])
        assertEquals("25 Dec 2036", extractParams("add dentist on Dec 25 2036")["date"])
    }

    @Test
    fun `a two digit year is two years back to 10 ahead of now, as a four digit year is (#2483)`() {
        assertEquals("25 Dec 2024", extractParams("add dentist on Dec 25 24")["date"])
        assertEquals("25 Dec 2025", extractParams("add dentist on Dec 25 25")["date"])
        assertEquals("5 June 2030", extractParams("add dentist on June 5 30")["date"])
        assertEquals("25 Dec 2027", extractParams("add dentist on 25 Dec 27")["date"])
        assertEquals("25 Dec 2027", extractParams("add dentist on 25 Dec '27")["date"])
        assertEquals("25 Dec 2027", extractParams("add dentist on 25 Dec \u201927")["date"])
    }

    @Test
    fun `99 is neither a year nor an hour`() {
        val params = extractParams("add dentist on June 5 99")
        assertEquals("5 June", params["date"])
        assertEquals(null, params["time"])
    }

    @Test
    fun `a number followed by a unit or a count word is not a bare hour`() {
        assertEquals(null, extractParams("add dentist on June 5 10 people")["time"])
        assertEquals(null, extractParams("add dentist on June 5 2 hours")["time"])
        assertEquals(null, extractParams("add dentist on June 5 3 days")["time"])
        assertEquals("5 June", extractParams("add dentist on June 5 10 people")["date"])
    }

    @Test
    fun `a colon or a dot after the number is not a bare hour`() {
        assertEquals(null, extractParams("add dentist on June 5 3:30")["time"])
        assertEquals(null, extractParams("add dentist on June 5 2.30")["time"])
    }

    @Test
    fun `an explicit past year is kept, so the reply can be refused`() {
        assertEquals("25 Dec 2025", extractParams("add dentist on Dec 25 2025")["date"])
    }

    @Test
    fun `a year older than two years back reads as a clock time`() {
        // 2026 now: 2024 and 2025 are kept as past years; 2023 and earlier are HHMM (20:23 here).
        assertEquals("25 Dec 2024", extractParams("add dentist on Dec 25 2024")["date"])
        val params = extractParams("add dentist on Dec 25 2023")
        assertEquals("25 Dec", params["date"])
        assertEquals("20:23", params["time"])
    }
}
