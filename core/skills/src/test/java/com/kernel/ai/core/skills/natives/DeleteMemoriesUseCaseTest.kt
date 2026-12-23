package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.repository.ForgetMemorySource
import com.kernel.ai.core.memory.repository.ForgetMessageSource
import com.kernel.ai.core.memory.repository.ForgetState
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3116: which chat messages go with a memory deleted on the Memory screen, and that they go by the "forget X" path. */
class DeleteMemoriesUseCaseTest {

    private val name = ForgetUserName("Nick")

    private fun user(id: String, text: String, chat: String = "chat") = ForgetMessageSource(id, chat, "user", text)
    private fun jandal(id: String, text: String, chat: String = "chat") = ForgetMessageSource(id, chat, "assistant", text)
    private fun core(text: String, vararg links: String, id: String = "core") =
        ForgetMemorySource(id, text, isCore = true, isUserFact = true, messageIds = links.toList())
    private fun summary(text: String, vararg links: String, id: String = "summary") =
        ForgetMemorySource(id, text, isCore = false, isUserFact = true, messageIds = links.toList())

    private fun marked(vararg memories: ForgetMemorySource, stored: List<ForgetMessageSource>) =
        DeleteMemoriesUseCase.messagesToForget(memories.toList(), stored, name)

    /** The ids of the [texts] by the user that an old memory without links takes. */
    private fun takenByOld(memory: String, vararg texts: String): List<String> {
        val stored = texts.map { user(it, it) }
        val taken = marked(core(memory), stored = stored)
        return texts.filter { it in taken }
    }

    @Test
    fun `a linked message goes even in other words, and so does the reply that states the fact`() {
        val stored = listOf(
            user("m1", "Remember that satay is off the menu for me"),
            jandal("m2", "Got it, you're allergic to peanuts."),
            user("m3", "What's the weather in Napier tomorrow?"),
            jandal("m4", "Napier will be sunny."),
        )
        assertEquals(setOf("m1", "m2"), marked(core("Nick is allergic to peanuts", "m1"), stored = stored))
    }

    @Test
    fun `a summary takes only the messages of its run that share its fact`() {
        val stored = listOf(
            user("m1", "I'm learning the cello and I practise most nights"),
            user("m2", "My sister lives in Oamaru"),
            user("m3", "Can you suggest a pasta recipe?"),
        )
        assertEquals(setOf("m1"), marked(summary("The user is learning the cello.", "m1", "m2", "m3"), stored = stored))
    }

    @Test
    fun `a summary that fits none of its messages marks nothing`() {
        val stored = listOf(user("m1", "Strings or woodwind, which is harder?"), user("m2", "My sister lives in Oamaru"))
        assertEquals(emptySet<String>(), marked(summary("The user has an interest in orchestral music.", "m1", "m2"), stored = stored))
    }

    @Test
    fun `an old memory without links takes the messages that state all of it`() {
        listOf(
            "Nick is allergic to peanuts" to "I'm allergic to peanuts",
            "Nick lives in Karori" to "I live in Karori and take the bus",
            "User's dog is called Biscuit" to "My dog is called Biscuit",
            "User is vegetarian" to "I'm vegetarian",
            "Nick's sister Mere lives in Oamaru" to "My sister Mere lives in Oamaru",
            "Nick has asthma" to "My asthma is bad today",
            "Nick works at a bakery in Timaru" to "I work at a bakery in Timaru, so I start early",
            "User's name is Nick" to "Hi, my name is Nick",
            "Nick doesn't eat pork" to "I don't eat pork",
        ).filter { (memory, said) -> takenByOld(memory, said).isEmpty() }.let { assertEquals(emptyList<Any>(), it, "missed") }
    }

    @Test
    fun `an old memory without links takes nothing that only looks like it`() {
        listOf(
            "Nick is allergic to peanuts" to "Is my brother allergic to peanuts?",
            "Nick is allergic to peanuts" to "I'm not allergic to peanuts",
            "Nick is allergic to peanuts" to "Add peanuts to the shopping list",
            "Nick is allergic to peanuts" to "What foods do people allergic to peanuts avoid?",
            "Nick lives in Karori" to "How long is the bus to Karori?",
            "Nick lives in Karori" to "I want to live in Karori",
            "Nick lives in Karori" to "I work in Karori",
            "User's dog is called Biscuit" to "Can my dog eat a biscuit?",
            "User is vegetarian" to "Find me a vegetarian lasagne recipe",
            "Nick's sister Mere lives in Oamaru" to "What's the weather in Oamaru?",
            "Nick has asthma" to "What is asthma?",
            "Nick has asthma" to "My brother has asthma",
            "Nick works at a bakery in Timaru" to "Is there a bakery in Timaru?",
            "Nick doesn't eat pork" to "Can I eat pork that is a bit pink?",
            "User's name is Nick" to "Nick, set a timer",
            "Nick enjoys hiking" to "Is hiking good for my back?",
            "User has a car" to "My car needs a wash",
            "Nick likes tea" to "Nick likes coffee",
        ).filter { (memory, said) -> takenByOld(memory, said).isNotEmpty() }.let { assertEquals(emptyList<Any>(), it, "wrong") }
    }

