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
 * - a condition: "if he comes back lock the door and call the police"
 * - told words, when the call itself is told: "he said call 111", "she told him to run and call 111", not "he told me to run and call 111"
 * - a text, a note, a reminder: "text Mum he fell and call 111"
 *
 * [Reading.Unclear] leaves the decision to the ordinary route, which opens the phone app in most cases. Nothing here places a call:
 * the user still has to press call.
 *
 * [plainRoute] is the ordinary route without its own search for a call.
 */
internal class EmergencyFirst(private val plainRoute: (String) -> RouteResult) {

    fun route(input: String, ordinary: (String) -> RouteResult): RouteResult {
        if (!EmergencyCall.mentions(input)) return ordinary(input)
        if (EmergencyCall.isFarmCall(input)) return RouteResult.FallThrough(input.trim())
        val parts = cut(input)
        // A long text is read in time that grows with its length, so only the first and the last parts that name a call are read.
        val naming = parts.indices.filter { EmergencyCall.mentions(parts[it].text) }
        val read = (naming.take(MAX_READ) + naming.takeLast(MAX_READ)).toSet()
        val readings = parts.indices.map { if (it in read) readingOf(input, parts, it) else Reading.None }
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
        val targets = asked.filter { it > lastBack }.map { (readings[it] as Reading.Asked).target }
        // "Emergency, call 911": the number that is said wins, then the service. "Emergency" alone is the local number.
        val named = targets.firstOrNull { EmergencyCall.numberIn(it) != null } ?: targets.firstOrNull { it != EmergencyCall.ANY_SERVICE }
        val other = if (named == null) parts.indices.firstOrNull { it > lastBack && isOtherNumber(input, parts, it) } else null
        val calls = (asked + listOfNotNull(other)).map { parts[it] }.toSet()
        val target = named ?: other?.let { numberAsked(parts[it].text) } ?: targets.first()
        return only(input, target, commandsIn(withoutParts(input, parts) { it in calls }))
    }

    /** The number in "call 105" or "111", which may be no emergency number. */
    private fun numberAsked(text: String): String? =
        if (EmergencyCall.isBareNumber(text)) EmergencyCall.numberIn(text) else CALL_NUMBER_RE.matchEntire(RouterLeads.strip(text).text)?.groupValues?.get(1)

    /** "Emergency, call 105": the call of [at] is the user's own, and stands. */
    private fun isOtherNumber(input: String, parts: List<Part>, at: Int): Boolean = numberAsked(parts[at].text) != null &&
        !isConditional(parts, at, "") && !isTold(input, parts, at, "") && !isInMessage(parts, at, "") && !isWritten(parts, at) && parts.drop(at + 1).none(::isTakeBack)

    private sealed interface Reading {
        data class Asked(val target: String) : Reading

        /** A call is named, and clearly not asked for now. */
        data object Held : Reading

        /** A call is named. */
        data object Unclear : Reading

        /** No call is named. */
        data object None : Reading
    }

    /**
     * [joined]: "and", "then" or another joining word stands before it, or nothing at all. [contrast]: that word is "but" or "so".
     * [stopped]: it starts a new sentence. [colon]: a colon stands before it.
     */
    private class Part(val text: String, val start: Int, val end: Int, val joined: Boolean, val stopped: Boolean, val contrast: Boolean, val colon: Boolean)

    private fun cut(input: String): List<Part> {
        val parts = mutableListOf<Part>()
        var start = 0
        var joined = false
        var stopped = true
        var contrast = false
        var colon = false
        fun add(end: Int) {
            // "call an ambulance turn on the torch" and "text Mum call 111": speech with no joining word.
            val text = input.substring(start, end)
            if (text.isBlank()) return
            var from = 0
            for (count in 1..MAX_BARE) {
                val next = bareCut(text.substring(from)) ?: break
                parts += Part(text.substring(from, from + next).trim(), start + from, start + from + next, joined || from > 0, stopped && from == 0, contrast || from > 0, colon && from == 0)
                from += next
            }
            parts += Part(text.substring(from).trim(), start + from, end, joined || from > 0, stopped && from == 0, contrast || from > 0, colon && from == 0)
        }
        for (cut in CUT_RE.findAll(input)) {
            // "call 1, 1, 1", "fire and emergency"
            if (cut.range.first == 0 || !cut.value.contains(JOIN_WORD_RE) && isInNumber(input, cut.range) || isInName(input, cut.range)) continue
            add(cut.range.first)
            start = cut.range.last + 1
            joined = cut.value.contains(JOIN_WORD_RE)
            stopped = cut.value.any { it in ".!?;\n" }
            contrast = cut.value.contains(CONTRAST_RE)
            colon = ':' in cut.value
        }
        add(input.length)
        return parts
    }

