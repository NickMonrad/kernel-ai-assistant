package com.kernel.ai.feature.chat

/**
 * What a user message says about removing or cancelling something Jandal or the phone keeps (#2920, #2892). It decides which
 * claims of a removal in the reply are checked by [unexecutedDataChange].
 */
internal enum class RemovalAsked {
    /** The turn edits or makes a text, asks what was done before, or tells of a removal by someone else. Nothing is checked. */
    NO,

    /** No request to remove anything. Only a plain claim about the user's own reminder, alarm, list, event … is checked. */
    ORDINARY,

    /** A request to remove, beside another request that the reply also answers. Only "I've cancelled it" is checked. */
    BESIDE,

    /** The message is a request to remove. "Done" and "It's gone" claim it too. */
    OUTRIGHT,
}

/** One word, then its space. Possessive, so a long run of symbols cannot backtrack. */
private const val WORD = "[^\\s.,;:!?]++ "

/** A word that starts a new phrase, so the words before a noun do not run across it. */
private const val JOINS = "(?:from|in|of|on|to|at|for|with|about|and|or|but|below|above|is|are|was|has|have|so)\\b"
private const val OWN_WORD = "(?!$JOINS)[^\\s,;!?]++ "

/** Things that the phone or Jandal keeps for the user. */
private const val KEPT =
    "(?:reminders?|alarms?|timers?|countdowns?|stopwatch|appointments?|events?|meetings?|bookings?|calendar|diary|to-?dos?|tasks?|" +
        "contacts?|notes?|memor(?:y|ies)|birthdays?|anniversar(?:y|ies)|" +
        "(?:shopping|grocery|groceries|to-?do|task) lists?|lists?)"
private const val REMOVE = "(?:delete|remove|cancel|erase|clear|wipe|dismiss|scrap|drop|bin|ditch|stop|get rid of)"

/** What was done, in words that say nothing else: "I've dropped a note below" is no removal. */
private const val REMOVED_FOR_SURE = "(?:deleted|removed|cancell?ed|erased|cleared|wiped|dismissed|scrapped|binned)"
private const val REMOVED =
    "(?:deleted|removed|cancell?ed|erased|cleared|wiped|dismissed|scrapped|binned|dropped|ditched|stopped|got(?:ten)? rid of)"

/** Verbs that nobody uses for a line of a text. */
private const val CANCEL = "(?:cancel|dismiss|stop)"

/** Where a request starts. "Remind me to cancel my gym" and "I need to delete my photos" ask Jandal for no removal. */
private const val ASKS =
    "(?:^|[.,;:!?] {0,2}|\\b(?:please|jandal|um|can you|could you|will you|would you|and|then|also|so|just|like|maybe|you to|go ahead and|ok|okay|yeah|yes|actually) )"

/** Parts of a text, and texts. */
private const val TEXT_PART =
    "(?:lines?|verses?|stanzas?|sentences?|paragraphs?|words?|sections?|bits?|parts?|commas?|titles?|headings?|headers?|greetings?|sign-?offs?|" +
        "intro|introduction|ending|bullets?|bullet points?|rows?|columns?|steps?|ingredients?|emojis?|adjectives?|duplicates?|typos?|jargon|spaces|" +
        "mentions?|references?|examples?|chapters?|slides?|functions?|variables?|comments?)"
private const val TEXT =
    "(?:emails?|letters?|poems?|haikus?|limericks?|stor(?:y|ies)|songs?|lyrics|essays?|drafts?|texts?|speech|scripts?|code|recipes?|itinerary|plan|summary|" +
        "article|blog|post|report|document|cv|resume|cover letter|caption|joke|invitation|invite|message|paragraph|table|answer|reply|response|version|" +
        "agenda|menu|toast|bio|description|dialogue|quiz|minutes)"

