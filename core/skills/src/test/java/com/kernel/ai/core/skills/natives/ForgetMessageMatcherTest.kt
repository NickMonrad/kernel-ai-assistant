package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMessageSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2939: which chat messages state a forgotten fact. Each case is a forgotten memory, the phrase the user gave, and rows
 * with the truth. Counts are measured on this set, not claimed. "Mem" is the saved memory text the value rule uses.
 */
class ForgetMessageMatcherTest {

    private data class Row(val text: String, val statesFact: Boolean)
    private data class Case(val kind: String, val query: String, val memory: String, val rows: List<Row>)

    private val cases = listOf(
        Case(
            kind = "address",
            query = "I live at 12 Oak Street",
            memory = "User lives at 12 Oak Street",
            rows = listOf(
                Row("I live at 12 Oak Street in Dunedin.", true),
                Row("My address is 12 Oak Street.", true),
                Row("We drove past Oak Street on the way to the shops.", false),
                Row("My office is at 45 Queen Street.", false),
                Row("Live music at the pub on 12 Oak Street tonight was loud.", false),
                Row("I don't live at 12 Oak Street anymore.", false),
            ),
        ),
        Case(
            kind = "birthday",
            query = "my birthday is 5 May",
            memory = "User's birthday is 5 May",
            rows = listOf(
                Row("My birthday is 5 May, don't forget it.", true),
                Row("Mum's birthday is 14 March.", false),
                Row("Happy birthday! See you on 5 May.", false),
                Row("The party is on 5 May at my place.", false),
                Row("My birthday is in May.", true), // miss for the query rule; the value rule catches it
                Row("I was born on 5 May 1990.", true), // miss: no "birthday" word
            ),
        ),
        Case(
            kind = "allergy",
            query = "I'm allergic to peanuts",
            memory = "User is allergic to peanuts",
            rows = listOf(
                Row("I'm allergic to peanuts, so no satay please.", true),
                Row("Don't forget I'm allergic to peanuts.", true),
                Row("Peanut butter on toast is my favourite.", false),
                Row("My sister is allergic to dairy.", false),
                Row("Peanuts are cheap at the market.", false),
                Row("I'm not allergic to peanuts, I just dislike them.", false),
                Row("The nurse said the peanut test was fine.", false),
            ),
        ),
        Case(
            kind = "job",
            query = "I work as a nurse",
            memory = "User works as a nurse",
            rows = listOf(
                Row("I work as a nurse at Dunedin Hospital.", true),
                Row("Nurses work long shifts, honestly.", false),
                Row("My sister works as a teacher.", false),
                Row("I used to work at the bakery.", false),
                Row("The nurse at the clinic was kind.", false),
                Row("I don't work as a nurse anymore.", false),
                Row("My job is a nurse, I think.", true), // miss: only "nurse" is shared
            ),
        ),
        Case(
            kind = "number",
            query = "my locker code is 4821",
            memory = "User's locker code is 4821",
            rows = listOf(
                Row("My locker code is 4821.", true),
                Row("The gym locker number is 17.", false),
                Row("The code for the wifi is 4821.", false),
                Row("I put my bike in locker 4821 at the station.", false),
                Row("My locker code changed to 9034 last week.", false),
                Row("Locker combination: 4821, don't share it.", true),
            ),
        ),
    )

    private data class Counts(val tp: Int, val fp: Int, val fn: Int)
    private var detail = ""

    /** Runs every case through the query rule. Returns counts and the false-match texts. */
    private fun run(): Pair<Counts, List<String>> {
        var tp = 0
        var fp = 0
        var fn = 0
        val falseMatches = mutableListOf<String>()
        for (case in cases) {
            detail += "== ${case.kind}\n"
            val messages = case.rows.mapIndexed { i, r ->
                ForgetMessageSource(id = "${case.kind}$i", conversationId = "c", role = "user", content = r.text)
            }
            val got = ForgetMessageMatcher.matchingMessages(case.query, messages).map { it.id }.toSet()
            case.rows.forEachIndexed { i, r ->
                val id = "${case.kind}$i"
                val matched = id in got
                detail += "${if (matched) "M" else "-"}${if (r.statesFact) "T" else "F"} ${r.text.take(38)}\n"
                when {
                    matched && r.statesFact -> tp++
                    matched && !r.statesFact -> { fp++; falseMatches += r.text }
                    !matched && r.statesFact -> fn++
                }
            }
        }
        return Counts(tp, fp, fn) to falseMatches
    }

    @Test
    fun queryRuleCountsOnThe31RowSet() {
        val (counts, falses) = run()
        // Measured on the 31-row set: 11 rows state a fact. The false matches are "Live music" and "Nurses work".
        assertEquals("tp=6,fp=2,fn=5", "tp=${counts.tp},fp=${counts.fp},fn=${counts.fn}", detail)
        assertEquals(listOf("Live music at the pub on 12 Oak Street tonight was loud.", "Nurses work long shifts, honestly."), falses)
    }

    @Test
    fun aLongMessageWhereOneSentenceStatesTheFactMatches() {
        val messages = listOf(
            ForgetMessageSource("long", "c", "user", "Had a long walk by the river today. My dog is called Biscuit. We got ice cream after.")
        )
        assertTrue(ForgetMessageMatcher.matchingMessages("my dog is called Biscuit", messages).isNotEmpty())
    }

    @Test
    fun aFactIsNotMatchedWhenItsWordsAreOnlyCommon() {
        val messages = (1..12).map { ForgetMessageSource("f$it", "c", "user", "My dog ate his dinner number $it.") }
        assertTrue(ForgetMessageMatcher.matchingMessages("my dog", messages).isEmpty())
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
