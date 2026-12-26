package com.kernel.ai.feature.chat

import com.kernel.ai.core.voice.VoiceCaptureMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2167: the chat mic's capture mode decides whether the timer-mishear rules may rewrite the reply. */
class ChatCaptureModeTest {

    @Test
    fun `a pending duration slot is a Command so the timer rules run`() {
        assertEquals(VoiceCaptureMode.Command, chatCaptureModeFor("duration_seconds", placeDidYouMeanPending = false))
    }

    @Test
    fun `a pending time slot is a Command so the timer rules run`() {
        assertEquals(VoiceCaptureMode.Command, chatCaptureModeFor("time", placeDidYouMeanPending = false))
    }

    @Test
    fun `a pending time-of-day or plain duration slot is a Command`() {
        assertEquals(VoiceCaptureMode.Command, chatCaptureModeFor("time_of_day", placeDidYouMeanPending = false))
        assertEquals(VoiceCaptureMode.Command, chatCaptureModeFor("duration", placeDidYouMeanPending = false))
    }

    @Test
    fun `a pending free-text slot is a SlotReply and the timer rules do not run`() {
        for (slot in listOf("body", "content", "title", "subject", "item")) {
            val mode = chatCaptureModeFor(slot, placeDidYouMeanPending = false)
            assertEquals(VoiceCaptureMode.SlotReply, mode, slot)
            assertFalse(mode.allowsTimerMishearRules, slot)
        }
    }

    @Test
    fun `a pending did-you-mean is a Command`() {
        assertEquals(VoiceCaptureMode.Command, chatCaptureModeFor(null, placeDidYouMeanPending = true))
    }

    @Test
    fun `a plain chat mic press is a Dictation and keeps the timer rules`() {
        val mode = chatCaptureModeFor(null, placeDidYouMeanPending = false)
        assertEquals(VoiceCaptureMode.Dictation, mode)
        assertTrue(mode.allowsTimerMishearRules)
    }

    // #2877: every slot question of the contracts, split by whether the answer is saved or sent as the user's own words.
    @Test
    fun `#2877 free text is what is saved or sent in the user's own words, every other slot stays a short answer`() {
        val registry = com.kernel.ai.core.skills.intent.IntentContractRegistry()
        val freeText = registry.knownIntentNames.flatMap { intent ->
            val contract = registry.get(intent)!!
            (contract.requiredSlots + contract.optionalSlots).keys
                .filter { isFreeTextAnswer(contract.intentName, it) }
                .map { "${contract.intentName}.$it" }
        }.toSet()
        assertEquals(
            setOf(
                "send_sms.message", "send_email.subject", "send_email.body",
                "create_calendar_event.title", "add_reminder.item", "save_important_date.label",
                "set_timer.label", "add_to_list.item", "save_memory.content", "create_note.content",
            ),
            freeText,
        )
        for (slot in listOf("contact", "contact_choice", "list_name", "time", "duration", "date", "location", null)) {
            assertFalse(isFreeTextAnswer("send_sms", slot), "$slot")
        }
    }

    @Test
    fun `#2865 each spoken yes or no confirm kind is a short answer`() {
        assertTrue(chatCaptureShortAnswerFor(null, placeDidYouMeanPending = true, confirmationPending = false, lockedHoldIn = false), "place")
        assertTrue(chatCaptureShortAnswerFor(null, placeDidYouMeanPending = false, confirmationPending = true, lockedHoldIn = false), "forget, recovery or classifier")
        assertTrue(chatCaptureShortAnswerFor(null, placeDidYouMeanPending = false, confirmationPending = false, lockedHoldIn = true), "locked hold")
    }

    @Test
    fun `#2865 a pending slot is never a short answer, even with a confirm pending`() {
        assertFalse(chatCaptureShortAnswerFor("body", placeDidYouMeanPending = true, confirmationPending = true, lockedHoldIn = true))
        assertFalse(chatCaptureShortAnswerFor("time", placeDidYouMeanPending = true, confirmationPending = false, lockedHoldIn = false))
    }

    @Test
    fun `#2865 an ordinary command or dictation is not a short answer`() {
        assertFalse(chatCaptureShortAnswerFor(null, placeDidYouMeanPending = false, confirmationPending = false, lockedHoldIn = false))
    }
}
