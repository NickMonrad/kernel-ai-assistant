package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.DeletedMessages
import com.kernel.ai.core.memory.repository.ForgetMessageSource
import com.kernel.ai.core.memory.repository.ForgetUndone
import com.kernel.ai.core.skills.ForgetUndoWords
import com.kernel.ai.core.skills.QuickIntentRouter
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** A saved memory the forget intent can match: a core memory or an episodic one (#2581). */
data class ForgetMemoryCandidate(val id: String, val text: String, val isCore: Boolean, val conversationId: String? = null)

/** What a forget turn did: a question to answer yes to, a forget that ran, one that was undone (#2960), or nothing (#2939). */
enum class ForgetOutcome { QUESTION, FORGOTTEN, UNDONE, NOT_ACTED }

/**
 * The memories a "forget that …" question is waiting on (#2581). Set by forget_memory when it finds matches. Held
 * for [TIMEOUT_MS] only. confirm_forget_memory acts on them only when the ids it is given are exactly the held ids, so
 * a stale or other-chat yes cannot delete a different memory. Cleared on no, on other input, on a new chat and on failure.
 */
@Singleton
class ForgetMemoryPending @Inject constructor() {
    /** Clock for expiry. Tests replace it. */
    var nowMs: () -> Long = { System.currentTimeMillis() }

    /** What a confirm turn finds for the ids it was given. */
    sealed interface Hold {
        data class Held(val ask: ForgetAsk) : Hold
        object Expired : Hold
        object None : Hold
    }

    private data class Offer(val ask: ForgetAsk, val offeredAtMs: Long)

    private val held = AtomicReference<Offer?>(null)

    /** What the last forget turn did. The chat reads this flag, not the reply's words (#2939). */
    @Volatile var lastOutcome: ForgetOutcome = ForgetOutcome.NOT_ACTED

    /** The id of the user message being handled, set by the chat before a turn runs; the matcher leaves it out (#2939). */
    @Volatile var requestMessageId: String? = null

    /** Holds what the question just asked said (#2954). A question about nothing clears the hold. */
    fun offer(ask: ForgetAsk) = held.set(if (ask.ids.isEmpty()) null else Offer(ask, nowMs()))

    fun isAwaitingConfirmation(): Boolean = live() != null

    /** The params the chat turn passes to confirm_forget_memory: every id the question was about, or null. */
    fun pendingParams(): Map<String, String>? =
        live()?.ask?.let {
            mapOf(PARAM_IDS to it.ids.joinToString(","), PARAM_MEMORY_COUNT to it.offered.size.toString())
        }

    fun clear() = held.set(null)

    /**
     * What is held for [requestedIds]. The hold is kept when they match and the user has not yet chosen (a which-one
     * question), and released on expiry or any mismatch, so a stale or other-chat yes cannot be retried.
     */
    fun peek(requestedIds: List<String>): Hold {
        val h = held.get() ?: return Hold.None
        if (nowMs() - h.offeredAtMs > TIMEOUT_MS) {
            held.compareAndSet(h, null)
            return Hold.Expired
        }
        if (requestedIds.isEmpty() || requestedIds.toSet() != h.ask.ids.toSet()) {
            held.compareAndSet(h, null)
            return Hold.None
        }
        return Hold.Held(h.ask)
    }

    private fun live(): Offer? {
        val h = held.get() ?: return null
        if (nowMs() - h.offeredAtMs > TIMEOUT_MS) {
            held.compareAndSet(h, null)
            return null
        }
        return h
    }

    companion object {
        const val TIMEOUT_MS = 120_000L
        const val PARAM_IDS = "memory_ids"
        const val PARAM_MEMORY_COUNT = "memory_count"
        const val PARAM_CHOICE = "choice"
        const val PARAM_REPLY_ID = "reply_id"
    }
}

/**
 * Text match of a forget phrase against saved memories (#2581). Words are lower-cased, "'s" and apostrophes dropped,
 * stop words removed, a plural "s" stripped. A memory matches when most of the phrase's words are in it (query
 * coverage) and the memory is not mostly unrelated (memory coverage), and when both sides agree on negation.
 * Words that appear in most memories (a name, common words) are ignored; a phrase made only of those matches nothing.
 * Nothing is deleted here: the caller asks first.
 */
object ForgetMemoryMatcher {
    /** Share of the phrase's words that must appear in the memory. */
    const val MIN_QUERY_COVERAGE = 0.75

    /** Share of the memory's words that must come from the phrase. */
    const val MIN_MEMORY_COVERAGE = 0.25

    /** Most memories offered at once. */
    const val MAX_MATCHES = 5

    /** Two memories this similar (word overlap) are the same fact said twice. */
    const val NEAR_DUPLICATE_SIMILARITY = 0.6

    private const val COMMON_SHARE = 0.4
    private const val COMMON_MIN_CANDIDATES = 5

    private data class Scored(val candidate: ForgetMemoryCandidate, val queryCoverage: Double, val memoryCoverage: Double, val length: Int)

    /** Lower-case stems of the meaningful words in [text]. */
    fun tokens(text: String): List<String> = ForgetText(text).tokens

    /**
     * True when [memory] is about [thing], as in "the boat" (#3179). All its words must be there. One word must also be something someone
     * has or names ("I have a boat"), and the whole noun: "forget the milk" stays "never mind" for a person with "a milk allergy".
     */
    fun isAbout(thing: String, memory: String): Boolean {
        val words = tokens(thing).toSet()
        if (words.isEmpty() || !tokens(memory).containsAll(words)) return false
        val name = thing.trim().substringAfter(' ').trim()
        return words.size > 1 || Regex("(?:\\b(?:my|our|your|his|her|their|an?|the)|['’]s)\\s+${Regex.escape(name)}$NOUN_ENDS", RegexOption.IGNORE_CASE).containsMatchIn(memory)
    }

    /** What may come after a whole noun. Any other word can make it longer: "milk allergy", "bus stop". */
    private const val NOUN_ENDS =
        "(?=\\s*(?:$|[.,;:!?)])|\\s+(?:called|named|is|are|was|were|has|had|in|at|on|by|near|for|from|to|of|with|and|or|but|that|which|who)\\b)"

    private val ABBREVIATION = Regex("\\b(Dr|Mr|Mrs|Ms|St|Jr|Sr|Prof)\\.")

    /** A stop ends a sentence only when a space or the end follows, so "7.30" stays whole (#2939). */
    private val SENTENCE_BREAK = Regex("[.!?;]+(?=\\s|$)|\\n+")
    private val SOFT_BREAK = Regex(",\\s*|\\s+(?:but|and)\\s+", RegexOption.IGNORE_CASE)

    /** Words that start a new statement after a comma or "but" (#2939). */
    private val SUBJECTS = setOf(
        "i", "he", "she", "they", "we", "it", "you", "there", "this", "that",
        "my", "our", "his", "her", "their", "the",
    )

    /** Words that start a new statement after "and" only when a verb follows them: "my new one is ..." (#2939). */
    private val AND_OWNERS = setOf("my", "our")
    private val VERBS = setOf(
        "is", "are", "was", "were", "be", "has", "have", "had", "live", "lives", "lived", "work", "works", "called",
        "got", "will", "am", "isn't", "wasn't",
    )

    /**
     * The sentences of [text], with "Dr." and similar kept whole (#2939). Shared by the request and the chat messages,
     * so both split the same way.
     */
    fun sentenceParts(text: String): List<String> {
        val withoutAbbreviationDots = ABBREVIATION.replace(text) { it.groupValues[1] }
        return withoutAbbreviationDots.split(SENTENCE_BREAK).map { it.trim() }.filter { it.isNotEmpty() }
    }

    /**
     * The clauses of [text] (#2939). Splits at a sentence end, and at a comma or "but" when a new subject follows
     * ("..., my new one is ...", "..., he's called Max", "..., Max is my brother"). "and" splits only before "my" or
     * "our" followed by a verb ("... and my new one is ..."), so "my mum and dad" and "Hemi and Mere" stay whole.
     */
    fun clauses(text: String): List<String> =
        sentenceParts(text).flatMap { splitAtNewSubject(it) }.filter { it.isNotEmpty() }

    private fun splitAtNewSubject(sentence: String): List<String> {
        val parts = mutableListOf<String>()
        var start = 0
        for (m in SOFT_BREAK.findAll(sentence)) {
            val separator = m.value.trim().lowercase()
            val rest = sentence.substring(m.range.last + 1).trimStart()
            if (startsNewStatement(separator, rest)) {
                parts += sentence.substring(start, m.range.first).trim()
                start = m.range.last + 1
            }
        }
        parts += sentence.substring(start).trim()
        return parts
    }

    private fun startsNewStatement(separator: String, rest: String): Boolean {
        val words = rest.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val first = words.firstOrNull() ?: return false
        val word = first.takeWhile { it.isLetter() || it == '\'' || it == '’' }.replace('’', '\'').lowercase().substringBefore('\'')
        return when (separator) {
            "and" -> word in AND_OWNERS && words.drop(1).take(4).any { it.lowercase().trim('.', ',') in VERBS }
            // A capitalised name followed by a verb: ", Max is my brother".
            else -> word in SUBJECTS || (
                first.first().isUpperCase() && words.getOrNull(1)?.lowercase()?.trim('.', ',') in VERBS
                )
        }
    }

    /** The forget clause of the request [text]: its first part (#2939). */
    fun clause(text: String): String = requestParts(text).firstOrNull().orEmpty()

    /**
     * What the request [text] says beside the forget clause that is a new statement: "he's called Max" (#3006). It has its
     * own subject and verb and follows a complete first part, so "Kiri, my cousin, works at the mill" and "on Tuesdays, I go
     * to yoga" have none. Thanks, a reason ("because …"), a question and a remark about the request or the forgotten thing
     * ("it's wrong", "she was my fish") are none either.
     */
    fun newStatements(text: String): List<String> {
        val sentences = sentenceParts(singleSpaced(text))
        val first = firstSentenceParts(sentences.firstOrNull() ?: return emptyList())
        val beside = if (COMPLETE.containsMatchIn(first[0])) first.drop(1) else emptyList()
        return (beside + sentences.drop(1).flatMap { splitAtNewSubject(it) }).filter { part ->
            val said = part.replaceFirst(STATEMENT_LEAD, "")
            !part.endsWith("?") && NEW_STATEMENT.containsMatchIn(said) && !REMARK.containsMatchIn(said)
        }
    }

    /** The clauses of a forget request: the forget clause first, and everything that is said beside it. */
    internal fun requestParts(text: String): List<String> {
        val sentences = sentenceParts(singleSpaced(text))
        return firstSentenceParts(sentences.firstOrNull() ?: return emptyList()) + sentences.drop(1)
    }

    /**
     * The first sentence of a request, split as [clauses] does, and also at ", actually I live in Napier" and where the same
     * thing gets a second name with no comma, as speech gives it: "my dog is called biscuit he's called max" (#3006).
     */
    private fun firstSentenceParts(sentence: String): List<String> {
        val parts = splitAtNewSubject(sentence)
        val first = parts[0]
        val cut = SECOND_NAME.find(first)?.groups?.get(1)?.range
            ?: CORRECTION_BREAK.find(first)?.range?.takeIf { COMPLETE.containsMatchIn(first.substring(0, it.first)) }
            ?: return parts
        return listOf(first.substring(0, cut.first).trim(), first.substring(cut.last + 1).trim()) + parts.drop(1)
    }

    /** One space for each run of them, so that no pattern below reads a long run again and again. Line ends stay. */
    private fun singleSpaced(text: String): String = text.trim().replace(SPACES, " ")
    private val SPACES = Regex("[^\\S\\n]+")

    /** A word with no comma after it. */
    private const val W = "[^\\s,]+"
    private const val LEAD_WORDS = "(?:actually|now|instead|no|turns out|these days)"
    private const val PRONOUN = "(?:i|he|she|they|we|it)"
    private const val OWNER = "(?:my|our|his|her|their|its|the)"
    internal const val STATEMENT_VERB =
        "(?:is|isn['’]t|are|aren['’]t|was|were|has|had|have|lives?|works?|likes?|loves?|hates?|prefers?|goes|got|went|came|left|became|will|\\p{L}{2,}ed)"

    private val CORRECTION_BREAK = Regex(", (?=$LEAD_WORDS,? (?:$PRONOUN|my)\\b)", RegexOption.IGNORE_CASE)

    /**
     * "my dog is called biscuit | he's called max", "my dog's name is Biscuit and his name is Max": one plain subject, its
     * name, and straight after it a second name. Anything between them ("Jo reckons her real name is …") is no second name.
     * Group 1 is what lies between.
     */
    private val SECOND_NAME = Regex(
        "^(?i:$OWNER (?:[^\\s,'’]+ ){1,2}?(?:is|was) (?:called|named)|$OWNER (?:$W )?\\p{L}+['’]s name (?:is|was)|(?:my|his|her|its|their) name is|" +
            "(?:he|she|it|they)(?:['’]?(?:s|re)| is| are) (?:called|named)) " +
            "(?:(?:\\p{Lu}[^\\s,]* ){1,2}?\\p{Lu}[^\\s,]*|$W)" +
            "((?i:(?: and| but)?(?: remember(?: that)?)?) )" +
            "(?i:(?:he|she|it|they)(?:['’]?(?:s|re)| is| are) (?:now )?(?:called|named)|(?:his|her|its|their) name is) (?!(?i:that|this|so|after|by|what)\\b)\\S",
    )

    /** A part that can stand alone: a statement, or a thing that belongs to someone ("my old address", "Mum's birthday"). */
    private val COMPLETE = Regex(
        "^(?!(?:when|if|since|after|before|while|because|as|once|until|on|in|at|for|from|with|during|every|last|next|this|that)\\b)" +
            "(?:$PRONOUN(?:['’]\\p{L}+)? \\S|$OWNER \\S|(?:$W )?\\p{L}+['’]s \\S|(?:$W ){1,3}?$STATEMENT_VERB(?: |$))",
        RegexOption.IGNORE_CASE,
    )

    private val STATEMENT_LEAD = Regex("^(?:(?:$LEAD_WORDS|oh|well|and|but|also),? ){1,3}", RegexOption.IGNORE_CASE)

    /** A subject with a verb and no comma between them: "he's called …", "I eat …", "my new one is …", "Max is …". */
    private val NEW_STATEMENT = Regex(
        "^(?:(?i:$PRONOUN)(?:['’]\\p{L}+)? \\S" +
            "|(?i:$OWNER) (?:$W ){1,5}?(?i:$STATEMENT_VERB)(?: |$)|(?i:$OWNER) (?:$W ){0,3}?\\p{L}+['’]s (?i:called|named|now|in|at|on)\\b" +
            "|(?i:$OWNER) (?i:name)['’]s " +
            "|(?!(?i:who|what|where|when|why|how|which|this|that|there|here|you)\\b)\\p{Lu}$W (?:\\p{Lu}$W )?(?i:$STATEMENT_VERB)(?: |$))",
    )

    /** About the request ("I don't need it", "I told you") or about what is forgotten ("it's wrong", "she was my fish"). */
    private val REMARK = Regex(
        "\\byou(?:['’]\\p{L}+|r)?\\b|^(?:he|she|it|they) (?:was|were|wasn['’]t|weren['’]t|used to)\\b" +
            "|^i(?:['’]m| am| was)? (?:(?:just|only|so|really) )?(?:sorry|joking|kidding|wrong|sold it$|got (?:muddled|confused|mixed up)|made (?:a mistake|(?:it|that) up)|changed my mind|" +
            "got (?:it|that) wrong|mean|meant|said|hope|appreciate|(?:don['’]t|do not|no longer) (?:need|want|care|like) (?:it|that|this))\\b" +
            "|^i['’]d (?:appreciate|like|love|rather|prefer)\\b" +
            "|^it (?:doesn['’]t|does not|never|got) " +
            "|^(?:i|we|he|she|they)(?:['’](?:s|ve)| has| have)? moved on$" +
            "|(?:['’]s|\\b(?:is|are|isn['’]t|aren['’]t)) (?:(?:not|no|longer|just|all|a|an|so|really|very|too|been) ){0,3}" +
            "(?:true|right|correct|wrong|incorrect|old|outdated|out of date|changed|private|personal|important|relevant|embarrassing|nonsense|mistake|joke|typo|lie|thing)" +
            "(?: (?:now|any ?more|information|info))?$",
        RegexOption.IGNORE_CASE,
    )

    /**
     * A forget phrase needs two words that say something to hide chat messages; one ("my car", "I've got a dog") is too
     * broad (#2939, #2954). A naming word counts as the second one: "my dog's name".
     */
    fun isSpecificEnough(clause: String): Boolean =
        ForgetText(clause).let { it.on(it.basis).size } >= 2 || STATEMENT.containsMatchIn(clause)

    /** "I'm diabetic" states a fact, and the question quotes it, so one word of it is enough to check messages (#2939). */
    private val STATEMENT = Regex("\\b(?:i'm|i’m|i am)\\b", RegexOption.IGNORE_CASE)

    /**
     * Every candidate that matches [query], best first, with no cap: both coverage bars, and the same negation. A word counts as common when it is in more than
     * [COMMON_SHARE] of the candidates and in at least [commonMinDocuments] of them (#2939: chat sentences need the
     * absolute floor, so a name used a few times is not treated as common).
     */
    fun allMatches(
        query: String,
        candidates: List<ForgetMemoryCandidate>,
        commonMinDocuments: Int = 0,
    ): List<ForgetMemoryCandidate> {
        return allMatches(ForgetText(query), candidates.map { it to ForgetText(it.text) }, commonMinDocuments)
    }

    /**
     * The same for texts that are already split into words. [memories] may leave out texts without any word of [asked]:
     * they cannot match, and only count in [total], which is asked for when a word is in enough texts to be common.
     */
    internal fun allMatches(
        asked: ForgetText,
        memories: List<Pair<ForgetMemoryCandidate, ForgetText>>,
        commonMinDocuments: Int = 0,
        total: () -> Int = { memories.size },
    ): List<ForgetMemoryCandidate> {
        val basis = asked.basis
        val queryWords = asked.on(basis).let { it - commonWords(memories.map { (_, m) -> m.on(basis) }, commonMinDocuments, it, total) }
        return memories.mapNotNull { (candidate, text) -> score(candidate, asked, text, queryWords, text.on(basis)) }
            .sortedWith(BEST_FIRST)
            .map { it.candidate }
    }

    private fun commonWords(texts: List<Set<String>>, minDocuments: Int, wanted: Set<String>, total: () -> Int): Set<String> {
        val often = wanted.associateWith { w -> texts.count { w in it } }.filterValues { it > 0 && it >= minDocuments }
        if (often.isEmpty()) return emptySet()
        val size = total()
        return if (size < COMMON_MIN_CANDIDATES) emptySet() else often.filterValues { it > size * COMMON_SHARE }.keys
    }

    private fun score(
        candidate: ForgetMemoryCandidate,
        asked: ForgetText,
        text: ForgetText,
        queryWords: Set<String>,
        words: Set<String>,
        userName: Set<String> = emptySet(),
    ): Scored? {
        if (queryWords.isEmpty() || words.isEmpty()) return null
        val shared = queryWords.filterTo(HashSet()) { it in words }
        val queryCoverage = shared.size.toDouble() / queryWords.size
        val memoryCoverage = shared.size.toDouble() / words.size
        if (queryCoverage < MIN_QUERY_COVERAGE || memoryCoverage < MIN_MEMORY_COVERAGE) return null
        if (asked.negates(userName) { it in shared } != text.negates(userName) { it in shared }) return null
        return Scored(candidate, queryCoverage, memoryCoverage, candidate.text.length)
    }

    private val BEST_FIRST = compareByDescending<Scored> { it.queryCoverage }
        .thenByDescending { it.memoryCoverage }
        .thenBy { it.length }

    /**
     * The core memories that [query] names, best first (#2954): those that [strictMatches] finds, or, when it finds none,
     * those that share enough words. A wrong offer costs the user one "no"; a miss leaves the fact in every later search.
     *
     * [newValue] is what was just saved in place of "my old address". Only then is the old one also searched for without "old" (#3051).
     */
    fun coreMatches(query: String, core: List<ForgetMemoryCandidate>, userName: Set<String>, newValue: String? = null): List<ForgetMemoryCandidate> {
        val asked = ForgetText(query)
        val memories = core.map { it to ForgetText(it.text) }
        val strict = strictMatches(asked, memories, userName)
        // A request about the name itself has no looser form: "Nick's cat's name" is not Nick's name.
        val found = if (strict.isNotEmpty() || asked.isAboutMyName(userName)) strict else looseMatches(asked, memories, userName)
        if (found.isNotEmpty() || newValue == null) return found
        // "My old address" was saved as "my address": it became old later. A memory of the new one is not it, with or without its town.
        val value = newValue.substringBefore(',')
        val plain = OLD_RE.replace(query, "$1 ")
        return if (plain == query) found else coreMatches(plain, core.filterNot { NEW_RE.containsMatchIn(it.text) || it.text.contains(value, ignoreCase = true) }, userName)
    }

    private val OLD_RE = Regex("^((?:$OWNER|(?:$W )?\\p{L}+['’]s)) (?:old|previous|former) (?=\\S)", RegexOption.IGNORE_CASE)
    private val NEW_RE = Regex("\\bnew\\b", RegexOption.IGNORE_CASE)

    /** All the words count, naming words too, and a general verb is a word like any other. Never an opposite. */
    private fun looseMatches(
        asked: ForgetText,
        memories: List<Pair<ForgetMemoryCandidate, ForgetText>>,
        userName: Set<String>,
    ): List<ForgetMemoryCandidate> {
        val words = asked.tokens.toSet() - commonWords(memories.map { it.second.tokens.toSet() }, 0, asked.tokens.toSet()) { memories.size }
        return memories.filter { (_, m) -> !asked.isOppositeOf(m) && (words - userName).any { it in m.tokens } }
            .mapNotNull { (c, m) -> score(c, asked, m, words, m.tokens.toSet(), userName) }
            .sortedWith(BEST_FIRST)
            .map { it.candidate }
    }

    /**
     * A core memory has no chat link that could confirm a loose match, so on top of [allMatches]:
     * - the user's name ([userName]) never counts, except in a request about the name itself;
     * - a word that most memories have still has to be found; it only can't be the one word that makes the match;
     * - a general verb is left out only when two other words are left, and the memory does not say a different one
     *   ("I hate coriander" is not "loves coriander");
     * - "I have / own / got a boat" needs a memory that says someone has it.
     */
    private fun strictMatches(
        asked: ForgetText,
        memories: List<Pair<ForgetMemoryCandidate, ForgetText>>,
        userName: Set<String>,
    ): List<ForgetMemoryCandidate> {
        if (asked.isAboutMyName(userName)) {
            val value = asked.askedName - userName
            return memories.filter { (_, m) ->
                m.givesUserName(userName + asked.askedName) && m.content.containsAll(value) &&
                    asked.negates(userName) { it in value } == m.negates(userName) { it in value }
            }.map { it.first }
        }
        val basis = asked.basis
        fun wordsOf(t: ForgetText) = (t.on(basis) - userName).ifEmpty { t.on(basis) }
        val all = wordsOf(asked)
        val rare = all - commonWords(memories.map { wordsOf(it.second) }, 0, all) { memories.size }
        val verbs = all intersect ForgetSummaryMatcher.GENERIC
        val things = all - verbs
        val fits = memories.filter { (_, m) ->
            if (asked.isOppositeOf(m)) {
                false
            } else if (all.size == 1) {
                !asked.saysIHave || m.saysHas
            } else {
                val said = m.content intersect ForgetSummaryMatcher.GENERIC
                verbs.isEmpty() || said.isEmpty() || (verbs intersect said).isNotEmpty()
            }
        }
        val scored = fits.filter { (_, m) -> rare.any { it in wordsOf(m) } }
            .mapNotNull { (c, m) -> score(c, asked, m, all, wordsOf(m), userName) }
            .sortedWith(BEST_FIRST)
            .map { it.candidate }
        val stated = fits.filter { (_, m) ->
            listOf(all, things).any { it.size >= 2 && ForgetSummaryMatcher.covers(it, asked, m, wordsOf(m), userName) }
        }.map { it.first }
        return (scored + stated).distinctBy { it.id }
    }

    /** True when every pair in [candidates] shares most of its words: one fact said more than once. */
    fun nearDuplicates(candidates: List<ForgetMemoryCandidate>): Boolean {
        val sets = candidates.map { ForgetText(it.text).content }
        return sets.indices.all { i ->
            (i + 1 until sets.size).all { j -> jaccard(sets[i], sets[j]) >= NEAR_DUPLICATE_SIMILARITY }
        }
    }

    private fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        return a.intersect(b).size.toDouble() / a.union(b).size
    }

    /** The memories a [choice] ("all", "both", "last" or a 1-based number) picks from [matches], or null when it fits none. */
    fun selection(matches: List<ForgetMemoryCandidate>, choice: String): List<ForgetMemoryCandidate>? = when (choice) {
        "all" -> matches
        "both" -> matches.takeIf { matches.size == 2 }
        "last" -> matches.lastOrNull()?.let { listOf(it) }
        else -> choice.toIntOrNull()?.takeIf { it in 1..matches.size }?.let { listOf(matches[it - 1]) }
    }
}

