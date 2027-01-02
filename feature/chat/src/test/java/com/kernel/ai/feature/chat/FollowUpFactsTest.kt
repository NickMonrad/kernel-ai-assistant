package com.kernel.ai.feature.chat

import com.kernel.ai.core.memory.repository.MemorySearchResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** #3401: which found facts go in front of a question that points back. All names and facts are made up. */
class FollowUpFactsTest {
    private fun kept(fact: String, question: String, vararg lastExchange: String, userName: String? = "Barnaby", term: String = ""): Boolean {
        val result = MemorySearchResult(id = "1", content = if (term.isEmpty()) fact else "", source = if (term.isEmpty()) "core" else "kiwi", score = 0.3f, term = term, definition = if (term.isEmpty()) "" else fact)
        return checkNotNull(followUpFactFilter(question, lastExchange.toList(), userName)) { "$question does not point back" }(result)
    }

    private val sister = "Barnaby's sister Moe lives in Napier"

    @Test
    fun `a fact about someone else is left out`() {
        assertFalse(kept(sister, "When was she born?", "Who wrote Pride and Prejudice?", "Kia ora Barnaby, Jane Austen wrote it."))
        assertFalse(kept(sister, "How many people live there?", "What's the capital of France?", "Kia ora. The capital of France is Paris."))
    }

    @Test
    fun `a fact about the person who was just named stays`() {
        val exchange = arrayOf("Who is Katie?", "Katie is your neighbour.")
        assertTrue(kept("Katie lives in Timaru", "Where does she live?", *exchange))
        assertTrue(kept("Katie's job is teaching", "What does she do?", *exchange))
        assertFalse(kept(sister, "Where does she live?", *exchange))
    }

    @Test
    fun `the name may be in the question or the reply only`() {
        assertTrue(kept("Tom has two daughters", "Does he have children?", "Where does my brother work?", "Your brother Tom works in Wellington."))
        assertTrue(kept("Barnaby's brother is called Tom", "How old is he?", "Where does my brother work?", "In Wellington."))
    }

    @Test
    fun `a fact that only the question's own words fit stays`() {
        assertTrue(kept("Barnaby's dentist is Dr Hall", "Is there a dentist there?", "What's the capital of France?", "Paris."))
        assertTrue(kept("Barnaby has an allergy to peanuts", "Does it have peanuts in it?", "How do I make satay?", "Fry the paste first."))
    }

    @Test
    fun `the user's own name does not count, and another person's does`() {
        val exchange = arrayOf("Who painted the Mona Lisa?", "Barnaby, it was Leonardo da Vinci.")
        assertFalse(kept("Barnaby likes gardening", "Where did he die?", *exchange))
        assertFalse(kept("Barnaby Reed's office is upstairs", "Where did he die?", "Who was Oliver Reed?", "Barnaby, an actor.", userName = "Barnaby Reed"))
        assertTrue(kept("Barnaby likes gardening", "Where did he live?", "Who is Barnaby?", "A neighbour.", userName = "Nia"))
        assertTrue(kept("Barnaby likes gardening", "Where did he live?", "Who is Barnaby?", "A neighbour.", userName = null))
    }

    @Test
    fun `everyday words, numbers and greetings do not count`() {
        assertFalse(kept("The user was born in 1990 and works at home", "When was she born?", "Who wrote Emma in 1815?", "Jane Austen."))
        assertFalse(kept("Barnaby parks in bay 12", "How old is he?", "What is 12 times 3?", "36."))
        assertFalse(kept("A friendly greeting", "How many people live there?", "What's the capital of France?", "Kia ora. Paris.", term = "Kia ora"))
        assertFalse(kept("Good morning", "How many people live there?", "What's the capital of France?", "Morena. Paris.", term = "Mōrena"))
    }

    @Test
    fun `macrons do not matter`() {
        assertTrue(kept("Mere teaches at Ōtaki College", "How far is it from there?", "Where is Otaki?", "North of Wellington."))
        assertTrue(kept("Hēmi has a boat", "Does he fish?", "Who is Hemi?", "Your cousin."))
        assertTrue(kept("Hemi has a boat", "Does he fish?", "Who is He\u0304mi?", "Your cousin."))
        assertEquals(setOf("whanau", "hangi"), contentWords("whānau hāngī", null))
    }

