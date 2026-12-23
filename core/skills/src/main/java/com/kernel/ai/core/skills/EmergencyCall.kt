package com.kernel.ai.core.skills

/**
 * #3031: finds the emergency number or service in who a person asked to call. Pure Kotlin, used by [QuickIntentRouter] (which
 * keeps only the target, so the words after it cannot stop the call) and by `NativeIntentHandler.makeCall` (which opens the
 * dialler for it, also when the model made the call request).
 *
 * A number must be the first thing in the text, and words or a sentence stop must follow it: "111 2345" and "09 111 2222" are
 * ordinary numbers.
 */
internal object EmergencyCall {

    /** Counted as emergency numbers everywhere, also with no SIM. Android may know more for the country the phone is in. */
    val NUMBERS: Set<String> = setOf("111", "112", "000", "911", "999")

    /** The number for "call an ambulance" in the country with this ISO code. 112 works on mobile networks elsewhere. */
    fun localNumber(countryIso: String): String = when (countryIso.lowercase()) {
        "nz", "" -> "111"
        "au" -> "000"
        "us", "ca" -> "911"
        "gb" -> "999"
        else -> "112"
    }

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
        if (isEmergency(whole)) return whole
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

    /** The target when [text] itself starts with the emergency call. */
    fun commandAtStart(text: String): String? = CALL_RE.matchEntire(withoutLeads(text))?.let { target(it.groupValues[1]) }

    /**
     * The target when [input] ends with an emergency call and only closing words follow it ("he's not breathing call 111 please"),
     * or its last part is a need for a service ("I need an ambulance now", "Dad fell. We need an ambulance."). The words before that
     * must not hold it as text, negate it, set a condition for it or say that someone else calls.
     */
    fun requestAtEnd(input: String): String? {
        if (input.length > RouterClauses.PASTE_CHARS) return null
        if (EMERGENCY_CALL_RE.matches(withoutClosing(withoutLeads(input)))) return "emergency services"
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
            if (HELP_RE.matches(text)) return "emergency services"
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
        return if (HELP_RE.matches(text)) "emergency services" else if (BARE_NUMBER_RE.matches(text)) numberIn(withoutClosing(text)) else null
    }

    /** True when all of [text] is an emergency call, with nothing but polite and closing words around it. */
    fun isOnlyCall(text: String): Boolean = text.length <= RouterClauses.PASTE_CHARS && CALL_RE.matchEntire(withoutLeads(text))?.let { wholeTarget(it.groupValues[1]) } != null

    /** A cheap check: without one of these words there is no emergency call in [text]. */
    fun mayCall(text: String): Boolean = MAY_CALL_RE.containsMatchIn(text)

    /** [text] without its cries for help, greetings and polite words. */
    private fun withoutLeads(text: String): String = RouterLeads.strip(CRY_LEAD_RE.replaceFirst(text.trim(), "")).text

    private fun withoutStops(text: String): String = text.trim { it.isWhitespace() || it in ",.!?;:-" }

    /** The target when [text] is only that target and closing words. */
    private fun wholeTarget(text: String): String? = withoutClosing(text).takeIf { WHOLE_TARGET_RE.matches(it) }?.let { target(it) }

