package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2990: words beside a note or another save. The router only returns a route here, so nothing is called. */
class RouterBesideSaveTest {

    private val router = QuickIntentRouter()

    private val saves = mapOf(
        "Note that the bins go out on Tuesday." to "the bins go out on Tuesday",
        "Keep in mind my sister can't eat nuts." to "my sister can't eat nuts",
        "Keep in mind, the plumber comes at 9." to "the plumber comes at 9",
        "Don't forget that Nan is away on Friday." to "Nan is away on Friday",
        "Save that the spare key is under the pot." to "the spare key is under the pot",
        "Make a note that the car is due on Friday." to "the car is due on Friday",
        "Note to self: the car is due on Friday." to "the car is due on Friday",
        "Can you note that Ana likes trucks?" to "Ana likes trucks",
        "hey jandal, please note that my locker is 12." to "my locker is 12",
    )

    private fun kept(route: RouteResult): String? =
        ((route as? RouteResult.Clauses)?.clauses?.firstOrNull()?.result ?: route).let { it as? RouteResult.RegexMatch }
            ?.intent?.let { it.params["content"] ?: it.params["item"] }

    private fun answered(route: RouteResult): String? = (route as? RouteResult.Clauses)?.handOff?.handOff

    private fun called(route: RouteResult): String? =
        ((route as? RouteResult.Clauses)?.emergencyCall ?: route as? RouteResult.RegexMatch)?.intent?.takeIf { it.intentName == "make_call" }?.params?.get("contact")

    @Test
    fun `a call for help the app does not know is answered, and the note is saved as before`() {
        val help = listOf(
            "I've fallen.", "I\u2019ve fallen!", "Help me.", "Help!", "He can't breathe.", "The heater is on fire.", "My baby is choking.",
            "No pulse.", "I took too many pills.", "What do I do?", "He stopped breathing at 9.", "It stopped.", "Don't hang up, I'm bleeding.",
        )
        for ((save, content) in saves) for (said in help) {
            val route = router.route("$save $said")
            assertEquals(said, answered(route), "$save $said")
            assertTrue(kept(route).orEmpty().startsWith(content), "$save $said: $route")
        }
        assertEquals("I've fallen.", answered(router.route("Remember to put the bins out. I've fallen.")))
        assertEquals("My baby is choking", answered(router.route("My baby is choking. Note that the bins go out on Tuesday.")))
        assertEquals("I've fallen", answered(router.route("Note that the bins go out on Tuesday\nI've fallen")))
        assertEquals("I've fallen", answered(router.route("Note that the bins go out on Tuesday; I've fallen")))
    }

    @Test
    fun `a call for help is the only thing that runs, and the reply names the note`() {
        val calls = mapOf(
            "Call 111." to "111", "I need an ambulance." to "an ambulance", "Get me an ambulance." to "an ambulance",
            "He's fallen, call an ambulance." to "an ambulance", "111!" to "111", "Quick, call 111." to "111", "I've fallen. Call 111." to "111",
        )
        for (save in saves.keys) for ((said, contact) in calls) {
            for (text in listOf("$save $said", "$said $save")) {
                val route = router.route(text)
                assertEquals(contact, called(route), text)
                val note = (route as? RouteResult.Clauses)?.emergencyNote
                assertNotNull(note, text)
                assertTrue(note!!.startsWith("I haven't done the rest yet: "), "$text: $note")
            }
        }
    }

    @Test
    fun `a whole call after a comma is a call, and a rule about calls is a note`() {
        assertEquals("111", called(router.route("Note that the bins go out on Tuesday, call 111.")))
        assertEquals("111", called(router.route("Don't forget that Nan is away on Friday, call 111.")))
        assertEquals("an ambulance", called(router.route("Keep in mind my sister can't eat nuts, I need an ambulance")))
        for (text in listOf(
            "Note that in a flood, call 111", "Note that if there's a fire, call 111", "Note that we get out and call 111", "Note that after hours, call the police",
            "Note that the plan is, call 111", "Note that Tom said, call 111", "Note that the day he comes back, call the police", "Note that the guards ring the police",
            "Note that Tom has fallen behind on rent", "Note that I can't eat satay, I'm allergic to nuts", "Keep in mind, I set an alarm for 7",
        )) {
            val route = router.route(text)
            assertTrue(route is RouteResult.RegexMatch && route.intent.intentName == "save_memory", "$text: $route")
        }
    }

    @Test
    fun `a note of what to do, a condition and told words open no call`() {
        for (said in listOf("Note what to do in a fire. Get out. Call 111.", "Note that nan rang. She said call 111.", "Note that the bins go out on Tuesday. If he comes back call the police.", "Note that the bins go out on Tuesday. Don't call 111.",
            "Note that the bins go out on Tuesday. Call 111. No, don't.", "Note that the bins go out on Tuesday. I need an ambulance. Don't call them.")) {
            val route = router.route(said)
            assertEquals(null, called(route), said)
            assertTrue(kept(route) != null, said)
        }
        assertEquals("Call 111.", answered(router.route("Note that Mum has a plan. Call 111.")))
    }

    @Test
    fun `what belongs to the note stays in one note`() {
        for (said in listOf(
            "They changed it from Monday.", "It used to be Wednesday.", "It starts at 9.", "It's every second week.", "Thanks.", "Remember that.", "It's 4418.",
            "It's every other week.", "Turn off the water main first.", "Set a timer for 5 minutes.", "Note that the plumber comes at 9.",
        )) {
            val route = router.route("Note that the bins go out on Tuesday. $said")
            assertTrue(route is RouteResult.RegexMatch, "$said: $route")
            assertEquals("the bins go out on Tuesday. ${said.trimEnd('.')}", kept(route), said)
        }
    }

    /** Words in a memory never run as a command. So the model may only read, and it can say what to ask for. */
    @Test
    fun `a question, or a command that reaches someone, is answered and does not run`() {
        for (said in listOf("Where's the nearest hospital?", "What's the weather?", "Call Mum.", "Take me to the hospital.", "Open the door, he's stuck.", "Call my wife, I've fallen.")) {
            val route = router.route("Note that the bins go out on Tuesday. $said") as RouteResult.Clauses
            assertEquals(listOf("save_memory"), route.clauses.map { (it.result as RouteResult.RegexMatch).intent.intentName }, said)
            assertEquals(said, route.handOff?.handOff, said)
            assertEquals(FallThroughFrame.Statement, route.handOff?.frame, said)
        }
    }

    @Test
    fun `help after a command and a note is answered too`() {
        val route = router.route("Turn on the torch. Note that the bins go out on Tuesday. I've fallen.") as RouteResult.Clauses
        assertEquals(2, route.clauses.size)
        assertEquals("I've fallen.", route.handOff?.handOff)
        assertEquals("I've fallen.", answered(router.route("Note that the bins go out on Tuesday. Turn on the torch. I've fallen.")))
        assertEquals("I've fallen.", answered(router.route("Note that the bins go out on Tuesday. They changed it from Monday. I've fallen.")))
    }
}
