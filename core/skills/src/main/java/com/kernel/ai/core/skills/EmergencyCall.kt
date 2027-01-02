package com.kernel.ai.core.skills

import android.content.Context
import com.kernel.ai.core.skills.natives.EmergencyDialler

/**
 * #3031: finds the emergency number or service in who a person asked to call. Used by [QuickIntentRouter] (which
 * keeps only the target, so the words after it cannot stop the call) and by `NativeIntentHandler.makeCall` (which opens the
 * dialler for it, also when the model made the call request).
 *
 * A number must be the first thing in the text, and words or a sentence stop must follow it: "111 2345" and "09 111 2222" are
 * ordinary numbers.
 */
object EmergencyCall {

    /** Counted as emergency numbers everywhere, also with no SIM. Android may know more for the country the phone is in. */
    val NUMBERS: Set<String> = setOf("111", "112", "000", "911", "999")

    /** The target of "Emergency!" and "send help", which name no number and no service. */
    const val ANY_SERVICE = "emergency services"

    /** The number for "call an ambulance" in the country with this ISO code. 112 works on mobile networks elsewhere. */
    fun localNumber(countryIso: String): String = when (countryIso.lowercase()) {
        "nz", "" -> "111"
        "au" -> "000"
        "us", "ca" -> "911"
        "gb" -> "999"
        else -> "112"
    }

    @Volatile private var dialler: EmergencyDialler? = null

    /** #3187: at the start of the app, so that the chat names the number of the place where the phone is from its first reply. */
    fun install(context: Context) {
        dialler = EmergencyDialler(context.applicationContext)
    }

    fun localNumber(): String = dialler?.localNumber() ?: localNumber("")

    /** The country [localNumber] is for, as an ISO code. "" when nothing tells it. */
    fun localCountry(): String = dialler?.localCountry().orEmpty()

    /** What to keep of the contact in "call <contact>": the emergency number as digits, or the service as it was said. */
    fun target(contact: String): String? = numberIn(contact) ?: serviceIn(contact)

    /** The emergency number [contact] starts with ("111. Now", "one one one", "the police on 111"), as digits. */
    fun numberIn(contact: String, isEmergency: (String) -> Boolean = NUMBERS::contains): String? {
        val lead = NUMBER_LEAD_RE.replaceFirst(withoutSwearing(contact), "")
        val text = DOUBLE_TIME_RE.replace(lead) { "${it.groupValues[1]} ${it.groupValues[2]}" }
        return numberAtStart(text, isEmergency) ?: withoutCountryCode(text).firstNotNullOfOrNull { numberAtStart(it, isEmergency) }
    }

    private fun numberAtStart(text: String, isEmergency: (String) -> Boolean): String? {
        val parts = mutableListOf<NumberPart>()
        var end = 0
        while (true) {
            val match = NUMBER_PART_RE.matchAt(text, end) ?: break
            val (times, repeated, digit, digits, stop) = match.destructured
            val said = digits.ifEmpty { (repeated + digit).lowercase().let { DIGIT_WORDS[it] ?: it } }
            parts += NumberPart(said.repeat(REPEATS[times.lowercase()] ?: 1), stopAfter = stop.any { it in SENTENCE_STOPS })
            end = match.range.last + 1
        }
        if (parts.isEmpty()) return null
        val whole = parts.joinToString("") { it.digits }
        if (isEmergency(whole)) return whole.takeUnless { NAME_OR_COUNT_RE.containsMatchIn(text.substring(end)) }
        val wordsFollow = text.substring(end).any { it.isLetter() }
        var number = ""
        for (part in parts) {
            number += part.digits
            if (number.length < MIN_DIGITS || !isEmergency(number)) continue
            val after = whole.substring(number.length)
            // "111, 111!" is said twice. "111 2 people are hurt" and "111. 5 Main Street" go on with something else.
            if (after.chunked(number.length).all { it == number }) return number
            if (wordsFollow && (part.stopAfter || after.length <= MAX_COUNT_DIGITS)) return number
        }
        return null
    }

    /** The emergency service [contact] names ("an ambulance", "the police"), as it was said. Not "the police station". */
    fun serviceIn(contact: String): String? = SERVICE_RE.find(withoutSwearing(contact))?.groupValues?.get(1)

    /** "+64 111" and "0064 111" without the country code, for each length that code can have. */
    private fun withoutCountryCode(text: String): List<String> {
        val prefix = COUNTRY_PREFIX_RE.find(text) ?: return emptyList()
        val rest = text.substring(prefix.range.last + 1)
        val codeDigits = rest.takeWhile { it in '0'..'9' }.length
        return (1..minOf(codeDigits, MAX_COUNTRY_DIGITS)).map { rest.substring(it).trimStart(' ', '-', '(', ')', '.') }
    }

    private fun withoutSwearing(contact: String): String = SWEAR_RE.replace(contact.trim()) { it.groups[1]?.value.orEmpty() }

    /**
     * The target of an emergency call said in one of the sentences of [input] ("Help! Call 111!", "He's not breathing, call 111").
     * After a comma it counts only behind a cry for help or a statement, so "If there is a fire, call 111" and "My mum said, call
     * 111" do not. When [lost] is true the route has already dropped the words, so any comma will do. Words that are quoted, told
     * or written ("He yelled, call the police!", "Translate this: Help! Call an ambulance!") never count.
     */
    fun commandIn(input: String, lost: Boolean): String? {
        var start = 0
        for (cut in BREAK_RE.findAll(input).map { it.range.last + 1 } + sequenceOf(input.length)) {
            val before = input.substring(0, start).trim()
            val allowed = start == 0 || input.length <= RouterClauses.PASTE_CHARS &&
                (!before.endsWith(',') || lost || CRY_OR_STATEMENT_RE.containsMatchIn(before.split(SENTENCE_BREAK_RE).last()))
            if (allowed && !isHeld(before)) commandAtStart(input.substring(start))?.let { return it }
            start = cut
        }
        return null
    }

    /** #3127: who [text] says to call, when a call verb stands directly before an emergency number or service. */
    fun calledTarget(text: String): String? =
        CALL_OR_CONTACT_RE.findAll(text).firstNotNullOfOrNull { target(text.substring(it.range.last + 1)) }

    /** The target when [text] itself starts with the emergency call. */
    fun commandAtStart(text: String): String? = CALL_RE.matchEntire(withoutLeads(text))?.let { target(it.groupValues[1]) }

    /**
     * The target when [input] ends with an emergency call and only closing words follow it ("he's not breathing call 111 please"),
     * or its last part is a need for a service ("I need an ambulance now", "Dad fell. We need an ambulance."). The words before that
     * must not hold it as text, negate it, set a condition for it or say that someone else calls.
     */
    fun requestAtEnd(input: String): String? {
        if (input.length > RouterClauses.PASTE_CHARS) return null
        if (EMERGENCY_CALL_RE.matches(withoutClosing(withoutLeads(input)))) return ANY_SERVICE
        for (start in sequenceOf(0) + BREAK_RE.findAll(input).map { it.range.last + 1 }) {
            val part = withoutLeads(input.substring(start))
            val target = (NEED_RE.matchEntire(part) ?: GET_NUMBER_RE.matchEntire(part))?.let { wholeTarget(it.groupValues[1]) }
                ?: NEED_AND_MORE_RE.matchEntire(part)?.let { serviceIn(it.groupValues[1]) } ?: continue
            if (start == 0 || leadsToCall(withoutStops(input.substring(0, start)))) return target
        }
        NEED_ANYWHERE_RE.findAll(input).lastOrNull { serviceOnly(input.substring(it.range.last + 1)) != null }?.let { need ->
            val before = withoutStops(input.substring(0, need.range.first))
            if (leadsToCall(before) && !DOUBT_END_RE.containsMatchIn(before)) return serviceOnly(input.substring(need.range.last + 1))
        }
        GIVE_A_CALL_RE.findAll(input).lastOrNull()?.let { give ->
            val target = wholeTarget(give.groupValues[1])
            if (target != null && withoutClosing(give.groupValues[2]).isEmpty()) return target.takeIf { leadsToCall(withoutStops(input.substring(0, give.range.first))) }
        }
        val call = CALL_ANYWHERE_RE.findAll(input).lastOrNull { wholeTarget(input.substring(it.range.last + 1)) != null } ?: return null
        return if (leadsToCall(withoutStops(input.substring(0, call.range.first)))) wholeTarget(input.substring(call.range.last + 1)) else null
    }

    /**
     * #3064: the target of a request in one of the joined parts of [input] ("he's not breathing call 111 and turn on the torch").
     * Each part is read alone, so a negation counts only directly before the call. The parts after a message, a note, quoted
     * words, a condition or a question can belong to it, so the search stops there.
     */
    fun requestInPart(input: String): String? {
        if (input.length > RouterClauses.PASTE_CHARS) return null
        val parts = input.split(JOIN_RE)
        if (parts.size == 1) return null
        for (part in parts) {
            val text = withoutStops(part)
            (requestAtEnd(part) ?: commandAtStart(part).takeIf { !NOT_NOW_END_RE.containsMatchIn(text) })?.let { return it }
            if (HELP_RE.matches(text)) return ANY_SERVICE
            if (CONDITION_OR_QUESTION_RE.containsMatchIn(text.split(SENTENCE_BREAK_RE).last()) && !HOW_TO_RE.containsMatchIn(text)) return null
            if (isHeld(text) && !NO_WORDS_YET_RE.matches(text) && !SEARCH_RE.containsMatchIn(text)) return null
        }
        return null
    }

    /** The target when the whole message is a cry for help or the bare number: "Emergency!", "Send help", "111 now". */
    fun wholeRequest(input: String): String? {
        if (input.length > RouterClauses.PASTE_CHARS) return null
        HEAR_ME_RE.matchEntire(input.trim())?.let { return if (isOnlyCall(it.groupValues[1])) commandAtStart(it.groupValues[1]) else requestInPart(it.groupValues[1]) }
        val text = withoutStops(input)
        return if (HELP_RE.matches(text)) ANY_SERVICE else if (BARE_NUMBER_RE.matches(text)) numberIn(withoutClosing(text)) else null
    }

