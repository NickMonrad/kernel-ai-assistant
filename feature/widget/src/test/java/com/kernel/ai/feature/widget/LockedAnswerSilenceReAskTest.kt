package com.kernel.ai.feature.widget

import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.voice.CAPTURE_DEADLINE_CATEGORY
import com.kernel.ai.core.voice.NO_SPEECH_WINDOW_EXHAUSTED
import com.kernel.ai.core.voice.NATIVE_STALLED
import com.kernel.ai.core.voice.SILENCE_MESSAGE_NATIVE_BLANK_RESULT
import com.kernel.ai.core.voice.SILENCE_MESSAGE_NATIVE_NO_MATCH
import com.kernel.ai.core.voice.SILENCE_MESSAGE_NATIVE_SPEECH_TIMEOUT
import com.kernel.ai.core.voice.SILENCE_MESSAGE_NO_SPEECH
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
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

    private fun error(message: String, category: String? = null) =
        VoiceInputEvent.Error(mode = VoiceCaptureMode.AlertCommand, message = message, category = category)

    /**
     * The no-speech category plus every silence message the controllers emit (#2712: Sherpa's, the native
     * timeout, the native no-match, the native blank result) and a blank final. Built from the shared
     * constants, so a reworded message fails here rather than silently losing the re-ask.
     */
    private val silenceEvents = listOf(
        error("No speech heard. Try again.", NO_SPEECH_WINDOW_EXHAUSTED),
        error(SILENCE_MESSAGE_NO_SPEECH),
        error(SILENCE_MESSAGE_NATIVE_SPEECH_TIMEOUT),
        error(SILENCE_MESSAGE_NATIVE_NO_MATCH),
        error(SILENCE_MESSAGE_NATIVE_BLANK_RESULT),
        VoiceInputEvent.Transcript(mode = VoiceCaptureMode.AlertCommand, text = "   "),
    )

    private fun reAsk(
        event: VoiceInputEvent,
        alreadyReAsked: Boolean = false,
        remainingHoldMs: Long = LockedActionGate.PENDING_MS,
    ) = lockedAnswerSilenceReAsk(
        lockedAnswer = true,
        event = event,
        alreadyReAsked = alreadyReAsked,
        handedOff = false,
        remainingHoldMs = remainingHoldMs,
    )

    @Test
    fun `the first silence re-asks and keeps the hold answerable`() {
        holdEmailIn("conv-a")

        assertTrue(reAsk(silenceEvents.first()), "the first silence re-asks")
        // The re-ask leaves the hold live: a clear yes in the same conversation still runs the action.
        assertNotNull(
            LockedActionGate.takeConfirmed("yes", "conv-a", LockedActionGate.askedHoldId()),
            "a clear yes still runs after the re-ask",
        )
    }

    @Test
    fun `the second silence cancels the hold`() {
        holdEmailIn("conv-a")

        assertFalse(reAsk(silenceEvents.first(), alreadyReAsked = true), "the second silence does not re-ask")
        // The overlay cancels the hold on the second silence, as it does today.
        assertTrue(LockedActionGate.answerNotHeard(), "the second silence cancels the live hold")
        assertNull(LockedActionGate.liveHoldConversation(), "the hold is gone")
    }

    @Test
    fun `every silence type re-asks once`() {
        holdEmailIn("conv-a")

        for (event in silenceEvents) {
            assertTrue(reAsk(event), "silence re-asks: ${event::class.simpleName}")
        }
    }

    @Test
    fun `a genuine error never re-asks and cancels the hold`() {
        holdEmailIn("conv-a")

        assertFalse(
            reAsk(error("Android speech recognition stopped responding before it returned a result.", NATIVE_STALLED)),
            "a stall is a real failure",
        )
        assertFalse(
            reAsk(error("Voice input took too long. Try again.", CAPTURE_DEADLINE_CATEGORY)),
            "the capture deadline is a real failure",
        )
        assertFalse(
            reAsk(error("Android speech recognition hit a service error.")),
            "a recogniser failure that is not silence is a real failure",
        )
        assertTrue(LockedActionGate.answerNotHeard(), "a genuine error cancels the live hold")
    }

    @Test
    fun `too little hold time left means no re-ask`() {
        holdEmailIn("conv-a")

        assertFalse(
            reAsk(silenceEvents.first(), remainingHoldMs = LOCKED_ANSWER_REASK_MIN_HOLD_MS - 1),
            "a re-ask the hold cannot outlast is not offered",
        )
        assertTrue(
            reAsk(silenceEvents.first(), remainingHoldMs = LOCKED_ANSWER_REASK_MIN_HOLD_MS),
            "exactly the budget still re-asks",
        )
    }

    @Test
    fun `a handed-off capture never re-asks`() {
        assertFalse(
            lockedAnswerSilenceReAsk(
                lockedAnswer = true,
                event = silenceEvents.first(),
                alreadyReAsked = false,
                handedOff = true,
                remainingHoldMs = LockedActionGate.PENDING_MS,
            ),
            "a handed-off capture must not restart the failing native recognizer",
        )
    }

    @Test
    fun `an unlocked overlay never re-asks as a locked answer`() {
        assertFalse(
            lockedAnswerSilenceReAsk(
                lockedAnswer = false,
                event = silenceEvents.first(),
                alreadyReAsked = false,
                handedOff = false,
                remainingHoldMs = LockedActionGate.PENDING_MS,
            ),
        )
    }
}