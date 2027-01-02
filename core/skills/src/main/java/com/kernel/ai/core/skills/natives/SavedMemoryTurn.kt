package com.kernel.ai.core.skills.natives

/** "And eggs too": more of what was last spoken of, with no subject or verb of its own (#3422). */
object MoreOfTheSame {

    private val LEAD = Regex("^(?:(?:oh|um|uh|ah|yeah|yes|yep|ok|okay|hey|jandal|actually|wait|sorry|please|so|well|hmm|maybe)\\b[,.!]*\\s*)+")
    private val TAIL = Regex("[\\s,]*(?:\\b(?:please|pls|thanks|thank you|cheers|mate|jandal)\\b[\\s,.!?]*)+$")
    private val OPENS = Regex("^(?:and|plus|also)\\b\\s*|^&\\s*")
    private val CLOSES = Regex("\\s+(?:too|as well|aswell|also)$")
    private val WORD = Regex("[\\p{L}\\p{N}]+(?:'\\p{L}+)?")

    /** Words of a sentence with a subject, a verb or a question in it. */
    private val CLAUSE_WORDS = setOf(
        "i", "me", "my", "mine", "we", "us", "our", "ours", "you", "your", "he", "she", "it", "they", "him", "her", "his", "them", "their", "that", "that's", "this", "these", "those", "there", "same",
        "what", "how", "who", "why", "where", "when", "which", "no", "not", "neither", "either", "thanks", "thank", "cheers", "ta", "be", "been", "could", "should", "gone", "if", "because",
    )
    private val CONTRACTION = Regex("\\b(?:i|we|you|he|she|it|they|what|how|who|where)'\\p{L}+|n't\\b")

    /** What somebody is or can't have, and words that tell news: "and coeliac too", "gluten free btw", "off sugar", "big on jazz", "broke till Thursday". */
    private val STATE = Regex(
        "\\b(?:allerg\\p{L}*|\\p{L}*intoleran\\p{L}*|vegans?|vegetarians?|pescatarian|coeliac|celiac|diabet\\p{L}*|asthma\\p{L}*|pregnant)(?=$| (?:to|and|or|with|household|here)\\b)|^off \\p{L}|[\\p{L}-]free(?=$| (?:household|diet|for)\\b)| free(?=$| (?:household|diet|for)\\b)" +
            "|\\b(?:btw|by the way|fyi|these days|nowadays|lately|anymore|from now on|at the moment)\\b" +
            "|^(?!(?:one|another)\\b).*\\b(?:on|till|until|since)\\b",
    )

    /** "Moved to", "passed away", "expecting in": a verb before a small word, and not "rolled oats" or "washing powder". */
    private val DOING = Regex("\\p{L}{2,}(?:ed|ing)(?=$| (?:to|away|in|on|at|from|for|off|out|up|down|a|an|the|with|by|of)\\b)")
    private val CHANGE = Regex(
        "^(?:(?:can|could|will|would) you |please |just |and |also )*(?:(?:make|change|move|push) (?:it|that|them|the)|add|put|chuck|pop|stick|set|cancel|delete|remove|stop|take|another|one more)\\b",
    )
    private val ABOUT_ME = Regex("\\b(?:i|i'm|i've|we|we're|we've)\\b")
    private val SENTENCE = Regex("(?<=[.!?])\\s+|\\n+")
    private val OFFERS = Regex("\\b(?:(?:any|some)thing else|what else|(?:any|anything) more|help you|want me to|like me to|need me to|shall i|should i|can i|could i|add)\\b|\\b(?:too|as well)\\?")
    private const val MAX_WORDS = 8
    private const val MAX_CHANGE_WORDS = 12

    private fun plain(text: String): String = text.lowercase().replace('\u2019', '\'').trim()

    private fun body(text: String): String = plain(text).trimEnd('.', '!', '?', ' ').replace(LEAD, "").replace(TAIL, "").trim()

    /** [text] joins something to what came before, and is no sentence. */
    fun isMore(text: String): Boolean = body(text).let { (OPENS.containsMatchIn(it) || CLOSES.containsMatchIn(it)) && isPhrase(text) }

