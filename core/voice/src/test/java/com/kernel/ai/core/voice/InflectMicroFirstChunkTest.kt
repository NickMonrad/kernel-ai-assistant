package com.kernel.ai.core.voice

import java.util.concurrent.atomic.AtomicBoolean
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The first speech chunk of a reply is cut at a boundary between 40 and 90 characters (#2505). A punctuated cut is used
 * only from 60 characters (#2501 review M2). Later chunks keep 120. Number phrases are never split (review H1).
 */
class InflectMicroFirstChunkTest {

    private val cap = InflectMicroTextFrontend.MAX_FIRST_SPEECH_CHUNK_CHARS
    private val min = InflectMicroTextFrontend.MIN_FIRST_SPEECH_CHUNK_CHARS

    @Test
    fun punctuated_cut_is_used_when_it_is_at_least_sixty_characters() {
        val first = "Sure, I can help you plan that trip today and sort the bookings."
        val text = "$first The road along the coast is long but very scenic, so pack snacks and water for the whole trip."

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = cap)

        assertEquals(first, chunks.first())
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun the_longest_qualifying_punctuated_cut_wins_over_an_earlier_one() {
        val firstSentence = "Sure, I can help you plan that trip today and sort the bookings."
        val secondSentence = "Then it takes four hours."
        val text = "$firstSentence $secondSentence The road along the coast is long but very scenic, so pack snacks and water."

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = cap)

        assertEquals("$firstSentence $secondSentence", chunks.first())
    }

    @Test
    fun a_punctuated_cut_under_sixty_characters_is_not_used() {
        // "Sure, I can help you plan that trip today." is 42 characters: too short to cover the next chunk's synthesis.
        val shortSentence = "Sure, I can help you plan that trip today."
        val text = "$shortSentence The drive takes about four hours from the city to the coast, so start early."

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = cap)

        assertTrue(chunks.first() != shortSentence, chunks.first())
        assertTrue(chunks.first().length in min..cap, chunks.first())
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun a_tiny_first_clause_is_not_used_as_the_first_chunk() {
        val text = "Sure. I can set that up for you tomorrow morning at nine, and then I will confirm the time and the place."

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = cap)

        assertTrue(chunks.first().length in min..cap, chunks.first())
        assertTrue(chunks.first() != "Sure.", "tiny first chunk")
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun first_chunk_prefers_the_longest_clause_boundary_that_fits() {
        val text = "one two three four five six seven eight nine ten, eleven twelve thirteen fourteen fifteen sixteen " +
            "seventeen eighteen nineteen twenty twenty-one twenty-two twenty-three twenty-four twenty-five"

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = cap)

        assertTrue(chunks.first().endsWith("ten,"), chunks.first())
        assertTrue(chunks.first().length in min..cap, chunks.first())
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun first_chunk_never_exceeds_the_cap_and_the_rest_keeps_the_ordinary_size() {
        val text = (1..30).joinToString(" ") { "Clause $it is here, and it goes on." }

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = cap)

        assertTrue(chunks.first().length <= cap, chunks.first())
        assertTrue(chunks.drop(1).all { it.length <= InflectMicroTextFrontend.MAX_SPEECH_CHUNK_CHARS }, "later chunks")
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun first_chunk_falls_back_to_a_word_boundary_only_when_no_punctuation_fits() {
        val text = "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron pi rho sigma tau " +
            "upsilon phi chi psi omega"

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = cap)

        assertTrue(chunks.first().length in min..cap, chunks.first())
        assertTrue(chunks.first().split(' ').all { it in text.split(' ') }, "first chunk splits a word")
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun first_chunk_never_splits_inside_a_number_phrase() {
        val text = "The total cost of the new office block is one million, two hundred thousand dollars, paid in full."

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = cap)

        assertTrue(chunks.first().endsWith("thousand dollars,"), chunks.first())
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun first_chunk_never_splits_between_digits() {
        val text = "Flat 3, 45 is free and the rest of the reply goes here today, with a longer tail of words to follow it."

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = cap)

        assertTrue(chunks.first().contains("3, 45"), chunks.first())
        assertEquals(text, chunks.joinToString(" "))
    }

    /**
     * Review H1 examples, each embedded in a longer reply. Every first-chunk cap from 20 to 90 is tried, so each number
     * phrase sits near some cut point. A boundary inside a number run fails the test.
     */
    @Test
    fun no_cap_puts_a_boundary_inside_a_number_phrase() {
        val examples = listOf(
            "The count says 1,234,567 at the last census, so the town grew fast after that spring and the new roads followed.",
            "Please remind me at 7:45 to leave the depot early, because the bus does not wait for anyone at all today.",
            "Our stadium holds roughly fifteen thousand people, and the council wants the second stage finished before winter.",
            "We expect about fifteen thousand people at the festival this year, so the venue has doubled the water stations.",
            "The bill came to 234,567 dollars after the final audit, which the finance team reviewed twice before sign off.",
            "The total was one million two hundred and thirty four thousand dollars, paid in two equal instalments over the year.",
            "Honestly I counted seven forty five cars on the bridge at that hour, which is far more than usual for a weekday.",
        )
        for (text in examples) {
            for (cap in 20..90) {
                val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = cap)
                assertEquals(text, chunks.joinToString(" "), "text changed at cap $cap")
                for (index in 0 until chunks.size - 1) {
                    val lastToken = chunks[index].substringAfterLast(' ').trim(' ', ',', '.', '!', '?', ';', ':').lowercase()
                    val nextToken = chunks[index + 1].substringBefore(' ').trim(' ', ',', '.', '!', '?', ';', ':').lowercase()
                    assertFalse(
                        isNumberish(lastToken) && isNumberish(nextToken),
                        "cap $cap splits a number phrase: \"${chunks[index]}\" | \"${chunks[index + 1]}\"",
                    )
                }
            }
        }
    }

    /**
     * Ordinary 120-character chunking (no first-chunk cap) must not cut inside a number run either (#2501 review L-c).
     * The sentence has no commas, so it goes through the word packer; the prefix length is swept so a number phrase
     * sits at many positions near the boundary.
     */
    @Test
    fun ordinary_chunking_never_cuts_inside_a_number_run() {
        for (count in 0..60) {
            val text = "word ".repeat(count) + "one million two hundred thousand dollars were paid in full today by the council."
            val chunks = InflectMicroTextFrontend.speechChunks(text)
            assertEquals(text, chunks.joinToString(" "), "text changed at prefix $count")
            for (index in 0 until chunks.size - 1) {
                val lastToken = chunks[index].substringAfterLast(' ').trim(' ', ',', '.', '!', '?', ';', ':').lowercase()
                val nextToken = chunks[index + 1].substringBefore(' ').trim(' ', ',', '.', '!', '?', ';', ':').lowercase()
                assertFalse(
                    isNumberish(lastToken) && isNumberish(nextToken),
                    "prefix $count splits a number phrase: \"${chunks[index]}\" | \"${chunks[index + 1]}\"",
                )
            }
        }
    }

    /**
     * The number-run regex on the JVM. The same probes run on a device (NumberRunRegexDeviceTest) because ICU's `\w`
     * counts "ā" as a word character and the JVM's does not; the letter-or-digit classes make both agree.
     */
    @Test
    fun number_run_probes_match_on_the_jvm() {
        assertEquals(emptyList<String>(), numberRunTexts("The count says 1,234,567 at the last census"))
        assertEquals(emptyList<String>(), numberRunTexts("Please remind me at 7:45 to leave"))
        assertEquals(listOf("fifteen thousand"), numberRunTexts("roughly fifteen thousand people"))
        assertEquals(listOf("fifteen thousand"), numberRunTexts("about fifteen thousand people"))
        assertEquals(emptyList<String>(), numberRunTexts("The bill came to 234,567 dollars"))
        assertEquals(emptyList<String>(), numberRunTexts("ā7 seven"))
        assertEquals(listOf("5 seven"), numberRunTexts("rima 5 seven"))
    }

    private fun numberRunTexts(text: String): List<String> =
        InflectMicroTextFrontend.numberRunRanges(text).map { text.substring(it.first, it.last + 1) }

    @Test
    fun short_replies_within_the_cap_stay_whole() {
        assertEquals(listOf("Sure. Done."), InflectMicroTextFrontend.speechChunks("Sure. Done.", firstChunkMaxChars = cap))
        val sixty = "Sure, I can set that up for you tomorrow. Then I will confirm it."
        assertEquals(listOf(sixty), InflectMicroTextFrontend.speechChunks(sixty, firstChunkMaxChars = cap))
    }

    @Test
    fun without_a_first_chunk_cap_chunking_is_unchanged() {
        val text = "Sure, I can set that up for you tomorrow. Then I will confirm the time and the place once it is saved."

        assertEquals(listOf(text), InflectMicroTextFrontend.speechChunks(text))
    }

    @Test
    fun speech_pieces_cap_only_the_first_piece_when_asked() {
        val text = "Sure, I can set that up for you tomorrow. Then I will confirm the time and the place once it is saved. " +
            "After that I will remind you again the morning before, so nothing is missed at all."

        val capped = InflectMicroTextFrontend.speechPieces(text, false, onSkip = { error(it.message ?: "") }, firstChunkMaxChars = cap) { it }.toList()
        val uncapped = InflectMicroTextFrontend.speechPieces(text, false, onSkip = { error(it.message ?: "") }) { it }.toList()

        assertTrue(capped.first().text.length <= cap, capped.first().text)
        assertTrue(uncapped.first().text.length > cap, uncapped.first().text)
        assertEquals(uncapped.joinToString(" ") { it.text }, capped.joinToString(" ") { it.text })
    }

    @Test
    fun only_the_first_speakable_append_of_a_reply_gets_the_first_chunk_cap() {
        val pending = AtomicBoolean(true)

        assertEquals(cap, InflectMicroTextFrontend.firstSpeechChunkCap(pending, "Hello there, friend."))
        assertNull(InflectMicroTextFrontend.firstSpeechChunkCap(pending, "A second append, which keeps the ordinary size."))
        assertFalse(pending.get())
    }

    @Test
    fun an_append_with_nothing_speakable_does_not_consume_the_first_chunk_cap() {
        val pending = AtomicBoolean(true)

        assertNull(InflectMicroTextFrontend.firstSpeechChunkCap(pending, "   "))
        assertTrue(pending.get(), "a blank append consumed the cap")
        assertEquals(cap, InflectMicroTextFrontend.firstSpeechChunkCap(pending, "Now the real first text."))
    }

    private fun isNumberish(token: String): Boolean {
        if (token.isEmpty()) return false
        if (token.any { it.isDigit() }) return true
        return token in numberTokens
    }

    private companion object {
        val numberTokens = setOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
            "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty", "thirty", "forty",
            "fifty", "sixty", "seventy", "eighty", "ninety", "hundred", "thousand", "million", "billion", "trillion",
            "and", "point",
        )
    }
}