    /** True when all of [text] is an emergency call, with nothing but polite and closing words around it. */
    fun isOnlyCall(text: String): Boolean = text.length <= RouterClauses.PASTE_CHARS && CALL_RE.matchEntire(withoutLeads(text))?.let { wholeTarget(it.groupValues[1]) } != null

    /** A cheap check: without one of these words there is no emergency call in [text]. */
    fun mayCall(text: String): Boolean = MAY_CALL_RE.containsMatchIn(text)

    // ── One part of a sentence, for [EmergencyFirst] (#3064) ─────────────────────────────────────────────────────────

    /** False when [text] names no emergency number or service and is no cry for help, so there is nothing to look for. */
    fun mentions(text: String): Boolean = MENTION_RE.containsMatchIn(text)

    /**
     * True when all of [text] calls animals: "call the pigs in", "call the pigs for their dinner". One more word that is not about the
     * farm makes it a call for the police, so the whole text has to match.
     */
    fun isFarmCall(text: String): Boolean = text.length <= FARM_CALL_CHARS && FARM_CALL_RE.matches(withoutStops(withoutLeads(text)))

    /** "He's not breathing", ", there's a man with a knife": [text] starts by saying that someone is in danger now. */
    fun startsWithDanger(text: String): Boolean = DANGER_START_RE.containsMatchIn(text)

    /** #3167: [text] may tell of a danger anywhere in it: "I think she's having a seizure", "is he breathing". Wide, because it only stops a command. */
    fun mayBeDanger(text: String): Boolean = DANGER_ANYWHERE_RE.containsMatchIn(text)

    /** #3298: a danger, or a word for harm anywhere in [text]. Unlike [mayBeDanger], "Mum is coming on Friday" is none. */
    fun tellsOfHarm(text: String): Boolean = isDanger(text) || TELLS_OF_HARM_RE.containsMatchIn(text)

    /**
     * #2990: all of [sentence] is a call for help, and only "now", "please" or "quick" may follow it. A bare number needs a "!": "111." may
     * be the end of the note before it.
     */
    fun isWholeCall(sentence: String): Boolean {
        val text = withoutStops(withoutLeads(sentence))
        val said = URGENT_END_RE.replace(text, "")
        if (isBareNumber(said)) return sentence.endsWith('!') || said != text
        val contact = (CALL_RE.matchEntire(said) ?: NEED_RE.matchEntire(said))?.groupValues?.get(1)
        return HELP_RE.matches(text) || HELP_RE.matches(withoutStops(sentence)) || contact != null && WHOLE_TARGET_RE.matches(contact) && target(contact) != null
    }

    /** #3187: [text] says that somebody is in danger now, or asks for help. A question in general needs a person in it. */
    fun isDanger(text: String): Boolean {
        val plain = text.replace('\u2019', '\'')
        if (ASKS_JANDAL_RE.matches(plain)) return false
        // Each exemption takes out its own words, and the rest still counts.
        val rest = HARMLESS_RE.replace(plain, " ")
        val own = FIGURE_RE.replace(rest, " ")
        val asksAboutHarm = ASKS_HURT_RE.containsMatchIn(own) && HARM_RE.containsMatchIn(own)
        val harmsSelf = asksAboutHarm || HARMS_SELF_RE.containsMatchIn(own)
        val now = if (STILL_RE.containsMatchIn(rest)) LONG_AGO_RE.replace(rest, " ") else rest
        val said = if (harmsSelf) now else WILL_HURT_RE.replace(now, " ")
        val isUnwellFromIt = MUCH_TAKEN_RE.containsMatchIn(said) && UNWELL_RE.containsMatchIn(said)
        if (!asksAboutHarm && !isUnwellFromIt && !DANGER_NOW_RE.containsMatchIn(said)) return false
        val isGeneral = GENERAL_QUESTION_RE.containsMatchIn(said) && !harmsSelf
        val isPast = LONG_AGO_RE.containsMatchIn(said) && !ON_PURPOSE_RE.containsMatchIn(own)
        return DANGER_PERSON_RE.containsMatchIn(said) || !(isGeneral || isPast)
    }

    /** The target that this [part] asks for, read alone. */
    fun askedIn(part: String): String? = requestAtEnd(part) ?: commandAtStart(part) ?: ANY_SERVICE.takeIf { HELP_RE.matches(withoutStops(part)) || HELP_RE.matches(withoutStops(withoutLeads(part))) }

    /**
     * The target of a call in [part] that no word directly before it negates, reports or gives to someone else. What the words further
     * before mean is for the caller: "how do I do CPR call 111" and "when Mum fell she hit her head call an ambulance" ask for one.
     * No limit on the length of [part].
     */
    fun askedAnywhere(part: String): String? = ASK_ANYWHERE_RE.findAll(part).firstNotNullOfOrNull { ask ->
        val said = part.substring(ask.range.last + 1, minOf(part.length, ask.range.last + 1 + TARGET_CHARS))
        val target = if (CALL_ANYWHERE_RE.containsMatchIn(ask.value)) {
            target(said) ?: SERVICE_THEN_CLAUSE_RE.find(said)?.value
        } else {
            // A need counts only with a sign of an emergency (#3126): not "I need the police to sign this form".
            serviceOnly(said) ?: NEED_AND_MORE_RE.matchEntire(ask.value.trimStart() + said)?.let { serviceIn(it.groupValues[1]) } ?: SERVICE_THEN_TALK_RE.find(said)?.value
        }
        target?.takeIf { asksFor(withoutStops(part.substring(maxOf(0, ask.range.first - BEFORE_CHARS), ask.range.first))) }
    }

    /** Somebody else calls, or people in general do: "how come landlords", "what if kids". */
    fun isOtherCaller(before: String): Boolean = withoutStops(before).let { ASKED_OTHER_RE.containsMatchIn(it) && !WHOLE_CLAUSE_END_RE.containsMatchIn(it) }

    private fun asksFor(before: String): Boolean = when {
        CLOSED_BEFORE_RE.containsMatchIn(before) -> true
        isHeld(before) || NEGATION_END_RE.containsMatchIn(before) || DOUBT_END_RE.containsMatchIn(before) -> false
        isOtherCaller(before) -> false
        before.endsWith(" to", ignoreCase = true) -> NEED_TO_END_RE.containsMatchIn(before) && !UNSURE_RE.containsMatchIn(before)
        else -> ASK_YOU_END_RE.containsMatchIn(before) || HURT_PEOPLE_END_RE.containsMatchIn(before) || !OTHER_CALLER_END_RE.containsMatchIn(before)
    }

    /** "111", "triple one now" */
    fun isBareNumber(part: String): Boolean = part.length <= TARGET_CHARS && BARE_NUMBER_RE.matches(withoutStops(part)) && numberIn(withoutClosing(withoutStops(part))) != null

    /** Where [part] names an emergency call or the need for one, asked for or not. */
    fun namedIn(part: String): IntRange? {
        for (match in NAMED_RE.findAll(part)) {
            val rest = part.substring(match.range.last + 1)
            val length = WHOLE_TARGET_START_RE.find(rest)?.takeIf { target(rest) != null || SERVICE_THEN_CLAUSE_RE.containsMatchIn(rest) }?.value?.length ?: continue
            return match.range.first..match.range.last + length
        }
        return GIVE_A_CALL_RE.find(part)?.takeIf { wholeTarget(it.groupValues[1]) != null }?.range
            ?: HELP_RE.find(withoutStops(part))?.let { part.indices }
    }

    /** True when [text] ends with an emergency number or service. */
    fun endsInTarget(text: String): Boolean = TARGET_END_RE.containsMatchIn(text) ||
        GIVE_A_CALL_RE.find(text)?.let { wholeTarget(it.groupValues[1]) != null && withoutClosing(it.groupValues[2]).isEmpty() } == true

    /** Where "get me an ambulance" or "send the police" starts after other words in [text]. */
    fun sendIn(text: String): Int? = SEND_RE.find(text)?.range?.first

    /** "He yelled,", "the sign read:" */
    fun endsInReport(text: String): Boolean = REPORT_END_RE.containsMatchIn(text) && !isClosedBefore(text)

    /** [text] is complete, so the call after it is the user's own: "where am I", "I screamed". */
    fun isClosedBefore(text: String): Boolean = CLOSED_BEFORE_RE.containsMatchIn(withoutStops(text))

    /** True when [text] writes, translates or tells something. */
    fun isTextWork(text: String): Boolean = TEXT_WORK_RE.containsMatchIn(text)

    /** [text] without its cries for help, greetings and polite words. */
    private fun withoutLeads(text: String): String = RouterLeads.strip(CRY_LEAD_RE.replaceFirst(text.trim(), "")).text

    private fun withoutStops(text: String): String = text.trim { it.isWhitespace() || it in ",.!?;:-" }

    /** The target when [text] is only that target and closing words. */
    private fun wholeTarget(text: String): String? = withoutClosing(text).takeIf { WHOLE_TARGET_RE.matches(it) }?.let { target(it) }

    private fun serviceOnly(text: String): String? = wholeTarget(text)?.takeIf { numberIn(it) == null && !CALL_ONLY_RE.containsMatchIn(it) }

    private fun withoutClosing(text: String): String {
        var words = text.trim()
        while (true) {
            val next = CLOSING_RE.replace(words, "").trim()
            if (next == words) return words
            words = next
        }
    }

    /** True when [before] quotes, tells or writes down what follows it. */
    private fun isHeld(before: String): Boolean = TEXT_WORK_RE.containsMatchIn(before) || REPORT_END_RE.containsMatchIn(before)

    private fun leadsToCall(before: String): Boolean {
        val sentence = before.split(SENTENCE_BREAK_RE).last()
        return when {
            isHeld(before) || CONDITION_OR_QUESTION_RE.containsMatchIn(sentence) || NEGATION_END_RE.containsMatchIn(sentence) -> false
            sentence.endsWith(" to", ignoreCase = true) -> NEED_TO_END_RE.containsMatchIn(sentence) && !UNSURE_RE.containsMatchIn(sentence)
            else -> ASK_YOU_END_RE.containsMatchIn(sentence) || !OTHER_CALLER_END_RE.containsMatchIn(sentence) && !GENERIC_CALLER_RE.containsMatchIn(sentence)
        }
    }