/** One chat message with the stated text split into sentences; [sentenceTokens] keeps each sentence's stems (#2939). */
data class ForgetMessageCandidate(
    val id: String,
    val conversationId: String,
    val sentenceTokens: List<Set<String>>,
    /** The sentence that matched, as written, shortened for a question (#2939). */
    val quote: String = "",
    /** The whole message, to tell at the yes whether it is still the one that was asked about (#2954). */
    val text: String = "",
    /** The sentence that matched, in full. */
    val sentence: String = "",
    /** It says more than what is being forgotten, or is about someone else, so it is always quoted (#2954). */
    val saysMore: Boolean = false,
    /** The saved memories, by their place in the plan, that a sentence states or whose name it uses (#3050). */
    val statedMemories: Set<Int> = emptySet(),
    /** "user" or "assistant". */
    val role: String = "user",
    /** Not found by its words: a memory that goes was made from it (#3278). It is hidden, and never offered for deleting. */
    val isLinkOnly: Boolean = false,
)

/**
 * Finds the chat messages that state a forgotten fact (#2939). A message counts when one of its sentences passes the
 * memory matcher's rules, applied to the whole corpus of sentences, so words shared by most messages are ignored.
 * A message that states a saved memory's fact shares at least half of that memory's words in one sentence.
 * The user's messages and Jandal's replies are both read, in every chat, whatever the question before a reply was; what
 * a reply must say on top of the words is in [ForgetText.says] (#3050).
 * Lexical only: it works without the embedding model. Forget requests are not candidates: they are marked "command" in
 * the store. Known limits: paraphrases, pronouns, facts split across messages.
 */
