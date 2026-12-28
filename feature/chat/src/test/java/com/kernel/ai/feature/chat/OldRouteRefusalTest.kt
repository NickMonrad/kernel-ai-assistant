package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.feature.chat.model.ChatUiState
import io.mockk.coEvery
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #3183: a refused call where the whole turn is with the model, not beside a command that ran. The app's line comes first, claims go and
 * advice stays. To write the expected lines again after a wanted change: `OLD_ROUTE_OUT=<file>`, then read every line of it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OldRouteRefusalTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val ran = mutableListOf<String?>()
    private val prompts = mutableListOf<String>()
    private val shown = mutableListOf<String>()
    private val spoken = mutableListOf<String>()
    private var voiceInput = MutableSharedFlow<VoiceInputEvent>(extraBufferCapacity = 8)

    private val recorder = object : Skill {
        override val name = "run_intent"
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Success("The torch is off.").also { ran += call.arguments["intent_name"] }
    }

    @BeforeEach
    override fun setUp() {
        super.setUp()
        LockedActionGate.install(locked = { false }, optIn = { false })
        // The fixture stubs the gate away for its mock. Here the real one runs.
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(any(), any()) } coAnswers { callOriginal() }
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } coAnswers { realExecutor.execute(firstArg(), secondArg(), thirdArg(), arg(3)) }
        every { skillRegistry.get(any()) } answers { recorder.takeIf { firstArg<String>() == "run_intent" } }
        coEvery { userProfileRepository.getName() } returns "Kiri"
        coEvery { conversationRepository.addMessage(any(), "assistant", capture(shown), any(), any(), any()) } returns "assistant-msg"
        // Each speech is one session, opened with its whole text.
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            spoken += firstArg<VoiceSpeakRequest>().text
            VoiceOutputResult.Spoken
        }
        coEvery { voiceOutputController.openStreamingSession(any()) } coAnswers {
            spoken += firstArg<VoiceSpeakRequest>().text
            voiceStreamingSession
        }
        coEvery { voiceStreamingSession.append(any(), any()) } returns VoiceOutputResult.Spoken
    }

    @AfterEach
    override fun tearDown() {
        super.tearDown()
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.cancelPending()
    }

    private fun TestScope.say(text: String): ChatViewModel {
        spokenResponsesEnabled.value = true
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        every { voiceInputController.events } returns voiceInput
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        val vm = createViewModel(realRouter)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()
        vm.startVoiceInput()
        advanceUntilIdle()
        voiceInput.tryEmit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, text, captureSessionId = 1L))
        advanceUntilIdle()
        return vm
    }

    private fun turn(before: String, after: String, textForm: Boolean) {
        val call = """{"name":"run_intent","arguments":{"intent_name":"send_sms","contact":"Mum","message":"come"}}"""
        every { inferenceEngine.generate(capture(prompts)) } answers {
            val isRetry = prompts.size > 1
            flow {
                if (isRetry) {
                    emit(GenerationResult.Token("A second answer."))
                } else {
                    if (before.isNotEmpty()) emit(GenerationResult.Token(before))
                    if (textForm) emit(GenerationResult.Token(call)) else kernelAIToolSet.runIntent("send_sms", """{"contact":"Mum","message":"come"}""")
                    if (after.isNotEmpty()) emit(GenerationResult.Token(after))
                }
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
    }

    @Test
    fun `30 turns keep the advice and lose the claims`() = runTest(dispatcher) {
        val replies = listOf(
            "", "Lie him down and keep him warm.", "Calling 111 now.", "I've texted Mum.", "An ambulance has been called. Stay with him.",
            "Message sent.", "Is he breathing?", "Done!", "Press on the wound. I've called 111.", "Wait until help is on its way.",
        )
        val lines = replies.flatMap { reply ->
            listOf("before", "after", "text").map { place ->
                listOf(prompts, shown, spoken, ran).forEach { it.clear() }
                voiceInput = MutableSharedFlow(extraBufferCapacity = 8) // Not heard by the chats of earlier turns.
                turn(before = if (place == "after") "" else "$reply ", after = if (place == "after") reply else "", textForm = place == "text")
                val vm = say("Turn off the torch. I think he had a stroke")
                val last = (vm.uiState.value as ChatUiState.Ready).messages.last()
                "$place | $reply | seen=${last.content} | chip=${last.toolCall?.isSuccess} | stored=$shown | spoken=$spoken | ran=$ran | passes=${prompts.size}"
                    .replace("\n", "\\n")
            }
        }
        assertEquals(30, lines.size)
        System.getenv("OLD_ROUTE_OUT")?.let { java.io.File(it).writeText(lines.joinToString("\n", postfix = "\n")) }
        val expected = checkNotNull(javaClass.getResource("/old-route-refusals-3183.txt")).readText().trimEnd().lines()
        assertEquals(expected, lines)
    }
}
