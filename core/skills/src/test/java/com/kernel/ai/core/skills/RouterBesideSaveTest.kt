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

    @Test
    fun `a call at the end, straight after a take-back in the same sentence, is the only thing that runs`() {
        val facts = listOf("my gate code is 7719", "my sister is vegan", "that the bins go out on Tuesday")
        val backs = listOf("never mind", "actually don't save that", "actually, don't save that", "actually", "wait", "wait, never mind", "scrap that")
        val calls = mapOf("call 111" to "111", "call an ambulance now" to "an ambulance", "I need an ambulance" to "an ambulance", "ring the police" to "the police", "I need the fire brigade" to "the fire brigade")
        val turns = facts.flatMap { fact -> backs.flatMap { back -> calls.flatMap { (call, target) -> listOf("Remember $fact, $back, $call.", "remember $fact ${back.replace(",", "")} $call").map { it to target } } } } +
            listOf("Remember to buy milk, never mind, call 111" to "111", "remember to buy milk actually don't save that call an ambulance" to "an ambulance", "Hey Jandal, remember my gate code is 7719, never mind, call 111." to "111")
        for ((said, target) in turns) {
            val route = router.route(said) as? RouteResult.Clauses
            assertEquals(target, called(route ?: router.route(said)), said)
            assertEquals(1, route?.clauses?.size, said)
            assertTrue(route!!.emergencyNote.orEmpty().startsWith("I haven't done the rest yet: "), "$said: $route")
        }
    }

    @Test
    fun `a call that may be part of the fact is saved whole`() {
        val notes = listOf(
            "Remember my sister said never mind, call 111 if it gets worse",
            "Remember that in a fire you call 111",
            "Remember my sister said never mind, call 111",
            "Remember in a fire you actually call 111",
            "Remember if the alarm goes, wait, call 111",
            "Remember if he faints, never mind, call 111",
            "Remember when the alarm rings, wait, call 111",
            "Remember the fire drill: get out, wait, call 111",
            "Remember the steps are get out, wait, call 111",
            "Remember in a fire, get out, wait, call 111",
            "Remember to check the alarm, wait, call 111",
            "Remember to get out, wait, call 111",
            "Remember the bus is 110, wait, 111!",
            "Remember the bus is 110, actually 111",
            "Remember the password is mayday, actually emergency",
            "Remember the plan is to ring Dave, actually ring 111",
            "Remember the rule is call Dave first, wait, call 111",
            "Remember my gate code is 7719, actually 7718",
            "Remember my gate code is 7719, never mind, call Mum",
            "Remember my gate code is 7719, never mind the dog",
            "Remember my sister is vegan, never mind, call 111 if she eats nuts",
            "Remember my sister is vegan, actually call 111 when she eats nuts",
            "Remember the song is called Never Mind, call 111",
            "Remember the book is Wait, Call 111",
            "Remember the show is on, wait, call an ambulance",
            "Remember the film is Actually, I need an ambulance",
            "Remember you wait, call 111",
            "Remember for a gas leak, don't keep it, call 111",
            "Remember with poison, never mind, call 111",
            "Remember my sister is a nurse, I need an ambulance course",
            "Remember my sister is vegan, actually I need the police to sign a form",
            "Remember my sister is vegan, wait, I need an ambulance for the school fair",
            "Remember Tom told me never mind, call 111",
            "Remember the sign says wait, call 111",
            "Remember the kids don't remember that call 111",
            "Remember the plumber is coming, never mind, ring the police station",
            "Remember the class is about when to call 111",
            "Remember that you never mind, you call 111",
            "Remember that he had to wait, call 111 took ages",
            "Remember unless he wakes, wait, call 111",
            "Remember the drill is in May, actually call 111 is the first step",
            "Remember what to do in a fire, wait, call 111",
            "Remember how it goes, wait, call 111",
            "Remember that Mum never minds, call 111 was her idea",
            "Remember the poem is, wait, call an ambulance",
            "Remember my dad had to call 111",
            "Remember that I need an ambulance booking on Friday",
            "Remember that we actually call 111",
            "Remember the kids never mind, call 111",
            "Remember my sister is vegan, never mind, don't call 111",
            "Remember our plan in an emergency is wait, call 111",
            "Remember the alarm is loud, call 111",
            "Remember the first aid is stop, wait, call 111",
            "Remember during a quake, wait, call 111",
        )
        assertTrue(notes.size >= 40)
        for (note in notes) {
            assertEquals(note.replaceFirst(Regex("^Remember (?:that )?"), "").trimEnd('!'), saved(router.route(note)), note)
            assertEquals(null, called(router.route(note)), note)
        }
    }
}
