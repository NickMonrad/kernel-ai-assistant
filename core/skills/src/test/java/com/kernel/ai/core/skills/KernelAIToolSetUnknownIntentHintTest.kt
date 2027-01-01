package com.kernel.ai.core.skills

import dagger.Lazy
import com.kernel.ai.core.skills.natives.UnknownIntentReplies
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

// #2424 — an unknown run_intent name gets a model-facing hint, not a guess and not the user-facing reply.
class KernelAIToolSetUnknownIntentHintTest {

    private lateinit var registry: SkillRegistry
    private lateinit var toolSet: KernelAIToolSet
    private lateinit var runIntent: Skill

    @BeforeEach
    fun setUp() {
        registry = mockk()
        runIntent = mockk()
        every { runIntent.name } returns "run_intent"
        coEvery { runIntent.execute(any()) } returns SkillResult.DirectReply("ok")
        every { registry.get("run_intent") } returns runIntent
        toolSet = KernelAIToolSet(
            object : Lazy<SkillRegistry> {
                override fun get(): SkillRegistry = registry
            },
        )
    }

    // #3325 review: the model's run_intent call reads a recipient given as to, or as phone, as the contact.
    @Test
    fun `run_intent send_email and send_sms read a recipient under an alias key as contact`() = runTest {
        toolSet.resetTurnState("Email demo@example.com saying hello")
        val call = slot<SkillCall>()
        coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("ok")

        toolSet.runIntent("send_email", """{"to":"demo@example.com","body":"saying hello"}""")

        assertEquals("demo@example.com", call.captured.arguments["contact"])
        assertEquals("saying hello", call.captured.arguments["body"])

        toolSet.runIntent("send_sms", """{"phone":"0215550000","recipient":"Zeph Test","message":"hi"}""")

        assertEquals("0215550000", call.captured.arguments["contact"])
    }

    // #3330: add_reminder reads reminder_content/title, reminder_date/date and reminder_time before ClockRequest sees them.
    @Test
    fun `run_intent add_reminder reads reminder alias keys into canonical names`() = runTest {
        toolSet.resetTurnState("Good morning, remind me to call Mum on 1 March 2027 at 9am")
        val call = slot<SkillCall>()
        coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("ok")

        toolSet.runIntent(
            "add_reminder",
            """{"reminder_content":"call Mum","reminder_date":"1 March 2027","reminder_time":"09:00"}""",
        )

        assertEquals("call Mum", call.captured.arguments["item"])
        assertEquals("1 March 2027", call.captured.arguments["day"])
        assertEquals("09:00", call.captured.arguments["time"])
    }

    @Test
    fun `unknown intent returns the load_skill hint with the closest valid names`() = runTest {
        val result = toolSet.runIntent("toggle_bluetoth", "{}")

        assertEquals("error", result["status"])
        val error = result["error"].orEmpty()
        assertTrue(error.startsWith("unknown intent 'toggle_bluetoth'"), error)
        assertTrue(error.contains("call load_skill(skill_name=\"run_intent\")"), error)
        assertTrue(error.contains("Closest valid names: toggle_bluetooth"), error)
        coVerify(exactly = 0) { runIntent.execute(any()) }
    }

    @Test
    fun `an earlier successful action still counts as ran after a later unknown-intent hint`() = runTest {
        toolSet.resetTurnState("set an alarm for 7")
        toolSet.runIntent("set_alarm", "{}")
        assertTrue(toolSet.actionRanInTurn())

        val hint = toolSet.runIntent("stopwatch_stats", "{}")

        assertEquals("error", hint["status"])
        assertTrue(toolSet.terminalToolIsNoAction())
        assertTrue(toolSet.actionRanInTurn())
    }

    @Test
    fun `near miss toggle_wifi_hotspot suggests toggle_hotspot first`() {
        val suggestions = KernelAIToolSet.closestRunIntentNames("toggle_wifi_hotspot")

        assertEquals("toggle_hotspot", suggestions.first())
        assertTrue(suggestions.size <= 3)
    }

