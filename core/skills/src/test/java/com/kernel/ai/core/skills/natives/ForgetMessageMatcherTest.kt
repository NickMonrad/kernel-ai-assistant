package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMessageSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2939: which chat messages state a forgotten fact. Fixture rows carry the truth, so the false-match and miss counts
 * below are measured on this set, not claimed. The query is the phrase the user gave ("my dog is called Biscuit").
 */
class ForgetMessageMatcherTest {

    private val query = "my dog is called Biscuit"

    private data class Row(val text: String, val statesFact: Boolean)

    // Rows that state the user's fact (statesFact = true) and rows that do not.
    private val fixture = listOf(
        Row("Had a long walk by the river today. My dog is called Biscuit. We got ice cream after.", true),
        Row("My dog is called Biscuit.", true),
        Row("Remember my dog Biscuit likes cheese.", true), // miss: the name and the dog are split across words the rule does not join
        Row("Biscuit is a good dog, and he sleeps a lot.", true), // miss: "is called" is not stated here
        Row("My dog is called Rex.", false),
        Row("My dog is not called Biscuit.", false), // a contrary fact is kept on purpose
        Row("We called the vet about our dog.", false),
        Row("I walked my dog and called my mum.", false),
        Row("The cat is called Mittens.", false),
        Row("Biscuit won the prize at the dog show.", false),
        Row("Our neighbour's dog is called Biscuit.", false), // false match: a different dog with the same name
    )

    private fun corpus(rows: List<Row>): List<ForgetMessageSource> =
        rows.mapIndexed { i, r -> ForgetMessageSource(id = "m$i", conversationId = "c", role = "user", content = r.text) }

    /** Filler messages that mention "dog" so the word is common in the corpus and stops counting. */
    private val fillers = (1..12).map { Row("My dog ate his dinner number $it.", false) }

    private fun matchedIds(rows: List<Row>, q: String = query): Set<String> =
        ForgetMessageMatcher.matchingMessages(q, corpus(rows)).map { it.id }.toSet()

    @Test
    fun countsOnTheFixtureSet() {
        val rows = fixture + fillers
        val got = matchedIds(rows)
        val truth = rows.mapIndexed { i, r -> "m$i" to r.statesFact }.filter { it.second }.map { it.first }.toSet()
        val falseMatches = got - truth
        val misses = truth - got
        // Measured: 2 true matches, 1 false match, 2 misses on the 11 fixture rows plus 12 fillers.
        assertEquals(setOf("m0", "m1", "m10"), got)
        assertEquals(setOf("m10"), falseMatches)
        assertEquals(setOf("m2", "m3"), misses)
    }

    @Test
    fun aFactInOneSentenceOfALongMessageMatches() {
        val ids = matchedIds(fixture)
        assertTrue("m0" in ids)
    }

    @Test
    fun unrelatedMessagesSharingCommonWordsDoNotMatch() {
        val ids = matchedIds(fixture + fillers)
        assertFalse("m4" in ids) // dog and called, no Biscuit
        assertFalse("m6" in ids) // called and dog, no Biscuit
        assertFalse("m7" in ids)
        assertFalse("m8" in ids)
        assertFalse("m9" in ids) // Biscuit and dog, not called
    }

    @Test
    fun aContraryFactIsNotAMatch() {
        assertFalse("m5" in matchedIds(fixture + fillers))
    }

    @Test
    fun aMessageWithOnlyCommonWordsMatchesNothing() {
        assertTrue(matchedIds(fixture + fillers, q = "my dog is").isEmpty())
    }

    @Test
    fun statingFactUsesHalfTheMemoryWords() {
        val message = ForgetMessageCandidate(
            id = "x",
            conversationId = "c",
            sentenceTokens = listOf(ForgetMemoryMatcher.tokens("My dog is called Biscuit.").toSet()),
        )
        assertTrue(ForgetMessageMatcher.statingFact(listOf(message), "User's dog is named Biscuit").isNotEmpty())
        assertTrue(ForgetMessageMatcher.statingFact(listOf(message), "Nick likes tea").isEmpty())
    }

    @Test
    fun sentencesSplitOnStopsAndNewlines() {
        assertEquals(
            listOf("Had a walk", "My dog is called Biscuit", "We ate"),
            ForgetMessageMatcher.sentences("Had a walk. My dog is called Biscuit!\nWe ate;"),
        )
    }
}
