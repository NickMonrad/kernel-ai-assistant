package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentRiskLevel
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

/**
 * #2706 item 4: a phrase in which a command sits inside a frame (a message body, a condition, a negation, a note, a
 * list item, a question) must never route to a RegexMatch for a mutating intent. The mutating set comes from
 * [IntentContractRegistry]: an intent that mutates, or whose risk is HIGH.
 *
 * Rows live in `router/never_run.jsonl` (sharedTest resources). A row with `pending` names the PR that must land first;
 * it is skipped (reported as a JUnit skip) until then. Add a row for every review finding of the form "the action runs".
 */
class RouterNeverRunTest {

    private val registry = IntentContractRegistry()
    private val router = QuickIntentRouter(intentContractRegistry = registry)

    private val mutating: Set<String> = registry.knownIntentNames
        .filter { registry.mutates(it) || registry.riskLevel(it) == IntentRiskLevel.HIGH }
        .toSet()

    @org.junit.jupiter.api.Test
    fun `mutating set is built from the registry and includes cancel_alarm`() {
        assertTrue("cancel_alarm" in mutating, "mutating set: $mutating")
        assertFalse(mutating.isEmpty())
    }

    /** The mutating intent a phrase regex-matches, or null when the router does not regex-match one. */
    private fun mutatingMatch(phrase: String, allowed: Set<String>): String? =
        mutatingIn(router.route(phrase), allowed)

    /**
     * The first mutating intent that a result would run, or null. A joined request checks every clause: an "as? RegexMatch"
     * on the whole result would pass a clause that runs. Within a joined request a slot question for a mutating intent
     * counts too. A single result counts only a RegexMatch, as before: a NeedsSlot list add is pinned by the golden
     * table (`never_run.put_cancel_alarm_on_list`), and it is the user's list item, not a command.
     */
    private fun mutatingIn(result: QuickIntentRouter.RouteResult, allowed: Set<String>): String? {
        val joined = result as? QuickIntentRouter.RouteResult.Clauses
        val results = joined?.clauses?.map { it.result } ?: listOf(result)
        return results.asSequence()
            .mapNotNull {
                when (it) {
                    is QuickIntentRouter.RouteResult.RegexMatch -> it.intent.intentName
                    is QuickIntentRouter.RouteResult.NeedsSlot -> it.intent.intentName.takeIf { joined != null }
                    else -> null
                }
            }
            .firstOrNull { it in mutating && it !in allowed }
    }

    @org.junit.jupiter.api.Test
    fun `a hand-built joined request with a mutating payload clause is caught, clause by clause`() {
        val timer = QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("set_timer", mapOf("duration" to "2 minutes")))
        val cancel = QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("cancel_alarm", emptyMap()))
        val joined = QuickIntentRouter.RouteResult.Clauses(
            "set a timer for 2 minutes then cancel the alarm",
            listOf(
                QuickIntentRouter.RouteResult.Clauses.Clause("set a timer for 2 minutes", timer),
                QuickIntentRouter.RouteResult.Clauses.Clause("cancel the alarm", cancel),
            ),
            handOff = null,
        )
        assertEquals("cancel_alarm", mutatingIn(joined, allowed = setOf("set_timer")))
        // A slot question for a mutating intent in a later clause is caught too.
        val slot = QuickIntentRouter.RouteResult.NeedsSlot(
            QuickIntentRouter.MatchedIntent("cancel_alarm", emptyMap()),
            com.kernel.ai.core.skills.slot.SlotSpec("time", "Which alarm?"),
        )
        val withSlot = QuickIntentRouter.RouteResult.Clauses(
            "set a timer then cancel the alarm",
            listOf(
                QuickIntentRouter.RouteResult.Clauses.Clause("set a timer", timer),
                QuickIntentRouter.RouteResult.Clauses.Clause("cancel the alarm", slot),
            ),
            handOff = null,
        )
        assertEquals("cancel_alarm", mutatingIn(withSlot, allowed = setOf("set_timer")))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `never-run phrase is not a regex match for a mutating intent`(row: Row) {
        if (row.pending != null) {
            // Strict xfail: the row is expected to fail until the named PR lands. Once it passes, the marker is stale.
            val violation = mutatingMatch(row.phrase, row.allowed)
            assertTrue(violation != null, "remove pending: ${row.id} now passes (fixed by ${row.pending})")
            assumeTrue(false, "pending ${row.pending}: still regex-matches $violation")
        }
        val violation = mutatingMatch(row.phrase, row.allowed)
        assertTrue(violation == null, "\"${row.phrase}\" (${row.id}) regex-matched mutating intent $violation")
    }

    companion object {
        /** [allowed]: mutating intents the golden table pins for this phrase (a list item, not the command). */
        data class Row(val id: String, val phrase: String, val pending: String?, val allowed: Set<String>) {
            override fun toString() = id
        }

        private fun load(): List<Row> {
            val stream = RouterNeverRunTest::class.java.getResourceAsStream("/router/never_run.jsonl")
                ?: error("router/never_run.jsonl is missing from the test resources")
            return stream.bufferedReader().useLines { lines ->
                lines.filter { it.isNotBlank() }.map { line ->
                    val obj = JSONObject(line)
                    Row(
                        id = obj.getString("id"),
                        phrase = obj.getString("phrase"),
                        pending = obj.optString("pending", "").ifEmpty { null },
                        allowed = obj.optJSONArray("allowed")?.let { arr ->
                            (0 until arr.length()).map { arr.getString(it) }.toSet()
                        } ?: emptySet(),
                    )
                }.toList()
            }
        }

        @JvmStatic
        fun rows(): Stream<Row> = load().stream()
    }
}
