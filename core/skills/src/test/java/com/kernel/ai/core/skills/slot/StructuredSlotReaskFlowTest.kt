package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Slot flow for a structured question with no validator before #2414: a non-answer re-asks and counts toward the cap. */
class StructuredSlotReaskFlowTest {
    private lateinit var manager: SlotFillerManager
    private val conversation = "calendar-1"

    @BeforeEach
    fun setUp() {
        manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill(
            conversation,
            PendingSlotRequest(
                intentName = "create_calendar_event",
                existingParams = mapOf("title" to "Dentist"),
                missingSlot = SlotSpec(name = "date", promptTemplate = "What day is {title} for?"),
            ),
        )
    }

    @Test
    fun `non-answer re-asks the date with the apology and the title filled in`() {
        val reask = assertInstanceOf(
            SlotFillResult.InvalidSlot::class.java,
            manager.onUserReply(conversation, "Tell me a joke"),
        ).request

        assertEquals(1, reask.misses)
        assertEquals("Sorry, I didn't catch that. What day is Dentist for?", reask.promptMessage)
        assertTrue(manager.hasPendingFor(conversation))
    }

    @Test
    fun `third miss ends the date question and nothing is completed`() {
        assertInstanceOf(SlotFillResult.InvalidSlot::class.java, manager.onUserReply(conversation, "Tell me a joke"))
        assertInstanceOf(SlotFillResult.InvalidSlot::class.java, manager.onUserReply(conversation, "banana"))

        assertInstanceOf(SlotFillResult.Abandoned::class.java, manager.onUserReply(conversation, "whatever"))
        assertFalse(manager.hasPendingFor(conversation))
    }

    @Test
    fun `a valid reply after a miss completes with the whole reply as the date`() {
        assertInstanceOf(SlotFillResult.InvalidSlot::class.java, manager.onUserReply(conversation, "Tell me a joke"))

        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversation, "Sunday at 3:00 p.m."),
        )
        assertEquals(
            mapOf("title" to "Dentist", "date" to "Sunday at 3:00 p.m."),
            completed.params,
        )
        assertFalse(manager.hasPendingFor(conversation))
    }
}
