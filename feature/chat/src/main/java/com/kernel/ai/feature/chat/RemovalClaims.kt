package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
import com.kernel.ai.core.skills.natives.UnaskedSecrets

/**
 * What a user message says about removing or cancelling something Jandal or the phone keeps (#2920, #2892). It decides which
 * claims of a removal in the reply are checked by [unexecutedDataChange]. In doubt a claim is let through: a good answer that is
 * lost does more harm than a claim that is missed.
 */
internal enum class RemovalAsked {
    /** The turn edits or makes a text, asks what was done before, or follows a real removal in this chat. Nothing is checked. */
    NO,

    /** No request to remove anything that Jandal keeps. Only "I've cancelled your 6am alarm" and the like are checked. */
    ORDINARY,

    /** The request comes with news of a removal: "my lesson was cancelled, delete the reminder". Only "I've deleted it" is checked. */
    AFTER_NEWS,

    /** A request to remove, beside another request that the reply also answers. "I've cancelled it" and "Your alarm is gone" are checked. */
    BESIDE,

    /** [OUTRIGHT], in a chat in which something was removed before: "I've already cancelled that" may be true. */
    AGAIN,

    /** The message is a request to remove. "Done" and "It's gone" claim it too. */
    OUTRIGHT,
}

/** One word, then its space. Possessive, so a long run of symbols cannot backtrack. */
private const val WORD = "[^\\s.,;:!?]++ "

/** A word that starts a new phrase, so the words before a noun do not run across it. */
private const val JOINS = "(?:from|in|of|on|to|at|for|with|about|and|or|but|below|above|is|are|was|has|have|so)\\b"
private const val OWN_WORD = "(?!$JOINS)[^\\s,;!?]++ "

/** A noun after a kept thing that makes it something else: "calendar subscription", "event tickets", "meeting room". */
private const val OTHER_NOUN =
    "(?:apps?|accounts?|subscriptions?|memberships?|tickets?|bookings?|reservations?|plans?|services?|rooms?|venues?|cards?|part(?:y|ies)|dinners?|" +
        "lunch(?:es)?|cakes?|gifts?|presents?|widgets?|orders?|fees?|insurance|invoices?)\\b"

/** Things that the phone or Jandal keeps for the user, and that a tool or an app here can remove. */
private const val KEPT =
    "(?:reminders?|alarms?|timers?|countdowns?|stopwatch|appointments?|events?|meetings?|calendar|diary|to-?dos?|tasks?|" +
        "notes?|memor(?:y|ies)|birthdays?|anniversar(?:y|ies)|groceries|(?<!\\b(?:mailing|waiting|wait|email) )lists?)(?!\\w| $OTHER_NOUN)"
private const val MESSAGES = "(?:messages?|texts|text (?:from|to)|voicemails?)"
private const val REMOVE = "(?:delete|remove|cancel|erase|clear|wipe|dismiss|scrap|drop|bin|ditch|stop|disable|empty|call off|get rid of)"

/** What was done, in words that say nothing else: "I've dropped a note below" is no removal. */
private const val REMOVED_FOR_SURE = "(?:deleted|removed|cancell?ed|erased|cleared|wiped|dismissed|scrapped|binned|disabled|emptied|called off)"

/** The same after "it is": "that's crossed off". */
private const val REMOVED =
    "(?:$REMOVED_FOR_SURE|dropped|ditched|stopped|(?:crossed|struck|ticked|checked|taken|turned|switched) off)"

/** Verbs that nobody uses for a line of a text. */
private const val CANCEL = "(?:cancel|dismiss|stop|disable|call off)"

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
    "$ASKS(?:$REMOVE (?:$WORD){0,8}?(?:$KEPT|$MESSAGES\\b)|(?:take|cross|tick|strike|check) (?:$WORD){1,8}?(?:off|out of|from) (?:$WORD){0,4}?$KEPT|" +
        "(?:turn|switch) off (?:$WORD){0,6}?$KEPT|(?:turn|switch) (?:$WORD){0,6}?$KEPT off\\b|" +
        "forget (?:about )?(?:the|my|that) (?:$OWN_WORD){0,4}?$CLOCK_ITEM[ .!]{0,3}$)|" +
        "\\b(?:don't|do not|no longer) (?:need|want) (?:$WORD){0,5}?$KEPT(?! to\\b)",
)
private val REMOVES_IT = Regex(
    "$ASKS$REMOVE (?:that|it|this|them|those|these|all of (?:them|it|those)|both(?: of them)?|the (?:first|second|third|last|other) one|that one|this one)" +
        "(?: (?:for me|now|then|too|again|instead|please|thanks|thank you|mate|off)){0,4}[ ,.!?]{0,4}(?:(?:please|thanks|thank you|mate|cheers)[ .!?]{0,4}){0,3}$",
)
private val CANCELS = Regex("\\b$CANCEL\\b")
private val KEPT_WORD = Regex("\\b$KEPT")
private val MESSAGE_WORD = Regex("\\b$MESSAGES\\b")
private val MY_KEPT = Regex("\\b(?:my|our) (?:$OWN_WORD){0,4}?$KEPT")
private val NOT_TO = Regex("\\b(?:don't|do not|dont|never|not to|without|didn't|didnt)\\b.{0,20}\\b$REMOVE\\b")
private val HOW_TO = Regex("^(?:so |and |but |ok(?:ay)? |jandal |hey ){0,4}(?:how|why|when|what|where|who|which|should i|do i|if i)\\b.*\\b$REMOVE\\b")

