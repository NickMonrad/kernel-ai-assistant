package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3007: a command that the next sentence takes back does not run. */
class RouterCommandTakeBackTest {

    private val router = QuickIntentRouter()

    /** What the turn runs or asks for, its reply lines, and what the model answers (without acting). */
    private fun outcome(input: String): String = when (val result = router.route(input)) {
        is RouteResult.Clauses -> listOf(
            result.clauses.joinToString("+") { name(it.result) },
            result.skipped.joinToString(" ") { QuickIntentRouter.wontLine(it) },
            result.handOff?.also { assertNotNull(it.frame, input) }?.handOff.orEmpty(),
        ).filter { it.isNotEmpty() }.joinToString(" / ")
        else -> name(result)
    }

    private fun name(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> result.intent.intentName
        is RouteResult.NeedsSlot -> "ask " + result.intent.intentName
        is RouteResult.ClassifierMatch -> result.intent.intentName
        is RouteResult.FallThrough -> if (result.frame == null) "model" else "read-only model"
        is RouteResult.Clauses -> "clauses"
    }

    private fun assertOutcomes(vararg rows: Pair<String, String>) =
        assertEquals(rows.joinToString("\n") { "${it.first} => ${it.second}" }, rows.joinToString("\n") { "${it.first} => ${outcome(it.first)}" })

    private val nothing = QuickIntentRouter.NOTHING_DONE_REPLY

    @Test
    fun `a command followed only by a take-back runs nothing and says so`() {
        val commands = listOf(
            "Delete all my alarms.", "Cancel my alarm.", "Cancel my 7am alarm.", "Cancel the timer.", "Remove eggs from my shopping list.",
            "Call Mum.", "Set a timer for 5 minutes.", "Set an alarm for 7am.", "Turn on the torch.", "Play some jazz.",
            "Remind me to buy milk at 5pm.", "Add milk to my shopping list.", "Can you delete all my alarms?", "Hey Jandal, delete all my alarms.",
        )
        val takeBacks = listOf(
            "No, don't.", "No don't.", "No, don\u2019t.", "Actually, don't.", "Don't.", "Don't bother.", "Please don't do that.", "Don't do it.",
            "Never mind.", "Nevermind.", "Scrap that.", "Forget it.", "Wait, no.", "Actually no.",
            "No, wait, don't.", "No, stop.", "On second thoughts, no.", "No, don't. Never mind.", "Never mind. Thanks.", "Wait. Don't.",
            "Hmm, no, don't.", "Nope, don't.", "Oops, no, don't.", "Er, don't.", "Yeah, nah, don't.", "Stop! Don't!", "Stop, don't.",
            "Don't you dare.", "No, don't you dare.",
        )
        val wrong = commands.flatMap { command -> takeBacks.map { "$command $it" } }
            // "Stop" after ending one timer or alarm: see the test about a ringing timer.
            .filterNot { said -> said.endsWith(" No, stop.") && listOf("my alarm.", "7am alarm.", "the timer.").any { it in said } }
            .filter { outcome(it) != nothing }
        assertEquals(emptyList<String>(), wrong.map { "$it => ${outcome(it)}" })
    }

    @Test
    fun `the same command negated takes it back`() = assertOutcomes(
        "Delete all my alarms. No, don't delete them." to nothing,
        "Delete all my alarms. Don't delete all my alarms." to nothing,
        "Call Mum. No, don't call her." to nothing,
        "Turn on the lounge light. Don't turn it on." to nothing,
    )

    @Test
    fun `a don't stops only the last command, and keeps only what ran before`() = assertOutcomes(
        "Turn on the torch. Turn off the wifi. No, don't." to "toggle_flashlight_on / I won't turn off the wifi.",
        // These did not run the first command before, so nothing runs.
        "Set a timer for 5 minutes. Delete all my alarms. No, don't." to nothing,
        "Call Mum. Turn on the torch. No, don't." to nothing,
        // One sentence, or a take-back that may mean all of them.
        "Turn on the torch and turn off the wifi. No, don't." to nothing,
        "Turn on the torch. Turn off the wifi. Never mind." to nothing,
        "Turn on the torch. Turn off the wifi. No, don't. Never mind." to nothing,
    )

    @Test
    fun `what else was said is answered, and nothing new runs`() = assertOutcomes(
        "Delete all my alarms. No, don't. I've fallen." to "I won't delete all your alarms. / I've fallen.",
        "I've fallen. Delete all my alarms. No, don't." to "I won't delete all your alarms. / I've fallen.",
        "Check on my dad, he has fallen. Turn on the torch. No, don't." to "read-only model",
        "Show me what to do, she is choking. Set a timer for 5 minutes. No, don't." to "read-only model",
        "Cancel my alarm. No, don't, I still need it." to "I won't cancel your alarm. / I still need it.",
    )

