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
     * The text gives the user's name: "User's name is", "Nick is called", "my name is", "call me". "Nick's fish is called
     * Bubbles" names the fish, "her name is" someone else, and "call Hana" nobody. With [value], those words come next.
     */
    fun givesUserName(userName: Set<String>, value: Set<String> = emptySet()): Boolean {
        val said = words.withIndex().filter { (_, w) -> !w.isStop && w.stem !in NAME_KINDS }
        return said.indices.any { n ->
            val (at, word) = said[n]
            if (word.key != NAME) return@any false
            val before = said.getOrNull(n - 1)?.value?.stem
            val next = words.getOrNull(at + 1)?.raw
            // "Remember that my name is", "Hi, my name is": the word before "name" is not always its owner, "my" is.
            val owner = words.take(at).lastOrNull { it.stem !in NAME_KINDS }?.raw
            val isUser = when {
                word.stem == NAME && owner in setOf("my", "your") -> true
                word.stem == "called" && owner in setOf("im", "am", "youre") -> true
                before != null -> before in IDENTITY || before in userName || before in ForgetSummaryMatcher.GENERIC
                word.stem == "call" -> next in ME_OR_YOU
                word.stem == NAME -> words.getOrNull(at - 1)?.raw !in OTHER_PEOPLE
                else -> at == 0 || words.take(at).any { it.raw in ME_OR_YOU }
            }
            val after = said.drop(n + 1).map { it.value.stem }
            val isStated = next == null || next == "is" || next == "was" || word.stem in NAMING_VERBS || after.firstOrNull() in userName
            isUser && isStated && (value.isEmpty() || after.take(1 + value.size).containsAll(value))
        }
    }

    /** "I'm Hana", "I am Hana", "this is Hana", "call me Hana": the user gives [name]. "Thanks, Hana" only uses it. */
    fun introduces(name: Set<String>): Boolean {
        val spoken = spoken()
        return name.isNotEmpty() && content.containsAll(name) && spoken.indices.any { i ->
            val before = spoken.subList((i - 2).coerceAtLeast(0), i).map { it.replace("'", "") }
            stem(spoken[i]) in name && (before.lastOrNull() == "im" || before in INTRODUCTIONS)
        }
    }

    /** True when the text is about someone the [fact] does not mention: "she is allergic to peanuts". */
    fun mentionsOthers(fact: ForgetText, others: Set<String> = OTHER_PEOPLE): Boolean =
        words.any { w -> w.raw in others && fact.words.none { it.raw in others } }

    /** The words of [content] that are negated, each on its own: only "shellfish" in "allergic to nuts, not shellfish". */
    fun negatedWords(userName: Set<String>): Set<String> =
        if (!hasNegation) emptySet() else content.filterTo(HashSet()) { w -> negates(userName) { it == w } }

    /** The first meaningful word after each of [verbs]: what is liked or hated. */
    private fun after(verbs: Set<String>): List<String> = tokens.zipWithNext().filter { it.first in verbs }.map { it.second }

    /**
     * One side likes what the other side hates: the first meaningful word after both verbs is the same. "Loves the dog"
     * and "the dog hates the postie" are not opposites.
     */
    fun isOppositeOf(other: ForgetText): Boolean {
        fun clash(liked: List<String>, hated: List<String>) = liked.any { l -> hated.any { sameWord(l, it) } }
        return clash(after(LIKING), other.after(HATING)) || clash(other.after(LIKING), after(HATING))
    }

    /** Lower-case words with their apostrophes. */
    private fun spoken(): List<String> = text.replace('’', '\'').lowercase().split(SPOKEN_GAP).filter { it.isNotEmpty() }

    /**
     * True when this profile clause states [fact] about the same person (#2954). It would rather miss one than be wrong:
     * from the subject (the user, or a person or thing the fact names) to the last word of the fact, only words of the
     * fact and small words may stand. So "I care for a diabetic child" and "I used to live in Dunedin" do not count.
     */
    fun statesAsProfile(fact: ForgetText, userName: Set<String>): Boolean {
        val wanted = fact.on(fact.basis) - userName
        if (wanted.isEmpty()) {
            return fact.isAboutMyName(userName) && fact.hasNegation == hasNegation && (givesUserName(userName, userName) || introduces(userName))
        }
        val own = on(fact.basis)
        if (!wanted.all { w -> own.any { sameWord(w, it) } }) return false
        fun isWanted(word: String) = wanted.any { sameWord(it, word) }
        if (negates(userName, ::isWanted) != fact.negates(userName) { f -> f in wanted }) return false
        if (mentionsOthers(fact)) return false

        val spoken = spoken()
        fun wordAt(i: Int) = Word(spoken[i].removeSuffix("'s").replace("'", ""), 0)
        fun states(i: Int) = wordAt(i).let { !it.isStop && (isWanted(it.stem) || isWanted(it.key)) }
        val first = spoken.indices.firstOrNull(::states) ?: return false
        val last = spoken.indices.last(::states)
        val at = (first downTo 0).firstOrNull { isSubject(spoken[it]) }
        val isSmall = { i: Int ->
            wordAt(i).let { (it.isStop && it.raw !in PAST) || (it.raw in PAST && fact.words.any { f -> f.raw == it.raw }) || it.stem in FILLERS || it.stem in userName }
        }
        if (((at?.plus(1) ?: 0)..last).any { !states(it) && !isSmall(it) }) return false
        // "tea bags" is not tea: nothing but a small word or a comma may follow the fact.
        if (last + 1 < spoken.size && !isSmall(last + 1) && !COMMA_AFTER.containsMatchIn(afterWord(last))) return false
        // No subject: a note such as "Allergic to nuts". It opened with the fact, or the check above failed.
        val subject = spoken[at ?: return true]
        val owner = wordAt(at).stem
        return when {
            subject.endsWith("'s") && subject !in PRONOUN_IS -> owner in IDENTITY || owner in userName || isWanted(owner)
            subject == "my" || subject == "our" -> true
            else -> subject.substringBefore('\'') in FIRST_PERSON || owner in IDENTITY || owner in userName
        }
    }

    /** The text after the word number [index] of [spoken]. */
    private fun afterWord(index: Int): String {
        val word = SPOKEN_WORD.findAll(text).elementAtOrNull(index) ?: return ""
        return text.substring(word.range.last + 1)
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
        private val NAME_KINDS = setOf("first", "last", "full", "middle", "real")
        private val ME_OR_YOU = setOf("me", "i", "im", "my", "you", "youre", "your")
        private val INTRODUCTIONS = setOf(listOf("i", "am"), listOf("this", "is"), listOf("call", "me"))
        private val PAST = setOf("was", "were", "had", "did", "been")
        private val LIKING = setOf("like", "love", "enjoy", "prefer")
        private val HATING = setOf("hate", "dislike", "detest", "loathe")

        /** A summary calls the user "they", so only a chat message is about someone else because of "they". */
        val HE_OR_SHE = setOf("he", "she", "him", "her", "his", "hers", "hes", "shes")
        val OTHER_PEOPLE = HE_OR_SHE + setOf("they", "them", "their", "theirs", "theyre")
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
        private val SPOKEN_WORD = Regex("[\\p{L}\\p{N}'\\u2019]+")
        private val COMMA_AFTER = Regex("^\\s*[,;:.!?()]")
        private val POSSESSIVE = Regex("\\p{L}['\\u2019]s\\b")
        private val MY_NAME = Regex(
            "\\bmy (?:(?:first|last|full|middle|real) )?name(?:['\\u2019]s\\b|\\s+is\\b|\\s+was\\b|\\s*[.!?]?\\s*$)|\\b(?:i['\\u2019]?m|i am) called\\b",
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