/** "Did you cancel my alarm", "is the reminder gone", "I've cancelled my gym", "work cancelled the meeting". */
private val DONE_BEFORE = Regex("\\b(?:$REMOVED|gone)\\b|^(?:so |and |but |ok(?:ay)? |jandal |hey ){0,4}(?:did|have|has|had) (?:you|i|we|that|it|the|my)\\b.*\\b$REMOVE\\b")
private val MAKES_TEXT = Regex(
    "\\b(?:write|draft|compose|rewrite|rephrase|reword|edit|proofread|translate|summari[sz]e|shorten|tighten|tidy|pretend|role-?play|imagine|" +
        "make (?:it|this|that)|make up|tell me a (?:$WORD){0,3}?story|story|poem|haiku|limerick|lyrics|essay|speech|script|sentence|example)\\b|" +
        "\\b(?:fix|debug|change|refactor|improve|make|create|generate|review|clean up|update|add|simplify|explain) (?:$WORD){0,4}?code\\b",
)
private val SECOND_REQUEST = Regex(
    "(?:\\band|\\bthen|\\balso|[,.;!?]) (?:(?:then|also|please|and|can you|could you) ){0,6}(?:tell|write|what|how|why|who|where|when|which|give|explain|find|show|make|" +
        "suggest|recommend|read|sing|help|turn|play|send|put|save|remember|change|move|is|are|do|does|can|could|remind|set|add|create|start)\\b",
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
    Regex("\\byou(?:'ve| have)(?: got)? (?:an?|the|\\d+|one|two|three|no) (?:$OWN_WORD){0,3}?$KEPT"),
    Regex("\\b(?:reminder|alarm|timer|appointment|meeting|event)s? (?:is |are )?(?:set|saved|scheduled|booked|for|at|on)\\b"),
    Regex("\\blist \\(\\d+ items?\\)|\\blist is empty\\b"),
)

private fun plain(text: String) =
    text.lowercase().replace('\u2019', '\'').replace(MARKS_AND_HYPHENS, "").replace(AM_PM_STOPS, "$1m").replace(TITLE_STOPS, "$1").replace(DIGITS_POINT, "").trim()

private val MARKS_AND_HYPHENS = Regex("[*_`]|(?<=^|\\n)[-\u2022>] ")
private val AM_PM_STOPS = Regex("\\b([ap])\\.m\\.")

/** So "Dr. Patel" and "7.30" are words like any other. */
private val TITLE_STOPS = Regex("\\b(dr|mr|mrs|ms|st|mt|vs)\\.(?= )")
private val DIGITS_POINT = Regex("(?<=\\d)[.:](?=\\d)")
/** A full stop that does not end a sentence: "7.30 a.m. alarm", "Dr. Patel". */
private const val NO_ABBREVIATION = "(?<!\\b(?:[ap]\\.m|dr|mr|mrs|ms|st|mt|vs)\\.)"
private val BOUNDARY = Regex("(?<=[.!?])$NO_ABBREVIATION\\s+|\\n+|(?<=[.!?][\"\u201D)])\\s+")

/** [reply] is a text or a list that Jandal made up, not what is stored: "Here's a packing list for Rotorua". */
internal fun isMadeText(reply: String): Boolean = reply.length > MADE_TEXT_CHARS || MADE_TEXT.containsMatchIn(plain(reply))