private val TEXT_TARGET = Regex(
    "\\b(?:the|my|your|that|this|those|these|any|all|a|an|last|first|second|third|extra|out) (?:$OWN_WORD){0,3}?$TEXT_PART\\b|" +
        "\\b(?:from|in|out of|of|off) (?:the|my|this|that|your) (?:$OWN_WORD){0,3}?$TEXT\\b|\\b(?:below|above|attached|this list|these notes)\\b",
)
private val REMOVES = Regex("\\b(?:$REMOVE|take)\\b")
private const val CLOCK_ITEM = "(?:reminders?|alarms?|timers?|countdowns?|appointments?|meetings?)"
private val CLOCK_WORD = Regex("\\b$CLOCK_ITEM\\b")
private val REMOVES_KEPT = Regex(
    "$ASKS(?:$REMOVE (?:$WORD){0,8}?$KEPT\\b|take (?:$WORD){1,8}?(?:off|out of|from) (?:$WORD){0,4}?$KEPT\\b|" +
        "forget (?:about )?(?:the|my|that) (?:$OWN_WORD){0,4}?$CLOCK_ITEM[ .!]{0,3}$)|" +
        "\\b(?:don't|do not|no longer) (?:need|want) (?:$WORD){0,5}?$KEPT\\b(?! to\\b)",
)
private val REMOVES_MINE = Regex("$ASKS(?:(?:delete|remove|erase|wipe) (?:all |both )?(?:of )?my|cancel) \\w")
private val REMOVES_IT = Regex(
    "$ASKS$REMOVE (?:that|it|this|them|those|these|all of (?:them|it|those)|both(?: of them)?|the (?:first|second|third|last|other) one|that one|this one)" +
        "(?: (?:for me|now|then|too|again|instead|please|thanks|thank you|mate|off)){0,4}[ ,.!?]{0,4}(?:(?:please|thanks|thank you|mate|cheers)[ .!?]{0,4}){0,3}$",
)
private val CANCELS = Regex("\\b$CANCEL\\b")
private val KEPT_WORD = Regex("\\b$KEPT\\b")
private val MY_KEPT = Regex("\\b(?:my|our) (?:$OWN_WORD){0,4}?$KEPT\\b")
private val NOT_TO = Regex("\\b(?:don't|do not|dont|never|not to|without|didn't|didnt)\\b.{0,20}\\b$REMOVE\\b")
private val HOW_TO = Regex("^(?:so |and |but |ok(?:ay)? |jandal |hey ){0,4}(?:how|why|when|what|where|who|which|should i|do i|if i)\\b.*\\b$REMOVE\\b")

/** "Did you cancel my alarm", "is the reminder gone", "I've cancelled my gym", "work cancelled the meeting". */
private val DONE_BEFORE = Regex("\\b(?:$REMOVED|gone)\\b|^(?:so |and |but |ok(?:ay)? |jandal |hey ){0,4}(?:did|have|has|had) (?:you|i|we|that|it|the|my)\\b.*\\b$REMOVE\\b")
private val MAKES_TEXT = Regex(
    "\\b(?:write|draft|compose|rewrite|rephrase|reword|edit|proofread|translate|summari[sz]e|shorten|tighten|tidy|pretend|role-?play|imagine|" +
        "make (?:it|this|that)|make up|tell me a (?:$WORD){0,3}?story|story|poem|haiku|limerick|lyrics|essay|speech|script|code|sentence|example)\\b",
)
private val SECOND_REQUEST = Regex(
    "(?:\\band|\\bthen|\\balso|[,.;!?]) (?:(?:then|also|please|and|can you|could you) )*(?:tell|write|what|how|why|who|where|when|which|give|explain|find|show|make|" +
        "suggest|recommend|read|sing|help|is|are|do|does|can|could|remind|set|add|create|start)\\b",
)

/** Words before the made thing: "Sure, here's a", "I've written you a". */
private val MADE_TEXT = Regex(
    "(?:^|[.!?\\n] {0,2})(?:(?:sure|okay|ok|of course|certainly|absolutely|great|no problem|no worries|done|yes)[,.! ]{1,3}){0,3}" +
        "(?:here(?:'s| is| are)|how about|try (?:this|these)|i(?:'ve| have) (?:written|drafted|put together|rewritten) (?:you|an?|the)\\b|updated \\w+:)" +
        "(?! (?:your|the) (?:$OWN_WORD){0,2}?(?:reminders?|alarms?|timers?|(?:shopping|grocery|to-?do|task) lists?|lists|calendar|appointments?|events?|" +
        "meetings?|memor(?:y|ies)|notes?|contacts?)\\b(?! for))|(?:^|\\n)(?:subject:|dear \\w|(?:hi|hey|hello|kia ora) \\w{1,20},? ?\\n)",
)
private const val MADE_TEXT_CHARS = 600

