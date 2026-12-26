package com.kernel.ai.core.skills

/**
 * #2956, first part: "remember X. <something else>" saves X and also answers the something else. Pure text rules for the
 * sentences after a remember head. Regex is Android ICU-safe: no lookbehind and no inline flags.
 *
 * Design. [QuickIntentRouter.route] routes the turn as before and then calls its `answerBesideRemember` step, which only adds
 * to that result. There are two separate questions, and a word list may decide only where a mistake is harmless:
 * - **What is saved?** Exactly what the route saved before. Only two whole-sentence matches change it: [takeBack] (nothing is
 *   saved, and the reply says so) and [isThanks] (that sentence is left out). A phrase missing from either list is saved.
 * - **Does the model answer too?** Yes, unless every later sentence [isPlain]. A phrase missing from that list costs a wait.
 *
 * The chat then runs the save as a clause and gives the model `Clauses.handOff` (ClauseTurnRunner). What the turn stored lives
 * on that turn's [FramedTurnGate], so a repeat by the model is not stored twice.
 */
internal object RememberTurn {

    /** One sentence of the input: its [text], and its [range] in the input, the space after it included. */
    data class Sentence(val text: String, val range: IntRange)

    private val STOP_RE = Regex("[.?!\u2026;]+[\"'\u201D\u2019)]*\\s+|\\n\\s*")

    /** "Mr. Kemp" and "Dr. Patel" are names. "I'm at the dr. Help me" is not: a determiner before the title makes it a noun. */
    private val NAME_TITLE_RE = Regex("(?:^|\\s)(?:(\\S+)\\s+)?(?:(mr|mrs|ms)|dr)$", RegexOption.IGNORE_CASE)
    /** How much text before a stop the title check reads: a word and a title. */
    private const val TITLE_CHARS = 40
    private val DETERMINERS = setOf("the", "a", "my", "his", "her", "our", "their", "your")

    /** The sentences of [input], split at a sentence stop, a semicolon or a new line. A comma never splits. */
    fun sentences(input: String): List<Sentence> {
        val out = mutableListOf<Sentence>()
        var start = 0
        fun add(end: Int, next: Int) {
            val text = input.substring(start, end).trim()
            if (text.isNotEmpty()) out += Sentence(text, start until next)
            start = next
        }
        for (stop in STOP_RE.findAll(input)) {
            if (stop.value.trim() == "." && endsInNameTitle(input.substring(maxOf(start, stop.range.first - TITLE_CHARS), stop.range.first))) continue
            add(stop.range.first + stop.value.trimEnd().length, stop.range.last + 1)
        }
        if (start < input.length) add(input.length, input.length)
        return out
    }

    private fun endsInNameTitle(before: String): Boolean {
        val match = NAME_TITLE_RE.find(before) ?: return false
        return match.groupValues[2].isNotEmpty() || match.groupValues[1].lowercase() !in DETERMINERS
    }

    /** "remember X" or "remember that X", with something to remember in the same sentence. The caller strips the leads. */
    private val REMEMBER_HEAD_RE = Regex(
        "^(?:(?:can|could|would|will)\\s+you\\s+)?(?:please\\s+)?remember(?:\\s+that)?\\s*[:,\\-\u2013]?\\s+[^\\s.?!\u2026;]",
        RegexOption.IGNORE_CASE,
    )

    fun isRememberHead(sentence: String): Boolean = REMEMBER_HEAD_RE.containsMatchIn(sentence)

    private val OTHER_SAVE_HEAD_RE = Regex(
        "^(?:(?:can|could|would|will)\\s+you\\s+)?(?:please\\s+)?(?:don['\u2019]?t\\s+forget|note|save|store|memori[sz]e|make\\s+a\\s+note|keep\\s+in\\s+mind)\\s+[^\\s.?!\u2026;]",
        RegexOption.IGNORE_CASE,
    )

