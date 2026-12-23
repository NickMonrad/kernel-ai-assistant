package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.natives.ForgetMemoryMatcher
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** #3006: what a request to forget says beside the forget. The router's own query is read, as the handler does. */
class ForgetNewStatementTest {
    private val router = QuickIntentRouter()

    private fun query(message: String): String {
        val intent = (router.route(message) as? RouteResult.RegexMatch)?.intent
        assertEquals("forget_memory", intent?.intentName, message)
        return intent!!.params.getValue("query")
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "forget that my dog is called Biscuit, he's called Max | my dog is called Biscuit | he's called Max",
            "Forget that my dog is called Biscuit. His name is Max now. | my dog is called Biscuit | His name is Max",
            "forget that my dog is called biscuit he's called max | my dog is called biscuit | he's called max",
            "forget that my dog is called biscuit his name is max now | my dog is called biscuit | his name is max",
            "forget that my dog is called Biscuit and he's called Max now, thanks mate | my dog is called Biscuit | he's called Max",
            "forget that my dog is called biscuit remember he's called max | my dog is called biscuit | he's called max",
            "forget my cat's name she's called Pearl | my cat's name | she's called Pearl",
            "Forget my old address. My new one is 5 Kea Street. | my old address | My new one is 5 Kea Street",
            "Forget that I live in Taupo, actually I live in Napier | I live in Taupo | actually I live in Napier",
            "Forget I'm allergic to peanuts. Turns out it's cashews. | I'm allergic to peanuts | Turns out it's cashews",
            "Can you forget that I'm vegan? I eat fish now. | I'm vegan | I eat fish",
            "Forget that my car is a Mazda, it's a Toyota | my car is a Mazda | it's a Toyota",
            "Forget that my sister lives in Nelson, Aroha lives in Gore | my sister lives in Nelson | Aroha lives in Gore",
            "Forget that I like tea but I love coffee | I like tea | I love coffee",
            "Stop remembering that I play netball. I play tennis now. | I play netball | I play tennis",
            "Forget my locker code. The new one is 4471. | my locker code | The new one is 4471",
            "Forget Mum's birthday. It's on 4 June. | Mum's birthday | It's on 4 June",
        ],
    )
    fun `a second statement is told apart from the forget`(message: String, forget: String, rest: String) {
        val query = query(message)
        assertEquals(forget, ForgetMemoryMatcher.clause(query))
        assertEquals(listOf(rest), ForgetMemoryMatcher.newStatements(query))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Forget that my dog is called Biscuit", "Forget that my dog is called Biscuit, thanks mate", "Forget that my dog is called Biscuit. Thanks!",
            "Forget that my dog is called Biscuit because he died", "Forget that my dog is called Biscuit, because that's not his name",
            "Forget that my dog is called Biscuit since he's called Max", "Forget that my dog is called Biscuit, that's wrong",
            "Forget that my dog is called Biscuit. It's not true.", "Forget that my dog is called Biscuit, it was a joke",
            "Forget that my dog is called Biscuit, you got it wrong", "Forget that my dog is called Biscuit, I made a mistake",
            "Forget Bubbles. She was my fish.", "Forget that my car is a Mazda, will you?", "Forget that my car is a Mazda. You're the best.",
            "Forget that my car is a Mazda. I don't need it anymore.", "Forget that my car is a Mazda. That would be great.",
            "Forget that my dog is called Biscuit. What's the weather?", "Please forget my shoe size. Cheers.", "Forget my wifi password. It's changed.",
            "Forget that I like cats, dogs and birds", "Forget that my mum and dad live in Taupo", "Forget that my neighbour thinks she's called Kate",
        ],
    )
    fun `thanks, a reason, a question and a remark are no second statement`(message: String) =
        assertEquals(emptyList<String>(), ForgetMemoryMatcher.newStatements(query(message)))

    /** "Remember" is a command of its own, so neither runs and the fixed line asks for one at a time. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "forget that my dog is called Biscuit and remember he's called Max", "Forget that my dog is called Biscuit, and remember that he's called Max",
            "Forget that my dog is called Biscuit. Remember he's called Max.", "Forget that my car is a Mazda and note that it's a Toyota",
            "Forget my old address and save that I live in Napier", "remember he's called Max and forget that he's called Biscuit",
        ],
    )
    fun `a forget joined to a remember runs neither`(message: String) {
        val result = router.route(message) as RouteResult.FallThrough
        assertTrue(ForgetWording.isJoined(message, result.frame == FallThroughFrame.UnsafeClauses, router::isDeviceCommand))
    }

    @Test
    fun `a long request does not stall the patterns`() {
        val long = listOf("called " + "a ".repeat(4000), "a. my " + "word ".repeat(3000), "a, " + "now ".repeat(3000), "name " + "he's called ".repeat(1000))
        assertTimeoutPreemptively(Duration.ofSeconds(5)) { long.forEach { ForgetMemoryMatcher.newStatements(it) } }
    }
}
