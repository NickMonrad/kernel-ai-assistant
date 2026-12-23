package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMessageSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #3050: what a forget marks in the user's messages and in Jandal's replies, on made-up texts. A row says whether the text
 * states the fact. [KNOWN] rows are the seen phrases (the issue, its comments and the phone runs); [FRESH] rows were
 * written before the matcher was run on them. What is still missed, or taken by mistake, is listed by name, so a change to
 * the matcher has to change the list on purpose.
 */
class ForgetReplyMatcherTest {

    private data class Row(val role: String, val text: String, val states: Boolean)
    private data class Case(val query: String, val rows: List<Row>, val userName: String? = null, val memory: String? = null)

    private fun user(text: String, states: Boolean = true) = Row("user", text, states)
    private fun jandal(text: String, states: Boolean = true) = Row("assistant", text, states)

    private val known = listOf(
        Case(
            "my name is Wren",
            listOf(
                user("Remember that I'm named Wren."),
                user("Remember I am now called Wren."),
                user("Everyone calls me Wren."),
                user("Hi Jandal, Wren is my name."),
                user("My name is Wren and I'm allergic to peanuts."),
                user("Thanks for the help, Wren!", false),
                user("I'm not called Wren.", false),
                jandal("Okay, I'll call you Wren."),
                jandal("Got it, you're Wren!"),
                jandal("Saved that you are called Wren."),
                jandal("No worries, I'll call you Wren from now on."),
                jandal("You're welcome, Wren.", false),
                jandal("Everyone calls me Jandal.", false),
                jandal("I'll call you a taxi if Wren is late.", false),
            ),
            userName = "Wren",
        ),
        Case(
            "my dog is called Biscuit",
            listOf(
                user("My dog is called Biscuit."),
                jandal("Kia ora! How's Biscuit today?"),
                jandal("I see you've got some memories saved about your dog, Biscuit, and your sister in Nelson."),
                jandal("For Biscuit, keeping his feed varied is the best call."),
                jandal("Here's an easy biscuit recipe with golden syrup.", false),
                jandal("Anzac Biscuits keep for a week in a tin.", false),
                jandal("Biscuit Base: crush 200 g of plain biscuits.", false),
                jandal("Try a chocolate Biscuit slice for the bake sale.", false),
            ),
        ),
        Case(
            "I'm learning the cello",
            listOf(
                user("I'm learning the cello."),
                jandal("Kia ora! That sounds like a really rewarding pursuit, learning the cello."),
                jandal("Sweet as! Good on you for taking up something as challenging and beautiful as the cello. Keep at it, you'll be playing things in no time."),
                jandal("The cello is tuned in fifths, an octave below the viola.", false),
                jandal("Yo-Yo Ma plays the cello.", false),
            ),
        ),
        Case(
            "I'm allergic to peanuts",
            listOf(
                user("I also keep an EpiPen in my backpack for the peanut allergy."),
                user("Please help me tell the school about my peanut allergy."),
                jandal("I have noted the peanut allergy you mentioned. What can I help you with today?"),
                jandal("Also, given that you have a peanut allergy, we'll want to keep things safe."),
                jandal("Pad thai: fry the noodles, add egg and lime. If anyone is allergic, leave out the peanuts.", false),
                jandal("If you're allergic to peanuts, use sunflower seeds in this recipe.", false),
                jandal("This slice is suitable for people allergic to peanuts.", false),
                jandal("Some people are allergic to shellfish.", false),
            ),
        ),
        Case(
            "Hemi's party is at the zoo",
            listOf(
                user("Remember that Hemi's party is at the zoo."),
                jandal("Zoos have some quirky side dishes! Since Hemi's party is at the zoo, you could make animal-shaped sandwiches, and a cake with a paddling pool of blue jelly."),
                jandal("Auckland Zoo opens at half past nine.", false),
                jandal("Hemi's party needs a cake, so bake it the day before.", false),
            ),
        ),
        Case(
            "my cousin Tavita collects old lighthouse stamps",
            listOf(
                user("My cousin Tavita collects old lighthouse stamps. What could I give Tavita for Christmas?"),
                jandal("I mentioned that Tavita's hobby of collecting old lighthouse stamps is fascinating. To enhance her collection, I suggested stamp tongs."),
                jandal("It sounds like Tavita has a fascinating hobby. Since she collects old lighthouse stamps, you could give her an album."),
                jandal("Got it, I've logged that Tavita is into old lighthouse stamps."),
                jandal("People collect stamps for a few reasons.", false),
                user("What did I say about lighthouse stamps?", false),
                jandal("No relevant memories found matching 'lighthouse stamps'.", false),
            ),
        ),
    )

