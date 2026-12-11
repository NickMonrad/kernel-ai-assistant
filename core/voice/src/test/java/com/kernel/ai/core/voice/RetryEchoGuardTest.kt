package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class RetryEchoGuardTest {
    private val timeOfDayPrompt = "Sorry, I didn't catch that. Morning or evening?"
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

    @Test
    fun `a blank transcript is not an echo`() {
        assertFalse(isRetryPromptEcho("   ", timePrompt))
    }

    @Test
    fun `curly apostrophes match the prompt`() {
        assertTrue(isRetryPromptEcho("didn’t catch that", timeOfDayPrompt))
    }

    @Test
    fun `an overlap of exactly sixty percent is an echo and forty percent is kept`() {
        // "sorry catch that" is 3 of 5 tokens in the prompt (0.6): an echo.
        assertTrue(isRetryPromptEcho("sorry catch that alpha beta", timePrompt))
        // "sorry catch" is 2 of 5 tokens (0.4): kept.
        assertFalse(isRetryPromptEcho("sorry catch alpha beta gamma", timePrompt))
    }

    @ParameterizedTest
    @ValueSource(strings = ["evening", "morning", "3 pm", "sorry, evening", "nine", "Monday"])
    fun `a slot answer word is kept even beside the apology`(transcript: String) {
        assertFalse(isRetryPromptEcho(transcript, timeOfDayPrompt))
    }

    @Test
    fun `the speaker bleeding the whole question back is an echo`() {
        assertTrue(isRetryPromptEcho("Sorry, I didn't catch that. Morning or evening?", timeOfDayPrompt))
    }

    @Test
    fun `a bare apology is an echo`() {
        assertTrue(isRetryPromptEcho("Sorry", timeOfDayPrompt))
    }
}
