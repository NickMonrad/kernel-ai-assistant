package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/** Replies to "Did you mean Mary Smith?" in the slot manager (#2980). Made-up names only; time is passed in. */
class SlotContactChoiceTest {

    private val manager = SlotFillerManager(IntentContractRegistry())
    private val registry = SlotValidationRegistry()
    private val asked: LocalDateTime = LocalDateTime.of(2026, 12, 22, 10, 0)

    private fun start(conversationId: String, said: String = "Mark Smith", at: LocalDateTime = asked) {
        val pending = PendingSlotRequest(
            intentName = "make_call",
            existingParams = mapOf(
                "contact" to said,
                CONTACT_CHOICE_ID to "7",
                CONTACT_CHOICE_NAME to "Mary Smith",
                CONTACT_CHOICE_ASKED_AT to at.toString(),
            ),
            missingSlot = SlotSpec(name = CONTACT_CHOICE_SLOT, promptTemplate = "Did you mean {contact_choice_name}?"),
        )
        manager.startSlotFill(conversationId, pending)
    }

    @Test
    fun `yes within two minutes completes with the bound contact id`() {
        start("c1")
        val done = manager.onUserReply("c1", "yes", registry, asked.plusMinutes(1))
        val completed = assertInstanceOf(SlotFillResult.Completed::class.java, done)
        assertEquals("7", completed.params[CONTACT_CHOICE_ID])
    }

    @Test
    fun `yes after two minutes asks the question again and dials nothing`() {
        start("c2")
        val result = manager.onUserReply("c2", "yes", registry, asked.plusMinutes(2))
        val reask = assertInstanceOf(SlotFillResult.NeedsMore::class.java, result)
        assertEquals(CONTACT_CHOICE_SLOT, reask.request.missingSlot.name)
        assertEquals(asked.plusMinutes(2).toString(), reask.request.existingParams[CONTACT_CHOICE_ASKED_AT])
    }

    @Test
    fun `a new name that passes the contact validator completes with that name`() {
        start("c3")
        val done = manager.onUserReply("c3", "Tom Hale", registry, asked)
        val completed = assertInstanceOf(SlotFillResult.Completed::class.java, done)
        assertEquals("Tom Hale", completed.params["contact"])
        assertNull(completed.params[CONTACT_CHOICE_ID])
        assertNull(completed.params[CONTACT_CHOICE_NAME])
    }

    @Test
    fun `a new name the contact validator rejects asks for the contact again`() {
        start("c4")
        val result = manager.onUserReply("c4", "the", registry, asked)
        val invalid = assertInstanceOf(SlotFillResult.InvalidSlot::class.java, result)
        assertEquals("contact", invalid.request.missingSlot.name)
        assertFalse(invalid.request.existingParams.containsKey(CONTACT_CHOICE_ID))
    }

    @Test
    fun `no ends the question and dials nothing`() {
        start("c5")
        val result = manager.onUserReply("c5", "no", registry, asked)
        assertInstanceOf(SlotFillResult.Cancelled::class.java, result)
    }

    @Test
    fun `a filler word is not an answer and counts a miss`() {
        start("c6")
        val result = manager.onUserReply("c6", "um", registry, asked)
        val again = assertInstanceOf(SlotFillResult.NeedsMore::class.java, result)
        assertEquals(1, again.request.misses)
    }
}
