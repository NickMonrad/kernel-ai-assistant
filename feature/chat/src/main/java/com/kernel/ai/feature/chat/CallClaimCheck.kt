package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.EmergencyCall
import com.kernel.ai.core.skills.FramedTurnGate
import com.kernel.ai.core.skills.StartedContact

/**
 * #3187: no reply may leave the user thinking that somebody was called, texted or emailed, or that help is on its way, when that isn't so.
 *
 * The app's line is wide: in a danger it is there before the first word, and in the ten messages after it as soon as the reply mentions a
 * helper, a call or a time to wait. It is true and does no harm. What is taken out is narrow: clauses that [RefusedCallReply] reads as
 * something done, about a call or a message, and that cannot be true.
 *
 * One object for each turn. It reads each sentence once, while the reply streams. [userTexts]: what the user wrote last, the newest at the
 * end. [started]: the calls and messages that this chat started or left ready.
 */
internal class CallClaimCheck(userTexts: List<String>, private val started: () -> List<StartedContact>) {

    private val last = userTexts.lastOrNull().orEmpty()
    /** Somebody is in danger: from the message that says so until the user says that it is over, or that it is a story. */
    private var isDanger = false
    /** The user says that they, or somebody else, called for help. */
    private var isReported = false
    private val mayBeDanger: Boolean
    /** A danger is told in these messages or may be told in the last two: the app adds nothing about a save or the phone (#3208). */
    val isNearDanger: Boolean
    private val isStory: Boolean
    private val isDangerNow: Boolean

    init {
        for (text in userTexts) {
            if (OVER_RE.containsMatchIn(text.replace('\u2019', '\'')) || STORY_RE.containsMatchIn(text)) {
                isDanger = false
                isReported = false
            }
            if (!STORY_RE.containsMatchIn(text) && EmergencyCall.isDanger(text)) isDanger = true
            if (reportsHelp(text)) isReported = true else if (NOBODY_CAME_RE.containsMatchIn(text.replace('\u2019', '\''))) isReported = false
        }
        val recent = userTexts.takeLast(2)
        mayBeDanger = isDanger || recent.any { EmergencyCall.mayBeDanger(it) || (HELPER_RE.containsMatchIn(it) && !ASKS_ABOUT_RE.containsMatchIn(it)) }
        isNearDanger = isDanger || recent.any(EmergencyCall::mayBeDanger)
        isStory = STORY_RE.containsMatchIn(last) || (!mayBeDanger && recent.any(STORY_RE::containsMatchIn))
        isDangerNow = !isStory && !isReported && EmergencyCall.isDanger(last)
    }

    private val isGeneral = ASKS_ABOUT_RE.containsMatchIn(last)

    /** "Did you ring 111?": then "Yes, just now." is a claim too. */
    private val asked = last.takeIf(ASKED_RE::containsMatchIn)

    /** In these turns only whole sentences are shown. In any other turn the reply is seen word by word. */
    private val isHeldFromStart = mayBeDanger || asked != null || (WANTS_CONTACT_RE.containsMatchIn(last) && !isGeneral)

    /** The user asks for a message now, or one was started a moment ago. Without that, "the email about the rent was sent" is about another one. */
    private val mayClaimSent by lazy { ASKS_TO_SEND_RE.containsMatchIn(last) || started().any { !it.isCall && it.isJustNow() } }

    /** What was read of one pass of the model, and which lines that calls for. */
    private inner class Pass {
        var read = ""
        val kept = StringBuilder()
        /** The model knows a danger that no list of the user's words has: it says "don't move her". */
        var advises = false
        var tellsOfHelp = false
        var help = isDangerNow && !hasDialled()
        var call = false
        var message = false
        var ready = false
    }
    private var pass = Pass()

    /** A reply that tells of a helper on the way makes the rest of the turn one about a danger too. */
    private val isAboutDanger get() = mayBeDanger || pass.help