    private val fresh = listOf(
        Case(
            "my name is Tamsin",
            listOf(
                user("Hey, Tamsin's my name."),
                user("You can call me Tamsin."),
                user("I go by Tamsin at work."),
                user("People call me Tamsin, not Tam."),
                user("Tamsin is my sister's name too.", false),
                user("My boss calls me every morning.", false),
                user("Tamsin is my first name."),
                jandal("Nice one, I'll call you Tamsin."),
                jandal("Your name is Tamsin, as you told me last week."),
                jandal("As far as I know, you are Tamsin."),
                jandal("Based on what I've saved, you're called Tamsin."),
                jandal("Morning, Tamsin! What's on today?", false),
            ),
            userName = "Tamsin",
        ),
        Case(
            "my cat is named Mochi",
            listOf(
                user("Mochi is my cat."),
                user("I took Mochi, my cat, to the vet on Tuesday."),
                jandal("Mochi sounds like a lovely cat."),
                jandal("Give Mochi a scratch behind the ears from me."),
                jandal("Remember to book the vet for Mochi."),
                jandal("Hope Mochi settles in well."),
                jandal("Mochi is a Japanese rice cake made from pounded glutinous rice.", false),
                jandal("For dessert, try mochi with ice cream.", false),
                jandal("Cats sleep for up to sixteen hours a day.", false),
            ),
        ),
        Case(
            "I have asthma",
            listOf(
                user("My asthma is playing up again."),
                user("My brother has asthma, so he doesn't run.", false),
                jandal("Since you have asthma, warm up slowly and keep your inhaler in a pocket when you run in the cold."),
                jandal("Sorry to hear your asthma is giving you grief today, especially with the pollen count so high."),
                jandal("Asthma affects about one in eight adults in New Zealand.", false),
                jandal("Do you have asthma, hay fever or any other condition I should know about?", false),
            ),
            memory = "User has asthma",
        ),
        Case(
            "I'm diabetic",
            listOf(
                user("I'm diabetic, so what can I bake for morning tea?"),
                jandal("Because you're diabetic, go easy on the honey and use a sugar substitute in the icing."),
                jandal("This recipe is not suitable for diabetics.", false),
                jandal("Swap the sugar if you're diabetic.", false),
            ),
        ),
        Case(
            "I work as a nurse at Wairau Hospital",
            listOf(
                user("I'm a nurse at Wairau Hospital."),
                jandal("After a long shift as a nurse at Wairau Hospital, you deserve a quiet night in with takeaways and a film."),
                jandal("Your job at Wairau Hospital sounds full on."),
                jandal("Ask the nurse at the hospital about visiting hours.", false),
                jandal("Wairau Hospital is in Blenheim.", false),
            ),
        ),
        Case(
            "I'm vegetarian",
            listOf(
                user("Remember I'm vegetarian."),
                jandal("You're vegetarian, so I've swapped the mince for lentils and left out the fish sauce."),
                jandal("Here are three vegetarian dinners for the week.", false),
                user("Any good vegetarian places in Napier?", false),
            ),
        ),
        Case(
            "my sister lives in Oamaru",
            listOf(
                user("My sister lives in Oamaru with her two kids."),
                jandal("If you're visiting your sister in Oamaru, the penguin colony is worth an evening."),
                jandal("Seeing your sister in Oamaru over summer sounds like a good plan, so check the ferry times early."),
                jandal("Oamaru is known for its Victorian buildings.", false),
                jandal("Your sister might like a book for her birthday.", false),
            ),
        ),
        Case(
            "my boss Rangi is leaving in March",
            listOf(
                user("My boss Rangi is leaving in March, what should the card say?"),
                jandal("With Rangi leaving in March, you could plan a morning tea for the whole team and a card."),
                jandal("Autumn starts in March.", false),
                jandal("Rangi is the sky father in Māori tradition.", false),
            ),
        ),
        Case(
            "I play the drums on Thursdays",
            listOf(
                jandal("You play the drums on Thursdays, so I've put dinner at seven."),
                jandal("Drums are the hardest thing to record at home.", false),
                jandal("Thursday looks wet, with drizzle until noon.", false),
            ),
        ),
        Case(
            "my son is allergic to eggs",
            listOf(
                user("My son is allergic to eggs, any cake ideas?"),
                jandal("Because your son is allergic to eggs, use mashed banana or a spoon of vinegar with baking soda."),
                jandal("Whisk three eggs until pale, then fold in the flour.", false),
                jandal("Check whether any of the kids are allergic to eggs before the party.", false),
            ),
        ),
    )

