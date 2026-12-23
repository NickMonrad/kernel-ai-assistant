package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult

/**
 * #3007: "Delete all my alarms. No, don't." runs nothing and says so. [routeTurn] is the route without this step.
 *
 * The take-back words are [RememberTurn]'s. A take-back stops the command directly before it:
 * - "Set a timer. Delete my alarms. No, don't." is about the last command. The one before it still runs, but only where the
 *   route ran it already.
 * - "Never mind." and "Cancel that." may be about every command before them, so none of them runs.
 * - What else was said goes to the model, which may answer but not act.
 *
 * The words after a text, an email, a note or a memory may belong to it, so those keep their route.
 */
internal class CommandTakeBack(private val routeTurn: (String) -> RouteResult) {

    fun apply(input: String, routed: RouteResult): RouteResult {
        if (input.length > RouterClauses.PASTE_CHARS) return routed
        val said = RememberTurn.sentences(input).map { it.text }.filterIndexed { i, it -> i == 0 || !RememberTurn.isThanks(it) }
        if (said.size < 2) return if (endsInTakeBack(input, routed)) nothingDone(input) else routed
        for (at in 1..said.lastIndex) {
            // A lead word ("Wait.") says nothing, so the command before it is still the one directly before.
            val previous = (at - 1 downTo 0).firstOrNull { !RememberTurn.isLeadWord(said[it]) } ?: continue
            val back = takeBackOf(said[previous], said[at]) ?: continue
            return withoutCommand(input, routed, said, previous, at, back)
        }
        return routed
    }

    /** The take-back in [sentence] when it can only be about [command], or null. */
    private fun takeBackOf(command: String, sentence: String): RememberTurn.CommandBack? {
        val negated = RouterClauses.negatedRest(sentence)
        val words = RememberTurn.commandTakeBack(sentence)
        val aboutSending = RememberTurn.isSendTakeBack(sentence)
        if (negated == null && words == null && !aboutSending) return null
        if (RouterClauses.hasNegation(command)) return null
        val route = routeTurn(command)
        if (ownsWhatFollows(route)) {
            return RememberTurn.CommandBack(rest = "", lastOnly = true).takeIf { aboutSending && actsOf(route).last().first in SENDS }
        }
        if (!isCommand(command, route)) return null
        if (words != null) return words
        // "Don't delete them.", "No, don't call her.", "Don't cancel my alarm.": the same command, negated.
        val sameCommand = RememberTurn.isNegated(sentence, verbOf(command)) ||
            (negated != null && actsOf(route).let { it.isNotEmpty() && it == actsOf(routeTurn(negated)) })
        return RememberTurn.CommandBack(rest = "", lastOnly = true).takeIf { sameCommand }
    }

    private fun withoutCommand(
        input: String,
        routed: RouteResult,
        said: List<String>,
        commandAt: Int,
        backAt: Int,
        back: RememberTurn.CommandBack,
    ): RouteResult {
        val command = said[commandAt]
        val before = said.take(commandAt).filterNot { RememberTurn.isLeadWord(it) }
        val beforeRoutes = before.map(routeTurn)
        if (beforeRoutes.any(::ownsWhatFollows)) return routed
        val after = said.drop(backAt + 1)
        val moreBacks = after.takeWhile { isOnlyTakeBack(it) || RememberTurn.isLeadWord(it) }
        val tail = (listOf(back.rest).filter { it.isNotBlank() } + after.drop(moreBacks.size)).joinToString(" ")
        val ran = actsOf(routed)
        val taken = actsOf(routeTurn(command))

        // "Check on my dad, he has fallen." only looks like a command: what the router can't act on goes to the model.
        if (tail.isEmpty() && beforeRoutes.none { it is RouteResult.FallThrough || (it as? RouteResult.Clauses)?.handOff != null }) {
            // Only a command the route ran already is kept: this step never runs more than the route did.
            val kept = before.indices.map { RouteResult.Clauses.Clause(before[it], beforeRoutes[it]) }
            val keeps = kept.isNotEmpty() && back.lastOnly && moreBacks.none(::isOnlyTakeBack) &&
                kept.all { it.result is RouteResult.RegexMatch || it.result is RouteResult.NeedsSlot } &&
                ran.containsAll(kept.flatMap { actsOf(it.result) })
            return if (keeps) RouteResult.Clauses(input.trim(), kept, handOff = null, skipped = listOf(wont(command))) else nothingDone(input)
        }
        // The route did not run the command: it stands. Only the kind of command counts, because the route may put the words
        // after it in its slots ("Call Mum. No, don't. I've fallen." called "Mum. No, don't. I've fallen").
        if (ran.none { act -> taken.any { it.first == act.first } }) return routed
        if (before.isEmpty()) {
            val next = apply(tail, routeTurn(tail))
            val acts = actsOf(next)
            if (acts.isNotEmpty() && acts == taken) return next
            if (acts.isNotEmpty() && ran.containsAll(acts) && next !is RouteResult.Clauses) {
                return RouteResult.Clauses(input.trim(), listOf(RouteResult.Clauses.Clause(tail, next)), handOff = null, skipped = listOf(wont(command)))
            }
        }
        val rest = (before + tail).filter { it.isNotBlank() }.joinToString(" ")
        return RouteResult.Clauses(
            input = input.trim(),
            clauses = emptyList(),
            handOff = RouteResult.FallThrough(rest, frame = FallThroughFrame.UnsafeClauses, handOff = rest),
            skipped = listOf(wont(command)),
        )
    }