    // #3177
    @Test
    fun `another verb for a timer sets the timer with its minutes as seconds`() = runTest {
        listOf("start_timer", "create_timer", "makeTimer", "start_countdown").forEach { invented ->
            toolSet.resetTurnState("Egg timer, 6 minutes")
            val call = slot<SkillCall>()
            coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("set")

            val result = toolSet.runIntent(invented, """{"duration_minutes": 6}""")

            assertEquals("set", result["result"], invented)
            assertEquals("set_timer", call.captured.arguments["intent_name"], invented)
            val given = KernelAIToolSet.runIntentArguments("set_timer", call.captured.arguments)
            assertEquals("360", given["duration_seconds"], invented)
        }
    }

    @Test
    fun `an invented timer nobody asked for is asked about, not set`() = runTest {
        toolSet.resetTurnState("The hills were green when we drove home")

        toolSet.runIntent("start_timer", """{"duration_minutes": 6}""")

        assertTrue(toolSet.clockStoppedInTurn())
        coVerify(exactly = 0) { runIntent.execute(any()) }
    }

    @Test
    fun `timer lengths are converted only when they are clear`() {
        fun seconds(vararg args: Pair<String, String>) = KernelAIToolSet.runIntentArguments("set_timer", mapOf(*args))["duration_seconds"]
        assertEquals("90", seconds("duration_minutes" to "1.5"))
        assertEquals("7200", seconds("duration_hours" to "2"))
        assertEquals("45", seconds("duration_seconds" to "45", "duration_minutes" to "6"))
        assertEquals(null, seconds("duration_minutes" to "six"))
        assertEquals(null, seconds("duration_minutes" to "0"))
        assertEquals(null, seconds("duration_minutes" to "NaN"))
        assertEquals("5400", seconds("duration_hours" to "1", "duration_minutes" to "30"))
        val event = mapOf("duration_minutes" to "60")
        assertEquals(event, KernelAIToolSet.runIntentArguments("create_calendar_event", event))
    }

    @Test
    fun `an invented name for a call, a message or a delete is never mapped`() {
        listOf("start_call", "create_call", "create_sms", "make_message", "delete_timer", "delete_alarm", "stop_timer", "create_email")
            .forEach { assertEquals(it, KernelAIToolSet.resolveRunIntentName(it)) }
    }

    @Test
    fun `hotspot hallucinations resolve to toggle_hotspot without a hint`() = runTest {
        listOf("toggle_wifi_hotspot", "toggle_mobile_hotspot", "toggle_system_hotspot").forEach { invented ->
            val call = slot<SkillCall>()
            coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("hotspot")

            val result = toolSet.runIntent(invented, "{}")

            assertEquals("hotspot", result["result"], invented)
            assertEquals("toggle_hotspot", call.captured.arguments["intent_name"], invented)
        }
    }

    @Test
    fun `valid intent is dispatched unchanged with no hint`() = runTest {
        val call = slot<SkillCall>()
        coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("Stopwatch is not running")

        val result = toolSet.runIntent("get_stopwatch_status", "{}")

        assertEquals("Stopwatch is not running", result["result"])
        assertEquals("get_stopwatch_status", call.captured.arguments["intent_name"])
        assertFalse(KernelAIToolSet.isUnknownRunIntentName("get_stopwatch_status"))
        // Excluded names are still handled by the handler, so they are not unknown either.
        assertFalse(KernelAIToolSet.isUnknownRunIntentName("get_weather"))
    }