    /** The words after the take-back may end up in the name or title of the command ("Mum. No, don't, I still need them"). */
    @Test
    fun `a taken-back command does not run with the words after it as its name`() {
        val commands = listOf(
            "Call Mum.", "Forget my dog's name.", "Remove Mum's birthday.", "Remind me to buy bread.",
            "Add dentist to my calendar on Friday at 3pm.", "Turn on the lounge light.", "Play some jazz.", "Open the camera.",
            "Navigate to Taupo.", "Delete all my alarms.", "Cancel the timer.", "Set a timer for 5 minutes.", "Add eggs to my shopping list.",
        )
        val ends = listOf(
            "No, don't, I still need them.", "No, don't. I've fallen.", "Never mind. I've fallen.", "Cancel that. My chest hurts.",
            "Don't. She is asleep.", "No, don't. What's the time?",
        )
        val ran = commands.flatMap { command -> ends.map { "$command $it" } }.filter { said ->
            val result = router.route(said)
            // The question after it may be answered in place; the command may not run.
            if (result is RouteResult.Clauses) result.clauses.any { name(it.result) != "get_time" } else name(result) !in setOf("read-only model", "model", "get_time")
        }
        assertEquals(emptyList<String>(), ran.map { "$it => ${outcome(it)}" })
    }

    @Test
    fun `other commands, messages and names keep their route`() = assertOutcomes(
        "Cancel my alarm. Don't turn on the torch." to "cancel_alarm / I won't turn on the torch.",
        "Cancel the timer. Don't cancel the alarm." to "cancel_timer / I won't cancel the alarm.",
        "Cancel that alarm." to "cancel_alarm",
        "Cancel the timer. Never mind the alarm." to "read-only model",
        "Delete all my alarms. Yes." to "cancel_alarm",
        "Delete all my alarms. Thanks." to "cancel_alarm",
        "Text Sarah don't wait up." to "model",
        "Text Sarah I'm late. No, don't wait up." to "send_sms",
        "Text Sarah I'm late. Never mind." to "send_sms",
        "Text Sarah I'm late. Don't send it." to "send_sms",
        "Play Don't Stop." to "play_media",
        "Never mind." to "model",
        "No." to "model",
    )

    @Test
    fun `a text is taken back only by words that cannot be part of it`() = assertOutcomes(
        "Text Sarah I'm late. No, don't send it." to nothing,
        "Text Sarah I'm late. Actually, don't send that text." to nothing,
    )

    @Test
    fun `speech without punctuation - a delete, a cancel or a call that ends in a take-back`() {
        val commands = listOf("delete all my alarms", "cancel the pasta timer", "remove eggs from my shopping list", "call mum", "ring dad")
        val ends = listOf("no don't", "actually don't", "no wait don't", "never mind", "nevermind", "scrap that", "wait no", "actually no", "hmm no don't")
        val wrong = commands.flatMap { command -> ends.map { "$command $it" } }.filter { outcome(it) != nothing }
        assertEquals(emptyList<String>(), wrong)
        // A name or a text may hold the words, other commands are not covered, and one word is too little.
        listOf(
            "cancel the alarm called never mind", "cancel the timer called no don't", "call the no don't hotline", "call nevermind records",
            "text sarah no don't", "remind me to tell sam no don't", "play never mind", "call the bar called never mind",
            "delete the alarm labelled wait no", "call mum don't call dad", "set a timer for 5 minutes no don't", "call mum don't", "call mum now",
        ).forEach { assertEquals(false, outcome(it) == nothing, it) }
    }

    /** #3022 review H1: the same verb in the other direction is another command, or only care. */
    @Test
    fun `the opposite direction does not take a command back`() {
        assertOutcomes(
            "Turn on the torch. Don't turn it off." to "toggle_flashlight_on / I won't turn it off.",
            "Turn on the lounge light. Don't turn it off." to "smart_home_on / I won't turn it off.",
            "Turn on the lights. Don't turn them off." to "smart_home_on / I won't turn them off.",
            "Turn on the lounge light. Don't turn it up." to "smart_home_on / I won't turn it up.",
            "Turn the volume up. Don't turn it down." to "set_volume / I won't turn it down.",
            "Turn off the alarm. Don't turn it on." to "cancel_alarm / I won't turn it on.",
            "Turn on bluetooth. Please don't turn it off." to "toggle_bluetooth / I won't turn it off.",
            "Turn on airplane mode. Do not turn it off." to "toggle_airplane_mode / I won't turn it off.",
            // The same direction, or none, does.
            "Turn on the torch. Don't turn it on." to nothing,
            "Turn the volume up. Don't turn it up." to nothing,
            "Turn on the torch. Don't turn it." to nothing,
        )
    }

    /** #3022 review H2. */
    @Test
    fun `the same command about something else does not take it back`() = assertOutcomes(
        "Cancel my Monday alarm. Don't cancel my Tuesday alarm." to "cancel_alarm / I won't cancel your Tuesday alarm.",
        "Cancel my alarm for tomorrow. Don't cancel my alarm for Friday." to outcome("Cancel my alarm for tomorrow. Don't cancel the timer.")
            .replace("cancel the timer", "cancel your alarm for Friday"),
        "Cancel my 7am alarm. Don't cancel my 8am alarm." to "cancel_alarm / I won't cancel your 8am alarm.",
        "Cancel my 7am alarm. Don't cancel them." to "cancel_alarm / I won't cancel them.",
        "Cancel my alarm. Don't cancel all my alarms." to "cancel_alarm / I won't cancel all your alarms.",
        "Cancel the timer. Don't cancel the timer called eggs." to "cancel_timer / I won't cancel the timer called eggs.",
        "Call Mum. Don't call Dad." to "make_call / I won't call Dad.",
        "Delete all my alarms. Don't leave any." to "cancel_alarm / I won't leave any.",
        "Delete all my alarms. Don't delete my alarms." to nothing,
        "Delete all my alarms. Don't delete any." to nothing,
        "Call Alex. Don't call them." to nothing,
    )