/** [reply] tells the user something that Jandal or the phone keeps, so "delete it" after it means that thing (#2892). */
internal fun readsBackOwnData(reply: String): Boolean =
    !isMadeText(reply) && plain(reply).split(BOUNDARY).any { sentence -> OWN_DATA.any { it.containsMatchIn(sentence) } }

/** "My boat code is 5160" is no text to edit, unlike "the code above" (#3162). */
private fun withoutToldCode(userText: String): String = UnaskedSecrets.without(userText, listOf(UnaskedSecrets.Said(byUser = true, userText)))

/** "Take the reminder paragraph out of the email": the user asks to change a text, not what is stored. */
internal fun editsText(userText: String): Boolean = plain(withoutToldCode(userText)).let { REMOVES.containsMatchIn(it) && TEXT_TARGET.containsMatchIn(it) }

/** A tool's own words, or true words after it: "Cancelled app alarm at 7 am." */
private val SAYS_REMOVED = Regex("^(?:(?:okay|done|sure)[,.] )?(?:i(?:'ve| have)? )?(?:$REMOVED|forgotten|paused|reset)\\b")

/** One of the earlier [replies] in this chat says that something was removed. A false claim was never kept, so it was true. */
internal fun removedBefore(replies: Sequence<String>): Boolean =
    replies.any { reply -> plain(reply.take(MADE_TEXT_CHARS)).split(BOUNDARY).any { SAYS_REMOVED.containsMatchIn(it) } }

/** A list or a text that the user pasted: "Tidy this up: apples, pears, apples". */
private val PASTED = Regex("\\n|: \\S")

/**
 * How [userText] asks to remove something. [removedEarlier]: a tool removed something earlier in this chat, so "You're welcome,
 * I've cancelled it" is true.
 */
internal fun removalAsked(userText: String, previousReply: String?, removedEarlier: Boolean = false): RemovalAsked {
    val text = plain(userText)
    if (HOW_TO.containsMatchIn(text) || editsText(userText)) return RemovalAsked.NO
    val afterMade = previousReply != null && isMadeText(previousReply)
    val previous = if (afterMade) plain(previousReply.orEmpty()) else ""
    // A word that is also in the made text means that text: "remove the reminder" after an email that holds one.
    val namesKept = KEPT_WORD.findAll(text).any { it.value.removeSuffix("s") !in previous } ||
        (MY_KEPT.containsMatchIn(text) && !("list" in previous && "list" in text)) || (!afterMade && MESSAGE_WORD.containsMatchIn(text))
    val cancels = CANCELS.containsMatchIn(text)
    val isRequest = !NOT_TO.containsMatchIn(text) && when {
        REMOVES_IT.containsMatchIn(text) -> when {
            previousReply == null -> true
            // "Cancel that" after a question only drops the question.
            afterMade -> false
            else -> readsBackOwnData(previousReply) || (cancels && CLOCK_WORD.containsMatchIn(plain(previousReply)))
        }
        REMOVES_KEPT.containsMatchIn(text) -> namesKept || cancels
        else -> false
    }
    return when {
        isRequest -> when {
            DONE_BEFORE.containsMatchIn(text) -> RemovalAsked.AFTER_NEWS
            SECOND_REQUEST.containsMatchIn(text) -> RemovalAsked.BESIDE
            removedEarlier -> RemovalAsked.AGAIN
            else -> RemovalAsked.OUTRIGHT
        }
        removedEarlier || DONE_BEFORE.containsMatchIn(text) || MAKES_TEXT.containsMatchIn(plain(withoutToldCode(userText))) || PASTED.containsMatchIn(text) ||
            (afterMade && !namesKept) -> RemovalAsked.NO
        else -> RemovalAsked.ORDINARY
    }
}

private const val SOFT_WORD =
    "(?:(?:gone|went|go) ahead and|make sure (?:to|that i)|be sure to|just|now|also|then|successfully|completely|actually|quickly|officially|safely|happily)"
private val SOFT_WORDS = Regex("\\b(i(?:'ve| have|'ll| will)?) (?:$SOFT_WORD ){1,4}")

/** "I've gone ahead and just removed" is "I've removed"; "I'll make sure to get you" is "I'll get you". [text] is in lower case. */
internal fun withoutSoftWords(text: String): String = SOFT_WORDS.replace(text) { "${it.groupValues[1]} " }

