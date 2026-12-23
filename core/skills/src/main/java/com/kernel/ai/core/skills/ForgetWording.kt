package com.kernel.ai.core.skills

/**
 * The ways people ask Jandal to forget something about them (#3040, #2958): "forget I'm allergic to peanuts", "forget
 * Bubbles", "forget about my old job", "forget what I told you about my ex". [read] says what such a request names, or null.
 *
 * It says what a request IS: a statement, a thing that belongs to someone, a birthday or anniversary, or a bare name.
 * Everything else ("forget it", "forget the milk", "forget to lock up") is no match and keeps its own route.
 * "Don't forget", "I'll never forget" and "did you forget" never match, because "forget" has to open the request.
 *
 * Every pattern is anchored at the start, with bounded or possessive repeats, and runs on Android's ICU engine too
 * (QuickIntentRouterForgetMemoryDeviceTest).
 */
object ForgetWording {

    /** What a request names. [explicit]: it says that Jandal was told or knows it, so "the timer" is a memory too. */
    data class Request(val query: String, val kind: Kind, val explicit: Boolean)

    enum class Kind { STATEMENT, POSSESSION, DATE, NAME }

    /** One word with no punctuation that ends a clause. */
    private const val W = "[^\\s,;:.!?]++"
    private const val AP = "['\u2019]"

