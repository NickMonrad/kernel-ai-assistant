package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMessageSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2939: which chat messages state a forgotten fact, measured on a fixed set. Each row is a chat message with the truth
 * (does it state the fact?). "request" rows are the forget request itself: the repository leaves the newest user message
 * out before matching, so they are dropped here the same way and never count. Counts are pinned to what the matcher does
 * today; a change to the matcher must change these numbers on purpose.
 */
class ForgetMessageMatcherTest {

    private data class Row(val text: String, val statesFact: Boolean, val request: Boolean = false)
    private data class Case(val kind: String, val query: String, val rows: List<Row>)

    private val cases = listOf(
        Case(
            "address", "I live at 12 Oak Street",
            listOf(
                Row("I live at 12 Oak Street in Dunedin.", true),
                Row("My address is 12 Oak Street.", true),
                Row("We drove past Oak Street on the way to the shops.", false),
                Row("My office is at 45 Queen Street.", false),
                Row("Live music at the pub on 12 Oak Street tonight was loud.", false),
                Row("I don't live at 12 Oak Street anymore.", false),
            ),
        ),
        Case(
            "birthday", "my birthday is 5 May",
            listOf(
                Row("My birthday is 5 May, don't forget it.", true),
                Row("Mum's birthday is 14 March.", false),
                Row("Happy birthday! See you on 5 May.", false),
                Row("The party is on 5 May at my place.", false),
                Row("My birthday is in May.", true),
                Row("I was born on 5 May 1990.", true),
            ),
        ),
        Case(
            "allergy", "I'm allergic to peanuts",
            listOf(
                Row("I'm allergic to peanuts, so no satay please.", true),
                Row("Peanut butter on toast is my favourite.", false),
                Row("My sister is allergic to dairy.", false),
                Row("Peanuts are cheap at the market.", false),
                Row("I'm not allergic to peanuts, I just dislike them.", false),
                Row("The nurse said the peanut test was fine.", false),
            ),
        ),
        Case(
            "job", "I work as a nurse",
            listOf(
                Row("I work as a nurse at Dunedin Hospital.", true),
                Row("Nurses work long shifts, honestly.", false),
                Row("My sister works as a teacher.", false),
                Row("I used to work at the bakery.", false),
                Row("The nurse at the clinic was kind.", false),
                Row("I don't work as a nurse anymore.", false),
                Row("My job is a nurse, I think.", true),
            ),
        ),
        Case(
            "number", "my locker code is 4821",
            listOf(
                Row("My locker code is 4821.", true),
                Row("The gym locker number is 17.", false),
                Row("The code for the wifi is 4821.", false),
                Row("I put my bike in locker 4821 at the station.", false),
                Row("My locker code changed to 9034 last week.", false),
                Row("Locker combination: 4821, don't share it.", true),
            ),
        ),
        Case(
            "possessive name", "my dog",
            listOf(
                Row("My dog is called Biscuit.", true),
                Row("Biscuit is a good dog.", false),
                Row("Remember my dog Biscuit likes cheese.", false),
                Row("Our neighbour's dog is called Biscuit.", false),
                Row("My cat's name is Pippin.", false),
                Row("I walked my dog in the park today.", false),
            ),
        ),
        Case(
            "other person", "Aroha used to work at Countdown",
            listOf(
                Row("Aroha used to work at Countdown.", true),
                Row("Aroha works at the library now.", false),
                Row("Countdown is my favourite supermarket.", false),
                Row("My mum used to work at Countdown.", false),
                Row("Aroha has asthma.", false),
            ),
        ),
        Case(
            "request", "forget my dog's name",
            listOf(
                Row("forget my dog's name", false, request = true),
                Row("Forget my old address. My new one is 5 Kea Street.", false),
            ),
        ),
    )

    private data class Counts(val tp: Int, val fp: Int, val fn: Int)

    /** Runs every row through the matcher. Returns counts, and the false matches and misses by text. */
    private fun run(): Triple<Counts, List<String>, List<String>> {
        var tp = 0
        var fp = 0
        var fn = 0
        val falseMatches = mutableListOf<String>()
        val misses = mutableListOf<String>()
        for (case in cases) {
            val rows = case.rows.filterNot { it.request }
            val messages = rows.mapIndexed { i, r ->
                ForgetMessageSource(id = "${case.kind}$i", conversationId = "c", role = "user", content = r.text)
            }
            val got = ForgetMessageMatcher.matchingMessages(case.query, messages).map { it.id }.toSet()
            rows.forEachIndexed { i, r ->
                val matched = "${case.kind}$i" in got
                when {
                    matched && r.statesFact -> tp++
                    matched && !r.statesFact -> { fp++; falseMatches += r.text }
                    !matched && r.statesFact -> { fn++; misses += r.text }
                }
            }
        }
        return Triple(Counts(tp, fp, fn), falseMatches, misses)
    }

