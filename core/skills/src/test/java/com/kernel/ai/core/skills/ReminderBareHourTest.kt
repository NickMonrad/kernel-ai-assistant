package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalTime

class ReminderBareHourTest {

    private fun calendarTime(hour: Int, minute: Int): LocalTime =
        resolveBareHour(BareHour(hour, minute), evening = false)

    @Test
    fun `digits and words with no am or pm are bare hours`() {
        assertEquals(BareHour(7, 0), bareHourIn("7"))
        assertEquals(BareHour(7, 0), bareHourIn("at 7"))
        assertEquals(BareHour(7, 0), bareHourIn("7 o'clock"))
        assertEquals(BareHour(6, 30), bareHourIn("6:30"))
        assertEquals(BareHour(6, 0), bareHourIn("six"))
        assertEquals(BareHour(6, 0), bareHourIn("at six"))
    }

    @Test
    fun `am or pm marks a time as not bare`() {
        assertNull(bareHourIn("7pm"))
        assertNull(bareHourIn("5 p.m."))
        assertNull(bareHourIn("9:30 am"))
    }

    @Test
    fun `hour 12 hour 0 and 24-hour times keep their current meaning`() {
        assertNull(bareHourIn("12"))
        assertNull(bareHourIn("12:30"))
        assertNull(bareHourIn("0"))
        assertNull(bareHourIn("19"))
    }

    @Test
    fun `text without a time or a bare word hour is not a bare hour`() {
        assertNull(bareHourIn("tomorrow"))
        assertNull(bareHourIn(""))
        assertNull(bareHourIn("a"))
    }

    @Test
    fun `evening cue means pm for hours 1 to 11`() {
        assertEquals(LocalTime.of(19, 0), resolveBareHour(BareHour(7, 0), evening = true))
        assertEquals(LocalTime.of(23, 0), resolveBareHour(BareHour(11, 0), evening = true))
        assertEquals(LocalTime.of(13, 0), resolveBareHour(BareHour(1, 0), evening = true))
    }

    @Test
    fun `evening cue after the time has passed still gives the pm time for the caller to reject`() {
        assertEquals(LocalTime.of(23, 0), resolveBareHour(BareHour(11, 0), evening = true))
    }

    @Test
    fun `no cue reads the hour by the calendar rule - 1 to 7 pm, 8 to 11 am, 12 noon (owner 17 Dec)`() {
        assertEquals(LocalTime.of(14, 0), calendarTime(2, 0))
        assertEquals(LocalTime.of(16, 0), calendarTime(4, 0))
        assertEquals(LocalTime.of(19, 0), calendarTime(7, 0))
        assertEquals(LocalTime.of(8, 0), calendarTime(8, 0))
        assertEquals(LocalTime.of(9, 0), calendarTime(9, 0))
        assertEquals(LocalTime.of(11, 30), calendarTime(11, 30))
    }

    @Test
    fun `a N to H phrase reads its spoken hour by the calendar rule, then steps back by its minutes`() {
        assertEquals(LocalTime.of(12, 45), resolveBareHour(BareHour(0, 45, 1, "quarter to 1"), evening = false))
        assertEquals(LocalTime.of(7, 40), resolveBareHour(BareHour(7, 40, 8, "twenty to 8"), evening = false))
        assertEquals(LocalTime.of(11, 45), resolveBareHour(BareHour(11, 45, 12, "quarter to 12"), evening = false))
    }

    @Test
    fun `quarter to 1 is 12 45 from its phrase`() {
        assertEquals(BareHour(0, 45, 1, "quarter to 1"), bareHourIn("quarter to 1"))
        assertEquals(LocalTime.of(12, 45), resolveBareHour(bareHourIn("quarter to 1")!!, evening = false))
    }

    @Test
    fun `evening cue is detected for tonight and this evening only as whole words`() {
        assertTrue(hasEveningCue("remind me to put the bins out tonight at 7"))
        assertTrue(hasEveningCue("remind me this evening at 6"))
        assertFalse(hasEveningCue("remind me tonightly at 6"))
        assertFalse(hasEveningCue("remind me tomorrow at 7"))
    }

    @Test
    fun `half past, dot, quarter and N past times are bare hours with their minutes`() {
        assertEquals(BareHour(7, 30), bareHourIn("half past 7"))
        assertEquals(BareHour(7, 30), bareHourIn("7.30"))
        assertEquals(BareHour(7, 45, 8, "quarter to 8"), bareHourIn("quarter to 8"))
        assertEquals(BareHour(7, 15), bareHourIn("quarter past 7"))
        assertEquals(BareHour(7, 5), bareHourIn("5 past 7"))
    }

    @Test
    fun `a day part keeps its meaning - evening is pm, morning keeps the hour as written`() {
        assertNull(bareHourIn("7 in the evening"))
        assertNull(bareHourIn("6 in the morning"))
        assertNull(bareHourIn("tonight at 6 in the morning"))
        assertNull(bareHourIn("this evening at 7"))
    }

    @Test
    fun `the clock text uses ASCII digits whatever the default locale`() {
        val previous = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"))
        try {
            assertEquals("7:00 am", timeWithDayPart("7", "morning"))
            assertTrue(timeWithDayPart("7", "evening").all { it.code < 128 })
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }
}
