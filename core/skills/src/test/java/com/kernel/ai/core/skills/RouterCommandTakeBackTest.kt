package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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
            "Never mind.", "Nevermind.", "Cancel that.", "Cancel it.", "Scrap that.", "Forget it.", "Wait, no.", "Actually no.",
            "No, wait, don't.", "No, stop.", "On second thoughts, no.", "No, don't. Never mind.", "Never mind. Thanks.", "Wait. Don't.",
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
        "Delete all my alarms. No, don't. Call Mum." to "I won't delete all your alarms. / Call Mum.",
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
        // Too little to be sure (open choice in the PR).
        "Delete all my alarms. No." to "cancel_alarm",
        "Delete all my alarms. Stop." to "cancel_alarm",
    )

    @Test
    fun `a text is taken back only by words that cannot be part of it`() = assertOutcomes(
        "Text Sarah I'm late. No, don't send it." to nothing,
        "Text Sarah I'm late. Actually, don't send that text." to nothing,
    )

    @Test
    fun `speech without punctuation - a delete, a cancel or a call that ends in a take-back`() {
        val commands = listOf("delete all my alarms", "cancel the pasta timer", "remove eggs from my shopping list", "call mum", "ring dad")
        val ends = listOf("no don't", "actually don't", "no wait don't", "never mind", "nevermind", "cancel that", "scrap that", "wait no", "actually no")
        val wrong = commands.flatMap { command -> ends.map { "$command $it" } }.filter { outcome(it) != nothing }
        assertEquals(emptyList<String>(), wrong)
        // A name or a text may hold the words, other commands are not covered, and one word is too little.
        listOf(
            "cancel the alarm called never mind", "cancel the timer called no don't", "call the no don't hotline", "call nevermind records",
            "text sarah no don't", "remind me to tell sam no don't", "play never mind", "call the bar called never mind",
            "delete the alarm labelled wait no", "call mum don't call dad", "set a timer for 5 minutes no don't", "call mum don't", "call mum now",
        ).forEach { assertEquals(false, outcome(it) == nothing, it) }
    }
}
