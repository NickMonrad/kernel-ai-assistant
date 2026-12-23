package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.Clauses.Clause

/**
 * #3064: a call for help is looked for in the whole sentence, before it is split into commands and before any part is dropped as
 * taken back. When there is one, it is the only part that runs, and the reply names the commands that did not run.
 *
 * The sentence is cut at every stop, comma and joining word, and each part is read with the rules of [EmergencyCall]. What a part
 * means can depend on the parts before it, so these carry over:
 * - a condition or a question: "if he comes back lock the door and call the police"
 * - told words: "he said run and call 111"
 * - a text, a note, a reminder: "text Mum he fell and call 111"
 *
 * [Reading.Unclear] leaves the decision to the ordinary route, which opens the phone app in most cases. Nothing here places a call:
 * the user still has to press call.
 *
 * [plainRoute] is the ordinary route without its own search for a call.
 */
internal class EmergencyFirst(private val plainRoute: (String) -> RouteResult) {

    fun route(input: String, ordinary: (String) -> RouteResult): RouteResult {
        if (input.length > RouterClauses.PASTE_CHARS || !EmergencyCall.mentions(input)) return ordinary(input)
        val parts = cut(input)
        val readings = parts.indices.map { readingOf(input, parts, it) }
        val asked = readings.indices.filter { readings[it] is Reading.Asked }
        if (asked.isEmpty()) {
            val routed = ordinary(input)
            val named = readings.filter { it != Reading.None }
            return if (named.isNotEmpty() && named.all { it == Reading.Held } && callIn(routed) != null) withoutCall(input) else alone(input, routed)
        }
        val last = asked.last()
        takeBackAfter(input, parts, last)?.let { return alone(input, ordinary(it)) }
        // "Call Mum. No, don't. Call 111.": the ordinary route knows what to say about the first call.
        val lastBack = parts.take(last).indexOfLast(::isTakeBack)
        if (lastBack >= 0) alone(input, ordinary(input)).takeIf { callIn(it) != null }?.let { return it }
        val target = (readings[asked.first { it > lastBack }] as Reading.Asked).target
        return only(input, target, commandsIn(withoutParts(input, parts) { parts.indexOf(it) in asked }))
    }

    private sealed interface Reading {
        data class Asked(val target: String) : Reading

        /** A call is named, and clearly not asked for now. */
        data object Held : Reading

        /** A call is named. */
        data object Unclear : Reading

        /** No call is named. */
        data object None : Reading
    }

    /** [joined]: "and", "then" or another joining word stands before it. [stopped]: it starts a new sentence. */
    private class Part(val text: String, val start: Int, val end: Int, val joined: Boolean, val stopped: Boolean)

    private fun cut(input: String): List<Part> {
        val parts = mutableListOf<Part>()
        var start = 0
        var joined = false
        var stopped = true
        fun add(end: Int) {
            // "call an ambulance turn on the torch": speech with no joining word.
            val text = input.substring(start, end)
            val bare = BARE_COMMAND_RE.findAll(text).firstOrNull { EmergencyCall.endsInTarget(text.substring(0, it.range.first)) }?.range?.first
                ?: EmergencyCall.sendIn(text)?.takeIf { isPlainCommand(text.substring(0, it)) }
            if (text.isNotBlank()) parts += Part(text.substring(0, bare ?: text.length).trim(), start, start + (bare ?: text.length), joined, stopped)
            if (bare != null) parts += Part(text.substring(bare).trim(), start + bare, end, joined = true, stopped = false)
        }
        for (cut in CUT_RE.findAll(input)) {
            // "call 1, 1, 1", "fire and emergency"
            if (cut.range.first == 0 || !cut.value.contains(JOIN_WORD_RE) && isInNumber(input, cut.range) || isInName(input, cut.range)) continue
            add(cut.range.first)
            start = cut.range.last + 1
            joined = cut.value.contains(JOIN_WORD_RE)
            stopped = cut.value.any { it in ".!?;" }
        }
        add(input.length)
        return parts
    }

    /** "turn on the torch get me an ambulance": the words before are a whole command, and not a text or a note. */
    private fun isPlainCommand(text: String): Boolean =
        listOf(MESSAGE_RE, WRITTEN_RE, REMINDER_RE, SEARCH_RE).none { it.containsMatchIn(text) } && plainRoute(text.trim()).let { it !is RouteResult.FallThrough && callIn(it) == null }

