package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.ContactLookupRecovery
import com.kernel.ai.core.skills.natives.KeepRequest.Target

/**
 * The fact in a message that asks to keep it: "my sister is allergic to nuts, keep that in mind" (#3135). Used when the model did not
 * save it. It is the user's own statement and needs its own subject: I, we, "my sister", "the bins" or a name. "She", "he", "it" and
 * "they" are never worked out: a wrong fact about a person is worse than "that isn't saved".
 */
internal object AskedFact {

    sealed interface Reading {
        /** The message does not ask Jandal to keep a fact. */
        data object NotAsked : Reading

        /** It asks, but there is no clear fact. [text] is what was read. [needsName]: it is about "she" or "it". */
        data class Unclear(val text: String = "", val needsName: Boolean = false) : Reading

        /** "Save that" and nothing else: the fact is the message before. */
        data object Before : Reading
        data class Fact(val text: String) : Reading
    }

    // Checked on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
    private val SENTENCE = Regex("(?<=[.!?])\\s+|\\n+")
    private val JOKE = Regex("\\b(?:lol|haha|hahaha|hehe|jk|lmao|rofl|(?:just|only) (?:kidding|joking))\\b|[😂🤣😜😉]", RegexOption.IGNORE_CASE)
    private val MADE_UP = Regex("\\b(?:imagine|pretend|suppose|supposing|what if|let's say|hypothetically|role ?-?play|as if|in (?:my|the|this|a) (?:story|game|dream|novel))\\b", RegexOption.IGNORE_CASE)
    private const val START = "^(?:(?:ok|okay|hey|jandal|so|now|and|also|please|let's|can you|could you|will you),? ){0,3}"
    private val PRETEND = Regex("$START(?:imagine|pretend|suppose|role ?-?play|act (?:as|like))\\b", RegexOption.IGNORE_CASE)

    /** The words to keep are for someone else: "Text Mum don't forget I'm late". */
    private val COMMAND = Regex("$START(?:text|message|email|e-mail|tell|send|call|ring|write|reply|remind|ask|let|add|put|set|start|turn|open|create|draft|post|translate|say|play)\\b", RegexOption.IGNORE_CASE)
    private val TITLE = Regex("\\b(?:is|was) (?:a|an|the|my|one|such)\\b.*\\b(?:film|movie|song|book|novel|album|show|series|track|band|musical|poem|game)\\b", RegexOption.IGNORE_CASE)
    private val NOT_A_STATEMENT = Regex(
        "\\?|\\b(?:you|your|please|let's)\\b|^i (?:wonder|guess|hope|wish|think|doubt)\\b|\\bi mean\\b|[,;] (?:what|how|can|could|do|does|is|are|where|when|who|why|which|should)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val AT_START = listOf(
        "hey jandal", "hi jandal", "jandal", "btw", "by the way", "fyi", "just so you know", "oh", "ok", "okay", "so", "well", "actually", "also", "and", "but", "yeah", "yes", "sorry", "thanks", "because", "cos",
        "the fact that", "that", "please", "pls", "for me",
    )
    private val AT_END = listOf(
        "so", "and", "also", "but", "then", "please", "pls", "plz", "just", "ok", "okay", "jandal", "can you", "could you", "will you", "would you", "i'd like you to", "i want you to", "i need you to", "you should", "you must",
        "you need to", "thanks", "thank you", "cheers", "eh", "mate", "for me",
    )
    private const val EDGE = " \t,;:.!-\u2013\u2014"