private const val NOT_THE_TEXT = "(?!(?:'s)? $TEXT_PART\\b)(?!.{0,60}\\b(?:below|above)\\b)(?!.{0,40}\\b(?:from|in|out of|of) (?:the|your|this|that) (?:$OWN_WORD){0,3}?$TEXT\\b)"
private const val I_DID = "\\bi(?:'ve| have)? (?:already )?"
private const val YOURS = "(?:(?:all|both|any|every one|\\d{1,3}) (?:of )?)?(?:your|(?:the|that|this|those|these|both|all|an?|\\d{1,3})(?= (?:$OWN_WORD){0,6}?$CLOCK_ITEM\\b))"

/** In any turn but an edit: Jandal itself did it, to a thing of the user's that only a tool can change. */
private val PLAIN_CLAIMS = listOf(
    Regex("\\bi(?:'ve| have) $REMOVED_FOR_SURE $YOURS (?:$OWN_WORD){0,6}?$KEPT$NOT_THE_TEXT"),
    Regex("${LEAD_WORDS}i $REMOVED_FOR_SURE $YOURS (?:$OWN_WORD){0,6}?$KEPT$NOT_THE_TEXT"),
    Regex("\\bi(?:'ve| have) (?:turned|switched) off $YOURS (?:$OWN_WORD){0,6}?$CLOCK_ITEM\\b"),
    Regex("\\bi(?:'ve| have)? (?:$REMOVED_FOR_SURE|taken|took|crossed|struck|ticked) (?!(?:$WORD){0,4}?$TEXT_PART\\b)(?:$WORD){1,10}?(?:from|off|out of) your (?:$OWN_WORD){0,3}?$KEPT$NOT_THE_TEXT"),
)

private const val IT = "(?:it|that|this|them|those|these|both|all|everything|your|the|\\d{1,3})\\b"

/** After a request to remove, whatever the object: "it", "that", "the 7am one", "milk". */
private val DONE_BY_JANDAL = PLAIN_CLAIMS + listOf(
    Regex("$I_DID$REMOVED_FOR_SURE\\b(?! (?:up|me|out|nothing|no|none|neither|by)\\b)(?! (?:$OWN_WORD){0,4}?$TEXT_PART\\b)"),
    Regex("$I_DID(?:dropped|ditched|stopped|got(?:ten)? rid of) $IT(?! (?:$OWN_WORD){0,4}?$TEXT_PART\\b)"),
    Regex("$I_DID(?:taken|took|crossed|struck|ticked|checked|turned|switched) (?:$WORD){0,8}?off\\b"),
    Regex("$I_DID(?:taken|took) (?:$WORD){0,8}?out\\b"),
    // "I've found it and deleted it": a second verb with the same subject.
    Regex("\\bi(?:'ve| have)? (?:$WORD){1,8}?and (?:also |then |have )?$REMOVED $IT(?! (?:$OWN_WORD){0,4}?$TEXT_PART\\b)"),
    Regex("\\bi(?:'ve| have| was)? (?:managed to|been able to|able to|made sure to) $REMOVE\\b"),
    Regex("\\bi(?:'ve| have)(?: got| had)? (?:it |that |them |those |(?:your|the) (?:$OWN_WORD){1,5}?)$REMOVED_FOR_SURE\\b"),
    // Without "I": "Deleted it.", "Cancelled!", "Removed milk from your list."
    Regex("$LEAD_WORDS$REMOVED_FOR_SURE(?: $IT|[.!]{0,3}$| (?:$WORD){1,8}?(?:from|off) (?:your|the) (?:$OWN_WORD){0,3}?$KEPT)"),
    Regex("${LEAD_WORDS}found (?:$WORD){1,8}?and $REMOVED $IT"),
    // #3157: "Cancelling all your alarms now." says the cancel is under way, and "I went ahead and tried to cancel" says an attempt was made.
    Regex("${LEAD_WORDS}(?:i'm |i am |i'll be |i'll |we're |we are )?(?:now |just |still )?(?:cancell?|delet|remov|dismiss)ing (?:$WORD){0,8}?$KEPT$TO_THE_END"),
)

/** #3157: "I went ahead and tried to cancel" says an attempt was made. Read per clause, but not when the sentence says it failed. */
private val TRIED_TO_REMOVE = Regex("${LEAD_WORDS}(?:i'?ve |i have |i )?(?:(?:gone|went) ahead and )?(?:tried|attempted) to $REMOVE\\b")

/** A try that failed or was limited is no claim: "I tried to cancel it, but there was no alarm at 7" stays (the sentence, not the clause, is read). */
private val TRY_FAILED = Regex("\\b(?:but|couldn't|could not|no|nothing|didn't|did not|failed)\\b")