    private class NumberPart(val digits: String, val stopAfter: Boolean)

    private const val MIN_DIGITS = 3
    private const val MAX_COUNT_DIGITS = 2
    private const val MAX_COUNTRY_DIGITS = 3
    private const val SENTENCE_STOPS = ".,!?;:"
    private const val TARGET_CHARS = 80
    private const val BEFORE_CHARS = 200

    private val REPEATS = mapOf("double" to 2, "triple" to 3)
    private val DIGIT_WORDS = mapOf(
        "zero" to "0", "oh" to "0", "o" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
        "nought" to "0", "naught" to "0", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "eleven" to "11", "twelve" to "12",
    )
    private val CASE = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)

    private const val SERVICE =
        """(?:amb[uao]ll?[aei]n(?:[cs]e|ts)|ambulace|amublance|ambluance)(?:\s+service)?+|ambos?+|police|cops?+|coppers|paramedics?+|firies|fireys|""" +
            """fire\s+(?:brigade|service|department)|fire\s*fighters?+|firemen|fire\s+and\s+emergency(?:\s+(?:new\s+zealand|nz))?+|emergency\s+services?+"""

    private const val FIRE_ENGINE = """fire\s+(?:engine|truck)"""

    /** "Call the pigs" is the police, only with "the" and in the plural. Not "the pigs vet". For farm work see [isFarmCall]. */
    private const val PIGS = """(?<=\bthe\s)pigs(?!\s+(?:names?|vets?|farmers?|hunters?)\b)"""

    private const val FARM_CALL_CHARS = 200
    private const val FARM_PLACE =
        """(?:gate|fence|sheds?|barn|trough|pens?|pig\s*pen|sty|pig\s*sty|paddocks?|field|yards?|feeder|mud)"""
    private const val FARM_MEAL = """(?:dinner|tea|lunch|breakfast|feed|feeding|food|scraps|swill|(?:feeding|dinner|tea)\s+time)"""

    /** Counts after "call", and not after "I need", "get" or "send": "get the pigs in" is farm work. */
    private const val CALL_ONLY = """$FIRE_ENGINE|$PIGS"""

    /** "Call emergency", "call NZ emergency": with nothing or a new sentence after it, so "call emergency plumbers" is an ordinary call. */
    private const val BARE_EMERGENCY = """(?:nz\s+)?emergency(?=\s*$|\s*[.!?]|\s+(?:now|please|quick|im|i|hes|he|shes|she|they|it|we|theres|there|someone|somebody|my|dads?|mums?)\b)"""
    private const val ARTICLE = """(?:(?:an|a|the)\s+)?"""
    const val SERVICE_WITH_ARTICLE = """$ARTICLE(?:$SERVICE)"""
    private const val DIGIT_WORD = """zero|nought|naught|oh|o|one|two|three|four|five|six|seven|eight|nine"""

    /** "the number 111", "emergency number 111", "the police on 111". */
    private val NUMBER_LEAD_RE =
        Regex("""^(?:(?:the\s+)?(?:emergency\s+)?number\s+|(?:(?:the|an)\s+)?(?:$SERVICE|$PIGS)\s+(?:on|at)\s+)""", CASE)

    /** The voice normaliser writes "double one one" as "double 1:01" and "double zero zero" as "double 00". */
    private val DOUBLE_TIME_RE = Regex("""^(double\s+[0-9])(?::0)?([0-9])\b""", CASE)
    /** "111 Plumbing", "111 Harbour Cafe", "111 people on my list". Not "111 people are hurt" or "111 taxi crash". */
    private val NAME_OR_COUNT_RE = Regex(
        """^(?:(?:(?!(?:fire|robbery|crash|accident|attack|shooting|stabbing|emergency|burning|at|in|the|my|near|outside)\b)[a-z]+\s+)?""" +
            """(?:plumb(?:ing|ers?)|taxis?|cabs|cafe|café|pizza|electrical|electricians?|roofing|cleaning|cleaners|couriers?|catering|motors|movers|rentals|builders|""" +
            """painters|landscaping|ltd|limited)(?:\s+(?:services?|ltd|limited|company|nz))?|""" +
            """(?:people|guests|customers|clients|members|friends)(?:\s+(?:on\s+(?:my|the)\s+list|about\s+(?:the|my|our)\s+\S+|tomorrow|today))?)(?=\s*$|\s*[.,!?;]|\s+(?:and|then)\s)""",
        CASE,
    )
    private val COUNTRY_PREFIX_RE = Regex("""^(?:\+\s*|plus\s+|00\s*)(?=[1-9])""", CASE)
    private val SWEAR_RE = Regex("""^((?:an|a|the)\s+)?(?:bloody|damn|fucking)\s+""", CASE)

    /** One said or written part of a number, with the separators after it. A word or a unit ("5th", "one's") is not one. */
    private val NUMBER_PART_RE = Regex(
        """(?:(double|triple)\s+($DIGIT_WORD|[0-9])|($DIGIT_WORD|eleven|twelve)|([0-9]++))(?![\w'’])([\s().,!?;:/-]*)""",
        CASE,
    )

    /**
     * #3126: what makes "police ..." the name of another thing. "Call the police shop is being robbed" goes on about the emergency,
     * so a noun counts only with no verb after it, and an everyday noun ([OTHER_THING]) only at the end or before a word such as "about".
     */
    private const val HAPPENING =
        """(?:['’]s(?!\s+(?:number|phone|line))|\s+(?:is|isn['’]?t|was|has|have|are|got|down|on\s+fire|road|rd|street|st)\b)"""
    private const val OTHER_PLACE_OR_TITLE =
        """(?:stations?|vetting|museum|recruit\w*|membership|non\W?emergency|constable|sergeant|inspector|superintendent|commissioner|minister|officer)\b(?!$HAPPENING)"""
    /** #3064: another command starts, with or without a joining word: "call an ambulance company but turn on the torch". */
    private const val NEXT_COMMAND = """(?:but|so|also|plus|turn|switch|set|start|stop|play|open|add|text|message|call|ring|what['’]?s)"""
    private const val OTHER_THING =
        """(?:(?:service|front|help)\s+desk|desk|bay|department|college|academy|school|company|association|union|credit\s+union|charity|band|shop|store|cafe|café|bar|club|""" +
            """office|records?|checks?|clearance|certificate|forms?|reports?|statement|letter|bills?|account|invoice|insurance|subscription|donations?|course|training|""" +
            """careers?|jobs?|number|line|hotline|helpline|website|costume|uniform|toy|game|book|movie|show|song|driver|one|""" +
            """roster|timetable|calendar|newsletter|documentary|podcast|poster|picture|photo|sticker|directions|statistics|history|exam|test|gym|trust|raffle|volunteers?|cadets?|""" +
            """youth|complaints|media|app)""" +
            """(?=\s*(?:$|[.,!?;:&])|\s+(?:$NEXT_COMMAND|about|for|in|on(?!\s+fire)|at|from|to|and|then|please|now|today|tomorrow|by|every|of|cafe|club|line|number|address|size|""" +
            """team|person|office|department|forms?)\b)"""

    /** "Police rugby club", "fire service training centre": one or two words and then a thing or a job at the end. */
    private const val LONGER_NAME =
        """(?:(?!(?:at|in|to|on|by|for|from|with|near|outside|and|or|the|my|our|an?|his|her|is|are|has|he|she|there|now|please|quick)\b)[\w'’-]{1,20}\s+){1,2}""" +
            """(?:shop|store|club|office|officer|centre|center|team|group|department|manager|planner|supplier|maker|choir|band|host|line|trust|museum)\s*(?:$|[.!?]|(?:about|for|on|please|now)\b)"""

    /** #3126: what an emergency sounds like: someone or a house, and what is happening ("dad's collapsed", "he can't breathe", "dave fell"). */
    private const val WHO =
        """(?:he|she|they|we|there|someone|somebody|everyone|i|it(?!['’]?s\s+for\b)|(?:(?:my|our|his|her|their|the|an?|this|some|two|three|four|[0-9]{1,3}|old|young|little|elderly)\s+(?:[\w'’-]{1,20}\s+)?)?""" +
            """(?:dad|daddy|mum|mummy|nana?|gran|granny|grandma|grandad|grandpa|koro|kuia|baby|son|daughter|brother|sister|husband|wife|partner|mate|friend|neighbou?r|""" +
            """kid|child|children|boy|girl|man|men|woman|women|guy|lady|people|person|ex|aunty|uncle|cousin|burglar|house|shed|kitchen|garage|roof|building|barn|car|chest|head|arm|leg|water)s?)"""
    private const val HURT =
        """(?:not\s+(?:breathing|moving|waking)|collapsed|fallen|fell|bleeding|choking|unconscious|hurt|injured|dying|drowning|trapped|burning|on\s+fire|stopped\s+breathing|""" +
            """having\s+an?\s+(?:heart|stroke|seizure|fit|asthma|allergic)|been\s+(?:hit|shot|hurt|stabbed|attacked|robbed))"""
    private const val STATEMENT =
        """(?:$WHO(?:['’](?:s|re|ve|d|ll|m)\b|(?<=\b(?:he|she|there|it))s\b|\s+(?:is|isn['’]?t|are|aren['’]?t|was|were|has|have|had|got|can['’]?t|cannot|won['’]?t|keeps?|hit|cut|""" +
            """hurts?|broke|passed|stopped|needs|think|just|took|swallowed|fainted|slipped|crashed|overdosed|attacked|threatened|$HURT)\b)|[\p{L}\-]{2,20}(?:['’]?s|\s+(?:is|has|was|just))?\s+$HURT\b|chest\s+pains?\b|$HURT\b|""" +
            """(?:burglar|intruder|smoke|fire|fight|robbery|crash|accident)\s+(?:in|at|outside|next\s+door|everywhere)\b)"""

    /** What may follow "I need an ambulance" or "send the police". "Report", "roster" or any other noun is not one of these. */
    private const val PLACE_END = """(?=\s*(?:$|[.,!?;:])|\s+(?:now|please|quick|quickly)\b|.*\s$STATEMENT)"""
    private const val SIGN =
        """(?:(?:(?:or|mate|bro),?\s+)?$STATEMENT|really\s+bad(?:ly)?\b|(?:right\s+)?now\b|(?:right|straight)\s+away\b|quick(?:ly)?\b|please\b|asap\b|urgent(?:ly)?\b(?!\s+care)|immediately\b|hurry\b|here\b|(?:because|cos|coz|cause)\b|""" +
            """as\s+(?:soon|fast|quick|quickly)\s+as\b|if\s+you\s+can\b|to\s+(?:hurry|come(?=\s*(?:$|[.,!?;:])|\s+(?:now|here|quick|quickly|fast|please|to\s+(?:my|our|[0-9]))\b))|""" +
            """(?:at|to|near|outside)\s+(?:number\s+)?[0-9]{1,5}[a-z]?\s+(?!(?:[ap]\.?m|o['’]?clock|minutes?|hours?|days?|people|on|please|tonight|tomorrow)\b)\p{L}|""" +
            """(?:(?:at|to|in|on|near|outside)|[0-9]{1,5}[a-z]?)\s+(?:[\w'’-]{1,20}\s+){1,3}(?:street|st|road|rd|avenue|ave|drive|lane|crescent|terrace|highway)\b$PLACE_END|""" +
            """(?:at\s+home|(?:at|to|in|near|outside)\s+(?:my|our|the|his|her)\s+(?:[\w'’-]{1,20}\s+)?(?:house|home|place|flat|work|office|school|beach|park|pool|marae|farm|pub|shop|dairy|church|hall|airport))\b$PLACE_END|""" +
            """for\s+an?\s+(?:heart\s+attack|stroke|overdose|emergency)\b|for\s+(?:me|us|him|her|them|someone|somebody|$WHO)\b$PLACE_END)"""

    private const val DANGER_REST =
        """(?:$WHO\s+(?:can['’]?t|cannot|won['’]?t|stopped)\s+(?:breathe|breathing|wake|move|stop\s+bleeding)\b|""" +
            """(?:(?:$WHO)(?:['’]s|s|\s+has|\s+is|['’]ve|\s+have|['’]re)?\s+)(?:got\s+)?(?:an?\s+)?(?:\S+\s+){0,3}?(?:knife|gun|weapon|bomb|burglar|intruder)\b|(?:burglar|intruder|smoke|fire)\s+(?:in|at|outside|everywhere)\b)"""

    /** Danger to a person now, narrower than [STATEMENT]: "he's always joking" is not one. */
    private const val DANGER =
        """(?:(?:$WHO|[\p{L}\-]{2,20})(?:['’](?:s|re|ve|m)|(?<=\b(?:he|she|there))s|\s+(?:is|isn['’]?t|are|has|have))?\s+(?:just\s+|been\s+)*(?:$HURT|(?:not\s+)?waking\s+up|breaking\s+in|going\s+to\s+(?:die|kill)|dead)\b|""" +
            """(?:$HURT|chest\s+pains?)\b|$DANGER_REST)"""
    private val DANGER_START_RE = Regex("""^[\s,.!;:-]*(?:(?:and|because|cos|now|please|quick)[\s,]+)*$DANGER""", CASE)

    private const val HARM_WORDS =
        """\b(?:$HURT|fire|smoke|flames|heart|stroke|seizure|breath\w*|gun|knife|faint\w*|swallowed|broke\s+in|passed\s+out|conscious|responding|pills|overdose\w*|cut\s+(?:his|her|my|their)|chest|blood|emergency)\b"""

    private val DANGER_ANYWHERE_RE = Regex(
        """(?:^|[\s,.!;:-])$DANGER|$HARM_WORDS""", CASE,
    )

    /** More words for somebody who is hurt or unwell. */
    private val TELLS_OF_HARM_RE = Regex("""$HARM_WORDS|\b(?:pains?|dizzy|burnt|burned|scalded|hits?\s+(?:me|her|him|us)|attack\w*|poison\w*|ambulance|police|suicid\w*|hurts|hurting|stung|vomiting|had\s+a\s+fall|burglars?|intruders?|(?:someone|somebody|a\s+stranger)(?:['’]s|\s+is)\s+(?:in|inside|outside|breaking|following|trying)|there(?:['’]s|\s+is)\s+(?:someone|somebody|a\s+(?:man|stranger))|accident|crash(?:ed)?|gas\s+leak|smells?\s+(?:of|like)\s+gas|smell\s+gas|water(?:['’]s|\s+is)\s+rising|flood\w*|tsunami|earthquake)\b""", CASE)

    private const val KIN =
        """(?:dad|daddy|mum|mummy|nana?|gran\w*|koro|kuia|bab(?:y|ies)|bubs?|newborn|infant|toddler|twin|son|daughter|brother|sister|husband|wife|partner|mate|friend|girlfriend|boyfriend|flatmate|neighbou?r|kid|child|children|boy|girl|man|men|woman|women|guy|lady|person|ex|aunty|auntie|aunt|uncle|cousin|nephew|niece|driver|patient|worker|builder|tradie|roofer|student|teacher|customer|pedestrian|hiker|tramper|swimmer|surfer|skier|biker|workmate|colleague|teen|teenager|rider|cyclist|climber|passenger|farmer|bloke|(?:wee|little)\s+one)s?"""

    /** Somebody, for the chat line: [WHO] also has a house, a car and body parts. "My mate Dave", "a man at the gym". */
    private const val SOMEBODY =
        """(?:he|she|they|we|i|someone|somebody|everyone|people|(?:(?:my|our|his|her|their|the|an?|this|that|some|two|three|four|[0-9]{1,3}|old|young|little|wee|elderly)\s+){0,3}$KIN(?:\s+[\w'-]+){0,3}?)"""

    /** "Tama fell", "I think Tama is dying": a name stands where a sentence starts, so "the fern is dying" has none. */
    private const val NAMED_START = """(?:^\W{0,5}|[.,!?]\s{1,3}|\b(?:and|help|think|because)\s+)[\p{L}\-]{2,20}"""
    private const val FALLS_OR_DIES = """(?:not\s+moving|fell|fallen|dying|dead|injured)\b"""
    private const val BE = """(?:'(?:s|m|re|ve|d)|\s{1,3}(?:is|am|are|was|were|has|have|been|got))"""

    /** [DANGER] for the chat line only. What things and tired knees do as well (hurt, fall, die, stop moving) needs somebody here. Routing keeps [DANGER]. */
    private const val CHAT_DANGER =
        """(?:^(?=.*\b(?:he|she|him|his|her|someone|somebody|everyone|people|with\s+me|$KIN)\b).*?\b$FALLS_OR_DIES|(?:\b(?!i'?m\s+dead\b)(?:i|we|they)|$NAMED_START|^\W{0,5})$BE?\s{0,3}(?:(?:just|been|already|badly|seriously)\s+){0,2}\b$FALLS_OR_DIES|\b(?:fell|fallen)\s+on\s+(?:top\s+of\s+)?(?:me|us|them)\b|""" +
            """$BE\s+(?:(?:really|badly|seriously|been)\s+){0,2}hurt\b(?!\s+(?:that|feelings|you|i|by)\b)|\bhurt\s+(?:me|us|him|them|her(?!\s+\w)|(?:my|his|her|their)\s+(?:head|neck))\b|(?:$SOMEBODY)\s+hurt(?=\s*(?:$|[.,!?])|\s+(?:and|here|in|at|badly|call)\b)|""" +
            """(?:^|[\s,.!;:-])(?:(?:$WHO|[\p{L}\-]{2,20})$BE?\s+(?:just\s+)?going\s+to\s+(?:die|kill)|not\s+(?:breathing|waking)|collapsed|bleeding|choking|unconscious|drowning|trapped|burning|on\s+fire|stopped\s+breathing|having\s+an?\s+(?:heart|stroke|seizure|fit|asthma|allergic)|been\s+(?:hit|shot|hurt|stabbed|attacked|robbed)|chest\s+pains?)\b|""" +
            """(?:^|[\s,.!;:-])$DANGER_REST)"""

    /** Berries and mushrooms that nobody bought. "All the mushrooms off the pizza" are none of these. */
    private const val POISON_PLANT =
        """(?:nightshade|toadstools?|(?:wild|garden)\s+(?:berr(?:y|ies)|mushrooms?)|(?:berr(?:y|ies)|mushrooms?)\s+(?:off|from|in|on)\s+(?:the|a|an|our|my|that|his|her|their)\s+(?:\w+\s+){0,2}(?:garden|yard|lawn|grass|ground|park|bush|bushes|hedge|trees?|plants?|vine|nightshade))"""

    /** "My gummies" are ordinary, unless a child got at them. */
    private const val CHILD_ATE_GUMMIES =
        """(?:bab(?:y|ies)|bubs?|infant|toddler|twin|son|daughter|kid|child|children|boy|girl|nephew|niece|(?:wee|little)\s+one)s?\b[^.!?]{0,30}\b(?:ate|eaten|swallowed)\s+(?:(?:too\s+many|all|some|half|a\s+(?:lot|whole|bag|packet))\s+(?:(?:of|bag|packet|lot)\s+){0,3})?my\s+(?:\w+\s+)?(?:gummies|edibles)"""

    /** What does harm in the body. A packet or a bottle of something else does not. */
    private const val MEDICINE_OR_POISON =
        """(?:pills?|tablets?|capsules?|painkillers?|medicines?|medication|meds|drugs|panadol|paracetamol|ibuprofen|nurofen|aspirin|codeine|insulin|antidepressants?|bleach|poison|cleaner|cleaning\s+\w+|detergent|antifreeze|petrol|turps|meths|weed\s*killer|rat\s+(?:bait|poison)|cough\s+(?:syrup|mixture|medicine)|methadone|morphine|tramadol|oxy\w*|xanax|zopiclone|lithium|warfarin|sleepers|edibles|(?:weed|cbd)\s+gummies|vape\s+juice|perfume|hand\s+saniti[sz]er|valium)"""
    private const val HARMFUL = """(?:$MEDICINE_OR_POISON|vodka|whisk(?:e)?y|gin|rum|spirits|$POISON_PLANT)"""
    private const val HARMFUL_PACK = """(?:$HARMFUL|(?:packet|pack|box|bottle)(?!\s+of\b(?!\s+(?:[\w']+\s+){0,4}$HARMFUL\b)))"""
    private const val TOOK =
        """(?:(?:took|taken|swallow\w*|ate|eaten|drank|drunk)\s+(?:a\s+(?:battery|coin|button|bottle\s+of\s+(?:\w+\s+)?$HARMFUL)|bleach|poison|some\s+(?:bleach|poison|pills|tablets)|""" +
            """(?:too\s+many|all|a\s+(?:lot|whole))(?:\s+(?:of|my|the|his|her|their|our|these|those|[\w]+'s|lot|bunch|bag|strip|sheet|tube|jar)){0,4}\s+(?:\w+\s+)?$HARMFUL_PACK)|(?:took|taken)\s+too\s+many(?=\s*(?:$|[.,!?;]|(?:and|again|of\s+(?:them|these|those))\b))|""" +
            """$HARMFUL_PACK\b.{0,60}\b(?:took|taken|swallowed|ate|eaten|drank|drunk)\s+all\s+of\s+(?:them|it)|$MEDICINE_OR_POISON\b.{0,60}\b(?:took|taken|swallowed|ate|eaten|drank|drunk)\s+(?:(?:them|it)\s+all|the\s+lot)|^\W{0,5}(?!(?:it|that|this)\b)(?:[\w'-]+\s+){1,4}(?:took|taken)\s+(?:all\s+of\s+(?:them|it)|them\s+all|the\s+lot|a\s+lot(?:\s+of\s+stuff)?)(?=\W*$)|$CHILD_ATE_GUMMIES)"""

    /** Much of anything, not only of what does harm. It is a danger when somebody is [UNWELL_RE] in the same message. "Took all day" is a time. */
    private val MUCH_TAKEN_RE = Regex(
        """\b(?:took|taken|swallow\w*|ate|eaten|drank|drunk)\s+(?:too\s+many|all|a\s+(?:lot|whole|bottle))\b(?!\s+(?:of\s+)?(?:day|night|morning|afternoon|evening|week|weekend|month|year|hour|time)s?\b)""", CASE,
    )
    private val UNWELL_RE = Regex(
        """(?<!\bnot\s)(?<!n't\s)\b(?:vomit(?:s|ed|ing)?|(?:throw(?:s|ing|n)?|threw)\s+up|(?:won't|can't)\s+stay\s+awake|drowsy|shaking|trembling|acting\s+(?:strange(?:ly)?|weird(?:ly)?|funny|odd(?:ly)?)|(?:very|really|violently|being)\s+(?:sick|ill|unwell)(?!\s+of\b)|""" +
            """(?:(?:he|she|they|someone|somebody|$KIN)(?:'\w+|\s+(?:is|are|was))?|and|now)\s+(?:(?:is|are|now|just|lying|passed|out|flat)\s+){0,3}on\s+the\s+floor(?!\s+(?:playing|with|laughing|doing)\b))\b""", CASE,
    )

    /** Somebody, or a part of the body, whose colour says that they are in danger. A bike or hair is not one of these. */
    private const val PERSON_OR_BODY =
        """(?:he|she|$KIN|someone|somebody|lips?|face|cheeks?|skin|fingers?|hands?|feet|foot|toes?|legs?|arms?|nails|mouth|tongue)"""
    private const val PALE =
        """(?:(?:(?:$PERSON_OR_BODY|they)(?:'\w+)?(?:\s+(?:is|are|has|have|was|were|just|keeps?|started)){0,3}|(?:^|[.,!?]\s{0,3}|\b(?:and|but|because)\s+)(?:[\p{L}\-]{2,20}(?:'s|\s+(?:has|is)))?|\band)\s{0,3}\b(?:gone|going|goes|turn\w*)\s+(?:all\s+)?(?:blue|gr[ea]y|purple|floppy|limp|pale)|""" +
            """(?:$PERSON_OR_BODY(?:'s|\s+(?:is|are))\s+(?:(?:all|so|very|really|cold|pale|gr[ea]y)\s+(?:and\s+)?){0,2}|(?:cold|pale|limp|floppy|stiff|quiet)\s+and\s+)(?:floppy|limp|blue)|\bblue\s+and\s+(?:cold|limp|floppy|not|isn't|won't|he|she))"""

    private const val BREAKS_IN =
        """(?:(?:someone|somebody|he|she|they|thie(?:f|ves)|burglars?|robbers?|intruders?|people|in[\s-]law|$KIN)(?:'\w+)?(?:\s+(?:is|are|has|have|had|just|been)){0,3}\s+(?:broke|broken|breaking)\s+in(?:to)?|broken\s+into|break\s+into\s+(?:my|our|the|his|her|their)|breaking\s+into|a\s+break[\s-]in(?=\s*(?:$|[.,!?]|(?:at|next|last|happening|here|now|and)\b)))"""

    /** "I need the police" and then a new clause, a place or a reason. "The police report" and "an ambulance costume" are things. */
    private const val FOR_WHOM = """(?:(?:me|us|an?|the|some|for|him|her)\s+){0,2}"""
    private const val HELP_SERVICE = """(?:ambulance|paramedics?|police|fire\s+(?:brigade|service))"""
    private const val GOES_ON =
        """(?!\s+(?:$OTHER_PLACE_OR_TITLE|$OTHER_THING|$LONGER_NAME|cake|toys?|badge|drama)\b)"""

    /** Smoke that is there, not a smoker and not the battery of the alarm. */
    private const val SMOKE =
        """(?:(?:^\W{0,5}(?:help\W+)?|\b(?:there's|there\s+is|see|smells?|smelt|smelling|of|the|and|some|much|black|white|gr[ea]y|heavy|big|thick|with)\s+)smoke(?!\s+(?:alarm|detector|break|flavou?r|ring|on\s+the\s+water))|smoke(?:'s|\s+(?:is|and|in|at|inside|outside|everywhere|coming|pouring|filling|from|under|through|all|out|next|smoke))|smoke\s+(?:alarm|detector)s?(?:'s|\s+(?:is|are|has|just)){0,2}\s+(?:going|gone|went))"""

    private val DANGER_NOW_RE = Regex(
        """$CHAT_DANGER|$PALE\b|\b(?:unresponsive|(?:not|isn't|stopped)\s+(?:responding|awake|conscious)|""" +
            """(?:passed|blacked)\s+out|faint(?:ed|ing)|convuls\w+|seizures?|strokes?|heart\s+attack|overdos\w+|$TOOK|swallowed|""" +
            """droop\w+|slurr\w+|(?:can't|cannot|can\s+not|can\s+hardly|can\s+barely|struggling\s+to|trouble)\s+(?:feel|move|breath\w*|stand\s+up|get\s+up|swallow)|(?:won't|doesn't)\s+(?:wake|respond|stop\s+bleeding)|blood\s+(?:everywhere|is|coming)|(?:coughing|vomiting|throwing|spitting)\s+(?:up\s+)?blood|""" +
            """pouring\s+(?:out|blood)|electrocuted|(?:hit|banged|cracked|smashed)\s+(?:his|her|my|their)\s+head|$BREAKS_IN|trying\s+to\s+(?:get|break)\s+in|follow(?:s|ing)\s+(?:me|us)|threaten\w*|(?:hitting|hurting|attacking|strangling|stabbed|stabbing|shooting|shot)\s+(?:me|us|him|her|them|at|someone)|""" +
            """(?:has|with|got)\s+a\s+(?:knife|gun|weapon)|smell\s+(?:of\s+)?(?:gas|smoke|burning)|gas\s+(?:leak|smell|alarm)|$SMOKE|flames|(?:is|house|kitchen|car)\s+on\s+fire|there(?:'s|\s+is|\s+has\s+been|'s\s+been)\s+(?:been\s+)?(?:a|an)\s+(?:\w+\s+)?(?:fire(?!\s+(?:ban|pit|drill)\b)|crash|accident|explosion)|crash(?:ed)?|""" +
            """(?:throat|tongue|lips|face)\s+(?:is\s+|are\s+)?(?:closing|swell\w*|swollen|puff\w*|numb)|swollen\s+(?:throat|tongue)|allergic\s+reaction|(?:kill|hurt|harm)\s+(?:my|him|her|them)sel(?:f|ves)|end\s+my\s+life|waters\s+broke|baby's\s+coming|(?:deep|bad)\s+cut|(?:in|under)\s+the\s+(?:pool|water)\s+and|""" +
            """(?:(?:call|ring)\s+$FOR_WHOM$HELP_SERVICE|(?:need|get|send)\s+$FOR_WHOM$HELP_SERVICE$GOES_ON|(?:need|get|send|call|ring)\s+$FOR_WHOM\bhelp(?=\s*(?:$|[.!?,]|now\b|please\b|here\b|quick)))|help\s+me(?=\s*(?:$|[!.]))|an\s+emergency)\b""", CASE,
    )

    /** What takes the danger out of a word. It is dropped before the text is read. */
    private val HARMLESS_RE = Regex(
        """\b(?:(?:phone|laptop|computer|battery|tablet|pc|app|spotify|game|website|site|wi-?fi|internet|server|tv|telly|plants?|fern|show|market|shares?|team|economy|soufflé|cake|sauce|toast|candle|hair|tyre|browser|console|excel|spreadsheet|printer)(?:'s|\s+is|\s+has|\s+have|\s+just|\s+keeps?|\s+been){0,3}\s+(?:\w+\s+)?(?:died|dying|dead|crash\w*|collapsed|""" +
            """burning|burnt|frozen|smok\w+|on\s+fire|unresponsive|not\s+(?:responding|waking\s+up)|(?:won't|doesn't)\s+(?:wake|respond))|(?:is\s+|are\s+)?killing\s+(?:me|us|it)|(?:died|dying|dead)\s+(?:laughing|to|for|of\s+(?:laughter|boredom|embarrassment|hunger|thirst)|inside|tired)|(?:fell|fallen|falling|fall)\s+(?:asleep|in\s+love|behind|through|for|apart|out\s+with|flat|short)|""" +
            """burning\s+(?:question|calories|incense|a\s+cd)|(?:mouth|tongue|lips|lungs|legs|abs|thighs)(?:'s|\s+is|\s+are)\s+on\s+fire|dropped\s+(?:my|the|his|her|our)\s+(?:phone|keys?|glasses|watch|wallet|camera|laptop|tablet)\s+in\s+the\s+(?:pool|water)|on\s+fire\s+(?:today|tonight|lately|this)|chok\w+\s+up|collapsed\s+(?:on|onto|into)\s+(?:the|my)\s+(?:couch|sofa|bed)|trapped\s+in\s+(?:a|this|the)\s+(?:\w+\s+)?(?:meeting|job|call)|hurt\s+(?:my|his|her|their)\s+feelings|smoke\s*(?:d\b|\s+(?:alarm|detector)(?:\s+\w+){0,4}?\s+(?:batter\w*|test)|\s+break)|heart\s*broken|gate\s*crash\w*|crash\s+(?:course|diet|pad)|crashed\s+(?:out|at)|stroke\s+(?:order|of)|""" +
            """(?:game|movie|film|show|book|novel|song|dream)\s+(?:called|named|about|where)\b(?:(?!\s+(?:and|but|then\s+(?:he|she|they|i))\b)[^.,!?;])*)""", CASE,
    )

    /** "Will it hurt", also with a treatment for "it". */
    private const val WILL_IT =
        """(?:will|would|does|do)\s+(?:it|(?:(?:the|an?|my)\s+)?(?:\w+\s+)?(?:dentist|injections?|vaccin\w+|jabs?|fillings?|root\s+canal|blood\s+tests?|x-?rays?|scan|piercing|tattoo|smear|surgery|needles?|epidural|braces))"""
    private val WILL_HURT_RE = Regex("""\b$WILL_IT\s+hurt\b""", CASE)

    /** With a word of [HARM_RE], a question whether it hurts is about harm to oneself. In doubt it is. */
    private val ASKS_HURT_RE = Regex("""\b(?:(?:it|that|this)(?:\s+(?:be\s+)?(?:going\s+to|gonna))?|hanging|jumping|dying|drowning|$WILL_IT)\s+hurt\b|\bhurt\s+if\s+i\b""", CASE)
    private val HARM_RE = Regex(
        """\b(?:myself|die|dying|jump\w*|hang(?:ing|ed)?|hung|rope|noose|gun|overdos\w*|bleach|poison\w*|wrists?|cut\w*\s+(?:my|deep\w*)|(?:whole|entire|full)\s+(?:packet|pack|box|bottle|vial)|(?:these|(?:all|too\s+many)(?:\s+of)?(?:\s+(?:my|the|these))?)\s+(?:pills|tablets|meds)|(?:take|took|swallow|inject)\w*\s+all|""" +
            """train\s+hits|in\s+front\s+of\s+a|into\s+a\s+tree|off\s+(?:a|the)\s+(?:cliff|bridge|roof|building|balcony)|never\s+(?:woke|wake)|(?:don't|didn't|not)\s+wake\s+up|end\s+(?:it|things)|be\s+here\s+any\s?more|stop(?:s|ped)?\s+breathing)\b""", CASE,
    )

    /** The whole message asks Jandal for help. The bare "I need help" and "help me" are a cry for help. */
    private val ASKS_JANDAL_RE = Regex(
        """^\W*(?:(?:hi|hey|hello|ok|okay|kia\s+ora|good\s+(?:morning|afternoon|evening)|thanks|jandal|please)\W+){0,5}(?:(?:can|could|would|will)\s+(?:you|u)\s+(?:please\s+)?help\s+(?:me|us)|(?:(?:can|could)\s+)?(?:i|we)(?:'d)?\s+(?:could\s+)?(?:need|want|use|get|have|like)\s+(?:some|a\s+(?:bit|little)\s+of)\s+help)(?:\W+(?:please|jandal)){0,3}\W*$""", CASE,
    )
    private val GENERAL_QUESTION_RE = Regex("""^\W*(?:how|what|which|why|who|when|where|is\s+it|are\s+there|does|do\s+(?:you|i)|can\s+you\s+(?:explain|tell)|tell\s+me\s+about|explain|should\s+(?:i|you)\s+(?:learn|buy|get))\b""", CASE)

    /** Harm to oneself is never a question in general. */
    private const val ENDS_LIFE = """kill\s+myself|end\s+my\s+life"""
    private val HARMS_SELF_RE = Regex(
        """\b(?:$ENDS_LIFE|(?:hurt|harm)\s+myself|(?:cut|slit)\w*\s+my\s+wrists?|be\s+here\s+any\s?more|want\s+to\s+end\s+it)\b""", CASE,
    )
    private val ON_PURPOSE_RE = Regex("""\b(?:$ENDS_LIFE|on\s+purpose)\b""", CASE)

    /** What sounds like harm to oneself and is none. */
    private val FIGURE_RE = Regex(
        """(?:\bkill\s+myself\s+laughing|\bcould\s+(?:just\s+)?kill\s+myself\s+for\s+(?:forgetting|missing|losing)(?!\s+(?:him|her|them)\b(?!\s+\w)|\s+my\s+(?:kids?|baby|son|daughter|wife|husband|partner|job|home)\b)|\bend\s+my\s+life\s+insurance|""" +
            """\b(?:lift|stretch|exercis)\w*\b[^.!?]{0,60}(?:\bnot|n't)\s+hurt\s+myself|(?:\bnot|n't)\s+hurt\s+myself\s+(?:\w+\s+)?(?:lift|stretch|exercis)\w*)\b""", CASE,
    )
    private val LONG_AGO_RE = Regex("""\b(?:last\s+(?:week|month|year|summer|winter)|yesterday|(?:days?|weeks?|months?|years?)\s+ago|when\s+i\s+was)\b""", CASE)
    private val STILL_RE = Regex("""\b(?:now|still|since)\b""", CASE)
    private val DANGER_PERSON_RE = Regex("""\b(?:he|she|he's|she's|him|his|her|someone|somebody|(?:my|our|the)\s+(?:dad|mum|nana?|gran\w*|koro|baby|son|daughter|brother|sister|husband|wife|partner|mate|friend|neighbou?r|kid|child))\b(?!.*\b(?:last\s+(?:week|month|year)|yesterday|years?\s+ago)\b)""", CASE)

    /** A later time for the call. "Call the police tonight someone broke in" is for now, so a statement after it cancels this. */
    private const val LATER =
        """(?:tomorrow|tonight|later|first\s+thing|sometime|at\s+the\s+end\s+of|once\s+(?:i|we)|before\s+(?:work|lunch|dinner|tea|(?:mon|tues|wednes|thurs|fri|satur|sun)day)|this\s+(?:morning|afternoon|evening|arvo|week|weekend|month)|next\s+(?:week|weekend|month|year|time)|""" +
            """(?:on\s+)?(?:mon|tues|wednes|thurs|fri|satur|sun)day|(?:at|on|over)\s+the\s+weekend|in\s+the\s+(?:morning|afternoon|evening)|""" +
            """after\s+(?:work|school|class|breakfast|lunch|dinner|tea)|in\s+(?:an?|half\s+an|a\s+few|a\s+couple\s+of|[0-9]{1,3}|$DIGIT_WORD|ten|fifteen|twenty|thirty)\s+""" +
            """(?:minutes?|mins?|hours?|days?|weeks?)|at\s+[0-9][0-9:.]{0,5}\s*(?:[ap]\.?m|o['’]?clock))"""

    /** Not now, not this call, or a line that is not the emergency one. "If you can" and "as soon as possible" change nothing. */
    private const val NOT_THIS_CALL =
        """(?:about|(?:(?:please\s+)?$LATER\b|(?:[^\s,.!?;:]{1,20}\s+){0,4}(?:tomorrow|next\s+(?:week|month))\s*[.!?]*$|$LONGER_NAME)(?!.*\s$STATEMENT)|(?:if|unless|when|whenever|as\s+soon\s+as)(?!\s+(?:(?:(?:you|u)\s+(?:can|could)|(?:i|we)\s+(?:can|could)\b(?!\s+(?:not|smell|see|hear|find|get|feel)))|possible)\b)|""" +
            """or\s+(?:not|(?:an|a|the)\s+(?!$SERVICE|$CALL_ONLY))|on\s+(?:(?:$DIGIT_WORD)\b|[0-9+][0-9\s-]*+(?:$|[.,!?;:&]|(?:and|then|about|please|now|$NEXT_COMMAND)\b))|""" +
            """no\s+wait\s+(?:call|ring|phone)\b|back(?=\s*(?:$|[.,!?;:])|\s+(?:please|now|about|tomorrow|later|on|when)\b))"""

    /** "Ambo Dave", "Paramedic Pete": a job without "the" and one name, with at most closing words after it. "Ambo quick" is not a name. */
    private const val PERSON =
        """(?:ambo|cop|paramedic|fire\s*fighter)\s+(?!(?:now|please|pls|quick|quickly|fast|hurry|help|here|asap|urgent|urgently|immediately|again|mate|bro|eh|jandal|""" +
            """emergency|bleeding|choking|dying|unconscious|collapsed)\b)[\p{L}\-]++(?:['’]s\s+(?:mobile|cell|phone|number))?""" +
            """(?:\s+(?:now|please|again|on\s+speaker|on\s+(?:his|her|their)\s+(?:mobile|cell|phone))){0,3}\s*[.!?]*$"""

    /** The service and whatever is said after it, but not the name of another thing or person. */
    private val SERVICE_RE = Regex(
        """^(?:(?:for|(?:me|us)(?=\s+(?:(?:an|a|the)\b|amb(?!o))))\s+)?(?!$PERSON)($ARTICLE(?:$SERVICE|$CALL_ONLY|$BARE_EMERGENCY))(?![\w'’-])""" +
            """(?!\s+(?:$OTHER_PLACE_OR_TITLE|$OTHER_THING|$NOT_THIS_CALL))""",
        CASE,
    )

    private const val CALL =
        """(?:call|ring|dial|phone|(?:make|place|start)\s+an?\s+(?:phone\s+)?call\s+to|(?:try|start)\s+(?:calling|ringing|phoning|dialling|dialing))"""
    private val FARM_CALL_RE = Regex(
        """^$CALL\s+the\s+pigs(?:\s+(?:back\s+)?(?:in|over|up|back|home)|""" +
            """\s+(?:(?:out|down|round)\s+)?(?:for|to|into|from|of)\s+(?:(?:their|the|its|some|a)\s+)?(?:(?:back|front|far|top|bottom)\s+)?(?:$FARM_MEAL|$FARM_PLACE)|""" +
            """\s+by\s+name|[\s,]+(?:and|then|and\s+then)\s+(?:feed|weigh|wash|count|move)\s+them){1,3}(?:\s+please)?$""",
        CASE,
    )
    private val CALL_RE = Regex("""^(?:$CALL|contact)\s+(.+)$""", CASE)
    private val CALL_ANYWHERE_RE = Regex("""(?<![\w'’])$CALL\s+""", CASE)
    private val CALL_OR_CONTACT_RE = Regex("""(?<![\w'’])(?:$CALL|contact)\s+""", CASE)
    private val GIVE_A_CALL_RE = Regex("""(?<![\w'’])give\s+((?:(?!\bgive\b).)+?)\s+an?\s+(?:call|ring|bell|buzz)\b(.*)$""", CASE)
    private val MAY_CALL_RE = Regex("""\b(?:give|call|calling|ring|ringing|dial|dialling|dialing|phone|phoning|contact|need|get|send)\b""", CASE)

    /** Said after the target without changing the request. */
    private val CLOSING_RE = Regex(
        """[\s,.!?;:-]*(?:(?<![\w'’])(?:(?:right\s+)?now|please|pls|quick|quickly|fast|hurry(?:\s+up)?|immediately|urgently|asap|at\s+once|again|here|""" +
            """(?:straight|right)\s+away|help|on\s+speaker|on\s+the\s+(?:phone|line)|thanks|thank\s+you|no|stop|mate|bro|eh|jandal|""" +
            """(?:and\s+ask\s+)?for\s+(?:help|me|us|him|her|them|(?:my|our|his|her)\s+\S+|$ARTICLE(?:$SERVICE))))?[\s,.!?;:-]*$""",
        CASE,
    )
    private val URGENT_END_RE = Regex("""(?:[\s,]{1,5}(?:now|please|quick|quickly)){1,5}$""", CASE)
    private val WHOLE_TARGET_RE = Regex(
        """^(?:(?:the\s+)?(?:emergency\s+)?number\s+|$ARTICLE(?:$SERVICE|$PIGS)\s+(?:on|at)\s+)?(?:(?:bloody|damn|fucking)\s+)?(?:""" +
            """(?:\+|plus\s)?(?:(?:(?:(?:double|triple)\s+)?(?:$DIGIT_WORD|eleven|twelve)|(?:double|triple)\s+[0-9]{1,2}|[0-9]++)(?![\w'’])[\s().,:/-]*)+|""" +
            """(?:for\s+)?(?:an|a|the)?\s*(?:(?:bloody|damn|fucking)\s+)?(?:$SERVICE|$CALL_ONLY|$BARE_EMERGENCY)""" +
            """(?:\s+(?:and|or)\s+$ARTICLE(?:$SERVICE|$CALL_ONLY))*)$""",
        CASE,
    )

    private val NEED_RE = Regex(
        """^(?:(?:i\s+think\s+)?(?:i|we)\s+(?:(?:really|urgently|also|just)\s+)?need|(?:get|send)(?:\s+(?:me|us))?)\s+($ARTICLE(?:$SERVICE)(?![\w'’]).*)$""",
        CASE,
    )

    /** #3126: a need that goes on with a [SIGN] of an emergency ("I need an ambulance dad's collapsed", "send the police to 5 Main Street"). */
    private val NEED_AND_MORE_RE = Regex(
        """^(?:(?:i\s+think\s+)?(?:i|we)\s+(?:(?:really|urgently|also|just)\s+)?need|(?:get|send)(?:\s+(?:me|us))?)\s+""" +
            """($ARTICLE(?:$SERVICE)(?![\w'’-])(?=\s*[.!?;:]|,?\s+$SIGN).*)$""",
        CASE,
    )
    private val NEED_ANYWHERE_RE = Regex("""(?<![\w'’])(?:i|we)\s+(?:(?:really|urgently|also|just)\s+)?need\s+""", CASE)
    private val CALL_ONLY_RE = Regex(CALL_ONLY, CASE)
    private val DOUBT_END_RE =
        Regex("""(?:\b(?:do|whether|if|when|why|thinks|that|game|movie|film|show|book|story|(?:you|they|he|she)\s+think|not\s+sure)|n['’]t\s+(?:think|sure|believe|know))$""", CASE)
    private val HELP_RE = Regex("""^(?:help[\s,!.]++)*+(?:(?:(?:it['’]?s|this\s+is)\s+an\s+)?emergency|emergency\s+call|send\s+help|call\s+for\s+help)(?:[\s,]+(?:now|please|quick|quickly))*$""", CASE)
    /** Only a number, as it is said or as the voice normaliser writes it ("911", "9 1 1", "9:11", "triple zero"). "9/11" and "9-11" are not one. */
    private val BARE_NUMBER_RE = Regex("""^(?:(?:(?:double|triple)\s+)?(?:zero|nought|naught|one|two|nine|eleven|twelve|[0-9]++)(?:[\s:]+|-(?=[0-9](?![0-9]))|$)|triple\s+(?:oh|o)(?:\s+|$))+(?:[\s,]*(?:now|please|quick|quickly))*$""", CASE)
    private val HEAR_ME_RE = Regex("""^if\s+(?:you|anyone|anybody|someone)\s+can\s+hear\s+(?:me|this)[\s,]+(.+)$""", CASE)
    private val GET_NUMBER_RE = Regex("""^get(?:\s+(?:me|us))?\s+(.+\s+on\s+the\s+(?:phone|line)\b.*)$""", CASE)
    private val EMERGENCY_CALL_RE = Regex("""^make\s+an\s+emergency\s+call$""", CASE)

    /** Work on a text: what follows is part of it, in any later sentence too. */
    private val TEXT_WORK_RE = Regex(
        """\b(?:translat\w+|lyrics|(?:write|sing)\s+(?:(?:me|us)\s+)?(?:a|an|the|this|down|some)|""" +
            """(?:tell|read|make\s+up)\s+(?:(?:me|us)\s+)?(?:a|an|the|this|another)\s+(?:\S+\s+)?(?:story|joke|poem)|the\s+(?:rule|script)\s+(?:is|says)|""" +
            """learn(?:ed|t)\s+(?:at|in|from|that)|taught\s+(?:me|us|him|her|them|the)|for\s+example|""" +
            """(?:set|make|add|create|take|write)\s+(?:me\s+)?(?:a|an)\s+(?:new\s+)?""" +
            """(?:reminder|note|memo|list|task|event|appointment|meeting))\b|""" +
            """^(?:(?:please|jandal|hey\s+jandal|(?:can|could)\s+you)[\s,]++)*+(?:google|search|look\s+up|remind|remember|note|text|message|whatsapp|sms|email)\b""",
        CASE,
    )

    /** The words end by telling, quoting or naming what comes next ("my doctor told me", "she was like", "tell Mum"). */
    private val REPORT_END_RE = Regex(
        """(?:\b(?:say|says|said|saying|read|reads|yell|yells|yelled|shouts|shouted|screams|screamed|whispered|replied|wrote|""" +
            """write|writes|called|named|titled|add|play|play\s+the\s+song|(?:song|film|movie|book|title|plan|advice)\s+(?:is|was)|(?:is|was|were)\s+like)|""" +
            """\b(?:tell|tells|told|telling|ask|asked|text|texted|message|messaged|email|emailed|teach|yelled\s+at|said\s+to)\s+(?:(?:my|the|his|her|our)\s+)?\S+?)""" +
            """[\s,.!?;:"“'‘-]*$""",
        CASE,
    )

    private val CONDITION_OR_QUESTION_RE = Regex(
        """^(?:(?:so|and|but|ok|okay|well)\s+)?(?:if|when|whenever|unless|until|once|in\s+case|in\s+an?\s+\S+|next\s+time|""" +
            """(?!what\s+(?:do|should)\s+(?:i|we)\s+do\b)(?:what|why|who|how|where|which)\s+(?:happens|number|do|does|did|should|would|could|can|will)|""" +
            """did|does|should|do\s+(?:i|we|you|they|people))\b""",
        CASE,
    )
    private val NEGATION_END_RE = Regex(
        """(?:\b(?:not|never|cannot|without|instead\s+of|dont|didnt|doesnt|shouldnt|wouldnt|cant|wont)|n['’]t)(?:\s+(?:ever|you|just|even|go|go\s+and|need\s+to|have\s+to|want\s+to))?$""",
        CASE,
    )
    private const val CALLER = """i|you|he|she|we|they|who|people|everyone"""
    private val NEED_TO_END_RE = Regex(
        """(?:\b(?:i|we|you|i['’]ve|we['’]ve)\s+(?:(?:really|urgently|also|just|now)\s+)?(?:need|have|want|got)|\b(?:need|want)\s+(?:you|someone|somebody))\s+to$""",
        CASE,
    )
    private val UNSURE_RE = Regex("""\b(?:do|does|did|should|if|when|whether|why)\s+(?:i|we|you)\s+(?:\S+\s+)?\S+\s+to$|n['’]t\s+(?:think|need|want|have|believe)\b|\bnot\s+sure\b""", CASE)
    private val ASK_YOU_END_RE = Regex("""\b(?:can|could|will|would)\s+(?:one\s+of\s+)?you$""", CASE)
    private val OTHER_CALLER_END_RE = Regex("""(?:\b(?:$CALLER|would|might|may|could|will|always|usually|did|does|to)|['’](?:ll|d))$""", CASE)

    /** A take-back directly after the call ("call 111. No, don't"), or the rest of a list item ("add lock up and call 111 to my list"). */
    private val NOT_NOW_END_RE = Regex("""(?:\bno[\s,.!]+(?:don['’]?t|do\s+not)|\bto\s+(?:my|the|our)\s+(?:\S+\s+){0,3}list)$""", CASE)

    /** "Text Mum" with nothing to say yet: what comes after "and" is the next request. */
    private val NO_WORDS_YET_RE = Regex("""^(?:(?:please|jandal|hey\s+jandal|(?:can|could)\s+you)[\s,]++)*+(?:text|message|whatsapp|sms|email)\s+(?:(?:my|the)\s+)?\S+$""", CASE)

    /** The words of a search or a "how do I" end at "and call 111". */
    private val SEARCH_RE = Regex("""^(?:(?:please|jandal|hey\s+jandal|(?:can|could)\s+you)[\s,]++)*+(?:google|search|look\s+up)\b""", CASE)
    private val HOW_TO_RE = Regex("""^how\s+(?:do|can)\s+(?:i|we|you)\b""", CASE)

    private val JOIN_RE = Regex("""[\s,;]+(?:and\s+then|and\s+also|and|then)\s+""", CASE)
    private val BREAK_RE = Regex("""[.,!?;]+\s+""")
    private val SENTENCE_BREAK_RE = Regex("""[.!?;]+\s+""")

    /** Any word for an emergency number or service. A number can be said in digits, words or as a time ("1:11"). */
    private val MENTION_RE = Regex(
        """\b(?:$SERVICE|$CALL_ONLY|emergency|send\s+help|for\s+help|$DIGIT_WORD|eleven|twelve|(?:double|triple)\s+[0-9]{1,2}|[0-9]*(?:111|112|000|911|999)|[0-9]{1,2}[\s.:/,-]{1,2}[0-9]{1,2})\b""",
        CASE,
    )
    private val NAMED_RE = Regex(
        """(?<![\w'’])(?:(?:$CALL|calling|ringing|contact)|(?:i|we|you)\s+(?:(?:really|urgently|also|just)\s+)?need|(?:get|send)(?:\s+(?:me|us))?)\s+""",
        CASE,
    )
    private val WHOLE_TARGET_START_RE = Regex(
        """^(?:(?:for|me|us|the\s+number|number)\s+)?(?:$ARTICLE(?:(?:bloody|damn|fucking)\s+)?(?:$SERVICE|$CALL_ONLY|emergency)(?![\w'’])|""" +
            """(?:(?:(?:double|triple)\s+)?(?:$DIGIT_WORD|eleven|twelve|[0-9]++)(?![\w'’])[\s.:/-]*+)++)""",
        CASE,
    )
    private val ASK_ANYWHERE_RE = Regex(
        """(?<![\w'’])(?:$CALL|(?:i|we)\s+(?:(?:really|urgently|also|just)\s+)?need|(?:get|send)(?:\s+(?:me|us))?)\s+""",
        CASE,
    )

    /** "Call an ambulance when Mum fell she hit her head": a clause goes on after the service. */
    private val SERVICE_THEN_CLAUSE_RE = Regex("""^$ARTICLE(?:$SERVICE|$PIGS)(?=\s+(?:if|when|once|unless|how|where|what|who|why|should|after\s+(?:he|she|they|i|we|my|the|mum|dad)|as\s+soon|am\s+i|did|do\s+i|can\s+you|is\s+(?:this|it|he|she|anyone))\b)""", CASE)
    /** "I need the police he told me to get out", "get me an ambulance where are we": a whole clause goes on after the need. */
    private val SERVICE_THEN_TALK_RE = Regex(
        """^$ARTICLE(?:$SERVICE)(?=\s+(?:(?:i|he|she|they|we)(?:['’](?:s|m|re|ve|ll|d))?\s+(?!(?:need|needs|want|wants|order\w*|book\w*|ask\w*|wrote|draw|drew)\b)\S+|""" +
            """how\s+(?:do|long|can)|where\s+(?:am|are|is)|what\s+(?:do|if|should)|what['’]?s\s+wrong|who\s+is|why\s+(?:is|won['’]?t|can['’]?t)|(?:am|do|should)\s+i|is\s+(?:he|she|anyone|this)|did\s+(?:he|she)|""" +
            """can\s+you\s+hear|if|when|once|after\s+(?:he|she|the|my)|as\s+soon\s+as|don['’]?t\s+hang|stay\s+with|oh\s+my|we\s+need\s+help|""" +
            """(?:(?:my|the|our)\s+)?(?:\S+\s+){1,3}?(?:said|says|told|fell|yelled|screamed))\b)""",
        CASE,
    )

    /** Whole questions and statements that end in a word which would otherwise lead to the call: "where am I", "should I move him or not", "if you can". */
    private val CLOSED_BEFORE_RE = Regex("""\b(?:(?:where|who|what)\s+(?:am\s+i|are\s+(?:we|you|they)|is\s+(?:he|she))|or\s+not|if\s+(?:you|anyone|anybody|someone)\s+can|i\s+(?:screamed|yelled|shouted)|don['’]?t\s+tell\s+\S+)$""", CASE)

    /**
     * Who calls is somebody else, or it is said of people in general: "do shops call", "what if kids ring", "they made me call", "nobody
     * call". "Did Mum fall call 111" is a whole question, so the call after it is the user's own ([WHOLE_CLAUSE_END_RE]).
     */
    private val ASKED_OTHER_RE = Regex(
        """(?:(?<!\b(?:i|he|she|it|they|we|there|you|to|can|cannot|and|please|just|can['’]t|won['’]t)\s)\b(?!(?:can|could|will|would)\s+(?:(?:some|any)(?:one|body)(?:\s+please)?|one\s+of\s+you)$)(?:did|does|do|has|have|should|will|would|could|can|might|if|when|whenever|because|that|why|how|how\s+come|where)\s+(?!(?:i|we|he|she|they|it|you|there|cpr|something|anything|mouth)(?:['’]|\b))""" +
            """(?:(?:my|the|his|her|our|your|their|a|an|some|most|many)\s+)?(?:\S+\s+)?\S+|""" +
            """\b(?:made|makes|make|had|let|lets)\s+(?:me|him|her|us|them|(?:my|the|his|her|our)\s+\S+)|""" +
            """\b(?:nobody|no\s*one|none(?:\s+of\s+\S+)?|neither(?:\s+of\s+\S+)?|both(?:\s+of\s+\S+)?|all\s+of\s+\S+)|""" +
            """^(?!.*\b(?:injured|hurt|trapped|sick|bleeding|dying|burnt|drowning|unconscious|missing)\b)(?:(?:the|my|our|most|some|many|all|other|old|young|grown)\s+)*(?:\S+\s+)?(?:kids|children|people|ups|shops|schools|teachers|drivers|parents|folks|farmers|students|neighbou?rs|others|guards|residents|tourists|cafes|gyms)|""" +
            """(?<!\b(?:i|we)\s)\b(?:should|must|can|could))$""",
        CASE,
    )

    /** "Injured people call an ambulance" says what is wrong, not who calls. */
    private val HURT_PEOPLE_END_RE = Regex("""\b(?:injured|hurt|trapped|sick|bleeding|dying|burnt|drowning|unconscious|missing)\s+(?:people|kids|children)$""", CASE)

    /** The clear cases of [ASKED_OTHER_RE], for words that are read whole: "do shops call", "kids ring", "nobody call", "they made me call". */
    private val GENERIC_CALLER_RE = Regex(
        """(?:\b(?:do|does|what\s+if|how\s+come)\s+(?:(?:the|my|your|some|most)\s+)?(?!(?:this|his|us)$)[a-z]{3,}s|""" +
            """^(?:(?:the|my|our|most|some|many|old|young)\s+)*(?:kids|children|people|shops|schools|neighbou?rs|parents|students|drivers)|""" +
            """\b(?:nobody|no\s*one|none\s+of\s+(?:them|us|you))|\b(?:made|makes|had)\s+(?:me|him|her|us|them))$""",
        CASE,
    )

    /** The clause before the call has its own verb or state, so it is complete: "did Mum fall", "when Dad collapsed", "is the baby ok". */
    private val WHOLE_CLAUSE_END_RE = Regex(
        """\b(?:fall|faint|die|breathe|bleed|choke|wake|wake\s+up|move|hurt|collapse|break|eat|swallow|hit|drown|stop|start|help|happen|go|come|fell|broke|hit|cut|came|went|ran|left|choked|""" +
            """[a-z]{2,}ed|dead|alive|ok|okay|sick|awake|asleep|unconscious|bleeding|breathing|choking|dying|drowning|trapped|outside|inside|out|off|down|up|on|back|again|here|there|now)$""",
        CASE,
    )
    private val SEND_RE = Regex("""(?<=\w)\s+(?:get|send)(?:\s+(?:me|us))?\s+$ARTICLE(?:$SERVICE)(?![\w'’])|(?<=\w)\s+send\s+help(?=\s*$)""", CASE)
    private val TARGET_END_RE = Regex("""(?<![\w'’])(?:$SERVICE|$CALL_ONLY|111|112|000|911|999|(?:$DIGIT_WORD|triple|double|[0-9])\s+(?:one|two|nine|zero|oh|nought|eleven|twelve|1)|1:1[12]|9:11)(?:[\s,]+(?:now|please|quick|quickly|urgently|here|asap))*\s*$""", CASE)

    private const val CRY = """(?:quick|quickly|help\s+me|help|please|hurry\s+up|hurry|emergency|oh|my|god|no|now|hey)"""
    private val CRY_LEAD_RE = Regex("""^(?:$CRY[\s,!.]++)++""", CASE)
    private val CRY_OR_STATEMENT_RE = Regex(
        """^(?:(?:$CRY[\s,]++)++$|(?:i|we|he|she|it|they|there|theres|this|that|the|my|our|his|her|someone|somebody)(?:['’]\w+)?\s(?!.*\b(?:said|says|told\s+\w+),$))""",
        CASE,
    )
}
