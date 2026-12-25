package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** #3162: a code nobody asked to keep is left out, and what is said beside it runs as it does without the code. All values are made up. */
class RouterCodeBesideCommandTest {

    private val router = QuickIntentRouter()

    private val codes = listOf("My caravan code is 5160", "My boat code is 3302", "My gate code is 7719", "My PIN is 4821")

    private val commands = listOf(
        "Set a timer for 5 minutes.", "Set an alarm for 7am.", "Turn on the torch.", "Add milk to my shopping list.", "Turn off the wifi.", "Set the volume to 5.", "Turn on the lights.",
        "What's the weather in Napier?", "Play some jazz.", "Open the camera.", "Set a timer for 5 minutes and turn on the torch.", "Set an alarm for 7am. Turn off the wifi.",
        "Set a timer for 5 minutes. Remember my dog is called Max.", "My boat is red. Turn on the torch.", "Don't cancel my alarm. Turn on the torch.", "Text Mum that I'm home.",
        "Remind me at 6pm to feed the cat.", "Turn off the lights. Play some jazz.", "Pause the music.", "Turn on bluetooth.",
    )

    private fun results(route: RouteResult): List<String> = when (route) {
        is RouteResult.RegexMatch -> listOf("${route.intent.intentName} ${route.intent.params}")
        is RouteResult.NeedsSlot -> listOf("asks ${route.intent.intentName}")
        is RouteResult.Clauses -> route.clauses.flatMap { results(it.result) }
        else -> emptyList()
    }

    private fun lines(route: RouteResult) = (route as? RouteResult.Clauses)?.skipped.orEmpty().map(QuickIntentRouter::wontLine)

    @Test
    fun `a command beside a code runs as it does alone, and the reply says once that the code is not saved`() {
        for (command in commands) {
            val alone = results(router.route(command))
            assertFalse(alone.isEmpty(), command)
            // After "Text Mum ..." or "Remember ..." the code belongs to the text or to what is asked for.
            val orders = listOfNotNull("CODE. $command", "$command CODE.".takeUnless { command.startsWith("Text ") || "Remember" in command })
            for (code in codes) for (said in orders.map { it.replace("CODE", code) }) {
                val route = router.route(said)
                assertEquals(alone, results(route), said)
                assertEquals(1, lines(route).count { it == SECRET_NOT_SAVED }, said)
            }
        }
    }

    @Test
    fun `a code between two commands is left out too`() {
        for (code in codes) {
            val route = router.route("Turn on the torch. $code. Set a timer for 5 minutes.")
            assertEquals(results(router.route("Turn on the torch. Set a timer for 5 minutes.")) to listOf(SECRET_NOT_SAVED), results(route) to lines(route), code)
        }
    }

    @Test
    fun `a code that is asked for is saved, and the command beside it runs`() {
        for (code in codes) {
            val route = router.route("$code. Remember that. Set a timer for 5 minutes.")
            assertEquals(listOf("save_memory {content=$code}") + results(router.route("Set a timer for 5 minutes.")), results(route), code)
            assertEquals(emptyList<String>(), lines(route), code)
        }
    }

    @Test
    fun `without a command beside it a code still goes to the model, and words for someone else keep it`() {
        for (code in codes) for (said in listOf("$code.", "$code. How old is the moon?", "The code is new. $code.")) assertEquals(emptyList<String>(), results(router.route(said)), said)
        val text = router.route("Text Mum that my caravan code is 5160.") as RouteResult.RegexMatch
        assertEquals("my caravan code is 5160", text.intent.params["message"])
        assertEquals(emptyList<String>(), lines(router.route("Set a timer for 5 minutes. My bike is red.")))
    }
}
