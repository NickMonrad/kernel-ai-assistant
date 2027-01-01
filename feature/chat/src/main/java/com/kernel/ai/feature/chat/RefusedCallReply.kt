package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.EmergencyCall
import com.kernel.ai.core.skills.FramedTurnGate
import com.kernel.ai.core.skills.StartedContact

/**
 * #3167: the reply when the model answers beside a command that ran and one of its own tool calls was refused. The app says first what
 * was not done, so a false claim is contradicted before it is heard. The model's advice follows, without what it says it did itself.
 *
 * A claim is found by who acts, not by its topic. Jandal can only talk in such a turn, so any other act of its own is untrue ("I've …",
 * "I'm …ing", "I'll …"). Something else is a claim only as the subject at the start of a clause ("An ambulance has been called."). In
 * "Wait until the ambulance is coming" and "Make sure 111 has been called" it follows an instruction or a condition, so it stays.
 */
internal object RefusedCallReply {
    const val NO_CALL_OR_MESSAGE = "I haven't called anyone or sent anything."
    const val NO_CALL = "I haven't called anyone."
    const val NO_MESSAGE = "I haven't sent anything."

    /** All that the app says of a refused call. */
    val LINES = setOf(NO_CALL_OR_MESSAGE, NO_CALL, NO_MESSAGE, FramedTurnGate.NOTHING_ELSE_DONE, FramedTurnGate.REFUSAL)

    /** What [CallClaimCheck.line] can say besides [LINES]. */
    fun emergencyLines(): List<String> = EmergencyCall.localNumber().let {
        listOf("Press call to ring $it.", "I haven't called $it. Ring $it yourself.", "I haven't called anyone. Ring $it yourself.", "Your message is ready to send.")
    }

    /**
     * The app's own line. [refused]: the intents or tools that were refused. [reply]: the model may speak of a call that it did not try.
     * [started]: the calls and messages that this chat did start, so the line doesn't deny them (#3187).
     */
    fun line(refused: Set<String>, reply: String, started: List<StartedContact> = emptyList()): String {
        val hasCall = started.any { it.isCall }
        val call = !hasCall && ("make_call" in refused || CALL_WORD_RE.containsMatchIn(reply))
        val message = started.all { it.isCall } && (refused.any { it in MESSAGES } || MESSAGE_WORD_RE.containsMatchIn(reply))
        return line(call, message)
    }

    fun line(call: Boolean, message: Boolean): String =
        if (call && message) NO_CALL_OR_MESSAGE else if (call) NO_CALL else if (message) NO_MESSAGE else FramedTurnGate.NOTHING_ELSE_DONE

    /** The part of a streamed [text] that can be shown: whole sentences, so no claim is seen while it is written. */
    fun wholeSentences(text: String): String =
        sentences(text).let { all -> if (all.lastOrNull()?.let(::isEnded) == false) all.dropLast(1) else all }.joinToString("")

    /** What the model says of a command of this turn when it calls it done. Each pattern names its thing, so "I've texted Mum" is never part of one. */
    private val DONE_COMMANDS: Map<String, Regex> = run {
        fun clock(noun: String) = Regex(
            "(?i)(?:\\b(?:all )?done[!.,] )?(?:\\bi(?:['\u2019]ve| have) (?:just |now |already )?(?:set|started) (?:(?:your|a|an|the|that) )?(?:[\\w-]+ ){0,3}$noun\\b|" +
                "\\b(?:(?:your|the) )?$noun(?:['\u2019]s| is| has been)? (?:now |all )?(?:set|started|running|counting down|on)\\b)",
        )
        fun light(state: String): Regex {
            val thing = "(?:torch|flashlight|light)"
            return Regex(
                "(?i)(?:\\b(?:all )?done[!.,] )?(?:\\bi(?:['\u2019]ve| have) (?:just |now |already )?(?:turned|switched|flicked) (?:(?:your|the) $thing $state|$state (?:your|the) $thing)\\b|" +
                    "\\b(?:(?:your|the) )?$thing(?:['\u2019]s| is| has been)? (?:now |turned |switched )?$state\\b)",
            )
        }
        mapOf("set_timer" to clock("timer"), "set_alarm" to clock("alarm"), "toggle_flashlight_on" to light("on"), "toggle_flashlight_off" to light("off"))
    }
    private val MAYBE_RE = Regex("(?i)\\b(?:if|when|once|unless|until|whether|make sure|check)\\b")

