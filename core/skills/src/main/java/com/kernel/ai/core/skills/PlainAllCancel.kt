package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult

/**
 * #3157: what a plain request to cancel every alarm or timer IS. Only that ever cancels all of them, by the router ([intentOf],
 * [refuses]) or by the model ([refusesCall]). Everything else goes to the model, which can't cancel all either.
 *
 * A plain request is: an opening ("please", "can you", "I'm on holiday so"), a cancel verb, "all / every / both", the noun, and then
 * only a closing ("thanks") or a finished reason ("I'm on holiday"). A sentence beside it is a courtesy, a finished reason or another
 * command. A limit, a day or a name fits nowhere in this shape, so there is no list of exceptions to keep complete.
 */
internal object PlainAllCancel {
    private const val VERB = "(?:cancel|delete|remove|dismiss|clear|stop|end|kill|disable|get rid of|(?:turn|switch|shut) off)"
    private const val NOUN = "(?:alarms?|timers?|countdowns?)"
    private const val WHICH = "(?:(?:my|the|our|your|these|those) )?(?:(?:active|current|running) )?"

    /** "All my alarms", "every timer I have". Timers in the plural need no "all": "stop the timers" has always meant all of them. */
    private const val EVERY = "(?:(all|every|both) (?:single )?(?:of )?$WHICH($NOUN)|$WHICH(timers|countdowns))\\b"
    private val CANCEL = Regex("\\b(?:$VERB $EVERY(?: (?:that )?i(?:'ve| have)(?: set| got)?\\b(?! (?:the|an?|no)\\b))?|(?:turn|switch|shut) $EVERY off\\b)")

    private const val OPENING = "(?:so|and|then|please|just|now|also|no|wait|actually|ok|okay|right|yes|yeah|yep|hey|hi|hello|um|oh|thanks|jandal|let's|" +
        "go ahead and|(?:good )?(?:morning|evening|night)|(?:can|could|will|would) you|can i|i(?:'d like| would like| want) (?:you )?to|i need you to|i wanna)"
    private const val CLOSING = "(?:please|now|right now|thanks|thank you|cheers|mate|for me|jandal)"
    private val OPENINGS = Regex("(?:(?:^|[ ,]+)$OPENING)*[ ,]*$")
    private val CLOSINGS = Regex("^(?:[ ,]+$CLOSING\\b)*")
    private val COURTESY_BEFORE = Regex("$OPENING(?:[ ,]+$OPENING)*")
    private val COURTESY_AFTER = Regex("(?:$CLOSING|yes|yeah|ok|okay)(?:[ ,]+$CLOSING)*")

    // ---- A finished reason ------------------------------------------------------------------------------------------

    private val REASON_BEFORE = Regex("^(?:i|we|it|my|our|the)(?:'\\w+)? \\w")
    private val REASON_AFTER = Regex("^(?:i'm|i am|we're|we are|it's|it is|(?:i|we)(?:'ve got| have| got) (?:the|an?|no)|(?:i|we) (?:don't|didn't|can't|won't)|(?:the )?\\w+(?:'s| is| are) (?:all )?(?:ready|done|cooked))\\b")

    /** With no comma or "so" between them, only words that end a reason: "all my alarms I'm not using" is a limit. */
    private val FINISHED = Regex("\\b(?:holidays?|(?:day|time) off|(?:i'm|we're|are|get|getting|wake|woke|already|be|all) (?:up|off)|sick|ill|unwell|home|awake|asleep|" +
        "done(?: cooking)?|finished|cooked|ready|sleep(?: well)?|working|(?:need|want) them|free)$")
    private const val DAY = "(?:today|tonight|tomorrow|yesterday|(?:mon|tues|wednes|thurs|fri|satur|sun)days?|week(?:end|day)?s?|months?|mornings?|afternoons?|evenings?|" +
        "nights?|noon|midday|midnight|until|till|next|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|\\d\\S*)"

    /** The reason speaks of particular alarms or of a time. */
    private val PARTICULAR = Regex("\\b(?:$DAY|$NOUN|ones?|keep\\w*|leav\\w+|leave|except\\w*|but|called|named|other\\w*|if|when|sa(?:y|ys|id)|told|asked|mean|meant|only|just|sure|" +
        "(?:need|want|use|using)(?! (?:them|it|to)\\b))\\b")
    private val SO = Regex("^,|\\bso\\b")
    private val BECAUSE = Regex("^(?:, ?(?:because |cos |since |as )?|(?:because|cos|since|as) )")