    /** [text] changes or repeats what was just done: "make it 8", "cancel the pasta one", "can you put butter on there too?" */
    fun isChange(text: String): Boolean = body(text).let { CHANGE.containsMatchIn(it) && it.split(' ').size <= MAX_CHANGE_WORDS && !ABOUT_ME.containsMatchIn(it) }

    /** [text] is only a few words with no subject or verb: "eggs", "and two litres of milk too". In doubt it is a sentence. */
    fun isPhrase(text: String): Boolean {
        val rest = body(text).replace(OPENS, "").replace(CLOSES, "")
        if (STATE.containsMatchIn(rest) || CONTRACTION.containsMatchIn(rest) || DOING.containsMatchIn(rest)) return false
        val words = WORD.findAll(rest).map { it.value }.toList()
        return words.size in 1..MAX_WORDS && words.none { it in CLAUSE_WORDS || it in AskedFact.VERBS } && words.indices.none { isVerbAt(words, it) }
    }

    /** "Hemi lives in Gisborne", "mum hates coriander". Not "and some soft drinks". */
    private fun isVerbAt(words: List<String>, at: Int): Boolean =
        at in 1 until words.size - 1 && words[at].endsWith("s") && isVerb(words[at])

    internal fun isVerb(word: String): Boolean = word in AskedFact.VERBS || word.removeSuffix("s") in AskedFact.VERBS || word.removeSuffix("es") in AskedFact.VERBS

    /** "And Ruby lost a tooth", of a [memory] about Ruby: a sentence, whatever its verb is. Not "and bananas". */
    internal fun startsWithPerson(text: String, memory: String): Boolean {
        val words = SavedMemoryText.words(body(text).replace(OPENS, ""))
        if (words.size < 3 || words[1].norm == "and" || words[1].norm == "or") return false
        val about = SavedMemoryText.words(memory)
        val relation = SavedMemoryText.relation(words[0].norm)
        return about.any { it.capital && it.norm == words[0].norm } || (relation != null && about.any { word -> SavedMemoryText.relation(word.norm)?.let { SavedMemoryText.fits(it, relation) } == true })
    }

    /** What Jandal asked in [reply], which a few words can answer: "Any allergies I should know about?", "Eggs." Not "Anything else?" */
    fun question(reply: String?): String? = reply?.split(SENTENCE)?.map { it.trim() }
        ?.filter { it.endsWith("?") && !OFFERS.containsMatchIn(plain(it)) }?.joinToString(" ")?.ifEmpty { null }

    /** [a] and [b] have a word or a number in common, other than a small one. */
    fun sharesWord(a: String, b: String): Boolean {
        val words = SavedMemoryText.words(a)
        val others = SavedMemoryText.words(b)
        val stems = others.filter { it.norm !in SavedMemoryText.SMALL }.map { SavedMemoryText.stem(it.norm) }
        val numbers = SavedMemoryText.numbers(others)
        return words.any { word -> word.norm !in SavedMemoryText.SMALL && stems.any { SavedMemoryText.sameStem(it, SavedMemoryText.stem(word.norm)) } } ||
            SavedMemoryText.numbers(words).any { it in numbers }
    }
}

/** A message of the user from before this turn. [ranAction]: the app or a tool did something for it, other than keep a fact. */
internal class EarlierMessage(val text: String, val ranAction: Boolean)