    /** Where the next command starts in words with nothing between them. */
    private fun bareCut(text: String): Int? = listOfNotNull(
        BARE_COMMAND_RE.findAll(text).firstOrNull { EmergencyCall.endsInTarget(text.substring(maxOf(0, it.range.first - TARGET_CHARS), it.range.first)) }?.range?.first,
        EmergencyCall.sendIn(text)?.takeIf { isPlainCommand(text.substring(0, it)) },
        TEXT_THEN_CALL_RE.find(text)?.range?.first?.takeIf { NO_WORDS_YET_RE.matches(text.substring(0, it).trim()) && SENDS_RE.containsMatchIn(text.trim()) },
        MESSAGE_ANYWHERE_RE.find(text)?.range?.first?.takeIf { isPlainCommand(text.substring(0, it)) },
    ).minOrNull()

    /** "turn on the torch get me an ambulance": the words before are a whole command, and not a text or a note. */
    private fun isPlainCommand(text: String): Boolean =
        text.length <= RouterClauses.PASTE_CHARS && listOf(MESSAGE_RE, WRITTEN_RE, REMINDER_RE, SEARCH_RE).none { it.containsMatchIn(text) } && plainRoute(text.trim()).let { it !is RouteResult.FallThrough && callIn(it) == null }

    private fun isInNumber(input: String, cut: IntRange): Boolean =
        NUMBER_END_RE.containsMatchIn(input.substring(maxOf(0, cut.first - DIGIT_CHARS), cut.first)) &&
            NUMBER_START_RE.containsMatchIn(input.substring(cut.last + 1, minOf(input.length, cut.last + 1 + DIGIT_CHARS)))

    private fun isInName(input: String, cut: IntRange): Boolean =
        cut.first >= 4 && input.startsWith("fire", cut.first - 4, ignoreCase = true) && input.startsWith("emergency", cut.last + 1, ignoreCase = true)