    private fun isInNumber(input: String, cut: IntRange): Boolean =
        NUMBER_END_RE.containsMatchIn(input.substring(0, cut.first)) && NUMBER_START_RE.containsMatchIn(input.substring(cut.last + 1))

    private fun isInName(input: String, cut: IntRange): Boolean =
        input.substring(0, cut.first).endsWith("fire", ignoreCase = true) && input.startsWith("emergency", cut.last + 1, ignoreCase = true)

    private fun readingOf(input: String, parts: List<Part>, at: Int): Reading {
        val part = parts[at]
        if (EmergencyCall.isBareNumber(part.text)) return bareNumber(input, parts, at)
        // "I'll open the door and you call 111"
        val text = ownWords(endBack(part.text)?.first ?: part.text).let { if (part.joined && at > 0) it.replaceFirst(YOU_RE, "") else it }
        val named = EmergencyCall.namedIn(text)
        val target = EmergencyCall.askedIn(text)
        if (named == null && target == null) return Reading.None
        val prefix = named?.let { text.substring(0, it.first) }.orEmpty()
        val after = named?.let { text.substring(it.last + 1) }.orEmpty()
        return when {
            isHeld(input, parts, at) || isHeldInside(prefix, after) -> Reading.Held
            isInMessage(parts, at, prefix) || isListItem(parts, at, after) -> Reading.Held
            isWritten(parts, at) -> Reading.Unclear
            target == null -> Reading.Unclear
            else -> Reading.Asked(target)
        }
    }

    /** "111 and turn on the torch": the number stands alone, beside a command or a statement and not in a list or a sum. */
    private fun bareNumber(input: String, parts: List<Part>, at: Int): Reading {
        val before = input.substring(0, parts[at].start).replace(EDGE_END_RE, "").replace(EDGE_JOIN_RE, "")
        val after = input.substring(parts[at].end).replace(EDGE_JOIN_RE, "")
        fun standsAlone(text: String) = text.isBlank() || STATEMENT_RE.containsMatchIn(text) ||
            (text.none(Char::isDigit) && !ADD_RE.containsMatchIn(text) && isPlainCommand(text))
        val target = EmergencyCall.numberIn(parts[at].text)
        return if (target != null && standsAlone(before) && standsAlone(after)) Reading.Asked(target) else Reading.None
    }

    /** "I said call 111" asks for the call. "When I came in he was on the floor" is no condition. */
    private fun ownWords(text: String): String =
        if (PAST_WHEN_RE.containsMatchIn(text)) text.replaceFirst(WHEN_RE, "") else text.replaceFirst(I_SAID_RE, "")

    /** The words of the part itself say that the call is not for now: "if it gets worse call 111", "call the police if he comes back". */
    private fun isHeldInside(prefix: String, after: String): Boolean =
        CONDITION_RE.containsMatchIn(prefix) || isToldOrder("$prefix call") || SEARCH_END_RE.containsMatchIn(prefix) ||
            LATER_RE.containsMatchIn(after) || ABOUT_RE.containsMatchIn(after)

    /** "he said run". Not "I told him to lie down", and not "he said run he's got a knife", which goes on with what is happening. */
    private fun isToldOrder(text: String): Boolean {
        val told = TOLD_ORDER_RE.find(text) ?: return false
        return !SELF_END_RE.containsMatchIn(text.substring(0, told.range.first)) && !GOES_ON_RE.containsMatchIn(text.substring(told.range.last + 1))
    }

    /** A condition, a question or an order that someone else gave, in the same sentence. Only the user's own next statement ends it. */
    private fun isHeld(input: String, parts: List<Part>, at: Int): Boolean {
        val from = (at downTo 0).first { parts[it].stopped }
        var open = false
        // "if he falls and he's hurt, call 111": the statement still belongs to the condition. After "call 111" it does not.
        var complete = false
        for (i in from..at) {
            val text = ownWords(parts[i].text)
            when {
                open && complete && STATEMENT_RE.containsMatchIn(text) -> open = false
                i == at -> Unit
                isToldOrder(text) || PLAN_RE.containsMatchIn(text) -> { open = true; complete = true }
                CONDITION_RE.containsMatchIn(text) -> open = true
            }
            if (open && !complete) complete = EmergencyCall.namedIn(text) != null
        }
        val before = input.substring(0, parts[at].start)
        return open || (!parts[at].stopped && !parts[at].joined && EmergencyCall.endsInReport(before))
    }

