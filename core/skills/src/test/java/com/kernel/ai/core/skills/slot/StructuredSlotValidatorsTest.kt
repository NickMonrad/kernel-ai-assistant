package com.kernel.ai.core.skills.slot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Unit tests for the structured slot validators added for #2414, through the registry the dispatch path uses. */
class StructuredSlotValidatorsTest {

    private val registry = SlotValidationRegistry()

    private fun assertAccepts(intent: String, slot: String, values: List<String>) {
        values.forEach { value ->
            assertTrue(registry.validate(intent, slot, value).isValid, "$intent.$slot should accept \"$value\"")
        }
    }

    private fun assertRejects(intent: String, slot: String, question: String, values: List<String>) {
        values.forEach { value ->
            val result = registry.validate(intent, slot, value)
            assertFalse(result.isValid, "$intent.$slot should reject \"$value\"")
            assertEquals("Sorry, I didn't catch that. $question", result.errorMessage)
        }
    }

    // ── contact (make_call, send_sms, send_email) ───────────────────────────

    @Test
    fun `contact accepts names of up to six words, including unknown ones`() {
        listOf("make_call", "send_sms", "send_email").forEach { intent ->
            assertAccepts(
                intent,
                "contact",
                listOf("Nick", "Mum", "Aroha Smith", "Dr Patel", "Jo-Anne O'Neil", "Mary Anne van der Berg"),
            )
        }
    }

    @Test
    fun `contact accepts phone numbers, including emergency numbers`() {
        assertAccepts("make_call", "contact", listOf("111", "111?", "0800 838 383", "021 555 1234", "+64 21 555 1234", "(09) 555-1234"))
        assertAccepts("send_sms", "contact", listOf("021 555 1234", "+64 21 555 1234"))
    }

    @Test
    fun `contact strips a trailing question mark from a spoken name`() {
        assertEquals("Mum", registry.validate("make_call", "contact", "Mum?").correctedValue)
        // Only a contact loses its closing punctuation (#2965): an app name keeps it.
        assertNull(registry.validate("open_app", "app_name", "Spotify?").correctedValue)
        assertNull(registry.validate("make_call", "contact", "Mum").correctedValue)
    }

    @Test
    fun `contact rejects blank, questions, requests and sentences`() {
        assertRejects("make_call", "contact", "Who would you like to call?", listOf("", "   ", "?", "Tell me a joke", "can you call them?"))
        assertRejects("send_sms", "contact", "Who do you want to send a message to?", listOf("Sorry", "hello", "I don’t know who to text today"))
        assertRejects("send_email", "contact", "Who would you like to email?", listOf("Tell me a joke", "What's the weather like in Wellington tomorrow"))
        assertRejects("make_call", "contact", "Who would you like to call?", listOf("Mary Anne van der Berg Smith Jones Brown"))
    }

    @Test
    fun `a courtesy word only fails as the whole reply`() {
        assertRejects("make_call", "contact", "Who would you like to call?", listOf("Yes.", "Thank you", "Nope!"))
        assertAccepts("make_call", "contact", listOf("Yes Mum", "Sorry Bay", "Hello Fresh"))
    }

    // ── list_name (add_to_list, create_list) ───────────────────────────────

    @Test
    fun `list name accepts ordinary list names, including ones with courtesy words`() {
        assertAccepts("add_to_list", "list_name", listOf("shopping", "shopping list", "Bunnings list", "to-do", "weekend packing list"))
        assertAccepts("create_list", "list_name", listOf("Packing", "thank you cards", "Books to read"))
    }

    @Test
    fun `list name rejects non-answers`() {
        assertRejects("add_to_list", "list_name", "Which list should I add it to?", listOf("", "Tell me a joke", "do you have a list?", "42"))
        assertRejects("create_list", "list_name", "What would you like to call the list?", listOf("Tell me a joke", "yes", "not sure what the list should be called right now at all"))
    }

    // ── app_name (open_app) ────────────────────────────────────────────────

    @Test
    fun `app name accepts app names and rejects non-answers`() {
        assertAccepts("open_app", "app_name", listOf("Spotify", "Google Maps", "camera", "Hello Fresh", "Bank of New Zealand app"))
        assertRejects("open_app", "app_name", "Which app would you like to open?", listOf("", "Tell me a joke", "could you open it?", "...?"))
    }

    // ── destination (navigate_to) ──────────────────────────────────────────

    @Test
    fun `destination accepts places and addresses and rejects non-answers`() {
        assertAccepts("navigate_to", "destination", listOf("Ponsonby", "Hello Kitty cafe", "Auckland Airport", "42 Example Road, Mount Eden, Auckland"))
        assertRejects("navigate_to", "destination", "Where would you like to go?", listOf("", "Tell me a joke", "do you know where I am?"))
    }

    // ── the question is the contract's, and a placeholder is filled in the message ──

    @Test
    fun `a rejected reply asks the contract question with the apology`() {
        assertRejects("make_call", "contact", "Who would you like to call?", listOf("Tell me a joke"))
        assertRejects("add_to_list", "list_name", "Which list should I add it to?", listOf("Tell me a joke"))
    }

    @Test
    fun `validateParams fills the question placeholders from the params`() {
        val result = registry.validateParams(
            "create_calendar_event",
            mapOf("title" to "Dentist", "date" to "Tell me a joke"),
        )
        assertEquals("Sorry, I didn't catch that. What day is Dentist for?", result?.errorMessage)
    }

    @Test
    fun `validateParams passes a valid direct command, including a phone number`() {
        assertNull(registry.validateParams("make_call", mapOf("contact" to "111")))
        assertNull(registry.validateParams("make_call", mapOf("contact" to "+64 21 555 1234")))
        assertNull(registry.validateParams("send_sms", mapOf("contact" to "021 555 1234", "message" to "hi")))
    }
}
