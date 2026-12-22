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

    /** A command head or a frame head, after any leads. */
    private val HEAD_RE = Regex(
        "^$LEAD(?:${RouterFrames.COMMAND_HEAD}|close|dim|remind|remember|forget|don't|dont|do\\s+not|never|if|note|write|save|message|text)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** True when [clause] opens with a command or a frame head (after any leads): the clause can stand as a request. */
    fun hasHead(clause: String): Boolean = HEAD_RE.containsMatchIn(clause.trim())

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
    fun isStatement(clause: String): Boolean {
        val text = clause.trim()
        if (!STATEMENT_RE.containsMatchIn(text)) return false
        val allowedCommas = if (LEAD_COMMA_RE.containsMatchIn(text)) 1 else 0
        if (text.count { it == ',' } > allowedCommas) return false
        return !hasHead(text) && !commandVerbUsed(text) && !QUESTION_CUE_RE.containsMatchIn(text) &&
            !REQUEST_CUE_RE.containsMatchIn(text) && !WANT_CUE_RE.containsMatchIn(text) &&
            !CONNECTOR_CUE_RE.containsMatchIn(text) && !NARROW_VETO_RE.containsMatchIn(text)
    }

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
    fun commandVerbUsed(text: String): Boolean = COMMAND_CUE_RE.findAll(text).any { match ->
        !DETERMINER_BEFORE_RE.containsMatchIn(text.substring(0, match.range.first))
    }

    private val DETERMINER_BEFORE_RE = Regex(
        "(?:^|\\s)(?:the|a|an|my|our|your|his|her|their|its|this|that)\\s+(?:[a-z'\u2019-]+\\s+){0,2}$",
        RegexOption.IGNORE_CASE,
    )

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
            if (!strong && !commandBefore(s.substring(clauseStart, m.range.first).trim())) continue
            if (rest.isBlank()) continue
            cuts += m.range
            clauseStart = m.range.last + 1
            mode = modeAt(s, clauseStart)
        }
        return segments(s, cuts)
    }

    /** A command head, or a frame head ("I need to", "don't", "should I"), starts the clause before a bare connector. */
    private fun commandBefore(clause: String): Boolean =
        HEAD_RE.containsMatchIn(clause) || RouterFrames.needToRemainder(clause) != null ||
            RouterFrames.verdictOf(clause, politeQuestion = false) != null

    private fun modeAt(s: String, start: Int): Mode {
        val rest = s.substring(start)
        return when {
            OWNING_RE.containsMatchIn(rest) -> Mode.OWNING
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

    /** An explicit save head for the save-and-answer step (#2956): remember (that / to), save, don't forget, note that, keep in mind. */
    private val SAVE_HEAD_RE = Regex(
        "^(?:(?:can|could|would)\\s+you\\s+|please\\s+)*(?:remember\\s+(?:that|to)\\b|remember\\b|save\\b|(?:don['\u2019]t|do\\s+not)\\s+forget\\b|note\\s+that\\b|keep\\s+in\\s+mind\\b)",
        RegexOption.IGNORE_CASE,
    )

    /** A take-back of the save in the same message: "don't save that", "scrap that", "never mind", "I'm kidding, forget it". */
    private val TAKE_BACK_RE = Regex(
        "^(?:(?:no|sorry|wait|actually|oh|and|ok|okay)\\s*,?\\s+|please\\s+)*(?:" +
            "(?:don['\u2019]t|do\\s+not)(?:\\s+(?:save|remember|store|keep|note)(?:\\s+(?:that|it|this))?)?" +
            "|(?:scrap|ignore|cancel|delete|forget|undo)\\s+(?:that|it|this)" +
            "|never\\s*mind|leave\\s+it" +
            "|(?:that|this|it)\\s+was\\s+(?:a\\s+)?joke" +
            "|i['\u2019]?m\\s+(?:just\\s+)?(?:joking|kidding)|i\\s+was\\s+joking|i\\s+made\\s+that\\s+up|i\\s+changed\\s+my\\s+mind" +
            "|i\\s+don['\u2019]t\\s+want\\s+you\\s+to\\s+(?:save|remember|store|keep|note)(?:\\s+(?:that|it|this))?" +
            "|on\\s+second\\s+thought\\s*,?\\s*(?:don['\u2019]t|do\\s+not)(?:\\s+(?:save|remember|that|it))?" +
            "|just\\s+kidding|forget\\s+i\\s+(?:said|mentioned)\\s+(?:that|it|this)" +
            ")(?:\\s*,?\\s*(?:forget\\s+(?:it|that)|never\\s*mind|please|sorry|leave\\s+it))?\\s*[.!]*$",
        RegexOption.IGNORE_CASE,
    )

    /** A comma before a take-back or a first-person sentence: "Remember my code is 4417, I've fallen." */
    private val COMMA_CUT_RE = Regex(
        ",\\s+(?=(?:actually\\s+|please\\s+)*(?:don['\u2019]t\\s+(?:save|remember)|scrap\\s+(?:that|it)|never\\s*mind(?=\\s*(?:[.!?]|$))|" +
            "i['\u2019](?:m|ve)\\s|i\\s+(?:was|am)\\s+joking|i\\s+don['\u2019]t\\s+want\\s+you\\s+to\\s+(?:save|remember)|" +
            "on\\s+second\\s+thought|just\\s+kidding|forget\\s+i\\s+(?:said|mentioned)|help\\b))",
        RegexOption.IGNORE_CASE,
    )

    /** A sentence stop or a semicolon followed by a space. */
    private val SAVE_STOP_RE = Regex("[.?!]+\\s+")

    /** A help call or an urgent statement: never kept as a fact, always answered by the model (#2956 review). */
    private val HELP_OR_URGENT_RE = Regex(
        "\\b(?:i['\u2019]?ve\\s+fallen|i\\s+have\\s+fallen|i\\s+fell|i['\u2019]?m\\s+(?:hurt|bleeding|dizzy|in\\s+pain)|" +
            "(?:is|am|are|was|were)\\s+(?:hurt|bleeding|choking|unconscious|injured|not\\s+breathing|dying|on\\s+the\\s+floor)|" +
            "(?:can['\u2019]?t|cannot)\\s+(?:breathe|get\\s+up|move)|choking|(?:chest|heart)\\s+(?:is\\s+)?(?:sore|hurts?|tight)|" +
            "help\\s+me|stay\\s+still|on\\s+fire|bleeding|emergency|" +
            "lot\\s+of\\s+blood|blood\\s+everywhere|gas\\s+leak)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** A correction of the fact: "Actually 4418", "Sorry, I meant 4418", "Wait, it's 4418", "Make that 4418". Always kept. */
    private val CORRECTION_RE = Regex(
        "^(?:(?:no|sorry|wait|oh|well|hang\\s+on|actually)\\s*,?\\s+)+|^(?:actually|i\\s+meant|i\\s+mean|make\\s+(?:that|it)|correction)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** A question or a request: the model answers it, read-only. */
    private val QUESTION_OR_REQUEST_RE = Regex(
        "\\?\\s*$|^(?:(?:please|and|so|now|ok|okay)\\s+)*(?:can|could|would|will|do|does|did|is|are|was|were|what|when|where|who|how|why|which)\\b|" +
            "\\b(?:i\\s+want\\s+you\\s+to|i\\s+need\\s+you\\s+to|i\\s+would\\s+like\\s+you\\s+to|tell\\s+me|look\\s+up|search\\s+for|find\\s+out|should|must|(?:has|have|needs|need)\\s+to|i\\s+(?:was\\s+|am\\s+)?(?:hoping|wondering|wishing)|i\\s+wonder|i(?:\\s+would|'d)\\s+(?:love|like)|i\\s+need|change\\s+(?:it|that|this)|(?:put|pop|add|stick|chuck)\\s+(?:it|that|this))\\b|\\bplease[.!?]*$",
        RegexOption.IGNORE_CASE,
    )

    /** A sentence that continues the fact: "And dairy.", "Also the spare key." */
    /** Opens with it / this / that / these / those: a statement about the fact, kept ("It's time to lock the car."). */
    fun startsWithPronoun(clause: String): Boolean = REFERS_BACK_RE.containsMatchIn(clause.trim())

    fun isContinuation(clause: String): Boolean = Regex("^(?:and|also|plus|or|but)\\b", RegexOption.IGNORE_CASE).containsMatchIn(clause.trim())

    /** An imperative with no command route ("Let Sarah know."): a request, answered by the model. */
    private val IMPERATIVE_RE = Regex(
        "^(?:(?:please|and|so|now|ok|okay|just)\\s+)*(?:let|tell|ask|remind|check|find|look|search|send|book|order|buy|add|remove|switch|open|play|stop|start|make|write|read|show|give|help|get|put|bring|take|go|come|pay|message|email|ring|warm|turn|shut|close|lock|set|cancel|leave|keep|call|feed|water|grab|pick|sort|pop|do)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** A modal request ("My list should have eggs on it."): the model answers it, not the memory. */
    fun isImperative(clause: String): Boolean = IMPERATIVE_RE.containsMatchIn(clause.trim())

    /** A fact that is just a thing or a value, as the instant save takes it: "It is only a test fact.", "It's 4418." */
    private val INSTANT_FACT_RE = Regex(
        "^(?:it|that|this)(?:\\s*['\u2019]s|\\s+is|\\s+was)?(?:\\s+(?:only|just))?\\s+(?:(?:a|an|the|my|our|your)\\s+[\\w'\u2019 -]+|\\d[\\w./ -]*)[.!]?$",
        RegexOption.IGNORE_CASE,
    )

    /** "it / this / that / these / those" first, after an optional lead: the sentence refers back to the fact. */
    private val REFERS_BACK_RE = Regex("^(?:(?:sorry|no|well|actually)\\s*,?\\s+)?(?:it|this|that|these|those)\\b", RegexOption.IGNORE_CASE)

    /** A subject first, and no question, request, want, command or modal: a plain statement that the save keeps (#2956). */
    private val DECLARATIVE_SUBJECT_RE = Regex(
        "^(?:(?:sorry|no|well|actually)\\s*,?\\s+)?(?:i|we|he|she|it|they|that|this|these|those|my|our|his|her|their|the)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val DECLARATIVE_VETO_RE = Regex("\\b(?:you|please|need|want|looking|after|wondering|hoping|should|would|could|will|can(?!['\u2019]t))\\b|\\?", RegexOption.IGNORE_CASE)

    /**
     * #2956: splits a message into sentences, and at a comma before a take-back or a first-person sentence. A paste or a
     * conditional is one piece. A stop after an abbreviation never splits. No lookbehind (Android ICU).
     */
    fun saveSentences(text: String): List<String> {
        val s = text.trim()
        if (s.isEmpty() || s.length > PASTE_CHARS || CONDITIONAL_START_RE.containsMatchIn(s)) return listOf(s)
        val cuts = mutableListOf<IntRange>()
        for (m in SAVE_STOP_RE.findAll(s)) {
            if (m.value.first() == '.' && isAbbreviation(s, m.range.first)) continue
            cuts += m.range
        }
        for (m in COMMA_CUT_RE.findAll(s)) cuts += m.range
        cuts.sortBy { it.first }
        val kept = mutableListOf<IntRange>()
        for (c in cuts) if (kept.isEmpty() || c.first > kept.last().last) kept += c
        return segments(s, kept).filter { it.isNotEmpty() }
    }

    /** A save head: one explicit save, not recall and not a take-back. */
    fun isSaveHead(clause: String): Boolean {
        val t = clause.trim()
        return SAVE_HEAD_RE.containsMatchIn(t) && !RECALL_RE.containsMatchIn(t) && !TAKE_BACK_RE.containsMatchIn(t)
    }

    /** A save head with nothing after it ("remember;", "remember that."): no fact to save. */
    fun saveHeadHasNoContent(clause: String): Boolean {
        val rest = SAVE_HEAD_RE.find(clause.trim())?.let { clause.trim().substring(it.range.last + 1) } ?: return true
        return rest.none { it.isLetterOrDigit() }
    }

    fun isNoteHead(clause: String): Boolean = Regex("^(?:(?:can|could|would)\\s+you\\s+|please\\s+)*(?:note\\s+that|keep\\s+in\\s+mind)\\b", RegexOption.IGNORE_CASE).containsMatchIn(clause.trim())

    fun isTakeBack(clause: String): Boolean = TAKE_BACK_RE.containsMatchIn(clause.trim())

    /** A help call or urgent text ("I've fallen.", "It's on fire."): the model answers it, and it is never kept as a fact. */
    fun isHelpOrUrgent(clause: String): Boolean = HELP_OR_URGENT_RE.containsMatchIn(clause.trim())

    fun isCorrection(clause: String): Boolean = CORRECTION_RE.containsMatchIn(clause.trim())

    fun isQuestionOrRequest(clause: String): Boolean = QUESTION_OR_REQUEST_RE.containsMatchIn(clause.trim())

    /** The instant save takes only a clear thing or value, never urgent text (#2956 review). */
    fun isInstantFact(clause: String): Boolean {
        val t = clause.trim()
        return refersBack(t) && INSTANT_FACT_RE.containsMatchIn(t) && !isHelpOrUrgent(t)
    }

    /** The text after the save's head, with its own semicolons and no closing stop. */
    fun saveRemainder(clause: String): String {
        val t = clause.trim()
        val rest = SAVE_HEAD_RE.find(t)?.let { t.substring(it.range.last + 1) } ?: return ""
        return rest.trim().trimEnd('.', '!', '?').trim()
    }

    /** A sentence that refers back to the fact ("It is only a test fact.") and is a statement. */
    fun refersBack(clause: String): Boolean = REFERS_BACK_RE.containsMatchIn(clause.trim()) && isStatement(clause)

    /** A sentence that opens with a subject ("I'm looking for …", "My mate had …") is not a command, whatever words it holds. */
    fun startsWithSubject(clause: String): Boolean = DECLARATIVE_SUBJECT_RE.containsMatchIn(clause.trim())

    /** A plain statement with a subject and no question, request, want, command or modal: the save keeps it. */
    fun isDeclarative(clause: String): Boolean {
        val t = clause.trim()
        // A comma joins a request to the statement ("It's freezing, warm the house up."): the whole sentence is not a statement.
        if (t.contains(',') && !isStatement(t)) return false
        return isStatement(t) || (DECLARATIVE_SUBJECT_RE.containsMatchIn(t) && !DECLARATIVE_VETO_RE.containsMatchIn(t) &&
            !hasHead(t) && !commandVerbUsed(t))
    }
}
