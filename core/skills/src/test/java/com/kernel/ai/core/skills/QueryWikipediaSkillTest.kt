package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.js.JsSkillRendererGoneException
import com.kernel.ai.core.skills.js.JsSkillRunner
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QueryWikipediaSkillTest {

    private val runner: JsSkillRunner = mockk()
    private val skill = QueryWikipediaSkill(runner, homeCountry(null))

    @Test
    fun `execute delegates to query-wikipedia js skill`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Constantinople")) } returns "Result"

        val result = skill.execute(
            SkillCall(
                skillName = "query_wikipedia",
                arguments = mapOf("query" to "Constantinople"),
            ),
        )

        assertInstanceOf(SkillResult.Success::class.java, result)
        assertTrue((result as SkillResult.Success).content.startsWith("Result"))
        coVerify(exactly = 1) { runner.execute("query-wikipedia", mapOf("query" to "Constantinople")) }
    }

    private val samberg = WikipediaArticleEvidence(
        title = "Andy Samberg",
        url = "https://en.wikipedia.org/wiki/Andy_Samberg",
        summary = "Andy Samberg is an American comedian, actor and musician.",
        extract = """
            Andy Samberg is an American comedian, actor and musician.
            == Early life and education ==
            Samberg was born in Berkeley, California. He was raised in a Jewish family.
            == Career ==
            Samberg became a featured player on Saturday Night Live in 2005.
            == Personal life ==
            Samberg married musician Joanna Newsom in 2013. He has described his Jewish heritage.
            == References ==
            "Jewish comedians", a list article.
        """.trimIndent(),
    )

    private fun evidenceJson(evidence: WikipediaArticleEvidence): String = org.json.JSONObject(
        mapOf(
            "title" to evidence.title,
            "url" to evidence.url,
            "summary" to evidence.summary,
            "extract" to evidence.extract,
        ),
    ).toString()

    private suspend fun ask(query: String, question: String): SkillResult = skill.execute(
        SkillCall(
            skillName = "query_wikipedia",
            arguments = mapOf("query" to query, QueryWikipediaSkill.QUESTION_ARGUMENT to question),
        ),
    )

    @Test
    fun `factual question returns relevant article passages for the model to answer from`() = runTest {
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg", "mode" to "evidence"))
        } returns evidenceJson(samberg)

        val result = ask("Andy Samberg", "Is Andy Samberg Jewish?")

        assertInstanceOf(SkillResult.Success::class.java, result)
        val content = (result as SkillResult.Success).content
        assertTrue(content.contains("\"Is Andy Samberg Jewish?\""))
        assertTrue(content.contains("Source: https://en.wikipedia.org/wiki/Andy_Samberg"))
        assertTrue(content.contains("- [Early life and education] Samberg was born in Berkeley, California. He was raised in a Jewish family."))
        assertTrue(content.contains("- [Personal life] Samberg married musician Joanna Newsom in 2013. He has described his Jewish heritage."))
        assertFalse(content.contains("Saturday Night Live"), "career passage does not answer the question")
        assertTrue(content.length <= WIKIPEDIA_MAX_EVIDENCE_CHARS)
        assertFalse(content.contains("Jewish comedians"), "reference sections are not evidence")
    }

    @Test
    fun `speech-like question still matches evidence once the model resolves the subject`() = runTest {
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg", "mode" to "evidence"))
        } returns evidenceJson(samberg)

        val content = (ask("Andy Samberg", "Is Andy Samberger Jew") as SkillResult.Success).content

        assertTrue(content.contains("He was raised in a Jewish family."))
        assertFalse(content.contains("Saturday Night Live"))
    }

    @Test
    fun `search question on Wikipedia prefix still returns factual evidence`() = runTest {
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg", "mode" to "evidence"))
        } returns evidenceJson(samberg)

        val result = ask("Andy Samberg", "Search who is Andy Samberg on Wikipedia?")

        assertInstanceOf(SkillResult.Success::class.java, result)
        assertTrue((result as SkillResult.Success).content.contains("who is Andy Samberg"))
        coVerify(exactly = 1) {
            runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg", "mode" to "evidence"))
        }
    }

    @Test
    fun `Wikipedia who is prefix still returns factual evidence`() = runTest {
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg", "mode" to "evidence"))
        } returns evidenceJson(samberg)

        val result = ask("Andy Samberg", "Wikipedia who is Andy Samberg?")

        assertInstanceOf(SkillResult.Success::class.java, result)
        assertTrue((result as SkillResult.Success).content.contains("who is Andy Samberg"))
        coVerify(exactly = 1) {
            runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg", "mode" to "evidence"))
        }
    }

    @Test
    fun `question the article does not address yields no passages and an insufficient-evidence rule`() = runTest {
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg", "mode" to "evidence"))
        } returns evidenceJson(samberg)

        val content = (ask("Andy Samberg", "Does Andy Samberg own a sailboat?") as SkillResult.Success).content

        assertTrue(content.contains("No other passage in the article mentions the question's terms."))
        assertTrue(content.contains("say Wikipedia does not establish it"))
        assertFalse(content.contains("Relevant passages:"))
    }

    @Test
    fun `unresolved entity question reports no evidence instead of a direct reply`() = runTest {
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Andyberg", "mode" to "evidence"))
        } returns "No Wikipedia results found for: Andyberg"

        val result = ask("Andyberg", "Is Andy Samberg")

        assertInstanceOf(SkillResult.Success::class.java, result)
        val content = (result as SkillResult.Success).content
        assertTrue(content.startsWith("No confident Wikipedia article found for: Andyberg"))
        assertTrue(content.contains("do not guess"))
    }

    @Test
    fun `non-question request keeps the direct article summary`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg")) } returns "Summary"

        val result = ask("Andy Samberg", "Tell me about Andy Samberg on Wikipedia")

        // Owner decision (#2437): ordinary articles are model input, not a verbatim reply.
        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertTrue(success.content.startsWith("Summary"))
        assertTrue(success.content.contains("Answer the user from this article in your own words"))
    }

    @Test
    fun `passage selection is bounded in count and length`() {
        val longParagraph = "Opening sentence. " + "The jewish community filler text. ".repeat(60)
        val extract = (1..6).joinToString("\n") { "== Section $it ==\n$longParagraph" }

        val passages = selectWikipediaPassages(extract, listOf("jewish"))

        assertEquals(WIKIPEDIA_MAX_EVIDENCE_PASSAGES, passages.size)
        assertEquals(listOf("Section 1", "Section 2"), passages.map { it.heading })
        passages.forEach { assertTrue(it.text.length <= WIKIPEDIA_MAX_PASSAGE_CHARS + 2) }
        assertTrue(passages.first().text.startsWith("…The jewish community"))
    }

    @Test
    fun `formatted evidence stays within the whole block character cap`() {
        val longPassage = "Jewish family evidence. " + "Jewish community details. ".repeat(50)
        val oversized = samberg.copy(
            title = "T".repeat(100),
            url = "https://en.wikipedia.org/wiki/" + "u".repeat(200),
            summary = "Summary sentence. ".repeat(100),
            extract = (1..4).joinToString("\n") {
                "== ${"Long heading ".repeat(5)}$it ==\n$longPassage"
            },
        )

        val content = formatWikipediaEvidence("Is Andy Samberg Jewish? ".repeat(20), oversized)

        assertTrue(content.length <= WIKIPEDIA_MAX_EVIDENCE_CHARS)
        assertEquals(2, content.lineSequence().count { it.startsWith("- ") })
    }

    @Test
    fun `passages matching more question terms rank first`() {
        val extract = "== A ==\nHe was born in Berkeley.\n== B ==\nHe was born in Berkeley, California."

        val passages = selectWikipediaPassages(extract, listOf("born", "california"))

        assertEquals(listOf("B", "A"), passages.map { it.heading })
    }

    @Test
    fun `execute rejects unrelated fuzzy result for identifier like query`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "SM-918B")) } returns
            "Sodium lignosulfonate\n\nA lignosulfonate compound."

        val result = skill.execute(
            SkillCall(
                skillName = "query_wikipedia",
                arguments = mapOf("query" to "SM-918B"),
            ),
        )

        val reply = assertInstanceOf(SkillResult.Success::class.java, result)
        assertEquals("No confident Wikipedia result found for: SM-918B", reply.content)
    }

    @Test
    fun `execute keeps identifier result when title contains the requested id`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Samsung sm-918b")) } returns
            "Samsung SM-S918B\n\nSamsung device summary."

        val result = skill.execute(
            SkillCall(
                skillName = "query_wikipedia",
                arguments = mapOf("query" to "Samsung sm-918b"),
            ),
        )

        val reply = assertInstanceOf(SkillResult.Success::class.java, result)
        assertTrue(reply.content.startsWith("Samsung SM-S918B\n\nSamsung device summary."))
    }

    @Test
    fun `execute keeps natural language query results when only later tokens contain digits`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Battle of 1812")) } returns
            "War of 1812\n\nA conflict between the United States and the United Kingdom."

        val result = skill.execute(
            SkillCall(
                skillName = "query_wikipedia",
                arguments = mapOf("query" to "Battle of 1812"),
            ),
        )

        val reply = assertInstanceOf(SkillResult.Success::class.java, result)
        assertTrue(
            reply.content.startsWith("War of 1812\n\nA conflict between the United States and the United Kingdom."),
        )
    }

    @Test
    fun `execute rejects title whose plain words only form an identifier subsequence`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "AB12")) } returns
            "Alberta Highway 12\n\nA provincial highway in Alberta."

        val result = skill.execute(
            SkillCall(
                skillName = "query_wikipedia",
                arguments = mapOf("query" to "AB12"),
            ),
        )

        val reply = assertInstanceOf(SkillResult.Success::class.java, result)
        assertEquals("No confident Wikipedia result found for: AB12", reply.content)
    }

    @Test
    fun `fullInstructions stay focused on wikipedia and omit forecast guidance`() {
        val instructions = skill.fullInstructions

        assertTrue(instructions.contains("queryWikipedia(query="))
        assertTrue(instructions.contains("Call the queryWikipedia tool directly"))
        assertTrue(instructions.contains("query=\"Constantinople\""))
        assertFalse(instructions.contains("forecast_days (1–7)"))
        assertFalse(instructions.contains("ALWAYS call this tool for weather"))
    }

    @Test
    fun `instructions and description steer away from conversions and arithmetic`() {
        val instructions = skill.fullInstructions.lowercase()
        val description = skill.description.lowercase()

        assertTrue(instructions.contains("do not use wikipedia for"))
        assertTrue(instructions.contains("conversion"))
        assertTrue(description.contains("conversion"))
        assertTrue(description.contains("not for"))
    }

    private suspend fun runQuery(query: String, question: String? = null): SkillResult = skill.execute(
        SkillCall(
            skillName = "query_wikipedia",
            arguments = mapOf("query" to query) + listOfNotNull(question?.let { QueryWikipediaSkill.QUESTION_ARGUMENT to it }),
        ),
    )

    @Test
    fun `runner timeout becomes a failure instead of escaping`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg")) } throws
            Exception("JS skill 'query-wikipedia' timed out after 15s")

        val failure = assertInstanceOf(SkillResult.Failure::class.java, runQuery("Andy Samberg"))

        assertEquals("query_wikipedia", failure.skillName)
        assertEquals(
            "Wikipedia lookup failed for 'Andy Samberg': JS skill 'query-wikipedia' timed out after 15s",
            failure.error,
        )
    }

    @Test
    fun `renderer gone becomes a failure instead of escaping`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg")) } throws
            JsSkillRendererGoneException()

        val failure = assertInstanceOf(SkillResult.Failure::class.java, runQuery("Andy Samberg"))

        assertEquals(
            "Wikipedia lookup failed for 'Andy Samberg': The JS renderer was interrupted; please try again.",
            failure.error,
        )
    }

    @Test
    fun `evidence lookup failure becomes a failure instead of escaping`() = runTest {
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg", "mode" to "evidence"))
        } throws JsSkillRendererGoneException()

        val failure = assertInstanceOf(
            SkillResult.Failure::class.java,
            runQuery("Andy Samberg", question = "Is Andy Samberg Jewish?"),
        )

        assertEquals("query_wikipedia", failure.skillName)
    }

    @Test
    fun `cancellation from the runner is rethrown, not converted to a failure`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg")) } throws
            CancellationException("cancelled")

        val thrown = runCatching { runQuery("Andy Samberg") }.exceptionOrNull()

        assertInstanceOf(CancellationException::class.java, thrown)
    }

    // #2437: a disambiguation page lists several topics. It must never be the reply.

    private val queenstownListing = "Wikipedia disambiguation page for: Queenstown\n\n" +
        "Queenstown is the name of several human settlements in New Zealand, Australia, the United States and Canada.\n\n" +
        "Read more: https://en.wikipedia.org/wiki/Queenstown"

    private val queenstownNz = WikipediaArticleEvidence(
        title = "Queenstown, New Zealand",
        url = "https://en.wikipedia.org/wiki/Queenstown,_New_Zealand",
        summary = "Queenstown is a resort town in the Otago region of New Zealand's South Island.",
        extract = "Queenstown is a resort town in the Otago region of New Zealand's South Island.",
    )

    private fun homeCountry(code: String?): HomeCountryProvider = mockk {
        every { homeCountryCode() } returns code
    }

    private fun disambiguationEvidenceJson(): String = org.json.JSONObject(
        mapOf(
            "title" to "Queenstown",
            "url" to "https://en.wikipedia.org/wiki/Queenstown",
            "summary" to "Queenstown is the name of several human settlements.",
            "extract" to "Queenstown is the name of several human settlements.",
            "disambiguation" to true,
        ),
    ).toString()

    @Test
    fun `disambiguation with a home country retries the qualified title and answers from that article`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Queenstown")) } returns queenstownListing
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Queenstown, New Zealand", "exact" to "true"))
        } returns "Queenstown, New Zealand\n\n${queenstownNz.summary}\n\nRead more: ${queenstownNz.url}"
        val skill = QueryWikipediaSkill(runner, homeCountry("nz"))

        val result = skill.execute(SkillCall("query_wikipedia", mapOf("query" to "Queenstown")))

        // A successful qualified article is model input, not a verbatim reply (#2437 expected 2).
        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertTrue(success.content.startsWith("Queenstown, New Zealand"))
        assertFalse(success.content.contains("several human settlements"))
        coVerify(exactly = 1) {
            runner.execute("query-wikipedia", mapOf("query" to "Queenstown, New Zealand", "exact" to "true"))
        }
    }

    @Test
    fun `disambiguation without a home country never posts the listing and lets the model answer or ask`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Queenstown")) } returns queenstownListing

        val result = QueryWikipediaSkill(runner, homeCountry(null)).execute(
            SkillCall("query_wikipedia", mapOf("query" to "Queenstown")),
        )

        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertFalse(success.content.contains("several human settlements"))
        assertTrue(success.content.contains("Ask the user which \"Queenstown\" they mean"))
        coVerify(exactly = 1) { runner.execute(any(), any()) }
    }

    @Test
    fun `disambiguation whose qualified retry is also a listing falls back to the model`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Queenstown")) } returns queenstownListing
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Queenstown, New Zealand", "exact" to "true"))
        } returns queenstownListing

        val result = QueryWikipediaSkill(runner, homeCountry("nz")).execute(
            SkillCall("query_wikipedia", mapOf("query" to "Queenstown")),
        )

        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertFalse(success.content.contains("several human settlements"))
    }

    @Test
    fun `factual question on a disambiguation page retries with the home country and answers from evidence`() = runTest {
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Queenstown", "mode" to "evidence"))
        } returns disambiguationEvidenceJson()
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Queenstown, New Zealand", "mode" to "evidence", "exact" to "true"))
        } returns org.json.JSONObject(
            mapOf(
                "title" to queenstownNz.title,
                "url" to queenstownNz.url,
                "summary" to queenstownNz.summary,
                "extract" to queenstownNz.extract,
            ),
        ).toString()
        val skill = QueryWikipediaSkill(runner, homeCountry("nz"))

        val result = skill.execute(
            SkillCall(
                "query_wikipedia",
                mapOf("query" to "Queenstown", QueryWikipediaSkill.QUESTION_ARGUMENT to "Is Queenstown in New Zealand?"),
            ),
        )

        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertTrue(success.content.contains("Article: Queenstown, New Zealand"))
        assertFalse(success.content.contains("several human settlements"))
    }

    @Test
    fun `normal article is not retried and goes to the model as a Success`() = runTest {
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Queenstown, New Zealand"))
        } returns "Queenstown, New Zealand\n\n${queenstownNz.summary}"
        val skill = QueryWikipediaSkill(runner, homeCountry("nz"))

        val result = skill.execute(SkillCall("query_wikipedia", mapOf("query" to "Queenstown, New Zealand")))

        val context = assertInstanceOf(SkillResult.Success::class.java, result).content
        assertTrue(context.startsWith("Queenstown, New Zealand\n\n${queenstownNz.summary}"))
        assertFalse(context.contains("Read more:"))
        coVerify(exactly = 1) { runner.execute(any(), any()) }
    }

    private val mercuryListing = "Wikipedia disambiguation page for: Mercury\n\n" +
        "Mercury may refer to: the planet Mercury, the chemical element, or Mercury NZ, a power company."

    @Test
    fun `qualified retry that lands on an unrelated article never reaches the reply`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Mercury")) } returns mercuryListing
        // The exact lookup returns a wrong article: the title does not start with "Mercury,".
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Mercury, New Zealand", "exact" to "true"))
        } returns "Mercury NZ\n\nMercury NZ is a New Zealand electricity generator and retailer."

        val result = QueryWikipediaSkill(runner, homeCountry("nz")).execute(
            SkillCall("query_wikipedia", mapOf("query" to "Mercury")),
        )

        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertFalse(success.content.contains("electricity generator"))
        assertTrue(success.content.contains("Ask the user which \"Mercury\" they mean"))
    }

    @Test
    fun `qualified retry that fails falls back to the model instead of a raw failure`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Queenstown")) } returns queenstownListing
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Queenstown, New Zealand", "exact" to "true"))
        } throws Exception("JS skill 'query-wikipedia' timed out after 15s")

        val result = QueryWikipediaSkill(runner, homeCountry("nz")).execute(
            SkillCall("query_wikipedia", mapOf("query" to "Queenstown")),
        )

        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertFalse(success.content.contains("several human settlements"))
    }

    @Test
    fun `user-facing line replaces the disambiguation fallback text and leaves other content alone`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Queenstown")) } returns queenstownListing
        val fallback = (
            QueryWikipediaSkill(runner, homeCountry(null)).execute(
                SkillCall("query_wikipedia", mapOf("query" to "Queenstown")),
            ) as SkillResult.Success
            ).content

        assertEquals(
            "Wikipedia lists several topics called Queenstown. Which one did you mean?",
            wikipediaModelFallback(fallback),
        )
        assertEquals(null, wikipediaModelFallback("Queenstown\n\nA resort town."))
    }

    @Test
    fun `model fallback for an article is the summary with its source and no model instruction`() = runTest {
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg"))
        } returns "Andy Samberg\n\nAn American comedian.\n\nRead more: https://en.wikipedia.org/wiki/Andy_Samberg"
        val context = (runQuery("Andy Samberg") as SkillResult.Success).content

        assertEquals(
            "Andy Samberg\n\nAn American comedian.\n\nSource: https://en.wikipedia.org/wiki/Andy_Samberg",
            wikipediaModelFallback(context),
        )
    }

    @Test
    fun `a standard article is the answer even when a home-country article exists`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Cambridge")) } returns
            "Cambridge\n\nCambridge is a university city in the East of England."
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Cambridge, New Zealand", "exact" to "true"))
        } returns "Cambridge, New Zealand\n\nA town in the Waikato region."

        val result = QueryWikipediaSkill(runner, homeCountry("nz")).execute(
            SkillCall("query_wikipedia", mapOf("query" to "Cambridge")),
        )

        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertTrue(success.content.startsWith("Cambridge\n\nCambridge is a university city"))
        coVerify(exactly = 0) { runner.execute("query-wikipedia", mapOf("query" to "Cambridge, New Zealand", "exact" to "true")) }
    }

    @Test
    fun `a listing whose home-country article does not exist falls back to the model`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Mercury")) } returns mercuryListing
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Mercury, New Zealand", "exact" to "true"))
        } returns "No Wikipedia results found for: Mercury, New Zealand"

        val result = QueryWikipediaSkill(runner, homeCountry("nz")).execute(
            SkillCall("query_wikipedia", mapOf("query" to "Mercury")),
        )

        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertFalse(success.content.contains("several human settlements"), "listing must not leak")
        assertTrue(success.content.contains("Ask the user which \"Mercury\" they mean"))
    }

    @Test
    fun `a listing with a home country whose exact lookup times out falls back to the model`() = runTest {
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Queenstown")) } returns queenstownListing
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Queenstown, New Zealand", "exact" to "true"))
        } throws Exception("JS skill 'query-wikipedia' timed out after 15s")

        val result = QueryWikipediaSkill(runner, homeCountry("nz")).execute(
            SkillCall("query_wikipedia", mapOf("query" to "Queenstown")),
        )

        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertFalse(success.content.contains("several human settlements"))
    }

    @Test
    fun `no-result content gets a user-facing fallback line`() {
        assertEquals(
            "I couldn't find a confident Wikipedia article for Zorblax.",
            wikipediaModelFallback("No confident Wikipedia result found for: Zorblax"),
        )
        assertEquals(
            "I couldn't find a confident Wikipedia article for Zorblax.",
            wikipediaModelFallback("No Wikipedia results found for: Zorblax"),
        )
    }
}