    /** "Text Mum: he fell, call an ambulance": the words of a message, in the same sentence. */
    private fun isInMessage(parts: List<Part>, at: Int, prefix: String): Boolean {
        val from = (at downTo 0).first { parts[it].stopped }
        return MESSAGE_RE.containsMatchIn(prefix) || (from until at).any {
            MESSAGE_RE.containsMatchIn(parts[it].text) && !(parts[it + 1].joined && NO_WORDS_YET_RE.matches(parts[it].text))
        }
    }

    /** "Add milk and call 111 to my list". Not "call 111 and add milk to my list". */
    private fun isListItem(parts: List<Part>, at: Int, after: String): Boolean {
        val rest = parts.drop(at + 1).takeWhile { !it.stopped && !ADD_RE.containsMatchIn(it.text) }.joinToString(" ") { it.text }
        return TO_LIST_RE.containsMatchIn(" $after $rest") && parts.take(at + 1).any { ADD_RE.containsMatchIn(it.text) }
    }

    /** The part may be words of a text, a note or a reminder that started before it. */
    private fun isWritten(parts: List<Part>, at: Int): Boolean {
        for (i in 0 until at) {
            val text = parts[i].text
            val next = parts[i + 1]
            val sameSentence = parts.subList(i + 1, at + 1).none { it.stopped }
            when {
                // "Text Sam Wilson and call 111": there are no words to send yet.
                NO_WORDS_YET_RE.matches(text) && (next.joined || next.stopped) -> Unit
                REMINDER_RE.containsMatchIn(text) -> if (sameSentence) return true
                SEARCH_RE.containsMatchIn(text) -> if (sameSentence && !next.joined) return true
                WRITTEN_RE.containsMatchIn(text) || EmergencyCall.isTextWork(text) -> return true
            }
        }
        return false
    }

    // ── Taken back ───────────────────────────────────────────────────────────────────────────────────────────────────

    private fun isTakeBack(part: Part): Boolean = RememberTurn.commandTakeBack(part.text) != null || RememberTurn.isBareDont(part.text)

    /**
     * [input] when a clear take-back stands after the call in [at], with a full stop before it if it had none, so the ordinary route
     * reads it. Null when the call stands: in doubt it does.
     */
    private fun takeBackAfter(input: String, parts: List<Part>, at: Int): String? {
        endBack(parts[at].text)?.let { (call, back) ->
            return if (input.substring(parts[at].end).isBlank()) input.substring(0, parts[at].start) + call + ". " + back + "." else null
        }
        // Commas and "and" cut "No, don't." and "Actually, never mind." into parts.
        val after = RememberTurn.sentences(input.substring(parts[at].end).trimStart(' ', ',', '.', '!', '?', ';', ':', '-')).map { it.text }
        if (after.any(::isNoCall)) return input
        // "Call 111 and turn on the torch. No, don't." may be about the torch.
        val others = parts.drop(at + 1).takeWhile { !isTakeBack(it) }
        if (others.any { isPlainCommand(it.text) } && parts.drop(at + 1).none { isTakeBack(it) && !DONT_RE.containsMatchIn(it.text) }) return null
        if (after.any(RememberTurn::isClearTakeBack)) return input
        val first = after.firstOrNull() ?: return null
        val back = TAKE_BACK_THEN_JOIN_RE.find(first)?.groupValues?.get(1)
        return input.takeIf { back != null && RememberTurn.isClearTakeBack(back) }
    }

    /** "Don't call them.", "No, don't call the police." Not "Don't call him!". */
    private fun isNoCall(sentence: String): Boolean = RememberTurn.negatedCommand(sentence)
        ?.let { it.verb in CALL_VERBS && (it.rest in NO_CALL_OBJECTS || EmergencyCall.target(it.rest) != null) } == true

