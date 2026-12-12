package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** #2581 — the text match that picks the saved memory a "forget that …" phrase names. Nothing is deleted here. */
class ForgetMemoryMatcherTest {

    private val allergy = ForgetMemoryCandidate("a", "Nick is allergic to peanuts and tree nuts", isCore = true)
    private val tea = ForgetMemoryCandidate("t", "Nick prefers tea over coffee", isCore = true)
    private val dentist = ForgetMemoryCandidate("d", "Nick's dentist appointment is on Friday", isCore = false)

    @Test
    fun matchesTheMemoryThatSharesTheWords() {
        assertEquals(allergy, ForgetMemoryMatcher.best("I'm allergic to nuts", listOf(tea, allergy)))
    }

    @Test
    fun pluralsAndStopWordsDoNotBlockAMatch() {
        assertEquals(allergy, ForgetMemoryMatcher.best("that I'm allergic to nut", listOf(allergy)))
        assertEquals(dentist, ForgetMemoryMatcher.best("what I said about my dentist appointments", listOf(tea, dentist)))
    }

    @Test
    fun noMatchWhenTooFewWordsAreShared() {
        // one word of three is below the half-match bar
        assertNull(ForgetMemoryMatcher.best("my bank account number", listOf(allergy, tea)))
    }

    @Test
    fun emptyOrStopWordOnlyPhraseMatchesNothing() {
        assertNull(ForgetMemoryMatcher.best("", listOf(allergy)))
        assertNull(ForgetMemoryMatcher.best("the and of", listOf(allergy)))
    }

    @Test
    fun coreMemoryWinsATieOverEpisodic() {
        val core = ForgetMemoryCandidate("c", "Nick likes tea", isCore = true)
        val episodic = ForgetMemoryCandidate("e", "Nick mentioned tea today", isCore = false)
        assertEquals(core, ForgetMemoryMatcher.best("tea", listOf(episodic, core)))
    }
}