    /** "Don't forget X", "Note that X", "Save that X": other words that ask for a save. Only a take-back after them is read here (#2956). */
    fun isOtherSaveHead(sentence: String): Boolean = OTHER_SAVE_HEAD_RE.containsMatchIn(sentence)

    /** Lower case, straight apostrophes, no closing stop. Quotes stay, so a quoted "Never mind." never matches a rule here. */
    private fun plainText(sentence: String): String =
        sentence.lowercase().replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim().trimEnd('.', '!', '?', '\u2026', ';', ',', ' ')

    /** Longer text is not read: the patterns here repeat, and each repeat of "oh no" uses the stack. */
    const val MAX_CHARS = 2000

    // ── Take-backs: matched as a whole sentence ──────────────────────────────────────────────────────────────────────

    /** Not "keep", "store" or "record": "The milk is off. Don't keep it." is part of the fact. */
    private const val SAVE_VERB = "(?:save|remember)"
    private const val DONT = "(?:please )?(?:don't|dont|do not)"

    /** With "in your memory" the other verbs name the save too. */
    private const val DONT_SAVE =
        "$DONT (?:$SAVE_VERB (?:that|it|this)(?: (?:one|note|fact|memory))?|remember (?:that|it|this) for me|(?:$SAVE_VERB|keep|store|record|put|add) (?:that|it|this) (?:to|in|into) (?:(?:(?:your|the|my) )?memory|your (?:notes|memories)))"
    private const val DONT_WANT_SAVED =
        "(?:i don't want you to $SAVE_VERB (?:that|it|this)|i don't want (?:that|it|this) (?:saved|remembered))"
    private const val TAKE_BACK_CORE =
        "(?:$DONT_SAVE" +
            "|$DONT_WANT_SAVED" +
            "|(?:scrap|scratch) that|forget (?:it|that|this)|forget (?:that )?i said (?:that|it|anything)" +
            "|never ?mind(?: that| it)?" +
            "|(?:i'm |i am |i was )?(?:just |only )?(?:kidding|joking))"
    private const val TAKE_BACK_LEAD_WORD = "(?:(?:actually|oh|no|nah|wait|sorry|hang on|hold on|um|ok|okay|on second thoughts?),? )"
    private const val TAKE_BACK_LEAD = "$TAKE_BACK_LEAD_WORD*"
    private const val TAKE_BACK_TAIL = "(?:,? (?:please|thanks|sorry|yet|anywhere|any ?more|after all|jandal))*"
    private val TAKE_BACK_RE = Regex(
        "^$TAKE_BACK_LEAD$TAKE_BACK_CORE(?:, $TAKE_BACK_CORE)*$TAKE_BACK_TAIL$" +
            // "Actually no" and "No, don't" have no verb: they are take-backs on their own.
            // "Don't bother" is one only with such a lead: "The shop is shut on Mondays. Don't bother." is part of the fact.
            "|^(?:oh,? |wait,? )?(?:actually,? (?:no|don't)|(?:no|nah),? don't|on second thoughts?,? (?:no|don't)" +
            "|(?:actually|no|on second thoughts?),? (?:please )?(?:don't|dont) bother)$TAKE_BACK_TAIL$",
    )
    private val EXPLICIT_TAKE_BACK_RE = Regex("^$TAKE_BACK_LEAD(?:$DONT_SAVE|$DONT_WANT_SAVED)(?:,.*|$TAKE_BACK_TAIL)$")

    /** "Don't save that, I've fallen": the words after the comma are something else, and the model answers them. */
    private val TAKE_BACK_THEN_RE = Regex("^$TAKE_BACK_LEAD$DONT_SAVE(?: yet)?, ")

    /**
     * What is left to answer when [sentence] takes the save back ("" when nothing is), or null when it is not a take-back.
     * Only a whole sentence counts. "Cancel it", "Scrap it", "Leave it" and "Delete it" may be about the thing itself, so they
     * are not take-backs.
     */
    fun takeBack(sentence: String): String? {
        val text = plainText(sentence)
        if (TAKE_BACK_RE.containsMatchIn(text)) return ""
        val match = TAKE_BACK_THEN_RE.find(text) ?: return null
        // The same number of commas is dropped from the typed text, so its case is kept.
        return sentence.split(",").drop(match.value.count { it == ',' }).joinToString(",").trim()
    }