/**
 * A second look at a memory that [SavedMemoryGrounding] supports (#3422). It compares the memory with the whole chat, and one shared word is
 * enough for a short fact. So "And eggs too", said of a shopping list, supported "Nick is allergic to shellfish and eggs", where the
 * allergy came from an older memory. The memory is saved unless one of two things shows that the model made it up:
 *
 * 1. The turn is a few words that go on with an action, it answers no question of Jandal's, and the memory says more than those words.
 * 2. The memory joins a fact that only an older memory has to what was said.
 *
 * There is no list of what a fact looks like: people tell them in too many ways. In doubt it is saved.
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
    private val question: String? = MoreOfTheSame.question(reply)

    fun carries(content: String, older: List<String>): Boolean = when {
        SaveRequest.isOnlyAsk(turn) || (reply != null && UnaskedSecrets.wantsKept(turn, reply) == true) -> true
        SavedMemoryGrounding(content, listOf(turn), userName).saysNothingMore -> true
        joinsOlderFact(content, older) -> false
        else -> isConfirmed || SaveMemorySkill.asksToKeep(turn) || SaveRequest.isAsked(turn, reply) || !goesOnWithAction(content, older)
    }

    /** "And eggs too", also after another one that nothing was done for. */
    private fun goesOnWithAction(content: String, older: List<String>): Boolean {
        if (question != null || earlier.dropLastWhile { MoreOfTheSame.isMore(it.text) && !it.ranAction }.lastOrNull()?.ranAction != true) return false
        if (!MoreOfTheSame.isPhrase(turn) || MoreOfTheSame.startsWithPerson(turn, content)) return false
        if (MoreOfTheSame.isMore(turn)) return true
        // "Eggs" alone joins nothing, and neither does "strictly kosher". Then the added words must be those of an older memory.
        return !MoreOfTheSame.isChange(turn) && SavedMemoryGrounding(content, listOf(turn), userName).unsaidWords.any { word -> !MoreOfTheSame.isVerb(word) && older.any { MoreOfTheSame.sharesWord(word, it) } }
    }

    /**
     * [content] joins ("shellfish and eggs") words that nobody said here and that stand in one older memory. One such word alone is a fair
     * rewording: "eggs make my throat swell up" is an allergy. So is the joining when the user says that something is not for them.
     */
    private fun joinsOlderFact(content: String, older: List<String>): Boolean {
        if (question != null || speaksOfMore()) return false
        val grounding = SavedMemoryGrounding(content, said, userName)
        val unsaid = grounding.unsaidWords.associateWith(SavedMemoryText::stem)
        if (unsaid.size < 2) return false
        return older.asSequence().flatMap { SavedMemoryText.sentences(it) }.any { sentence ->
            val stems = sentence.map { SavedMemoryText.stem(it.norm) }
            val known = unsaid.filterValues { stem -> stems.any { SavedMemoryText.sameStem(it, stem) } }.keys
            known.size >= 2 && grounding.joins(known)
        }
    }

    /** "I can't eat eggs either", "eggs make me sick too": the user's own sentence allows for what is known already. */
    private fun speaksOfMore(): Boolean {
        val isPhrase = MoreOfTheSame.isPhrase(turn)
        val text = plain(if (isPhrase) earlier.lastOrNull()?.takeIf { !it.ranAction }?.text.orEmpty() else turn)
        if (text.isEmpty() || MoreOfTheSame.isChange(text) || text.endsWith("?") || SaveThat.holdsNoFact(text) || (AskedFact.isCommand(text) && !SaveThat.mayState(text))) return false
        return NOT_FOR_ME.containsMatchIn(text) || (!isPhrase && ALSO.containsMatchIn(text))
    }

    private companion object {
        fun plain(text: String) = text.lowercase().replace('\u2019', '\'').trim()
        val NOT_FOR_ME = Regex(
            "\\b(?:can't|cant|cannot|don't|dont|never|not|no|avoid\\p{L}*|off|same|sick|ill|crook|poorly|funny|numb|tingl\\p{L}*|vomit\\p{L}*|throw up|threw up|chunder\\p{L}*|react\\p{L}*|hives|rash|itch\\p{L}*|swell\\p{L}*|swollen|allerg\\p{L}*|\\p{L}*intoleran\\p{L}*)\\b|\\b(?:make|makes|made|give|gives|gave|do|does|upset|upsets)\\b.{0,20}\\b(?:me|my)\\b|\\bmy (?:throat|face|lips|mouth|tongue|skin|eyes|stomach|tummy|guts)\\b|\\b(?:doctor|gp|dietitian|dietician)\\b",
        )
        val ALSO = Regex("\\b(?:too|also|either|neither|as well)\\b")
    }
}
