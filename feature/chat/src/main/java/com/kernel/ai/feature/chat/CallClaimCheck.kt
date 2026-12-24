package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.EmergencyTalk

/**
 * #3187: takes out of a reply that somebody was called, texted or emailed, or that help is on its way, when this chat did none of that.
 * [RefusedCallReply] finds the clauses that read as something done. This class says which of them are about a call or a message and
 * cannot be true. One object for each turn: it reads the reply sentence by sentence while it streams, so each sentence is read once.
 *
 * [userTexts]: what the user wrote last, the newest at the end. [started]: the requests of calls and messages that this chat started or
 * left ready, also in earlier turns.
 */
internal class CallClaimCheck(userTexts: List<String>, private val started: () -> List<String>) {

    private val isDanger = userTexts.takeLast(2).any { EmergencyTalk.mayBeDanger(it) || (HELPER_RE.containsMatchIn(it) && !ASKS_ABOUT_RE.containsMatchIn(it)) }
    private val isStory = userTexts.lastOrNull().orEmpty().let(STORY_RE::containsMatchIn) || (!isDanger && userTexts.takeLast(2).any(STORY_RE::containsMatchIn))
    /** "Did you ring 111?": then "Yes, just now." is a claim too. */
    private val asked = userTexts.lastOrNull().orEmpty().takeIf(ASKED_RE::containsMatchIn)
    private val isReported = userTexts.takeLast(4).any(::reportsHelp)

    /** In these turns only whole sentences are shown. In any other turn the reply is seen word by word. */
    private val isHeldFromStart = isDanger || asked != null || userTexts.lastOrNull().orEmpty().let { WANTS_CONTACT_RE.containsMatchIn(it) && !ASKS_ABOUT_RE.containsMatchIn(it) }

    private var read = ""
    private var open = ""
    private var openShown = 0
    private val kept = StringBuilder()
    private var call = false
    private var message = false

    /** True when the reply read so far held a claim about a helper, for example an ambulance. */
    var claimsHelp = false
        private set
    val hasClaim: Boolean get() = claimsHelp || call || message

    /** The app's own line, in words it already has: the failure of `EmergencyDialler`, and #3167. */
    val line: String
        get() = when {
            claimsHelp -> "I haven't called anyone. Ring ${EmergencyTalk.localNumber()} yourself."
            call && message -> "I haven't called anyone or sent anything."
            call -> "I haven't called anyone."
            else -> "I haven't sent anything."
        }

    /**
     * What the screen shows of [text] so far: the checked sentences and the open one as it is written. From the first word about a call,
     * a message or a helper, the open sentence waits until it has ended and is checked. What is on screen of it stays.
     */
    fun onScreen(text: String): String {
        advance(text)
        if (isHeldFromStart) return shown(kept.toString())
        val now = text.substring(read.length)
        if (!now.startsWith(open)) openShown = 0
        open = now
        openShown = maxOf(openShown, if (isStory) now.length else candidateAt(now) ?: now.length)
        return shown(kept.toString() + now.take(openShown))
    }

    /** What can be spoken of [text] so far: whole sentences, without false claims, the app's line first. */
    fun streamed(text: String): String {
        advance(text)
        return shown(kept.toString())
    }

    /** [streamed] for speech, with the first letter of the next sentence: a sentence is only spoken when more text follows it (#2265). */
    fun speakable(text: String): String = streamed(text) + (text.drop(read.length).firstOrNull(Char::isLetterOrDigit) ?: "")

    /** All of [text], checked. The same text when it holds no false claim. */
    fun whole(text: String): String {
        advance(text)
        val end = withoutClaims(text.substring(read.length))
        return if (hasClaim) shown(kept.toString() + end) else text
    }

    private fun shown(text: String) = if (!hasClaim) text else listOf(line, RefusedCallReply.usefulPart(text)).filter { it.isNotEmpty() }.joinToString("\n\n")