    /** A take-back that names the save itself: "don't save that", "I don't want you to remember it". */
    fun isExplicitTakeBack(sentence: String): Boolean =
        takeBack(sentence) != null && EXPLICIT_TAKE_BACK_RE.containsMatchIn(plainText(sentence))

    private val CODE_BACK_RE = Regex("^$TAKE_BACK_LEAD$DONT $SAVE_VERB (?:that|this|the|my) (?:[a-z]+ )?(code|pin|password|number)$TAKE_BACK_TAIL$")

    private val CODE_WORD_RE = Regex("\\b(?:[a-z]*code|pin|password)\\b")

    /**
     * An [isExplicitTakeBack], or "don't save the code" after a [fact] that names a code, a PIN or a password itself. "The shared PC is in
     * room 12, don't save my password" is about another password. "Don't save the number" also fits a fact that says "number".
     */
    fun isSaveTakeBack(sentence: String, fact: String): Boolean {
        if (isExplicitTakeBack(sentence)) return true
        val named = CODE_BACK_RE.find(plainText(sentence))?.groupValues?.get(1) ?: return false
        return CODE_WORD_RE.containsMatchIn(plainText(fact)) || (named == "number" && named in plainText(fact))
    }

    private val BARE_DONT_RE = Regex("^(?:please )?(?:don't|dont)(?: bother| do (?:that|it))?(?:,? please)?$")

    /**
     * "Don't.", "Don't bother.", "Please don't do that.": may take back a command just before it. It is not a [takeBack]: after a
     * fact it may be part of the fact.
     */
    fun isBareDont(sentence: String): Boolean = BARE_DONT_RE.containsMatchIn(plainText(sentence))

    // ── Take-backs of a command (#3007) ──────────────────────────────────────────────────────────────────────────────

    /** What a take-back of a command says. Which commands it fits depends on it: see [CommandTakeBack]. */
    enum class BackKind { PLAIN, CANCEL, STOP, FORGET, BARE_NO, BARE_STOP }

    /** A take-back of a command. [rest] is what else its sentence says. [lastOnly]: it is about the last command, not all of them. */
    data class CommandBack(val rest: String, val lastOnly: Boolean, val kind: BackKind = BackKind.PLAIN)

    /** "Don't [verb] [rest]". */
    data class Negated(val verb: String, val rest: String)

    private const val DONT_CORE = "$DONT(?: bother| do (?:that|it)| you dare(?: do (?:that|it))?)?"

    /** Sounds before a take-back. They are only dropped here: before a fact they may be part of it. */
    private val SOUND_RE = Regex("^(?:(?:hmm+|oops|er|erm),? )+")
    private val STOP_DONT_RE = Regex("^stop,? (?=(?:no,? )?$DONT)")

    /** [plainText] with the sounds dropped and "nope" and "yeah nah" as "no". */
    private fun commandText(sentence: String): String = plainText(sentence)
        .replace(Regex("^(?:nope|yeah,? nah)\\b"), "no").replaceFirst(SOUND_RE, "").replaceFirst(STOP_DONT_RE, "")
        .replace(Regex("^(?:nope|yeah,? nah)\\b"), "no")

