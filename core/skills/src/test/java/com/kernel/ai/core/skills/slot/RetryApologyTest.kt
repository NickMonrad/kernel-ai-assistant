package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * One apology per re-ask of the am/pm question (#2416). The question is stored with its apology after a non-answer,
 * and the silence path must not add a second one when it speaks or shows the re-ask.
 */
class RetryApologyTest {
    private val day = LocalDate.of(2026, 11, 27)
    private val manager = SlotFillerManager(IntentContractRegistry())
    private val conversation = "ampm-1"

    private fun at(hour: Int): LocalDateTime = day.atTime(hour, 0)

    /** Asks the am/pm question: a bare hour on a day other than today, for an alarm (a reminder on a named day no longer asks, #2615). */
    private fun askMorningOrEvening() {
        manager.startSlotFill(
            conversation,
            PendingSlotRequest(
                intentName = "set_alarm",
                existingParams = mapOf("day" to "tomorrow"),
                missingSlot = SlotSpec(name = "time", promptTemplate = "When?"),
            ),
        )
        assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onUserReply(conversation, "6", now = at(14)))
    }

    @Test
    fun `the prefix is added once and not again to a question that already has it`() {
        assertEquals("Sorry, I didn't catch that. ", retryApologyPrefix("Morning or evening?"))
        assertEquals("", retryApologyPrefix("Sorry, I didn't catch that. Morning or evening?"))
        assertEquals("Sorry, I didn't catch that. Morning or evening?", withRetryApology("Morning or evening?"))
        assertEquals(
            "Sorry, I didn't catch that. Morning or evening?",
            withRetryApology("Sorry, I didn't catch that. Morning or evening?"),
        )
    }

    @Test
    fun `non-answer then silence speaks one apology`() {
        askMorningOrEvening()

        val afterNonAnswer = assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversation, "banana", now = at(14)),
        ).request
        assertEquals("Sorry, I didn't catch that. Morning or evening?", afterNonAnswer.promptMessage)

        val afterSilence = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onMissedReply(conversation)).request
        assertEquals(2, afterSilence.misses)
        assertEquals("Sorry, I didn't catch that. Morning or evening?", withRetryApology(afterSilence.promptMessage))
    }

    @Test
    fun `silence then non-answer speaks one apology`() {
        askMorningOrEvening()

        val afterSilence = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onMissedReply(conversation)).request
        assertEquals("Sorry, I didn't catch that. Morning or evening?", withRetryApology(afterSilence.promptMessage))

        val afterNonAnswer = assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversation, "hmm", now = at(14)),
        ).request
        assertEquals("Sorry, I didn't catch that. Morning or evening?", afterNonAnswer.promptMessage)
        assertEquals(2, afterNonAnswer.misses)
    }
}
