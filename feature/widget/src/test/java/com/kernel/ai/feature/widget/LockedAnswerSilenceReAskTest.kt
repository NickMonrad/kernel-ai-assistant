package com.kernel.ai.feature.widget

import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.voice.NO_SPEECH_WINDOW_EXHAUSTED
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2700: the lock-screen answer mic follows the app's standing silence rule. The first silence re-asks once
 * ("Sorry, I didn't catch that", the mic reopens) and keeps the hold live; a second silence cancels the hold with
 * "Okay, I won't do that." as before. Only a clear yes runs the action.
 */
class LockedAnswerSilenceReAskTest {

    @BeforeEach
    fun setUp() {
        LockedActionGate.install(locked = { true }, optIn = { true })
        LockedActionGate.beginTurn(null)
        LockedActionGate.cancelPending()
    }

    @AfterEach
    fun tearDown() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.beginTurn(null)
        LockedActionGate.cancelPending()
    }

    /** Holds a HIGH send_email in [conversation], as the locked question does. */
    private fun holdEmailIn(conversation: String) {
        LockedActionGate.beginTurn(conversation)
        LockedActionGate.check(SkillCall("send_email", mapOf("contact" to "Sam")))
        assertTrue(LockedActionGate.isHeldIn(conversation), "the HIGH action is held for a spoken yes")
    }

    @Test
    fun `the first silence re-asks and keeps the hold live`() {
        holdEmailIn("conv-a")

        assertTrue(
            lockedAnswerSilenceReAsk(
                lockedAnswer = true,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
                alreadyReAsked = false,
                handedOff = false,
            ),
            "the first silence re-asks",
        )
        // The re-ask reopens the mic; the overlay does not cancel, so the hold is still live.
        assertTrue(LockedActionGate.isHeldIn("conv-a"), "the hold stays live across the re-ask")
    }

    @Test
    fun `the second silence cancels the hold`() {
        holdEmailIn("conv-a")

        assertFalse(
            lockedAnswerSilenceReAsk(
                lockedAnswer = true,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
                alreadyReAsked = true,
                handedOff = false,
            ),
            "the second silence does not re-ask",
        )
        // The overlay cancels the hold on the second silence, as it does today.
        assertTrue(LockedActionGate.answerNotHeard(), "the second silence cancels the live hold")
        assertNull(LockedActionGate.liveHoldConversation(), "the hold is gone")
    }

    @Test
    fun `a genuine error never re-asks and cancels at once`() {
        assertFalse(
            lockedAnswerSilenceReAsk(
                lockedAnswer = true,
                category = null,
                alreadyReAsked = false,
                handedOff = false,
            ),
            "a non-silence error cancels at once",
        )
    }

    @Test
    fun `an unlocked overlay never re-asks as a locked answer`() {
        assertFalse(
            lockedAnswerSilenceReAsk(
                lockedAnswer = false,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
                alreadyReAsked = false,
                handedOff = false,
            ),
        )
    }

    @Test
    fun `a handed-off capture never re-asks`() {
        assertFalse(
            lockedAnswerSilenceReAsk(
                lockedAnswer = true,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
                alreadyReAsked = false,
                handedOff = true,
            ),
            "a handed-off capture must not restart the failing native recognizer",
        )
    }
}