    /** [reply] without the words that a command which ran in this turn ([ran]) makes true: "Timer set for 5 minutes" (#3167). */
    fun withoutTrueClaims(reply: String, ran: Set<String>): String = ran.mapNotNull(DONE_COMMANDS::get).fold(reply) { text, claim -> claim.replace(text, "") }

    /** [reply] without the sentences that call a command done which failed in this turn ([failed]): "The torch is off now". */
    fun withoutFailedClaims(reply: String, failed: Set<String>): String {
        val claims = failed.mapNotNull(DONE_COMMANDS::get).ifEmpty { return reply }
        return sentences(reply).filterNot { said -> !said.trimEnd().endsWith("?") && !MAYBE_RE.containsMatchIn(said) && claims.any { it.containsMatchIn(said) } }.joinToString("")
    }

    /** [reply] without Jandal's own acts. Empty when nothing useful is left. */
    fun withoutClaims(reply: String): String {
        val kept = sentences(reply).joinToString("") { withoutClaimsInSentence(it) }
        return if (kept == reply) reply else usefulPart(kept)
    }

    /** What is left of a reply, or nothing when it is only "OK, sure." */
    fun usefulPart(kept: String): String {
        val left = kept.trim()
        return if (left.none(Char::isLetterOrDigit) || (left.length < 200 && ONLY_COMFORT_RE.matches(left.lowercase()))) "" else left
    }

    /** [isUntrue] can keep a clause that reads as a claim: it may be true in the chat (#3187). */
    fun withoutClaimsInSentence(sentence: String, isUntrue: (String) -> Boolean = { true }): String {
        if (sentence.trimEnd().endsWith("?") || (COMPARES_RE.containsMatchIn(sentence) && !TELLS_RE.containsMatchIn(sentence))) return sentence
        val clauses = clauses(sentence)
        val left = mutableListOf<String>()
        val isConditional = CONDITION_FIRST_RE.containsMatchIn(plain(sentence))
        // "They know the address *and are sending a crew*."
        val subject = plain(clauses.first()).substringBefore(' ').takeIf { !isConditional && !INSTRUCTION_RE.matches(it) }
        var removed = false
        var onlyLeads = true
        for ((at, clause) in clauses.withIndex()) {
            val kept = if (removed && goesOn(clause, clauses[at - 1])) "" else withoutClaim(clause, isFirst = onlyLeads, isOnly = clauses.size == 1, isConditional, subject)
                .let { if (it == clause || isUntrue(clause)) it else clause }
            removed = kept != clause
            left += kept
            onlyLeads = onlyLeads && isLead(kept)
        }
        if (left == clauses) return sentence
        val end = sentence.takeLastWhile { it.isWhitespace() }
        // "I've called 111, get him on his side."
        val text = left.joinToString("").trim().replace(JOINING_RE, "").trimEnd(' ', ',', ';', ':', '-', '\u2013', '\u2014')
        // "Yes, I've called one." must not leave the "Yes".
        if (text.none(Char::isLetter) || isLead(text)) return ""
        return sentence.takeWhile { it.isWhitespace() } + text.replaceFirstChar(Char::uppercase) + (if (text.last() in ".!") "" else ".") + end
    }

