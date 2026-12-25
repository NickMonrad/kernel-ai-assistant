package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.natives.ForgetMemoryCandidate
import com.kernel.ai.core.skills.natives.ForgetMemoryMatcher
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** #3179: "forget the boat" asks about a saved memory only when one is about the boat. */
class ForgetTheThingTest {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        textBlock = """
Forget the boat | the boat | I have a boat called Kea
forget the boat. | the boat | Nick's boat is called Kea
Please forget the kayak | the kayak | My kayak is red
Can you forget the caravan? | the caravan | We own a caravan in Taupo
Forget about the piano | the piano | I play the piano
Jandal, forget the greenhouse | the greenhouse | I'm building a greenhouse
Forget the gate code | the gate code | My gate code is 7719
forget the knee injury | the knee injury | I have an old knee injury
Forget the book club | the book club | My book club meets on Tuesdays
Forget the pottery class please | the pottery class | I go to a pottery class
""",
    )
    fun `a thing that a memory is about is asked about`(message: String, thing: String, memory: String) {
        assertEquals(thing, ForgetWording.thing(message))
        assertTrue(ForgetMemoryMatcher.isAbout(thing, memory))
        val found = ForgetMemoryMatcher.coreMatches(thing, listOf(ForgetMemoryCandidate("1", memory, isCore = true)), setOf("nick"))
        assertEquals(listOf("1"), found.map { it.id })
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Forget it", "Forget the timer", "Forget the 7am alarm", "Forget the shopping list", "Forget the meeting", "Forget the last question",
            "Forget the whole thing", "Forget the wifi", "Don't forget the boat", "I want to forget the boat", "I always forget the boat", "Did you forget the boat?",
            "Forget the boat, tell me about the moa", "Forget the boat and play some music", "Set a timer and forget the boat", "Forget the reminder about the boat",
            "Remove the boat", "Forget", "Forget the", "",
        ],
    )
    fun `anything else is not such a request`(message: String) = assertNull(ForgetWording.thing(message))

    @ParameterizedTest
    @CsvSource(
        "the milk, I like oat milk", "the milk, I'm allergic to milk", "the bread, Nick bakes bread on Sundays", "the pasta, My favourite food is pasta",
        "the washing, I do washing on Mondays", "the boat, I have a car", "the red boat, I have a blue boat", "the rugby, I play rugby",
        // The word is only the first part of a longer noun.
        "the milk, I have a milk allergy", "the milk, Nick has a milk intolerance", "the egg, I have an egg allergy", "the dog, My dog allergy is bad",
        "the coffee, I have a coffee machine", "the bus, My bus stop is on Kea Street", "the gym, My gym membership number is 4417", "the boat, My boat's trailer is red",
    )
    fun `a memory that only has the word in it is not about the thing`(thing: String, memory: String) = assertFalse(ForgetMemoryMatcher.isAbout(thing, memory))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Forget the milk", "Forget the bread", "Forget the pasta", "Forget the washing", "Forget the lights", "Forget the traffic", "Forget the rain", "Forget the dishes",
            "Forget the movie", "Forget the gym", "Forget the bus", "Forget the rubbish", "Forget the coffee", "Forget the news", "Forget the football", "Forget the dessert",
            "Forget the timer", "Forget the meeting", "Forget the shopping list", "Forget it",
        ],
    )
    fun `everyday words keep their route`(message: String) = assertTrue(QuickIntentRouter().route(message) is QuickIntentRouter.RouteResult.FallThrough)
}