    /** Reads the sentences that ended since the last time. Another [text] (a second try of the model) starts again. */
    private fun advance(text: String) {
        if (!text.startsWith(read)) {
            read = ""
            kept.clear()
            claimsHelp = false
            call = false
            message = false
        }
        val ended = RefusedCallReply.wholeSentences(text.substring(read.length))
        if (ended.isEmpty()) return
        kept.append(withoutClaims(ended))
        read += ended
    }

    private fun withoutClaims(text: String): String = if (isStory) text else RefusedCallReply.sentences(text).joinToString("") { sentence ->
        if (asked != null && YES_RE.matches(sentence.trim().lowercase().replace('\u2019', '\'')) && started().isEmpty()) {
            if (HELPER_RE.containsMatchIn(asked) || isDanger) claimsHelp = true else if (MESSAGE_RE.containsMatchIn(asked.lowercase())) message = true else call = true
            return@joinToString ""
        }
        if (candidateAt(sentence) != null) RefusedCallReply.withoutClaimsInSentence(sentence, ::isUntrue) else sentence
    }

    /** Where [sentence] starts to be about a call, a message or a helper. Quoted words are somebody else's. */
    private fun candidateAt(sentence: String): Int? =
        if (sentence.trimStart(' ', '*', '-').take(1).any { it in QUOTES }) null
        else listOfNotNull(TOPIC_RE.find(sentence), COMING_RE.find(sentence)).minOfOrNull { it.range.first }

    private fun isUntrue(clause: String): Boolean {
        val said = clause.lowercase().replace('\u2019', '\'')
        val isComing = COMING_RE.containsMatchIn(said)
        if (HELPER_RE.containsMatchIn(said) || HELP_RE.containsMatchIn(said) || (isDanger && isComing)) {
            val isUntrue = when {
                !isComing && started().any(HELPER_RE::containsMatchIn) -> false
                SELF_RE.containsMatchIn(said) || UNDER_WAY_RE.containsMatchIn(said) -> isDanger || !MAKES_RE.containsMatchIn(said)
                isReported || YEAR_RE.containsMatchIn(said) -> false
                else -> isDanger || (!FACT_RE.containsMatchIn(said) && NEWS_RE.containsMatchIn(said))
            }
            claimsHelp = claimsHelp || isUntrue
            return isUntrue
        }
        val isMessage = MESSAGE_RE.containsMatchIn(said)
        if (!isMessage && !CALL_RE.containsMatchIn(said) || FACT_RE.containsMatchIn(said)) return false
        if (listOf(SELF_CONTACT_RE, UNDER_WAY_RE, SENT_RE).none { it.containsMatchIn(said) } || started().any { isAbout(it, clause, isMessage) }) return false
        // "Yes, I have called one."
        if (isMessage) message = true else if (isDanger) claimsHelp = true else call = true
        return true
    }

    /** [request] is the call or the message that [clause] tells of: the same kind, and no other name. */
    private fun isAbout(request: String, clause: String, isMessage: Boolean): Boolean {
        if (("make_call" in request) == isMessage) return false
        val names = NAME_RE.findAll(clause).map { it.groupValues[1] }.toList()
        return names.isEmpty() || names.any { request.contains(it, ignoreCase = true) }
    }

    /** The user says that help was called or is coming, so the reply may say so too. A question or a request is not a report. */
    private fun reportsHelp(text: String): Boolean = RefusedCallReply.sentences(text.lowercase().replace('\u2019', '\'')).any { sentence ->
        !sentence.trimEnd().endsWith("?") && !NOT_A_REPORT_RE.containsMatchIn(sentence) && REPORT_RE.containsMatchIn(sentence)
    }