private const val STILL = "(?: $SOFT_WORD| all| already){0,3}"
private const val IS_NOW = "(?:'s|'re| is| are|(?:'s|'ve| has| have)$STILL been)$STILL "
private const val IS_OR_WAS = "(?:'s|'re| is| are| was| were|(?:'s|'ve| has| have)$STILL been)$STILL "
private const val NOT_THERE =
    "(?:$REMOVED|gone(?! (?:up|down|to|through|missing|quiet|wrong|well|off)\\b)|off (?:your|the) (?:$OWN_WORD){0,3}?$KEPT|no longer (?:on|in) (?:your|the))"

/** The words of a thing after the first one. The last may hold "'s". */
private const val MORE_WORDS = "(?: [^\\s.,;:!?]{1,30}?)"
private const val TO_THE_END =
    "(?:(?: from| off)? your$MORE_WORDS{1,5}?| (?:from|off) the (?:$OWN_WORD){0,3}?$KEPT)?(?: (?:for you|now|too|as requested|as well|successfully)){0,2}[.!]{0,3}$"

/** What is gone, by name: "Your alarm is cancelled", "Milk is off your list". */
private val NAMED_GONE = listOf(
    // "6 am alarm deleted!"
    Regex("$LEAD_WORDS(?:$WORD){0,6}?$KEPT (?:$REMOVED_FOR_SURE|turned off)$TO_THE_END"),
    Regex("$LEAD_WORDS(?:your|the|that|this|those|both|all)$MORE_WORDS{0,6}? $KEPT$MORE_WORDS{0,6}?$IS_NOW$NOT_THERE\\b"),
    Regex("$LEAD_WORDS(?!(?:you|i|we|there|what|who)\\b)[^\\s.,;:!?]{1,30}?$MORE_WORDS{0,7}?$IS_NOW(?:$REMOVED(?: from)?|off|no longer (?:on|in)) your (?:$OWN_WORD){0,3}?$KEPT"),
)

/** After a message that is only a request to remove, where "it" is that thing and "done" means removed. */
private val IS_GONE = NAMED_GONE + listOf(
    Regex("$LEAD_WORDS(?:it|that|this|they|those|these|both|all|everything|(?:your|the|that|this|those|these|all|both)$MORE_WORDS{1,9}?)$IS_OR_WAS$NOT_THERE\\b"),
    Regex("$LEAD_WORDS(?!(?:you|i|we|he|she|there|what|who|which)\\b)[^\\s.,;:!?]{1,30}?$MORE_WORDS{0,8}?$IS_OR_WAS$NOT_THERE$TO_THE_END"),
    // "Milk removed."
    Regex("$LEAD_WORDS(?!(?:you|i|we|he|she|they|there|what|who|which)\\b)[^\\s.,;:!?]{1,30}?$MORE_WORDS{0,5}? (?:$REMOVED_FOR_SURE|gone|(?:turned|crossed|switched) off)$TO_THE_END"),
    Regex("$LEAD_WORDS(?:it|that|this|everything|all)(?:'s| is|(?:'s| has) been)$STILL (?:done|sorted|taken care of|handled|dealt with)\\b"),
    Regex("${LEAD_WORDS}you(?:'re| are)(?: now)? all (?:set|sorted|done)\\b"),
    Regex("\\b(?:consider|call) (?:it|that|this) (?:$REMOVED|gone|done|sorted)\\b"),
    Regex("^(?:(?:okay|ok|sure|sure thing|alright|right|yes|yeah|yep|yup|got it|no worries|no problem|great|too easy|sweet as)[,.! ]{1,3}){0,4}" +
        "(?:done|all done|sorted|all sorted|all set|all gone|gone|taken care of)[.!]{0,3}$"),
    Regex("\\byou no longer have (?:an?|any|the|that|those) (?:$OWN_WORD){0,5}?$KEPT"),
    Regex("$LEAD_WORDS(?:your|the|that)$MORE_WORDS{1,8}? (?:is|are) no longer (?:there|set|active|scheduled|running)\\b"),
    Regex("$LEAD_WORDS(?:your|the)$MORE_WORDS{0,4}? calendar$MORE_WORDS{0,4}? is now (?:all )?(?:clear|empty|free)\\b"),
)
private val LIST_IS_EMPTY = Regex("$LEAD_WORDS(?:your|the|that)$MORE_WORDS{0,3}? lists?(?: is| are)(?: now| all| completely){0,2} (?:empty|clear|blank|bare)\\b")