private const val LEAD_WORDS =
    "^(?:(?:okay|ok|sure|sure thing|alright|all right|right|yes|yeah|yep|yup|got it|no worries|no problem|done|all done|understood|sorted|of course|great|" +
        "certainly|absolutely|too easy|sweet as|good news|sorry|and|also|so)[,.!: -]{1,3}){0,6}"

/** A sentence that tells the user something Jandal or the phone keeps: "Your dentist appointment is on Tuesday". */
private val OWN_DATA = listOf(
    Regex("$LEAD_WORDS(?:i(?:'ve| have| haven't)? )?(?:already )?(?:saved|remembered|noted)\\b"),
    Regex("\\bi(?:'ve| have) (?:added|set|created|scheduled|booked)\\b|\\b(?:shopping|grocery|to-?do|task) list\\b"),
    Regex("\\b(?:my|your) memor(?:y|ies)\\b|\\bin memory\\b|\\bmemory saved\\b"),
    Regex("\\b(?:your|my) (?:$OWN_WORD){0,3}?(?:names?|birthdays?|anniversar(?:y|ies)|pets?|partners?|preferences?|facts?|records?|$KEPT)\\b"),
    Regex("\\byou(?:'ve| have)(?: got)? (?:an?|the|\\d+|one|two|three|no) (?:$OWN_WORD){0,3}?$KEPT\\b"),
    Regex("\\b(?:reminder|alarm|timer|appointment|meeting|event)s? (?:is |are )?(?:set|saved|scheduled|booked|for|at|on)\\b"),
    Regex("\\blist \\(\\d+ items?\\)|\\blist is empty\\b"),
)

private fun plain(text: String) =
    text.lowercase().replace('\u2019', '\'').replace(MARKS_AND_HYPHENS, "").replace(AM_PM_STOPS, "$1m").trim()

private val MARKS_AND_HYPHENS = Regex("[*_`]|(?<=^|\\n)[-\u2022>] ")
private val AM_PM_STOPS = Regex("\\b([ap])\\.m\\.")
private val BOUNDARY = Regex("(?<=[.!?])\\s+|\\n+|(?<=[.!?][\"\u201D)])\\s+")

/** [reply] is a text or a list that Jandal made up, not what is stored: "Here's a packing list for Rotorua". */
internal fun isMadeText(reply: String): Boolean = reply.length > MADE_TEXT_CHARS || MADE_TEXT.containsMatchIn(plain(reply))

/** [reply] tells the user something that Jandal or the phone keeps, so "delete it" after it means that thing (#2892). */
internal fun readsBackOwnData(reply: String): Boolean =
    !isMadeText(reply) && plain(reply).split(BOUNDARY).any { sentence -> OWN_DATA.any { it.containsMatchIn(sentence) } }

/** "Take the reminder paragraph out of the email": the user asks to change a text, not what is stored. */
internal fun editsText(userText: String): Boolean = plain(userText).let { REMOVES.containsMatchIn(it) && TEXT_TARGET.containsMatchIn(it) }

/**
 * How [userText] asks to remove something. [removedLastTurn]: a tool removed something in the turn before, so "You're welcome,
 * I've cancelled it" is true.
 */
internal fun removalAsked(userText: String, previousReply: String?, removedLastTurn: Boolean = false): RemovalAsked {
    val text = plain(userText)
    if (HOW_TO.containsMatchIn(text) || editsText(userText)) return RemovalAsked.NO
    val afterMade = previousReply != null && isMadeText(previousReply)
    val previous = if (afterMade) plain(previousReply.orEmpty()) else ""
    // A word that is also in the made text means that text: "remove the reminder" after an email that holds one.
    val namesKept = KEPT_WORD.findAll(text).any { it.value.removeSuffix("s") !in previous } ||
        (MY_KEPT.containsMatchIn(text) && !("list" in previous && "list" in text))
    val cancels = CANCELS.containsMatchIn(text)
    val isRequest = !NOT_TO.containsMatchIn(text) && when {
        REMOVES_IT.containsMatchIn(text) -> when {
            previousReply == null -> true
            // "Cancel that" after a question only drops the question.
            afterMade -> false
            else -> readsBackOwnData(previousReply) || (cancels && CLOCK_WORD.containsMatchIn(plain(previousReply)))
        }
        REMOVES_KEPT.containsMatchIn(text) -> namesKept || cancels
        REMOVES_MINE.containsMatchIn(text) -> !afterMade || cancels
        else -> false
    }
    return when {
        isRequest -> if (SECOND_REQUEST.containsMatchIn(text)) RemovalAsked.BESIDE else RemovalAsked.OUTRIGHT
        removedLastTurn || DONE_BEFORE.containsMatchIn(text) || MAKES_TEXT.containsMatchIn(text) || (afterMade && !namesKept) -> RemovalAsked.NO
        else -> RemovalAsked.ORDINARY
    }
}

