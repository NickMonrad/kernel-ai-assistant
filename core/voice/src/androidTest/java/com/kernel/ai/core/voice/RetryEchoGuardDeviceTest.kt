package com.kernel.ai.core.voice

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the echo guard on a device, so its regexes (the token pattern, the "X or Y?" option pattern) are checked by
 * Android's ICU engine and not only the JVM's (#1968, #2508). The cases mirror RetryEchoGuardTest.
 */
@RunWith(AndroidJUnit4::class)
class RetryEchoGuardDeviceTest {
    private val timeOfDayPrompt = "Sorry, I didn't catch that. Morning or evening?"
    private val middayPrompt = "Sorry, I didn't catch that. Midday or midnight?"
    private val timePrompt = "Sorry, I didn't catch that. What time should I remind you to stretch?"

    @Test
    fun apologyAndReadBackAreEchoes() {
        assertTrue(isRetryPromptEcho("Sorry", timePrompt))
        assertTrue(isRetryPromptEcho("Sorry, I didn't catch that", timePrompt))
        assertTrue(isRetryPromptEcho("Sorry, I didn't catch that. Morning or evening?", timeOfDayPrompt))
        assertTrue(isRetryPromptEcho("Sorry, I didn't catch that. Midday or midnight?", middayPrompt))
    }

    @Test
    fun optionAnswersAreKept() {
        assertFalse(isRetryPromptEcho("evening", timeOfDayPrompt))
        assertFalse(isRetryPromptEcho("sorry, evening", timeOfDayPrompt))
        assertFalse(isRetryPromptEcho("midday", middayPrompt))
        assertFalse(isRetryPromptEcho("sorry, 3 pm", timePrompt))
    }

    @Test
    fun freeTextIsKept() {
        assertFalse(isRetryPromptEcho("I like tea", "What would you like me to remember?"))
        assertFalse(isRetryPromptEcho("that I like coffee", "What would you like me to remember?"))
        assertFalse(isRetryPromptEcho("would you like to come to dinner", "What would you like to say to Sarah?"))
        assertFalse(isRetryPromptEcho("the shopping list", "What would you like to call the list?"))
        assertFalse(isRetryPromptEcho("to-do list", "Which list should I add it to?"))
        assertFalse(isRetryPromptEcho("Sam's birthday is March fifth", "What date is Sam's birthday?"))
    }
}