    private fun isOnlyTakeBack(sentence: String): Boolean = RememberTurn.commandTakeBack(sentence)?.rest == ""

    /**
     * "delete all my alarms no don't": speech without punctuation. Only a delete, a cancel or a call, and only when the last
     * words are a take-back on their own. "cancel the alarm called never mind" keeps its route.
     */
    private fun endsInTakeBack(input: String, routed: RouteResult): Boolean {
        if (routed !is RouteResult.RegexMatch && (routed as? RouteResult.FallThrough)?.frame != null) return false
        val words = input.trim().split(WHITESPACE_RE)
        for (count in minOf(MAX_TAKE_BACK_WORDS, words.size - 2) downTo 1) {
            val end = words.takeLast(count).joinToString(" ")
            // One word is too little: "call Mum don't" may be cut off. "nevermind" is the one that says it.
            if (count == 1 && !end.startsWith("never", ignoreCase = true)) continue
            if (!isOnlyTakeBack(end)) continue
            val command = words.dropLast(count).joinToString(" ").trimEnd(',', ';')
            if (NAMES_SOMETHING_RE.containsMatchIn(command)) return false
            val intent = (routeTurn(command) as? RouteResult.RegexMatch)?.intent?.intentName
            if (intent in DELETES_AND_CALLS) return true
        }
        return false
    }

    /** True for a request to act or to look something up. A statement and a question for the model are not one. */
    private fun isCommand(sentence: String, route: RouteResult): Boolean = when (route) {
        is RouteResult.FallThrough -> route.frame == null && RouterClauses.hasHead(sentence) && verbOf(sentence) !in NOT_COMMANDS
        else -> true
    }

    private fun ownsWhatFollows(route: RouteResult): Boolean = actsOf(route).lastOrNull()?.first in OWNS_WHAT_FOLLOWS

    /** What [route] runs or asks for in place, as intent and slots. The closing stop of a slot is not part of it. */
    private fun actsOf(route: RouteResult): List<Pair<String, Map<String, String>>> = when (route) {
        is RouteResult.RegexMatch -> listOf(route.intent)
        is RouteResult.NeedsSlot -> listOf(route.intent)
        is RouteResult.ClassifierMatch -> listOf(route.intent)
        is RouteResult.FallThrough -> emptyList()
        is RouteResult.Clauses -> return route.clauses.flatMap { actsOf(it.result) }
    }.map { intent -> intent.intentName to intent.params.mapValues { it.value.trimEnd('.', '!', '?', ' ') } }

    private fun plain(command: String): String = RouterLeads.strip(command).text.trim().replaceFirst(POLITE_RE, "")

    private fun verbOf(command: String): String = plain(command).substringBefore(' ').trimEnd('.', '!', '?', ',').lowercase()

    /** The dropped part, in the form [QuickIntentRouter.wontLine] turns into "I won't delete all your alarms." */
    private fun wont(command: String): String = "don't ${plain(command).replaceFirstChar(Char::lowercase)}"

    private fun nothingDone(input: String) = RouteResult.Clauses(
        input = input.trim(),
        clauses = emptyList(),
        handOff = null,
        skipped = listOf(QuickIntentRouter.NOTHING_DONE_REPLY),
    )

    private companion object {
        const val MAX_TAKE_BACK_WORDS = 6
        val WHITESPACE_RE = Regex("\\s+")
        val POLITE_RE = Regex("^(?:(?:please|can\\s+you|could\\s+you|would\\s+you|will\\s+you)\\s+)+", RegexOption.IGNORE_CASE)
        val SENDS = setOf("send_sms", "send_email")
        val OWNS_WHAT_FOLLOWS = SENDS + setOf("create_note", "save_memory")
        val DELETES_AND_CALLS = setOf(
            "cancel_alarm", "cancel_timer", "cancel_timer_named", "remove_from_list", "remove_important_date", "make_call",
        )

        /** Heads that hold a text, or start something other than a command. */
        val NOT_COMMANDS = setOf(
            "text", "message", "email", "send", "note", "write", "save", "remember", "forget", "tell", "if", "never", "don't", "dont", "do",
        )

        /** The words after these may be a name or a text: "the alarm called never mind", "the reminder to say no don't". */
        val NAMES_SOMETHING_RE = Regex(
            "\\b(?:to|say|says|saying|tell|ask|called|named|labelled|labeled|titled)\\b|\\b(?:the|a|an|my|and|or|for|about)$",
            RegexOption.IGNORE_CASE,
        )
    }
}