    /** "call 111 no don't" as "call 111" and "no don't". Not "call 111 oh no don't", which may be for someone in the room. */
    private fun endBack(text: String): Pair<String, String>? {
        val words = text.split(SPACE_RE)
        for (count in minOf(MAX_TAKE_BACK_WORDS, words.size - 2) downTo 1) {
            val back = words.takeLast(count).joinToString(" ")
            if (!RememberTurn.isClearTakeBack(back)) continue
            val call = words.dropLast(count).joinToString(" ")
            return (call to back).takeIf { !NOT_CLEAR_END_RE.containsMatchIn(call) && EmergencyCall.askedIn(call) != null }
        }
        return null
    }

    // ── The result ───────────────────────────────────────────────────────────────────────────────────────────────────

    /** Only the call to [target], and a line that names [notDone]. */
    private fun only(input: String, target: String, notDone: List<String>, lines: List<String> = emptyList()): RouteResult {
        val call = RouteResult.RegexMatch(MatchedIntent(intentName = "make_call", params = mapOf("contact" to target), source = "regex"))
        val skipped = lines + listOfNotNull(notDone.takeIf { it.isNotEmpty() }?.let(QuickIntentRouter::notDoneLine))
        return if (skipped.isEmpty()) call else RouteResult.Clauses(input.trim(), listOf(Clause(input.trim(), call)), handOff = null, skipped = skipped)
    }

    /** [routed] with nothing but its call for help, or [routed] when it has none. */
    private fun alone(input: String, routed: RouteResult): RouteResult {
        val target = callIn(routed) ?: return routed
        val clauses = (routed as? RouteResult.Clauses) ?: return only(input, target, commandsIn(withoutParts(input, cut(input)) { EmergencyCall.namedIn(it.text) != null }))
        val others = clauses.clauses.filter { callIn(it.result) == null }.flatMap { commandsIn(listOf(it.text)) }
        val (named, lines) = clauses.skipped.partition { QuickIntentRouter.isNotDoneLine(it) }
        return only(input, target, others + named.map(QuickIntentRouter::notDoneIn), lines)
    }

    private fun callIn(route: RouteResult): String? =
        ((route as? RouteResult.Clauses)?.emergencyCall ?: route as? RouteResult.RegexMatch)?.intent
            ?.takeIf { it.intentName == "make_call" }?.params?.get("contact")?.takeIf { EmergencyCall.target(it) != null }

    /** The route of a sentence that only speaks of a call: the other commands run, and the model reads the rest as a condition. */
    private fun withoutCall(input: String): RouteResult {
        fun heldBack(text: String) = RouteResult.FallThrough(text.trim(), frame = FallThroughFrame.Conditional)
        val route = plainRoute(input)
        if (route !is RouteResult.Clauses) return if (callIn(route) != null || route is RouteResult.FallThrough) heldBack(input) else route
        val clauses = route.clauses.map { if (callIn(it.result) != null) Clause(it.text, heldBack(it.text)) else it }
        return if (clauses.all { it.result is RouteResult.FallThrough }) heldBack(input) else route.copy(clauses = clauses)
    }

    /** The pieces of [input] around the parts that call. */
    private fun withoutParts(input: String, parts: List<Part>, isCall: (Part) -> Boolean): List<String> {
        val pieces = mutableListOf<String>()
        var start = 0
        for (part in parts.filter(isCall)) {
            pieces += input.substring(minOf(start, part.start), part.start)
            // The words of the call's own part can hold a command before it: "stop the music call 111".
            EmergencyCall.namedIn(part.text)?.let { pieces += part.text.substring(0, it.first) }
            start = part.end
        }
        // "I need the police and an ambulance and turn on the torch"
        return pieces.map { it.replaceFirst(OTHER_SERVICE_RE, "") } + input.substring(start).replaceFirst(OTHER_SERVICE_RE, "")
    }

