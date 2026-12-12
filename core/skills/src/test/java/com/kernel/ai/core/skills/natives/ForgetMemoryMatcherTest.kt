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
        // 15 memories, 6 of them about tea: tea is in 40% or less, so it is not common and all six match.
        val tea = (1..6).map { ForgetMemoryCandidate("t$it", "Ann likes tea $it", isCore = true) }
        val other = (1..9).map { ForgetMemoryCandidate("o$it", "Bob plays chess $it", isCore = true) }
        assertEquals(5, ForgetMemoryMatcher.matches("tea", tea + other).size)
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

    @Test
    fun commonWordsAreIgnoredSoTheRareWordDecidesTheMatch() {
        // "Nick" is in four of five memories, so "Nick tea" is judged on "tea" alone: only the tea memory matches.
        val memories = listOf(
            ForgetMemoryCandidate("1", "Sam likes tea", isCore = true),
            ForgetMemoryCandidate("2", "Nick has a dog", isCore = true),
            ForgetMemoryCandidate("3", "Nick plays chess", isCore = true),
            ForgetMemoryCandidate("4", "Nick works nights", isCore = true),
            ForgetMemoryCandidate("5", "Nick lives in Auckland", isCore = true),
        )
        assertEquals(listOf("1"), ForgetMemoryMatcher.matches("Nick tea", memories).map { it.id })
    }

    @Test
    fun aPhraseOfOnlyCommonWordsMatchesNothing() {
        // "like" is in every memory, so "I like" has no word left to match on: no fallback to all of them.
        val memories = listOf("Nick likes tea", "Nick likes chess", "Nick likes dogs", "Nick likes Auckland", "Nick likes sport")
            .mapIndexed { i, t -> ForgetMemoryCandidate("$i", t, isCore = true) }
        assertEquals(emptyList<ForgetMemoryCandidate>(), ForgetMemoryMatcher.matches("I like", memories))
        assertEquals(emptyList<ForgetMemoryCandidate>(), ForgetMemoryMatcher.matches("what I said about Nick", memories))
    }

    @Test
    fun memoryCoverageBarRejectsAMemoryMostlyUnrelatedToThePhrase() {
        // "tea" is the whole phrase and in the memory, but it is one word in twelve: below the 25% memory bar.
        val long = ForgetMemoryCandidate(
            "m",
            "Nick prefers tea over coffee with biscuits and toast every single morning before work",
            isCore = true,
        )
        assertEquals(emptyList<ForgetMemoryCandidate>(), ForgetMemoryMatcher.matches("tea", listOf(long)))
    }

    @Test
    fun nearDuplicatesAreTheSameFactSaidTwice() {
        val a = ForgetMemoryCandidate("a", "Nick likes tea", isCore = true)
        val b = ForgetMemoryCandidate("b", "Nick likes tea a lot", isCore = true)
        val c = ForgetMemoryCandidate("c", "Nick prefers tea over coffee", isCore = true)
        assertTrue(ForgetMemoryMatcher.nearDuplicates(listOf(a, b)))
        assertFalse(ForgetMemoryMatcher.nearDuplicates(listOf(a, c)))
        assertTrue(ForgetMemoryMatcher.nearDuplicates(listOf(a)))
    }

    @Test
    fun selectionDeletesOnlyNearDuplicatesOnAPlainYes() {
        val a = ForgetMemoryCandidate("a", "Nick likes tea", isCore = true)
        val b = ForgetMemoryCandidate("b", "Nick likes coffee", isCore = true)
        val dup = ForgetMemoryCandidate("d", "Nick likes tea a lot", isCore = true)
        assertEquals(null, ForgetMemoryMatcher.selection(listOf(a, b), null))
        assertEquals(listOf(a, dup), ForgetMemoryMatcher.selection(listOf(a, dup), null))
        assertEquals(listOf(a, b), ForgetMemoryMatcher.selection(listOf(a, b), "all"))
        assertEquals(listOf(b), ForgetMemoryMatcher.selection(listOf(a, b), "2"))
        assertEquals(null, ForgetMemoryMatcher.selection(listOf(a, b), "3"))
    }

    @Test
    fun choiceParsesOrdinalsAndAll() {
        assertEquals("1", ForgetMemoryReplies.choice("the first one"))
        assertEquals("2", ForgetMemoryReplies.choice("Second"))
        assertEquals("1", ForgetMemoryReplies.choice("1"))
        assertEquals("all", ForgetMemoryReplies.choice("all of them"))
        assertEquals("all", ForgetMemoryReplies.choice("yes, all"))
        assertEquals(null, ForgetMemoryReplies.choice("yes"))
        assertEquals(null, ForgetMemoryReplies.choice("what time is it"))
    }

    @Test
    fun choiceIgnoresAYesLeadBeforeTheNumber() {
        assertEquals("2", ForgetMemoryReplies.choice("yeah, two"))
        assertEquals("1", ForgetMemoryReplies.choice("yep the first one"))
        assertEquals("2", ForgetMemoryReplies.choice("sure, second one"))
        assertEquals("all", ForgetMemoryReplies.choice("yeah all of them"))
        assertEquals(null, ForgetMemoryReplies.choice("yeah"))
    }

    @Test
    fun negationsAreAnsweredHereWithoutTheModel() {
        assertTrue(ForgetMemoryReplies.isNegation("no"))
        assertTrue(ForgetMemoryReplies.isNegation("No thanks."))
        assertTrue(ForgetMemoryReplies.isNegation("keep it"))
        assertFalse(ForgetMemoryReplies.isNegation("yes"))
        assertTrue(ForgetMemoryReplies.isNegation("yeah none"))
        assertTrue(ForgetMemoryReplies.isNegation("yep keep it"))
    }

    @Test
    fun numberWordsAndLastAreChoices() {
        assertEquals("2", ForgetMemoryReplies.choice("two"))
        assertEquals("2", ForgetMemoryReplies.choice("Two"))
        assertEquals("1", ForgetMemoryReplies.choice("one"))
        assertEquals("1", ForgetMemoryReplies.choice("yes, the first one"))
        assertEquals("1", ForgetMemoryReplies.choice("the first one please"))
        assertEquals("last", ForgetMemoryReplies.choice("the last one"))
        assertEquals("all", ForgetMemoryReplies.choice("yes, all"))
    }

    @Test
    fun bothMeansTwoItemsOnly() {
        val a = ForgetMemoryCandidate("a", "Nick likes tea", isCore = true)
        val b = ForgetMemoryCandidate("b", "Nick likes coffee", isCore = true)
        val c = ForgetMemoryCandidate("c", "Nick likes chess", isCore = true)
        assertEquals("both", ForgetMemoryReplies.choice("both"))
        assertEquals(listOf(a, b), ForgetMemoryMatcher.selection(listOf(a, b), "both"))
        assertEquals(null, ForgetMemoryMatcher.selection(listOf(a, b, c), "both"))
        assertEquals(listOf(c), ForgetMemoryMatcher.selection(listOf(a, b, c), "last"))
    }

    @Test
    fun noneNeitherAndDontAreKeeps() {
        assertTrue(ForgetMemoryReplies.isNegation("none"))
        assertTrue(ForgetMemoryReplies.isNegation("neither"))
        assertTrue(ForgetMemoryReplies.isNegation("none of them"))
        assertTrue(ForgetMemoryReplies.isNegation("don't"))
    }
}