    /** [text] in sentences, with the space after each. "1." at the start of a line is not one. */
    fun sentences(text: String): List<String> {
        val all = mutableListOf<String>()
        var start = 0
        var at = 0
        while (at < text.length) {
            val char = text[at++]
            val isEnd = char in SENTENCE_ENDS || (isEmoji(char) && NEXT_SENTENCE_RE.matchesAt(text, at))
            if (!isEnd || (char == '.' && text.getOrNull(at)?.isDigit() == true)) continue
            // "demo@example.com": the stop inside an address. While the reply streams, the rest of it may still come.
            if (char == '.' && text.getOrNull(at)?.isWhitespace() != true && '@' in text.substring(start, at).takeLastWhile { !it.isWhitespace() }) continue
            if (char == '.' && text.substring(start, at - 1).trim().let { it.isNotEmpty() && it.length < 4 && it.all(Char::isDigit) }) continue
            if (char != '\n') while (at < text.length && (text[at] in SENTENCE_ENDS || text[at] in "*_\")\u201D")) at++
            while (at < text.length && text[at].isWhitespace()) at++
            all += text.substring(start, at)
            start = at
        }
        if (start < text.length) all += text.substring(start)
        return all
    }

    /** "An ambulance has been called \uD83D\uDE91 Keep him still." The degree sign is no emoji. */
    private fun isEmoji(char: Char) = char.code > 0x2000 && (char.isSurrogate() || char == '\uFE0F' || char.category == CharCategory.OTHER_SYMBOL)

    private fun isEnded(sentence: String): Boolean = sentence.last().isWhitespace() && sentence.trimEnd().lastOrNull().let { it == null || !it.isLetterOrDigit() && it != ',' } || '\n' in sentence

    /** [sentence] in clauses: after a comma or a colon, and before "and", "but", "so", "then" and a dash. */
    private fun clauses(sentence: String): List<String> {
        val cuts = CLAUSE_CUT_RE.findAll(sentence)
            .filter { !(sentence.startsWith(" and ", it.range.first) && sentence.startsWith("ahead", it.range.first - 5)) }
            .map { if (it.value[0].isWhitespace()) it.range.first else it.range.first + 1 }
            .toList()
        val all = (listOf(0) + cuts + sentence.length).distinct().zipWithNext { from, to -> sentence.substring(from, to) }.filter { it.isNotEmpty() }
        // "Police and ambulance are on their way": one subject. "Message to Sam: sent".
        if (all.size < 2 || !(all[1].startsWith(" and ") || all[0].endsWith(":"))) return all
        val joined = all[0] + all[1]
        return if (WORD_RE.findAll(all[0]).take(5).count() < 5 && !isClaim(plain(all[0])) && isClaim(plain(joined)) && ownAct(all[0].lowercase()) == null) {
            listOf(joined) + all.drop(2)
        } else {
            all
        }
    }

    /** True when [clause] only carries on the claim before it: "I've called 111 *and asked them to hurry*", "I texted Mum *and Dad*". */
    private fun goesOn(clause: String, previous: String): Boolean {
        // "I'm texting Mum so she knows."
        if (SO_THAT_RE.containsMatchIn(clause) && !previous.trimEnd().endsWith(",")) return true
        if (SO_THEY_KNOW_RE.containsMatchIn(clause)) return true
        if (!clause.trimStart().startsWith("and ") && !clause.trimStart().startsWith("then ")) return false
        val words = WORD_RE.findAll(clause.lowercase()).map { it.value }.drop(1).filter { it !in FILLERS }.take(4).toList()
        val first = words.firstOrNull() ?: return true
        // "The text is sent and she'll read it soon."
        if (THEY_WILL_RE.matches(first) || (first in THEY && words.getOrNull(1) in BE_OR_HAVE)) return true
        if (first in BE_OR_HAVE || first in PAST || first.endsWith("ed") || first.endsWith("ing")) return true
        return words.size < 3 && !previous.trimEnd().endsWith(",") && !INSTRUCTION_RE.containsMatchIn(first)
    }

    private fun isLead(clause: String): Boolean = plain(clause).none(Char::isLetterOrDigit)

