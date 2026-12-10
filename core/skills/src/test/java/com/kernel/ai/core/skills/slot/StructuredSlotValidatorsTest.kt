package com.kernel.ai.core.skills.slot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
    fun `contact accepts names, including unknown ones`() {
        listOf("make_call", "send_sms", "send_email").forEach { intent ->
            assertAccepts(intent, "contact", listOf("Nick", "Mum", "Aroha Smith", "Dr Patel", "Jo-Anne O'Neil", "Someone New"))
        }
    }

    @Test
    fun `contact rejects blank, questions, requests and sentences`() {
        assertRejects("make_call", "contact", "Who would you like to call?", listOf("", "   ", "?", "123", "Tell me a joke", "can you call them?", "no thanks I mean yes"))
        assertRejects("send_sms", "contact", "Who do you want to send a message to?", listOf("Sorry", "hello there", "I don't know who to text today"))
        assertRejects("send_email", "contact", "Who would you like to email?", listOf("Tell me a joke", "What's the weather like in Wellington tomorrow"))
    }

    // ── date (create_calendar_event, save_important_date) ──────────────────

    @Test
    fun `date accepts weekdays, relative days, months, numbers and occasions`() {
        assertAccepts("create_calendar_event", "date", listOf("Sunday at 3:00 p.m.", "next friday", "tomorrow", "this monday", "15 May", "2026-12-25", "16/4/2026", "the 3rd", "this weekend", "Christmas Day"))
        assertAccepts("save_important_date", "date", listOf("20 April", "March 3", "Valentine's Day", "1 June 2027"))
    }

    @Test
    fun `date rejects replies that name no day`() {
        assertRejects("create_calendar_event", "date", "What day is {title} for?", listOf("Tell me a joke", "banana", "sometime maybe", "whatever"))
        assertRejects("save_important_date", "date", "What date is {label}?", listOf("Tell me a joke", "nope"))
    }

    // ── list_name (add_to_list, create_list) ───────────────────────────────

    @Test
    fun `list name accepts ordinary list names`() {
        assertAccepts("add_to_list", "list_name", listOf("shopping", "shopping list", "Bunnings list", "to-do", "weekend packing list"))
        assertAccepts("create_list", "list_name", listOf("Packing", "Birthday ideas", "Books to read"))
    }

    @Test
    fun `list name rejects non-answers`() {
        assertRejects("add_to_list", "list_name", "Which list should I add it to?", listOf("", "Tell me a joke", "do you have a list?", "42"))
        assertRejects("create_list", "list_name", "What would you like to call the list?", listOf("Tell me a joke", "yes", "not sure what the list should be called right now at all"))
    }

    // ── app_name (open_app) ────────────────────────────────────────────────

    @Test
    fun `app name accepts app names and rejects non-answers`() {
        assertAccepts("open_app", "app_name", listOf("Spotify", "Google Maps", "camera", "Bank of New Zealand app"))
        assertRejects("open_app", "app_name", "Which app would you like to open?", listOf("", "Tell me a joke", "could you open it?", "...?"))
    }

    // ── destination (navigate_to) ──────────────────────────────────────────

    @Test
    fun `destination accepts places and addresses and rejects non-answers`() {
        assertAccepts("navigate_to", "destination", listOf("Ponsonby", "Auckland Airport", "42 Example Road, Mount Eden, Auckland"))
        assertRejects("navigate_to", "destination", "Where would you like to go?", listOf("", "Tell me a joke", "do you know where I am?"))
    }
}