object ForgetMessageMatcher {
    const val MIN_MEMORY_SHARE = 0.5

    /** A word must be in at least this many sentences to count as common (#2939). */
    private const val COMMON_MIN_SENTENCES = 10

    /** The sentences of [content], trimmed, without empty ones. */
    fun sentences(content: String): List<String> = ForgetMemoryMatcher.sentenceParts(content)

    /**
     * Messages with a sentence that matches [query], or that states one of [memories], the saved memories that go with it.
     * Sentences are split once.
     */
    fun matchingMessages(
        query: String,
        messages: List<ForgetMessageSource>,
        userName: Set<String> = emptySet(),
        memories: List<String> = emptyList(),
    ): List<ForgetMessageCandidate> {
        // The forget request itself is excluded by the caller (NativeIntentHandler.planForget).
        val asked = ForgetText(query)
        val facts = listOf(asked) + memories.map(::ForgetText)
        val needed = beginnings(asked, facts, userName)
        // Most messages have no word of any fact. Those are not split; they only count when a word may be common (#3050).
        val (eligible, others) = messages.filter { it.content.isNotBlank() }.partition { needed == null || ForgetText.mayHave(it.content, needed) }
        val split = eligible.map { m -> sentences(m.content).map(::ForgetText) }
        val quotes = LinkedHashMap<Int, ForgetText>()
        val stating = HashMap<Int, MutableSet<Int>>()
        fun byUser(i: Int) = eligible[i].role == "user"
        if (asked.isAboutMyName(userName)) {
            // Jandal uses the name in many replies. Only a sentence that gives the name states it (#2954).
            split.forEachIndexed { i, ss -> ss.firstOrNull { givesName(it, asked, byUser(i), userName) }?.let { quotes[i] = it } }
        } else {
            val corpus = split.flatMapIndexed { i, ss ->
                ss.mapIndexed { j, sentence -> ForgetMemoryCandidate(id = "$i|$j", text = sentence.text, isCore = false) to sentence }
            }
            // allMatches is best first, so the first sentence hit for a message is its best one: the one quoted.
            val covered = HashSet<ForgetText>()
            ForgetMemoryMatcher.allMatches(asked, corpus, COMMON_MIN_SENTENCES) { corpus.size + others.sumOf { sentences(it.content).size } }.forEach { hit ->
                val (i, j) = hit.id.split('|').map { it.toInt() }
                val sentence = split[i][j]
                covered += sentence
                if (sentence.says(asked, byUser(i), userName, covered = true)) quotes.putIfAbsent(i, sentence)
            }
            // A longer sentence, other word forms, or only the name of the pet or person (#3050).
            val ambiguous = facts.filter { f -> f.givenName.isNotEmpty() && split.any { ss -> ss.any { it.namesAnother(f) } } }.toSet()
            split.forEachIndexed { i, ss ->
                facts.forEachIndexed { f, fact ->
                    val said = ss.firstOrNull { t ->
                        (t !in covered && t.says(fact, byUser(i), userName, covered = false)) ||
                            ((!byUser(i) || fact.namesPet) && fact !in ambiguous && t.usesName(fact.givenName, byUser(i)))
                    } ?: return@forEachIndexed
                    quotes.putIfAbsent(i, said)
                    if (f > 0) stating.getOrPut(i) { HashSet() } += f - 1
                }
            }
        }
        val wanted = (memories + query).flatMapTo(HashSet()) { ForgetText(it).content }
        return eligible.indices.filter { quotes.containsKey(it) }.map { i ->
            candidate(eligible[i], quotes.getValue(i).text, split[i], wanted, stating[i].orEmpty())
        }
    }

