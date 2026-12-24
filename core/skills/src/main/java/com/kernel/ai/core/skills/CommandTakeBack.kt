package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.RememberTurn.BackKind

/**
 * #3007: "Delete all my alarms. No, don't." runs nothing and says so. [routeTurn] is the route without this step.
 *
 * A take-back stops the command it is about, and only when it can't be anything else:
 * - "No, don't." is about the command directly before it. Other commands of the turn still run where the route ran them.
 * - "Never mind." and "Cancel that." may be about every command before them, so none of them runs.
 * - "Don't delete them." or "Don't delete my alarms." is about the command it names: the same verb, the same direction and the
 *   same thing. "Turn on the torch. Don't turn it off." and "Cancel my Monday alarm. Don't cancel my Tuesday alarm." are not.
 * - A new command after it runs when the route ran it, or left the turn to a model that could act. Otherwise it is named in the
 *   reply and not run. The model is not asked, because it may claim it did it.
 * - A call for help after it always opens the dialler, unless a clear take-back follows that too. See [helpIn].
 * - "Set an alarm for 7am. Actually no. Make it 8am." sets the new alarm. See [corrected].
 * - Anything else said goes to the model, which may answer but not act.
 *
 * "It" is about the last command it fits, and a call for help stops only after words that can't be for someone in the room.
 *
 * The words after a text, an email, a note or a memory may belong to it, so those keep their route.
 */
internal class CommandTakeBack(private val routeTurn: (String) -> RouteResult) {

    /** What a take-back is about. [units]: the sentences before it, [target] the one taken back. */
    private data class Found(val units: List<String>, val target: Int, val back: RememberTurn.CommandBack)

    fun apply(input: String, routed: RouteResult): RouteResult {
        val long = input.length > RouterClauses.PASTE_CHARS
        if (long && (input.length > RememberTurn.MAX_CHARS || !canAct(routed))) return routed
        val said = RememberTurn.sentences(input).map { it.text }
            .filterIndexed { i, text -> i == 0 || !RememberTurn.isThanks(text) }
            .filterNot { NAME_ONLY_RE.containsMatchIn(it) }
            .flatMap(::splitAtComma)
        if (said.size < 2) return if (said.size == 1 && endsInTakeBack(said.single(), routed)) nothingDone(input) else routed
        for (at in 1..said.lastIndex) {
            val found = find(said, at) ?: continue
            // A long text is not taken apart, but the model may not act on it.
            if (long) return readOnly(input)
            return withoutCommand(input, routed, found, said.drop(at + 1))
        }
        return routed
    }

    private fun find(said: List<String>, at: Int): Found? {
        val before = said.take(at)
        val negated = RememberTurn.negatedCommand(said[at])
        if (negated != null) {
            // The parts of a joined request count too: "Delete my alarms and call Mum. No, don't call her."
            val parts = before.flatMap { sentence ->
                (routeTurn(sentence) as? RouteResult.Clauses)?.takeIf { it.clauses.size > 1 && it.handOff == null && it.skipped.isEmpty() }
                    ?.clauses?.map { it.text } ?: listOf(sentence)
            }
            val one = PRONOUN_RE.find(negated.rest)?.groupValues?.get(1) in ONE
            for (units in if (one) listOf(parts) else listOf(before, parts)) {
                val target = units.indices.reversed().firstOrNull { takesBackNamed(units[it], negated) } ?: continue
                // "Turn off the torch. Turn on the wifi. Don't turn it off." is about the wifi.
                if (one && units.drop(target + 1).any { fitsBetter(it, negated.verb) }) continue
                return Found(units, target, RememberTurn.CommandBack(rest = "", lastOnly = true))
            }
        }
        // A word such as "Wait." or "Stop!" says nothing, so the command before it is still the one directly before.
        val target = before.indices.reversed().firstOrNull { !isFiller(before[it]) } ?: return null
        if (before.any(::callsForHelp) && !RememberTurn.isClearTakeBack(said[at])) return null
        val back = takeBackOf(before[target], said[at], isLast = said.drop(at + 1).all { isFiller(it) || isOnlyTakeBack(it) }) ?: return null
        return Found(before, target, back)
    }