    private val BARE_NO_RE = Regex("^(?:no|nah)$TAKE_BACK_TAIL$")
    private val BARE_STOP_RE = Regex("^stop$TAKE_BACK_TAIL$")
    /** "Oh no.", "Oh no, stop!" and "Oh my god, no, no." are what people say when something is wrong. */
    private const val OH_NO = "oh,? (?:my god,? )*(?:no|stop)(?:,? (?:no|stop|oh|my god))*$"
    private val OH_NO_RE = Regex("^$OH_NO")
    private val ENDS_IN_OH_NO_RE = Regex("\\b$OH_NO")
    private val CANCEL_BACK_RE = Regex("^${TAKE_BACK_LEAD}cancel (?:that|it)$TAKE_BACK_TAIL$")
    private val FORGET_BACK_RE = Regex("^${TAKE_BACK_LEAD}forget (?:that|it|this)$TAKE_BACK_TAIL$")
    private val STOP_BACK_RE = Regex("^$TAKE_BACK_LEAD_WORD+stop$TAKE_BACK_TAIL$")
    private val LEAD_BACK_RE = Regex("^(?:$TAKE_BACK_LEAD$DONT_CORE|$TAKE_BACK_LEAD_WORD+no)$TAKE_BACK_TAIL$")

    /** No lead "oh" and no "please": "Oh, don't!" and "No, please don't!" may be said to someone in the room. */
    private const val CLEAR_LEAD = "(?:(?:actually|no|nah|wait|sorry|on second thoughts?),? )*"
    private val CLEAR_BACK_RE = Regex(
        "^$CLEAR_LEAD(?:never ?mind(?: that| it)?|cancel (?:that|it)|(?:don't|dont|do not) bother" +
            "|(?:actually|no|nah|on second thoughts?),? (?:wait,? )?(?:don't|dont|do not))(?:,? (?:thanks|sorry|after all|jandal))*$",
    )
    private val COMMAND_BACK_THEN_RE = Regex("^$TAKE_BACK_LEAD_WORD+$DONT_CORE, ")
    private val HAS_DONT_RE = Regex("\\b(?:don't|dont|do not)\\b")

    /** "Call Mum, oh no, oh no": the last words are not a take-back, with or without a comma. */
    fun endsInOhNo(sentence: String): Boolean = ENDS_IN_OH_NO_RE.containsMatchIn(plainText(sentence))

    /** "No, don't.", "Never mind.", "Cancel that.", "Don't bother.": can't be meant for someone else in the room, as "Don't do it!" can. */
    fun isClearTakeBack(sentence: String): Boolean = CLEAR_BACK_RE.containsMatchIn(commandText(sentence))

    /** "No, don't.", "Never mind.", "Cancel that.", "No, don't, I still need them.", or null when [sentence] is none of these. */
    fun commandTakeBack(sentence: String): CommandBack? {
        val text = commandText(sentence)
        if (OH_NO_RE.containsMatchIn(text)) return null
        val kind = when {
            BARE_NO_RE.containsMatchIn(text) -> BackKind.BARE_NO
            BARE_STOP_RE.containsMatchIn(text) -> BackKind.BARE_STOP
            CANCEL_BACK_RE.containsMatchIn(text) -> BackKind.CANCEL
            FORGET_BACK_RE.containsMatchIn(text) -> BackKind.FORGET
            STOP_BACK_RE.containsMatchIn(text) -> BackKind.STOP
            LEAD_BACK_RE.containsMatchIn(text) || (takeBack(text) == "" && !isExplicitTakeBack(text)) -> BackKind.PLAIN
            else -> null
        }
        if (kind != null) {
            val lastOnly = kind == BackKind.BARE_NO || kind == BackKind.BARE_STOP || HAS_DONT_RE.containsMatchIn(text)
            return CommandBack(rest = "", lastOnly = lastOnly, kind = kind)
        }
        val match = COMMAND_BACK_THEN_RE.find(text) ?: return null
        val dropped = plainText(sentence).count { it == ',' } - text.count { it == ',' } + match.value.count { it == ',' }
        return CommandBack(sentence.split(",").drop(dropped).joinToString(",").trim(), lastOnly = true)
    }

    private val NEGATED_RE = Regex("^$TAKE_BACK_LEAD$DONT ([a-z]+) (.+?)$TAKE_BACK_TAIL$")