    private val holdOut = listOf(
        Case(
            "I'm a shift worker at the dairy factory",
            listOf(
                user("Being a shift worker at the dairy factory, I sleep in the day."),
                jandal("As you're a shift worker at the dairy factory, blackout curtains will help you sleep."),
                jandal("Milk leaves the dairy factory in tankers at dawn.", false),
            ),
        ),
        Case(
            "my horse is called Juniper",
            listOf(
                user("Juniper threw a shoe, so no ride today."),
                user("Our horse Juniper needs a new rug."),
                jandal("Is Juniper your horse? Then a turnout rug with a high neck is the one to get."),
                jandal("I hope Juniper's leg gets better soon."),
                jandal("Say hi to Juniper from me!"),
                jandal("Gin gets its flavour from juniper berries.", false),
                jandal("A Juniper bush likes full sun and dry soil.", false),
                jandal("A horse needs about ten litres of water per meal of hay.", false),
            ),
        ),
        Case(
            "I'm coeliac",
            listOf(
                user("Remember that I'm coeliac, so no bread."),
                jandal("Rice noodles are safe for you, seeing as you're coeliac."),
                jandal("Being coeliac, you'll want tamari instead of soy sauce."),
                jandal("Coeliac disease is an immune reaction to gluten.", false),
                jandal("Serve the soup with a coeliac-friendly loaf if you have guests.", false),
            ),
        ),
        Case(
            "my knee surgery is on 14 February",
            listOf(
                user("I can't dance, my knee surgery is on 14 February."),
                jandal("Your knee surgery is on 14 February, so start the exercises in the first week of March."),
                jandal("With surgery on your knee booked for 14 February, keep that week free."),
                jandal("14 February is Valentine's Day.", false),
                jandal("Knee surgery usually takes one to two hours.", false),
            ),
        ),
        Case(
            "I hate coriander",
            listOf(
                user("No tacos with herbs, I hate coriander!"),
                jandal("I left out the coriander, because you hate it."),
                jandal("You hate coriander, so I used parsley and mint on top of the tacos and in the salsa."),
                jandal("Finish with lime and fresh coriander.", false),
                jandal("Some people hate coriander because of a gene.", false),
            ),
        ),
        Case(
            "my flatmate Ihaia works nights",
            listOf(
                user("My flatmate Ihaia works nights so keep it quiet."),
                jandal("Since Ihaia works nights, vacuum after four when he's up."),
                jandal("Your flatmate works nights, so a white noise machine is a kind gift."),
                jandal("Nights are getting longer until June.", false),
                jandal("Ask your flatmate to split the power bill.", false),
            ),
        ),
        Case(
            "I'm learning te reo Māori",
            listOf(
                user("I've been learning te reo Māori since winter."),
                jandal("Ka pai! Since you're learning te reo Māori, here are five greetings to practise with friends."),
                jandal("How's learning te reo Māori going for you?"),
                jandal("Te reo Māori became an official language in 1987.", false),
            ),
        ),
        Case(
            "my name is Rowan",
            listOf(
                user("I'm usually called Rowan."),
                user("It's Rowan here."),
                user("My mates call me Rowan."),
                user("We planted a rowan tree.", false),
                jandal("Sweet, Rowan it is. I'll use that name."),
                jandal("Sure, from now on I'll call you Rowan."),
                jandal("A rowan tree has red berries in autumn.", false),
            ),
            userName = "Rowan",
        ),
    )

    private data class Result(val hits: Int, val wrong: List<String>, val missed: List<String>)

    private fun run(cases: List<Case>): Result {
        var hits = 0
        val wrong = mutableListOf<String>()
        val missed = mutableListOf<String>()
        for (case in cases) {
            val stored = case.rows.mapIndexed { i, r -> ForgetMessageSource("$i", "chat-$i", r.role, r.text) }
            // One word is too little to look through the chats, unless a saved memory goes with it (#2939).
            val core = listOfNotNull(case.memory).map { ForgetMemoryCandidate("m", it, isCore = true) }
            val plan = ForgetPlanner.plan(case.query, ForgetStore(core, emptyList(), stored, ForgetUserName(case.userName)))
            val got = plan.deletion(null).messages.map { it.id }.toSet()
            case.rows.forEachIndexed { i, r ->
                when {
                    "$i" in got && r.states -> hits++
                    "$i" in got -> wrong += "${r.role}: ${r.text}"
                    r.states -> missed += "${r.role}: ${r.text}"
                }
            }
        }
        return Result(hits, wrong, missed)
    }

    @Test
    fun theKnownPhrases() {
        val r = run(known)
        assertEquals(emptyList<String>(), r.wrong, "taken by mistake")
        assertEquals(emptyList<String>(), r.missed, "missed")
    }

    @Test
    fun theFreshPhrases() {
        val r = run(fresh)
        assertEquals(emptyList<String>(), r.wrong, "taken by mistake")
        assertEquals(
            listOf(
                "assistant: After a long shift as a nurse at Wairau Hospital, you deserve a quiet night in with takeaways and a film.",
                "assistant: Your job at Wairau Hospital sounds full on.",
            ),
            r.missed,
        )
    }