    /** "it" in "Don't [verb] it" may be what [later] is about or starts, so it is not about a command before [later]. */
    private fun fitsBetter(later: String, verb: String): Boolean {
        val laterVerb = verbOf(later)
        return laterVerb == verb || (VERB_GROUPS + listOf(TURNS)).any { verb in it && laterVerb in it } ||
            ((verb in DELETE_VERBS || verb == "stop") && laterVerb in STARTS)
    }

    /** "Call 111", "Send help", "Give the police a call": the route decides, with the rules of [EmergencyCall] (#3031, #3064). */
    private fun callsForHelp(command: String): Boolean = helpCall(command.trim().replace(OH_END_RE, "")) != null

    /** Without this no route is tried. "Emergency!" and "Emergency and turn on the torch" have no word for a call. */
    private fun mayAskForHelp(sentence: String): Boolean =
        EmergencyCall.mayCall(sentence) || EmergencyCall.wholeRequest(sentence) != null || EmergencyCall.requestInPart(sentence) != null

    /** The emergency call [sentence] asks for, on its own route. */
    private fun helpCall(sentence: String): RouteResult.RegexMatch? {
        if (!mayAskForHelp(sentence)) return null
        val route = routeTurn(sentence)
        return (route as? RouteResult.Clauses)?.emergencyCall ?: (route as? RouteResult.RegexMatch)?.takeIf(::isHelp)
    }

    private fun isHelp(route: RouteResult): Boolean =
        actsOf(route).any { (intent, slots) -> intent == "make_call" && slots["contact"]?.let(EmergencyCall::target) != null }

    /**
     * The call for help in one of the sentences [said] after a take-back ("Call Mum. No, don't. Send help."). Not when the
     * sentences before it hold it as text ("Translate this. Call 111."), and not when a clear take-back is about it.
     */
    fun helpIn(said: List<String>): RouteResult.Clauses.Clause? {
        for ((i, sentence) in said.withIndex()) {
            val call = helpCall(sentence) ?: continue
            if (i > 0 && EmergencyCall.commandIn(said.take(i).joinToString(" ") + " Call 111.", lost = true) == null) continue
            if (!isTakenBack(said.drop(i))) return RouteResult.Clauses.Clause(sentence, call)
        }
        return null
    }

    /** True when a take-back later in [said] is about its first sentence. */
    private fun isTakenBack(said: List<String>): Boolean = (1..said.lastIndex).any { at ->
        find(said, at)?.let { it.units[it.target] == said.first() || !it.back.lastOnly } == true
    }

    /** [routed] with the call for help that came after a taken-back memory or in "Don't keep it, call 111." */
    fun withHelp(input: String, routed: RouteResult): RouteResult {
        if (routed !is RouteResult.Clauses || routed.emergencyCall != null || input.length > RouterClauses.PASTE_CHARS) return routed
        if (routed.takenBack == null && routed.clauses.none { actsOf(it.result).any { act -> act.first == "save_memory" } }) return routed
        val said = RememberTurn.sentences(input).drop(1).map { it.text }
        val asked = if (routed.takenBack != null) {
            val at = said.indexOfFirst { RememberTurn.takeBack(it) != null }
            if (at < 0) said else said.take(at) + listOfNotNull(RememberTurn.takeBack(said[at])?.takeIf { it.isNotBlank() }) + said.drop(at + 1)
        } else {
            // "Remember what to do in a fire. Call 111." is a fact. "Don't keep it, call 111." is not.
            said.mapNotNull { sentence -> RememberTurn.aboutKeeping(sentence)?.takeIf { it.isNotBlank() } }
        }
        val help = helpIn(asked) ?: return routed
        val before = routed.clauses.filter { it.text != help.text }.filter { (it.result as? RouteResult.RegexMatch)?.intent?.intentName !in AppLaunchIntents.LEAVES_APP }
        val clauses = before.take(RouteResult.Clauses.MAX_CLAUSES - 1) + help
        return routed.copy(clauses = clauses, handOff = null)
    }

