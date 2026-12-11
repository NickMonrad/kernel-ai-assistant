package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TeReoSoundMatcherTest {

    @Test
    fun `each greeting and its typical mishearings map to the list spelling`() {
        val cases = mapOf(
            "tēnā koe" to listOf("tenor key", "tena coy", "tenakoe", "tenah koe"),
            "tēnā kōrua" to listOf("tina korua", "tenor cora"),
            "tēnā koutou" to listOf("tenakoto", "tena koutou"),
            "kia ora" to listOf("key ora", "kia ora"),
            "kia ora koutou" to listOf("key ora koutou", "sharakoto", "kia ora koutou"),
            "mōrena" to listOf("more ena", "mora ena", "moreina"),
            "ata mārie" to listOf("ata marie", "ata mari"),
            "pō mārie" to listOf("poor marie", "po marie"),
            "nau mai haere mai" to listOf("nau mai haere mai"),
            "ka kite anō" to listOf("car kitty anno", "kakiteano", "ka kite ano", "ka kite anno"),
            "e noho rā" to listOf("e noho ra", "e no ho ra"),
            "haere rā" to listOf("fair a raw", "hair a raw", "haere ra"),
            "kia kaha" to listOf("key a kaha", "kia kaha"),
        )
        cases.forEach { (spelling, heard) ->
            heard.forEach { phrase ->
                assertEquals(spelling, TeReoSoundMatcher.correct(phrase), phrase)
            }
        }
    }

    @Test
    fun `a greeting said with other words at the start or end is corrected at that edge only`() {
        assertEquals("Hey Jandal tēnā koe", TeReoSoundMatcher.correct("Hey Jandal tenor key"))
        assertEquals("tēnā koe to you", TeReoSoundMatcher.correct("tenor key to you"))
        assertEquals("the ka kite anō", TeReoSoundMatcher.correct("the car kitty anno"))
    }

    @Test
    fun `the heard capital letter is kept on the replacement`() {
        assertEquals("Tēnā koe", TeReoSoundMatcher.correct("Tenor Key"))
        assertEquals("Kia ora Jandal", TeReoSoundMatcher.correct("Key ora Jandal"))
    }

    @Test
    fun `the English near-miss list stays unchanged`() {
        listOf(
            "tenner",
            "kiddo",
            "car kit",
            "care water",
            "keyword",
            "Kia car",
            "more and more",
            "hair raw",
            "the tenor sang",
            "good morning",
            "see you later",
            "Hi Jandal",
            "tenant key",
            "the car kitty",
            "Hey Jandal kiddo",
            "Kiara",
            "Moana",
        ).forEach { phrase ->
            assertEquals(phrase, TeReoSoundMatcher.correct(phrase), phrase)
        }
    }

    @Test
    fun `a match in the middle of a sentence is ignored`() {
        assertEquals("Please say tena coy to the group", TeReoSoundMatcher.correct("Please say tena coy to the group"))
        assertEquals("I want to say kia ora to you", TeReoSoundMatcher.correct("I want to say kia ora to you"))
    }

    @Test
    fun `empty and blank transcripts are returned unchanged`() {
        assertEquals("", TeReoSoundMatcher.correct(""))
        assertEquals("   ", TeReoSoundMatcher.correct("   "))
    }

    @Test
    fun `a transcript that is only a greeting is corrected, and a correct one is unchanged`() {
        assertEquals("tēnā koe", TeReoSoundMatcher.correct("tena koe"))
        assertEquals("tēnā koe", TeReoSoundMatcher.correct("tenor key"))
        assertEquals("kia ora", TeReoSoundMatcher.correct("kia ora"))
        assertEquals("nau mai haere mai", TeReoSoundMatcher.correct("nau mai haere mai"))
    }

    @Test
    fun `phonetic keys fold macrons, c and k, ph and f, and vowels`() {
        assertEquals(TeReoSoundMatcher.phoneticKey("tēnā koe"), TeReoSoundMatcher.phoneticKey("tena coy"))
        assertEquals(TeReoSoundMatcher.phoneticKey("ka kite anō"), TeReoSoundMatcher.phoneticKey("kakiteano"))
        assertEquals(TeReoSoundMatcher.phoneticKey("haere rā"), TeReoSoundMatcher.phoneticKey("fair a raw"))
        assertEquals(TeReoSoundMatcher.phoneticKey("mōrena"), TeReoSoundMatcher.phoneticKey("more ena"))
    }

    @Test
    fun `one call on a long transcript takes well under a millisecond`() {
        val transcript = "hey jandal can you tell me about the weather today ".repeat(40) + "tena coy"
        repeat(100) { TeReoSoundMatcher.correct(transcript) }
        val calls = 500
        val start = System.nanoTime()
        repeat(calls) { TeReoSoundMatcher.correct(transcript) }
        val averageMs = (System.nanoTime() - start).toDouble() / calls / 1_000_000.0
        assertTrue(averageMs < 1.0, "average $averageMs ms per call")
        assertEquals(
            "hey jandal can you tell me about the weather today ".repeat(40) + "tēnā koe",
            TeReoSoundMatcher.correct(transcript),
        )
    }
}