    @Test
    fun `possessives and plurals do not matter`() {
        assertTrue(kept("Katie’s car is red", "Where does she park?", "Who is Katie?", "A neighbour."))
        assertTrue(kept("Barnaby keeps the Jones' key", "Where do they live?", "Who are the Jones family?", "Your neighbours."))
        assertTrue(kept("James's birthday is 3 March", "How old is he?", "Who is James?", "Your uncle."))
        assertTrue(kept("Barnaby has two dogs", "Where does it sleep?", "My dog is ill", "Sorry to hear that."))
    }

    @Test
    fun `short names count and single letters do not`() {
        assertTrue(kept("Jo is a nurse", "Where does she work?", "Who is Jo?", "Your aunt."))
        assertTrue(kept("Will is a builder", "Where does he work?", "Who is Will?", "Your son."))
        assertFalse(kept("An energy drink", "Where is it from?", "What is vitamin C?", "A vitamin, like V to some.", term = "V"))
    }

    @Test
    fun `an NZ entry is compared by its title, not by its long text`() {
        val text = "New Zealand's answer to the virus, with closed borders and a country of five million in Paris and France"
        assertFalse(kept(text, "How many people live there?", "What's the capital of France?", "Paris.", term = "COVID-19 (The Team of 5 Million)"))
        assertTrue(kept("She led the petition for the vote", "When was she born?", "Who got women the vote?", "Kate Sheppard led it.", term = "Kate Sheppard"))
        assertTrue(kept("A steam oven in the ground", "How long does it take there?", "What is a hangi?", "A feast.", term = "Hāngī"))
    }

    /** Known limit: the question's own word fits the wrong person. Leaving the fact out would need to know who "she" is. */
    @Test
    fun `a relative named in the question keeps the user's own relative`() {
        assertTrue(kept(sister, "Did she have a sister?", "Who wrote Emma?", "Jane Austen."))
    }

    @Test
    fun `nothing is filtered on a first question or one that does not point back`() {
        assertNull(followUpFactFilter("When was she born?", emptyList(), "Barnaby"))
        assertNull(followUpFactFilter("Where does my sister live?", listOf("Who is Katie?", "Your neighbour."), "Barnaby"))
    }

    /** What the user may not eat or take must reach the model, and "I" or "my" says that the user's own facts matter. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "Can I eat it?", "Can I have it?", "Can I take it?", "What should I get her?", "Is it near where I live?", "Will it fit in my car?",
            "Is it mine?", "Would he like me?", "Can we go there?", "Is it far from us?", "Did they see our house?", "Is it ours?", "Do you think I’m like her?",
            "Can she eat it?", "can he drink it", "Is it safe for her?", "Is she allergic to it?", "Does he have an allergy?", "Does she have any allergies?",
            "Can she have it?", "Can he take it?", "Could she have them?", "What can she take for it?",
        ],
    )
    fun `a question about the user, food, medicine or safety gets every found fact`(question: String) {
        assertTrue(pointsBack(question))
        assertNull(followUpFactFilter(question, listOf("What is paella?", "A Spanish rice dish."), "Barnaby"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "When was she born?", "How many people live there?", "Where did he die?", "What else did he write?", "How old is he?",
            "How long does it take there?", "Did she have children?", "Is it in the same theatre?", "Was he mean to them?",
        ],
    )
    fun `other questions that point back are still filtered`(question: String) =
        assertFalse(kept(sister, question, "Who wrote Emma?", "Jane Austen."))

    @Test
    fun `a food or safety question that refers to something needs the last exchange`() {
        listOf("Can I eat it?", "Can she have those?", "Is this safe?", "what happens if I eat it", "Can he drink that?", "Is she allergic?")
            .forEach { assertTrue(refersToFoodOrSafety(it), it) }
        listOf("Can I eat shellfish?", "What can I drink?", "When was she born?", "Is it near where I live?", "Can I eat it ".repeat(9))
            .forEach { assertFalse(refersToFoodOrSafety(it), it) }
    }

    /** Known limit: nothing in the fact links Mia to the daughter. */
    @Test
    fun `a fact that does not say who the named person is can be left out`() {
        val exchange = arrayOf("My daughter starts school soon", "How exciting!")
        assertFalse(kept("Mia's birthday is 4 May", "How old is she?", *exchange))
        assertTrue(kept("Barnaby's daughter Mia was born on 4 May", "How old is she?", *exchange))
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
}