    @Test
    fun `handler aliases and separator variants are not treated as unknown`() = runTest {
        // get_list dispatches to get_list_items through the handler's own alias, so no hint.
        assertFalse(KernelAIToolSet.isUnknownRunIntentName("get_list"))
        assertFalse(KernelAIToolSet.isUnknownRunIntentName("getlistitems"))

        val call = slot<SkillCall>()
        coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("items")

        assertEquals("items", toolSet.runIntent("get_list", "{}")["result"])
        assertEquals("get_list", call.captured.arguments["intent_name"])
    }

    @Test
    fun `suggestions keep the leading verb so opposite or write actions are never offered`() {
        listOf("stop_timer", "get_volume", "clear_list").forEach { invented ->
            assertTrue(KernelAIToolSet.closestRunIntentNames(invented).isEmpty(), invented)
        }
    }

    @Test
    fun `same-verb near misses still get suggestions`() {
        assertEquals(listOf("toggle_bluetooth"), KernelAIToolSet.closestRunIntentNames("toggle_bluetoth").take(1))
        assertEquals("toggle_hotspot", KernelAIToolSet.closestRunIntentNames("toggle_wifi_hotspot").first())
        assertEquals("send_email", KernelAIToolSet.closestRunIntentNames("send_mail").first())
        assertEquals("cancel_timer", KernelAIToolSet.closestRunIntentNames("cancel_timers").first())
        assertEquals("stop_media", KernelAIToolSet.closestRunIntentNames("stop_music").first())
    }

    @Test
    fun `an invented send_message from a hotspot request gets no misleading suggestion`() = runTest {
        // Seen on LOW_POWER (#2440): "sharing internet" became send_message. It must not suggest send_sms or send_email.
        assertTrue(KernelAIToolSet.closestRunIntentNames("send_message").isEmpty())

        val error = toolSet.runIntent("send_message", "{}")["error"].orEmpty()

        assertEquals("unknown intent 'send_message'; call load_skill(skill_name=\"run_intent\") to see the valid intent names.", error)
    }

    @Test
    fun `a hint leaves the turn as an honest failure with no terminal call`() = runTest {
        toolSet.resetTurnState("turn on the hotspot")

        toolSet.runIntent("unknown_action", "{}")

        assertFalse(toolSet.terminalToolCalledInCurrentAttempt())
        assertTrue(toolSet.terminalToolFailed())
        assertEquals(UnknownIntentReplies.replyFor("unknown_action"), toolSet.terminalToolResult())
    }

    @Test
    fun `a later valid run_intent overwrites the hint failure with success`() = runTest {
        toolSet.resetTurnState("is the stopwatch running")
        toolSet.runIntent("get_stopwatch", "{}")
        coEvery { runIntent.execute(any()) } returns SkillResult.DirectReply("Stopwatch is not running")

        toolSet.runIntent("get_stopwatch_status", "{}")

        assertTrue(toolSet.terminalToolCalledInCurrentAttempt())
        assertTrue(toolSet.terminalToolSucceeded())
        assertEquals("Stopwatch is not running", toolSet.terminalToolResult())
    }

    @Test
    fun `zero load_skill budget keeps the suggestions and tells the model to use one of them`() = runTest {
        toolSet.resetTurnState("turn on bluetooth")
        toolSet.setLoadSkillToolResultTokenBudget(0) {}

        val error = toolSet.runIntent("toggle_bluetoth", "{}")["error"].orEmpty()

        assertEquals("unknown intent 'toggle_bluetoth'; use one of: toggle_bluetooth.", error)
        assertFalse(error.contains("load_skill"), error)
    }

    @Test
    fun `zero load_skill budget with nothing close says no valid intent matches`() = runTest {
        toolSet.resetTurnState("do something odd")
        toolSet.setLoadSkillToolResultTokenBudget(0) {}

        val error = toolSet.runIntent("unknown_action", "{}")["error"].orEmpty()

        assertEquals("unknown intent 'unknown_action'; no valid intent matches it.", error)
    }