    fun read(message: String): Reading {
        val text = message.replace('\u2019', '\'').trim()
        if (text.length > MAX_LENGTH) {
            // Too long to be sure what is meant, but a request at either end is still answered honestly.
            return if (listOf(text.take(EDGE_LENGTH), text.takeLast(EDGE_LENGTH)).any { KeepRequest.find(it) != null }) Reading.Unclear() else Reading.NotAsked
        }
        val sentences = text.split(SENTENCE).filter { it.isNotBlank() }
        val at = sentences.indexOfFirst { KeepRequest.find(it) != null }
        val ask = sentences.getOrNull(at)?.let(KeepRequest::find) ?: return Reading.NotAsked
        if (PRETEND.containsMatchIn(text) || MADE_UP.containsMatchIn(sentences[at]) || isForSomeoneElse(ask.before.orEmpty())) return Reading.NotAsked
        if (JOKE.containsMatchIn(text)) return Reading.Unclear()
        val before = clean(ask.before ?: return Reading.Unclear())
        val after = clean(THIS.replace(ask.after ?: return Reading.Unclear(), "").trimEnd('?', ' '))
        val next = sentences.getOrNull(at + 1)?.let(::clean).orEmpty()
        return when {
            ask.target == Target.OPEN && after.isNotEmpty() -> when {
                // "Remember the soup you made?" and "Remember Me is a great song" ask for nothing.
                TITLE.containsMatchIn(after) && (after.first() in "MO" || after.substringAfter(' ').first().isUpperCase() || !OWN.containsMatchIn(after)) -> Reading.NotAsked
                !isClear(after) && ('?' in sentences[at] || NOT_A_STATEMENT.containsMatchIn(after)) -> Reading.NotAsked
                else -> fact(after)
            }
            before.isNotEmpty() -> fact(withoutCommand(before))
            at > 0 -> fact(clean(sentences[at - 1]))
            isClear(after) -> fact(after)
            // "Save this: ..." and "Remember this. ..."
            isClear(next) || ask.target == Target.OPEN -> fact(next)
            else -> Reading.Before
        }
    }

    /** "I'm vegan" in "set a timer, I'm vegan", and the unclear "nut allergy" in "set a timer, nut allergy". */
    private fun withoutCommand(text: String): String {
        if (!COMMAND.containsMatchIn(text)) return text
        val rest = NEXT_CLAUSE.findAll(text).map { clean(text.substring(it.range.last + 1)) }.toList()
        return rest.firstOrNull { isClear(it) || PRONOUN.containsMatchIn(it) } ?: rest.firstOrNull(::saysMore) ?: text
    }

    /** Not a second command, "the heater" or "eight thirty": those belong to the action. */
    private fun saysMore(text: String): Boolean {
        if (COMMAND.containsMatchIn(text)) return false
        val words = SavedMemoryText.words(text)
        val own = words.filter { it.norm !in SavedMemoryText.SMALL && it.norm !in SavedMemoryText.DATES && it.norm !in CLOCK && SavedMemoryText.numbers(listOf(it)).isEmpty() }
        return own.size > 1 || (own.isNotEmpty() && words.any { it.norm in BE })
    }

    /** Words that only ask for an action: "set an alarm", with no fact in them. */
    fun isCommand(text: String) = COMMAND.containsMatchIn(text)

    /** "Add milk and remember that I'm vegan" is a request of its own. */
    private fun isForSomeoneElse(before: String) = COMMAND.containsMatchIn(before) && ',' !in before && !before.trim().endsWith(" and", ignoreCase = true)

    /** The fact in [statement], the message before. A thing is not clear there: only its own message says that it is to be kept. */
    fun own(statement: String): Reading = clean(statement).let { if (isFact(it)) fact(it) else Reading.Unclear() }

    private fun isClear(text: String) = isFact(text) || isThing(text)

    private fun fact(text: String): Reading {
        if (!isClear(text)) return Reading.Unclear(text, needsName = PRONOUN.containsMatchIn(text))
        // The name goes in for "I" later, but not for "I've". The save tool takes "this" for something in the chat.
        val whole = I_SHORT.replace(text) { if (it.value.endsWith("e", ignoreCase = true)) "I have" else "I will" }.replace(THIS_THING, "The ")
        return Reading.Fact(whole.replaceFirstChar(Char::uppercase))
    }