    /** [message], found by its [sentence]. [wanted]: the words that the quote should show. */
    internal fun candidate(
        message: ForgetMessageSource,
        sentence: String,
        sentences: List<ForgetText> = sentences(message.content).map(::ForgetText),
        wanted: Set<String> = ForgetText(sentence).content,
        statedMemories: Set<Int> = emptySet(),
    ) = ForgetMessageCandidate(
        id = message.id,
        conversationId = message.conversationId,
        sentenceTokens = sentences.map { it.tokens.toSet() }.filter { it.isNotEmpty() },
        quote = quoteOf(sentence, wanted),
        text = message.content,
        sentence = sentence,
        statedMemories = statedMemories,
        role = message.role,
    )

    private fun givesName(sentence: ForgetText, asked: ForgetText, byUser: Boolean, userName: Set<String>): Boolean {
        val name = asked.askedName.ifEmpty { userName }
        return asked.hasNegation == sentence.negatesNear { it in name } &&
            (sentence.givesUserName(name, name) || sentence.introduces(name, byUser))
    }

    /**
     * The ids of the [messages] with a sentence that states the whole of one of [facts], for a delete that asks about no
     * message (#3116): see [ForgetText.saysAllOf]. Rather misses one than hides one that only looks alike.
     */
    fun messagesStating(facts: List<String>, messages: List<ForgetMessageSource>, userName: Set<String>): Set<String> {
        val found = HashSet<String>()
        val split = HashMap<String, List<ForgetText>>()
        for (fact in facts.distinct().map(::ForgetText)) {
            val isName = fact.isAboutMyName(userName)
            // Every one of these must be in the message, so most messages are not split into sentences.
            val needed = if (isName) listOfNotNull(beginnings(fact, listOf(fact), userName)) else fact.toldBy(userName).map(::beginningsOf)
            if (needed.isEmpty()) continue
            for (m in messages) {
                if (m.id in found || !needed.all { ForgetText.mayHave(m.content, it) }) continue
                val byUser = m.role == "user"
                val isStated = split.getOrPut(m.id) { sentences(m.content).map(::ForgetText) }.any {
                    if (isName) givesName(it, fact, byUser, userName) else it.saysAllOf(fact, byUser, userName)
                }
                if (isStated) found += m.id
            }
        }
        return found
    }

    /** How the words start that a message must have one of to match anything, or null when that cannot be told. */
    private fun beginnings(asked: ForgetText, facts: List<ForgetText>, userName: Set<String>): Set<String>? {
        if (asked.isAboutMyName(userName)) {
            return asked.askedName.ifEmpty { userName }.takeIf { it.isNotEmpty() }?.flatMapTo(HashSet(), ForgetText::beginnings)
        }
        if (facts.any { it.bare.isEmpty() }) return null
        val words = facts.flatMapTo(HashSet()) { it.on(it.basis) }
        // "Taking up the cello" for "learning the cello" has the cello too, so an activity needs no words of its own.
        return words.flatMapTo(HashSet(), ::beginningsOf)
    }

    private fun beginningsOf(word: String): Set<String> =
        ForgetText.beginnings(word) + if (word == ForgetText.NAME) ForgetText.beginnings("call") else emptySet()

    /** [sentence] for a question. When the fact stands past the part that fits, the quote starts at its clause (#3050). */
    private fun quoteOf(sentence: String, wanted: Set<String>): String {
        if (sentence.length <= QUOTE_MAX) return sentence
        fun saidIn(text: String) = ForgetText(text).tokens.count { w -> wanted.any { ForgetText.sameWord(it, w) } }
        val from = CLAUSE_START.findAll(sentence).map { it.range.last + 1 }.filter { it < sentence.length }
            .maxByOrNull { saidIn(sentence.substring(it).take(QUOTE_MAX - 1)) } ?: return shorten(sentence)
        val later = sentence.substring(from)
        return if (saidIn(later.take(QUOTE_MAX - 1)) > saidIn(sentence.take(QUOTE_MAX - 1))) "…" + shorten(later, QUOTE_MAX - 1) else shorten(sentence)
    }