    /** The commands in [pieces] in the words the user said. "He's not breathing" and "stop" are none. */
    private fun commandsIn(pieces: List<String>): List<String> = pieces
        .flatMap { RouterClauses.split(it.replace(EDGE_JOIN_RE, "").trim()) }
        .map { RouterLeads.strip(it).text.replace(EDGE_JOIN_RE, "").replace(EDGE_END_RE, "") }
        .filter { it.contains(' ') && EmergencyCall.namedIn(it) == null && !RouterClauses.hasNegation(it) && !NO_COMMAND_RE.containsMatchIn(it) && isCommand(it) }
        .map { it.replaceFirstChar(Char::lowercase) }
        .distinct()

    private fun isCommand(text: String): Boolean = when (val route = plainRoute(text)) {
        is RouteResult.RegexMatch -> route.intent.intentName != "save_memory" || RouterClauses.isExplicitSave(text) || KEEP_RE.containsMatchIn(text)
        is RouteResult.NeedsSlot, is RouteResult.ClassifierMatch, is RouteResult.Clauses -> true
        is RouteResult.FallThrough -> route.frame == null && RouterClauses.hasHead(text)
    }

    private companion object {
        val CASE = RegexOption.IGNORE_CASE
        const val MAX_TAKE_BACK_WORDS = 5
        val SPACE_RE = Regex("""\s+""")

        const val JOIN_WORD = """(?:and|then|also|plus|but|so|&)"""
        val JOIN_WORD_RE = Regex("""(?:^|[\s,;])$JOIN_WORD(?:\s|$)""", CASE)
        val CUT_RE = Regex("""[.,!?;:]+(?:\s+$JOIN_WORD(?=\s))*\s+|\s+[-–—]\s+|\s$JOIN_WORD(?:\s+$JOIN_WORD(?=\s))*\s+""", CASE)
        val EDGE_JOIN_RE = Regex("""^(?:[\s,.!?;:-]|$JOIN_WORD\s)+|(?:\s$JOIN_WORD)+\s*$""", CASE)

        val OTHER_SERVICE_RE = Regex("""^[\s,]*(?:$JOIN_WORD\s+)?${EmergencyCall.SERVICE_WITH_ARTICLE}(?![\w'’])(?=[\s,.!?]*(?:$|$JOIN_WORD\s))""", CASE)

        val EDGE_END_RE = Regex("""(?:[\s,.!?;:-]|\s(?:no|actually|wait|sorry))+$""", CASE)

        const val DIGIT = """(?:[0-9]|zero|oh|nought|one|two|nine)"""
        val NUMBER_END_RE = Regex("""(?:^|\W)$DIGIT$""", CASE)
        val NUMBER_START_RE = Regex("""^$DIGIT(?:\W|$)""", CASE)

        /** A command right after "call an ambulance" with nothing between them. */
        val BARE_COMMAND_RE = Regex(
            """\s(?=(?:(?:turn|switch)\s+(?:on|off|the)|(?:set|start)\s+(?:a|an|the|my)|(?:stop|pause)\s+(?:the|my)|open\s+(?:the|my)|play\s+\S+|""" +
                """add\s+\S+\s+\S+|text\s+\S+|(?:call|ring|phone)\s+\S+|what['’]?s\s+the|(?:un)?lock\s+(?:the|my)|send\s+\S+|remind\s+me|cancel\s+(?:the|my))\b)""",
            CASE,
        )

        const val LEAD = """^(?:(?:please|jandal|hey|ok|okay|and|so|but|well|oh|now|just|can\s+you|could\s+you|would\s+you)[\s,]+)*"""

        /** "I said call 111" and "I told you to call 111" are the user's own words. */
        val I_SAID_RE = Regex("""$LEAD(?:i|we)(?:['’]?m)?\s+(?:(?:just|already|am)\s+)?(?:said|say|told\s+you|asked\s+you|telling\s+you)\s+(?:to\s+)?""", CASE)

        val YOU_RE = Regex("""^you\s+(?=(?:(?:just|please|go)\s+)?(?:call|ring|phone|dial|get|send)\b)""", CASE)

        /** A condition, or a question about what to do, that what follows "and" still belongs to. */
        val CONDITION_RE = Regex(
            """$LEAD(?:maybe\s+)?(?:if(?!\s+(?:you|anyone|anybody|someone)\s+can\s+hear\b)|when|whenever|unless|until|once|as\s+soon\s+as|as\s+long\s+as|in\s+case|in\s+an\s+emergency|""" +
                """next\s+time|the\s+(?:next\s+time|moment|minute|second)|what\s+happens|should\s+(?:i|we|you|he|she|they|people)|do\s+(?:i|we|you|they)\s+(?:need|have|want)|""" +
                """(?:when|why|where|who)\s+(?:should|do|does|did|would|could|can))\b""",
            CASE,
        )

        val WHEN_RE = Regex("""$LEAD(?:when|once|as\s+soon\s+as)\s+""", CASE)

        /** "When I came in he was on the floor" tells what happened. */
        val PAST_WHEN_RE = Regex(
            """$LEAD(?:when|once|as\s+soon\s+as)\s+(?:i|we|he|she|they|it)\s+(?:got|came|found|walked|woke|went|saw|was|were|heard|looked|opened|arrived|fell|hit|collapsed|stopped|started|left|tried)\b""",
            CASE,
        )

        /** The same condition after the call: "call the police if he comes back". Not "call 111 if you can". */
        val LATER_RE = Regex(
            """^\W*(?:\S+\s+){0,2}?(?:if|when|whenever|once|as\s+soon\s+as)\s+(?:he|she|it|they|this|that|anyone|someone|things?|anything)\s+""" +
                """(?:(?:ever|gets?|starts?)\s+)?(?:comes?\s+(?:back|again|near)|worse|returns?|happens?|rings?|goes\s+off|(?:does|do)\s+(?:it|that)\s+again|(?:\S+\s+){0,2}again)\b""",
            CASE,
        )

        /** "call 111 is just an example" */
        val ABOUT_RE = Regex("""^\W*(?:is|was|means)\s+(?:just|only|an?|the|my|not|what|how)\b""", CASE)

        private const val ORDER =
            """(?:please\s+|just\s+|always\s+)?(?:don['’]?t|do\s+not|never|run|rest|wait|get|go|stop|stay|call|ring|phone|dial|hurry|leave|lock|lie|sit|stand|drink|take|keep|be|""" +
                """hide|grab|open|close|turn|press|hold|check|put|use|hang|find|send|calm|breathe|look|listen|relax|come|move|tell|ask|give|make|try|start|do|pull|pack)"""
        private const val TELLS =
            """(?:said|says|say|yelled|yells|shouted|shouts|screamed|screams|whispered|replied|wrote|(?:was|is|were)\s+like|(?:told|tells|asked|asks|advised|warned|taught|yelled\s+at|said\s+to)\s+(?:me|us|him|her|them|everyone|people|the\s+\S+|my\s+\S+))"""

        /** Someone else's order: "he said run", "my doctor told me to rest". Not a report of what is wrong: "he told me he can't breathe". */
        val TOLD_ORDER_RE = Regex("""\b(?:$TELLS[\s,:"“'‘]+(?:that\s+)?(?:(?:(?:i|we|you)\s+(?:should|must|have\s+to|need\s+to|ought\s+to)|to|not\s+to)\s+\S|$ORDER\b))""", CASE)

        val SELF_END_RE = Regex("""\b(?:i|we)(?:['’]ve|\s+have)?\s+(?:(?:just|already)\s+)?$""", CASE)
        val GOES_ON_RE = Regex("""\s(?:(?:he|she|it|there|someone)(?:['’]s)?|(?:they|we)(?:['’]re)?|i(?:['’](?:m|ve))?|hes|shes|im|theres|my|our)\s+\S""", CASE)

        /** "The plan is to get out", "the sign says get out". Not "the book is on fire". */
        val PLAN_RE = Regex("""\b(?:(?:plan|rule|advice|procedure|drill|policy)\s+(?:is|was)\s+(?:to|that)|(?:rules?|advice|instructions?|policy|sign|poster|book|script)\s+(?:says?|said|reads?))\b""", CASE)

        /** The user says what is happening or what they need now. */
        val STATEMENT_RE = Regex(
            """$LEAD(?:(?:oh|god|help|please|no|quick)[\s,!]+)*(?:(?:i|he|she|it|we|they|there|someone|somebody)(?:['’](?:s|m|re|ve|ll))?\s+(?!(?:said|says|told)\b)\S|(?:hes|shes|im|theres|theyre)\s|""" +
                """(?:my|our|the|his|her)\s+\S+\s+(?:is|isn|has|hasn|can|are|aren|was|fell|just|won|needs|stopped)\b)""",
            CASE,
        )

        val SEARCH_RE = Regex("""$LEAD(?:google|search|look\s+up)\b""", CASE)
        val SEARCH_END_RE = Regex("""$LEAD(?:google|search(?:\s+(?:for|up|the\s+(?:web|internet)\s+for))?|look\s+up)\s*$""", CASE)
        val ADD_RE = Regex("""$LEAD(?:add|put)\b""", CASE)
        val TO_LIST_RE = Regex("""\s(?:to|on|onto)\s+(?:my|the|our)\s+(?:\S+\s+){0,3}list\b""", CASE)

        /** Ends with its sentence. */
        val REMINDER_RE = Regex(
            """$LEAD(?:remind\s+(?:me|us)|don['’]?t\s+let\s+me\s+forget|make\s+sure\s+(?:i|we)|(?:set|add|make|create|schedule|book)\s+(?:me\s+)?(?:an?\s+)?(?:new\s+)?""" +
                """(?:reminder|task|event|appointment|meeting|alarm\s+(?:called|named|to)|timer\s+(?:called|named|to)))\b""",
            CASE,
        )

        val MESSAGE_RE = Regex("""$LEAD(?:text|message|whatsapp|sms|email)\s+(?!me\b|us\b)\S""", CASE)

        /** May go on to the end, also after a full stop. */
        val WRITTEN_RE = Regex(
            """$LEAD(?:(?:text|message|whatsapp|sms|email|tell|remember|don['’]?t\s+forget|keep\s+in\s+mind|save|jot|record)\s+\S|(?:(?:new|make\s+a|take\s+a|create\s+a|add\s+a|write\s+a)\s+)?(?:note|memo)\b|""" +
                """send\s+.*?\b(?:saying|that|to\s+say)\b|send\s+(?:an?\s+)?(?:text|message|email)\s+to\s+\S+\s+\S+\s+\S)""",
            CASE,
        )

        /** "Text Sam Wilson", "send Mum a text", "set a reminder for 5pm": what comes next is a new request. */
        val NO_WORDS_YET_RE = Regex(
            """$LEAD(?:(?:text|message|whatsapp|sms|email|tell)\s+(?:(?:my|the|our)\s+)?(?!me\b|us\b)\S+(?:\s+(?!that\b|to\b|i\b|he\b|she\b|we\b|it\b)[^\s'’]+)?|""" +
                """send\s+(?:(?:my|the)\s+)?\S+(?:\s+\S+)?\s+an?\s+(?:text|message|email)|send\s+an?\s+(?:text|message|email)(?:\s+to\s+(?:(?:my|the)\s+)?\S+(?:\s+\S+)?)?|""" +
                """(?:set|make|take|create|add|write)\s+(?:me\s+)?an?\s+(?:new\s+)?(?:reminder|note|memo)(?:\s+(?:for|at)\s+\S+(?:\s+(?:am|pm|minutes|hours))?)?)$""",
            CASE,
        )

        val CALL_VERBS = setOf("call", "ring", "phone", "dial")
        val NO_CALL_OBJECTS = setOf("them", "it", "that")
        val KEEP_RE = Regex("""^(?:keep\s+in\s+mind|note)\b""", CASE)
        val DONT_RE = Regex("""\b(?:don['’]?t|do\s+not|no|nah)\b""", CASE)
        val NOT_CLEAR_END_RE = Regex("""\b(?:oh|god|no|please),?$""", CASE)

        /** "No don't" before the next part: "call 111, no don't, and turn on the torch". */
        val TAKE_BACK_THEN_JOIN_RE = Regex("""^(.{1,40}?)[\s,.!]+(?:and|then)\s""", CASE)

        /** Looks like a command and is said to someone in the room, or says nothing to do. */
        val NO_COMMAND_RE = Regex(
            """^(?:get\s+(?!me\b|rid\b)|go\b|wait|hold|come|look|help|if\b|when\b|unless\b|(?:stop|cancel|leave|do|check|tell|find|show|save)\s+(?:it|that|this|him|her|them|something)\b|i\s|we\s)""",
            CASE,
        )
    }
}
