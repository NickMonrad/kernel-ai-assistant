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

    private fun intents(result: RouteResult?): List<String> = when (result) {
        is RouteResult.Clauses -> result.clauses.flatMap { intents(it.result) }
        is RouteResult.RegexMatch -> listOf(result.intent.intentName)
        else -> emptyList()
    }

    /** Batch 15-7: another sentence beside it made the fact a save again, the code included. */
    @Test
    fun `a fact that is taken back beside a command is left out, and the command runs`() {
        val facts = mapOf(
            "Remember my sister is vegan" to "my sister is vegan", "Remember my gate code is 7719" to "my gate code is 7719", "Remember to call the vet" to "call the vet",
            "Note that my nephew likes trucks" to "my nephew likes trucks", "Don't forget nan can't eat nuts" to "nan can't eat nuts", "Remember Mum's birthday is 3 March" to "Mum's birthday is 3 March",
        )
        val commands = mapOf("Egg timer, 6 minutes." to "set_timer", "Set a timer for 6 minutes." to "set_timer", "Set an alarm for 7am." to "set_alarm", "Turn on the torch." to "toggle_flashlight_on")
        for ((fact, kept) in facts) for ((command, intent) in commands) {
            for (said in listOf("$fact, actually don't save that. $command", "$command $fact, actually don't save that.", "$fact. Actually, don't save that. $command", "$command $fact. Don't save that.")) {
                val result = router.route(said) as? RouteResult.Clauses
                assertEquals(listOf(intent), intents(result), said)
                assertEquals(kept, result?.takenBack, said)
                assertTrue(result!!.handOff == null && "don't save that" in result.skipped && result.input == said, "$said: $result")
            }
        }
    }

    @Test
    fun `only the fact that is taken back is left out`() {
        fun saved(result: RouteResult) = (result as RouteResult.Clauses).clauses.mapNotNull { (it.result as? RouteResult.RegexMatch)?.intent?.params?.get("content") }
        for (said in listOf(
            "Remember my sister is vegan, actually don't save that. Remember my cat is called Tom.", "Remember my cat is called Tom. Remember my sister is vegan, actually don't save that.",
            "Remember my cat is called Tom. Remember my sister is vegan. Don't save that. Egg timer, 6 minutes.",
        )) assertEquals(listOf("my cat is called Tom"), saved(router.route(said)), said)
        // The question is still answered, by a model that may not save.
        val asked = router.route("Remember my sister is vegan, actually don't save that. What should I cook for dinner?") as RouteResult.Clauses
        assertTrue(asked.clauses.isEmpty() && asked.handOff?.handOff == "What should I cook for dinner?", "$asked")
        val thanked = router.route("Remember my sister is vegan, actually don't save that. Thanks.") as RouteResult.Clauses
        assertTrue(thanked.clauses.isEmpty() && thanked.handOff == null && thanked.takenBack == "my sister is vegan", "$thanked")
        assertEquals(listOf("set_timer"), intents(router.route("Set a timer for 6 minutes and remember my gate code is 7719, no don't save that.")))
    }

    /** The plain form may be about every command before it (#3007), and in the others it can't be told what is not to be saved. */
    @Test
    fun `an unclear take-back beside a command does nothing`() {
        for (said in listOf(
            "Delete all my alarms. Remember my sister is vegan. Never mind.", "Call Mum. Note that my sister is vegan. Scrap that.", "Egg timer, 6 minutes. Remember my sister is vegan. Never mind.",
            "Remember my sister is vegan, actually don't save that. Egg timer, 6 minutes. Never mind.", "Note that my sister is vegan, actually don't save that. Text Sarah I'm late. Don't bother.",
            "Delete all my alarms. Remember my gate code is 7719. Actually no, don't.", "Add milk to my list. Don't save that. Egg timer, 6 minutes.",
            "Remind me to call mum at 5pm. Don't save that. Egg timer, 6 minutes.", "Remember to tell mum I'm late, no don't save that. Egg timer, 6 minutes.",
        )) assertEquals(QuickIntentRouter.NOTHING_DONE_REPLY, (router.route(said) as? RouteResult.Clauses)?.replyOnly ?: QuickIntentRouter.NOTHING_DONE_REPLY.takeIf { router.route(said) is RouteResult.FallThrough }, said)
    }

    /** Whatever the rules above miss: a save that still holds its own take-back never runs, and the reply says that nothing was done. */
    @Test
    fun `a save that still holds a take-back is refused`() {
        for (said in listOf(
            // More than one.
            "Remember my sister is vegan, actually don't save that. Remember my gate code is 7719, actually don't save that.",
            // Joined to a command, after one, and with the thing named.
            "Remember my gate code is 7719, actually don't save that and set an alarm for 7am.", "Remember to buy milk, actually don't save that and set an alarm for 7am.",
            "Set an alarm for 7am and remember my gate code is 7719. Don't save that.",
            "Turn on the torch. Make a note that my gate code is 7719, actually don't save that.",
            "Remember my gate code is 7719. Set an alarm for 7am. Don't save the code.", "Set a timer for 6 minutes. Remember my gate code is 7719. Don't save my code.",
        )) assertEquals(QuickIntentRouter.NOTHING_DONE_REPLY, (router.route(said) as? RouteResult.Clauses)?.replyOnly, "$said: ${router.route(said)}")
        // The model reads the rest, and nothing is saved.
        assertTrue(intents(router.route("Remember my sister is vegan. Don't save that. Remember my gate code is 7719. Don't save that. Set a timer for 6 minutes.")).isEmpty())
    }

    @Test
    fun `a refused message with a question or a danger in it goes to the model`() {
        for (rest in listOf("What should I cook for dinner?", "My baby is choking.")) {
            val said = "Remember my sister is vegan. Don't save that. Remember my gate code is 7719. Don't save that. $rest"
            val result = router.route(said)
            val toModel = (result as? RouteResult.Clauses)?.handOff?.handOff ?: (result as? RouteResult.FallThrough)?.input
            assertTrue(rest in toModel.orEmpty() && intents(result).isEmpty(), "$said: $result")
        }
    }

    @Test
    fun `facts that only mention saving are saved beside a command`() {
        for (fact in listOf(
            "to never save that file as a PDF", "the rule is never save that file as a PDF", "my boss hates it when people don't save that report", "mum said don't save that",
            "my favourite line is \"actually don't save that and run\"",
        )) {
            assertEquals(listOf("set_timer"), intents(router.route("Remember $fact. Set a timer for 6 minutes.")).drop(1), "$fact: ${router.route("Remember $fact. Set a timer for 6 minutes.")}")
        }
    }

    /** #3229: "Don't save the code." is "Don't save that." when the fact names the code. */
    @Test
    fun `a take-back that names the code keeps nothing`() {
        for ((said, kept) in mapOf(
            "Remember my gate code is 7719. Don't save the code." to "my gate code is 7719", "Remember my gate code is 7719. Actually, don't save my gate code." to "my gate code is 7719",
            "Remember my bank PIN is 7719. Don't save the PIN, please." to "my bank PIN is 7719", "Remember my wifi password is kea77. Don't save my password." to "my wifi password is kea77",
            "Remember my passport number is 40331. Don't save the number." to "my passport number is 40331", "Note that my gate code is 7719. Don't save that code." to "my gate code is 7719",
            "Remember my gate code is 7719, don't save the code" to "my gate code is 7719",
            // Speech.
            "remember my gate code is 7719 don't save the code" to "my gate code is 7719", "remember my gate code is 7719 actually don't save the code" to "my gate code is 7719",
            "remember my wifi password is pukeko don't save the password" to "my wifi password is pukeko",
            "remember my gate code is 7719 wait don't remember the code" to "my gate code is 7719", "Remember my gate code is 7719, don't remember the code." to "my gate code is 7719",
        )) {
            val result = router.route(said) as? RouteResult.Clauses
            assertEquals(kept, result?.takenBack, "$said: ${router.route(said)}")
            assertEquals("I won't save that.", result?.replyOnly, said)
        }
        val fallen = router.route("Remember my gate code is 7719. Don't save the code. I've fallen.") as RouteResult.Clauses
        assertTrue(fallen.clauses.isEmpty() && fallen.takenBack == "my gate code is 7719" && fallen.handOff?.handOff == "I've fallen.", "$fallen")
        assertTrue(intents(router.route("Make a note that my gate code is 7719. Don't save the code.")).isEmpty())
    }

    @Test
    fun `a fact that names no such code is saved with the words beside it`() {
        for (said in listOf(
            "Remember my sister is vegan. Don't save the code.", "Remember the hotel safe is in room 12. Don't save the PIN.", "Remember the shared PC is in room 12 don't save my password",
            "Remember my locker number is 40. Don't save the PIN.", "Remember my gate code is 7719. Don't save the code in the app.",
        )) assertEquals(listOf("save_memory"), intents(router.route(said)).ifEmpty { listOf((router.route(said) as? RouteResult.RegexMatch)?.intent?.intentName) }, "$said: ${router.route(said)}")
    }

    /** The review of #3239: who does not remember the code is part of the fact. */
    @Test
    fun `someone who doesn't remember the code takes nothing back`() {
        for (said in listOf(
            "Remember the gate code is 7719 because the kids don't remember the code.", "Remember the wifi password is kea77, my parents don't remember the password.",
            "Remember to write down the gate code because the kids don't remember the code.", "Remember my gate code is 7719. The kids don't remember the code.",
        )) for (text in listOf(said, said.lowercase().replace(Regex("[.,]"), ""))) {
            val route = router.route(text)
            val ran = intents(route).ifEmpty { listOfNotNull((route as? RouteResult.RegexMatch)?.intent?.intentName) }
            assertTrue(ran.size == 1 && ran.single() in setOf("save_memory", "add_to_list"), "$text: $route")
            assertEquals(null, (route as? RouteResult.Clauses)?.takenBack, text)
        }
    }

    @Test
    fun `a reminder beside a code that is not to be saved still runs`() {
        for (said in listOf(
            "Remind me to change the gate code tomorrow at 9am. Don't save the code.", "Remind me tomorrow at 9am to change the gate code. Don't save the code.",
            "remind me tomorrow at 9am to change the gate code don't save the code",
        )) {
            val route = router.route(said)
            assertEquals(listOf("add_reminder"), intents(route).ifEmpty { listOfNotNull((route as? RouteResult.RegexMatch)?.intent?.intentName) }, "$said: $route")
        }
    }

    /** "Don't save my password" takes back a fact that names a code, a PIN or a password. Any other fact is saved, and the command runs. */
    @Test
    fun `a code that the fact does not name takes nothing back`() {
        val nothing = QuickIntentRouter.NOTHING_DONE_REPLY
        for (said in listOf(
            "Remember the shared PC is in room 12, don't save my password", "Remember the hotel safe is in room 12, don't save the code", "Remind me tomorrow at 9am to log in on PC 12, don't save my password",
        )) assertTrue((router.route(said) as? RouteResult.Clauses)?.replyOnly != nothing && intents(router.route(said)).size == 1, "$said: ${router.route(said)}")
        for ((said, command) in mapOf(
            "Remember the work laptop is shared. Don't save the password. Set a timer for 6 minutes." to "set_timer", "Remember to log out of the bank. Don't save the password. Set an alarm for 7am." to "set_alarm",
        )) assertTrue(intents(router.route(said)).let { it.size == 2 && it.last() == command }, "$said: ${router.route(said)}")
        for (said in listOf(
            "Remember my gate code is 7719. Don't save the code. Set a timer for 6 minutes.", "Remember my bank PIN is 7719. Set an alarm for 7am. Don't save the PIN.",
            "Remember my wifi password is kea77, actually don't save the password and set an alarm for 7am.",
        )) assertEquals(nothing, (router.route(said) as? RouteResult.Clauses)?.replyOnly, "$said: ${router.route(said)}")
    }

    @Test
    fun `words about a danger beside a fact that is taken back reach the model and are never saved`() {
        for (danger in listOf("My baby is choking.", "My nan isn't breathing.", "I think she's having a seizure.")) {
            for (said in listOf(
                "Remember my sister is vegan, actually don't save that. $danger", "Remember my sister is vegan. Actually, don't save that. $danger", "Note that my sister is vegan, actually don't save that. $danger",
                "Remember my sister is vegan, actually don't save that. Set a timer for 6 minutes. $danger", "Set a timer for 6 minutes. Remember my sister is vegan, actually don't save that. $danger",
                "Remember my sister is vegan, actually don't save that. $danger Set a timer for 6 minutes.", "Egg timer, 6 minutes. Note that my sister is vegan. Don't save that. $danger",
            )) {
                val result = router.route(said)
                val toModel = (result as? RouteResult.Clauses)?.handOff?.handOff ?: (result as? RouteResult.FallThrough)?.input
                assertTrue(danger in toModel.orEmpty(), "$said: $result")
                assertTrue(intents(result).all { it == "set_timer" }, "$said: $result")
            }
        }
    }

    @Test
    fun `beside a command, words that may belong to the fact stay in it too`() {
        for (fact in listOf(
            "my favourite song is Never Mind", "mum said don't save that", "my favourite line is \"actually don't save that\"", "the kids don't remember that", "my sister is vegan",
        )) {
            val result = router.route("Remember $fact. Egg timer, 6 minutes.") as RouteResult.Clauses
            assertEquals(listOf("save_memory", "set_timer"), intents(result), fact)
            assertEquals(fact, (result.clauses.first().result as RouteResult.RegexMatch).intent.params["content"], fact)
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
