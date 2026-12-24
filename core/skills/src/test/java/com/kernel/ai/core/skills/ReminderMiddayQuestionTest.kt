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
 * #3003 round 5, reminder regression. A reminder asked for its time ("remind me to call mum") and answered
 * "tomorrow at 12:30" (with or without "in the morning") reads 12:30 tomorrow, as before. A reminder does not reach the
 * midday-or-midnight question from these phrasings, so the round-5 guard in the shared midday path does not change it.
 */
class ReminderMiddayQuestionTest {

    private val now: LocalDateTime = LocalDateTime.of(2026, 11, 27, 14, 0)

    @Test
    fun `a reminder time answer of tomorrow at 12 30 keeps its reading`() {
        for (answer in listOf("tomorrow at 12:30", "tomorrow at 12:30 in the morning", "12:30 tomorrow morning")) {
            val routed = QuickIntentRouter(clock = { now }).route("remind me to call mum")
            val need = routed as QuickIntentRouter.RouteResult.NeedsSlot
            val m = SlotFillerManager(IntentContractRegistry())
            m.startSlotFill("rem", PendingSlotRequest(need.intent.intentName, need.intent.params, need.missingSlot))
            val done = m.onUserReply("rem", answer, now = now)
            assertTrue(done is SlotFillResult.Completed, "'$answer': $done")
            done as SlotFillResult.Completed
            assertEquals(mapOf("item" to "call mum", "time" to "12:30", "day" to "tomorrow"), done.params, "'$answer'")
        }
    }
}