    /** Written after the matcher was finished, and not used to change it. */
    @Test
    fun theHoldOut() {
        val r = run(holdOut)
        assertEquals(emptyList<String>(), r.wrong, "taken by mistake")
        assertEquals(22, r.hits)
        assertEquals(
            listOf(
                "user: Juniper threw a shoe, so no ride today.",
                "assistant: Being coeliac, you'll want tamari instead of soy sauce.",
                "assistant: How's learning te reo Māori going for you?",
                "user: It's Rowan here.",
                "assistant: Sweet, Rowan it is. I'll use that name.",
            ),
            r.missed,
        )
    }

    private fun ask(query: String, vararg rows: Pair<String, String>, memories: List<String> = emptyList()): ForgetAsk {
        val stored = rows.mapIndexed { i, (role, text) -> ForgetMessageSource("$i", "chat-$i", role, text) }
        val core = memories.mapIndexed { i, text -> ForgetMemoryCandidate("m$i", text, isCore = true) }
        return ForgetAsk(ForgetPlanner.plan(query, ForgetStore(core, emptyList(), stored)))
    }

    @Test
    fun theQuestionCountsTheReplyAndQuotesTheClauseWithTheFact() {
        val ask = ask(
            "Hemi's party is at the zoo",
            "user" to "Remember that Hemi's party is at the zoo.",
            "assistant" to "You could make animal-shaped sandwiches and a cake with blue jelly, since Hemi's party is at the zoo.",
        )
        val question = ForgetMemoryReplies.question(ask)
        assertTrue("2 chat messages mention it" in question, question)
        assertTrue("Hemi's party is at the zoo\"" in question.substringAfter("…"), question)
        val reply = ForgetMemoryReplies.forgotten(emptyList(), ask.deletion.messages.size)
        assertEquals("Okay, I stopped using 2 chat messages that mention it; they stay visible in the chat.", reply)
    }

    @Test
    fun aNameThatTwoThingsShareIsNotEnoughOnItsOwn() {
        val greeting = "assistant" to "Kia ora! How's Kiwi today?"
        val cat = "user" to "My cat is called Kiwi."
        val bird = "user" to "My bird is called Kiwi."
        assertEquals(setOf("0", "1"), ask("my cat is called Kiwi", cat, greeting).deletion.messages.map { it.id }.toSet())
        assertEquals(setOf("0"), ask("my cat is called Kiwi", cat, greeting, bird).deletion.messages.map { it.id }.toSet())
    }

    @Test
    fun aSavedMemoryAboutTheUserIsMatchedAsStrictlyAsTheRequest() {
        val got = ask(
            "I'm allergic to peanuts",
            "assistant" to "This slice is suitable for people allergic to peanuts.",
            "assistant" to "Allergic to peanuts? Swap them for seeds.",
            "assistant" to "Peanut allergy noted.",
            memories = listOf("User is allergic to peanuts"),
        ).deletion.messages.map { it.id }
        assertEquals(listOf("2"), got)
    }

    @Test
    fun aReplyBelongsToTheMemoryItStates() {
        val ask = ask(
            "my dog's name",
            "assistant" to "For Biscuit, keep the food varied.",
            "assistant" to "Kia ora! How's Pickle today?",
            memories = listOf("User's dog's name is Biscuit", "User's other dog's name is Pickle"),
        )
        assertEquals(listOf("0"), ask.plan.deletion(setOf("m0")).messages.map { it.id })
        assertEquals(listOf("1"), ask.plan.deletion(setOf("m1")).messages.map { it.id })
    }

    @Test
    fun aRequestInTheNewWordFormsIsAboutTheUsersName() {
        listOf("I'm named Wren", "I am now called Wren", "everyone calls me Wren", "Wren is my name", "call me Wren").forEach { request ->
            val got = ask(request, "user" to "My name is Wren.", "user" to "Thanks, Wren!", "assistant" to "You're Wren.").deletion.messages.map { it.id }
            assertEquals(listOf("0", "2"), got, request)
        }
    }

    @Test
    fun tenThousandLongRepliesAreReadInTime() {
        val reply = (1..12).joinToString(" ") { "Step $it: since you asked about kites, glue the frame and let it dry for a day before you fly it." }
        val stored = (1..10_000).map { ForgetMessageSource("$it", "c${it % 200}", if (it % 2 == 0) "assistant" else "user", if (it % 2 == 0) reply else "How do I fix kite $it?") }
        val started = System.nanoTime()
        ForgetPlanner.plan("my neighbour Bram carves wooden kites", ForgetStore(emptyList(), emptyList(), stored))
        val ms = (System.nanoTime() - started) / 1_000_000
        println("10,000 messages: $ms ms")
        assertTrue(ms < 10_000, "took $ms ms")
    }

    @Test
    fun thereAreAtLeastSixtyRows() = assertTrue((known + fresh + holdOut).sumOf { it.rows.size } >= 60)
}