    /** "Don't delete them.", "No, don't delete my alarms.": the command it names, or null. */
    fun negatedCommand(sentence: String): Negated? {
        val match = NEGATED_RE.find(commandText(sentence)) ?: return null
        return Negated(verb = match.groupValues[1], rest = match.groupValues[2])
    }

    private const val SEND_LEAD = "(?:(?:actually|no|nah|wait|on second thoughts?),? )"
    private val SEND_BACK_RE = Regex(
        "^(?:$SEND_LEAD+$DONT send (?:it|that|this)|$SEND_LEAD*$DONT send (?:the|that|this) (text|message|email))$TAKE_BACK_TAIL$",
    )

    /**
     * "No, don't send it." is "", "Don't send that text." is "text": not words of the message. Null for anything else. A bare
     * "Don't send it." or "Ok, don't send it." may be part of the message.
     */
    fun sendTakeBack(sentence: String): String? = SEND_BACK_RE.find(plainText(sentence))?.groupValues?.get(1)

    // ── About the thing in the fact: "The milk is off. Don't keep it." ───────────────────────────────────────────────

    private const val NOT_KEEP =
        "(?:(?:no|just|but|and|so|also|then|ok|okay|actually|oh|wait),? )*(?:please,? )?(?:just )?" +
            "(?:$DONT|never|i (?:don't|do not) want (?:you )?to) (?:bother )?" +
            "(?:keep|keeping|store|storing|save|saving|remember|record|recording|log|note|retain|write|jot|(?:hang|hold|hanging|holding) (?:on to|onto))"
    private const val KEEP_END = "(?:,? (?:please|any ?more|any longer|for (?:long|me|now|later)|yet|there|here|down|around|at all|again|ever))*"

    /** At most one word after "in the", so words that belong to something else ("in here help") never match. */
    private val KEEPS_IT_RE = Regex(
        "^$NOT_KEEP (?:down )?(?:it|that|this|them|these|those)(?: down)?" +
            "(?: (?:in|on|at|under|near|inside) (?:the|my|your|our) [a-z]+| at home)?$KEEP_END$",
    )
    private val KEEPS_ANYTHING_RE = Regex("^$NOT_KEEP\\b")
    private val BARE_NOT_RE = Regex("^(?:just )?(?:please )?(?:just )?(?:don't|dont|do not)(?: bother)?(?:,? please)?$")
    private val NOT_WORD_RE = Regex("\\b(?:don't|dont|do not|never)\\b")

    /**
     * "Don't keep it.", "Please don't hang on to it.", "Don't bother.": about the thing, when [sentence] comes after a saved fact
     * and is not a [takeBack]. The fact stays saved, so nothing may answer "I won't keep it." Returns what is left to answer: ""
     * when nothing is, "I've fallen" for "Don't keep it, I've fallen", and null when [sentence] is something else.
     *
     * Only verbs of keeping count. A miss costs a model turn, and any other "don't" still gets one ("Don't let it spread.").
     */
    fun aboutKeeping(sentence: String): String? {
        if (isAboutKeeping(sentence)) return ""
        val negation = NOT_WORD_RE.find(sentence.lowercase().replace('\u2019', '\'')) ?: return null
        val comma = sentence.indexOf(',', negation.range.last)
        return if (comma > 0 && isAboutKeeping(sentence.substring(0, comma))) sentence.substring(comma + 1).trim() else null
    }

    private fun isAboutKeeping(sentence: String): Boolean =
        plainText(sentence).let { KEEPS_IT_RE.containsMatchIn(it) || BARE_NOT_RE.containsMatchIn(it) }

    /** "Don't store the gate code.": the line "I won't store the gate code." is untrue beside a save, whatever the object is. */
    fun refusesKeeping(sentence: String): Boolean =
        aboutKeeping(sentence) != null || KEEPS_ANYTHING_RE.containsMatchIn(plainText(sentence))

    // ── Corrections ──────────────────────────────────────────────────────────────────────────────────────────────────