    @Test
    fun `a 300-token load_skill budget is too small for run_intent instructions so the hint names intents directly`() = runTest {
        toolSet.resetTurnState("turn on bluetooth")
        toolSet.setLoadSkillToolResultTokenBudget(300) {}

        val error = toolSet.runIntent("toggle_bluetoth", "{}")["error"].orEmpty()

        assertEquals("unknown intent 'toggle_bluetoth'; use one of: toggle_bluetooth.", error)
        assertFalse(error.contains("load_skill"), error)
    }

    @Test
    fun `load_skill is offered exactly when the run_intent compact result fits the budget`() {
        // The compact instruction result estimates to 885 tokens (LoadSkillToolResultBudget).
        assertEquals(885, KernelAIToolSet.RUN_INTENT_COMPACT_RESULT_TOKENS)
        assertFalse(KernelAIToolSet.loadSkillCanReturnInstructions(884))
        assertTrue(KernelAIToolSet.loadSkillCanReturnInstructions(885))
        assertTrue(KernelAIToolSet.loadSkillCanReturnInstructions(null))
    }

    @Test
    fun `the hint at the exact threshold still offers load_skill`() = runTest {
        toolSet.resetTurnState("turn on bluetooth")
        toolSet.setLoadSkillToolResultTokenBudget(885) {}

        val error = toolSet.runIntent("toggle_bluetoth", "{}")["error"].orEmpty()

        assertTrue(error.contains("call load_skill(skill_name=\"run_intent\")"), error)
    }

    @Test
    fun `verb matching ignores backticks and camelCase`() {
        assertEquals("toggle", KernelAIToolSet.intentVerb("`toggle_bluetoth`"))
        assertEquals("toggle", KernelAIToolSet.intentVerb("toggleBluetooth"))
        assertEquals(listOf("toggle_bluetooth"), KernelAIToolSet.closestRunIntentNames("`toggle_bluetoth`").take(1))
        assertEquals("toggle_bluetooth", KernelAIToolSet.closestRunIntentNames("toggleBluetoth").first())
        assertEquals("stop", KernelAIToolSet.intentVerb("stopTimer"))
        assertTrue(KernelAIToolSet.closestRunIntentNames("stopTimer").none { it == "set_timer" })
    }

    @Test
    fun `an unknown name in the safe sandbox gets the hint and reaches no skill`() = runTest {
        toolSet.resetTurnState("__orchtest:safe_run_intent")
        val sandbox = toolSet.beginSafeModelTestSandbox()
        try {
            val result = toolSet.runIntent("get_stopwatch_stats", "{}")

            assertTrue(result["error"].orEmpty().startsWith("unknown intent 'get_stopwatch_stats'"), result.toString())
            coVerify(exactly = 0) { runIntent.execute(any()) }
        } finally {
            sandbox.close()
        }
    }

    @Test
    fun `no suggestion list when nothing is close`() = runTest {
        assertTrue(KernelAIToolSet.closestRunIntentNames("unknown_action").isEmpty())

        val result = toolSet.runIntent("unknown_action", "{}")

        val error = result["error"].orEmpty()
        assertTrue(error.startsWith("unknown intent 'unknown_action'"), error)
        assertFalse(error.contains("Closest valid names"), error)
    }

    @Test
    fun `second unknown name in the same turn falls through to the skill`() = runTest {
        toolSet.resetTurnState("turn on the hotspot")
        toolSet.runIntent("unknown_action", "{}")

        val second = toolSet.runIntent("unknown_action", "{}")

        assertEquals("ok", second["result"])
        coVerify(exactly = 1) { runIntent.execute(any()) }
    }

    @Test
    fun `hint is capped to one per turn again after the turn resets`() = runTest {
        toolSet.resetTurnState("first")
        toolSet.runIntent("unknown_action", "{}")
        toolSet.resetTurnState("second")

        val result = toolSet.runIntent("unknown_action", "{}")

        assertTrue(result["error"].orEmpty().startsWith("unknown intent"), result.toString())
    }
}
