package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.time.LocalDateTime

/** #2413: cancel words end a slot question; one miss counter per question caps re-asks at [SLOT_MAX_RETRIES]. */
class SlotMissBudgetTest {

    private val day = LocalDate.of(2026, 11, 27)
    private val manager = SlotFillerManager(IntentContractRegistry())

    private fun at(hour: Int): LocalDateTime = day.atTime(hour, 0)

    /** Asks the am/pm question: a bare hour on a day other than today, for an alarm (a reminder on a named day no longer asks, #2615). */
    private fun askMorningOrEvening(conversationId: String) {
        manager.startSlotFill(
            conversationId,
            PendingSlotRequest(
                intentName = "set_alarm",
                existingParams = mapOf("day" to "tomorrow"),
                missingSlot = SlotSpec(name = "time", promptTemplate = "When?"),
            ),
        )
        assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onUserReply(conversationId, "6", now = at(14)))
    }

    private fun askInvalidDuration(conversationId: String) {
        manager.startSlotFill(
            conversationId,
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("duration_seconds", "How long?"),
            ),
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "stop", "Cancel", "cancel that", "never mind", "nevermind", "forget it",
            "no thanks", "leave it", "ok stop", "stop it", "no, cancel please", "stop, thanks", "Stop!",
        ],
    )
    fun `a whole-message cancel word is a cancel`(message: String) {
        assertTrue(isSlotCancelReply(message), message)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "cancel the 5pm one", "stop at the bakery", "no", "yes", "no it's fine", "stopwatch",
            "cancelled my order", "stop it now", "", "   ", "set it for nine",
        ],
    )
    fun `a partial phrase or a bare no is not a cancel`(message: String) {
        assertFalse(isSlotCancelReply(message), message)
    }

    @Test
    fun `retry cap allows two re-asks then ends the question`() {
        assertEquals(1, nextMissCount(0))
        assertEquals(2, nextMissCount(1))
        assertNull(nextMissCount(2))
    }

    @Test
    fun `cancel word ends an open slot question with the cancelled reply`() {
        askMorningOrEvening("c1")

        val result = manager.onUserReply("c1", "stop", now = at(14))

        assertEquals(SLOT_CANCELLED_REPLY, assertInstanceOf(SlotFillResult.Cancelled::class.java, result).reply)
        assertFalse(manager.hasPendingFor("c1"))
    }

    @Test
    fun `a partial cancel phrase keeps the question open`() {
        askMorningOrEvening("c2")

        val result = manager.onUserReply("c2", "cancel the reminder", now = at(14))

        assertInstanceOf(SlotFillResult.NeedsMore::class.java, result)
        assertTrue(manager.hasPendingFor("c2"))
    }

    @Test
    fun `a bare no on the am or pm question is not a cancel`() {
        askMorningOrEvening("c3")

        val result = manager.onUserReply("c3", "no", now = at(14))

        assertInstanceOf(SlotFillResult.NeedsMore::class.java, result)
        assertTrue(manager.hasPendingFor("c3"))
    }

    @Test
    fun `no thanks on the morning or evening question cancels it`() {
        askMorningOrEvening("c15")

        val result = manager.onUserReply("c15", "no thanks", now = at(14))

        assertEquals(SLOT_CANCELLED_REPLY, assertInstanceOf(SlotFillResult.Cancelled::class.java, result).reply)
        assertFalse(manager.hasPendingFor("c15"))
    }

    @Test
    fun `third typed non-answer hands the message back as a normal turn`() {
        askMorningOrEvening("c4")

        val first = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onUserReply("c4", "hmm", now = at(14)))
        assertEquals(1, first.request.misses)
        val second = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onUserReply("c4", "banana", now = at(14)))
        assertEquals(2, second.request.misses)

        assertInstanceOf(SlotFillResult.Abandoned::class.java, manager.onUserReply("c4", "what's the weather", now = at(14)))
        assertFalse(manager.hasPendingFor("c4"))
    }

    @Test
    fun `a real answer after two non-answers still completes`() {
        askMorningOrEvening("c5")
        manager.onUserReply("c5", "hmm", now = at(14))
        manager.onUserReply("c5", "banana", now = at(14))

        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply("c5", "evening", now = at(14)),
        )
        assertEquals("18:00", completed.params["time"])
        assertFalse(manager.hasPendingFor("c5"))
    }

    @Test
    fun `silence re-asks the same question without apology and counts as a miss`() {
        askMorningOrEvening("c6")

        val reask = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onMissedReply("c6")).request

        assertEquals(1, reask.misses)
        assertEquals("Morning or evening?", reask.missingSlot.promptTemplate)
        assertTrue(manager.hasPendingFor("c6"))
    }

    @Test
    fun `typed and silent misses share one counter`() {
        askMorningOrEvening("c7")
        manager.onUserReply("c7", "hmm", now = at(14))

        val afterSilence = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onMissedReply("c7")).request
        assertEquals(2, afterSilence.misses)

        // The cap is spent: the next typed non-answer is no longer a re-ask.
        assertInstanceOf(SlotFillResult.Abandoned::class.java, manager.onUserReply("c7", "banana", now = at(14)))
        assertFalse(manager.hasPendingFor("c7"))
    }

    @Test
    fun `third silence leaves the question with the left reply`() {
        askMorningOrEvening("c8")
        manager.onMissedReply("c8")
        manager.onMissedReply("c8")

        val ended = manager.onMissedReply("c8")

        assertEquals(SLOT_LEFT_REPLY, assertInstanceOf(SlotFillResult.Cancelled::class.java, ended).reply)
        assertFalse(manager.hasPendingFor("c8"))
    }

    @Test
    fun `silence with no open question leaves the question with the left reply`() {
        assertEquals(
            SLOT_LEFT_REPLY,
            assertInstanceOf(SlotFillResult.Cancelled::class.java, manager.onMissedReply("nobody")).reply,
        )
    }

    @Test
    fun `invalid values count against the cap and the third ends the question`() {
        askInvalidDuration("t1")

        assertEquals(1, assertInstanceOf(SlotFillResult.InvalidSlot::class.java, manager.onUserReply("t1", "donuts")).request.misses)
        assertEquals(2, assertInstanceOf(SlotFillResult.InvalidSlot::class.java, manager.onUserReply("t1", "eggs")).request.misses)
        assertInstanceOf(SlotFillResult.Abandoned::class.java, manager.onUserReply("t1", "toast"))
        assertFalse(manager.hasPendingFor("t1"))
    }

    @Test
    fun `a new question after a cancel starts with a fresh count`() {
        askMorningOrEvening("c9")
        manager.onMissedReply("c9")
        manager.onUserReply("c9", "stop", now = at(14))

        askMorningOrEvening("c9")
        val reask = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onMissedReply("c9")).request

        assertEquals(1, reask.misses)
    }
}
