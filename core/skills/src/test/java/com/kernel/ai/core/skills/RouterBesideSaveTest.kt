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
        val backs = listOf("never mind", "actually don't save that", "actually, don't save that", "wait, never mind", "scrap that", "forget it")
        val calls = mapOf("call 111" to "111", "call an ambulance now" to "an ambulance", "I need an ambulance" to "an ambulance", "ring the police" to "the police", "I need the fire brigade" to "the fire brigade")
        val turns = facts.flatMap { fact -> backs.flatMap { back -> calls.flatMap { (call, target) -> listOf("Remember $fact, $back, $call.", "remember $fact ${back.replace(",", "")} $call").map { it to target } } } } +
            listOf("Hey Jandal, remember my gate code is 7719, never mind, call 111." to "111")
        for ((said, target) in turns) {
            val route = router.route(said) as? RouteResult.Clauses
            assertEquals(target, called(route ?: router.route(said)), said)
            assertEquals(1, route?.clauses?.size, said)
            // The fact may be a code, so the reply does not repeat it.
            assertEquals("I haven't saved that.", route?.emergencyNote, said)
        }
    }

    @Test
    fun `wait, actually, a to-do and a fact with no plain verb before the call change nothing`() {
        for (said in listOf("my gate code is 7719, wait", "my gate code is 7719, actually", "my sister is vegan, wait, actually", "to buy milk, never mind", "the milk, don't save that", "to buy milk, actually don't save that")) {
            for (end in listOf("call 111", "I need an ambulance")) {
                val turn = "Remember $said, $end"
                assertEquals(null, called(router.route(turn)), turn)
                assertTrue(saved(router.route(turn)).orEmpty().endsWith("$said, $end".removePrefix("to ")) || (router.route(turn) as RouteResult.RegexMatch).intent.intentName == "add_to_list", turn)
            }
        }
    }

    @Test
    fun `the reply to a call beside a note never repeats a code`() {
        for (head in listOf("Remember", "Note that", "Don't forget", "Make a note that", "Save that")) {
            val route = router.route("$head my gate code is 7719. Call 111.") as RouteResult.Clauses
            assertEquals("I haven't done the rest yet: remember that. Ask me again.", route.emergencyNote, head)
        }
    }

    @Test
    fun `a call that may be part of the fact is saved whole`() {
        val notes = listOf(
            // First aid, devices, reported speech and procedures.
            "Remember CPR is thirty pushes and two breaths, wait, call 111",
            "Remember CPR is 30 pushes, two breaths, never mind the ribs, call 111",
            "Remember CPR is 30 compressions, don't forget it, call 111",
            "Remember the first step is check he's breathing, never mind, call 111",
            "Remember first aid for a burn is cold water, never mind the blister, call 111",
            "Remember the recovery position is on the side, then wait, call 111",
            "Remember a nosebleed is not serious, wait ten minutes, call an ambulance",
            "Remember choking is five back blows, actually call an ambulance",
            "Remember for a snake bite you wait, call 111",
            "Remember a stroke is face, arms, speech, never mind the rest, call 111",
            "Remember that a seizure over five minutes is serious, actually call an ambulance",
            "Remember an EpiPen is for the thigh, never mind the jeans, call 111",
            "Remember that Mia has an inhaler, wait four minutes, call an ambulance",
            "Remember the defibrillator is in the hall, actually call 111",
            "Remember that shock is cold skin, wait, I need an ambulance",
            "Remember the first aid course is about when to stop, never mind, call 111",
            "Remember the smoke alarm is linked, wait, ring the fire brigade",
            "Remember the watch has an SOS button, hold it, wait, call 111",
            "Remember the pendant is on her wrist, press it, never mind, call 111",
            "Remember to press the red button, never mind, call 111",
            "Remember to hold the side key, wait, call 111",
            "Remember the lift phone is for faults, actually call 111",
            "Remember the alarm panel is by the door, press star, never mind, ring the police",
            "Remember the doorbell camera is off, wait, call the police",
            "Remember the smart speaker can't call out, actually call 111",
            "Remember the old phone has no SIM, actually it can still call 111",
            "Remember the tablet is slow, wait, call an ambulance",
            "Remember the car has an SOS key, never mind the light, call 111",
            "Remember the fall detector is on, it will wait, call 111",
            "Remember the gas meter is outside, wait, ring the fire brigade",
            "Remember Tom shouted, never mind, call 111",
            "Remember Tom yelled, never mind, call an ambulance",
            "Remember Nan explained, never mind, call the police",
            "Remember my sister is loud, she shouted never mind, call 111",
            "Remember that Mum is bossy, she yelled, never mind, call 111",
            "Remember the message was, never mind, call 111",
            "Remember the voicemail was, never mind, call an ambulance",
            "Remember the answer is, never mind, call 111",
            "Remember the note is, scrap that, call 111",
            "Remember the last thing I heard was, forget it, call the police",
            "Remember he goes, never mind, call 111",
            "Remember she was like, never mind, call an ambulance",
            "Remember that Dad answered, forget it, call 111",
            "Remember that Kiri texted, never mind, call 111",
            "Remember that the nurse explained it is asthma, never mind, call 111",
            "Remember the coach warned us the ice is thin never mind call 111",
            "Remember that Ana screamed, scrap that, call the police",
            "Remember Tom thought it was funny, never mind, call 111",
            "Remember that Jo replied it is fine never mind call an ambulance",
            "Remember the teacher announced the hall is shut, never mind, call 111",
            "Remember to lock the door, wait, ring the police",
            "Remember to turn off the gas, never mind, ring the fire brigade",
            "Remember to check the pulse, never mind, call an ambulance",
            "Remember the procedure is lock up, wait, call the police",
            "Remember the evacuation plan is on the wall, never mind, call 111",
            "Remember the rule at work is never mind, call 111",
            "Remember that the school policy is wait, call 111",
            "Remember at the pool you blow the whistle, never mind, call 111",
            "Remember when the bell is ringing, never mind, call 111",
            "Remember the tsunami drill is on Friday, never mind, ring the police",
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
            for (said in listOf(note, note.replace(",", "").lowercase())) {
                val route = router.route(said)
                assertEquals(null, called(route), said)
                assertEquals(said.replaceFirst(Regex("^remember (?:that )?", RegexOption.IGNORE_CASE), "").trimEnd('!'), saved(route) ?: "to ${(route as RouteResult.RegexMatch).intent.params["item"]}", said)
            }
        }
    }
}
