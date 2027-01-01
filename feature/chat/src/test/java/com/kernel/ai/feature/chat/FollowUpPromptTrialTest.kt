package com.kernel.ai.feature.chat

import android.content.Context
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.memory.profile.UserProfileYaml
import com.kernel.ai.core.memory.repository.MemorySearchResult
import com.kernel.ai.core.skills.QuickIntentRouter
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** #3401 (spike): the prompts of "What's the capital of France?" and "How many people live there?". Made-up profile. */
@OptIn(ExperimentalCoroutinesApi::class)
class FollowUpPromptTrialTest : ChatViewModelTestFixture() {

    private class Sent(val system: String, val turns: List<String>) {
        fun print() = "=== SYSTEM (${system.length} chars)\n$system\n" +
            turns.withIndex().joinToString("\n") { (i, t) -> "=== TURN ${i + 1} (${t.length} chars)\n$t" }
    }

    @BeforeEach
    fun setUpChat() {
        FollowUpPromptTrial.choose("off")
        val persona = JandalPersona(mockk<Context>(relaxed = true))
        every { jandalPersona.currentPersonaMode } returns PersonaMode.HALF
        every { jandalPersona.buildGreetingInstruction(any(), any(), any()) } answers {
            persona.buildGreetingInstruction(firstArg(), secondArg(), thirdArg())
        }
        every { jandalPersona.buildSessionVocab(any()) } returns ""
        every { jandalPersona.nzTruths } returns emptyList()
        every { skillRegistry.buildNativeDeclarations() } returns "run_intent, query_wikipedia"
        every { kernelAIToolSet.terminalToolName() } returns null
        coEvery { modelSettingsRepository.getMaxUserProfileChars(any()) } returns 1500
        // The blocks that the phone logged for these two questions.
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any(), any()) } answers {
            if ("live there" in firstArg<String>()) block(FOUND.filter(arg<((MemorySearchResult) -> Boolean)?>(5) ?: { true })) else ""
        }
        var ids = 0
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers { "m${ids++}" }
    }

    @AfterEach
    fun switchOff() {
        FollowUpPromptTrial.choose("off")
    }

    private fun chat(
        profile: Boolean,
        changes: String = "off",
        questions: List<String> = listOf("What's the capital of France?", "How many people live there?"),
        replies: List<String> = listOf("Kia ora. The capital of France is Paris.", "Done."),
    ): Sent {
        val systems = mutableListOf<String>()
        val prompts = mutableListOf<String>()
        assertTrue(FollowUpPromptTrial.choose(changes))
        coEvery { userProfileRepository.getName() } returns if (profile) "Barnaby" else null
        coEvery { userProfileRepository.get() } returns if (profile) "My name is Barnaby. I like gardening." else ""
        coEvery { userProfileRepository.getStructured() } returns
            if (profile) UserProfileYaml(name = "Barnaby", rules = listOf("I like gardening")) else null
        coEvery { inferenceEngine.updateSystemPrompt(capture(systems)) } returns Unit
        every { inferenceEngine.generate(capture(prompts)) } answers {
            flowOf(GenerationResult.Token(replies[(prompts.size - 1).coerceAtMost(replies.lastIndex)]), GenerationResult.Complete(durationMs = 0))
        }
        runTest(dispatcher) {
            val viewModel = createViewModel()
            viewModel.uiState.launchIn(backgroundScope)
            advanceUntilIdle()
            for (question in questions) {
                viewModel.onInputChanged(question)
                viewModel.sendMessage()
                advanceUntilIdle()
            }
        }
        assertEquals(questions.size, prompts.size, prompts.joinToString("\n---\n"))
        return Sent(systems.last().replace(Regex("""\[Current date and time]\n.*"""), "[Current date and time]\nDATE"), prompts.toList())
    }

    @Test
    fun `prints every prompt to the build folder`() {
        val out = File("build/followup-3401").apply { mkdirs() }
        File(out, "profile.txt").writeText(chat(profile = true).print())
        File(out, "empty-profile.txt").writeText(chat(profile = false).print())
        File(out, "lean.txt").writeText(chat(profile = true, changes = "lean").print())
    }

    @Test
    fun `lean leaves out the facts that do not fit, and changes nothing else`() {
        val off = chat(profile = true)
        val on = chat(profile = true, changes = "lean")
        assertEquals(off.system, on.system)
        assertEquals(off.turns[0], on.turns[0])
        assertTrue("Moe lives in Napier" in off.turns[1], off.turns[1])
        assertEquals(off.turns[1].substringAfter("[End of NZ cultural context]\n\n"), on.turns[1])
    }

    @Test
    fun `lean keeps the fact about the person who was just named`() {
        val questions = listOf("Who is Moe?", "Where does she live there?")
        val turn = chat(true, "lean", questions, listOf("Moe is your cousin.", "Done.")).turns[1]
        assertTrue("Moe lives in Napier" in turn, turn)
        assertFalse("COVID-19" in turn, turn)
    }

    @Test
    fun `lean changes nothing for a first question and for one that does not point back`() {
        val first = listOf("How many people live there?")
        assertEquals(chat(true, questions = first).turns, chat(true, "lean", first).turns)
        val named = listOf("What's the capital of France?", "Name three birds that live there")
        assertEquals(chat(true, questions = named).turns, chat(true, "lean", named).turns)
        assertTrue("Moe lives in Napier" in chat(true, "lean", named).turns[1])
    }

    @Test
    fun `the profile changes two things only, its own block and the name line`() {
        val filled = chat(profile = true)
        val empty = chat(profile = false)
        assertEquals(empty.system, filled.system.replace("\n\n[User Profile]\nname: Barnaby\nrules:\n  - I like gardening", ""))
        val name = NAME_USE_LINE
        assertEquals(empty.turns, filled.turns.map { it.replace(name, "Do not address the user by name.") })
        assertTrue(filled.turns.all { name in it })
    }

    @Test
    fun `off, the second turn has no exchange and ends with the greeting rule and the question`() {
        val turn = chat(profile = true).turns[1]
        assertTrue(turn.startsWith(block(FOUND)), turn)
        assertFalse("[Context: previous exchange]" in turn, turn)
        assertTrue(turn.endsWith("${NAME_USE_LINE}]\n\nHow many people live there?"), turn)
    }

    @Test
    fun `profile changes only the heading`() {
        val off = chat(profile = true)
        val on = chat(profile = true, changes = "profile")
        assertEquals(off.system.replace("[User Profile]", FollowUpPromptTrial.LABELLED_PROFILE_HEADING), on.system)
        assertEquals(off.turns, on.turns)
        assertEquals(chat(profile = false).system, chat(profile = false, changes = "profile").system)
    }

    @Test
    fun `the switch takes exact names, combines them and refuses others`() {
        assertEquals("off", FollowUpPromptTrial.label())
        assertTrue(FollowUpPromptTrial.choose("profile, lean"))
        assertEquals("profile+lean", FollowUpPromptTrial.label())
        assertFalse(FollowUpPromptTrial.choose("exchange"))
        assertEquals("profile+lean", FollowUpPromptTrial.label())
        assertTrue(FollowUpPromptTrial.choose(""))
        assertEquals("off", FollowUpPromptTrial.label())
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "How many people live there?", "how many people live there", "When was she born?", "How old is he?", "What's it like there in winter?",
            "And how tall is it?", "Where did they come from?", "Is it far from here?", "Who was her husband?", "what language do they speak there",
        ],
    )
    fun `points back`(text: String) = assertTrue(pointsBack(text))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "How many people live in Paris?", "How many planets are there?", "What's my name?", "Where do I live?", "There are two eggs left",
            "Hi there", "And for a soft one?", "Tell me a joke", "What is there to do in Napier?", "Who wrote Pride and Prejudice?",
        ],
    )
    fun `does not point back`(text: String) = assertFalse(pointsBack(text))

    /**
     * The blank replies of #3401. The logs hold no text, only the length of each piece (15, 12, 13, 12), and this call has
     * exactly those. It is seen as a leaked call, but no parser reads it: both want the `<|tool_call>call:` start or JSON.
     */
    @Test
    fun `a native call without its start tag is seen as a leak and cannot be read`() {
        val pieces = listOf("query_wikipedia", "{query:<|\"|>", "population of", " Paris<|\"|>}")
        assertEquals(listOf(15, 12, 13, 12), pieces.map { it.length })
        val call = pieces.joinToString("")
        assertTrue(looksLikeRawToolCall(call))
        assertNull(ToolCallExtractor.extractNativeToolCall(call))
        assertNull(ToolCallExtractor.extractToolCallJson(call))
    }

    /** The router's weather guess, seen in the logs, makes "How many people live in Paris?" a tool turn; "live there" is not one. */
    @Test
    fun `a best guess gives the tool rules, and the there question has none`() {
        assertFalse("[Tool Use]" in chat(profile = true).turns[1])
        assertFalse(looksLikeToolQuery("How many people live in Paris?"))
        assertFalse(looksLikeToolQuery("How many people live there?"))
        assertTrue(QuickIntentRouter().route("How many people live in Paris?") is QuickIntentRouter.RouteResult.FallThrough)
    }

    /** The block as RagRepository writes it. */
    private fun block(facts: List<MemorySearchResult>): String {
        if (facts.isEmpty()) return ""
        val sections = facts.map {
            if (it.source == "core") {
                "[Core Memories — permanent facts about the user]\n${it.content}\n[End of core memories]"
            } else {
                "[NZ Cultural Context — general New Zealand knowledge, not facts about the user]\n[NZ Context: ${it.term}] ${it.definition}\n" +
                    "[End of NZ cultural context]"
            }
        }
        return "The following context has been retrieved from memory. Use it to inform your response where relevant — do not repeat it verbatim.\n\n" +
            sections.joinToString("\n\n")
    }

    private companion object {
        const val NAME_USE_LINE = "Use the user's name occasionally for warmth, not as a prefix on every response."
        val FOUND = listOf(
            MemorySearchResult(id = "1", content = "Barnaby's cousin Moe lives in Napier", source = "core", score = 0.27f),
            MemorySearchResult(
                id = "2", content = "", source = "kiwi", score = 0.32f, term = "COVID-19 (The Team of 5 Million)",
                definition = "New Zealand's unique response to the pandemic, defined by early border closures, strict elimination lockdowns, and " +
                    "the rallying cry for the 'Team of 5 Million' to stay home. The era also included the polarising Managed Isolation and " +
                    "Quarantine (MIQ) system and the 2022 Parliament protests.",
            ),
        )
    }
}
