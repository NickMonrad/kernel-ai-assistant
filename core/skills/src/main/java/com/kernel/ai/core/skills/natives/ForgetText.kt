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

    /** The name in a request about the user's own name: "Wren" in "everyone calls me Wren". Empty for "my name". */
    val askedName: Set<String> by lazy(LazyThreadSafetyMode.NONE) { bare - NAME_CALLERS - NAME_ADVERBS }

    /** The request is about the user's own name: "my name is Nick", "I'm called Nick", or nothing but the name. */
    fun isAboutMyName(userName: Set<String>): Boolean =
        MY_NAME.containsMatchIn(text) || (bare.isNotEmpty() && (bare - userName).isEmpty())

    /**
     * The text gives the user's name: "User's name is", "Nick is called", "my name is", "I'm named", "everyone calls me",
     * "I'll call you", "Hana is my name". "Nick's fish is called Bubbles" names the fish, "her name is" someone else, and
     * "call Hana" nobody. With [value], those words come next, or just before "is my name".
     */
    fun givesUserName(userName: Set<String>, value: Set<String> = emptySet()): Boolean {
        val said = words.withIndex().filter { (_, w) -> !w.isStop && w.stem !in NAME_KINDS }
        return said.indices.any { n ->
            val (at, word) = said[n]
            if (word.key != NAME) return@any false
            val before = said.getOrNull(n - 1)?.value?.stem
            val next = words.getOrNull(at + 1)?.raw
            val named = value.ifEmpty { userName }
            // "Hana is my name", "Hana is your name" (#3050).
            if (word.stem == NAME && named.isNotEmpty()) {
                val lead = words.take(at).filter { it.stem !in NAME_KINDS }
                val stated = lead.dropLast(1).dropLastWhile { it.raw == "is" }.takeLast(named.size).map { it.stem }
                if (lead.lastOrNull()?.raw in MY_OR_YOUR && stated.containsAll(named)) return@any true
            }
            // "Everyone calls me Hana", "I'll call you Hana": the name itself must follow, or it is a phone call (#3050).
            if (word.stem == "call" && next in ME_OR_YOU && said.getOrNull(n + 1)?.value?.stem.let { it != null && it in named }) {
                return@any said.drop(n + 1).take(1 + named.size).map { it.value.stem }.containsAll(value)
            }
            // "Remember that my name is", "Hi, my name is": the word before "name" is not always its owner, "my" is.
            val lead = words.take(at).filter { it.stem !in NAME_KINDS && it.raw !in NAME_ADVERBS }.takeLast(2).map { it.raw }
            val owner = lead.lastOrNull()
            val isUser = when {
                word.stem == NAME && owner in MY_OR_YOUR -> true
                word.stem in PASSIVE_NAMING && (owner in setOf("im", "am", "youre") || lead == listOf("you", "are")) -> true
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

    /**
     * "I'm Hana", "I am Hana", "this is Hana", "call me Hana": the user gives [name]. "Thanks, Hana" only uses it.
     * Jandal gives it to the user, so not [byUser]: "You're Hana", "you are Hana" (#3050).
     */
    fun introduces(name: Set<String>, byUser: Boolean = true): Boolean {
        val spoken = spoken()
        return name.isNotEmpty() && content.containsAll(name) && spoken.indices.any { i ->
            val before = spoken.subList((i - 3).coerceAtLeast(0), i).map { it.replace("'", "") }
            val two = before.takeLast(2)
            stem(spoken[i]) in name && when {
                byUser -> before.lastOrNull() == "im" || two in INTRODUCTIONS
                before.any { it in CONDITIONS } -> false
                else -> before.lastOrNull() == "youre" || two == listOf("you", "are")
            }
        }
    }

    /** The words picked by [matched] are negated in their own clause: "No worries, you're Hana" is not negated (#3050). */
    fun negatesNear(matched: (String) -> Boolean): Boolean {
        if (!hasNegation) return false
        val at = words.indices.filter { !words[it].isStop && (matched(words[it].stem) || matched(words[it].key)) }
        val last = at.lastOrNull() ?: return hasNegation
        val parts = at.mapTo(HashSet()) { words[it].part }
        val isMatched = words.indices.map { it in at }
        return words.indices.any { i ->
            isNegation(i) && ((i < last && words[i].part in parts) || (i > last && endsItsClause(i, isMatched, emptySet())))
        }
    }

    /** Stems of the words written with a capital, "I" aside; [capitalsInside] leaves out the first word. */
    private val capitals: List<String> by lazy(LazyThreadSafetyMode.NONE) {
        SPOKEN_WORD.findAll(text).filter { it.value[0].isUpperCase() && it.value.takeWhile(Char::isLetter) != "I" }
            .map { stem(normalise(it.value)) }.toList()
    }
    private val capitalsInside: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
        val first = SPOKEN_WORD.find(text)?.value?.let { stem(normalise(it)) }
        (if (capitals.firstOrNull() == first) capitals.drop(1) else capitals).toSet()
    }

    /** "Wren's", "sister's": the stems that own something. "It's" and "how's" own nothing. */
    private val owners: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
        OWNER_WORD.findAll(text).map { it.groupValues[1].lowercase() }.filter { it !in NOT_OWNERS }.mapTo(HashSet()) { stem(it) }
    }

    /** The fact is about the user or theirs: "I'm allergic", "my dog", "User has asthma", "Nick's dog". */
    private fun isMine(userName: Set<String>): Boolean = words.any { it.raw in MINE || it.stem in IDENTITY || it.stem in userName }

    /** The fact is about the user, not about someone or something of theirs. */
    private fun isAboutI(userName: Set<String>): Boolean =
        words.any { it.raw in SPEAKER || ((it.stem in IDENTITY || it.stem in userName) && it.stem !in owners) }

    /** Learning, playing or taking up something: a reply says "taking up the cello" for "I'm learning the cello". */
    private fun isActivity(i: Int): Boolean =
        words[i].stem in ACTIVITY || (words[i].stem in TAKING && words.getOrNull(i + 1)?.raw == "up")

    /**
     * True when this chat sentence, said by the user or by Jandal, states [fact] (#3050). [covered] is what the ordinary
     * word match says about the whole sentence. On top of that:
     * - a long sentence counts when the fact's words stand together in it ("Since Hemi's party is at the zoo, you could
     *   ..."): only the words from the first to the last of them are compared;
     * - in Jandal's replies a fact about the user must be said of the user ("you have a peanut allergy"), or name the
     *   person or thing by its name. A recipe that says "if you're allergic" or "guests allergic to nuts" does not state it;
     * - Jandal rewords more, so half of a long fact is enough when three words and a person are there.
     */
    fun says(fact: ForgetText, byUser: Boolean, userName: Set<String>, covered: Boolean): Boolean {
        if (byUser && covered) return !(fact.isAboutI(userName) && isAboutMyOther(fact))
        val every = fact.on(fact.basis)
        val all = (every - userName).ifEmpty { every }
        // Most sentences share no word with the fact.
        if (tokens.none { t -> all.any { sameWord(it, t) } } && all.none { it == NAME }) return false
        val things = (all - ForgetSummaryMatcher.GENERIC).takeIf { !byUser && it.size >= 2 } ?: all
        return sequenceOf(all, things).distinct().any { saysAll(fact, it, byUser, userName, covered) }
    }

    /** "My brother has asthma" next to "I have asthma": the last subject before the fact's words is someone of the user's. */
    private fun isAboutMyOther(fact: ForgetText): Boolean {
        val first = words.indexOfFirst { w -> !w.isStop && fact.content.any { sameWord(it, w.stem) } }
        val owner = (first - 1 downTo 0).firstOrNull { words[it].raw in MINE } ?: return false
        return words[owner].raw in MY_OR_OUR && words.subList(owner, first).any { it.stem in RELATIVES }
    }

    private fun saysAll(fact: ForgetText, wanted: Set<String>, byUser: Boolean, userName: Set<String>, covered: Boolean): Boolean {
        val isAboutI = fact.isAboutI(userName)
        val isActivityFact = isAboutI && wanted.any { it in ACTIVITY }
        fun wantedAt(i: Int): String? = words[i].let { w ->
            if (w.isStop) null else {
                wanted.firstOrNull { sameWord(it, w.stem) || it == w.key }
                    ?: if (isActivityFact && isActivity(i)) wanted.first { it in ACTIVITY } else null
            }
        }
        val at = words.indices.associateWith(::wantedAt).filterValues { it != null }
        val shared = at.values.toSet()
        if (shared.isEmpty() || fact.isOppositeOf(this)) return false
        val share = shared.size.toDouble() / wanted.size
        val isEnough = share >= ForgetMemoryMatcher.MIN_QUERY_COVERAGE
        if (!isEnough && (byUser || shared.size < 3 || share < ForgetMessageMatcher.MIN_MEMORY_SHARE)) return false

        val span = closest(at.keys.toList(), shared.size) { at[it] } ?: return false
        val extra = span.count { i -> words[i].let { !it.isStop && it.stem !in FILLERS && it.raw !in LIGHT && it.stem !in userName } && at[i] == null && !isActivity(i) }
        val isTogether = shared.size.toDouble() / (shared.size + extra) >= MIN_TOGETHER
        if (!isTogether && !covered) return false
        if (fact.negates(userName) { it in shared } != negatesNear { w -> shared.any { sameWord(it!!, w) } }) return false
        // "If you're visiting your sister in Oamaru" still says where she lives; "if your son is allergic" does not.
        val isGiven = !isAboutI && words.getOrNull(span.first - 1)?.raw == "your" && span.none { words[it].raw in STATE_VERBS }
        if (!isGiven && isCondition(span.first)) return false

        val isNamed = shared.any { w -> isName(w!!, fact, shared.size) }
        if (!isEnough) return isNamed || (!isAboutI && words.any { it.raw in OTHER_PEOPLE })
        if (wanted.size == 1 && !isAboutI) return covered
        if (!fact.isMine(userName)) return true
        if (!byUser && isEcho(at.keys)) return true
        if (!byUser && !isAboutI && isNamed) return true
        // "That sounds like a rewarding pursuit, learning the cello": an answer to the user, without "you".
        if (!byUser && covered && words.take(span.first).any { it.stem == "sound" }) return true
        return isSaidOf(span, at.keys, wanted.size == 1, byUser, userName)
    }

    /** The shortest run of words that holds all [count] shared words. */
    private fun closest(at: List<Int>, count: Int, wordAt: (Int) -> String?): IntRange? {
        var best: IntRange? = null
        for (from in at.indices) {
            val seen = HashSet<String?>()
            for (to in from until at.size) {
                seen += wordAt(at[to])
                if (seen.size < count) continue
                val span = at[from]..at[to]
                if (best == null || span.last - span.first < best.last - best.first) best = span
                break
            }
        }
        return best
    }

    /** A name in both texts: "Odette". A request heard by voice has no capitals, so then three shared words are needed. */
    private fun isName(word: String, fact: ForgetText, shared: Int): Boolean {
        val isGiven = NAME in withNaming && word in capitals
        return isGiven || (word in capitals && word in fact.capitalsInside) ||
            (shared >= 3 && fact.capitalsInside.isEmpty() && word in capitalsInside)
    }

    /** "Saved: my dog is called Biscuit", "Peanut allergy noted": nothing but the fact and a word that confirms it. */
    private fun isEcho(at: Set<Int>): Boolean =
        words.any { it.raw in CONFIRMING || it.raw in MINE } && words.indices.all { it in at || words[it].isStop || words[it].stem in FILLERS || words[it].raw in CONFIRMING || words[it].raw in LIGHT }

    /** "If", "whether" or a question before the words from [start]: "if you're allergic to nuts" states nothing. */
    private fun isCondition(start: Int): Boolean {
        val part = words[start].part
        val lead = words.subList(0, start + 1).filter { it.part == part }.map { it.raw }
        if (lead.any { it in CONDITIONS }) return true
        val asks = lead.withIndex().any { (i, w) -> w in ASKING && lead.getOrNull(i + 1) in SPEAKER + LISTENER + MY_OR_YOUR }
        return asks && "how" !in lead
    }

    /**
     * The words in [span] are said of the user: "you have a nut allergy", "your severe asthma", "Wren's peanut allergy",
     * "the peanut allergy you mentioned". "Your sister is allergic" and "you know she's allergic" are about someone else.
     * One word alone ([isOneWord]) must follow directly: "your asthma", not "your doctor explains asthma".
     */
    private fun isSaidOf(span: IntRange, at: Set<Int>, isOneWord: Boolean, byUser: Boolean, userName: Set<String>): Boolean {
        val subjects = if (byUser) SPEAKER else LISTENER
        val possessives = if (byUser) MY_OR_OUR else setOf("your")
        val next = words.getOrNull(span.last + 1)
        if (!byUser && next != null && next.raw in LISTENER && words.getOrNull(span.last + 2)?.raw in TELLING) return true
        fun isOwner(i: Int) = words[i].let { it.raw in subjects || it.raw in possessives || it.stem in userName }
        val owner = (span.last downTo 0).firstOrNull(::isOwner) ?: return false
        val between = (owner + 1 until span.last).filter { it !in at }.map { words[it] }
        if (between.any { it.raw in OTHER_PEOPLE || it.stem in owners || it.stem in capitalsInside }) return false
        val others = between.filter { !it.isStop && it.stem !in FILLERS && it.raw !in LIGHT && it.raw !in TELLING && it.stem !in TAKING }
        if (words[owner].raw in possessives || words[owner].stem in owners) {
            // "your sister is allergic": a noun and its verb stand between.
            if (others.isNotEmpty() && between.any { it.raw in STATE_VERBS }) return false
        }
        val before = others.count { o -> words.indexOf(o) < span.first }
        return before <= if (isOneWord) 0 else 2
    }

    /** The name [fact] gives to someone or something: "Biscuit" in "my dog is called Biscuit". Empty when it gives none. */
    val givenName: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
        val at = words.indexOfLast { !it.isStop && it.key == NAME }
        val value = if (at < 0) emptyList() else words.drop(at + 1).filter { !it.isStop }.map { it.stem }
        if (value.size in 1..2 && (bare - value.toSet()).isNotEmpty()) value.toSet() else emptySet()
    }

    /** This sentence gives the name in [fact] to something else: "my bird is called Kiwi" next to "my cat is called Kiwi". */
    fun namesAnother(fact: ForgetText): Boolean {
        if (NAME !in withNaming || !bare.containsAll(fact.givenName) || (fact.bare - fact.givenName).any { it in bare }) return false
        val said = words.filter { !it.isStop }
        return said.zipWithNext().any { (a, b) -> a.key == NAME && b.stem in fact.givenName } && (bare - fact.givenName).any { it !in CONFIRMING }
    }

    /**
     * Jandal uses the name of a pet, person or thing: "How's Biscuit today?", "For Bubbles, keep the food varied" (#3050).
     * The name must be written as a name, between words that a name stands between. "A biscuit recipe", "a Kiwi classic"
     * and "Biscuit Base" do not use it.
     */
    fun usesName(name: Set<String>): Boolean {
        if (name.isEmpty() || !bare.containsAll(name)) return false
        val said = SPOKEN_WORD.findAll(text).toList()
        fun word(i: Int) = said.getOrNull(i)?.value?.let(::normalise)
        return said.indices.any { i ->
            val run = said.subList(i, (i + name.size).coerceAtMost(said.size))
            if (run.any { !it.value[0].isUpperCase() } || run.map { stem(normalise(it.value)) }.toSet() != name) return@any false
            val last = run.last()
            val gap = text.substring(last.range.last + 1, said.getOrNull(i + run.size)?.range?.first ?: text.length)
            val isFollowed = OWNER_END.containsMatchIn(last.value) || gap.isBlank().not() || i + run.size == said.size || word(i + run.size) in AFTER_NAME
            word(i - 1) in BEFORE_NAME && isFollowed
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
        private val MY_OR_YOUR = setOf("my", "your")
        private val MY_OR_OUR = setOf("my", "our")
        private val NAME_CALLERS = setOf("everyone", "everybody", "people")
        private val RELATIVES = setOf(
            "mum", "dad", "mother", "father", "nan", "nana", "grandma", "grandad", "koro", "kui", "brother", "sister", "son", "daughter", "kid",
            "child", "children", "wife", "husband", "partner", "boyfriend", "girlfriend", "uncle", "aunt", "auntie", "cousin", "niece", "nephew",
            "friend", "mate", "flatmate", "neighbour", "boss", "colleague", "teacher", "dog", "cat",
        )
        private val PASSIVE_NAMING = setOf("called", "named")
        private val NAME_ADVERBS = setOf("now", "also", "actually", "really", "just", "officially", "usually", "mostly")
        private val INTRODUCTIONS = setOf(listOf("i", "am"), listOf("this", "is"), listOf("call", "me"), listOf("go", "by"))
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

        /** At least half of the words from the first to the last word of a fact are the fact's own (#3050). */
        private const val MIN_TOGETHER = 0.5
        private val SPEAKER = setOf("i", "im", "ive", "id", "me", "we", "weve")
        private val LISTENER = setOf("you", "youre", "youve", "youd")
        private val MINE = SPEAKER + setOf("my", "our", "mine")
        private val CONDITIONS = setOf("if", "whether", "unless", "anyone", "someone", "case")
        private val ASKING = setOf("do", "does", "did", "are", "am", "have", "would", "could", "can", "should", "will", "is")
        private val STATE_VERBS = setOf("is", "was", "has", "had", "are", "were", "have")
        private val ACTIVITY = setOf(
            "learn", "learning", "learnt", "learned", "play", "playing", "practise", "practising", "practice", "practicing", "study", "studying",
        )
        private val TAKING = setOf("take", "taking", "took", "taken")
        private val LIGHT = setOf("up", "something", "really", "also", "still", "very", "quite", "too", "such", "there", "yourself", "like")
        private val TELLING = setOf(
            "mentioned", "mention", "told", "tell", "said", "have", "had", "suffer", "suffering", "managing", "manage", "living", "live", "got",
        )
        private val CONFIRMING = setOf(
            "saved", "noted", "note", "remembered", "remember", "got", "logged", "right", "sure", "sweet", "cheers", "good", "know", "yep", "yes",
            "righto", "done", "will", "ill", "ive", "mind", "keep",
        )
        private val NOT_OWNERS = setOf("it", "that", "he", "she", "who", "there", "what", "how", "here", "where", "let", "when")
        private val BEFORE_NAME = setOf(
            "for", "with", "to", "about", "of", "and", "is", "how", "has", "does", "did", "will", "can", "give", "keep", "let", "that",
            "while", "when", "if", "hope", "from", "by", "forget", "remember", "since", "because", "as", "hi", "hello", "hey", "like",
        )
        private val AFTER_NAME = setOf(
            "is", "was", "has", "had", "will", "would", "can", "could", "might", "may", "does", "did", "doing", "today", "tonight", "a", "an",
            "the", "in", "on", "at", "for", "to", "and", "or", "with", "some", "his", "her", "their", "this", "from", "too", "likes", "loves",
            "needs", "wants", "gets", "eats", "sleeps", "enjoys", "seems", "sounds", "settles", "feels", "who", "when", "if", "while", "getting",
        )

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
        private val OWNER_WORD = Regex("(\\p{L}+)['\\u2019]s(?![\\p{L}\\p{N}])")
        private val OWNER_END = Regex("['\\u2019]s$")

        // "My name is", "is my name", "I'm (now) called / named", "everyone calls me", "call me Wren" as the whole text.
        private val MY_NAME = Regex(
            "\\bmy (?:(?:first|last|full|middle|real) )?name(?:['\\u2019]s\\b|\\s+is\\b|\\s+was\\b|\\s*[.!?]?\\s*$)" +
                "|\\b(?:i['\\u2019]?m|i am) (?:(?:now|also|actually|really|just) )?(?:called|named)\\b" +
                "|\\b(?:everyone|everybody|people) calls? me\\b|^\\s*(?:you |to )?call me \\p{L}+\\s*[.!?]?\\s*$",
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