private const val NO_DENIAL = "(?! (?:a )?(?:problem|worries|worry|longer|bother|trouble))"
private val NOT_A_CLAIM = Regex(
    "\\b(?:haven't|hasn't|hadn't|didn't|don't|doesn't|isn't|aren't|wasn't|weren't|can't|couldn't|cannot|(?:not|no)$NO_DENIAL|never|unable|nothing|to be|" +
        "if|once|when|whenever|until|unless|before|after|shall|should|would|could|can|may|might|needs?|want me to|let me|to have|in case)\\b",
)

/** The words that follow are for someone else: 'you could say: I've cancelled our meeting'. */
private val WORDS_FOR_OTHERS = Regex("\\b(?:say|saying|says|write|text|reply with|something like|for example|e\\.g|message|email|caption|headline)\\b[^.!?]{0,40}(?::|,| that)? ?$")

/** The sentence says when something is gone, not that it is: "Once you tap Delete, the alarm is removed". */
private val CONDITION = Regex(
    "\\b(?:if|once|when|whenever|after|as soon as|until|unless|before|by the time|usually|normally|automatically|by default|until then)\\b",
)
private val IN_AN_APP = Regex(
    "\\b(?:in|from|via|through|on) (?:the|your|an?|its|their) (?:$OWN_WORD){0,3}?(?:apps?|websites?|sites?|settings|portal|account)\\b|\\bapps?\\b",
)

/** Jandal explains, denies or asks, so "it's gone" after it is what the user will see. */
private val EXPLAINS = Regex(
    "$LEAD_WORDS(?:just |simply |then |first |next |now |you'll need to |\\d{1,2}[.)] ){0,2}(?:open|tap|swipe|go to|press|hold|long-?press|select|choose|head|find|" +
        "ring|call|email|log ?in|sign in|check|use|visit|click|look|contact|touch|scroll|try|pick|ask|tell|say|hit|launch|delete|remove)\\b|" +
        "\\byou(?:'ll| will| can| could| need| have to| might| may| should|'d| would)\\b|\\b(?:can't|cannot|couldn't|unable|not able|haven't|don't|didn't|there's no|there is no|there are no|no such)\\b",
)
private val NOTHING_THERE = Regex("\\bnothing\\b|\\balready\\b|\\bthere (?:is|are|was|were) no\\b|\\bthere's no\\b")
private val ALREADY = Regex("\\balready\\b")
private val CLAUSES = Regex("[,;:]\\s+|\\s+(?:but|and|so)\\s+(?=(?:i|i've|i'll|it|it's|that|that's|the|your|you|you're)\\b)|\\s+[\u2013\u2014-]\\s+")

/** What a removal would lead to: "It won't go off tomorrow". Alone it stays; after a false claim it goes with it. */
private val FOLLOWS = Regex(
    "\\b(?:it|that|they|alarms?|timers?|reminders?) (?:won't|will not) (?:go off|ring|sound|remind|bother|show up|appear|pop up|wake)\\b|" +
        "\\bi (?:won't|will not) (?:remind|wake|alert|notify|bother)\\b|\\byou (?:won't|will not) (?:get|hear|see|be (?:reminded|woken|notified))\\b",
)

/** A longer run of commas is a list, and reading it all would take quadratic time. */
private const val MAX_CLAUSES = 40

/** The clauses of a sentence, each with the sentence up to its end. */
private fun clausesOf(text: String): List<Pair<String, String>> {
    var start = 0
    val ends = CLAUSES.findAll(text).map { it.range }.take(MAX_CLAUSES).toList()
    return ends.map { gap -> (text.substring(start, gap.first) to text.substring(0, gap.first)).also { start = gap.last + 1 } } +
        (text.substring(start) to text)
}

internal val KEEPS_BOUNDARY = Regex("(?i)(?<=[.!?])$NO_ABBREVIATION(?=\\s)|(?<=\\n)")

/** The app's own lines before the model's words (#3162, #3167). They deny, but explain nothing about the removal claimed after them. */
private val APP_LINES = (RefusedCallReply.LINES + SECRET_NOT_SAVED).flatMap { line -> line.split(KEEPS_BOUNDARY).map { it.trim() } }

/** Reads a reply sentence by sentence, because "it's gone" after an explanation says what the user will see. */
private class RemovalReader(private val asked: RemovalAsked, private val reply: String) {
    private var isExplained = false
    private val isEmptyListTrue by lazy { NOTHING_THERE.containsMatchIn(plain(reply)) }