    /** [text] without the polite and joining words at its ends. */
    private fun clean(text: String): String {
        var left = text
        while (true) {
            left = left.trim { it in EDGE }
            val start = AT_START.firstOrNull { left.startsWith(it, ignoreCase = true) && left.getOrNull(it.length)?.let { c -> c in EDGE } != false }
            val end = AT_END.firstOrNull { left.endsWith(it, ignoreCase = true) && left.getOrNull(left.length - it.length - 1)?.let { c -> c in EDGE } != false }
            left = if (start != null) left.drop(start.length) else if (end != null) left.dropLast(end.length) else return left
        }
    }

    // Is it a fact with a subject of its own?

    private val OWN = Regex("^(?:i|we|my|our)\\b", RegexOption.IGNORE_CASE)
    private val PRONOUN = Regex("\\b(?:she|he|it|they|her|his|him|its|their|them)\\b", RegexOption.IGNORE_CASE)
    private val THIS = Regex("^\\s*(?:this|these|it)\\s*[,:]", RegexOption.IGNORE_CASE)
    private val THIS_THING = Regex("^this ", RegexOption.IGNORE_CASE)
    private val NEXT_CLAUSE = Regex(", | (?:and|then|also|but) ", RegexOption.IGNORE_CASE)
    private val I_SHORT = Regex("^i'(?:ve|ll)\\b", RegexOption.IGNORE_CASE)
    private val CONTRACTED = Regex("(?:i|we)'(?:m|re|ve|ll|d)")
    private val ADVERBS = setOf("really", "always", "never", "also", "only", "just", "usually", "often", "still", "both")
    private val TIMES = setOf("week", "weekend", "month", "year", "morning", "afternoon", "evening", "summer", "winter", "autumn", "spring") + SavedMemoryText.DATES
    private val CLOCK = setOf("half", "past", "quarter", "o'clock", "noon", "midnight", "second", "seconds", "minute", "minutes", "hour", "hours")
    private val VERBS = setOf(
        "is", "isn't", "are", "aren't", "was", "wasn't", "were", "am", "has", "hasn't", "have", "haven't", "had", "can", "can't", "cannot", "will", "won't", "does", "doesn't", "do", "don't", "didn't", "would", "must", "might",
        "like", "love", "hate", "prefer", "enjoy", "eat", "drink", "live", "work", "play", "own", "drive", "park", "take", "use", "keep", "store", "sleep", "study", "run", "speak", "wear", "collect", "grow", "go", "need", "want",
        "get", "got", "finish", "start", "leave", "left", "meet", "met", "teach", "coach", "volunteer", "walk", "came", "went", "ride", "swim", "sing", "cook", "bake", "read", "cycle", "follow", "support",
    )

    /** First words with a capital that are no name: "Sounds like rain", "Always use oat milk". */
    private val NOT_A_NAME = setOf(
        "always", "never", "only", "someone", "somebody", "everyone", "everybody", "nobody", "people", "something", "nothing", "everything", "sounds", "looks", "seems", "feels", "makes", "depends", "good", "great", "nice", "cool",
        "set", "play", "call", "text", "send", "open", "turn", "add", "tell", "show", "give", "find", "make", "search", "remind", "start", "stop", "book", "order", "write", "cook", "keep", "put", "let", "get", "check", "read",
        "help", "try", "use", "go", "look", "buy", "take", "wake", "cancel", "ask", "invite", "how", "why", "whose", "here", "jandal", "having", "remember", "don't", "what's", "who's", "how's", "where's", "that's", "there's",
    )

    private fun words(text: String) = text.split(' ', '\t').map { it.trim { c -> c in EDGE || c == '"' || c == '(' || c == ')' } }.filter { it.isNotEmpty() }