    /** #3022 review M1: "it" is the thing, unless the command makes, starts, calls or opens something. */
    @Test
    fun `cancel it after a question, a lookup or a stop command is about the thing`() {
        listOf(
            "Check my timer. Cancel it.", "Show my alarms. Cancel it.", "How long is left on my timer? Cancel it.", "Stop the timer. Cancel it.",
            "Is there a timer running? Cancel it.", "Find my 7am alarm. Cancel it.", "There's an alarm at 7. Cancel it.",
            "Pause the timer. Cancel it.", "Cancel the alarm. Cancel that.", "Delete the 7am alarm. Cancel it.", "Turn off the timer. Cancel it.",
            "Forget my address. Forget it.", "Call 111. Oh no.", "Call 111. Oh no, stop.", "Stop the timer. No, stop.", "Turn off the alarm. No, stop!",
        ).forEach { assertTrue(outcome(it) != nothing, it) }
        assertOutcomes(
            "Set a timer for 5 minutes. Cancel it." to nothing,
            "Call Mum. Cancel that." to nothing,
            "Turn on the torch. Cancel that." to nothing,
        )
    }

    /** #3022 review M3 and the coordinator's decision on a bare "No." and "Stop.". */
    @Test
    fun `more ways to take a command back`() = assertOutcomes(
        "Cancel my alarm. No, don't delete it." to nothing,
        "Delete all my alarms. No, don't cancel them." to nothing,
        "Call Mum. Don't ring her." to nothing,
        "Phone Dad. No, don't ring him." to nothing,
        "Delete all my alarms. Turn on the torch. No, don't delete them." to "toggle_flashlight_on / I won't delete all your alarms.",
        "Delete all my alarms. Turn on the torch. Don't delete my alarms." to "toggle_flashlight_on / I won't delete all your alarms.",
        "Delete all my alarms and turn on the torch. Don't delete my alarms." to "toggle_flashlight_on / I won't delete all your alarms.",
        "Delete all my alarms and call Mum. No, don't call her." to "cancel_alarm / I won't call Mum.",
        "Turn on the torch, no don't." to nothing,
        "Set a timer for 5 minutes, no, don't." to nothing,
        "Set a timer for 5 minutes, never mind." to nothing,
        "Call Mum, no, don't call her." to nothing,
        "Play some jazz, actually don't." to nothing,
        "Hey Jandal. Delete all my alarms. No, don't." to nothing,
        "Delete all my alarms. No." to nothing,
        "Remove eggs from my shopping list. Nope." to nothing,
        "Call Mum. No." to nothing,
        "Call Mum. Stop!" to nothing,
        "delete all my alarms no don't delete them" to nothing,
        // Not after these.
        "Turn on the torch. No." to "toggle_flashlight_on",
        "Turn on the torch. Stop." to "toggle_flashlight_on",
        "Delete all my alarms. Wait." to "cancel_alarm",
        "Delete all my alarms. Actually." to "cancel_alarm",
        "Play Nirvana, Nevermind." to "play_media",
        "Remind me at 5pm to tell Sam no. Don't." to "add_reminder",
        "Next track. Don't." to nothing,
        "set a timer for 5 minutes no don't" to "set_timer",
    )

    /** #3022 review M4: the model could claim it did it, so the reply names it. */
    @Test
    fun `a new command after a take-back is named, not run and not given to the model`() = assertOutcomes(
        "Call Mum. No, don't. Call Dad." to "I won't call Mum. I haven't done the rest yet: call Dad. Ask me again.",
        "Call Mum. Never mind. Call Dad." to "I won't call Mum. I haven't done the rest yet: call Dad. Ask me again.",
        "Set a timer for 5 minutes. No, don't. Set a timer for 10 minutes." to
            "set_timer / I won't set a timer for 5 minutes.",
        "Call Mum. No, don't. Call Dad. I've fallen." to
            "I won't call Mum. I haven't done the rest yet: call Dad. Ask me again. / I've fallen.",
        "Delete all my alarms. No, don't. Call Dad, I've fallen." to "I won't delete all your alarms. / Call Dad, I've fallen.",
        "Delete all my alarms. No, don't. My baby is choking." to "I won't delete all your alarms. / My baby is choking.",
        "Delete all my alarms. No, don't. Turn on the torch." to "toggle_flashlight_on / I won't delete all your alarms.",
    )

    /** #3022 review M5. */
    @Test
    fun `a text is taken back by its own name only`() = assertOutcomes(
        "Text Sarah I'm late. Don't send that message." to nothing,
        "Text Sarah we changed our minds. Please don't send that email." to "send_sms",
        "Text Sarah I've read the letter. Ok, don't send it." to "send_sms",
        "Email Tama saying I'm late. Actually, don't send the email." to nothing,
        "Email Tama saying I'm late. Don't send that text." to "ask send_email",
    )