    internal fun shorten(sentence: String, max: Int = QUOTE_MAX): String =
        if (sentence.length <= max) sentence else sentence.take(max - 1).trimEnd() + "…"

    private const val QUOTE_MAX = 60
    private val CLAUSE_START = Regex("[,:;]\\s+|\\s+(?=(?:because|since|that|so)\\s)")

    /** The held messages that state [memoryText]'s fact. */
    fun statingFact(messages: List<ForgetMessageCandidate>, memoryText: String): List<ForgetMessageCandidate> {
        val words = ForgetMemoryMatcher.tokens(memoryText).toSet()
        if (words.isEmpty()) return emptyList()
        return messages.filter { m ->
            m.sentenceTokens.any { sentence -> sentence.count { it in words }.toDouble() / words.size >= MIN_MEMORY_SHARE }
        }
    }
}

/** Finds the chat summaries (episodic rows) that state a forgotten fact (#2954). */
object ForgetSummaryMatcher {
    private const val MIN_COVERAGE = 0.75
    private const val MIN_ONE_WORD_SHARE = 0.5

    /** General verbs: too common to show where a summary came from. */
    internal val GENERIC = setOf(
        "live", "work", "like", "love", "enjoy", "play", "drive", "eat", "hate", "prefer", "want", "need", "have", "take",
        "keep", "leave", "start", "feel", "know", "think", "use", "make", "made", "go", "goe", "get", "getting", "moved",
    )
    private val HEAD = Regex("\\b(?:my|our)\\s+([\\p{L}'’]+)", RegexOption.IGNORE_CASE)

    /** As the planner decides it, for one row and one fact. [marked] and [otherUserMessages] are the row's own chat. */
    fun states(fact: String, row: String, marked: List<String>, otherUserMessages: List<String>, ignore: Set<String> = emptySet()): Boolean {
        val factText = ForgetText(fact)
        val traces = if (marked.isEmpty()) null else {
            tracesOf(factText, marked.map { ForgetText(it).tokens.toSet() }, otherUserMessages.map { ForgetText(it).tokens.toSet() }, ignore)
        }
        return states(factText, ForgetText(row), traces, ignore)
    }

    /**
     * The words of [fact] that a chat has only from its [marked] messages. A summary of that chat with one of them came
     * from a marked message. The user's name, general verbs and the noun after "my" never count.
     */
    internal fun tracesOf(fact: ForgetText, marked: List<Set<String>>, others: List<Set<String>>, ignore: Set<String>): Set<String> {
        val head = HEAD.find(fact.text)?.let { ForgetText(it.groupValues[1]).tokens.toSet() }.orEmpty()
        return (fact.content - ignore - GENERIC - head).filterTo(HashSet()) { w -> marked.any { w in it } && others.none { w in it } }
    }

    /** [traces]: see [tracesOf]; null when no message of the row's chat is marked. */
    internal fun states(fact: ForgetText, row: ForgetText, traces: Set<String>?, ignore: Set<String>): Boolean {
        val all = fact.content - ignore
        // Only the user's name is left: the row must give the name, not just mention the user.
        if (all.isEmpty()) return row.givesUserName(ignore) && row.hasNegation == fact.hasNegation
        val things = (all - GENERIC).ifEmpty { all }
        val stated = if (fact.basis == ForgetText.Basis.NAMING) {
            covers(fact.on(fact.basis) - ignore, fact, row, row.on(fact.basis), ignore)
        } else {
            covers(all, fact, row, row.content, ignore) || covers(things, fact, row, row.content, ignore)
        }
        if (stated) return true
        if (traces == null) return false
        return share(things, row.content) >= MIN_COVERAGE || traces.any { inRow(it, row.content) }
    }

    /**
     * True when [row] says more than each of [facts]: a word that the fact lacks, another word negated, or a person
     * ([others]) the fact does not mention (#2954).
     */
    internal fun saysMore(facts: List<ForgetText>, row: ForgetText, ignore: Set<String>, others: Set<String>): Boolean = facts.none { fact ->
        fact.content.containsAll(row.content - ignore) && !row.mentionsOthers(fact, others) && sameNegation(fact, row, ignore)
    }

    private fun sameNegation(fact: ForgetText, row: ForgetText, ignore: Set<String>): Boolean {
        if (!fact.hasNegation && !row.hasNegation) return true
        val shared = row.content - ignore
        return row.negatedWords(ignore) intersect shared == fact.negatedWords(ignore) intersect shared
    }

    /** [words] of [fact] are in [row] with the same negation; one word alone must also be half of the row. */
    internal fun covers(words: Set<String>, fact: ForgetText, row: ForgetText, rowWords: Set<String>, userName: Set<String>): Boolean {
        if (fact.isOppositeOf(row)) return false
        val share = share(words, rowWords)
        if (share < MIN_COVERAGE || (words.size == 1 && 1.0 / rowWords.size < MIN_ONE_WORD_SHARE)) return false
        val shared = words.filterTo(HashSet()) { inRow(it, rowWords) }
        return fact.negates(userName) { it in shared } == row.negates(userName) { r -> shared.any { ForgetText.sameWord(it, r) } }
    }

    private fun share(words: Set<String>, row: Set<String>): Double =
        if (words.isEmpty()) 0.0 else words.count { inRow(it, row) }.toDouble() / words.size

    private fun inRow(word: String, row: Set<String>): Boolean = word in row || row.any { ForgetText.sameWord(word, it) }
}

/** Reply text for the forget intent (#2581). Says where to manage memories when there is no match. */
object ForgetMemoryReplies {
    const val NO_QUERY = "What should I forget? You can also delete saved memories on the Memory screen in Settings."
    const val NO_MATCH =
        "I couldn't find a saved memory about that. You can see and delete saved memories on the Memory screen in Settings."
    const val NEEDS_WHOLE_FACT =
        "I couldn't find a saved memory about that. Tell me the whole thing, like 'forget that my dog is called Biscuit', " +
            "and I'll check our chats too."
    /** A birthday or anniversary that is nowhere (#2958). */
    const val NO_DATE = "I couldn't find that date in your saved dates, your memories or our chats."

    /** "her birthday", "birthdays": it does not say whose (#2958). */
    const val WHOSE_DAY = "Whose is it? Say it like 'forget Mum's birthday' or 'forget my birthday'."

    /** Two things to forget, where only one was understood (#2958). */
    const val ONE_AT_A_TIME = "I haven't forgotten anything yet. Please tell me one thing to forget at a time."

    /** A forget joined to another command: neither ran (#3040). */
    const val JOINED = "I haven't done any of that yet. Please ask for them one at a time."

    /** "Forget everything about me", "wipe your memory" (#3040). */
    const val EVERYTHING = "I can't clear everything from here. You can see and delete what I remember in Settings, under Memory."

    /** After a forget, when the same message also said something new: it was not saved (#3006). One short statement is quoted. */
    fun notSaved(statements: List<String>): String {
        if (statements.isEmpty()) return ""
        val quote = statements.singleOrNull()?.trimEnd('.', '!', ',')?.takeIf { it.length <= MAX_REST_QUOTE }
        return " I haven't saved the rest" + (if (quote == null) " of your message." else ": \"$quote\".") + " Say it again if you want me to remember it."
    }

    /** Before the question or the "no match", when the new thing in the request was saved (#3051). */
    fun replaced(content: String): String = "I've saved: \"$content\". "

    /** The request to forget and the new thing in it were taken back in the same message (#3051). */
    const val TAKEN_BACK = "OK, I haven't forgotten or saved anything."

    private const val MAX_REST_QUOTE = 80

    const val NOTHING_PENDING = "There's no memory waiting to be forgotten."

    /** Added when the profile says it in a sentence that says more, or that is not surely about the same thing (#2954, #3009). */
    const val IN_PROFILE = " Your profile still mentions it. You can change it in Settings, under User Profile."

    /** Only some words of it are there, and they may be about something else (#3009). */
    const val MAYBE_IN_PROFILE = " Your profile may still mention it. You can check and change it in Settings, under User Profile."

    fun inProfile(rest: ForgetProfileRest): String = when (rest) {
        ForgetProfileRest.STATED -> IN_PROFILE
        ForgetProfileRest.MAYBE -> MAYBE_IN_PROFILE
        ForgetProfileRest.NONE -> ""
    }

    /** The profile was edited after the question, and everything was left as it was (#3009). */
    const val PROFILE_CHANGED = "Your profile changed since I asked, so I haven't removed anything. Please ask me again."
    const val EXPIRED = "That's expired. Say 'forget that …' again."

