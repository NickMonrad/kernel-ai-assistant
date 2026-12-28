package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** #3003 review: with no day, a time that has passed rings tomorrow; an explicit day is kept (see [alarmDateFor]). */
class AlarmDateTest {

    private val zone = ZoneId.of("Pacific/Auckland")
    private val today = LocalDate.of(2026, 11, 27)
    private val at2330 = ZonedDateTime.of(today.atTime(23, 30), zone)

    @Test
    fun `5pm at 23 30 with no day rings tomorrow`() {
        assertEquals(today.plusDays(1), alarmDateFor(null, LocalTime.of(17, 0), at2330))
    }

    @Test
    fun `1900 hours at 23 30 with no day rings tomorrow`() {
        assertEquals(today.plusDays(1), alarmDateFor(null, LocalTime.of(19, 0), at2330))
    }

    @Test
    fun `a time still ahead at 23 30 with no day is today`() {
        assertEquals(today, alarmDateFor(null, LocalTime.of(23, 45), at2330))
    }

    @Test
    fun `an explicit day is kept as it is at 23 30`() {
        assertEquals(today, alarmDateFor(today, LocalTime.of(17, 0), at2330))
    }
}