    private fun isReason(text: String, start: Regex, isJoined: Boolean): Boolean =
        start.containsMatchIn(text) && !PARTICULAR.containsMatchIn(text) && (isJoined || FINISHED.containsMatchIn(text))

    // ---- The request ------------------------------------------------------------------------------------------------

    private class Request(val isTimer: Boolean, val isBoth: Boolean)

    private fun request(part: String): Request? {
        val said = clean(part)
        val match = CANCEL.find(said) ?: return null
        val before = said.substring(0, match.range.first)
        val opening = OPENINGS.find(before)?.value.orEmpty()
        val reason = before.removeSuffix(opening)
        if (reason.isNotEmpty() && !isReason(reason, REASON_BEFORE, isJoined = SO.containsMatchIn(opening))) return null
        val after = CLOSINGS.replaceFirst(said.substring(match.range.last + 1), "").trim()
        val because = BECAUSE.find(after)?.value.orEmpty()
        if (after.isNotEmpty() && !isReason(after.removePrefix(because), REASON_AFTER, isJoined = because.isNotEmpty())) return null
        val words = match.groupValues.drop(1).filter { it.isNotEmpty() }
        return Request(isTimer = !words.last().startsWith("alarm"), isBoth = words.first() == "both")
    }

    private fun clean(text: String): String =
        ClockRequest.normalize(RouterLeads.stripTrailingSignOffs(RouterLeads.strip(text).text)).trim(' ', '.', '!', '?')

    private fun parts(message: String): List<String> = RouterClauses.split(ClockRequest.normalize(message))

    private fun requests(message: String): List<Request> = if (message.length > RouterClauses.PASTE_CHARS) emptyList() else requests(parts(message))

    /** The plain requests in [parts], or none when one of the parts could limit them, take them back or set what they would cancel. */
    private fun requests(parts: List<String>): List<Request> {
        val requests = parts.map(::request)
        val first = requests.indexOfFirst { it != null }
        val found = requests.filterNotNull()
        val isPlain = parts.indices.all { requests[it] != null || standsBeside(clean(parts[it]), isBefore = it < first, found) }
        return if (isPlain) found else emptyList()
    }

    private val TAKES_BACK = Regex("^(?:don't|do not|never|if|(?:stop|cancel|undo)(?: (?:it|that|this|them))?$)|\\b(?:ones?|keep\\w*|leave|except|but)\\b")
    private val QUESTION = Regex("^(?:what|who|where|when|how)(?! about)\\b")
    private val SETS = Regex("^(?:set|start|create|make|add|wake)\\b")
    private val ALARM = Regex("\\b(?:alarms?|wake)\\b")
    private val TIMER = Regex("\\b(?:timers?|countdowns?)\\b")

    private fun standsBeside(part: String, isBefore: Boolean, requests: List<Request>): Boolean {
        if ((if (isBefore) COURTESY_BEFORE else COURTESY_AFTER).matches(part)) return true
        if (isReason(part, if (isBefore) REASON_BEFORE else REASON_AFTER, isJoined = true)) return true
        if (!(RouterClauses.hasHead(part) || QUESTION.containsMatchIn(part)) || TAKES_BACK.containsMatchIn(part)) return false
        return requests.none { (if (it.isTimer) TIMER else ALARM).containsMatchIn(part) } || (!isBefore && SETS.containsMatchIn(part))
    }

    // ---- The fixed reply (#3157) ------------------------------------------------------------------------------------

    private val ALL_WORDS = setOf("all", "every", "both")
    private val COUNT_QUESTION_WORDS = Regex("cancel all of them", RegexOption.IGNORE_CASE)
    private val ALL_WORD_RE = Regex("\\b(?:all|every|both)\\b")
    private val CONDITION = Regex("\\b(?:when|whenever|if|once|after|before|unless|as soon as)\\b")
    private val LEADING_OPENINGS = Regex("^(?:$OPENING[ ,]+)*")
    private val QUESTION_WORD = Regex("\\b(?:how|what|why)\\b")
    /** "and" or "then" that starts another command; "and timers" names the same noun and is no command. */
    private val ANOTHER_COMMAND = Regex("\\b(?:and|then|also|plus|or) (?!(?:the |my |all |every |both )?(?:timers?|alarms?|countdowns?)\\b)")

    /** The one place for what Jandal says when it does not cancel all alarms or timers. */
    private fun notCancelled(alarm: Boolean, timer: Boolean): String {
        val kinds = listOfNotNull("alarm".takeIf { alarm }, "timer".takeIf { timer })
        val hints = kinds.joinToString(" ") { "To cancel every $it, say \"cancel all my ${it}s\"." }
        val example = if (alarm) "\"cancel the 7 am alarm\"" + (if (timer) " or \"cancel the pasta timer\"" else "") else "\"cancel the pasta timer\""
        return "I haven't cancelled anything. $hints To cancel one, name it, like $example."
    }

