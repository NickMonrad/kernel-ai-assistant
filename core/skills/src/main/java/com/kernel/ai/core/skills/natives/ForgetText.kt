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
     * - Jandal rewords more, so half of a long fact is enough when three words and a person are there;
     * - a plain statement counts with fewer of the words: see [statesPlainly].
     */
    fun says(fact: ForgetText, byUser: Boolean, userName: Set<String>, covered: Boolean): Boolean {
        if (!namesAsIn(fact) || namesOther(fact) || isPartOfAnother(fact, userName)) return false
        if (byUser && covered) return !(fact.isAboutI(userName) && (isAboutMyOther(fact) || asksInGeneral(userName) || isOnlyWished(fact)))
        val every = fact.on(fact.basis)
        val all = (every - userName).ifEmpty { every }
        // Most sentences share no word with the fact.
        if (tokens.none { t -> all.any { sameWord(it, t) } } && all.none { it == NAME }) return false
        val things = (all - ForgetSummaryMatcher.GENERIC).takeIf { t -> t.size >= 2 && (!byUser || t.any { it in fact.rareWords }) } ?: all
        return sequenceOf(all, things).distinct().any { saysAll(fact, it, byUser, userName, covered) } || statesPlainly(fact, byUser, userName)
    }

    /**
     * As [says], for a delete that shows no message before it hides it (#3116): when in doubt, no. Every word of [fact]
     * that says something must be here, laid out as a plain statement (see [isPlainlySaid]), and the fact must have two such
     * words, or one rare word about the user ("User is diabetic"). Questions, wishes and someone else's fact never count.
     */
    fun saysAllOf(fact: ForgetText, byUser: Boolean, userName: Set<String>): Boolean {
        val all = fact.on(fact.basis) - userName
        if (all.isEmpty() || (all.size == 1 && (all.none { it in fact.rareWords } || !fact.isAboutI(userName)))) return false
        if (!fact.toldBy(userName).all { t -> words.any { !it.isStop && (it.key == t || sameWord(t, it.stem)) } }) return false
        if (asksInGeneral(userName) || isOnlyWished(fact) || (fact.isAboutI(userName) && isAboutMyOther(fact))) return false
        return isPlainlySaid(fact, byUser, userName) && says(fact, byUser, userName, covered = false)
    }

    /**
     * [fact] stands here from its subject to its last word with nothing between that could change it, and nothing after it
     * that it only describes. So "I live an hour from Karori", "I live on Karori Road", "I like to have soup on hand" and
     * "I have a car to sell" do not say "I live in Karori", "I like soup" and "I have a car": any word that is neither in
     * the fact nor in [PLAIN] ends the match.
     */
    private fun isPlainlySaid(fact: ForgetText, byUser: Boolean, userName: Set<String>): Boolean {
        if (words.any { it.raw in UNSURE }) return false
        val isAboutI = fact.isAboutI(userName)
        val possessives = if (byUser) MY_OR_OUR else setOf("your")
        val subjects = if (byUser) SUBJECTS else setOf("you", "youre", "youve")
        val needed = fact.toldBy(userName)
        fun isNeeded(w: Word) = !w.isStop && needed.any { it == w.key || sameWord(it, w.stem) }
        fun isUser(w: Word) = w.stem in IDENTITY || w.stem in userName
        // "Tama owes Nick money" does not start with the user, so "I owe Tama money" is the other way round.
        if (isAboutI && fact.words.firstOrNull { it.raw in SPEAKER || it.raw in MY_OR_OUR || isUser(it) || (!it.isStop && it.stem in needed) }?.stem in needed) return false
        val order = fact.words.map { it.stem }.filter { it in RELATIVES }.distinct()
        if (words.map { it.stem }.filter { it in order }.distinct() != order) return false
        return words.indices.any { i ->
            val w = words[i]
            val lead = words.take(i).filter { it.part == w.part }
            when {
                lead.lastOrNull()?.raw in ASKING -> false
                w.raw in possessives || (isUser(w) && w.stem in owners) -> staysPlain(i, fact, ::isNeeded, isAboutI, isPossessive = true)
                w.raw in subjects || isUser(w) -> staysPlain(i, fact, ::isNeeded, isAboutI, isPossessive = false)
                isAboutI || !isNeeded(w) -> false
                // "Tane plays the cello", "my brother Tane plays": it starts with the person or thing itself.
                else -> lead.withIndex().none { (at, l) ->
                    val isTheirKind = at == lead.lastIndex && l.stem !in owners && w.stem in fact.person?.names.orEmpty()
                    l.raw in SPEAKER || l.raw in LISTENER || l.raw in OTHER_PEOPLE || (isOther(l) && !isTheirKind)
                } && staysPlain(i - 1, fact, ::isNeeded, isAboutI = false, isPossessive = true)
            }
        }
    }

    /** Reads on from the subject at [from] until all of [fact] was said; false at the first word that may change it. */
    private fun staysPlain(from: Int, fact: ForgetText, isNeeded: (Word) -> Boolean, isAboutI: Boolean, isPossessive: Boolean): Boolean {
        val isReaction = fact.relation === REACTS
        val factHas = fact.words.any { it.raw in HAVING }
        // "My asthma" says "I have asthma", but "my kayak" does not say "I want a kayak".
        if (isPossessive && isAboutI && !factHas && fact.relation.isEmpty()) return false
        val verbs = fact.words.filter { v -> !v.isStop && fact.relation.any { sameWord(it, v.stem) } }
        fun saysRelation(w: Word) = !w.isStop && when {
            isReaction || fact.relation === LIKES || fact.relation === HATES -> fact.relation.any { sameWord(it, w.stem) }
            // "Lived" may be over.
            else -> verbs.any { v -> sameWord(v.stem, w.stem) && (w.raw == v.raw || !w.raw.endsWith("ed")) }
        }
        val told = fact.toldBy(emptySet())
        val said = HashSet<String>()
        var hasRelation = verbs.isEmpty()
        // "I owe Tama money" next to "Tama owes me money": only "I have" leads to a fact about someone else.
        var hasOwner = isPossessive || (isAboutI && (!factHas || isReaction))
        for (i in from + 1 until words.size) {
            val w = words[i]
            val isNew = isNeeded(w)
            val isRelation = saysRelation(w)
            val isOfFact = fact.words.any { it.raw == w.raw || (!w.isStop && it.stem == w.stem) }
            if (i > 0 && i > from + 1 && w.part != words[i - 1].part && !isNew && !isOfFact) return false
            val isHaving = w.raw in HAVING && (w.raw != "had" || isOfFact) && (factHas || isReaction || !isAboutI)
            val isAllowed = isNew || isRelation || isOfFact || isHaving || w.raw in PLAIN || (w.raw in NEGATION && fact.hasNegation) ||
                (isReaction && w.raw in SEVERITY)
            if (!isAllowed) return false
            if (isHaving || (w.raw == "called" && !isAboutI)) hasOwner = true
            if (isNew && !hasOwner) return false
            if (isNew) told.filterTo(said) { it == w.key || sameWord(it, w.stem) }
            if (isRelation) hasRelation = true
            if (!hasRelation || !told.all { it in said || !needsWord(it, isNeeded) }) continue
            val next = words.getOrNull(i + 1) ?: return !text.trimEnd().endsWith('?')
            val isGoingOn = isNeeded(next) || saysRelation(next)
            if (isGoingOn && next.part == w.part) continue
            // "Karori Road", "asthma nurse", "soup spoons": the fact's last word only describes the next one.
            if (endsFact(i)) return false
            return next.part != w.part || next.raw in AFTER_FACT || (isPossessive && (verbs.isEmpty() || isReaction) && next.raw in STATE_VERBS) ||
                isEverydayEnding(i, fact)
        }
        return false
    }

    /** What follows the word at [last] takes the fact back or limits it: "until March", "but not any more", "or so I thought". */
    private fun endsFact(last: Int): Boolean {
        val after = words.drop(last + 1)
        val first = after.firstOrNull()?.raw
        // "So no bread, please" follows from the fact; "but not now" takes it back.
        val isReason = first == "so" || first == "because"
        return after.any { it.raw in ENDING } || after.zipWithNext().any { (a, b) -> (a.raw == "any" && b.raw == "more") || (a.raw == "used" && b.raw == "to") } ||
            (!isReason && after.drop(if (first in PART_WORDS) 1 else 0).firstOrNull()?.let { it.raw in NEGATION } == true)
    }

    /**
     * The words after the complete [fact] only say when, where, why or how much: "since March", "on Tuesdays", "for my
     * knees", "more than coffee". Any other word may make the fact's last word part of something else, so it is not listed.
     */
    private fun isEverydayEnding(last: Int, fact: ForgetText): Boolean {
        val part = words[last].part
        val after = words.drop(last + 1).takeWhile { it.part == part }.map { it.raw }
        val near = after.drop(1).take(3)
        val next = near.firstOrNull()
        val isPlace = fact.relation === LIVES || fact.relation === WORKS
        val factHas = fact.words.any { it.raw in HAVING }
        val isForOthers = words.drop(last + 2).take(8).takeWhile { it.part == part }.any { isOther(it) || it.raw in OTHER_PEOPLE || it.raw == "you" }
        return when (after.first()) {
            in HOW_OFTEN -> true
            "a" -> next in MUCH && after.size == 2
            "very", "quite", "the" -> next in MUCH || next in setOf("most", "best")
            "more", "better" -> next == "than"
            "most", "all", "every", "each", "my" -> near.any { it in TIMES } || (after.first() == "most" && next == "of")
            "right" -> next == "now"
            "full", "part" -> next == "time"
            "once" -> next in setOf("a", "every")
            "two", "three", "four", "five", "six", "2", "3", "4", "5", "6" -> next in setOf("times", "days", "nights")
            "on" -> near.any { it in REGULAR_DAYS } || (!isPlace && !factHas && "weekend" in near) ||
                (next in setOf("a", "an", "my", "the") && fact.words.any { it.stem in ACTIVITY })
            "near", "beside", "opposite", "by", "close" -> isPlace || next == "myself"
            "in", "at" -> after == listOf("at", "the", "moment") || (!("for" in after && isForOthers) && next != "for" && fact.relation !== LIVES && fact.words.none { it.raw == after.first() } && near.none { it in NOT_A_PLACE || it.any(Char::isDigit) })
            "for" -> near.any { it in LONG } || (!isForOthers && near.none { it in NOT_A_PURPOSE })
            "to" -> !factHas && fact.relation.let { it.isEmpty() || isPlace } && next in AIMS
            "when", "whenever", "while", "during", "after", "before" -> !isPlace && !factHas
            "from" -> next == "home" || next?.matches(YEAR) == true || (near.getOrNull(1) == "to" && REGULAR_DAYS.contains(next + "s"))
            "that", "which", "who" -> after.none { it in NOT_MINE || it in NEGATION }
            "called", "named" -> factHas
            else -> false
        }
    }

    /** The user's own name in [fact] is not a word that must be found. */
    private fun needsWord(word: String, isNeeded: (Word) -> Boolean): Boolean = isNeeded(Word(word, 0))

    /** The words a text must have to state the whole of this fact: all but the user's name and general verbs, if there are others. */
    fun toldBy(userName: Set<String>): Set<String> =
        (on(basis) - userName).let { all -> (all - ForgetSummaryMatcher.GENERIC).ifEmpty { all } }

    /** "What is asthma", "do any good builders live in Karori": a question without a word about the user. */
    private fun asksInGeneral(userName: Set<String>): Boolean =
        words.firstOrNull()?.raw in QUESTIONS && words.none { it.raw in MINE || it.stem in userName }

    /** "I want to live in Karori" next to "I live in Karori", and "play some jazz" next to "I play jazz". */
    private fun isOnlyWished(fact: ForgetText): Boolean {
        val first = words.indexOfFirst { w -> !w.isStop && fact.content.any { sameWord(it, w.stem) } }
        if (first == 0 && words[0].raw in COMMANDS && words.none { it.raw in MINE }) return true
        val subject = (first - 1 downTo 0).firstOrNull { words[it].raw in SPEAKER } ?: return false
        return words[subject].raw == "id" || words.subList(subject, first).any { w -> w.raw in MIGHT || w.raw in WANTING && fact.words.none { it.raw == w.raw } }
    }

    /** "My diet coke" and "your twin beds" next to "I'm on a diet" and "I'm a twin": an everyday word that only tells what kind of thing it is. */
    private fun isPartOfAnother(fact: ForgetText, userName: Set<String>): Boolean {
        val only = (fact.bare - userName).singleOrNull()?.takeIf { fact.isAboutI(userName) && (it in EVERYDAY || it in RELATIVES) } ?: return false
        val at = words.indices.filter { !words[it].isStop && sameWord(only, words[it].stem) }
        return at.isNotEmpty() && at.all { i ->
            val next = words.getOrNull(i + 1)?.takeIf { it.part == words[i].part }
            words.getOrNull(i - 1)?.raw in MY_OUR_YOUR && next != null && !isSmall(next)
        }
    }

    /** Every person here with the name in [fact] is another one: "my workmate Tane", "Tane from next door", "Tane Smith". */
    private fun namesOther(fact: ForgetText): Boolean {
        val person = fact.person?.takeIf { it.names.isNotEmpty() } ?: return false
        val at = words.indices.filter { words[it].stem in person.names && words[it].stem in capitals }
        return at.isNotEmpty() && at.all { isOtherOfName(it, person, fact) }
    }

    private fun isOtherOfName(i: Int, person: Person, fact: ForgetText): Boolean {
        val before = words.getOrNull(i - 1)?.stem
        if (before in person.kinds) return false
        val next = words.getOrNull(i + 1)?.takeIf { it.part == words[i].part }
        val hasSurname = next != null && next.stem in capitals && next.stem !in fact.bare && next.stem !in EVERYDAY && words[i].stem !in owners
        return (person.kinds.isNotEmpty() && before in RELATIVES) || hasSurname || (next?.raw == "from" && words.getOrNull(i + 2)?.raw !in ME_OR_US && fact.words.none { it.raw == "from" })
    }

    /**
     * When [fact] gives a name and that word is here, it must be here as a name: "Biscuit", "called biscuit", "my dog
     * biscuit" or "biscuit is my dog". "Can my dog eat a biscuit?" has only the ordinary word (#3050).
     */
    private fun namesAsIn(fact: ForgetText): Boolean {
        if (fact.givenName.isEmpty()) return true
        val name = fact.words.filter { it.stem in fact.givenName }.mapTo(HashSet()) { it.raw }
        if (words.none { it.stem in fact.givenName }) return true
        val kinds = fact.bare - fact.givenName
        val isTitle = SPOKEN_WORD.findAll(text).filter { it.value.length > 3 }.toList().let { l -> l.size > 1 && l.all { it.value[0].isUpperCase() } }
        if (!isTitle && SPOKEN_WORD.findAll(text).any { it.value[0].isUpperCase() && normalise(it.value) in name }) return true
        return words.indices.any { i ->
            if (words[i].raw !in name) return@any false
            val before = (i - 1 downTo 0).firstOrNull { words[it].raw != "is" }
            val isKind = before == i - 1 && words[before].stem in kinds && words.getOrNull(i - 2)?.raw in MY_OUR_YOUR
            val isTold = words.getOrNull(i + 1)?.raw == "is" && words.getOrNull(i + 2)?.raw in MY_OUR_YOUR && words.getOrNull(i + 3)?.stem in kinds
            isKind || isTold || (before != null && words[before].key == NAME)
        }
    }

    /**
     * A plain statement of [fact] that shares too few of its words for [saysAll] (#3050): "My diabetes has been playing
     * up", "Since you take sertraline", "I've lived in Karori for six years", "Tane's epilepsy". One word of the fact must
     * be rare, so not an everyday word, and in the same clause it must be tied to whom the fact is about:
     * - a fact about the user, with no other word that matters ("I take sertraline"): the rare word is the user's own, see
     *   [isOwn];
     * - a fact that says where the user lives or works, or what they like, hate or can't have: the text says that too;
     * - a fact about someone else: the text has that person, by name or as "my brother".
     */
    private fun statesPlainly(fact: ForgetText, byUser: Boolean, userName: Set<String>): Boolean {
        val rare = fact.rareWords - userName
        if (words.none { w -> !w.isStop && rare.any { sameWord(it, w.stem) } } || fact.isOppositeOf(this)) return false
        val wanted = fact.bare - userName - WISHING
        val relation = fact.relation
        fun isRelation(w: Word) = !w.isStop && relation.any { sameWord(it, w.stem) }
        // "I take melatonin" is the point of "I take melatonin to sleep".
        val doing = wanted.filter { isHolding(it) && !it.all(Char::isDigit) }
        val rest = wanted.filter { w -> w !in rare && !isHolding(w) && relation.none { sameWord(it, w) } }
        val isAboutI = fact.isAboutI(userName)
        val person = if (isAboutI) null else fact.person
        return words.indices.any { r ->
            val word = words[r]
            val key = rare.firstOrNull { !word.isStop && sameWord(it, word.stem) } ?: return@any false
            val clause = words.indices.filter { words[it].part == word.part }
            fun isSame(at: Collection<Int>) = fact.negates(userName) { f -> at.any { sameWord(f, words[it].stem) } } ==
                negatesNear { w -> at.any { words[it].stem == w } }
            if (person != null) return@any key !in person.names && clause.any { p ->
                val with = clause.filter { i -> i != p && !words[i].isStop && wanted.any { sameWord(it, words[i].stem) } }
                val hasRelation = relation !in STRONG || clause.any { isRelation(words[it]) }
                p != r && isPerson(p, person, fact, byUser) && hasRelation && isSame(with + clause.filter { isRelation(words[it]) }) &&
                    clause.none { words[it].raw in CONDITIONS } && (words[p].raw !in OTHER_PEOPLE || with.size >= 2)
            }
            if (!isAboutI && relation.isEmpty()) return@any false
            val isDoing = clause.any { i -> !words[i].isStop && doing.any { sameWord(it, words[i].stem) } }
            if (relation.isEmpty() && (rest.isEmpty() || isDoing)) return@any isSame(listOf(r)) && isOwn(r, fact, byUser, userName, isPlace = key in fact.capitalsInside || word.stem in capitalsInside)
            val second = clause.filter { i -> i != r && if (relation.isEmpty()) !words[i].isStop && rest.any { sameWord(it, words[i].stem) } else isRelation(words[i]) }
                .minByOrNull { kotlin.math.abs(it - r) } ?: return@any false
            isSame(listOf(second, r)) && isSaidPlainly(minOf(second, r)..maxOf(second, r), setOf(second, r), byUser, userName)
        }
    }

    private val rareWords: Set<String> by lazy(LazyThreadSafetyMode.NONE) { bare.filterTo(HashSet(), ::isRare) }

    /** The group of [RELATIONS] this fact speaks of, or empty: "I live in Karori" is about where someone lives. */
    private val relation: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
        RELATIONS.firstOrNull { r -> bare.any { w -> r.any { sameWord(it, w) } } }.orEmpty()
    }

    /** A word that few texts have, so it shows what a text is about: "sertraline", "Karori", not "car", "Friday" or "should". */
    private fun isRare(word: String): Boolean =
        word.length > 2 && word.none(Char::isDigit) && word !in EVERYDAY && word !in ForgetSummaryMatcher.GENERIC && word !in FILLERS &&
            word !in WISHING && word !in RELATIVES && word !in ACTIVITY && RELATIONS.none { r -> r.any { sameWord(it, word) } } && !isHolding(word)

    /** Whom a fact is about: "my brother Tane" is {brother} and {tane}. */
    private class Person(val kinds: Set<String>, val names: Set<String>)

    private val person: Person? by lazy(LazyThreadSafetyMode.NONE) {
        val kinds = words.filter { it.stem in RELATIVES }.mapTo(HashSet()) { it.stem }
        val names = givenName.filterTo(HashSet()) { it !in kinds }
        words.forEachIndexed { i, w ->
            val isNext = i > 0 && words[i - 1].stem in RELATIVES
            if (!w.isStop && w.stem !in RELATIVES && w.stem in capitals && (isNext || i == 0)) names += w.stem
        }
        if (kinds.isEmpty() && names.isEmpty()) null else Person(kinds, names)
    }

    /** The word [i] is [person]: "Tane", "my brother", or "he" and "she". "Tane from work" and "my workmate Tane" are not. */
    private fun isPerson(i: Int, person: Person, fact: ForgetText, byUser: Boolean): Boolean {
        val w = words[i]
        val before = words.getOrNull(i - 1)
        if (w.raw in HE_OR_SHE) return words.none { it.stem in RELATIVES && it.stem !in person.kinds }
        if (w.stem in person.names && w.stem in capitals) {
            return !isOtherOfName(i, person, fact)
        }
        // "my brother Sam" is not "my brother Tane".
        val next = words.getOrNull(i + 1)
        val isNamedOther = person.names.isNotEmpty() && next != null && next.stem in capitals && next.stem !in fact.bare
        return w.stem in person.kinds && !isNamedOther && before?.raw in (if (byUser) MY_OR_OUR else setOf("your"))
    }

    /** Words that say no more than that someone has, takes or does a thing. */
    private fun isHolding(word: String): Boolean = word in HOLDING || word in ACTIVITY || word in TAKING || word.all(Char::isDigit)

    /** May stand between the user and the words of a fact without changing what is said. */
    private fun isSmall(w: Word): Boolean =
        w.raw !in ABOUT && (w.isStop || isHolding(w.stem) || w.stem in FILLERS || w.raw in LIGHT || w.raw in TELLING || w.raw.endsWith("ly") || w.raw in SMALL)

    private fun isOther(w: Word): Boolean = w.stem in RELATIVES || w.raw in OTHER_PEOPLE || w.stem in owners || w.stem in OTHERS

    /** "Diabetic friend", "sertraline for mum": the word at [i] goes with someone else. */
    private fun isForOther(i: Int): Boolean {
        val after = words.drop(i + 1).take(4).takeWhile { it.part == words[i].part }
        return after.firstOrNull()?.let(::isOther) == true || (after.firstOrNull()?.raw == "for" && after.any(::isOther))
    }

    /**
     * The rare word at [i] is the user's own: "my diabetes", "I've been taking sertraline", "as a diabetic, I", "how's the
     * ukulele practice going?". Questions about it, advice ("tune your ukulele", "when you take sertraline") and other
     * people's do not count. [isPlace]: a name may be a place, and "I've been to Taranaki" says little, so only "my Corolla".
     */
    private fun isOwn(i: Int, fact: ForgetText, byUser: Boolean, userName: Set<String>, isPlace: Boolean): Boolean {
        val clause = words.indices.filter { words[it].part == words[i].part }
        val lead = clause.filter { it < i }.map { words[it] }
        if (lead.any { it.raw in CONDITIONS || (!byUser && it.raw in WHENEVER) }) return false
        val isPractice = fact.words.any { it.stem in ACTIVITY }
        if (!isPractice && isForOther(i)) return false
        val possessives = if (byUser) MY_OR_OUR else setOf("your")
        val subjects = if (byUser) SUBJECTS else LISTENER
        val at = lead.indexOfLast { it.raw in possessives || it.raw in subjects || it.stem in userName }
        if (at >= 0) {
            val between = lead.drop(at + 1)
            if (between.any { isOther(it) || it.raw in ABOUT }) return false
            if (lead[at].raw in possessives || lead[at].stem in owners) {
                val isAdvice = !byUser && at in 1..2 && lead.take(at).none { it.isStop || it.raw in PERSONAL } && clause.first() == 0
                return !isAdvice && between.none { it.raw in STATE_VERBS } && between.count { !isSmall(it) } <= 1
            }
            if (lead[at].raw == "youd" || isCondition(i)) return false
            val isDone = between.any { isHolding(it.stem) || it.raw in STATE_VERBS || it.raw in TELLING } || lead[at].raw in CONTRACTED
            return (!isPlace || between.any { isHolding(it.stem) && it.raw !in STATE_VERBS }) && isDone && between.all(::isSmall)
        }
        if (isPlace && !isPractice) return false
        if (lead.any(::isOther)) return false
        if (isAs(i, byUser)) return true
        val after = clause.filter { it > i }.map { words[it] }
        if (byUser) return after.getOrNull(0)?.raw in MAKING && after.getOrNull(1)?.raw == "me"
        val who = after.indexOfFirst { it.raw in LISTENER }
        if (who in 0..1 && after.getOrNull(who + 1)?.let { it.raw in TELLING || isHolding(it.stem) } == true) return true
        val said = lead.map { it.raw }
        return ("how" in said && after.any { it.raw in GOING }) || said.windowed(2).any { it == listOf("luck", "with") }
    }

    /** "As a diabetic, I ...", "Being coeliac, you'll want ...": who the next clause is about is meant by the word at [i]. */
    private fun isAs(i: Int, byUser: Boolean): Boolean {
        val lead = words.take(i).filter { it.part == words[i].part }
        val next = words.firstOrNull { it.part > words[i].part }?.raw
        return lead.firstOrNull()?.raw in setOf("as", "being") && lead.drop(1).all(::isSmall) && next in (if (byUser) SUBJECTS + MY_OR_OUR + "ill" else LISTENER + "your" + "youll")
    }

    /** The user is the subject of the words in [span], with only small words between: "I've lived in Karori", "your job at". */
    private fun isSaidPlainly(span: IntRange, at: Set<Int>, byUser: Boolean, userName: Set<String>): Boolean {
        val part = words[span.first].part
        val possessives = if (byUser) MY_OR_OUR else setOf("your")
        val subjects = if (byUser) SUBJECTS else LISTENER
        if (words.take(span.first).any { it.part == part && it.raw in CONDITIONS } || isForOther(span.last)) return false
        val owner = (span.last - 1 downTo 0).firstOrNull { words[it].part == part && (words[it].raw in possessives || words[it].raw in subjects || words[it].stem in userName) }
            ?: return false
        if (words[owner].raw !in possessives && (words[owner].raw == "youd" || isCondition(minOf(owner, span.first)))) return false
        val between = (minOf(owner + 1, span.first) until span.last).filter { it !in at && it != owner }.map { words[it] }
        if (between.any { isOther(it) || it.raw in ABOUT || it.raw in WISHING }) return false
        return between.count { !isSmall(it) } <= 1
    }

    /** "My brother has asthma" next to "I have asthma": the last subject before the fact's words is someone of the user's. */
    private fun isAboutMyOther(fact: ForgetText): Boolean {
        val first = words.indexOfFirst { w -> !w.isStop && fact.content.any { sameWord(it, w.stem) } }
        // "Mum takes sertraline": no "my" is needed.
        val relative = (first - 1 downTo 0).firstOrNull { words[it].stem in RELATIVES }
        if (relative != null && words.subList(relative, first).none { it.raw in SPEAKER }) return true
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
        val owner = (span.last downTo 0).firstOrNull(::isOwner) ?: return isAs(span.first, byUser)
        val between = (owner + 1 until span.last).filter { it !in at }.map { words[it] }
        if (between.any { it.raw in OTHER_PEOPLE || it.stem in owners || it.stem in capitalsInside || it.raw in MIGHT }) return false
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

    /** The fact names an animal, so a user who says the name means the animal: "I took Biscuit to the vet". */
    val namesPet: Boolean by lazy(LazyThreadSafetyMode.NONE) { givenName.isNotEmpty() && (bare - givenName).any { it in PETS } }

    /** This sentence gives the name in [fact] to something else: "my bird is called Kiwi" next to "my cat is called Kiwi". */
    fun namesAnother(fact: ForgetText): Boolean {
        if (NAME !in withNaming || !bare.containsAll(fact.givenName) || (fact.bare - fact.givenName).any { it in bare }) return false
        val said = words.filter { !it.isStop }
        return said.zipWithNext().any { (a, b) -> a.key == NAME && b.stem in fact.givenName } && (bare - fact.givenName).any { it !in CONFIRMING }
    }

    /**
     * Jandal uses the name of a pet, person or thing: "How's Biscuit today?", "For Bubbles, keep the food varied" (#3050).
     * The name must be written as a name, between words that a name stands between. "A biscuit recipe", "a Kiwi classic"
     * and "Biscuit Base" do not use it. The user does so too, and at the start of a sentence with "he" or "she" after it:
     * "Biscuit rolled in the mud, so I washed him".
     */
    fun usesName(name: Set<String>, byUser: Boolean = false): Boolean {
        if (name.isEmpty() || !bare.containsAll(name)) return false
        val said = SPOKEN_WORD.findAll(text).toList()
        fun word(i: Int) = said.getOrNull(i)?.value?.let(::normalise)
        return said.indices.any { i ->
            val run = said.subList(i, (i + name.size).coerceAtMost(said.size))
            if (run.any { !it.value[0].isUpperCase() } || run.map { stem(normalise(it.value)) }.toSet() != name) return@any false
            val last = run.last()
            val gap = text.substring(last.range.last + 1, said.getOrNull(i + run.size)?.range?.first ?: text.length)
            val isFollowed = OWNER_END.containsMatchIn(last.value) || gap.isBlank().not() || i + run.size == said.size || word(i + run.size) in AFTER_NAME ||
                (word(i - 1) in setOf("is", "how", "hows") && word(i + run.size)?.endsWith("ing") == true)
            val isStart = byUser && i == 0 && said.getOrNull(run.size)?.value?.get(0)?.isLowerCase() == true && words.any { it.raw in HE_OR_SHE } &&
                word(run.size) != "from"
            isStart || ((word(i - 1) in BEFORE_NAME || (byUser && word(i - 1) in CARING)) && isFollowed && !(word(i + run.size) == "from" && word(i + run.size + 1) !in ME_OR_US))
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
            "grandmother", "grandfather", "gran", "granddad", "parent", "workmate", "roommate", "coworker", "baby", "twin", "stepson", "stepdaughter",
            "horse", "puppy", "kitten", "rabbit", "bird", "fish",
        ).mapTo(HashSet(), ::stem)

        /** Other people a text can be about, whoever they are. */
        private val OTHERS = setOf("people", "person", "someone", "anyone", "everyone", "patient", "client", "guest", "customer", "student", "guy", "woman", "man", "lady", "player", "band", "folk")
        private val MY_OUR_YOUR = setOf("my", "our", "your")
        private val SUBJECTS = setOf("i", "im", "ive", "we", "weve")
        private val CONTRACTED = setOf("im", "ive", "weve", "youre", "youve")
        private val HOLDING = setOf(
            "have", "has", "had", "got", "take", "taking", "took", "taken", "use", "using", "own", "drive", "driving", "drove", "type", "diagnosed",
            "diagnosi", "suffer", "suffering", "suffered", "manage", "managing", "started", "start", "starting", "prescribed", "train", "training",
            "trained", "doing", "living", "live", "still", "run", "running", "forgot", "forget", "left", "need", "miss", "missed",
        )
        private val SMALL = setOf("always", "never", "ever", "often", "already", "ago", "since", "over", "down", "out", "back", "here", "near", "one", "well", "all", "daily", "new", "old", "yet")
        private val ABOUT = setOf("about", "asked", "ask", "find", "show", "search", "look", "looking", "explain", "read", "reading", "book", "price", "meeting", "meet", "visit", "visiting")
        private val WISHING = setOf("would", "could", "might", "should", "may", "id", "youd", "want", "wanted", "used", "wish", "hope", "love", "looking", "thinking", "can")
        private val WANTING = setOf("want", "wanted", "wish", "used", "hope")
        private val COMMANDS = setOf("play", "take", "learn", "practise", "use", "start", "drive", "eat", "make", "get", "keep", "leave", "study")
        /** Words between a subject and what is said of it that change nothing (#3116). */
        private val PLAIN = setOf(
            "a", "an", "the", "am", "is", "are", "be", "been", "im", "ive", "weve", "youre", "youve", "really", "still", "now", "also", "always",
            "currently", "just", "actually", "definitely", "very", "both", "here", "called", "named", "name",
        )
        private val SEVERITY = setOf("severe", "severely", "bad", "badly", "serious", "seriously", "mild", "mildly", "deathly", "highly")

        /** May follow a fact that is complete: "I live in Karori with my sister". */
        private val AFTER_FACT = setOf("with", "now", "too", "as", "since", "these", "here", "again")
        private val HOW_OFTEN = setOf(
            "often", "sometimes", "usually", "regularly", "lately", "nowadays", "daily", "weekly", "always", "still", "already", "currently", "twice",
            "heaps", "loads", "lots", "best", "really", "badly", "well", "personally", "myself", "alone", "anyway", "actually", "yearly",
        )
        private val YEAR = Regex("(?:19|20)\\d\\d")
        private val MUCH = setOf("lot", "bit", "ton", "heap", "much", "bunch")
        private val TIMES = setOf(
            "time", "day", "days", "weekday", "night", "nights", "morning", "mornings", "afternoon", "evening", "evenings", "week", "weeks", "weekend",
            "weekends", "month", "year", "summer", "winter", "life", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        )
        /** Days that come round again. "On Tuesday" is one day, so "I work in Karori on Tuesday" may be an exception. */
        private val REGULAR_DAYS = setOf(
            "mondays", "tuesdays", "wednesdays", "thursdays", "fridays", "saturdays", "sundays", "weekends", "weekdays", "mornings", "afternoons",
            "evenings", "nights", "days",
        )
        private val LONG = setOf("years", "months", "decades", "ages", "life", "ever")
        private val NOT_A_PLACE = setOf("mind", "theory", "case", "family", "dreams", "story", "stories", "game", "book", "film", "movie", "past")
        private val NOT_A_PURPOSE = setOf(
            "sale", "rent", "hire", "free", "weekend", "week", "month", "day", "night", "today", "tonight", "tomorrow", "now", "moment", "while",
            "days", "weeks", "nights", "hours", "minutes", "summer", "winter", "january", "february", "march", "april", "may", "june", "july",
            "august", "september", "october", "november", "december", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        )
        private val AIMS = setOf("be", "relax", "sleep", "unwind", "stay", "keep", "help", "save")
        private val NOT_MINE = setOf("belongs", "borrowed", "borrowing", "minding", "rented", "hired", "renting", "hiring", "was", "were", "died")
        private val ENDING = setOf("until", "till", "anymore", "longer", "only", "formerly", "stopped", "quit", "joking", "kidding", "supposedly", "mistake", "mistaken", "wrong", "or")
        private val UNSURE = setOf("if", "unless", "whether")
        private val MIGHT = setOf("could", "might", "may", "should", "would")
        private val WHENEVER = setOf("when", "whenever", "once", "before")
        private val PERSONAL = setOf("remember", "forget", "hope", "sorry", "glad", "great", "how", "sound", "sounds", "know", "saved", "noted", "note")
        private val MAKING = setOf("makes", "gives", "helps", "keeps", "made", "gave")
        private val GOING = setOf("going", "coming", "treating", "getting", "today")

        /** What a fact can say about a thing or place, in the words that people use for it. */
        private val LIVES = setOf("live", "home", "house", "place", "flat", "based", "moved", "moving", "resident", "address", "neighbourhood")
        private val WORKS = setOf("work", "job", "shift", "office", "employed", "employer", "workplace", "role", "teach", "taught", "clas")
        private val REACTS = setOf("allergic", "allergy", "react", "intolerant", "intolerance", "epipen")
        private val HATES = setOf("hate", "dislike", "detest", "loathe")
        private val LIKES = setOf("like", "love", "enjoy", "prefer", "favourite", "fan")
        private val RELATIONS = listOf(LIVES, WORKS, REACTS, HATES, LIKES)

        /** Without these the text can say the opposite: "your son's cashews" next to "my son is allergic to cashews". */
        private val STRONG = setOf(REACTS, HATES, LIKES)

        /** Stems of words too common to show on their own what a text is about. */
        private val EVERYDAY = (
            "time day week month year today tomorrow yesterday tonight morning afternoon evening night weekend monday tuesday wednesday thursday " +
                "friday saturday sunday january february march april june july august september october november december spring summer autumn " +
                "winter hour minute second date birthday christma easter holiday party wedding anniversary appointment meeting trip lunch dinner " +
                "breakfast meal food drink snack water tea coffee milk juice beer wine bread butter cheese egg meat chicken beef pork lamb fish " +
                "rice pasta sugar salt pepper honey fruit apple banana orange lemon berry vegetable potato tomato onion garlic carrot nut peanut " +
                "cake biscuit cookie chocolate soup salad sauce oil flour recipe kitchen bathroom bedroom room garden garage shed door window " +
                "table chair bed desk drawer cupboard box bag key phone number email address computer laptop screen tv music song film movie book " +
                "game sport ball team club school class college university hospital clinic doctor dentist nurse teacher chef driver builder " +
                "plumber engineer lawyer manager student office factory shop store supermarket bank church library park beach river lake sea " +
                "mountain hill road street town city country island car bike bicycle truck van bu train plane boat ferry petrol money dollar " +
                "price bill card cash account password code pin passport licence insurance tax rent mortgage loan head hair eye ear nose mouth " +
                "tooth teeth face neck shoulder arm elbow wrist hand finger back chest heart stomach leg knee ankle foot feet toe skin blood " +
                "bone pain sore sick ill cold flu headache fever surgery operation medicine medication pill tablet red blue green yellow black " +
                "white brown grey pink purple big small large little long short tall high low hot warm cool wet dry old new young good bad best " +
                "better great nice favourite easy hard happy sad tired busy scared afraid worried angry early late fast slow heavy light left " +
                "right north south east west one two three four five six seven eight nine ten first second third last next every each many much " +
                "more most some few only always never often sometimes usually people person family friend child children kid baby boy girl man " +
                "woman men women guy lady animal pet tree flower plant grass sun rain wind snow weather paper pen picture photo colour size " +
                "name word letter story news question answer problem idea plan list thing something anything nothing everything way place part " +
                "side end start top bottom middle inside outside home house flat clothe shirt shoe sock hat coat jacket dress glasse glas watch " +
                "ring come came coming goe going went gone say said tell told ask asked see saw seen look looking find found give gave put run " +
                "walk talk call buy bought sell sold pay paid send sent bring brought read write wrote sleep wake wear open close stop help try " +
                "turn move meet met visit wait leaving leave leave cook bake clean wash carry carrie hold cut break broke fix build built wooden " +
                "wood metal brass gold silver plastic glass stone full time parttime half quarter whole shift worker job staff business company " +
                "fridge freezer oven stove microwave toaster kettle dishwasher heater heating aircon fan lamp bulb switch plug socket battery " +
                "charger cable wire remote speaker headphone camera printer router wifi internet website app ipad keyboard mouse alarm clock " +
                "timer calendar reminder note sofa couch cushion pillow blanket sheet duvet mattress curtain blind carpet rug mat shelf shelve " +
                "wardrobe closet mirror sink tap bath shower toilet towel soap shampoo toothbrush toothpaste brush comb razor tissue nappy " +
                "laundry washing dryer iron vacuum broom mop bucket bin rubbish recycling roof ceiling wall floor stair step hall hallway " +
                "lounge deck patio balcony fence gate driveway lawn hedge mower tool hammer drill screw nail paint painting ladder rope tape " +
                "glue scissor knife fork spoon plate bowl cup mug pot pan lid jar bottle tin can lunchbox container foil napkin diet snacking " +
                "cereal porridge oat toast sandwich wrap burger pie pizza noodle curry stew roast sausage bacon ham steak mince tuna salmon " +
                "prawn avocado broccoli cabbage cauliflower lettuce cucumber capsicum pumpkin corn pea bean lentil mushroom spinach celery " +
                "kumara herb spice ginger chilli grape pear peach plum mango melon kiwifruit strawberry blueberry raspberry lime coconut " +
                "raisin almond yoghurt yogurt cream custard jam jelly marmite vegemite mustard mayo mayonnaise ketchup gravy stock vinegar " +
                "dessert pudding muffin scone slice cracker chip crisp lolly sweet candy treat gum coke cola lemonade fizz soda smoothie " +
                "whisky gin vodka rum cider cocktail champagne ice baking cooking eating drinking brunch supper picnic barbecue bbq takeaway " +
                "leftover menu cafe restaurant pub bar body belly tummy throat tongue lip chin cheek forehead eyebrow beard moustache thumb " +
                "thigh calf calve hip waist rib spine lung liver kidney brain nerve muscle joint shin heel ache cough sneeze rash itch bruise " +
                "burn cramp wound virus bug germ allergie symptom dose vitamin supplement plaster bandage mask jab checkup " +
                "test result scan weight height exercise workout stretch sleeping nap dream stress mood energy health fitness " +
                "breath sweat tear voice sight hearing twin coin budget saving save spending spend cost fee charge payment wage salary income " +
                "pension bonus debt credit debit atm invoice receipt refund discount sale deal bargain voucher coupon subscription tip power " +
                "rate share interest fund investment profit travel travelling journey flight airport airline ticket hotel motel hostel booking " +
                "reservation suitcase luggage visa map route tour tourist vacation cruise camp tent caravan campervan cabin " +
                "walking track trail swim swimming station platform taxi uber lift ride driving parking carpark traffic motorway " +
                "highway roundabout bridge tunnel corner warrant rego tyre tire wheel engine brake gear seat seatbelt boot bonnet windscreen " +
                "helmet ute trailer work working career boss deadline project report presentation interview contract task " +
                "roster overtime retirement retired training course lesson homework assignment exam study degree certificate uniform badge " +
                "locker photocopier document file folder form envelope stamp parcel package delivery post mail courier signature moment decade " +
                "century past future present weekday fortnight midday midnight noon sunrise sunset dawn dusk daily weekly monthly yearly soon " +
                "later already recent usual regular routine schedule age temperature forecast storm thunder lightning hail frost fog mist " +
                "cloud sky sunny rainy windy cloudy sunshine sunscreen umbrella raincoat gumboot heatwave drought flood earthquake air " +
                "dust smoke fire flame shopping grocerie grocery trolley basket mall market dairy checkout queue till brand gift wrapping dres " +
                "skirt jean trouser jumper hoodie sweater cardigan vest scarf glove belt tie suit underwear bra pyjama slipper sneaker sandal " +
                "handbag backpack wallet purse sunglasse necklace bracelet earring jewellery makeup lipstick perfume toy doll puzzle " +
                "board match race score goal win winner loser player coach radio " +
                "playlist album concert gig show series episode channel netflix video dvd theatre stage magazine newspaper chapter " +
                "thought feeling memory memorie secret joke mistake accident trouble issue noise sound smell taste mess seed soil " +
                "compost hose weed bush leaf branch root log stick rock sand mud puddle valley forest field farm ant fly spider wasp " +
                "mosquito rat insect worm bird feather nest collar leash kennel cage litter kind sort type piece bit lot pair group set row " +
                "line edge shape square circle round sharp soft smooth rough dirty broken empty loud quiet dark bright cheap expensive free " +
                "fresh spare extra main real normal strange special perfect ready safe dangerous important possible different similar certain " +
                "other another same own able making made doing talking getting being having using trying waiting sitting standing lying " +
                "running moving opening closing reading writing watching listening speaking saying telling asking buying selling paying " +
                "bringing carrying holding putting wearing cleaning fixing building breaking cutting helping playing living staying visiting " +
                "starting stopping finishing changing growing stay finish change grow listen speak sit stand lie laugh cry smile play"
            ).split(' ').mapTo(HashSet(), ::stem)
        private val PETS = setOf("dog", "cat", "horse", "pony", "puppy", "kitten", "rabbit", "bunny", "bird", "budgie", "parrot", "fish", "goldfish", "hamster", "tortoise", "turtle", "lizard", "goat", "sheep", "lamb", "cow", "pig", "chicken", "hen", "duck")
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
        private val QUESTIONS = ASKING + setOf("what", "who", "why", "where", "when", "which", "how", "whats", "whos")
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
        private val CARING = setOf("took", "take", "walk", "walked", "feed", "fed", "gave", "wash", "washed", "brush", "brushed", "left", "love", "miss")
        private val ME_OR_US = setOf("me", "us")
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

        /** Equal, two forms of one word, or both all letters with the same first six ("allergic", "allergy"). */
        fun sameWord(a: String, b: String): Boolean {
            if (a == b) return true
            if (a.length < MIN_PREFIX || b.length < MIN_PREFIX || !a.regionMatches(0, b, 0, MIN_PREFIX)) return isFormOf(a, b)
            return a.all(Char::isLetter) && b.all(Char::isLetter)
        }

        private val IRREGULAR = mapOf(
            "took" to "take", "taken" to "take", "drove" to "drive", "driven" to "drive", "ate" to "eat", "eaten" to "eat", "taught" to "teach",
            "ran" to "run", "swam" to "swim", "grew" to "grow", "grown" to "grow", "sang" to "sing", "wrote" to "write", "written" to "write",
            "kept" to "keep", "left" to "leave", "made" to "make", "rode" to "ride", "ridden" to "ride", "wore" to "wear", "worn" to "wear",
            // Only by name: "brother" is no form of "broth", nor "corner" of "corn".
            "teacher" to "teach", "painter" to "paint", "gardener" to "garden",
        )

        /** "live", "lived" and "living"; "took" and "take"; "teach" and "teacher" (#3050). */
        private fun isFormOf(a: String, b: String): Boolean {
            if (IRREGULAR[a] == b || IRREGULAR[b] == a) return true
            if (a.length < 3 || b.length < 3 || !a.regionMatches(0, b, 0, 2)) return false
            if (!isInflected(a) && !isInflected(b)) return false
            val forms = baseForms(a)
            return baseForms(b).any { it in forms }
        }

        private fun isInflected(word: String): Boolean =
            word.endsWith("ing") || word.endsWith("ed") || word.endsWith("ie") || word in IRREGULAR

        private fun baseForms(word: String): Set<String> = buildSet {
            add(IRREGULAR[word] ?: word)
            when {
                word.length > 4 && (word.endsWith("ied") || word.endsWith("ie")) -> add(word.substringBeforeLast("ie") + "y")
                word.length > 4 && word.endsWith("ing") -> addAll(verbs(word.dropLast(3)))
                word.length > 4 && word.endsWith("ed") && !word.endsWith("eed") -> addAll(verbs(word.dropLast(2)))
            }
        }

        /** The verbs that lose "ing" or "ed" to become [rest]: "liv" is live, "runn" run, "work" work. */
        private fun verbs(rest: String): List<String> {
            val vowels = rest.count { it in "aeiouy" }
            val last = rest.lastOrNull() ?: return emptyList()
            return when {
                vowels == 0 || rest.length < 2 -> emptyList()
                rest.length > 2 && last == rest[rest.length - 2] -> listOf(rest, rest.dropLast(1))
                // One short syllable doubles its last letter ("running"), so a single one lost an "e" ("living").
                vowels == 1 && last !in "aeiouywx" && rest[rest.length - 2] in "aeiou" -> listOf(rest + "e")
                else -> listOf(rest, rest + "e")
            }
        }

        /** The first letters that every form of [word] has, for [mayHave]. */
        fun beginnings(word: String): Set<String> {
            val base = IRREGULAR[word] ?: word
            return (setOf(word, base) + IRREGULAR.filterValues { it == base }.keys).mapTo(HashSet()) { it.take(if (it.length > 3) 3 else 2) }
        }

        /** True when a word of [text] starts with one of [beginnings]. Cheap: nothing is split. An apostrophe is no letter. */
        fun mayHave(text: String, beginnings: Collection<String>): Boolean {
            var isStart = true
            for (i in text.indices) {
                val c = text[i]
                if (c == '\'' || c == '’') continue
                val isLetter = c.isLetterOrDigit()
                if (isStart && isLetter && beginnings.any { startsAt(text, i, it) }) return true
                isStart = !isLetter
            }
            return false
        }

        private fun startsAt(text: String, from: Int, beginning: String): Boolean {
            var at = from
            for (c in beginning) {
                while (at < text.length && (text[at] == '\'' || text[at] == '’')) at++
                if (at >= text.length || text[at].lowercaseChar() != c) return false
                at++
            }
            return true
        }

        /** Shared words as a share of all the words of both sides. */
        fun similarity(a: Set<String>, b: Set<String>): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val shared = a.count { w -> b.any { sameWord(w, it) } }
            return shared.toDouble() / (a.size + b.size - shared).coerceAtLeast(1)
        }
    }
}
