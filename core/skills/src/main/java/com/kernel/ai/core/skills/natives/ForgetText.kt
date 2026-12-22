package com.kernel.ai.core.skills.natives

/**
 * One text (a request, a memory, a chat sentence, a summary) split once into the words the forget matchers compare
 * (#2954). Everything is computed on first use, so a text that is only counted costs little.
 */
internal class ForgetText(val text: String) {

    /** [key] is the stem, with every naming word ("called", "named", "name") as one word. [part] is its clause. */
    private class Word(val raw: String, val part: Int) {
        val stem = stem(raw)
        val key = if (stem in NAMING) NAME else stem
        val isStop = raw in STOP_WORDS
    }

    private val words: List<Word> by lazy(LazyThreadSafetyMode.NONE) {
        var part = 0
        buildList {
            for (chunk in normalise(text).split(PART_MARKS)) {
                part++
                for (raw in chunk.split(NON_WORD)) {
                    if (raw.isEmpty()) continue
                    if (raw in PART_WORDS) part++
                    add(Word(raw, part))
                }
            }
        }
    }

    /** The stems of the meaningful words, in order. */
    val tokens: List<String> by lazy(LazyThreadSafetyMode.NONE) { words.filter { !it.isStop }.map { it.stem } }

    /** The words that say something: no naming, "user" or "own" words. May be empty. */
    val bare: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
        words.filter { !it.isStop && it.stem !in FILLERS }.mapTo(LinkedHashSet()) { it.stem }
    }

    /** [bare], or every meaningful word when nothing else is left. */
    val content: Set<String> by lazy(LazyThreadSafetyMode.NONE) { bare.ifEmpty { tokens.toSet() } }

    /** [bare] plus one word for naming: "my cat's name" is {cat, name}, not just {cat}. */
    private val withNaming: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
        words.filter { !it.isStop && (it.key == NAME || it.stem !in FILLERS) }.mapTo(LinkedHashSet()) { it.key }
    }

    /**
     * Which words a request is compared by. Dropping a naming word is safe only while two other words are left; with
     * one left ("my cat's name"), the naming word stays and must be found too.
     */
    enum class Basis { CONTENT, NAMING }

    val basis: Basis by lazy(LazyThreadSafetyMode.NONE) {
        if (bare.size < 2 && NAME in withNaming) Basis.NAMING else Basis.CONTENT
    }

    fun on(basis: Basis): Set<String> = if (basis == Basis.NAMING) withNaming else content

    /** "Don't forget ..." is a reminder, not a negated fact (#2939), so "dont" before "forget" does not count. */
    private fun isNegation(i: Int): Boolean =
        words[i].raw in NEGATION && !(words[i].raw == "dont" && words.getOrNull(i + 1)?.raw == "forget")

    /** True when a negation is anywhere in the text. */
    val hasNegation: Boolean by lazy(LazyThreadSafetyMode.NONE) { words.indices.any(::isNegation) }

    /**
     * True when the words picked by [matched] are negated (#2954). The one rule for both sides of every comparison:
     * - a negation before the last matched word negates it ("not allergic to nuts");
     * - a negation that ends its clause negates the clause before it ("allergic to nuts no longer", "coffee isn't for me");
     * - a negation followed by another word is about that word ("allergic to nuts, not shellfish", "so no satay").
     * The user is not such a word: "coffee isn't for the user", or "for" one of [userName], is "coffee isn't for me".
     */
    fun negates(userName: Set<String>, matched: (String) -> Boolean): Boolean {
        if (!hasNegation) return false
        val isMatched = words.map { !it.isStop && (matched(it.stem) || matched(it.key)) }
        val last = isMatched.lastIndexOf(true)
        if (last < 0) return hasNegation
        return words.indices.any { i -> isNegation(i) && (i < last || endsItsClause(i, isMatched, userName)) }
    }

    private fun endsItsClause(i: Int, isMatched: List<Boolean>, userName: Set<String>): Boolean {
        val part = words[i].part
        val after = (i + 1 until words.size).map { words[it] }.takeWhile { it.part == part }
        if (after.any { !it.isStop && it.raw !in NO_MORE && it.stem !in IDENTITY && it.stem !in userName }) return false
        // "..., isn't it" asks for agreement; it does not negate.
        if (words[i].raw in CONTRACTIONS && after.size == 1 && after[0].raw in TAG_SUBJECTS) return false
        val before = (0 until i).filter { words[it].part == part }
        if (before.any { isMatched[it] }) return true
        // "..., but not any more" is a clause with nothing else in it, so it is about what came before.
        val clause = words.filter { it.part == part }
        return clause.any { it.raw in NO_MORE } && clause.all { it.isStop || it.raw in NO_MORE || it.raw in PART_WORDS }
    }

    /** "I have a boat", "I own a boat", "I've got a boat": the request says that the user has the thing. */
    val saysIHave: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        words.zipWithNext().any { (a, b) -> (a.raw in FIRST_PERSON && b.raw in HAVING) || (a.raw in I_HAVE && b.raw == "got") }
    }

    /** The text says that someone has a thing: "User has a boat", "Nick's boat". */
    val saysHas: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        words.any { it.raw in HAVING || it.raw == "my" || it.raw == "our" } || POSSESSIVE.containsMatchIn(text)
    }

    /** The request is about the user's own name: "my name is Nick", "I'm called Nick", or nothing but the name. */
    fun isAboutMyName(userName: Set<String>): Boolean =
        MY_NAME.containsMatchIn(text) || (bare.isNotEmpty() && (bare - userName).isEmpty())

    /**
     * The text gives the user's name: a naming word directly after the user ("User's name is", "Nick is called"), or
     * directly before the name. "Nick's fish is called Bubbles" names the fish.
     */
    fun givesUserName(userName: Set<String>): Boolean {
        val said = words.withIndex().filter { (_, w) -> !w.isStop }
        return said.indices.any { n ->
            val (at, word) = said[n]
            if (word.key != NAME) return@any false
            val before = said.getOrNull(n - 1)?.value?.stem
            val isUser = before == null || before in IDENTITY || before in userName
            val next = words.getOrNull(at + 1)?.raw
            val isStated = next == null || next == "is" || next == "was" || word.stem in NAMING_VERBS ||
                said.getOrNull(n + 1)?.value?.stem in userName
            (isUser || before in ForgetSummaryMatcher.GENERIC) && isStated
        }
    }

    /**
     * True when this profile clause states [fact] about the same person (#2954): every word of the fact, the same
     * negation, and the user, or a person or thing the fact names, as the subject before the first of those words.
     */
    fun statesAsProfile(fact: ForgetText, userName: Set<String>): Boolean {
        val wanted = (fact.on(fact.basis) - userName).ifEmpty { return fact.isAboutMyName(userName) && givesUserName(userName) }
        val own = on(fact.basis)
        if (!wanted.all { w -> own.any { sameWord(w, it) } }) return false
        fun isWanted(word: String) = wanted.any { sameWord(it, word) }
        if (negates(userName, ::isWanted) != fact.negates(userName) { f -> f in wanted }) return false
        val spoken = text.replace('’', '\'').lowercase().split(SPOKEN_GAP).filter { it.isNotEmpty() }
        fun keyOf(word: String) = Word(word.removeSuffix("'s").replace("'", ""), 0)
        val first = spoken.indexOfFirst { w -> keyOf(w).let { !it.isStop && (isWanted(it.stem) || isWanted(it.key)) } }
        if (first < 0) return false
        val at = (first downTo 0).firstOrNull { isSubject(spoken[it]) }
            // No subject: a note such as "Allergic to nuts". It must open with the fact.
            ?: return spoken.take(first).all { w -> keyOf(w).let { it.isStop || it.stem in FILLERS || it.stem in userName } }
        val subject = spoken[at]
        val owner = keyOf(subject).stem
        return when {
            subject.endsWith("'s") && subject !in PRONOUN_IS -> {
                val known = owner in IDENTITY || owner in userName || isWanted(owner) || userName.isEmpty()
                known && (at == first || ownsWanted(spoken, at, first, ::isWanted))
            }
            subject == "my" || subject == "our" -> ownsWanted(spoken, at, first, ::isWanted)
            else -> subject.substringBefore('\'') in FIRST_PERSON || owner in IDENTITY || owner in userName
        }
    }

    /** "my fish", "my pet fish": the owned thing is a word of the fact. "my mum lives in Dunedin" is about the mum. */
    private fun ownsWanted(spoken: List<String>, at: Int, first: Int, isWanted: (String) -> Boolean): Boolean {
        val word = stem(spoken[first].removeSuffix("'s").replace("'", ""))
        return first == at + 1 || (first == at + 2 && isWanted(word) && word !in ForgetSummaryMatcher.GENERIC)
    }

    private fun isSubject(word: String): Boolean =
        word.substringBefore('\'') in SUBJECT_WORDS || word.endsWith("'s") || stem(word) in IDENTITY

    companion object {
        const val NAME = "name"
        private val NAMING = setOf("called", "call", "name", "named")
        private val NAMING_VERBS = setOf("called", "call", "named")
        private val IDENTITY = setOf("user", "speaker")
        private val FILLERS = NAMING + IDENTITY + setOf("got", "ive", "own")

        val NEGATION =
            setOf("not", "no", "never", "dont", "doesnt", "isnt", "arent", "cant", "wont", "didnt", "longer")
        private val CONTRACTIONS = setOf("dont", "doesnt", "isnt", "arent", "cant", "wont", "didnt")
        private val NO_MORE = setOf("any", "more", "anymore", "longer")
        private val TAG_SUBJECTS = setOf("i", "it", "he", "she", "they", "we", "you")
        private val PART_WORDS = setOf("but", "and", "so", "because", "although", "though")
        private val FIRST_PERSON = setOf("i", "we")
        private val I_HAVE = setOf("ive", "weve")
        private val HAVING = setOf("have", "has", "had", "own", "owns", "owned", "got")
        private val SUBJECT_WORDS = setOf("i", "we", "my", "our", "he", "she", "they", "his", "her", "their", "who", "whose")
        private val PRONOUN_IS = setOf("he's", "she's", "it's", "that's", "who's", "there's")

        val STOP_WORDS = setOf(
            "a", "about", "am", "an", "and", "are", "as", "at", "be", "been", "by", "did", "do", "for", "from", "had", "has",
            "have", "he", "her", "his", "i", "im", "if", "in", "is", "it", "its", "just", "me", "my", "of", "on", "or",
            "our", "she", "so", "said", "that", "the", "their", "they", "this", "to", "us", "was", "we", "what", "with",
            "you", "your", "please", "thanks", "thank", "ok", "okay", "now", "forget", "jandal", "kia", "ora",
        ) + NEGATION

        private const val MIN_PREFIX = 6

        // All of these run on the phone's ICU engine too: ForgetTextDeviceTest.
        private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
        private val PART_MARKS = Regex("[,;:()\\u2013\\u2014]+")
        private val SPOKEN_GAP = Regex("[^\\p{L}\\p{N}']+")
        private val POSSESSIVE = Regex("\\p{L}['\\u2019]s\\b")
        private val MY_NAME = Regex(
            "\\bmy name(?:['\\u2019]s\\b|\\s+is\\b|\\s+was\\b|\\s*[.!?]?\\s*$)|\\b(?:i['\\u2019]?m|i am) called\\b",
            RegexOption.IGNORE_CASE,
        )

        private fun normalise(text: String): String =
            text.replace('’', '\'').lowercase().replace("'s", "").replace("'", "")

        fun stem(word: String): String = if (word.length > 3 && word.endsWith("s")) word.dropLast(1) else word

        /** Equal, or both all letters with the same first six ("allergic", "allergy"). */
        fun sameWord(a: String, b: String): Boolean {
            if (a == b) return true
            if (a.length < MIN_PREFIX || b.length < MIN_PREFIX || !a.regionMatches(0, b, 0, MIN_PREFIX)) return false
            return a.all(Char::isLetter) && b.all(Char::isLetter)
        }

        /** Shared words as a share of all the words of both sides. */
        fun similarity(a: Set<String>, b: Set<String>): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val shared = a.count { w -> b.any { sameWord(w, it) } }
            return shared.toDouble() / (a.size + b.size - shared).coerceAtLeast(1)
        }
    }
}
