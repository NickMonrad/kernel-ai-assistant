package com.kernel.ai.core.skills.intent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** #2673: the pure rule. Every risk level in every lock and opt-in state, the personal reads, and the yes words. */
class LockedActionPolicyTest {

    private fun decide(
        intent: String? = "x",
        risk: IntentRiskLevel,
        locked: Boolean,
        optIn: Boolean,
        confirmed: Boolean = false,
    ) = LockedActionPolicy.decide(intent, risk, locked, optIn, confirmed)

    @Test
    fun `unlocked everything runs whatever the setting`() {
        for (risk in IntentRiskLevel.entries) for (optIn in listOf(false, true)) {
            assertEquals(LockedActionDecision.Run, decide(risk = risk, locked = false, optIn = optIn))
        }
        assertEquals(LockedActionDecision.Run, decide("list_important_dates", IntentRiskLevel.LOW, false, false))
    }

    @Test
    fun `locked with the setting on - LOW and MEDIUM run, HIGH asks by voice unless confirmed`() {
        assertEquals(LockedActionDecision.Run, decide(risk = IntentRiskLevel.LOW, locked = true, optIn = true))
        assertEquals(LockedActionDecision.Run, decide(risk = IntentRiskLevel.MEDIUM, locked = true, optIn = true))
        assertEquals(LockedActionDecision.AskByVoice, decide(risk = IntentRiskLevel.HIGH, locked = true, optIn = true))
        assertEquals(
            LockedActionDecision.Run,
            decide(risk = IntentRiskLevel.HIGH, locked = true, optIn = true, confirmed = true),
        )
    }

    @Test
    fun `locked with the setting off - LOW and MEDIUM run, HIGH is refused even when confirmed`() {
        assertEquals(LockedActionDecision.Run, decide(risk = IntentRiskLevel.LOW, locked = true, optIn = false))
        assertEquals(LockedActionDecision.Run, decide(risk = IntentRiskLevel.MEDIUM, locked = true, optIn = false))
        assertEquals(
            LockedActionDecision.Refuse(LockedActionPolicy.UNLOCK_TO_DO),
            decide(risk = IntentRiskLevel.HIGH, locked = true, optIn = false),
        )
        assertEquals(
            LockedActionDecision.Refuse(LockedActionPolicy.UNLOCK_TO_DO),
            decide(risk = IntentRiskLevel.HIGH, locked = true, optIn = false, confirmed = true),
        )
    }

    @Test
    fun `personal reads need the setting at any risk, and are refused with it off`() {
        for (intent in LockedActionPolicy.PERSONAL_READS) {
            for (risk in IntentRiskLevel.entries) {
                assertEquals(LockedActionDecision.Run, decide(intent, risk, locked = true, optIn = true), "$intent $risk on")
                assertEquals(
                    LockedActionDecision.Refuse(LockedActionPolicy.UNLOCK_TO_HEAR),
                    decide(intent, risk, locked = true, optIn = false),
                    "$intent $risk off",
                )
            }
        }
    }

    @Test
    fun `the personal-read class is the calendar, notes, lists, memories and saved dates`() {
        assertEquals(
            setOf("read_calendar_events", "list_notes", "get_list_items", "list_important_dates", "search_memory", "forget_memory"),
            LockedActionPolicy.PERSONAL_READS,
        )
        assertFalse("list_timers" in LockedActionPolicy.PERSONAL_READS)
        // #2658: as the timers. The names of the alarms are left out (ClockAnswersTest).
        assertFalse("list_alarms" in LockedActionPolicy.PERSONAL_READS)
    }

    @Test
    fun `personal context is allowed unless locked with the setting off`() {
        assertTrue(LockedActionPolicy.personalReadsAllowed(locked = false, optIn = false))
        assertTrue(LockedActionPolicy.personalReadsAllowed(locked = false, optIn = true))
        assertTrue(LockedActionPolicy.personalReadsAllowed(locked = true, optIn = true))
        assertFalse(LockedActionPolicy.personalReadsAllowed(locked = true, optIn = false))
    }

    @Test
    fun `the HIGH question names the person and asks for a yes`() {
        assertEquals(
            "Call Mum? Say yes to call.",
            LockedActionPolicy.questionFor("make_call", mapOf("contact" to "Mum")),
        )
        assertEquals("Call that person? Say yes to call.", LockedActionPolicy.questionFor("make_call", emptyMap()))
        assertEquals("Forget that? Say yes to forget it.", LockedActionPolicy.questionFor("confirm_forget_memory", emptyMap()))
        assertEquals("Bring back what I just forgot? Say yes to bring it back.", LockedActionPolicy.questionFor("undo_forget", emptyMap()))
    }

    @ParameterizedTest
    @ValueSource(strings = ["yes", "Yes.", "yeah", "yep", "yup", "yes please", "go ahead", "do it", "confirm", "  YES! "])
    fun `a yes word confirms`(text: String) {
        assertTrue(LockedActionPolicy.isYes(text), text)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "no", "sure", "please", "not yet", "yes but wait", "yes to the other one", "maybe"])
    fun `silence, no and anything else do not confirm`(text: String) {
        assertFalse(LockedActionPolicy.isYes(text), text)
    }
}
