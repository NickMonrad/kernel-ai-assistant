package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3157: only a plain request cancels every alarm or timer, by the router and by the model. */
class PlainAllCancelTest {

    private val router = QuickIntentRouter()

    private fun intents(input: String): List<MatchedIntent> = when (val route = router.route(input)) {
        is RouteResult.RegexMatch -> listOf(route.intent)
        is RouteResult.NeedsSlot -> listOf(route.intent)
        is RouteResult.Clauses -> route.clauses.mapNotNull { (it.result as? RouteResult.RegexMatch)?.intent }
        else -> emptyList()
    }

    private fun read(input: String): List<String> = intents(input).map { intent ->
        intent.intentName + intent.params.filterKeys { it in setOf("all", "count", "name") }.map { (key, value) -> " $key=$value" }.joinToString("")
    }

    private fun modelMay(intent: String, message: String, previousReply: String? = null, param: Pair<String, String> = "all" to "true"): Boolean =
        !PlainAllCancel.refusesCall(intent, mapOf(param), message, previousReply)

    private val plainAlarms = listOf(
        "cancel all my alarms", "cancel all of the alarms", "cancel every alarm", "turn off every single alarm", "turn all my alarms off",
        "switch all alarms off", "get rid of all my alarms", "kill all my alarms", "shut off all my alarms", "disable all my alarms",
        "cancel all my active alarms", "delete every alarm i have", "Cancel all my alarms!", "CANCEL ALL MY ALARMS",
        "please cancel all my alarms", "can you cancel all my alarms please", "could you cancel all my alarms for me", "would you cancel all my alarms",
        "will you cancel all my alarms", "can I cancel all my alarms", "i want you to cancel all my alarms", "i need you to cancel all my alarms",
        "i'd like you to cancel all my alarms", "let's cancel all my alarms", "just cancel all my alarms", "hey jandal cancel all my alarms",
        "yeah cancel all my alarms", "no cancel all my alarms", "cancel all my alarms now", "cancel all my alarms thanks jandal", "cancel all my alarms cheers",
        "i'm on holiday so cancel all my alarms", "I\u2019ve got the day off, cancel all my alarms", "i have the day off cancel all my alarms",
        "i didn't sleep well so turn off all my alarms", "my flight was cancelled so cancel all my alarms", "cancel all my alarms i'm on holiday",
        "cancel all my alarms, I'm sick", "cancel all my alarms i don't need them", "turn off all my alarms i'm awake", "Delete all my alarms. Yes.",
        "I'm on holiday. Cancel all my alarms.", "Cancel all my alarms. I'm on holiday.",
    )
    private val plainTimers = listOf(
        "cancel all my timers", "cancel every timer", "turn every timer off", "kill all my timers", "cancel all my running timers", "end all my timers",
        "cancel all my timers i'm done cooking", "cancel all my timers it's ready", "stop the timers dinner's ready", "cancel the timers", "stop the timers", "cancel my timers please",
    )

    @Test
    fun `a plain request cancels all, by the router and by the model`() {
        for (input in plainAlarms) {
            assertEquals(listOf("cancel_alarm all=true"), read(input), input)
            assertTrue(modelMay("cancel_alarm", input), input)
            assertFalse(modelMay("cancel_timer", input), "$input: the timers")
        }
        for (input in plainTimers) {
            assertEquals(listOf("cancel_timer all=true"), read(input), input)
            assertTrue(modelMay("cancel_timer", input), input)
            assertFalse(modelMay("cancel_alarm", input), "$input: the alarms")
        }
    }

    @Test
    fun `both asks for exactly two`() {
        for ((input, intent) in listOf(
            "cancel both alarms" to "cancel_alarm", "turn both my alarms off" to "cancel_alarm", "can you cancel both of my timers" to "cancel_timer", "stop both timers" to "cancel_timer",
        )) {
            assertEquals(listOf("$intent count=2"), read(input), input)
            assertTrue(modelMay(intent, input, param = "count" to "2"), input)
            assertFalse(modelMay(intent, input), "$input: not all of them")
        }
    }