    /**
     * The new alarm or timer after one that was taken back: "Set an alarm for 7am. Actually no. Make it 8am." Only a plain one, and
     * only when [said] is the whole command or a full time and nothing else. A time alone needs a [command] with nothing but its
     * time: the slots don't show the days, the second time or the name in "Set an alarm for 7am on weekdays."
     */
    private fun corrected(command: String, taken: List<Pair<String, Map<String, String>>>, said: String): RouteResult? {
        val (intent, slots) = taken.singleOrNull() ?: return null
        val plainSlots = PLAIN_SLOTS[intent] ?: return null
        if (!plainSlots.containsAll(slots.keys)) return null
        val value = NEW_VALUE_RE.matchEntire(said.replace(POLITE_END_RE, "").trim())?.groupValues?.get(1)
        if (value != null && !PLAIN_SET_RE.matches(plain(command).replace(POLITE_END_RE, ""))) return null
        val again = if (value != null) "Set ${if (intent == "set_alarm") "an alarm" else "a timer"} for $value" else said.takeIf(::isAsked) ?: return null
        val route = routeTurn(again) as? RouteResult.RegexMatch ?: return null
        return route.takeIf { it.intent.intentName == intent && plainSlots.containsAll(it.intent.params.keys) }
    }

    private fun isFiller(sentence: String): Boolean =
        RememberTurn.isLeadWord(sentence) || RememberTurn.commandTakeBack(sentence)?.kind.let { it == BackKind.BARE_NO || it == BackKind.BARE_STOP }

    /** The take-back in [sentence], which names no command, when it can only be about [command]. */
    private fun takeBackOf(command: String, sentence: String, isLast: Boolean): RememberTurn.CommandBack? {
        val words = RememberTurn.commandTakeBack(sentence)
        val sending = RememberTurn.sendTakeBack(sentence)
        if (words == null && sending == null) return null
        if (RouterClauses.hasNegation(command)) return null
        val route = routeTurn(command)
        if (ownsWhatFollows(route)) {
            val intent = actsOf(route).last().first
            val sameKind = (intent == "send_sms" && sending in setOf("", "text", "message")) ||
                (intent == "send_email" && sending in setOf("", "email", "message"))
            return RememberTurn.CommandBack(rest = "", lastOnly = true).takeIf { sameKind }
        }
        if (words == null || !isCommand(command, route)) return null
        val verb = verbOf(command)
        val counts = when (words.kind) {
            // "Remind me at 5pm to tell Sam no. Don't.": a bare "don't" may belong to what is to be said.
            BackKind.PLAIN -> !(RememberTurn.isBareDont(sentence) && TELLS_RE.containsMatchIn(command))
            // "Check my timer. Cancel it." and "Stop the timer. Cancel it." are about the timer.
            BackKind.CANCEL -> verb in MAKES && particleOf(command) != "off"
            BackKind.FORGET -> verb != "forget" && actsOf(route).none { it.first == "forget_memory" }
            BackKind.STOP -> !stopsSomething(command) && !endsOneTimer(command)
            // One word is little, so it counts only where the harm is done. "Call 111. No. He's not breathing." still calls.
            BackKind.BARE_NO, BackKind.BARE_STOP -> (verb in DELETE_VERBS || (verb in CALL_VERBS && isLast)) &&
                !(words.kind == BackKind.BARE_STOP && endsOneTimer(command))
        }
        return words.takeIf { counts }
    }

    /** "Don't delete them.", "Don't turn it on.", "Don't delete my alarms." after [command]. */
    private fun takesBackNamed(command: String, negated: RememberTurn.Negated): Boolean {
        if (RouterClauses.hasNegation(command)) return false
        val verb = verbOf(command)
        val sameVerb = verb == negated.verb || VERB_GROUPS.any { verb in it && negated.verb in it }
        if (!sameVerb || ownsWhatFollows(routeTurn(command))) return false
        val pronoun = PRONOUN_RE.find(negated.rest)
        if (pronoun != null) {
            val (word, particle) = pronoun.destructured
            // "Call 111. Don't call him!" is about someone else.
            if (word in setOf("him", "her") && callsForHelp(command)) return false
            // "Cancel my 7am alarm. Don't cancel them." is about other alarms. "Call Alex. Don't call them." is about Alex.
            if (word in MANY && verb !in CALL_VERBS && !MANY_RE.containsMatchIn(command.lowercase())) return false
            return particle.isEmpty() || particle == particleOf(command)
        }
        val words = plain(command).lowercase()
        val hasAll = ALL_RE.containsMatchIn(words)
        // "Cancel my alarm. Don't cancel all my alarms." only narrows it.
        return objectOf(words) == objectOf("${negated.verb} ${negated.rest}") && (hasAll || !ALL_RE.containsMatchIn(negated.rest))
    }