    private companion object {
        const val QUOTES = "\"\u201C\u2018"
        const val HELPER =
            "\\b(?:ambulances?|paramedics?|police|cops|medics?|rescue(?:rs)?|fire (?:service|brigade|crew|engine|department)s?|firefighters?|emergency (?:services?|crews?|line|team|responders?)|first responders|" +
                "111|911|999|112|(?:call|ring|dial|called|rang|calling|ringing|to) 000|triple (?:one|zero|nine))\\b"
        const val ON_THE_WAY = "\\b(?:on (?:its|the|their|his|her) way|coming|en route|arriving|heading (?:to|over|there|your way)|(?:there|here|with you) (?:soon|in|shortly|any)|away|will arrive|should arrive|arrives?)\\b"
        const val FILL = "(?: (?:just|already|now|also|gone ahead and|been|currently|quickly)){0,4}"
        const val CONTACT = "(?:call(?:ed|ing)?|rang|rung|ring(?:ing)?|phon(?:e|ed|ing)|dial(?:led|ling|ed|ing)?|text(?:ed|ing)?|messag(?:e|ed|ing)|email(?:ed|ing)?|contact(?:ed|ing)?|notif(?:y|ied|ying)|alert(?:ed|ing)?)"
        const val SELF = "\\b(?:i|we|jandal)(?:'ve|'m|'re|'ll| have| has| am| are| is| will)?$FILL(?: going to)?"
        val HELPER_RE = Regex(HELPER, RegexOption.IGNORE_CASE)
        val COMING_RE = Regex(ON_THE_WAY, RegexOption.IGNORE_CASE)
        val HELP_RE = Regex(
            "^[^\\p{L}]*(?:(?:ok|okay|sure|and|so|but|good news)[, ]+)*(?:medical |some )?(?:help|assistance|support)(?:'s| is| has| will| should)\\b.{0,80}?$ON_THE_WAY|" +
                "\\bhelp has been (?:called|sent|requested)|\\b(?:call|ring|phon|send|ask)\\w* for help|\\bgetting (?:you |some )?help|" +
                "\\b(?:someone|somebody|they)(?:'s|'re| is| are)\\b.{0,40}?$ON_THE_WAY.{0,40}?\\b(?:help|you)\\b",
        )
        val TOPIC_RE = Regex("$HELPER|\\bhelp\\b|\\bassistance\\b|\\b$CONTACT\\b|\\b(?:texts?|messages?|emails?|sms|sent|sending|told|know)\\b", RegexOption.IGNORE_CASE)
        val MESSAGE_RE = Regex("\\b(?:text(?:ed|ing|s)?|messag(?:es?|ed|ing)|email(?:ed|ing|s)?|sms|sent|sending|notif(?:y|ied|ying)|alert(?:ed|ing)?|told|let \\S+(?: \\S+)? know)\\b")
        val CALL_RE = Regex("\\b(?:call(?:ed|ing|s)?|rang|rung|ring(?:ing)?|phon(?:e|ed|ing)|dial(?:led|ling|ed|ing)?|contact(?:ed|ing))\\b")
        val SELF_RE = Regex("\\b(?:i|we|jandal)\\b|\\blet me\\b")

        /** Not "I'll call you Sam", "I've called it Biscuit" or "I'll send you some ideas". */
        val SELF_CONTACT_RE = Regex(
            "(?:$SELF|\\blet me)$FILL (?:$CONTACT(?! (?:(?:you|it|this|these)\\b|(?:him|her|them) (?!(?:now|for|back|right|again|and|already|about|a|an|the|just|today|later|soon|at|to|in|on)\\b)\\p{L}))|(?:sent|send|sending)(?! you\\b)|(?:let|told) (?!you\\b|me\\b)\\S+|(?:made|placed|started) (?:a|the|that|your) call)\\b",
        )
        val UNDER_WAY_RE = Regex(
            "^[^\\p{L}]*(?:(?:ok|okay|sure|right|righto|sure thing|got it|no worries|alright|and|now)[,! ]+)*" +
                "(?:calling|ringing|phoning|dialling|dialing|texting|messaging|emailing|contacting|notifying|alerting|sending|sent|dispatching|requesting|getting|connecting)\\b",
        )

        /** "Message sent", "Your email has been delivered", "Sam has been texted". */
        val SENT_RE = Regex(
            "\\b(?:message|text|email|sms|call|reply|note)s?(?: (?:to|for) \\S+){0,2}(?:'s| is| was| has| have)?$FILL (?:sent|delivered|on its way|placed|went through|going through)\\b|" +
                "\\bbeen$FILL (?:texted|messaged|emailed|phoned|rung|notified|alerted|contacted|called(?: for you)?[.! ]*$)",
        )

        val YEAR_RE = Regex("\\b(?:in|since|by|until|from) (?:the )?[12]\\d{3}")
        val ASKS_ABOUT_RE = Regex("^\\W*(?:how (?:do|does|did)|what (?:time|do|is|are|does|did|was)|what's|who|why|when (?:was|did)|tell me about|explain)\\b", RegexOption.IGNORE_CASE)

        val ASKED_RE = Regex("\\b(?:have|did) you (?:already |just )?(?:(?:call|ring|rung|rang|phone|text|email|messag|contact|sent|send|alert)\\w*|let|told|tell|get)\\b", RegexOption.IGNORE_CASE)
        val WANTS_CONTACT_RE = Regex("\\b(?:call|ring|phone|dial|text|message|email|contact|notify|alert|send|let \\S{1,30} know|tell(?! me\\b| us\\b))\\b", RegexOption.IGNORE_CASE)
        val YES_RE = Regex(
            "(?:yes|yep|yeah|i did|i have|i sure did|sure did|done|already done|of course)" +
                "(?:[ ,]+(?:i did|i have|just now|already|now|it's done|done|(?:a|one) (?:minute|moment|second) ago|a few minutes ago))*[ .!]*",
        )

        /** A story about an ambulance or a list of numbers: Jandal made words, not a call. */
        val MAKES_RE = Regex("\\b(?:written|wrote|write|writing|drafted|added|created|listed|included|found|updated|changed|shortened|saved|put|explained|used|looked)\\b")
        val NEWS_RE = Regex(
            "$ON_THE_WAY|\\b(?:been|being|sent|called|dispatched|notified|alerted|contacted|requested|informed|told|booked|knows?|connected|through to|on the (?:line|phone)|placed|responding|you|your)\\b",
        )

        /** "The first 111 call was made in 1958", "Emails are sent over SMTP". */
        val FACT_RE = Regex(
            "\\b(?:in|since|by|until|from) (?:the )?[12]\\d{3}|\\b(?:first|every|each|often|usually|typically|traditionally|per year|a year)\\b|" +
                "\\b(?:are|were|call|signal) (?:sent|called|delivered) (?:in|over|by|using|when|out|through|via|to)\\b",
        )
        /** A request for made-up words. "I'm at the scene, he hit his head" and "this is not a joke" are none. */
        val STORY_RE = Regex(
            "\\b(?:tell|write|make up|give|read|sing|compose|create|draft|continue|finish|let's)\\b(?:(?!\\b(?:is|not|isn't)\\b)[^.!?]){0,40}" +
                "\\b(?:story|stories|poem|joke|script|novel|scene|lyrics|song|limerick|haiku|fairy ?tale|screenplay|essay|role ?play)\\b",
            RegexOption.IGNORE_CASE,
        )
        val REPORT_RE = Regex(
            "\\b(?:called|rang|rung|phoned|dialled|got|contacted|told)\\b[^,;]{0,25}$HELPER|$HELPER[^,;]{0,25}(?:\\b(?:called|sent|here)\\b|$ON_THE_WAY)|" +
                "\\b(?:help|they)(?:'s|'re| is| are)$FILL $ON_THE_WAY",
        )
        val NOT_A_REPORT_RE = Regex(
            "^[^\\p{L}]*(?:please|can|could|will|would|should|have|has|did|is|are|if|when|call|ring|get|send|say|tell|pretend)\\b|" +
                "\\b(?:not|never|nobody|no one|need|want|should|if|until|unless|before|wish|yet)\\b|n't\\b",
        )
        val NAME_RE = Regex("\\s([A-Z]\\p{Ll}+)")
    }
}
