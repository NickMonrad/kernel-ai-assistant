package com.kernel.ai.core.skills.natives

/** "And eggs too": more of what was last spoken of, with no subject or verb of its own (#3422). */
object MoreOfTheSame {

    private val LEAD = Regex("^(?:(?:oh|um|uh|ah|yeah|yes|yep|ok|okay|hey|jandal|actually|wait|sorry|please|so|well|hmm|maybe)\\b[,.!]*\\s*)+")
    private val TAIL = Regex("[\\s,]*(?:\\b(?:please|pls|thanks|thank you|cheers|mate|jandal)\\b[\\s,.!?]*)+$")
    private val OPENS = Regex("^(?:and|plus|also)\\b\\s*|^&\\s*")
    private val CLOSES = Regex("\\s+(?:too|as well|aswell|also)$")
    private val WORD = Regex("[\\p{L}\\p{N}]+(?:'\\p{L}+)?")

    /** Words of a sentence with a subject, a verb or a question in it. They are closed classes, so no list of things is needed. */
    private val CLAUSE_WORDS = setOf(
        "i", "me", "my", "mine", "we", "us", "our", "ours", "you", "your", "he", "she", "it", "they", "him", "her", "his", "them", "their", "that", "that's", "this", "these", "those", "there", "same",
        "what", "how", "who", "why", "where", "when", "which", "no", "not", "neither", "either", "thanks", "thank", "cheers", "ta", "be", "been", "could", "should", "gone", "if", "because",
    )
    private val CONTRACTION = Regex("\\b(?:i|we|you|he|she|it|they|what|how|who|where)'\\p{L}+|n't\\b")

    /** What somebody is: "and coeliac too" does state a fact. */
    private val STATE = Regex("\\b(?:allerg\\p{L}*|\\p{L}*intoleran\\p{L}*|vegan|vegetarian|pescatarian|coeliac|celiac|diabet\\p{L}*|asthma\\p{L}*|pregnant)\\b")
    private val CHANGE = Regex(
        "^(?:(?:can|could|will|would) you |please |just |and |also )*(?:(?:make|change|move|push) (?:it|that|them|the)|add|put|chuck|pop|stick|set|cancel|delete|remove|stop|take|another|one more)\\b",
    )
    private val ABOUT_ME = Regex("\\b(?:i|i'm|i've|we|we're|we've)\\b")
    private const val MAX_WORDS = 8
    private const val MAX_CHANGE_WORDS = 12

    private fun body(text: String): String = text.lowercase().replace('\u2019', '\'').trim().trimEnd('.', '!', '?', ' ').replace(LEAD, "").replace(TAIL, "").trim()

    /** [text] joins something to what came before, and is no sentence. */
    fun isMore(text: String): Boolean = body(text).let { (OPENS.containsMatchIn(it) || CLOSES.containsMatchIn(it)) && isPhrase(text) }

    /** [text] changes or repeats what was just done: "make it 8", "cancel the pasta one", "can you put butter on there too?" */
    fun isChange(text: String): Boolean = body(text).let { CHANGE.containsMatchIn(it) && it.split(' ').size <= MAX_CHANGE_WORDS && !ABOUT_ME.containsMatchIn(it) }

    /** [text] is only a few words with no subject or verb: "eggs", "and two litres of milk too". */
    fun isPhrase(text: String): Boolean {
        val rest = body(text).replace(OPENS, "").replace(CLOSES, "")
        if (STATE.containsMatchIn(rest) || CONTRACTION.containsMatchIn(rest)) return false
        val words = WORD.findAll(rest).map { it.value }.toList()
        return words.size in 1..MAX_WORDS && words.none { it in CLAUSE_WORDS || it in AskedFact.VERBS }
    }
}

/** A message of the user from before this turn. [ranAction]: the app or a tool did something for it, other than keep a fact. */
internal class EarlierMessage(val text: String, val ranAction: Boolean)

/**
 * Do the user's words in THIS turn carry the fact, or ask to keep one (#3422)? [SavedMemoryGrounding] compares a memory with the whole
 * chat, and one shared word is enough for a short fact. So "And eggs too", said of a shopping list, supported "Nick is allergic to
 * shellfish and eggs", where the allergy came from an older memory. In doubt the turn carries it: [SavedMemoryGrounding] still decides.
 *
 * @param said all that supports the memory: the user's messages, and Jandal's reply when they confirmed it.
 */
