package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.natives.SaveMemorySkill
import com.kernel.ai.core.skills.natives.SAVE_NOT_SUPPORTED
import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
import com.kernel.ai.core.skills.natives.UnknownIntentReplies
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

// #3178 — text written for the model is marked where it is made. The tool set gives it to the model and never to the user.
class KernelAIToolSetModelHintTest {

    private val honest = UnknownIntentReplies.GENERIC_REPLY
    private lateinit var registry: SkillRegistry
    private lateinit var toolSet: KernelAIToolSet
    private lateinit var runIntent: Skill

    @BeforeEach
    fun setUp() {
        registry = mockk()
        every { registry.get(any()) } returns null
        runIntent = skill("run_intent", SkillResult.DirectReply("ok"))
        toolSet = KernelAIToolSet(object : Lazy<SkillRegistry> {
            override fun get(): SkillRegistry = registry
        })
        toolSet.resetTurnState("I have a dentist visit on Tuesday at 3. How do I remember it?")
    }

    private fun skill(name: String, result: SkillResult): Skill {
        val skill = mockk<Skill>()
        every { skill.name } returns name
        coEvery { skill.execute(any()) } returns result
        every { registry.get(name) } returns skill
        return skill
    }

    /** The model reads [hint] in [result]; every value the chat can show, speak, store or put on the chip is [userLine]. */
    private fun assertOnlyTheModelReads(hint: String, result: Map<String, String>, userLine: String = honest) {
        assertTrue(result["error"].orEmpty().contains(hint), result.toString())
        assertTrue(toolSet.terminalToolIsModelHint(), hint)
        assertTrue(toolSet.terminalToolIsNoAction(), hint)
        assertTrue(toolSet.terminalToolFailed(), hint)
        assertFalse(toolSet.actionRanInTurn(), hint)
        assertEquals(userLine, toolSet.lastToolResult(), hint)
        assertEquals(userLine, toolSet.terminalToolResult(), hint)
        assertEquals(userLine, toolSet.terminalToolDetail(), hint)
        assertEquals(userLine, toolSet.terminalToolUserFailureInCurrentAttempt(), hint)
        assertNull(toolSet.terminalToolSpokenSummary(), hint)
    }

    @Test
    fun `a skill name in run_intent is a hint for the model`() = runTest {
        for (name in listOf("save_memory", "meal_planner", "query_wikipedia", "get_weather", "load_skill")) {
            toolSet.resetTurnState("x")
            assertOnlyTheModelReads("is a skill name, not an intent", toolSet.runIntent(name, "{}"))
        }
        coVerify(exactly = 0) { runIntent.execute(any()) }
    }

    @Test
    fun `a chat-only intent is a hint for the model`() {
        assertOnlyTheModelReads("runs only from chat", toolSet.runIntent("forget_memory", "{}"))
    }

    @Test
    fun `parameters that are no JSON are a hint for the model`() {
        assertOnlyTheModelReads("Invalid parameters", toolSet.runIntent("set_alarm", "7am, work"))
    }

    @Test
    fun `an unknown intent is a hint for the model, with the reply for that kind of request`() {
        assertOnlyTheModelReads("unknown intent 'unknown_action'", toolSet.runIntent("unknown_action", "{}"))
        toolSet.resetTurnState("x")
        assertOnlyTheModelReads(
            "unknown intent 'get_calendar'",
            toolSet.runIntent("get_calendar", "{}"),
            userLine = UnknownIntentReplies.CALENDAR_READ_REPLY,
        )
    }

    @Test
    fun `a missing or malformed parameter reported by the skill is a hint for the model`() {
        skill("run_intent", SkillResult.modelHint("run_intent", "duration_minutes must be greater than 0 (received: -5)."))
        assertOnlyTheModelReads("received: -5", toolSet.runIntent("set_timer", "{}"))
    }

    @Test
    fun `a skill that is not registered and a skill output that cannot be read are hints for the model`() {
        assertOnlyTheModelReads("Unknown skill: run_js", toolSet.runJs("{}"))
        toolSet.resetTurnState("x")
        skill("run_js", SkillResult.ParseError("{", "bad output"))
        assertOnlyTheModelReads("Parse error: bad output", toolSet.runJs("{}"))
    }

    @Test
    fun `a load_skill hint never becomes the result`() {
        skill("load_skill", SkillResult.modelHint("load_skill", "Unknown skill: 'calender'. Available: run_intent"))

        val result = toolSet.loadSkill("calender")

        assertTrue(result["error"].orEmpty().contains("Available: run_intent"))
        assertEquals(honest, toolSet.lastToolResult())
        assertNull(toolSet.terminalToolResult())
    }