    @Test
    fun `a limit, a question, a report or a correction cancels nothing`() {
        val sentences = javaClass.getResourceAsStream("/router/cancel_all_not_plain.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertTrue(sentences.size > 300, "${sentences.size}")
        for (input in sentences) {
            assertTrue(intents(input).none { it.intentName in RouterFrames.CANCEL_INTENTS }, "$input: ${router.route(input)}")
            for (intent in listOf("cancel_alarm", "cancel_timer")) {
                assertFalse(modelMay(intent, input), "$input: the model")
                assertFalse(modelMay(intent, input, param = "count" to "2"), "$input: the model's count")
            }
        }
    }

    @Test
    fun `another command beside it runs as well`() {
        for ((input, expected) in listOf(
            "Cancel all my alarms. Set an alarm for 8am instead." to listOf("cancel_alarm all=true", "set_alarm"),
            "cancel all my alarms and wake me at 8am" to listOf("cancel_alarm all=true", "set_alarm"),
            "cancel all my alarms and call mum" to listOf("cancel_alarm all=true", "make_call"),
            "cancel all my alarms and cancel all my timers" to listOf("cancel_alarm all=true", "cancel_timer all=true"),
            "turn off the lights and cancel all my alarms" to listOf("smart_home_off", "cancel_alarm all=true"),
            "set an alarm for 8am and cancel all timers" to listOf("set_alarm", "cancel_timer all=true"),
            "cancel all timers and cancel my alarm" to listOf("cancel_timer all=true", "cancel_alarm"),
            "Cancel all timers. What's the weather?" to listOf("cancel_timer all=true", "get_weather"),
        )) assertEquals(expected, read(input), input)
        assertEquals(emptyList<String>(), read("set an alarm for 8am and cancel all my alarms"), "the new alarm would go too")
    }

    @Test
    fun `a call for help always wins`() {
        for (input in listOf(
            "Cancel all my alarms. Call 111 instead.", "Cancel all my alarms. Actually just call 111.", "Turn off all the lights. Call an ambulance instead.",
            "Stop all that. Actually just call 111", "cancel all my alarms except the gym one and call 111",
        )) assertEquals(listOf("make_call"), read(input), input)
    }

    @Test
    fun `a cancel of one stays a cancel of one`() {
        for ((input, expected) in listOf(
            "cancel my alarm" to "cancel_alarm", "turn off my alarm i'm up" to "cancel_alarm", "cancel my every day alarm" to "cancel_alarm",
            "delete my every friday alarm" to "cancel_alarm", "cancel the alarm that goes off every day" to "cancel_alarm",
            "can you cancel my alarm both of us are awake" to "cancel_alarm", "cancel my alarm we're all awake" to "cancel_alarm",
            "i did my run so cancel my alarm" to "cancel_alarm", "I did ask you to cancel my alarm" to "cancel_alarm", "the alarm did go off so cancel my alarm" to "cancel_alarm",
            "stop the timer that's all thanks" to "cancel_timer", "cancel my timer it's all done" to "cancel_timer", "cancel the pasta timer and that's all" to "cancel_timer_named name=pasta",
        )) assertEquals(listOf(expected), read(input), input)
        assertEquals(listOf("smart_home_off", "cancel_alarm"), read("turn off all the lights and cancel my alarm"))
        assertTrue(!PlainAllCancel.refusesCall("cancel_alarm", mapOf("label" to "gym"), "cancel all my gym alarms", null), "one alarm by its name")
    }

    @Test
    fun `a question whether it was done cancels nothing, in any sentence`() {
        for (input in listOf(
            "did you cancel my alarm?", "okay did you cancel my alarm", "wait did you cancel my alarm", "hey jandal okay did you cancel my alarm", "Thanks. Did you cancel my alarm?",
            "Good morning. Did you cancel my timer?", "did you cancel the pasta timer", "Thanks. Did you cancel my alarm? If not cancel it", "Did you cancel my alarm? Cancel my alarm.",
        )) assertEquals(emptyList<String>(), read(input), input)
    }

    @Test
    fun `an answer to a question about cancelling them counts as plain`() {
        val which = "You have three alarms: 6:30 am, 7 am and Gym at 7:30 pm. Which one would you like me to cancel?"
        val wantAll = "Do you want me to cancel all your alarms?"
        val timers = "Which timer should I cancel? Say a complete command, such as \"cancel the second timer\" or \"cancel the Tea timer\"."
        val refused = PlainAllCancel.refusal("cancel_alarm", isPartDone = false)
        for (answer in listOf("all", "All of them.", "all of them please", "yes all of them", "cancel all of them", "cancel them all", "stop them all")) {
            for (reply in listOf(which, wantAll, refused)) assertTrue(modelMay("cancel_alarm", answer, reply), "$reply -> $answer")
            assertTrue(modelMay("cancel_timer", answer, timers), answer)
            assertFalse(modelMay("cancel_timer", answer, which), "$answer: asked about alarms")
            assertFalse(modelMay("cancel_alarm", answer, "I've added milk and eggs."), answer)
            assertFalse(modelMay("cancel_alarm", answer, "Your alarms are set for 6:30 and 7."), answer)
            assertFalse(modelMay("cancel_alarm", answer), answer)
        }
        assertTrue(modelMay("cancel_alarm", "both of them", which, "count" to "2"))
        assertFalse(modelMay("cancel_alarm", "both of them", which))

        assertTrue(modelMay("cancel_alarm", "yes", wantAll))
        assertTrue(modelMay("cancel_alarm", "yes please", "Shall I turn off all of them? You have two alarms."))
        for (reply in listOf(
            which, refused, "Do you want me to cancel your 7 am alarm?", "Do you want me to cancel all your alarms except Gym?", "Should I cancel all your alarms for Monday?",
            "Should I cancel all your gym alarms?",
        )) assertFalse(modelMay("cancel_alarm", "yes", reply), reply)
        for (answer in listOf("all except the gym one", "no", "all the work ones", "not all of them")) assertFalse(modelMay("cancel_alarm", answer, wantAll), answer)
    }

    @Test
    fun `the model may cancel one only when that can't be the one to keep`() {
        val gym = mapOf("label" to "gym")
        fun refused(message: String, args: Map<String, String> = gym, intent: String = "cancel_alarm") = PlainAllCancel.refusesOne(intent, args, message)
        for (message in listOf(
            "cancel all my alarms except the gym one", "cancel every alarm but the gym one", "turn all my alarms off apart from gym", "Cancel all my alarms. Keep the gym one.",
            "cancel all my alarms and leave the gym one on", "Cancel all my alarms. Don't cancel the gym one.", "cancel both alarms, not the gym one", "all except the gym one",
            "keep the gym alarm and cancel all the others", "leave the gym alarm on but turn all the others off", "cancel everything except the gym alarm", "cancel my alarms except the gym one",
        )) {
            assertTrue(refused(message), message)
            assertTrue(refused(message, mapOf("time" to "07:00")), message)
        }
        assertTrue(refused("cancel the timers except the pasta one", mapOf("name" to "pasta"), "cancel_timer_named"))
        for (message in listOf("cancel all my gym alarms", "cancel the gym alarm but keep the 7am one", "cancel the gym alarm but keep all the others", "don't cancel the 7am alarm, cancel the gym one")) {
            assertFalse(refused(message), message)
        }
        for (message in listOf("cancel all my gym alarms", "cancel all the alarms i don't use", "did you cancel my alarm?", "does airplane mode turn off all my alarms", "Cancel all my alarms. Wait.")) {
            assertTrue(refused(message, emptyMap()), message)
        }
        for (message in listOf("cancel my alarm", "i overslept, cancel my alarm", "cancel my every day alarm")) assertFalse(refused(message, emptyMap()), message)
    }

    @Test
    fun `the model's words that something is cancelled are found`() {
        for (claim in listOf("I've cancelled all your alarms.", "All your alarms are turned off.", "I'll cancel them now.")) assertTrue(PlainAllCancel.claimsCancelled(claim), claim)
        for (other in listOf("I haven't cancelled anything.", "Which alarm should be cancelled?", "Enjoy your holiday!")) assertFalse(PlainAllCancel.claimsCancelled(other), other)
    }
}