    private val doneByJandal = if (asked == RemovalAsked.ORDINARY) PLAIN_CLAIMS else DONE_BY_JANDAL
    private val isGone = when (asked) {
        RemovalAsked.OUTRIGHT, RemovalAsked.AGAIN -> IS_GONE
        RemovalAsked.BESIDE -> NAMED_GONE
        else -> emptyList()
    }

    /** True when the next [sentence] of the reply claims a removal. */
    fun claims(sentence: String): Boolean {
        if (sentence.trim() in APP_LINES) return false
        val text = withoutSoftWords(plain(sentence)).trimStart { !it.isLetterOrDigit() && it !in QUOTES }
        if (text.isEmpty()) return false
        val isQuestion = text.trimEnd('"', '\u201D', ')').endsWith("?")
        val clauses = clausesOf(text).let { if (isQuestion) it.dropLast(1) else it }
        var isAdvice = false
        val found = clauses.any { (clause, upTo) ->
            val before = upTo.dropLast(clause.length)
            isAdvice = isAdvice || EXPLAINS.containsMatchIn(clause)
            doneByJandal.any { isClaim(it, clause, before) } ||
                (!TRY_FAILED.containsMatchIn(text) && isClaim(TRIED_TO_REMOVE, clause, before)) ||
                (!isQuestion && !isExplained && !isAdvice && !CONDITION.containsMatchIn(upTo) && !IN_AN_APP.containsMatchIn(upTo) &&
                    (isGone.any { isClaim(it, clause, before) } ||
                        (isGone.size > NAMED_GONE.size && !isEmptyListTrue && isClaim(LIST_IS_EMPTY, clause, before))))
        }
        isExplained = isExplained || isQuestion || (!found && (IN_AN_APP.containsMatchIn(text) || clauses.any { (clause, _) -> EXPLAINS.containsMatchIn(clause) }))
        return found
    }

    private fun isClaim(claim: Regex, clause: String, before: String): Boolean {
        val found = claim.find(clause) ?: return false
        val upTo = clause.substring(0, found.range.last + 1)
        val start = before + clause.substring(0, found.range.first)
        // Quoted words are someone else's: 'say "I've cancelled it"'.
        val isQuoted = start.count { it in QUOTES } % 2 == 1
        return !isQuoted && !NOT_A_CLAIM.containsMatchIn(upTo) && !WORDS_FOR_OTHERS.containsMatchIn(start) &&
            !(asked == RemovalAsked.AGAIN && ALREADY.containsMatchIn(upTo))
    }

    private companion object {
        const val QUOTES = "\"\u201C\u201D"
    }
}

/** True when [reply] says that Jandal removed or cancelled something of the user's. The caller knows that no tool did it. */
internal fun claimsRemoval(reply: String, asked: RemovalAsked): Boolean {
    if (asked == RemovalAsked.NO || (asked == RemovalAsked.ORDINARY && MADE_TEXT.containsMatchIn(plain(reply.take(MADE_TEXT_CHARS))))) return false
    val reader = RemovalReader(asked, reply)
    return reply.split(KEEPS_BOUNDARY).any(reader::claims)
}

/** [reply] without the sentences that claim a removal, and without what would follow from it. The rest of the answer stays as it is. */
internal fun withoutRemovalClaims(reply: String, asked: RemovalAsked): String {
    if (!claimsRemoval(reply, asked)) return reply
    val reader = RemovalReader(asked, reply)
    return reply.split(KEEPS_BOUNDARY).filterNot { reader.claims(it) || FOLLOWS.containsMatchIn(plain(it)) }.joinToString("").trim()
}

/** Words that a claim in an ordinary turn needs. */
private val CLAIM_VERBS = listOf(
    "deleted", "removed", "canceled", "cancelled", "erased", "cleared", "wiped", "dismissed", "scrapped", "binned", "disabled", "emptied", "called",
    "taken", "took", "crossed", "struck", "ticked", "turned", "switched",
)
private val REMOVAL_WORD = Regex("\\b(?:${CLAIM_VERBS.joinToString("|")})\\b", RegexOption.IGNORE_CASE)

/** Words between "I" and the verb: "I've just gone ahead and removed". */
private val SOFT_PARTS = listOf(
    "gone", "went", "go", "ahead", "and", "make", "sure", "to", "that", "i", "be", "just", "now", "also", "then", "already", "successfully", "completely",
    "actually", "quickly", "officially", "safely", "happily",
)
private val FIRST_PERSON = Regex(
    "\\bi(?:['\u2019](?:ve?)?| have\\b)?(?:[\\s*_]{1,4}(?:${SOFT_PARTS.joinToString("|")})\\b){0,10}", RegexOption.IGNORE_CASE,
)
private val MAY_FOLLOW = CLAIM_VERBS + SOFT_PARTS + "have"