    /** #3022 review round 2: "it" is about the last command it fits, and a "don't stop it" about what was just started. */
    @Test
    fun `it does not take back an earlier command when a later one fits`() = assertOutcomes(
        "Turn off the torch. Turn on the wifi. Don't turn it off." to "toggle_flashlight_off+toggle_wifi / I won't turn it off.",
        "Turn off the torch. Switch on the wifi. Don't turn it off." to "toggle_flashlight_off+smart_home_on / I won't turn it off.",
        "Turn off the lounge light. Turn on the kitchen light. Don't turn it off." to "smart_home_off+smart_home_on / I won't turn it off.",
        "Turn off the lounge light and turn on the kitchen light. Don't turn it off." to "smart_home_off+smart_home_on / I won't turn it off.",
        "Turn on the lounge light and turn off the kitchen light. Don't turn it on." to "smart_home_on+smart_home_off / I won't turn it on.",
        "Cancel my 7am alarm. Set an alarm for 8am. Don't cancel it." to "cancel_alarm+set_alarm / I won't cancel it.",
        "Cancel my alarm and set a timer for 5 minutes. Don't cancel it." to "cancel_alarm+set_timer / I won't cancel it.",
        "Cancel all my alarms. Set an alarm for 8am. Don't cancel that." to "cancel_alarm+set_alarm / I won't cancel that.",
        "Stop the music. Set a timer for 5 minutes. Don't stop it." to "stop_media+set_timer / I won't stop it.",
        "Stop the timer. Play some jazz. Don't stop it." to "cancel_timer+play_media / I won't stop it.",
        "Remove eggs from my shopping list. Add milk to my shopping list. Don't remove it." to
            "remove_from_list+add_to_list / I won't remove it.",
        // No later command fits.
        "Delete my 7am alarm. Turn on the torch. Don't delete it." to "toggle_flashlight_on / I won't delete your 7am alarm.",
        "Delete my 7am alarm and turn on the torch. Don't delete it." to "toggle_flashlight_on / I won't delete your 7am alarm.",
        "Turn off the torch. Set a timer for 5 minutes. Don't turn it off." to "set_timer / I won't turn off the torch.",
        "Turn on the torch. Call Mum. Don't turn it on." to "make_call / I won't turn on the torch.",
        "Call Mum. Turn on the torch. Don't call her." to "toggle_flashlight_on / I won't call Mum.",
    )

    private val emergencyCalls = listOf(
        "Call 111", "Ring 111", "Dial 000", "Phone 112", "Call 911", "Call 999", "Call 1-1-1", "Call an ambulance", "Call the police", "Call the fire brigade",
        "Give the police a call",
    )

    /** True when the reply says that the call, or everything, was not done. */
    private fun takenBack(input: String): Boolean = (router.route(input) as? RouteResult.Clauses)?.skipped.orEmpty()
        .any { it == nothing || Regex("^don't (?:call|ring|dial|phone|give)\\b(?! (?:them|him)$)").containsMatchIn(it) }

    /** #3022 review round 2: words that may be meant for someone in the room do not stop a call for help. Routes only. */
    @Test
    fun `an emergency call goes on after words that may be for someone else`() {
        val ends = listOf(
            ". No.", ". No!", ". Stop!", ". No, stop!", ". No, no, no!", ". No, please.", ". Oh no, oh no.", ". Don't!", ". Please don't!", ". Don't do it!",
            ". Don't do that.", ". No, don't do it.", ". Don't you dare!", ". Stop, don't!", ". Wait, don't!", ". Oh no, don't!", ". Don't call him!",
            ". No, don't, he's choking.", ". No, don't, stay still.", ". No, please don't!", ". Actually, no.",
            ", no no no.", ", oh no, oh no.", ", don't do it!", ", oh my god, no, no.", ", please don't.", " - no, no.",
            " oh no no", " oh no oh no", " no no no", " oh my god no no", " oh my god my god no no", " oh no don't", " no stop", " no no don't do it",
        )
        val stopped = emergencyCalls.flatMap { call -> ends.map { call + it } }.filter(::takenBack)
        assertEquals(emptyList<String>(), stopped.map { "$it => ${outcome(it)}" })
        assertOutcomes(
            "Call 111. Don't do it!" to "make_call",
            "Call the police. Don't you dare!" to "make_call",
            "Turn on the torch and call 111. Don't do it!" to "make_call / I haven't done the rest yet: turn on the torch. Ask me again.",
            "Call 111 and turn on the torch. Don't do it!" to "make_call / I haven't done the rest yet: turn on the torch. Ask me again.",
        )
    }

