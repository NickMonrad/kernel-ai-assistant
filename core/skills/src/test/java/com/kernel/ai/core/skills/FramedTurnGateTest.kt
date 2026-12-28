package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.FallThrough
import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/** ADR 0023 PR 2a: the mutating-tool gate for a framed turn, its use in SkillExecutor and KernelAIToolSet. */
class FramedTurnGateTest {

    private val contracts = IntentContractRegistry()

    /** The compound example from #2633: the framed clause is a timer cancel; the model clause is the heater. */
    private val timerGate = FramedTurnGate(contracts, framedIntents = setOf("cancel_timer"))

    @Nested
    inner class Refusals {

        @Test
        fun `saveMemory and runJs are refused`() {
            assertNotNull(timerGate.refusalForSkill("save_memory"))
            assertNotNull(timerGate.refusalForSkill("run_js"))
        }

        @Test
        fun `a mutating run_intent is refused`() {
            assertNotNull(timerGate.refusalForSkill("run_intent", "set_alarm"))
            assertNotNull(timerGate.refusalForSkill("run_intent", "add_to_list"))
            assertNotNull(timerGate.refusalForIntent("create_note"))
        }

        @Test
        fun `an intent without a contract is refused, because it may mutate`() {
            assertNotNull(timerGate.refusalForIntent("cancel_timer"))
            assertNotNull(timerGate.refusalForIntent("cancel_alarm"))
        }

        @Test
        fun `a run_intent with no intent name is refused`() {
            assertNotNull(timerGate.refusalForSkill("run_intent", null))
        }

        @Test
        fun `a skill that is not listed as read-only is refused`() {
            assertNotNull(timerGate.refusalForSkill("some_new_skill"))
        }

        @Test
        fun `the refusal is a plain sentence`() {
            val refusal = timerGate.refusalForSkill("save_memory")!!
            assertTrue(refusal.endsWith("."), refusal)
            assertEquals(FramedTurnGate.REFUSAL, refusal)
        }
    }

    @Nested
    inner class Allowed {

        @Test
        fun `read-only skills may run in a framed turn`() {
            for (name in FramedTurnGate.READ_ONLY_SKILLS) {
                assertNull(timerGate.refusalForSkill(name), name)
            }
        }

        @Test
        fun `a read-only intent runs in a framed turn unless a framed payload reads to it`() {
            assertNull(timerGate.refusalForIntent("get_time"))
            assertEquals(FramedTurnGate.REFUSAL, FramedTurnGate(contracts, setOf("get_time")).refusalForIntent("get_time"))
        }

        @Test
        fun `get_weather and find_nearby intents are refused in a framed turn, but the get_weather skill is not`() {
            assertEquals(FramedTurnGate.REFUSAL, timerGate.refusalForIntent("get_weather"))
            assertEquals(FramedTurnGate.REFUSAL, timerGate.refusalForIntent("find_nearby"))
            assertEquals(FramedTurnGate.REFUSAL, timerGate.refusalForSkill("run_intent", "get_weather"))
            assertEquals(FramedTurnGate.REFUSAL, timerGate.refusalForSkill("run_intent", "find_nearby"))
            assertNull(timerGate.refusalForSkill("get_weather"))
        }

        @Test
        fun `a framed intent is refused even without a contract to say it mutates`() {
            val gate = FramedTurnGate(contracts, framedIntents = setOf("get_time"))
            assertNotNull(gate.refusalForIntent("get_time"))
        }
    }

