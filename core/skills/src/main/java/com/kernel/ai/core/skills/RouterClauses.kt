package com.kernel.ai.core.skills

/**
 * ADR 0023 step 2 (#2638, PR a): splits a lead-stripped input into clauses. Pure regex, Android ICU-safe, no lookbehind.
 *
 * The rules, in order:
 * - a paste over [PASTE_CHARS] and a conditional head ("if / when / once / as soon as") are never split;
 * - an owning frame (text … that, note, write, remember that, don't forget that) takes the rest of the input;
 * - a payload frame (remind, remember to, don't forget to) ends only at a strong separator (a sentence stop, ";" or a
 *   comma-led connector) followed by a head; a bare " and" or " then" never ends a payload;
 * - a media title ("play …") ends only at a strong separator;
 * - "add / put X to <list>" is closed at the list name, so "add milk, bread, and play dough to the shopping list" is one;
 * - a sentence stop after an abbreviation ("St.", "a.m.", "Dr.") never splits;
 * - a connector ("and", "then", ", and", ", also") splits only when a command or frame head follows.
 */
internal object RouterClauses {

    /** A paste longer than this is never split (ADR step 2: paste is checked on the whole input). */
    const val PASTE_CHARS = 200


    private const val LEAD =
        "(?:(?:and|but|please|just|now|also|so|then|can\\s+you|could\\s+you|would\\s+you|can\\s+i|i\\s+need\\s+to|i\\s+have\\s+to" +
            "|i\\s+want\\s+to|i'd\\s+like\\s+to)\\s+)*"

    /** #3024: a trip stands as a part ("take me home and play some music"). "Drive carefully" and "get me a coffee" do not. */
    const val TRIP_HEAD = "(?:drive(?:\\s+(?:me|us))?|(?:take|get)\\s+me|(?:get\\s+me\\s+)?directions)\\s+(?:(?:back|straight|down|over|up|out|round|around|along|across)\\s+)?(?:to(?!\\s+(?:it|them|that)\\b)|home)"

