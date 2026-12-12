package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2581 — the text match that picks the saved memories a "forget that …" phrase names. Nothing is deleted here. */
class ForgetMemoryMatcherTest {

    private val allergy = ForgetMemoryCandidate("a", "Nick is allergic to peanuts and tree nuts", isCore = true)
    private val tea = ForgetMemoryCandidate("t", "Nick prefers tea over coffee", isCore = true)
    private val dentist = ForgetMemoryCandidate("d", "Nick's dentist appointment is on Friday", isCore = false)

    @Test
    fun matchesTheMemoryThatSharesTheWords() {
        assertEquals(listOf(allergy), ForgetMemoryMatcher.matches("I'm allergic to nuts", listOf(tea, allergy)))
    }

    @Test
    fun pluralsAndPossessivesDoNotBlockAMatch() {
        assertEquals(listOf(allergy), ForgetMemoryMatcher.matches("that I'm allergic to nut", listOf(allergy)))
        assertEquals(listOf(dentist), ForgetMemoryMatcher.matches("what I said about Nick's dentist appointments", listOf(tea, dentist)))
    }

    @Test
    fun noMatchWhenTooFewWordsAreShared() {
        assertEquals(emptyList<ForgetMemoryCandidate>(), ForgetMemoryMatcher.matches("my bank account number", listOf(allergy, tea)))
    }

    @Test
    fun emptyOrStopWordOnlyPhraseMatchesNothing() {
        assertEquals(emptyList<ForgetMemoryCandidate>(), ForgetMemoryMatcher.matches("", listOf(allergy)))
        assertEquals(emptyList<ForgetMemoryCandidate>(), ForgetMemoryMatcher.matches("the and of", listOf(allergy)))
    }

    @Test
    fun queryCoverageAtExactlyTheThresholdIsAMatch() {
        // 3 of 4 phrase words (0.75) is the bar: accepted. A strict ">" would reject it.
        val memory = ForgetMemoryCandidate("m", "alpha beta gamma zeta words here", isCore = true)
        assertEquals(listOf(memory), ForgetMemoryMatcher.matches("alpha beta gamma delta", listOf(memory)))
    }

    @Test
    fun queryCoverageBelowTheThresholdIsNotAMatch() {
        // 2 of 4 phrase words (0.5) is below the bar.
        val memory = ForgetMemoryCandidate("m", "alpha beta", isCore = true)
        assertEquals(emptyList<ForgetMemoryCandidate>(), ForgetMemoryMatcher.matches("alpha beta gamma delta", listOf(memory)))
    }

    @Test
    fun repeatedWordsDoNotInflateTheScore() {
        // "tea" repeated three times is one word: 1 of 2 distinct words (0.5) is not a match.
        assertEquals(emptyList<ForgetMemoryCandidate>(), ForgetMemoryMatcher.matches("tea tea tea biscuits", listOf(tea)))
    }

    @Test
    fun wordsSharedByMostMemoriesAreIgnored() {
        // "nick" is in every memory, so the phrase "nick tea" is judged on "tea" alone.
        val memories = listOf(
            ForgetMemoryCandidate("1", "Nick likes tea", isCore = true),
            ForgetMemoryCandidate("2", "Nick has a dog", isCore = true),
            ForgetMemoryCandidate("3", "Nick lives in Auckland", isCore = true),
            ForgetMemoryCandidate("4", "Nick works nights", isCore = true),
            ForgetMemoryCandidate("5", "Nick plays chess", isCore = true),
        )
        assertEquals(listOf("1"), ForgetMemoryMatcher.matches("nick tea", memories).map { it.id })
    }

    @Test
    fun negationMustAgreeOnBothSides() {
        val negated = ForgetMemoryCandidate("n", "Nick is not allergic to nuts", isCore = true)
        assertEquals(emptyList<ForgetMemoryCandidate>(), ForgetMemoryMatcher.matches("allergic to nuts", listOf(negated)))
        assertEquals(emptyList<ForgetMemoryCandidate>(), ForgetMemoryMatcher.matches("I'm not allergic to nuts", listOf(allergy)))
        assertEquals(listOf(negated), ForgetMemoryMatcher.matches("I'm not allergic to nuts", listOf(negated)))
    }

    @Test
    fun equallyGoodMatchesPreferTheMoreSpecificMemory() {
        val short = ForgetMemoryCandidate("s", "Nick likes tea", isCore = true)
        val long = ForgetMemoryCandidate("l", "Nick likes tea and coffee and also biscuits in the morning", isCore = true)
        assertEquals(listOf("s", "l"), ForgetMemoryMatcher.matches("likes tea", listOf(long, short)).map { it.id })
    }

    @Test
    fun atMostFiveMemoriesAreOffered() {
        val same = (1..7).map { ForgetMemoryCandidate("$it", "Nick likes tea", isCore = true) }
        assertEquals(5, ForgetMemoryMatcher.matches("likes tea", same).size)
    }

    @Test
    fun yesAnswersAreAcceptedAndForgetItIsNot() {
        assertTrue(ForgetMemoryReplies.isYes("Yes."))
        assertTrue(ForgetMemoryReplies.isYes("yes, delete it"))
        assertTrue(ForgetMemoryReplies.isYes("yes forget it"))
        assertTrue(ForgetMemoryReplies.isYes("Yes please"))
        assertFalse(ForgetMemoryReplies.isYes("forget it"))
        assertFalse(ForgetMemoryReplies.isYes("no"))
        assertFalse(ForgetMemoryReplies.isYes("yes but also set a timer"))
    }
}