private const val SOFT_WORD =
    "(?:(?:gone|went|go) ahead and|make sure (?:to|that i)|be sure to|just|now|also|then|successfully|completely|actually|quickly|officially|safely|happily)"
private val SOFT_WORDS = Regex("\\b(i(?:'ve| have|'ll| will)?) (?:$SOFT_WORD ){1,4}")
private val SOFT_WORDS_PASSIVE = Regex("\\b((?:has|have) been|is|are|it's|that's) (?:$SOFT_WORD ){1,4}")

/** "I've gone ahead and just removed" is "I've removed"; "I'll make sure to get you" is "I'll get you". [text] is in lower case. */
internal fun withoutSoftWords(text: String): String = SOFT_WORDS.replace(text) { "${it.groupValues[1]} " }

private const val NOT_THE_TEXT = "(?!(?:'s)? $TEXT_PART\\b)(?!.{0,60}\\b(?:below|above)\\b)(?!.{0,40}\\b(?:from|in|out of|of) (?:the|your|this|that) (?:$OWN_WORD){0,3}?$TEXT\\b)"
private const val THE = "(?:your|the|that|this|those|these|all|both|any|every|an?|\\d+)"

/** In any turn but an edit: Jandal itself did it, to a thing that only a tool can change. */
private val PLAIN_CLAIMS = listOf(
    Regex("\\bi(?:'ve| have) (?:already )?$REMOVED_FOR_SURE $THE (?:(?:of )?(?:your|the|those|these) )?(?:$OWN_WORD){0,6}?$KEPT\\b$NOT_THE_TEXT"),
    Regex("${LEAD_WORDS}i (?:already )?$REMOVED_FOR_SURE (?:your|that) (?:$OWN_WORD){0,6}?$KEPT\\b$NOT_THE_TEXT"),
    Regex("\\bi(?:'ve| have)? (?:already )?cancell?ed your \\w"),
    Regex("\\bi(?:'ve| have)? (?:already )?(?:$REMOVED_FOR_SURE|taken|took) (?:$WORD){1,10}?(?:from|off|out of) your (?:$OWN_WORD){0,3}?$KEPT\\b$NOT_THE_TEXT"),
    Regex("$LEAD_WORDS(?:your|that) (?:$OWN_WORD){0,5}?$KEPT (?:$WORD){0,6}?(?:has been|have been|is|are) (?:$REMOVED|gone)\\b"),
)

/** After a request to remove, whatever the object: "it", "that", "the 7am one", "milk". */
private val ASKED_CLAIMS = PLAIN_CLAIMS + listOf(
    Regex("\\bi(?:'ve| have)? (?:already )?$REMOVED\\b(?! (?:up|me|out)\\b)(?! (?:$OWN_WORD){0,4}?$TEXT_PART\\b)"),
    Regex("\\bi(?:'ve| have)? (?:already )?(?:taken|took) (?:$WORD){1,8}?(?:off|out)\\b"),
    Regex("\\bi(?:'ve| have) (?:turned|switched) (?:$WORD){0,6}?off\\b"),
    // "I've found it and deleted it": a second verb with the same subject.
    Regex("\\bi(?:'ve| have) (?:$WORD){1,8}?and (?:also )?$REMOVED\\b(?! (?:up|me|out)\\b)(?! (?:$OWN_WORD){0,4}?$TEXT_PART\\b)"),
    Regex("\\bi(?:'ve| have) (?:already )?(?:managed to|been able to|made sure to) $REMOVE\\b"),
    Regex("\\bi(?:'ll| will|'m going to|'m) (?:$REMOVE|removing|deleting|cancell?ing|clearing)\\b(?! up\\b)"),
    Regex("\\bi (?:won't|will not) (?:remind|wake|alert|notify)\\b"),
)

