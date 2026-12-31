package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.FramedTurnGate
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.natives.ForgetMemoryReplies
import com.kernel.ai.core.skills.natives.SAVE_NOT_CLEAR
import com.kernel.ai.core.skills.natives.SaveMemorySkill
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.feature.chat.model.ChatUiState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3157: "both" with another count of alarms asks, and only the chat's own question cancels all of them on a yes. */
class ChatViewModelCancelCountTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val quick = "You have 3 alarms on, so I haven't cancelled any. To cancel every alarm, say \"cancel all my alarms\"."
    private val question = "You have 3 alarms on. Do you want me to cancel all of them?"
    private val ran = mutableListOf<Map<String, String>>()
    private val shown = mutableListOf<String>()
    private var modelAnswer = "Sure."

    private val recorder = object : Skill {
        override val name = "run_intent"
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            ran += call.arguments
            return when {
                call.arguments["all"] == "true" -> SkillResult.Success("Cancelled 3 alarms.")
                call.arguments["count"] == "2" -> SkillResult.DirectReply(
                    quick,
                    cancelCountOffer = SkillResult.DirectReply.CancelCountOffer(question),
                )
                else -> SkillResult.Success("ok")
            }
        }
    }

    @BeforeEach
    override fun setUp() {
        super.setUp()
        LockedActionGate.install(locked = { false }, optIn = { false })
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(any(), any()) } coAnswers { callOriginal() }
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } coAnswers { realExecutor.execute(firstArg(), secondArg(), thirdArg(), arg(3)) }
        every { skillRegistry.get(any()) } answers { recorder.takeIf { firstArg<String>() == "run_intent" } }
        coEvery { userProfileRepository.getName() } returns "Kiri"
        coEvery { conversationRepository.addMessage(any(), "assistant", capture(shown), any(), any(), any()) } returns "assistant-msg"
        every { inferenceEngine.generate(any()) } answers {
            flow {
                emit(GenerationResult.Token(modelAnswer))
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
    }

    /** Sends [text] in [conversationId] and returns the view model. The model answers [modelAnswer] when it is asked. */
    private fun TestScope.send(text: String, conversationId: String = "conv-existing", vm: ChatViewModel? = null): ChatViewModel {
        val model = vm ?: createViewModel(conversationId = conversationId)
        advanceUntilIdle()
        model.onInputChanged(text)
        model.sendMessage()
        advanceUntilIdle()
        return model
    }

    private fun cancelledAll() = ran.any { it["all"] == "true" }

    @Test
    fun `both with three on asks, and a yes cancels all of them`() = runTest(dispatcher) {
        val vm = send("cancel both my alarms")
        assertTrue(shown.contains(question), shown.toString())
        assertFalse(shown.contains(quick))
        assertFalse(cancelledAll())
        send("yes", vm = vm)
        assertTrue(cancelledAll())
        assertTrue(shown.contains("Cancelled 3 alarms."), shown.toString())
    }

    @Test
    fun `all of them cancels all of them after the question`() = runTest(dispatcher) {
        val vm = send("cancel both my alarms")
        send("all of them", vm = vm)
        assertTrue(cancelledAll())
    }

    @Test
    fun `no cancels nothing and says so`() = runTest(dispatcher) {
        val vm = send("cancel both my alarms")
        send("no", vm = vm)
        assertFalse(cancelledAll())
        assertTrue(shown.contains("Okay, I haven't cancelled any alarms."), shown.toString())
    }

    @Test
    fun `another message in between drops the question, so a yes cancels nothing`() = runTest(dispatcher) {
        val vm = send("cancel both my alarms")
        send("what's the weather", vm = vm)
        send("yes", vm = vm)
        assertFalse(cancelledAll())
    }

    @Test
    fun `another chat cannot take the yes`() = runTest(dispatcher) {
        send("cancel both my alarms")
        send("yes", conversationId = "conv-other")
        assertFalse(cancelledAll())
    }

    @Test
    fun `the model writing the same question does not arm a yes`() = runTest(dispatcher) {
        modelAnswer = question
        val vm = send("tell me about my week")
        assertTrue(shown.contains(question), shown.toString())
        send("yes", vm = vm)
        assertFalse(cancelledAll())
    }

    @Test
    fun `a reply that is only a tool name is never shown`() = runTest(dispatcher) {
        modelAnswer = "cancel_alarm"
        send("tell me about my week")
        assertFalse(shown.contains("cancel_alarm"), shown.toString())
    }

    @Test
    fun `a snake case word that is no tool name is shown (#3157)`() = runTest(dispatcher) {
        modelAnswer = "user_name"
        send("put user name in snake case")
        assertTrue(shown.contains("user_name"), shown.toString())
    }
}
