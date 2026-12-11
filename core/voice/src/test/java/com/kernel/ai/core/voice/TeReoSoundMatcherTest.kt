package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TeReoSoundMatcherTest {

    @Test
    fun `longer greetings and their close mishearings map to the list spelling`() {
        val cases = mapOf(
            "tēnā koe" to listOf("tena koe", "tenakoe"),
            "tēnā kōrua" to listOf("tena korua", "tenakorua"),
            "tēnā koutou" to listOf("tena koutou", "tenakoutou"),
            "mōrena" to listOf("morena", "more ena"),
            "ka kite anō" to listOf("ka kite ano", "kakiteano"),
            "nau mai haere mai" to listOf("nau mai haere mai"),
            "pō mārie" to listOf("po marie"),
            "ata mārie" to listOf("ata marie"),
        )
        cases.forEach { (spelling, heard) ->
            heard.forEach { phrase ->
                assertEquals(spelling, TeReoSoundMatcher.correct(phrase), phrase)
            }
        }
    }

    @Test
    fun `a greeting said with other words at the start or end is corrected at that edge only`() {
        assertEquals("Hey Jandal tēnā koe", TeReoSoundMatcher.correct("Hey Jandal tena koe"))
        assertEquals("tēnā koe to you", TeReoSoundMatcher.correct("tena koe to you"))
        assertEquals("Tēnā koe", TeReoSoundMatcher.correct("Tena Koe"))
    }

    @Test
    fun `a greeting followed by a digit is not replaced`() {
        assertEquals("morena 2 eh", TeReoSoundMatcher.correct("morena 2 eh"))
        assertEquals("Car 2 eh", TeReoSoundMatcher.correct("Car 2 eh"))
    }

    @Test
    fun `a single heard word matches only when it is the whole transcript`() {
        assertEquals("mōrena", TeReoSoundMatcher.correct("morena"))
        assertEquals("Hey morena", TeReoSoundMatcher.correct("Hey morena"))
        assertEquals("morena now please", TeReoSoundMatcher.correct("morena now please"))
    }

    @Test
    fun `the heard capital letter is kept on the replacement`() {
        assertEquals("Mōrena", TeReoSoundMatcher.correct("Morena"))
        assertEquals("Tēnā koe", TeReoSoundMatcher.correct("Tena Koe"))
    }

    @Test
    fun `the issue near-miss list stays unchanged`() {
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
            "Call Tina Correa",
            "Text Teena Corey",
            "Message Tana Correa",
            "Tina Correa called",
            "Tina Korea",
            "Kick Kate Ann no",
            "Ten neck out too I",
        ).forEach { phrase ->
            assertEquals(phrase, TeReoSoundMatcher.correct(phrase), phrase)
        }
    }

    @Test
    fun `every Opus probe stays unchanged`() {
        listOf(
            // Function words and English phrases that sound like greetings
            "Where are my keys?",
            "where are you",
            "Here are the results",
            "Check a flight to Auckland",
            "Cook a chicken",
            "Kick a ball",
            "Carry a bag",
            "Nice car eh",
            "Get in the car eh",
            "call Kerry a",
            "Check it now",
            "Can you check it now",
            "cook it on low",
            "kick it in",
            "any more",
            "On her a",
            "error a",
            "a tamari",
            "tenor kiwi",
            // Names
            "Call Marina",
            "Ask Marina",
            "Marina Bay Sands",
            "Marina",
            "Mariana",
            "Moreno",
            "Merino wool socks",
            "Text Tanaka",
            "Tanaka",
            "Tenaka",
            "Tamara",
            "Paul Murray",
            "Pomare",
        ).forEach { phrase ->
            assertEquals(phrase, TeReoSoundMatcher.correct(phrase), phrase)
        }
    }

    @Test
    fun `twenty common English two-word openers stay unchanged`() {
        listOf(
            "Good morning",
            "Can you",
            "What is",
            "How are",
            "Tell me",
            "Turn on",
            "Turn off",
            "Set alarm",
            "Open maps",
            "Play music",
            "Hey there",
            "Thank you",
            "Please call",
            "Send text",
            "Remind me",
            "Show me",
            "What time",
            "Where is",
            "Who is",
            "Give me",
        ).forEach { phrase ->
            assertEquals(phrase, TeReoSoundMatcher.correct(phrase), phrase)
        }
    }

    @Test
    fun `twenty common first names stay unchanged`() {
        listOf(
            "Sarah",
            "James",
            "Emma",
            "Liam",
            "Olivia",
            "Noah",
            "Ava",
            "Jack",
            "Chloe",
            "Oscar",
            "Grace",
            "Ethan",
            "Mia",
            "Lucas",
            "Ruby",
            "Henry",
            "Lily",
            "Isaac",
            "Amelia",
            "Hugo",
        ).forEach { phrase ->
            assertEquals(phrase, TeReoSoundMatcher.correct(phrase), phrase)
        }
    }

    @Test
    fun `a match in the middle of a sentence is ignored`() {
        assertEquals("Please say tena coy to the group", TeReoSoundMatcher.correct("Please say tena coy to the group"))
        assertEquals("I want to say tena koe to you", TeReoSoundMatcher.correct("I want to say tena koe to you"))
    }

    @Test
    fun `empty and blank transcripts are returned unchanged`() {
        assertEquals("", TeReoSoundMatcher.correct(""))
        assertEquals("   ", TeReoSoundMatcher.correct("   "))
    }

    @Test
    fun `a transcript that is only a greeting is corrected, and a correct one is unchanged`() {
        assertEquals("tēnā koe", TeReoSoundMatcher.correct("tena koe"))
        assertEquals("nau mai haere mai", TeReoSoundMatcher.correct("nau mai haere mai"))
        assertEquals("kia ora", TeReoSoundMatcher.correct("kia ora"))
    }

    @Test
    fun `phonetic keys keep h and w and each vowel, and fold c, q, ph and wh`() {
        assertEquals("tenakoe", TeReoSoundMatcher.phoneticKey("tēnā koe"))
        assertEquals("kakiteano", TeReoSoundMatcher.phoneticKey("ka kite anō"))
        assertEquals("kahere", TeReoSoundMatcher.phoneticKey("kahere"))
        assertEquals("kok", TeReoSoundMatcher.phoneticKey("cook"))
        assertEquals("fai", TeReoSoundMatcher.phoneticKey("phai"))
        assertEquals("wai", TeReoSoundMatcher.phoneticKey("whai"))
    }

    @Test
    fun `a long transcript is handled in well under a second on average`() {
        // Loose bound on purpose: this guards against a pathological slowdown, not a precise budget.
        val transcript = "hey jandal can you tell me about the weather today ".repeat(40) + "tena koe"
        repeat(20) { TeReoSoundMatcher.correct(transcript) }
        val calls = 200
        val start = System.nanoTime()
        repeat(calls) { TeReoSoundMatcher.correct(transcript) }
        val averageMs = (System.nanoTime() - start).toDouble() / calls / 1_000_000.0
        assertTrue(averageMs < 5.0, "average $averageMs ms per call")
        assertEquals(
            "hey jandal can you tell me about the weather today ".repeat(40) + "tēnā koe",
            TeReoSoundMatcher.correct(transcript),
        )
    }
}