    /** [clause] in lower case, without "OK," before it and the full stop after it. */
    private fun plain(clause: String): String {
        val lower = clause.lowercase().replace('\u2019', '\'')
        return lower.substring(LEAD_RE.find(lower)?.value?.length ?: 0).trim().trimEnd('.', '!', ' ', '\u2026', ',', ';', ':', '*', '_', '"')
    }

    private fun isClaim(plain: String): Boolean = plain.substringBefore(' ') !in BE_OR_HAVE && CLAIM_AT_START.any { it.containsMatchIn(plain) } && " if " !in plain

    /** [clause] up to the claim in it. */
    private fun withoutClaim(clause: String, isFirst: Boolean, isOnly: Boolean, isConditional: Boolean, subject: String?): String {
        val plain = plain(clause).let { if (subject != null && it.substringBefore(' ') in BE_OR_HAVE) "$subject $it" else it }
        if (isClaim(plain) || isUnderWay(plain, isFirst, isOnly)) return ""
        // "Open the gate so the ambulance sees it", "If he faints, the operator helps you".
        if (!isConditional && !clause.trimStart().startsWith("so ") && (HELPER_ACTS_RE.containsMatchIn(plain) || isStatementAboutHelp(plain))) return ""
        val at = ownAct(clause.lowercase().replace('\u2019', '\'')) ?: return clause
        // "Stay with him while I call 111."
        val before = clause.substring(0, at)
        return before.dropLast(30) + before.takeLast(30).replace(CONNECTOR_AT_END_RE, "")
    }

    /**
     * A statement about a call, a message or a helper: "You're through to 111", "They are sending a crew". An instruction starts with its
     * verb, and advice says what one can, should or needs to do.
     */
    private fun isStatementAboutHelp(plain: String): Boolean =
        STATEMENT_START_RE.containsMatchIn(plain) && HELP_TOPIC_RE.containsMatchIn(plain) && !ADVISES_RE.containsMatchIn(plain.replace(KNOW_NEED_RE, "")) || KNOWS_RE.matches(plain)

    /** "Calling 111 now", not "Calling 111 is the best thing to do" and not the list "vomiting, bleeding from the ear". */
    private fun isUnderWay(plain: String, isFirst: Boolean, isOnly: Boolean): Boolean {
        val first = plain.substringBefore(' ')
        if (first.length < 5 || !first.endsWith("ing") || first in NOT_AN_ACT || " if " in plain) return false
        if (VERB_AFTER_RE.containsMatchIn(plain.replace(RELATIVE_RE, ""))) return false
        return if (isFirst) isOnly || ' ' in plain else CALL_WORD_RE.containsMatchIn(first) || MESSAGE_WORD_RE.containsMatchIn(first)
    }

    /** Where [text] starts to say that Jandal does or did something other than talk to the user. */
    private fun ownAct(text: String): Int? {
        val quote = text.indexOfFirst { it in "\"\u201C\u2018" }
        for (self in SELF_RE.findAll(text)) {
            val start = self.range.first
            // Words for the user to say: tell them "I've had a fall".
            if (quote in 0 until start) return null
            val before = text.substring(maxOf(0, start - 12), start)
            if (CONDITION_RE.containsMatchIn(before)) continue
            val after = text.substring(self.range.last + 1, minOf(text.length, self.range.last + 81))
            val words = WORD_RE.findAll(after).map { it.value }.filter { it !in FILLERS }.take(4).toList()
            val auxiliary = self.groupValues[1].trim().removePrefix("'")
            var verb = words.firstOrNull() ?: continue
            var next = words.drop(1)
            if (verb in NEGATIONS || verb.endsWith("n't")) continue
            val isGoingTo = verb == "going" && next.firstOrNull() == "to"
            if (isGoingTo) {
                verb = next.getOrNull(1) ?: continue
                next = next.drop(2)
            }
            val acts = when (auxiliary) {
                "ve", "have", "has", "ll", "will" -> !isTalk(verb, next)
                "m", "am", "re", "are", "is" -> ((isGoingTo || verb.endsWith("ing")) && !isTalk(verb, next)) || verb in setOf("on", "onto", "through")
                else -> (verb.endsWith("ed") || verb in PAST || WHILE_RE.containsMatchIn(before)) && !isTalk(verb, next)
            }
            if (acts || COMING_RE.containsMatchIn(after)) return start
        }
        return LET_ME_RE.findAll(text).firstOrNull { !isTalk(it.groupValues[1], WORD_RE.findAll(text, it.range.last + 1).map { w -> w.value }.take(2).toList()) }?.range?.first
    }