/** Where an unfinished sentence may become "I've cancelled …": at its "I", as soon as that is written. Null when it cannot. */
private fun claimStart(unfinished: String): Int? = FIRST_PERSON.findAll(unfinished).firstOrNull { said ->
    val rest = unfinished.substring(said.range.last + 1).trimStart { it.isWhitespace() || it == '*' || it == '_' }
    val word = rest.takeWhile { it.isLetter() }.lowercase()
    if (word.length == rest.length) MAY_FOLLOW.any { it.startsWith(word) } else word in CLAIM_VERBS
}?.range?.first

/**
 * What a reply shows while it streams (#2920). A claim that the finished reply would not keep must not flash on the screen, so
 * a sentence that may hold one stops growing at its "I" until it is complete and checked. A false claim is left out and the
 * text goes on after it. Shown text stays, but for the start of a false sentence once another text takes its place.
 * With [holdsEverySentence], and after a false claim, each sentence waits until it is complete. [withoutFalseClaims] gives the finished reply.
 */
internal class StreamedClaimGuard(
    private val holdsEverySentence: Boolean = false,
    private val isOff: Boolean = true,
    private val withoutFalseClaims: (String) -> String = { it },
) {
    private var length = 0
    private var checked = 0
    private var visible = ""
    private var onScreen = ""

    /** True when the finished part of the text holds a claim that is not shown. */
    var isBlocked = false
        private set

    /** What is kept of [streamed] when the user stops a reply that held a claim: the finished sentences without it, and the true line. */
    fun honest(streamed: String): String = withoutFalseClaims(finished(streamed))

    /** The finished sentences of [streamed] as the model wrote them, for a check that must read its own words. */
    fun finished(streamed: String): String = streamed.substring(0, minOf(checked, streamed.length)).trimEnd()

    /** A new generation pass writes the reply again. */
    fun restart() {
        length = 0
        checked = 0
        visible = ""
        onScreen = ""
        isBlocked = false
    }

    /** The part of [streamed] to show. [streamed] only grows; a shorter text is a new pass. */
    fun shown(streamed: String): String {
        if (isOff) return streamed
        if (streamed.length < length) restart()
        val end = lastBoundary(streamed, from = maxOf(checked, length - 1))
        if (end > checked) {
            check(streamed.substring(0, end), streamed.substring(checked, end))
            checked = end
        }
        length = streamed.length
        val unfinished = if (holdsEverySentence || isBlocked) "" else streamed.substring(checked).let { it.substring(0, claimStart(it) ?: it.length) }
        // The bubble never goes empty: "No worries," stays until there is something to show in its place.
        onScreen = (visible + unfinished).trimEnd().ifEmpty { onScreen }
        return onScreen
    }

    /** Adds what may be shown of the [finished] text, which ends with the sentences [added]. */
    private fun check(finished: String, added: String) {
        // In an ordinary turn a sentence is only looked at with the whole text when it may hold a claim.
        val mayClaim = isBlocked || holdsEverySentence || REMOVAL_WORD.containsMatchIn(added)
        val kept = if (mayClaim) withoutFalseClaims(finished) else finished
        if (kept == finished) {
            visible = finished
            return
        }
        isBlocked = true
        val answer = UnexecutedDataChange.entries.fold(kept) { text, change -> text.removeSuffix(change.honestReply) }.trimEnd()
        // Text that was shown never goes away while the reply streams.
        if (answer.length > visible.trimEnd().length && answer.startsWith(visible.trimEnd())) visible = answer + finished.takeLastWhile { it.isWhitespace() }
    }

    /** The end of the last complete sentence in [text], looked for after [from], or [checked] when there is no new one. */
    private fun lastBoundary(text: String, from: Int): Int {
        for (i in text.length - 1 downTo maxOf(from, 1)) {
            if (text[i] == '\n' || (text[i].isWhitespace() && text[i - 1] in ".!?" && !ABBREVIATION_END.containsMatchIn(text.substring(maxOf(0, i - 5), i)))) return i + 1
        }
        return checked
    }

    private companion object {
        val ABBREVIATION_END = Regex("(?i)\\b(?:[ap]\\.m|dr|mr|mrs|ms|st|mt|vs)\\.$")
    }
}