    @Test
    fun `an exception's message goes to the model only, and is not a hint`() {
        coEvery { runIntent.execute(any()) } throws IllegalStateException("column x does not exist")

        val result = toolSet.runIntent("set_alarm", "{}")

        assertEquals("column x does not exist", result["error"])
        assertEquals(honest, toolSet.terminalToolResult())
        assertFalse(toolSet.terminalToolIsModelHint())
    }

    @Test
    fun `a hint does not mark the next call`() {
        toolSet.runIntent("forget_memory", "{}")
        toolSet.runIntent("set_alarm", "{}")

        assertFalse(toolSet.terminalToolIsModelHint())
        assertEquals("ok", toolSet.terminalToolResult())
        assertNull(toolSet.terminalToolUserFailureInCurrentAttempt())
    }

    @Test
    fun `a look-up does not stand in for an action that got a hint, an action does`() {
        skill("search_memory", SkillResult.Success("The dentist is on Tuesday."))
        for (action in listOf("set_alarm" to "7am, work", "forget_memory" to "{}", "unknown_action" to "{}")) {
            toolSet.resetTurnState("x")
            val hint = toolSet.runIntent(action.first, action.second).getValue("error")
            for (lookUp in listOf({ toolSet.searchMemory("dentist") }, { toolSet.runIntent("get_stopwatch_status", "{}") })) {
                lookUp()
                assertTrue(toolSet.terminalToolIsModelHint() && toolSet.terminalToolFailed(), hint)
                assertEquals(honest, toolSet.terminalToolResult(), hint)
                assertFalse(toolSet.actionRanInTurn(), hint)
            }

            toolSet.runIntent("set_alarm", "{}")

            assertFalse(toolSet.terminalToolIsModelHint() || toolSet.terminalToolFailed(), hint)
            assertEquals("ok", toolSet.terminalToolResult(), hint)
        }
    }

    @Test
    fun `a look-up stands after a look-up that got a hint`() {
        skill("search_memory", SkillResult.Success("The dentist is on Tuesday."))
        val lookUps = listOf(
            { toolSet.runIntent("query_wikipedia", "{}") },
            { toolSet.runIntent("get_calendar", "{}") },
            { toolSet.runIntent("get_stopwatch_status", "none") },
            { toolSet.runJs("{}") },
        )
        for (hinted in lookUps) {
            toolSet.resetTurnState("x")
            val hint = hinted().getValue("error")
            assertTrue(toolSet.terminalToolIsModelHint(), hint)

            toolSet.searchMemory("dentist")

            assertFalse(toolSet.terminalToolIsModelHint(), hint)
            assertEquals("The dentist is on Tuesday.", toolSet.terminalToolResult(), hint)
        }
    }

    @Test
    fun `run_intent save_memory with a content is saved as a save_memory call`() = runTest {
        val save = saveSkill(refusal = null)

        val result = toolSet.runIntent("save_memory", """{"content":"dentist on Tuesday at 3"}""")

        assertEquals("Saved: dentist", result["result"])
        assertEquals("save_memory", toolSet.terminalToolName())
        coVerify(exactly = 1) { save.execute(match { it.arguments == mapOf("content" to "dentist on Tuesday at 3") }) }
        coVerify(exactly = 0) { runIntent.execute(any()) }
    }

    @Test
    fun `run_intent save_memory keeps the save checks`() = runTest {
        for (refusal in listOf(SECRET_NOT_SAVED, SAVE_NOT_SUPPORTED)) {
            toolSet.resetTurnState("x")
            val save = saveSkill(refusal)

            toolSet.runIntent("save_memory", """{"content":"the door code is 4821"}""")

            coVerify(exactly = 0) { save.execute(any()) }
            assertTrue(toolSet.saveFailedInTurn())
        }
    }

    private fun saveSkill(refusal: String?): SaveMemorySkill {
        val save = mockk<SaveMemorySkill>()
        every { save.name } returns "save_memory"
        coEvery { save.refusal(any(), any()) } returns refusal
        coEvery { save.execute(any()) } returns SkillResult.Success("Saved: dentist")
        every { registry.get("save_memory") } returns save
        return save
    }

    @Test
    fun `failures meant for the user reach the user word for word`() {
        for (text in USER_FAILURES) {
            toolSet.resetTurnState("x")
            skill("run_intent", SkillResult.Failure("run_intent", text))

            assertEquals(mapOf("error" to text), toolSet.runIntent("set_alarm", "{}"))

            assertEquals(text, toolSet.terminalToolResult())
            assertEquals(text, toolSet.terminalToolUserFailureInCurrentAttempt())
            assertFalse(toolSet.terminalToolIsModelHint(), text)
        }
    }