    /** #3179, S21: "Forget the milk" became "Added milk to your forgot." */
    @Nested
    inner class OnlyForgets {
        private val gate = FramedTurnGate(contracts, onlyForgets = true)

        @Test
        fun `only look-ups and removals may run, whatever tools there are`() {
            for (name in com.kernel.ai.core.skills.intent.RouterIntentClassifications.map.keys + contracts.knownIntentNames + RemovalRuns.REMOVING_INTENTS + "some_new_intent") {
                val mayRun = !contracts.mutates(name) || name in RemovalRuns.REMOVING_INTENTS
                assertEquals(mayRun, gate.refusalForSkill("run_intent", name) == null, name)
            }
            for (name in listOf("add_to_list", "bulk_add_to_list", "create_list", "create_note", "add_reminder", "set_alarm", "set_timer", "create_calendar_event", "make_call", "send_sms", "save_important_date")) assertNotNull(gate.refusalForIntent(name), name)
            for (name in listOf("remove_from_list", "cancel_alarm", "cancel_timer", "get_list_items")) assertNull(gate.refusalForIntent(name), name)
            for (name in listOf("save_memory", "run_js", "some_new_skill")) assertNotNull(gate.refusalForSkill(name), name)
            for (name in FramedTurnGate.READ_ONLY_SKILLS) assertNull(gate.refusalForSkill(name), name)
        }

        @Test
        fun `an ordinary framed turn still removes nothing`() {
            for (name in RemovalRuns.REMOVING_INTENTS) assertNotNull(FramedTurnGate(contracts).refusalForIntent(name), name)
        }

        @Test
        fun `the whole message has to be a request to forget`() {
            for (text in listOf("Forget the milk", "forget the milk please", "Can you forget the milk?", "Forget it.", "Forget the milk and forget the bread", "Forget the oats I'm allergic to", "Forget the meeting as planned", "Forget that I'm allergic to oats")) assertTrue(ForgetWording.onlyForgets(text), text)
            for (text in listOf(
                "Forget the milk and add eggs", "Forget the milk, get bread instead", "Forget the trampoline. I'm allergic to sesame.", "Don't forget the bins", "Add milk",
                "Remember I get tired and forget my keys", "Did you forget the milk?", "",
            )) assertFalse(ForgetWording.onlyForgets(text), text)
        }

        /** Speech has no commas. With the gate the old alarm could go and the new one be refused. */
        @Test
        fun `a second request with no stop before it is a request of its own`() {
            for (text in listOf(
                "Forget the 7am alarm set it for 8", "forget the timer make it 10 minutes", "forget the milk add eggs instead", "forget the milk get oat milk instead", "Forget the gym remind me to stretch at 6",
                "forget the milk put bread on the list", "Forget the alarm change it to 9", "forget the podcast play some jazz", "forget the email text my sister", "forget the pasta timer start a 5 minute one",
            )) assertFalse(ForgetWording.onlyForgets(text), text)
            for (text in listOf(
                "Forget the milk", "Forget the starfruit allergy", "Forget the set list", "Forget the add-on", "Forget the call with Sam", "Forget what I said about the play", "Forget the add button",
                "Forget the reminder I set a week ago", "Forget that I set it for 8", "Forget the phone call with Sam", "Forget the school play", "Forget the text from my sister", "Forget the thing they put on the list",
            )) assertTrue(ForgetWording.onlyForgets(text), text)
        }

        @Test
        fun `a fact of the user's own beside the request is found`() {
            for (text in listOf("Forget the trampoline. I'm allergic to sesame.", "I'm vegan, forget the ham", "Forget the boat, my sister lives in Nelson", "Forget the milk I'm allergic to oats", "Forget the steak because I'm vegetarian")) assertTrue(ForgetWording.statesFactBeside(text), text)
            for (text in listOf("Forget the milk", "Forget the milk and add eggs", "Forget the movie. What's the weather?", "I'm vegan", "Don't forget the bins, I'm vegan")) assertFalse(ForgetWording.statesFactBeside(text), text)
        }
    }

    @Nested
    inner class HandOffText {

        @Test
        fun `hand-off text comes after the note`() {
            val fallThrough = FallThrough(
                input = "remember to stop the timer, and turn the heater up a bit",
                frame = FallThroughFrame.Statement,
                handOff = "turn the heater up a bit",
                handOffNote = "Added 'stop the timer' to your to-do list",
            )
            assertEquals(
                "[System: Added 'stop the timer' to your to-do list]\n\nturn the heater up a bit",
                FramedTurnGate.handOffText(fallThrough),
            )
        }

        @Test
        fun `without a hand-off the input is the text, and a blank note is dropped`() {
            val fallThrough = FallThrough(
                input = "don't save my address",
                frame = FallThroughFrame.Negation,
                handOffNote = "  ",
            )
            assertEquals("don't save my address", FramedTurnGate.handOffText(fallThrough))
        }
    }

    @Nested
    inner class FallThroughContract {

        @Test
        fun `a framed fall-through has no best guess`() {
            assertThrows(IllegalArgumentException::class.java) {
                FallThrough(
                    input = "x",
                    bestGuess = QuickIntentRouter.MatchedIntent("cancel_timer", emptyMap()),
                    frame = FallThroughFrame.Statement,
                )
            }
        }

        @Test
        fun `an unframed fall-through keeps today's shape`() {
            val plain = FallThrough(input = "tell me a joke")
            assertNull(plain.frame)
            assertNull(plain.handOff)
            assertEquals(emptySet<String>(), plain.framedIntents)
        }
    }