    /** Everything the question was about went away on another screen before the yes (#2954). */
    const val ALREADY_GONE = "That's already gone, so there was nothing left to forget."

    /** The memory was changed on another screen before the yes and no longer fits the request, so it was kept (#2954). */
    fun changedMemories(count: Int): String =
        if (count == 1) "One memory changed since I asked, so I kept it." else "$count memories changed since I asked, so I kept them."

    /**
     * The question before a yes (#2581, #2939, #2954). It mentions everything that a yes, or any answer it offers, would
     * delete or stop using: a summary that says more than the fact in full, the rest by quote or by count.
     * [changes] is what is new since the last question. The wording is checked to read well aloud. On screen it quotes every
     * message that a yes would hide; [spoken] is shorter and says how many more the screen shows (#2960).
     */
    fun question(ask: ForgetAsk, changes: ForgetChanges = ForgetChanges.NONE, spoken: Boolean = false): String {
        val d = ask.deletion
        val matches = d.memories
        val lead = changesNote(changes)
        // At most five are listed. The rest stay, and the user is told (#2954).
        val more = ask.plan.unlisted.let { if (it == 0 || ask.picked != null) "" else " There ${if (it == 1) "is" else "are"} $it more." }
        if (ask.mustChoose && ask.plan.aboutDate) return lead + whichDay(ask, spoken)
        val profileNote = if (d.profile.isEmpty()) "" else " It also removes ${quoted(d.profile)} from your profile."
        if (matches.isEmpty() && d.dates.isEmpty()) {
            if (d.messages.isEmpty() && d.summaries.isEmpty() && d.profile.isNotEmpty()) {
                val them = if (d.profile.distinctBy { it.text }.size == 1) "it" else "them"
                return "${lead}I found no saved memory about that, but your profile says ${quoted(d.profile)}. Shall I remove $them from your profile? Say yes."
            }
            return lead + withoutMemory(d.messages, d.summaries, spoken) + profileNote
        }
        if (ask.mustChoose) {
            return "${lead}I found ${matches.size} memories about that: ${numbered(matches, spoken) { ask.plan.deletion(setOf(it.id)) }}$more " +
                "Which one should I forget? Say the number, or say all of them." +
                (if (d.dates.isEmpty()) "" else " All of them also deletes ${savedDates(d.dates)}.") +
                onlyWithAll(ask, matches)
        }
        val notes = summaryNote(d.summaries) + if (d.messages.isEmpty()) "" else {
            " It also stops using ${chatMessages(d.messages.size)} that ${mentionVerb(d.messages.size)} it${mentionList(d.messages, spoken)}."
        } + profileNote
        if (matches.isEmpty()) {
            val them = if (d.dates.size == 1) "it" else "them"
            return "${lead}I found ${savedDates(d.dates)}. Shall I forget $them? Say yes to delete $them.$notes"
        }
        val dateNote = if (d.dates.isEmpty()) "" else " It also deletes ${savedDates(d.dates)}."
        return lead + if (matches.size == 1) {
            "I found this memory: \"${matches[0].text}\". Shall I forget it? Say yes to delete it.$dateNote$notes"
        } else {
            "I found ${matches.size} memories about that: ${numbered(matches)}$more Shall I forget ${if (more.isEmpty()) "them all" else "these ${matches.size}"}? Say yes to delete them.$dateNote$notes"
        }
    }

    /** Two people with one name, or two dates for one person: "1. "Dave's birthday, 3 June" (1 memory, 1 chat message)." (#2958). */
    private fun whichDay(ask: ForgetAsk, spoken: Boolean): String {
        val list = ask.offered.take(ForgetMemoryMatcher.MAX_MATCHES).withIndex().joinToString(" ") { (i, day) ->
            val d = ask.plan.deletion(setOf(day.id))
            val parts = listOfNotNull(
                (if (d.memories.size == 1) "1 memory" else "${d.memories.size} memories").takeIf { d.memories.isNotEmpty() },
                "the saved date".takeIf { d.dates.isNotEmpty() },
                (chatMessages(d.messages.size) + if (spoken) "" else allQuotes(d.messages)).takeIf { d.messages.isNotEmpty() },
                chatSummaries(d.summaries.size).takeIf { d.summaries.isNotEmpty() },
                inProfile(d),
            )
            "${i + 1}. \"${day.text}\"${if (parts.isEmpty()) "" else parts.joinToString(", ", " (", ")")}."
        }
        return "I found ${ask.offered.size} different ones: $list Which one should I forget? Say the number, or say all of them." +
            onlyWithAll(ask, ask.offered)
    }

    /** The profile sentences that go with "all" but with none of the [choices], so no number has quoted them (#3009). */
    private fun onlyWithAll(ask: ForgetAsk, choices: List<ForgetMemoryCandidate>): String {
        val shown = choices.flatMap { ask.plan.deletion(setOf(it.id)).profile }.toSet()
        val rest = ask.deletion.profile.filter { it !in shown }
        return if (rest.isEmpty()) "" else " All of them also removes ${quoted(rest)} from your profile."
    }

    /** "the saved date Mum's birthday, 3 June" (#2958). */
    private fun savedDates(dates: List<ForgetDate>): String =
        "the saved ${if (dates.size == 1) "date" else "dates"} " + listed(dates.map { it.text })

    /** "I have a dog called Biscuit", always in full (#3009). */
    private fun quoted(profile: List<ForgetProfileSentence>): String = listed(profile.map { it.text }.distinct().map { "\"${it.trimEnd('.', '!')}\"" })

    private fun inProfile(d: ForgetDeletion): String? = if (d.profile.isEmpty()) null else "your profile: ${quoted(d.profile)}"

    /** No saved memory: only chat messages, chat summaries or both. */
    private fun withoutMemory(messages: List<ForgetMessageCandidate>, summaries: List<ForgetSummary>, spoken: Boolean): String {
        val n = messages.size
        val mention = "${chatMessages(n)} ${mentionVerb(n)} it${mentionList(messages, spoken)}."
        val stop = "stop using ${if (n == 1) "it" else "them"}"
        if (summaries.isEmpty()) return "I found no saved memory about that, but $mention Shall I $stop? Say yes."
        val s = summaries.size
        val more = summaries.count { it.saysMore }
        val split = if (more in 1 until s) ": ${sayTheSame(s - more)} and ${sayMore(more)}" else ""
        val found = "I found no saved memory about that, but ${chatSummaries(s)} ${if (s == 1) "says" else "say"} it$split${summaryQuotes(summaries)}."
        return if (n == 0) {
            "$found Shall I delete ${if (s == 1) "it" else "them"}? Say yes."
        } else {
            "$found $mention Shall I delete the ${if (s == 1) "summary" else "summaries"} and stop using the ${if (n == 1) "message" else "messages"}? Say yes."
        }
    }

    /** "Since I asked, I found 1 new chat summary. ": what a yes would now also take (#2954). */
    private fun changesNote(c: ForgetChanges): String {
        val parts = buildList {
            if (c.newMemories > 0) add("${c.newMemories} new ${if (c.newMemories == 1) "memory" else "memories"}")
            if (c.newSummaries > 0) add("${c.newSummaries} new ${if (c.newSummaries == 1) "chat summary" else "chat summaries"}")
            if (c.newMessages > 0) add("${c.newMessages} new ${if (c.newMessages == 1) "chat message" else "chat messages"}")
            if (c.newDates > 0) add("${c.newDates} new saved ${if (c.newDates == 1) "date" else "dates"}")
            if (c.newProfile > 0) add("${c.newProfile} new ${if (c.newProfile == 1) "sentence" else "sentences"} in your profile")
            if (c.edited > 0) add("${c.edited} that changed")
        }
        return if (parts.isEmpty()) "" else "Since I asked, I found ${listed(parts)}. "
    }

    /** " It also deletes 2 chat summaries that say the same." / quotes the rows that say more, in full (#2954). */
    private fun summaryNote(summaries: List<ForgetSummary>): String {
        if (summaries.isEmpty()) return ""
        val more = summaries.count { it.saysMore }
        val same = summaries.size - more
        return " It also deletes ${chatSummaries(summaries.size)}" + when {
            more == 0 -> " that ${sayTheSame(same).substringAfter(' ')}."
            same == 0 -> "${summaryQuotes(summaries)}."
            else -> ". ${sayTheSame(same)}. ${sayMore(more)}${summaryQuotes(summaries)}."
        }
    }

    private fun sayTheSame(count: Int): String = "$count ${if (count == 1) "says" else "say"} the same"

    private fun sayMore(count: Int): String = "$count ${if (count == 1) "says" else "say"} more"