internal class SavedMemoryTurn(
    private val turn: String,
    private val reply: String?,
    private val earlier: List<EarlierMessage>,
    private val said: List<String>,
    private val isConfirmed: Boolean,
    private val userName: String?,
) {
    private val words = SavedMemoryText.words(turn).map { it.norm }
    private val isQuestion = turn.trim().endsWith("?")

    /** Jandal's question about the user, which a few words can answer: "Anything you can't eat?", "Eggs." */
    private val question: String? = reply?.split(SENTENCE)?.map { it.trim() }
        ?.filter { it.endsWith("?") && ABOUT_USER.containsMatchIn(it) && !OFFERS.containsMatchIn(it) }?.joinToString(" ")?.ifEmpty { null }

    fun carries(content: String, older: List<String>): Boolean {
        val isOnlyAsk = SaveRequest.isOnlyAsk(turn) || (reply != null && UnaskedSecrets.wantsKept(turn, reply) == true)
        if (isOnlyAsk) return true
        if (SaveMemorySkill.asksToKeep(turn) || SaveRequest.isAsked(turn, reply)) return !isStitched(content, older, said, allowed = 1)
        val before = earlier.dropLastWhile { MoreOfTheSame.isMore(it.text) && !it.ranAction }.lastOrNull()
        if (before?.ranAction == true && (MoreOfTheSame.isPhrase(turn) || MoreOfTheSame.isChange(turn))) return false
        if (MoreOfTheSame.isMore(turn) && question == null) {
            if (before == null || !statesFact(before.text)) return false
            val spokenOf = earlier.takeLastWhile { it !== before }.map { it.text } + before.text + turn
            return !isStitched(content, older, spokenOf, allowed = 0)
        }
        if (question == null && !isConfirmed && asksOnly()) return false
        if (isStitched(content, older, said, allowed = if (isQuestion) 0 else 1)) return false
        return question != null || isConfirmed || KeepRequest.accepts(turn.lowercase()) || pointsBack() || sharesWith(content)
    }

    /** Only a question or a command: "What goes with eggs?", "Put butter on there too". */
    private fun asksOnly(): Boolean = SaveThat.holdsNoFact(turn) || (AskedFact.isCommand(turn) && !SaveThat.mayState(turn)) ||
        (ASKS.containsMatchIn(turn) && !SaveThat.mayState(ASKS.replace(turn, "")))

    private fun statesFact(text: String): Boolean = !text.trim().endsWith("?") && !SaveThat.holdsNoFact(text) && 
        (OWN.containsMatchIn(text) || KeepRequest.isFact(text) || SavedMemoryText.words(text).any { SavedMemoryText.relation(it.norm) != null })

    /**
     * Words of [content] that nobody said here stand in one older memory, and they are most of the fact. "I'm allergic to eggs too" may
     * bring in the shellfish; "I bought eggs" may not bring in the allergy. Words that say what somebody can't have are in doubt.
     */
    private fun isStitched(content: String, older: List<String>, said: List<String>, allowed: Int): Boolean {
        val grounding = SavedMemoryGrounding(content, said + listOfNotNull(question), userName)
        val unsaid = grounding.unsaidWords
        if (unsaid.isEmpty() || older.isEmpty()) return false
        val known = older.maxOf { memory ->
            val stems = SavedMemoryText.words(memory).map { SavedMemoryText.stem(it.norm) }.toSet()
            unsaid.count { word -> SavedMemoryText.stem(word).let { stem -> stems.any { SavedMemoryText.sameStem(it, stem) } } }
        }
        return known > allowed && (allowed == 0 || (known * 2 > grounding.factWords.size && !CAN_NOT.containsMatchIn(plain("$turn ${question.orEmpty()}"))))
    }

    /** "She can't stand it", "me too", "same here": the turn says something about what came before. */
    private fun pointsBack(): Boolean = !isQuestion && (words.any { it in POINTING } || (words.any { it in ECHO } && words.all { it in ECHO || it in SavedMemoryText.SMALL || it == "well" }))

    private fun sharesWith(content: String): Boolean {
        if (SavedMemoryGrounding(content, listOf(turn), userName).sharesWord) return true
        // "Actually it's tomorrow" becomes a date.
        fun hasDate(text: String) = SavedMemoryText.words(text).let { w -> w.any { it.norm in SavedMemoryText.DATES } || SavedMemoryText.numbers(w).isNotEmpty() }
        return hasDate(turn) && hasDate(content)
    }

    private companion object {
        fun plain(text: String) = text.lowercase().replace('\u2019', '\'')
        val SENTENCE = Regex("(?<=[.!?])\\s+|\\n+")
        val ASKS = Regex("^\\W*(?:what|who|which|where|when|why|how)\\b(?! about\\b)", RegexOption.IGNORE_CASE)
        val ABOUT_USER = Regex("\\b(?:you|your|you're|you've)\\b", RegexOption.IGNORE_CASE)
        val OFFERS = Regex("\\b(?:anything else|what else|help you|want me to|like me to|need me to|shall i|should i|can i|could i)\\b", RegexOption.IGNORE_CASE)
        val OWN = Regex("\\b(?:i|we|my|our|me)\\b", RegexOption.IGNORE_CASE)
        val CAN_NOT = Regex("\\b(?:can't|cant|cannot|don't|dont|never|not|no|avoid\\p{L}*|off|sick|ill|react\\p{L}*|hives|rash|allerg\\p{L}*|\\p{L}*intoleran\\p{L}*)\\b")
        val POINTING = setOf("he", "she", "it", "it's", "they", "that", "this", "them", "him", "her", "his", "their", "those", "these", "he's", "she's", "they're")
        val ECHO = setOf("i", "me", "my", "mine", "we", "us", "same", "here", "i'm", "i've", "neither", "either")
    }
}