    private fun serviceOnly(text: String): String? = wholeTarget(text)?.takeIf { numberIn(it) == null && !FIRE_ENGINE_RE.containsMatchIn(it) }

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
            else -> ASK_YOU_END_RE.containsMatchIn(sentence) || !OTHER_CALLER_END_RE.containsMatchIn(sentence)
        }
    }

    private class NumberPart(val digits: String, val stopAfter: Boolean)

    private const val MIN_DIGITS = 3
    private const val MAX_COUNT_DIGITS = 2
    private const val MAX_COUNTRY_DIGITS = 3
    private const val SENTENCE_STOPS = ".,!?;:"

    private val REPEATS = mapOf("double" to 2, "triple" to 3)
    private val DIGIT_WORDS = mapOf(
        "zero" to "0", "oh" to "0", "o" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
        "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "eleven" to "11", "twelve" to "12",
    )
    private val CASE = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)

    private const val SERVICE =
        """(?:amb[uao]l[aei]n(?:[cs]e|ts)|ambulace|amublance)(?:\s+service)?+|ambos?+|police|cops?+|coppers|paramedics?+|firies|fireys|""" +
            """fire\s+(?:brigade|service|department)|fire\s*fighters?+|firemen|fire\s+and\s+emergency(?:\s+(?:new\s+zealand|nz))?+|emergency\s+services?+"""

    /** Counts after "call", and not after "I need" or "get me" (a toy, a costume). */
    private const val FIRE_ENGINE = """fire\s+(?:engine|truck)"""

    /** "Call emergency", "call NZ emergency": with nothing or a new sentence after it, so "call emergency plumbers" is an ordinary call. */
    private const val BARE_EMERGENCY = """(?:nz\s+)?emergency(?=\s*$|\s*[.!?]|\s+(?:now|please|quick|im|i|hes|he|shes|she|they|it|we|theres|there|someone|somebody|my|dads?|mums?)\b)"""
    private const val ARTICLE = """(?:(?:an|a|the)\s+)?"""
    private const val DIGIT_WORD = """zero|oh|o|one|two|three|four|five|six|seven|eight|nine"""

    /** "the number 111", "emergency number 111", "the police on 111". */
    private val NUMBER_LEAD_RE =
        Regex("""^(?:(?:the\s+)?(?:emergency\s+)?number\s+|(?:(?:the|an)\s+)?(?:$SERVICE)\s+(?:on|at)\s+)""", CASE)

    /** The voice normaliser writes "double one one" as "double 1:01". */
    private val DOUBLE_TIME_RE = Regex("""^(double\s+[0-9]):0([0-9])\b""", CASE)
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
    private const val OTHER_THING =
        """(?:(?:service|front|help)\s+desk|desk|bay|department|college|academy|school|company|association|union|credit\s+union|band|shop|store|cafe|café|bar|club|""" +
            """office|records?|checks?|clearance|certificate|forms?|reports?|statement|letter|bills?|account|invoice|insurance|subscription|donations?|course|training|""" +
            """careers?|jobs?|number|line|hotline|helpline|website|costume|uniform|toy|game|book|movie|show|song|driver|one)""" +
            """(?=\s*(?:$|[.,!?;:])|\s+(?:about|for|in|on(?!\s+fire)|at|from|to|and|then|please|now|today|tomorrow|cafe|line|number|team|office|department|forms?)\b)"""

    /** Not now, not this call, or a line that is not the emergency one. "If you can" and "as soon as possible" change nothing. */
    private const val NOT_THIS_CALL =
        """(?:about|tomorrow|later|next\s+(?:week|month|time)|(?:on\s+)?(?:mon|tues|wednes|thurs|fri|satur|sun)day|in\s+the\s+(?:morning|afternoon|evening)|""" +
            """at\s+[0-9][0-9:.]*\s*(?:[ap]\.?m|o['’]?clock)|(?:if|unless|when|whenever|as\s+soon\s+as)(?!\s+(?:(?:you|u)\s+(?:can|could)|possible)\b)|""" +
            """or\s+(?:not|(?:an|a|the)\s+(?!$SERVICE|$FIRE_ENGINE))|on\s+(?:(?:$DIGIT_WORD)\b|[0-9+][0-9\s-]*+(?:$|[.,!?;:]|(?:and|then|about|please|now)\b))|""" +
            """no\s+wait\s+(?:call|ring|phone)\b|back(?=\s*(?:$|[.,!?;:])|\s+(?:please|now|about|tomorrow|later|on|when)\b))"""

    /** "Ambo Dave", "Paramedic Pete": a job without "the" and one name, with at most closing words after it. "Ambo quick" is not a name. */
    private const val PERSON =
        """(?:ambo|cop|paramedic|fire\s*fighter)\s+(?!(?:now|please|pls|quick|quickly|fast|hurry|help|here|asap|urgent|urgently|immediately|again|mate|bro|eh|jandal|""" +
            """emergency|bleeding|choking|dying|unconscious|collapsed)\b)[\p{L}\-]++(?:['’]s\s+(?:mobile|cell|phone|number))?""" +
            """(?:\s+(?:now|please|again|on\s+speaker|on\s+(?:his|her|their)\s+(?:mobile|cell|phone))){0,3}\s*[.!?]*$"""

    /** The service and whatever is said after it, but not the name of another thing or person. */
    private val SERVICE_RE = Regex(
        """^(?:(?:for|me|us)\s+)?(?!$PERSON)($ARTICLE(?:$SERVICE|$FIRE_ENGINE|$BARE_EMERGENCY))(?![\w'’-])""" +
            """(?!\s+(?:$OTHER_PLACE_OR_TITLE|$OTHER_THING|$NOT_THIS_CALL))""",
        CASE,
    )

    private const val CALL =
        """(?:call|ring|dial|phone|(?:make|place|start)\s+an?\s+(?:phone\s+)?call\s+to|(?:try|start)\s+(?:calling|ringing|phoning|dialling|dialing))"""
    private val CALL_RE = Regex("""^(?:$CALL|contact)\s+(.+)$""", CASE)
    private val CALL_ANYWHERE_RE = Regex("""(?<![\w'’])$CALL\s+""", CASE)
    private val GIVE_A_CALL_RE = Regex("""(?<![\w'’])give\s+((?:(?!\bgive\b).)+?)\s+an?\s+(?:call|ring|bell|buzz)\b(.*)$""", CASE)
    private val MAY_CALL_RE = Regex("""\b(?:give|call|calling|ring|ringing|dial|dialling|dialing|phone|phoning|contact|need|get|send)\b""", CASE)

    /** Said after the target without changing the request. */
    private val CLOSING_RE = Regex(
        """[\s,.!?;:-]*(?:(?<![\w'’])(?:(?:right\s+)?now|please|pls|quick|quickly|fast|hurry(?:\s+up)?|immediately|urgently|asap|at\s+once|again|here|""" +
            """(?:straight|right)\s+away|help|on\s+speaker|on\s+the\s+(?:phone|line)|thanks|thank\s+you|no|stop|mate|bro|eh|jandal|""" +
            """(?:and\s+ask\s+)?for\s+(?:help|me|us|him|her|them|(?:my|our|his|her)\s+\S+|$ARTICLE(?:$SERVICE))))?[\s,.!?;:-]*$""",
        CASE,
    )
    private val WHOLE_TARGET_RE = Regex(
        """^(?:(?:the\s+)?(?:emergency\s+)?number\s+|$ARTICLE(?:$SERVICE)\s+(?:on|at)\s+)?(?:(?:bloody|damn|fucking)\s+)?(?:""" +
            """(?:\+|plus\s)?(?:(?:(?:(?:double|triple)\s+)?(?:$DIGIT_WORD|eleven|twelve)|(?:double|triple)\s+[0-9]|[0-9]++)(?![\w'’])[\s().,:/-]*)+|""" +
            """(?:for\s+)?(?:an|a|the)?\s*(?:(?:bloody|damn|fucking)\s+)?(?:$SERVICE|$FIRE_ENGINE|$BARE_EMERGENCY)""" +
            """(?:\s+(?:and|or)\s+$ARTICLE(?:$SERVICE|$FIRE_ENGINE))*)$""",
        CASE,
    )

    private val NEED_RE = Regex(
        """^(?:(?:i\s+think\s+)?(?:i|we)\s+(?:(?:really|urgently|also|just)\s+)?need|(?:get|send)(?:\s+(?:me|us))?)\s+($ARTICLE(?:$SERVICE)(?![\w'’]).*)$""",
        CASE,
    )

    /** #3126: a need that goes on ("I need an ambulance dad's collapsed"). "Send" and "get" only with an ambulance: "send the police a letter". */
    private val NEED_AND_MORE_RE = Regex(
        """^(?:(?:i\s+think\s+)?(?:i|we)\s+(?:(?:really|urgently|also|just)\s+)?need|(?:get|send)(?:\s+(?:me|us))?(?=\s+${ARTICLE}amb))\s+($ARTICLE(?:$SERVICE)(?![\w'’]).*)$""",
        CASE,
    )
    private val NEED_ANYWHERE_RE = Regex("""(?<![\w'’])(?:i|we)\s+(?:(?:really|urgently|also|just)\s+)?need\s+""", CASE)
    private val FIRE_ENGINE_RE = Regex(FIRE_ENGINE, CASE)
    private val DOUBT_END_RE =
        Regex("""(?:\b(?:do|whether|if|when|why|thinks|that|game|movie|film|show|book|story|(?:you|they|he|she)\s+think|not\s+sure)|n['’]t\s+(?:think|sure|believe|know))$""", CASE)
    private val HELP_RE = Regex("""^(?:help[\s,!.]+)*(?:(?:(?:it['’]?s|this\s+is)\s+an\s+)?emergency|emergency\s+call|send\s+help|call\s+for\s+help)(?:[\s,]+(?:now|please|quick|quickly))*$""", CASE)
    /** Only a number, as it is said or as the voice normaliser writes it ("911", "9 1 1", "9:11", "triple zero"). "9/11" and "9-11" are not one. */
    private val BARE_NUMBER_RE = Regex("""^(?:(?:(?:double|triple)\s+)?(?:zero|one|two|nine|eleven|twelve|[0-9]++)(?:[\s:]+|-(?=[0-9](?![0-9]))|$)|triple\s+(?:oh|o)(?:\s+|$))+(?:[\s,]*(?:now|please|quick|quickly))*$""", CASE)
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
            """^(?:(?:please|jandal|hey\s+jandal|(?:can|could)\s+you)[\s,]+)*(?:google|search|look\s+up|remind|remember|note|text|message|whatsapp|sms|email)\b""",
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
    private val ASK_YOU_END_RE = Regex("""\b(?:can|could|will|would)\s+you$""", CASE)
    private val OTHER_CALLER_END_RE = Regex("""(?:\b(?:$CALLER|would|might|may|could|will|always|usually|did|does|to)|['’](?:ll|d))$""", CASE)

    /** A take-back directly after the call ("call 111. No, don't"), or the rest of a list item ("add lock up and call 111 to my list"). */
    private val NOT_NOW_END_RE = Regex("""(?:\bno[\s,.!]+(?:don['’]?t|do\s+not)|\bto\s+(?:my|the|our)\s+(?:\S+\s+){0,3}list)$""", CASE)

    /** "Text Mum" with nothing to say yet: what comes after "and" is the next request. */
    private val NO_WORDS_YET_RE = Regex("""^(?:(?:please|jandal|hey\s+jandal|(?:can|could)\s+you)[\s,]+)*(?:text|message|whatsapp|sms|email)\s+(?:(?:my|the)\s+)?\S+$""", CASE)

    /** The words of a search or a "how do I" end at "and call 111". */
    private val SEARCH_RE = Regex("""^(?:(?:please|jandal|hey\s+jandal|(?:can|could)\s+you)[\s,]+)*(?:google|search|look\s+up)\b""", CASE)
    private val HOW_TO_RE = Regex("""^how\s+(?:do|can)\s+(?:i|we|you)\b""", CASE)

    private val JOIN_RE = Regex("""[\s,;]+(?:and\s+then|and\s+also|and|then)\s+""", CASE)
    private val BREAK_RE = Regex("""[.,!?;]+\s+""")
    private val SENTENCE_BREAK_RE = Regex("""[.!?;]+\s+""")

    private const val CRY = """(?:quick|quickly|help|help\s+me|please|hurry|hurry\s+up|emergency|oh|my|god|no|now|hey)"""
    private val CRY_LEAD_RE = Regex("""^(?:$CRY[\s,!.]+)+""", CASE)
    private val CRY_OR_STATEMENT_RE = Regex(
        """^(?:(?:$CRY[\s,]+)+$|(?:i|we|he|she|it|they|there|theres|this|that|the|my|our|his|her|someone|somebody)(?:['’]\w+)?\s(?!.*\b(?:said|says|told\s+\w+),$))""",
        CASE,
    )
}