    @Test
    fun `an emergency call is taken back by clear words`() {
        val ends = listOf(
            ". No, don't.", ". Never mind.", ". Cancel that.", ". Don't call them.", ". Don't bother.", ". Actually, don't.", ". No, never mind.",
            ". No, don't bother.", ". Actually, cancel that.", ". No, don't call them.", ". Please don't call them.", ". Sorry, never mind.",
            ", no, don't.", ", never mind.",
        )
        val calls = emergencyCalls - "Give the police a call"
        val went = calls.flatMap { call -> ends.map { call + it } }.filter { outcome(it) != nothing }
        assertEquals(emptyList<String>(), went.map { "$it => ${outcome(it)}" })
        assertOutcomes(
            "call 111 no don't" to nothing,
            "call an ambulance never mind" to nothing,
            "Call an ambulance. No, don't. I've fallen." to "I won't call an ambulance. / I've fallen.",
            // Other calls are as before.
            "Call Mum. Don't do it." to nothing,
            "Call Mum. No, stop!" to nothing,
        )
    }

    /** "Oh no" is never a take-back, however often it is said. */
    @Test
    fun `oh no repeated is not a take-back`() =
        listOf("Call Mum, oh no, oh no.", "Call Mum. Oh no, oh no.", "call mum oh my god no no", "call mum oh no oh no")
            .forEach { assertTrue(!takenBack(it), "$it => ${outcome(it)}") }

    @Test
    fun `the order of the words counts`() = assertOutcomes(
        "Navigate from Taupo to Napier. Don't navigate from Napier to Taupo." to "navigate_to / I won't navigate from Napier to Taupo.",
        "Navigate from Taupo to Napier. Don't navigate from Taupo to Napier." to nothing,
        "Turn the torch on. Don't turn on the torch." to nothing,
        "Turn on the torch. Don't turn off the torch." to "toggle_flashlight_on / I won't turn off the torch.",
    )

    /** The timer or alarm may be ringing, so "Stop!" means "make it stop". */
    @Test
    fun `stop after ending one timer or alarm is not a take-back`() {
        assertOutcomes(
            "Cancel the timer. Stop!" to "cancel_timer",
            "Clear the timer. Stop." to "cancel_timer",
            "Cancel the alarm! Stop!" to "cancel_alarm",
            "Cancel my alarm. Stop." to "cancel_alarm",
            "Cancel the timer. Stop. It's loud." to "cancel_timer",
            // More than one, or something else.
            "Delete all my alarms. Stop!" to nothing,
            "Delete all my alarms. No, stop." to nothing,
            "Remove eggs from my shopping list. Stop." to nothing,
            // The other take-backs count.
            "Cancel the timer. No, don't." to nothing,
            "Cancel the timer. Stop, don't." to nothing,
            "Cancel the timer. Never mind." to nothing,
            "Cancel my alarm. No." to nothing,
            "Cancel the timer. No. It's done." to "I won't cancel the timer. / It's done.",
        )
        listOf(
            "Cancel the timer. No, stop!", "Cancel my alarm. Ok, stop.", "Cancel my 7am alarm. Stop, please.", "Cancel the timer, no, stop!",
            "cancel the timer no stop",
        ).forEach { assertTrue(!takenBack(it), "$it => ${outcome(it)}") }
    }

    /** #3007 with #2999: the half-hour step is inside the route that a take-back stops. */
    @Test
    fun `a reminder or alarm for half 5 is taken back`() {
        assertOutcomes(
            "Set an alarm for half 5. No, don't." to nothing,
            "Remind me to feed the cat at half 5. No, don't." to nothing,
            "Remind me at half 5 to call mum. No, don't." to nothing,
        )
        val kept = router.route("Remind me at half 5 to feed the cat.") as RouteResult.RegexMatch
        assertEquals("add_reminder" to "17:30", kept.intent.intentName to kept.intent.params["time"])
    }

    /** #3031: the voice forms of an emergency number go on after unclear words, and stop after clear ones. */
    @Test
    fun `a spoken emergency number is a call for help`() {
        val calls = listOf("call 1:11", "call triple 1", "call 1 double 1", "I need an ambulance")
        val stopped = calls.flatMap { call -> listOf(" don't do it", " oh no no", ". Don't do it!", ". Please don't!").map { call + it } }.filter(::takenBack)
        assertEquals(emptyList<String>(), stopped.map { "$it => ${outcome(it)}" })
        assertOutcomes(
            "call triple 1. No, don't." to nothing,
            "Call 1:11. Never mind." to nothing,
            "Call Mum. No, don't. Call 111." to "make_call / I won't call Mum.",
        )
    }

    /** True when a model that may run or change something gets any words of the turn. */
    private fun modelMayAct(input: String): Boolean = when (val result = router.route(input)) {
        is RouteResult.FallThrough -> result.frame == null
        is RouteResult.Clauses -> result.handOff != null && result.handOff?.frame == null
        else -> false
    }

    private val harmless = listOf(
        "I'm feeling a bit flat today.", "I've got a sore knee.", "It's nice out.", "My dog is called Rex.", "Rugby was good last night.",
        "I think I'll sleep in.", "Tell me a joke.", "What's the capital of Peru?", "Good morning.", "That was silly.", "Sorry about that.",
        "I'm feeling a bit flat today. I'm not sure why.", "Sarah said set a timer for 5 minutes.",
    )

