package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.natives.AskedFact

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

    enum class Kind { STATEMENT, POSSESSION, DATE, NAME, EVERYTHING }

    /** The query of a request to forget all of it. The forget flow answers it with a fixed line and deletes nothing. */
    const val EVERYTHING = "everything"

    /** One word with no punctuation that ends a clause. */
    private const val W = "[^\\s,;:.!?]++"
    private const val AP = "['\u2019]"

    private fun re(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private val SPACES = Regex("\\s{2,}")

    /**
     * [text] with each run of spaces as one space, or one line break when it holds one. Every function here that takes a message reads it
     * like this: a pattern that looks for "spaces, then a word" tries each space of a run, so 8,000 of them took seconds.
     */
    private fun oneSpace(text: String): String = text.replace(SPACES) { run -> if (run.value.any { it == '\n' || it == '\r' }) "\n" else " " }

    /** Words people start with: "yeah nah, forget X", "um can you like forget X". */
    private const val FILLER =
        "(?:(?:um+|uh+|er+|erm|hmm+|like|yeah|yep|yes|nah|no|ok|okay|right|well|so|oh|hey|look|sorry|actually|just|please|also|and|now|then|jandal|" +
            "(?:can|could|would)\\s+you)\\b,?\\s++)"

    /** "forget X", also "just forget X", "I want you to forget X", "you can forget X" and "stop remembering X". Group 1 is X. */
    private val HEAD = re(
        "^$FILLER{0,6}(?:(?:i(?:${AP}d|\\s+would)?\\s+(?:want|need|like)\\s+you\\s+to|you\\s+(?:can|should))\\s++)?" +
            "$FILLER{0,2}(?:forget|stop\\s+remembering|(?:do\\s+you\\s+|you\\s+)?mind\\s+forgetting)\\s++(\\S.*)$",
    )

    /** "I want my address forgotten". Group 1 is X. */
    private val WANT_FORGOTTEN = re("^$FILLER{0,6}i(?:\\s+(?:want|need)|${AP}d\\s+like)\\s++(\\S.{0,80}?)\\s+(?:to\\s+be\\s+)?forgotten$")

    /** Other verbs name a memory only with words that say so: "delete what you know about X", "wipe X from your memory". Group 2 is X. */
    private val DELETE_HEAD = re("^$FILLER{0,6}(delete|remove|erase|wipe|clear|reset|take|get\\s+rid\\s+of)\\s++(\\S.*)$")
    private val FROM_MEMORY = re("\\s+(?:from|out\\s+of)\\s+(?:memory|your\\s+(?:memory|memories|records|mind|head))$")

    /** "delete that I'm vegan": a statement about the user is a memory. */
    private val THAT_I = re("^that\\s+(?:i|i${AP}?m|i${AP}ve|we|my|our)\\s")

    /** "delete what I told you about my job", "get rid of everything about my ex". */
    private val TOLD_ABOUT = re("^(?:what|whatever|everything|anything|all)\\s+(?:that\\s+)?(?:i|we)(?:${AP}ve)?\\s+(?:(?:just|ever|already)\\s+)?(?:told\\s+you|said|mentioned)\\b")
    private val ALL_ABOUT = re("^(?:everything|anything|all)\\s+about\\s+\\S")

    /** "the memory that X", "your memory of X", "any memories about X". */
    private val MEMORY_OF = re("^(?:(?:the|your|my|any|all|that)\\s++){0,3}memor(?:y|ies)\\s++(?:that|about|of|on)\\s++")

    /** "everything", "everything you know about me", "me", "all my memories". */
    private val ALL_ABOUT_ME = re(
        "^(?:(?:all\\s+)?(?:about\\s+)?(?:me|myself)|(?:everything|anything|all|what|whatever)\\s+(?:that\\s+)?" +
            "(?:(?:you(?:${AP}ve|\\s+have)?(?:\\s+(?:know|remember|saved|stored|learned|learnt|got|have))?|i(?:${AP}ve|\\s+have)?\\s+(?:ever\\s+)?(?:told\\s+you|said))\\s+)?" +
            "(?:about|on)\\s+(?:me|myself|us)|everything\\s+(?:that\\s+)?you(?:${AP}ve|\\s+have)?\\s+(?:know|remember|saved|stored|learned|learnt)|" +
            "(?:(?:all|the|your|my|of|whole|entire)\\s+){1,4}memor(?:y|ies))(?:\\s+(?:of|about)\\s+me)?$",
    )
    private val EVERYTHING_BARE = re("^(?:absolutely\\s+)?everything(?:\\s+(?:that\\s+)?(?:i|we)(?:${AP}ve)?\\s+(?:ever\\s+)?(?:told\\s+you|said|talked\\s+about|discussed))?$")

    /** "Forget about X", "forget all about X". */
    private val ABOUT = re("^(?:(?:all|everything|anything)\\s++(?:about|on)|about)\\s++")

    /** "what I told you about X", "I said that X", "everything I've mentioned about X". */
    private val REPORTED = re(
        "^(?:that\\s++)?(?:(?:what|whatever|everything|anything|all)\\s++(?:that\\s++)?)?(?:i|we)(?:${AP}ve|\\s++have)?\\s++" +
            "(?:(?:just|ever|already|once)\\s++)?(?:said|told\\s++you|mentioned)\\s++(?:to\\s++you\\s++)?" +
            "(?:(?:before|earlier|today|yesterday)\\s++)?(?:(?:about|that)\\s++)?",
    )

    /** "everything you know about X", "what you've saved about X". */
    private val KNOWN = re(
        "^(?:what|whatever|everything|anything|all)\\s++(?:that\\s++)?you(?:${AP}ve|\\s++have)?\\s++" +
            "(?:(?:know|remember|saved|stored|noted|learned|learnt|got|have)\\s++)?(?:saved\\s++)?(?:about|on)\\s++",
    )

    /** "the fact that X", "the thing about X". */
    private val THE_FACT = re("^the\\s++(?:(?:fact|detail)\\s++(?:(?:that|about|of)\\s++)?|(?:memory|thing|part|bit)\\s++(?:that|about)\\s++)")

    /** "where I live", "who my boss is": X without the question word. */
    private val WH_CLAUSE = re("^(?:where|when|who|how|which|what)\\s++(?=(?:\\S+\\s+){0,3}?(?:i|we|my|our|i${AP}m|we${AP}re)\\s)")
    private val WH_TAIL = re("(?:\\s+(?:is|are|was|were|am))?(?:\\s+called)?$")


    /** "how old I am" is "I am old". */
    private val HOW_I_AM = re("^(\\S+)\\s+i(?:${AP}m|\\s+am)$")
    private val THAT = re("^that\\s++")

    /** [text] without the sign-offs, "now" and "for me" that end a request: "my birthday now mate" is "my birthday". */
    internal fun withoutTail(text: String): String {
        var current = oneSpace(text)
        repeat(MAX_TAILS) {
            current = withoutSignOff(current).trimEnd { it.isWhitespace() || it in ".!?," }.replaceFirst(TAIL, "")
        }
        return current
    }

    private const val MAX_TAILS = 3

    /** Nothing after it but words that end a request: "my old school mate eh". */
    private const val SIGN_OFFS_ONLY = "\\b(?=(?:[\\s,]{1,3}(?:eh|aye|mate|bro|now|please|thanks|cheers|ta)\\b){0,3}[\\s,.!?]*$)"

    /** "my best mate", "my old school mate", "Hana's little bro": a person, not a sign-off. With a comma before it, it is one. */
    private val A_MATE = re(
        "(?:\\b(?:my|our|his|her|their|your|a|an|the)|${AP}s)\\s+(?:[\\p{L}-]+\\s+){0,2}?" +
            "(?:best|old|oldest|good|great|new|close|closest|dear|big|little|older|younger|baby|school|primary|college|uni|work|gym|team|class|" +
            "flat|room|house|rugby|footy|netball|cricket|fishing|drinking|army|childhood|running|surfing|golf)\\s+(?:mate|bro)$SIGN_OFFS_ONLY",
    )
    private val AYE_BRO = re("(?<![\\s,])(?:\\s*,\\s*|\\s+)(?:aye|bro)[\\s,.!?]*$")
    private val OWNED_BRO = re("(?:\\b(?:my|our|his|her|their|your|a|an|the|is|called|named)|${AP}s)\\s+bro$SIGN_OFFS_ONLY")

    private fun withoutSignOff(text: String): String =
        (A_MATE.find(text) ?: OWNED_BRO.find(text))?.let { text.substring(0, it.range.last + 1) }
            ?: RouterLeads.stripTrailingSignOffs(text).replaceFirst(AYE_BRO, "")
    private val TAIL = re("(?<!\\s)\\s+(?:for\\s+me|now)$")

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
    private val NAMED_OWNER = re("^(?:$W\\s++){0,3}?(?!(?:let|it|that|there|here|what|who|where|how|he|she)${AP}s\\b)\\p{L}[\\p{L}-]*${AP}s\\s++\\S")

    /** "Max is my dog", "the dog is called Max", "dinner is at six". */
    private val NAMED_STATEMENT = re(
        "^(?:$W\\s++){1,4}?(?:is|isn${AP}t|are|aren${AP}t|was|were|has|had|have|lives|lived|works|worked|likes|loves|" +
            "hates|prefers|got|goes|died|moved|turns|turned)(?:\\s|$)",
    )

    /** "the name of my dog". */
    private val THE_OF_MINE = re("^the\\s++(?:\\S++\\s++){1,5}?(?:my|our)\\s++\\S")

    /** "the starfruit allergy": only ever about a person, so no "my" is needed (#3179). */
    private val THE_FACT_ABOUT_ME = re(
        "^the\\s++(?:\\S++\\s++){0,4}?(?:allerg(?:y|ies)|intolerances?|phobias?|nicknames?|surname|maiden\\s++name|blood\\s++type)(?:\\s++to\\s++\\S.{0,60})?$",
    )
    private const val MAX_THING_WORDS = 5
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

    /** The words after the forget verb, or null when no forget request opens [text] (leads already removed). */
    private fun afterForget(text: String): String? {
        val said = text.trim().trimEnd { it.isWhitespace() || it in ".!?," }
        (HEAD.matchEntire(said) ?: WANT_FORGOTTEN.matchEntire(said))?.let { return it.groupValues[1] }
        val match = DELETE_HEAD.matchEntire(said) ?: return null
        val rest = match.groupValues[2]
        val isObject = NOT_A_MEMORY.containsMatchIn(rest)
        val isMemory = (!isObject && (TOLD_ABOUT.containsMatchIn(rest) || ALL_ABOUT.containsMatchIn(rest))) || FROM_MEMORY.containsMatchIn(rest) || MEMORY_OF.containsMatchIn(rest) || KNOWN.containsMatchIn(rest) || ALL_ABOUT_ME.matches(rest) || THAT_I.containsMatchIn(rest) ||
            // "Remove Mum's birthday" is the dates list; "wipe" and "erase" have no other route.
            (match.groupValues[1].lowercase() in setOf("wipe", "erase") && DATE.containsMatchIn(rest) && !isObject)
        return rest.takeIf { isMemory }
    }

    /** True when [clause] opens with a request to forget anything at all, also "forget the reminder", which names no memory. */
    internal fun opensRequest(clause: String): Boolean = afterForget(RouterLeads.strip(oneSpace(clause)).text) != null

    /** What [text] asks to forget, with its leads and sign-offs already removed ([RouterLeads]); null when it names no fact. */
    fun read(text: String): Request? {
        val said = afterForget(withoutSignOff(withoutSignOff(oneSpace(text))))?.let(::withoutTail) ?: return null
        if (ALL_ABOUT_ME.matches(said) || EVERYTHING_BARE.matches(said)) return Request(EVERYTHING, Kind.EVERYTHING, explicit = true)
        var rest = said.replaceFirst(FROM_MEMORY, "")
        var explicit = rest != said
        val report = listOf(KNOWN, REPORTED).firstNotNullOfOrNull { it.find(rest) }
        val memory = MEMORY_OF.find(rest)
        if (report != null) {
            rest = rest.substring(report.value.length)
            explicit = report.value.trim().endsWith("about", ignoreCase = true) || KNOWN.containsMatchIn(said)
        } else if (memory != null) {
            rest = rest.substring(memory.value.length)
            explicit = true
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
        // "Forget pizza let's have sushi" goes on talking.
        if (words.any { bare(it) == "lets" }) return null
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
            return Kind.POSSESSION.takeIf { explicit || THE_OF_MINE.containsMatchIn(rest) || THE_FACT_ABOUT_ME.matches(rest) || TOLD_TAIL.containsMatchIn(rest) }
        }
        return if (isFact) null else Kind.NAME.takeIf { isName(rest) }
    }

    /**
     * "the boat" when [message] is only "forget the boat", else null (#3179). It can also mean "never mind the boat", so [read] does not
     * take it: the chat asks to forget it only when a saved memory names it. Never a timer, a list or a meeting.
     */
    fun thing(message: String): String? {
        val lead = RouterLeads.strip(oneSpace(message.trim())).text
        // "I want to forget the boat": their own forgetting.
        if (oneSpace(message.trim()).removeSuffix(lead).trim().endsWith(" to", ignoreCase = true)) return null
        val said = afterForget(withoutSignOff(withoutSignOff(lead)))?.let(::withoutTail)?.replaceFirst(ABOUT, "") ?: return null
        val words = words(said)
        return said.takeIf { words.size in 2..MAX_THING_WORDS && bare(words.first()) == "the" && words.all(NAME_WORD::matches) && !NOT_A_MEMORY.containsMatchIn(said) }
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
    enum class Asked { NO, IN_PASSING, BESIDE, OUTRIGHT }

    /** "it" on its own is "never mind", and "to" is a task. */
    private const val NOT_NEVER_MIND = "(?!(?:(?:about\\s+)?it|to|me\\s+not)\\b)"

    /** Something the user told Jandal, whatever the words after it: "forget the fact …", "forget my …". */
    private val ABOUT_THE_USER = re("^(?:(?:about\\s+)?(?:my|our|him|her|them|i${AP}m|im|i|we)\\b|the\\s+fact\\b|(?:what|which|who|whose|where|when|how)\\b.{0,40}?\\b(?:my|our|i|we)\\b)")

    /** A forget verb where a request starts: at the start, after a stop, or after a word people start with. */
    private val ANYWHERE = re("(?:^|[.!?,;:]\\s*|\\byou\\s+(?:to|can|should)\\s+|\\bmind\\s+|\\b$FILLER)(?:forget|forgetting)\\s+$NOT_NEVER_MIND\\S")

    /** Another verb for deleting, with what Jandal knows as its object, in one clause. */
    private val DELETE_KNOWN = re(
        "(?:^|[.!?,;:]\\s*|\\byou\\s+(?:to|can|should)\\s+|\\b$FILLER)(?:delete|remove|erase|wipe|clear|reset|take|lose|stop\\s+remembering|get\\s+rid\\s+of)\\s+[^.!?,;]{0,60}?" +
            "\\b(?:you${AP}ve|you\\s+(?:have|know|remember|saved)|told\\s+you|your\\s+(?:memory|memories|mind)|memor(?:y|ies)\\s+(?:of|about|that)|about\\s+me|(?:from|out\\s+of)\\s+memory|that\\s+(?:i|i${AP}?m|my))\\b",
    )
    private val STOP_REMEMBERING = re("^$FILLER{0,6}(?:stop\\s+remembering|(?:don${AP}?t|do\\s+not)\\s+remember|unremember|lose\\s+my)\\s")
    private val TALK_LEAD = re("^(?:that\\s+)?(?:(?:what|everything|anything|all)\\s+)?")

    /** More talk after the request: "forget my car, tell me about the moa". Then a bare "got it" or "it's gone" may be about that. */
    private val MORE_TALK = Regex("[.!?;,]\\s+\\S+\\s+\\S")
    private val CLAUSE_END = re("[.!?;,]\\s+(?:(?:and|then|but|also)\\s+)?|\\s+(?:and|then|but|also)\\s+")

    /**
     * [Asked.OUTRIGHT]: the whole message asks to forget something about the user. [Asked.IN_PASSING]: it holds such a
     * request beside other talk, or may only mean "never mind" ("forget the meeting"). [Asked.BESIDE]: a clear request to
     * forget, and a second request that the reply also answers ("forget my birthday and tell me a joke").
     */
    fun asked(said: String): Asked {
        val message = oneSpace(said)
        val lead = RouterLeads.strip(message)
        val text = RouterLeads.stripTrailingSignOffs(lead.text)
        val isRequest = WANT_FORGOTTEN.containsMatchIn(text) || STOP_REMEMBERING.containsMatchIn(text)
        val isPolite = lead.politeQuestion || afterForget(text) != null
        if (message.trim().endsWith("?") && !isPolite) return Asked.NO
        if (!isRequest && !(DELETE_HEAD.containsMatchIn(text) && afterForget(text) != null) && !ANYWHERE.containsMatchIn(text) && !DELETE_KNOWN.containsMatchIn(text)) return Asked.NO
        val rest = afterForget(text) ?: return Asked.IN_PASSING
        // "I want to forget my ex": their own forgetting.
        if (message.trim().removeSuffix(lead.text).trim().endsWith(" to", ignoreCase = true)) return Asked.IN_PASSING
        val (forgets, others) = parts(message)
        if (others.any { RouterClauses.hasHead(it) || ASKS.containsMatchIn(it) }) {
            return if (forgets.any { part -> read(part)?.let { it.kind != Kind.NAME } == true }) Asked.BESIDE else Asked.IN_PASSING
        }
        if (read(text) != null || isRequest) return Asked.OUTRIGHT
        val isTalk = ABOUT_THE_TALK.containsMatchIn(rest.replaceFirst(TALK_LEAD, ""))
        return if (!isTalk && !NOT_A_MEMORY.containsMatchIn(rest) && !MORE_TALK.containsMatchIn(rest) && ABOUT_THE_USER.containsMatchIn(rest)) Asked.OUTRIGHT
        else Asked.IN_PASSING
    }

    private val ASKS = re("^(?:what|how|when|where|who|why|which)(?:${AP}s|${AP}re)?\\s")

    /** The parts of [message] that ask to forget, and the others. */
    private fun parts(message: String): Pair<List<String>, List<String>> = split(message).partition { afterForget(it) != null }

    /**
     * What [message] says beside its requests to forget: "" for "forget the milk", "I'm vegan" for "forget the milk, I'm vegan". Null when it
     * asks to forget nothing: "don't forget the milk", "remember I get tired and forget my keys". Only this part can be a fact to keep.
     */
    internal fun besideForget(message: String): String? {
        val (forgets, others) = parts(message)
        return (others + forgets.mapNotNull(::factAfterThing)).joinToString(". ").takeIf { forgets.isNotEmpty() && !isHabit(message) && !isToldTo(message) }
    }

    /** "forget that I'm allergic to oats", "forget my dog is called Biscuit": the request is about the statement, so it is never cut. */
    private val FORGETS_STATEMENT = re(
        "^(?:about\\s+)?(?:that\\s+(?!because\\b|cos\\b|[-\u2013\u2014])|the\\s+fact\\b|(?:what|which|who|whose|where|when|how|why|if|whether|i|im|i${AP}(?:m|ve|d|ll)|we|we${AP}(?:re|ve))\\s|" +
            "(?:my|our)\\s+(?:(?!(?:because|cause|cos|as|since|my|our|i|im|i${AP}(?:m|ve))\\s)$W\\s+){1,4}?(?:is|are|was|has|have)\\s)",
    )
    private const val OWN_STATEMENT =
        "(?:(?:i${AP}m|im|i\\s+am|i\\s+have|i\\s+can(?:${AP}?t|not))\\s+\\S|i${AP}ve\\s+\\S+\\s+\\S|(?:my|our)\\s+(?:$W\\s+){1,3}?(?:is|are|has)\\s+\\S)"

    /** Where a fact starts after the thing to forget, also without a stop, as speech has none: "the milk because I'm allergic to oats". */
    private val FACT_AFTER = re(
        "\\s+[-\u2013\u2014]+\\s+|\\s*[\u2013\u2014]\\s*|:\\s+|\\s+${AP}?(?:because|cause|cos)\\s+|\\s+(?:as|since)\\s+(?=(?:i|im|we|my|our|he|she|they|it)\\b)|\\s+(?=$OWN_STATEMENT)",
    )

    /** "the milk I'm allergic to" is one thing, with no fact beside it. */
    private val ENDS_OPEN = re("\\s(?:to|at|on|in|with|for|about|of|from)$")

    /** The fact in [part] after the thing that it asks to forget, or null when it only names the thing or a statement. */
    private fun factAfterThing(part: String): String? {
        val rest = afterForget(part)?.trim() ?: return null
        if (FORGETS_STATEMENT.containsMatchIn(rest) || ENDS_OPEN.containsMatchIn(rest)) return null
        return FACT_AFTER.find(rest)?.takeIf { it.range.first > 0 }?.let { rest.substring(it.range.last + 1).trim() }?.takeIf { it.isNotEmpty() }
    }

    /** A clear command after the thing to forget, as speech has no stops: "forget the 7am alarm set it for 8". Group 1 is the word before it. */
    private val COMMAND_AFTER = re(
        "(?<!\\S)(\\S++)\\s+(?=(?:(?:set|make|change|move)\\s+(?:it|that|them|one|another|an?)\\s|add\\s+\\S|put\\s+(?:it|them|some|an?|\\S+\\s+(?:on|in))\\s|(?:remind|wake)\\s+me\\b|" +
            "(?:call|ring|text|message|email)\\s+(?:my|mum|mom|dad|him|her|them)\\b|(?:play|start)\\s+(?:some|an?|my|it)\\b|(?:get|buy)\\s.{1,60}\\sinstead\\b))",
    )

    /** After these the word is a noun, or someone else does it: "the add button", "the reminder I set a week ago". */
    private val NOT_BEFORE_COMMAND = setOf(
        "the", "a", "an", "my", "our", "your", "his", "her", "their", "this", "that", "which", "who", "to", "about", "of", "i", "we", "you", "he", "she", "they", "it", "always", "never", "not",
        "will", "would", "can", "could", "should", "must", "did", "do", "does", "didn't", "don't", "can't", "won't",
    )

    private fun hasCommandAfter(part: String): Boolean = afterForget(part)?.let { rest ->
        !FORGETS_STATEMENT.containsMatchIn(rest) && COMMAND_AFTER.findAll(rest).any { it.groupValues[1].lowercase().replace('\u2019', '\'') !in NOT_BEFORE_COMMAND }
    } == true

    /** The whole of [message] asks to forget something, or says "never mind": "Forget the milk". Not with a second request after it. */
    fun onlyForgets(message: String): Boolean = besideForget(message)?.isEmpty() == true && parts(message).first.none(::hasCommandAfter)

    /** Beside a request to forget, [message] states a fact of the user's own: "Forget the trampoline. I'm allergic to sesame." */
    fun statesFactBeside(message: String): Boolean = besideForget(message)?.let { it.isNotEmpty() && AskedFact.own(it) is AskedFact.Reading.Fact } == true

    private fun split(message: String): List<String> =
        RouterLeads.stripTrailingSignOffs(RouterLeads.strip(oneSpace(message)).text).split(CLAUSE_END).map { RouterLeads.strip(it).text }.filter { it.isNotBlank() }

    /** Jandal offers to forget something: "Do you want me to forget your address?". Not "a reminder so you don't forget". */
    private val OFFER = re(
        "\\b(?:(?:want|like)\\s+me\\s+to|(?:shall|should|can|could|may)\\s+i|i\\s+(?:can|could))\\s+(?:(?:also|just|now|please|go\\s+ahead\\s+and)\\s+){0,2}" +
            "(?:forget|delete|erase|wipe)\\b[^?]{0,120}\\?",
    )

    private val MEMORY_WORD = re("\\b(?:memor(?:y|ies)|facts?|things?|stuff)\\b")

    /** True when [reply] asks whether to forget or delete something that Jandal knows, not an alarm or a list item. */
    fun offersToForget(reply: String): Boolean = OFFER.findAll(reply).any { !NOT_A_MEMORY.containsMatchIn(it.value.replace(MEMORY_WORD, "")) }

    /**
     * True when [message] joins a request to forget with another command, so neither runs (#3040). [isCommand] says whether
     * a part is something Jandal would do on the phone ("set a timer"); a question in a sentence of its own after the request
     * counts too ([questionBeside]). Any other question or more talk goes to the model. A bare
     * name counts only with a capital or when the router has already refused the joined request ([isRefused]).
     */
    fun isJoined(message: String, isRefused: Boolean, isCommand: (String) -> Boolean): Boolean {
        val (forgets, others) = parts(message)
        if (isToldTo(message)) return false
        val requests = forgets.mapNotNull { read(it) }.filter { it.kind != Kind.EVERYTHING }
        return requests.any { it.kind != Kind.NAME || isRefused || it.query.first().isUpperCase() } &&
            (requests.size > 1 || others.any { (isCommand(it) && !goesOn(it, forgets)) || SAVE_THAT.matches(it) } || opensWithFact(message)) ||
            questionBeside(message)?.let { it.isOther && it.kind != Kind.NAME && it.kind != Kind.EVERYTHING } == true || isBesideKeptFact(message)
    }

    /**
     * True when [message] asks to forget one thing and to keep another: "I'm vegan, keep that in mind. Forget my shed code." (#3135). Not
     * "Forget my shed code, don't forget", nor "I get tired and forget my keys, keep that in mind", which is one fact.
     */
    internal fun isBesideKeptFact(message: String): Boolean {
        val parts = split(message)
        val at = parts.indexOfFirst { part -> read(part)?.let { it.kind != Kind.EVERYTHING } == true }
        if (at < 0 || isToldTo(message)) return false
        val isOwnRequest = at == 0 || keepsFact(parts.take(at)) || isHeldInSave(message)
        // "Forget that I cook and remember every recipe": [isJoined] reads a "remember" with its own words.
        return isOwnRequest && keepsFact(parts.filter { afterForget(it) == null && !REMEMBER_THINGS.containsMatchIn(it) })
    }

    private fun keepsFact(parts: List<String>): Boolean = when (val reading = AskedFact.read(parts.joinToString(", "))) {
        is AskedFact.Reading.Fact -> true
        is AskedFact.Reading.Unclear -> reading.text.isNotEmpty()
        else -> false
    }

    /** "My gate code is 7719. Forget my shed code.": the router saves such a fact with no "remember" in it. */
    private val OWN_FACT = re("^my\\s+.{3,60}\\s+is\\s+\\S")

    private fun opensWithFact(message: String): Boolean {
        val text = RouterLeads.strip(oneSpace(message)).text
        return OWN_FACT.containsMatchIn(text.substring(0, CLAUSE_END.find(text)?.range?.first ?: text.length))
    }

    /** "Save that and forget my shed code": a save of what was just said is a command too. */
    private val SAVE_THAT = re("^(?:please\\s+)?(?:save|remember|note|keep)\\s+(?:that|this|it)[\\s.!,]*$")

    /** "remember names", "remember every recipe": not "remember that …", "remember my …" or "remember he's …". */
    private val REMEMBER_THINGS = re("^remember\\s+(?!(?:that|my|our|his|her|their|i|we|he|she|it|they)\\b)")

    private val REMEMBER_WHEN = re("^remember\\s+(?:when|how|what|where|who|why)\\b")

    /** "Forget that I meet people and remember names" is one fact: the second part is what someone does, not a request. */
    private fun goesOn(part: String, forgets: List<String>): Boolean =
        REMEMBER_THINGS.containsMatchIn(part) && (REMEMBER_WHEN.containsMatchIn(part) || !ONE_THING_IS.containsMatchIn(part)) && forgets.any { HABIT.containsMatchIn(it) }

    private val SAVE_HEAD = re("^(?:(?:can|could|would)\\s+you\\s+|please\\s+){0,6}(?:remember|save|note)\\s+(?:that\\s+)?")

    /** What joins a request to forget to the words before it. */
    private fun forgetJoiner(text: String): MatchResult? = JOINER.findAll(text).firstOrNull { FORGET_VERB.containsMatchIn(text.substring(it.range.last + 1)) }

    /** "Mum wants me to relax and forget Dave": what someone else asks of the user, not a request to Jandal. */
    private val TOLD_TO = re("\\b(?:wants?|wanted|needs?|needed|expects?|expected|asked|asks|told|tells|likes?|for)\\s+(?:me|us|him|her|them)\\s+to\\b")

    private fun isToldTo(message: String): Boolean =
        oneSpace(message).let { text -> forgetJoiner(text)?.let { it.groupValues[1].isEmpty() && TOLD_TO.containsMatchIn(text.substring(0, it.range.first)) } == true }

    /** True when [message] saves one fact in which "forget" is what someone does: "remember I get tired and forget my keys". */
    internal fun isHabit(said: String): Boolean {
        val message = oneSpace(said)
        val head = SAVE_HEAD.find(message)?.takeIf { !REMEMBER_WHEN.containsMatchIn(message) } ?: return false
        val content = message.substring(head.range.last + 1)
        val joiner = forgetJoiner(content) ?: return false
        val fact = content.substring(0, joiner.range.first)
        return joiner.groupValues[1].isEmpty() && HABIT.containsMatchIn(fact) && (joiner.groupValues[2].isEmpty() || CONDITION.containsMatchIn(fact))
    }

    /** A joiner before a request to forget. Group 1 ends a sentence, group 2 is "then", group 3 a comma or "also", else a bare "and" or "but". */
    private val JOINER = re("([.!?;]\\s+(?:(?:and|but|then|also)\\s+){0,2})|((?:,\\s*|\\s+)(?:(?:and|but)\\s+)?then\\s+)|(,\\s*(?:and\\s+)?(?:also\\s+)?(?!but\\s)|\\s+(?:and|but)\\s+also\\s+)|,?\\s+(?:and|but)\\s+")
    private val FORGET_VERB = re("^(?:(?:please|now|just|also)\\s+){0,2}(?:forget|stop\\s+remembering|delete|remove|erase|wipe)\\s")

    /** A verb of what is so, or a past: "I like tea, then forget X" is no habit. "I get tired, then forget my keys" is one. */
    private const val STATE = "(?:am|are|was|were|have|had|like|love|hate|prefer|live|work|need|want|own|know|\\p{L}+ed)\\b"
    private val HABIT = re(
        "\\b(?:(?:i|we|you|they|people|kids)\\s+(?!$STATE)\\p{L}|(?:if|when|whenever|once|can|could|will|would|may|might|must|should|do|does|did|" +
            "don${AP}t|doesn${AP}t|says?|said|told|asked|goes|let|lets|makes?)\\b|(?:tends?|wants?|likes?|has|have|needs?|used|going|trying|is)\\s+to\\b)",
    )
    private val CONDITION = re("^\\s*(?:if|when|whenever|once)\\b")
    private val PERSON = re("\\b(?:i|we|you|they)(?:${AP}\\p{L}+)?\\b")
    private val ONE_THING_IS = re("(?:\\b(?:is|was|has|likes|loves|hates|lives|works|prefers)\\b|\\p{L}${AP}s\\s)")

    /**
     * True when [content], the text of a memory to save, goes on with a request to forget something: "my gate code is 7719,
     * then forget my shed code" (#3134). "I get tired and forget my keys" is a fact: after a bare "and" the words before it
     * must be about one thing or another person, who "forgets".
     */
    internal fun isHeldInSave(content: String): Boolean = heldInSave(oneSpace(" $content"))

    private fun heldInSave(text: String): Boolean = JOINER.findAll(text).any { joiner ->
        val rest = text.substring(joiner.range.last + 1)
        if (!FORGET_VERB.containsMatchIn(rest)) return@any false
        val request = read(RouterLeads.strip(rest.substring(0, CLAUSE_END.find(rest)?.range?.first ?: rest.length)).text) ?: return@any false
        val isStop = joiner.groupValues[1].isNotEmpty()
        val isThen = joiner.groupValues[2].isNotEmpty()
        if (request.kind == Kind.NAME && !((isStop || isThen) && request.query.first().isUpperCase())) return@any false
        val fact = text.substring(0, joiner.range.first)
        when {
            request.kind == Kind.EVERYTHING -> false
            isStop || fact.isBlank() -> true
            TOLD_TO.containsMatchIn(fact) -> false
            // "I drive to work, then forget my car": "then" starts the next request, except after "if" or "when".
            isThen -> !CONDITION.containsMatchIn(fact)
            HABIT.containsMatchIn(fact) -> false
            joiner.groupValues[3].isNotEmpty() -> true
            else -> ONE_THING_IS.containsMatchIn(fact) && !PERSON.containsMatchIn(fact)
        }
    }

    /** [request] is the message up to a question about the request itself ("Is that ok?"). [isOther]: it holds another question. */
    internal data class QuestionBeside(val request: String, val kind: Kind, val isOther: Boolean)

    private val SENTENCE_STOP = re("(?<!\\b(?:Mr|Ms|Dr|St|Mrs))[.!?]+\\s+")
    private val QUESTION = re(
        "\\?\\s*$|^(?:(?:what|who|where|when|how|why)${AP}?s|(?:what|who|where|when|how|why|which)\\s+(?:is|are|was|were|do|does|did|can|could|will|would|should|much|many|about|time|old|far|long))\\b",
    )
    private val ABOUT_THE_REQUEST = re(
        "^(?:(?:is|was|would)\\s+(?:that|this|it)\\s+(?:be\\s+)?(?:ok|okay|alright|all\\s+right|fine|possible)|(?:can|could|will|would)\\s+you(?:\\s+please)?(?:\\s+do\\s+(?:that|this|it))?|" +
            "(?:is|are|was|were|has|have)\\s+(?:that|this|it|they|you)\\s+(?:(?:all|now|really|been|already)\\s+)*(?:done|gone|forgotten|deleted|removed|erased|permanent)(?:\\s+(?:that|it|this))?(?:\\s+(?:now|already|yet|forever))?|" +
            "(?:can|could|will|would|do|did|should)\\s+(?:i|you|that|this|it)\\s+(?:(?:still|always|really)\\s+)?(?:change|undo|reverse|restore|get|bring|add|save|tell|know|remember|forget|delete|work)" +
            "(?:\\s+(?:that|this|it|you|back|again|later|now|afterwards|then|properly|forever|ok|okay))*|are\\s+you\\s+sure|" +
            "got\\s+(?:it|that)|did\\s+you\\s+get\\s+that|understood|ok|okay|alright|all\\s+good|please|yeah|right|cool)(?:\\s+(?:please|for\\s+me|with\\s+you|mate|jandal))?[\\s?!.]*$",
    )

    /** What a message asks that opens with a request to forget and has a question in a later sentence (#3134), or null. */
    internal fun questionBeside(message: String): QuestionBeside? {
        val text = oneSpace(message).trim()
        val stops = SENTENCE_STOP.findAll(text).toList()
        if (stops.isEmpty()) return null
        val kind = read(RouterLeads.strip(text.substring(0, stops.first().range.first)).text)?.kind ?: return null
        val starts = stops.map { it.range.last + 1 }
        val sentences = starts.mapIndexed { at, start -> text.substring(start, starts.getOrNull(at + 1) ?: text.length).trim() }
        if (sentences.none { QUESTION.containsMatchIn(it) }) return null
        val isOther = sentences.any { QUESTION.containsMatchIn(it) && !ABOUT_THE_REQUEST.matches(it) }
        val end = sentences.indices.reversed().takeWhile { ABOUT_THE_REQUEST.matches(sentences[it]) }.lastOrNull()
        return QuestionBeside(if (end == null) text else text.substring(0, stops[end].range.first), kind, isOther)
    }
}
