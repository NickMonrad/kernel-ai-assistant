package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** #2789 — the which-one reminder slot: resolve the answer, re-ask once, then give up. */
class WhichReminderSlotTest {
    private lateinit var manager: SlotFillerManager
    private val conv = "conv-1"

    @BeforeEach
    fun setUp() {
        manager = SlotFillerManager(IntentContractRegistry())
    }

    private fun epoch(dateTime: LocalDateTime): Long =
        dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** A which-one question over a 7:00 am and a 7:00 pm reminder on Wednesday 16 Dec 2026. */
    private fun startWhichReminder() {
        manager.startSlotFill(
            conv,
            PendingSlotRequest(
                intentName = "remove_from_list",
                existingParams = mapOf(
                    "item" to "call the vet",
                    "list_name" to "reminders",
                    WHICH_REMINDER_LIST_ID to "2",
                    WHICH_REMINDER_CANDIDATES to
                        """[{"id":1,"time":${epoch(LocalDateTime.of(2026, 12, 16, 7, 0))}},""" +
                        """{"id":2,"time":${epoch(LocalDateTime.of(2026, 12, 16, 19, 0))}}]""",
                ),
                missingSlot = SlotSpec(
                    name = WHICH_REMINDER_SLOT,
                    promptTemplate =
                        "I found more than one reminder for \"call the vet\". Which one did you mean? 7:00 am or 7:00 pm",
                ),
            ),
        )
    }

    @Test
    fun `a time answer completes the slot with the matching reminder`() {
        startWhichReminder()
        val result = manager.onUserReply(conv, "the one at 7am")
        val completed = assertInstanceOf(SlotFillResult.Completed::class.java, result)
        assertEquals("[1]", completed.params[WHICH_REMINDER_SELECTION])
        assertFalse(manager.hasPendingFor(conv))
    }

    @Test
    fun `both completes the slot with every reminder`() {
        startWhichReminder()
        val result = manager.onUserReply(conv, "both")
        val completed = assertInstanceOf(SlotFillResult.Completed::class.java, result)
        assertEquals("[1,2]", completed.params[WHICH_REMINDER_SELECTION])
        assertFalse(manager.hasPendingFor(conv))
    }

    @Test
    fun `a non-answer drops the slot and runs as a normal turn`() {
        startWhichReminder()
        val result = manager.onUserReply(conv, "banana")
        val abandoned = assertInstanceOf(SlotFillResult.Abandoned::class.java, result)
        assertNull(abandoned.reply)
        assertFalse(manager.hasPendingFor(conv))
    }

    @Test
    fun `a second ambiguous answer gives up politely`() {
        startWhichReminder()
        // "the one at 7" matches both the am and the pm reminder, so it re-asks once, then gives up.
        assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onUserReply(conv, "the one at 7"))
        val result = manager.onUserReply(conv, "the one at 7")
        val abandoned = assertInstanceOf(SlotFillResult.Abandoned::class.java, result)
        assertEquals(WHICH_REMINDER_GIVEUP_REPLY, abandoned.reply)
        assertFalse(manager.hasPendingFor(conv))
    }

    @Test
    fun `either re-asks`() {
        startWhichReminder()
        val result = manager.onUserReply(conv, "either")
        assertInstanceOf(SlotFillResult.NeedsMore::class.java, result)
        assertTrue(manager.hasPendingFor(conv))
    }

    @Test
    fun `a topic change drops the slot and runs as a normal turn`() {
        startWhichReminder()
        val result = manager.onUserReply(conv, "set a timer for 5 minutes")
        val abandoned = assertInstanceOf(SlotFillResult.Abandoned::class.java, result)
        assertNull(abandoned.reply)
        assertFalse(manager.hasPendingFor(conv))
    }

    @Test
    fun `a negation re-asks`() {
        startWhichReminder()
        val result = manager.onUserReply(conv, "not the friday one")
        assertInstanceOf(SlotFillResult.NeedsMore::class.java, result)
        assertTrue(manager.hasPendingFor(conv))
    }

    @Test
    fun `a bare hour that matches both re-asks`() {
        startWhichReminder()
        val result = manager.onUserReply(conv, "the one at 7")
        assertInstanceOf(SlotFillResult.NeedsMore::class.java, result)
        assertTrue(manager.hasPendingFor(conv))
    }
}