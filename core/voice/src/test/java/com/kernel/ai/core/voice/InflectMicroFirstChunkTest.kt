package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The first speech chunk of a reply is cut at a short boundary (#2505); later chunks keep the ordinary size. */
class InflectMicroFirstChunkTest {

    @Test
    fun first_chunk_is_cut_at_the_longest_sentence_boundary_within_the_cap() {
        val text = "Sure, I can set that up for you tomorrow. Then I will confirm the time and the place once it is saved."

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = 70)

        assertEquals(
            listOf("Sure, I can set that up for you tomorrow.", "Then I will confirm the time and the place once it is saved."),
            chunks,
        )
    }

    @Test
    fun first_chunk_prefers_the_longest_clause_boundary_that_fits() {
        val text = "one two three four five, six seven eight nine ten, eleven twelve thirteen fourteen fifteen"

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = 25)

        assertEquals("one two three four five,", chunks.first())
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun first_chunk_never_exceeds_the_cap_and_the_rest_keeps_the_ordinary_size() {
        val text = (1..30).joinToString(" ") { "Clause $it is here, and it goes on." }

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = 70)

        assertTrue(chunks.first().length <= 70, chunks.first())
        assertTrue(chunks.drop(1).all { it.length <= InflectMicroTextFrontend.MAX_SPEECH_CHUNK_CHARS }, "later chunks")
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun first_chunk_falls_back_to_a_word_boundary_only_when_no_punctuation_fits() {
        val text = "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron pi rho sigma tau"

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = 30)

        assertTrue(chunks.first().length in 21..30, chunks.first())
        assertTrue(chunks.first().split(' ').all { it in text.split(' ') }, "first chunk splits a word")
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun first_chunk_never_splits_inside_a_number_phrase() {
        val text = "Cost is one million, two hundred thousand dollars for the new office block."

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = 20)

        assertEquals("Cost is", chunks.first())
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun first_chunk_never_splits_between_digits() {
        val text = "Flat 3, 45 is free and the rest of the reply goes here today."

        val chunks = InflectMicroTextFrontend.speechChunks(text, firstChunkMaxChars = 10)

        assertEquals("Flat 3, 45", chunks.first())
    }

    @Test
    fun text_within_the_first_chunk_cap_stays_one_chunk() {
        assertEquals(listOf("Sure. Done."), InflectMicroTextFrontend.speechChunks("Sure. Done.", firstChunkMaxChars = 70))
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

        val capped = InflectMicroTextFrontend.speechPieces(text, false, onSkip = { error(it.message ?: "") }, firstChunkMaxChars = 70) { it }.toList()
        val uncapped = InflectMicroTextFrontend.speechPieces(text, false, onSkip = { error(it.message ?: "") }) { it }.toList()

        assertTrue(capped.first().text.length <= 70, capped.first().text)
        assertTrue(capped.size > uncapped.size)
        assertTrue(uncapped.first().text.length > 70)
    }
}
