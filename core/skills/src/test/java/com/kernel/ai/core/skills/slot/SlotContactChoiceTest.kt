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

    @Test
    fun `a yes with an asked-at time in the future is expired, not dialled (review r1 M5)`() {
        // The clock was set back: the age is negative, so the question asks again.
        start("n1", at = asked.plusHours(1))
        val result = manager.onUserReply("n1", "yes", registry, asked)
        assertInstanceOf(SlotFillResult.NeedsMore::class.java, result)
    }

    @Test
    fun `a refused name is remembered so it is not suggested again (review r1 M2)`() {
        start("n2")
        val done = manager.onUserReply("n2", "no, Mark Smith", registry, asked)
        val completed = assertInstanceOf(SlotFillResult.Completed::class.java, done)
        assertEquals("Mary Smith", completed.params["contact_choice_refused"])
    }

    @Test
    fun `locked with the setting off, the quiet re-ask says no name (review r1 L3)`() {
        com.kernel.ai.core.skills.intent.LockedActionGate.install(locked = { true }, optIn = { false })
        try {
            start("n3")
            val again = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onUserReply("n3", "um", registry, asked))
            assertFalse(again.request.promptMessage.contains("Mary"), again.request.promptMessage)
        } finally {
            com.kernel.ai.core.skills.intent.LockedActionGate.install(locked = { false }, optIn = { false })
        }
    }

    /** Review r2 M5: the question's age comes from a monotonic clock, so the wall clock cannot change it. */
    private fun monotonicPending(wallAsked: LocalDateTime, askedNanos: Long): PendingSlotRequest = PendingSlotRequest(
        intentName = "make_call",
        existingParams = mapOf(
            "contact" to "Mark Smith",
            CONTACT_CHOICE_ID to "7",
            CONTACT_CHOICE_NAME to "Mary Smith",
            CONTACT_CHOICE_ASKED_AT to wallAsked.toString(),
            CONTACT_CHOICE_ASKED_NANOS to askedNanos.toString(),
        ),
        missingSlot = SlotSpec(CONTACT_CHOICE_SLOT, "Did you mean {contact_choice_name}?"),
    )

    @Test
    fun `a wall clock set back expires the question, even when the monotonic clock is fresh (review r2 M1)`() {
        val saved = ContactChoiceResolver.monotonicNanos
        try {
            ContactChoiceResolver.monotonicNanos = { 60_000_000_000L }
            val pending = monotonicPending(asked, askedNanos = 0L)
            val step = ContactChoiceResolver.step(pending, "yes", SlotValidationRegistry(), asked.minusHours(1))
            assertInstanceOf(ContactChoiceStep.Reask::class.java, step)
        } finally {
            ContactChoiceResolver.monotonicNanos = saved
        }
    }

    @Test
    fun `a wall clock jumped forward expires the question, even when the monotonic clock is fresh (review r2 M1)`() {
        val saved = ContactChoiceResolver.monotonicNanos
        try {
            ContactChoiceResolver.monotonicNanos = { 60_000_000_000L }
            val pending = monotonicPending(asked, askedNanos = 0L)
            val step = ContactChoiceResolver.step(pending, "yes", SlotValidationRegistry(), asked.plusMinutes(10))
            assertInstanceOf(ContactChoiceStep.Reask::class.java, step)
        } finally {
            ContactChoiceResolver.monotonicNanos = saved
        }
    }

    @Test
    fun `three minutes of monotonic time expire the question even when the wall clock says one (review r2 M5)`() {
        val saved = ContactChoiceResolver.monotonicNanos
        try {
            ContactChoiceResolver.monotonicNanos = { 180_000_000_000L }
            val pending = monotonicPending(asked, askedNanos = 0L)
            val step = ContactChoiceResolver.step(pending, "yes", SlotValidationRegistry(), asked.plusMinutes(1))
            assertInstanceOf(ContactChoiceStep.Reask::class.java, step)
        } finally {
            ContactChoiceResolver.monotonicNanos = saved
        }
    }

    @Test
    fun `a wall clock that ran ten minutes on expires the question, though the monotonic clock says ten seconds (review r2 M1)`() {
        val saved = ContactChoiceResolver.monotonicNanos
        try {
            // The phone slept: the wall clock moved 10 minutes, the monotonic clock only 10 seconds.
            ContactChoiceResolver.monotonicNanos = { 10_000_000_000L }
            val pending = monotonicPending(asked, askedNanos = 0L)
            val step = ContactChoiceResolver.step(pending, "yes", SlotValidationRegistry(), asked.plusMinutes(10))
            assertInstanceOf(ContactChoiceStep.Reask::class.java, step)
        } finally {
            ContactChoiceResolver.monotonicNanos = saved
        }
    }

    /** Review r2 L3: a silent re-ask while locked with personal reads off says no name, on the silence path too. */
    @Test
    fun `a silent re-ask while locked with the setting off says no name (review r2 L3)`() {
        com.kernel.ai.core.skills.intent.LockedActionGate.install(locked = { true }, optIn = { false })
        try {
            start("n4")
            val again = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onMissedReply("n4"))
            assertFalse(again.request.promptMessage.contains("Mary"), again.request.promptMessage)
        } finally {
            com.kernel.ai.core.skills.intent.LockedActionGate.install(locked = { false }, optIn = { false })
        }
    }

    /** Review r2 rule 4: a different name is asked for, never dialled. The confirm flag rides on the new contact. */
    @Test
    fun `a new name is asked for with the confirm flag, not dialled at once (review r2 rule 4)`() {
        start("n5")
        val done = manager.onUserReply("n5", "no, Tom Hale", registry, asked)
        val completed = assertInstanceOf(SlotFillResult.Completed::class.java, done)
        assertEquals("true", completed.params["contact_choice_confirm"])
        assertEquals("Tom Hale", completed.params["contact"])
    }

    /** Review r2 rule 3: another action's verb ends the question as a new command. */
    @Test
    fun `another action's verb ends the question and returns Abandoned (review r2 rule 3)`() {
        start("n6")
        val result = manager.onUserReply("n6", "text Tom Hale", registry, asked)
        assertInstanceOf(SlotFillResult.Abandoned::class.java, result)
        assertNull(manager.pendingRequestFor("n6"))
    }

    /** Review r3 item 5: an expired question takes a non-yes reply as a new message, not as an answer. */
    @Test
    fun `an expired question with a name or a no is a new command, not an answer (review r3 item 5)`() {
        val saved = ContactChoiceResolver.monotonicNanos
        try {
            ContactChoiceResolver.monotonicNanos = { 10_000_000_000L }
            val pending = monotonicPending(asked, askedNanos = 0L)
            val later = asked.plusMinutes(10)
            assertInstanceOf(ContactChoiceStep.NewCommand::class.java, ContactChoiceResolver.step(pending, "Tom Hale", SlotValidationRegistry(), later))
            assertInstanceOf(ContactChoiceStep.NewCommand::class.java, ContactChoiceResolver.step(pending, "no", SlotValidationRegistry(), later))
        } finally {
            ContactChoiceResolver.monotonicNanos = saved
        }
    }

    /** Review r3 item 3: a rejected new name keeps the confirm flag, so the next name still asks first. */
    @Test
    fun `a rejected new name keeps the confirm flag for the next name (review r3 item 3)`() {
        val pending = PendingSlotRequest(
            intentName = "make_call",
            existingParams = mapOf(
                "contact" to "Mark Smith",
                CONTACT_CHOICE_ID to "7",
                CONTACT_CHOICE_NAME to "Mary Smith",
                CONTACT_CHOICE_ASKED_AT to asked.toString(),
            ),
            missingSlot = SlotSpec(CONTACT_CHOICE_SLOT, "Did you mean {contact_choice_name}?"),
        )
        val invalid = assertInstanceOf(
            ContactChoiceStep.Invalid::class.java,
            ContactChoiceResolver.step(pending, "the", SlotValidationRegistry(), asked),
        )
        assertEquals("true", invalid.base["contact_choice_confirm"])
    }

    // ── #3054: a question with several names ──

    private fun startSeveral(at: LocalDateTime = asked) = manager.startSlotFill(
        "s",
        PendingSlotRequest(
            intentName = "make_call",
            existingParams = mapOf(
                "contact" to "mum",
                CONTACT_CHOICE_OPTIONS to ContactChoiceOption.toJson(
                    listOf(ContactChoiceOption("7", "Jo's Mum", "Jo's Mum", "0211"), ContactChoiceOption("8", "Māmā Rose", "Māmā Rose", "0212")),
                ),
                CONTACT_CHOICE_LIST to "Jo's Mum or Māmā Rose",
                CONTACT_CHOICE_ASKED_AT to at.toString(),
            ),
            missingSlot = SlotSpec(CONTACT_CHOICE_SLOT, "I found more than one mum: {contact_choice_list}. Who do you mean?"),
        ),
    )

    @Test
    fun `a picked name binds that contact and drops the other names`() {
        for ((reply, id) in listOf("Jo's Mum" to "7", "Jos mum" to "7", "mama rose" to "8", "I meant Rose" to "8", "the second one" to "8")) {
            startSeveral()
            val done = assertInstanceOf(SlotFillResult.Completed::class.java, manager.onUserReply("s", reply, registry, asked), reply)
            assertEquals(id, done.params[CONTACT_CHOICE_ID], reply)
            assertFalse(CONTACT_CHOICE_OPTIONS in done.params || CONTACT_CHOICE_LIST in done.params, reply)
        }
    }

    @Test
    fun `a name after two minutes asks again and calls nobody`() {
        startSeveral()
        val again = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onUserReply("s", "Rose", registry, asked.plusMinutes(2)))
        assertNull(again.request.existingParams[CONTACT_CHOICE_ID])
    }

    @Test
    fun `silence and unclear replies end the question in the end, with nothing picked`() {
        startSeveral()
        assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onMissedReply("s"))
        repeat(5) { if (manager.hasPendingFor("s")) manager.onUserReply("s", "yes", registry, asked) }
        assertFalse(manager.hasPendingFor("s"))
    }

    @Test
    fun `a locked phone re-asks several names without saying one`() {
        com.kernel.ai.core.skills.intent.LockedActionGate.install(locked = { true }, optIn = { false })
        try {
            startSeveral()
            val again = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onMissedReply("s"))
            assertEquals("Which contact do you mean?", again.request.promptMessage)
        } finally {
            com.kernel.ai.core.skills.intent.LockedActionGate.install(locked = { false }, optIn = { false })
        }
    }
}
