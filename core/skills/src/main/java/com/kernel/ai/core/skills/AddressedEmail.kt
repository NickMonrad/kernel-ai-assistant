package com.kernel.ai.core.skills

/**
 * #3329: reads "Email demo@example.com saying hello" and "Send an email to … with the subject Friday and tell them I'll be late" as one
 * email, with the address, the subject and the text as they were written.
 *
 * It reads only a request that starts with the email verb and then the address. So an address in a note, a reminder, a memory or a question
 * starts no email. A name in place of the address is read only with a subject, because the other forms have their own patterns. Words that it
 * doesn't know ("… and ask them to call me") give null, and the request keeps the route that it has without this reader.
 */
internal object AddressedEmail {

    sealed interface Reading {
        /** At least one of [subject] and [body] is there. */
        data class Draft(val contact: String, val subject: String?, val body: String?) : Reading {
            val params: Map<String, String>
                get() = listOfNotNull("contact" to contact, subject?.let { "subject" to it }, body?.let { "body" to it }).toMap()
        }

        /** "Email demo@example.com saying hello. Actually, don't.": no email starts. */
        data object TakenBack : Reading
    }

    fun read(input: String): Reading? {
        val text = RouterLeads.strip(input).text.trim()
        val head = HEAD_RE.find(text)
        if (head == null) {
            val send = SEND_RE.find(text) ?: return null
            val (address, rest) = addressAt(text.substring(send.range.last + 1)) ?: return null
            return AN_EMAIL_RE.find(rest)?.let { readRest(address, rest.substring(it.range.last + 1)) }
        }
        val said = text.substring(head.range.last + 1)
        addressAt(said)?.let { (address, rest) -> return readRest(address, rest) }
        val name = NAME_RE.find(said) ?: return null
        val contact = name.groupValues[1]
        if (!isName(contact)) return null
        // A name with a subject alone is read here only when the older pattern would put "with the" in the name.
        return readRest(contact, said.substring(name.range.last + 1)).takeIf { it !is Reading.Draft || it.subject != null }
    }

    /** True when the words after this request belong to its text, so nothing in them is a request of its own. */
    fun ownsWhatFollows(text: String): Boolean = read(text).let { it is Reading.TakenBack || (it as? Reading.Draft)?.body != null }

    /** "Hello. Actually, don't.": the last words of [text] take the email back. "I'll get the milk. Don't bother." is a text. */
    fun isTakenBack(text: String): Boolean {
        val last = text.takeLast(LAST_CHARS)
        return CUT_RE.findAll(last).any {
            val end = last.substring(it.range.last + 1)
            (BACK_LEAD_RE.containsMatchIn(end) && RememberTurn.isClearTakeBack(end)) || RememberTurn.sendTakeBack(end).let { named -> named != null && named != "text" }
        }
    }

    private fun readRest(contact: String, rest: String): Reading? {
        if (isTakenBack(rest)) return Reading.TakenBack
        // "Email demo@example.com: running late"
        COLON_RE.find(rest)?.let { return draft(contact, null, rest.substring(it.range.last + 1)) }
        BODY_START_RE.find(rest)?.let { mark -> return bodyFirst(contact, rest.substring(mark.range.last + 1)) }
        val mark = SUBJECT_START_RE.find(rest) ?: return null
        val words = rest.substring(mark.range.last + 1)
        val isNamed = WITH_THE_RE.containsMatchIn(mark.value)
        val end = BODY_MARK_RE.findAll(words).firstOrNull { it.range.first > 0 && !isInSubject(words.substring(0, it.range.first), it.value, isNamed) }
        val subject = words.substring(0, end?.range?.first ?: words.length)
        // "About dinner and text Sam saying I'm late", "… and ask them to call me": the second request is no part of the subject.
        if (holdsRequest(subject) || ASKS_MORE_RE.containsMatchIn(subject)) return null
        // "About lunch" on its own has its pattern already.
        if (end == null && !isNamed) return null
        return draft(contact, subject, end?.let { words.substring(it.range.last + 1) })
    }

    private fun holdsRequest(subject: String): Boolean = RouterClauses.holdsRequest(subject) || MORE_HEAD_RE.containsMatchIn(subject)

    private fun bodyFirst(contact: String, said: String): Reading? {
        val last = said.takeLast(LAST_CHARS)
        val tail = SUBJECT_TAIL_RE.findAll(last).lastOrNull { it.range.first > 0 && !GOVERNS_WITH_RE.containsMatchIn(last.substring(0, it.range.first).trimEnd()) }
        val subject = tail?.let { last.substring(it.range.last + 1).trim() }?.takeIf { it.split(SPACES_RE).size <= MAX_SUBJECT_WORDS }
            ?: return draft(contact, null, said)
        if (holdsRequest(subject)) return null
        return draft(contact, subject, said.dropLast(last.length - tail.range.first).trimEnd().trimEnd(','))
    }

