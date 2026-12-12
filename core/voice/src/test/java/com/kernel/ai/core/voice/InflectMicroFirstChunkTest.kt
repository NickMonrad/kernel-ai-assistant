package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The first speech chunk of a reply is cut at a boundary between 40 and 90 characters (#2505); later chunks keep 120. */
class InflectMicroFirstChunkTest {

    private val cap = InflectMicroTextFrontend.MAX_FIRST_SPEECH_CHUNK_CHARS
    private val min = InflectMicroTextFrontend.MIN_FIRST_SPEECH_CHUNK_CHARS

    @Test
    fun first_chunk_is_cut_at_the_longest_sentence_boundary_within_the_cap() {
        val text = "Sure, I can set that up for you tomorrow. Then I will confirm the time and the place once it is saved."

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = cap)

        assertEquals(
            listOf("Sure, I can set that up for you tomorrow.", "Then I will confirm the time and the place once it is saved."),
            chunks,
        )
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
    fun speech_pieces_cap_only_the_first_chunk_when_asked() {
        val text = "Sure, I can set that up for you tomorrow. Then I will confirm the time and the place once it is saved. " +
            "After that I will remind you again the morning before, so nothing is missed at all."

        val capped = InflectMicroTextFrontend.speechPieces(text, false, onSkip = { error(it.message ?: "") }, firstChunkMaxChars = cap) { it }.toList()
        val uncapped = InflectMicroTextFrontend.speechPieces(text, false, onSkip = { error(it.message ?: "") }) { it }.toList()

        assertTrue(capped.first().text.length <= cap, capped.first().text)
        assertTrue(capped.size > uncapped.size)
        assertTrue(uncapped.first().text.length > cap)
    }
}
