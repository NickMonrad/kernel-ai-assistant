package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2986: speech has no full stops. What is said after a whole fact is answered, and a take-back takes the fact back. */
class RouterSpokenRememberTest {

    private val router = QuickIntentRouter()

    private fun saves(result: RouteResult): List<String> = when (result) {
        is RouteResult.Clauses -> result.clauses.flatMap { saves(it.result) }
        is RouteResult.RegexMatch -> listOfNotNull(result.intent.params["content"].takeIf { result.intent.intentName == "save_memory" })
        else -> emptyList()
    }

    private fun handOff(result: RouteResult) = (result as? RouteResult.Clauses)?.handOff?.handOff

    /** The whole text after "remember" is one memory, as before, and nothing else happens. */
    private fun assertWhole(content: String, head: String = "remember ") {
        val result = router.route(head + content)
        assertTrue(result is RouteResult.RegexMatch, "$content: $result")
        assertEquals(listOf(content), saves(result).map { it.replace(". ", " ") }, content)
    }

    @Test
    fun `a question after the fact is answered, and is not in the memory`() {
        val fact = "my sister lives in nelson"
        for (asked in listOf(
            "what should i cook for dinner", "how far is it to picton", "can you tell me a joke", "what's for dinner", "why is the sky blue",
            "is there a cafe near here", "any ideas for dinner", "how much water should i drink", "should i ring her tonight",
        )) {
            for (joined in listOf("remember $fact $asked", "hey jandal remember $fact $asked", "remember $fact, $asked")) {
                val result = router.route(joined)
                assertEquals(listOf(fact), saves(result), joined)
                assertEquals(asked, handOff(result), joined)
                assertEquals(joined, (result as RouteResult.Clauses).input)
            }
        }
        assertEquals("what's for dinner", handOff(router.route("remember that $fact what's for dinner")))
        val time = router.route("remember my flight is at 6 what time is it") as RouteResult.Clauses
        assertEquals(listOf("my flight is at 6"), saves(time))
        assertEquals("get_time", (time.clauses.last().result as RouteResult.RegexMatch).intent.intentName)
    }

    @Test
    fun `a call for help after the fact is heard`() {
        for (said in listOf("i've fallen", "ive fallen", "i have fallen", "my chest hurts", "he's not breathing", "she's having a seizure", "help", "help me")) {
            val result = router.route("remember my gate code is 7719 $said")
            assertEquals(said, handOff(result), said)
            assertTrue(saves(result).single().startsWith("my gate code is 7719"), said)
        }
        for (said in listOf("call 111", "i need an ambulance", "i've fallen call 111")) {
            assertTrue((router.route("remember my gate code is 7719 $said") as RouteResult.Clauses).emergencyCall != null, said)
        }
        assertEquals("i've fallen. can you help", handOff(router.route("remember my gate code is 7719 i've fallen can you help")))
    }

    @Test
    fun `a spoken take-back keeps nothing`() {
        for (back in listOf(
            "actually don't save that", "no don't save that", "don't save that", "never mind", "actually no don't save it", "scrap that", "forget i said that",
            "actually don\u2019t remember that",
        )) {
            for (fact in listOf("my dog is called max", "my gate code is 7719", "i parked on level 3", "nan can't eat nuts")) {
                for (join in listOf(" ", ", ")) {
                    val result = router.route("remember $fact$join$back") as? RouteResult.Clauses
                    assertEquals(fact, result?.takenBack, "$fact$join$back")
                    assertTrue(result!!.clauses.isEmpty() && result.handOff == null, "$fact$join$back")
                }
            }
        }
        val fell = router.route("remember my gate code is 7719 no don't save that i've fallen") as RouteResult.Clauses
        assertEquals("my gate code is 7719", fell.takenBack)
        assertEquals("i've fallen", fell.handOff?.handOff)
    }

    @Test
    fun `a fact that only sounds like two sentences stays whole`() {
        listOf(
            "my favourite song is where is the love", "the song is called where are you now", "my favourite movie is what we do in the shadows", "the book is called can you keep a secret",
            "the wifi password is what do you want", "the band is called never mind", "my motto is never mind the weather", "the password hint is never mind",
            "tama asked what is the plan for friday", "the boss wants to know when is the party", "mum said she is coming on friday", "mum said her chest hurts when it's cold",
            "when the alarm goes off i have to leave", "where the spare key is", "i can't eat satay, i'm allergic to nuts", "my nan needs help", "my nan needs help getting up",
            "i was told he is not breathing well at night", "tama likes the song help me make it", "the milk is off don't keep it", "we never mind the noise",
            "the lifeline number is on the fridge", "my cousin is the one who is a vet", "my flatmate will do the bins if i can't",
        ).forEach { assertWhole(it) }
    }

    /** What follows is part of the fact, or can't be kept once it is cut off, so it is not cut off. */
    @Test
    fun `no words of the fact are lost`() {
        listOf(
            "my boss is away until monday i need to call her then", "the landlord is coming on tuesday we have to clean the house",
            "i lent tama the drill he said he will bring it back", "koro takes his pills at 8 he can't have grapefruit",
        ).forEach { assertWhole(it) }
        assertEquals("what else do i need", handOff(router.route("remember the recipe is flour eggs milk what else do i need")))
        assertWhole("the shop is on main street what size shoes do i need")
    }

    /** A command in the words of a memory never runs (owner, 18 Dec 2026), and only a stop or "and" makes it a request of its own. */
    @Test
    fun `an unpunctuated command stays in the memory and does not run`() {
        for (command in listOf("turn on the torch", "set a timer for 5 minutes", "text mum i'm late")) {
            val result = router.route("remember my gate code is 7719 $command")
            assertEquals(1, saves(result).size, command)
            assertNull((result as? RouteResult.Clauses)?.clauses?.getOrNull(1), command)
        }
    }

    @Test
    fun `no remember request, no change`() {
        for (said in listOf(
            "my sister lives in nelson what should i cook for dinner", "do you remember what time my flight is", "i can't remember my code what should i do",
            "don't remember my flight is at 6 what time is it", "remember when we went to taupo what was that cafe called", "i remember my dog max never mind",
        )) {
            assertNull(SpokenRemember.withStops(said), said)
        }
    }

    @Test
    fun `long speech is read fast`() {
        val started = System.nanoTime()
        for (unit in listOf("is ", "i ", "what is ", "my ", "remember ", "no, ", "help ", "i've ")) {
            SpokenRemember.withStops("remember my gate code is 7719 " + unit.repeat(5_000))
            SpokenRemember.withStops("remember my gate code is 7719 " + unit.repeat(360 / unit.length))
        }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
    }
}