    /**
     * The words before "and take me home" already hold a purpose or a text, so the trip may belong to it: "to come", "called pack",
     * "for packing", an email, a note. Then the message stays whole, as without this rule. "To my list" and "to 20" are no purpose.
     */
    private val HOLDS_TEXT_RE = Regex(
        "^$LEAD(?:remember|don['’]?t\\s+forget|do\\s+not\\s+forget|make|create|e-?mail|note|write)\\b|" +
            "\\bto\\s+(?!(?:the|an?|my|our|your|his|her|their|this|that)\\b)\\p{L}|" +
            "\\b(?:called|named|labell?ed|titled|saying|says|about)\\b|\\bfor\\s+(?!(?:morn|even)ing\\b)\\p{L}+ing\\b|" +
            "\\b(?:an?|the|my)\\s+(?:new\\s+)?(?:note|e-?mail|message|text)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** "Add pick up Mum" has not said where yet, so what follows can still be part of it: "and drive to the airport to my calendar". */
    private val ADDS_RE = Regex("^$LEAD(?:add|put)\\b(?!.*\\b(?:list|calendar|diary|schedule|event|appointment|meeting)\\b)", RegexOption.IGNORE_CASE)

    /** An alarm or a timer with words after its time: "set an alarm for 6am get up". */
    private val ALARM_RE = Regex("\\b(?:alarm|timer)\\b", RegexOption.IGNORE_CASE)
    private val ENDS_WITH_TIME_RE = Regex(
        "(?:\\d|[ap]\\.?m\\.?|\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|half|hours?|min(?:ute)?s?|sec(?:ond)?s?|o['’]?clock|" +
            "noon|midday|midnight|today|tonight|tomorrow|morning|arvo|afternoon|evening|night|\\w+days?|alarms?|timers?))$",
        RegexOption.IGNORE_CASE,
    )

    private fun mayHoldTrip(before: String): Boolean = HOLDS_TEXT_RE.containsMatchIn(before) || ADDS_RE.containsMatchIn(before) ||
        (ALARM_RE.containsMatchIn(before) && !ENDS_WITH_TIME_RE.containsMatchIn(before))
    private val TRIP_HEAD_RE = Regex("^$LEAD$TRIP_HEAD\\b", RegexOption.IGNORE_CASE)

    /** A command head or a frame head, after any leads. */
    private val HEAD_RE = Regex(
        "^$LEAD(?:${RouterFrames.COMMAND_HEAD}|close|dim|remind|remember|forget|don't|dont|do\\s+not|never|if|note|write|save|message|text|$TRIP_HEAD|${TimerWording.REQUEST_HEAD}|${AlarmChange.REQUEST_HEAD})\\b",
        RegexOption.IGNORE_CASE,
    )

    /** True when [clause] opens with a command or a frame head (after any leads): the clause can stand as a request. */
    fun hasHead(clause: String): Boolean = HEAD_RE.containsMatchIn(clause.trim())

    /** "dinner and text Sam" holds a second request after a joiner, a comma or the end of a sentence. "Dinner and drinks" doesn't (#3329). */
    fun holdsRequest(words: String): Boolean =
        (SEPARATOR_RE.findAll(words) + COMMA_RE.findAll(words)).any { HEAD_RE.containsMatchIn(words.substring(it.range.last + 1)) }

    /**
     * A negation at the START of a clause: "don't", "do not", "dont" or "never", after optional interjections ("stop,",
     * "no,", "wait,", "and", "but", "please"). A negation later in a clause is not one ("turn on do not disturb",
     * "remind me to never leave the oven on", "add never again to my list", "play never gonna give you up" keep their
     * commands). "don't forget", "never mind" and "do not disturb" are not negations of a command. A negated clause never
     * runs: the router drops it (coordinator decisions, 18 Dec 2026, PR #2730).
     */
    private val NEGATION_RE = Regex(
        "^(?:(?:stop|no|wait|and|but|please|just|now|so|then|also|ok|okay|yes|hey|right)\\s*,?\\s+)*" +
            "(?:don['\u2019]t|do\\s+not|dont|never)\\s+(?!forget\\b|let\\s+me\\s+forget\\b|mind\\b|disturb\\b)",
        RegexOption.IGNORE_CASE,
    )

    fun hasNegation(clause: String): Boolean = NEGATION_RE.containsMatchIn(clause.trim())

    /** The text after the negation of [clause] ("don't cancel the alarm" → "cancel the alarm"), or null when there is none. */
    fun negatedRest(clause: String): String? {
        val match = NEGATION_RE.find(clause.trim()) ?: return null
        return clause.trim().substring(match.range.last + 1).trim().trimEnd('.', '!', '?').trim().takeIf { it.isNotEmpty() }
    }

    /**
     * The number of command or frame heads in [text], counting each head after a comma, semicolon or bare connector
     * ("turn on the torch, set a timer, stop the music and open the camera" has four). A bare comma is not a separator
     * for [split]; this count only decides whether a joined request is too large to route (coordinator decision,
     * 18 Dec 2026, PR #2730).
     */
    fun headCount(text: String): Int =
        HEAD_SPLIT_RE.split(text.trim()).count { it.isNotBlank() && hasHead(it) }

    private val HEAD_SPLIT_RE = Regex("[,;]\\s*|\\s+(?:and|then|also)\\s+", RegexOption.IGNORE_CASE)

    /** An explicit save head (#2951): "remember" or "save", after optional "please" or "can / could you". */
    private val EXPLICIT_SAVE_HEAD_RE = Regex(
        "^(?:(?:can|could|would)\\s+you\\s+|please\\s+)?(?:remember|save)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** A command verb anywhere in the clause: the router's command heads, plus "put" (#2951, "put it in my calendar"). */
    private val COMMAND_CUE_RE = Regex("\\b(?:put|${RouterFrames.COMMAND_HEAD})\\b", RegexOption.IGNORE_CASE)

    /** A question: a question mark, or a question or auxiliary word first ("who can't get in", "is it locked"). */
    private val QUESTION_CUE_RE = Regex(
        "\\?|^(?:who|whom|whose|what|which|when|where|why|how|is|are|was|were|do|does|did|can|could|would|will|should|shall" +
            "|have|has|had|may|might|must)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** A request to someone: "you to …", "you also …", or "can you …" first. */
    private val REQUEST_CUE_RE = Regex(
        "\\byou\\s+(?:to|also|just)\\b|^(?:please\\s+)?(?:can|could|would|will)\\s+you\\b",
        RegexOption.IGNORE_CASE,
    )

    /**
     * True when [clause] opens with an explicit save head ("remember …", "save …") (#2951). "remember when / how / what / if …"
     * is a recall or a question about remembering, not a save: it is not one.
     */
    fun isExplicitSave(clause: String): Boolean {
        val text = clause.trim()
        return EXPLICIT_SAVE_HEAD_RE.containsMatchIn(text) && !RECALL_RE.containsMatchIn(text)
    }

    /** "remember when we went to Taupo", "remember what I said": recall, not a save (#2951). */
    private val RECALL_RE = Regex(
        "^(?:(?:can|could|would)\\s+you\\s+|please\\s+)?remember\\s+(?:when|how|what|where|who|whom|whose|if|whether|why)\\b",
        RegexOption.IGNORE_CASE,
    )

    /**
     * #2951: a clause that is clearly a statement, in the narrow form. All of these hold:
     * - it opens with a subject (a pronoun or determiner, a name followed by be or have, or a contraction such as "that's"),
     *   after an optional lead "sorry / no / well" and its comma;
     * - its main verb is a form of be or have (after up to four words), or a clear -ed past or a listed irregular past directly
     *   after the subject;
     * - it has no command head, no command verb used as a verb, no question, request, want or need cue, no modal, no "you",
     *   no "please", no connector, and no comma except after the lead.
     * Anything else keeps the dev route: a missed statement is acceptable, a swallowed request is not.
     */
    fun isStatement(clause: String): Boolean = isStatement(clause, STATEMENT_RE)

    /**
     * [isStatement], and also one whose verb is in the present: "it opens the blue shed", "her husband drives a ute", "Aroha's locker is
     * 12" (#2951). Only for words beside a remember request, where the user asked for a save. Everywhere else it could make a save.
     */
    fun isStatementBesideSave(clause: String): Boolean = isStatement(clause) || isStatement(clause, PRESENT_STATEMENT_RE)

    private fun isStatement(clause: String, shape: Regex): Boolean {
        val text = clause.trim()
        if (!shape.containsMatchIn(text)) return false
        val allowedCommas = if (LEAD_COMMA_RE.containsMatchIn(text)) 1 else 0
        if (text.count { it == ',' } > allowedCommas) return false
        return !hasHead(text) && !commandVerbUsed(text) && !QUESTION_CUE_RE.containsMatchIn(text) &&
            !REQUEST_CUE_RE.containsMatchIn(text) && !WANT_CUE_RE.containsMatchIn(text) &&
            !CONNECTOR_CUE_RE.containsMatchIn(text) && !NARROW_VETO_RE.containsMatchIn(text)
    }

    /**
     * #2918: words that say what a thing is for: "that is set to cancel the alarm", "it's used to turn off the lights". They hold a
     * command, but nobody asks for it. "It's time to …" and "it's ok to …" are not this shape. Only read beside a remember request.
     * A request joined to it ("it's supposed to start at 9 and set an alarm for 8am") is asked for, so that sentence is none either.
     */
    fun isPurposeStatement(clause: String): Boolean = PURPOSE_RE.containsMatchIn(clause.trim()) &&
        clause.split(JOINED_PART_RE).drop(1).none { hasHead(it) || QUESTION_CUE_RE.containsMatchIn(it.trim()) }

    private val JOINED_PART_RE = Regex("\\b(?:and|then)\\b", RegexOption.IGNORE_CASE)

    private val PURPOSE_RE = Regex(
        "^(?:that|it|this)(?:\\s+is|['\u2019]s)\\s+(?:set|there|meant|used|supposed)\\s+to\\s+(?:${RouterFrames.COMMAND_HEAD})\\b[^,;?]*$",
        RegexOption.IGNORE_CASE,
    )

    /** A lead "sorry / no / well" with its comma, the only comma a statement may have. */
    private val LEAD_COMMA_RE = Regex("^(?:sorry|no|well)\\s*,", RegexOption.IGNORE_CASE)

    /** Subject, then (up to four words) a main verb: be or have, a clear -ed past, or a listed irregular past. */
    private val STATEMENT_RE = Regex(
        "^(?:(?:sorry|no|well)\\s*,\\s*)?" +
            "(?:(?:(?:i|we|he|she|it|they|that|this|there|these|those|the|a|an|my|our|his|her|their|its)\\s+" +
            "(?:(?:[a-z'\u2019-]+\\s+){0,4}?(?:is|are|was|were|am|has|have|had)" +
            "|(?:[a-z]{2,}ed|bought|went|saw|made|got|took|gave|came|sent|left|lost|found|kept|broke|paid|told|said|knew|thought|felt|ran|wrote))\\b)" +
            "|[a-z][a-z'\u2019-]*\\s+(?:is|are|was|were|has|have|had)\\b" +
            "|(?:i|we|it|that|he|she|they)['\u2019](?:m|re|ve|s)\\b)",
        RegexOption.IGNORE_CASE,
    )

    /** First words that start no name: "let's see if …", "what's …". */
    private const val NO_NAME = "(?:let|lets|what|who|where|when|how|why|which|if|please|any|some|no)(?:['\u2019]?s)?\\b"

    /** Listed, because "the kitchen lights off" ends in -s too and is a command. */
    private const val THIRD_PERSON_VERB =
        "(?:lives|works|likes|loves|hates|prefers|goes|drives|plays|opens|closes|starts|finishes|eats|drinks|takes|speaks|uses|wears|keeps" +
            "|sits|stays|costs|comes|runs|belongs|studies|teaches)"

    private val PRESENT_STATEMENT_RE = Regex(
        "^(?:(?:he|she|it)\\s+(?:(?:also|always|usually|often|only|still|never|just)\\s+)?[a-z]{2,}s\\b" +
            "|(?!$NO_NAME)(?:(?:my|our|his|her|their)\\s+(?:[\\p{L}'\u2019-]+\\s+)?)?\\p{L}[\\p{L}'\u2019-]*\\s+$THIRD_PERSON_VERB\\b" +
            "|(?!$NO_NAME)\\p{L}[\\p{L}-]*['\u2019]s\\s+(?:[\\p{L}'\u2019-]+\\s+){1,3}?(?:is|are|was|were|has|had)\\b)",
        RegexOption.IGNORE_CASE,
    )

    /**
     * #3298: a clause that only tells what is so, beside an alarm, a timer or a reminder: "we're moving house tomorrow", "my shift starts at 7",
     * "I need to be up early", and the note "big day tomorrow". Wider than [isStatement], whose words are saved. Still a shape: a subject with
     * its verb, or a few words that end in a day. A question, a wish for a thing ("I need eggs"), a condition, what somebody said, and words
     * about an alarm are none.
     */
    fun isPlainStatement(clause: String): Boolean {
        val text = clause.trim().trimEnd('.', '!', ',', ' ').replace(SPACES_RE, " ")
        val own = RouterFrames.withoutAdjunct(text)
        val shaped = listOf(text, own).firstOrNull { PLAIN_STATEMENT_RE.containsMatchIn(it) } ?: text.takeIf { DAY_NOTE_RE.matches(it) } ?: return false
        if (PLAIN_VETO_RE.containsMatchIn(text) || QUESTION_CUE_RE.containsMatchIn(shaped) || hasHead(text) || hasHead(own) || hasNegation(text) ||
            holdsRequest(text) || asksForAnswer(text)
        ) return false
        return DAY_NOTE_RE.matches(text) || !commandVerbUsed(OWN_VERB_RE.replace(text, " ").replace(EVENT_NOUN_RE, " "))
    }

    private val SPACES_RE = Regex("\\s+")

    private const val STATED_VERB = "(?:is|are|was|were|has|have|had|will|needs?|leaves?|arrives?|flies|fly|ends?|begins?|departs?|gets?|smells?|looks?|boils?|cooks?|start|finish|$THIRD_PERSON_VERB)"

    private val PLAIN_STATEMENT_RE = Regex(
        "^(?:(?:i|we|he|she|they|it|everyone|everybody) [\\p{L}'\u2019]{2,}" +
            "|(?:i|we|he|she|they|it|there|that|this)['\u2019](?:m|re|ve|s|ll)\\b" +
            "|(?:there|this|that|these|those) (?:is|are|was|were|has|have|will)\\b" +
            "|(?:the|an?|my|our|his|her|their) (?:[\\p{L}'\u2019-]+ ){1,4}?$STATED_VERB\\b" +
            "|(?!$NO_NAME)[\\p{L}'\u2019-]+ (?:and [\\p{L}'\u2019-]+ )?$STATED_VERB\\b" +
            // "I want to be up early" after its lead is taken off.
            "|(?:be|get) (?:up|ready|going|home|there)\\b|go (?:to|for)\\b|sleep in\\b" +
            "|(?!$NO_NAME)(?:(?:the|my|our|his|her|their) )?(?:[\\p{L}-]+ ){0,2}?[\\p{L}-]+['\u2019]s \\p{L})",
        RegexOption.IGNORE_CASE,
    )

    /** "Big day tomorrow", "exam on Friday", "no school tomorrow". Not "same time tomorrow" or "every Friday". */
    private val DAY_NOTE_RE = Regex(
        "^(?!(?:not|only|just|every|each|until|till|from|for|starting|maybe|perhaps|same|on|at|by|in|to|or|and|but|if|unless|except|also|again|next|this|the|what|how|who|when|where|why|which|any|see|ok|okay|yes) )" +
            "(?:[\\p{L}'\u2019-]+ ){1,4}(?:tomorrow(?: morning| afternoon| evening| night| arvo)?|today|tonight|(?:on |this )?(?:mon|tues|wednes|thurs|fri|satur|sun)day(?: morning| afternoon| evening| night| arvo)?)$",
        RegexOption.IGNORE_CASE,
    )

    private val PLAIN_VETO_RE = Regex(
        "[?:\"\u201C\u201D\n]|\\b(?:you|please|if|unless|until|till|when|whenever|whether|would|should|could|wish|suppose|supposing|pretend|imagine|maybe|perhaps|in case|or|but|wonder\\w*|who|whose|what|which|how|where|why" +
            "|said|says|saying|say|told|tells|asked|asks|wrote|writes|texted|emailed|messaged|replied|reads|announced" +
            "|alarms?|timers?|reminders?|remind(?:ed|s)?|woken?|snooz\\w*)\\b" +
            "|\\b(?:i|we)['\u2019]d\\b|^(?:i|we) (?:(?:really|just|also|don['\u2019]?t|do not) )*(?:need|want|require)\\b(?! to\\b)",
        RegexOption.IGNORE_CASE,
    )

    /** "We start at 8", "I'm going to call Mum": the speaker's own doing, not a command. */
    private val OWN_VERB_RE = Regex("^(?:i|we|they|he|she) [\\p{L}'\u2019]+|\\b(?:going|off|about) to \\p{L}+", RegexOption.IGNORE_CASE)

    /** "An early start", "the school show". */
    private val EVENT_NOUN_RE = Regex(
        "\\b(?:an?|the|my|our|his|her|their) (?:[\\p{L}-]+ ){0,2}?(?:start|show|play|call|check|book|end|open)\\b(?! (?:an?|the|my|me|up)\\b)", RegexOption.IGNORE_CASE,
    )

    /** Modals, need and want verbs, "you", "please" and the other narrow vetoes: none may appear in a statement. */
    private val NARROW_VETO_RE = Regex(
        "\\b(?:you|please|should|could|would|must|can|will|shall|may|might|need|needs|needed|want|wants|wanted|hope|hoping|" +
            "wish|wishes|wonder|wonders|wondering|looking|after|gonna|try|tries|has\\s+to|have\\s+to)\\b|can['\u2019]t" +
            "|\\b(?:is|are|was|were|am)\\s+to\\b",
        RegexOption.IGNORE_CASE,
    )

    /**
     * A command verb used as a verb. "The lock is stiff" and "the book is on the shelf" use one as a noun, after a determiner, so
     * they do not count. Any other command verb in the clause does.
     */
    private fun commandVerbUsed(text: String): Boolean = COMMAND_CUE_RE.findAll(text).any { match ->
        !DETERMINER_BEFORE_RE.containsMatchIn(text.substring(0, match.range.first))
    }

    private val DETERMINER_BEFORE_RE = Regex("(?:^|\\s)(?:the|a|an|my|our|your|his|her|their|its|this|that)\\s+$", RegexOption.IGNORE_CASE)

    /** "I need …", "I want …", "I'd like …", "I'd love …", "we need …" (a request about what the speaker wants). */
    private val WANT_CUE_RE = Regex(
        "^(?:i|we)\\s+(?:need|want|would\\s+like|have\\s+to|need\\s+to)\\b|\\bi['\u2019]d\\s+(?:like|love|want|need)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** A connector inside the clause ("and", "but", "then", "so", "or"): a clause with one may hold a request, so it is not a statement. */
    private val CONNECTOR_CUE_RE = Regex("\\s(?:and|but|then|so|or)\\s", RegexOption.IGNORE_CASE)

    private val CONDITIONAL_START_RE = Regex("^(?:please\\s+)?(?:if|when|once|as\\s+soon\\s+as)\\b", RegexOption.IGNORE_CASE)

    /** Owning frames: nothing after their head is split. */
    private val OWNING_RE = Regex(
        "^$LEAD(?:(?:text|message|email|send)\\b[^,.;?!]*?\\b(?:that|saying)\\b" +
            "|(?:make\\s+a|create\\s+a|add\\s+a)\\s+note\\s+(?:that|saying|to)\\b" +
            "|(?:text|message)\\s+(?!me\\b|us\\b)\\S" +
            "|tell\\s+(?!me\\b|us\\b)\\S" +
            "|(?:note|write|save)\\b|(?:remember|don't\\s+forget|do\\s+not\\s+forget)\\s+that\\b)",
        RegexOption.IGNORE_CASE,
    )

    /** Payload frames: a bare connector never ends them. */
    private val PAYLOAD_RE = Regex(
        "^$LEAD(?:remind\\s+(?:me|us)\\b|reminder\\b|(?:set|add|make|create)\\s+(?:me\\s+)?(?:an?\\s+)?reminder\\b" +
            "|(?:don't|do\\s+not)\\s+let\\s+me\\s+forget\\b|make\\s+sure\\s+(?:i|we|you)\\b)",
        RegexOption.IGNORE_CASE,
    )

    /** "remember to X" / "don't forget to X": a bare "and" also ends the payload (owner ruling D1, 16 Dec 2026). */
    private val REMEMBER_RE = Regex(
        "^$LEAD(?:remember|(?:don't|do\\s+not)\\s+forget)\\s+to\\b",
        RegexOption.IGNORE_CASE,
    )

    private val PLAY_RE = Regex("^$LEAD(?:play)\\b", RegexOption.IGNORE_CASE)

    /** "add X to my shopping list": the closed shape ends at the list name. */
    private val ADD_LIST_SPAN_RE = Regex(
        "^$LEAD(?:add|put)\\b.*?\\s(?:to|on)\\s+(?:(?:my|the|our)\\s+)?[a-z'\\s]+?\\s+list\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Separators: sentence stops, ";", comma-led connectors (", and", ", also", ", then"), and bare connectors. */
    private val SEPARATOR_RE = Regex(
        "[.?!]\\s+|;\\s+|,\\s*(?:and|also|then)\\s+|\\s+(?:and\\s+then|then|and)\\s+",
        RegexOption.IGNORE_CASE,
    )


    /**
     * A whole frame head with its punctuation: "remember;", "remember...", "don't forget:". Anchored on the whole fragment,
     * so "make a note." and "take a note, then" never match (#2622 review).
     */
    private val FRAME_VERB_HEAD_RE = Regex(
        "^\\s*(?:please\\s+)?(?:(?:don['\u2019]t|do\\s+not)\\s+forget|remember|note|keep\\s+in\\s+mind)\\s*(?:[,:;\\u2026]|\\.{3})?$",
        RegexOption.IGNORE_CASE,
    )

    private val ABBREVIATIONS = setOf("st", "mt", "dr", "no", "rd", "ave", "mr", "mrs", "ms", "vs", "a.m", "p.m", "e.g", "i.e", "etc")


    private enum class Mode { FREE, PAYLOAD, REMEMBER, PLAY, OWNING }

    /**
     * The clauses of [text], in order. A single clause (or an input the rules leave whole) is a one-element list.
     * Separators are removed; each clause is trimmed.
     */
    fun split(text: String): List<String> {
        val s = text.trim()
        if (s.isEmpty()) return emptyList()
        if (s.length > PASTE_CHARS || CONDITIONAL_START_RE.containsMatchIn(s)) return listOf(s)
        val protectedEnd = ADD_LIST_SPAN_RE.find(s)?.range?.last?.plus(1) ?: 0
        val cuts = mutableListOf<IntRange>()
        var clauseStart = 0
        var mode = modeAt(s, 0)
        for (m in SEPARATOR_RE.findAll(s)) {
            if (mode == Mode.OWNING) break
            if (m.range.first < protectedEnd) continue
            // A frame verb with its own punctuation ("remember; cancel", "remember... cancel", "don't forget, ...") is one
            // head, not a clause before the separator (#2622 review). The separator stays inside that clause.
            // The fragment must be the whole frame head plus its punctuation ("remember;", "remember...").
            val sep = m.value.first()
            if (sep != ',' && FRAME_VERB_HEAD_RE.matches(s.substring(clauseStart, m.range.first) + sep)) continue
            val sentenceStop = m.value.first() in ".?!"
            val strong = sentenceStop || m.value.first() == ';' || m.value.first() == ','
            if (mode == Mode.PAYLOAD && !strong) continue
            if (mode == Mode.REMEMBER && !strong && m.value.trim().lowercase() != "and") continue
            if (mode == Mode.PLAY && !strong) continue
            if (sentenceStop && isAbbreviation(s, m.range.first)) continue
            val rest = s.substring(m.range.last + 1)
            // A sentence stop splits without a head; every other separator needs a head after it. A bare connector
            // also needs a command before it: "what do I need from Pack and Save" is one question, not two clauses.
            if (!sentenceStop && !HEAD_RE.containsMatchIn(rest)) continue
            // "Remember to lock the door and drive home" is one thing to remember, and so are a note and what an alarm is for.
            if (!strong && TRIP_HEAD_RE.containsMatchIn(rest) && mayHoldTrip(s.substring(clauseStart, m.range.first).trim())) continue
            if (!strong && !commandBefore(s.substring(clauseStart, m.range.first).trim())) continue
            if (rest.isBlank()) continue
            cuts += m.range
            clauseStart = m.range.last + 1
            mode = modeAt(s, clauseStart)
        }
        return segments(s, cuts)
    }

    private val COMMA_RE = Regex(",\\s*")
    private val POLITE_PART_RE = Regex("^(?:please|pls|thanks|thank\\s+you|cheers|ta|(?:don['\u2019]?t|do\\s+not)\\s+forget|remember)[.!?]*$", RegexOption.IGNORE_CASE)

    /** "Call it pasta", "start now", "stop": about the request before it, not a request of its own. */
    private val ABOUT_THE_LAST_RE = Regex("^$LEAD[\\p{L}'\u2019]+(?:\\s+(?:it|that|this|them|one|now|again)\\b.*)?[.!?]*$", RegexOption.IGNORE_CASE)

    private val QUESTION_RE = Regex("^$LEAD(?:what|what['\u2019]?s|how|when|when['\u2019]?s|where|where['\u2019]?s|who|who['\u2019]?s|which|is|will)\\s", RegexOption.IGNORE_CASE)
    private val MESSAGE_RE = Regex("^$LEAD(?:text|message|email|call|ring|phone)\\s", RegexOption.IGNORE_CASE)

    private fun isQuestion(part: String): Boolean = QUESTION_RE.containsMatchIn(part)

    /** A question or a message: when it does not run beside another request, the reply names it. "Is that OK" is about the other request. */
    fun isAskOrMessage(part: String): Boolean = (isQuestion(part) || MESSAGE_RE.containsMatchIn(part)) && !ABOUT_THE_LAST_RE.matches(part)

    /**
     * #3368: the requests of "set a timer for 5 minutes, turn on the torch", joined by nothing but commas, or null. [split] does not cut at a
     * bare comma, since most commas stand inside one request. Here every part must open as a request of its own, and none before the last may
     * be one that takes the words after it (a text, a note, a reminder, a song). The caller checks that each part runs.
     */
    fun commaRequests(text: String): List<String>? {
        val s = text.trim()
        if (',' !in s || s.length > PASTE_CHARS || CONDITIONAL_START_RE.containsMatchIn(s) || ADD_LIST_SPAN_RE.find(s)?.value?.contains(',') == true) return null
        val parts = s.split(COMMA_RE).map { it.trim() }.filter { it.isNotEmpty() && !POLITE_PART_RE.matches(it) }
        if (parts.size < 2 || parts.dropLast(1).any { modeAt(it, 0) != Mode.FREE }) return null
        return parts.takeIf { all ->
            all.all { (HEAD_RE.containsMatchIn(it) || TimerWording.isRequest(it) || isQuestion(it)) && !hasNegation(it) && (isQuestion(it) || !ABOUT_THE_LAST_RE.matches(it)) && headCount(it) <= 1 }
        }
    }

    /** What the model answers with words: "a good pancake recipe", "a joke", "some tips for camping". "I need eggs" asks for nothing. */
    private val INFORMATION_RE = Regex(
        "^$LEAD(?:(?:(?:i|we)\\s+(?:need|want)|(?:i|we)(?:['\u2019]d|\\s+would)\\s+(?:like|love)|(?:give|find|get|tell|show|write|read)\\s+(?:me|us))\\s+" +
            "(?:[^\\s,.;!?]+\\s+){0,4}?(?:recipes?|jokes?|story|stories|poems?|facts?|ideas?|advice|tips?|suggestions?|quotes?|riddles?|information|info|help)\\b" +
            "|(?:will\\s+it|is\\s+it\\s+going\\s+to)\\s+(?:rain|snow|be)\\b" +
            "|(?:tell|teach|show)\\s+(?:me|us)\\s+(?:about|how|what|why|who|where)\\b)",
        RegexOption.IGNORE_CASE,
    )

    /** #3384: a question, or a request for a recipe, a joke or the like, that gets an answer and runs nothing. */
    fun asksForAnswer(part: String): Boolean = (isQuestion(part) || INFORMATION_RE.containsMatchIn(part)) && !hasNegation(part) && !ABOUT_THE_LAST_RE.matches(part)

    private const val ANSWER_NAMES = "(?:ingredients?|recipes?|steps?|instructions?|method|directions|details|answers?|results?|jokes?|story|stories|poems?|facts?|ideas?|tips?|suggestions?|quotes?|links?)"
    private val POINTS_BACK_RE = Regex(
        "\\b(?:(?:it|them|there|their|these|those)(?!['\u2019]s)\\b|(?:the|this|that) $ANSWER_NAMES\\b|(?:this|that|everything|what (?:i|we) need)(?= (?:to|in|into|on|as|down|for|with|i|we)\\b|[.!? ]*$))",
        RegexOption.IGNORE_CASE,
    )

    /** "Add the ingredients to my list", "email it to mum": after something to answer, this is a command on the answer. */
    fun pointsBack(part: String): Boolean = POINTS_BACK_RE.containsMatchIn(part)

    private val JOINER_RE = Regex(",?\\s+(?:and\\s+then|and\\s+also|then|and)\\s+|,\\s+", RegexOption.IGNORE_CASE)

    /**
     * #3384: the places where [part] can be a request and something to answer: "I need a good pancake recipe and wake me at 7", "set an alarm for
     * 7am and what's the weather tomorrow". [split] does not cut there, since "what do I need from Pack and Save" is one question, so the
     * caller checks what both sides do.
     */
    fun besideAnswer(part: String): List<Pair<String, String>> {
        if (part.length > PASTE_CHARS || CONDITIONAL_START_RE.containsMatchIn(part)) return emptyList()
        return JOINER_RE.findAll(part).map { part.substring(0, it.range.first).trim() to part.substring(it.range.last + 1).trim() }
            .filter { (first, second) -> first.isNotEmpty() && second.isNotEmpty() }
            .filter { (first, second) -> if (asksForAnswer(first)) asksForAnswer(second) || isRequest(second) else isRequest(first) && asksForAnswer(second) }.toList()
    }

    /** Not "forget the weather", which asks for no weather. */
    private fun isRequest(words: String): Boolean = !hasNegation(words) && !words.startsWith("forget ", ignoreCase = true) && (HEAD_RE.containsMatchIn(words) || TimerWording.isRequest(words) || ClockParts.one(words) != null)

    /** A command head, or a frame head ("I need to", "don't", "should I"), starts the clause before a bare connector. */
    private fun commandBefore(clause: String): Boolean =
        HEAD_RE.containsMatchIn(clause) || TimerWording.isRequest(clause) || RouterFrames.needToRemainder(clause) != null ||
            RouterFrames.verdictOf(clause, politeQuestion = false) != null

    private fun modeAt(s: String, start: Int): Mode {
        val rest = s.substring(start)
        return when {
            OWNING_RE.containsMatchIn(rest) || AddressedEmail.ownsWhatFollows(rest) -> Mode.OWNING
            PAYLOAD_RE.containsMatchIn(rest) -> Mode.PAYLOAD
            REMEMBER_RE.containsMatchIn(rest) -> Mode.REMEMBER
            PLAY_RE.containsMatchIn(rest) -> Mode.PLAY
            else -> Mode.FREE
        }
    }

    /** True when the full stop at [dot] ends an abbreviation ("St.", "Dr.", "7 a.m.", a single capital letter). */
    private fun isAbbreviation(s: String, dot: Int): Boolean {
        val word = s.substring(0, dot).substringAfterLast(' ').trimStart('(', '"', '\'')
        val lower = word.lowercase()
        return lower in ABBREVIATIONS || (word.length == 1 && word[0].isLetter())
    }

    private fun segments(s: String, cuts: List<IntRange>): List<String> {
        if (cuts.isEmpty()) return listOf(s)
        val out = mutableListOf<String>()
        var start = 0
        for (cut in cuts) {
            out += s.substring(start, cut.first).trim()
            start = cut.last + 1
        }
        out += s.substring(start).trim()
        return out.filter { it.isNotEmpty() }
    }
}