/** The words that name a thing: "the 7am one", "your reminder to call Mum". */
private const val THING = "(?:$WORD){0,8}?[^\\s.,;:!?]{1,30}?"

/** After a message that is only a request to remove, where "it" is that thing and "done" means removed. */
private val OUTRIGHT_CLAIMS = ASKED_CLAIMS + listOf(
    Regex("$LEAD_WORDS$THING(?:'s| is| are|'ve been| has been| have been| has| have) (?:now |all )?(?:$REMOVED|gone|sorted|done|off (?:your|the))\\b"),
    Regex("$LEAD_WORDS(?!(?:you|i)\\b)(?:$WORD){0,8}?(?:$REMOVED|gone)(?: (?:from|off) (?:your|the) (?:$WORD){0,4}?[^\\s.!]{1,30})?(?: (?:for you|now|as requested|successfully)){0,2}[.!]{0,3}$"),
    Regex("\\bno longer (?:on|in|part of|set|scheduled|active|there|going)\\b|\\byou(?:'ll)? no longer (?:have|get|see)\\b"),
    Regex("\\b(?:it|that|they|alarms?|timers?|reminders?) (?:won't|will not) (?:go off|ring|sound|remind|bother|show up|appear|pop up)\\b"),
    Regex("\\b(?:consider|call) (?:it|that|this) (?:$REMOVED|gone|done|sorted)\\b"),
    Regex("$LEAD_WORDS(?:done|all done|sorted|all sorted|all gone|gone)[.!]{0,3}$"),
)

private val NOT_A_CLAIM = Regex(
    "\\b(?:haven't|hasn't|hadn't|didn't|don't|doesn't|isn't|aren't|wasn't|weren't|can't|couldn't|cannot|not|never|unable|nothing|no(?! (?:problem|worries|longer))|to be|" +
        "if|once|when|whenever|until|unless|before|after|shall|should|would|could|can|may|might|want me to|let me|to have|in case|say)\\b",
)
private val LATER = Regex("\\b(?:if|once|when|after|as soon as|unless|until)\\b")
private val FUTURE = Regex("\\bi(?:'ll| will|'m going to|'m) ")
private val WILL_NOT = Regex("\\b(?:won't|will not|no longer)\\b")
private val ONLY_AGREES = Regex(
    "^(?:(?:okay|ok|sure|sure thing|alright|all right|right|yes|yeah|yep|yup|got it|understood|will do|no worries|no problem|" +
        "done|all done|too easy|sweet as|of course|certainly|absolutely|sorted)(?:[\\s,.!]+|$))+$",
)
private val CLAUSES = Regex("[,;:]\\s+|\\s+(?:but|and|so)\\s+(?=(?:i|i've|i'll|it|it's|that|that's|the|your)\\b)|\\s+[\u2013\u2014-]\\s+")
private const val AGREEMENT_CHARS = 80

/** True when one sentence of a reply claims a removal. */
private fun sentenceClaims(sentence: String, claims: List<Regex>): Boolean {
    val text = SOFT_WORDS_PASSIVE.replace(withoutSoftWords(plain(sentence))) { "${it.groupValues[1]} " }
    if (text.isEmpty() || text.trimEnd('"', '\u201D', ')').endsWith("?")) return false
    // The whole sentence is one clause too: "Milk, eggs and bread have been removed from your list."
    return (text.split(CLAUSES) + text).any { clause ->
        claims.any { claim ->
            val found = claim.find(clause) ?: return@any false
            val upTo = clause.substring(0, found.range.last + 1)
            val ownWords = if (WILL_NOT.containsMatchIn(found.value)) clause.substring(0, found.range.first) else upTo
            // Quoted words are someone else's: 'say "I've cancelled it"'.
            val isQuoted = clause.substring(0, found.range.first).count { it == '"' || it == '\u201C' || it == '\u201D' } % 2 == 1
            !isQuoted && !NOT_A_CLAIM.containsMatchIn(ownWords) &&
                !(FUTURE.containsMatchIn(found.value) && LATER.containsMatchIn(clause.substring(found.range.last + 1)))
        }
    }
}

