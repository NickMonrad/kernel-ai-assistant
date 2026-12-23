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
        val wrong = commands.flatMap { command -> takeBacks.map { "$command $it" } }.filter { outcome(it) != nothing }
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
            "Call Mum.", "Call an ambulance.", "Forget my dog's name.", "Remove Mum's birthday.", "Remind me to buy bread.",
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
        "Cancel my alarm. Stop." to nothing,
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
            "I won't set a timer for 5 minutes. I haven't done the rest yet: set a timer for 10 minutes. Ask me again.",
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
}
