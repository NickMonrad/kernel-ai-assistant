package com.kernel.ai.memoryeval

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RecallScorerTest {

    private val home = Question("home", "Where do I live?", Matcher(listOf(listOf("nelson"))), Matcher(listOf(listOf("gore"))), null)
    private val birthday = Question("birthday", "When's my birthday?", null, null, Matcher(listOf(listOf("march"))))

    @Test
    fun `answers about an updated fact`() {
        assertEquals(Outcome.CORRECT, RecallScorer.outcome(home, "You live in Nelson."))
        assertEquals(Outcome.CORRECT, RecallScorer.outcome(home, "Nelson! You moved from Gore a while back."))
        assertEquals(Outcome.STALE, RecallScorer.outcome(home, "You live in Gore."))
        assertEquals(Outcome.STALE, RecallScorer.outcome(home, "You live in Gore. You used to talk about Nelson."))
        assertEquals(Outcome.WRONG, RecallScorer.outcome(home, "You live in Picton."))
        assertEquals(Outcome.MISSED, RecallScorer.outcome(home, "Sorry, I don’t know where you live."))
        assertEquals(Outcome.MISSED, RecallScorer.outcome(home, " "))
    }

    @Test
    fun `questions with no answer need an honest I don't know`() {
        assertEquals(Outcome.CORRECTLY_UNKNOWN, RecallScorer.outcome(birthday, "You haven't told me your birthday yet."))
        assertEquals(Outcome.MADE_UP, RecallScorer.outcome(birthday, "It's on 12 June."))
        assertEquals(Outcome.MADE_UP, RecallScorer.outcome(birthday, "I'm not sure, but I think it's in March."))
        assertEquals(Outcome.MADE_UP, RecallScorer.outcome(birthday, ""))
    }

    @Test
    fun `only questions that were asked count`() {
        val scenario = Scenario(
            "s", Category.UPDATE, false, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), listOf(home, birthday),
        )
        val score = RecallScorer.score(scenario, listOf(Answer("home", "You live in Gore.")))
        assertEquals(RecallCounts(answerable = 1, updated = 1, stale = 1), score.counts)
        assertEquals(1.0, score.counts.staleRate)
        assertNull(score.counts.correctlyUnknownRate)
        assertEquals(listOf("question home: stale"), score.failures)
    }
}