    /** ": \"a\", \"b\"" for the summaries that say more, or "" when none do. Every quoted row is in full. */
    private fun summaryQuotes(summaries: List<ForgetSummary>): String {
        val more = summaries.filter { it.saysMore }.ifEmpty { return "" }
        return ": " + more.joinToString(", ") { "\"${it.row.text}\"" }
    }

    private fun chatSummaries(count: Int): String = if (count == 1) "1 chat summary" else "$count chat summaries"

    /**
     * "1. "…" (2 chat messages like "…", 1 chat summary)." for a which-one question, where each number takes its own
     * [goingWith]. On screen each lists all its messages (#2960). Spoken, one short quote each, of what says more if anything
     * does, so the user can tell the choices apart (#3050).
     */
    private fun numbered(
        matches: List<ForgetMemoryCandidate>,
        spoken: Boolean = false,
        goingWith: (ForgetMemoryCandidate) -> ForgetDeletion? = { null },
    ): String = matches.withIndex().joinToString(" ") { (i, memory) ->
        val going = goingWith(memory)
        val messages = going?.messages.orEmpty()
        val summaries = going?.summaries.orEmpty()
        val parts = listOfNotNull(
            messages.takeIf { it.isNotEmpty() }?.let { m -> if (!spoken) chatMessages(m.size) + allQuotes(m) else "${chatMessages(m.size)}${like(m.size)}\"${(m.firstOrNull { it.saysMore } ?: m[0]).quote}\"" },
            summaries.takeIf { it.isNotEmpty() }?.let { s ->
                chatSummaries(s.size) + if (messages.isNotEmpty()) "" else "${like(s.size)}\"${ForgetMessageMatcher.shorten((s.firstOrNull { it.saysMore } ?: s[0]).row.text)}\""
            },
            going?.let(::inProfile),
        )
        "${i + 1}. \"${memory.text}\"${if (parts.isEmpty()) "" else parts.joinToString(", ", " (", ")")}."
    }

    private fun like(count: Int): String = if (count == 1) ": " else " like "

    /**
     * The reply after a forget (#2581, #2939): [markedCount] chat messages stopped being used; they stay visible. It says
     * "Forgotten" only when the profile no longer has it and no delete failed (#3009).
     */
    fun forgotten(
        matches: List<ForgetMemoryCandidate>,
        markedCount: Int = 0,
        summaryCount: Int = 0,
        profileRest: ForgetProfileRest = ForgetProfileRest.NONE,
        unlisted: Int = 0,
        changed: Int = 0,
        dates: List<ForgetDate> = emptyList(),
        datesFailed: Boolean = false,
        profileRemoved: List<ForgetProfileSentence> = emptyList(),
    ): String {
        val profilePart = (if (profileRemoved.isEmpty()) "" else " I also removed ${quoted(profileRemoved)} from your profile.") +
            inProfile(profileRest)
        val isAllGone = profileRest == ForgetProfileRest.NONE && !datesFailed
        val gone = dates.takeUnless { datesFailed }.orEmpty()
        val tail = (if (datesFailed) " I couldn't delete ${savedDates(dates)}. You can remove it under Important dates in Settings." else "") +
            profilePart +
            (if (unlisted == 0) "" else " There ${if (unlisted == 1) "is 1 more memory that mentions" else "are $unlisted more memories that mention"} it. Ask again to forget ${if (unlisted == 1) "it" else "them"}.") +
            (if (changed == 0) "" else " ${changedMemories(changed)}")
        val stopped = if (markedCount == 0) "" else
            "I found that ${mentionVerb(markedCount)} it; ${stay(markedCount)} visible in the chat."
        // "The 2 chat messages I found": loosely worded mentions can be left, so it does not say that every one is gone (#3050).
        val msgs = if (markedCount == 0) "" else "the ${chatMessages(markedCount).removePrefix("1 ")}"
        if (matches.isEmpty() && gone.isEmpty()) {
            return when {
                summaryCount == 0 && markedCount == 0 ->
                    if (profileRemoved.isEmpty()) "That didn't work.$tail" else "Okay,${tail.replaceFirst(" I also removed", " I removed")}"
                summaryCount == 0 -> "Okay, I stopped using $msgs $stopped$tail"
                markedCount == 0 -> "Okay, I deleted ${chatSummaries(summaryCount)}.$tail"
                else -> "Okay, I deleted ${chatSummaries(summaryCount)} and stopped using $msgs $stopped$tail"
            }.replace("  ", " ")
        }
        val head = when {
            matches.isEmpty() -> "${if (isAllGone) "Forgotten:" else "I deleted"} ${savedDates(gone)}."
            matches.size == 1 -> "${if (isAllGone) "Forgotten:" else "I deleted the memory"} \"${matches[0].text}\"."
            else -> "${if (isAllGone) "Forgotten" else "I deleted"} ${matches.size} memories."
        } + if (matches.isEmpty() || gone.isEmpty()) "" else " I also deleted ${savedDates(gone)}."
        val summaryPart = if (summaryCount == 0) "" else " I also deleted ${chatSummaries(summaryCount)}."
        val msgPart = if (markedCount == 0) "" else " I also stopped using $msgs $stopped"
        return "$head$summaryPart$msgPart$tail"
    }

    /** Added once to the reply after a forget, not to its questions (#2960). It gives no time: the app can end sooner. */
    const val CAN_UNDO = " Say \"undo the forget\" soon if you want it back."

    private const val DELETE_THAT = " To remove it from the chat too, say \"delete that message\" next."
    private const val DELETE_THOSE = " To remove them from the chat too, say \"delete those messages\" next."

    /** Offers to delete the [count] messages that state the forgotten fact, [of] those that the forget stopped using (#2939). Never on a locked phone. */
    fun canDelete(count: Int, of: Int = count): String =
        (if (count == 0 || count == of) "" else " $count of the messages ${if (count == 1) "says" else "say"} it outright.") +
            when (count) { 0 -> ""; 1 -> DELETE_THAT; else -> DELETE_THOSE }

    /** This reply to a forget offers it, so it shows the button. */
    fun offersDelete(reply: String): Boolean = reply.endsWith(DELETE_THAT) || reply.endsWith(DELETE_THOSE)

    const val NO_MESSAGES = "There are no chat messages from that forget to delete."
    const val DELETE_TOO_LATE = "That's expired, so I didn't delete anything."
    const val DELETE_FAILED = "I couldn't delete them. Nothing was deleted."
    const val DELETE_UNSURE = "Say yes to delete them for good, or no to keep them."
    const val DELETE_KEPT = "Okay, I'll leave them in the chat."

    /**
     * Asks before [messages] (each: is it Jandal's, and its text) are deleted (#2939). On screen each is there in full, as all
     * of it goes. [spoken]: short quotes of up to [MAX_QUOTES].
     */
    fun deleteQuestion(messages: List<Pair<Boolean, String>>, spoken: Boolean): String {
        val isOne = messages.size == 1
        val shown = if (spoken) messages.take(MAX_QUOTES) else messages
        val list = shown.mapIndexed { i, (isJandal, text) ->
            (if (isOne) "" else "${i + 1}. ") + (if (isJandal) "Jandal" else "You") + ": \"${if (spoken) ForgetMessageMatcher.shorten(text) else text}\""
        }
        val rest = messages.size - shown.size
        val sep = if (spoken) " " else "\n"
        return "Delete ${if (isOne) "this message" else "these ${messages.size} messages"} from your chats?$sep" +
            list.joinToString(sep) + (if (rest == 0) sep else "$sep$rest more on the screen. ") +
            "My replies about this forget go too. This can't be undone. Yes or no?"
    }

    fun messagesDeleted(done: DeletedMessages): String =
        "Okay, I deleted ${if (done.count == 1) "1 message" else "${done.count} messages"} and my replies about forgetting ${if (done.count == 1) "it" else "them"}." +
            (if (done.hasTitleLeft) " A chat's title may still mention it. You can rename or delete that chat." else "") +
            (if (done.canUndo) " You can still say \"undo the forget\" soon to bring back the rest." else "")

    /** A plain yes to [deleteQuestion], or a yes and the words. "Yes, forget it" can mean "never mind", so it is none. */
    fun isYesToDelete(text: String): Boolean = '?' !in text && !isNoToDelete(text) &&
        (ForgetUndoWords.isYesAndDelete(text) || (isYes(text) && "forget" !in normalised(text)))

    /** A message that is nothing but an answer, with a word that keeps the messages in it. A command with a "no" in it is none. */
    fun isNoToDelete(text: String): Boolean {
        val words = normalised(text).split(" ")
        return isNegation(text) || words.joinToString(" ") in setOf("forget it", "never mind", "nevermind", "cancel", "stop") ||
            (words.any { it in KEEP_WORDS } && words.all { it in KEEP_WORDS || it in ANSWER_WORDS })
    }

