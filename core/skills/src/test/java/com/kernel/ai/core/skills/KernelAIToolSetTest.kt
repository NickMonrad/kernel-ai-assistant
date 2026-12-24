package com.kernel.ai.core.skills
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.diagnostics.IntentRoute

import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import dagger.Lazy
import io.mockk.CapturingSlot
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.slot
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class KernelAIToolSetTest {

    private lateinit var registry: SkillRegistry
    private lateinit var toolSet: KernelAIToolSet

    @BeforeEach
    fun setUp() {
        registry = mockk()
        toolSet = KernelAIToolSet(
            object : Lazy<SkillRegistry> {
                override fun get(): SkillRegistry = registry
            },
        )
    }

    @Test
    fun `queryWikipedia delegates to query_wikipedia skill`() = runTest {
        val skill = mockk<Skill>()
        every { skill.name } returns "query_wikipedia"
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("Wiki result")
        every { registry.get("query_wikipedia") } returns skill

        val result = toolSet.queryWikipedia("New Zealand")

        assertEquals("Wiki result", result["result"])
        assertTrue(toolSet.wasToolCalled())
        assertTrue(toolSet.lastToolWasDirectReply())
        assertEquals("query_wikipedia", toolSet.lastToolName())
        assertEquals("{\"query\":\"New Zealand\"}", toolSet.lastToolRequest())
    }

    @Test
    fun `queryWikipedia returns question evidence to the model and does not leak the question into later turns`() = runTest {
        val runner = mockk<com.kernel.ai.core.skills.js.JsSkillRunner>()
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg", "mode" to "evidence"))
        } returns org.json.JSONObject(
            mapOf(
                "title" to "Andy Samberg",
                "url" to "https://en.wikipedia.org/wiki/Andy_Samberg",
                "summary" to "Andy Samberg is an American comedian.",
                "extract" to "== Early life ==\nSamberg was raised in a Jewish family.",
            ),
        ).toString()
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg")) } returns
            "Andy Samberg\n\nAndy Samberg is an American comedian."
        every { registry.get("query_wikipedia") } returns QueryWikipediaSkill(runner, mockk<HomeCountryProvider> { every { homeCountryCode() } returns null })

        toolSet.resetTurnState(userMessage = "Is Andy Samberg Jewish?")
        val questionResult = toolSet.queryWikipedia("Andy Samberg")

        assertFalse(toolSet.lastToolWasDirectReply())
        assertTrue(questionResult["result"]!!.contains("[Early life] Samberg was raised in a Jewish family."))
        assertTrue(questionResult["result"]!!.contains("Answer the user's question directly, using only this evidence."))
        assertFalse(toolSet.lastToolResult()!!.contains("Answer the user's question directly"))
        assertFalse(toolSet.terminalToolResult()!!.contains("Answer the user's question directly"))

        toolSet.resetTurnState()
        val summaryResult = toolSet.queryWikipedia("Andy Samberg")

        // Owner decision (#2437): ordinary lookups go to the model as context, not as a direct reply.
        assertFalse(toolSet.lastToolWasDirectReply())
        assertTrue(summaryResult["result"]!!.startsWith("Andy Samberg\n\nAndy Samberg is an American comedian."))
    }

    @Test
    fun `queryWikipedia returns evidence for a search-prefixed question instead of the summary`() = runTest {
        val runner = mockk<com.kernel.ai.core.skills.js.JsSkillRunner>()
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg", "mode" to "evidence"))
        } returns wikipediaEvidence(
            title = "Andy Samberg",
            url = "https://en.wikipedia.org/wiki/Andy_Samberg",
            extract = "== Early life ==\nSamberg was raised in a Jewish family.",
        )
        every { registry.get("query_wikipedia") } returns QueryWikipediaSkill(runner, mockk<HomeCountryProvider> { every { homeCountryCode() } returns null })

        toolSet.resetTurnState(userMessage = "Search Wikipedia for is Andy Samberg Jewish?")
        val result = toolSet.queryWikipedia("Andy Samberg")

        assertFalse(toolSet.lastToolWasDirectReply())
        assertTrue(result["result"]!!.contains("Source: https://en.wikipedia.org/wiki/Andy_Samberg"))
    }

    @Test
    fun `queryWikipedia returns evidence for a look-up-prefixed question with a trailing on Wikipedia`() = runTest {
        val runner = mockk<com.kernel.ai.core.skills.js.JsSkillRunner>()
        coEvery {
            runner.execute("query-wikipedia", mapOf("query" to "Constantinople", "mode" to "evidence"))
        } returns wikipediaEvidence(
            title = "Constantinople",
            url = "https://en.wikipedia.org/wiki/Constantinople",
            extract = "== History ==\nConstantinople was founded in 330 AD by Constantine the Great.",
        )
        every { registry.get("query_wikipedia") } returns QueryWikipediaSkill(runner, mockk<HomeCountryProvider> { every { homeCountryCode() } returns null })

        toolSet.resetTurnState(userMessage = "Look up when was Constantinople founded on Wikipedia")
        val result = toolSet.queryWikipedia("Constantinople")

        assertFalse(toolSet.lastToolWasDirectReply())
        assertTrue(result["result"]!!.contains("Source: https://en.wikipedia.org/wiki/Constantinople"))
    }

    @Test
    fun `queryWikipedia passes the article summary to the model for non-question explicit Wikipedia requests`() = runTest {
        val runner = mockk<com.kernel.ai.core.skills.js.JsSkillRunner>()
        coEvery { runner.execute("query-wikipedia", mapOf("query" to "Andy Samberg")) } returns
            "Andy Samberg\n\nAndy Samberg is an American comedian."
        every { registry.get("query_wikipedia") } returns QueryWikipediaSkill(runner, mockk<HomeCountryProvider> { every { homeCountryCode() } returns null })

        for (userMessage in listOf("Look up Andy Samberg on Wikipedia", "Tell me about Andy Samberg on Wikipedia")) {
            toolSet.resetTurnState(userMessage = userMessage)
            val result = toolSet.queryWikipedia("Andy Samberg")

            assertFalse(toolSet.lastToolWasDirectReply(), userMessage)
            assertTrue(result["result"]!!.startsWith("Andy Samberg\n\nAndy Samberg is an American comedian."), userMessage)
        }
    }

    private fun wikipediaEvidence(title: String, url: String, extract: String): String =
        org.json.JSONObject(
            mapOf("title" to title, "url" to url, "summary" to "$title is a subject.", "extract" to extract),
        ).toString()

    @Test
    fun `getSystemInfo delegates to get_system_info skill`() = runTest {
        val skill = mockk<Skill>()
        every { skill.name } returns "get_system_info"
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("Date/time: Wednesday")
        every { registry.get("get_system_info") } returns skill

        val result = toolSet.getSystemInfo()

        assertEquals("Date/time: Wednesday", result["result"])
        assertTrue(toolSet.wasToolCalled())
        assertTrue(toolSet.lastToolWasDirectReply())
        assertEquals("get_system_info", toolSet.lastToolName())
    }

    @Test
    fun `getWeather delegates to get_weather skill`() = runTest {
        val skill = mockk<Skill>()
        every { skill.name } returns "get_weather"
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("Sunny, 22C")
        every { registry.get("get_weather_gps") } returns skill

        val result = toolSet.getWeather("", "0")

        assertEquals("Sunny, 22C", result["result"])
        assertTrue(toolSet.wasToolCalled())
        assertTrue(toolSet.lastToolWasDirectReply())
        assertEquals("get_weather", toolSet.lastToolName())
    }

    // #2938
    @Test
    fun `getWeather looks nothing up when the user only told about past weather`() {
        val skill = mockk<Skill>()
        every { registry.get("get_weather_gps") } returns skill
        toolSet.resetTurnState(userMessage = "The hills behind the town were green after the rain, and the streams were running fast")

        val result = toolSet.getWeather("", "0")

        assertTrue(result["result"].orEmpty().startsWith("No weather was looked up"), result.toString())
        assertFalse(toolSet.wasToolCalled())
        coVerify(exactly = 0) { skill.execute(any()) }
    }

    private fun weatherArgsSentFor(userMessage: String, modelForecastDays: String): Map<String, String> {
        val skill = mockk<Skill>()
        val sent = slot<SkillCall>()
        every { skill.name } returns "get_weather"
        coEvery { skill.execute(capture(sent)) } returns SkillResult.DirectReply("Sunny, 22C")
        every { registry.get("get_weather_gps") } returns skill

        toolSet.resetTurnState(userMessage = userMessage)
        toolSet.getWeather("Apia", modelForecastDays)
        return sent.captured.arguments
    }

    @Test
    fun `getWeather asks for today and tomorrow when the turn compares tomorrow with today`() {
        assertEquals(
            mapOf("location" to "Apia", "forecast_days" to "2"),
            weatherArgsSentFor("Will it be hotter in Apia tomorrow than today", modelForecastDays = "1"),
        )
    }

    @Test
    fun `getWeather asks for tomorrow alone with day=tomorrow and no forecast_days`() {
        assertEquals(
            mapOf("location" to "Apia", "day" to "tomorrow"),
            weatherArgsSentFor("What is the weather in Apia tomorrow", modelForecastDays = "1"),
        )
    }

    @Test
    fun `getWeather matches tomorrow and today case-insensitively on whole words only`() {
        assertEquals(
            mapOf("location" to "Apia", "day" to "tomorrow"),
            weatherArgsSentFor("WEATHER IN APIA TOMORROW?", modelForecastDays = "0"),
        )
        assertEquals(
            mapOf("location" to "Apia", "forecast_days" to "1"),
            weatherArgsSentFor("Is Tomorrowland weather in Apia good today", modelForecastDays = "1"),
        )
    }

    @Test
    fun `getWeather keeps an explicit multi-day model request over the turn window`() {
        assertEquals(
            mapOf("location" to "Apia", "forecast_days" to "5"),
            weatherArgsSentFor("Weather in Apia tomorrow", modelForecastDays = "5"),
        )
    }

    @Test
    fun `getWeather keeps a two-day model forecast for an implicit tomorrow comparison`() {
        assertEquals(
            mapOf("location" to "Apia", "forecast_days" to "2"),
            weatherArgsSentFor("Will it be hotter in Apia tomorrow", modelForecastDays = "2"),
        )
    }

    @Test
    fun `loadSkill description mentions intent names`() {
        val skill = mockk<Skill>()
        every { skill.name } returns "load_skill"
        every { skill.description } returns "Loads full instructions for a complex gateway skill (meal_planner, run_js, run_intent, create_calendar_event). Call only when the required parameters or intent names for that skill are unclear."
        every { registry.get("load_skill") } returns skill

        toolSet.loadSkill("meal_planner")

        assertTrue(toolSet.wasToolCalled())
        assertEquals("load_skill", toolSet.lastToolName())
    }

    @Test
    fun `loadSkill metadata directs RunIntent continuation`() {
        val description = KernelAIToolSet::class.java
            .getMethod("loadSkill", String::class.java)
            .getAnnotation(Tool::class.java)
            .description

        val normalizedDescription = description.lowercase()
        assertTrue("first tool call" in normalizedDescription)
        assertTrue("wait for success" in normalizedDescription)
        assertTrue("must be followed by run_intent" in normalizedDescription)
        assertTrue("before any final reply" in normalizedDescription)
    }

    @Test
    fun `runIntent parameter metadata documents get_date_diff keys and format`() {
        val description = KernelAIToolSet::class.java
            .getMethod("runIntent", String::class.java, String::class.java)
            .parameterAnnotations[1]
            .filterIsInstance<ToolParam>()
            .single()
            .description

        assertTrue(RunIntentSkill.GET_DATE_DIFF_PARAMETER_HELP in description)
    }

    @Test
    fun `runIntent escapes blank parameters`() = runTest {
        val skill = mockk<Skill>()
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("ok")
        every { registry.get("run_intent") } returns skill

        toolSet.runIntent("set_alarm", "")

        assertEquals("{\"intent_name\":\"set_alarm\",\"parameters\":{}}", toolSet.lastToolRequest())
    }

    @Test
    fun `runIntent escapes non-blank parameters`() = runTest {
        val skill = mockk<Skill>()
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("ok")
        every { registry.get("run_intent") } returns skill

        toolSet.runIntent("set_alarm", "{\"hour\":\"7\",\"minute\":\"0\"}")

        assertEquals("{\"intent_name\":\"set_alarm\",\"parameters\":{\"hour\":\"7\",\"minute\":\"0\"}}", toolSet.lastToolRequest())
    }

    @Test
    fun `runIntent passes a JSON numeric value to the skill as its decimal string`() = runTest {
        val skill = mockk<Skill>()
        val call = slot<SkillCall>()
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(capture(call)) } returns SkillResult.DirectReply("ok")
        every { registry.get("run_intent") } returns skill

        toolSet.runIntent("convert_units", "{\"value\":3.75}")

        assertEquals("3.75", call.captured.arguments["value"])
    }

    @Test
    fun `runIntent fails closed on invalid JSON parameters`() = runTest {
        val result = toolSet.runIntent("set_alarm", "not json")
        assertEquals("error", result["status"])
        assertTrue(result["error"]?.contains("Invalid parameters") == true)
    }

    @Test
    fun `runIntent resolves unique separator variants before execution`() = runTest {
        val runIntent = mockk<Skill>()
        every { runIntent.name } returns "run_intent"
        coEvery { runIntent.execute(any()) } returns SkillResult.DirectReply("Stopwatch status")
        every { registry.get("run_intent") } returns runIntent

        val result = toolSet.runIntent("GET STOP-WATCH STATUS", "{}")
        assertEquals("Stopwatch status", result["result"])

        coVerify {
            runIntent.execute(SkillCall("run_intent", mapOf("intent_name" to "get_stopwatch_status"), route = IntentRoute.LLM_TOOL))
        }
    }

    @Test
    fun `intent name resolution leaves ambiguous and unknown names unchanged`() {
        val ambiguousNames = listOf("get_stopwatch_status", "get-stopwatch-status")
        val ambiguousInput = "get_stop_watch_status"

        assertEquals(
            ambiguousInput,
            KernelAIToolSet.resolveRunIntentName(ambiguousInput, ambiguousNames),
        )
        assertEquals(
            "unknown_action",
            KernelAIToolSet.resolveRunIntentName("unknown_action"),
        )
    }

    @Test
    fun `watch-status alias requires the canonical callable intent`() {
        val alias = "get_watch_status"

        assertEquals("get_stopwatch_status", KernelAIToolSet.resolveRunIntentName(alias))
        assertEquals(
            "get_stopwatch_status",
            KernelAIToolSet.resolveRunIntentName("GET-WATCH STATUS"),
        )
        assertEquals(alias, KernelAIToolSet.resolveRunIntentName(alias, listOf("get_date")))
    }

    @Test
    fun `watch-status alias does not override ambiguity or near misses`() {
        val ambiguousInput = "GET WATCH STATUS"
        assertEquals(
            ambiguousInput,
            KernelAIToolSet.resolveRunIntentName(
                ambiguousInput,
                listOf("get_watch_status", "get-watch-status", "get_stopwatch_status"),
            ),
        )

        listOf("watch_status", "get_watch", "get_watches_status", "get_watch_statuses")
            .forEach { nearMiss ->
                assertEquals(nearMiss, KernelAIToolSet.resolveRunIntentName(nearMiss))
            }
    }

    @Test
    fun `unknown names remain unchanged with watch-status alias`() {
        val unknown = "unknown_action"

        assertEquals(unknown, KernelAIToolSet.resolveRunIntentName(unknown))
    }

    @Test
    fun `unknown runIntent name still fails through skill validation after the one hint`() = runTest {
        val runIntent = mockk<Skill>()
        every { runIntent.name } returns "run_intent"
        coEvery { runIntent.execute(any()) } returns SkillResult.Failure("run_intent", "Unknown intent")
        every { registry.get("run_intent") } returns runIntent

        // #2424: the first unknown name gets the model-facing hint; the retry reaches the skill.
        assertTrue(toolSet.runIntent("unknown_action", "{}")["error"]?.startsWith("unknown intent") == true)
        val result = toolSet.runIntent("unknown_action", "{}")

        assertEquals("Unknown intent", result["error"])
        coVerify {
            runIntent.execute(SkillCall("run_intent", mapOf("intent_name" to "unknown_action"), route = IntentRoute.LLM_TOOL))
        }
    }

    @Test
    fun `runJs fails closed on invalid JSON parameters`() = runTest {
        val skill = mockk<Skill>()
        every { skill.name } returns "run_js"
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("ok")
        every { registry.get("run_js") } returns skill

        val result = toolSet.runJs("not json")

        assertEquals("ok", result["result"])
        // Should still call the skill but with empty args
        assertTrue(toolSet.wasToolCalled())
    }

    @Test
    fun `safe model test sandbox allows run_intent instructions and stopwatch status`() = runTest {
        val loadSkill = mockk<Skill>()
        every { loadSkill.name } returns "load_skill"
        every { loadSkill.description } returns "run_intent instructions"
        coEvery { loadSkill.execute(any()) } returns SkillResult.Success("run_intent instructions")
        every { registry.get("load_skill") } returns loadSkill

        val runIntent = mockk<Skill>()
        every { runIntent.name } returns "run_intent"
        coEvery { runIntent.execute(any()) } returns SkillResult.DirectReply("Stopwatch is not running")
        every { registry.get("run_intent") } returns runIntent

        val scope = toolSet.beginSafeModelTestSandbox()
        try {
            assertEquals("run_intent instructions", toolSet.loadSkill("run_intent")["result"])
            assertEquals(
                "Stopwatch is not running",
                toolSet.runIntent("get_watch_status", "{}")["result"],
            )
            assertEquals("load_skill>run_intent", toolSet.attemptToolSequence())
            assertTrue(toolSet.terminalToolSucceeded())
            assertTrue(toolSet.terminalToolWasDirectReply())
        } finally {
            scope.close()
        }

        verify(exactly = 1) { registry.get("load_skill") }
        coVerify(exactly = 1) { loadSkill.execute(any()) }
        coVerify(exactly = 1) {
            runIntent.execute(SkillCall("run_intent", mapOf("intent_name" to "get_stopwatch_status"), route = IntentRoute.LLM_TOOL))
        }
        verify(exactly = 1) { registry.get("run_intent") }
    }

    @Test
    fun `safe model test sandbox denies other tools and every other action before dispatch`() = runTest {
        toolSet.beginLocalDiagnosticCapture()
        val scope = toolSet.beginSafeModelTestSandbox()
        try {
            assertEquals(
                "Blocked by safe model-test allowlist",
                toolSet.loadSkill("meal_planner")["error"],
            )
            assertEquals("""{"skill_name":"meal_planner"}""", toolSet.lastToolRequest())
            val blockedCalls = listOf(
                """{"intent_name":"add_to_list","parameters":{"item":"private test data"}}""" to
                    { toolSet.runIntent("add_to_list", """{"item":"private test data"}""") },
                """{"intent_name":"get_date_diff","parameters":{}}""" to
                    { toolSet.runIntent("get_date_diff", "{}") },
                """{"intent_name":"get_date","parameters":{}}""" to
                    { toolSet.runIntent("get_date", "{}") },
                """{"intent_name":"get_stopwatch_status","parameters":{"format":"private"}}""" to
                    { toolSet.runIntent("get_stopwatch_status", """{"format":"private"}""") },
                """{"intent_name":"get_list_items","parameters":{}}""" to
                    { toolSet.runIntent("get_list_items", "{}") },
                """{"intent_name":"start_stopwatch","parameters":{}}""" to
                    { toolSet.runIntent("start_stopwatch", "{}") },
                """{"intent_name":"bulk_add_to_list","parameters":{"item":"private test data"}}""" to
                    { toolSet.runIntent("bulk_add_to_list", """{"item":"private test data"}""") },
                """{"skill_name":"private","data":{"value":"private test data"}}""" to
                    { toolSet.runJs("""{"skill_name":"private","data":{"value":"private test data"}}""") },
                """{"amount":"10","from_currency":"USD","to_currency":"NZD"}""" to
                    { toolSet.convertCurrency("10", "USD", "NZD") },
                """{"location":"private test location","forecast_days":"3"}""" to
                    { toolSet.getWeather("private test location", "3") },
                """{"query":"private test query"}""" to
                    { toolSet.queryWikipedia("private test query") },
                "{}" to { toolSet.getSystemInfo() },
                """{"content":"private test fact"}""" to
                    { toolSet.saveMemory("private test fact") },
                """{"query":"private test query"}""" to
                    { toolSet.searchMemory("private test query") },
            )

            blockedCalls.forEach { (expectedRequest, call) ->
                toolSet.resetTurnState()
                assertEquals("Blocked by safe model-test allowlist", call()["error"])
                assertEquals(expectedRequest, toolSet.lastToolRequest())
                assertFalse(toolSet.lastToolWasDirectReply())
                assertTrue(toolSet.terminalToolFailed())
            }

            val snapshot = toolSet.finishLocalDiagnosticCapture()
            assertEquals(
                listOf(
                    "load_skill",
                    "run_intent",
                    "run_intent",
                    "run_intent",
                    "run_intent",
                    "run_intent",
                    "run_intent",
                    "run_intent",
                    "run_js",
                    "convert_currency",
                    "get_weather",
                    "query_wikipedia",
                    "get_system_info",
                    "save_memory",
                    "search_memory",
                ),
                snapshot.calls.map { it.name },
            )
            assertEquals((0..14).toList(), snapshot.calls.map { it.order })
            assertTrue(
                snapshot.calls.all {
                    it.resultType == "Blocked" &&
                        it.succeeded == false &&
                        it.directReply == false &&
                        it.deliveredToModel == true
                },
            )
            assertEquals("private test query", snapshot.calls[11].arguments.get("query"))
            assertEquals("private test query", snapshot.calls[14].arguments.get("query"))
        } finally {
            scope.close()
            toolSet.finishLocalDiagnosticCapture()
        }

        verify(exactly = 0) { registry.get(any()) }

        val systemInfo = mockk<Skill>()
        every { systemInfo.name } returns "get_system_info"
        coEvery { systemInfo.execute(any()) } returns SkillResult.DirectReply("System status")
        every { registry.get("get_system_info") } returns systemInfo

        assertEquals("System status", toolSet.getSystemInfo()["result"])
        verify(exactly = 1) { registry.get("get_system_info") }
    }

    // -------------------------------------------------------------------------
    // Per-attempt / per-turn tracking tests
    // -------------------------------------------------------------------------

    @Test
    fun `direct executable tool is terminal`() {
        val skill = mockk<Skill>()
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("ok")
        every { registry.get("run_intent") } returns skill

        toolSet.runIntent("set_alarm", """{"hour":"7"}""")

        assertTrue(toolSet.terminalToolCalledInCurrentAttempt())
        assertFalse(toolSet.loadSkillCalledInCurrentAttempt())
        assertEquals("run_intent", toolSet.terminalToolName())
    }

    @Test
    fun `load_skill alone is non-terminal`() {
        val skill = mockk<Skill>()
        every { skill.name } returns "load_skill"
        every { skill.description } returns "instructions"
        coEvery { skill.execute(any()) } returns SkillResult.Success("instructions")
        every { registry.get("load_skill") } returns skill

        toolSet.loadSkill("run_intent")

        assertTrue(toolSet.loadSkillCalledInCurrentAttempt())
        assertFalse(toolSet.terminalToolCalledInCurrentAttempt())
        assertNull(toolSet.terminalToolName())
    }

    @Test
    fun `load_skill followed by run_intent records sequence and selects terminal`() {
        val loadSkill = mockk<Skill>()
        every { loadSkill.name } returns "load_skill"
        every { loadSkill.description } returns "instructions"
        coEvery { loadSkill.execute(any()) } returns SkillResult.Success("instructions")
        every { registry.get("load_skill") } returns loadSkill

        val runIntent = mockk<Skill>()
        every { runIntent.name } returns "run_intent"
        coEvery { runIntent.execute(any()) } returns SkillResult.DirectReply("Alarm set")
        every { registry.get("run_intent") } returns runIntent

        toolSet.loadSkill("run_intent")
        toolSet.runIntent("set_alarm", """{"hour":"7"}""")

        assertTrue(toolSet.loadSkillCalledInCurrentAttempt())
        assertTrue(toolSet.terminalToolCalledInCurrentAttempt())
        assertEquals("run_intent", toolSet.terminalToolName())
        assertEquals("load_skill>run_intent", toolSet.attemptToolSequence())
        assertEquals("load_skill>run_intent", toolSet.turnToolSequence())
    }

    @Test
    fun `executable tool returning Failure is still terminal`() {
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(any()) } returns SkillResult.Failure("run_intent", "Permission denied")
        every { registry.get("run_intent") } returns skill

        toolSet.runIntent("set_alarm", """{"hour":"7"}""")

        assertTrue(toolSet.terminalToolCalledInCurrentAttempt())
        assertEquals("run_intent", toolSet.terminalToolName())
        assertTrue(toolSet.terminalToolResult()?.contains("Permission denied") == true)
    }

    @Test
    fun `failure technicalDetail goes to the model, not to the chip or the bubble`() {
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(any()) } returns SkillResult.Failure(
            "run_intent",
            "I couldn't do that one. Try asking another way.",
            technicalDetail = "Unknown intent: create_calendar_event",
        )
        every { registry.get("run_intent") } returns skill

        toolSet.resetTurnState(userMessage = "add dentist on Tuesday at 3 to my calendar")
        val modelResult = toolSet.runIntent("create_calendar_event", "{}")

        assertEquals("I couldn't do that one. Try asking another way.", toolSet.terminalToolResult())
        assertEquals("I couldn't do that one. Try asking another way.", toolSet.terminalToolDetail())
        // The model keeps the wrong name so it can self-correct; the bubble text never carries it.
        assertEquals(
            mapOf(
                "error" to "I couldn't do that one. Try asking another way.",
                "detail" to "Unknown intent: create_calendar_event",
            ),
            modelResult,
        )
        assertEquals("I couldn't do that one. Try asking another way.", toolSet.lastToolResult())
    }

    @Test
    fun `terminal chip detail falls back to bubble text when no technicalDetail`() {
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(any()) } returns SkillResult.Failure("run_intent", "Permission denied")
        every { registry.get("run_intent") } returns skill

        toolSet.runIntent("set_alarm", """{"hour":"7"}""")

        assertEquals("Permission denied", toolSet.terminalToolDetail())
    }

    @Test
    fun `technicalDetail does not leak into a later successful terminal call`() {
        val failing = mockk<Skill>(relaxed = true)
        every { failing.name } returns "run_intent"
        coEvery { failing.execute(any()) } returns SkillResult.Failure(
            "run_intent", "I couldn't do that one. Try asking another way.", technicalDetail = "Unknown intent: x",
        )
        val succeeding = mockk<Skill>(relaxed = true)
        every { succeeding.name } returns "run_intent"
        coEvery { succeeding.execute(any()) } returns SkillResult.DirectReply("Alarm set")
        every { registry.get("run_intent") } returns failing
        toolSet.runIntent("get_calendar", "{}")
        every { registry.get("run_intent") } returns succeeding

        toolSet.runIntent("set_alarm", """{"hour":"7"}""")

        assertEquals("Alarm set", toolSet.terminalToolDetail())
    }

    @Test
    fun `resetAttemptState clears attempt calls but preserves turn sequence and terminal record`() {
        val skill = mockk<Skill>()
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("ok")
        every { registry.get("run_intent") } returns skill

        toolSet.runIntent("set_alarm", """{"hour":"7"}""")
        assertEquals("run_intent", toolSet.attemptToolSequence())
        assertEquals("run_intent", toolSet.turnToolSequence())

        toolSet.resetAttemptState()

        assertFalse(toolSet.loadSkillCalledInCurrentAttempt())
        assertFalse(toolSet.terminalToolCalledInCurrentAttempt())
        assertNull(toolSet.lastToolName())
        // Terminal metadata is preserved across resetAttemptState
        assertEquals("run_intent", toolSet.terminalToolName())
        assertTrue(toolSet.terminalToolSucceeded())
        assertFalse(toolSet.terminalToolFailed())
        assertEquals("run_intent", toolSet.turnToolSequence())
    }

    @Test
    fun `resetTurnState clears both attempt and turn state`() {
        val skill = mockk<Skill>()
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("ok")
        every { registry.get("run_intent") } returns skill

        toolSet.runIntent("set_alarm", """{"hour":"7"}""")
        assertTrue(toolSet.terminalToolSucceeded())

        toolSet.resetTurnState()

        assertFalse(toolSet.wasToolCalled())
        assertFalse(toolSet.loadSkillCalledInCurrentAttempt())
        assertNull(toolSet.lastToolName())
        assertNull(toolSet.terminalToolName())
        assertFalse(toolSet.terminalToolSucceeded())
        assertFalse(toolSet.terminalToolFailed())
        assertEquals("none", toolSet.attemptToolSequence())
        assertEquals("none", toolSet.turnToolSequence())
    }

    @Test
    fun `DirectReply metadata associates with executable tool`() {
        val skill = mockk<Skill>()
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("Alarm set for 7 AM")
        every { registry.get("run_intent") } returns skill

        toolSet.runIntent("set_alarm", """{"hour":"7"}""")

        assertTrue(toolSet.terminalToolWasDirectReply())
        assertEquals("run_intent", toolSet.terminalToolName())
        assertEquals("Alarm set for 7 AM", toolSet.terminalToolResult())
    }

    @Test
    fun `load_skill never populates terminal metadata`() {
        val skill = mockk<Skill>()
        every { skill.name } returns "load_skill"
        every { skill.description } returns "instructions"
        coEvery { skill.execute(any()) } returns SkillResult.Success("instructions")
        every { registry.get("load_skill") } returns skill

        toolSet.loadSkill("run_intent")

        assertTrue(toolSet.loadSkillCalledInCurrentAttempt())
        assertFalse(toolSet.terminalToolCalledInCurrentAttempt())
        assertNull(toolSet.terminalToolName())
        assertNull(toolSet.terminalToolResult())
        assertFalse(toolSet.terminalToolSucceeded())
        assertFalse(toolSet.terminalToolFailed())
    }

    @Test
    fun `terminalToolSucceeded and terminalToolFailed reflect preserved outcome across resetAttemptState`() {
        val skill = mockk<Skill>()
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(any()) } returns SkillResult.Failure("run_intent", "Permission denied")
        every { registry.get("run_intent") } returns skill

        toolSet.runIntent("set_alarm", """{"hour":"7"}""")
        assertTrue(toolSet.terminalToolFailed())
        assertFalse(toolSet.terminalToolSucceeded())

        toolSet.resetAttemptState()

        // Outcome preserved across resetAttemptState
        assertTrue(toolSet.terminalToolFailed())
        assertFalse(toolSet.terminalToolSucceeded())
        assertEquals("run_intent", toolSet.terminalToolName())

        toolSet.resetTurnState()

        // Cleared by resetTurnState
        assertFalse(toolSet.terminalToolFailed())
        assertFalse(toolSet.terminalToolSucceeded())
        assertNull(toolSet.terminalToolName())
    }


    @Test
    fun `local diagnostic capture preserves ordered calls and generation attempts`() = runTest {
        val instructions = "full skill instructions " + "i".repeat(500)
        val loadSkill = mockk<Skill>()
        every { loadSkill.name } returns "load_skill"
        every { loadSkill.description } returns instructions
        coEvery { loadSkill.execute(any()) } returns SkillResult.Success(instructions)
        every { registry.get("load_skill") } returns loadSkill

        val query = "long query " + "q".repeat(500)
        val response = "full wikipedia response " + "r".repeat(700)
        val wikipedia = mockk<Skill>()
        every { wikipedia.name } returns "query_wikipedia"
        coEvery { wikipedia.execute(any()) } returns SkillResult.DirectReply(response)
        every { registry.get("query_wikipedia") } returns wikipedia

        toolSet.queryWikipedia(query)
        toolSet.recordLocalGenerationAttempt(StringBuilder("unarmed output"), StringBuilder("unarmed thinking"))
        val unarmedSnapshot = toolSet.finishLocalDiagnosticCapture()
        assertTrue(unarmedSnapshot.calls.isEmpty())
        assertTrue(unarmedSnapshot.generationAttempts.isEmpty())

        toolSet.beginLocalDiagnosticCapture()
        toolSet.recordLocalGenerationAttempt(StringBuilder("first output"), StringBuilder("first thinking"))
        toolSet.recordLocalGenerationAttempt(StringBuilder("second output"), StringBuilder("second thinking"))
        toolSet.loadSkill("query_wikipedia")
        toolSet.queryWikipedia(query)

        val snapshot = toolSet.finishLocalDiagnosticCapture()
        assertEquals(listOf("load_skill", "query_wikipedia"), snapshot.calls.map { it.name })
        assertEquals(listOf(0, 1), snapshot.generationAttempts.map { it.order })
        assertEquals(
            listOf("first output", "second output"),
            snapshot.generationAttempts.map { it.fullContent },
        )
        assertEquals(
            listOf("first thinking", "second thinking"),
            snapshot.generationAttempts.map { it.rawThinking },
        )
        assertEquals(0, snapshot.calls[0].order)
        assertFalse(snapshot.calls[0].terminal)
        assertEquals("query_wikipedia", snapshot.calls[0].arguments["skill_name"])
        assertEquals(instructions, snapshot.calls[0].resultContent)
        assertEquals(mapOf("result" to instructions), snapshot.calls[0].toolResult)
        assertTrue(snapshot.calls[0].deliveredToModel == true)

        val terminalCall = snapshot.terminalCall
        assertEquals(1, terminalCall?.order)
        assertEquals(query, terminalCall?.arguments?.get("query"))
        assertEquals(response, terminalCall?.resultContent)
        assertEquals(mapOf("result" to response), terminalCall?.toolResult)
        assertTrue(terminalCall?.directReply == true)
        assertTrue(terminalCall?.deliveredToModel == true)
        assertTrue(terminalCall?.succeeded == true)

        toolSet.recordLocalGenerationAttempt(StringBuilder("after finish"), StringBuilder("after finish"))
        val secondSnapshot = toolSet.finishLocalDiagnosticCapture()
        assertTrue(secondSnapshot.calls.isEmpty())
        assertNull(secondSnapshot.terminalCall)
        assertTrue(secondSnapshot.generationAttempts.isEmpty())
    }

    @Test
    fun `native tool call outcome is recorded with the LLM_TOOL route`() = runTest {
        JandalEvents.install(java.io.File.createTempFile("jandal-llm-tool", ".log"))
        val mark = System.nanoTime() % 999_999_999L
        JandalEvents.record("test", "mark", "id" to mark)
        val skill = mockk<Skill>()
        every { skill.name } returns "get_system_info"
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("System info")
        every { registry.get("get_system_info") } returns skill

        toolSet.getSystemInfo()
        JandalEvents.awaitWritesForTest()

        val exported = JandalEvents.exportLines()
        val line = exported.drop(exported.indexOfLast { " test mark " in it && "id=$mark" in it } + 1).last { " skill get_system_info " in it }
        assertTrue(line.contains("route=LLM_TOOL"), line)
        assertTrue(line.contains("success=true"), line)
    }

    private fun callOf(name: String): CapturingSlot<SkillCall> {
        val call = slot<SkillCall>()
        val skill = mockk<Skill>()
        coEvery { skill.execute(capture(call)) } returns SkillResult.Success("ok")
        every { registry.get(name) } returns skill
        return call
    }

    @Test
    fun `runIntent leaves out an argument that is a JSON null`() = runTest {
        val call = callOf("run_intent")
        toolSet.runIntent("set_alarm", """{"hour":"7","label":null}""")

        assertEquals(mapOf("intent_name" to "set_alarm", "hour" to "7"), call.captured.arguments)
    }

    @Test
    fun `searchMemory gives the skill the user's own question beside the model's query`() = runTest {
        val call = callOf("search_memory")
        toolSet.resetTurnState(userMessage = "What music do I like?")
        toolSet.searchMemory("music taste")

        assertEquals(mapOf("query" to "music taste", "question" to "What music do I like?"), call.captured.arguments)
    }
}
