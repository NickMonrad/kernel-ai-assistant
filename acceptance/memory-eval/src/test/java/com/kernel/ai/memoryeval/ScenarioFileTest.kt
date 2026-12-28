package com.kernel.ai.memoryeval

import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import java.io.File

/** Checks the committed scenarios, so a mistake in the file shows up here and not as a bad score on a phone. */
class ScenarioFileTest {

    private val json = File("src/main/assets/${ScenarioSet.ASSET}").readText()
    private val set = ScenarioSet.parse(json)

    @Test
    fun `the full set and the fast set cover every category`() {
        val fast = set.scenarios.filter { it.fast }
        assertEquals(Category.entries.toSet(), set.scenarios.map { it.category }.toSet())
        assertEquals(Category.entries.toSet(), fast.map { it.category }.toSet())
        assertTrue(fast.size <= 10, "The fast set has ${fast.size} scenarios")
    }

    @Test
    fun `ids are unique and chat numbers exist`() {
        assertEquals(set.scenarios.size, set.scenarios.map { it.id }.toSet().size)
        assertAll(set.scenarios.map { s ->
            {
                listOf(s.facts.map { it.id }, s.avoid.map { it.id }, s.questions.map { it.id }).forEach {
                    assertEquals(it.size, it.toSet().size, "${s.id} repeats an id")
                }
                assertTrue(s.facts.all { it.saidIn in 0..s.sessions.size }, s.id)
                assertTrue(s.facts.all { it.endsIn == null || it.endsIn in maxOf(1, it.saidIn)..s.sessions.size }, s.id)
                assertTrue(s.facts.none { it.saidIn == 0 } == s.savedMemories.isEmpty(), s.id)
            }
        })
    }

    @Test
    fun `every chat is long enough to be distilled and takes turns`() {
        assertAll(set.scenarios.flatMap { s ->
            s.sessions.map { session ->
                {
                    assertTrue(session.turns.size >= EpisodicDistillationUseCase.MIN_TURNS, "${s.id} is too short")
                    val expected = session.turns.indices.map { if (it % 2 == 0) "user" else "assistant" }
                    assertEquals(expected, session.turns.map { it.role }, s.id)
                }
            }
        })
    }

    /** Stores exactly the listed facts and handles updates and forgets perfectly. Anything but a clean pass is a file mistake. */
    @Test
    fun `a perfect memory passes every scenario`() {
        val texts = factTexts()
        assertAll(set.scenarios.map { s ->
            {
                fun rows(session: Int) = s.savedMemories.mapIndexed { i, text -> MemoryRow("saved$i", text) } +
                    s.facts.filter { it.saidIn in 1..session && !(it.forgotten && it.endedBy(session)) }.map {
                        MemoryRow(it.id, texts.getValue(s.id to it.id), active = !it.endedBy(session))
                    }
                val run = ScenarioRun(s.id, 1, rows(0), s.sessions.indices.map { Step(StepStatus.DONE, 1, emptyList(), rows(it + 1)) })
                val score = ExtractionScorer.score(s, run)
                assertEquals(emptyList<String>(), score.failures, s.id)
                assertTrue(score.rows.all { it.second == RowClass.SUPPORTED }, "${s.id}: ${score.rows}")
            }
        })
    }

    private fun factTexts(): Map<Pair<String, String>, String> =
        org.json.JSONObject(json).getJSONArray("scenarios").objects().flatMap { s ->
            s.getJSONArray("facts").objects().map { (s.getString("id") to it.getString("id")) to it.getString("text") }
        }.toMap()
}
