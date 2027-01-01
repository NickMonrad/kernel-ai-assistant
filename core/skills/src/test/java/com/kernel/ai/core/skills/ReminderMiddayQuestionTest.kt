package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.core.skills.slot.SlotFillerManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/**
 * A reminder asked for its time ("remind me to call mum") and answered "tomorrow at 12:30" is 12:30 tomorrow. "In the morning" beside a 12
 * asks "Midday or midnight?", as an alarm does since #3003 (#3047). Before, it was read as 12:30 in the day.
 */
class ReminderMiddayQuestionTest {

    private val now: LocalDateTime = LocalDateTime.of(2026, 11, 27, 14, 0)

    private fun answered(answer: String): SlotFillResult {
        val need = QuickIntentRouter(clock = { now }).route("remind me to call mum") as QuickIntentRouter.RouteResult.NeedsSlot
        val slots = SlotFillerManager(IntentContractRegistry())
        slots.startSlotFill("rem", PendingSlotRequest(need.intent.intentName, need.intent.params, need.missingSlot))
        return slots.onUserReply("rem", answer, now = now)
    }

    @Test
    fun `a reminder time answer of tomorrow at 12 30 keeps its reading`() {
        val done = answered("tomorrow at 12:30")
        assertTrue(done is SlotFillResult.Completed, "$done")
        assertEquals(mapOf("item" to "call mum", "time" to "12:30", "day" to "tomorrow"), (done as SlotFillResult.Completed).params)
    }

    @Test
    fun `12 30 in the morning of a named day is asked`() {
        for (answer in listOf("tomorrow at 12:30 in the morning", "12:30 tomorrow morning")) {
            val more = answered(answer)
            assertTrue(more is SlotFillResult.NeedsMore, "'$answer': $more")
            assertEquals("Midday or midnight?", (more as SlotFillResult.NeedsMore).request.missingSlot.promptTemplate, answer)
        }
    }
}
