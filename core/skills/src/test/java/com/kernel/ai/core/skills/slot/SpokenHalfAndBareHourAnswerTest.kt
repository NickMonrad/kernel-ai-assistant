package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * #2993: a spoken "half five" as a reminder answer, and alarm answers "20" and "at 20", at a fixed clock, through the
 * real [SlotFillerManager] and its validators. A 24-hour alarm answer is that clock on the hour, with no am/pm question.
 */
class SpokenHalfAndBareHourAnswerTest {

    private val now: LocalDateTime = LocalDate.of(2026, 11, 27).atTime(14, 0)

    private fun outcome(intent: String, answer: String): String {
        val manager = SlotFillerManager(IntentContractRegistry())
        val item = if (intent == "add_reminder") mapOf("item" to "feed the cat") else emptyMap()
        val slot = SlotSpec("time", "What time?")
        manager.startSlotFill("v", PendingSlotRequest(intent, item, slot))
        return when (val result = manager.onUserReply("v", answer, now = now)) {
            is SlotFillResult.Completed -> "T=${result.params["time"]?.padStart(5, '0')} D=${result.params["day"] ?: "today"}"
            is SlotFillResult.InvalidSlot -> "INVALID"
            else -> result::class.simpleName ?: "OTHER"
        }
    }

    @Test
    fun `a spoken half five reminder answer is 17 30`() {
        assertEquals("T=17:30 D=today", outcome("add_reminder", "half 5"))
        assertEquals("T=17:30 D=today", outcome("add_reminder", "half five"))
    }

    @Test
    fun `a typed half 5 reminder answer with a day is that day at 17 30 (#2997)`() {
        assertEquals("T=17:30 D=tomorrow", outcome("add_reminder", "half 5 tomorrow"))
        assertEquals("T=17:30 D=today", outcome("add_reminder", "half 5 tonight"))
    }

    @Test
    fun `an alarm answer of 20 or at 20 is 20 00`() {
        assertEquals("T=20:00 D=today", outcome("set_alarm", "20"))
        assertEquals("T=20:00 D=today", outcome("set_alarm", "at 20"))
    }
}