    /**
     * The words that say what a command is about, in their order: "from Taupo to Napier" is not "from Napier to Taupo". Only a
     * particle may stand anywhere: "turn the torch on" and "turn on the torch" are the same.
     */
    private fun objectOf(command: String): Pair<List<String>, Set<String>> {
        val (particles, words) = command.replace('\u2019', '\'').split(NOT_WORD_RE).filter { it.isNotEmpty() }.drop(1)
            .filterNot { it in SMALL_WORDS }.partition { it in PARTICLES }
        return words to particles.toSet()
    }

    private fun withoutCommand(input: String, routed: RouteResult, found: Found, after: List<String>): RouteResult {
        val (units, target, back) = found
        val command = units[target]
        val others = units.filterIndexed { i, text -> i != target && !isFiller(text) }
        val otherRoutes = others.map(routeTurn)
        // No model that can act is given the turn: it could do what was taken back.
        val modelCouldAct = canAct(routed)
        val moreBacks = after.takeWhile { isOnlyTakeBack(it) || isFiller(it) }
        val tail = listOf(back.rest).filter { it.isNotBlank() } + after.drop(moreBacks.size)
        val lastOnly = back.lastOnly && moreBacks.none(::isOnlyTakeBack)
        val ran = actsOf(routed)
        val taken = actsOf(routeTurn(command))

        // The words after a text or an email may belong to it. A memory has its own sentence.
        val helpCounts = otherRoutes.none { ownsWhatFollows(it) && actsOf(it).last().first != "save_memory" }
        if (helpCounts) helpIn(tail)?.let { return withHelp(input, others, command, lastOnly, tail, ran, it) }
        // "Call Mum. No, don't. Call 111. No, don't. I'm fine.": [routed] may still hold a call for help that was taken back.
        val refused = if (helpCounts) tail.filterIndexed { i, text -> helpCall(text) != null && isTakenBack(tail.drop(i)) } else emptyList()
        if (otherRoutes.any(::ownsWhatFollows)) return if (modelCouldAct || refused.isNotEmpty()) readOnly(input) else routed

        // "Check on my dad, he has fallen." only looks like a command: what the router can't act on goes to the model.
        if (tail.isEmpty() && otherRoutes.none { it is RouteResult.FallThrough || (it as? RouteResult.Clauses)?.handOff != null }) {
            // Only a command the route ran already is kept: this step never runs more than the route did.
            val kept = others.indices.map { RouteResult.Clauses.Clause(others[it], otherRoutes[it]) }
            val keeps = kept.size in 1..RouteResult.Clauses.MAX_CLAUSES && lastOnly && kept.all { canRun(it.result) } &&
                ran.containsAll(kept.flatMap { actsOf(it.result) })
            return if (keeps) RouteResult.Clauses(input.trim(), kept, handOff = null, skipped = listOf(wont(command))) else nothingDone(input)
        }
        val rest = tail.joinToString(" ")
        if (others.isEmpty() && refused.isEmpty()) {
            tail.singleOrNull()?.let { corrected(command, taken, it) }?.let {
                if (actsOf(it) == taken) return it
                return RouteResult.Clauses(input.trim(), listOf(RouteResult.Clauses.Clause(rest, it)), handOff = null, skipped = listOf(wont(command)))
            }
            val next = apply(rest, routeTurn(rest))
            // Everything after it was taken back too.
            if ((next as? RouteResult.Clauses)?.skipped == listOf(QuickIntentRouter.NOTHING_DONE_REPLY)) return nothingDone(input)
            val acts = actsOf(next)
            if (acts.isNotEmpty() && canRun(next) && (ran.containsAll(acts) || (modelCouldAct && isAskedWhole(tail, next)))) {
                // "Set a timer for 5 minutes. No, don't. Set a timer for 5 minutes."
                if (acts == taken) return next
                return RouteResult.Clauses(input.trim(), listOf(RouteResult.Clauses.Clause(rest, next)), handOff = null, skipped = listOf(wont(command)))
            }
        }
        val said = others + if (refused.isEmpty()) tail else tail.filterNot { it in refused || isOnlyTakeBack(it) }
        if (said.isEmpty()) return nothingDone(input)
        val commands = said.filter { isNewCommand(it) || (modelCouldAct && it in tail && isAsked(it)) }
        val words = said - commands.toSet()
        // The route did not run the command: it stands. Only the kind of command counts, because the route may put the words
        // after it in its slots ("Call Mum. No, don't. I've fallen." called "Mum. No, don't. I've fallen"). A read-only model
        // turn is not given a new command: it could claim that it ran.
        if (refused.isEmpty() && !modelCouldAct && ran.none { act -> taken.any { it.first == act.first } } &&
            !((routed as? RouteResult.FallThrough)?.frame != null && commands.isNotEmpty())
        ) {
            return routed
        }
        val alsoTaken = if (lastOnly) emptyList() else commands.filter { it in others }
        val kept = (commands - alsoTaken.toSet()).map { RouteResult.Clauses.Clause(it, routeTurn(it)) }
            .filter { canRun(it.result) && (ran.containsAll(actsOf(it.result)) || (modelCouldAct && it.text in tail && !ownsWhatFollows(it.result))) }.take(RouteResult.Clauses.MAX_CLAUSES)
        val notDone = commands - alsoTaken.toSet() - kept.map { it.text }.toSet()
        val answer = words.joinToString(" ")
        return RouteResult.Clauses(
            input = input.trim(),
            clauses = kept,
            handOff = answer.takeIf { it.isNotBlank() }?.let { RouteResult.FallThrough(it, frame = FallThroughFrame.UnsafeClauses, handOff = it) },
            skipped = ((alsoTaken + command).map(::wont) + refused.map(::wontCall)).distinct() +
                listOfNotNull(notDone.takeIf { it.isNotEmpty() }?.let { QuickIntentRouter.notDoneLine(it.map(::said)) }),
        )
    }