    private fun re(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /** "forget X", also "just forget X", "I want you to forget X" and "you can forget X". Group 1 is X. */
    private val HEAD = re(
        "^(?:(?:i(?:${AP}d|\\s+would)?\\s+(?:want|need|like)\\s+you\\s+to|you\\s+(?:can|should))\\s++)?" +
            "(?:(?:just|please|actually|also|oh|and)\\b,?\\s++){0,3}forget\\s++(\\S.*)$",
    )

    /** "Forget about X", "forget all about X". */
    private val ABOUT = re("^(?:(?:all|everything|anything)\\s++)?about\\s++")

    /** "what I told you about X", "I said that X", "everything I've mentioned about X". */
    private val REPORTED = re(
        "^(?:(?:what|whatever|everything|anything|all)\\s++(?:that\\s++)?)?(?:i|we)(?:${AP}ve|\\s++have)?\\s++" +
            "(?:(?:just|ever|already|once)\\s++)?(?:said|told\\s++you|mentioned)\\s++(?:to\\s++you\\s++)?" +
            "(?:(?:before|earlier|today|yesterday)\\s++)?(?:(?:about|that)\\s++)?",
    )

    /** "everything you know about X", "what you've saved about X". */
    private val KNOWN = re(
        "^(?:what|whatever|everything|anything|all)\\s++(?:that\\s++)?you(?:${AP}ve|\\s++have)?\\s++" +
            "(?:(?:know|remember|saved|stored|noted|learned|learnt|got)\\s++)?(?:saved\\s++)?(?:about|on)\\s++",
    )

    /** "the fact that X", "the thing about X". */
    private val THE_FACT = re("^the\\s++(?:(?:fact|detail)\\s++(?:(?:that|about|of)\\s++)?|(?:memory|thing|part|bit)\\s++(?:that|about)\\s++)")

    /** "where I live", "who my boss is": X without the question word. */
    private val WH_CLAUSE = re("^(?:where|when|who|how|which|what)\\s++(?=(?:\\S+\\s+){0,3}?(?:i|we|my|our|i${AP}m|we${AP}re)\\s)")
    private val WH_TAIL = re("(?:\\s+(?:is|are|was|were|am))?(?:\\s+called)?$")


    /** "how old I am" is "I am old". */
    private val HOW_I_AM = re("^(\\S+)\\s+i(?:${AP}m|\\s+am)$")
    private val THAT = re("^that\\s++")
    private val TAIL = re("(?:\\s+for\\s+me|\\s+now)$")

    /** "the accident I told you about", "the address I gave you". */
    private val TOLD_TAIL = re("\\s+(?:that\\s+)?(?:i|we)(?:${AP}ve)?\\s+(?:told|gave|mentioned|shared|sent)\\b[^.!?]*$")

    private val FIRST_PERSON = re("^(?:(?:i|we)(?:${AP}(?:m|ve|d|ll|re))?|im|ive)\\s++\\S")

    /** "I said anything", "I asked", "I was ever here": about the talk itself, not a fact. */
    private val ABOUT_THE_TALK = re(
        "^(?:i|we)(?:${AP}ve)?\\s++(?:(?:just|ever|even)\\s++){0,2}" +
            "(?:asked|said|told|mentioned|brought|exist|existed|spoke|wrote|typed|did|do|was\\s++(?:ever\\s++)?here)\\b",
    )
    private val THIRD_PERSON = re("^(?:he|she|they)(?:${AP}(?:s|re|ve|d|ll))?\\s++\\S")
    private val OWNED = re("^(?:my|our|his|her|their)\\s++\\S")

    /** "Kiri's phone number", "Mum's maiden name". */
    private val NAMED_OWNER = re("^(?:$W\\s++){0,3}?\\p{L}[\\p{L}-]*${AP}s\\s++\\S")

    /** "Max is my dog", "the dog is called Max", "dinner is at six". */
    private val NAMED_STATEMENT = re(
        "^(?:$W\\s++){1,4}?(?:is|isn${AP}t|are|aren${AP}t|was|were|has|had|have|lives|lived|works|worked|likes|loves|" +
            "hates|prefers|got|goes|died|moved|turns|turned)(?:\\s|$)",
    )

    /** "the name of my dog". */
    private val THE_OF_MINE = re("^the\\s++(?:\\S++\\s++){1,5}?(?:my|our)\\s++\\S")
    private val DATE = re("\\b(?:birthdays?|anniversar(?:y|ies))\\b")
    private val DATE_LIST = re("\\bimportant\\s+(?:dates?|days?)\\b")

    /** A first word that never starts a fact about someone: a pointer, an amount, or Jandal itself. */
    private val NO_SUBJECT = setOf(
        "it", "its", "this", "that", "these", "those", "there", "theres", "thats", "lets", "a", "an", "to", "you", "your", "youre",
        "what", "whats", "who", "whos", "how", "why", "when", "where", "which", "everything", "anything", "something", "nothing", "all", "any",
        "some", "me", "us", "him", "them", "if", "not",
    )

    /** Words that no name holds: a phrase with one of these is a clause, a time or a pointer. */
    private val NOT_IN_A_NAME = NO_SUBJECT + setOf(
        "i", "we", "he", "she", "they", "my", "our", "his", "her", "their", "for", "from", "with", "in", "on", "at", "of", "by", "about",
        "as", "so", "than", "then", "or", "but", "because", "do", "does", "did", "be", "please", "ok", "okay", "yes", "no", "never", "mind",
        "today", "tonight", "tomorrow", "yesterday", "now", "later", "again", "everyone", "someone", "ever",
    )

    /** Things on the phone or in the talk: not something Jandal was told about the user. */
    private val NOT_A_MEMORY = re(
        "\\b(?:alarms?|timers?|reminders?|countdowns?|lists?|calendars?|appointments?|events?|meetings?|notes?|tasks?|" +
            "wi-?fi|bluetooth|networks?|devices?|internet|messages?|questions?|requests?|repl(?:y|ies)|answers?|chats?|" +
            "conversations?|context|instructions?|prompts?|rules?|memor(?:y|ies)|facts?|things?|stuff|everyone|weather|time)\\b",
    )
    private val NAME_WORD = Regex("\\p{L}[\\p{L}'\u2019.-]*")
    private const val MAX_NAME_WORDS = 4
    private const val MAX_DATE_WORDS = 14
    private val SPACE = Regex("\\s+")
    private val SENTENCE_END = Regex("(?<!\\b(?:Mr|Ms|Dr|St|Mrs))[.!?;]\\s|,\\s+(?=(?:he|she|they)\\b)")

    private fun words(text: String) = text.split(SPACE).filter { it.isNotEmpty() }

    private fun bare(word: String) = word.lowercase().filter { it.isLetterOrDigit() || it == '-' }

    /** The words after "forget", or null when "forget" does not open [text] (leads already removed). */
    private fun afterForget(text: String): String? =
        HEAD.matchEntire(text.trim())?.groupValues?.get(1)?.trimEnd { it.isWhitespace() || it in ".!?," }?.takeIf { it.isNotEmpty() }

    /** What [text] asks to forget, with its leads and sign-offs already removed ([RouterLeads]); null when it names no fact. */
    fun read(text: String): Request? {
        val said = afterForget(RouterLeads.stripTrailingSignOffs(text)) ?: return null
        var rest = said
        var explicit = false
        val report = listOf(KNOWN, REPORTED).firstNotNullOfOrNull { it.find(rest) }
        if (report != null) {
            rest = rest.substring(report.value.length)
            explicit = report.value.trim().endsWith("about", ignoreCase = true) || KNOWN.containsMatchIn(said)
        } else {
            for (lead in listOf(ABOUT, THE_FACT)) rest = rest.replaceFirst(lead, "")
            if (WH_CLAUSE.containsMatchIn(rest)) rest = rest.replaceFirst(WH_CLAUSE, "").replaceFirst(HOW_I_AM, "I am $1").replaceFirst(WH_TAIL, "")
        }
        val fact = THAT.containsMatchIn(rest)
        rest = rest.replaceFirst(THAT, "").replaceFirst(TAIL, "").trim()
        if (rest.isEmpty() || DATE_LIST.containsMatchIn(rest)) return null
        val kind = kindOf(rest, explicit, isFact = fact) ?: return null
        val query = if (rest.startsWith("the ", ignoreCase = true)) rest.replaceFirst(TOLD_TAIL, "") else rest
        return Request(query, kind, explicit)
    }

    private fun kindOf(rest: String, explicit: Boolean, isFact: Boolean): Kind? {
        val words = words(rest)
        val first = bare(words.first())
        if (first in NO_SUBJECT || ABOUT_THE_TALK.containsMatchIn(rest)) return null
        // Who owns a clock item, a list or a message does not make it a memory; a statement about one is ("the alarm code is 12").
        val isObject = !explicit && NOT_A_MEMORY.containsMatchIn(rest)
        // A birthday goes with any words around it: "the wedding anniversary", "Mum's birthday is 3 June".
        if (!isObject && DATE.containsMatchIn(rest) && words.size <= MAX_DATE_WORDS) return Kind.DATE
        if (FIRST_PERSON.containsMatchIn(rest) || THIRD_PERSON.containsMatchIn(rest)) return Kind.STATEMENT
        if (NAMED_STATEMENT.containsMatchIn(rest)) return Kind.STATEMENT
        if (isObject) return null
        if (OWNED.containsMatchIn(rest) || NAMED_OWNER.containsMatchIn(rest)) return Kind.POSSESSION
        if (first == "the") {
            return Kind.POSSESSION.takeIf { explicit || THE_OF_MINE.containsMatchIn(rest) || TOLD_TAIL.containsMatchIn(rest) }
        }
        return if (isFact) null else Kind.NAME.takeIf { isName(rest) }
    }

    /** One to four words, none of them a small word: "Bubbles", "Mr Whiskers", "Bubbles the fish", "Hemi and Mere". */
    private fun isName(rest: String): Boolean {
        // "Forget Bubbles. She was my fish." names Bubbles; "forget pizza. I want sushi" goes on talking.
        val end = SENTENCE_END.find(rest)?.range?.first
        if (end != null && !rest.first().isUpperCase()) return false
        val words = words(if (end == null) rest else rest.substring(0, end))
        if (words.size > MAX_NAME_WORDS || words.any { !NAME_WORD.matches(it) || bare(it) in NOT_IN_A_NAME }) return false
        return bare(words.last()) !in setOf("the", "and")
    }

    /** How a user message asks to forget, for the check on the model's reply (#3040). */
    enum class Asked { NO, IN_PASSING, OUTRIGHT }

    /** "it" on its own is "never mind", and "to" is a task. */
    private const val NOT_NEVER_MIND = "(?!(?:(?:about\\s+)?it|to|me\\s+not)\\b)"
    private val OUTRIGHT = re(
        "^(?:(?:everything|anything|all|what|whatever)\\b|(?:about\\s+)?(?:me|my|our|us|him|her|them|i${AP}m|im|i|we)\\b|the\\s+fact\\b|" +
            "(?:any|all|the|your)\\s+(?:\\S+\\s+){0,2}?memor(?:y|ies)\\b)",
    )
    private val ANYWHERE = re(
        "(?:^|[.!?,;:]\\s*|\\b(?:and|so|then|please|just|jandal|(?:can|could|would)\\s+you|you\\s+to)\\s+)(?:(?:just|please)\\s+){0,2}" +
            "forget\\s+$NOT_NEVER_MIND\\S",
    )

    /** Requests the router does not read: "stop remembering my address", "would you mind forgetting it", "I want that forgotten". */
    private val OTHER_REQUEST = re("^(?:please\\s+)?stop\\s+remembering\\s|\\bmind\\s+forgetting\\s|\\bi\\s+(?:want|need)\\s[^.!?]{1,60}\\sforgotten\\b")
    private val TALK_LEAD = re("^(?:what|everything|anything|all)\\s+")
    private val MEMORY_WORD = re("\\bmemor(?:y|ies)\\b")

    /**
     * [Asked.OUTRIGHT]: the message is a request to forget something about the user. [Asked.IN_PASSING]: it holds one, or
     * may only mean "never mind" ("forget the meeting").
     */
    fun asked(message: String): Asked {
        val lead = RouterLeads.strip(message)
        val text = RouterLeads.stripTrailingSignOffs(lead.text)
        if (OTHER_REQUEST.containsMatchIn(text)) return Asked.OUTRIGHT
        if (message.trim().endsWith("?") && !lead.politeQuestion) return Asked.NO
        if (!ANYWHERE.containsMatchIn(text)) return Asked.NO
        val rest = afterForget(text) ?: return Asked.IN_PASSING
        // "I want to forget my ex": their own forgetting.
        if (message.trim().removeSuffix(lead.text).trim().endsWith(" to", ignoreCase = true)) return Asked.IN_PASSING
        if (read(text) != null) return Asked.OUTRIGHT
        val isTalk = ABOUT_THE_TALK.containsMatchIn(rest.replaceFirst(TALK_LEAD, ""))
        // "forget all my memories" is about the user, "forget my notes" is not.
        val isObject = NOT_A_MEMORY.containsMatchIn(rest.replace(MEMORY_WORD, ""))
        return if (!isTalk && !isObject && OUTRIGHT.containsMatchIn(rest)) Asked.OUTRIGHT else Asked.IN_PASSING
    }
}
