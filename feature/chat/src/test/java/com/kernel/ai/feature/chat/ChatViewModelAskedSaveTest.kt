package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.skills.OutsideContent
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.natives.SAVE_NOT_CLEAR
import com.kernel.ai.core.skills.natives.SAVE_NOT_SUPPORTED
import com.kernel.ai.core.skills.natives.SaveMemorySkill
import com.kernel.ai.core.skills.natives.SavedMemoryCheck
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3135: the user asks to keep a fact and the model only says "Noted". The real save skill runs. All people are made up. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelAskedSaveTest : ChatViewModelTestFixture() {

    private val messageDao = mockk<MessageDao>()
    private val saved = mutableListOf<String>()
    private val stored = mutableListOf<String>()
    private var generations = 0

    private val router = mockk<QuickIntentRouter>(relaxed = true) {
        every { route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
    }

    @BeforeEach
    fun setUpSkill() {
        coEvery { userProfileRepository.getName() } returns "Nick"
        coEvery { userProfileRepository.get() } returns ""
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(emptyList())
        coEvery { memoryRepository.addCoreMemory(any(), any(), any()) } answers { saved += firstArg<String>(); "m" }
        coEvery { embeddingEngine.embedDocument(any()) } returns floatArrayOf(0.1f)
        coEvery { messageDao.modelFacingTextsWith(any(), any(), any()) } returns emptyList()
        every { skillRegistry.get("save_memory") } returns
            SaveMemorySkill(memoryRepository, embeddingEngine, userProfileRepository, mockk(relaxed = true), SavedMemoryCheck(messageDao, memoryRepository, userProfileRepository))
        every { kernelAIToolSet.terminalToolName() } returns null
        coEvery { conversationRepository.addMessage(any(), eq("assistant"), any(), any(), any(), any()) } answers { stored += thirdArg<String>(); "a" }
    }

    /** The turns of [chat] in the store, the last one sent now. The model answers [reply] and calls no tool; [during] can say it did. */
    private fun TestScope.replyTo(chat: String, reply: String = "Noted.", outside: Boolean = false, during: () -> Unit = {}): String {
        val turns = chat.split(" / ")
        val rows = turns.mapIndexed { i, turn ->
            val isJandal = turn.startsWith("Jandal: ")
            MessageEntity("$i", "conv-existing", if (isJandal) "assistant" else "user", turn.removePrefix("Jandal: "), null, i.toLong(), OutsideContent.marked(null).takeIf { isJandal && outside })
        }
        coEvery { messageDao.getByConversation(any()) } returns rows
        coEvery { messageDao.getModelFacingByConversation(any()) } returns rows
        coEvery { inferenceEngine.generate(any()) } returns flow {
            generations++
            during()
            if (reply.isNotEmpty()) emit(GenerationResult.Token(reply))
            emit(GenerationResult.Complete(durationMs = 0))
        }
        saved.clear()
        stored.clear()
        generations = 0
        val viewModel = createViewModel(router)
        advanceUntilIdle()
        viewModel.onInputChanged(turns.last())
        viewModel.sendMessage()
        // The save skill works on the IO dispatcher, which the test clock does not wait for.
        val end = System.currentTimeMillis() + 5_000
        do {
            advanceUntilIdle()
            if (stored.isEmpty()) Thread.sleep(2)
        } while (stored.isEmpty() && System.currentTimeMillis() < end)
        return stored.lastOrNull() ?: "nothing stored"
    }

    private val requests = listOf(
        // Allergies and food
        "What can I cook for Rosalind? / Jandal: How about a mushroom risotto or a Thai Green Curry? / she's allergic to nuts, keep that in mind" to "Rosalind is allergic to nuts",
        "What can I cook for Philippa? / Jandal: Roast chicken is a safe choice for Philippa. / she can't eat gluten, remember that" to "Philippa can't eat gluten",
        "Corin is coming for dinner on Friday / Jandal: Lovely! What will you cook? / he's vegan, don't forget that" to "Corin is vegan",
        "I'm baking a cake for my sister / Jandal: What flavour does your sister like? / she hates coconut, please remember that" to "Nick's sister hates coconut",
        "Any snack ideas for my dad? / Jandal: Hummus and carrot sticks. / he's got diabetes, keep that in mind please" to "Nick's dad has got diabetes",
        "my son is allergic to eggs, keep that in mind" to "Nick's son is allergic to eggs",
        "I don't eat meat, keep that in mind. What can I cook tonight?" to "Nick doesn't eat meat",
        "I'm lactose intolerant, so please bear that in mind" to "Nick is lactose intolerant",
        "Rosalind doesn't eat pork, make a note of that" to "Rosalind doesn't eat pork",
        "Please keep in mind that Corin can't have shellfish" to "Corin can't have shellfish",
        "Keep in mind my flatmate is vegetarian" to "Nick's flatmate is vegetarian",
        "What should I feed the kids? / Jandal: Pasta usually works. / my daughter hates tomatoes, remember that" to "Nick's daughter hates tomatoes",
        "Is there peanut in satay? / Jandal: Yes, usually. / I'm allergic to peanuts, don't forget" to "Nick is allergic to peanuts",
        // Preferences
        "I prefer short answers, keep that in mind" to "Nick prefers short answers",
        "I love window seats, remember that for next time" to "Nick loves window seats",
        "What's a good present for Philippa? / Jandal: Maybe a book or a plant. / she loves gardening, keep that in mind" to "Philippa loves gardening",
        "Gift ideas for my brother? / Jandal: A board game? / he likes jazz, note that down" to "Nick's brother likes jazz",
        "I hate early meetings, make a note" to "Nick hates early meetings",
        "my wife prefers tea over coffee. Keep that in mind." to "Nick's wife prefers tea over coffee",
        "I always take the train to work, keep that in mind" to "Nick always take the train to work",
        "I like my coffee black, can you remember that?" to "Nick likes Nick's coffee black",
        "What film should I watch with Corin? / Jandal: A comedy, perhaps. / he can't stand horror films, bear that in mind" to "Corin can't stand horror films",
        // Dates
        "The school fair is on 14 March, keep that in mind" to "The school fair is on 14 March",
        "My car service is due in May, don't forget that" to "Nick's car service is due in May",
        "Can you help me plan a party for Rosalind? / Jandal: Of course. When is it? / her birthday is on 3 June, remember that" to "Rosalind's birthday is on 3 June",
        "our lease ends in October, please keep that in mind" to "Our lease ends in October",
        "Philippa starts school in February. Remember that." to "Philippa starts school in February",
        "I finish work at three on Fridays, keep it in mind" to "Nick finish work at three on Fridays",
        "The bins go out on Tuesday, remember that" to "The bins go out on Tuesday",
        // Places and things
        "my car won't start / Jandal: Check the battery first. / it takes diesel, keep that in mind" to "My car takes diesel",
        "The spare key is under the blue pot, keep that in mind" to "The spare key is under the blue pot",
        "There's a tap behind the shed, remember that" to "There's a tap behind the shed",
        "my sister lives in Nelson, keep that in mind" to "Nick's sister lives in Nelson",
        "Corin works at the port, make a mental note" to "Corin works at the port",
        "What's a good gym near me? / Jandal: There are a few in town. / I live in Petone, keep that in mind" to "Nick lives in Petone",
        "I park on level 3, save that" to "Nick park on level 3",
        // More pronouns
        "My cat is acting odd / Jandal: Has anything changed at home? / she sleeps on the sofa all day, keep that in mind" to "My cat sleeps on the sofa all day",
        "Rosalind is coming on Friday. She's allergic to nuts, keep that in mind." to "Rosalind is allergic to nuts",
        "My brother is called Corin. He's a nurse. Remember that." to "Corin is a nurse",
        "What do I get Rosalind for Christmas? / Jandal: Something for the garden? / they're into pottery, keep that in mind" to "Rosalind is into pottery",
        "What can I cook for my parents? / Jandal: A roast. / they don't eat fish, remember that" to "Nick's parents don't eat fish",
        "Who is coming on Friday? / Jandal: Rosalind is coming on Friday. / she's bringing the salad, don't forget that" to "Rosalind is bringing the salad",
        "Dinner for Rosalind and my brother? / Jandal: A curry would suit both. / she doesn't eat meat, keep that in mind" to "Rosalind doesn't eat meat",
        // Speech, and "save that" on its own
        "my mum is allergic to penicillin keep that in mind" to "Nick's mum is allergic to penicillin",
        "she's allergic to nuts / Jandal: Who is? / Rosalind is allergic to nuts keep that in mind please" to "Rosalind is allergic to nuts",
        "My locker number is 14B / Jandal: Handy to know. / save that" to "Nick's locker number is 14B",
        "What wine goes with lamb for Hester? / Jandal: A pinot noir would be lovely for Hester. / she doesn't drink, keep that in mind" to "Hester doesn't drink",
        "Can you suggest a walk for me and Hester? / Jandal: The Skyline Track is popular. / she has a bad knee, so keep that in mind" to "Hester has a bad knee",
        "My nephew is staying next week / Jandal: Sounds fun. / he's scared of dogs, remember that please" to "Nick's nephew is scared of dogs",
        "Recipe ideas for my grandma please / Jandal: Soup is always good. / she can't chew hard food, bear in mind" to "Nick's grandma can't chew hard food",
        "Bruno is my landlord / Jandal: Good to know. / he only answers texts, keep that in mind" to "Bruno only answers texts",
        "My sister Hester is visiting / Jandal: How nice. / she's a coeliac, don't forget" to "Hester is a coeliac",
        "I can't have dairy, remember that when you suggest recipes" to "Nick can't have dairy",
        "just so you know, I'm left-handed, keep that in mind" to "Nick is left-handed",
        "I'm not a morning person, keep it in mind" to "Nick is not a morning person",
        "We have a baby at home so keep that in mind" to "We have a baby at home",
        "Hester and Bruno are married, remember that" to "Hester and Bruno are married",
        "our wifi is slow upstairs, keep that in mind" to "Our wifi is slow upstairs",
        "My flight leaves at 6 on Sunday, make sure you remember that" to "Nick's flight leaves at 6 on Sunday",
        "The dentist moved to Queen Street, make a note of it" to "The dentist moved to Queen Street",
        "Could you keep in mind that I work nights?" to "Nick works nights",
        "Note: Hester is away until May" to "Hester is away until May",
        "my dog Pepper is scared of thunder, please remember this" to "Nick's dog Pepper is scared of thunder",
        "Is the pool open? / Jandal: Yes, until eight. / my kids can't swim yet, keep that in mind" to "Nick's kids can't swim yet",
        "The heater in the lounge is broken. Don't forget that." to "The heater in the lounge is broken",
        "What time does Bruno finish? / Jandal: I don't know. / he finishes at five, remember that" to "Bruno finishes at five",
        "How do I fix my bike? / Jandal: What's wrong with it? / it has a flat tyre, keep that in mind" to "Nick's bike has a flat tyre",
        "I've got a peanut allergy, keep that in mind" to "Nick has got a peanut allergy",
        "Book ideas for Hester? / Jandal: A mystery, maybe. / her favourite author is Agatha Christie, remember that" to "Hester's favourite author is Agatha Christie",
        "Plan a trip for my parents / Jandal: Where would they like to go? / they love the beach, keep that in mind" to "Nick's parents love the beach",
        "I'm training for a marathon, keep this in mind for meal ideas" to "Nick is training for a marathon",
        "My partner works from home on Mondays, remember that for later" to "Nick's partner works from home on Mondays",
        "i am allergic to bees keep that in mind" to "Nick is allergic to bees",
        "don't forget I'm on call this weekend" to "Nick is on call this weekend",
    )

    /** Asked, but not clear: nothing is saved and Jandal says so. */
    private val unclear = listOf(
        "she's allergic to nuts, keep that in mind",
        "What can I cook for Rosalind and Philippa? / Jandal: A mild curry. / she's allergic to nuts, keep that in mind",
        "What's the weather tomorrow? / Jandal: Fine, 18 degrees. / she's allergic to nuts, remember that",
        "What can I cook for my brother? / Jandal: A stew. / she's vegan, keep that in mind",
        "Dinner is at six / Jandal: Got it. / she's allergic to nuts, keep that in mind",
        "What can I cook for Rosalind? / Jandal: Philippa loves risotto too, so make extra. / she's allergic to nuts, keep that in mind",
        "What is a good film? / Jandal: The Piano is a classic. / it's too long for me, keep that in mind",
        "What can I cook for Rosalind? / Jandal: A stew. / it needs a new battery, keep that in mind",
        "A friend is coming over / Jandal: Nice! / he's vegetarian, keep that in mind",
        "I owe her twenty dollars, keep that in mind",
        "I work with him on Mondays, remember that",
        "They're on holiday until June, don't forget that",
        "keep that in mind",
        "How do I boil rice? / Jandal: Twelve minutes in plenty of water. / keep that in mind",
        "that's really important, remember that",
        "What's the capital of Peru? / Jandal: Lima. / remember that please",
        "it's always cold in there, keep that in mind",
        "my cat is plotting to take over the world lol, keep that in mind",
        "I'm the king of France haha, remember that",
        "the blue ones, keep that in mind",
        "What can I cook for Rosalind? / Jandal: A stew. / she's allergic to nuts, keep that in mind for Philippa",
        "What can I cook for Hester and her mum? / Jandal: A pie. / she's vegan, keep that in mind",
        "Tell me about Paris / Jandal: Paris is the capital of France. / it's expensive, keep that in mind",
        "he's in Nelson now, remember that",
        "What did Bruno say to Hester? / Jandal: I can't see that. / they had a fight, keep that in mind",
        "We gave it to them, remember that",
        "nice one, keep that in mind",
        "ok, keep that in mind",
        "My neighbour's dog is loud / Jandal: Annoying! / he's called Bruno, remember that",
        "Any plans for Easter? / Jandal: A picnic? / she's away, keep that in mind",
        "Can I bring Hester? / Jandal: Sure, if your brother agrees. Bruno loves company. / he's grumpy, keep that in mind",
    )

    /** Not a request to keep a fact: nothing is saved and the reply stays. */
    private val notAsked = listOf(
        "What can I cook for Rosalind?",
        "What can I cook for Rosalind? / Jandal: A stew. / she's allergic to nuts",
        "Do you remember that Rosalind is allergic to nuts?",
        "Did you save that my sister lives in Nelson?",
        "Is Rosalind allergic to nuts?",
        "My mum always says keep that in mind",
        "My teacher told me remember that practice helps",
        "Tell Mum that Rosalind is allergic to nuts and to keep that in mind",
        "Can you ask Corin to remember that I'm vegan",
        "I can never remember that Corin is vegan",
        "I'll keep that in mind",
        "Remember to buy milk",
        "Don't forget to water the plants",
        "Don't save that, but I'm vegetarian",
        "You don't need to remember that I'm vegan",
        "Remember when we talked about Nelson?",
        "How do I remember people's names?",
        "Why should I keep that in mind?",
        "Save the file as a PDF",
        "Remember the soup you suggested? Can you make it vegan?",
        "What does it mean to keep something in mind?",
        "My sister said \"keep that in mind\" and laughed",
        "I forgot that Rosalind is allergic to nuts",
        "I'm vegetarian, what can I cook?",
        "Someone should remember that the bins go out on Tuesday",
        "He never remembers that I'm allergic to nuts",
        "Keep in mind what I said",
        "I keep that in mind when I cook",
        "Bruno asked me to keep in mind that he's vegan",
        "Can you remind Hester that I'm allergic to nuts?",
        "Will you remember this conversation?",
        "What do you keep in mind about me?",
        "Set a reminder that the bins go out on Tuesday",
        "I need to remember that Hester is vegan",
        "My phone can't remember that I'm at home",
        "Never mind, don't remember that",
        "The song says remember that I love you",
        "It helps to keep in mind that sugar burns",
        "Should I keep in mind that Hester is vegan?",
        "Let me save that for later",
        "Save me a seat, I'm running late",
        "Store the leftovers in the fridge, they go off fast",
    )

    private fun <T> check(name: String, cases: List<T>, problem: (T) -> String?) {
        val wrong = cases.mapNotNull { case -> problem(case)?.let { "$case -> $it" } }
        println("#3135 $name: ${wrong.size} wrong of ${cases.size}")
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test
    fun `a fact the user asked to keep is saved once, without another model call`() = runTest(dispatcher) {
        check("requests", requests) { (chat, fact) ->
            val reply = replyTo(chat)
            val expected = fact.replaceFirst(Regex("^My "), "Nick's ")
            "$saved, $reply, $generations".takeIf { saved != listOf(expected) || reply != "✓ Saved: \"$expected\"." || generations != 1 }
        }
    }

    @Test
    fun `an unclear fact is not saved and Jandal says so`() = runTest(dispatcher) {
        check("unclear", unclear) { chat ->
            val reply = replyTo(chat)
            "$saved, $reply".takeIf { saved.isNotEmpty() || reply != SAVE_NOT_CLEAR }
        }
    }

    @Test
    fun `a message that does not ask saves nothing and keeps its reply`() = runTest(dispatcher) {
        check("not asked", notAsked) { chat ->
            val reply = replyTo(chat, "Here is an idea.")
            "$saved, $reply".takeIf { saved.isNotEmpty() || reply != "Here is an idea." }
        }
    }

    private val nuts = "What can I cook for Rosalind? / Jandal: A mushroom risotto. / she's allergic to nuts, keep that in mind"

    @Test
    fun `the answer stays and the claim goes`() = runTest(dispatcher) {
        val done = "✓ Saved: \"Rosalind is allergic to nuts\"."
        assertEquals("$done\n\nTry a lemon tart instead.", replyTo(nuts, "Noted. I'll remember that. Try a lemon tart instead."))
        // "I'll remember" would start another model call.
        assertEquals(done, replyTo(nuts, "I'll remember that for you!"))
        assertEquals(1, generations)
    }

    @Test
    fun `a claim goes when nothing was saved`() = runTest(dispatcher) {
        val chat = "she's allergic to nuts, keep that in mind"
        assertEquals(SAVE_NOT_CLEAR, replyTo(chat, "Understood. Nut-free and peanut-free is definitely noted."))
        assertEquals("$SAVE_NOT_CLEAR\n\nTry a lemon tart.", replyTo(chat, "Noted. Try a lemon tart. I won't forget it."))
        assertEquals(SAVE_NOT_CLEAR, replyTo(chat, "I'll remember that for you!"))
        assertEquals("Who is allergic to nuts?", replyTo(chat, "Who is allergic to nuts?"))
    }

    @Test
    fun `nothing is saved twice`() = runTest(dispatcher) {
        every { kernelAIToolSet.saveHandledInTurn() } returns true
        assertEquals("Rosalind's allergy is on record.", replyTo(nuts, "Rosalind's allergy is on record."))
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `the checks of the save tool still hold`() = runTest(dispatcher) {
        // Another name from an answer that came from a web page.
        assertEquals(SAVE_NOT_CLEAR, replyTo("Who wrote it? / Jandal: Rosalind lives in Nelson. / she's allergic to nuts, keep that in mind", outside = true))
        assertTrue(saved.isEmpty())
        // A code that the user asked to keep.
        replyTo("the gate code is 4821, keep that in mind")
        assertEquals(listOf("The gate code is 4821"), saved)
        assertFalse(SAVE_NOT_SUPPORTED == stored.last())
    }

    @Test
    fun `a tool's own result is shown after the saved fact`() = runTest(dispatcher) {
        val reply = replyTo("I'm vegetarian, keep that in mind. What do my notes say about pasta?", "Noted. You have a pasta recipe.") {
            every { kernelAIToolSet.wasToolCalled() } returns true
            every { kernelAIToolSet.terminalToolCalledInCurrentAttempt() } returns true
            every { kernelAIToolSet.terminalToolName() } returns "search_memory"
            every { kernelAIToolSet.terminalToolRequest() } returns "{}"
            every { kernelAIToolSet.terminalToolDetail() } returns "a note"
            every { kernelAIToolSet.terminalToolPresentation() } returns null
            every { kernelAIToolSet.terminalToolSpokenSummary() } returns null
            every { kernelAIToolSet.terminalToolSucceeded() } returns true
        }
        assertEquals("✓ Saved: \"Nick is vegetarian\".\n\nYou have a pasta recipe.", reply)
    }
}
