package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentKind

/**
 * #2703 (owner, 25 Dec 2026): Jandal can't run a command later. "After lunch set a timer for 10 minutes" starts nothing: it asks "I
 * can't start a timer later. Do you want me to start it now?", and a yes runs the command as if it had been said without the condition.
 *
 * The condition is a fixed event of the day (a meal, work, school, bed, dark) at the start of the message, or "after" one at its end.
 * A condition with its own subject ("after I get home") stays frame 11 of ADR 0023. Only commands that act on the spot are held: a
 * reminder, an alarm, an event, a list, a note or a question does what it did. A call for help is never held.
 */
internal class LaterAction(private val contracts: IntentContractRegistry, private val route: (String) -> RouteResult) {

    /** [now] is the route of [input] without this step. The result is the question, or [now] when nothing is held. */
    fun apply(input: String, now: RouteResult): RouteResult {
        if (input.length > RouterClauses.PASTE_CHARS || EVENT_RE.find(input) == null) return now
        if (now is RouteResult.FallThrough && (now.frame != null || now.handOff != null) || isCall(now)) return now
        val text = RouterLeads.strip(input).text.trim()
        val action = actionAfter(text) ?: actionBefore(text, now) ?: return now
        val held = route(action)
        val intents = intentsOf(held)
        if (isCall(held) || intents.isEmpty() || !intents.all(::actsOnTheSpot)) return now
        // These take any words, so where the whole message went to the model they show no command ("after work open plan office tips").
        if (now is RouteResult.FallThrough && intents.any { it.intentName in TAKES_ANY_WORDS }) return now
        return RouteResult.FallThrough(
            input = input.trim(),
            frame = QuickIntentRouter.FallThroughFrame.Conditional,
            later = RouteResult.Later(action, question(intents), intents.singleOrNull()),
        )
    }

    /** "After lunch, <command>": the command, or null. */
    private fun actionAfter(text: String): String? {
        val rest = text.substring((HEAD_RE.find(text) ?: return null).range.last + 1)
        return RouterLeads.strip(RouterFrames.needToPayload(rest) ?: rest).text.takeIf(RouterClauses::hasHead)
    }

    /**
     * "<command> after lunch": the command, or null. The end of a message can also be dictated words or name which alarm is meant, so
     * it counts only when [now] is the same command without it, or takes it into the name of a person or a device.
     */
    private fun actionBefore(text: String, now: RouteResult): String? {
        val whole = (now as? RouteResult.RegexMatch)?.intent ?: return null
        if (whole.intentName.startsWith("cancel_")) return null
        val said = RouterLeads.stripTrailingSignOffs(text).trimEnd(' ', '.', '!', '?')
        val tail = TAIL_RE.find(said) ?: return null
        val action = said.substring(0, tail.range.first).trimEnd(' ', ',')
        val alone = (route(action) as? RouteResult.RegexMatch)?.intent ?: return null
        val isSame = alone.intentName == whole.intentName && alone.params.keys == whole.params.keys && alone.params.all { (key, value) ->
            val inWhole = whole.params.getValue(key)
            inWhole == value || (key in NAME_SLOTS && inWhole.equals(value + tail.value, ignoreCase = true))
        }
        return action.takeIf { isSame }
    }

    private fun intentsOf(result: RouteResult): List<MatchedIntent> = when (result) {
        is RouteResult.RegexMatch -> listOf(result.intent)
        is RouteResult.NeedsSlot -> listOf(result.intent)
        is RouteResult.Clauses -> if (result.handOff != null || result.skipped.isNotEmpty()) emptyList() else result.clauses.map { intentsOf(it.result).singleOrNull() ?: return emptyList() }
        else -> emptyList()
    }

    /** "Call it a day" and "call it eggs" call nobody. */
    private fun actsOnTheSpot(intent: MatchedIntent): Boolean = intent.params["contact"]?.startsWith("it ", ignoreCase = true) != true &&
        contracts.mutates(intent.intentName) && contracts.kindOf(intent.intentName) in KINDS && intent.intentName !in HAS_OWN_TIME

    private fun isCall(result: RouteResult): Boolean = when (result) {
        is RouteResult.Clauses -> result.emergencyCall != null
        else -> intentsOf(result).any(QuickIntentRouter::isEmergencyCall)
    }

    private fun question(intents: List<MatchedIntent>): String {
        val intent = intents.singleOrNull()
        val (later, now) = when (intent?.intentName) {
            "set_timer" -> "start a timer" to "start it"
            "start_stopwatch" -> "start the stopwatch" to "start it"
            "toggle_flashlight_on" -> "turn on the torch" to "turn it on"
            "make_call" -> (intent.params["contact"]?.let { "call $it" } ?: "make a call") to "call"
            else -> "do that" to "do it"
        }
        return "I can't $later later. Do you want me to $now now?"
    }

    private companion object {
        val KINDS = setOf(IntentKind.CLOCK, IntentKind.DEVICE, IntentKind.PEOPLE)

        /** They carry the time they are for. */
        val HAS_OWN_TIME = setOf("set_alarm", "add_reminder", "create_calendar_event")
        val TAKES_ANY_WORDS = setOf("open_app", "play_media")
        val NAME_SLOTS = setOf("contact", "device")

        /** What a day has once, said without an article. */
        const val EVENT = "(?:(?:morning |afternoon )?tea|teatime|breakfast|brekk(?:ie|y)|lunch(?:time)?|dinner(?:time)?|supper|smoko|work|school|bed(?:time)?|" +
            "dark|sunrise|sunset|midday|noon|midnight)"
        const val DAY = "(?:today|tonight|tomorrow|(?:on )?(?:mon|tues|wednes|thurs|fri|satur|sun)day)"
        const val OVER = "is (?:over|done|finished|ready)"
        const val WHEN = "(?:(?:right |just |straight )?(?:after|before) $EVENT(?: $OVER)?|(?:when|once|as soon as) $EVENT $OVER)"
        val EVENT_RE = Regex("\\b$EVENT\\b", RegexOption.IGNORE_CASE)
        val HEAD_RE = Regex("^(?:$DAY,? )?$WHEN(?: $DAY)?(?:, ?| )(?:then,? )?", RegexOption.IGNORE_CASE)

        /** Not "before": "a timer for 20 minutes before dinner" can be wanted now. */
        val TAIL_RE = Regex("(?: $DAY)?(?: for)? (?:right |just |straight )?after $EVENT(?: $OVER)?(?: $DAY)?$", RegexOption.IGNORE_CASE)
    }
}
