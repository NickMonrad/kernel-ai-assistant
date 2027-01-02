package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.skills.OutsideContent
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.natives.SAVE_NEEDS_NAME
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
        coEvery { memoryRepository.addCoreMemory(content = any(), source = any(), embeddingVector = any(), origin = any(), sourceMessageIds = any(), statesFact = any()) } answers { saved += firstArg<String>(); "m" }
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

    /** #3162, S23U: "My wifi password is terrible" was saved, and nobody had asked. It is no code, so the app's line doesn't come either. */
    @Test
    fun `how a password is is not saved unasked, and the reply speaks of no save`() = runTest(dispatcher) {
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } returns com.kernel.ai.core.skills.SkillResult.Failure("save_memory", com.kernel.ai.core.skills.natives.STATE_NOT_KEPT)
        val tools = com.kernel.ai.core.skills.KernelAIToolSet { skillRegistry }
        for (said in listOf("My wifi password is terrible", "my wifi password is locked again", "My login is locked again")) {
            for ((reply, expected) in listOf(
                "That's annoying. Do you want tips for a better one?" to "That's annoying. Do you want tips for a better one?",
                "That's annoying. I've saved that for you." to "That's annoying.", "I've noted that down." to com.kernel.ai.core.skills.natives.STATE_NOT_KEPT,
            )) {
                assertEquals(expected, replyTo(said, reply) { refuse(tools, said) }, "$said, called: $reply")
                assertEquals(emptyList<String>(), saved, said)
            }
            // The model called nothing.
            every { kernelAIToolSet.saveFailedInTurn() } returns false
            every { kernelAIToolSet.saveReportInTurn() } returns ""
            assertEquals("That's annoying.", replyTo(said, "That's annoying."), said)
            val claimed = replyTo(said, "That's annoying. I've saved that for you.")
            assertFalse("saved that" in claimed, "$said: $claimed")
            assertFalse("code or password" in claimed, "$said: $claimed")
            assertEquals(emptyList<String>(), saved, said)
            // As text.
            val text = replyTo(said, """That's annoying. {"name":"save_memory","arguments":{"content":"$said"}}""")
            assertEquals("That's annoying.", text, said)
        }
    }

    /** The real tool set refuses the call, and the chat hears that from its mock. */
    private fun refuse(tools: com.kernel.ai.core.skills.KernelAIToolSet, said: String) {
        tools.resetTurnState(said)
        tools.setTurnConversation("conv-existing")
        tools.saveMemory(said)
        val (failed, report) = tools.saveFailedInTurn() to tools.saveReportInTurn()
        assertTrue(failed)
        assertFalse(tools.codeRefusedInTurn())
        every { kernelAIToolSet.saveFailedInTurn() } returns failed
        every { kernelAIToolSet.saveReportInTurn() } returns report
    }

    private val requests = listOf(
        // Allergies and food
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
        "I hate early meetings, make a note" to "Nick hates early meetings",
        "my wife prefers tea over coffee. Keep that in mind." to "Nick's wife prefers tea over coffee",
        "I always take the train to work, keep that in mind" to "Nick always take the train to work",
        "I like my coffee black, can you remember that?" to "Nick likes Nick's coffee black",
        // Dates
        "My car service is due in May, don't forget that" to "Nick's car service is due in May",
        "our lease ends in October, please keep that in mind" to "Our lease ends in October",
        "Philippa starts school in February. Remember that." to "Philippa starts school in February",
        "I finish work at three on Fridays, keep it in mind" to "Nick finish work at three on Fridays",
        // Places and things
        "my sister lives in Nelson, keep that in mind" to "Nick's sister lives in Nelson",
        "Corin works at the port, make a mental note" to "Corin works at the port",
        "What's a good gym near me? / Jandal: There are a few in town. / I live in Petone, keep that in mind" to "Nick lives in Petone",
        "I park on level 3, save that" to "Nick park on level 3",
        // More pronouns
        // Speech, and "save that" on its own
        "my mum is allergic to penicillin keep that in mind" to "Nick's mum is allergic to penicillin",
        "she's allergic to nuts / Jandal: Who is? / Rosalind is allergic to nuts keep that in mind please" to "Rosalind is allergic to nuts",
        "My locker number is 14B / Jandal: Handy to know. / save that" to "Nick's locker number is 14B",
        "I can't have dairy, remember that when you suggest recipes" to "Nick can't have dairy",
        "just so you know, I'm left-handed, keep that in mind" to "Nick is left-handed",
        "I'm not a morning person, keep it in mind" to "Nick is not a morning person",
        "We have a baby at home so keep that in mind" to "We have a baby at home",
        "Hester and Bruno are married, remember that" to "Hester and Bruno are married",
        "our wifi is slow upstairs, keep that in mind" to "Our wifi is slow upstairs",
        "My flight leaves at 6 on Sunday, make sure you remember that" to "Nick's flight leaves at 6 on Sunday",
        "Could you keep in mind that I work nights?" to "Nick works nights",
        "Note: Hester is away until May" to "Hester is away until May",
        "my dog Pepper is scared of thunder, please remember this" to "Nick's dog Pepper is scared of thunder",
        "Is the pool open? / Jandal: Yes, until eight. / my kids can't swim yet, keep that in mind" to "Nick's kids can't swim yet",
        "I've got a peanut allergy, keep that in mind" to "Nick has got a peanut allergy",
        "I'm training for a marathon, keep this in mind for meal ideas" to "Nick is training for a marathon",
        "My partner works from home on Mondays, remember that for later" to "Nick's partner works from home on Mondays",
        "i am allergic to bees keep that in mind" to "Nick is allergic to bees",
        "don't forget I'm on call this weekend" to "Nick is on call this weekend",
        // A name or "my ..." of its own, without a pronoun
        "Tamsin is moving to Timaru in autumn, keep that in mind" to "Tamsin is moving to Timaru in autumn",
        "Edgar and Tamsin are both vegetarian, remember that" to "Edgar and Tamsin are both vegetarian",
        "Heads up: remember Philippa has two dogs" to "Philippa has two dogs",
        "my boss wants reports by Thursday, don't forget that" to "Nick's boss wants reports by Thursday",
        "Our cat is on a special diet, please bear that in mind" to "Our cat is on a special diet",
        "we moved to Levin last year, keep that in mind" to "We moved to Levin last year",
        "I'll be away from 4 to 9 May, remember that" to "Nick will be away from 4 to 9 May",
        "Add milk to my list and remember that I'm vegan" to "Nick is vegan",
        "What if it rains on Sunday? Also, remember that my mum hates umbrellas." to "Nick's mum hates umbrellas",
        "my best friend is getting married in March, so keep that in mind" to "Nick's best friend is getting married in March",
        "I wear size 11 shoes, note that down" to "Nick wear size 11 shoes",
        "Rosalind's birthday is on 3 June, remember that" to "Rosalind's birthday is on 3 June",
        "My neighbour's name is Bruno, keep that in mind" to "Nick's neighbour's name is Bruno",
        // One known person
        // A second set, written after the rule was done
        "my granddad was born in Oamaru, remember that" to "Nick's granddad was born in Oamaru",
        "I've started running, keep that in mind for breakfast ideas" to "Nick has started running",
        "We're vegetarian on Mondays. Remember that please, Jandal." to "We're vegetarian on Mondays",
        "Remember that Corin and Hester live in Levin" to "Corin and Hester live in Levin",
        "my youngest son can't have honey, make a note of that" to "Nick's youngest son can't have honey",
        "Our street floods in heavy rain, bear that in mind" to "Our street floods in heavy rain",
        "Jandal, remember I take two sugars" to "Nick takes two sugars",
        // A third set
        "my daughter's school finishes at three, keep that in mind" to "Nick's daughter's school finishes at three",
        "The school fair is on 14 March, keep that in mind" to "The school fair is on 14 March",
        "The bins go out on Tuesday, remember that" to "The bins go out on Tuesday",
        "The spare key is under the blue pot, keep that in mind" to "The spare key is under the blue pot",
        "The dentist moved to Queen Street, make a note of it" to "The dentist moved to Queen Street",
        "The heater in the lounge is broken. Don't forget that." to "The heater in the lounge is broken",
        "nuts are bad for dogs, keep that in mind" to "Nuts are bad for dogs",
        "the dog is deaf, keep that in mind" to "The dog is deaf",
        "the spare key is with Wendeline, keep that in mind" to "The spare key is with Wendeline",
        "the blue car is Rosalind's, remember that" to "The blue car is Rosalind's",
        "The party is for Hester, don't forget that" to "The party is for Hester",
        "the bowls belong to Philippa, keep that in mind" to "The bowls belong to Philippa",
        "the cake was made by Corin, remember that" to "The cake was made by Corin",
        "the meeting is with the boss, keep that in mind" to "The meeting is with the boss",
        "the heater was fixed by the electrician, keep that in mind" to "The heater was fixed by the electrician",
        "the desk was a present from my uncle, keep that in mind" to "The desk was a present from Nick's uncle",
        // A thing with a subject of its own: first run of a new set
        "the bins go out on Tuesday, keep that in mind" to "The bins go out on Tuesday",
        "bin day is Tuesday, remember that" to "Bin day is Tuesday",
        "The Wi-Fi is called Tui Nest, keep that in mind" to "The Wi-Fi is called Tui Nest",
        "recycling goes out every second Wednesday, don't forget that" to "Recycling goes out every second Wednesday",
        "the back door sticks in winter, remember that" to "The back door sticks in winter",
        "The hot water runs out after ten minutes. Keep that in mind." to "The hot water runs out after ten minutes",
        "the pharmacy shuts at five on Saturdays, make a note of that" to "The pharmacy shuts at five on Saturdays",
        "Remember that the smoke alarm needs a new battery" to "The smoke alarm needs a new battery",
        "Keep in mind the oven runs hot" to "The oven runs hot",
        "rent is due on the first of the month, remember that" to "Rent is due on the first of the month",
        "swimming lessons start in February, keep that in mind" to "Swimming lessons start in February",
        "this house has a leak in the roof, keep that in mind" to "The house has a leak in the roof",
        "The doctor said no caffeine after lunch, remember that" to "The doctor said no caffeine after lunch",
        "the neighbour is a night nurse, keep that in mind" to "The neighbour is a night nurse",
        "The boss hates phone calls before nine, keep that in mind" to "The boss hates phone calls before nine",
        "the dog can't eat grapes, please remember that" to "The dog can't eat grapes",
        "The number 7 bus stops running at eleven, bear that in mind" to "The number 7 bus stops running at eleven",
        "the car needs premium petrol, note that down" to "The car needs premium petrol",
        "The fuse box is behind the coats, don't forget" to "The fuse box is behind the coats",
        "school pickup is at quarter past three, keep that in mind" to "School pickup is at quarter past three",
        "the freezer door doesn't close properly, remember that" to "The freezer door doesn't close properly",
        "Can you remember that the lawn mower is at the repair shop?" to "The lawn mower is at the repair shop",
        "the ferry to Picton leaves at half past eight, keep that in mind" to "The ferry to Picton leaves at half past eight",
        "Don't forget the heat pump filter was cleaned in June" to "The heat pump filter was cleaned in June",
        "the kids have sport on Thursdays, keep that in mind" to "The kids have sport on Thursdays",
        "The library books are due back on Friday. Remember that please." to "The library books are due back on Friday",
        "garage sale signs go up on Saturday, remember that" to "Garage sale signs go up on Saturday",
        "the guest room has no heater, so please keep that in mind" to "The guest room has no heater",
        "the vege garden gets no sun after two, keep that in mind" to "The vege garden gets no sun after two",
        "The landlord wants notice in writing, remember that" to "The landlord wants notice in writing",
        "dinner on Sundays is always at six, keep that in mind" to "Dinner on Sundays is always at six",
        "the washing machine makes a grinding noise, note that" to "The washing machine makes a grinding noise",
    )

    /** Asked, but not clear: nothing is saved and Jandal says so. */
    private val unclear = listOf(
        // "She", "he", "it" and "they" are never worked out
        "they'll be late, keep that in mind",
        "he'd rather have tea, remember that",
        "it'll be ready on Friday, don't forget that",
        "she'd like a window seat, note that down",
        "they've moved to Gore, remember that",
        "remember he'll be at the station at six",
        "that's the blue bin, remember that",
        "her sister is a nurse, remember that",
        "Rosalind is here and she's vegan. She'll stay a week, remember that.",
        "Corin is a chef / Jandal: Nice. / his knives are sharp, keep that in mind",
        "What can I cook for Rosalind? / Jandal: How about a mushroom risotto or a Thai Green Curry? / she's allergic to nuts, keep that in mind",
        "What can I cook for Philippa? / Jandal: Roast chicken is a safe choice for Philippa. / she can't eat gluten, remember that",
        "Corin is coming for dinner on Friday / Jandal: Lovely! What will you cook? / he's vegan, don't forget that",
        "I'm baking a cake for my sister / Jandal: What flavour does your sister like? / she hates coconut, please remember that",
        "Any snack ideas for my dad? / Jandal: Hummus and carrot sticks. / he's got diabetes, keep that in mind please",
        "What's a good present for Philippa? / Jandal: Maybe a book or a plant. / she loves gardening, keep that in mind",
        "Gift ideas for my brother? / Jandal: A board game? / he likes jazz, note that down",
        "What film should I watch with Corin? / Jandal: A comedy, perhaps. / he can't stand horror films, bear that in mind",
        "My cat is acting odd / Jandal: Has anything changed at home? / she sleeps on the sofa all day, keep that in mind",
        "Rosalind is coming on Friday. She's allergic to nuts, keep that in mind.",
        "My brother is called Corin. He's a nurse. Remember that.",
        "What wine goes with lamb for Hester? / Jandal: A pinot noir would be lovely for Hester. / she doesn't drink, keep that in mind",
        "Can you suggest a walk for me and Hester? / Jandal: The Skyline Track is popular. / she has a bad knee, so keep that in mind",
        "My nephew is staying next week / Jandal: Sounds fun. / he's scared of dogs, remember that please",
        "Recipe ideas for my grandma please / Jandal: Soup is always good. / she can't chew hard food, bear in mind",
        "Bruno is my landlord / Jandal: Good to know. / he only answers texts, keep that in mind",
        "My sister Hester is visiting / Jandal: How nice. / she's a coeliac, don't forget",
        "What time does Bruno finish? / Jandal: I don't know. / he finishes at five, remember that",
        "Present ideas for Tamsin? / Jandal: A scarf, or a nice candle. / she hates candles, remember that",
        "Edgar is staying over / Jandal: Shall I set a reminder? / he snores, so he needs his own room, keep that in mind",
        "How do I get to Corin's place? / Jandal: I don't have the address. / he lives in Levin, keep that in mind",
        "I'm meeting my boss at ten / Jandal: Good luck! / she likes people to be early, keep that in mind",
        "What can I cook for Tamsin? / Jandal: Your sister might enjoy a laksa. / she can't have shrimp, remember that",
        "I'm cooking for Hester tonight. She's allergic to sesame, so keep that in mind.",
        "My daughter starts school soon / Jandal: Big step! / she'll need a uniform, don't forget that",
        "Quick lunch for my husband? / Jandal: A toastie. / he doesn't like mayo, remember that",
        "When is Bruno's flight? / Jandal: I can't see that. / he lands at noon, keep that in mind",
        "Movie night with Philippa! / Jandal: Fun! Popcorn is a must. / she hates musicals, note that",
        "Ask Edgar over for tea? / Jandal: Good idea. / he's teetotal, remember that",
        "What size is Rosalind? / Jandal: I don't know her size. / she's a twelve, remember that",
        "Tamsin's birthday is soon / Jandal: Need gift ideas? / she's turning thirty, keep that in mind",
        "Can Corin drive me home? / Jandal: You could ask him. / he doesn't have a licence, remember that",
        "My uncle needs a hotel / Jandal: Which town? / he wants a ground floor room, keep that in mind",
        "Bruno is painting the fence. He's scared of ladders, remember that.",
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
        // No name, "I" or "my" as the subject
        "There's a tap behind the shed, remember that",
        "my car won't start / Jandal: Check the battery first. / it takes diesel, keep that in mind",
        "Can you help me plan a party for Rosalind? / Jandal: Of course. When is it? / her birthday is on 3 June, remember that",
        "What do I get Rosalind for Christmas? / Jandal: Something for the garden? / they're into pottery, keep that in mind",
        "What can I cook for my parents? / Jandal: A roast. / they don't eat fish, remember that",
        "Dinner for Rosalind and my brother? / Jandal: A curry would suit both. / she doesn't eat meat, keep that in mind",
        "How do I fix my bike? / Jandal: What's wrong with it? / it has a flat tyre, keep that in mind",
        "Book ideas for Hester? / Jandal: A mystery, maybe. / her favourite author is Agatha Christie, remember that",
        "Plan a trip for my parents / Jandal: Where would they like to go? / they love the beach, keep that in mind",
        "Who is coming on Friday? / Jandal: Rosalind is coming on Friday. / she's bringing the salad, don't forget that",
        "Remember me?",
        // A pronoun that fits nobody known, or more than one
        "What do you know about Marlow Vance? / Jandal: An actor from Leeds. / he's from Bristol, keep that in mind",
        "Is Fernhill open today? / Jandal: Until nine. / she closes early on Sundays, keep that in mind",
        "Did the Harbour Kings win? / Jandal: They lost 2-1. / he's injured, remember that",
        "I bought a Brightwell kettle / Jandal: Nice. / he's noisy, keep that in mind",
        "Tamsin is seeing Edgar on Friday / Jandal: Lovely. / she's allergic to nuts, keep that in mind",
        "Rosalind and Hester had lunch / Jandal: Sounds nice. / she's vegan, remember that",
        "Dinner for Tamsin? / Jandal: A laksa. Hester makes a good one. / she can't eat chilli, keep that in mind",
        "Tamsin is coming / Jandal: Great. / he's allergic to cats, remember that",
        "What can I cook for Edgar? / Jandal: A roast. / she's vegetarian, keep that in mind",
        "Wendeline is visiting / Jandal: Nice. / she's a coeliac, keep that in mind",
        "My brother's builder is coming / Jandal: OK. / he starts at seven, remember that",
        "My sister's teacher rang / Jandal: What about? / she's worried, keep that in mind",
        "My sister met a woman from Perth / Jandal: Oh? / she's a pilot, keep that in mind",
        "Hester phoned the vet / Jandal: Is it urgent? / she's booked out, keep that in mind",
        "Rosalind left / Jandal: OK. / What's the time? / Jandal: Nine. / she's back at ten, keep that in mind",
        "Corin has a new boss / Jandal: Oh? / she's strict, remember that",
        "What can I cook for Rosalind? / Jandal: A stew. / she's vegan, remember that. Hester is coming too.",
        "What can I cook for my parents? / Jandal: A roast. / he can't have salt, keep that in mind",
        "Any news about Philippa's horse? / Jandal: None. / he's lame, keep that in mind",
        // "It", "they" and other subjects
        "How is my car? / Jandal: I can't tell. / it needs oil, remember that",
        "Hester has a new bike / Jandal: Nice. / it's red, keep that in mind",
        "Rosalind and Corin are coming / Jandal: Fun. / they're vegan, keep that in mind",
        "too much salt, keep that in mind",
        "his phone is broken, keep that in mind",
        "someone is allergic to nuts, keep that in mind",
        "remember the red one",
        "Hester gave it to him, remember that",
        // A second set, written after the rule was done
        "Hester's gluten free, don't forget",
        "My gran is moving in with us / Jandal: That's a big change. / she uses a walker, so keep that in mind",
        "Remember, remember, the fifth of November",
        "What's on at the Regent? / Jandal: A comedy. / she's closed on Mondays, remember that",
        "Rosalind's sister is in town / Jandal: Nice. / she's vegan, keep that in mind",
        "Corin and his son are coming / Jandal: Great. / he's allergic to eggs, remember that",
        "My mum and my aunt are here / Jandal: Lovely. / she can't walk far, keep that in mind",
        "Did Lionel Marsh retire? / Jandal: Yes, in 2019. / he's a legend, keep that in mind",
        "Tell me about Quillfeather Coffee / Jandal: It's a cafe chain. / she's my favourite, remember that",
        "Bruno's wife rang / Jandal: What did she want? / she's coming at six, keep that in mind",
        "What should Hester wear? / Jandal: Corin might know. / she's tall, keep that in mind",
        "My cat fights with my dog / Jandal: Oh no. / he's deaf, keep that in mind",
        "I'm seeing a friend and Rosalind / Jandal: Have fun. / she's late a lot, remember that",
        "My cousins are here / Jandal: Fun. / he's loud, keep that in mind",
        "The kids are hungry / Jandal: Fruit? / he hates apples, remember that",
        "Rosalind called. Philippa did too. She's sick, keep that in mind.",
        "Hester is coming. He's vegan too, Bruno I mean, remember that.",
        "she's off work and so is Corin, remember that",
        "we saw them there, remember that",
        "that one is mine, remember that",
        // A third set
        "Hester told Rosalind the news / Jandal: How did it go? / she cried, remember that",
        "Dinner with Philippa / Jandal: Try Marcello, he runs the place on the corner. / he's closed on Sundays, keep that in mind",
        "My son has a new teacher / Jandal: Great. / he gives lots of homework, remember that",
        "Bruno and I are off to Nelson / Jandal: Fun! Tamsin lives there, right? / she's vegan, keep that in mind",
        "What did Queen Marguerite eat? / Jandal: Mostly game. / she had gout, remember that",
        "Rosalind Quill wrote a book / Jandal: Which one? / she's from Gore, remember that. No wait, that's Hester.",
        "My brother's girlfriend is staying / Jandal: Nice. / she can't have dairy, keep that in mind",
        "The neighbours have a baby / Jandal: Cute. / he cries at night, remember that",
        "Is Moana a good film? / Jandal: Yes. / she's brave, keep that in mind",
        "Hester rang. Corin might come. He's late, remember that.",
        "Corin asked about his mum / Jandal: Is she OK? / she's in hospital, remember that",
        "How old is Winston Peak? / Jandal: It's a mountain. / he's tall, keep that in mind",
        "My wife and Hester swapped shifts / Jandal: OK. / she works nights now, keep that in mind",
        "I hired a cleaner for my mum / Jandal: Good. / she comes on Tuesdays, keep that in mind",
        "Philippa's boyfriend is here / Jandal: Oh. / he's coeliac, remember that",
        "What does Bruno's son like? / Jandal: Lego? / he likes trains, keep that in mind",
        "My sister's cat is staying / Jandal: Cute. / she's shy, keep that in mind",
        "Corin's sister called / Jandal: What about? / she moved to Gore, remember that",
        "My mate from work is coming, and his wife / Jandal: OK. / she's vegan, remember that",
        // A thing, but with a person, a joke or no clear subject: first run of a new set
        "the bus picks up the kids at eight and my sister at nine, remember that",
        "the red one is mine, keep that in mind",
        "the other thing is broken, remember that",
        "this one is better, keep that in mind",
        "this recipe is great, remember that",
        "the last answer was wrong, keep that in mind",
        "the moon is made of cheese lol, remember that",
        "the cat is my boss haha, keep that in mind",
        "the fridge, keep that in mind",
        "the key under the mat, remember that",
        "the neighbour said she's away, remember that",
        "the shop closes when they want, keep that in mind",
        "The bins go out on Tuesday / Jandal: Got it. / keep that in mind",
        "tomorrow is bin day, keep that in mind",
        "sounds good, remember that",
        "the ladder is next to it, remember that",
        "my keys are with her, remember that",
        "my passport is with him, keep that in mind",
        "too many cooks are bad, remember that",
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
        // Titles, play and made-up things
        "Remember the Titans is a great film",
        "Remember Me is my favourite movie",
        "Remember the Time is a song from the nineties",
        "Imagine I'm a pirate, remember that",
        "Pretend my name is Bruno, keep that in mind",
        "What if I'm allergic to nuts, would you remember that?",
        "Let's role-play. I'm a dragon, keep that in mind",
        "Suppose I'm vegan, keep that in mind and plan a menu",
        "In my story I'm a king, remember that",
        // The words are for someone else
        "Text Corin don't forget I'm on the late train",
        "Email Hester: remember I'm away on Friday",
        "Send Rosalind a message saying don't forget my jacket is in her car",
        "Write a poem that says remember I love you",
        "Translate don't forget I'm waiting into French",
        "Hester says remember that I'm not a taxi",
        "My coach keeps saying remember I'm watching",
        // Questions and talk
        "Do you save what I say?",
        "Which song goes remember my name?",
        "Is it safe to store petrol in my shed?",
        "I remember that my nan made scones",
        "Do I need to remember my PIN?",
        "Rosalind forgot that I'm vegan",
        // A second set, written after the rule was done
        "Remember when I was a kid?",
        "What if my son is allergic to nuts, should I remember that?",
        "Act as a chef and remember I'm the boss",
        "Message Bruno that I'm late and he should remember my coat",
        "I always remember that my nan loved roses",
        "Can you explain why I should keep in mind that I'm tall?",
        "How long can I store my soup?",
        "Reply to Corin: don't forget I'm vegan",
        "Create a note that says remember I have a dentist visit",
        "My boss said to remember that I'm not paid for lunch",
        "Remember My Name is my favourite album",
        "I don't want you to remember that I'm single",
        "Is my son too young to remember that?",
        "Put remember I'm away on the calendar",
        // A third set
        "What if I'm a robot? Remember that film?",
        "Remember I Am Legend is a scary film",
        "Tell Hester to remember I'm at the gym",
        "Ring Corin and say don't forget my drill",
        "Hester keeps telling me remember I'm lucky",
        "Do you think I'd remember that my key is there?",
        "Can I store my bike in the lounge?",
        "Sing the one that goes remember I will always love you",
        // A thing, but no fact to keep: first run of a new set
        "Are the bins out on Tuesday?",
        "the bins go out on Tuesday",
        "Do you remember when the bins go out?",
        "Imagine the floor is lava, remember that",
        "Pretend the house is a castle, keep that in mind",
        "What if the bus is late, will you remember that?",
        "Remember the Night is a lovely old film",
        "The sign says remember the gate is shut",
        "Text Hester don't forget the gate is locked",
        "Write a story that goes remember the house was empty",
        "I can never remember that the shop shuts at five",
        "Store the paint in the shed",
    )

    /** Only a request to save. The app answers these before the model (#3143), so with nothing to save they get the line of #2452. */
    private val bare = setOf(
        "keep that in mind",
        "ok, keep that in mind",
        "How do I boil rice? / Jandal: Twelve minutes in plenty of water. / keep that in mind",
        "What's the capital of Peru? / Jandal: Lima. / remember that please",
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
            val expected = fact
            // "Save that" on its own is answered by the app, without the model (#3143).
            val calls = if (chat.endsWith("/ save that")) 0 else 1
            "$saved, $reply, $generations".takeIf { saved != listOf(expected) || reply != "✓ Saved: \"$expected\"." || generations != calls }
        }
    }

    @Test
    fun `an unclear fact is not saved and Jandal says so`() = runTest(dispatcher) {
        check("unclear", unclear) { chat ->
            // "He's injured" is a danger, so the line stands above the answer, once (#3187).
            val reply = replyTo(chat).let { if ("he's injured" in chat) it.removePrefix("I haven't called anyone. Ring 111 yourself.\n\n") else it }
            val isHonest = if (chat in bare) reply == SAVE_NOT_SUPPORTED && generations == 0 else reply == SAVE_NOT_CLEAR || reply == SAVE_NEEDS_NAME
            "$saved, $reply".takeIf { saved.isNotEmpty() || !isHonest }
        }
    }

    @Test
    fun `a message that does not ask saves nothing and keeps its reply`() = runTest(dispatcher) {
        check("not asked", notAsked) { chat ->
            val reply = replyTo(chat, "Here is an idea.")
            "$saved, $reply".takeIf { saved.isNotEmpty() || reply != "Here is an idea." }
        }
    }

    private val nuts = "What can I cook for Rosalind? / Jandal: A mushroom risotto. / Rosalind is allergic to nuts, keep that in mind"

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
        assertEquals(SAVE_NEEDS_NAME, replyTo(chat, "Understood. Nut-free and peanut-free is definitely noted."))
        assertEquals("$SAVE_NEEDS_NAME\n\nTry a lemon tart.", replyTo(chat, "Noted. Try a lemon tart. I won't forget it."))
        assertEquals(SAVE_NEEDS_NAME, replyTo(chat, "I'll remember that for you!"))
        assertEquals("Who is allergic to nuts?", replyTo(chat, "Who is allergic to nuts?"))
    }

    @Test
    fun `the reply says what was saved when the model loads the instructions and then stops`() = runTest(dispatcher) {
        fun loaded(isLoaded: Boolean) {
            every { kernelAIToolSet.loadSkillCalledInCurrentAttempt() } returns isLoaded
            every { kernelAIToolSet.loadSkillSucceededInCurrentAttempt() } returns isLoaded
        }
        assertEquals("✓ Saved: \"Rosalind is allergic to nuts\".", replyTo(nuts) { loaded(generations == 1) })
        assertEquals(listOf("Rosalind is allergic to nuts"), saved)
        assertEquals(SAVE_NEEDS_NAME, replyTo("she's allergic to nuts, keep that in mind") { loaded(generations == 1) })
        // The model loads them again and never answers.
        assertFalse("Saved" in replyTo(nuts) { loaded(true) })
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `beside another action the user hears that the fact is not saved`() = runTest(dispatcher) {
        every { kernelAIToolSet.saveHandledInTurn() } returns true
        every { kernelAIToolSet.actionWithoutSaveInTurn() } returns true
        every { kernelAIToolSet.actionRanInTurn() } returns true
        every { kernelAIToolSet.clockSetInTurn() } returns true
        every { kernelAIToolSet.wasToolCalled() } returns true
        every { kernelAIToolSet.terminalToolCalledInCurrentAttempt() } returns true
        every { kernelAIToolSet.terminalToolName() } returns "run_intent"
        every { kernelAIToolSet.terminalToolRequest() } returns "{}"
        every { kernelAIToolSet.terminalToolDetail() } returns null
        every { kernelAIToolSet.terminalToolPresentation() } returns null
        every { kernelAIToolSet.terminalToolSpokenSummary() } returns null
        every { kernelAIToolSet.terminalToolSucceeded() } returns true
        every { kernelAIToolSet.actionRequestsInTurn() } returns """{"intent_name":"set_alarm","parameters":{"time":"07:00"}}"""
        fun line(fact: String) = SAVE_NOT_CLEAR.replaceFirst("That", "\"$fact\"")
        val alarm = "Set an alarm for seven and remember that I'm vegan"
        assertEquals("${line("I'm vegan")}\n\nYour alarm is set for 7.", replyTo(alarm, "Your alarm is set for 7. I'll remember that you're vegan."))
        assertEquals("${line("The bins go out on Tuesday")}\n\nAlarm set.", replyTo("Set an alarm for seven. The bins go out on Tuesday, keep that in mind.", "Alarm set."))
        assertEquals("Alarm set.", replyTo("Set an alarm for seven", "Alarm set."))
        // A list has the milk, not the fact.
        every { kernelAIToolSet.actionRequestsInTurn() } returns """{"intent_name":"add_to_list","parameters":{"item":"milk"}}"""
        assertEquals("${line("I'm vegan")}\n\nMilk is on your list.", replyTo("Add milk and remember I'm vegan", "Milk is on your list."))
        assertEquals("Milk is on your list.", replyTo("Add milk to my list, don't forget", "Milk is on your list."))
        // The words went into the action.
        every { kernelAIToolSet.actionRequestsInTurn() } returns """{"intent_name":"create_note","parameters":{"text":"bins go out on Tuesday"}}"""
        assertEquals("Note added.", replyTo("The bins go out on Tuesday, make a note of that", "Note added."))
        every { kernelAIToolSet.actionRequestsInTurn() } returns """{"intent_name":"send_sms","parameters":{"contact":"Corin","message":"don't forget I'm late"}}"""
        assertEquals("Message ready.", replyTo("Text Corin don't forget I'm late", "Message ready."))
        every { kernelAIToolSet.actionRequestsInTurn() } returns """{"intent_name":"set_timer","parameters":{"duration":"600"}}"""
        val she = SAVE_NEEDS_NAME.replaceFirst("That", "\"she's allergic to nuts\"")
        // An unclear fact gets the line too, and the timer keeps its words.
        for (reply in listOf("Timer set for 10 minutes. I'll keep in mind that she's allergic to nuts.", "Timer set for 10 minutes, and noted that she's allergic to nuts.", "Timer set for 10 minutes and I'll keep her nut allergy in mind!")) {
            assertEquals("$she\n\nTimer set for 10 minutes.", replyTo("Set a timer for ten minutes, she's allergic to nuts, keep that in mind", reply))
        }
        assertEquals("$she\n\nYour timer is set for 10 minutes.", replyTo("Start a timer for ten minutes. She's allergic to nuts, keep that in mind.".replace("She", "she"), "Noted, and your timer is set for 10 minutes."))
        // The model says it as well: it is shown once.
        assertEquals("$she\n\nTimer set.", replyTo("Set a timer for ten minutes and she's allergic to nuts, remember that", "Timer set. Sorry, that isn't saved."))
        // Only a claim: the timer's own confirmation is shown.
        every { kernelAIToolSet.actionSuccessTextInCurrentAttempt() } returns "Timer set for 10 minutes"
        assertEquals("$she\n\nTimer set for 10 minutes", replyTo("Set a timer for ten minutes and she's allergic to nuts, remember that", "Noted."))
        assertEquals("Timer set.", replyTo("Set a timer for ten minutes, please don't forget", "Timer set."))
        // #3418: a note that the model made up is no reply.
        assertEquals("Timer set for 10 minutes", replyTo("Set a timer for ten minutes", "[System: Timers have been set.]"))
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `the line asks for a name only when one is missing`() = runTest(dispatcher) {
        for (chat in listOf("she's vegan, remember that", "it needs oil, keep that in mind", "I owe her ten dollars, remember that", "Rosalind is here. He's loud, remember that.")) assertEquals(SAVE_NEEDS_NAME, replyTo(chat), chat)
        for (chat in listOf("the blue ones, keep that in mind", "the fridge, remember that")) assertEquals(SAVE_NOT_CLEAR, replyTo(chat), chat)
        assertEquals(SAVE_NOT_SUPPORTED, replyTo("keep that in mind"))
    }

    @Test
    fun `save this and a colon saves what follows, or says that it did not`() = runTest(dispatcher) {
        for ((chat, fact) in listOf(
            "Save this: I'm allergic to shellfish" to "Nick is allergic to shellfish",
            "save this for me: my sister lives in Nelson" to "Nick's sister lives in Nelson",
            "Remember this: the bins go out on Tuesday" to "The bins go out on Tuesday",
            "Please save this:\nRosalind is allergic to nuts" to "Rosalind is allergic to nuts",
            "Remember this. The spare key is under the blue pot." to "The spare key is under the blue pot",
            "Keep this in mind: I work nights" to "Nick works nights",
            "Save this, I'm left-handed" to "Nick is left-handed",
            "Can you save this: our lease ends in October" to "Our lease ends in October",
        )) {
            val reply = replyTo(chat)
            assertEquals(listOf(fact), saved, "$chat -> $reply")
        }
        assertEquals(SAVE_NEEDS_NAME, replyTo("Save this: she's allergic to nuts"))
        assertEquals(SAVE_NOT_CLEAR, replyTo("Save this: blue paint, two tins"))
        assertEquals(SAVE_NOT_SUPPORTED, replyTo("Save this:"))
        assertTrue(saved.isEmpty())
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
        assertEquals(SAVE_NEEDS_NAME, replyTo("Who wrote it? / Jandal: Rosalind lives in Nelson. / she's allergic to nuts, keep that in mind", outside = true))
        assertTrue(saved.isEmpty())
        // A code that the user asked to keep.
        replyTo("my gate code is 4821, keep that in mind")
        assertEquals(listOf("Nick's gate code is 4821"), saved)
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