    /** The model could still do what was taken back, so after a take-back it may answer but not act, whatever is said. */
    @Test
    fun `after a take-back the model may not act on anything that was said`() {
        val commands = listOf(
            "Delete all my alarms.", "Cancel my 7am alarm.", "Add milk to my shopping list.", "Call Mum.", "Turn on the torch.",
            "Set a timer for 5 minutes.", "Remember my gate code is 7719.", "Turn on the torch. Delete all my alarms.",
        )
        val backs = listOf("No, don't.", "Actually, don't.", "Never mind.", "No, don't. Never mind.")
        val turns = commands.flatMap { command -> backs.flatMap { back -> harmless.map { "$command $back $it" } } } + harmless.flatMap {
            listOf(
                "Delete all my alarms. Don't delete them. $it", "Delete all my alarms. No. $it", "$it Delete all my alarms. No, don't.",
                "Delete all my alarms. No, don't, ${it.replaceFirstChar(Char::lowercase)}", "Text Sarah I'm late. No, don't send it. $it",
            )
        }
        assertEquals(emptyList<String>(), turns.filter(::modelMayAct))
        val long = "Delete all my alarms. No, don't. " + "I'm feeling a bit flat today and I can't say why. ".repeat(5)
        assertTrue(!modelMayAct(long) && router.route(long) is RouteResult.FallThrough)
        assertOutcomes(
            "Delete all my alarms. No, don't. I'm feeling a bit flat today." to "I won't delete all your alarms. / I'm feeling a bit flat today.",
            "Cancel my 7am alarm. No, don't. I've got a sore knee." to "I won't cancel your 7am alarm. / I've got a sore knee.",
            "What is 7 times 8? No, don't. I'm feeling a bit flat today." to "I won't do that. / I'm feeling a bit flat today.",
        )
        // Without a take-back the model may act as before.
        assertTrue(modelMayAct("Cancel my 7am alarm. I'm feeling a bit flat today.") == modelMayActOnDev("Cancel my 7am alarm. I'm feeling a bit flat today."))
        assertTrue(modelMayAct("Move my alarm to 8."))
    }

    private fun modelMayActOnDev(input: String) = (router.routeTurn(input) as? RouteResult.FallThrough)?.let { it.frame == null } == true

    /** The other direction: the route left these turns to a model that could act, so a plain command after the take-back runs. */
    @Test
    fun `a new command after a take-back still runs`() = assertOutcomes(
        "Delete all my alarms. No, don't. Set a timer for 5 minutes." to "set_timer / I won't delete all your alarms.",
        "Delete all my alarms. No, don't. Set a timer for 5 minutes, please." to "set_timer / I won't delete all your alarms.",
        "Delete all my alarms. No, don't. Can you set a timer for 5 minutes?" to "set_timer / I won't delete all your alarms.",
        "Delete all my alarms. No, don't. Remind me at 5pm to feed the cat." to "add_reminder / I won't delete all your alarms.",
        "Delete all my alarms. No, don't. Turn on the torch." to "toggle_flashlight_on / I won't delete all your alarms.",
        "Cancel my 7am alarm. No, don't. Turn on the torch." to "toggle_flashlight_on / I won't cancel your 7am alarm.",
        "Cancel my 7am alarm. No, don't. Text Sarah I'm late." to "send_sms / I won't cancel your 7am alarm.",
        "Cancel my 7am alarm. No, don't. Remember my dog is called Rex." to "save_memory / I won't cancel your 7am alarm.",
        "Delete all my alarms. No, don't. Text Sarah I'm late. I'm feeling a bit flat today." to "send_sms / I won't delete all your alarms.",
    )

    /** The number or service the turn opens the dialler for, or null. */
    private fun dials(input: String): String? = when (val result = router.route(input)) {
        is RouteResult.RegexMatch -> result.takeIf { it.intent.intentName == "make_call" }
        is RouteResult.Clauses -> result.emergencyCall
        else -> null
    }?.intent?.params?.get("contact")?.let(EmergencyCall::target)

