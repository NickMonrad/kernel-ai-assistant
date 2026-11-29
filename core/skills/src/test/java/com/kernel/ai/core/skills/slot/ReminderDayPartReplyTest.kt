package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.BARE_TIME_PARAM
import com.kernel.ai.core.skills.DAY_PART_PARAM
import com.kernel.ai.core.skills.TIME_OF_DAY_SLOT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * #2164 slot replies: a day part given with a day but no time must survive into the time question
 * (so a later bare "7" reads as morning or evening), and the item must not keep day or preposition words.
 * The clock is Friday 2026-11-27.
 */
class ReminderDayPartReplyTest {

    private val day = LocalDate.of(2026, 11, 27)
    private val clocks = listOf("09:00", "14:00", "19:30", "23:50")

    private fun now(clock: String): LocalDateTime {
        val (hour, minute) = clock.split(":").map { it.toInt() }
        return day.atTime(hour, minute)
    }

    @Test
    fun `item reply with a day part keeps the day part and drops the day words and preposition`() {
        clocks.forEach { clock ->
            val reply = parseReminderSlotReply("book a table for friday night", "item", now = now(clock))
            assertEquals("book a table", reply.value, "at $clock")
            assertEquals("friday", reply.schedule["day"], "at $clock")
            assertEquals("night", reply.schedule["day_part"], "at $clock")
        }
    }

    @Test
    fun `item reply with tomorrow morning keeps the day part for the time question`() {
        clocks.forEach { clock ->
            val reply = parseReminderSlotReply("ring mum tomorrow morning", "item", now = now(clock))
            assertEquals("ring mum", reply.value, "at $clock")
            assertEquals("tomorrow", reply.schedule["day"], "at $clock")
            assertEquals("morning", reply.schedule["day_part"], "at $clock")
        }
    }

    @Test
    fun `bare hour time reply reads the stored day part`() {
        clocks.forEach { clock ->
            val morning = parseReminderSlotReply(
                "7", "time", mapOf("day" to "tomorrow", "day_part" to "morning"), now(clock),
            )
            assertEquals("7:00", morning.schedule["time"], "morning at $clock")
            assertEquals("tomorrow", morning.schedule["day"], "morning at $clock")
            assertNull(morning.schedule[BARE_TIME_PARAM], "morning at $clock")

            val evening = parseReminderSlotReply(
                "7", "time", mapOf("day" to "tomorrow", "day_part" to "evening"), now(clock),
            )
            assertEquals("19:00", evening.schedule["time"], "evening at $clock")
            assertNull(evening.schedule[BARE_TIME_PARAM], "evening at $clock")

            val friday = parseReminderSlotReply(
                "7", "time", mapOf("day" to "friday", "day_part" to "night"), now(clock),
            )
            assertEquals("19:00", friday.schedule["time"], "friday night at $clock")
        }
    }

    @Test
    fun `word hour time reply reads the stored day part`() {
        clocks.forEach { clock ->
            val reply = parseReminderSlotReply(
                "seven", "time", mapOf("day" to "tomorrow", "day_part" to "evening"), now(clock),
            )
            assertEquals("19:00", reply.schedule["time"], "at $clock")
        }
    }

    @Test
    fun `night pending on tomorrow night at 2 reads morning as 2am tomorrow`() {
        clocks.forEach { clock ->
            val reply = parseReminderSlotReply(
                "morning", TIME_OF_DAY_SLOT,
                mapOf(BARE_TIME_PARAM to "02:00", "day" to "tomorrow", "day_part" to "night"),
                now(clock),
            )
            assertEquals("02:00", reply.schedule["time"], "at $clock")
            assertEquals("tomorrow", reply.schedule["day"], "at $clock")
        }
    }

    @Test
    fun `night pending on tomorrow night at 2 reads night as 2am the day after`() {
        clocks.forEach { clock ->
            val reply = parseReminderSlotReply(
                "night", TIME_OF_DAY_SLOT,
                mapOf(BARE_TIME_PARAM to "02:00", "day" to "tomorrow", "day_part" to "night"),
                now(clock),
            )
            assertEquals("02:00", reply.schedule["time"], "at $clock")
            assertEquals("2026-11-29", reply.schedule["day"], "at $clock")
        }
    }

    @Test
    fun `time reply 12 30 with a night day part is 00 30 on the day after`() {
        clocks.forEach { clock ->
            val reply = parseReminderSlotReply(
                "12:30",
                "time",
                mapOf("day" to "tomorrow", DAY_PART_PARAM to "night"),
                now(clock),
            )
            assertEquals("0:30", reply.schedule["time"], "at $clock")
            assertEquals("2026-11-29", reply.schedule["day"], "at $clock")
        }
    }

    @Test
    fun `item reply with tomorrow night at 2 asks morning or night`() {
        clocks.forEach { clock ->
            val reply = parseReminderSlotReply("ring mum tomorrow night at 2", "item", now = now(clock))
            assertEquals("ring mum", reply.value, "at $clock")
            assertEquals("02:00", reply.schedule[BARE_TIME_PARAM], "at $clock")
            assertEquals("tomorrow", reply.schedule["day"], "at $clock")
            assertEquals("night", reply.schedule[DAY_PART_PARAM], "at $clock")
        }
    }

    @Test
    fun `time reply with a night shift after a bare hour asks morning or evening, with no day part`() {
        clocks.forEach { clock ->
            val reply = parseReminderSlotReply("tomorrow at 2 for the night shift", "time", now = now(clock))
            assertEquals(mapOf(BARE_TIME_PARAM to "02:00", "day" to "tomorrow"), reply.schedule, "at $clock")
        }
    }

    @Test
    fun `time reply 7 this morning is 7 00 and 3 this afternoon is 15 00 at 09 00 and 16 00`() {
        listOf("09:00", "16:00").forEach { clock ->
            val morning = parseReminderSlotReply("7 this morning", "time", now = now(clock))
            assertEquals("7:00", morning.schedule["time"], "morning at $clock")
            val afternoon = parseReminderSlotReply("3 this afternoon", "time", now = now(clock))
            assertEquals("15:00", afternoon.schedule["time"], "afternoon at $clock")
        }
    }
}
