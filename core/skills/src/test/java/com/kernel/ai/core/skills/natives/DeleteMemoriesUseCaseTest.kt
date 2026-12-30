package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.repository.ForgetMemorySource
import com.kernel.ai.core.memory.repository.ForgetMessageSource
import com.kernel.ai.core.memory.repository.ForgetState
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.MemoryStatus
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
    fun `the fact must be the plain point of the sentence`() {
        listOf(
            // A distance, a direction, or the place as part of another name.
            "User lives in Whanganui" to "I live an hour from Whanganui and my gate code is 5520",
            "User lives in Whanganui" to "I live just north of Whanganui",
            "User lives in Whanganui" to "I live near Whanganui, by the river",
            "User lives in Whanganui" to "I live on Whanganui Road, number 12",
            "User lives in Whanganui" to "I live in the Whanganui Street flats",
            "User lives in Whanganui" to "I live opposite Whanganui High School",
            "User lives in Whanganui" to "I lived in Whanganui as a student",
            "User lives in Whanganui" to "I live with a guy from Whanganui",
            "User lives in Whanganui" to "Do I live in Whanganui or not?",
            "User lives in Whanganui" to "I live in Whanganui if the job comes through",
            "User works in Karori" to "I work two streets from Karori Mall",
            "User works in Karori" to "I work for the Karori Bakery",
            "User works in Karori" to "I work on a Karori bus",
            // To do something, not the thing.
            "User likes soup" to "I like to have soup on hand for when Dad visits on Mondays",
            "User likes soup" to "I like making soup for the neighbours",
            "User likes soup" to "I like soup spoons with a flat edge",
            "User likes soup" to "I have soup in the freezer",
            "User likes soup" to "My favourite soup is tomato",
            "User has a kayak" to "I have to pick up a kayak on Friday",
            "User has a kayak" to "I have a kayak lesson at 3",
            "User has a kayak" to "I have a friend with a kayak",
            "User wants a kayak" to "My kayak is in the shed",
            "User is a beekeeper" to "I have a beekeeper coming at 9",
            "User has asthma" to "My asthma nurse is on 555 0100",
            // Who does what to whom.
            "Tama owes Nick money" to "I owe Tama money",
            "Nick's boss's wife is Ana" to "My wife's boss is Ana",
            "User's dog is called Biscuit" to "My neighbour's dog is called Biscuit",
        ).filter { (memory, said) -> takenByOld(memory, said).isNotEmpty() }.let { assertEquals(emptyList<Any>(), it, "wrong") }
    }

    @Test
    fun `a plain statement still goes, also in Jandal's words`() {
        listOf(
            "User lives in Whanganui" to "I live in Whanganui",
            "User lives in Whanganui" to "I still live in Whanganui with my sister",
            "User lives in Whanganui" to "We live in Whanganui, near the river",
            "User likes soup" to "I really like soup",
            "User works in Karori" to "I work in Karori as a nurse",
            "User has a kayak" to "I've got a kayak",
            "Nick is allergic to peanuts" to "I have a severe peanut allergy",
            "User's dog is called Biscuit" to "I have a dog called Biscuit",
            "Nick's boss's wife is Ana" to "My boss's wife is Ana",
        ).filter { (memory, said) -> takenByOld(memory, said).isEmpty() }.let { assertEquals(emptyList<Any>(), it, "missed") }

        val replies = listOf(
            jandal("r1", "Since you live in Whanganui, take the river road."),
            jandal("r2", "You live an hour from Whanganui, so leave early."),
            jandal("r3", "Your best bet is Whanganui Hospital."),
        )
        assertEquals(setOf("r1"), marked(core("User lives in Whanganui"), stored = replies))
    }

    @Test
    fun `an everyday ending does not hide a plain statement`() {
        listOf(
            "User lives in Whanganui" to "I live in Whanganui since March",
            "User lives in Whanganui" to "I live in Whanganui these days",
            "User lives in Whanganui" to "I live in Whanganui and my rent is due",
            "User lives in Whanganui" to "I live in Whanganui because my mum is there",
            "User works in Karori" to "I work in Karori on Tuesdays",
            "User works in Karori" to "I work in Karori full time",
            "User works at a bakery" to "I work at a bakery in Timaru",
            "User likes soup" to "I like soup more than salad",
            "User likes soup" to "I like soup a lot",
            "User likes soup" to "I like soup when it's cold out",
            "User has a kayak" to "I have a kayak in the garage",
            "User has a kayak" to "I have a kayak called Bluey",
            "User has asthma" to "I have asthma so I carry an inhaler",
            "User takes magnesium" to "I take magnesium for my knees",
            "User takes magnesium" to "I take magnesium every night",
            "User works in Karori" to "I work in Karori near the school",
            "User is learning Spanish" to "I'm learning Spanish on an app",
            "User has a labrador" to "I have a labrador who sheds everywhere",
            "User is coeliac" to "I'm coeliac so no bread please",
            "Nick is allergic to penicillin" to "I'm allergic to penicillin but fine with other tablets",
        ).filter { (memory, said) -> takenByOld(memory, said).isEmpty() }.let { assertEquals(emptyList<Any>(), it, "missed") }

        listOf(
            "User lives in Whanganui" to "I live in Whanganui until March",
            "User lives in Whanganui" to "I live in Whanganui but not any more",
            "User lives in Whanganui" to "I used to live in Whanganui and loved it",
            "User works in Karori" to "I work in Karori on Tuesday",
            "User likes soup" to "I like soup to be hot",
            "User likes soup" to "I like soup in theory",
            "User has a kayak" to "I have a kayak for sale",
            "User has a kayak" to "I have a kayak for my brother",
            "User has a kayak" to "I have a kayak that I borrowed",
            "User has a kayak" to "I have a kayak at 3",
            "User has a kayak" to "I have a kayak in for a repair",
            "User has a labrador" to "I have a labrador at the vet for a neighbour",
            "User has asthma" to "I have asthma in my notes but that was a mistake",
            "User has diabetes" to "I have diabetes in the family",
            "User takes magnesium" to "I take magnesium to mum on Fridays",
            "User is vegan" to "I'm vegan for January",
        ).filter { (memory, said) -> takenByOld(memory, said).isNotEmpty() }.let { assertEquals(emptyList<Any>(), it, "wrong") }
    }

    @Test
    fun `a summary takes no message that only shares a word with it`() {
        val stored = listOf(
            user("m1", "My garden gate code is 5520"),
            user("m2", "Biscuit has the vet on Tuesday at 4"),
            user("m3", "I live an hour from Whanganui and my gate code is 5520"),
        )
        val links = arrayOf("m1", "m2", "m3")
        listOf("The user is interested in gardening.", "The user has a dog named Biscuit.", "The user lives in Whanganui.").forEach {
            assertEquals(emptySet<String>(), marked(summary(it, *links), stored = stored), it)
        }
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

    init {
        every { repository.observeEpisodicMemories() } returns flowOf(emptyList())
    }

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
    fun `clearing takes the archived memories too`() = runBlocking {
        every { repository.observeEpisodicMemories() } returns flowOf(
            listOf("used" to MemoryStatus.ACTIVE, "old" to MemoryStatus.ARCHIVED).map { (id, status) ->
                EpisodicMemoryEntity(id = id, conversationId = "chat", content = id, createdAt = 0L, status = status)
            },
        )
        useCase.deleteAllEpisodic()
        coVerify(exactly = 1) { repository.forgetMemoriesAndMessages(emptyList(), listOf("used", "old"), emptyList()) }
    }

    @Test
    fun `a summary stored since the question goes too when it says the same, and nothing else does`() = runBlocking {
        fun row(id: String, text: String, at: Long) = EpisodicMemoryEntity(id = id, conversationId = "chat", content = text, createdAt = at)
        val later = System.currentTimeMillis() + 60_000
        every { repository.observeEpisodicMemories() } returns flowOf(
            listOf(
                row("new", "The user lives in Karori.", later), row("other", "The user is learning the cello.", later),
                row("near", "The user lives near Karori.", later), row("old", "The user lives in Karori.", 0L),
            ),
        )
        coEvery { repository.memoriesToForget(listOf("a"), any()) } returns listOf(core("Nick lives in Karori", id = "a"))

        useCase.asked()
        useCase.delete(coreIds = listOf("a"))

        coVerify(exactly = 1) { repository.forgetMemoriesAndMessages(listOf("a"), listOf("new"), emptyList()) }
    }

    @Test
    fun `the question stops a summary that is being written`() {
        useCase.asked()
        verify(exactly = 1) { repository.forgetAsked() }
    }
}
