package com.kernel.ai.core.skills.natives

private const val REFUSED_KEEPING =
    "(?: (?:to|you|want|need|have|bother|please|me|us|ever|even|just|go|dare|think|should|be|like|it|that|this|them|any|anything|of|for|jandal|worry|about)){0,7}" +
        " (?:remember(?:ed|ing)?|sav(?:e|ed|ing)|stor(?:e|ed|ing)|not(?:e|ed|ing)|keep(?:ing)?|kept|memori[sz](?:e|ed|ing)|record(?:ed|ing)?|writ(?:e|ing)|written)" +
        "(?: (?:down|any(?: of)?|either of))?(?: (?:that|this|it|them|these|those|any|anything|my|the)\\b| ?[.,;!?]|$)"

/** Did the user ask for a memory, and did a short answer confirm what Jandal just said (#2452)? */
object SaveRequest {

    /**
     * Words the user confirmed in Jandal's previous reply. The memory text must hold every one of [picked]: "window" for
     * "aisle or window?", "2" for "how many kids?".
     */
    internal class Confirmed(val text: String, val picked: Set<String> = emptySet())

    // Checked on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
    private val ASKS = Regex(
        "(?:^|[.!?,;:]\\s*|\\b(?:and|so|but|then|please|jandal|yes|yeah|yep|ok|okay|sure|can you|could you|will you|would you|want you to|need you to|like you to)\\s+)" +
            "(?:just )?(?:(?:remember|save|store|note|memorise|memorize|write down)(?: down)? (?:that|this|it|these|those|my|our|the|i|i'm|we)\\b" +
            "|(?:don't|dont) forget (?:that|this|it|my|our|i|i'm|we)\\b" +
            "|(?:keep|bear) (?:that|this|it|in) (?:in )?mind\\b|(?:make|take) (?:a )?note\\b|(?:add|commit|put) (?:that|this|it) (?:to|in) (?:your )?memory\\b)",
    )
    private val OFFER = Regex("\\b(?:remember|save|note)\\b[^.!?]*\\?")
    private val WORD = Regex("[\\p{L}\\p{N}]+(?:'\\p{L}+)?")
    private val SENTENCE = Regex("(?<=[.!?])\\s+|\\n+")

    private val YES = setOf("yes", "yeah", "yep", "yup", "ya", "yea", "aye", "sure", "ok", "okay", "correct", "right", "exactly", "true", "absolutely", "definitely", "indeed", "both", "all")
    private val POLITE = setOf("please", "thanks", "thank", "you", "jandal", "hey", "great", "cool", "awesome", "perfect", "nice", "good", "righto", "alright", "cheers", "ta", "sweet", "then", "now", "actually", "can", "could", "will", "would", "just", "and", "for", "me")
    private val AGREEING = setOf("that's", "thats", "that", "it", "it's", "is", "i", "do", "am", "have", "of", "the", "them", "we", "are", "totally", "spot", "on", "to", "quite")
    private val SAVING = setOf("remember", "save", "store", "note", "memorise", "memorize", "keep", "bear", "forget", "write", "add", "commit", "put")
    /** The words of [SAVING] that ask for a memory on their own. "Keep it", "add it" and "write it" do not. */
    private val CLEAR_SAVING = setOf("remember", "save", "note", "memorise", "memorize", "forget")
    private val ASKS_OR_OFFERS = Regex("\\?|\\bif you(?:'d| would)? (?:like|want|prefer)\\b|\\blet me know\\b|\\bi (?:can|could) (?:also )?(?:remember|save|note|keep)\\b")
    private val POINTING = setOf("that", "this", "it", "these", "those")
    private val SAVED_KIND = setOf(
        "recipe", "one", "info", "information", "fact", "facts", "answer", "list", "idea", "tip", "advice", "detail", "details", "plan", "address", "number", "date", "time",
    )
    private val FACT_KIND = setOf("info", "information", "fact", "facts", "detail", "details")
    private val SAVE_TAIL = setOf("the", "down", "in", "mind", "to", "your", "memory", "a", "of", "make", "take", "don't", "dont", "later", "next", "too", "all", "always", "must")
    private val NO = setOf("no", "nope", "nah", "not", "never", "neither", "none", "don't", "dont", "isn't", "aren't", "wrong", "stop", "cancel")
    private val SOMEONE = setOf("he", "she", "they", "he's", "she's", "they're", "him", "her")
    private const val SHORT_ANSWER = 4
    private const val SHORT_YES = 7

    /** The user asked for a memory in [text], or said yes to Jandal's offer to save one. */
    fun isAsked(text: String, previousReply: String?): Boolean {
        val lower = plain(text)
        if (ASKS.containsMatchIn(lower) || isBareSave(words(lower))) return true
        return previousReply != null && isYes(words(lower)) && OFFER.containsMatchIn(plain(previousReply))
    }