    /** [help] comes after [command] was taken back. What the route ran and stays in the app still runs before it. */
    private fun withHelp(
        input: String,
        others: List<String>,
        command: String,
        lastOnly: Boolean,
        tail: List<String>,
        ran: List<Pair<String, Map<String, String>>>,
        help: RouteResult.Clauses.Clause,
    ): RouteResult {
        val alsoTaken = if (lastOnly) emptyList() else others.filter(::isNewCommand)
        // After one more take-back it is not clear what still counts, so only the call is made.
        val after = tail.filter { it != help.text }.takeIf { it.none(::isOnlyTakeBack) }.orEmpty()
        val commands = (others - alsoTaken.toSet() + after).filter(::isNewCommand)
        val kept = commands.map { RouteResult.Clauses.Clause(it, routeTurn(it)) }.filter {
            val intent = (it.result as? RouteResult.RegexMatch)?.intent?.intentName
            intent != null && intent !in AppLaunchIntents.LEAVES_APP && ran.containsAll(actsOf(it.result))
        }.take(RouteResult.Clauses.MAX_CLAUSES - 1)
        val notDone = commands - kept.map { it.text }.toSet()
        // "I won't call 111." would be untrue beside the call.
        val lines = (alsoTaken + command).filter { helpCall(it) == null }.map(::wont) +
            listOfNotNull(notDone.takeIf { it.isNotEmpty() }?.let { QuickIntentRouter.notDoneLine(it.map(::said)) })
        if (kept.isEmpty() && lines.isEmpty()) return help.result
        return RouteResult.Clauses(input.trim(), kept + help, handOff = null, skipped = lines)
    }

    /**
     * True when [sentence] is plainly a command to act. "What's the time?" is not, and neither is anything with a comma: "Call
     * Dad, I've fallen" must reach the model. In doubt it is not, and the model answers.
     */
    private fun isNewCommand(sentence: String): Boolean {
        if (',' in sentence || '?' in sentence) return false
        val acts = actsOf(routeTurn(sentence))
        val verb = verbOf(sentence)
        if (acts.isEmpty() || acts.any { it.first.startsWith("get_") } || verb in LOOKUPS) return false
        // "My baby is choking." routes as a memory on its own.
        if (acts.any { it.first == "save_memory" }) return RouterClauses.isExplicitSave(plain(sentence))
        return verb in CALL_VERBS || RouterClauses.hasHead(plain(sentence))
    }

