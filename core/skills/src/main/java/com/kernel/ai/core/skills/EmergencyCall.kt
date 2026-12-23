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
        val text = NUMBER_LEAD_RE.replaceFirst(contact.trim(), "")
        val parts = mutableListOf<NumberPart>()
        var end = 0
        while (true) {
            val match = NUMBER_PART_RE.matchAt(text, end) ?: break
            val (times, digit, digits, stop) = match.destructured
            val said = digits.ifEmpty { DIGIT_WORDS.getValue(digit.lowercase()) }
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
    fun serviceIn(contact: String): String? = SERVICE_RE.find(contact.trim())?.groupValues?.get(1)

    /**
     * The target of an emergency call said in one of the sentences of [input] ("Help! Call 111!", "He's not breathing, call 111").
     * After a comma it counts only behind a cry for help or a statement, so "If there is a fire, call 111" and "My mum said, call
     * 111" do not. When [lost] is true the route has already dropped the words, so any comma will do.
     */
    fun commandIn(input: String, lost: Boolean): String? {
        var start = 0
        for (cut in BREAK_RE.findAll(input).map { it.range.last + 1 } + sequenceOf(input.length)) {
            val before = input.substring(0, start).trim()
            val allowed = start == 0 || input.length <= RouterClauses.PASTE_CHARS &&
                (!before.endsWith(',') || lost || CRY_OR_STATEMENT_RE.containsMatchIn(before.split(SENTENCE_BREAK_RE).last()))
            if (allowed) commandAtStart(input.substring(start))?.let { return it }
            start = cut
        }
        return null
    }

    /** The target when [text] itself starts with the emergency call. */
    fun commandAtStart(text: String): String? {
        val said = RouterLeads.strip(CRY_LEAD_RE.replaceFirst(text.trim(), "")).text
        return CALL_RE.matchEntire(said)?.let { target(it.groupValues[1]) }
    }

    private class NumberPart(val digits: String, val stopAfter: Boolean)

    private const val MIN_DIGITS = 3
    private const val MAX_COUNT_DIGITS = 2
    private const val SENTENCE_STOPS = ".,!?;:"

    private val REPEATS = mapOf("double" to 2, "triple" to 3)
    private val DIGIT_WORDS = mapOf(
        "zero" to "0", "oh" to "0", "o" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
        "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9",
    )
    private val CASE = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)

    private const val SERVICE =
        """ambulance(?:\s+service)?|police|cops|fire\s+(?:brigade|service|department)|emergency\s+services?"""

    /** "the number 111", "emergency number 111", "the police on 111". */
    private val NUMBER_LEAD_RE =
        Regex("""^(?:(?:the\s+)?(?:emergency\s+)?number\s+|(?:(?:the|an)\s+)?(?:$SERVICE)\s+(?:on|at)\s+)""", CASE)

    /** One said or written part of a number, with the separators after it. A word or a unit ("5th", "one's") is not one. */
    private val NUMBER_PART_RE = Regex(
        """(?:(?:(double|triple)\s+)?(zero|oh|o|one|two|three|four|five|six|seven|eight|nine)|([0-9]+))(?![\w'’])([\s().,!?;:-]*)""",
        CASE,
    )

    /** The service, then the end, a sentence stop, or a word that goes on about the emergency. */
    private val SERVICE_RE = Regex(
        """^(?:(?:for|me|us)\s+)?((?:(?:an|a|the)\s+)?(?:$SERVICE))""" +
            """(?=\s*$|\s*[.,!?;:]|\s+(?:now|please|quick|quickly|right|immediately|straight|urgently|asap|for|to|because|before|and|""" +
            """i|i'm|i’m|he|she|they|it|we|you|there|theres|my|our|his|her|a|the|someone|somebody|don't|don’t)\b)""",
        CASE,
    )

    private val CALL_RE = Regex("""^(?:call|ring|dial|phone)\s+(.+)$""", CASE)
    private val BREAK_RE = Regex("""[.,!?;]+\s+""")
    private val SENTENCE_BREAK_RE = Regex("""[.!?;]+\s+""")

    private const val CRY = """(?:quick|quickly|help|help\s+me|please|hurry|hurry\s+up|emergency|oh|my|god|no|now|hey)"""
    private val CRY_LEAD_RE = Regex("""^(?:$CRY[\s,!.]+)+""", CASE)
    private val CRY_OR_STATEMENT_RE = Regex(
        """^(?:(?:$CRY[\s,]+)+$|(?:i|we|he|she|it|they|there|theres|this|that|the|my|our|his|her|someone|somebody)(?:['’]\w+)?\s(?!.*\b(?:said|says|told\s+\w+),$))""",
        CASE,
    )
}