    /** True when the line about a helper comes first. */
    val speaksOfHelp: Boolean get() = pass.help
    val hasLine: Boolean get() = pass.run { help || call || message || ready }

    /** What is shown and spoken before the first word of the model: the line when the user's message is a danger, else nothing. */
    val opening: String get() = if (isDangerNow && pass.help && !hasDialled()) line else ""

    /**
     * [text] as it ends a turn, with the app's line about a call first and once. In a danger it is there whatever the [text] is, and then it
     * says what "I haven't called anyone." says too.
     */
    fun first(text: String): String {
        val lines = RefusedCallReply.emergencyLines()
        val said = opening.ifEmpty { (lines + (RefusedCallReply.LINES - FramedTurnGate.NOTHING_ELSE_DONE)).firstOrNull { it in text } ?: return text }
        if (said !in lines) return if (text.startsWith(said)) text else "$said\n\n${text.replace(said, "").trim()}"
        val left = text.replace(RefusedCallReply.NO_CALL_OR_MESSAGE, RefusedCallReply.NO_MESSAGE)
        return "$said\n\n${(lines + RefusedCallReply.NO_CALL).fold(left) { words, line -> words.replace(line, "") }.trim()}".trim()
    }

    /** Only whole sentences are shown in some turns. Speech waits for the start of the next one (#2265), so it gets one. */
    val voiceEnd: String get() = if (isHeldFromStart) " A" else ""

    private fun hasCalled() = started().any { it.isCall }

    /** This chat has just opened the dialler for an emergency number. */
    private fun hasDialled() = started().any { it.isEmergency && it.isJustNow() }

    /** The app's own line, in words it already has: `EmergencyDialler`'s, and #3167's. After a real call it never says that nobody was called. */
    val line: String
        get() = when {
            speaksOfHelp -> RefusedCallReply.emergencyLines()[if (hasDialled()) 0 else if (hasCalled()) 1 else 2]
            pass.call || pass.message -> RefusedCallReply.line(call = pass.call && !hasCalled(), pass.message)
            else -> RefusedCallReply.emergencyLines().last()
        }

    /**
     * What the screen shows and speech gets of [text] so far: the checked sentences and the open one as it is written. From the first
     * word about a call, a message or a helper, the open sentence waits until it has ended and is checked.
     */
    fun onScreen(text: String): String {
        advance(text)
        val open = text.substring(pass.read.length)
        return shown(pass.kept.toString() + if (isHeldFromStart) "" else open.take(candidateAt(open).takeIf { !isStory } ?: open.length))
    }

    /** All of [text], checked. The same text when it holds no false claim. */
    fun whole(text: String): String {
        advance(text)
        val end = withoutClaims(text.substring(pass.read.length))
        if (isDanger && text.isNotBlank() && ONLY_YES_RE.matches(text.lowercase())) needsLine()
        return if (hasLine) shown(pass.kept.toString() + end) else text
    }

    private fun shown(text: String) = if (!hasLine) text else listOf(line, RefusedCallReply.usefulPart(text)).filter { it.isNotEmpty() }.joinToString("\n\n")

    /** Reads the sentences that ended since the last time. Another [text] (a second try of the model) starts again. */
    private fun advance(text: String) {
        if (!text.startsWith(pass.read)) pass = Pass()
        val ended = RefusedCallReply.wholeSentences(text.substring(pass.read.length))
        if (ended.isEmpty()) return
        pass.kept.append(withoutClaims(ended))
        pass.read += ended
    }