    private fun isFact(text: String): Boolean {
        if (NOT_A_STATEMENT.containsMatchIn(text)) return false
        val raw = words(text)
        val words = raw.map { it.lowercase() }
        val first = words.firstOrNull() ?: return false
        if (pointsElsewhere(raw, words)) return false
        fun isVerbAt(i: Int) = i < words.size - 1 && (words[i] in VERBS || (SavedMemoryText.looksLikeVerb(words[i]) && words[i + 1] !in setOf("for", "of", "and")))
        fun isVerbFrom(i: Int) = isVerbAt(i) || (words.getOrNull(i) in ADVERBS && isVerbAt(i + 1))
        return when {
            CONTRACTED.matches(first) -> words.size > 1
            first in setOf("i", "we") -> isVerbFrom(1)
            first == "my" || first == "our" -> (2..MAX_SUBJECT).any { isVerbAt(it) && words[it - 1] !in setOf("and", "or", "with", "for", "of", "to") }
            else -> nameEnd(raw).let { end -> end > 0 && (isVerbFrom(end) || (raw[end - 1].endsWith("'s") && (end + 1..end + 3).any(::isVerbAt))) }
        }
    }

    // What a thing does, without a final "s": "goes", "closes".
    private val THING_VERBS = setOf(
        "close", "open", "leave", "run", "start", "finish", "end", "need", "take", "cost", "work", "go", "come", "stick", "leak", "belong", "live", "turn", "keep", "get", "make", "say", "stop", "shut", "smell", "sound", "hold", "use",
        "expire", "arrive", "depart", "move", "sit", "stay", "fit", "hang", "face", "flood", "jam", "squeak", "meet", "sleep", "want", "hate", "like", "love", "prefer", "eat", "bite", "bark", "said", "broke", "went", "came", "got", "left",
    )
    private val BE = setOf("is", "isn't", "are", "aren't", "was", "wasn't", "were", "has", "hasn't", "have", "haven't", "had", "can", "can't", "will", "won't", "does", "doesn't", "do", "don't", "didn't", "must", "should", "shouldn't")

    /** Subjects that only the chat can explain: "the other one is mine", "this recipe is great". */
    private val POINTS = setOf(
        "one", "ones", "other", "others", "same", "thing", "things", "stuff", "rest", "first", "last", "latter", "former", "above", "answer", "recipe", "song", "film", "movie", "video", "article", "photo", "picture", "chat",
        "conversation", "message", "idea", "point", "problem", "question", "too", "another", "both", "which", "whichever", "whoever", "whatever", "most", "many", "more", "less", "few", "yours", "even", "however", "unfortunately", "saying",
    )

    /** "The bins go out on Tuesday" and "bin day is Tuesday" have a subject and a verb. "The red one is mine" does not say what it is. */
    private fun isThing(text: String): Boolean {
        if (NOT_A_STATEMENT.containsMatchIn(text) || TITLE.containsMatchIn(text)) return false
        val raw = words(text)
        val words = raw.map { it.lowercase() }
        val isLed = words.firstOrNull() in setOf("the", "this", "our")
        val head = if (isLed) 1 else 0
        val verb = (head + 1..head + MAX_SUBJECT).firstOrNull { i ->
            i < words.size - 1 && (words[i] in BE || words[i] in THING_VERBS || words[i].removeSuffix("s") in THING_VERBS || words[i].removeSuffix("es") in THING_VERBS || (words[i].length > 4 && words[i].endsWith("ed")))
        } ?: return false
        val subject = words.subList(head, verb)
        return subject.none { it in POINTS } && !(words[0] == "this" && subject.last() in TIMES) && (isLed || subject.size <= 3) &&
            subject.first().let { it !in SavedMemoryText.SMALL && it !in SavedMemoryText.DATES && it !in NOT_A_NAME } &&
            !pointsElsewhere(raw.drop(head), words.drop(head))
    }