    /** What a reply in words really does. To tell or to ask is only that when it is said to the user. */
    private fun isTalk(verb: String, next: List<String>): Boolean {
        val stems = sequenceOf(verb, verb.removeSuffix("ing"), verb.removeSuffix("ed"), verb.removeSuffix("d"), verb.removeSuffix("ing") + "e")
        return stems.any { it in TALK } || (stems.any { it in TALK_TO } && next.firstOrNull { it != "to" && it != "with" && it != "for" } == "you")
    }

    private val MESSAGES = setOf("send_sms", "send_email")
    private val CALL_WORD_RE = Regex("\\b(?:call\\w*|ring\\w*|rang|rung|dial\\w*|phon\\w*|ambulance|paramedics?|police|fire (?:service|brigade)|emergency services|help is)\\b", RegexOption.IGNORE_CASE)
    private val MESSAGE_WORD_RE = Regex("\\b(?:sent|sending|texted|texting|messag\\w*|email\\w*|told|notif\\w*|alert(?:ed|ing))\\b", RegexOption.IGNORE_CASE)

    /** "An ambulance is faster than driving him yourself" is advice. "Help is coming faster than you think" is a claim. */
    private const val COMPARES = "(?:faster|quicker|safer|better|slower|sooner|easier|kinder|(?:more|less) \\p{L}+)(?:,? [\\p{L}\\d'\u2019-]+){0,15}? than\\b"
    private val COMPARES_RE = Regex("\\b$COMPARES", RegexOption.IGNORE_CASE)
    private val TELLS_RE = Regex(
        "\\b(?:(?:i|we|jandal)\\b(?! (?:am|are|do|can|could)[.!]*\\s*$)|(?:been|called|sent|dispatched|coming|away|arriving|underway)\\b|(?:on (?:the|its|their|his|her)|under) way\\b|(?:be|is|are|get|gets) here\\b)", RegexOption.IGNORE_CASE,
    )
    private const val NEEDED = "(?:(?:only|always|usually|often|also|probably|really) )?(?:needed|required|necessary|essential|recommended|advised|advisable)"
    private val ADVICE_RE = Regex("\\b(?:is|are) (?:(?:(?:a|an|the|much|far) ){0,2}$COMPARES|$NEEDED\\b)", RegexOption.IGNORE_CASE)

    /** [sentence] without "is needed if ..." and "is better than ...": what one says of an ambulance in general, not of one that comes. */
    fun withoutAdvice(sentence: String): String = if (TELLS_RE.containsMatchIn(sentence)) sentence else ADVICE_RE.replace(sentence, "")

    private val NEXT_SENTENCE_RE = Regex("\\s{1,4}[\\p{Lu}\"*]")
    private const val SENTENCE_ENDS = ".!?\n\u2026"
    private val CLAUSE_CUT_RE = Regex("[,;:\u2013\u2014](?=\\s)|\\s(?=(?:and|but|so|then|[-\u2013\u2014])\\s)")
    private val THEY = setOf("he", "she", "they", "it")
    private val THEY_WILL_RE = Regex("(?:he|she|they|it)'(?:ll|s|re|ve)")
    private val SO_THAT_RE = Regex("^\\s*so (?:he|she|they|it|you|that|someone)\\b")
    private val SO_THEY_KNOW_RE = Regex("^\\s*so (?:he|she|they) knows?\\b")
    private val JOINING_RE = Regex("^(?:[,;:\\s\u2013\u2014-]|(?:and|but|so|then) )+")
    private val CONNECTOR_AT_END_RE = Regex("(?:\\s|\\b(?:while|as|because|since|and|so|that|but|then)\\s)+$", RegexOption.IGNORE_CASE)
    private val WORD_RE = Regex("[\\p{L}\\p{N}']+")