    /** [isNewCommand], also with a polite end or as a polite question: "Set a timer for 5 minutes, please.", "Can you call Dad?" */
    private fun isAsked(sentence: String): Boolean {
        val command = sentence.replace(POLITE_END_RE, "")
        return isNewCommand(if (POLITE_RE.containsMatchIn(command)) command.trimEnd('?') else command)
    }

    /** All of [tail] is one command: a single sentence, or a text or a note that owns the sentences after it. */
    private fun isAskedWhole(tail: List<String>, route: RouteResult): Boolean =
        isAsked(tail.first()) && (tail.size == 1 || ownsWhatFollows(route))

    private fun isOnlyTakeBack(sentence: String): Boolean =
        RememberTurn.commandTakeBack(sentence)?.let { it.rest.isEmpty() && it.kind != BackKind.BARE_NO && it.kind != BackKind.BARE_STOP } == true

    /** "Turn on the torch, no don't.": a comma or a dash in place of the full stop, at the end of [sentence]. */
    private fun splitAtComma(sentence: String): List<String> {
        if (RememberTurn.endsInOhNo(sentence)) return listOf(sentence)
        for (cut in COMMA_RE.findAll(sentence)) {
            val command = sentence.substring(0, cut.range.first).trim()
            val end = sentence.substring(cut.range.last + 1).trim()
            // "Turn off, actually, never mind." names nothing yet.
            if (wordsOf(command).count { it !in PARTICLES && !RememberTurn.isLeadWord(it) } < 2 || !end.contains(' ') && !end.startsWith("never", ignoreCase = true)) continue
            if (NAMES_SOMETHING_RE.containsMatchIn(command) || verbOf(command) == "remind") return listOf(sentence)
            // "Play Nirvana, Nevermind": a title.
            val negated = RememberTurn.negatedCommand(end)
            val words = RememberTurn.commandTakeBack(end)
            val named = negated != null && takesBackNamed(command, negated)
            if (!named && (words == null || (verbOf(command) == "play" && !words.lastOnly))) continue
            // A text, an email or a note goes on after a comma.
            if (!named && ownsWhatFollows(routeTurn(command))) return listOf(sentence)
            if (!named && callsForHelp(command) && !RememberTurn.isClearTakeBack(end)) continue
            if (named || takeBackOf(command, end, isLast = true)?.rest == "") return listOf(command, end)
        }
        return listOf(sentence)
    }

    /**
     * "delete all my alarms no don't": speech without punctuation. Only a delete, a cancel or a call, and only when the last
     * words are a take-back on their own. "cancel the alarm called never mind" keeps its route.
     */
    private fun endsInTakeBack(input: String, routed: RouteResult): Boolean {
        if (RememberTurn.endsInOhNo(input)) return false
        if (routed !is RouteResult.RegexMatch && (routed as? RouteResult.FallThrough)?.frame != null) return false
        val words = input.trim().split(WHITESPACE_RE)
        for (count in minOf(MAX_TAKE_BACK_WORDS, words.size - 2) downTo 1) {
            val end = words.takeLast(count).joinToString(" ")
            // One word is too little: "call Mum don't" may be cut off. "nevermind" is the one that says it.
            if (count == 1 && !end.startsWith("never", ignoreCase = true)) continue
            val negated = RememberTurn.negatedCommand(end)
            val command = words.dropLast(count).joinToString(" ").trimEnd(',', ';')
            val named = negated != null && takesBackNamed(command, negated)
            if (!isOnlyTakeBack(end) && !named) continue
            // "call 111 oh no don't", "call 111 no no don't do it"
            if (!named && callsForHelp(command) && (!RememberTurn.isClearTakeBack(end) || OH_END_RE.containsMatchIn(command))) return false
            if (NAMES_SOMETHING_RE.containsMatchIn(command) || TO_RE.containsMatchIn(command)) return false
            if ((routeTurn(command) as? RouteResult.RegexMatch)?.intent?.intentName !in DELETES_AND_CALLS) continue
            if (named || takeBackOf(command, end, isLast = true) != null) return true
        }
        return false
    }

    /** True for a request to act or to look something up. A statement and a question for the model are not one. */
    private fun isCommand(sentence: String, route: RouteResult): Boolean = when (route) {
        is RouteResult.FallThrough -> route.frame == null && RouterClauses.hasHead(sentence) && verbOf(sentence) !in NOT_COMMANDS
        else -> true
    }