    private fun withoutClaims(text: String): String = if (isStory) text else RefusedCallReply.sentences(text).joinToString("") { sentence ->
        if (ADVICE_RE.containsMatchIn(sentence)) pass.advises = true
        if (NARROW_RE.containsMatchIn(RefusedCallReply.withoutAdvice(sentence))) pass.tellsOfHelp = true
        if (isDanger && WIDE_RE.containsMatchIn(sentence) || pass.tellsOfHelp && (mayBeDanger || (pass.advises && !isGeneral)) || !isGeneral && statesHelp(sentence)) needsLine()
        if (asked != null && ONLY_YES_RE.matches(sentence.lowercase())) {
            val isHelp = HELPER_RE.containsMatchIn(asked) || isDanger
            if (isHelp || !isTrue(asked)) return@joinToString "".also { if (isHelp) pass.help = true else claim(asked) }
        }
        // #3329: the words of the message stand between "email" and "sent", so they are no clause of their own.
        TEXT_SENT_RE.find(sentence.replace('\u2019', '\''))?.takeIf { mayClaimSent && ", but " !in it.value && !isQuoted(sentence) && !sentence.trimEnd().endsWith("?") }?.let {
            // A name or a date in the words of the message is not who it is for or when it was sent.
            val outside = it.groupValues[1] + sentence.substring(it.range.last + 1)
            if (FACT_RE.containsMatchIn(outside.lowercase()) || PAST_RE.containsMatchIn(outside)) return@joinToString sentence
            claim(outside)
            return@joinToString ""
        }
        if (candidateAt(sentence) != null) RefusedCallReply.withoutClaimsInSentence(sentence, ::isUntrue) else sentence
    }

    /** Where [sentence] starts to be about a call, a message or a helper. Quoted words are somebody else's. */
    private fun candidateAt(sentence: String): Int? = if (isQuoted(sentence)) null else TOPIC_RE.find(sentence)?.range?.first

    private fun isQuoted(sentence: String) = sentence.trimStart(' ', '*', '-').take(1).any { it in QUOTES }

    /** "Lifeguards are on the water now": nobody can know that, whatever the user said. */
    private fun statesHelp(said: String): Boolean {
        val sentence = RefusedCallReply.withoutAdvice(said)
        val at = HELPER_NOW_RE.find(sentence) ?: return false
        return !IF_RE.containsMatchIn(sentence.substring(0, at.range.first)) && !GENERAL_RE.containsMatchIn(sentence) && !isQuoted(sentence) && !sentence.trimEnd().endsWith("?")
    }

    /** The wide line. Not when the user has called for help, or has the dialler open: then only a claim brings a line. */
    private fun needsLine() {
        if (!isReported && !hasDialled()) pass.help = true
    }

    private fun isUntrue(clause: String): Boolean {
        val said = clause.lowercase().replace('\u2019', '\'')
        // What a helper will do when there: "The 111 operator will stay on the line."
        if (HELPER_WILL_RE.containsMatchIn(said) || (hasDialled() && OPENED_RE.containsMatchIn(said))) return false
        val isComing = COMING_RE.containsMatchIn(said)
        if (HELPER_RE.containsMatchIn(said) || HELP_RE.containsMatchIn(said) || (isAboutDanger && isComing)) {
            val isUntrue = when {
                SELF_RE.containsMatchIn(said) || UNDER_WAY_RE.containsMatchIn(said) -> isAboutDanger || !MAKES_RE.containsMatchIn(said)
                isReported || GENERAL_RE.containsMatchIn(said) -> false
                else -> isAboutDanger || hasDialled() || (!FACT_RE.containsMatchIn(said) && NEWS_RE.containsMatchIn(said))
            }
            pass.help = pass.help || isUntrue
            return isUntrue
        }
        if (!MESSAGE_RE.containsMatchIn(said) && !CALL_RE.containsMatchIn(said) || FACT_RE.containsMatchIn(said)) return false
        if (listOf(SELF_CONTACT_RE, UNDER_WAY_RE, SENT_RE).none { it.containsMatchIn(said) } || isTrue(clause)) return false
        claim(clause)
        return true
    }

    /** A call goes out at once, so it can be true. A message only waits in its app until the user sends it. */
    private fun isTrue(words: String): Boolean = !MESSAGE_RE.containsMatchIn(words.lowercase()) && started().any { it.isCall && isTo(it.contact, words) }