    @Test
    fun queryRuleCountsOnTheMeasuredSet() {
        val (counts, falses, misses) = run()
        val detail = "false matches: $falses; misses: $misses"
        assertEquals("tp=8,fp=6,fn=4", "tp=${counts.tp},fp=${counts.fp},fn=${counts.fn}", detail)
    }

    @Test
    fun aNegationAfterTheStatedFactDoesNotStopTheMatch() {
        // #2954 summary fault, second leak: "so no satay" is not a negation of the peanut fact.
        val messages = listOf(ForgetMessageSource("s", "c", "user", "I'm allergic to peanuts, so no satay please."))
        assertEquals(listOf("s"), ForgetMessageMatcher.matchingMessages("I'm allergic to peanuts", messages).map { it.id })
    }

    @Test
    fun aNegatedStatementStillDoesNotMatchAPositiveForget() {
        val messages = listOf(ForgetMessageSource("n", "c", "user", "I'm not allergic to peanuts."))
        assertTrue(ForgetMessageMatcher.matchingMessages("I'm allergic to peanuts", messages).isEmpty())
    }

    @Test
    fun aOneWordStatementMatchesItsOwnForgetPhrase() {
        val messages = listOf(ForgetMessageSource("d", "c", "user", "I'm diabetic."))
        assertEquals(1, ForgetMessageMatcher.matchingMessages("diabetic", messages).size)
    }

    @Test
    fun aSharedWordInAnotherPersonsFactDoesNotMatchMyMum() {
        // "and" never splits a request: "my mum and dad" is one phrase, and the hip operation is not about both.
        val clause = ForgetMemoryMatcher.clause("my mum and dad live in Taupo")
        assertEquals("my mum and dad live in Taupo", clause)
        val messages = listOf(ForgetMessageSource("h", "c", "user", "Mum has a hip operation in May."))
        assertTrue(ForgetMessageMatcher.matchingMessages(clause, messages).isEmpty())
    }

    @Test
    fun andNeverSplitsANameOrAPhrase() {
        assertEquals("Hemi and Mere are getting married", ForgetMemoryMatcher.clause("Hemi and Mere are getting married"))
        assertTrue(isSingleClause("Hemi and Mere are getting married"))
    }

    @Test
    fun abbreviationsDoNotEndASentence() {
        assertEquals("Dr Patel is my GP", ForgetMemoryMatcher.clause("Dr. Patel is my GP"))
        assertTrue(isSingleClause("Dr. Patel is my GP"))
    }

    @Test
    fun aGreetingOrPleaseOrNameDoesNotMakeASecondStatement() {
        assertTrue(isSingleClause("Jandal, forget that my dog is called Biscuit"))
        assertTrue(isSingleClause("Kia ora, forget my dog's name"))
        assertTrue(isSingleClause("forget my dog's name, please"))
    }

    @Test
    fun aNewSubjectAfterACommaIsASecondStatement() {
        assertFalse(isSingleClause("forget that my dog is called Biscuit, he's called Max"))
        assertEquals("forget that my dog is called Biscuit", ForgetMemoryMatcher.clause("forget that my dog is called Biscuit, he's called Max"))
    }

    @Test
    fun aNewStatementAfterACommaOrAndIsASecondClause() {
        val queries = listOf(
            "Forget my old address, my new one is 5 Kea Street" to "Forget my old address",
            "Forget my old address, the new one is 5 Kea Street" to "Forget my old address",
            "Forget my old address, our new place is 5 Kea Street" to "Forget my old address",
            "Forget my old address and my new one is 5 Kea Street" to "Forget my old address",
        )
        for ((request, first) in queries) {
            assertFalse(isSingleClause(request), request)
            assertEquals(first, ForgetMemoryMatcher.clause(request), request)
        }
    }

    @Test
    fun andBetweenNamesOrFamilyWordsDoesNotSplit() {
        assertTrue(isSingleClause("forget that my mum and dad live in Taupo"))
        assertTrue(isSingleClause("forget that Hemi and Mere are getting married"))
    }

    @Test
    fun aStopWithoutASpaceAfterItIsNotASentenceEnd() {
        assertEquals(
            listOf("My train leaves at 7.30 tonight"),
            ForgetMessageMatcher.sentences("My train leaves at 7.30 tonight"),
        )
        // The abbreviation's dot is dropped from the sentence text, but "Dr" stays with its name: one sentence.
        assertEquals(
            listOf("My GP is Dr Patel"),
            ForgetMessageMatcher.sentences("My GP is Dr. Patel"),
        )
    }

