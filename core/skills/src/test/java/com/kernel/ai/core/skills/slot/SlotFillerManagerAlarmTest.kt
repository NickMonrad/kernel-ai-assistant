package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.BARE_TIME_PARAM
import com.kernel.ai.core.skills.TIME_OF_DAY_SLOT
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2229: set_alarm answers to the bare-hour morning/evening question and to a bare time reply. */
class SlotFillerManagerAlarmTest {
    private lateinit var manager: SlotFillerManager
    private val conversation = "conv-alarm"

    @BeforeEach
    fun setUp() {
        manager = SlotFillerManager(IntentContractRegistry())
    }

    private fun startAmPm() {
        manager.startSlotFill(
            conversation,
            PendingSlotRequest(
                intentName = "set_alarm",
                existingParams = mapOf(BARE_TIME_PARAM to "07:00"),
                missingSlot = SlotSpec(name = TIME_OF_DAY_SLOT, promptTemplate = "Morning or evening?"),
            ),
        )
    }

    @Test
    fun `evening reply completes the alarm at the pm time`() {
        startAmPm()
        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversation, "evening"),
        )
        assertEquals("set_alarm", completed.intentName)
        assertEquals("19:00", completed.params["time"])
        assertFalse(manager.hasPending)
    }

    @Test
    fun `morning reply completes the alarm at the am time`() {
        startAmPm()
        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversation, "morning"),
        )
        assertEquals("07:00", completed.params["time"])
    }

    @Test
    fun `bare hour reply to the time slot asks morning or evening`() {
        manager.startSlotFill(
            conversation,
            PendingSlotRequest(
                intentName = "set_alarm",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(name = "time", promptTemplate = "What time would you like the alarm set for?"),
            ),
        )
        val needs = assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversation, "7"),
        )
        assertEquals(TIME_OF_DAY_SLOT, needs.request.missingSlot.name)
        assertEquals("Morning or evening?", needs.request.promptMessage)
    }

    @Test
    fun `explicit time reply to the time slot keeps the reply's time`() {
        manager.startSlotFill(
            conversation,
            PendingSlotRequest(
                intentName = "set_alarm",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(name = "time", promptTemplate = "What time would you like the alarm set for?"),
            ),
        )
        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversation, "7pm"),
        )
        assertEquals("7pm", completed.params["time"])
    }
}
