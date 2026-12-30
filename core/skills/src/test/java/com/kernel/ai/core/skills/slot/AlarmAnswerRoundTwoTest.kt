package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.natives.resolveTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * #3003 coordinator round 2. The rule: if an answer is not clearly one clock time (with an optional day and label), the
 * question is asked again. A wrong alarm is worse than a question. Checked at 14:00, 23:30, 00:10 and 00:30.
 */
class AlarmAnswerRoundTwoTest {

    private val clocks = listOf("14:00", "23:30", "00:10", "00:30")

    private fun at(clock: String): LocalDateTime {
        val (h, m) = clock.split(":").map { it.toInt() }
        return LocalDateTime.of(2026, 11, 27, h, m)
    }

    private fun schedule(message: String, clock: String) =
        bareAlarmTimeSchedule("set_alarm", "time", message, at(clock), emptyMap())

    private fun timeOf(params: Map<String, String>?): LocalTime? = params?.get("time")?.let { resolveTime(it) }

    @Test
    fun `a noon or midnight inside a label does not replace the time`() {
        for (clock in clocks) {
            val run = schedule("7am tomorrow for the midnight run", clock)
            assertEquals(LocalTime.of(7, 0), timeOf(run), "midnight run at $clock: $run")
            assertEquals("tomorrow", run?.get("day"), "day at $clock: $run")
            assertEquals("midnight run", run?.get("label"), "label at $clock: $run")
            val lunch = schedule("noon tomorrow called lunch", clock)
            assertEquals(LocalTime.NOON, timeOf(lunch), "lunch at $clock: $lunch")
            assertEquals("tomorrow", lunch?.get("day"), "lunch day at $clock: $lunch")
            assertEquals("lunch", lunch?.get("label"), "lunch label at $clock: $lunch")
        }
    }

    @Test
    fun `an am time tonight has no day, so the handler picks today if it is still ahead`() {
        for (clock in clocks) for (reply in listOf("1am tonight", "tonight at 1am", "2 am tonight", "12:30am tonight")) {
            val p = schedule(reply, clock)
            assertNotNull(p, "$reply at $clock")
            assertNull(p?.get("day"), "$reply at $clock: $p")
            assertNull(p?.get(com.kernel.ai.core.skills.DAY_CUE_PARAM), "$reply at $clock: $p")
        }
        assertEquals(LocalTime.of(0, 30), timeOf(schedule("tonight at 12:30", "00:10")))
        assertNull(schedule("tonight at 12:30", "00:10")?.get("day"))
        assertEquals(LocalTime.MIDNIGHT, timeOf(schedule("12 tonight", "14:00")))
        assertNull(schedule("12 tonight", "14:00")?.get("day"))
        assertEquals(LocalTime.MIDNIGHT, timeOf(schedule("set an alarm for 12 tonight", "14:00")))
    }

    @Test
    fun `a pm or 24 hour tonight stays today with the tonight cue`() {
        for (clock in clocks) for (reply in listOf("9pm tonight", "tonight 9pm", "20 tonight", "7 p.m. tonight")) {
            val p = schedule(reply, clock)
            assertEquals("today", p?.get("day"), "$reply at $clock: $p")
            assertEquals("tonight", p?.get(com.kernel.ai.core.skills.DAY_CUE_PARAM), "$reply at $clock: $p")
        }
    }

    @Test
    fun `this friday keeps the this, so a friday that is today means today`() {
        for (clock in clocks) {
            assertEquals("this friday", schedule("this friday at 8pm", clock)?.get("day"), "at $clock")
        }
    }

    @Test
    fun `12 in the morning is the small hours, not noon`() {
        for (clock in clocks) {
            assertEquals(LocalTime.MIDNIGHT, timeOf(schedule("12 in the morning", clock)), "at $clock")
            assertEquals(LocalTime.of(0, 15), timeOf(schedule("12:15 in the morning", clock)), "at $clock")
        }
    }

    @Test
    fun `a label with a day, date, month, holiday or repeat word is asked again`() {
        val reply = listOf("7am for weekdays", "8pm for christmas eve", "7am for the first of march", "7am called every monday", "8pm for easter")
        for (clock in clocks) for (r in reply) {
            assertNull(schedule(r, clock), "$r at $clock")
            assertTrue(refusesAlarmTimeReply("set_alarm", "time", r, at(clock)), "$r at $clock refused")
        }
    }

    @Test
    fun `11 night, 7 night and 7 to 8 pm are asked again`() {
        for (clock in clocks) for (r in listOf("11 night", "7 night", "7 to 8 pm")) {
            assertNull(schedule(r, clock), "$r at $clock")
            assertTrue(refusesAlarmTimeReply("set_alarm", "time", r, at(clock)), "$r at $clock refused")
        }
    }

    @Test
    fun `a label survives the twelve tonight rule`() {
        for (clock in clocks) {
            val p = schedule("set an alarm for 12 tonight called pills", clock)
            assertEquals(LocalTime.MIDNIGHT, timeOf(p), "at $clock: $p")
            assertEquals("pills", p?.get("label"), "at $clock: $p")
            assertNull(p?.get("day"), "at $clock: $p")
            assertEquals("pills", schedule("tonight at 12 called pills", clock)?.get("label"), "at $clock")
            assertEquals("pills", schedule("tonight at 12:30 called pills", clock)?.get("label"), "at $clock")
        }
    }
}