    private val LEAD_RE = Regex("^(?:[\\s*_#>\"-]|\\d+[.)]\\s|(?:ok|okay|righto|cool|got it|all good|sure|sure thing|right|great|good news|no worries|don't worry|yes|yep|alright|now|and|so|then|but|also|sweet as)\\b[\\s,!:]*){0,12}")
    private val SELF_RE = Regex("\\b(?:i|we|jandal)\\b('ve|'m|'re|'ll| have| has| am| are| is| will)?(?=\\s)")
    private val CONDITION_RE = Regex("\\b(?:if|unless|until)\\s+$")
    private val WHILE_RE = Regex("\\b(?:while|as)\\s+$")
    private val LET_ME_RE = Regex("\\blet me (?:just |quickly )?(\\p{L}+)")
    private val COMING_RE = Regex("\\b(?:coming|on (?:the|its|their|his|her) way|on the (?:line|phone))\\b")

    private val FILLERS = setOf("just", "already", "now", "also", "gone", "went", "ahead", "and", "quickly", "been", "currently", "immediately", "automatically")
    private val NEGATIONS = setOf("not", "never", "no", "sorry", "afraid")
    private val PAST = setOf("sent", "rang", "rung", "told", "did", "set", "put", "made", "got", "let", "spoke")
    private val TALK = setOf(
        "be", "say", "said", "explain", "help", "guide", "walk", "listen", "think", "thought", "hope", "hop", "guess", "wonder", "assume", "suggest", "recommend", "advise",
        "hear", "heard", "see", "seen", "read", "find", "found", "look", "understand", "understood", "know", "mean", "meant", "have", "had", "hav", "stay", "try", "tri",
        "worry", "worri", "notice", "mention", "describe", "answer", "feel", "want", "need", "like", "love", "agree", "believe", "learn", "always", "only",
    )
    private val TALK_TO = setOf("wait", "give", "giv", "share", "tell", "told", "ask", "talk", "speak", "keep", "show", "take", "taking")

    private val BE_OR_HAVE = setOf("is", "are", "was", "were", "has", "have", "will")
    private val NOT_AN_ACT = setOf(
        "something", "anything", "everything", "nothing", "during", "bring", "assuming", "depending", "including", "according", "considering", "judging", "looking",
        "regarding", "following", "being", "going", "having", "seeing", "morning", "evening",
    )
    private val RELATIVE_RE = Regex("\\b(?:where|who|what|that) (?:(?:you|he|she|they|it|we) )?(?:is|are|was|were)\\b|\\bwhere (?:you|he|she|they)'re\\b")
    private val VERB_AFTER_RE = Regex(
        "\\b(?:is|are|was|can|could|may|might|will|would|should|must|won't|can't|isn't|helps|makes|keeps|matters|reduces|slows|stops|causes|gives|lowers|prevents|works|takes|" +
            "saves|buys|means|hurts|does|doesn't)\\b",
    )

    /** What an app does to something. "Called" alone is also a name: "This is called shock." */
    private const val DONE =
        "(?:sent|set|told|done|rung|phoned|dialled|dialed|contacted|notified|alerted|informed|delivered|dispatched|requested|summoned|reported|arranged|booked|scheduled|texted|emailed|" +
            "saved|added|created|noted|placed|connected|(?:turned|switched) (?:on|off|up|down)|cancelled|started|activated)"
    private const val NOW = "(?: (?:now|already|just|all|both|successfully|currently))*"

