package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.natives.normalizeOrdinalWordDatePrefix
import com.kernel.ai.core.skills.natives.parseImportantDateInput
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * #2729: a spoken day ordinal reads as its digit ordinal in calendar events and important dates. Each word form gives the
 * same params (or the same date) as its digit form. "first" outside a date is not a day.
 */
class SpokenDayOrdinalDatesTest {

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

    /** Friday 11 December 2026, so the year bounds are fixed. */
    private val clock: Clock = Clock.fixed(Instant.parse("2026-12-11T01:00:00Z"), ZoneId.of("Pacific/Auckland"))

    private fun calendarParams(input: String): Map<String, String> {
        val result = extractor.extract(input, contract, clock)
        return assertInstanceOf(ExtractionResult.Extracted::class.java, result).params
    }

    @Test
    fun `dentist appointment on the twentieth of december at 9 gets the 20 December date`() {
        val p = calendarParams("add a dentist appointment on the twentieth of december at 9")
        assertEquals("20 December", p["date"])
        assertEquals("09:00", p["time"])
    }

    @Test
    fun `the spoken calendar date is the same as the digit form`() {
        assertEquals(
            calendarParams("add a dentist appointment on the 20th of december at 9"),
            calendarParams("add a dentist appointment on the twentieth of december at 9"),
        )
    }

    @ParameterizedTest(name = "calendar: {0} -> {1}")
    @CsvSource(
        "the twenty first of december,21 December",
        "the twenty-first of december,21 December",
        "the twentyfirst of december,21 December",
        "the thirty-first of december,31 December",
        "december twentieth,20 December",
        "december twenty fifth,25 December",
        "december twenty-fifth,25 December",
    )
    fun `calendar reads each word form as its digit form`(phrase: String, expected: String) {
        assertEquals(expected, calendarParams("add a dentist appointment $phrase at 9")["date"])
    }

    @Test
    fun `an invalid spoken day in a calendar event gets the same params as its digit form`() {
        assertEquals(
            calendarParams("add a dentist appointment on the 31st of february at 9"),
            calendarParams("add a dentist appointment on the thirty-first of february at 9"),
        )
    }

    @ParameterizedTest(name = "important date: {0} -> month {1}, day {2}")
    @CsvSource(
        "twentieth of december,12,20",
        "the twentieth of december,12,20",
        "december twentieth,12,20",
        "december twenty fifth,12,25",
        "december twenty-fifth,12,25",
        "twenty-fifth of december,12,25",
        "twenty fifth december,12,25",
        "twentyfifth of december,12,25",
        "the thirty first of december,12,31",
        "thirtieth november,11,30",
    )
    fun `important dates read each word form as its digit form`(input: String, month: Int, day: Int) {
        val parsed = parseImportantDateInput(input)
        assertEquals(month, parsed?.month, "month of '$input'")
        assertEquals(day, parsed?.day, "day of '$input'")
    }

    @ParameterizedTest(name = "important date parity: {0}")
    @CsvSource(
        "december twentieth,december 20th",
        "twenty-fifth of december,25th of december",
        "december twenty fifth,december 25th",
        "the twentieth of december,the 20th of december",
    )
    fun `a spoken important date parses the same as its digit form`(spoken: String, digit: String) {
        assertEquals(parseImportantDateInput(digit), parseImportantDateInput(spoken))
    }

    @Test
    fun `an invalid spoken important date is null, as its digit form is`() {
        assertNull(parseImportantDateInput("thirty-first of february"))
        assertNull(parseImportantDateInput("31st of february"))
    }

    @Test
    fun `first outside a date is not normalised`() {
        assertEquals("first thing tomorrow", normalizeOrdinalWordDatePrefix("first thing tomorrow"))
        assertEquals("call the first aid kit", normalizeOrdinalWordDatePrefix("call the first aid kit"))
        assertEquals("the first one", normalizeOrdinalWordDatePrefix("the first one"))
    }
}
