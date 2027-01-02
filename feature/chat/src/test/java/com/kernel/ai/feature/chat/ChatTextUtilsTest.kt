package com.kernel.ai.feature.chat

import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import com.kernel.ai.core.inference.JandalPersona
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import com.kernel.ai.core.skills.SettingsAction
import com.kernel.ai.core.skills.SettingsDeepLink
import com.kernel.ai.core.skills.SkillResult
import org.junit.jupiter.params.provider.ValueSource

/**
 * Unit tests for ChatTextUtils — stripMarkdown, looksLikeAnaphora,
 * looksLikeToolConfirmation, and looksLikeToolQuery.
 *
 * Run with: ./gradlew :feature:chat:test --tests "*.ChatTextUtilsTest"
 */
class ChatTextUtilsTest {

    private val sampleEntries = listOf(
        JandalPersona.NzTruthEntry(
            id = "nz_141",
            term = "Wharepaku",
            category = "culture",
            definition = "The te reo Māori term for toilet, restroom, bathroom, or lavatory.",
            triggerContext = "When the user asks about wharepaku, bathroom, toilet, or restroom",
            vibeLevel = 3,
            vectorText = "Wharepaku. Toilet. Restroom. Bathroom. Lavatory. Loo.",
            metadataJson = """{}""",
        ),
        JandalPersona.NzTruthEntry(
            id = "nz_142",
            term = "Chocka",
            category = "culture",
            definition = "Chocka (or chock-a-block) is a Kiwi colloquialism meaning full, packed, or crowded. Common usage: 'the pub was chocka', 'my schedule is chocka', or 'the car is chocka with gear'. Derived from nautical terminology where a block-and-tackle rig is fully extended ('chock-a-block').",
            triggerContext = "When the user asks about chocka, chock-a-block, or New Zealand slang",
            vibeLevel = 2,
            vectorText = "Chocka. Chock-a-block. Full. Packed. Crowded. Kiwi colloquialism. New Zealand slang. Nautical origin.",
            metadataJson = """{}""",
        ),
        JandalPersona.NzTruthEntry(
            id = "nz_143",
            term = "Taniwha",
            category = "culture",
            definition = "Taniwha are beings in Māori oral traditions associated with particular places and genealogies. Accounts and roles vary by iwi, hapū, and rohe; some are kaitiaki, while others are dangerous or adversarial.",
            triggerContext = "When the user asks about taniwha or a specific Māori oral tradition, place, or kaitiaki",
            vibeLevel = 4,
            vectorText = "Taniwha. Māori oral traditions. Place and whakapapa. Iwi, hapū, rohe. Kaitiaki. Guardian. Dangerous or adversarial being.",
            metadataJson = """{}""",
        ),
        JandalPersona.NzTruthEntry(
            id = "nz_144",
            term = "Kumara",
            category = "culture",
            definition = "Kumara (sweet potato) is a root vegetable brought to Aotearoa by early Māori. It's a staple of both traditional Māori hāngī and the classic Kiwi Sunday roast. Varieties include red (Owairaka), gold (Toka Toka), and orange (Beauregard). It holds significant cultural importance in New Zealand.",
            triggerContext = "When the user asks about kumara, sweet potato, hāngī, or traditional Māori food",
            vibeLevel = 3,
            vectorText = "Kumara. Sweet potato. Māori food. Hāngī. Sunday roast. New Zealand. Aotearoa. Owairaka. Toka Toka. Beauregard. Root vegetable.",
            metadataJson = """{}""",
        ),
        JandalPersona.NzTruthEntry(
            id = "nz_009",
            term = "Nek Minnit",
            category = "meme",
            definition = "A New Zealand meme about an abrupt, often comic change of events, made famous by Levi Hawken's viral scooter video. Kiwis use it to set up a sudden comic twist, e.g. 'Left my scooter outside the dairy. Nek minnit, gone.'",
            triggerContext = "When the user says 'nek minnit' or describes leaving something unattended and something goes wrong.",
            vibeLevel = 4,
            vectorText = "Nek minnit. Levi Hawken. Scooter meme. Sudden change.",
            metadataJson = """{}""",
        ),
        JandalPersona.NzTruthEntry(
            id = "nz_010",
            term = "Monique says you're dumb for even asking",
            category = "meme",
            definition = "A line from the 2011 NZTA Ghost Chips drink-driving ad, used as a cheeky comeback to a silly question.",
            triggerContext = "When the user mentions Monique or makes a harmless mistake, respond with the quoted catchphrase and Kiwi flair.",
            vibeLevel = 2,
            vectorText = "Monique says you're dumb for even asking. Ghost Chips NZTA ad 2011.",
            metadataJson = """{}""",
        ),
        JandalPersona.NzTruthEntry(
            id = "nz_098",
            term = "Dairy",
            category = "daily_life",
            definition = "A small neighbourhood shop, also called a corner store or convenience store.",
            triggerContext = "When the user asks about a New Zealand dairy shop.",
            vibeLevel = 2,
            vectorText = "Dairy. Corner store. Convenience store. New Zealand shop.",
            metadataJson = """{}""",
        ),
        JandalPersona.NzTruthEntry(
            id = "nz_033",
            term = "The Haka",
            category = "te_ao_maori",
            definition = "Haka is a Māori performance tradition with many forms for different occasions; it is not only a war dance. Ka Mate, performed by the All Blacks, is one internationally recognised haka, not the sole form.",
            triggerContext = "When discussing rugby, challenges, or Māori performance art.",
            vibeLevel = 2,
            vectorText = "Haka. Māori performance. Many forms and occasions. Ka Mate. All Blacks pre-match. Rugby.",
            metadataJson = """{}""",
        ),
        JandalPersona.NzTruthEntry(
            id = "nz_126",
            term = "Eh",
            category = "slang",
            definition = "A sentence-final New Zealand English tag inviting agreement or confirmation.",
            triggerContext = "When the user asks about sentence-final eh.",
            vibeLevel = 1,
            vectorText = "Eh. Aye. Sentence-final tag. Agreement. Confirmation.",
            metadataJson = """{}""",
        ),
        JandalPersona.NzTruthEntry(
            id = "nz_145",
            term = "Yeah nah",
            category = "nz_slang",
            definition = "An informal expression for polite disagreement or hesitation.",
            triggerContext = "When the user asks about yeah nah.",
            vibeLevel = 2,
            vectorText = "Yeah nah. Yeah-nah. Polite disagreement. Soft refusal.",
            metadataJson = """{}""",
        ),
        JandalPersona.NzTruthEntry(
            id = "nz_139",
            term = "Bugger",
            category = "slang",
            definition = "A common mild exclamation expressing frustration, sympathy, or disappointment.",
            triggerContext = "When the user asks what bugger means.",
            vibeLevel = 3,
            vectorText = "Bugger. Bugger! Oh bugger. Bugger that. Kiwi exclamation.",
            metadataJson = """{}""",
        ),
    )

    // ═════════════════════════════════════════════════════════════════════════
    // STRIP MARKDOWN
    // ═════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("stripMarkdown")
    inner class StripMarkdownTests {

        @Test
        fun removesBold() {
            assertEquals("hello world", stripMarkdown("**hello** world"))
            assertEquals("hello world", stripMarkdown("hello **world**"))
            assertEquals("hello world", stripMarkdown("**hello world**"))
        }

        @Test
        fun removesItalic() {
            assertEquals("hello world", stripMarkdown("*hello* world"))
            assertEquals("hello world", stripMarkdown("hello *world*"))
        }

        @Test
        fun removesInlineCodeAndPreservesContent() {
            assertEquals("Use foo() to call", stripMarkdown("Use `foo()` to call"))
        }

        @Test
        fun removesHeaders() {
            assertEquals("Hello", stripMarkdown("# Hello"))
            assertEquals("Hello", stripMarkdown("## Hello"))
            assertEquals("Hello", stripMarkdown("### Hello"))
        }

        @Test
        fun removesLinks() {
            assertEquals("Click here", stripMarkdown("[Click here](https://example.com)"))
        }

        @Test
        fun trimsWhitespace() {
            assertEquals("hello", stripMarkdown("  hello  "))
        }

        @Test
        fun returnsPlainTextUnchanged() {
            assertEquals("hello world", stripMarkdown("hello world"))
        }
    }

    @Nested
    @DisplayName("chat speech normalization")
    inner class ChatSpeechNormalizationTests {

        @Test
        fun `applies scoped pronunciation overrides for chat speech`() {
            assertEquals(
                "Keeorah and moh-reh-nah",
                normalizeChatTextForSpeech("Kia ora and mōrena"),
            )
            assertEquals(
                "moh-reh-nah everyone",
                normalizeChatTextForSpeech("morena everyone"),
            )
        }

        @Test
        fun `normalises standalone aye to the spoken letter A`() {
            assertEquals(
                "A, sounds good",
                normalizeChatTextForSpeech("Aye, sounds good"),
            )
            assertEquals(
                "Maybe A means yes",
                normalizeChatTextForSpeech("Maybe aye means yes"),
            )
            assertEquals(
                "A, A A CAPTAIN",
                normalizeChatTextForSpeech("AYE, AYE AYE CAPTAIN"),
            )
            assertEquals(
                "ayes stay unchanged",
                normalizeChatTextForSpeech("ayes stay unchanged"),
            )
            assertEquals(
                "aye-aye unchanged",
                normalizeChatTextForSpeech("aye-aye unchanged"),
            )
        }

        @Test
        fun `weather card through chat speech spells out degrees and drops card separators`() {
            val card = "☀️ Oakland — 11°C · Clear sky\n🌡 Today: H:17°C / L:10°C\n💧 Humidity: 92%"
            val result = normalizeChatTextForSpeech(card)
            assertTrue(result.contains("11 degrees"), "degrees spelled out, got: $result")
            assertTrue(result.contains("high 17"), "high read out, got: $result")
            assertTrue(result.contains("low 10"), "low read out, got: $result")
            assertFalse(result.contains("·") || result.contains("/") || result.contains("|"), "separators removed, got: $result")
            assertFalse(result.contains(".."), "no doubled full stop, got: $result")
        }

        @Test
        fun `converts bullet list breaks into speakable sentence pauses`() {
            assertEquals(
                "apples. bread",
                normalizeChatTextForSpeech("- apples\n- bread"),
            )
            assertEquals(
                "First thought. Second thought",
                normalizeChatTextForSpeech("First thought\n\nSecond thought"),
            )
        }

        @Test
        fun `strips inline unicode bullet characters that would be vocalised as dot`() {
            // • between items is a card separator, so it becomes a comma pause rather than being read as "dot"
            assertEquals(
                "apples, bread, oranges",
                normalizeChatTextForSpeech("apples • bread • oranges"),
            )
            // Triangular bullet
            assertEquals(
                "item one. item two",
                normalizeChatTextForSpeech("item one\n‣ item two"),
            )
            // White bullet ◦
            assertEquals(
                "first. second",
                normalizeChatTextForSpeech("first\n◦ second"),
            )
        }

        @Test
        fun `converts numbered list items into sentence-break pauses`() {
            assertEquals(
                "Maintain a schedule. Create a routine. Optimise your environment",
                normalizeChatTextForSpeech("1.  Maintain a schedule\n2.  Create a routine\n3.  Optimise your environment"),
            )
        }

        @Test
        fun `strips leading numbered marker at start of text`() {
            assertEquals(
                "Maintain a schedule. Create a routine",
                normalizeChatTextForSpeech("1. Maintain a schedule\n2. Create a routine"),
            )
        }

        @Test
        fun `colons followed by numbered list do not produce double dot artifact`() {
            // "big cats:\n1. Tigers" → colon→". " and \n1.→". " both fire; must dedup to single "."
            assertEquals(
                "big cats. Tigers",
                normalizeChatTextForSpeech("big cats:\n1. Tigers"),
            )
        }

        @Test
        fun `standalone asterisk divider is stripped and not vocalised as dot`() {
            // LLM outputs *** as a thematic break; stripMarkdown reduces *** → * (italic middle char);
            // the lone * must then be silently removed rather than passed to espeak as "dot".
            assertEquals("", normalizeChatTextForSpeech("***"))
            assertEquals("", normalizeChatTextForSpeech("*"))
            assertEquals("", normalizeChatTextForSpeech("---"))
        }

        @Test
        fun `standalone asterisk divider between sections is stripped`() {
            // Full essay pattern: paragraph, blank line, ***, blank line, next section.
            val input = "Comparing big cats is fascinating.\n\n***\n\nThe Big Cat Family Tree"
            val result = normalizeChatTextForSpeech(input)
            assertFalse(result.contains("*"), "Asterisk divider must not appear in speech text, got: $result")
            assertTrue(result.contains("Comparing big cats is fascinating"), "Preceding text must be preserved")
            assertTrue(result.contains("The Big Cat Family Tree"), "Following text must be preserved")
        }

        @Test
        fun `numbered section header after sentence does not produce double dot`() {
            // "habitat.\n\n1. Tigers" — sentence ends with period, then numbered header follows;
            // compound transform must not yield ".." which espeak reads as "dot Tigers".
            val result = normalizeChatTextForSpeech("Their habitat.\n\n1. Tigers vs. Lions")
            assertFalse(result.contains(".."), "Double period must be collapsed, got: $result")
            assertFalse(result.startsWith("dot", ignoreCase = true), "Must not start with 'dot', got: $result")
            assertTrue(result.contains("Tigers vs. Lions"), "Section content must be preserved, got: $result")
        }

        @Test
        fun `leading period at start of normalised text is stripped`() {
            // Chunk starting with ". Tigers" (period injected by compound transforms) must not
            // be read by espeak-ng as "dot Tigers".
            assertEquals(
                "Tigers",
                normalizeChatTextForSpeech(". Tigers"),
            )
        }

        @Test
        fun `converts non-numeric colons into sentence-break pauses`() {
            assertEquals(
                "Bedtime Routine. Predictability is key",
                normalizeChatTextForSpeech("Bedtime Routine: Predictability is key"),
            )
        }

        @Test
        fun `preserves colons in times and ratios`() {
            val result = normalizeChatTextForSpeech("Meet at 7:30 PM, ratio 4:1")
            assertTrue(result.contains("7:30"), "Time colons should be preserved, got: $result")
            assertTrue(result.contains("4:1"), "Ratio colons should be preserved, got: $result")
        }

        @Test
        fun `bare urls are not spoken, scheme and all (#2041)`() {
            assertEquals("See for details", normalizeChatTextForSpeech("See https://example.com for details"))
            assertEquals("Visit for more", normalizeChatTextForSpeech("Visit http://docs.kernel.ai for more"))
        }

        @Test
        fun `a non-web scheme keeps its colon-slash-slash so it is not split at the colon`() {
            assertEquals("Fetch ftp://files.example.org", normalizeChatTextForSpeech("Fetch ftp://files.example.org"))
        }

        @Test
        fun `converts em and en dashes into comma pauses`() {
            assertEquals(
                "a warm bath, like a story, signals bedtime",
                normalizeChatTextForSpeech("a warm bath—like a story—signals bedtime"),
            )
        }

        // ── #912 fraction and unit abbreviation normalization ──────────────────

        @Test
        fun `bullet with quarter fraction — no minus or slash`() {
            val result = normalizeChatTextForSpeech("- 1/4 cup breadcrumbs")
            assertFalse(result.contains("minus"), "should not contain 'minus', got: $result")
            assertFalse(result.contains("/"), "should not contain '/', got: $result")
            assertTrue(result.contains("quarter"), "should contain 'quarter', got: $result")
        }

        @Test
        fun `bullet with half fraction and tsp abbreviation`() {
            val result = normalizeChatTextForSpeech("- 1/2 tsp garlic")
            assertTrue(result.contains("half"), "should contain 'half', got: $result")
            assertTrue(result.contains("teaspoon"), "should contain 'teaspoon', got: $result")
        }

        @Test
        fun `bullet with three quarters fraction`() {
            val result = normalizeChatTextForSpeech("- 3/4 cup")
            assertTrue(result.contains("three quarters"), "should contain 'three quarters', got: $result")
        }

        @Test
        fun `mixed number one and a half cups`() {
            val result = normalizeChatTextForSpeech("1 1/2 cups")
            assertTrue(result.contains("and a half"), "should contain 'and a half', got: $result")
            assertFalse(result.contains("/"), "should not contain '/', got: $result")
        }

        @Test
        fun `unicode half cup`() {
            val result = normalizeChatTextForSpeech("½ cup")
            assertTrue(result.contains("half"), "should contain 'half', got: $result")
        }

        @Test
        fun `fraction before month name is not converted — date guard`() {
            val result = normalizeChatTextForSpeech("meeting on 2/3 May")
            assertFalse(result.contains("two thirds"), "should not convert date fraction, got: $result")
        }

        @Test
        fun `fraction before lowercase month name is not converted — date guard`() {
            val result = normalizeChatTextForSpeech("meeting on 2/3 may")
            assertFalse(result.contains("two thirds"), "should not convert date fraction, got: $result")
        }

        @Test
        fun `fraction before lowercase full month is not converted — date guard`() {
            val result = normalizeChatTextForSpeech("deadline 1/2 january")
            assertFalse(result.contains("half"), "should not convert date fraction, got: $result")
        }

        @Test
        fun `fraction in dd-mm-yyyy format is not converted — date guard`() {
            val result = normalizeChatTextForSpeech("deadline 2/3/2024")
            assertFalse(result.contains("two thirds"), "should not convert date fraction, got: $result")
        }

        @Test
        fun `TSP all-caps acronym is not converted to teaspoon`() {
            val result = normalizeChatTextForSpeech("TSP contribution limits")
            assertFalse(result.contains("teaspoon"), "should not convert acronym TSP, got: $result")
        }
    }