    @Test
    fun aDrNameInAMessageMatchesTheFactAsWell() {
        val matched = ForgetMessageMatcher.matchingMessages(
            "my GP is Dr. Patel",
            listOf(
                ForgetMessageSource("gp", "c", "user", "My GP is Dr. Patel and she is lovely."),
                ForgetMessageSource("other", "c", "user", "Dr. Smith wrote the report."),
            ),
        )
        assertEquals(listOf("gp"), matched.map { it.id })
    }

    @Test
    fun theQuoteIsTheStatingSentenceAndIsShortened() {
        val long = "Had a long walk by the river today. My dog is called Biscuit and he is the best dog in the whole wide world, truly."
        val matched = ForgetMessageMatcher.matchingMessages(
            "my dog is called Biscuit",
            listOf(ForgetMessageSource("long", "c", "user", long)),
        )
        assertEquals(1, matched.size)
        assertEquals("My dog is called Biscuit and he is the best dog in the whol…", matched[0].quote)
        assertTrue(matched[0].quote.length <= 60)
    }

    @Test
    fun aFactInOneSentenceOfALongMessageMatches() {
        val messages = listOf(
            ForgetMessageSource("long", "c", "user", "Had a long walk by the river today. My dog is called Biscuit. We got ice cream after."),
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

    @Test
    fun aLargeMessageSplitsItsSentencesOnce() {
        val big = (1..3000).joinToString(" ") { "Sentence number $it is here." }
        val started = System.nanoTime()
        ForgetMessageMatcher.matchingMessages("sentence number 2999", listOf(ForgetMessageSource("big", "c", "user", big)))
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue(ms < 2_000, "a 3,000-sentence message took $ms ms")
    }

    @Test
    fun clauseIsTheFirstClauseOfTheRequest() {
        assertEquals("Forget my old address", ForgetMemoryMatcher.clause("Forget my old address. My new one is 5 Kea Street."))
        assertEquals("forget that my dog is called Biscuit", ForgetMemoryMatcher.clause("forget that my dog is called Biscuit, he's called Max"))
    }

    @Test
    fun aRequestWithASecondClauseIsNotASingleClause() {
        assertFalse(isSingleClause("Forget my old address. My new one is 5 Kea Street."))
        assertFalse(isSingleClause("forget that my dog is called Biscuit, he's called Max"))
        assertTrue(isSingleClause("forget that my dog is called Biscuit"))
    }

    @Test
    fun oneWordPhraseIsNotSpecificEnough() {
        assertFalse(ForgetMemoryMatcher.isSpecificEnough(ForgetMemoryMatcher.clause("forget my car")))
        assertTrue(ForgetMemoryMatcher.isSpecificEnough(ForgetMemoryMatcher.clause("forget my dog's name")))
    }

    @Test
    fun aNegatedSentenceIsNotTheSameFactAsAPositiveOne() {
        // "not allergic" does not match "allergic" memories: negation must agree.
        val messages = listOf(ForgetMessageSource("n", "c", "user", "I'm not allergic to peanuts."))
        assertTrue(ForgetMessageMatcher.matchingMessages("I'm allergic to peanuts", messages).isEmpty())
    }

    /** Row D4 on the S21, 26 Dec: a memory that says two things hid 13 old messages that share one word with it. */
    @Test
    fun aMemoryThatSaysTwoThingsHidesNoMessageThatSharesOneWord() {
        val texts = listOf(
            "Good, that helped. How should I dispose of old paint tins in New Zealand?" to false,
            "Should I insulate a shed roof or just vent it?" to false,
            "My ferret is called Biscuit and I should paint the shed on Friday." to true,
            "My ferret Biscuit is asleep." to true,
            // The other half of the memory, which the request does not name.
            "I should paint the shed on Friday." to false,
        )
        val reply = ForgetMessageSource("r", "c", "assistant", "What time should I block out for your painting?")
        val messages = texts.mapIndexed { i, (text, _) -> ForgetMessageSource("$i", "c", "user", text) } + reply
        val found = ForgetMessageMatcher.matchingMessages("my ferret is called Biscuit", messages, memories = listOf(texts[2].first))
        assertEquals(texts.filter { it.second }.map { it.first }, found.map { it.text })
        // One thing with one telling word is still found by that word.
        val pills = ForgetMessageSource("p", "c", "user", "My sertraline makes me sleepy.")
        assertEquals(listOf("p"), ForgetMessageMatcher.matchingMessages("I take sertraline", listOf(pills)).map { it.id })
    }

    private fun isSingleClause(text: String) = ForgetMemoryMatcher.clauses(text).size <= 1
}