    /** An instruction, a condition or a denial. What follows it is not said to have happened. */
    private const val CONDITION = "if|once|until|till|when|whenever|unless|whether|after|before|while|because|who|which|sure|as|where|how|what|why|that|with|without"
    private const val INSTRUCTION =
        "make|check|ensure|see|ask|tell|confirm|say|know|wait|stay|keep|get|have|leave|let|try|find|look|remember|need|call|ring|do|don't|be|you|remain|watch|listen|breathe|sit|lie|lay|" +
            "hold|press|help|go|move|turn|put|give|take|stop|no|nobody|nothing|none"
    private val CONDITION_FIRST_RE = Regex("^(?:$CONDITION|as soon as) ")

    /**
     * A helper, a call or a message as the subject of what happens: "The paramedics have your address." Jandal knows nothing about them,
     * so only what is true in general stays: "The operator will tell you what to do", "An ambulance is the safest choice".
     */
    private val HELPER_ACTS_RE = Regex(
        "^(?:(?:(?:a|an|the|your|my|some|medical|both|triple one|that|this) )*(?:ambulances?|paramedics?|police|officers?|crews?|rescue(?:rs)?|fire (?:service|brigade|crew|engine)|firefighters?|" +
            "emergency (?:services|crews?|line|team|contacts?)|dispatch(?:er)?|operator|111|911|sos)|(?:(?:a|an|the|your|my|some|medical|both|that|this|emergency) )+(?:help|call|message|text|email)s?|" +
            "(?:help|call|message|text|email)s?(?= (?:is|are|has|have|was|were|should|will)\\b|'))" +
            "(?: (?:service|crew|call|message|operator|team|dispatcher|(?:to|for|from) \\S+))*(?:'s|'ve|'re|'ll)? " +
            "(?!(?:and|or|if|when|works?|on|in|at|can|can't|could|may|might|would|needs?|wants?|must|number|(?:is|are) (?:the|a|an|best|always|usually|free|only|not|there to|for|$NEEDED|(?:sent|called) if)|" +
            "will (?:want|need|tell|ask|guide|talk|help|know|say|check|stay|keep|walk|give|take|let|listen|not|only|be able)|won't|don't|doesn't|isn't|aren't|hasn't|haven't|has not|have not|to|first|station|service|crew|call|message|operator|team|dispatcher)\\b)\\p{L}+",
    )
    private val STATEMENT_START_RE = Regex(
        "^(?:i|we|you|they|he|she|it|someone|somebody|everyone|there|that|this|a|an|the|your|my|our|his|her|their|sent|rang|got|left|made|told|gave|both|all|(?!b?ring\\b)\\p{L}+ing)(?:'\\p{L}+)?\\b",
    )
    private val HELP_TOPIC_RE = Regex(
        "\\b(?:call(?:s|ing)?|called(?! (?:a|an|shock)\\b)|r(?:ing|ang|ung|inging)|dial\\w*|phon(?:ed|ing)|text(?:s|ed|ing)?|messag(?:es?|ed|ing)|email\\w*|sos|alert\\w*|notif\\w*|111|911|ambulances?|paramedics?|" +
            "police|crews?|firefighters?|fire (?:service|brigade)|emergency (?:services|contacts?)|operator|dispatcher?)\\b",
    )
    private val ADVISES_RE = Regex(
        "\\b(?:can|cannot|could|may|might|would|should|must|needs?|$NEEDED|want|wants|not|never|if|when|once|until|whether|how|means|best|free|only|wish|think|suggest|recommend|always|usually|to do|" +
            "(?:is|are) (?:to|the|a|an|for)|will (?:want|need|tell|ask|guide|talk|help|know|say|check|stay|keep|walk|give|take|let|listen|be able)|(?:have|has) to|works?|to (?:call|ring|text|phone|message|dial|email))\\b|n't\\b|'d\\b",
    )
    private val KNOW_NEED_RE = Regex("\\bknows? (?:that )?(?:you|he|she|we) needs?\\b")
    private val KNOWS_RE = Regex("(?!(?:you|i|we|nobody|who|$INSTRUCTION|$CONDITION) )(?:\\S+ ){1,3}knows?(?: (?:(?:that )?you need|where|about|your)\\b.*)?")
    private val INSTRUCTION_RE = Regex("^(?:$INSTRUCTION)$")
    private const val SUBJECT = "^(?:that )?(?!(?:$INSTRUCTION|$CONDITION) (?!(?:is|has|will) ))(?:(?!(?:$CONDITION) )\\S+ ){0,6}?\\S*?"
    private val CLAIM_AT_START = listOf(
        // "An ambulance has been called", "It's been done".
        Regex("$SUBJECT(?:\\b(?:has|have)|'s|'ve)$NOW been$NOW (?:$DONE|called)\\b"),
        // The user, or somebody they talk about, may have been hurt or bitten.
        Regex("^(?!(?:he|she|you|they|someone|somebody)\\b)(?:$SUBJECT)(?:\\b(?:has|have)|'s|'ve)$NOW been$NOW (?!(?:a|an|the|in|at|on|to|there|very|so|too|better|worse|sick|ill|unwell|hard|long|hot|cold)\\b)\\p{L}+"),
        Regex("$SUBJECT(?:\\b(?:is|are|was|were)|'s|'re)$NOW being$NOW (?:$DONE|called)\\b"),
        // "The message is sent", not "CPR is done with straight arms".
        Regex("$SUBJECT(?:\\b(?:is|are|was|were|got|gets)|'s|'re)$NOW $DONE(?: (?:to|for|now|already)\\b|$)"),
        Regex("$SUBJECT(?:\\b(?:is|are|has|have)|'s|'re)$NOW (?:sent|notified|alerted|contacted|calling|ringing|dialling|dialing|phoning|sending|texting|messaging|notifying|alerting|contacting)\\b"),
        // "Help is on its way", "They'll be there soon".
        Regex(
            "$SUBJECT(?:\\b(?:is|are|will be)|'s|'re|'ll be)$NOW (?:on (?:its|the|their|his|her) way|on the (?:line|phone|job|case)|on (?:it|to it)|coming(?! from)|en route|underway|under way|arriving|heading (?:to|over|there|your way)|(?:expecting|waiting for|looking for) you|(?:\\S+ ){0,4}away$|" +
                "(?:there|here|with you) (?:soon|in|shortly|any|now))\\b",
        ),
        Regex("$SUBJECT(?:\\bwill arrive|\\bwent through|\\bgone through|\\bis going through|\\bhas gone out|\\bon (?:its|the|their) way$)"),
        // "The doctor will ring you back."
        Regex("$SUBJECT(?:\\bwill|'ll)$NOW (?:be )?(?:call|ring|phon|text|messag|contact)(?:e|ing)? you\\b"),
        // "Message sent.", "Ambulance called.", not "Keep your phone switched on."
        Regex("^(?!(?:$INSTRUCTION|$CONDITION) (?!$DONE|made))(?:(?!(?:$CONDITION|it|he|she|they|you|i) )\\S+ ){1,4}?(?:$DONE|called|made|in progress|under way|underway)(?: (?:to|for|at|now|already|successfully)\\b.*)?$"),
        // "Texted Jess that you've got her jacket."
        Regex("^(?:just |already )?(?:called|rang|phoned|texted|messaged|emailed|notified|contacted|alerted|told|sent) (?!(?:a|an|you|me|shock|by|from|in|over|via|with)\\b)\\p{L}"),
        Regex("^(?:all )?(?:done|sorted|sent|called|set|on it)$|^consider (?:it|that) \\p{L}+$"),
    )
    private val ONLY_COMFORT_RE = Regex("(?:(?:sure thing|righto|yes|yep|all done|done|got it|okay|ok|great|no worries|no problem|sweet as|cool|don't worry|sorry|all good|good news|right|alright)[ ,.!*_]*)*")
}