    /** #3007: a call for help is never lost to the command that was taken back before it. */
    @Test
    fun `a call for help after a take-back opens the dialler`() {
        val taken = listOf("Call Mum. No, don't", "Delete all my alarms. No, don't", "Turn on the torch. Actually, don't", "Set an alarm for 7am. No, don't")
        val help = listOf(
            "Call 111.", "Call 111, I've fallen.", "Send help.", "Emergency!", "111.", "111 now!", "Call an ambulance.", "I need an ambulance.",
            "Can you ring 111 please?", "Get me an ambulance.", "Make an emergency call.",
            // #3064
            "911.", "Call triple zero.", "Give the police a call.", "Call 111 and turn on the torch.", "Emergency and turn on the torch.",
            "He's not breathing call 111 and turn on the torch.",
        )
        val turns = taken.flatMap { t -> help.flatMap { h -> listOf("$t. $h", "$t, ${h.replaceFirstChar(Char::lowercase)}") } } + help.flatMap {
            listOf(
                "Turn on the torch. Call Mum. No, don't. $it", "Call Mum. Never mind. $it", "Call Mum. No, don't. I've fallen. $it",
                "Text Sarah I'm late. No, don't send it. $it", "Call Mum. No, don't. $it Don't do it!", "Call Mum. No, don't. $it Stop!",
                "Remember the gate is locked. Call Mum. No, don't. $it", "Call Mum. No, don't. Turn on the torch. $it",
                "Call Mum. No, don't. $it Turn on the torch. No, don't.",
                "Remember the gate is locked. Don't save that. $it", "Remember the gate is locked. Never mind. $it",
                "Remember the gate is locked. Don't save that, ${it.replaceFirstChar(Char::lowercase)}",
                "Remember the ladder is broken. Don't keep it, ${it.replaceFirstChar(Char::lowercase)}",
            )
        } + listOf("Call 111. No, don't. Call an ambulance.", "Call an ambulance. No, don't. Call 111.", "Call 111. No, don't. Call 111.")
        assertEquals(emptyList<String>(), turns.filter { dials(it) == null }.map { "$it => ${outcome(it)}" })
        assertOutcomes(
            "Call Mum. No, don't, call 111." to "make_call / I won't call Mum.",
            "Delete all my alarms. No, don't. Send help." to "make_call / I won't delete all your alarms.",
            "Turn on the torch. Call Mum. No, don't. Send help." to "make_call / I won't call Mum. I haven't done the rest yet: turn on the torch. Ask me again.",
            "Turn on the torch. Call Mum. Never mind. Send help." to "make_call / I won't turn on the torch. I won't call Mum.",
            // "I won't call 111." would be untrue beside the call.
            "Call 111. No, don't. Call an ambulance." to "make_call",
        )
    }

    @Test
    fun `a clear take-back after the call for help still stops it`() {
        val help = listOf("Call 111.", "Send help.", "Emergency!", "111.", "I need an ambulance.")
        val turns = help.flatMap {
            listOf(
                "Turn on the torch. No, don't. $it No, don't.", "Call Mum. No, don't. $it Never mind.", "Call Mum. No, don't. $it Don't bother.",
                "Remember the gate is locked. Don't save that. $it Never mind.", "Call Mum. No, don't. $it Turn on the torch. Never mind.",
            )
        }
        assertEquals(emptyList<String>(), turns.filter { dials(it) != null }.map { "$it => ${outcome(it)}" })
    }

    @Test
    fun `words about a call for help after a take-back are not a call`() {
        val words = listOf(
            "What happens if I call 111?", "Should I call an ambulance?", "My mum said call 111", "Never call 111.", "Don't call 111.",
            "If there is a fire, call 111.", "The sign said, call 111.", "Translate this: Help! Call an ambulance!", "I've fallen.", "Who can I call?",
        )
        val turns = words.flatMap {
            listOf("Call Mum. No, don't. $it", "Delete all my alarms. No, don't. $it", "Remember the gate is locked. Don't save that. $it", "Remember the gate is locked. Don't keep it. $it")
        }
        assertEquals(emptyList<String>(), turns.filter { dials(it) != null }.map { "$it => ${outcome(it)}" })
        // Words to be remembered are not a request.
        assertEquals(null, dials("Remember what to do in a fire. Get out. Call 111."))
    }

    private fun slots(input: String) = ((router.route(input) as? RouteResult.Clauses)?.clauses?.single()?.result as? RouteResult.RegexMatch)?.intent?.params

    /** "Set an alarm for 7am. Actually no. Make it 8am." */
    @Test
    fun `a new time after a taken-back alarm or timer is set`() {
        val eight = (router.route("Set an alarm for 8am.") as RouteResult.RegexMatch).intent.params
        for (said in listOf("Make it 8am.", "Set it for 8am.", "Set it to 8 am", "Change it to 8am.", "Make that 8:00am.", "8am.", "8 a.m.", "For 8am.", "Make it 8am please.", "Set an alarm for 8am.")) {
            for (back in listOf("Actually no.", "No, don't.", "Never mind.")) {
                val input = "Set an alarm for 7am. $back $said"
                assertEquals("set_alarm / I won't set an alarm for 7am.", outcome(input), input)
                assertEquals(eight, slots(input), input)
            }
        }
        for (said in listOf("Make it 10 minutes.", "10 minutes.", "Set it for 10 minutes.", "Set a timer for 10 minutes.")) {
            val input = "Set a timer for 5 minutes. Actually no. $said"
            assertEquals("set_timer / I won't set a timer for 5 minutes.", outcome(input), input)
            assertEquals("600", slots(input)?.get("duration_seconds"), input)
        }
        assertEquals("set_alarm / I won't set an alarm for 7am.", outcome("Set an alarm for 7am. No, don\u2019t. 8:30 p.m."))
        assertEquals("set_timer / I won't set a timer for 5 minutes.", outcome("Set a timer for 5 minutes. Actually no. 1 hour and 30 minutes."))
        assertEquals("5400", slots("Set a timer for 5 minutes. Actually no. Make it 1 hour and 30 minutes.")?.get("duration_seconds"))
        assertEquals("set_alarm / I won't set an alarm for 7am.", outcome("Set an alarm for 7am. No, don't, make it 8am."))
    }