    /**
     * What Jandal says to a request to cancel all alarms or timers that PlainAllCancel does not accept as plain (#3157): nothing
     * was cancelled, and how to ask. Null when [message] is no such request, so it goes on as it did: a question, a statement
     * about the past, a label between "all" and the noun, a request for one, another command beside it, quoted or dictated words,
     * or a condition ("when I wake up"). The caller checks the route and the emergency.
     */
    fun notCancelledReply(message: String): String? {
        if (message.length > RouterClauses.PASTE_CHARS || message.any { it == '"' || it == '\u201C' || it == '\u201D' } || '?' in message) return null
        // A cheap test first: the nested patterns below are costly on long input, and most messages have no "all" of alarms or timers.
        if (!ALL_WORD_RE.containsMatchIn(message) || !(ALARM.containsMatchIn(message) || TIMER.containsMatchIn(message))) return null
        // A one-word part such as "Wait." is no command; a second command (with its words) is.
        if (asksIfDone(message) || parts(message).count { RouterClauses.hasHead(it) && clean(it).contains(' ') } > 1) return null
        for (part in parts(message)) {
            val said = clean(part)
            if (CONDITION.containsMatchIn(said)) return null
            val match = CANCEL.find(said) ?: continue
            val words = match.groupValues.drop(1).filter { it.isNotEmpty() }
            if (words.first() !in ALL_WORDS) return null
            val before = said.substring(0, match.range.first)
            // A question about how, what or why to cancel is no request to cancel: "..., how do I turn off all alarms".
            if (QUESTION_WORD.containsMatchIn(before)) return null
            val lead = before.replace(LEADING_OPENINGS, "").trim(' ', ',')
            if (lead.isNotEmpty() && !REASON_BEFORE.containsMatchIn(lead)) return null
            if (ANOTHER_COMMAND.containsMatchIn(said.substring(match.range.last + 1))) return null
            val tail = said.substring(match.range.first)
            return notCancelled(alarm = ALARM.containsMatchIn(tail), timer = TIMER.containsMatchIn(tail)).takeIf { ALARM.containsMatchIn(tail) || TIMER.containsMatchIn(tail) }
        }
        return null
    }

    /** A yes, or "all of them", to the question after "both" with another count (#3157). Only a chat's own held question takes it. */
    fun answersAllOfThem(text: String): Boolean {
        val said = clean(text)
        // "both" asks for exactly two, as answersForAll says, so it is no yes to the question about all of them.
        return ClockRequest.isYes(text) || (ALL_OF_THEM.matches(said) && "both" !in said)
    }

    // ---- The router -------------------------------------------------------------------------------------------------

    /** The cancel that [text] asks for, or null when it is no plain request or holds another command. "Both" asks for exactly two. */
    fun intentOf(text: String): MatchedIntent? = requests(text).singleOrNull()?.takeIf { parts(text).count(RouterClauses::hasHead) <= 1 }?.let {
        MatchedIntent(if (it.isTimer) "cancel_timer" else "cancel_alarm", params(it.isBoth), source = "regex")
    }

    private fun params(isBoth: Boolean): Map<String, String> = mapOf(if (isBoth) "count" to "2" else "all" to "true")

    /** The parameters of a cancel in a longer message, which [refuses] then checks. Empty without "all", "every" or "both" after the verb. */
    fun paramsOf(cancel: String): Map<String, String> =
        LEADING_QUANTIFIER.find(ClockRequest.normalize(cancel))?.let { params(isBoth = it.groupValues[1] == "both") }.orEmpty()

    private val LEADING_QUANTIFIER = Regex("^$VERB (all|every|both)\\b")

    private val ASKS_FOR_ALL = Regex("\\b(?:$VERB|turn|switch|shut|and) (?:all|every|both|each)\\b[^.!?]*\\b$NOUN\\b")
    private val CANCELS = Regex("\\b(?:$VERB|turn|switch)\\b.*\\b$NOUN\\b")
    private val PAST_QUESTION = Regex("^(?:(?:$OPENING|thank you)[ ,]+)*(?:did|didn't|have|haven't|has|had) (?:you|it|that|this|i|we|jandal|the|my)\\b")

    private fun asksIfDone(text: String): Boolean = PAST_QUESTION.containsMatchIn(ClockRequest.normalize(text))