    private fun stopsSomething(command: String): Boolean = verbOf(command) in STOPS || particleOf(command) == "off"

    /** "Cancel the timer. Stop!": it may be ringing, so "Stop!" means "make it stop". */
    private fun endsOneTimer(command: String): Boolean = verbOf(command) in DELETE_VERBS &&
        plain(command).lowercase().let { ONE_TIMER_RE.containsMatchIn(it) && !ALL_RE.containsMatchIn(it) }

    private fun readOnly(input: String) = RouteResult.FallThrough(input.trim(), frame = FallThroughFrame.UnsafeClauses)

    /** True when [route] gives words to a model that may run or change something. */
    private fun canAct(route: RouteResult): Boolean = when (route) {
        is RouteResult.FallThrough -> route.frame == null
        is RouteResult.Clauses -> route.handOff != null && route.handOff.frame == null
        else -> false
    }

    private fun canRun(route: RouteResult): Boolean = route is RouteResult.RegexMatch || route is RouteResult.NeedsSlot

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

    private fun wordsOf(command: String): List<String> = plain(command).lowercase().split(NOT_WORD_RE).filter { it.isNotEmpty() }

    private fun verbOf(command: String): String = wordsOf(command).firstOrNull().orEmpty()

    /** "off" in "turn off the torch" and in "turn the torch off". */
    private fun particleOf(command: String): String? {
        val words = wordsOf(command)
        return words.getOrNull(1)?.takeIf { it in PARTICLES } ?: words.lastOrNull { it in PARTICLES }
    }

    private fun said(command: String): String = plain(command).replaceFirstChar(Char::lowercase).trimEnd('.', '!', '?', ' ')

    /** The dropped part, in the form [QuickIntentRouter.wontLine] turns into "I won't delete all your alarms." */
    private fun wont(command: String): String =
        if (verbOf(command) in NOT_VERBS || QUESTION_RE.containsMatchIn(plain(command))) "don't that" else "don't ${said(command)}"

    /** "I won't call 111." For "Emergency!" and "Call 111, I've fallen." there is no such short form. */
    private fun wontCall(help: String): String = if (verbOf(help) in CALL_VERBS && ',' !in help) wont(help) else "don't make that call"

    private fun nothingDone(input: String) = RouteResult.Clauses(
        input = input.trim(),
        clauses = emptyList(),
        handOff = null,
        skipped = listOf(QuickIntentRouter.NOTHING_DONE_REPLY),
    )

