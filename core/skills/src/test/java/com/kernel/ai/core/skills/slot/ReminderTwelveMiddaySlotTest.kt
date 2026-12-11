package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * #2523: the add_reminder `time` slot reads a lone "twelve", "midday", "noon" and "midnight" the way it reads "12"
 * and the other clock forms. The clock is pinned to 27 Nov 2026 14:00, so a bare hour is the next occurrence.
 */
class ReminderTwelveMiddaySlotTest {

    private val day = LocalDate.of(2026, 11, 27)
    private val now: LocalDateTime = day.atTime(14, 0)
    private val manager = SlotFillerManager(IntentContractRegistry())

    private fun askForTime(conversationId: String) {
        manager.startSlotFill(
            conversationId,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = mapOf("item" to "call mum"),
                missingSlot = SlotSpec(name = "time", promptTemplate = "What time should I remind you?"),
            ),
        )
    }

    private fun timeFor(reply: String): String? {
        val conversationId = "c-${reply.hashCode()}"
        askForTime(conversationId)
        val result = manager.onUserReply(conversationId, reply, now = now)
        return assertInstanceOf(SlotFillResult.Completed::class.java, result, "reply \"$reply\"").params["time"]
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "12", "12.", "at 12", "at twelve", "twelve o'clock", "twelve pm", "12 pm",
            "twelve", "Twelve.", "twelve!",
        ],
    )
    fun `twelve reads as 12 00 with and without trailing punctuation`(reply: String) {
        assertEquals("12:00", timeFor(reply))
    }

    @ParameterizedTest
    @ValueSource(strings = ["midday", "Midday.", "noon", "Noon?", "at noon", "at midday", "midday!"])
    fun `midday and noon read as 12 00`(reply: String) {
        assertEquals("12:00", timeFor(reply))
    }

    @ParameterizedTest
    @ValueSource(strings = ["midnight", "Midnight.", "at midnight", "midnight!"])
    fun `midnight reads as the am twelve, 0 00`(reply: String) {
        assertEquals("0:00", timeFor(reply))
    }

    @ParameterizedTest
    @ValueSource(strings = ["7", "Seven."])
    fun `a bare seven still reads as the next seven`(reply: String) {
        assertEquals("19:00", timeFor(reply))
    }

    /** The completed params for [reply] when the reminder already has [existing] (the day and day part). */
    private fun completedWith(reply: String, existing: Map<String, String>): Map<String, String> {
        val conversationId = "d-${reply.hashCode()}-${existing.hashCode()}"
        manager.startSlotFill(
            conversationId,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = mapOf("item" to "call mum") + existing,
                missingSlot = SlotSpec(name = "time", promptTemplate = "What time should I remind you?"),
            ),
        )
        return assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationId, reply, now = now),
            "reply \"$reply\" with $existing",
        ).params
    }

    @ParameterizedTest
    @ValueSource(strings = ["midnight", "Midnight.", "midnight, thanks"])
    fun `midnight on tonight is 00 00 on the day after`(reply: String) {
        val params = completedWith(reply, mapOf("day" to "tonight"))
        assertEquals("0:00", params["time"])
        assertEquals("2026-11-28", params["day"])
    }

    @ParameterizedTest
    @ValueSource(strings = ["midnight", "midnight please"])
    fun `midnight on today is 00 00 on the day after`(reply: String) {
        val params = completedWith(reply, mapOf("day" to "today"))
        assertEquals("0:00", params["time"])
        assertEquals("2026-11-28", params["day"])
    }

    @Test
    fun `midnight on tomorrow night matches twelve on tomorrow night`() {
        val existing = mapOf("day" to "tomorrow", "day_part" to "night")
        val twelve = completedWith("twelve", existing)
        val midnight = completedWith("midnight", existing)
        assertEquals(twelve["time"], midnight["time"])
        assertEquals(twelve["day"], midnight["day"])
        assertEquals("0:00", midnight["time"])
        assertEquals("2026-11-29", midnight["day"])
    }

    @ParameterizedTest
    @ValueSource(strings = ["twelve,", "Twelve, please.", "twelve thanks"])
    fun `a trailing comma or filler does not stop twelve`(reply: String) {
        assertEquals("12:00", timeFor(reply))
    }

    @ParameterizedTest
    @ValueSource(strings = ["twelve noon", "12 noon", "Noon, please.", "twelve midday"])
    fun `twelve or 12 before noon or midday is noon`(reply: String) {
        assertEquals("12:00", timeFor(reply))
    }
}

/** #2523: the set_alarm `time` slot reads a lone "twelve", "midday", "noon" and "midnight" as it reads "12" (#2234). */
class AlarmTwelveMiddaySlotTest {

    private val day = LocalDate.of(2026, 11, 27)
    private val now: LocalDateTime = day.atTime(14, 0)
    private val manager = SlotFillerManager(IntentContractRegistry())

    private fun resultFor(reply: String): SlotFillResult {
        val conversationId = "a-${reply.hashCode()}"
        manager.startSlotFill(
            conversationId,
            PendingSlotRequest(
                intentName = "set_alarm",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(name = "time", promptTemplate = "What time should the alarm be?"),
            ),
        )
        return manager.onUserReply(conversationId, reply, now = now)
    }

    @ParameterizedTest
    @ValueSource(strings = ["noon", "Noon.", "at noon", "midday", "Midday.", "at midday"])
    fun `noon and midday set the alarm at 12 00`(reply: String) {
        val params = assertInstanceOf(SlotFillResult.Completed::class.java, resultFor(reply), "reply \"$reply\"").params
        assertEquals("12:00", params["time"])
    }

    @ParameterizedTest
    @ValueSource(strings = ["midnight", "Midnight."])
    fun `midnight sets the alarm at midnight`(reply: String) {
        val params = assertInstanceOf(SlotFillResult.Completed::class.java, resultFor(reply), "reply \"$reply\"").params
        assertEquals("0:00", params["time"])
    }

    @ParameterizedTest
    @ValueSource(strings = ["twelve", "Twelve."])
    fun `twelve asks midday or midnight as a bare 12 does`(reply: String) {
        val bare = assertInstanceOf(SlotFillResult.NeedsMore::class.java, resultFor("12")).request
        val spoken = assertInstanceOf(SlotFillResult.NeedsMore::class.java, resultFor(reply)).request
        assertEquals(bare.missingSlot.name, spoken.missingSlot.name)
        assertEquals("time_of_day", spoken.missingSlot.name)
        assertEquals("Midday or midnight?", spoken.missingSlot.promptTemplate)
    }
}