    /** True when [route] would cancel alarms or timers and [message] asks for all of them, but not plainly, or only asks whether it was done. */
    fun refuses(message: String, route: RouteResult): Boolean = when (route) {
        is RouteResult.RegexMatch -> refuses(message, route.intent)
        is RouteResult.ClassifierMatch -> refuses(message, route.intent)
        is RouteResult.Clauses -> refuses(route)
        else -> false
    }

    private fun MatchedIntent.isForAll(): Boolean = "all" in params || "count" in params

    private fun refuses(message: String, intent: MatchedIntent): Boolean {
        val asksForAll = parts(message).any(ASKS_FOR_ALL::containsMatchIn)
        // "Cancel all my 5 minute timers" also reads as a timer to set.
        if (intent.intentName !in RouterFrames.CANCEL_INTENTS) return asksForAll && intent.intentName == "set_timer"
        if (asksForAll || intent.isForAll()) return !intent.isForAll() || requests(message).isEmpty()
        val cancelling = ClockRequest.normalize(message).split(SENTENCE_END).filter(CANCELS::containsMatchIn)
        return cancelling.isNotEmpty() && cancelling.all(::asksIfDone)
    }

    /** The parts that run and the words for the model are read together. A part that was taken back or negated must not limit the request. */
    private fun refuses(route: RouteResult.Clauses): Boolean {
        val cancels = route.clauses.filter { (it.result as? RouteResult.RegexMatch)?.intent?.intentName in RouterFrames.CANCEL_INTENTS }
        val isForAll = cancels.any { (it.result as RouteResult.RegexMatch).intent.isForAll() }
        if (!isForAll) return cancels.any { asksIfDone(it.text) || ASKS_FOR_ALL.containsMatchIn(ClockRequest.normalize(it.text)) }
        val requests = requests((route.clauses.map { it.text } + listOfNotNull(route.handOff?.let { it.handOff ?: it.input })).flatMap(::parts))
        return requests.isEmpty() || route.skipped.any { limits(ClockRequest.normalize(it), requests) }
    }

    /** "Don't cancel the gym alarm", "don't cancel gym", and not "don't cancel it" or "don't cancel my timers" beside a cancel of alarms. */
    private fun limits(notDone: String, requests: List<Request>): Boolean = requests.any {
        val (own, other) = if (it.isTimer) TIMER to ALARM else ALARM to TIMER
        own.containsMatchIn(notDone) || ONE.containsMatchIn(notDone) ||
            (CANCEL_VERB.containsMatchIn(notDone) && !other.containsMatchIn(notDone) && !ENDS_IN_PRONOUN.containsMatchIn(notDone))
    }

    private val ONE = Regex("\\bones?\\b")
    private val ENDS_IN_PRONOUN = Regex("\\b(?:it|that|them|any)[ .!]*$")

    // ---- The model's call -------------------------------------------------------------------------------------------

    private val SENTENCE_END = Regex("(?<=[.!?\\n])\\s+")
    private val ALL_OF_THEM = Regex("(?:$OPENING[ ,]+)*(?:(?:$VERB|turn|switch) )?(?:them )?(?:all|both)(?: of them)?(?: off)?(?:[ ,]+$CLOSING)*")
    private val CANCEL_VERB = Regex("\\b$VERB\\b")
    private val ASKS = Regex("\\?|\\bsay \"")
    private val NAMES_ALL = Regex("\\b(?:all|every|both)\\b")

    /** "Which alarm", "your alarms", "every timer", and not "your gym alarms" or "the alarms for Monday". */
    private val ANY_OF_THEM = Regex("\\b(?:which|your|the|these|those|all|every|both|any|active|app|my) $NOUN\\b(?! (?:for|on|at|called|named|from|set|except|but)\\b)")
    private val LIMITED = Regex("\\b(?:$DAY|except|but|other)\\b")

    /**
     * True when the model may not run [args] of [intentName]: it has `all` or `count`, and [message] is no plain request for it and no
     * "all of them" or "yes" to a [previousReply] that asked about cancelling them.
     */
    fun refusesCall(intentName: String, args: Map<String, String>, message: String?, previousReply: String?): Boolean {
        val isAll = args["all"].equals("true", ignoreCase = true)
        if (intentName !in RouterFrames.CANCEL_INTENTS || (!isAll && args["count"].isNullOrBlank())) return false
        val isTimer = intentName != "cancel_alarm"
        val said = message.orEmpty()
        return requests(said).none { it.isTimer == isTimer && !(isAll && it.isBoth) } && !answersForAll(said, previousReply.orEmpty(), isTimer, isAll)
    }