    @Nested
    inner class SkillExecutorGate {

        private lateinit var registry: SkillRegistry
        private lateinit var executor: SkillExecutor
        private lateinit var saveMemory: Skill

        @BeforeEach
        fun setUp() {
            registry = mockk()
            saveMemory = mockk()
            every { saveMemory.name } returns "save_memory"
            every { saveMemory.schema } returns SkillSchema(
                parameters = mapOf("content" to SkillParameter(type = "string", description = "content")),
                required = listOf("content"),
            )
            coEvery { saveMemory.execute(any()) } returns SkillResult.Success("saved")
            every { registry.get("save_memory") } returns saveMemory
            executor = SkillExecutor(registry)
        }

        @Test
        fun `a text tool call to saveMemory is refused and does not run`() = runTest {
            val result = executor.execute(
                """{"name": "save_memory", "arguments": {"content": "my address"}}""",
                timerGate,
            )
            val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
            assertEquals(FramedTurnGate.REFUSAL, failure.error)
            coVerify(exactly = 0) { saveMemory.execute(any()) }
        }

        @Test
        fun `an unknown skill in a framed turn is UnknownSkill, so the plain-text fallback still works`() = runTest {
            every { registry.get("made_up_skill") } returns null
            val result = executor.execute("""{"name": "made_up_skill", "arguments": {}}""", timerGate)
            assertEquals("made_up_skill", assertInstanceOf(SkillResult.UnknownSkill::class.java, result).skillName)
        }

        @Test
        fun `a run_intent to a framed intent is refused by SkillExecutor`() = runTest {
            val runIntent = mockk<Skill>()
            every { runIntent.name } returns "run_intent"
            every { runIntent.schema } returns SkillSchema(
                parameters = mapOf("intent_name" to SkillParameter(type = "string", description = "intent")),
                required = listOf("intent_name"),
            )
            coEvery { runIntent.execute(any()) } returns SkillResult.Success("done")
            every { registry.get("run_intent") } returns runIntent
            val result = executor.execute(
                """{"name": "run_intent", "arguments": {"intent_name": "cancel_timer"}}""",
                timerGate,
            )
            assertEquals(FramedTurnGate.REFUSAL, assertInstanceOf(SkillResult.Failure::class.java, result).error)
            coVerify(exactly = 0) { runIntent.execute(any()) }
        }

        @Test
        fun `get_weather and find_nearby through run_intent are refused by SkillExecutor`() = runTest {
            val runIntent = mockk<Skill>()
            every { runIntent.name } returns "run_intent"
            every { runIntent.schema } returns SkillSchema(
                parameters = mapOf("intent_name" to SkillParameter(type = "string", description = "intent")),
                required = listOf("intent_name"),
            )
            coEvery { runIntent.execute(any()) } returns SkillResult.Success("done")
            every { registry.get("run_intent") } returns runIntent
            for (intent in listOf("get_weather", "find_nearby")) {
                val result = executor.execute(
                    """{"name": "run_intent", "arguments": {"intent_name": "$intent"}}""",
                    timerGate,
                )
                assertEquals(FramedTurnGate.REFUSAL, assertInstanceOf(SkillResult.Failure::class.java, result).error, intent)
            }
            coVerify(exactly = 0) { runIntent.execute(any()) }
        }

        @Test
        fun `without a framed turn the same text tool call runs`() = runTest {
            val result = executor.execute("""{"name": "save_memory", "arguments": {"content": "my address"}}""")
            assertInstanceOf(SkillResult.Success::class.java, result)
            coVerify(exactly = 1) { saveMemory.execute(any()) }
        }
    }