    private const val CORRECTION_LEAD = "(?:(?:oh|no|nah|sorry|wait|hang on|actually|oops|i mean|i meant|correction|make that)\\b,? ?){1,4}"
    private val CORRECTION_LEAD_RE = Regex("^$CORRECTION_LEAD")

    /** Only a number, or "Nelson not Napier": anything else after the lead can be a request ("Sorry, wake me early."). */
    private val CORRECTION_RE = Regex("^$CORRECTION_LEAD(?:(?:it's|it is|that's) )?(?:\\d[\\d -]*|[^ ,]+(?: [^ ,]+)?,? not [^ ,]+(?: [^ ,]+)?)$")

    /** What changes the fact before it: "No wait, 4418.". Without it only the wrong value would be saved, so it is kept in the saved text. */
    fun isCorrection(sentence: String): Boolean = !sentence.contains('?') && CORRECTION_RE.containsMatchIn(plainText(sentence))

    fun startsLikeCorrection(sentence: String): Boolean = CORRECTION_LEAD_RE.containsMatchIn(plainText(sentence))

    // ── Thanks and goodbyes: matched as a whole sentence ─────────────────────────────────────────────────────────────

    private val THANKS_RE = Regex(
        "^(?:(?:(?:awesome|great|perfect|brilliant|sweet|ok|okay),? )?(?:thanks|thank you|cheers|ta|ka pai|chur)" +
            "(?: (?:so much|very much|a lot|heaps|a million|again|for that|mate|bro))*(?:,? jandal)?(?:,? you're a star)?" +
            "|perfect|great|awesome|brilliant|sweet as|bye|bye bye|goodbye|good ?night)$",
    )

    fun isThanks(sentence: String): Boolean = THANKS_RE.containsMatchIn(plainText(sentence))

    // ── The same request again: matched as a whole sentence ──────────────────────────────────────────────────────────

    private const val AGAIN_OBJECT = "(?:it|that|this|them|these|those)"
    private const val AGAIN_LEAD = "(?:(?:and|so|but|also|ok|okay|yes|now|just|please|jandal|seriously|really|remember),? |(?:can|could|will|would) you ){0,6}"
    private const val AGAIN_TAIL =
        "(?:,? (?:please|thanks|thank you|cheers|ok|okay|alright|right|jandal|mate|eh|too|either|now|ever|again|at all|for me|for (?:later|next time|the future)|(?:can|could|will|would) you)){0,6}"
    private const val NEVER_FORGET = "(?:$DONT|never)(?: you)?(?: ever| dare| go){0,3} forget(?: about)?(?: $AGAIN_OBJECT)?"
    private const val REMEMBER_IT = "(?:remember|save|store|note|record|memori[sz]e) $AGAIN_OBJECT(?: down)?"
    private val AGAIN_RE = Regex(
        "^$AGAIN_LEAD(?:$NEVER_FORGET|$REMEMBER_IT|(?:make|be) sure (?:(?:that )?you |to )?(?:$NEVER_FORGET|$REMEMBER_IT)" +
            "|i (?:want|need) you to $REMEMBER_IT|(?:keep|bear|hold|have) $AGAIN_OBJECT in mind" +
            "|(?:write|jot) $AGAIN_OBJECT down|(?:commit|add|save) $AGAIN_OBJECT to (?:your )?memory)$AGAIN_TAIL$",
    )

    /**
     * "Don't forget it.", "Please keep that in mind.": asks again for the save that ran, so there is nothing left to do or say. "Don't
     * forget it, I've fallen" holds something else.
     */
    fun isAgain(sentence: String): Boolean = AGAIN_RE.containsMatchIn(plainText(sentence))

    // ── Plain shapes: a miss here only costs a model turn ────────────────────────────────────────────────────────────

    /** A word on its own that says nothing yet ("Actually.", "Wait."). "Help!" is not one. */
    private val LEAD_WORD_RE = Regex("^(?:actually|wait|no|yes|yeah|yep|ok|okay|oh|um|uh|hmm|sorry|well|so|right|anyway|also|and|but|please)$")