    private val NAMES_ONE = listOf("label", "time", "name", "all", "count")
    private const val ALL_WORD = "(?:all|every|both|each|everything)"
    private const val LIMIT = "(?:except\\w*|excluding|but|keep\\w*|leave|leaving|apart from|other than|besides|(?:don't|not) (?:$VERB|turn|touch|the|my))"
    private const val PLURAL = "$WHICH(?:alarms|timers|countdowns)"
    private val LIMITS_ALL = Regex(
        "(?s)\\b(?:$ALL_WORD|$VERB $PLURAL)\\b.*\\b$LIMIT\\b|\\b$LIMIT\\b.*\\b(?:$VERB|turn|switch|shut) (?:$ALL_WORD|$PLURAL)\\b",
    )

    /**
     * True when no cancel of the model may run on [message], also not one by label or time: "all my alarms except the gym one" could
     * end with the gym alarm cancelled. Without a label or time the call takes the next alarm, so it needs a request for one alarm.
     */
    fun refusesOne(intentName: String, args: Map<String, String>, message: String?): Boolean {
        if (intentName !in RouterFrames.CANCEL_INTENTS || message == null) return false
        if (LIMITS_ALL.containsMatchIn(ClockRequest.normalize(message))) return true
        return NAMES_ONE.all { args[it].isNullOrBlank() } && refuses(message, MatchedIntent(intentName, emptyMap(), source = "model"))
    }

    /**
     * #3421: a lone "yes" or "ok" names no alarm, so a call without a name or a time would take the next one. The question it answered is gone, or
     * was about something else. "Cancel my alarm" is a request and runs.
     */
    fun refusesYes(intentName: String, args: Map<String, String>, message: String?): Boolean =
        intentName == "cancel_alarm" && message != null && NAMES_ONE.all { args[it].isNullOrBlank() } && ClockRequest.isYes(message.replace(LEADING_SOUND, ""))

    private val LEADING_SOUND = Regex("^(?:(?:um+|uh+|oh|well)[ ,.]+)+", RegexOption.IGNORE_CASE)

    /** What the user sees after [refusesYes] when the app's own question could not be asked. No question: nothing would hold it open. */
    const val NO_ALARM_NAMED = "I haven't cancelled any alarms. Tell me which one, like \"cancel my 7am alarm\"."

    private fun answersForAll(message: String, previousReply: String, isTimer: Boolean, isAll: Boolean): Boolean {
        // #3157: a question about all of them, from the model or the app, is answered only by the chat's held question, never here.
        if (COUNT_QUESTION_WORDS.containsMatchIn(previousReply)) return false
        val said = clean(message)
        val isYes = ClockRequest.isYes(message)
        if (!isYes && (!ALL_OF_THEM.matches(said) || (isAll && "both" in said))) return false
        val reply = ClockRequest.normalize(previousReply.takeLast(ClockRequest.MAX_READ))
        val noun = if (isTimer) TIMER else ALARM
        return noun.containsMatchIn(reply) && reply.split(SENTENCE_END).any { sentence ->
            ASKS.containsMatchIn(sentence) && CANCEL_VERB.containsMatchIn(sentence) && !LIMITED.containsMatchIn(sentence) &&
                (ANY_OF_THEM.containsMatchIn(sentence) || !(ALARM.containsMatchIn(sentence) || TIMER.containsMatchIn(sentence))) &&
                (!isYes || (sentence.endsWith("?") && NAMES_ALL.containsMatchIn(sentence)))
        }
    }

    /** What the user sees after a refused call. [isPartDone]: another action of the turn worked. */
    fun refusal(intentName: String, isPartDone: Boolean): String {
        val noun = if (intentName == "cancel_alarm") "alarm" else "timer"
        return (if (isPartDone) "I didn't cancel all your ${noun}s." else "I haven't cancelled any ${noun}s.") + " To cancel every $noun, say \"cancel all my ${noun}s\"."
    }

    private val CLAIM = Regex("\\b(?:cancell?ed|deleted|removed|cleared|dismissed|stopped|disabled|turned off|(?:i'll|i will|i'm going to|i am going to) $VERB)\\b")
    private val NO_CLAIM = Regex("\\?$|\\b(?:not|haven't|hasn't|didn't|couldn't|can't|if|once|when|until)\\b")

    /** [sentence] of the model says that something is cancelled. */
    fun claimsCancelled(sentence: String): Boolean =
        ClockRequest.normalize(sentence).let { CLAIM.containsMatchIn(it) && !NO_CLAIM.containsMatchIn(it) }
}