    /**
     * What [text] confirms of [previousReply]: all of it for a bare "remember that", only its question for a short answer.
     * Null when the message says something of its own. "Remember that she's allergic" does.
     */
    internal fun confirmed(text: String, previousReply: String): Confirmed? {
        val words = words(plain(text))
        if (isBareSave(words)) return Confirmed(previousReply)
        val question = question(previousReply) ?: return null
        if (isYes(words)) return Confirmed(question)
        if (words.isEmpty() || words.size > SHORT_ANSWER || '?' in text || words.any { it in NO || it in SOMEONE }) return null
        val said = SavedMemoryText.words(text)
        val numbers = SavedMemoryText.numbers(said)
        if (numbers.isNotEmpty()) return Confirmed(question, numbers.toSet())
        val asked = SavedMemoryText.words(question).map { SavedMemoryText.stem(it.norm) }.toSet()
        val picked = said.map { it.norm }.filter { it !in SavedMemoryText.SMALL && SavedMemoryText.stem(it) in asked }
        return if (picked.isEmpty()) null else Confirmed(question, picked.toSet())
    }

    /** Only "save that": it names nothing, unlike "save that recipe", which points at Jandal's answer (#3103). */
    internal fun isSaveThat(text: String): Boolean {
        val words = words(plain(text))
        return isBareSave(words) && words.any { it in POINTING } && words.none { it in SAVED_KIND && it !in FACT_KIND }
    }

    /** [text] only asks for a save and holds no fact: "save that", "yes, remember that", "save that recipe". */
    internal fun isOnlyAsk(text: String): Boolean = isBareSave(words(plain(text)))

    /**
     * "Don't save that", "I don't want you to keep it", "no need to remember that". The "don't" must belong to the request: "I don't have a
     * pen, can you remember it?" asks for the save, and so does "don't forget that". "I can never remember it" is about the user.
     */
    private val REFUSAL = Regex(
        "(?<!\\b(?:i|we) )(?<!\\bthey )(?<!\\bi can )(?<!\\bi could )\\b(?:don't|dont|do not|didn't|never|no need|not to|needn't|shouldn't|mustn't|stop)$REFUSED_KEEPING" +
            "|\\bi (?:don't|dont|do not) (?:want|need|think|like)$REFUSED_KEEPING",
    )

    /** The user says not to keep it (#3162). */
    internal fun isRefused(text: String): Boolean = REFUSAL.containsMatchIn(plain(text))

    /** The user says not to keep it, and asks for nothing else to be kept. */
    internal fun isOnlyRefused(text: String): Boolean =
        isRefused(text) && AskedFact.read(REFUSAL.replace(plain(text), " ")) == AskedFact.Reading.NotAsked

    private val PART = Regex("(?<=[.,;!?])\\s+")

    /** [text] without its "remember that" (#3162): "My gate code is 7719. Remember that." is "My gate code is 7719." */
    internal fun withoutAsk(text: String): String {
        val parts = text.trim().split(PART)
        val facts = parts.filterNot(::isOnlyAsk)
        return if (facts.isEmpty() || facts.size == parts.size || isRefused(text)) text.trim() else facts.joinToString(" ").trimEnd(',', ';')
    }

    /**
     * "Save that" that the app answers without the model (#3143). Not "can you write it", which asks for something else. Not
     * "yes, save that" when Jandal's [previousReply] asks or offers something, nor any answer to an offer to save.
     */
    fun isForTheApp(text: String, previousReply: String?): Boolean {
        val words = words(plain(text))
        val verb = words.indexOfFirst { it in CLEAR_SAVING }
        val isClear = verb >= 0 || "memory" in words || "mind" in words || words.containsAll(listOf("write", "down"))
        if (!isClear || !isSaveThat(text) || words.drop(verb + 1).none { it in POINTING }) return false
        val reply = plain(previousReply ?: return true)
        return !OFFER.containsMatchIn(reply) && (words.none { it in YES } || !ASKS_OR_OFFERS.containsMatchIn(reply))
    }

    private fun isBareSave(words: List<String>): Boolean {
        if (words.none { it in SAVING } && words.none { it == "note" }) return false
        if (words.none { it in POINTING || it in SAVED_KIND }) return false
        if (words.any { it == "don't" || it == "dont" } && "forget" !in words) return false
        if ("forget" in words && words.none { it == "don't" || it == "dont" }) return false
        return words.all { it in SAVING || it in POINTING || it in SAVED_KIND || it in SAVE_TAIL || it in YES || it in POLITE }
    }

    private fun isYes(words: List<String>): Boolean =
        words.size in 1..SHORT_YES && words.any { it in YES } && words.all { it in YES || it in POLITE || it in AGREEING }

    /** The questions of [reply]. A short one ("Is that right?") asks about the sentence before it. */
    private fun question(reply: String): String? {
        val sentences = reply.split(SENTENCE).filter { it.isNotBlank() }
        val asked = sentences.indices.filter { sentences[it].trimEnd().endsWith("?") }
        if (asked.isEmpty()) return null
        return asked.flatMap { i -> if (i > 0 && words(sentences[i]).size <= SHORT_ANSWER) listOf(i - 1, i) else listOf(i) }
            .distinct().joinToString(" ") { sentences[it] }
    }

    private fun plain(text: String): String = text.lowercase().replace('’', '\'').trim()

    private fun words(plain: String): List<String> = WORD.findAll(plain).map { it.value }.toList()
}