    @Nested
    @DisplayName("streaming speech chunking")
    inner class StreamingSpeechChunkingTests {

        @Test
        fun `adds a soft pause when chunking on whitespace for early streaming`() {
            val buffer = StringBuilder(
                "Kia ora this chunk should break on whitespace so the voice has a short pause before continuing",
            )

            val chunk = popNextStreamingSpeechChunk(
                buffer = buffer,
                minChunkLength = 24,
                preferredChunkLength = 48,
            )

            assertTrue(chunk?.startsWith("Keeorah this chunk should break on whitespace") == true)
            assertTrue(chunk?.endsWith(",") == true)
            assertTrue(buffer.isNotEmpty())
        }

        @Test
        fun `NZ and AU street and place abbreviations do not end a chunk`() {
            val buffer = StringBuilder(
                "Walk up the slopes of Mt. Ruapehu before lunch. Then head down the Great North Rd. to the cafe.",
            )

            val first = popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 10, preferredChunkLength = 200)
            val second = popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 10, preferredChunkLength = 200)

            assertEquals("Walk up the slopes of Mount Ruapehu before lunch.", first)
            assertEquals("Then head down the Great North Rd. to the cafe.", second)
        }

        @Test
        fun `no is not an abbreviation so it still ends a chunk`() {
            val buffer = StringBuilder("The answer is no. Then we leave the house now.")

            val chunk = popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 10, preferredChunkLength = 200)

            assertEquals("The answer is no.", chunk)
        }

        @Test
        fun `abbreviation after an opening bracket or quote does not end a chunk`() {
            val bracketed = StringBuilder("Ask (Dr. Smith) today. Then leave now.")
            val quoted = StringBuilder("The sign read \"Mt. Ruapehu\" today. Then leave now.")

            assertEquals(
                "Ask (Dr. Smith) today.",
                popNextStreamingSpeechChunk(buffer = bracketed, minChunkLength = 10, preferredChunkLength = 200),
            )
            assertEquals(
                "The sign read \"Mount Ruapehu\" today.",
                popNextStreamingSpeechChunk(buffer = quoted, minChunkLength = 10, preferredChunkLength = 200),
            )
        }

        @Test
        fun `a capital initial that closes a sentence ends a chunk`() {
            val buffer = StringBuilder("Visit the U.S. Meanwhile, rest here now.")

            val chunk = popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 10, preferredChunkLength = 200)

            assertEquals("Visit the U.S.", chunk)
        }

        @Test
        fun `a single capital initial that closes a sentence ends a chunk`() {
            val buffer = StringBuilder("Choose option B. Then rest here now.")

            val chunk = popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 10, preferredChunkLength = 200)

            assertEquals("Choose option B.", chunk)
        }

        @Test
        fun `initials inside a name do not split the name`() {
            val buffer = StringBuilder("Read J. R. R. Tolkien today. Then rest here now.")

            val chunk = popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 10, preferredChunkLength = 200)

            assertEquals("Read J. R. R. Tolkien today.", chunk)
        }

        @Test
        fun `forced final chunk adds sentence punctuation when missing`() {
            assertEquals(
                "moh-reh-nah everyone.",
                finalizeChatTextForSpeech("morena everyone"),
            )
        }

        @Test
        fun `strong punctuation boundary keeps existing sentence ending`() {
            val buffer = StringBuilder("Kia ora everyone. Here is the second sentence")

            val chunk = popNextStreamingSpeechChunk(
                buffer = buffer,
                minChunkLength = 10,
                preferredChunkLength = 24,
            )

            assertEquals("Keeorah everyone.", chunk)
        }
    }

    @Nested
    @DisplayName("streaming speech chunking keeps structured values whole")
    inner class StreamingSpeechStructuredValueTests {

        /** Feeds [text] one character at a time, popping after each append like the token stream does. */
        private fun streamChunks(text: String, minChunkLength: Int, preferredChunkLength: Int): List<String> {
            val buffer = StringBuilder()
            val chunks = mutableListOf<String>()
            fun drain(force: Boolean) {
                while (true) {
                    chunks += popNextStreamingSpeechChunk(
                        buffer = buffer,
                        minChunkLength = minChunkLength,
                        preferredChunkLength = preferredChunkLength,
                        force = force,
                    ) ?: break
                }
            }
            text.forEach { char ->
                buffer.append(char)
                drain(force = false)
            }
            drain(force = true)
            return chunks
        }

        /** Pops chunks from a fully buffered [text], like per-message playback does. */
        private fun bufferedChunks(text: String, minChunkLength: Int, preferredChunkLength: Int): List<String> {
            val buffer = StringBuilder(text)
            val chunks = mutableListOf<String>()
            while (buffer.isNotBlank()) {
                chunks += popNextStreamingSpeechChunk(
                    buffer = buffer,
                    minChunkLength = minChunkLength,
                    preferredChunkLength = preferredChunkLength,
                    force = buffer.length < minChunkLength,
                ) ?: break
            }
            if (buffer.isNotBlank()) chunks += finalizeChatTextForSpeech(buffer.toString())
            return chunks
        }

        private fun assertValueSpokenWhole(chunks: List<String>, value: String) {
            assertTrue(chunks.any { it.contains(value) }, "Expected \"$value\" whole in one chunk, got: $chunks")
        }

        @ParameterizedTest(name = "streamed \"{0}\" stays whole")
        @ValueSource(strings = ["8:00", "\$1,200", "7:30 a.m.", "7:30 pm", "\$49.95", "NZ\$20.50", "US\$1,250.75", "3.14159", "12,500"])
        fun `streamed value is never split across chunks at any position`(value: String) {
            // Slide the value across the chunk limit so every split point inside it is exercised.
            for (padding in 0..20) {
                val text = "Okay ${"x".repeat(padding)} the answer is $value and that is the end of it"
                for ((min, preferred) in listOf(8 to 16, 10 to 24, 16 to 32, 24 to 48)) {
                    assertValueSpokenWhole(streamChunks(text, min, preferred), value)
                    assertValueSpokenWhole(bufferedChunks(text, min, preferred), value)
                }
            }
        }

        @Test
        fun `clock time at the length limit splits at the whitespace before it`() {
            val buffer = StringBuilder("Your alarm is set for 8:00 tomorrow morning")

            val chunk = popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 10, preferredChunkLength = 26)

            assertEquals("Your alarm is set for,", chunk)
            assertEquals("8:00 tomorrow morning", buffer.toString())
        }

        @Test
        fun `comma-grouped price is not split on its comma`() {
            val buffer = StringBuilder("The laptop costs \$1,200 before the discount")

            val chunk = popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 10, preferredChunkLength = 22)

            assertEquals("The laptop costs,", chunk)
            assertTrue(buffer.startsWith("\$1,200"), "buffer was: $buffer")
        }

        @Test
        fun `meridiem is not separated from its time`() {
            val buffer = StringBuilder("The meeting starts at 7:30 a.m. in the hall")

            val chunk = popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 10, preferredChunkLength = 28)

            assertEquals("The meeting starts at,", chunk)
            assertTrue(buffer.startsWith("7:30 a.m."), "buffer was: $buffer")
        }

        @Test
        fun `decimal price at the end of the stream buffer waits for more text`() {
            val buffer = StringBuilder("Today the special offer price is \$49.")

            assertNull(popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 10, preferredChunkLength = 200))

            buffer.append("95 for members.")
            assertEquals(
                "Today the special offer price is \$49.95 for members.",
                popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 10, preferredChunkLength = 200),
            )
        }

        @Test
        fun `ordinary long sentence still chunks on whitespace and sentence ends`() {
            val text = "This is a perfectly normal long sentence with no numbers in it at all, " +
                "and it keeps going for a while so the chunker has to split it somewhere sensible. " +
                "Then a second sentence follows."

            val chunks = bufferedChunks(text, minChunkLength = 24, preferredChunkLength = 48)

            assertEquals(
                listOf(
                    "This is a perfectly normal long sentence with,",
                    "no numbers in it at all, and it keeps going for,",
                    "a while so the chunker has to split it,",
                    "somewhere sensible. Then a second sentence,",
                    "follows.",
                ),
                chunks,
            )
        }

        @Test
        fun `plain number followed by a comma and space still splits there`() {
            val buffer = StringBuilder("In 2020, we moved to a new house near the beach")

            val chunk = popNextStreamingSpeechChunk(buffer = buffer, minChunkLength = 5, preferredChunkLength = 8)

            assertEquals("In 2020,", chunk)
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // ANAPHORA DETECTION
    // ═════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("looksLikeAnaphora")
    inner class AnaphoraTests {

        @ParameterizedTest(name = "Positive: \"{0}\"")
        @ValueSource(
            strings = [
                "save that",
                "remember that",
                "store that",
                "add that",
                "note that",
                "keep this",
                "look it up",
                "look that up",
                "search it up",
                "find this out",
                "check that out",
                "what was that again",
                "what is that",
                "how did that work",
                "the above",
                "the previous one",
                "save it for later",
                "what was that",
            ],
        )
        fun `returns true for anaphoric references`(input: String) {
            assertTrue(looksLikeAnaphora(input), "Expected true for '$input'")
        }

        @ParameterizedTest(name = "Negative: \"{0}\"")
        @ValueSource(
            strings = [
                "set an alarm for 7am",
                "what time is it",
                "tell me a joke",
                "play some music",
                "how is the weather",
            ],
        )
        fun `returns false for non-anaphoric queries`(input: String) {
            assertFalse(looksLikeAnaphora(input), "Expected false for '$input'")
        }
    }

    @Nested
    @DisplayName("prefersImmediateConversationContext")
    inner class ImmediateContextTests {
        @Test
        fun `returns true for short pronoun follow up questions`() {
            assertTrue(prefersImmediateConversationContext("What are they"))
            assertTrue(prefersImmediateConversationContext("How do they work?"))
        }

        @Test
        fun `returns false for long or non pronoun queries`() {
            assertFalse(prefersImmediateConversationContext("Tell me everything you remember about sweet potatoes and their nutritional profile"))
            assertFalse(prefersImmediateConversationContext("What time is it"))
        }

        /** #3401: the search for saved facts must run, or the model never sees "allergic to shellfish". */
        @Test
        fun `returns false for questions about food, medicine or safety`() {
            listOf(
                "What happens if I eat it?", "When can I take it?", "How much of it can she have?", "What if he drinks it, is it safe?",
                "How do I know it's safe?", "Why is she allergic to them?", "Which of these could he take?", "What allergies do they have?",
            ).forEach { assertFalse(prefersImmediateConversationContext(it), it) }
        }

        @Test
        fun `a first-person word alone changes nothing`() {
            listOf("How do I spell it?", "What do I do with it?", "Why did I get that?", "Where did we see them?", "What does it have to do with my car?")
                .forEach { assertTrue(prefersImmediateConversationContext(it), it) }
        }
    }

    @Nested
    @DisplayName("extractExplicitWikipediaQuery")
    inner class ExplicitWikipediaQueryTests {
        @Test
        fun `preserves identifier text for look up wikipedia for command`() {
            assertEquals("SM-918B", extractExplicitWikipediaQuery("Look up Wikipedia for SM-918B"))
        }

        @Test
        fun `preserves mixed query for on wikipedia command`() {
            assertEquals("Samsung sm-918b", extractExplicitWikipediaQuery("Look up Samsung sm-918b on Wikipedia"))
        }

        @Test
        fun `returns null for non explicit wikipedia queries`() {
            assertEquals(null, extractExplicitWikipediaQuery("What is sm-918b"))
        }

        @Test
        fun `returns null for bare anaphora wikipedia commands`() {
            assertEquals(null, extractExplicitWikipediaQuery("Search Wikipedia for it"))
            assertEquals(null, extractExplicitWikipediaQuery("Look up this on Wikipedia"))
        }

        @Test
        fun `returns null for question shaped wikipedia requests so the model answers them`() {
            assertEquals(null, extractExplicitWikipediaQuery("Search Wikipedia for is Andy Samberg Jewish?"))
            assertEquals(null, extractExplicitWikipediaQuery("Look up when was Constantinople founded on Wikipedia"))
            assertEquals("Andy Samberg", extractExplicitWikipediaQuery("Look up Andy Samberg on Wikipedia"))
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // TOOL CONFIRMATION (HALLUCINATION GUARD)
    // ═════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("looksLikeToolConfirmation")
    inner class ToolConfirmationTests {

        @ParameterizedTest(name = "Hallucination: \"{0}\"")
        @ValueSource(
            strings = [
                "I've set your alarm for 7am.",
                "Done! I've added that to your list.",
                "I've saved that to memory.",
                "Memory saved!",
                "I've saved that for you.",
                "Alarm set for 7:00 AM.",
                "Timer set for 5 minutes.",
                "I've created your grocery list.",
                "Added to your shopping list.",
                "I've noted that for you.",
                "All done! Your brightness has been turned on.",
                "Sure thing, I've toggled the flashlight.",
                "I've added milk to your shopping list.",
                "I have saved your preference.",
                "Done! I've set a timer for 10 minutes.",
                "Got it, I've updated your settings.",
                "Item added to your list.",
                "List created for you.",
                "Created a new todo list.",
                "Turned on wifi for you.",
                "Turned off bluetooth.",
                // Calendar-specific (#1428 finding 3)
                "I've put that in the diary for you.",
                "I have put that in the diary.",
                "I've put it on your calendar.",
                "I have put it in your calendar.",
                "Put that in your calendar for you.",
            ],
        )
        fun `returns true for hallucinated confirmations`(response: String) {
            assertTrue(looksLikeToolConfirmation(response), "Expected true for '$response'")
        }

        @ParameterizedTest(name = "Not a hallucination: \"{0}\"")
        @ValueSource(
            strings = [
                "What time?",
                "I can help with that.",
                "Sure!",
                "What would you like me to do?",
                "I don't understand the question.",
                "Let me think about that.",
                "Here's what I found:",
                "The weather is sunny today.",
                // Calendar false positives — Must NOT match (#1428 finding 3)
                "I've put together the comparison below.",
                "Put that in context with the earlier result.",
                "I've put a lot of thought into this.",
                "I've put the documents in the folder.",
                "Put it on the table.",
            ],
        )
        fun `returns false for normal responses`(response: String) {
            assertFalse(looksLikeToolConfirmation(response), "Expected false for '$response'")
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // TOOL QUERY DETECTION
    // ═════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("looksLikeToolQuery")
    inner class ToolQueryTests {

        @Test
        fun `what somebody plays and a remark about the weather are no tool turn`() {
            for (chat in listOf("I play netball on Tuesdays", "my kids play the drums", "It was windy at the beach yesterday", "it's so windy today", "the weather was awful on our holiday")) {
                assertFalse(looksLikeToolQuery(chat), chat)
            }
            for (request in listOf(
                "play some jazz", "dinner's ready play something chill", "I play the guitar, play some Hendrix", "I play golf tomorrow, remind me to pack",
                "I play netball in Nelson what's the weather there tomorrow", "it was windy yesterday, is it windy today", "what was the weather like yesterday",
            )) assertTrue(looksLikeToolQuery(request), request)
        }

        @ParameterizedTest(name = "Tool query: \"{0}\"")
        @ValueSource(
            strings = [
                "save my notes",
                "remember my birthday",
                "Remember that my booking reference is ABC123",
                "Can you remember that I have a dog named Xena",
                "Could you remember that I prefer dark mode",
                "What's my favourite coffee and add it to my shopping list",
                "add milk to my shopping list",
                "set alarm for 7am",
                "set a timer for 5 minutes",
                "remind me to call mum",
                "turn on wifi",
                "turn off bluetooth",
                "what time is it",
                "what's the time",
                "battery level",
                "get battery",
                "play some music",
                "navigate to the airport",
                "directions to work",
                "send email to John",
                "send sms to mum",
                "call dad",
                "Call Mum",
                "look up quantum physics",
                "plan my meals for the week",
                "make me a meal plan",
                "save this meal plan to my shopping list",
                "open app settings",
                "toggle flashlight",
                "what's the current system info",
                "note that my password is 1234",
                "don't forget the meeting",
                "store my preference",
                "put on my shopping list",
                "what's on my list",
                "show my todo list",
                "create a grocery list",
                "remove from my list",
                "delete from shopping list",
                "meal plan for 5 days",
                "plan my meals",
                "meal planner",
                "plan meals vegetarian",
                "plan a meal",
                "sort dinners for this week",
                // Media-listening patterns (#1428 finding 1)
                "I want the entire Rumours record by Fleetwood Mac from beginning to end",
                "I want to listen to Rumours by Fleetwood Mac",
                "I'd like to hear the whole album",
                "Put on the new Lorde record",
                "Can I listen to Fleetwood Mac",
                "I want to hear some music",
                "I would like to listen to something",
                // Weather wording — tool-shaped even before phrase vectors give a best guess (#2058)
                "What's the weather in Wellington tomorrow",
                "forecast for Auckland for the next 3 days",
                "Will it rain in Apia today and tomorrow",
                "Is it hotter in Brisbane than Auckland",
                "Will it be cooler tomorrow than today",
                "Should I take an umbrella today",
                "Is it going to be sunny tomorrow",
                "Should I take an umbrella in Wellington tomorrow",
                "Will it be windy in Wellington tomorrow",
                "Is it raining outside",
                "Will it be hot in Wellington tomorrow",
                "Will it be cold in Wellington tomorrow",
            ],
        )
        fun `returns true for tool-related queries`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "Not a tool query: \"{0}\"")
        @ValueSource(
            strings = [
                "Do not call any tools. What did I say earlier?",
                "What did I ask you to remember earlier?",
                "Do you remember what I said earlier?",
                "Do you remember my dog's name?",
                "Do you remember the restaurant I mentioned?",
                "Did you remember what I told you?",
                "Recall what I said earlier?",
                "What do you remember about me?",
                "What do you remember about Waitangi Day?",
                "Can you recall the capital of France for me?",
                "tell me a joke",
                "explain quantum physics",
                "write me a poem",
                "how do I cook pasta",
                "what is the meaning of life",
                // Media-informational queries — must NOT match as tool queries (#1428)
                "Tell me about the album Rumours",
                "Who produced Rumours",
                "What year did Rumours come out",
                "What are the lyrics to Dreams",
                // Non-weather wording containing weather-like substrings must stay non-tool (#2058)
                "I need to catch the train at seven",
                "Rainbows are my favourite colour",
                "Wind down with a book before bed",
                "Let's look out the window",
                "Do you remember the weather we talked about yesterday",
                // Idioms and knowledge/music/creative uses of weather words stay non-tool (#2058 review)
                "I'm feeling under the weather",
                "How do I weather the storm at work",
                "What temperature should I cook chicken to",
                "What's a normal body temperature",
                "Explain temperature in physics",
                "Who sang Purple Rain",
                "Tell me about Snow White",
                "Who is Jon Snow",
                "Who sang Umbrella",
                "What does umbrella term mean",
                "Summarise Gone with the Wind",
                "Who wrote Candle in the Wind",
                "Explain how a sales forecast works",
                "Why is the sky blue on sunny days",
                "Does humidity affect bread dough",
                "Write a poem about the rain",
                "Tell me a story about a snowy day",
                "I hate rainy days",
                "Why does it rain",
            ],
        )
        fun `returns false for non-tool queries`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Keyword inside another word: \"{0}\"")
        @ValueSource(
            strings = [
                "Is the lawnmower stored under the deck?",
                "The tent got saved from the flood",
                "They restored the old Wolseley",
                "Is the museum display any good?",
                "Do those torches take AA batteries?",
                "Tell me what times the Bluebridge ferry runs",
                "She looked up and smiled",
                "The store on the corner is closed",
            ],
        )
        fun `a keyword inside another word is not a tool query (#3059)`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Own question: \"{0}\"")
        @ValueSource(
            strings = [
                "Where is my trailer stored?",
                "Which cupboard is our tent stored in?",
                "Who saved my seat at the wedding?",
                "When was our piano restored?",
                "Where does my nana display her teapots?",
                "Where do I keep my spare batteries?",
                "Where did I put my drill battery?",
                "What times do my buses leave?",
                "What time does my train leave on Fridays?",
                "What did I say my locker number was?",
                "Who looked up my family tree?",
                "Which instrument did I play at school?",
                "What do I call my boat?",
                "What do we put in our compost?",
                "Hey Jandal, where do we store the camping gear?",
                "Can you tell me where I store the camping gear?",
                "Where’s my snorkel stored?",
                "How do I store and label my seeds?",
                "When did I last play tennis?",
                "Do you know when I put the battery in my smoke detector?",
            ],
        )
        fun `a question about the user's own things is not a tool query because of a keyword (#3059)`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Save or store command: \"{0}\"")
        @ValueSource(
            strings = [
                "Store this: the gate code is 4417",
                "Can you save the gate code for me",
                "please store my shoe size",
                "Hey, save that recipe",
                "ok great save it",
                "Hey Jandal store this address",
                "Could you please just save it",
                "I want to save this recipe",
                "Can I save this for later?",
                "My shoe size is 42, save that",
                "Work out the total and save it",
                "What is my shoe size? Save it to a note",
                "What's my shoe size and then store it in my notes",
                "Where did I park and can you save it",
                "What's my sister's address and navigate to it",
                "What's my wifi code and send a text to Tama",
                "When I get home turn off the heater",
                "Hey, when we finish tea play some music",
            ],
        )
        fun `a save or store command is a tool query (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "Tool question: \"{0}\"")
        @ValueSource(
            strings = [
                "what's on my calendar",
                "what's on my shopping list",
                "how much battery do I have left",
                "what's my battery at",
                "what is my battery",
                "how long will my battery last",
                "what time is it",
                "what time is it where my sister lives, in London",
                "show my notes",
                "what time is my alarm set for",
                "what time is my next appointment",
                "what timers do I have running",
                "what's the timer at",
                "what should I put on my shopping list",
                "what's my meal plan for tonight",
                "show me my meal plans",
                "What can I listen to",
                "What's the weather at my place tomorrow",
            ],
        )
        fun `a question for a tool stays a tool query (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "Spoken save command: \"{0}\"")
        @ValueSource(
            strings = [
                "um save that",
                "oh save that",
                "righto save that",
                "alright save that",
                "perfect save that",
                "thank you save that",
                "sweet as save that",
                "can u save my gate code",
                "could ya save my gate code",
                "pls save my gate code",
                "the gate code is 4417 save that please",
                "you should save that",
                "I said save that",
                "why don't you save my gate code",
                "I need my gate code saved",
                "I wanna save this recipe",
                "what's my shoe size save it",
                "where did I park save that",
            ],
        )
        fun `a save command after a filler or at the end of a sentence is a tool query (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "Not a save command: \"{0}\"")
        @ValueSource(
            strings = [
                "don't save that",
                "do not save that",
                "never save this",
                "did you save that",
                "have you stored it",
                "why did you save that",
                "how do I save it",
                "how to store it",
                "should I save it or spend it",
                "where do I store it",
            ],
        )
        fun `save after a negation or in a question about it is not a command (#3059)`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Command at the end: \"{0}\"")
        @ValueSource(
            strings = [
                "what's my address navigate to it",
                "what's my mum's number call her",
                "who's my dentist call them",
                "what's my favourite song play it",
                "what's my wifi password save it to my notes",
                "where is my dentist and give me directions to it",
            ],
        )
        fun `a command at the end of a question needs no comma (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "Not a question: \"{0}\"")
        @ValueSource(
            strings = [
                "what I need is for you to call Mum",
                "so what I want you to do is call my mum",
                "which reminds me I need to call Mum",
                "which means I need you to turn off my wifi",
                "what we need is some music play Lorde",
                "what a day play my chill playlist",
                "why don't we play some of my music",
                "how about you turn on my torch",
                "what's up jandal turn on my torch",
                "how are you turn on my torch",
            ],
        )
        fun `a what or which sentence without a question's word order is not a question (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "Phone data: \"{0}\"")
        @ValueSource(
            strings = [
                "what percentage is my battery",
                "what's my phone battery at",
                "what’s my phone battery at",
                "what’s my battery at",
                "when will my battery run out",
                "what times are my alarms",
                "is my battery low",
                "which apps use my battery",
                "my phone's nearly out of charge",
                "remind me what's happening with my kids this weekend",
                "what’s on my calendar",
            ],
        )
        fun `a question about the phone's battery or app data is a tool query (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "Not phone data: \"{0}\"")
        @ValueSource(
            strings = [
                "what battery does my smoke alarm take",
                "how long did my last battery last",
                "which battery goes in my kitchen timer",
                "what's my battery type for the drill",
                "is my drill battery in the garage",
            ],
        )
        fun `a question about another battery, alarm or timer is not a tool query (#3059)`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Add to a target: \"{0}\"")
        @ValueSource(
            strings = [
                "add toothpaste to the shopping",
                "put eggs on the list",
                "can you put lunch in my calendar",
                "um add today's date to the note",
                "please add candles to our party groceries",
                "add tomorrow's dentist appointment",
            ],
        )
        fun `add or put with a target is a tool query (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "Bare add: \"{0}\"")
        @ValueSource(
            strings = [
                "add toothpaste",
                "add toilet paper",
                "can you add tomatoes",
                "Add some detail to your explanation",
            ],
        )
        fun `a bare add is left to the router's list items (#3059)`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Own question: \"{0}\"")
        @ValueSource(
            strings = [
                "kia ora where is my drill battery",
                "um where did I put in the spare key",
                "at what time does my train leave",
                "in which cupboard do I store my drill battery",
                "can you please tell me what time my bus leaves",
                "I need to know what time my bus leaves",
                "I can't remember where I put my drill battery",
                "remind me where my passport is",
                "could you remind me what my locker code is",
                "is my kayak stored in the shed",
                "did my son play footy last year",
                "did we put in the insurance claim",
                "does my dog call out at night",
            ],
        )
        fun `own questions are found after a filler, asked indirectly or as yes or no (#3059)`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Reminder: \"{0}\"")
        @ValueSource(
            strings = [
                "remind me what my mum wants when I get home",
                "remind me to call my mum",
                "remind me when I get to work",
            ],
        )
        fun `a reminder with a time or a condition is a tool query (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "No app target: \"{0}\"")
        @ValueSource(
            strings = [
                "put your answer in rhyme",
                "add a joke to the speech",
                "put the leftovers in the freezer",
                "add a pinch of salt to the dough",
                "put that into plain English",
            ],
        )
        fun `add or put without an app target is not a tool query (#3059)`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Second command: \"{0}\"")
        @ValueSource(
            strings = [
                "is our gate locked send a text to Aroha",
                "when is my haircut call my sister",
                "where's my hostel navigate to the ferry terminal",
                "what's my shoe size add black socks to my camping list",
            ],
        )
        fun `a second command after an own question needs no and (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "No second command: \"{0}\"")
        @ValueSource(
            strings = [
                "when should I call my dentist",
                "what does my son call my old ute",
                "where did we navigate to on our honeymoon",
            ],
        )
        fun `a noun after the user's own verb is not a second command (#3059)`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Verb after to: \"{0}\"")
        @ValueSource(
            strings = [
                "which day do we have to call my landlord",
                "is our plumber the one to call my insurer",
                "what's the quickest road to navigate to our bach",
                "who do I ask to send a text for my raffle",
            ],
        )
        fun `a verb after to is part of the question (#3059)`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Second command after an own question: \"{0}\"")
        @ValueSource(
            strings = [
                "is my lift here call my flatmate",
                "when does our ferry go navigate to the wharf",
                "did we miss our booking send a text to the lodge",
            ],
        )
        fun `a second command after a place or a time still counts (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "Low battery: \"{0}\"")
        @ValueSource(
            strings = [
                "are we short of charge",
                "is this thing low on charge",
                "did I run out of battery overnight",
            ],
        )
        fun `a low phone battery is a tool query in other wordings (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "No apostrophes: \"{0}\"")
        @ValueSource(
            strings = [
                "wheres my tent battery lantern",
                "whos my plumber and who do I call",
                "whens my ferry and what time do I board",
            ],
        )
        fun `speech without apostrophes still asks a question (#3059)`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Never mind: \"{0}\"")
        @ValueSource(
            strings = [
                "never mind store this",
                "never mind that save it",
            ],
        )
        fun `never mind is not a negation (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @ParameterizedTest(name = "Remind me who: \"{0}\"")
        @ValueSource(
            strings = [
                "remind me who won the netball",
                "remind me what the capital of Peru is",
                "could you remind me how the haka starts",
            ],
        )
        fun `remind me who or what is a question without my (#3059)`(query: String) {
            assertFalse(looksLikeToolQuery(query), "Expected false for '$query'")
        }

        @ParameterizedTest(name = "Remind me later: \"{0}\"")
        @ValueSource(
            strings = [
                "remind me what the plumber said tomorrow",
                "remind me who to phone at 5",
            ],
        )
        fun `remind me with a time stays a tool query (#3059)`(query: String) {
            assertTrue(looksLikeToolQuery(query), "Expected true for '$query'")
        }

        @Test
        fun `a long text with many commands is read quickly (#3059)`() {
            val text = "where is my tent " + "we never really store it ".repeat(4_000)
            assertTimeoutPreemptively(Duration.ofSeconds(5)) { looksLikeToolQuery(text) }
        }

        @Test
        fun `a long run of fillers does not overflow the stack (#3059)`() {
            assertFalse(looksLikeToolQuery("so ".repeat(5_000) + "where is my kayak"))
            assertTrue(looksLikeToolQuery("um ok ".repeat(5_000) + "save that"))
        }
    }

    @Nested
    @DisplayName("looksLikeToolFollowUp")
    inner class ToolFollowUpTests {

        @Test
        fun `returns true for meal planner continuation after meal planner exchange`() {
            assertTrue(
                looksLikeToolFollowUp(
                    text = "Continue",
                    previousUser = "Plan a meal",
                    previousAssistant = "Ready for the full recipes with cooking steps?",
                ),
            )
        }

        @Test
        fun `returns true for yes after meal planner preference question`() {
            assertTrue(
                looksLikeToolFollowUp(
                    text = "Ok let's do it",
                    previousUser = "Plan a meal",
                    previousAssistant = "How many people, and any dietary restrictions?",
                ),
            )
        }

        @Test
        fun `returns true for discussing preferences during meal planner flow`() {
            assertTrue(
                looksLikeToolFollowUp(
                    text = "Let's discuss preferences",
                    previousUser = "Meal planning",
                    previousAssistant = "Would you like to proceed with the plan for the first day, or would you like to change the preferences first?",
                ),
            )
        }

        @Test
        fun `returns true for asking what the meals are during meal planner flow`() {
            assertTrue(
                looksLikeToolFollowUp(
                    text = "What are the meals",
                    previousUser = "Let's discuss preferences",
                    previousAssistant = "How many people are you planning for, and any dietary restrictions?",
                ),
            )
        }

        @Test
        fun `returns false for generic yes without tool context`() {
            assertFalse(
                looksLikeToolFollowUp(
                    text = "Yes",
                    previousUser = "Tell me a joke",
                    previousAssistant = "Do you want another one?",
                ),
            )
        }
    }

    @Nested
    @DisplayName("turn instructions")
    inner class TurnInstructionTests {

        @Test
        fun `tool turn instruction is omitted on first reply`() {
            assertEquals(null, toolTurnInstruction(isFirstReply = true))
        }

        @Test
        fun `tool turn instruction suppresses greeting on follow up`() {
            assertEquals(
                "Do NOT start this reply with a greeting. This is a follow-up tool turn, so answer directly with the tool result.",
                toolTurnInstruction(isFirstReply = false),
            )
        }
    }

    @Nested
    @DisplayName("looksLikeRawToolCall")
    inner class RawToolCallTests {

        @Test
        fun `returns true for leaked native tool call token`() {
            assertTrue(
                looksLikeRawToolCall(
                    "<|tool_call>call:run_intent{intent_name:<|\"|>meal_planner<|\"|>}",
                ),
            )
        }

        @Test
        fun `returns true for leaked json tool call`() {
            assertTrue(
                looksLikeRawToolCall(
                    """{"name":"load_skill","arguments":{"skill_name":"meal_planner"}}""",
                ),
            )
        }

        // #2583: a Wellington weather turn on E-2B showed "query_wikipedia..." as the reply.
        @Test
        fun `returns true for bare call-prefixed call without wrapper`() {
            assertTrue(looksLikeRawToolCall("call:query_wikipedia{query:<|\"|>Wellington weather<|\"|>}"))
        }

        @Test
        fun `returns true for bare function-style skill call`() {
            assertTrue(looksLikeRawToolCall("query_wikipedia(query=\"Wellington weather\")"))
        }

        @Test
        fun `returns true for skill name trailed by ellipsis`() {
            assertTrue(looksLikeRawToolCall("query_wikipedia..."))
        }

        @Test
        fun `returns true for call after prose`() {
            assertTrue(looksLikeRawToolCall("Let me check that for you. query_wikipedia(query=\"Wellington weather\")"))
        }

        @Test
        fun `returns true for unclosed tool_call open tag`() {
            assertTrue(looksLikeRawToolCall("<tool_call>query_wikipedia(query=\"Wellington weather\")"))
        }

        @Test
        fun `returns false for skill name in quotes without a call bracket`() {
            assertFalse(looksLikeRawToolCall("You can ask me to use the \"query_wikipedia\" skill for facts."))
        }

        @Test
        fun `returns false for prose mentioning a skill name in backticks`() {
            assertFalse(looksLikeRawToolCall("Jandal uses `query_wikipedia` for factual lookups."))
        }

        @Test
        fun `returns false for a code sample fence that is not a single call`() {
            assertFalse(
                looksLikeRawToolCall(
                    "Here is an example:\n```\nx = 1\nquery_wikipedia(query=\"Wellington weather\")\n```\nRun it to test.",
                ),
            )
        }

        @Test
        fun `returns true for a tool_code fence with a call`() {
            assertTrue(looksLikeRawToolCall("```tool_code\nquery_wikipedia(query=\"Wellington weather\")\n```"))
        }

        @Test
        fun `returns true for a print-wrapped call in a tool_code fence`() {
            assertTrue(
                looksLikeRawToolCall("```tool_code\nprint(query_wikipedia(query=\"Wellington weather\"))\n```"),
            )
        }

        @Test
        fun `returns true for a plain fence holding a single call`() {
            assertTrue(looksLikeRawToolCall("```\nquery_wikipedia(query=\"Wellington weather\")\n```"))
        }

        @Test
        fun `returns false for a single call in a fence tagged with another language`() {
            assertFalse(looksLikeRawToolCall("```javascript\nquery_wikipedia(query=\"Wellington weather\")\n```"))
        }

        @Test
        fun `returns true for a single call in a python fence`() {
            assertTrue(looksLikeRawToolCall("```python\nquery_wikipedia(query=\"Wellington weather\")\n```"))
        }

        @Test
        fun `returns true for an unclosed tool_code fence`() {
            assertTrue(looksLikeRawToolCall("```tool_code\nquery_wikipedia(query=\"Wellington weather\")"))
        }

        @Test
        fun `returns false for a name glued to a longer identifier`() {
            assertFalse(looksLikeRawToolCall("myquery_wikipedia(query=\"x\") is a variable in my notes."))
        }

        @Test
        fun `shape check ignores a source line after a native lookup`() {
            assertFalse(looksLikeToolCallShape("Wellington is the capital of New Zealand.\n\nSource: Wikipedia"))
            assertFalse(looksLikeToolCallShape("Wellington: capital city, per Wikipedia"))
        }
        @Test
        fun `returns false for a backticked call with brackets`() {
            assertFalse(looksLikeRawToolCall("Type `query_wikipedia(query=\"x\")` to look it up."))
        }

        @Test
        fun `returns false for function_call tag in prose`() {
            assertFalse(looksLikeRawToolCall("The <function_call> tag is only used in developer docs."))
        }

        @Test
        fun `returns false for a skill name with a space before the bracket`() {
            assertFalse(looksLikeRawToolCall("Search_memory (notes) is where I keep your notes."))
            assertFalse(looksLikeRawToolCall("get_weather (Wellington) is the lookup."))
        }

        @Test
        fun `returns false for a skill name followed by an ellipsis inside prose`() {
            assertFalse(looksLikeRawToolCall("I tried get_weather… but it did not answer."))
        }

        @Test
        fun `returns false for a skill name followed by a colon in prose`() {
            assertFalse(looksLikeRawToolCall("Ask query_wikipedia: it can look things up."))
        }

        @Test
        fun `returns true for a whole line of name colon text`() {
            assertTrue(looksLikeRawToolCall("query_wikipedia: Wellington weather"))
        }

        @Test
        fun `returns true for a whole line of name with key equals value`() {
            assertTrue(looksLikeRawToolCall("query_wikipedia query=\"Wellington weather\""))
        }

        @Test
        fun `returns true for a whole line that is only a bare skill name`() {
            assertTrue(looksLikeRawToolCall("Let me look.\nquery_wikipedia"))
        }

        @Test
        fun `returns true for a camelCase tool method name`() {
            assertTrue(looksLikeRawToolCall("queryWikipedia(query=\"Wellington weather\")"))
        }

        @Test
        fun `returns true for convert_currency bare call`() {
            assertTrue(looksLikeRawToolCall("convert_currency(amount=10, from=\"NZD\", to=\"USD\")"))
        }

        // #2583 shape probe: query_wikipedia in each non-standard shape the model can emit.
        @Test
        fun `returns true for query_wikipedia with a brace and JSON body`() {
            assertTrue(looksLikeRawToolCall("query_wikipedia{\"query\": \"Wellington weather\"}"))
        }

        @Test
        fun `returns true for query_wikipedia call followed by prose`() {
            assertTrue(
                looksLikeRawToolCall(
                    "query_wikipedia(query=\"Wellington weather\")\nWellington is the capital of New Zealand.",
                ),
            )
        }

        @Test
        fun `returns true for a json-tagged fence holding query_wikipedia`() {
            assertTrue(
                looksLikeRawToolCall(
                    "```json\n{\"name\": \"query_wikipedia\", \"arguments\": {\"query\": \"Wellington weather\"}}\n```",
                ),
            )
        }

        @Test
        fun `returns true for a bare JSON tool call naming query_wikipedia`() {
            assertTrue(
                looksLikeRawToolCall("{\"name\": \"query_wikipedia\", \"arguments\": {\"query\": \"Wellington weather\"}}"),
            )
        }

        @Test
        fun `returns true for tool_call tags around a JSON body naming query_wikipedia`() {
            assertTrue(
                looksLikeRawToolCall(
                    "<tool_call>\n{\"name\": \"query_wikipedia\", \"arguments\": {\"query\": \"Wellington weather\"}}\n</tool_call>",
                ),
            )
        }

        @Test
        fun `returns true for a Gemma call prefix naming query_wikipedia`() {
            assertTrue(looksLikeRawToolCall("call:query_wikipedia{query:\"Wellington weather\"}"))
        }

        @Test
        fun `returns true for a JSON name with no spaces`() {
            assertTrue(looksLikeRawToolCall("{\"name\":\"query_wikipedia\"}"))
        }

        @Test
        fun `returns true for a JSON name after a newline following the brace`() {
            assertTrue(looksLikeRawToolCall("{\n\"name\": \"query_wikipedia\"}"))
        }

        @Test
        fun `returns true for a camelCase JSON tool name`() {
            assertTrue(looksLikeRawToolCall("{\"name\": \"queryWikipedia\"}"))
        }

        @Test
        fun `returns false for a JSON name that only starts with a skill name`() {
            assertFalse(looksLikeRawToolCall("{\"name\": \"run_jsx\"}"))
            assertFalse(looksLikeRawToolCall("{\"name\": \"load_skills\"}"))
        }

        @Test
        fun `returns false for a name field with no brace in prose`() {
            assertFalse(looksLikeRawToolCall("The \"name\": \"get_weather\" field is set."))
        }

        @Test
        fun `returns true for leaked skill instructions`() {
            assertTrue(
                looksLikeRawToolCall(
                    """
                    query_wikipedia: Look up a topic on Wikipedia and return grounded factual context.

                    Instructions:
                    - Call the run_js tool with the format below.

                    Tool format:
                    - Call runJs with a single 'parameters' argument.
                    """.trimIndent(),
                ),
            )
        }

        @Test
        fun `returns false for normal assistant reply`() {
            assertFalse(looksLikeRawToolCall("Here are the three meals I came up with."))
        }

        @Test
        fun `returns false for normal response mentioning wikipedia with colon`() {
            assertFalse(
                looksLikeRawToolCall(
                    "On Wikipedia: the week is a unit of time equal to seven days.",
                ),
            )
        }

        // #2609: the shape-only check runs on every turn, so its negatives must hold on ordinary prose and code.
        @Test
        fun `shape-only check is false for ordinary prose and code negatives`() {
            val negatives = listOf(
                "You can ask me to use the \"query_wikipedia\" skill for facts.",
                "Jandal uses `query_wikipedia` for factual lookups.",
                "Type `query_wikipedia(query=\"x\")` to look it up.",
                "The <function_call> tag is only used in developer docs.",
                "Search_memory (notes) is where I keep your notes.",
                "get_weather (Wellington) is the lookup.",
                "I tried get_weather… but it did not answer.",
                "Ask query_wikipedia: it can look things up.",
                "myquery_wikipedia(query=\"x\") is a variable in my notes.",
                "Here are the three meals I came up with.",
                "On Wikipedia: the week is a unit of time equal to seven days.",
                "The \"name\": \"get_weather\" field is set.",
                "Here is an example:\n```\nx = 1\nquery_wikipedia(query=\"Wellington weather\")\n```\nRun it to test.",
            )
            negatives.forEach { assertFalse(looksLikeToolCallShape(it), it) }
        }

        // #2609 M1: a non-tool turn takes only the unambiguous shapes, so call-like prose and code are not caught.
        @Test
        fun `unambiguous check is false for mid-sentence calls and name colon lines`() {
            val prose = listOf(
                "You can call getWeather(city) from your component.",
                "The method saveMemory() stores the note.",
                "In Kotlin: fun navigateTo(place: String) {\n    println(place)\n}",
                "search_memory: nothing found.",
                "search_memory(query) is a function that looks up notes.",
                "getWeather(city) returns the forecast for a city.",
                "```kotlin\nfun main() {\n    navigateTo(\"home\")\n}\n```",
            )
            prose.forEach { assertFalse(looksLikeUnambiguousToolCall(it), it) }
        }

        @Test
        fun `unambiguous check is true for a bare call line, JSON, call prefix and wrapper`() {
            assertTrue(looksLikeUnambiguousToolCall("query_wikipedia(query=\"Wellington\")"))
            assertTrue(looksLikeUnambiguousToolCall("Here you go.\nquery_wikipedia(query=\"Wellington\")"))
            assertTrue(looksLikeUnambiguousToolCall("{\"name\": \"query_wikipedia\", \"arguments\": {}}"))
            assertTrue(looksLikeUnambiguousToolCall("call:query_wikipedia{query:<|\"|>Wellington<|\"|>}"))
            assertTrue(looksLikeUnambiguousToolCall("<|tool_call>query_wikipedia(query=\"x\")"))
            assertTrue(looksLikeUnambiguousToolCall("query_wikipedia{\"query\": \"x\"}"))
            assertTrue(looksLikeUnambiguousToolCall("query_wikipedia..."))
            assertTrue(looksLikeUnambiguousToolCall("Sure. <tool_call>query_wikipedia(query=\"x\")"))
        }

        // #2609: a streamed call whose line is still open, before its argument has arrived.
        @Test
        fun `unfinished call line is caught while streaming, and finished prose is not`() {
            assertTrue(looksLikeUnfinishedCallLine("query_wikipedia("))
            assertTrue(looksLikeUnfinishedCallLine("Here.\nquery_wikipedia(query=\"Wel"))
            assertTrue(looksLikeUnfinishedCallLine("call:query_wikipedia{query:"))
            assertFalse(looksLikeUnfinishedCallLine("You can call getWeather("))
            assertFalse(looksLikeUnfinishedCallLine("Here.\nquery_wikipedia(query=\"x\")\nDone."))
            assertFalse(looksLikeUnfinishedCallLine(""))
            assertFalse(looksLikeUnfinishedCallLine("navigateTo is the router helper"))
            assertTrue(looksLikeUnfinishedCallLine("    query_wikipedia("))
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // TRUNCATE FOR SPEECH
    // ═════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("truncateForSpeech")
    inner class TruncateForSpeechTests {

        @Test
        fun `zero maxSentences returns full text unchanged`() {
            val text = "First sentence. Second sentence. Third sentence."
            assertEquals(text, truncateForSpeech(text, 0))
        }

        @Test
        fun `negative maxSentences returns full text unchanged`() {
            val text = "First sentence. Second sentence."
            assertEquals(text, truncateForSpeech(text, -1))
        }

        @Test
        fun `takes only the first two sentences from three`() {
            val text = "First sentence. Second sentence. Third sentence."
            val result = truncateForSpeech(text, 2)
            assertTrue(result.contains("First sentence"))
            assertTrue(result.contains("Second sentence"))
            assertFalse(result.contains("Third sentence"))
        }

        @Test
        fun `returns full text when sentence count equals maxSentences`() {
            val text = "First. Second. Third."
            assertEquals(text, truncateForSpeech(text, 3))
        }

        @Test
        fun `returns full text when sentence count is less than maxSentences`() {
            val text = "Only one sentence."
            assertEquals(text, truncateForSpeech(text, 5))
        }

        @Test
        fun `preserves trailing period punctuation`() {
            val text = "Hello world. Goodbye world."
            val result = truncateForSpeech(text, 1)
            assertTrue(result.trimEnd().endsWith("."))
        }

        @Test
        fun `handles exclamation marks as sentence boundaries`() {
            val text = "Hello! World? Great."
            val result = truncateForSpeech(text, 2)
            assertTrue(result.contains("Hello!"))
            assertTrue(result.contains("World?"))
            assertFalse(result.contains("Great"))
        }

        @Test
        fun `text with no sentence boundaries returns full text`() {
            val text = "No punctuation here"
            assertEquals(text, truncateForSpeech(text, 2))
        }

        @Test
        fun `does not split on abbreviation dot — Dr followed by full sentence`() {
            val text = "Dr. Smith explained the plan. That's all."
            val result = truncateForSpeech(text, 1)
            assertEquals("Dr. Smith explained the plan.", result.trimEnd())
        }

        @Test
        fun `does not split on sentence-leading e-g abbreviation`() {
            val text = "E.g. cats and dogs are common pets. That covers the basics."
            val result = truncateForSpeech(text, 1)
            assertTrue(result.contains("cats and dogs"))
            assertFalse(result.contains("basics"))
        }

        @Test
        fun `single-word sentences like Sure are real sentence boundaries — not abbreviations`() {
            val text = "Sure. Here is the answer. More details."
            val result = truncateForSpeech(text, 1)
            assertEquals("Sure.", result.trimEnd())
        }

        @Test
        fun `known abbreviation Dr is still merged correctly`() {
            val text = "Dr. Smith explained the plan. More here."
            val result = truncateForSpeech(text, 1)
            assertEquals("Dr. Smith explained the plan.", result.trimEnd())
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // NORMALISE PRONOUNS FOR TTS
    // ═════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("normalisePronounsForTts")
    inner class NormalisePronounsForTtsTests {

        @Test
        fun `my is replaced with your`() {
            assertEquals("Sending a message to your wife", normalisePronounsForTts("Sending a message to my wife"))
        }

        @Test
        fun `My is replaced with Your preserving case`() {
            assertEquals("Your wife", normalisePronounsForTts("My wife"))
        }

        @Test
        fun `MY is replaced with YOUR preserving caps`() {
            assertEquals("YOUR WIFE", normalisePronounsForTts("MY WIFE"))
        }

        @Test
        fun `mine is replaced with yours`() {
            assertEquals("That is yours", normalisePronounsForTts("That is mine"))
        }

        @Test
        fun `myself is replaced with yourself`() {
            assertEquals("Did you hurt yourself", normalisePronounsForTts("Did I hurt myself"))
        }

        @Test
        fun `bare I is replaced with you`() {
            assertEquals("What would you like to say", normalisePronounsForTts("What would I like to say"))
        }

        @Test
        fun `I'm is replaced with you're`() {
            assertEquals("you're going to love this", normalisePronounsForTts("I'm going to love this"))
        }

        @Test
        fun `I've is replaced with you've`() {
            assertEquals("you've done well", normalisePronounsForTts("I've done well"))
        }

        @Test
        fun `I'll is replaced with you'll`() {
            assertEquals("you'll get a confirmation", normalisePronounsForTts("I'll get a confirmation"))
        }

        @Test
        fun `I'd is replaced with you'd`() {
            assertEquals("you'd prefer that", normalisePronounsForTts("I'd prefer that"))
        }

        @Test
        fun `me as object is not replaced (rule removed — Jandal self-reference must be preserved)`() {
            assertEquals(
                "What would you like to say to me",
                normalisePronounsForTts("What would you like to say to me"),
            )
        }

        @Test
        fun `word boundaries prevent partial word replacement`() {
            assertEquals("Emailing Myra", normalisePronounsForTts("Emailing Myra"))
            assertEquals("sending email", normalisePronounsForTts("sending email"))
            assertEquals("a minefield of options", normalisePronounsForTts("a minefield of options"))
        }

        @Test
        fun `multiple pronouns in one string are all replaced`() {
            assertEquals(
                "What would you like to say to your mum",
                normalisePronounsForTts("What would I like to say to my mum"),
            )
        }

        @Test
        fun `text with no pronouns is unchanged`() {
            val text = "Sending a message to Sarah"
            assertEquals(text, normalisePronounsForTts(text))
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // ANAPHORIC SAVE SAFEGUARDS
    // ═════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("isAnaphoricSaveRequest")
    inner class IsAnaphoricSaveRequestTests {

        @Test
        fun `returns true for remember that`() {
            assertTrue(isAnaphoricSaveRequest("remember that"))
        }

        @Test
        fun `returns true for save that`() {
            assertTrue(isAnaphoricSaveRequest("save that"))
        }

        @Test
        fun `returns true for remember it`() {
            assertTrue(isAnaphoricSaveRequest("remember it"))
        }

        @Test
        fun `returns true for save it`() {
            assertTrue(isAnaphoricSaveRequest("save it"))
        }

        @Test
        fun `returns true for remember this`() {
            assertTrue(isAnaphoricSaveRequest("remember this"))
        }

        @Test
        fun `returns true for save this`() {
            assertTrue(isAnaphoricSaveRequest("save this"))
        }

        @Test
        fun `returns true for can you remember this`() {
            assertTrue(isAnaphoricSaveRequest("can you remember this"))
        }

        @Test
        fun `returns true for please save it`() {
            assertTrue(isAnaphoricSaveRequest("please save it"))
        }

        @Test
        fun `returns false for remember my birthday`() {
            assertFalse(isAnaphoricSaveRequest("remember my birthday"))
        }

        @Test
        fun `returns false for save my notes`() {
            assertFalse(isAnaphoricSaveRequest("save my notes"))
        }

        @Test
        fun `returns false for remember to call mum`() {
            assertFalse(isAnaphoricSaveRequest("remember to call mum"))
        }

        @Test
        fun `returns true for remember that bare`() {
            assertTrue(isAnaphoricSaveRequest("remember that"))
        }

        @Test
        fun `returns true for keep that in memory`() {
            assertTrue(isAnaphoricSaveRequest("keep that in memory"))
        }

        @Test
        fun `returns false for remember that I prefer dark mode`() {
            assertFalse(isAnaphoricSaveRequest("remember that I prefer dark mode"))
        }
    }

    @Nested
    @DisplayName("looksLikePersonalFact")
    inner class LooksLikePersonalFactTests {

        @Test
        fun `returns true for personal preference statement`() {
            assertTrue(
                looksLikePersonalFact(
                    "I prefer dark mode for reading",
                ),
            )
        }

        @Test
        fun `returns false for birthday because important dates handle it`() {
            assertFalse(
                looksLikePersonalFact(
                    "My birthday is March 15th",
                ),
            )
        }

        @Test
        fun `returns false for important date phrased as I have`() {
            assertFalse(looksLikePersonalFact("I have a birthday on March 15th"))
        }

        @Test
        fun `returns false for family important date fact`() {
            assertFalse(looksLikePersonalFact("My wife's birthday is March 15th"))
        }

        @Test
        fun `returns true for personal preference about food`() {
            assertTrue(
                looksLikePersonalFact(
                    "I don't eat gluten",
                ),
            )
        }

        @Test
        fun `returns false for factual encyclopedic content`() {
            assertFalse(
                looksLikePersonalFact(
                    "The capital of France is Paris",
                ),
            )
        }

        @Test
        fun `returns false for weather content`() {
            assertFalse(
                looksLikePersonalFact(
                    "It is sunny today",
                ),
            )
        }

        @Test
        fun `returns true for I dont like something`() {
            assertTrue(looksLikePersonalFact("I don't like aubergines"))
        }
        @Test
        fun `returns true for I do not like something`() {
            assertTrue(looksLikePersonalFact("I do not like aubergines"))
        }

        @Test
        fun `returns true for I prefer something`() {
            assertTrue(looksLikePersonalFact("I prefer dark mode"))
        }

        @Test
        fun `returns false for generic greeting`() {
            assertFalse(
                looksLikePersonalFact(
                    "Hello, how are you?",
                ),
            )
        }

        @Test
        fun `returns false for I need something`() {
            assertFalse(looksLikePersonalFact("I need a recipe for dinner"))
        }

        @Test
        fun `returns false for I want something`() {
            assertFalse(looksLikePersonalFact("I want to buy a new phone"))
        }

        @Test
        fun `returns false for My shopping list has eggs`() {
            assertFalse(looksLikePersonalFact("My shopping list has eggs"))
        }

        @Test
        fun `returns true for I have a dog`() {
            assertTrue(looksLikePersonalFact("I have a dog"))
        }

        @Test
        fun `returns true for My name is John`() {
            assertTrue(looksLikePersonalFact("My name is John"))
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // CULTURAL CONTEXT CUE (#kumara recall)
    // ═════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("hasCulturalContextCue")
    inner class CulturalContextCueTests {

        @ParameterizedTest
        @ValueSource(strings = [
            "What are they called in New Zealand",
            "what's the name in NZ?",
            "Is there a Māori word for it",
            "what do the maori call it",
            "the te reo name",
            "what's it called in Aotearoa",
            "do kiwis have a word for that",
        ])
        fun `returns true for NZ cultural cues`(text: String) {
            assertTrue(hasCulturalContextCue(text), "Expected cue in: $text")
        }

        @ParameterizedTest
        @ValueSource(strings = [
            "What are they called",
            "what's the name for it",
            "tell me about sweet potato",
            "how do you cook it",
        ])
        fun `returns false without NZ cultural cue`(text: String) {
            assertFalse(hasCulturalContextCue(text), "Did not expect cue in: $text")
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // CLIPBOARD CONVERSATION FORMATTING (#1024)
    // ═════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("formatConversationForClipboard")
    inner class ClipboardFormattingTests {

        private fun user(text: String) = com.kernel.ai.feature.chat.model.ChatMessage(
            id = "u", role = com.kernel.ai.feature.chat.model.ChatMessage.Role.USER, content = text,
        )

        private fun assistant(
            text: String,
            thinking: String? = null,
            tool: com.kernel.ai.feature.chat.model.ToolCallInfo? = null,
        ) = com.kernel.ai.feature.chat.model.ChatMessage(
            id = "a",
            role = com.kernel.ai.feature.chat.model.ChatMessage.Role.ASSISTANT,
            content = text,
            thinkingText = thinking,
            toolCall = tool,
        )

        @Test
        fun `both flags off reproduces plain transcript`() {
            val messages = listOf(
                user("**hello**"),
                assistant("hi there", thinking = "secret", tool = null),
            )
            val result = formatConversationForClipboard(messages, includeThinking = false, includeToolCalls = false)
            assertEquals("You: hello\nJandal: hi there", result)
        }

        @Test
        fun `includes thinking block when enabled`() {
            val messages = listOf(assistant("answer", thinking = "my reasoning"))
            val result = formatConversationForClipboard(messages, includeThinking = true, includeToolCalls = false)
            assertEquals("Jandal:\n[Thinking]\nmy reasoning\n[End Thinking]\nanswer", result)
        }

        @Test
        fun `includes tool call when enabled`() {
            val tool = com.kernel.ai.feature.chat.model.ToolCallInfo(
                skillName = "search_memory",
                requestJson = "{\"query\":\"x\"}",
                resultText = "found it",
                isSuccess = true,
            )
            val messages = listOf(assistant("here you go", tool = tool))
            val result = formatConversationForClipboard(messages, includeThinking = false, includeToolCalls = true)
            assertEquals(
                "Jandal:\n[Tool Call: search_memory — success]\n" +
                    "Request: {\"query\":\"x\"}\nResult: found it\n[End Tool Call]\nhere you go",
                result,
            )
        }

        @Test
        fun `thinking not included when flag off`() {
            val messages = listOf(assistant("answer", thinking = "hidden"))
            val result = formatConversationForClipboard(messages, includeThinking = false, includeToolCalls = false)
            assertEquals("Jandal: answer", result)
        }

        @Test
        fun `failed tool call marked failed`() {
            val tool = com.kernel.ai.feature.chat.model.ToolCallInfo(
                skillName = "reminder",
                requestJson = "{}",
                resultText = "error",
                isSuccess = false,
            )
            val messages = listOf(assistant("oops", tool = tool))
            val result = formatConversationForClipboard(messages, includeThinking = false, includeToolCalls = true)
            assertTrue(result.contains("[Tool Call: reminder — failed]"), result)
        }
    }


    // ═════════════════════════════════════════════════════════════════════════
    // DETERMINISTIC NZ TERM DETECTION (#1074)
    // ═════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("detectKnownNzTerm")
    inner class KnownNzTermDetectionTests {



        @Test
        fun `detects direct definition questions for #1074 terms`() {
            assertEquals("Wharepaku", detectKnownNzTerm("what is a wharepaku", sampleEntries)?.term)
            assertEquals("Chocka", detectKnownNzTerm("what is chocka", sampleEntries)?.term)
            assertEquals("Taniwha", detectKnownNzTerm("tell me about taniwha", sampleEntries)?.term)
            assertEquals("Kumara", detectKnownNzTerm("what is kumara", sampleEntries)?.term)
        }

        @Test
        fun `detects direct Dairy definition with a New Zealand qualifier`() {
            assertEquals("Dairy", detectKnownNzTerm("What is a dairy in New Zealand?", sampleEntries)?.term)
        }

        @Test
        fun `matches article-prefixed NZ terms before stripping the article`() {
            assertEquals("The Haka", detectKnownNzTerm("what is the haka?", sampleEntries)?.term)
        }
        @Test
        fun `detects direct questions for rekeyed and merged Kiwi terms`() {
            assertEquals("Eh", detectKnownNzTerm("what is eh", sampleEntries)?.term)
            assertEquals("Yeah nah", detectKnownNzTerm("what is yeah nah", sampleEntries)?.term)
            assertEquals("Bugger", detectKnownNzTerm("what is bugger", sampleEntries)?.term)
        }

        @Test
        fun `maps direct Monique speech questions to the catchphrase`() {
            assertEquals(
                "Monique says you're dumb for even asking",
                detectKnownNzTerm("what does monique say", sampleEntries)?.term,
            )
            assertEquals(
                "Monique says you're dumb for even asking",
                detectKnownNzTerm("what did Monique say when I left my scooter outside the dairy", sampleEntries)?.term,
            )
        }

        @Test
        fun `does not select Dairy from an incidental mention`() {
            assertNull(detectKnownNzTerm("I left my scooter outside the dairy", sampleEntries))
            assertNull(detectKnownNzTerm("the dairy is next to the pub", sampleEntries))
        }

        @Test
        fun `does not choose a corpus-order result for a multi-term question`() {
            assertNull(detectKnownNzTerm("what is kumara and taniwha", sampleEntries))
        }

        @Test
        fun `does not intercept an explicit Wikipedia lookup`() {
            val query = "look up wharepaku on Wikipedia"
            assertNull(detectKnownNzTerm(query, sampleEntries))
            assertEquals("wharepaku", extractExplicitWikipediaQuery(query))
        }

        @Test
        fun `returns null for unrelated or non-definition text`() {
            assertNull(detectKnownNzTerm("What is the capital of France?", sampleEntries))
            assertNull(detectKnownNzTerm("how do you cook kumara", sampleEntries))
        }

        @Test
        fun `returns null for blank or whitespace text`() {
            assertNull(detectKnownNzTerm("", sampleEntries))
            assertNull(detectKnownNzTerm("   ", sampleEntries))
        }

        @Test
        fun `does not match generic two-letter terms`() {
            val shortEntry = JandalPersona.NzTruthEntry(
                id = "nz_short",
                term = "NZ",
                category = "culture",
                definition = "New Zealand abbreviation.",
                triggerContext = "When the user says NZ.",
                vibeLevel = 1,
                vectorText = "NZ. New Zealand.",
                metadataJson = "{}",
            )
            assertNull(detectKnownNzTerm("what is NZ", listOf(shortEntry)))
        }
    }

    @Nested
    @DisplayName("NZ term lookup and mentions")
    inner class NzTermLookupTests {

        private fun entry(
            id: String,
            term: String,
            definition: String,
            aliases: List<String> = emptyList(),
            category: String = "maori",
        ) = JandalPersona.NzTruthEntry(
            id = id,
            term = term,
            category = category,
            definition = definition,
            triggerContext = "test",
            vibeLevel = 1,
            vectorText = term,
            metadataJson = "{}",
            aliases = aliases,
        )

        private val teReoEntries = listOf(
            entry("nz_146", "Tēnā koe", "Hello, said to one person."),
            entry("nz_130", "Whānau", "Extended family or family group."),
            entry(
                "nz_053",
                "Jandals",
                "Jandal is the New Zealand word for a flip-flop: a rubber sandal held on by a strap that runs between the big toe and the next toe. Common summer footwear across New Zealand. The name combines 'Japanese' and 'sandal'. Who introduced the footwear and coined the name is disputed. The Jandal name was trademarked in New Zealand in 1957.",
                aliases = listOf("Jandal"),
                category = "clothing",
            ),
            entry("nz_154", "Ka kite anō", "I'll see you again.", aliases = listOf("Ka kite", "Kakite")),
        )

        @Test
        fun `what does tena koe mean resolves with and without macrons`() {
            assertEquals("Tēnā koe", detectKnownNzTerm("what does tēnā koe mean", teReoEntries)?.term)
            assertEquals("Tēnā koe", detectKnownNzTerm("what does tena koe mean", teReoEntries)?.term)
        }

        @Test
        fun `ka kite short, run-together and macron-less forms retrieve the ka kite ano entry`() {
            val forms = listOf("ka kite anō", "ka kite ano", "kakite anō", "kakite ano", "kakite", "ka kite")
            forms.forEach { form ->
                assertEquals("Ka kite anō", detectKnownNzTerm("what does $form mean", teReoEntries)?.term, form)
                assertTrue(
                    buildNzTermMentionBlock("say $form to them", teReoEntries, "")
                        .contains("[NZ Context: Ka kite anō]"),
                    form,
                )
            }
        }

        @Test
        fun `plural jandals in an eight sentence request grounds the Jandals entry`() {
            val block = buildNzTermMentionBlock("Give me eight short sentences about jandals.", teReoEntries, "")
            assertTrue(block.contains("[NZ Context: Jandals]"))
        }

        @Test
        fun `origin questions about jandal ground the Jandals origin fact`() {
            listOf(
                "where does the word jandal come from",
                "why is it called a jandal",
                "why are you called Jandal",
            ).forEach { question ->
                val block = buildNzTermMentionBlock(question, teReoEntries, "")
                assertTrue(block.contains("[NZ Context: Jandals]"), question)
                assertTrue(block.contains("'Japanese' and 'sandal'"), question)
            }
        }

        @Test
        fun `pronunciation question grounds whanau with and without macrons`() {
            assertTrue(
                buildNzTermMentionBlock("how do you pronounce whānau", teReoEntries, "")
                    .contains("[NZ Context: Whānau]"),
            )
            assertTrue(
                buildNzTermMentionBlock("how do you pronounce whanau", teReoEntries, "")
                    .contains("[NZ Context: Whānau]"),
            )
        }

        @Test
        fun `mention block skips a term that retrieved context already carries`() {
            val existing = "[NZ Context: Whānau] Extended family or family group."
            assertEquals("", buildNzTermMentionBlock("how do you pronounce whanau", teReoEntries, existing))
        }

        @Test
        fun `uncurated te reo word gets no deterministic answer and no mention block`() {
            assertNull(detectKnownNzTerm("what does tangihanga mean", teReoEntries))
            assertEquals("", buildNzTermMentionBlock("what does tangihanga mean", teReoEntries, ""))
        }

        @Test
        fun `curated te reo word gets the fixed template, with and without macrons`() {
            val expected = "Here's how I say it: Whānau. $TE_AKA_PRONUNCIATION_POINTER"
            assertEquals(expected, pronunciationReply("how do you pronounce whānau?", teReoEntries))
            assertEquals(expected, pronunciationReply("how do you pronounce whanau", teReoEntries))
            assertEquals(expected, pronunciationReply("how do you pronounce the word whanau?", teReoEntries))
        }

        @Test
        fun `how do you say and pronunciation of route curated te reo words`() {
            val expected = "Here's how I say it: Tēnā koe. $TE_AKA_PRONUNCIATION_POINTER"
            assertEquals(expected, pronunciationReply("how do you say tena koe", teReoEntries))
            assertEquals(expected, pronunciationReply("Pronunciation of Tēnā koe.", teReoEntries))
        }

        @Test
        fun `curated word with a non-breaking space still routes`() {
            assertEquals(
                "Here's how I say it: Whānau. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("how do you pronounce\u00A0whanau", teReoEntries),
            )
        }

        @Test
        fun `wake lead, greeting and please in front of a pronunciation question route like the bare question`() {
            val leads = listOf(
                "Jandal, ",
                "jandal ",
                "Hey Jandal, ",
                "Hey, Jandal, ",
                "Kia ora Jandal, ",
                "e hoa, ",
                "please ",
                "Jandal, please ",
                "Kia ora, Jandal, ",
            )
            val questions = listOf(
                "can you pronounce whanau",
                "how do you pronounce whānau?",
                "how do you say tena koe",
                "how is whanau pronounced",
            )
            for (question in questions) {
                val bare = pronunciationReply(question, teReoEntries)
                assertNotNull(bare, question)
                for (lead in leads) {
                    assertEquals(bare, pronunciationReply(lead + question, teReoEntries), lead + question)
                    assertEquals(bare, deterministicNzReply(lead + question, teReoEntries), lead + question)
                }
            }
        }

        @Test
        fun `wake lead before a say question keeps the existing answer`() {
            assertEquals(
                pronunciationReply("how do you say hi", teReoEntries),
                pronunciationReply("Jandal, how do you say hi", teReoEntries),
            )
            // #2602: "hi" is a common English word, so it goes to the model rather than the Te Aka pointer.
            assertNull(pronunciationReply("Jandal, how do you say hi", teReoEntries, isEnglishWord = isCommonEnglish))
            assertNull(pronunciationReply("Jandal, how do you say hello", teReoEntries))
            assertNull(pronunciationReply("Hey Jandal, say hi", teReoEntries))
            assertNull(pronunciationReply("Jandal, can you pronounce hello", teReoEntries))
            assertNull(pronunciationReply("Kia ora Jandal, can you pronounce Sydney", teReoEntries))
        }

        @Test
        fun `wake lead before an NZ term question gets the same definition as the bare question`() {
            assertEquals(
                "Whānau: Extended family or family group.",
                deterministicNzReply("Jandal, what does whanau mean", teReoEntries),
            )
            assertEquals(
                "Whānau: Extended family or family group.",
                deterministicNzReply("Hey Jandal, what does whanau mean", teReoEntries),
            )
        }

        @Test
        fun `te reo words in te ao Maori, fauna and food categories get the curated reply`() {
            val categoryEntries = listOf(
                entry("nz_a", "Matariki", "The Māori New Year.", category = "te_ao_maori"),
                entry("nz_b", "Kererū", "New Zealand wood pigeon.", category = "fauna"),
                entry("nz_c", "Tūī", "A bird.", category = "fauna"),
                entry("nz_d", "Kumara", "Sweet potato.", category = "food"),
                entry("nz_e", "Ruru (Morepork)", "A native owl.", category = "fauna"),
            )
            assertEquals(
                "Here's how I say it: Matariki. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("how do you pronounce Matariki", categoryEntries),
            )
            assertEquals(
                "Here's how I say it: Kererū. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("can you pronounce kererū", categoryEntries),
            )
            assertEquals(
                "Here's how I say it: Tūī. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("how is tui pronounced", categoryEntries),
            )
            assertEquals(
                "Here's how I say it: Kumara. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("Jandal, how do you pronounce kumara", categoryEntries),
            )
            assertEquals(
                "Here's how I say it: Ruru. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("how do you pronounce ruru", categoryEntries),
            )
        }

        @Test
        fun `English entries outside the maori category never get the curated reply`() {
            val englishEntries = listOf(
                entry("nz_f", "Mint", "Excellent.", category = "slang"),
                entry("nz_g", "Primo", "Excellent, from the Italian primo.", category = "slang"),
                entry("nz_h", "Feijoa", "A fruit.", category = "food"),
                entry("nz_i", "Taika Waititi", "A film director.", category = "pop_culture"),
            )
            assertNull(pronunciationReply("how do you pronounce mint", englishEntries))
            assertNull(pronunciationReply("how do you say mint", englishEntries))
            assertNull(pronunciationReply("how do you pronounce feijoa", englishEntries))
            assertNull(pronunciationReply("how do you say primo", englishEntries))
            // The spelling gate alone admits this one; it gets the pointer, never the curated reply.
            assertEquals(
                TE_AKA_PRONUNCIATION_POINTER,
                pronunciationReply("how do you pronounce Taika Waititi", englishEntries),
            )
            assertNull(pronunciationReply("how do you say Taika Waititi", englishEntries))
        }

        @Test
        fun `a leading the is stripped before the gate, so The Haka gets the curated reply`() {
            val haka = listOf(entry("nz_h", "The Haka", "A ceremonial dance.", category = "te_ao_maori"))
            assertEquals(
                "Here's how I say it: Haka. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("how do you pronounce the haka", haka),
            )
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you pronounce the haka", emptyList()))
            assertNull(pronunciationReply("how do you pronounce the", emptyList()))
            assertNull(pronunciationReply("how do you pronounce the hello", emptyList()))
        }

        @Test
        fun `NZ definition lookup keeps the base keys, so covid 19 and haka without The go to the model`() {
            val truths = listOf(
                entry("nz_c", "COVID-19 (The Team of 5 Million)", "A pandemic.", category = "history"),
                entry("nz_h", "The Haka", "A ceremonial dance.", category = "te_ao_maori"),
            )
            assertNull(deterministicNzReply("what is covid 19", truths))
            assertNull(deterministicNzReply("what is COVID-19", truths))
            assertNull(deterministicNzReply("what is haka", truths))
            assertEquals(
                "The Haka: A ceremonial dance.",
                deterministicNzReply("what is the haka", truths),
            )
        }

        @Test
        fun `te reo place names in the TTS lexicon answer with the lexicon spelling`() {
            val lexiconWords = listOf("Tauranga", "Whakatāne", "Aotearoa", "Jandal")
            val lexicon: (String) -> String? = { term -> lexiconWords.firstOrNull { nzLookupKey(it) == nzLookupKey(term) } }
            assertEquals(
                "Here's how I say it: Tauranga. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("how do you pronounce Tauranga", emptyList(), lexicon),
            )
            assertEquals(
                "Here's how I say it: Whakatāne. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("can you pronounce whakatane", emptyList(), lexicon),
            )
            assertEquals(
                "Here's how I say it: Aotearoa. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("how is Aotearoa pronounced", emptyList(), lexicon),
            )
            assertEquals(
                "Here's how I say it: Tauranga. $TE_AKA_PRONUNCIATION_POINTER",
                deterministicNzReply("Jandal, how do you pronounce tauranga", emptyList(), lexicon),
            )
        }

        @Test
        fun `lexicon words that are not te reo spellings and unlisted names never get the curated reply`() {
            val lexicon: (String) -> String? = { term -> listOf("Jandal").firstOrNull { nzLookupKey(it) == nzLookupKey(term) } }
            assertNull(pronunciationReply("how do you pronounce Jandal", emptyList(), lexicon))
            assertNull(pronunciationReply("how do you pronounce Hamilton", emptyList(), lexicon))
        }

        @Test
        fun `uncurated te reo word gets only the Te Aka pointer, never a respelling`() {
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you pronounce tangihanga", teReoEntries))
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you pronounce pōwhiri?", teReoEntries))
        }

        private val soundAlikeEntries = listOf(
            entry("nz_175", "Tangihanga", "Māori funeral rites and the mourning period."),
            entry("nz_176", "Pōwhiri", "Māori welcome ceremony on a marae."),
            entry("nz_130", "Whānau", "Extended family or family group."),
            entry("nz_161", "Kererū", "New Zealand wood pigeon.", category = "fauna"),
            entry("nz_162", "Mahi", "Work."),
        )
        private val soundAlikeLexicon = listOf(
            "Whakatāne", "Tauranga", "Aotearoa", "Kōrero", "hāngī", "Taupō", "Jandal", "tangi", "haka",
        )
        private val soundAlikeSpelling: (String) -> String? = { term ->
            soundAlikeLexicon.firstOrNull { nzLookupKey(it) == nzLookupKey(term) }
        }

        private fun soundAlikeReply(text: String): String? =
            pronunciationReply(text, soundAlikeEntries, soundAlikeSpelling, lexiconWords = { soundAlikeLexicon })

        @Test
        fun `how do you say and pronounce route a recogniser mangle of a te reo word to its spelling`() {
            val tangihanga = "Here's how I say it: Tangihanga. $TE_AKA_PRONUNCIATION_POINTER"
            assertEquals(tangihanga, soundAlikeReply("how do you say Tangy Hanger"))
            assertEquals(tangihanga, soundAlikeReply("how do you pronounce Tangy Hanger?"))
            assertEquals(tangihanga, soundAlikeReply("Kia ora Jandal, how do you say Tangy Hanger"))
            assertEquals("Here's how I say it: Whānau. $TE_AKA_PRONUNCIATION_POINTER", soundAlikeReply("how do you say Fanau"))
            assertEquals(
                "Here's how I say it: Whakatāne. $TE_AKA_PRONUNCIATION_POINTER",
                soundAlikeReply("how do you say Wakatane"),
            )
            // "Taurange" passes the spelling gate ("nge"), so only an exact spelling match counts (#2587 H1).
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, soundAlikeReply("how do you say Taurange"))
            assertEquals("Here's how I say it: Pōwhiri. $TE_AKA_PRONUNCIATION_POINTER", soundAlikeReply("how do you say Powiri"))
            assertEquals("Here's how I say it: Kererū. $TE_AKA_PRONUNCIATION_POINTER", soundAlikeReply("how do you say Kerreru"))
            // "Aotearowa" and "Pohiri" are spelled te reo, so only an exact spelling match counts (#2587 H1).
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, soundAlikeReply("how do you say Aotearowa"))
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, soundAlikeReply("how do you say Pohiri"))
        }

        @Test
        fun `spelled te reo words outside the pool keep the pointer and are never corrected to another word`() {
            listOf("Waitangi", "wairua", "taurapa").forEach { word ->
                assertEquals(TE_AKA_PRONUNCIATION_POINTER, soundAlikeReply("how do you say $word"), word)
            }
            // Two-token "say" questions get no pointer under the existing gate, so this stays null.
            assertNull(soundAlikeReply("how do you say Te Rangi"))
        }

        @Test
        fun `sound keys collapse doubled letters and fold te reo sounds`() {
            assertEquals("kereru", soundKey("kerreru"))
            assertEquals("taNihaNer", soundKey("Tangy Hanger"))
            assertEquals("fanau", soundKey("Whānau"))
        }

        @Test
        fun `the distance bound uses the shorter key so Mallory cannot reach Maori`() {
            assertNull(teReoSoundAlikeMatch("Mallory", listOf("Maori")))
            // Seven letters against a six-letter te reo key: the shorter key sets the bound, so no edit is allowed.
            assertNull(teReoSoundAlikeMatch("Kakumar", listOf("Kakuma")))
        }

        @Test
        fun `keys under seven letters allow no edit, seven to eight allow one, longer allow two`() {
            assertNull(teReoSoundAlikeMatch("Kakuri", listOf("Kakuma")))
            assertNull(teReoSoundAlikeMatch("Cavity", listOf("Kapiti")))
            assertEquals("Tauranga", teReoSoundAlikeMatch("Taurange", listOf("Tauranga")))
            assertNull(teReoSoundAlikeMatch("Kakurii", listOf("Kakumaa")))
            assertEquals("Tangihanga", teReoSoundAlikeMatch("Tangy Hanger", listOf("Tangihanga")))
        }

        @Test
        fun `a subject of more than three tokens never takes a sound-alike match`() {
            assertNull(soundAlikeReply("how do you say Tan gy Han ger"))
            assertEquals("Tangihanga", teReoSoundAlikeMatch("Tangy Hanger", listOf("Tangihanga")))
        }

        @Test
        fun `sound-alike matching stays in the how do you say and pronounce frame`() {
            assertNull(soundAlikeReply("how is Tangy Hanger pronounced"))
            assertNull(soundAlikeReply("say Tangy Hanger"))
            assertNull(soundAlikeReply("can you say Tangy Hanger"))
        }

        @Test
        fun `an ambiguous sound-alike match falls through to the model`() {
            assertNull(teReoSoundAlikeMatch("Kerero", listOf("Kererū", "Kōrero")))
            assertNull(teReoSoundAlikeMatch("Kerero", listOf("Kererū")))  // six letters: exact sound only
        }

        @Test
        fun `the first-sound guard blocks a two-word subject one edit from a te reo word`() {
            // "dangi hanga" is one edit from tangihanga with the same vowels and length, so only the first-sound guard stops it.
            assertNull(teReoSoundAlikeMatch("Dangy Hanga", listOf("Tangihanga")))
        }

        @Test
        fun `a seven-letter key allows one edit, not two, even for a two-word subject`() {
            // "tamarie" (two words: "tama rie") is two edits from tamariki; both keys are 7 to 8 letters with no doubles.
            assertNull(teReoSoundAlikeMatch("Tama rie", listOf("Tamariki")))
        }

        @Test
        fun `a single english word gets only one edit even at eight letters`() {
            // "tamarire" is two edits from tamariki at eight letters; a single word is capped at one edit.
            assertNull(teReoSoundAlikeMatch("Tamarire", listOf("Tamariki")))
        }

        @Test
        fun `a tie between two eight-letter candidates falls through to the model`() {
            // "tamariku" is one edit from both tamariki and tamarike; the tie must return null, not the first word.
            assertNull(teReoSoundAlikeMatch("Tamariku", listOf("Tamariki", "Tamarike")))
        }

        @Test
        fun `the exact spelling fold keeps ng, so manga is not mana`() {
            assertNull(teReoExactSpellingMatch("manga", listOf("Mana")))
        }

        @Test
        fun `ordinary English words in the how do you say frame get no sound-alike te reo reply`() {
            // Te-reo-shaped English ("tea", "pie", "tomato") already gets the Te Aka pointer from the spelling gate;
            // that existing behaviour is not a sound-alike match, so only a sound-alike reply counts as a false match.
            val words = listOf(
                "tea", "pie", "hello", "thank you", "tomato", "Wellington", "hangar", "tango", "monkey", "fakataney",
                "tangy", "tanga", "mango", "honey", "taco", "Sydney", "Melbourne", "Auckland", "Christchurch", "Canada",
                "Mexico", "Hamilton", "pineapple", "banana", "computer", "kitchen", "sandwich", "elephant", "giraffe",
                "chocolate", "spaghetti", "biscuit", "hamburger", "kangaroo", "karate", "coffee", "sunshine", "pajamas",
                "tangerine", "hanger", "tanker", "Tango Hanger", "whale", "Jandal", "Monday", "Fiji", "Samoa", "Venice",
                "Tiger",
            )
            assertTrue(words.size >= 30)
            val falsePositives = words.filter { word ->
                soundAlikeReply("how do you say $word")?.startsWith("Here's how I say it") == true
            }
            assertEquals(emptyList<String>(), falsePositives)
        }

        @Test
        fun `non-te-reo curated entry is not routed to the Te Aka pointer or the curated template`() {
            assertNull(pronunciationReply("how do you pronounce jandal", teReoEntries))
            assertNull(pronunciationReply("can you pronounce jandals", teReoEntries))
        }

        @Test
        fun `can you pronounce and could you pronounce route like how do you pronounce`() {
            val expected = "Here's how I say it: Whānau. $TE_AKA_PRONUNCIATION_POINTER"
            assertEquals(expected, pronunciationReply("Can you pronounce whanau", teReoEntries))
            assertEquals(expected, pronunciationReply("can you pronounce whanau?", teReoEntries))
            assertEquals(expected, pronunciationReply("Could you pronounce whānau?", teReoEntries))
            assertEquals(expected, pronunciationReply("could you say whanau", teReoEntries))
            assertEquals(expected, pronunciationReply("how would you say whanau", teReoEntries))
            assertEquals(expected, pronunciationReply("how do I say whanau", teReoEntries))
            assertEquals(expected, pronunciationReply("how is whanau pronounced?", teReoEntries))
            assertEquals(expected, pronunciationReply("say whanau", teReoEntries))
        }

        @Test
        fun `can you pronounce an uncurated te reo spelling gets only the Te Aka pointer`() {
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("can you pronounce tangihanga", teReoEntries))
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how is tangihanga pronounced", teReoEntries))
        }

        @Test
        fun `non-te-reo words are not routed to the Te Aka pointer`() {
            listOf(
                "how do you pronounce Fano",
                "can you pronounce hello",
                "can you pronounce Jandal",
                "could you pronounce Sydney",
                "how is Fano pronounced",
                "pronounce Fano",
                "how do you pronounce a",
            ).forEach { question ->
                assertNull(pronunciationReply(question, teReoEntries), question)
            }
        }

        @Test
        fun `bare say and can-you-say forms do not guess the Te Aka pointer for ordinary words`() {
            listOf(
                "say hi",
                "say hello to my mum",
                "can you say hi",
                "could you say mama",
                "can you say tangihanga",
                "say tangihanga",
                "how do you say hello",
                "how do you say chur",
                "how do you say hello to my mum",
            ).forEach { question ->
                assertNull(pronunciationReply(question, teReoEntries), question)
            }
        }

        @Test
        fun `how do you say a single te reo token gets the Te Aka pointer`() {
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you say tangihanga", teReoEntries))
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how would you say Matariki?", teReoEntries))
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do I say tangihanga", teReoEntries))
        }

        // #2602: a stand-in for the bundled English vocabulary (whole words), injected so the JVM test is deterministic.
        private val commonEnglish = setOf(
            "tea", "pie", "tomato", "karate", "kiwi", "necessary", "nike", "hawaii", "mario", "tango", "mango",
            "hi", "hello", "sauce", "tomato", "hanger", "tangy", "hangar", "monkey", "kai", "mana",
            // Te reo words the vocabulary also lists: hui, maui, wai, kia, ao are allow-listed; the rest go to the model.
            "hui", "maui", "wai", "kia", "ao", "tuna", "pa", "papa", "mere", "aka", "ka", "ki", "ra", "tau", "hue",
            // The mention branch needs these to be English-shaped, or the mention tests prove nothing.
            "maori", "te",
        )

        private val isCommonEnglish: (String) -> Boolean = { word -> commonEnglish.contains(word.lowercase()) }

        private fun englishGateReply(text: String): String? =
            pronunciationReply(text, teReoEntries, isEnglishWord = isCommonEnglish)

        @Test
        fun `english words that pass the phonotactic gate get no te reo pointer`() {
            listOf(
                "how do you say tea", "how do you pronounce pie", "how do you say tomato", "how do you pronounce karate",
                "how do you say kiwi", "how do you pronounce Nike", "how do you say Hawaii", "how do you pronounce Mario",
                "how do you say Tango", "how do you say mango", "can you pronounce tomato", "how is tomato pronounced",
                "how do you pronounce tomato sauce", "how do you say Tango Hanger", "how do you pronounce hi",
                "Kia ora Jandal, how do you say tomato", "how do you say tomato please",
            ).forEach { question ->
                assertNull(englishGateReply(question), question)
            }
        }

        @Test
        fun `allow-listed te reo words that the vocabulary also lists keep the pointer`() {
            listOf("how do you say hui", "how do you say Maui", "how do you say wai", "how do you say kia", "how do you say ao")
                .forEach { question ->
                    assertEquals(TE_AKA_PRONUNCIATION_POINTER, englishGateReply(question), question)
                }
        }

        @Test
        fun `ambiguous te reo words the vocabulary lists go to the model`() {
            assertNull(englishGateReply("how do you say tuna"))
            assertNull(englishGateReply("how do you pronounce papa"))
        }

        @Test
        fun `a mixed english and te reo subject keeps the pointer`() {
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, englishGateReply("how do you pronounce mana wairua"))
        }

        @Test
        fun `te reo words with a macron or an unlisted te reo spelling keep the pointer`() {
            listOf(
                "how do you say pōwhiri", "how do you pronounce Māori",
                "how do you say wairua", "how do you pronounce taurapa", "how do you say Waitangi",
                "how do you say tangihanga", "how do you pronounce Matariki",
            ).forEach { question ->
                assertEquals(TE_AKA_PRONUNCIATION_POINTER, englishGateReply(question), question)
            }
        }

        @Test
        fun `a te reo or Maori mention in the question keeps the pointer for an english-shaped word`() {
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, englishGateReply("how do you pronounce tomato te reo"))
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, englishGateReply("how do you pronounce tomato Maori"))
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, englishGateReply("how do you pronounce karate, te reo?"))
            // "in" is the other-language phrase, so this stays null whatever the subject.
            assertNull(englishGateReply("how do you say tomato in Japanese"))
            assertNull(englishGateReply("how do you say tomato in te reo"))
        }

        @Test
        fun `an english word that is a curated te reo entry still gets the curated reply`() {
            val haka = listOf(entry("nz_h", "Haka", "A ceremonial dance.", category = "te_ao_maori"))
            assertEquals(
                "Here's how I say it: Haka. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("how do you say haka", haka, isEnglishWord = isCommonEnglish),
            )
        }

        @Test
        fun `quoted te reo tokens pass the spelling gate`() {
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you pronounce \"tangihanga\"", teReoEntries))
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you say 'tangihanga'?", teReoEntries))
            assertTrue(isTeReoSpelling("\u201Ctangihanga\u201D"))
            assertFalse(isTeReoSpelling("\"chur\""))
        }

        @Test
        fun `polite and adverb words around the subject are ignored`() {
            val expected = "Here's how I say it: Whānau. $TE_AKA_PRONUNCIATION_POINTER"
            assertEquals(expected, pronunciationReply("can you pronounce whanau please", teReoEntries))
            assertEquals(expected, pronunciationReply("how do you pronounce whanau correctly", teReoEntries))
            assertEquals(expected, pronunciationReply("can you please pronounce whanau", teReoEntries))
            assertEquals(expected, pronunciationReply("can you pronounce whanau for me", teReoEntries))
            assertEquals(expected, pronunciationReply("how do you say whanau properly", teReoEntries))
            assertEquals(expected, pronunciationReply("could you please say whanau again", teReoEntries))
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("can you please pronounce tangihanga", teReoEntries))
        }

        @Test
        fun `how is X pronounced and NBSP forms route with polite words stripped`() {
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how is tangihanga pronounced please", teReoEntries))
            assertEquals(
                "Here's how I say it: Whānau. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("how do you pronounce whanau correctly", teReoEntries),
            )
            assertEquals(
                "Here's how I say it: Whānau. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("how do you pronounce\u00A0whanau\u00A0correctly", teReoEntries),
            )
            assertEquals(
                "Here's how I say it: Whānau. $TE_AKA_PRONUNCIATION_POINTER",
                pronunciationReply("can you pronounce whanau\u00A0please", teReoEntries),
            )
        }

        @Test
        fun `English words still go to the model with the new single-token and polite-word forms`() {
            assertNull(pronunciationReply("how do you say hello", teReoEntries))
            assertNull(pronunciationReply("how do you say chur", teReoEntries))
            assertNull(pronunciationReply("can you please pronounce hello", teReoEntries))
            assertNull(pronunciationReply("can you pronounce please", teReoEntries))
        }

        @Test
        fun `spelling gate accepts te reo orthography and rejects other spellings`() {
            listOf("whanau", "whānau", "Tangihanga", "pōwhiri", "kia ora", "ngā mihi").forEach { word ->
                assertTrue(isTeReoSpelling(word), word)
            }
            listOf("Fano", "hello", "jandal", "strength", "sky", "a", "", "hi there").forEach { word ->
                assertFalse(isTeReoSpelling(word), word)
            }
        }

        @Test
        fun `other-language and non-pronunciation questions are not routed`() {
            assertNull(pronunciationReply("how do you say goodbye in Japanese", teReoEntries))
            assertNull(pronunciationReply("can you pronounce whanau in Japanese", teReoEntries))
            assertNull(pronunciationReply("how do you say thank you in te reo", teReoEntries))
            assertNull(pronunciationReply("what does whanau mean", teReoEntries))
            assertNull(pronunciationReply("can you tell me about whanau", teReoEntries))
        }

        @Test
        fun `deterministic reply gives the pronunciation template before the definition`() {
            assertEquals(
                "Here's how I say it: Whānau. $TE_AKA_PRONUNCIATION_POINTER",
                deterministicNzReply("how do you pronounce whanau", teReoEntries),
            )
            assertEquals("Whānau: Extended family or family group.", deterministicNzReply("what does whanau mean", teReoEntries))
        }
    }


    @Nested
    inner class BuildKnownNzContextReplyTests {

        @Test
        fun `quotes Monique first with ad context for direct say questions`() {
            val question = "What does Monique say?"
            val entry = detectKnownNzTerm(question, sampleEntries)!!

            assertEquals(
                "\"Monique says you're dumb for even asking.\" A line from the 2011 NZTA Ghost Chips drink-driving ad, used as a cheeky comeback to a silly question.",
                buildKnownNzContextReply(entry, question),
            )
        }

        @Test
        fun `keeps what is nek minnit definition reply clear of model instructions`() {
            val question = "What is nek minnit"
            val entry = detectKnownNzTerm(question, sampleEntries)!!
            val reply = buildKnownNzContextReply(entry, question)

            assertEquals(
                "Nek Minnit: A New Zealand meme about an abrupt, often comic change of events, made famous by Levi Hawken's viral scooter video. Kiwis use it to set up a sudden comic twist, e.g. 'Left my scooter outside the dairy. Nek minnit, gone.'.",
                reply,
            )
            assertFalse(reply.contains("trigger"))
            assertFalse(reply.contains("DO NOT"))
        }

        @Test
        fun `builds reply for wharepaku entry`() {
            val entry = sampleEntries.first { it.term == "Wharepaku" }
            val result = buildKnownNzContextReply(entry)
            assertTrue(result.contains("Wharepaku"))
            assertTrue(result.contains("toilet") || result.contains("restroom") || result.contains("bathroom"))
            assertTrue(result.endsWith("."))
        }

        @Test
        fun `builds reply for chocka entry`() {
            val entry = sampleEntries.first { it.term == "Chocka" }
            val result = buildKnownNzContextReply(entry)
            assertTrue(result.contains("Chocka"))
            assertTrue(result.contains("full") || result.contains("packed") || result.contains("chock-a-block"))
        }

        @Test
        fun `builds reply for taniwha entry`() {
            val entry = sampleEntries.first { it.term == "Taniwha" }
            val result = buildKnownNzContextReply(entry)
            assertTrue(result.contains("Taniwha"))
            assertTrue(result.contains("guardian") || result.contains("kaitiaki"))
        }

        @Test
        fun `builds reply for kumara entry`() {
            val entry = sampleEntries.first { it.term == "Kumara" }
            val result = buildKnownNzContextReply(entry)
            assertTrue(result.contains("Kumara"))
            assertTrue(result.contains("sweet potato"))
        }
    }

    @Test
    fun `action verbs count only when they start a command`() {
        for (q in listOf(
            "Add eggs to my shopping list",
            "what's my favourite coffee and add it to my shopping list",
            "Set a timer for 10 minutes",
            "Can you remind me to call Mum",
            "please book a table",
            "What's my favourite coffee? Then add it to my list",
            // A request in a later clause, however it is introduced, must keep tools on.
            "What did I ask you earlier \u2014 add it to my shopping list",
            "What did I say just now about eggs? Ok add them to my list",
            "What did I ask you earlier about the timer? Let me set it",
            "What did I ask you earlier about the timer? Now set it again",
            "What did I ask you earlier about milk? I need you to add it to my list",
        )) {
            assertTrue(containsExplicitToolActionVerb(q), q)
        }
        for (q in listOf(
            "What's my favourite game to play?",
            "What did I order last time?",
            "What did I check in last week?",
            "What's my plan for Saturday?",
            // A verb later in the sentence that is not a command keeps the recall grounded.
            "What's my favourite drink, the one I order at the cafe?",
            "What's my favourite meal, the one I make on Sundays?",
            "What did I tell you about my sister? I want to check something.",
            "What's my favourite colour? I need to plan a party.",
            "What did I tell you about my job?",
        )) {
            assertFalse(containsExplicitToolActionVerb(q), q)
        }
    }

    @Test
    fun `recovery failure opens the chat chooser with its actions and message`() {
        val actions = listOf(
            SettingsAction("Add to contacts", SettingsDeepLink("contact_aliases", mapOf("alias" to "wife"))),
            SettingsAction("Choose from contacts", SettingsDeepLink("contact_aliases", mapOf("pick" to "true"))),
        )
        val failure = SkillResult.Failure(
            skillName = "make_call",
            error = "I don't know who your wife is yet. Add them in Tools, People and Contacts.",
            technicalDetail = "Unresolved contact: make_call",
            actions = actions,
        )

        val state = settingsActionStateFor(failure)

        assertNotNull(state)
        assertEquals(failure.error, state!!.message)
        assertEquals(actions, state.actions)
    }

    @Test
    fun `plain failure opens no chat chooser`() {
        val failure = SkillResult.Failure(skillName = "make_call", error = "Dialer exploded")

        assertNull(settingsActionStateFor(failure))
    }
}
