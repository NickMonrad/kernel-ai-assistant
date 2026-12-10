package com.kernel.ai.core.skills.slot

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * The date slots of #2414 read through the handlers' own parsers (create_calendar_event via [resolveCalendarDateReply],
 * save_important_date via [parseImportantDateInput]), on a fixed day: Friday 11 December 2026.
 */
class StructuredDateValidatorTest {

    private val clock = Clock.fixed(Instant.parse("2026-12-11T01:00:00Z"), ZoneId.of("Pacific/Auckland"))
    private val calendar = CalendarDateValidator("What day is {title} for?", clock)
    private val important = ImportantDateValidator("What date is {label}?")

    private fun assertCalendarAccepts(vararg values: String) = values.forEach {
        assertTrue(calendar.validate("create_calendar_event", "date", it).isValid, "calendar should accept \"$it\"")
    }

    private fun assertCalendarRejects(vararg values: String) = values.forEach {
        assertFalse(calendar.validate("create_calendar_event", "date", it).isValid, "calendar should reject \"$it\"")
    }

    private fun assertImportantAccepts(vararg values: String) = values.forEach {
        assertTrue(important.validate("save_important_date", "date", it).isValid, "important date should accept \"$it\"")
    }

    private fun assertImportantRejects(vararg values: String) = values.forEach {
        assertFalse(important.validate("save_important_date", "date", it).isValid, "important date should reject \"$it\"")
    }

    @Test
    fun `calendar accepts a day the handler resolves, with or without a time`() {
        assertCalendarAccepts("Sunday at 3:00 p.m.", "tomorrow", "next friday", "15 May", "2026-12-25")
    }

    @Test
    fun `calendar rejects a reply that names no day the handler can read`() {
        assertCalendarRejects("this is silly", "I sat down", "Tell me a joke", "banana")
    }

    @Test
    fun `important date accepts an ordinal with a misspelt month`() {
        assertImportantAccepts("third of Febuary", "20 April", "March 3", "1 June 2027")
    }

    @Test
    fun `important date rejects a reply that is not a date`() {
        assertImportantRejects("this is silly", "I sat down", "Tell me a joke", "banana")
    }
}
