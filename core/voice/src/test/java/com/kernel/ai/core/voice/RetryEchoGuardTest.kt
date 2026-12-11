package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class RetryEchoGuardTest {
    private val timeOfDayPrompt = "Sorry, I didn't catch that. Morning or evening?"
    private val middayPrompt = "Sorry, I didn't catch that. Midday or midnight?"
    private val timePrompt = "Sorry, I didn't catch that. What time should I remind you to stretch?"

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
    @ValueSource(strings = ["I like tea", "that I like coffee"])
    fun `free text sharing one word with the remember question is kept`(transcript: String) {
        assertFalse(isRetryPromptEcho(transcript, "What would you like me to remember?"))
    }

    @Test
    fun `free text with scattered prompt words is kept`() {
        assertFalse(
            isRetryPromptEcho(
                "would you like to come to dinner",
                "What would you like to say to Sarah?",
            ),
        )
    }

    @Test
    fun `a short free-text answer that shares one word is kept`() {
        assertFalse(isRetryPromptEcho("the shopping list", "What would you like to call the list?"))
        assertFalse(isRetryPromptEcho("to-do list", "Which list should I add it to?"))
    }

    @Test
    fun `a date answer that shares words with the prompt is kept`() {
        assertFalse(isRetryPromptEcho("Sam's birthday is March fifth", "What date is Sam's birthday?"))
    }

    @Test
    fun `a blank transcript is not an echo`() {
        assertFalse(isRetryPromptEcho("   ", timePrompt))
    }

    @Test
    fun `curly apostrophes match the prompt`() {
        assertTrue(isRetryPromptEcho("didn\u2019t catch that", timeOfDayPrompt))
    }

    @Test
    fun `a contiguous run of exactly sixty percent is an echo and forty percent is kept`() {
        // "sorry i didn't" is a 3-token run of the prompt: 3 of 5 tokens (0.6): an echo.
        assertTrue(isRetryPromptEcho("sorry i didn't alpha beta", timePrompt))
        // "sorry i" is a 2-token run: 2 of 5 tokens (0.4): kept.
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