    private fun readingOf(input: String, parts: List<Part>, at: Int): Reading {
        val part = parts[at]
        if (EmergencyCall.isBareNumber(part.text)) return bareNumber(input, parts, at)
        // "I'll open the door and you call 111"
        val text = ownWords(endBack(part.text)?.first ?: part.text).let { if (part.joined && at > 0) it.replaceFirst(YOU_RE, "") else it }
        val named = EmergencyCall.namedIn(text)
        val target = (if (text.length <= RouterClauses.PASTE_CHARS) EmergencyCall.askedIn(text)?.takeUnless { named != null && EmergencyCall.isOtherCaller(text.substring(0, named.first)) } else null) ?: EmergencyCall.askedAnywhere(text)
        if (named == null && target == null) return Reading.None
        val prefix = named?.let { text.substring(0, it.first) }.orEmpty()
        val after = named?.let { text.substring(it.last + 1) }.orEmpty()
        val goesOn = goesOn(parts, at, after)
        val saidInDanger = named != null && isSaidInDanger(input, parts, at, prefix, after)
        return when {
            // The user goes on about what is happening, so the call is theirs: "if he comes back call the police, he's got a knife".
            !goesOn && (!saidInDanger && isTold(input, parts, at, prefix) || isOnSign(parts, at, prefix) || isConditional(parts, at, prefix)) -> Reading.Held
            SEARCH_END_RE.containsMatchIn(prefix) || ABOUT_RE.containsMatchIn(after) || isLater(parts, at, after) -> Reading.Held
            isInMessage(parts, at, prefix) -> if (EMAIL_RE.containsMatchIn(parts[sentenceStart(parts, at)].text)) Reading.Unclear else Reading.Held
            isListItem(parts, at, after) -> Reading.Held
            // "Remember my gate code is 7719. Call 111." The call has its own sentence. Not in "translate this: help! Call 111!".
            isOwnSentence(parts, at) && EmergencyCall.commandAtStart(text) != null -> Reading.Asked(target ?: checkNotNull(EmergencyCall.commandAtStart(text)))
            saidInDanger && !isWritten(parts, at) -> EmergencyCall.askedAnywhere(text.substring(prefix.length))?.let { Reading.Asked(it) } ?: Reading.Unclear
            isAsked(parts, at) || isWritten(parts, at) || WRITTEN_RE.containsMatchIn(prefix) || REMINDER_RE.containsMatchIn(prefix) -> Reading.Unclear
            // "call the police if the dog barks": the ordinary route knows conditions.
            CONDITION_RE.containsMatchIn(after.trim()) && !statesMore(after.trim()) && !PAST_WHEN_RE.containsMatchIn(after.trim()) -> Reading.Unclear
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

    /** The first part of the sentence of [at] that can still say something about it. */
    private fun sentenceStart(parts: List<Part>, at: Int): Int = (at downTo maxOf(0, at - MAX_PARTS_BACK)).firstOrNull { parts[it].stopped } ?: maxOf(0, at - MAX_PARTS_BACK)

    /** After the call the user says what is happening, or asks for speed. */
    private fun goesOn(parts: List<Part>, at: Int, after: String): Boolean =
        GO_ON_RE.containsMatchIn(after) || parts.drop(at + 1).take(MAX_PARTS_ON).any { GO_ON_RE.containsMatchIn(it.text) }

    /** The words in [prefix] and the parts before [at] end with "and", so what they say still holds for the call. */
    private fun isJoinedOn(parts: List<Part>, at: Int): Boolean = parts[at].joined && !parts[at].contrast

    /**
     * Someone else said the call: "he said call 111", "she told him to get out and call 111". In "he told me to get out, call 111" only
     * the first part is told, and the call is the user's own. "He told me to get out and call 111" is too ([isToldOrder]).
     */
    private fun isTold(input: String, parts: List<Part>, at: Int, prefix: String): Boolean {
        if (TOLD_DIRECT_RE.containsMatchIn(prefix)) return !EmergencyCall.isClosedBefore(prefix)
        if (prefix.isNotBlank()) return false
        if (!parts[at].stopped && !parts[at].joined && !isAfterName(parts, at)) return EmergencyCall.endsInReport(input.substring(maxOf(0, parts[at].start - REPORT_CHARS), parts[at].start))
        // "he said run and I need an ambulance"
        if (STATEMENT_RE.containsMatchIn(parts[at].text)) return false
        var i = at
        while (i > sentenceStart(parts, at) && isJoinedOn(parts, i)) {
            i--
            val text = ownWords(parts[i].text)
            if (isToldOrder(text)) return true
            if (PLAN_RE.containsMatchIn(text)) return true
            if (STATEMENT_RE.containsMatchIn(text)) return false
        }
        return false
    }

    /**
     * An order that is not for the user now: "she told him to run", "last week he told me to run", "they always told us to get out".
     * "He told me to run", "she yelled at me to run" and "he said to run" are passed on to the phone, so they hold nothing. Only the
     * words of the order count, not what is said after it. Not "I told him to lie down".
     */
    private fun isToldOrder(text: String): Boolean {
        val told = TOLD_ORDER_RE.find(text) ?: return false
        if (SELF_END_RE.containsMatchIn(text.substring(0, told.range.first)) || NEXT_STATEMENT_RE.containsMatchIn(text.substring(told.range.last + 1))) return false
        return TOLD_OTHERS_RE.containsMatchIn(told.value) || PAST_OR_GENERAL_ORDER_RE.containsMatchIn(text.substring(0, told.range.last + 1))
    }

    /** "Jo said call 111 he's not breathing": the danger follows straight after the told call. Not in a story about the past. */
    private fun isSaidInDanger(input: String, parts: List<Part>, at: Int, prefix: String, after: String): Boolean {
        if (!SAID_RE.containsMatchIn(prefix)) return false
        val rest = after + input.substring(parts[at].end, minOf(input.length, parts[at].end + TARGET_CHARS))
        return EmergencyCall.startsWithDanger(rest) && !LONG_AGO_RE.containsMatchIn(rest)
    }

    /** "The sign says in case of fire call 111": advice on a sign. Not "the sign fell on him, call 111". */
    private fun isOnSign(parts: List<Part>, at: Int, prefix: String): Boolean {
        for (i in at downTo sentenceStart(parts, at)) {
            val text = if (i == at) prefix else parts[i].text
            SIGN_RE.find(text)?.let { return !statesMore(text.substring(it.range.last + 1)) }
            // "the sign says call 111, so call 111"
            if (STATEMENT_RE.containsMatchIn(text) || parts[i].contrast) return false
        }
        return false
    }

    /**
     * General advice: "if he comes back call the police", also with another command between. Any statement of its own between the
     * condition and the call ends it: "if he comes back he'll kill me, call the police".
     */
    private fun isConditional(parts: List<Part>, at: Int, prefix: String): Boolean {
        fun textOf(i: Int) = ownWords(if (i == at) prefix else parts[i].text)
        val from = (at downTo sentenceStart(parts, at)).firstOrNull { CONDITION_RE.containsMatchIn(textOf(it)) } ?: return false
        val condition = textOf(from)
        if (statesMore(condition)) return false
        if (from < at && parts[at].contrast) return false
        var named = from < at && EmergencyCall.namedIn(condition) != null
        for (i in from + 1..at) {
            val text = textOf(i)
            // "if he falls and he's hurt, call 111": still the condition. After "call 111" it is not.
            val states = STATEMENT_RE.containsMatchIn(text)
            if (states && (named || !isJoinedOn(parts, i)) || NEXT_STATEMENT_RE.containsMatchIn(text)) return false
            named = named || i < at && EmergencyCall.namedIn(text) != null
        }
        return true
    }

    /** A statement after the first clause of [text]: "if he comes back he'll kill me". */
    private fun statesMore(text: String): Boolean = NEXT_STATEMENT_RE.containsMatchIn(text.substring(CONDITION_SUBJECT_RE.find(text)?.range?.last?.plus(1) ?: 0))

    /** "call the police if he comes back" and nothing more. */
    private fun isLater(parts: List<Part>, at: Int, after: String): Boolean = LATER_RE.containsMatchIn(after) && parts.drop(at + 1).none { it.text.any(Char::isLetterOrDigit) }

    private fun isOwnSentence(parts: List<Part>, at: Int): Boolean = at > 0 && parts[at].stopped && !parts[at].colon &&
        parts.subList(maxOf(0, at - MAX_PARTS_BACK), at + 1).none { it.colon || EmergencyCall.isTextWork(it.text) && !WRITTEN_RE.containsMatchIn(it.text) || INSTRUCTIONS_RE.containsMatchIn(it.text) }

    /** True when [text] tells what to do: "what to do in a fire", "the steps are …". A call in it is one of the steps. */
    fun isInstructions(text: String): Boolean = INSTRUCTIONS_RE.containsMatchIn(text)

    /** "Note that the bins go out on Tuesday", "make a note: …" */
    fun isKeepRequest(text: String): Boolean = KEEP_RE.containsMatchIn(text) || WRITTEN_RE.containsMatchIn(text)

    /** "Should I lock the door and call 111": the question goes on to the call. */
    private fun isAsked(parts: List<Part>, at: Int): Boolean = at > 0 && isJoinedOn(parts, at) && SHOULD_RE.containsMatchIn(parts[at - 1].text)

    /** "Text Mum: he fell, call an ambulance": the words of a message, in the same sentence. */
    private fun isInMessage(parts: List<Part>, at: Int, prefix: String): Boolean =
        MESSAGE_RE.containsMatchIn(prefix) || (sentenceStart(parts, at) until at).any {
            MESSAGE_RE.containsMatchIn(parts[it].text) && !(parts[it + 1].joined && NO_WORDS_YET_RE.matches(parts[it].text) || isAfterName(parts, it + 1))
        }

    /** "Text Mum, call 111": only the call stands after the name. Not "text Mum, I need an ambulance" or "text Mum: call 111". */
    private fun isAfterName(parts: List<Part>, at: Int): Boolean = at > 0 && !parts[at].colon && SENDS_RE.containsMatchIn(parts[at - 1].text) &&
        NO_WORDS_YET_RE.matches(parts[at - 1].text) && CALL_START_RE.containsMatchIn(parts[at].text)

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
                NO_WORDS_YET_RE.matches(text) && (next.joined || next.stopped || isAfterName(parts, i + 1)) -> Unit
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
        val others = parts.drop(at + 1).take(MAX_PARTS_ON).takeWhile { !isTakeBack(it) }
        if (others.any { isPlainCommand(it.text) } && parts.drop(at + 1).none { isTakeBack(it) && !DONT_RE.containsMatchIn(it.text) }) return null
        if (after.any(RememberTurn::isClearTakeBack)) return input
        val first = after.firstOrNull() ?: return null
        val back = TAKE_BACK_THEN_JOIN_RE.find(first)?.groupValues?.get(1)
        return input.takeIf { back != null && RememberTurn.isClearTakeBack(back) }
    }

    /** "Don't call them.", "No, don't call the police." Not "Don't call him!". */
    fun isNoCall(sentence: String): Boolean = RememberTurn.negatedCommand(sentence)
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
        // "Remember this. I need an ambulance.": there is nothing to name, so the reply is only the call.
        return only(input, target, (others + named.map(QuickIntentRouter::notDoneIn)).filter { it.isNotBlank() }, lines)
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
        .flatMap { piece ->
            val sentences = if (piece.length <= RouterClauses.PASTE_CHARS) listOf(piece) else RememberTurn.sentences(piece).map { it.text }.filter { it.length <= RouterClauses.PASTE_CHARS }.take(MAX_NAMED)
            sentences.flatMap { RouterClauses.split(it.replace(EDGE_JOIN_RE, "").replace(DASH_RE, ". ").trim()) }
        }
        .map { RouterLeads.strip(it).text.replace(EDGE_JOIN_RE, "").replace(EDGE_END_RE, "") }
        .map(::commandAfterStatement)
        .filter { it.contains(' ') && EmergencyCall.namedIn(it) == null && (KEEP_RE.containsMatchIn(it) || !RouterClauses.hasNegation(it) && !NO_COMMAND_RE.containsMatchIn(it)) && isCommand(it) }
        .map { it.replaceFirstChar(Char::lowercase) }
        .distinct().take(MAX_NAMED)

    /** "she's fitting start a stopwatch": the command that starts after a statement or a condition with nothing between them. */
    private fun commandAfterStatement(text: String): String {
        if (!NO_COMMAND_RE.containsMatchIn(text)) return text
        return COMMAND_WORD_RE.findAll(text).take(MAX_NAMED).map { text.substring(it.range.last + 1) }.firstOrNull { !NO_COMMAND_RE.containsMatchIn(it) && isCommand(it) } ?: text
    }

    private fun isCommand(text: String): Boolean = QUESTION_RE.containsMatchIn(text) || SEARCH_RE.containsMatchIn(text) || when (val route = plainRoute(text)) {
        is RouteResult.RegexMatch -> route.intent.intentName != "save_memory" || RouterClauses.isExplicitSave(text) || KEEP_RE.containsMatchIn(text)
        is RouteResult.NeedsSlot, is RouteResult.ClassifierMatch, is RouteResult.Clauses -> true
        is RouteResult.FallThrough -> (route.frame == null || RouterFrames.isMessageForModel(text)) && (RouterClauses.hasHead(text) || OTHER_HEAD_RE.containsMatchIn(text))
    }

    private companion object {
        val CASE = RegexOption.IGNORE_CASE
        const val MAX_TAKE_BACK_WORDS = 5
        const val MAX_PARTS_BACK = 12
        const val MAX_PARTS_ON = 8
        const val MAX_READ = 20
        const val MAX_NAMED = 6
        const val MAX_BARE = 4
        const val TARGET_CHARS = 80
        const val DIGIT_CHARS = 12
        const val REPORT_CHARS = 200
        val SPACE_RE = Regex("""\s+""")
        val CALL_NUMBER_RE = Regex("""^(?:please\s+)?(?:call|ring|dial|phone)\s+(\+?[0-9][0-9 ]{1,18}[0-9])(?:\s+(?:now|please|quick|quickly))*[.!]*$""", CASE)

        const val JOIN_WORD = """(?:and|then|also|plus|but|so|&)"""
        val JOIN_WORD_RE = Regex("""(?:^|[\s,;])$JOIN_WORD(?:\s|$)""", CASE)
        val CONTRAST_RE = Regex("""(?:^|[\s,;])(?:but|so)(?:\s|$)""", CASE)
        val CUT_RE = Regex("""[.,!?;:]+(?:\s+$JOIN_WORD(?=\s))*+\s+|\s[-–—]\s+|\n\s*|\s$JOIN_WORD(?:\s+$JOIN_WORD(?=\s))*+\s+""", CASE)
        val EDGE_JOIN_RE = Regex("""^(?:[\s,.!?;:–—-]|$JOIN_WORD\s)++|(?:\s$JOIN_WORD){1,4}\s*$""", CASE)

        /** "he's choking – text Mum": the words after a dash are a part of their own, as in [CUT_RE]. */
        val DASH_RE = Regex("""\s[-–—]\s""")

        val OTHER_SERVICE_RE = Regex("""^[\s,]*(?:$JOIN_WORD\s+)?${EmergencyCall.SERVICE_WITH_ARTICLE}(?![\w'’])(?=[\s,.!?]*(?:$|$JOIN_WORD\s))""", CASE)

        val EDGE_END_RE = Regex("""(?:[\s,.!?;:–—-]|\s(?:no|actually|wait|sorry)){1,8}$""", CASE)

        const val DIGIT = """(?:[0-9]|zero|oh|nought|one|two|nine)"""
        val NUMBER_END_RE = Regex("""(?:^|\W)$DIGIT$""", CASE)
        val NUMBER_START_RE = Regex("""^$DIGIT(?:\W|$)""", CASE)

        /** A command right after "call an ambulance" with nothing between them. */
        val BARE_COMMAND_RE = Regex(
            """\s(?=(?:(?:turn|switch)\s+(?:on|off|the)|(?:set|start)\s+(?:a|an|the|my)|(?:stop|pause)\s+(?:the|my)|open\s+(?:the|my)|play\s+\S+|""" +
                """add\s+\S+\s+\S+|text\s+\S+|(?:call|ring|phone(?!\s+numbers?\b))\s+\S+|what['’]?s\s+the|(?:un)?lock\s+(?:the|my)|send\s+\S+|remind\s+me|cancel\s+(?:the|my))\b)""",
            CASE,
        )

        const val LEAD = """^(?:(?:please|jandal|hey|ok|okay|and|so|but|well|oh|now|just|can\s+you|could\s+you|would\s+you)[\s,]++)*+"""

        /** "I said call 111" and "I told you to call 111" are the user's own words. */
        val I_SAID_RE = Regex("""$LEAD(?:i|we)(?:['’]?m)?\s+(?:(?:just|already|am)\s+)?(?:said|say|told\s+you|asked\s+you|telling\s+you)\s+(?:to\s+)?""", CASE)

        val YOU_RE = Regex("""^you\s+(?=(?:(?:just|please|go)\s+)?(?:call|ring|phone|dial|get|send)\b)""", CASE)

        /**
         * A condition. Not "if you can hear me" and "if possible", which ask for the call, and not a question ("when will they come").
         */
        val CONDITION_RE = Regex(
            """$LEAD(?:maybe\s+)?(?:if(?!\s+(?:(?:you|anyone|anybody|someone|somebody)(?:\s+(?:can|could|hear|are|is|have|would|there|listening|get|understand|see\s+this|read\s+this)|['’](?:re|s|d))\b|(?:i|we)\s+(?:can|could)\b(?!\s+(?:not|smell|see|hear|find|get|feel))|possible\b|not\b))|""" +
                """when(?!['’]s|s\b|\s+(?:is|are|will|do|does|did|should|can|could|would|was|were)\b)|whenever|unless|until|once|as\s+soon\s+as|as\s+long\s+as|""" +
                """in\s+(?:the\s+)?case(?!\s+you\b)|in\s+an\s+emergency|next\s+time|the\s+(?:next\s+time|moment|minute|second))\b""",
            CASE,
        )

        /** The condition with its first subject and verb: "if he comes", "when my mum is". What is said after it can be a new statement. */
        val CONDITION_SUBJECT_RE = Regex("""^.*?\b(?:if|when|whenever|unless|until|once|as\s+(?:soon|long)\s+as|case(?:\s+of)?|emergency|time|moment|minute|second)\s+(?:(?:my|our|the|his|her|a|an)\s+)?\S+(?:\s+\S+)?""", CASE)

        /** A new statement in words with no stop between: "he'll kill me", "my mum is hurt", "we were scared". */
        val NEXT_STATEMENT_RE = Regex(
            """(?<!\b(?:and|or|that|because|before|after|where|what|who))\s(?:(?:he|she|it|there|someone|somebody|they|we|i)(?:['’](?:s|re|m|ve|ll|d))?|hes|shes|im|theres|theyre|""" +
                """(?:my|our|the|his|her)\s+\S+(?=\s+(?:is|isn|has|hasn|can|cant|are|was|will|won|wont|needs|fell|stopped)\b))\s+\S""",
            CASE,
        )

        val WHEN_RE = Regex("""$LEAD(?:when|once|as\s+soon\s+as)\s+""", CASE)

        /** "When Mum fell she hit her head" tells what happened. */
        val PAST_WHEN_RE = Regex(
            """$LEAD(?:when|once|as\s+soon\s+as)\s+(?:(?:my|our|the|his|her|a|an)\s+)?(?:\S+\s+){1,4}?(?<!\b(?:is|are|be|been|get|gets)\s)(?:got|came|found|woke|went|saw|was|were|had|heard|fell|hit|left|ran|took|ate|drank|cut|broke|bit|said|told|""" +
                """lost|felt|threw|stood|sat|lay|swung|shot|began|did|tried|(?!(?:need|bleed|feed|speed|bed|shed|tired|red|scared|hundred|exceed|succeed)\b)[a-z]{2,}ed)\b""",
            CASE,
        )

        /** The same condition after the call, and nothing after that: "call the police if he comes back". Not "call 111 if you can". */
        val LATER_RE = Regex(
            """^\W*(?:\S+\s+){0,2}?(?:if|when|whenever|once|as\s+soon\s+as)\s+(?:he|she|it|they|this|that|anyone|someone|things?|anything)\s+""" +
                """(?:(?:ever|gets?|starts?)\s+)?(?:comes?\s+(?:back|again|near)|worse|returns?|happens?|rings?|goes\s+off|(?:does|do)\s+(?:it|that)\s+again|(?:\S+\s+){0,2}again)""" +
                """(?:\s+(?:tonight|today|tomorrow|later|again|here|please|thanks))*\W*$""",
            CASE,
        )

        /** After a call: what is happening, why, or how fast. */
        val GO_ON_RE = Regex(
            """^\W*(?:(?:please|just|and|oh|god|no|so|but)[\s,]++)*+(?:(?:i|he|she|it|we|they|there|someone|somebody)(?:['’](?:s|m|re|ve|ll|d))?\s+(?!(?:said|says|told)\b)\S|(?:hes|shes|im|theres|theyre|because|cos|cause)\s|""" +
                """(?:now|help|hurry|quick|quickly)\b|(?!(?:what|who|where|when|how|why|if|which)\b)(?:(?:my|our|the|his|her)\s+)?\S+\s+(?:is|isn['’]?t|has|hasn['’]?t|can['’]?t|won['’]?t|are|fell|needs|stopped)\b)""",
            CASE,
        )

        /** "call 111 is just an example" */
        val ABOUT_RE = Regex("""^\W*(?:is|was|means)\s+(?:just|only|an?|the|my|not|what|how)\b""", CASE)

        private const val ORDER =
            """(?:please\s+|just\s+|always\s+)?(?:don['’]?t|do\s+not|never|run|rest|wait|get|go|stop|stay|call|ring|phone|dial|hurry|leave|lock|lie|sit|stand|drink|take|keep|be|""" +
                """hide|grab|open|close|turn|press|hold|check|put|use|hang|find|send|calm|breathe|look|listen|relax|come|move|tell|ask|give|make|try|start|do|pull|pack)"""
        private const val SIGN = """(?:sign|poster|sticker|notice|billboard|banner|brochure|leaflet)\b(?:\s+\S+){0,5}?\s+(?:says?|said|saying|reads?|reading)"""
        private const val LONG_AGO =
            """(?:yesterday|(?<!\bsince\s)last\s+(?:week|weekend|month|year|term|summer|winter|spring|autumn|time|(?:mon|tues|wednes|thurs|fri|satur|sun)day)|the\s+other\s+(?:day|week|night)|""" +
                """(?:days|weeks|months|years)\s+ago|that\s+time|back\s+then)"""
        private const val TELLS =
            """(?:said|says|say|yelled|yells|shouted|shouts|screamed|screams|whispered|replied|wrote|(?:was|is|were)\s+like|(?:told|tells|asked|asks|advised|warned|taught|yelled\s+at|said\s+to)\s+(?:me|us|him|her|them|everyone|people|the\s+\S+|my\s+\S+))"""

        /** The call itself is told: "he said call 111", "she told me to just call 111". */
        val TOLD_DIRECT_RE = Regex("""\b(?:$TELLS|$SIGN)[\s,:"“'‘]+(?:(?:that|please|just|to|always|(?:i|we|you)\s+(?:should|must|have\s+to|need\s+to|ought\s+to))\s+)*$""", CASE)

        /** Words on a sign, up to where they start. Only advice counts, so "the sign says stop he's hurt" is not only a sign. */
        val SIGN_RE = Regex("""\b$SIGN[\s,:"“'‘]+(?=$|if\b|in\s|for\s|when\b|emergency|danger|see\s|$ORDER\b)""", CASE)

        /** Someone else's order: "my doctor told me to rest". Not "he said run", which can end there, and not "he told me he can't breathe". */
        val TOLD_ORDER_RE = Regex("""\b(?:$TELLS[\s,:"“'‘]+(?:(?:$LONG_AGO|always)\s+)?(?:that\s+)?(?:(?:(?:i|we|you)\s+(?:should|must|have\s+to|need\s+to|ought\s+to)|to|not\s+to)\s+\S))""", CASE)

        /** The whole start of the part: "my mum said", "Jo says to". */
        val SAID_RE = Regex(
            """$LEAD(?!(?:if|when|who|what|why|did|does|the\s+(?:book|story|song|movie|film|show|sign|poster))\b)(?:(?:my|the|our|his|her)\s+)?(?:\S+\s+){1,2}?""" +
                """(?:said|says|yelled|yells|screamed|shouted|told\s+(?:me|us))[\s,:"“'‘]+(?:(?:to|just|please|quick)\s+)*$""",
            CASE,
        )

        val LONG_AGO_RE = Regex("""\b$LONG_AGO\b""", CASE)

        /** Someone else got the order. */
        val TOLD_OTHERS_RE = Regex("""^\S+(?:\s+(?:at|to))?\s+(?:him|her|them|everyone|people|(?:the|my)\s+\S+)\s""", CASE)

        /** The order itself is old or a rule: "last week he told me to", "he told me yesterday to", "they always told us to". */
        val PAST_OR_GENERAL_ORDER_RE = Regex(
            """^\W*(?:and\s+|but\s+)?(?:$LONG_AGO|(?:\S+\s+){0,2}(?:days|weeks|months|years)\s+ago|last\s+night|(?:at|in)\s+(?:school|class))\b|""" +
                """\b(?:always|usually|often)\s+(?:told|tells|tell|asked|asks|ask|said|says|yelled|yells)\b|\btaught\s|\b(?:me|us)\s+(?:$LONG_AGO|always)\s""",
            CASE,
        )

        val SELF_END_RE = Regex("""\b(?:i|we)(?:['’]ve|\s+have)?\s+(?:(?:just|already)\s+)?$""", CASE)

        /** "The plan is to get out", "the sign says get out". Not "the book is on fire". */
        val PLAN_RE = Regex("""\b(?:(?:plan|rule|advice|procedure|drill|policy)\s+(?:is|was)\s+(?:to|that)|(?:rules?|advice|instructions?|policy|book|script)\s+(?:says?|said|reads?))\b""", CASE)

        /** The user says what is happening or what they need now. */
        val STATEMENT_RE = Regex(
            """$LEAD(?:(?:oh|god|help|please|no|quick)[\s,!]++)*+(?:(?:i|he|she|it|we|they|there|someone|somebody)(?:['’](?:s|m|re|ve|ll))?\s+(?!(?:said|says|told)\b)\S|(?:hes|shes|im|theres|theyre)\s|""" +
                """(?:my|our|the|his|her)\s+\S+\s+(?:is|isn|has|hasn|can|are|aren|was|fell|just|won|needs|stopped)\b)""",
            CASE,
        )

        /** "Hey Google, call 111" is said to the phone. It is not a search for the words. */
        private const val NOT_ASSISTANT = """(?!\s*(?:hey|ok|okay)[\s,]+google\b)"""
        val ASSISTANT_RE = Regex("""^\s*(?:hey|ok|okay)[\s,]+google\b[\s,]*""", CASE)
        val SEARCH_RE = Regex("""^$NOT_ASSISTANT$LEAD(?:google|search|look\s+up)\b""", CASE)
        val SEARCH_END_RE = Regex("""^$NOT_ASSISTANT$LEAD(?:google|search(?:\s+(?:for|up|the\s+(?:web|internet)\s+for))?|look\s+up)\s*$""", CASE)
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
            """$LEAD(?:(?:text|message|whatsapp|sms|email|tell|remember|don['’]?t\s+forget|keep\s+in\s+mind|save|jot|record)\s+(?!(?:me|us|him|her|them|this)\b)\S|(?:(?:new|make\s+a|take\s+a|create\s+a|add\s+a|write\s+a)\s+)?(?:note|memo)\b|""" +
                """send\s+.*?\b(?:saying|that|to\s+say)\b|send\s+(?:an?\s+)?(?:text|message|email)\s+to\s+\S+\s+\S+\s+\S)""",
            CASE,
        )

        private const val NO_NAME = """(?:that|to|i|he|she|we|it|they|you|who|saying|say|says|asking|about|if|when|dont|never|not|always|can|could|will|should|please)"""

        /** "Text Sam Wilson", "send Mum a text", "set a reminder for 5pm": what comes next is a new request. */
        val NO_WORDS_YET_RE = Regex(
            """$LEAD(?:(?:text|message|whatsapp|sms|email|tell)\s+(?:(?:my|the|our)\s+)?(?!me\b|us\b)\S+(?:\s+(?!$NO_NAME\b)[^\s'’]+)?|""" +
                """send\s+(?:(?:my|the)\s+)?\S+(?:\s+\S+)?\s+an?\s+(?:text|message|email)|send\s+an?\s+(?:text|message|email)(?:\s+to\s+(?:(?:my|the)\s+)?\S+(?:\s+(?!$NO_NAME\b)\S+)?)?|""" +
                """(?:set|make|take|create|add|write)\s+(?:me\s+)?an?\s+(?:new\s+)?(?:reminder|note|memo)(?:\s+(?:for|at)\s+\S+(?:\s+(?:am|pm|minutes|hours))?)?)$""",
            CASE,
        )

        /** "text Mum call 111": only a name stands before it. */
        val TEXT_THEN_CALL_RE = Regex("""(?<=\w)\s+(?=(?:please\s+)?(?:call|ring|phone|dial)\s)""", CASE)
        val SENDS_RE = Regex("""$LEAD(?:text|message|whatsapp|sms|email|send)\b""", CASE)
        /** A note of what to do: "remember what to do in a fire. Get out. Call 111." */
        val INSTRUCTIONS_RE = Regex("""\b(?:what\s+to\s+do|how\s+to|steps|instructions|rules?|plan|in\s+case|in\s+an?\s+(?:fire|emergency|earthquake|flood))\b""", CASE)
        val EMAIL_RE = Regex("""${LEAD}email\b""", CASE)
        val CALL_START_RE = Regex("""^(?:please\s+)?(?:call|ring|phone|dial)\s""", CASE)
        val MESSAGE_ANYWHERE_RE = Regex("""(?<=\w)\s+(?=(?:text|message|whatsapp|email)\s+\S)""", CASE)

        val SHOULD_RE = Regex("""$LEAD(?:(?:should|do)\s+(?:i|we)|what\s+(?:happens|if))\b""", CASE)

        /** The space before a command word. Not after "to", "can't" or the person who does it: "he won't stop the car", "I told him to open the door". */
        val COMMAND_WORD_RE = Regex(
            """(?<=\w)(?<!\b(?:to|will|can|did|do|does|i|he|she|we|they|you|it|and|the|a|my|not|just))(?<!['’](?:t|ll|d))\s+""" +
                """(?=(?:turn|switch|start|set|stop|play|open|add|text|message|call|ring|phone|lock|unlock|send|share|find|pause|remind|take|record|put|show|google|search|email|navigate)\s+\S)""",
            CASE,
        )

        /** A question that can be asked again. */
        val QUESTION_RE = Regex("""^(?:what|where|who|how|why|when|which|should|is|are|does|do|did|will|can\s+i)(?:['’]s)?\s+\S+\s+\S""", CASE)
        val OTHER_HEAD_RE = Regex("""^(?:share|send|find|show|get|tell|look|check|read|record|take|start|navigate|give)\s+\S""", CASE)
        val CALL_VERBS = setOf("call", "ring", "phone", "dial")
        val NO_CALL_OBJECTS = setOf("them", "it", "that")
        /** A request to save, also with a "don't" in it: "note that I can't eat nuts", "don't forget the bins go out on Tuesday" (#2990). */
        val KEEP_RE = Regex("""^(?:keep\s+in\s+mind|note|save\s+that|(?:don['’]?t|do\s+not)\s+forget(?!\s+(?:it|this|that|me|us)[\s.!]*$))[\s,:]+\S""", CASE)
        val DONT_RE = Regex("""\b(?:don['’]?t|do\s+not|no|nah)\b""", CASE)
        val NOT_CLEAR_END_RE = Regex("""\b(?:oh|god|no|please),?$""", CASE)

        /** "No don't" before the next part: "call 111, no don't, and turn on the torch". */
        val TAKE_BACK_THEN_JOIN_RE = Regex("""^(.{1,40}?)[\s,.!]+(?:and|then)\s""", CASE)

        /** Looks like a command and is said to someone in the room, or says nothing to do. */
        val NO_COMMAND_RE = Regex(
            """^(?:get\s+(?!me\b|rid\b)|go\b|wait|hold|come|look|help|if\b|when\b|unless\b|(?:stop|cancel|leave|do|check|tell|find|show|save)\s+(?:it|that|this|him|her|them|something)\b|never\s+mind|forget\s+(?:it|that|about|(?:the|my|that)\s+(?:music|song|torch|lights?|timer|alarm|text|message|weather|list|call|email|reminder|radio|volume))\b|""" +
                """(?:i|we|he|she|it|they|there|someone|somebody|my|our|his|her)(?:['’]\w+)?\s|(?:hes|shes|im|theres|theyre)\s|(?:can|could|do|did|are)\s+(?:you|anyone|he|she)\s+(?:hear|there|listening|breathing|ok))""",
            CASE,
        )
    }
}
