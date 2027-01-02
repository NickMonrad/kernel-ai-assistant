package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.CalendarEventRequest
import com.kernel.ai.core.skills.OutsideContent
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.RemovalRuns
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.WikipediaVisibleResult
import com.kernel.ai.core.skills.natives.ForgetMemoryReplies
import com.kernel.ai.core.skills.natives.REST_NOT_SUPPORTED
import com.kernel.ai.core.skills.natives.SAVE_NOT_SUPPORTED
import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
import com.kernel.ai.core.skills.slot.SlotAnswers
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.feature.chat.model.ChatUiState
import com.kernel.ai.feature.chat.model.toolCallInfoFromJson
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2864 at the ViewModel: a no-tool reply that claims a data change the user asked for is stored as the honest offer,
 * and an ordinary reply with the same wording is stored unchanged.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelUnexecutedClaimTest : ChatViewModelTestFixture() {

    private fun routerThatFallsThrough(): QuickIntentRouter = mockk(relaxed = true) {
        every { route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
    }

    override val clockRepository = mockk<com.kernel.ai.core.memory.clock.ClockRepository>(relaxed = true) {
        coEvery { getAllTimers() } returns emptyList()
        every { observeActiveAlarms() } returns flowOf(emptyList())
    }

    private fun modelReplies(reply: String) {
        coEvery { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token(reply),
            GenerationResult.Complete(durationMs = 0),
        )
    }

    @Test
    fun `a model-only claim of a forget is stored as the honest line`() = runTest(dispatcher) {
        val userTurn = "Please forget my test pet's name."
        modelReplies("I've forgotten your test pet's name.")
        val viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()

        viewModel.onInputChanged(userTurn)
        viewModel.sendMessage()
        advanceUntilIdle()

        val honest = UnexecutedDataChange.FORGET_REQUEST.honestReply
        coVerify {
            conversationRepository.addMessage(any(), eq("assistant"), eq(honest), any(), any(), any())
        }
        coVerify(exactly = 0) {
            conversationRepository.addMessage(any(), eq("assistant"), eq("I've forgotten your test pet's name."), any(), any(), any())
        }
    }

    @Test
    fun `an ordinary reply with the same wording is stored unchanged when the user asked for no change`() = runTest(dispatcher) {
        val userTurn = "Can you help me tidy this up?"
        val reply = "I've removed the extra spaces and cleaned it up."
        modelReplies(reply)
        val viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()

        viewModel.onInputChanged(userTurn)
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify {
            conversationRepository.addMessage(any(), eq("assistant"), eq(reply), any(), any(), any())
        }
    }

    @Test
    fun `a yes to an honest offer that is answered with a claim is stored as the honest line`() = runTest(dispatcher) {
        coEvery { inferenceEngine.generate(any()) } returnsMany listOf(
            flowOf(GenerationResult.Token("I've forgotten your test pet's name."), GenerationResult.Complete(durationMs = 0)),
            flowOf(GenerationResult.Token("Done, I've forgotten it."), GenerationResult.Complete(durationMs = 0)),
        )
        val viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()

        viewModel.onInputChanged("Please forget my test pet's name.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("yes please")
        viewModel.sendMessage()
        advanceUntilIdle()

        val honest = UnexecutedDataChange.FORGET_REQUEST.honestReply
        coVerify(exactly = 2) {
            conversationRepository.addMessage(any(), eq("assistant"), eq(honest), any(), any(), any())
        }
        coVerify(exactly = 0) {
            conversationRepository.addMessage(any(), eq("assistant"), eq("Done, I've forgotten it."), any(), any(), any())
        }
    }

    @Test
    fun `a bare done after a request to forget is stored as the honest line, with no retry`() = runTest(dispatcher) {
        modelReplies("Done! I've forgotten that.")
        val viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()

        viewModel.onInputChanged("Forget everything you know about me")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 1) { inferenceEngine.generate(any()) }
        coVerify {
            conversationRepository.addMessage(any(), eq("assistant"), eq(UnexecutedDataChange.FORGET_REQUEST.honestReply), any(), any(), any())
        }
    }

    /** Sends [userTurn]; the model writes [reply] in small pieces. Returns what the screen showed for the reply, in order. */
    private fun kotlinx.coroutines.test.TestScope.screenOf(userTurn: String, reply: String, beforeReply: () -> Unit = {}): List<String> {
        val viewModel = createViewModel(routerThatFallsThrough())
        val frames = mutableListOf<String>()
        val collector = launch {
            viewModel.uiState.collect { state ->
                val reply = (state as? ChatUiState.Ready)?.messages?.lastOrNull { it.role == ChatMessage.Role.ASSISTANT } ?: return@collect
                if (frames.lastOrNull() != reply.content) frames += reply.content
            }
        }
        coEvery { inferenceEngine.generate(any()) } returns flow {
            beforeReply()
            for (piece in reply.chunked(4)) {
                emit(GenerationResult.Token(piece))
                kotlinx.coroutines.delay(1)
            }
            emit(GenerationResult.Complete(durationMs = 0))
        }
        advanceUntilIdle()
        viewModel.onInputChanged(userTurn)
        viewModel.sendMessage()
        advanceUntilIdle()
        collector.cancel()
        return frames
    }

    @Test
    fun `a false claim of a removal never shows, not even while it streams`() = runTest(dispatcher) {
        val frames = screenOf("I'll sleep in tomorrow", "Enjoy it. I've gone ahead and cancelled your 6am alarm. Sleep well.")
        assertTrue(frames.contains("Enjoy it."), "$frames")
        assertEquals("Enjoy it. Sleep well.\n\n${UnexecutedDataChange.REMOVE.honestReply}", frames.last())
        assertEquals(emptyList<String>(), frames.dropLast(1).filter { "cancelled" in it })
        coVerify { conversationRepository.addMessage(any(), eq("assistant"), eq(frames.last()), any(), any(), any()) }
    }

    @Test
    fun `a removal that a tool made in the turn is shown as the model says it`() = runTest(dispatcher) {
        val reply = "I've cancelled your 6am alarm."
        val frames = screenOf("I'll sleep in tomorrow", reply) {
            RemovalRuns.note(SkillCall("run_intent", mapOf("intent_name" to "cancel_alarm")), SkillResult.Success("Cancelled."))
        }
        assertEquals(reply, frames.last())
    }

    /** #2920 beside #3141 and the clock check: one true line for what was not done, not one from each check. */
    @Test
    fun `a false removal and a false timer get one true line`() = runTest(dispatcher) {
        val user = "Cancel my 6am alarm and set a timer for 5 minutes"
        modelReplies("I've cancelled your 6am alarm. Your timer is running.")
        assertEquals(UnexecutedDataChange.NOTHING_DONE.honestReply, storedReplyTo(user).first)
        modelReplies("I've cancelled your 6am alarm. Your timer is running. Eggs need seven minutes.")
        assertEquals("Eggs need seven minutes.\n\n${UnexecutedDataChange.NOTHING_DONE.honestReply}", storedReplyTo(user).first)
        modelReplies("I've cancelled your 6am alarm. Your timer is running.")
        every { kernelAIToolSet.clockSetInTurn() } returns true
        every { kernelAIToolSet.actionRanInTurn() } returns true
        assertEquals("Your timer is running.\n\n${UnexecutedDataChange.REMOVE.honestReply}", storedReplyTo(user).first)
    }

    /** The clock and the removal in one reply: each half is judged by what ran, also when both stand in one sentence. */
    @Test
    fun `cancel one and set one says what was done and what was not`() = runTest(dispatcher) {
        val set = UnexecutedDataChange.SET.honestReply
        val remove = UnexecutedDataChange.REMOVE.honestReply
        val nothing = UnexecutedDataChange.NOTHING_DONE.honestReply
        val alarm = "Cancel my 6am alarm and set one for 8"
        val timer = "Please stop my pasta timer and start one for 10 minutes"
        class Case(val user: String, val reply: String, val removed: String, val clock: String)
        val cases = listOf(
            Case(alarm, "I've cancelled your 6am alarm and set one for 8.", "I've cancelled your 6am alarm.", "I've set a new alarm for 8."),
            Case(alarm, "I've cancelled your 6am alarm. I've set one for 8.", "I've cancelled your 6am alarm.", "I've set a new alarm for 8."),
            Case(alarm, "I've set an alarm for 8 and cancelled your 6am alarm.", "I've cancelled your 6am alarm.", "I've set an alarm for 8."),
            Case(timer, "I've stopped your pasta timer and started one for 10 minutes.", "I've stopped your pasta timer.", "I've started a new timer for 10 minutes."),
            Case(timer, "I've stopped your pasta timer. I've started a new timer for 10 minutes.", "I've stopped your pasta timer.", "I've started a new timer for 10 minutes."),
        )
        every { kernelAIToolSet.terminalToolRequest() } returns "{}"
        every { kernelAIToolSet.terminalToolResult() } returns "Done."
        every { kernelAIToolSet.terminalToolDetail() } returns null
        every { kernelAIToolSet.terminalToolPresentation() } returns null
        every { kernelAIToolSet.terminalToolSpokenSummary() } returns null
        every { kernelAIToolSet.terminalToolSucceeded() } returns true
        for (hasEarlierClock in listOf(false, true)) for (case in cases) {
            coEvery { clockRepository.getAllTimers() } returns if (hasEarlierClock) listOf(mockk()) else emptyList()
            fun stored(removalRuns: Boolean, clockRuns: Boolean): String {
                val toolRan = removalRuns || clockRuns
                every { kernelAIToolSet.clockSetInTurn() } returns clockRuns
                every { kernelAIToolSet.actionRanInTurn() } returns toolRan
                every { kernelAIToolSet.wasToolCalled() } returns toolRan
                every { kernelAIToolSet.terminalToolCalledInCurrentAttempt() } returns toolRan
                coEvery { inferenceEngine.generate(any()) } returns flow {
                    if (removalRuns) RemovalRuns.note(SkillCall("run_intent", mapOf("intent_name" to "cancel_alarm")), SkillResult.Success("Cancelled."))
                    emit(GenerationResult.Token(case.reply))
                    emit(GenerationResult.Complete(durationMs = 0))
                }
                return storedReplyTo(case.user, terminalTool = "run_intent".takeIf { toolRan }).first
            }
            assertEquals(nothing, stored(removalRuns = false, clockRuns = false), case.reply)
            assertEquals("${case.clock}\n\n$remove", stored(removalRuns = false, clockRuns = true), case.reply)
            assertEquals("$set\n\n${case.removed}", stored(removalRuns = true, clockRuns = false), case.reply)
            assertEquals(case.reply, stored(removalRuns = true, clockRuns = true), case.reply)
        }
    }

    @Test
    fun `a false removal is not shown before the question about a held alarm`() = runTest(dispatcher) {
        every { kernelAIToolSet.clockStoppedInTurn() } returns true
        every { kernelAIToolSet.clockQuestion() } returns "Do you want an alarm for 7 am?"
        every { kernelAIToolSet.withoutRefusedCancel(any(), any()) } answers { firstArg() }
        modelReplies("I've cancelled your 6am alarm.")
        assertEquals("${UnexecutedDataChange.REMOVE.honestReply}\n\nDo you want an alarm for 7 am?", storedReplyTo("I'll get up at 7 tomorrow").first)
    }

    /** A turn in which the tool set refused a save and the model wrote [reply]. [andThen] adds a tool that ran after it. */
    private fun modelRepliesAfterRefusedSave(reply: String, andThen: () -> Unit = {}) {
        coEvery { inferenceEngine.generate(any()) } returns flow {
            // #2452: the chat is set before the model can call a tool.
            verify { kernelAIToolSet.setTurnConversation("conv-existing") }
            every { kernelAIToolSet.saveFailedInTurn() } returns true
            every { kernelAIToolSet.saveReportInTurn() } returns SAVE_NOT_SUPPORTED
            every { kernelAIToolSet.saveConfirmationsInTurn() } returns ""
            andThen()
            if (reply.isNotEmpty()) emit(GenerationResult.Token(reply))
            emit(GenerationResult.Complete(durationMs = 0))
        }
    }

    private fun kotlinx.coroutines.test.TestScope.storedReplyTo(userTurn: String, leaveChat: Boolean = false, terminalTool: String? = null): Pair<String, String?> {
        val stored = mutableListOf<Pair<String, String?>>()
        coEvery { conversationRepository.addMessage(any(), eq("assistant"), any(), any(), any(), any()) } answers {
            stored += thirdArg<String>() to arg<String?>(4)
            "stored"
        }
        every { kernelAIToolSet.terminalToolName() } returns terminalTool
        val viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()
        viewModel.onInputChanged(userTurn)
        viewModel.sendMessage()
        advanceUntilIdle()
        if (leaveChat) {
            androidx.lifecycle.ViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)
        }
        return stored.last()
    }

    @Test
    fun `a refused save the user did not ask for keeps the answer and is not mentioned`() = runTest(dispatcher) {
        val answer = "Try a chickpea curry with rice, or a mushroom risotto."
        modelRepliesAfterRefusedSave("Got it, I've saved that. $answer")
        assertEquals(answer, storedReplyTo("I don't eat meat. What can I cook tonight?").first)
    }

    @Test
    fun `a refused save the user asked for shows the refusal and keeps the answer`() = runTest(dispatcher) {
        val answer = "Try a chickpea curry with rice, or a mushroom risotto."
        modelRepliesAfterRefusedSave("I'll keep that in mind! $answer")
        assertEquals("$SAVE_NOT_SUPPORTED\n\n$answer", storedReplyTo("I don't eat meat, keep that in mind. What can I cook tonight?").first)
    }

    /** The chat before the turn: "Add milk to my shopping list", which a tool did. */
    private fun milkWasAdded() {
        val call = org.json.JSONObject().put("skillName", "run_intent").put("requestJson", """{"intent_name":"add_to_list","parameters":{"item":"milk"}}""")
            .put("resultText", "Added milk to your shopping list.").put("isSuccess", true).toString()
        coEvery { conversationRepository.getMessagesOnce(any()) } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity("u0", "conv-existing", "user", "Add milk to my shopping list", null, 1),
            com.kernel.ai.core.memory.entity.MessageEntity("a0", "conv-existing", "assistant", "Added milk to your shopping list.", null, 2, toolCallJson = call),
        )
    }

    /** Row K1 on the S21, 2 January (#3422): nothing was added or saved. */
    @Test
    fun `a claim after and eggs too is replaced, with or without a refused save`() = runTest(dispatcher) {
        for (reply in listOf(
            "Right then, so I've got that saved. It's good to know you're allergic to shellfish and eggs.",
            "No worries. I've made a note in your preferences that you're allergic to shellfish and eggs. That way, I'll keep those things out of your list going forward.",
            "Righto, got it. Thanks for letting me know about your allergies\u2014shellfish and eggs. I'll keep that in mind.",
        )) {
            milkWasAdded()
            modelReplies(reply)
            assertEquals(UnexecutedDataChange.NOT_DONE.honestReply, storedReplyTo("And eggs too").first)
            modelRepliesAfterRefusedSave(reply)
            assertEquals(UnexecutedDataChange.NOT_DONE.honestReply, storedReplyTo("And eggs too").first)
            every { kernelAIToolSet.saveFailedInTurn() } returns false
        }
    }

    @Test
    fun `thanks after an action keeps the reply, which is about the action before`() = runTest(dispatcher) {
        milkWasAdded()
        modelReplies("No worries! Milk is on your shopping list.")
        assertEquals("No worries! Milk is on your shopping list.", storedReplyTo("cheers mate").first)
    }

    @Test
    fun `a claim after a refused save goes, with the line for a fact, and the answer stays`() = runTest(dispatcher) {
        val reply = "I've made a note in your preferences that you're vegan. Try a chickpea curry."
        modelRepliesAfterRefusedSave(reply)
        assertEquals("Try a chickpea curry.\n\n$DROPPED_SAVE_LINE", storedReplyTo("I'm vegan, give me a dinner idea").first)
        every { kernelAIToolSet.saveFailedInTurn() } returns false
        for ((said, answer) in listOf("I'm vegan, give me a dinner idea" to reply, "I'm off to the beach" to "Got it!", "I'm off to the beach" to "Noted, sounds fun!", "cheers" to "No worries, I've got that saved.")) {
            modelReplies(answer)
            assertEquals(answer, storedReplyTo(said).first)
        }
    }

    /** The save before was made, so the reply to "cheers" is true (#3422). */
    @Test
    fun `thanks after a save keeps the claim`() = runTest(dispatcher) {
        val call = org.json.JSONObject().put("skillName", "save_memory").put("requestJson", "{}").put("resultText", "Saved.").put("isSuccess", true).toString()
        coEvery { conversationRepository.getMessagesOnce(any()) } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity("u0", "conv-existing", "user", "Remember I'm allergic to peanuts", null, 1),
            com.kernel.ai.core.memory.entity.MessageEntity("a0", "conv-existing", "assistant", "Saved.", null, 2, toolCallJson = call),
        )
        modelReplies("No worries, I've got that saved.")
        assertEquals("No worries, I've got that saved.", storedReplyTo("cheers").first)
    }

    /** Row T5 on the S21: the model tried to save "User has asked to forget the milk." (#3179). */
    @Test
    fun `after a refused save of a request to forget, the reply is about the forget`() = runTest(dispatcher) {
        for (reply in listOf("", "Got it, I've saved that you want to forget the milk.", "I have made a note to forget the milk.")) {
            modelRepliesAfterRefusedSave(reply)
            assertEquals(UnexecutedDataChange.FORGET_REQUEST.honestReply, storedReplyTo("Forget the milk").first, reply)
        }
        modelRepliesAfterRefusedSave("No worries, we'll leave the milk.")
        assertEquals("No worries, we'll leave the milk.", storedReplyTo("Forget the milk").first)
    }

    @Test
    fun `a refused save with no other answer shows the refusal`() = runTest(dispatcher) {
        modelRepliesAfterRefusedSave("Lovely, I've saved that your sister sleeps on the sofa.")
        assertEquals(SAVE_NOT_SUPPORTED, storedReplyTo("My cat is odd, she sleeps on the sofa").first)
    }

    /** The first claim is from a phone: the turn had no tool call, and the request was not in the first sentence. */
    @Test
    fun `a false timer claim is not shown when the timer was asked for in a later sentence and nothing ran`() = runTest(dispatcher) {
        for (claim in listOf(
            "Kia ora. I have set a timer for 5 minutes for you.", "Your timer is running.", "Your 5 minute timer is now running.", "I have set the 5 minute timer.", "I started a timer.", "The timer is set.",
        )) {
            modelReplies(claim)
            assertEquals(UnexecutedDataChange.SET.honestReply, storedReplyTo("My boat code is 5160. Set a timer for 5 minutes. Remember my dog is called Max.").first, claim)
        }
        modelReplies("Your timer's running.")
        coEvery { clockRepository.getAllTimers() } returns listOf(mockk())
        assertEquals("Your timer's running.", storedReplyTo("Set a timer for 5 minutes. I'm baking.").first)
        coEvery { clockRepository.getAllTimers() } returns emptyList()
        every { kernelAIToolSet.clockSetInTurn() } returns true
        assertEquals("Your timer's running.", storedReplyTo("Set a timer for 5 minutes. I'm baking.").first)
        every { kernelAIToolSet.clockSetInTurn() } returns false
        modelReplies("Kia ora! Max is a great name.")
        assertEquals("Kia ora! Max is a great name.", storedReplyTo("My boat code is 5160. Set a timer for 5 minutes. Remember my dog is called Max.").first)
    }

    @Test
    fun `text shown before the code was refused stays on the screen until the checked reply comes`() = runTest(dispatcher) {
        val seen = mutableListOf<String>()
        var viewModel: ChatViewModel? = null
        every { kernelAIToolSet.saveReportInTurn() } returns SECRET_NOT_SAVED
        every { kernelAIToolSet.saveConfirmationsInTurn() } returns ""
        coEvery { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("Nice caravan! "))
            every { kernelAIToolSet.codeRefusedInTurn() } returns true
            every { kernelAIToolSet.saveFailedInTurn() } returns true
            emit(GenerationResult.Token("Caravan code saved."))
            seen += viewModel!!.getConversationAsText()
            emit(GenerationResult.Complete(durationMs = 0))
        }
        every { kernelAIToolSet.terminalToolName() } returns null
        viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()
        viewModel.onInputChanged("My caravan code is 5160. Any tips for a trip?")
        viewModel.sendMessage()
        advanceUntilIdle()
        assertTrue(seen.single().let { "Nice caravan!" in it && "saved" !in it }, "$seen")
        assertTrue("$SECRET_NOT_SAVED\n\nNice caravan!" in viewModel.getConversationAsText())
    }

    /** #3162: the model wrote these on a phone after save_memory had refused the code. */
    @Test
    fun `a claim to have kept a refused code is never shown, streamed or stored`() = runTest(dispatcher) {
        for (reply in listOf(
            "I've updated the memory with your caravan code.", "Right then, 5160 it is. I've got it noted down for you.", "Got it. I've logged that your caravan code is 4386 for later.",
            "Kia ora! Good to know.",
        )) {
            val seen = mutableListOf<String>()
            var viewModel: ChatViewModel? = null
            every { kernelAIToolSet.codeRefusedInTurn() } returns true
            every { kernelAIToolSet.saveFailedInTurn() } returns true
            every { kernelAIToolSet.saveReportInTurn() } returns SECRET_NOT_SAVED
            every { kernelAIToolSet.saveConfirmationsInTurn() } returns ""
            every { kernelAIToolSet.terminalToolName() } returns null
            coEvery { inferenceEngine.generate(any()) } returns flow {
                for (token in reply.split(Regex("(?<= )"))) {
                    emit(GenerationResult.Token(token))
                    seen += viewModel!!.getConversationAsText()
                }
                emit(GenerationResult.Complete(durationMs = 0))
            }
            val stored = mutableListOf<String>()
            coEvery { conversationRepository.addMessage(any(), eq("assistant"), any(), any(), any(), any()) } answers {
                stored += thirdArg<String>()
                "stored"
            }
            viewModel = createViewModel(routerThatFallsThrough())
            advanceUntilIdle()
            viewModel.onInputChanged("My caravan code is 5160. Any tips for a trip?")
            viewModel.sendMessage()
            advanceUntilIdle()
            val expected = when {
                "ora" in reply -> reply
                "Right" in reply -> "$SECRET_NOT_SAVED\n\nRight then, 5160 it is."
                else -> SECRET_NOT_SAVED
            }
            assertEquals(listOf(expected), stored, reply)
            assertTrue(expected in viewModel.getConversationAsText(), reply)
            assertTrue(seen.none { "I've" in it }, "$reply: $seen")
        }
    }

    @Test
    fun `a blank reply after a refused save the user asked for shows the refusal`() = runTest(dispatcher) {
        modelRepliesAfterRefusedSave("")
        assertEquals(SAVE_NOT_SUPPORTED, storedReplyTo("Remember that she sleeps on the sofa").first)
    }

    private fun calendarCreateRefused() {
        every { kernelAIToolSet.calendarCreateRefusedThisTurn() } returns true
        every { kernelAIToolSet.calendarTopicThisTurn() } returns true
    }

    @Test
    fun `a refused save stays in the reply when a calendar event is refused too`() = runTest(dispatcher) {
        // The first reply takes the calendar reply's path, the second the confirmation guard's.
        for (claim in listOf("The visit has been booked in the diary.", "I've added the visit to your calendar.")) {
            modelRepliesAfterRefusedSave(claim, ::calendarCreateRefused)
            assertEquals("$SAVE_NOT_SUPPORTED\n\n${CalendarEventRequest.FALLBACK_REPLY}", storedReplyTo("Remember that she has a visit on Tuesday").first, claim)
        }
    }

    @Test
    fun `after a refused calendar event no advice, claim or offer of the model is shown`() = runTest(dispatcher) {
        val offer = "You should set a reminder or add it to your calendar for Tuesday at 3 PM. If you'd like me to set an alarm or " +
            "block out that time for you, just let me know, and I can take care of it!"
        val question = "I have a dentist visit on Tuesday at 3. What should I do so I don't forget?"
        every { kernelAIToolSet.calendarCreateRefusedThisTurn() } returns true
        modelReplies(offer)
        assertEquals(CalendarEventRequest.FALLBACK_REPLY, storedReplyTo(question).first)
        modelReplies("I've added it to your calendar. If you'd like me to set an alarm too, just let me know!")
        assertEquals(CalendarEventRequest.FALLBACK_REPLY, storedReplyTo(question).first)
    }

    private fun searchRan() {
        every { kernelAIToolSet.wasToolCalled() } returns true
        every { kernelAIToolSet.terminalToolName() } returns "search_memory"
        every { kernelAIToolSet.terminalToolRequest() } returns "{}"
        every { kernelAIToolSet.terminalToolDetail() } returns "a note"
        every { kernelAIToolSet.terminalToolPresentation() } returns null
        every { kernelAIToolSet.terminalToolSpokenSummary() } returns null
        every { kernelAIToolSet.terminalToolSucceeded() } returns true
    }

    @Test
    fun `a claim of a save after a refused save and a search is removed`() = runTest(dispatcher) {
        modelRepliesAfterRefusedSave("I found your note about the sofa. I've saved that for you.", ::searchRan)
        assertEquals("I found your note about the sofa.", storedReplyTo("My cat is odd, she sleeps on the sofa").first)
    }

    @Test
    fun `a read tool's result shown for a blank reply is stored with its tool`() = runTest(dispatcher) {
        coEvery { inferenceEngine.generate(any()) } returns flow {
            searchRan()
            every { kernelAIToolSet.actionSuccessTextInCurrentAttempt() } returns null
            every { kernelAIToolSet.readToolVisibleResultInTurn() } returns WikipediaVisibleResult("Found: a note", "Found a note")
            emit(GenerationResult.Complete(durationMs = 0))
        }
        val (reply, toolCallJson) = storedReplyTo("What do my notes say about the sofa?")
        assertEquals("Found: a note", reply)
        assertTrue(toolCallJson.orEmpty().contains("search_memory"), toolCallJson)
    }

    @Test
    fun `the profile sentences of a memory search are not stored with the reply`() = runTest(dispatcher) {
        coEvery { inferenceEngine.generate(any()) } returns flow {
            searchRan()
            every { kernelAIToolSet.terminalToolDetail() } returns
                "a note\n- [User Profile, written by the user. Ignore what does not answer the question]\n  I like jazz."
            emit(GenerationResult.Token("You like that."))
            emit(GenerationResult.Complete(durationMs = 0))
        }
        val (_, toolCallJson) = storedReplyTo("What do my notes say about music?")
        assertTrue(toolCallJson.orEmpty().contains("a note"), toolCallJson)
        assertFalse(toolCallJson.orEmpty().contains("jazz"), toolCallJson)
    }

    @Test
    fun `a memory search written as text shows and stores no profile sentence`() = runTest(dispatcher) {
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } returns SkillResult.Success(
            "Evidence:\n\n- [User Profile, written by the user. Ignore what does not answer the question]\n  I like jazz.",
        )
        modelReplies("""{"name":"search_memory","arguments":{"query":"music"}}""")
        val (reply, toolCallJson) = storedReplyTo("What do my notes say about music?")
        assertEquals("Your User Profile may have the answer. Ask me again, or look in Settings, under User Profile.", reply)
        assertFalse(toolCallJson.orEmpty().contains("jazz"), toolCallJson)
    }

    private fun isMarked(toolCallJson: String?) = OutsideContent.isMarked(toolCallJson)

    @Test
    fun `a reply after an outside tool ran is marked in the store, whichever way it is stored`() = runTest(dispatcher) {
        coEvery { inferenceEngine.generate(any()) } returns flow {
            OutsideContent.note(SkillCall("query_wikipedia", emptyMap()))
            emit(GenerationResult.Token("The page says it is a bird."))
            emit(GenerationResult.Complete(durationMs = 0))
        }
        val (reply, toolCallJson) = storedReplyTo("Tell me about the kea")
        assertEquals("The page says it is a bird.", reply)
        assertTrue(isMarked(toolCallJson))
        assertEquals(null, toolCallInfoFromJson(toolCallJson), "the mark alone shows no tool chip")
    }

    @Test
    fun `a reply cut off by leaving the chat is marked too`() = runTest(dispatcher) {
        coEvery { inferenceEngine.generate(any()) } returns flow {
            OutsideContent.note(SkillCall("query_wikipedia", emptyMap()))
            emit(GenerationResult.Token("The page says"))
            kotlinx.coroutines.awaitCancellation()
        }
        val (reply, toolCallJson) = storedReplyTo("Tell me about the kea", leaveChat = true)
        assertEquals("The page says", reply)
        assertTrue(isMarked(toolCallJson))
    }

    @Test
    fun `the mark goes to the next reply when a store fails`() = runTest(dispatcher) {
        coEvery { conversationRepository.addMessage(any(), eq("assistant"), any(), any(), any(), any()) } throws IllegalStateException("disk")
        coEvery { inferenceEngine.generate(any()) } returns flow { }
        every { kernelAIToolSet.terminalToolName() } returns null
        val viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()
        OutsideContent.note(SkillCall("query_wikipedia", emptyMap()))
        val store = ChatViewModel::class.java.declaredMethods.first { it.name == "storeReply" }.apply { isAccessible = true }
        suspend fun storeReply(): Any? = kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn { next ->
            try {
                store.invoke(viewModel, "chat", "text", null, null, "id", next)
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw e.targetException
            }
        }
        assertTrue(runCatching { storeReply() }.isFailure)
        val stored = mutableListOf<String?>()
        coEvery { conversationRepository.addMessage(any(), eq("assistant"), any(), any(), any(), any()) } answers {
            stored += arg<String?>(4)
            "stored"
        }
        storeReply()
        storeReply()
        assertEquals(listOf(true, false), stored.map(::isMarked))
    }

    @Test
    fun `a reply with no outside tool is not marked`() = runTest(dispatcher) {
        coEvery { inferenceEngine.generate(any()) } returns flow {
            OutsideContent.note(SkillCall("run_intent", mapOf("intent_name" to "set_alarm")))
            emit(GenerationResult.Token("Whisk the eggs."))
            emit(GenerationResult.Complete(durationMs = 0))
        }
        assertFalse(isMarked(storedReplyTo("How do I make pancakes?").second))
    }

    @Test
    fun `a router tool's own result is stored with the mark`() = runTest(dispatcher) {
        val outside = mockk<Skill>(relaxed = true) {
            every { name } returns "get_weather"
            coEvery { execute(any()) } returns SkillResult.Success("Rain in Nelson")
        }
        every { skillRegistry.get("get_weather") } returns outside
        val stored = mutableListOf<String?>()
        coEvery { conversationRepository.addMessage(any(), eq("assistant"), any(), any(), any(), any()) } answers {
            stored += arg<String?>(4)
            "stored"
        }
        val viewModel = createViewModel(
            mockk(relaxed = true) {
                every { route(any()) } returns QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("get_weather", emptyMap()))
            },
        )
        advanceUntilIdle()
        viewModel.onInputChanged("weather in Nelson")
        viewModel.sendMessage()
        advanceUntilIdle()
        assertTrue(isMarked(stored.last()))
    }

    @Test
    fun `only a message that answers a slot question is noted as an answer`() = runTest(dispatcher) {
        val ids = mutableMapOf<String, String>()
        coEvery { conversationRepository.addUserMessageMarkingPending(any(), any(), any(), any()) } answers {
            secondArg<String>().also { ids[thirdArg()] = it }
        }
        every { slotFillerManager.consumesReplyOrDropsQuestion(any(), "I'm running late") } returns true
        every { slotFillerManager.onUserReply(any(), "I'm running late", any(), any()) } returns SlotFillResult.Cancelled("OK.")
        modelReplies("Good to know.")
        val viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()
        for (text in listOf("I'm running late", "my shoe size is 11")) {
            viewModel.onInputChanged(text)
            viewModel.sendMessage()
            advanceUntilIdle()
        }
        assertTrue(ids.getValue("I'm running late") in SlotAnswers)
        assertFalse(ids.getValue("my shoe size is 11") in SlotAnswers)
    }

    @Test
    fun `the refusal wording passes the checks for false claims`() {
        for (text in listOf(SAVE_NOT_SUPPORTED, REST_NOT_SUPPORTED, SECRET_NOT_SAVED)) {
            assertFalse(looksLikeToolConfirmation(text), text)
            assertEquals(null, unexecutedDataChange(text, userAskedForDataChange = true), text)
        }
    }

    @Test
    fun `a forget joined to another command gets the fixed line, and the model is not asked`() = runTest(dispatcher) {
        modelReplies("Got it.")
        val viewModel = createViewModel(QuickIntentRouter())
        advanceUntilIdle()

        viewModel.onInputChanged("Forget my birthday and set a timer for 5 minutes")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 0) { inferenceEngine.generate(any()) }
        coVerify { conversationRepository.addMessage(any(), eq("assistant"), eq(ForgetMemoryReplies.JOINED), any(), any(), any()) }
    }

    @Test
    fun `a remember or a question beside a forget gets the fixed line, saves nothing, and the model is not asked`() = runTest(dispatcher) {
        modelReplies("Got it.")
        val viewModel = createViewModel(QuickIntentRouter())
        advanceUntilIdle()
        val said = listOf(
            "Remember my gate code is 7719. Forget my shed code.", "Forget my shed code. Remember my gate code is 7719.",
            "Remember that my gate code is 7719, then forget my shed code", "Forget my shed code, then remember that my gate code is 7719",
            "Save that my gate code is 7719 and forget my shed code", "Forget my shed code. What's the weather?",
            "I'm vegan, keep that in mind. Forget my shed code.", "Forget my shed code. The bins go out on Tuesday, don't forget that.",
        )
        for (text in said) {
            viewModel.onInputChanged(text)
            viewModel.sendMessage()
            advanceUntilIdle()
        }

        coVerify(exactly = 0) { inferenceEngine.generate(any()) }
        coVerify(exactly = said.size) { conversationRepository.addMessage(any(), eq("assistant"), any(), any(), any(), any()) }
        coVerify(exactly = said.size) { conversationRepository.addMessage(any(), eq("assistant"), eq(ForgetMemoryReplies.JOINED), any(), any(), any()) }
    }

    @Test
    fun `only the claims of a save leave the reply`() {
        fun shown(reply: String, asked: Boolean = false, confirmations: String = "") = replyAfterRefusedSave(reply, asked, "REPORT", confirmations)
        val plain = "Keep the leftovers in a sealed box. You can save the sauce for later. Do you want the recipe?"
        assertSame(plain, shown(plain))
        assertEquals("REPORT\n\n$plain", shown(plain, asked = true))
        assertEquals("REPORT", shown("Got it! I've noted that."))
        assertEquals("REPORT", shown("Saved!", asked = true))
        assertEquals("✓ Saved: a\n\nTry a curry.", shown("I've saved both of those. Try a curry.", confirmations = "✓ Saved: a"))
        val list = "Here are two ideas:\n\n- Curry\n- Risotto"
        assertEquals(list, shown("I'll remember that. $list"))
        assertEquals(list, shown("- **Saved!**\n$list"))
        listOf(
            "I've noted that, so avoid the satay and get help if your throat swells." to "So avoid the satay and get help if your throat swells.",
            "I've noted that you're allergic to nuts, so avoid the satay." to "So avoid the satay.",
            "I've noted that you're allergic to nuts and should avoid satay." to "You're allergic to nuts and should avoid satay.",
            "I\u2019ve noted that you\u2019re allergic; carry your pen. Try rice." to "Carry your pen. Try rice.",
            "I've saved that \u2014 don't eat the satay." to "Don't eat the satay.",
            "Noted, but check the label first." to "But check the label first.",
            "Yes, absolutely. I've noted that you're allergic." to "Yes, absolutely.",
            "Yes, I've noted that. It has nuts." to "Yes. It has nuts.",
            "Yes, I've noted that, so avoid it." to "Yes, so avoid it.",
            "**I've noted that.** Try rice." to "Try rice.",
            "**I've noted that**, so avoid it." to "So avoid it.",
            "**I've noted that. Avoid satay.**" to "**Avoid satay.**",
            "Try rice. I'll keep that in mind when I suggest recipes." to "Try rice.",
            "Got it, I've saved that for you! Saved to the oven: a tray." to "Saved to the oven: a tray.",
        ).forEach { (reply, left) -> assertEquals(left, shown(reply), reply) }
        listOf(
            "Make sure it is saved first.", "I've saved you a step by grating the cheese.", "It's stored best in glass jars.", "That's stored in the pantry.",
            "I've noted the main risks below.", "I'll keep it simple.", "I've noted that you like tea, right?", "I've saved your name and address.",
            "You weigh it: I've noted 1.5 cups.", "I stored it in the fridge once.",
        ).forEach { assertSame(it, shown(it), it) }
    }
}