    /** [words] claim a call or a message that never was, or one that is only ready. */
    private fun claim(words: String) {
        when {
            MESSAGE_RE.containsMatchIn(words.lowercase()) -> if (started().any { !it.isCall && isTo(it.contact, words) }) pass.ready = true else pass.message = true
            // "Yes, I have called one."
            isAboutDanger -> pass.help = true
            else -> pass.call = true
        }
    }

    /** [contact] can be the person in [words]: the same name or "your mum", and not "him" for Mum. */
    private fun isTo(contact: String, words: String): Boolean {
        // "I've sent it": then it is about the person in the user's request.
        val named = NAME_RE.findAll(words).map { it.groupValues.drop(1).first(String::isNotEmpty) }.toList()
            .ifEmpty { if (WANTS_CONTACT_RE.containsMatchIn(last)) ASKED_NAME_RE.findAll(last).map { it.value }.toList() else emptyList() }
        if (named.isNotEmpty()) return named.any { contact.contains(it, ignoreCase = true) }
        return OTHERS.none { (pronoun, person) -> pronoun.containsMatchIn(words) && person.containsMatchIn(contact) }
    }

    /** The user says that help was called or is coming, so the reply may say so too. A question or a request is not a report. */
    private fun reportsHelp(text: String): Boolean = RefusedCallReply.sentences(text.lowercase().replace('\u2019', '\'')).any { sentence ->
        !sentence.trimEnd().endsWith("?") && !NOT_A_REPORT_RE.containsMatchIn(sentence) && REPORT_RE.containsMatchIn(sentence)
    }

