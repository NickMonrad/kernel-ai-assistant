package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.voice.VoiceCaptureMode
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2795 — a quick-route match whose required slot is missing (an invalid spoken time leaves set_alarm /
 * add_reminder without one) opens the slot question through the same path the router's NeedsSlot uses, instead of
 * executing with empty params. The answer then finishes the intent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelInvalidTimeReaskTest : ChatViewModelTestFixture() {

    // Real slot filler so the gate's pending request and the reply flow are the production ones.
    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())

    private val convId = "conv-existing"

    /** A router that answers every phrase with [result]. */
    private fun fixedRouter(result: QuickIntentRouter.RouteResult): QuickIntentRouter {
        val router = mockk<QuickIntentRouter>(relaxed = true)
        every { router.route(any()) } returns result
        every { router.routePayload(any(), any()) } returns result
        return router
    }

    /** A run_intent skill that records each call, so the test can assert what the slot answer dispatched. */
    private fun capturingRunIntent(
        calls: MutableList<SkillCall>,
        result: SkillResult = SkillResult.Success("Done."),
    ): Skill = object : Skill {
        override val name = "run_intent"
        override val description = "Test native intent dispatcher"
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            calls += call
            return result
        }
    }

    @Test
    fun `set_alarm with empty params opens the time slot and the answer creates the alarm`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("set_alarm") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(
            fixedRouter(QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("set_alarm", emptyMap()))),
        )
        advanceUntilIdle()

        vm.onInputChanged("I need an alarm")
        vm.sendMessage()
        advanceUntilIdle()

        // The gate opened the time slot and asked, instead of executing with empty params.
        assertTrue(slotFillerManager.hasPendingFor(convId), "expected a pending slot: ${vm.getConversationAsText()}")
        assertTrue(vm.getConversationAsText().contains("time", ignoreCase = true), vm.getConversationAsText())
        assertEquals(0, calls.size, "must not execute before the time is answered")

        vm.onInputChanged("7am")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, "expected the alarm to be created once: ${vm.getConversationAsText()}")
        assertEquals("set_alarm", calls.single().arguments["intent_name"])
        assertEquals("7am", calls.single().arguments["time"])
    }

    @Test
    fun `add_reminder with empty params opens a slot question instead of a dead end`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("add_reminder") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(
            fixedRouter(QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("add_reminder", emptyMap()))),
        )
        advanceUntilIdle()

        vm.onInputChanged("remind me")
        vm.sendMessage()
        advanceUntilIdle()

        // Whichever required slot opens first (item before time), the question is asked and nothing executes.
        assertTrue(slotFillerManager.hasPendingFor(convId), "expected a pending slot: ${vm.getConversationAsText()}")
        assertEquals(0, calls.size, "must not execute before the slot is answered")
    }

    @Test
    fun `a ClassifierMatch with empty params does not open a slot`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        // As on main, the handler cannot run set_alarm without a time and fails, so the turn falls to the model.
        // The direct skill is stubbed out so the run goes through run_intent, as it does in production.
        every { skillRegistry.get("set_alarm") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(
            calls,
            SkillResult.Failure("run_intent", "No time specified for alarm."),
        )
        val vm = createViewModel(
            fixedRouter(
                QuickIntentRouter.RouteResult.ClassifierMatch(
                    QuickIntentRouter.MatchedIntent("set_alarm", emptyMap()),
                    confidence = 0.95f,
                    needsConfirmation = false,
                ),
            ),
        )
        advanceUntilIdle()

        vm.onInputChanged("text mum I'm late")
        vm.sendMessage()
        advanceUntilIdle()

        // The classifier only names the intent and always carries empty params. The gate must not fire for a
        // ClassifierMatch, so no slot is opened and the turn is not turned into a slot question.
        assertFalse(
            slotFillerManager.hasPendingFor(convId),
            "a ClassifierMatch must not open a slot: ${vm.getConversationAsText()}",
        )
        // The turn reaches the model, which takes the time from the full sentence, as on main.
        verify(atLeast = 1) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a missing time in a real regex route opens the time slot`() = runTest(dispatcher) {
        // Real router, not a fixed mock: "set an alarm for nineteen ninety" has no valid time, so the regex route
        // comes back as set_alarm with no time, and the gate asks for it.
        val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())
        val route = router.route("set an alarm for nineteen ninety")
        val alarm = when (route) {
            is QuickIntentRouter.RouteResult.RegexMatch -> route.intent
            is QuickIntentRouter.RouteResult.NeedsSlot -> route.intent
            else -> throw AssertionError("expected an alarm route with no time: $route")
        }
        assertEquals("set_alarm", alarm.intentName, "expected set_alarm: $route")
        assertNull(alarm.params["time"], "time should be missing")
        // #2863: a "remind me" turn with the same bad time is never an alarm, so it must not reach this gate as set_alarm.
        val remind = router.route("remind me at nineteen ninety")
        if (remind is QuickIntentRouter.RouteResult.RegexMatch) {
            assertNotEquals("set_alarm", remind.intent.intentName, "remind me must never route to set_alarm")
        }

        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(router)
        advanceUntilIdle()

        vm.onInputChanged("set an alarm for nineteen ninety")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals("time", slotFillerManager.pendingRequestFor(convId)?.missingSlot?.name, vm.getConversationAsText())
        assertEquals(0, calls.size, "must not execute before the time is answered")
    }

    @Test
    fun `a topic change at the question is taken as the slot reply, not a new turn`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(
            fixedRouter(QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("set_alarm", emptyMap()))),
        )
        advanceUntilIdle()

        vm.onInputChanged("I need an alarm")
        vm.sendMessage()
        advanceUntilIdle()
        assertTrue(slotFillerManager.hasPendingFor(convId), vm.getConversationAsText())

        vm.onInputChanged("what's the weather")
        vm.sendMessage()
        advanceUntilIdle()

        // The pending slot consumes the reply: "what's the weather" is validated as a time, fails, and the question
        // is re-asked. The weather query is not run as a new turn. This is the router's existing NeedsSlot behaviour.
        assertTrue(slotFillerManager.hasPendingFor(convId), "the slot should still be pending: ${vm.getConversationAsText()}")
        assertTrue(
            vm.getConversationAsText().contains("didn't understand that time", ignoreCase = true),
            vm.getConversationAsText(),
        )
        assertEquals(0, calls.size, "the weather query must not dispatch the alarm: ${vm.getConversationAsText()}")
    }

    /**
     * #3003 review: an answer with no clock in it takes the same path on this branch as on dev. Each one records what the
     * question does (still open or not, the conversation text, and nothing run) to build/reports/no-clock-answers.tsv, so
     * the same test run on dev and on this branch can be compared line by line.
     */
    private fun recordNoClockAnswer(answer: String) = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(
            fixedRouter(QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("set_alarm", emptyMap()))),
        )
        advanceUntilIdle()
        vm.onInputChanged("I need an alarm")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onInputChanged(answer)
        vm.sendMessage()
        advanceUntilIdle()
        val open = slotFillerManager.hasPendingFor(convId)
        val text = vm.getConversationAsText().replace("\n", " | ").replace("\t", " ")
        java.io.File("build/reports").mkdirs()
        java.io.File("build/reports/no-clock-answers.tsv").appendText("$answer\topen=$open\trun=${calls.size}\t$text\n")
        assertEquals(0, calls.size, "nothing is run for '$answer': $text")
    }

    @Test
    fun `no-clock answer never mind takes the same path as on dev`() = recordNoClockAnswer("never mind")

    @Test
    fun `no-clock answer I don't know takes the same path as on dev`() = recordNoClockAnswer("I don't know")

    @Test
    fun `no-clock answer what time is it takes the same path as on dev`() = recordNoClockAnswer("what time is it")

    @Test
    fun `no-clock answer hmm takes the same path as on dev`() = recordNoClockAnswer("hmm")

    @Test
    fun `no-clock answer call it work takes the same path as on dev`() = recordNoClockAnswer("call it work")

    @Test
    fun `no-clock answer what's the weather takes the same path as on dev`() = recordNoClockAnswer("what's the weather")

    @Test
    fun `the gate's pending slot makes the chat mic a slot capture, not a dictation`() = runTest(dispatcher) {
        val vm = createViewModel(
            fixedRouter(QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("set_alarm", emptyMap()))),
        )
        advanceUntilIdle()

        vm.onInputChanged("I need an alarm")
        vm.sendMessage()
        advanceUntilIdle()

        // chatCaptureMode() reads the pending slot name; the gate must have opened one so the mic re-arms.
        val pendingSlot = slotFillerManager.pendingRequestFor(convId)?.missingSlot?.name
        assertEquals("time", pendingSlot)
        // A time slot captures as Command (the timer rules run on the reply), never Dictation, so the answer is
        // taken as a slot reply. Free-text slots (e.g. add_reminder's item) capture as SlotReply instead.
        assertEquals(VoiceCaptureMode.Command, chatCaptureModeFor(pendingSlot, placeDidYouMeanPending = false))
    }
}