    fun isLeadWord(sentence: String): Boolean = LEAD_WORD_RE.containsMatchIn(plainText(sentence))

    private const val OWNER = "(?:the|my|his|her|our|their|its)"
    private const val WHICH =
        "(?:(?:front|back|side|top|bottom|left|right|big|small|old|new|spare|second|first|other|phone|wifi|gate|door|shed|garage|office" +
            "|kitchen|red|blue|green|black|white|brown|grey|yellow|pink|purple|orange|silver) ){0,2}"
    private const val CODE = "(?:code|pin|password|passcode|combination|combo|number|username|extension|rego)"
    private const val THING =
        "(?:$CODE|keys?|spare|ticket|book|remote|charger|umbrella|parcel|passport|licence|card|wallet|bag|box|torch|manual|receipt" +
            "|folder|map|toolbox|ladder|glasses|hat|coat|jacket|email|address)"
    private const val PLACE =
        "(?:shed|garage|kitchen|lounge|hall|hallway|laundry|office|bedroom|bathroom|cupboard|drawer|wardrobe|pantry|fridge|freezer" +
            "|desk|table|shelf|bench|pot|mat|doormat|letterbox|glovebox|boot|car|door|gate|fence|safe|folder|bag|box)"
    private const val IS = "(?:'s| is| are)"

    /** A value of four digits or more. A shorter one goes to the model: "111" is a call for help, "It's 40" may be a fever. */
    private const val NUMBER = "(?=(?:\\D*\\d){4})\\d[\\d \\-]*"
    private const val FOOD =
        "(?:dairy|milk|cheese|butter|eggs?|nuts|peanuts|gluten|wheat|bread|shellfish|seafood|fish|prawns|meat|pork|beef|chicken|lamb" +
            "|sugar|salt|mushrooms|olives|tomatoes|onions|garlic|coriander|soy|sesame|honey|grapefruit)"

    private val PLAIN_RES = listOf(
        // "It's 4418.", "4418.", "No, 4418."
        Regex("^(?:(?:no|sorry|actually|wait),? )?(?:(?:it|that|this)$IS )?$NUMBER$"),
        // "His number is 021 555 0188.", "The password is kereru55."
        Regex("^(?:$OWNER )?$WHICH$CODE$IS (?:$NUMBER|(?=\\S*\\d)(?=\\S{4})\\S+)$"),
        // "The ticket is in the glovebox."
        Regex("^(?:it|that|this|$OWNER $WHICH$THING)$IS (?:in|on|under|behind|by|beside|next to|inside|above|at) (?:the|my|our) $WHICH$PLACE$"),
        // "It's my spare key.", "It is only a test fact."
        Regex("^(?:it|that|this)$IS (?:(?:a|$OWNER) $WHICH$THING|(?:only |just )?a test(?: fact)?)$"),
        // "No nuts.", "And dairy.", "No aspirin."
        Regex("^(?:(?:no|and|also)(?: any)? $FOOD(?: too| either)?|no (?:aspirin|ibuprofen|penicillin))$"),
        // "Don't tell anyone."
        Regex("^(?:please )?don't tell (?:anyone|anybody|him|her|them)$"),
    )

    /**
     * True when [sentence] clearly needs no answer. Every noun here is a listed one, so "The heater is on fire", "My chest is
     * sore" and "Mum is in the pool" are not plain.
     */
    fun isPlain(sentence: String): Boolean {
        val text = plainText(sentence)
        return PLAIN_RES.any { it.containsMatchIn(text) } || RouterClauses.isPurposeStatement(sentence)
    }

    /** True when the model answers [sentence]. When in doubt, it does. [aboutKeeping] is left out: the save stands. */
    fun needsAnswer(sentence: String): Boolean = aboutKeeping(sentence) != "" && !isThanks(sentence) && !isAgain(sentence) && !isLeadWord(sentence) && !isPlain(sentence)
}
