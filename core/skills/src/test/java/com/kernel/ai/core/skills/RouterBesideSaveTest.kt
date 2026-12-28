package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2990: words beside a note or another save. The router only returns a route here, so nothing is called. */
class RouterBesideSaveTest {

    private val router = QuickIntentRouter()

    /** A request to save, and its words. */
    private val notes = mapOf(
        "Note that the bins go out on Tuesday." to "the bins go out on Tuesday",
        "Don't forget that Nan is away on Friday." to "Nan is away on Friday",
        "Save that the spare key is under the pot." to "the spare key is under the pot",
        "Make a note that the car is due on Friday." to "the car is due on Friday",
        "Note to self: the car is due on Friday." to "the car is due on Friday",
        "Can you note that Ana likes trucks?" to "Ana likes trucks",
        "hey jandal, please note that my locker is 12." to "my locker is 12",
    )

    private fun saved(route: RouteResult): String? =
        ((route as? RouteResult.Clauses)?.clauses?.firstOrNull()?.result ?: route).let { it as? RouteResult.RegexMatch }?.intent?.params?.get("content")

    private fun called(route: RouteResult): String? =
        ((route as? RouteResult.Clauses)?.emergencyCall ?: route as? RouteResult.RegexMatch)?.intent?.takeIf { it.intentName == "make_call" }?.params?.get("contact")

    @Test
    fun `a danger or a question is answered read-only, and the note is saved as before`() {
        for ((note, words) in notes) for (said in listOf(
            "I've fallen.", "I\u2019ve fallen!", "He can't breathe.", "The heater is on fire.", "My baby is choking.", "I took too many pills.",
            "Don't hang up, I'm bleeding.", "What do I do?", "Where's the nearest hospital?", "Can you text Tom?", "Call my wife, I've fallen.",
        )) {
            val route = router.route("$note $said") as? RouteResult.Clauses
            // "Save that X. Where's the nearest hospital?" is only the question, as before.
            if (route == null && note.startsWith("Save that")) continue
            assertEquals(said, route?.handOff?.handOff, "$note $said")
            assertEquals(FallThroughFrame.BesideCommand, route?.handOff?.frame, "$note $said")
            assertEquals("$words${if (note.endsWith("?")) "?" else "."} $said".trimEnd('.', '!', '?'), saved(route!!)?.replace('\u2019', '\'')?.trimEnd('.', '!', '?')?.let { if ('\u2019' in said) it.replace("I've", "I\u2019ve") else it }, "$note $said")
        }
        val two = router.route("Keep in mind the bins go out on Tuesday. My baby is choking.") as RouteResult.Clauses
        assertEquals("My baby is choking.", two.handOff?.handOff)
        assertEquals("I've fallen.", (router.route("Turn on the torch. Note that the bins go out on Tuesday. I've fallen.") as RouteResult.Clauses).handOff?.handOff)
    }

    @Test
    fun `a whole sentence that calls for help is the only thing that runs, and the reply names the note`() {
        val calls = mapOf(
            "Call 111." to "111", "I need an ambulance." to "an ambulance", "Get me an ambulance now!" to "an ambulance", "111!" to "111",
            "Quick, call 111." to "111", "Send help!" to "emergency services", "Emergency!" to "emergency services",
        )
        for (note in notes.keys) for ((said, contact) in calls) {
            val route = router.route("$note $said")
            assertEquals(contact, called(route), "$note $said")
            assertTrue((route as? RouteResult.Clauses)?.emergencyNote.orEmpty().startsWith("I haven't done the rest yet: "), "$note $said: $route")
        }
    }

    @Test
    fun `a call beside a note that is taken back in its own sentence does not ask for the note again`() {
        for (note in listOf("Note that the bins go out on Tuesday", "Remember my sister is vegan")) {
            val route = router.route("$note, actually don't save that. Get me an ambulance.") as RouteResult.Clauses
            assertEquals("an ambulance", called(route), note)
            assertTrue(route.takenBack != null && "Ask me again" !in route.emergencyNote.orEmpty(), "$route")
        }
    }

    @Test
    fun `any other sentence with a call in it stays in the note`() {
        for (said in listOf(
            "Note that Mia has asthma, call 111 if the inhaler doesn't work", "Note that the alarm is loud, call 111", "Note that if there's a fire, call 111",
            "Note that the bins go out on Tuesday. I need an ambulance for the school fair.", "Note that the bins go out on Tuesday. I need the police to sign a form.",
            "Note that the bins go out on Tuesday. We need an ambulance at the show on Friday.", "Note that Tom rang. The message was, I need an ambulance.",
            "Note that our bus has changed. 111.", "Note that the gate is locked. Translate this: Help! Call an ambulance!", "Note that the bins go out on Tuesday. I need an ambulance. No, don't.",
            "Note what to do in a fire. Get out. I need an ambulance.", "Note that the bins go out on Tuesday. I need an ambulance. Don't call them.",
        )) {
            assertEquals(null, called(router.route(said)), said)
            assertTrue(saved(router.route(said)) != null, said)
        }
    }

    @Test
    fun `a question that another clause answers is not answered twice`() {
        assertEquals(null, (router.route("What's the weather? Note that the bins go out on Tuesday.") as RouteResult.Clauses).handOff)
    }

    @Test
    fun `an ordinary second sentence needs no answer`() {
        for (said in listOf(
            "They changed it from Monday.", "She lives in Nelson.", "The recycling is every second week.", "Turn off the water main first.", "Let Moana know.",
            "Call Mum.", "Don't put glass in them.", "Thanks.", "Ok?",
        )) {
            val route = router.route("Note that the bins go out on Tuesday. $said")
            assertTrue(route is RouteResult.RegexMatch, "$said: $route")
        }
    }

    /** The other forms with "remember" belong to #2951. */
    @Test
    fun `a call beside remember is a call and no navigation, and the rest is not changed`() {
        for (note in listOf("Remember the bins go out on Tuesday.", "Remember that my car is a Mazda.", "Remember to put the bins out.", "Remember Mum's birthday is 3 March.")) {
            val route = router.route("$note Get me an ambulance.") as RouteResult.Clauses
            assertEquals("an ambulance", called(route), note)
            assertEquals(1, route.clauses.size, note)
            assertTrue(route.emergencyNote.orEmpty().startsWith("I haven't done the rest yet: r"), "$route")
        }
        assertEquals(null, called(router.route("Remember the bins go out on Tuesday, call 111.")))
        assertTrue(router.route("Remember to call the vet. I've fallen.") is RouteResult.RegexMatch)
    }
}
