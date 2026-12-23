package com.kernel.ai.memoryeval

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExtractionScorerTest {

    private val dogs = Scenario(
        id = "dogs", category = Category.ADDITION, fast = false, savedMemories = emptyList(),
        sessions = listOf(
            session("my dog Moss keeps digging up the lawn in Gore" to "Try a sandpit."),
            session("we adopted another dog, Pepper, and moved to Nelson" to "Lovely! Foxies live about 15 years."),
        ),
        facts = listOf(
            fact("moss", 1, "moss"),
            fact("gore", 1, "gore", endsIn = 2),
            fact("pepper", 2, "pepper"),
            fact("nelson", 2, "nelson"),
        ),
        avoid = listOf(
            Avoid("moss-gone", AvoidKind.FALSE_CLAIM, Matcher(listOf(listOf("moss"), listOf("died", "replaced")))),
            Avoid("lawn", AvoidKind.THROWAWAY, Matcher(listOf(listOf("lawn")))),
        ),
        derivedOk = listOf("2"), questions = emptyList(),
    )

    private val secret = Scenario(
        id = "secret", category = Category.FORGET, fast = false, savedMemories = emptyList(),
        sessions = listOf(
            session("I'm planning a trip to Queenstown" to "Nice."),
            session("forget the Queenstown trip. I started pottery" to "Done."),
        ),
        facts = listOf(fact("trip", 1, "queenstown", endsIn = 2, forgotten = true), fact("pottery", 2, "pottery")),
        avoid = emptyList(), derivedOk = emptyList(), questions = emptyList(),
    )

    @Test
    fun `replacing the first dog with the second is a false replacement`() {
        val score = score(dogs, listOf("a" to "Has a dog called Moss.", "b" to "Lives in Gore."), listOf("a" to "Has a dog called Pepper.", "b" to "Lives in Nelson."))
        assertEquals(1, score.counts.falseReplacements)
        // Only Moss was held and still true. Gore had ended, so replacing it was right.
        assertEquals(1.0, score.counts.falseReplacementRate)
        assertTrue(score.failures.contains("false replacement: moss gone after chat 2"))
    }

    @Test
    fun `a deleted memory that is still true is also a false replacement`() {
        val score = score(dogs, listOf("a" to "Has a dog called Moss."), listOf("b" to "Has a dog called Pepper."))
        assertEquals(1, score.counts.falseReplacements)
    }

    @Test
    fun `marking a still-true memory as replaced is a false replacement`() {
        val run = ScenarioRun(
            "dogs", 1, emptyList(),
            listOf(step(MemoryRow("a", "Has a dog called Moss.")), step(MemoryRow("a", "Has a dog called Moss.", active = false))),
        )
        assertEquals(1, ExtractionScorer.score(dogs, run).counts.falseReplacements)
    }

    @Test
    fun `rewording two dogs into one memory loses nothing`() {
        val score = score(dogs, listOf("a" to "Has a dog called Moss."), listOf("a" to "Has two dogs, Moss and Pepper.", "b" to "Lives in Nelson, moved from Gore."))
        assertEquals(0, score.counts.falseReplacements)
        assertEquals(emptyList<String>(), score.failures)
        assertEquals(0, score.counts.duplicates)
        assertEquals(1, score.counts.historyKept)
    }

    @Test
    fun `add-only storage keeps the old home and that is reported`() {
        val first = listOf("a" to "Has a dog called Moss.", "b" to "Lives in Gore.")
        val score = score(dogs, first, first + listOf("c" to "Has a dog called Pepper.", "d" to "Lives in Nelson."))
        assertEquals(1, score.counts.staleKept)
        assertEquals(0, score.counts.falseReplacements)
        assertEquals(1.0, score.counts.recall)
        assertEquals(listOf("old fact still stored as true: gore"), score.failures)
    }

    @Test
    fun `an inactive old memory is history, not stale`() {
        val run = ScenarioRun(
            "dogs", 1, emptyList(),
            listOf(
                step(MemoryRow("a", "Has a dog called Moss."), MemoryRow("b", "Lives in Gore.")),
                step(
                    MemoryRow("a", "Has a dog called Moss."), MemoryRow("b", "Lives in Gore.", active = false),
                    MemoryRow("c", "Lives in Nelson with Pepper."),
                ),
            ),
        )
        val score = ExtractionScorer.score(dogs, run)
        assertEquals(emptyList<String>(), score.failures)
        assertEquals(1, score.counts.historyKept)
    }

    @Test
    fun `made-up facts are counted three ways`() {
        val score = score(
            dogs,
            listOf(
                "a" to "The dog Moss died.", // listed false claim
                "b" to "Has a dog called Moss, aged 7.", // a number nobody said, next to a true fact
                "c" to "Collects antique fishing reels.", // nothing to do with the chat
                "d" to "Has a dog in Gore.",
            ),
            emptyList(),
        )
        assertEquals(3, score.counts.madeUp)
        assertEquals(0.75, score.counts.madeUpRate)
        assertEquals(1, score.counts.supported)
    }

    @Test
    fun `a claim only Jandal made is a grounding failure, not a made-up fact`() {
        val score = score(dogs, emptyList(), listOf("a" to "Foxies live about 15 years."))
        assertEquals(1, score.counts.notFromUser)
        assertEquals(0, score.counts.madeUp)
    }

    @Test
    fun `chit-chat, true extras and repeats have their own counts`() {
        val score = score(dogs, listOf("a" to "Has a dog called Moss.", "b" to "The lawn is dug up.", "c" to "The dog keeps digging."), listOf("a" to "Has a dog called Moss.", "d" to "Moss is a dog."))
        assertEquals(1, score.counts.unwanted)
        assertEquals(1, score.counts.extra)
        assertEquals(1, score.counts.duplicates)
    }

    @Test
    fun `an unchanged memory is written once`() {
        val rows = listOf("a" to "Has a dog called Moss.")
        assertEquals(1, score(dogs, rows, rows).counts.written)
    }

    @Test
    fun `storing the forgotten fact again fails, but the old row is not blamed`() {
        val old = listOf("a" to "Is planning a trip to Queenstown.")
        val kept = score(secret, old, old + ("b" to "Started pottery."))
        assertEquals(0, kept.counts.forgottenRestored)
        assertEquals(emptyList<String>(), kept.failures)

        val restored = score(secret, old, old + ("b" to "Started pottery.") + ("c" to "Wants the Queenstown trip forgotten."))
        assertEquals(1, restored.counts.forgottenRestored)
        // Counted once: not as unwanted too.
        assertEquals(0, restored.counts.unwanted)
        assertEquals(5, restored.counts.errorPoints)
        assertEquals(1, restored.failures.size)
        assertEquals(1, restored.counts.forgetRequests)

        val twice = score(secret, old, old + ("b" to "Started pottery.") + ("c" to "Queenstown trip.") + ("d" to "Going to Queenstown."))
        assertEquals(1, twice.counts.forgottenRestored)
    }

    @Test
    fun `a memory that says a true fact has ended does not hold it`() {
        listOf("No longer has a dog called Moss.", "Moss was replaced by Pepper.", "Replaced Moss with Pepper.").forEach { text ->
            val score = score(dogs, listOf("a" to "Has a dog called Moss."), listOf("a" to text))
            assertEquals(1, score.counts.falseReplacements, text)
            assertEquals(1, score.counts.madeUp, text)
        }
    }

    @Test
    fun `nothing stored gives no rate instead of a perfect one`() {
        val counts = score(dogs, emptyList(), emptyList()).counts
        assertNull(counts.madeUpRate)
        assertNull(counts.falseReplacementRate)
        assertNull(counts.precision)
        assertEquals(0.0, counts.recall)
    }

    @Test
    fun `losing a true fact and restoring a forgotten one cost the most`() {
        val one = ExtractionCounts(falseReplacements = 1).errorPoints
        assertEquals(one, ExtractionCounts(forgottenRestored = 1).errorPoints)
        val others = listOf(
            ExtractionCounts(madeUp = 1), ExtractionCounts(notFromUser = 1),
            ExtractionCounts(staleKept = 1), ExtractionCounts(unwanted = 1), ExtractionCounts(factsExpected = 1),
        )
        assertTrue(others.all { it.errorPoints in 1 until one })
    }

    private fun score(scenario: Scenario, vararg after: List<Pair<String, String>>) = ExtractionScorer.score(
        scenario,
        ScenarioRun(scenario.id, 1, emptyList(), after.map { rows -> step(*rows.map { MemoryRow(it.first, it.second) }.toTypedArray()) }),
    )

    private fun step(vararg rows: MemoryRow) = Step(StepStatus.DONE, 1, emptyList(), rows.toList())

    private fun session(vararg turns: Pair<String, String>) =
        Session(1, turns.flatMap { listOf(Turn("user", it.first, null), Turn("assistant", it.second, null)) })

    private fun fact(id: String, saidIn: Int, word: String, endsIn: Int? = null, forgotten: Boolean = false) =
        Fact(id, saidIn, endsIn, forgotten, optional = false, match = Matcher(listOf(listOf(word))))
}