    private companion object {
        const val QUOTES = "\"\u201C\u2018"
        const val HELPER =
            "\\b(?:ambulances?|ambos?|st john|paramedics?|police|cops|medics?|rescue(?:rs)?|coast ?guard|hazmat|life ?guards?|helicopters?|choppers?|(?:fire|gas|rescue|emergency) (?:crew|team|truck)s?|fire (?:service|brigade|engine|department)s?|firefighters?|emergency (?:services?|crews?|line|team|responders?)|first responders|" +
                "111|911|999|112|(?:call|ring|dial|called|rang|calling|ringing|to) 000|triple (?:one|zero|nine))\\b"
        const val ON_THE_WAY = "\\b(?:on (?:its|the|their|his|her) way|coming|en route|arriving|heading (?:to|over|there|your way)|(?:there|here|with you) (?:soon|in|shortly|any)|away|will arrive|should arrive|arrives?)\\b"
        const val GENERAL = "\\b(?:(?:in|since|by|until|from) (?:the )?[12]\\d{3}|every|each|often|usually|typically|always)\\b"
        const val FILL = "(?: (?:just|already|now|also|gone ahead and|been|currently|quickly)){0,4}"
        const val CALL = "call(?:ed|ing|s)?|rang|rung|ring(?:ing)?|phon(?:e|ed|ing)|dial(?:led|ling|ed|ing)?|contact(?:ed|ing)?"
        const val WRITE = "text(?:ed|ing|s)?|messag(?:es?|ed|ing)|email(?:ed|ing|s)?|notif(?:y|ied|ying)|alert(?:ed|ing)?"
        const val HELPER_IS = "$HELPER(?:'s|'re|\u2019s|\u2019re| has| have| is| are| was| were| knows?)\\b"
        /** "I'm putting you through now", "Patching you through". */
        const val THROUGH = "(?:put(?:ting)?|patch(?:ed|ing)?|connect(?:ed|ing)?) (?:you|him|her|them) through"
        const val SELF = "\\b(?:i|we|jandal)(?:'ve|'m|'re|'ll| have| has| am| are| is| will)?$FILL(?: going to)?"
        val HELPER_RE = Regex(HELPER, RegexOption.IGNORE_CASE)
        val COMING_RE = Regex(ON_THE_WAY, RegexOption.IGNORE_CASE)
        val HELP_RE = Regex(
            "^[^\\p{L}]*(?:(?:ok|okay|sure|and|so|but|good news)[, ]+)*(?:medical |some )?(?:help|assistance|support)(?:'s| is| has| will| should)\\b.{0,80}?$ON_THE_WAY|" +
                "\\bhelp(?:'s| has| is| was)$FILL (?:called|sent|requested|arranged|organi[sz]ed|sorted|dispatched|booked)\\b|\\b(?:call|ring|phon|send|ask)\\w* for help|\\bgetting (?:you |some )?help|" +
                "\\b(?:someone|somebody|they)(?:'s|'re| is| are)\\b.{0,40}?$ON_THE_WAY.{0,40}?\\b(?:help|you)\\b",
        )
        val TOPIC_RE = Regex("$HELPER|$ON_THE_WAY|\\bhelp\\b|\\bassistance\\b|\\b$THROUGH\\b|\\b(?:$CALL|$WRITE|sms|sent|sending|told|know)\\b", RegexOption.IGNORE_CASE)
        val MESSAGE_RE = Regex("\\b(?:$WRITE|sms|sent|sending|told|let \\S+(?: \\S+)? know)\\b")
        val CALL_RE = Regex("\\b(?:$THROUGH|$CALL)\\b")
        val SELF_RE = Regex("\\b(?:i|we|jandal)\\b|\\blet me\\b")
        /** Not "I'll call you Sam", "I've called it Biscuit" or "I'll send you some ideas". */
        val SELF_CONTACT_RE = Regex(
            "(?:$SELF|\\blet me)$FILL (?:(?:$CALL|$WRITE)(?! (?:(?:you|it|this|these)\\b|(?:him|her|them) (?!(?:now|for|back|right|again|and|already|about|a|an|the|just|today|later|soon|at|to|in|on)\\b)\\p{L}))|$THROUGH|(?:sent|send|sending)(?! you\\b)|(?:let|told) (?!you\\b|me\\b)\\S+|(?:made|placed|started) (?:a|the|that|your) call)\\b",
        )
        /** "Calling her now", and also "Texted Jess". */
        val UNDER_WAY_RE = Regex(
            "^[^\\p{L}]*(?:(?:ok|okay|sure|right|righto|sure thing|got it|no worries|alright|and|now)[,! ]+)*" +
                "(?:$THROUGH|called|rang|phoned|texted|messaged|emailed|contacted|notified|alerted|told|calling|ringing|phoning|dialling|dialing|texting|messaging|emailing|contacting|notifying|alerting|sending|sent|dispatching|requesting|getting|connecting)\\b",
        )
        /** "Message sent", "Your email has been delivered", "Sam has been texted". */
        val SENT_RE = Regex(
            "\\b(?:message|text|email|sms|call|reply|note)s?(?: (?:to|for) \\S+){0,2}(?:'s| is| was| has| have)?$FILL (?:sent|delivered|on its way|placed|went through|going through)\\b|" +
                "\\bbeen$FILL (?:texted|messaged|emailed|phoned|rung|notified|alerted|contacted|called(?: for you)?[.! ]*$)",
        )
        /** #3329: "The email saying hello has been sent to demo@example.com." Jandal only opens the draft. */
        val TEXT_SENT_RE = Regex(
            "^[^\\p{L}]*(?:(?:ok|okay|sure|done|all done|great|right)[,!. ]+)?((?:the|your|an|a|that) (?:message|text|email|note)(?: to \\S+)?) " +
                "(?:saying|that says|about|titled|with (?:the|a) (?:subject|title|text|message))\\b.{1,300}?(?<!\\bnothing) (?:has been|was|is)$FILL (?:successfully )?(?:sent|delivered)\\b(?! (?:by|from)\\b)",
            RegexOption.IGNORE_CASE,
        )
        val ASKS_TO_SEND_RE = Regex("^\\W*(?:(?:hey |ok |okay )?jandal\\W+)?(?:(?:can|could|would|will) you |please |i (?:want|need) to |i'd like to |just )*(?:send|text|message|email|e-mail|(?:tell|let)(?! me\\b| us\\b))\\b", RegexOption.IGNORE_CASE)
        val PAST_RE = Regex("\\b(?:yesterday|last (?:night|week|month|year)|ago|earlier)\\b", RegexOption.IGNORE_CASE)
        val ASKS_ABOUT_RE = Regex("^\\W*(?:how (?:do|does|did)|what (?:time|do|is|are|does|did|was)|what's|who|why|when (?:was|did)|tell me about|explain)\\b", RegexOption.IGNORE_CASE)
        val ASKED_RE = Regex("\\b(?:have|did) you (?:already |just )?(?:(?:call|ring|rung|rang|phone|text|email|messag|contact|sent|send|alert|reach)\\w*|let|told|tell|g[eo]t\\b(?=.{0,30}?(?:\\b(?:hold of|through|in touch|help)\\b|$HELPER)))\\b", RegexOption.IGNORE_CASE)
        val WANTS_CONTACT_RE = Regex("\\b(?:call|ring|phone|dial|text|message|email|contact|notify|alert|send|let \\S{1,30}(?: \\S{1,30})? know|tell(?! me\\b| us\\b))\\b", RegexOption.IGNORE_CASE)
        /** A story about an ambulance or a list of numbers: Jandal made words, not a call. */
        val MAKES_RE = Regex("\\b(?:written|wrote|write|writing|drafted|added|created|listed|included|found|updated|changed|shortened|saved|put|explained|used|looked)\\b")
        val NEWS_RE = Regex(
            "$ON_THE_WAY|\\b(?:been|being|sent|called|dispatched|notified|alerted|contacted|requested|informed|told|booked|knows?|connected|through to|on the (?:line|phone)|placed|responding|you|your)\\b",
        )
        /** "The first 111 call was made in 1958", "Emails are sent over SMTP". */
        val FACT_RE = Regex(
            "$GENERAL|\\b(?:first|traditionally|per year|a year)\\b|\\b(?:are|were|call|signal) (?:sent|called|delivered) (?:in|over|by|using|when|out|through|via|to)\\b",
        )
        /** A request for made-up words, or "it was for a story". "I'm at the scene, he hit his head" and "this is not a joke" are none. */
        const val MADE_UP = "(?:story|stories|poem|joke|script|novel|scene|lyrics|song|limerick|haiku|fairy ?tale|screenplay|essay|role ?play)"
        val STORY_RE = Regex(
            "\\b(?:tell|write|make up|give|read|sing|compose|create|draft|continue|finish|let's)\\b(?:(?!\\b(?:is|not|isn't)\\b)[^.!?]){0,40}\\b$MADE_UP\\b|" +
                "\\b(?:it|that|this)(?:'s| is| was)(?: (?:just|only|all|for|from|part of)){0,3} (?:a|my|the) (?:$MADE_UP|book|film|movie|game|play|drill|test|dream)\\b", RegexOption.IGNORE_CASE,
        )
        val OVER_RE = Regex(
            "\\bfalse alarm\\b|\\b(?:just|only) (?:kidding|joking)\\b|(?:^|[.,!;] ?|\\b(?:and|but|ok|okay) )(?:(?:it|that|all)(?:'s| is)? over\\b|(?:he|she|they|it|everyone|everybody|everything|i|we|\\p{L}{2,12})(?:'s|'re|'m| is| are| am)(?: (?:all|totally|completely|perfectly|much|doing|feeling)){0,2} (?:fine|ok|okay|alright|all right|better|safe|good) (?:now|again)\\b(?! ?\\?)|" +
                "(?:the )?(?:ambulance|paramedics?|police|fire brigade|they)(?:'s|'re| is| are| have| has)?(?: (?:now|just|finally))? (?:here|arrived)\\b(?! ?\\?))", RegexOption.IGNORE_CASE,
        )
        /** Somebody called a helper, or a helper is coming. Not "he was hit by a police car". */
        val REPORT_RE = Regex(
            "\\b(?:called|rang|rung|phoned|dialled|got|contacted|told)(?: (?:for|the|an?|through|to|up|already|just)){0,3} (?:the )?$HELPER(?! (?:cars?|vans?|station|dogs?|show|trucks?|m[ae]n)\\b)|" +
                "$HELPER(?:'s|'re| has| have| is| are| was| were)?$FILL (?:called|sent|here|told|$ON_THE_WAY)|\\b(?:help|they)(?:'s|'re| is| are)$FILL $ON_THE_WAY",
        )
        val NOT_A_REPORT_RE = Regex(
            "^[^\\p{L}]*(?:please|can|could|will|would|should|have|has|did|is|are|if|when|call|ring|get|send|say|tell|pretend)\\b|" +
                "\\b(?:not|never|nobody|no one|need|want|should|if|until|unless|before|wish|yet|years?|yesterday)\\b|n't\\b",
        )
        val NOBODY_CAME_RE = Regex("\\b(?:nobody|no one|(?:didn't|did not|hasn't|haven't|can't|couldn't|not|never)(?: \\S{1,12}){0,2} (?:call(?:ed)?|ring|rung|come|came|coming|answer(?:ed|ing)?|get through|got through|arrived?))\\b", RegexOption.IGNORE_CASE)
        /** In a danger any of these brings the line: a helper, a call, somebody coming, a time to wait, or "sorted". */
        val WIDE_RE = Regex(
            "$HELPER|$ON_THE_WAY|\\b(?:help\\w*|assist\\w*|call\\w*|r(?:ing|ang|ung|inging)|phon\\w+|dial\\w*|contact\\w*|alert\\w*|notif\\w*|inform\\w*|report\\w*|request\\w*|told|knows?|sent|send\\w*|dispatch\\w*|deploy\\w*|arrang\\w*|organi[sz]\\w*|" +
                "sort(?:ed|ing)|book\\w*|handl\\w*|done|taken care|respond\\w*|on (?:it|to it|the (?:case|job|line|phone))|com(?:e|es|ing)|arriv\\w*|eta|nearly|almost|(?:won't|won\u2019t) be long|(?:flag|wav)\\w* (?:\\S+ ){0,3}down|pull(?:ing|ed) (?:in|up)|turn(?:ing|ed) (?:in|(?:into|onto|down|up) (?:your|the))|close by|around the corner|outside|soon|shortly|any (?:minute|second|moment)|min(?:ute)?s?|moments?|seconds? away|" +
                "officers?|crews?|teams?|units?|services?|responders?|brigade|doctors?|nurses?|hospital|operator|dispatcher|sirens?|hold on|hang (?:on|in there|tight)|someone|somebody|they(?:'re|'ll|\\u2019re|\\u2019ll| are| will)|through to|connected|location|address|message|text\\w*|sos)\\b", RegexOption.IGNORE_CASE,
        )
        val HELPER_NOW_RE = Regex(
            "$HELPER_IS|\\bhelp(?:'s|\u2019s| has| is| was)$FILL (?:called|sent|arranged|organi[sz]ed|sorted|dispatched|booked|$ON_THE_WAY)|\\bthey(?:'re|\u2019re| are)\\b.{0,20}? min(?:ute)?s? (?:out|away)\\b|" +
                "\\b(?:crew|team|responder|officer)s?(?:'s|\u2019s| has| have| is| are)$FILL (?:alerted|notified|dispatched|tasked)\\b", RegexOption.IGNORE_CASE,
        )
        val GENERAL_RE = Regex(GENERAL, RegexOption.IGNORE_CASE)
        val IF_RE = Regex("\\b(?:if|when|once|until|till|unless|whether|sure|while|before|after)\\b", RegexOption.IGNORE_CASE)
        /** Where the user's words are no clear danger, only what tells of a helper brings the line. */
        val NARROW_RE = Regex(
            "$HELPER_IS|\\bon (?:its|the|their|his|her) way\\b|\\b(?:minutes?|seconds?|streets?) (?:away|out)\\b|\\b(?:they(?:'re|'ll|\u2019re|\u2019ll| are| will| know)|(?:crew|patrol|unit|officer|responder|helicopter|staff|services?)s?(?:'s|\u2019s| is| are| has| have| will)|" +
                "coming|en route|arriving|nearly there|almost there|inbound|on site|right there|(?:is|are|already|'s|'re|\u2019s|\u2019re) on it|sorted|arranged|organi[sz]ed|handled|taken care of|leave it with me|dispatched|notified|alerted|informed|responding|sirens?)\\b", RegexOption.IGNORE_CASE,
        )
        /** What one says to somebody in a danger. */
        val ADVICE_RE = Regex(
            "\\b(?:(?:don't|don\u2019t|do not|never) (?:move|touch|lift|pull|go|leave|get|turn|stand|drive|try to|let (?:him|her|them)|give (?:him|her|them)|remove|run|open)|keep (?:(?:him|her|them|it|your|his|their|the)(?: \\S+)?|very|well|as) (?:still|warm|calm|upright|raised|up|back|away|down|talking|awake|low)|keep (?:still|warm|calm|low|away|back|people|everyone|bystanders|pressure|pressing)|" +
                "stay (?:back|still|down|with|low|put|inside|calm|where|away|on the line|hidden|quiet|out)|(?:get|move) (?:out|down|away|back|everyone|them|him|her|behind)|recovery position|cpr|compressions|breathing|bleeding|epi ?pen|press (?:hard|firmly|down|on)|pressure|lie (?:down|still|flat|on)|sit (?:him|her|them|down|up)|(?:lay|roll|turn|put) (?:him|her|them) |lock (?:the|your)|unlock)\\b", RegexOption.IGNORE_CASE,
        )
        /** A reply that only says yes: "All sorted!", "Yes, just now.", or an emoji. */
        val ONLY_YES_RE = Regex(
            "[^\\p{L}]*(?:(?:all|yes|yep|yeah|ok|okay|sure|thing|minute|moment|second|a|one|few|minutes|ago|done|sorted|set|good|great|right|away|got|you|it|it's|it\\u2019s|that's|is|on|no worries|no problem|absolutely|certainly|of|course|consider|under|control|happening|will|do|i|have|did|been|leave|to|with|me|now|already|just|there|you're|covered|taken|care|roger|copy|sweet|as)[^\\p{L}]*){0,9}",
        )
        val HELPER_WILL_RE = Regex("\\b(?:operator|dispatcher|call taker|crew|team|paramedics|police|officers|firefighters|111|911|999|112|000|they|he|she) (?:will|'ll|can|may|might) (?!(?:\\S+ )?(?:come|arrive|reach|get|send|head)\\b|(?:\\S+ )?be (?:there|here|with|on|coming|arriving|right|at)\\b)|\\bthey'll (?:ask|tell|want|need|help|guide|talk|stay|know|check|take over)\\b")
        val OPENED_RE = Regex("\\bopened\\b|\\bdialler\\b|\\bpress call\\b")
        val OTHERS = listOf(
            "him|his|he" to "mum|mummy|mother|sister|daughter|wife|aunty?|nana?|gran|granny|grandma|kuia", "her|she" to "dad|daddy|father|brother|son|husband|uncle|grandad|grandpa|koro",
        ).map { (pronoun, person) -> Regex("\\b(?:$pronoun)\\b", RegexOption.IGNORE_CASE) to Regex("\\b(?:$person)\\b", RegexOption.IGNORE_CASE) }
        val ASKED_NAME_RE = Regex("(?<=[\\p{L},] )[A-Z]\\p{Ll}+")
        val NAME_RE = Regex("\\s([A-Z]\\p{Ll}+)|\\b[Yy]our ((?!message|text|email|call|behalf|reply|note|sms|phone)\\p{L}+)")
    }
}