    @Nested
    inner class ToolSetDispatch {

        private lateinit var registry: SkillRegistry
        private lateinit var toolSet: KernelAIToolSet

        @BeforeEach
        fun setUp() {
            registry = mockk(relaxed = true)
            toolSet = KernelAIToolSet(
                object : Lazy<SkillRegistry> {
                    override fun get(): SkillRegistry = registry
                },
            )
            toolSet.setFramedTurnGate(timerGate)
        }

        @Test
        fun `saveMemory is refused in a framed turn and never reaches the registry`() {
            val result = toolSet.saveMemory("my address is 1 Test Street")
            assertEquals(FramedTurnGate.REFUSAL, result["error"])
            coVerify(exactly = 0) { registry.get(any()) }
        }

        @Test
        fun `runJs is refused in a framed turn`() {
            val result = toolSet.runJs("""{"skill_name": "anything", "data": {}}""")
            assertEquals(FramedTurnGate.REFUSAL, result["error"])
            coVerify(exactly = 0) { registry.get(any()) }
        }

        @Test
        fun `a framed intent is refused through run_intent`() {
            val result = toolSet.runIntent("cancel_timer", "{}")
            assertEquals(FramedTurnGate.REFUSAL, result["error"])
            coVerify(exactly = 0) { registry.get(any()) }
        }

        @Test
        fun `get_weather and find_nearby through run_intent are refused in a framed turn`() {
            for (intent in listOf("get_weather", "find_nearby")) {
                val result = toolSet.runIntent(intent, "{}")
                assertEquals(FramedTurnGate.REFUSAL, result["error"], intent)
            }
            coVerify(exactly = 0) { registry.get(any()) }
        }

        @Test
        fun `a mutating run_intent is refused through run_intent`() {
            val result = toolSet.runIntent("set_alarm", """{"time": "07:00"}""")
            assertEquals(FramedTurnGate.REFUSAL, result["error"])
            coVerify(exactly = 0) { registry.get(any()) }
        }

        @Test
        fun `the alarm compound example cannot reach cancel_alarm`() {
            // "add cancel the alarm to my to-do list, and turn the heater up a bit": the framed clause reads to cancel_alarm.
            toolSet.setFramedTurnGate(FramedTurnGate(IntentContractRegistry(), framedIntents = setOf("cancel_alarm")))
            val result = toolSet.runIntent("cancel_alarm", "{}")
            assertEquals(FramedTurnGate.REFUSAL, result["error"])
            coVerify(exactly = 0) { registry.get(any()) }
        }

        @Test
        fun `two owners of one toolset - the framed turn stays gated until it finishes, then the next turn runs ungated`() = runTest {
            // Two chat ViewModels share this toolset. The second owner must wait for the first, never clear its gate.
            val events = mutableListOf<String>()
            val releaseFramedTurn = CompletableDeferred<Unit>()
            val framedTurn = launch {
                toolSet.withFramedTurnGate(timerGate) {
                    events += "framed: started"
                    releaseFramedTurn.await()
                    events += "framed: refused=${toolSet.saveMemory("likes tea")["error"] == FramedTurnGate.REFUSAL}"
                }
            }
            runCurrent()
            val nextTurn = launch {
                toolSet.withFramedTurnGate(null) {
                    events += "next: refused=${toolSet.saveMemory("likes tea")["error"] == FramedTurnGate.REFUSAL}"
                }
            }
            runCurrent()
            releaseFramedTurn.complete(Unit)
            joinAll(framedTurn, nextTurn)
            assertEquals(
                listOf("framed: started", "framed: refused=true", "next: refused=false"),
                events,
            )
        }

        @Test
        fun `clearing the gate lets the next turn's tools run again`() {
            toolSet.setFramedTurnGate(null)
            val result = toolSet.saveMemory("likes tea")
            assertFalse(result["error"] == FramedTurnGate.REFUSAL)
        }
    }

    /** ADR 0023 step 2: an unframed hand-off after a joined request ran some clauses (readOnly = false). */
    @Nested
    inner class UnframedHandOffAfterClauses {

        private val gate = FramedTurnGate(
            contracts,
            framedIntents = setOf("cancel_timer"),
            readOnly = false,
            ranIntents = setOf("set_timer"),
            failedIntents = setOf("set_alarm"),
        )

        @Test
        fun `a failed clause is refused with REFUSAL, never as already done`() {
            assertEquals(FramedTurnGate.REFUSAL, gate.refusalForSkill("run_intent", "set_alarm"))
            assertEquals(FramedTurnGate.REFUSAL, gate.refusalForSkill("set_alarm"))
            assertFalse(FramedTurnGate.REFUSAL == FramedTurnGate.ALREADY_DONE)
        }

        @Test
        fun `a clause that already ran is refused for the model, by skill and by run_intent`() {
            assertEquals(FramedTurnGate.ALREADY_DONE, gate.refusalForSkill("run_intent", "set_timer"))
            assertEquals(FramedTurnGate.ALREADY_DONE, gate.refusalForSkill("set_timer"))
        }

        @Test
        fun `a framed intent is refused, and an unrelated mutating intent is still allowed`() {
            assertEquals(FramedTurnGate.REFUSAL, gate.refusalForSkill("run_intent", "cancel_timer"))
            assertNull(gate.refusalForSkill("run_intent", "toggle_flashlight_on"))
        }

        @Test
        fun `a refused save stays refused after another memory was saved`() {
            val noSaves = FramedTurnGate(contracts, setOf("save_memory"), readOnly = false, savedMemories = listOf("my dog is called Max"))
            assertEquals(FramedTurnGate.REFUSAL, noSaves.refusalForSkill("save_memory"))
        }

        @Test
        fun `an unframed hand-off may still use an ordinary tool`() {
            assertNull(gate.refusalForSkill("save_memory"))
            assertNull(gate.refusalForSkill("get_weather"))
        }

        @Test
        fun `a run_intent with no intent name is refused`() {
            assertEquals(FramedTurnGate.REFUSAL, gate.refusalForSkill("run_intent", null))
        }
    }
}