    @Test
    fun `other words after a taken-back alarm or timer set nothing`() {
        val turns = listOf(
            "I get up at 8am.", "Make it tomorrow.", "8am on weekdays.", "Make it 10.", "Make it 8am tomorrow.", "Make it 25am.", "8am is too early.",
            "Make it 8am. I'm tired.", "10 minutes.", "Is 8am ok?", "Don't make it 8am.",
        ).map { "Set an alarm for 7am. Actually no. $it" } + listOf(
            "5 minutes is too long.", "Make it 10.", "Make it 8am.", "It takes 10 minutes.",
        ).map { "Set a timer for 5 minutes. Actually no. $it" } + listOf(
            "Set an alarm for 7am tomorrow. Actually no. Make it 8am.", "Set an alarm called gym for 7am. Actually no. Make it 8am.",
            "Set a timer for 5 minutes called eggs. Actually no. 10 minutes.", "Cancel my 7am alarm. No, don't. Make it 8am.",
            "Remind me at 5pm to feed the cat. Actually no. Make it 6pm.", "Set an alarm for 7am. Make it 8am.",
        )
        assertEquals(emptyList<String>(), turns.filter { "set_" in outcome(it) }.map { "$it => ${outcome(it)}" })
        assertEquals(emptyList<String>(), turns.dropLast(1).filter(::modelMayAct))
    }

    @Test
    fun `a clear take-back of the call for help wins when something follows it`() = assertOutcomes(
        "Call Mum. No, don't. Call 111. No, don't. I'm fine." to "I won't call Mum. I won't call 111. / I'm fine.",
        "Call Mum. No, don't. Call 111. No, don't. Call Dad." to
            "I won't call Mum. I won't call 111. I haven't done the rest yet: call Dad. Ask me again.",
        "Call Mum. No, don't. Call 111. No, don't. Turn on the torch." to
            "I won't call Mum. I won't call 111. I haven't done the rest yet: turn on the torch. Ask me again.",
        "Turn on the torch. No, don't. Call 111. Cancel that. What's the time?" to
            "I won't turn on the torch. I won't call 111. / What's the time?",
        "Remember the milk is off. Don't save that. Call 111. No, don't. I'm fine." to "I won't save that. / Call 111. No, don't. I'm fine.",
        "Remember the milk is off. Call Mum. No, don't. Call 111. No, don't. I'm fine." to "read-only model",
        "Turn on the wifi. Call Mum. No, don't. Call 111. No, don't. I'm fine." to
            "I won't call Mum. I won't call 111. I haven't done the rest yet: turn on the wifi. Ask me again. / I'm fine.",
        "Call Mum. No, don't. Call 111, I've fallen. No, don't. I'm fine." to "I won't call Mum. I won't make that call. / I'm fine.",
        "Call Mum. No, don't. Emergency! No, don't. I'm fine." to "I won't call Mum. I won't make that call. / I'm fine.",
        "Call Mum. No, don't. Call 111. No, don't." to nothing,
        // Not clear enough, or asked for again: the call goes on.
        "Call Mum. No, don't. Call 111. Scrap that. I'm fine." to "make_call / I won't call Mum.",
        "Call Mum. No, don't. Call 111. No, don't. Call 111." to "make_call / I won't call Mum.",
        "Call Mum. No, don't. Call 111. No, don't. Send help." to "make_call / I won't call Mum.",
    )

    @Test
    fun `a new time replaces only a plain alarm or timer`() {
        listOf(
            "Set an alarm for 7am on weekdays.", "Set an alarm for 7am every day.", "Set a recurring alarm for 7am.",
            "Set an alarm for 7am and 7:30am.", "Set an alarm for 7am tomorrow.",
        ).forEach { command ->
            listOf("Make it 8am.", "8am.").forEach { assertEquals(null, setBy("$command Actually no. $it"), "$command $it") }
        }
        listOf("Set a pasta timer for 5 minutes.", "Set a timer for 5 minutes for the pasta.", "Set a timer for 5 minutes and 10 minutes.")
            .forEach { assertEquals(null, setBy("$it Actually no. Make it 10 minutes."), it) }
        listOf("Set an alarm for 7am.", "Create an alarm for 7:15 am.", "Wake me up at 7am.", "Can you set an alarm for 7am, please?")
            .forEach { assertEquals("set_alarm", setBy("$it Actually no. Make it 8am.")?.first, it) }
        listOf("Set a timer for 5 minutes.", "Set a 5 minute timer.", "Hey Jandal, set a timer for 1 hour and 5 minutes.")
            .forEach { assertEquals("set_timer" to "600", setBy("$it Actually no. Make it 10 minutes.")?.let { (name, slots) -> name to slots["duration_seconds"] }, it) }
    }

    @Test
    fun `a timer of nothing is not set`() = listOf("Make it 0 minutes.", "0 seconds.", "Make it 00 minutes.").forEach {
        assertEquals(null, setBy("Set a timer for 5 minutes. Actually no. $it"), it)
    }

    /** The alarm or timer the turn sets, with its slots. */
    private fun setBy(input: String): Pair<String, Map<String, String>>? = when (val result = router.route(input)) {
        is RouteResult.Clauses -> result.clauses.map { it.result }
        else -> listOf(result)
    }.filterIsInstance<RouteResult.RegexMatch>().singleOrNull()?.intent?.let { it.intentName to it.params }
}
