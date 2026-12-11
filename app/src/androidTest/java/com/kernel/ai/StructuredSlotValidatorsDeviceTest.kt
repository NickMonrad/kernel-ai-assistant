package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2414 on device: the structured slot validators run their regexes on the Android ICU engine, not the JVM (#1968).
 * A courtesy-word or request prefix, a phone-number separator class and a macron place must behave the same here.
 */
@RunWith(AndroidJUnit4::class)
class StructuredSlotValidatorsDeviceTest {

    private val registry = SlotValidationRegistry()

    private fun assertAccepts(intent: String, slot: String, value: String) {
        assertTrue("$intent.$slot should accept \"$value\"", registry.validate(intent, slot, value).isValid)
    }

    private fun assertRejects(intent: String, slot: String, value: String) {
        assertFalse("$intent.$slot should reject \"$value\"", registry.validate(intent, slot, value).isValid)
    }

    @Test
    fun courtesyWordsAreNamesWhenTheyAreNotTheWholeReply() {
        assertAccepts("open_app", "app_name", "Hello Fresh")
        assertAccepts("make_call", "contact", "Yes Mum")
        assertAccepts("make_call", "contact", "Sorry Bay")
    }

    @Test
    fun aCourtesyWordAloneIsNotAnAnswer() {
        assertRejects("make_call", "contact", "Sorry")
        assertRejects("make_call", "contact", "Thank you.")
    }

    @Test
    fun requestOpenersAreRejected() {
        assertRejects("make_call", "contact", "Tell me a joke")
        assertRejects("send_sms", "contact", "I don’t know who to text")
    }

    @Test
    fun phoneNumbersIncludingEmergencyNumbersAreAnswers() {
        assertAccepts("make_call", "contact", "111")
        assertAccepts("make_call", "contact", "+64 21 555 1234")
        assertAccepts("send_sms", "contact", "021 555 1234")
    }

    @Test
    fun macronPlacesAreNames() {
        assertAccepts("navigate_to", "destination", "Whakatāne")
        assertAccepts("navigate_to", "destination", "Taupō airport")
    }

    @Test
    fun spokenTrailingQuestionMarkIsStripped() {
        assertEquals("Spotify", registry.validate("open_app", "app_name", "Spotify?").correctedValue)
        assertNull(registry.validate("open_app", "app_name", "Spotify").correctedValue)
    }

    @Test
    fun calendarDateWithATimeIsReadByTheHandlersParser() {
        assertAccepts("create_calendar_event", "date", "Sunday at 3:00 p.m.")
        assertRejects("create_calendar_event", "date", "I sat down")
    }
}