    private fun draft(contact: String, subject: String?, body: String?): Reading? {
        val about = subject?.trim()?.trimEnd(',', ';')?.takeIf { it.isNotEmpty() }
        val text = body?.trim()?.takeIf { it.isNotEmpty() }
        return if (about == null && text == null) null else Reading.Draft(contact, about, text)
    }

    /** The address at the start of [text], as written or as spoken ("demo at example dot com"), and the words after it. */
    private fun addressAt(text: String): Pair<String, String>? {
        ADDRESS_RE.find(text)?.let { return it.value to text.substring(it.range.last + 1) }
        val spoken = SPOKEN_RE.find(text) ?: return null
        val (local, domain) = spoken.destructured
        val name = SYMBOL_RE.replace(local) { SYMBOLS.getValue(it.groupValues[1].lowercase()) }
        return "$name@${DOT_RE.replace(domain, ".")}".lowercase() to text.substring(spoken.range.last + 1)
    }

    /** One person: "Jess and Sam" stays with the model. Speech is often all lower case, and the subject after the name says that this is an email. */
    private fun isName(contact: String): Boolean = contact.lowercase() !in PRONOUNS && !AND_RE.containsMatchIn(contact) && (RouterFrames.isRecipientPhrase(contact) ||
        RouterFrames.isRecipientPhrase(contact.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }))

    /**
     * "About my body corporate", "about what people are saying online", "about an error that says disk full": the mark is a word of the
     * subject, not the start of the text. [isNamed]: the user said "with the subject".
     */
    private fun isInSubject(before: String, mark: String, isNamed: Boolean): Boolean {
        val word = mark.trim(' ', ',', ';', ':').lowercase()
        val last = before.trim().substringAfterLast(' ').lowercase()
        return when {
            word == "saying" -> SAYS_RE.containsMatchIn(last)
            word.startsWith("that") -> !isNamed
            else -> word in NOUNS && last in DETERMINERS
        }
    }

    /** True for one address, or more with commas between them, and nothing else. */
    fun isCleanAddress(text: String): Boolean = text.split(',', ';').all { CLEAN_RE.matches(it.trim()) }

    /** "demo@example.com and ask them to call me" as a contact: an older pattern took the words behind the address too. */
    fun hasWordsBehindAddress(intent: QuickIntentRouter.MatchedIntent): Boolean =
        intent.intentName == "send_email" && intent.params["contact"].orEmpty().let { ADDRESS_RE.containsMatchIn(it.trim()) && !isCleanAddress(it) }

    private val NOUNS = setOf("message", "body")
    private val DETERMINERS = setOf("the", "a", "an", "my", "your", "our", "his", "her", "their", "this", "that", "text", "voice")
    private val PRONOUNS = setOf("him", "her", "them", "it", "someone", "somebody")
    private val AND_RE = Regex("\\sand\\s", RegexOption.IGNORE_CASE)
    private val SAYS_RE = Regex("(?:^(?:is|are|was|were|been|be|keeps?|kept)|['\u2019](?:s|re|m))$")
    private const val MAX_SUBJECT_WORDS = 8

    /** A take-back and a subject after the text stand at its end. A long text is read no further than this. */
    private const val LAST_CHARS = 120

    private const val EMAIL = "e[- ]?mail"
    private val HEAD_RE = Regex("^(?:send\\s+(?:an?\\s+)?(?:quick\\s+)?)?$EMAIL\\s+(?:to\\s+)?", RegexOption.IGNORE_CASE)
    private val SEND_RE = Regex("^send\\s+", RegexOption.IGNORE_CASE)
    private val AN_EMAIL_RE = Regex("^\\s+an?\\s+$EMAIL\\b", RegexOption.IGNORE_CASE)

    private val CLEAN_RE = Regex("[^\\s@<>\"():\\[\\]]+@[^\\s@<>\"():\\[\\].]+\\.[^\\s@<>\"():\\[\\]]+")
    private const val ENDS = "(?=$|[\\s,;:.!?])"
    private val ADDRESS_RE = Regex("^[^\\s@<>\"(),:;\\[\\]]+@[\\p{L}\\p{N}-]+(?:\\.[\\p{L}\\p{N}-]+)+$ENDS")
    private val SPOKEN_RE = Regex(
        "^([\\p{L}\\p{N}._+-]+(?:\\s{1,3}(?:dot|underscore|dash|hyphen|plus)\\s{1,3}[\\p{L}\\p{N}._+-]+)*)\\s{1,3}at\\s{1,3}" +
            "([\\p{L}\\p{N}-]+(?:(?:\\s{1,3}dot\\s{1,3}|\\.)[\\p{L}\\p{N}-]+)*(?:\\s{1,3}dot\\s{1,3}|\\.)\\p{L}{2,})$ENDS",
        RegexOption.IGNORE_CASE,
    )
    private val SYMBOLS = mapOf("dot" to ".", "underscore" to "_", "dash" to "-", "hyphen" to "-", "plus" to "+")
    private val SYMBOL_RE = Regex("\\s+(dot|underscore|dash|hyphen|plus)\\s+", RegexOption.IGNORE_CASE)
    private val DOT_RE = Regex("\\s+dot\\s+", RegexOption.IGNORE_CASE)
    private val SPACES_RE = Regex("\\s+")

    private const val SUBJECT = "(?:subject(?:\\s+line)?|title)"
    private const val WITH_THE = "with\\s+(?:the|a)\\s+$SUBJECT(?:\\s+of)?"
    private const val SUBJECT_MARK = "(?:$WITH_THE|(?:with\\s+)?subject(?:\\s+line)?|about|regarding|re)(?:\\s*:\\s*|\\s+)(?=\\S)"
    private val WITH_THE_RE = Regex("\\b$WITH_THE\\b", RegexOption.IGNORE_CASE)
    private val SUBJECT_START_RE = Regex("^[\\s,]*(?:and\\s+)?$SUBJECT_MARK", RegexOption.IGNORE_CASE)

    /** One to three words, then the subject. */
    private val NAME_RE = Regex("^([\\p{L}'\u2019-]+(?:\\s+[\\p{L}'\u2019-]+){0,2}?)(?=,?\\s+(?:and\\s+)?$SUBJECT_MARK)", RegexOption.IGNORE_CASE)

    /** "Tell them I'll be late" gives the text. "Tell them about the party" and "tell them to call me" only describe it. */
    private const val TELL_THEM = "(?:tell(?:ing)?\\s+(?:them|him|her)|let(?:ting)?\\s+(?:them|him|her)\\s+know)(?:\\s+that)?" +
        "(?!\\s+(?:about|to|of|what|how|when|where|why|who|which|if|whether|not)\\b)"
    private const val TEXT_MARK = "(?:saying|that\\s+says|(?:and|to)\\s+say|(?:(?:and|to)\\s+)?$TELL_THEM|containing|" +
        "(?:and|with)\\s+(?:the|a)\\s+(?:body|message|text)(?!\\s+(?:from|about|to|of|on|in|for|that|which|you|he|she|they|we)\\b)|" +
        "(?:and\\s+|with\\s+)?body|with\\s+message|(?:and\\s+)?message(?=\\s*:))(?:\\s*:\\s*|\\s+)(?=\\S)"
    private val BODY_MARK_RE = Regex("[\\s,;]$TEXT_MARK", RegexOption.IGNORE_CASE)

    /** "That I'll be late" and "I'm running late" are a text, "that recipe" is a thing. */
    private const val THAT = "that\\s+(?=(?:i|we|you|he|she|it|they|there|the|my|our|his|her|their)\\b)|(?=(?:i|we)\\b)"
    private val BODY_START_RE = Regex("^[\\s,;]+(?:$TEXT_MARK|$THAT)", RegexOption.IGNORE_CASE)
    private val COLON_RE = Regex("^\\s*:\\s*(?=\\S)")

    /** Heads of a second request that [RouterClauses] doesn't split at. */
    private val MORE_HEAD_RE = Regex(
        "(?:[.?!;,]\\s+|\\b(?:and|then)\\s+)(?:(?:take|leave)\\s+a\\s+note|reply\\s+to|whatsapp)\\b|\\bplus\\s+text\\s", RegexOption.IGNORE_CASE,
    )
    private val ASKS_MORE_RE = Regex("\\band\\s+(?:ask|tell|let|say)\\b", RegexOption.IGNORE_CASE)

    /** "… saying hello with the subject Test". In "the subject you picked" and "help with the subject maths" it is part of the text. */
    private val SUBJECT_TAIL_RE = Regex(
        "[\\s,;.](?:and\\s+)?(?:with\\s+(?:(?:the|a)\\s+)?subject(?:\\s+line)?(?:\\s+of)?(?:\\s*:\\s*|\\s+)|subject(?:\\s+line)?\\s*:\\s*)" +
            "(?!(?:i|we|you|he|she|it|they|that|which|is|was|are|and|or|but|to|at|in|on|for|matter)\\b)(?=\\S)",
        RegexOption.IGNORE_CASE,
    )
    private val GOVERNS_WITH_RE = Regex("\\b(?:(?:reply|respond|answer|write|send|e?mail|text)(?:\\s+\\S+){0,2}|help|helped|problems?|issues?|trouble|struggling|stuck|start|started|deal|dealing|agree|happy|ok|okay|fine|familiar|wrong|do)$", RegexOption.IGNORE_CASE)

    private const val BACK_LEAD = "(?:actually|no|nah|wait|oh|on\\s+second\\s+thoughts?)\\b"
    private val BACK_LEAD_RE = Regex("^$BACK_LEAD", RegexOption.IGNORE_CASE)
    private val CUT_RE = Regex("[.!?]\\s+|[\\s,;](?=$BACK_LEAD)", RegexOption.IGNORE_CASE)
}
