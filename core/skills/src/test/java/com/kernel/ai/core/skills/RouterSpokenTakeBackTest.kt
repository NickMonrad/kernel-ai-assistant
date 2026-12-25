package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2956: speech has no full stops. A take-back at its end counts only when it can be no part of the fact. */
class RouterSpokenTakeBackTest {

    private val router = QuickIntentRouter()

    /** The whole text after "remember" is one memory, as before, and nothing else happens. */
    private fun assertWhole(content: String) {
        val result = router.route("remember $content") as? RouteResult.RegexMatch
        assertEquals("save_memory", result?.intent?.intentName, content)
        assertEquals(content, result?.intent?.params?.get("content"), content)
    }

    @Test
    fun `a take-back that names the save keeps nothing`() {
        for (back in listOf("actually don't save that", "no don't save that", "actually no don't save that", "actually don\u2019t save that", "wait don't remember that")) {
            for (fact in listOf("my dog is called max", "my gate code is 7719", "i parked on level 3", "nan can't eat nuts")) {
                for (join in listOf(" ", ", ")) {
                    val result = router.route("remember $fact$join$back") as? RouteResult.Clauses
                    assertEquals(fact, result?.takenBack, "$fact$join$back")
                    assertTrue(result!!.clauses.isEmpty() && result.handOff == null, "$fact$join$back")
                }
            }
        }
        for (said in listOf("my gate code is 7719 don't save that", "my dog is called max, don't save that", "my dog is called max, no, don't save it", "my dog is called max, actually never mind", "my dog is called max, wait, scrap that")) {
            assertTrue((router.route("remember $said") as? RouteResult.Clauses)?.takenBack != null, said)
        }
    }

    @Test
    fun `words that may belong to the fact stay in it`() {
        listOf(
            // The fact, a name or a title may hold these words.
            "mum likes the song never mind", "my dog is called max oh never mind", "my dog is called max never mind", "my dog is called max, never mind", "the band is called never mind",
            "my motto is never mind the weather", "the password hint is never mind", "my favourite song is hello, actually never mind", "the album is called hello, wait never mind",
            "my favourite line is \"i'm sorry, actually never mind\"", "mum said dinner is at 6, actually never mind", "tama told me his code is 7719 no don't save that",
            // About the thing.
            "the milk is off don't save it", "the milk is off, don't save it", "the milk is off don't keep it", "the kids are little they don't remember that", "the twins were babies my parents actually don't remember that",
            // It doesn't end the message, or the fact isn't finished.
            "my dog is called max don't save that remember my cat is called tom", "my dog is called actually don't save that",
        ).forEach { assertWhole(it) }
    }

    /** #2986 is not in here: where a question or a call for help starts can't be told, so speech is saved whole. */
    @Test
    fun `other speech is saved whole`() {
        listOf(
            "my sister lives in nelson what should i cook for dinner", "my gate code is 7719 i've fallen", "my gate code is 7719 i need an ambulance", "my nan needs help",
            "my gate code is 7719 turn on the torch", "tama can't swim he's drowning in work", "my favourite song is where is the love",
        ).forEach { assertWhole(it) }
    }

    @Test
    fun `no remember request, no change`() {
        for (said in listOf("i can't remember my code actually don't save that", "don't remember my flight is at 6 actually don't save that", "i remember my dog max actually don't save that", "do you remember my dog is max no don't save that")) {
            assertNull(SpokenTakeBack.withStop(said), said)
        }
    }

    @Test
    fun `long speech is read fast`() {
        val started = System.nanoTime()
        for (unit in listOf("is ", "i ", "my ", "remember ", "no, ", "don't save that ", "actually, ")) {
            for (times in listOf(5_000, 360 / unit.length)) SpokenTakeBack.withStop("remember my gate code is 7719 " + unit.repeat(times))
        }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
    }
}