    private companion object {
        /** The slots of an alarm or a timer with no name and no day. */
        val PLAIN_SLOTS = mapOf("set_alarm" to setOf("hours", "minutes", "time"), "set_timer" to setOf("duration_seconds"))

        const val CLOCK_TIME = "(?:1[0-2]|0?[1-9])(?:[:.][0-5]\\d)?\\s*[ap]\\.?\\s?m"
        const val DURATION = "[1-9]\\d{0,2}\\s+(?:seconds?|minutes?(?:\\s+(?:and\\s+)?\\d{1,2}\\s+seconds?)?|hours?(?:\\s+(?:and\\s+)?\\d{1,2}\\s+(?:seconds?|minutes?))?)"

        /** "Set an alarm for 7am", "Set a 5 minute timer", "Wake me up at 7am": one time and nothing else. */
        val PLAIN_SET_RE = Regex(
            "(?:(?:set|create)\\s+(?:(?:an?|the|my)\\s+)?(?:alarm\\s+(?:for|at|to)\\s+$CLOCK_TIME" +
                "|timer\\s+(?:for|to)\\s+$DURATION|$DURATION\\s+timer)|wake\\s+me\\s+(?:up\\s+)?(?:at|for)\\s+$CLOCK_TIME)[.!?]*",
            RegexOption.IGNORE_CASE,
        )

        /** "Make it 8am.", "Set it for 8:30 pm.", "10 minutes." Not "Make it 10.", which may be either. */
        val NEW_VALUE_RE = Regex(
            "^(?:(?:(?:make|set|change)\\s+(?:it|that)\\s+)?(?:to\\s+|for\\s+)?)" +
                "($CLOCK_TIME|$DURATION)[.!]*$",
            RegexOption.IGNORE_CASE,
        )
        const val MAX_TAKE_BACK_WORDS = 6
        val WHITESPACE_RE = Regex("\\s+")
        val NOT_WORD_RE = Regex("[^\\p{L}\\p{N}':]+")
        val COMMA_RE = Regex(",|\\s[-\u2013\u2014]\\s")
        val NAME_ONLY_RE = Regex("^(?:(?:hey|hi|ok|okay),? )?jandal[.!?,]*$", RegexOption.IGNORE_CASE)
        val POLITE_RE = Regex(
            "^(?:(?:please|can\\s+you|could\\s+you|would\\s+you|will\\s+you|i\\s+(?:want|need)\\s+you\\s+to|let['\u2019]?s|go\\s+ahead\\s+and)\\s+)+",
            RegexOption.IGNORE_CASE,
        )
        val POLITE_END_RE = Regex(",?\\s+(?:please|thanks|thank\\s+you|jandal)[.!?]*$", RegexOption.IGNORE_CASE)
        val PARTICLES = setOf("on", "off", "up", "down")
        val PRONOUN_RE = Regex("^(it|that|this|them|these|those|any|any of them|him|her)(?: (on|off|up|down))?$")
        val ONE = setOf("it", "that", "this")
        val MANY = setOf("them", "these", "those", "any", "any of them")

        /** The command is about more than one thing: "all", "and", or a plural. */
        val MANY_RE = Regex("\\b(?:all|and|every)\\b|[a-rt-z]s\\b")
        val ALL_RE = Regex("\\b(?:all|every)\\b")
        val ONE_TIMER_RE = Regex("\\b(?:timer|alarm)\\b")
        val SMALL_WORDS = setOf("my", "the", "a", "an", "all", "any", "every", "of", "please", "now")
        val CALL_VERBS = setOf("call", "ring", "phone", "dial")
        val DELETE_VERBS = setOf("delete", "cancel", "remove", "clear")
        val VERB_GROUPS = listOf(CALL_VERBS, DELETE_VERBS)
        val STOPS = setOf("stop", "pause", "end", "dismiss", "mute", "silence", "quit", "close", "disable", "snooze", "shut")

        /** "Cancel that." after one of these is about the command. After any other verb it may be about the thing. */
        val MAKES = CALL_VERBS + setOf(
            "set", "start", "create", "make", "add", "put", "book", "schedule", "remind", "play", "open", "launch", "navigate",
            "turn", "switch", "enable", "record", "take",
        )

        /** What "Don't stop it." and "Don't cancel it." may be about when it was just started. */
        val STARTS = setOf("set", "start", "create", "make", "add", "put", "book", "schedule", "remind", "wake", "play", "open")
        val TURNS = setOf("turn", "switch", "enable", "disable")

        val OH_END_RE = Regex("\\b(?:oh|god),?$", RegexOption.IGNORE_CASE)
        val LOOKUPS = setOf("check", "find", "show", "get", "read", "list")
        val OWNS_WHAT_FOLLOWS = setOf("send_sms", "send_email", "create_note", "save_memory")
        val DELETES_AND_CALLS = setOf(
            "cancel_alarm", "cancel_timer", "cancel_timer_named", "remove_from_list", "remove_important_date", "make_call",
        )

        /** Heads that hold a text, or start something other than a command. */
        val NOT_COMMANDS = setOf(
            "text", "message", "email", "send", "note", "write", "save", "remember", "forget", "tell", "if", "never", "don't", "dont", "do",
        )

        /** The words after these may be a name or a text: "the alarm called never mind", "the reminder to say no don't". */
        val NAMES_SOMETHING_RE = Regex(
            "\\b(?:say|says|saying|tell|ask|called|named|labelled|labeled|titled)\\b|\\b(?:the|a|an|my|and|or|for|about|to)$",
            RegexOption.IGNORE_CASE,
        )
        val TELLS_RE = Regex("\\bto\\s+(?:say|tell|ask|text|message|email)\\b", RegexOption.IGNORE_CASE)

        /** "Next track" and "What is 7 times 8?": "I won't do that." */
        val QUESTION_RE = Regex("^(?:what|how|who|when|where|why|which|is|are|was|were|do|does|did|am|will|has|have)\\b", RegexOption.IGNORE_CASE)
        val NOT_VERBS = setOf("next", "previous")
        val TO_RE = Regex("\\bto\\b", RegexOption.IGNORE_CASE)
    }
}
