package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class RetryEchoGuardTest {
    private val apology = "Sorry, I didn't catch that. "
    private val timeOfDayPrompt = "Sorry, I didn't catch that. Morning or evening?"
    private val middayPrompt = "Sorry, I didn't catch that. Midday or midnight?"
    private val timePrompt = "Sorry, I didn't catch that. What time should I remind you to stretch?"
    private val amPmPrompt = "Sorry, I didn't catch that. What time — 3am or 3pm?"

    @ParameterizedTest
    @ValueSource(strings = ["Sorry", "Sorry, I didn't catch that", "didn't catch that", "Sorry, I didn't catch that."])
    fun `words from the prompt just spoken count as an echo`(transcript: String) {
        assertTrue(isRetryPromptEcho(transcript, timePrompt))
    }

    @ParameterizedTest
    @ValueSource(strings = ["sorry, 3 pm", "3 pm", "the evening", "Okay thank you"])
    fun `a real answer is kept`(transcript: String) {
        assertFalse(isRetryPromptEcho(transcript, timeOfDayPrompt))
    }

    @ParameterizedTest
    @ValueSource(strings = ["evening", "morning", "3 pm", "sorry, evening", "nine", "Monday"])
    fun `a slot answer word is kept even beside the apology`(transcript: String) {
        assertFalse(isRetryPromptEcho(transcript, timeOfDayPrompt))
    }

    @ParameterizedTest
    @ValueSource(strings = ["midday", "midnight", "sorry, midday", "Midday"])
    fun `an option word of an or question is an answer (#2508)`(transcript: String) {
        assertFalse(isRetryPromptEcho(transcript, middayPrompt))
    }

    @ParameterizedTest
    @ValueSource(strings = ["3pm", "3am", "3 pm", "sorry, 3pm"])
    fun `a digit token is never an echo, so 3am and 3pm are kept (#2508)`(transcript: String) {
        assertFalse(isRetryPromptEcho(transcript, amPmPrompt))
    }

    @Test
    fun `the full am-pm question read back is an echo`() {
        assertTrue(isRetryPromptEcho("Sorry, I didn't catch that. What time — 3am or 3pm?", amPmPrompt))
    }

    @Test
    fun `option words come from any or question, not a fixed list`() {
        val prompt = "Sorry, I didn't catch that. Tea or coffee?"
        assertFalse(isRetryPromptEcho("coffee", prompt))
        assertFalse(isRetryPromptEcho("sorry, tea", prompt))
    }

    @Test
    fun `the speaker bleeding the whole question back is an echo`() {
        assertTrue(isRetryPromptEcho("Sorry, I didn't catch that. Morning or evening?", timeOfDayPrompt))
        assertTrue(isRetryPromptEcho("Sorry, I didn't catch that. Midday or midnight?", middayPrompt))
    }

    @Test
    fun `a bare apology is an echo`() {
        assertTrue(isRetryPromptEcho("Sorry", timeOfDayPrompt))
    }

    @ParameterizedTest
    @CsvSource(
        "I like tea, What would you like me to remember?",
        "that I like coffee, What would you like me to remember?",
        "would you like to come to dinner, What would you like to say to Sarah?",
        "the shopping list, What would you like to call the list?",
        "to-do list, Which list should I add it to?",
        "Sam's birthday is March fifth, What date is Sam's birthday?",
    )
    fun `free text sharing scattered words with the re-ask is kept (#2508)`(transcript: String, question: String) {
        assertFalse(isRetryPromptEcho(transcript, "Sorry, I didn't catch that. $question"))
    }

    @ParameterizedTest
    @CsvSource(
        "What would you like me to remember?",
        "What would you like to say to Sarah?",
        "What would you like to call the list?",
        "Which list should I add it to?",
        "What date is Sam's birthday?",
    )
    fun `the apology alone and the full question read back are echoes for free-text prompts (#2508)`(question: String) {
        val prompt = apology + question
        assertTrue(isRetryPromptEcho("Sorry", prompt))
        assertTrue(isRetryPromptEcho("Sorry, I didn't catch that", prompt))
        assertTrue(isRetryPromptEcho(question, prompt))
    }

    @Test
    fun `dictated message text is kept by the view models, not the matcher (#2508)`() {
        // "would you like to come over" shares a 4-word run with the question, so the matcher alone says echo.
        // Message-body slots are exempt (slotSkipsEchoGuard), which is what keeps it.
        assertTrue(isRetryPromptEcho("would you like to come over", "Sorry, I didn't catch that. What would you like to say to Sarah?"))
        assertTrue(slotSkipsEchoGuard("message"))
    }

    @Test
    fun `message-body slots skip the echo guard, the others keep it`() {
        assertTrue(slotSkipsEchoGuard("message"))
        assertTrue(slotSkipsEchoGuard("body"))
        assertFalse(slotSkipsEchoGuard("time"))
        assertFalse(slotSkipsEchoGuard("subject"))
    }

    @Test
    fun `a blank transcript is not an echo`() {
        assertFalse(isRetryPromptEcho("   ", timePrompt))
    }

    @Test
    fun `curly apostrophes match the prompt`() {
        assertTrue(isRetryPromptEcho("didn’t catch that", timeOfDayPrompt))
    }

    @Test
    fun `a contiguous run of exactly sixty percent is an echo and forty percent is kept`() {
        assertTrue(isRetryPromptEcho("sorry i didn't alpha beta", timePrompt))
        assertFalse(isRetryPromptEcho("sorry i alpha beta gamma", timePrompt))
    }

    @ParameterizedTest
    @CsvSource(
        "sorry i didn't catch alpha, true",
        "sorry i alpha catch that, false",
    )
    fun `the run must be back to back in the prompt`(transcript: String, expected: Boolean) {
        assertTrue(isRetryPromptEcho(transcript, timePrompt) == expected)
    }
}
