package com.kernel.ai.core.skills.intent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2673: the decision table for every risk level in every lock state, the personal-read class and the HIGH yes/no. */
class LockedActionPolicyTest {

    private fun decide(
        intent: String = "set_timer",
        risk: IntentRiskLevel,
        locked: Boolean,
        optIn: Boolean,
        confirmed: Boolean = false,
    ) = LockedActionPolicy.decide(intent, risk, locked, optIn, confirmed)

    @Test
    fun `unlocked everything runs whatever the setting, with no read-back`() {
        for (risk in IntentRiskLevel.values()) for (optIn in listOf(false, true)) {
            assertEquals(LockedActionDecision.Run(), decide(risk = risk, locked = false, optIn = optIn))
        }
        assertEquals(LockedActionDecision.Run(), decide("read_calendar_events", IntentRiskLevel.LOW, false, false))
    }

    @Test
    fun `locked with the setting on - LOW runs, MEDIUM runs with read-back, HIGH asks by voice`() {
        assertEquals(LockedActionDecision.Run(), decide(risk = IntentRiskLevel.LOW, locked = true, optIn = true))
        assertEquals(
            LockedActionDecision.Run(readBack = true),
            decide(intent = "add_reminder", risk = IntentRiskLevel.MEDIUM, locked = true, optIn = true),
        )
        assertEquals(
            LockedActionDecision.AskByVoice,
            decide(intent = "make_call", risk = IntentRiskLevel.HIGH, locked = true, optIn = true),
        )
    }

    @Test
    fun `locked with the setting on - HIGH runs only once confirmed`() {
        assertEquals(
            LockedActionDecision.Run(),
            decide(intent = "make_call", risk = IntentRiskLevel.HIGH, locked = true, optIn = true, confirmed = true),
        )
    }

    @Test
    fun `locked with the setting off - LOW runs, MEDIUM saves run with read-back, HIGH is refused`() {
        assertEquals(LockedActionDecision.Run(), decide(risk = IntentRiskLevel.LOW, locked = true, optIn = false))
        assertEquals(
            LockedActionDecision.Run(readBack = true),
            decide(intent = "save_important_date", risk = IntentRiskLevel.MEDIUM, locked = true, optIn = false),
        )
        assertEquals(
            LockedActionDecision.Refuse(LockedActionPolicy.UNLOCK_TO_DO),
            decide(intent = "send_sms", risk = IntentRiskLevel.HIGH, locked = true, optIn = false),
        )
    }

    @Test
    fun `a HIGH action with the setting off is refused even when confirmed`() {
        assertEquals(
            LockedActionDecision.Refuse(LockedActionPolicy.UNLOCK_TO_DO),
            decide(intent = "make_call", risk = IntentRiskLevel.HIGH, locked = true, optIn = false, confirmed = true),
        )
    }

    @Test
    fun `personal reads are allowed with the setting on and refused with it off, at any risk`() {
        for (intent in LockedActionPolicy.PERSONAL_READS) {
            assertEquals(LockedActionDecision.Run(), decide(intent, IntentRiskLevel.LOW, locked = true, optIn = true))
            assertEquals(
                LockedActionDecision.Refuse(LockedActionPolicy.UNLOCK_TO_HEAR),
                decide(intent, IntentRiskLevel.LOW, locked = true, optIn = false),
            )
        }
    }

    @Test
    fun `the personal-read class is the calendar, memories, lists and saved dates`() {
        assertEquals(
            setOf("read_calendar_events", "list_notes", "list_important_dates", "get_list_items", "search_memory"),
            LockedActionPolicy.PERSONAL_READS,
        )
        assertFalse("list_timers" in LockedActionPolicy.PERSONAL_READS)
    }

    @Test
    fun `the HIGH question names the person and asks for a yes`() {
        assertEquals("Call Mum? Say yes to call.", LockedActionPolicy.questionFor("make_call", mapOf("contact" to "Mum")))
        assertEquals("Call that person? Say yes to call.", LockedActionPolicy.questionFor("make_call", emptyMap()))
        assertTrue(LockedActionPolicy.questionFor("send_sms", mapOf("contact" to "Sam")).endsWith("Say yes to send it."))
    }

    @Test
    fun `only a plain yes confirms - silence, no and anything else do not`() {
        for (yes in listOf("yes", "Yes.", " yeah ", "yes please", "go ahead", "do it")) {
            assertTrue(LockedActionPolicy.isYes(yes), yes)
        }
        for (other in listOf("", "   ", "no", "no thanks", "sure", "please", "wait", "yes but not Mum")) {
            assertFalse(LockedActionPolicy.isYes(other), other)
        }
    }
}
