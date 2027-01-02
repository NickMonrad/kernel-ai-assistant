package com.kernel.ai.core.skills

/**
 * #3408: "set a 20 minute timer and call it rice" names the timer, and was read as a phone call to "it rice". [joined] writes it as "set a 20
 * minute timer called rice", which [AlarmName], [TimerWording] and the list patterns read. "And call Mum" is a call. ICU-safe: no lookbehind.
 */
internal object CallItName {

    /** What can be named like this. A reminder has no name. */
    val INTENTS = setOf("set_alarm", "set_timer", "create_list")

    private val NAMES_IT = Regex(
        "(?:,?\\s+(?:and|then|and\\s+then)|[,;]|[.!]+(?=\\s))\\s+(?:(?:please|also|just|then)\\s+)*(call|name|label|title)\\s+(it|the\\s+(?:alarm|timer|list))\\s+(?=\\S)",
        RegexOption.IGNORE_CASE,
    )

    /** "Call it off", "call it back", "call it a day": no name. */
    private val NO_NAME = Regex(
        "^(?:off|back|again|later|now|quits|a\\s+(?:day|night)|when|if|in|on|at|for|from|to|after|before|something|whatever|and|or|so|because|please|thanks)\\b", RegexOption.IGNORE_CASE,
    )

    /** "Call the alarm company" and "call it support", as speech writes "IT", are calls. */
    private val NOT_NAMED = Regex("^(?:support|help\\s*desk|desk|department|team|guys?|person|people|services?|company|monitoring|installers?|number)\\b", RegexOption.IGNORE_CASE)

    private val SENTENCE_END = Regex("[.!?;]\\s+")

    /** "Rice for 20 minutes", said before the length. Groups: the name, the length. */
    private val NAME_THEN_LENGTH = Regex("^((?:[^\\s,.;!?]+\\s+){1,4}?)(for\\s+[^,.;!?]*?\\b(?:hours?|hrs?|minutes?|mins?|seconds?|secs?)\\b)", RegexOption.IGNORE_CASE)

    sealed interface Reading {
        /** [text] is the message with "called". */
        data class Named(val text: String) : Reading

        /** "And call it off": no name and no phone call, so the model reads the message. */
        object NoName : Reading
    }

    /** Null when [text] names nothing. [sets] tells what a request sets up, as its intent. */
    fun joined(text: String, sets: (String) -> String?): Reading? {
        var reading: Reading? = null
        // "… call it eggs, and set a timer for 10 minutes and call it toast"
        repeat(QuickIntentRouter.RouteResult.Clauses.MAX_CLAUSES) {
            reading = when (val next = joinedOnce((reading as? Reading.Named)?.text ?: text, sets)) {
                null -> return reading
                Reading.NoName -> return next
                else -> next
            }
        }
        return reading
    }

    private fun joinedOnce(text: String, sets: (String) -> String?): Reading? {
        if (text.length > RouterClauses.PASTE_CHARS) return null
        val match = NAMES_IT.find(text) ?: return null
        val name = text.substring(match.range.last + 1)
        val it = match.groupValues[2]
        if ((it == "IT" && text.any(Char::isLowerCase)) || NOT_NAMED.containsMatchIn(name) || EmergencyCall.target(name) != null) return null
        val sentences = text.substring(0, match.range.first).split(SENTENCE_END)
        val intent = sets(sentences.last())
        // "Remind me to check the rice at 5pm. Call it dinner.": a reminder has no name, and nobody is rung.
        if (intent == "add_reminder" && match.value.first() in ".!;") return Reading.NoName
        // In a note or a text the words stay as they were said.
        if (intent !in INTENTS || sentences.dropLast(1).any(RouterClauses::hasHead)) return null
        if (it.startsWith("the", ignoreCase = true) && !it.endsWith(intent!!.substringAfter('_'), ignoreCase = true)) return null
        // "Name it after Mum" was never a call: the timer is set without a name, as before.
        if (NO_NAME.containsMatchIn(name)) return Reading.NoName.takeIf { match.groupValues[1].equals("call", ignoreCase = true) }
        val before = text.substring(0, match.range.first)
        val lengthLast = if (intent == "set_timer") NAME_THEN_LENGTH.find(name) else null
        val rest = lengthLast?.let { found -> "${found.groupValues[2]} called ${found.groupValues[1].trim()}${name.substring(found.range.last + 1)}" } ?: "called $name"
        return Reading.Named("$before $rest")
    }

    private val TIMER_WITHOUT_LENGTH = Regex("^(.*\\btimer) (?:called|named) ((?!.*(?:\\d| for | and )).[^,.;!?]*)[.!]*$", RegexOption.IGNORE_CASE)

    /** "Set a timer called rice": the request and the name, so that the app asks how long and keeps the name. */
    fun timerWithoutLength(text: String): Pair<String, String>? =
        TIMER_WITHOUT_LENGTH.find(text.trim())?.let { it.groupValues[1] to RouterLeads.stripTrailingSignOffs(it.groupValues[2]).trim() }
}