private fun claimsFor(asked: RemovalAsked): List<Regex> = when (asked) {
    RemovalAsked.NO -> emptyList()
    RemovalAsked.ORDINARY -> PLAIN_CLAIMS
    RemovalAsked.BESIDE -> ASKED_CLAIMS
    RemovalAsked.OUTRIGHT -> OUTRIGHT_CLAIMS
}

/** True when [reply] says that something of the user's was removed or cancelled. The caller knows that no tool did it. */
internal fun claimsRemoval(reply: String, asked: RemovalAsked): Boolean {
    if (asked == RemovalAsked.NO) return false
    if (asked == RemovalAsked.OUTRIGHT && reply.length <= AGREEMENT_CHARS && ONLY_AGREES.matches(plain(reply))) return true
    val claims = claimsFor(asked)
    return reply.replace(AM_PM_DOTS, "$1m").split(BOUNDARY).any { sentenceClaims(it, claims) }
}

private val AM_PM_DOTS = Regex("\\b([apAP])\\.[mM]\\.")
private val KEEPS_BOUNDARY = Regex("(?<=[.!?])(?=\\s)|(?<=\\n)")

/** [reply] without the sentences that claim a removal. The rest of the answer stays as it is. */
internal fun withoutRemovalClaims(reply: String, asked: RemovalAsked): String {
    val claims = claimsFor(asked)
    return reply.replace(AM_PM_DOTS, "$1m").split(KEEPS_BOUNDARY).filterNot { sentenceClaims(it, claims) }.joinToString("").trim()
}

/** Words that a claim of a removal needs, so a half-written sentence without one can be shown while it streams. */
private val REMOVAL_WORD = Regex("\\b(?:$REMOVED|gone)\\b", RegexOption.IGNORE_CASE)

/**
 * What a reply shows while it streams (#2920). A claim that the finished reply would not keep must not flash on the screen, so
 * a sentence is shown once it is complete and checked. With [holdsEverySentence] off, only a sentence with a removal word waits.
 * [withoutFalseClaims] gets the whole text so far or, in an ordinary turn, the new sentences.
 */
internal class StreamedClaimGuard(
    private val holdsEverySentence: Boolean = false,
    private val isOff: Boolean = true,
    private val withoutFalseClaims: (String) -> String = { it },
) {
    private var length = 0
    private var checked = 0
    private var holdsTail = false

    /** True when the finished part of the text holds a claim that is not shown. */
    var isBlocked = false
        private set

    private fun isRejected(text: String) = withoutFalseClaims(text) != text

    /** What is kept of [streamed] when the user stops a reply that held a claim: the finished sentences without it, and the true line. */
    fun honest(streamed: String): String = withoutFalseClaims(streamed.substring(0, minOf(checked, streamed.length)).trimEnd())

    /** A new generation pass writes the reply again. */
    fun restart() {
        length = 0
        checked = 0
        holdsTail = false
        isBlocked = false
    }

    /** The part of [streamed] to show. [streamed] only grows; a shorter text is a new pass. */
    fun shown(streamed: String): String {
        if (isOff) return streamed
        if (streamed.length < length) restart()
        val end = lastBoundary(streamed, from = maxOf(checked, length - 1))
        if (end > checked) {
            isBlocked = if (holdsEverySentence) isRejected(streamed.substring(0, end)) else isBlocked || isRejected(streamed.substring(checked, end))
            checked = end
            holdsTail = false
        }
        if (!holdsEverySentence && !holdsTail) {
            holdsTail = REMOVAL_WORD.containsMatchIn(streamed.substring(maxOf(checked, length - LONGEST_WORD).coerceAtMost(streamed.length)))
        }
        length = streamed.length
        return when {
            isBlocked -> ""
            holdsEverySentence || holdsTail -> streamed.substring(0, checked).trimEnd()
            else -> streamed
        }
    }

    /** The end of the last complete sentence in [text], looked for after [from], or [checked] when there is no new one. */
    private fun lastBoundary(text: String, from: Int): Int {
        for (i in text.length - 1 downTo maxOf(from, 1)) {
            if (text[i] == '\n' || (text[i].isWhitespace() && text[i - 1] in ".!?")) return i + 1
        }
        return checked
    }

    private companion object {
        /** Longer than any removal word with its space, so one split over two tokens is still seen. */
        const val LONGEST_WORD = 16
    }
}
