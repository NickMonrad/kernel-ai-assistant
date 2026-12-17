package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.natives.resolveTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The add_reminder time slot (#2413). The validator reads a value with the reminder handler's own parser, so a time
 * it accepts is one the handler accepts, and a reply it cannot read counts as a miss against the shared cap.
 */
class ReminderTimeValidationTest {

    private val day = LocalDate.of(2026, 11, 27)
    private val manager = SlotFillerManager(IntentContractRegistry())
    private val validator = ReminderTimeValidator

    private fun at(hour: Int): LocalDateTime = day.atTime(hour, 0)

    private fun askForTime(conversationId: String, existing: Map<String, String> = mapOf("item" to "call mum")) {
        manager.startSlotFill(
            conversationId,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = existing,
                missingSlot = SlotSpec(name = "time", promptTemplate = "What time?"),
            ),
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["5pm", "5 pm", "9:30 am", "17:00", "9am", "6:30 pm", "12pm"])
    fun `validator accepts a time exactly when the reminder handler parser reads it`(value: String) {
        assertNotNull(resolveTime(value), "handler must read $value")
        assertTrue(validator.validate("add_reminder", "time", value).isValid)
    }

    @ParameterizedTest
    @ValueSource(strings = ["Tell me a joke", "banana", "13pm", "what's the weather", "9"])
    fun `validator rejects a time exactly when the reminder handler parser cannot read it`(value: String) {
        assertEquals(null, resolveTime(value), "handler must not read $value")
        assertFalse(validator.validate("add_reminder", "time", value).isValid)
    }

    @ParameterizedTest
    @ValueSource(strings = ["5pm", "5 pm", "9:30 am", "17:00", "9am", "6:30 pm", "12pm"])
    fun `a clock time answer completes the time slot with a value the handler reads`(reply: String) {
        askForTime("c-clock")
        val params = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply("c-clock", reply, now = at(14)),
        ).params
        assertNotNull(resolveTime(params.getValue("time")))
    }

    @Test
    fun `tomorrow at nine is a schedule answer that completes at 09 00 on that day and is not a miss`() {
        askForTime("c-tomorrow")
        val done = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply("c-tomorrow", "tomorrow at nine", now = at(14)),
        )
        assertEquals("09:00", done.params["time"])
        assertEquals("tomorrow", done.params["day"])
    }

    @Test
    fun `a bare hour after a day is the morning occurrence and is not a miss`() {
        askForTime("c-bare", mapOf("item" to "call mum", "day" to "tomorrow"))
        val done = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply("c-bare", "6", now = at(14)),
        )
        assertEquals("06:00", done.params["time"])
        assertEquals("tomorrow", done.params["day"])
    }

    @Test
    fun `a day part with a bare hour completes with a time the handler reads`() {
        askForTime("c-part")
        val params = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply("c-part", "tomorrow evening at 7", now = at(14)),
        ).params
        assertEquals("19:00", params["time"])
        assertNotNull(resolveTime(params.getValue("time")))
    }

    @Test
    fun `a reply the handler cannot read is a miss and the third ends the question`() {
        askForTime("c-miss")
        val first = assertInstanceOf(
            SlotFillResult.InvalidSlot::class.java,
            manager.onUserReply("c-miss", "Tell me a joke", now = at(14)),
        ).request
        assertTrue(first.missingSlot.promptTemplate.contains("didn't understand that time"))
        assertInstanceOf(SlotFillResult.InvalidSlot::class.java, manager.onUserReply("c-miss", "banana", now = at(14)))
        assertInstanceOf(SlotFillResult.Abandoned::class.java, manager.onUserReply("c-miss", "what's the weather", now = at(14)))
        assertFalse(manager.hasPendingFor("c-miss"))
    }
}
