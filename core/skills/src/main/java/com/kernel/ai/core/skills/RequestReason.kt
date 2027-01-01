package com.kernel.ai.core.skills

/**
 * #3378: "set an alarm for 6 am my boss will be annoyed if I'm late". The "if" belongs to the reason, which is a sentence of its own after
 * a complete request, so the request is no conditional one. ICU-safe: no lookbehind, and no repeated group with overlapping alternatives.
 */
internal object RequestReason {

    private const val MAX_CHARS = 240

    private const val TIME_END = "(?:\\d{1,2}(?:[:. ]\\d{2})?(?: ?[ap]\\.?m\\b\\.?)?|(?:o['\u2019]clock|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|" +
        "forty five|noon|midday|midnight|today|tonight|tomorrow|morning|afternoon|evening|night|minutes?|mins?|hours?|seconds?|secs?)\\b)"

    private const val WHO = "(?:(?:i|we|he|she|they|it|there)(?:['\u2019](?:ll|m|ve|d|s|re))?|(?:my|our|his|her|their|the) (?!(?:day|next|morning|same|other)\\b)[\\p{L}'\u2019-]+|mum|dad)"

    /** Groups: the request, up to its time; the reason. */
    private val REQUEST_THEN_REASON = Regex(
        "^(.+? $TIME_END)[,.;!]* (?:(?:because|cos|cause|since|otherwise|or else|or|so) )?($WHO (?!(?:mean|meant|think|guess|said)\\b)[^ ].* if .+)$",
        RegexOption.IGNORE_CASE,
    )

    /** "I want to know if it rains" asks something, so it is no reason. */
    private val ASKS_IF = Regex("\\b(?:know|wonder|wondering|check|see|ask|tell|say|sure|find out|remember) (?:me )?if\\b", RegexOption.IGNORE_CASE)

    /** "I only need it if I'm working", "it should ring if it rains": the reason speaks of the alarm itself, so its "if" is a condition. */
    private val ABOUT_THE_REQUEST = Regex(
        "\\b(?:only|unless|alarms?|timers?|reminders?|woken|waking|wak(?:e|es|en) (?:me|us))\\b|" +
            "\\b(?:needs?|wants?|use|set|like|cancel|skip|ignore|stop|delete|bother|play|start) (?:[a-z'\u2019]+ ){0,2}?(?:it|one|that|this)\\b|" +
            "\\bit\\b.{0,30}\\b(?:rings?|ringing|go|goes|going|sounds?|beeps?|plays?|runs?|starts?|needs?|needed|set|on)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val SPACES = Regex("\\s+")

    /** The request in [text] without its reason, or null when the "if" can be a condition on the request. */
    fun requestIn(text: String): String? {
        if (text.length > MAX_CHARS || !text.contains(" if ", ignoreCase = true)) return null
        val (request, reason) = REQUEST_THEN_REASON.find(text.trim().replace(SPACES, " "))?.destructured ?: return null
        return request.takeUnless { ASKS_IF.containsMatchIn(reason) || ABOUT_THE_REQUEST.containsMatchIn(reason.substringBefore(" if ")) || it.contains(" if ", ignoreCase = true) }
    }
}