    /** "Yes?" or the words without a yes: near a yes, so [deleteQuestion] stays open and Jandal says how to answer. */
    fun isUnsureToDelete(text: String): Boolean = isYesToDelete(text.replace("?", "")) || ForgetUndoWords.isDeleteMessages(text)

    /** Nothing was forgotten, the time is over, it was undone already, or the app was closed since. */
    const val NOTHING_TO_UNDO = "There's nothing I can bring back now."
    const val UNDO_FAILED = "I couldn't bring it back. Say \"undo the forget\" to try again."

    /**
     * The reply after an undo (#2960): what is back, and exactly what is not. [showsContent] is false on a locked phone: then it
     * counts, but quotes and names nothing.
     */
    fun undone(done: ForgetUndone, dates: List<ForgetDate>, lostDates: List<ForgetDate>, showsContent: Boolean): String {
        fun datesNamed(d: List<ForgetDate>) = if (showsContent) savedDates(d) else if (d.size == 1) "1 saved date" else "${d.size} saved dates"
        fun quotes(texts: List<String>) = listed(texts.distinct().map { "\"${it.trimEnd('.', '!')}\"" })
        val profile = if (showsContent && done.profile.isNotEmpty()) quotes(done.profile) else "what I removed"
        val memories = done.memories
        val back = listOfNotNull(
            when {
                memories.isEmpty() -> null
                memories.size > 1 -> "${memories.size} memories"
                showsContent -> "the memory ${quotes(memories)}"
                else -> "1 memory"
            },
            chatSummaries(done.summaries).takeIf { done.summaries > 0 },
            dates.takeIf { it.isNotEmpty() }?.let(::datesNamed),
            "$profile in your profile".takeIf { done.profile.isNotEmpty() && !done.isProfileLost },
        )
        val messages = "the ${chatMessages(done.messages).removePrefix("1 ")}"
        val head = when {
            back.isNotEmpty() -> "Okay, I've brought back ${listed(back)}." + if (done.messages == 0) "" else " I'll also use $messages again."
            done.messages > 0 -> "Okay, I'll use $messages again."
            else -> "I couldn't bring it back."
        }
        val gone = listOfNotNull(
            chatSummaries(done.lostSummaries).takeIf { done.lostSummaries > 0 }, chatMessages(done.lostMessages).takeIf { done.lostMessages > 0 },
        )
        return head +
            (if (gone.isEmpty()) "" else " I couldn't bring back ${listed(gone)}, because the chat was deleted.") +
            (if (!done.isProfileLost) "" else " I couldn't put $profile back in your profile, because it has changed since.") +
            (if (lostDates.isEmpty()) "" else " I couldn't bring back ${datesNamed(lostDates)}. You can add ${if (lostDates.size == 1) "it" else "them"} again under Important dates in Settings.") +
            done.replacement?.let { if (showsContent) " \"$it\" is still saved too." else " What I saved in its place is still saved too." }.orEmpty()
    }

    private fun chatMessages(count: Int): String = if (count == 1) "1 chat message" else "$count chat messages"

    private fun mentionVerb(count: Int): String = if (count == 1) "mentions" else "mention"

    /** "it stays" for one message, "they stay" for more (#2939). */
    private fun stay(count: Int): String = if (count == 1) "it stays" else "they stay"

    /**
     * ": "x", "y" and 2 more", or an empty string when there is nothing to quote. A message that says more than the fact,
     * or is about someone else, is always quoted, first (#2954). The others all follow on screen, and up to [MAX_QUOTES] when
     * [spoken] (#2960).
     */
    private fun mentionList(messages: List<ForgetMessageCandidate>, spoken: Boolean): String {
        if (messages.isEmpty()) return ""
        if (!spoken) return allQuotes(messages)
        val (more, same) = messages.partition { it.saysMore }
        val shown = (more + same.take((MAX_QUOTES - more.size).coerceAtLeast(0))).map { "\"${it.quote}\"" }
        val rest = messages.size - shown.size
        return ": " + if (rest > 0) shown.joinToString(", ") + " and $rest more on the screen" else listed(shown)
    }

    /** ": "x", "y" and "z"": every message, what says more first (#2960). */
    private fun allQuotes(messages: List<ForgetMessageCandidate>): String =
        if (messages.isEmpty()) "" else ": " + listed(messages.sortedByDescending { it.saysMore }.map { "\"${it.quote}\"" })

    /** "a", "a and b", "a, b and c". */
    private fun listed(items: List<String>): String =
        if (items.size == 1) items[0] else items.dropLast(1).joinToString(", ") + " and " + items.last()

    private const val MAX_QUOTES = 3
    private val KEEP_WORDS = setOf("no", "nope", "nah", "don", "dont", "not", "wait", "keep", "leave")
    private val ANSWER_WORDS = (
        "t do delete remove erase it them that those these this the message messages chat from in all both of alone " +
            "please thanks thank you oh ok okay yes yeah yep sure sorry actually now yet"
        ).split(" ").toSet()

    /** The fixed reply to "no" on a forget question: the memories are kept and nothing goes to the model. */
    fun keepReply(memoryCount: Int): String = if (memoryCount > 1) "Okay, I'll keep them." else "Okay, I'll keep it."

    /** A yes to a forget question: "yes", "Yes.", "yes, delete it", "yes forget it". "forget it" alone is never a yes. */
    fun isYes(text: String): Boolean = normalised(text) in YES_PHRASES

    /** A no to a forget question, including "no thanks" and "keep it". */
    fun isNegation(text: String): Boolean {
        val n = normalised(text)
        // #2582 review (L4): a yes-like lead before a keep word ("yeah none", "yep keep it") is still a keep.
        return n in QuickIntentRouter.NEGATIONS.map { normalised(it) }.toSet() || n in KEEP_PHRASES ||
            YES_LEAD_RE.replace(n, "") in KEEP_PHRASES
    }

    /**
     * "all" for "all of them" and similar; "both" for two items; "last" for "the last one"; "1".."5" for "the first one",
     * "two" and similar; null otherwise. A leading "yes", "yeah", "yep", "yup" or "sure" and a trailing "please" are
     * ignored (#2582).
     */
    fun choice(text: String): String? {
        var n = normalised(text)
        n = YES_LEAD_RE.replace(n, "").removeSuffix(" please").trim()
        if (n in ALL_PHRASES) return "all"
        if (n in BOTH_PHRASES) return "both"
        if (n in LAST_PHRASES) return "last"
        return ORDINALS.entries.firstOrNull { (_, words) -> n in words }?.key?.toString()
    }

    private fun normalised(text: String): String =
        text.lowercase().replace(Regex("[^a-z0-9 ]"), " ").trim().replace(Regex("\\s+"), " ")

    /** #2582 — a yes-like lead on a which-one answer: "yeah two", "yep the first one". Applied to normalised text only. */
    private val YES_LEAD_RE = Regex("""^(?:yes|yeah|yep|yup|sure)\s+""")

    private val ORDINALS: Map<Int, Set<String>> = mapOf(
        1 to setOf("1", "one", "first", "the first", "the first one", "first one", "number 1", "number one", "the 1st", "1st"),
        2 to setOf("2", "two", "second", "the second", "the second one", "second one", "number 2", "number two", "the 2nd", "2nd"),
        3 to setOf("3", "three", "third", "the third", "the third one", "third one", "number 3", "number three", "the 3rd", "3rd"),
        4 to setOf("4", "four", "fourth", "the fourth", "the fourth one", "fourth one", "number 4", "number four", "the 4th", "4th"),
        5 to setOf("5", "five", "fifth", "the fifth", "the fifth one", "fifth one", "number 5", "number five", "the 5th", "5th"),
    )

    private val ALL_PHRASES = setOf(
        "all", "all of them", "all of those", "yes all", "yes all of them", "yes delete all", "delete all",
        "delete them all", "yes delete them all", "all of them please", "yes all please",
    )

    private val BOTH_PHRASES = setOf("both", "both of them", "both of those", "yes both", "yes both of them")

    private val LAST_PHRASES = setOf("last", "the last", "last one", "the last one", "last of them", "the last of them")

    private val KEEP_PHRASES = setOf(
        "keep it", "keep them", "keep that", "keep those", "leave it", "leave them",
        "none", "neither", "none of them", "don t", "dont",
    )

    private val YES_PHRASES: Set<String> = setOf(
        "yes", "yeah", "yep", "yup", "sure", "ok", "okay",
        "yes please", "yes delete it", "yes forget it", "yes delete them", "yes forget them", "yes do it",
        "yes go ahead", "yes please delete it", "yes please forget it", "yes delete that", "yes forget that",
    ).map { normalised(it) }.toSet()
}