    /** The number of words in the name or names that [raw] starts with: "Rosalind", "Rosalind Reid", "Rosalind and Corin". */
    private fun nameEnd(raw: List<String>): Int {
        fun isName(i: Int) = raw.getOrNull(i)?.let { w -> w.first().isUpperCase() && w.lowercase().removeSuffix("'s").let { it !in SavedMemoryText.SMALL && it !in SavedMemoryText.DATES && it !in NOT_A_NAME } } == true
        var end = 0
        while (isName(end) || (end > 0 && raw.getOrNull(end) == "and" && isName(end + 1))) if (raw[end++].endsWith("'s")) break
        return end
    }

    /** "I owe her money", "I work there" and "my boss gave it to me" need the chat to be understood. "My sister sold her car" does not. */
    private fun pointsElsewhere(raw: List<String>, words: List<String>): Boolean = words.indices.any { i ->
        // "She'll" and "it's" too.
        when (words[i].substringBefore("'")) {
            "it", "they", "them", "there", "here" -> true
            "this", "these", "those" -> words.getOrNull(i + 1) !in TIMES
            "that" -> i == words.size - 1 || words[i] != "that"
            "her", "his", "him", "hers", "she", "he", "their" -> if (isBare(words, i)) !hasPersonBefore(raw, words, i) else
                (0 until i).none { words[it] == "my" || words[it] == "our" || (raw[it].first().isUpperCase() && words[it].substringBefore("'") != "i" && words[it] !in SavedMemoryText.SMALL) }
            else -> false
        }
    }

    /** "With her", "for him", "is hers": no noun follows, as in "her car". */
    private fun isBare(words: List<String>, i: Int): Boolean = when (words[i]) {
        "him", "hers" -> true
        "her", "his" -> words.getOrNull(i + 1).let { it == null || it in SavedMemoryText.SMALL || it in SavedMemoryText.DATES || it in AFTER_BARE }
        else -> false
    }

    /**
     * Someone that a bare "her" at [i] can be: "my sister" or a name. "My keys are with her" has nobody (#3135). "Passport is with her" has
     * neither: the subject of a clause is not its own "her", so a name needs another clause or person after it, or an "'s".
     */
    private fun hasPersonBefore(raw: List<String>, words: List<String>, i: Int): Boolean = (0 until i).any { at ->
        val word = words[at].removeSuffix("'s")
        val isMine = (0 until at).any { words[it] == "my" || words[it] == "our" }
        fun isName(j: Int) = raw[j].first().isUpperCase() && words[j].substringBefore("'") != "i" && words[j] !in SavedMemoryText.SMALL && words[j] !in SavedMemoryText.DATES
        (isMine && (ContactLookupRecovery.relationshipWordOf(word) != null || word in PEOPLE)) ||
            (isName(at) && (words[at].endsWith("'s") || (at + 1 until i).any { words[it].substringBefore("'") in NEW_CLAUSE || isName(it) }))
    }

    private val AFTER_BARE = setOf("until", "till", "tonight", "every", "again", "during", "since", "next", "back", "instead")
    private val NEW_CLAUSE = setOf("i", "me", "we", "us", "my", "our", "when", "if", "that", "who", "because", "so", "while")

    /** People and pets that are no relationship word of [ContactLookupRecovery]. */
    private val PEOPLE = setOf(
        "friend", "mate", "bestie", "neighbour", "neighbor", "housemate", "ex", "gran", "nanna", "stepmum", "stepdad", "kid", "child", "baby", "toddler", "girl", "boy", "grandson", "granddaughter", "teacher", "coach", "tutor",
        "doctor", "dentist", "nurse", "therapist", "landlord", "landlady", "tenant", "babysitter", "student", "client", "dog", "puppy", "cat", "kitten", "horse", "pony", "pet",
    )

    private const val MAX_LENGTH = 1_000
    private const val EDGE_LENGTH = 200
    private const val MAX_SUBJECT = 6
}