    @Test
    fun `failures meant for the user are still made as failures for the user`() {
        val source = MAIN_SOURCES.joinToString("\n") { it.readText() }
        for (text in USER_FAILURES) {
            val at = source.indexOf("\"$text\"")
            assertTrue(at >= 0, "not in the source any more: $text")
            assertTrue(source.substring(source.lastIndexOf("SkillResult.", at)).startsWith("SkillResult.Failure("), text)
        }
    }

    /** Fails when a new failure text reads like a hint for the model and is not made with [SkillResult.modelHint]. */
    @Test
    fun `a failure text that reads like a hint for the model is marked as one`() {
        val unmarked = MAIN_SOURCES.flatMap { file ->
            failureTexts(file.readText()).filter(HINT_WORDING::containsMatchIn).map { "${file.name}: $it" }
        }
        assertTrue(unmarked.isEmpty(), "Use SkillResult.modelHint(...) for:\n" + unmarked.joinToString("\n"))
    }

    @Test
    fun `no failure for the user is made from an exception's message`() {
        val raw = MAIN_SOURCES.flatMap { file ->
            file.readLines().filter { Regex("""SkillResult\.Failure\(.*\b(?:e|result)\.message""").containsMatchIn(it) }
        }
        // ListMutationBlockedException carries a sentence for the user. A Wikipedia failure says it took too long or was interrupted.
        val allowed = listOf("This Nextcloud list is read-only.", "Wikipedia lookup failed for '")
        assertEquals(allowed.size, raw.size, raw.toString())
        assertTrue(raw.all { line -> allowed.any { it in line } }, raw.toString())
    }

    @Test
    fun `the check for unmarked hints finds one`() {
        val texts = failureTexts("""return SkillResult.Failure("run_intent", "end_date is required (received: ${'$'}x).")""")
        assertEquals(1, texts.count(HINT_WORDING::containsMatchIn))
        assertTrue(failureTexts("""SkillResult.Failure("send_sms", "Sorry.", technicalDetail = "Unknown intent: a_b")""").none(HINT_WORDING::containsMatchIn))
    }

    /** The string literals of every SkillResult.Failure(...), without the skill name, the diagnostic and the template values. */
    private fun failureTexts(source: String): List<String> =
        Regex("""SkillResult\.Failure\(""").findAll(source).flatMap { call ->
            var depth = 1
            var end = call.range.last + 1
            while (end < source.length && depth > 0) {
                when (source[end]) { '(' -> depth++; ')' -> depth-- }
                end++
            }
            val arguments = source.substring(call.range.last + 1, end)
                .replace(Regex("""^\s*(?:skillName = )?"[^"]*"\s*,"""), "")
                .replace(Regex("""technicalDetail = "(?:\\.|[^"\\])*""""), "")
            Regex(""""((?:\\.|[^"\\])*)"""").findAll(arguments).map { it.groupValues[1].replace(Regex("""\$\{[^}]*\}|\$\w+"""), "X") }
        }.toList()

    private companion object {
        val MAIN_SOURCES: List<File> =
            File("src/main/java/com/kernel/ai/core/skills").walkTopDown().filter { it.extension == "kt" }.sorted().toList()

        /** Wording of a report about a tool call: a parameter name, what was expected or received, the tools there are. */
        val HINT_WORDING = Regex(
            """\b[a-z]+_[a-z_]+\b|\b(?:is|are) required\b|\breceived:|\bexpected\b|\bGot:|\b[Mm]issing\b|\bAvailable:|""" +
                """\bYYYY\b|\bHH:MM\b|\bJSON\b|^No (?!app\b)[a-z ]+ (?:specified|provided)|\bparse (?:time|day)\b|\bUnknown (?:JS )?skill\b""",
        )

        val USER_FAILURES = listOf(
            "There's no calendar on this phone that I can add events to.",
            "Is that am or pm? Say the time with am or pm, or in 24-hour form.",
            "Exact alarm scheduling is unavailable right now. Please grant exact alarm permission in system settings.",
            "Exact alarm scheduling is unavailable right now. Please grant exact alarm permission.",
            "Notifications are disabled. Jandal needs notification access to alert you. You can enable it in Settings.",
            "Notifications are disabled. Jandal needs notification access to alert you.",
            "No flash unit found on this device.",
            "No SMS app available",
            "I can't send email from this device yet. Set up an email app and account, then try again.",
            "No running stopwatch to pause.",
            "No paused stopwatch to resume.",
            "No running stopwatch to record a lap.",
            "Could not record a lap.",
            "No music app found to handle this request",
            "Plex app not installed",
            "Plexamp app not installed",
            "YouTube Music app not installed",
            "No app available to play podcasts",
            "No maps app available",
            "No phone app available",
            "That doesn't look like a list name.",
            "I couldn't find those reminders.",
            "I can't control smart home devices yet.",
            "Could not schedule the alarm.",
            "Could not schedule the timer.",
            "No app alarms to cancel",
        )
    }
}
