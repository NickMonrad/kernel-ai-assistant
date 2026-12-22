package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.RouterFrames
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/**
 * #2982 review: a relative time is real elapsed time in the zone the phone is in, so a night with a clock change lands on
 * the true clock. The default zone is set to Pacific/Auckland for these tests and restored afterwards. A target with seconds
 * rounds up to the next whole minute, so "in 1 minute" is never early.
 */
class RelativeTimeDaylightAndSecondsTest {

    private val auckland = ZoneId.of("Pacific/Auckland")
    private lateinit var savedZone: TimeZone

    @BeforeEach
    fun useAuckland() {
        savedZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(auckland))
    }

    @AfterEach
    fun restoreZone() {
        TimeZone.setDefault(savedZone)
    }

    /** The reminder answer's time and day, read as a typed reply is read. The time is padded to HH:mm. */
    private fun reminderAnswer(answer: String, now: LocalDateTime): Pair<String?, String?> {
        val reply = parseReminderSlotReply(answer, "time", emptyMap(), now)
        return reply.schedule["time"]?.padStart(5, '0') to reply.schedule["day"]
    }

    // The 2027 New Zealand clock changes: 4 April, 03:00 NZDT back to 02:00 NZST; 26 September, 02:00 NZST forward to 03:00 NZDT.

    @Test
    fun `clocks going back on 4 April 2027 give the second 2 am, in real elapsed minutes`() {
        // 02:50 NZDT (UTC+13) on 4 April is 13:50 UTC on 3 April; +20 minutes is 14:10 UTC, which is 02:10 NZST.
        assertEquals("02:10" to "today", reminderAnswer("in 20 minutes", LocalDateTime.of(2027, 4, 4, 2, 50)))
        // 02:30 NZDT is 13:30 UTC; +60 minutes is 14:30 UTC, which is the second 02:30 NZST.
        assertEquals("02:30" to "today", reminderAnswer("in an hour", LocalDateTime.of(2027, 4, 4, 2, 30)))
    }

    @Test
    fun `clocks going forward on 26 September 2027 skip two am, in real elapsed minutes`() {
        // 01:50 NZST is 13:50 UTC on 25 September; +20 minutes is 14:10 UTC, which is 03:10 NZDT on 26 September.
        assertEquals("03:10" to "today", reminderAnswer("in 20 minutes", LocalDateTime.of(2027, 9, 26, 1, 50)))
    }

    @Test
    fun `a relative time across midnight on the night before the clock change is the day after`() {
        // 23:50 NZDT on 3 April is 10:50 UTC; +20 minutes is 11:10 UTC, which is 00:10 NZDT on 4 April.
        assertEquals("00:10" to "tomorrow", reminderAnswer("in 20 minutes", LocalDateTime.of(2027, 4, 3, 23, 50)))
    }

    @Test
    fun `a time with seconds rounds up to the next whole minute, so one minute is never early`() {
        // 14:00:30 + 1 minute is 14:01:30; the reminder is set for 14:02, never 14:01.
        assertEquals("14:02" to "today", reminderAnswer("in 1 minute", LocalDateTime.of(2027, 11, 27, 14, 0, 30)))
        // Exactly 14:00:00 + 1 minute is 14:01.
        assertEquals("14:01" to "today", reminderAnswer("in 1 minute", LocalDateTime.of(2027, 11, 27, 14, 0, 0)))
    }

    @Test
    fun `the shared clock function gives the same reading as the reminder reply`() {
        val clock = RouterFrames.relativeClockOf(LocalDateTime.of(2027, 4, 4, 2, 50), 20, auckland)
        assertEquals("today", clock.day)
        assertEquals("2:10 am", clock.clock)
    }

    @Test
    fun `an alarm answer on the clock change night reads the same real time`() {
        val params = bareAlarmTimeSchedule("set_alarm", "time", "in 20 minutes", LocalDateTime.of(2027, 4, 4, 2, 50))
        assertInstanceOf(Map::class.java, params)
        assertEquals("02:10", params!!["time"]?.padStart(5, '0'))
        assertEquals("today", params["day"])
    }

    @Test
    fun `an alarm relative time on a day already set is not read, so the alarm asks again`() {
        assertEquals(null, bareAlarmTimeSchedule("set_alarm", "time", "in 20 minutes", LocalDateTime.of(2027, 4, 4, 2, 50), mapOf("day" to "tomorrow")))
        assertEquals(null, bareAlarmTimeSchedule("set_alarm", "time", "in 2 days", LocalDateTime.of(2027, 4, 4, 2, 50)))
    }

    @Test
    fun `a reminder answer on the clock-change night completes the slot`() {
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill(
            "c",
            PendingSlotRequest("add_reminder", mapOf("item" to "feed the cat"), SlotSpec("time", "What time?")),
        )
        val result = manager.onUserReply("c", "in 1 hour", now = LocalDateTime.of(2027, 9, 26, 1, 50))
        assertInstanceOf(SlotFillResult.Completed::class.java, result)
    }
}