    @Test
    fun `a statement that does not name whom it is about is not matched`() {
        assertEquals(
            listOf("My brother Tane plays the cello"),
            takenByOld("Tane plays the cello, he lives in Karori", "My brother Tane plays the cello", "She lives in Karori"),
        )
    }

    @Test
    fun `a memory that is not the user's own fact takes no message`() {
        val truth = core("Jandals are worn in summer").copy(isUserFact = false)
        assertEquals(emptySet<String>(), marked(truth, stored = listOf(user("m1", "Jandals are worn in summer"))))
    }

    @Test
    fun `a bulk delete takes the messages of every memory and leaves the rest`() {
        val stored = listOf(
            user("m1", "I'm allergic to peanuts"),
            user("m2", "I live in Karori"),
            user("m3", "I'm learning the cello"),
        )
        assertEquals(
            setOf("m1", "m2"),
            marked(core("Nick is allergic to peanuts", "m1"), core("Nick lives in Karori", id = "core-2"), stored = stored),
        )
    }

    private val repository = mockk<MemoryRepository>(relaxed = true)
    private val profile = mockk<UserProfileRepository>(relaxed = true) { coEvery { getName() } returns "Nick" }
    private val useCase = DeleteMemoriesUseCase(repository, profile)

    @Test
    fun `the delete is one forget of the memories and their messages, and replies saved meanwhile count as missed`() = runBlocking {
        val idle = ForgetState.forgotSince(ForgetState.forgets())
        var whileReading = false
        coEvery { repository.memoriesToForget(listOf("a"), listOf("b")) } returns
            listOf(core("Nick is allergic to peanuts", "m1", id = "a"), summary("The user lives in Karori.", "m2", "m3", id = "b"))
        coEvery { repository.messagesForForgetMatching(null) } coAnswers {
            whileReading = ForgetState.forgotSince(ForgetState.forgets())
            listOf(user("m1", "I'm allergic to peanuts"), user("m2", "I live in Karori"), user("m3", "Tell me a joke"))
        }

        useCase.delete(coreIds = listOf("a"), episodicIds = listOf("b"))

        coVerify(exactly = 1) {
            repository.forgetMemoriesAndMessages(listOf("a"), listOf("b"), match { it.toSet() == setOf("m1", "m2") })
        }
        assertFalse(idle)
        assertTrue(whileReading)
    }

    @Test
    fun `a confirmed delete finishes when the screen is left`() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        coEvery { repository.messagesForForgetMatching(null) } coAnswers {
            reading.complete(Unit)
            goOn.await()
            emptyList()
        }
        val screen = launch { useCase.delete(coreIds = listOf("a")) }
        reading.await()
        screen.cancel()
        goOn.complete(Unit)
        screen.join()

        coVerify(exactly = 1) { repository.forgetMemoriesAndMessages(listOf("a"), emptyList(), emptyList()) }
    }

    @Test
    fun `clearing takes every episodic memory, and an empty delete does nothing`() = runBlocking {
        every { repository.observeEpisodicMemories() } returns flowOf(emptyList())
        useCase.deleteAllEpisodic()
        coVerify(exactly = 0) { repository.forgetMemoriesAndMessages(any(), any(), any()) }

        every { repository.observeEpisodicMemories() } returns flowOf(
            listOf("x", "y").map {
                EpisodicMemoryEntity(id = it, conversationId = "chat", content = it, createdAt = 0L)
            },
        )
        useCase.deleteAllEpisodic()
        coVerify(exactly = 1) { repository.forgetMemoriesAndMessages(emptyList(), listOf("x", "y"), emptyList()) }
    }

    @Test
    fun `the question stops a summary that is being written`() {
        useCase.asked()
        verify(exactly = 1) { repository.forgetAsked() }
    }
}
