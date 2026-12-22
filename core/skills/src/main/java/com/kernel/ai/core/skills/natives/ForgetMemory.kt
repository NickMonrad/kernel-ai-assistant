package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMessageSource
import com.kernel.ai.core.skills.QuickIntentRouter
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** A saved memory the forget intent can match: a core memory or an episodic one (#2581). */
data class ForgetMemoryCandidate(val id: String, val text: String, val isCore: Boolean, val conversationId: String? = null)

/**
 * A chat summary (an episodic row) that a forget would delete (#2954). [memoryIds] names the held core memories it goes
 * with; empty means it goes with every held memory. [sayMore] is true when the row says more than the fact: its words
 * or its negation differ, so the question quotes it in full.
 */
data class ForgetSummary(val row: ForgetMemoryCandidate, val memoryIds: Set<String>, val sayMore: Boolean)

/** What a forget turn did: a question to answer yes to, a forget that ran, or nothing (#2939). */
enum class ForgetOutcome { QUESTION, FORGOTTEN, NOT_ACTED }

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
        data class Held(
            val candidates: List<ForgetMemoryCandidate>,
            val messages: List<ForgetMessageCandidate>,
            val summaries: List<ForgetSummary> = emptyList(),
            val decided: Boolean = false,
            val query: String = "",
            val seen: Set<String> = emptySet(),
        ) : Hold
        object Expired : Hold
        object None : Hold
    }

    private data class Offer(
        val candidates: List<ForgetMemoryCandidate>,
        val messages: List<ForgetMessageCandidate>,
        val summaries: List<ForgetSummary>,
        val decided: Boolean,
        val query: String,
        val seen: Set<String>,
        val offeredAtMs: Long,
    )

    private val held = AtomicReference<Offer?>(null)

    /** What the last forget turn did. The chat reads this flag, not the reply's words (#2939). */
    @Volatile var lastOutcome: ForgetOutcome = ForgetOutcome.NOT_ACTED

    /** The router's query for the last forget request, as the handler received it (#2939). */
    @Volatile var lastQuery: String = ""

    /** The id of the user message being handled, set by the chat before a turn runs; the matcher leaves it out (#2939). */
    @Volatile var requestMessageId: String? = null

    /**
     * Holds [candidates], the chat [messages] and the chat [summaries] they came with, for a yes. [decided] is set once the
     * user has answered the question about summaries that say more (#2954). Nothing held clears the hold.
     */
    fun offer(
        candidates: List<ForgetMemoryCandidate>,
        messages: List<ForgetMessageCandidate> = emptyList(),
        summaries: List<ForgetSummary> = emptyList(),
        decided: Boolean = false,
        query: String = "",
        seen: Set<String> = emptySet(),
    ) {
        val empty = candidates.isEmpty() && messages.isEmpty() && summaries.isEmpty()
        // [seen]: the summary ids the user has already been asked about, so a later re-check asks only about new ones (#2954).
        val asked = seen + summaries.map { it.row.id }
        held.set(if (empty) null else Offer(candidates, messages, summaries, decided, query, asked, nowMs()))
    }

    fun isAwaitingConfirmation(): Boolean = live() != null

    /** The params the chat turn passes to confirm_forget_memory: the held ids (memories, then messages), or null. */
    fun pendingParams(): Map<String, String>? =
        live()?.let {
            mapOf(
                PARAM_IDS to (it.candidates.map { c -> c.id } + it.messages.map { m -> m.id } + it.summaries.map { s -> s.row.id })
                    .joinToString(","),
                PARAM_MEMORY_COUNT to it.candidates.size.toString(),
            )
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
        val wanted = requestedIds.toSet()
        val heldIds = (h.candidates.map { it.id } + h.messages.map { it.id } + h.summaries.map { it.row.id }).toSet()
        if (wanted.isEmpty() || wanted != heldIds) {
            held.compareAndSet(h, null)
            return Hold.None
        }
        return Hold.Held(h.candidates, h.messages, h.summaries, h.decided, h.query, h.seen)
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

    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val NEGATION = setOf("not", "no", "never", "dont", "doesnt", "isnt", "arent", "cant", "wont", "didnt", "longer")
    private val STOP_WORDS = setOf(
        "a", "about", "am", "an", "and", "are", "as", "at", "be", "been", "by", "did", "do", "for", "from", "had", "has",
        "have", "he", "her", "his", "i", "im", "if", "in", "is", "it", "its", "just", "me", "my", "of", "on", "or",
        "our", "she", "so", "said", "that", "the", "their", "they", "this", "to", "us", "was", "we", "what", "with",
        "you", "your", "please", "thanks", "thank", "ok", "okay", "now", "forget", "jandal", "kia", "ora",
    ) + NEGATION

    private data class Scored(val candidate: ForgetMemoryCandidate, val queryCoverage: Double, val memoryCoverage: Double, val length: Int)

    /** Lower-case stems of the meaningful words in [text]. */
    fun tokens(text: String): List<String> = words(text).filter { it !in STOP_WORDS }.map(::stem)

    private val FILLERS = setOf("called", "call", "name", "named", "user", "speaker", "got", "ive", "own")

    fun factWords(text: String): Set<String> {
        val all = tokens(text).toSet()
        return (all - FILLERS).ifEmpty { all }
    }

    private fun words(text: String): List<String> =
        text.replace('’', '\'').lowercase().replace("'s", "").replace("'", "").split(NON_WORD).filter { it.isNotEmpty() }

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

    /** The forget clause of [text]: its first clause (#2939). */
    fun clause(text: String): String = clauses(text).firstOrNull().orEmpty()

    /** True when [text] is one clause: a request with a real second statement is not one (#2939). */
    fun isSingleClause(text: String): Boolean = clauses(text).size <= 1

    /** A forget phrase needs two meaningful words to hide chat messages; one word ("my car") is too broad (#2939). */
    fun isSpecificEnough(clause: String): Boolean = tokens(clause).size >= 2 || STATEMENT.containsMatchIn(clause)

    /** "I'm diabetic" states a fact, and the question quotes it, so one word of it is enough to check messages (#2939). */
    private val STATEMENT = Regex("\\b(?:i'm|i’m|i am)\\b", RegexOption.IGNORE_CASE)

    /** "Don't forget ..." is a reminder, not a negated fact (#2939), so "dont" before "forget" does not count. */
    internal fun hasNegation(text: String): Boolean {
        val w = words(text)
        return w.indices.any { i -> w[i] in NEGATION && !(w[i] == "dont" && w.getOrNull(i + 1) == "forget") }
    }

    private fun hasNegationBeforeMatch(text: String, matched: Set<String>): Boolean {
        val w = words(text)
        val last = w.indices.lastOrNull { stem(w[it]) in matched } ?: return hasNegation(text)
        return hasNegation(w.take(last + 1).joinToString(" "))
    }

    private fun stem(word: String): String = if (word.length > 3 && word.endsWith("s")) word.dropLast(1) else word

    /**
     * The candidates that match [query], best first, at most [MAX_MATCHES]. Empty when nothing clears both coverage bars,
     * when the phrase has no meaningful word left (or only words shared by most memories), or when negation differs.
     */
    fun matches(query: String, candidates: List<ForgetMemoryCandidate>): List<ForgetMemoryCandidate> =
        allMatches(query, candidates).take(MAX_MATCHES)

    /**
     * Every candidate that matches [query], best first, with no cap. A word counts as common when it is in more than
     * [COMMON_SHARE] of the candidates and in at least [commonMinDocuments] of them (#2939: chat sentences need the
     * absolute floor, so a name used a few times is not treated as common).
     */
    fun allMatches(
        query: String,
        candidates: List<ForgetMemoryCandidate>,
        commonMinDocuments: Int = 0,
    ): List<ForgetMemoryCandidate> {
        val memories = candidates.map { Triple(it, factWords(it.text), it.text) }
        val common = if (candidates.size >= COMMON_MIN_CANDIDATES) {
            val documentFrequency = HashMap<String, Int>()
            memories.forEach { (_, words, _) -> words.forEach { documentFrequency[it] = (documentFrequency[it] ?: 0) + 1 } }
            documentFrequency.filterValues { it > candidates.size * COMMON_SHARE && it >= commonMinDocuments }.keys
        } else {
            emptySet()
        }
        val queryWords = factWords(query).filter { it !in common }
        if (queryWords.isEmpty()) return emptyList()
        val queryNegated = hasNegation(query)
        return memories
            .filter { (_, _, text) -> hasNegationBeforeMatch(text, queryWords.toSet()) == queryNegated }
            .mapNotNull { (candidate, words, _) ->
                val shared = queryWords.count { it in words }
                val queryCoverage = shared.toDouble() / queryWords.size
                val memoryCoverage = if (words.isEmpty()) 0.0 else shared.toDouble() / words.size
                if (queryCoverage >= MIN_QUERY_COVERAGE && memoryCoverage >= MIN_MEMORY_COVERAGE) {
                    Scored(candidate, queryCoverage, memoryCoverage, candidate.text.length)
                } else {
                    null
                }
            }
            .sortedWith(
                compareByDescending<Scored> { it.queryCoverage }
                    .thenByDescending { it.memoryCoverage }
                    .thenBy { it.length },
            )
            .map { it.candidate }
    }

    /** True when every pair in [candidates] shares most of its words: one fact said more than once. */
    fun nearDuplicates(candidates: List<ForgetMemoryCandidate>): Boolean {
        val sets = candidates.map { factWords(it.text) }
        return sets.indices.all { i ->
            (i + 1 until sets.size).all { j -> jaccard(sets[i], sets[j]) >= NEAR_DUPLICATE_SIMILARITY }
        }
    }

    private fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        return a.intersect(b).size.toDouble() / a.union(b).size
    }

    /**
     * The memories a yes deletes, or null when the user must still choose. [choice] is "all", a 1-based number from a
     * which-one question, or null for a plain yes. A plain yes deletes only near-duplicates.
     */
    fun selection(matches: List<ForgetMemoryCandidate>, choice: String?): List<ForgetMemoryCandidate>? = when {
        choice == "all" -> matches
        choice == "both" -> matches.takeIf { matches.size == 2 }
        choice == "last" -> matches.lastOrNull()?.let { listOf(it) }
        choice != null -> choice.toIntOrNull()?.takeIf { it in 1..matches.size }?.let { listOf(matches[it - 1]) }
        nearDuplicates(matches) -> matches
        else -> null
    }
}

/** One chat message with the stated text split into sentences; [sentenceTokens] keeps each sentence's stems (#2939). */
data class ForgetMessageCandidate(
    val id: String,
    val conversationId: String,
    val sentenceTokens: List<Set<String>>,
    /** The sentence that matched, as written, shortened for a question (#2939). */
    val quote: String = "",
)

/**
 * Finds the chat messages that state a forgotten fact (#2939). A message counts when one of its sentences passes the
 * memory matcher's rules, applied to the whole corpus of sentences, so words shared by most messages are ignored.
 * A message that states a saved memory's fact shares at least half of that memory's words in one sentence.
 * Lexical only: it works without the embedding model. Forget requests are not candidates: they are marked "command" in
 * the store. Known limits: paraphrases, pronouns, facts split across messages.
 */
object ForgetMessageMatcher {
    const val MIN_MEMORY_SHARE = 0.5

    /** A word must be in at least this many sentences to count as common (#2939). */
    private const val COMMON_MIN_SENTENCES = 10

    /** The sentences of [content], trimmed, without empty ones. */
    fun sentences(content: String): List<String> = ForgetMemoryMatcher.sentenceParts(content)

    /** Messages with a sentence that matches [query]. Empty for a blank or all-common query. Sentences are split once. */
    fun matchingMessages(query: String, messages: List<ForgetMessageSource>): List<ForgetMessageCandidate> {
        // The forget request itself is excluded by the caller (MemoryRepository.messagesForForgetMatching).
        val eligible = messages.filter { it.content.isNotBlank() }
        val split = eligible.map { sentences(it.content) }
        val corpus = split.flatMapIndexed { i, ss ->
            ss.mapIndexed { j, sentence -> ForgetMemoryCandidate(id = "$i|$j", text = sentence, isCore = false) }
        }
        // allMatches is best first, so the first sentence hit for a message is its best one: the one quoted.
        val quotes = LinkedHashMap<Int, String>()
        ForgetMemoryMatcher.allMatches(query, corpus, commonMinDocuments = COMMON_MIN_SENTENCES).forEach { hit ->
            val (i, j) = hit.id.split('|').map { it.toInt() }
            quotes.putIfAbsent(i, split[i][j])
        }
        return eligible.indices.filter { quotes.containsKey(it) }.map { i ->
            ForgetMessageCandidate(
                id = eligible[i].id,
                conversationId = eligible[i].conversationId,
                sentenceTokens = split[i].map { ForgetMemoryMatcher.tokens(it).toSet() }.filter { it.isNotEmpty() },
                quote = shorten(quotes.getValue(i)),
            )
        }
    }

    private fun shorten(sentence: String): String = if (sentence.length <= QUOTE_MAX) sentence else sentence.take(QUOTE_MAX - 1).trimEnd() + "…"

    private const val QUOTE_MAX = 60

    /** The held messages that state [memoryText]'s fact. */
    fun statingFact(messages: List<ForgetMessageCandidate>, memoryText: String): List<ForgetMessageCandidate> {
        val words = ForgetMemoryMatcher.tokens(memoryText).toSet()
        if (words.isEmpty()) return emptyList()
        return messages.filter { m ->
            m.sentenceTokens.any { sentence -> sentence.count { it in words }.toDouble() / words.size >= MIN_MEMORY_SHARE }
        }
    }
}

object ForgetSummaryMatcher {
    private const val MIN_COVERAGE = 0.75
    private const val MIN_ONE_WORD_SHARE = 0.5
    private const val MIN_PREFIX = 6
    private val GENERIC = setOf(
        "live", "work", "like", "love", "enjoy", "play", "drive", "eat", "hate", "prefer", "want", "need", "have", "take",
        "keep", "leave", "start", "feel", "know", "think", "use", "make", "made", "go", "goe", "get", "getting", "moved",
    )
    private val HEAD = Regex("\\b(?:my|our)\\s+([\\p{L}'’]+)", RegexOption.IGNORE_CASE)

    fun states(fact: String, row: String, marked: List<String>, otherUserMessages: List<String>, ignore: Set<String> = emptySet()): Boolean {
        val all = ForgetMemoryMatcher.factWords(fact).let { w -> (w - ignore).ifEmpty { w } }
        val words = ForgetMemoryMatcher.factWords(row)
        if (all.isEmpty() || words.isEmpty()) return false
        val content = (all - GENERIC).ifEmpty { all }
        val sameSign = ForgetMemoryMatcher.hasNegation(fact) == ForgetMemoryMatcher.hasNegation(row)
        if (sameSign && (covers(all, words, oneWordBar = true) || covers(content, words, oneWordBar = true))) return true
        if (marked.isEmpty()) return false
        if (covers(content, words, oneWordBar = false)) return true
        val head = HEAD.find(fact)?.let { ForgetMemoryMatcher.tokens(it.groupValues[1]).toSet() }.orEmpty()
        val said = marked.flatMap { ForgetMemoryMatcher.tokens(it) }.toSet()
        val elsewhere = otherUserMessages.flatMap { ForgetMemoryMatcher.tokens(it) }.toSet()
        return (all - GENERIC - head).any { it in said && it !in elsewhere && inRow(it, words) }
    }

    /** True when [row] says more than [fact]: a word of the row that the fact lacks, or a different negation (#2954). */
    fun saysMore(fact: String, row: String, ignore: Set<String> = emptySet()): Boolean {
        val f = ForgetMemoryMatcher.factWords(fact).let { w -> (w - ignore).ifEmpty { w } }
        val r = ForgetMemoryMatcher.factWords(row) - ignore
        return (r - f).isNotEmpty() || ForgetMemoryMatcher.hasNegation(fact) != ForgetMemoryMatcher.hasNegation(row)
    }

    private fun covers(fact: Set<String>, row: Set<String>, oneWordBar: Boolean): Boolean {
        val shared = fact.count { inRow(it, row) }
        if (shared.toDouble() / fact.size < MIN_COVERAGE) return false
        return !oneWordBar || fact.size > 1 || shared.toDouble() / row.size >= MIN_ONE_WORD_SHARE
    }

    private fun inRow(word: String, row: Set<String>): Boolean = row.any { sameWord(word, it) }

    private fun sameWord(a: String, b: String): Boolean =
        a == b || (a.all(Char::isLetter) && b.all(Char::isLetter) && a.commonPrefixWith(b).length >= MIN_PREFIX)
}

/** Reply text for the forget intent (#2581). Says where to manage memories when there is no match. */
object ForgetMemoryReplies {
    const val NO_QUERY = "What should I forget? You can also delete saved memories on the Memory screen in Settings."
    const val NO_MATCH =
        "I couldn't find a saved memory about that. You can see and delete saved memories on the Memory screen in Settings."
    const val NEEDS_WHOLE_FACT =
        "I couldn't find a saved memory about that. Tell me the whole thing, like 'forget that my dog is called Biscuit', " +
            "and I'll check our chats too."
    const val NOTHING_PENDING = "There's no memory waiting to be forgotten."
    const val EXPIRED = "That's expired. Say 'forget that …' again."

    /**
     * The question before a yes (#2581, #2939). Quotes up to three chat messages a yes will stop using, so the user sees
     * what would be hidden. The wording is checked to read well aloud.
     */
    fun question(
        matches: List<ForgetMemoryCandidate>,
        messages: List<ForgetMessageCandidate> = emptyList(),
        summaries: List<ForgetSummary> = emptyList(),
        allChosen: Boolean = false,
    ): String {
        if (matches.isEmpty() && summaries.isEmpty()) {
            val n = messages.size
            return "I found no saved memory about that, but ${chatMessages(n)} ${mentionVerb(n)} it${mentionList(messages)}. " +
                "Shall I stop using ${if (n == 1) "it" else "them"}? Say yes."
        }
        if (matches.isEmpty()) {
            // Only chat summaries (and maybe messages) state it: the question quotes the rows that say more (#2954).
            val n = summaries.size
            val says = "but ${chatSummaries(n)} ${if (n == 1) "says" else "say"} it${summaryQuotes(summaries)}"
            val msgPart = if (messages.isEmpty()) "" else " ${chatMessages(messages.size)} ${mentionVerb(messages.size)} it${mentionList(messages)}."
            val shall = if (messages.isEmpty()) "Shall I delete ${if (n == 1) "it" else "them"}? Say yes." else
                "Shall I delete ${if (n == 1) "the summary" else "the summaries"} and stop using ${if (messages.size == 1) "it" else "them"}? Say yes."
            return "I found no saved memory about that, $says.$msgPart $shall"
        }
        val chatNote = statingAny(matches, messages).let { shown ->
            if (shown.isEmpty()) "" else " It also stops using ${chatMessages(shown.size)} that ${thatMention(shown.size)} it${mentionList(shown)}."
        }
        val summaryNote = summaryNote(summaries)
        return when {
            matches.size == 1 -> "I found this memory: \"${matches[0].text}\". Shall I forget it? Say yes to delete it.$summaryNote$chatNote"
            allChosen || ForgetMemoryMatcher.nearDuplicates(matches) ->
                "I found ${matches.size} memories about that: ${numbered(matches, messages)} " +
                    "Shall I forget them all? Say yes to delete them.$summaryNote$chatNote"
            else ->
                "I found ${matches.size} memories about that: ${numbered(matches, messages)} Which one should I forget? " +
                    "Say the number, or say all of them."
        }
    }

    /** " It also deletes 2 chat summaries that say the same." / quotes the rows that say more, in full (#2954). */
    private fun summaryNote(summaries: List<ForgetSummary>): String {
        if (summaries.isEmpty()) return ""
        val more = summaries.filter { it.sayMore }
        val same = summaries.size - more.size
        return when {
            more.isEmpty() -> " It also deletes ${chatSummaries(summaries.size)} that ${if (same == 1) "says" else "say"} the same."
            same == 0 -> " It also deletes ${chatSummaries(summaries.size)}${summaryQuotes(summaries)}."
            else -> " It also deletes ${chatSummaries(summaries.size)}. $same ${if (same == 1) "says" else "say"} the same. " +
                "${more.size} ${if (more.size == 1) "says" else "say"} more${summaryQuotes(more)}."
        }
    }

    /** ": \"a\", \"b\"" for the summaries that say more, or "" when none do. Every quoted row is in full. */
    private fun summaryQuotes(summaries: List<ForgetSummary>): String {
        val more = summaries.filter { it.sayMore }.ifEmpty { return "" }
        return ": " + more.joinToString(", ") { "\"${it.row.text}\"" }
    }

    private fun chatSummaries(count: Int): String = if (count == 1) "1 chat summary" else "$count chat summaries"

    private fun numbered(matches: List<ForgetMemoryCandidate>, messages: List<ForgetMessageCandidate>): String =
        matches.withIndex().joinToString(" ") {
            val count = ForgetMessageMatcher.statingFact(messages, it.value.text).size
            val note = if (count == 0) "" else " (${chatMessages(count)})"
            "${it.index + 1}. \"${it.value.text}\"$note."
        }

    /** The chat messages that state at least one of [matches]' facts. */
    fun statingAny(matches: List<ForgetMemoryCandidate>, messages: List<ForgetMessageCandidate>): List<ForgetMessageCandidate> =
        messages.filter { m -> matches.any { ForgetMessageMatcher.statingFact(listOf(m), it.text).isNotEmpty() } }

    /** The reply after a forget (#2581, #2939): [markedCount] chat messages stopped being used; they stay visible. */
    fun forgotten(
        matches: List<ForgetMemoryCandidate>,
        markedCount: Int = 0,
        summaryCount: Int = 0,
        profileStillMentions: Boolean = false,
    ): String {
        val profilePart = if (profileStillMentions) " Your profile still mentions it. You can change it in Settings, under User Profile." else ""
        val stopped = if (markedCount == 0) "" else
            "that ${thatMention(markedCount)} it; ${stay(markedCount)} visible in the chat."
        val msgs = if (markedCount == 0) "" else chatMessages(markedCount)
        if (matches.isEmpty()) {
            return when {
                summaryCount == 0 -> "Okay, I stopped using $msgs $stopped$profilePart"
                markedCount == 0 -> "Okay, I deleted ${chatSummaries(summaryCount)}.$profilePart"
                else -> "Okay, I deleted ${chatSummaries(summaryCount)} and stopped using $msgs $stopped$profilePart"
            }.replace("  ", " ")
        }
        val head = if (matches.size == 1) "Forgotten: \"${matches[0].text}\"." else "Forgotten ${matches.size} memories."
        val summaryPart = if (summaryCount == 0) "" else " I also deleted ${chatSummaries(summaryCount)}."
        val msgPart = if (markedCount == 0) "" else " I also stopped using $msgs $stopped"
        return "$head$summaryPart$msgPart$profilePart"
    }

    private fun chatMessages(count: Int): String = if (count == 1) "1 chat message" else "$count chat messages"

    private fun mentionVerb(count: Int): String = if (count == 1) "mentions" else "mention"

    private fun thatMention(count: Int): String = if (count == 1) "mentions" else "mention"

    /** "it stays" for one message, "they stay" for more (#2939). */
    private fun stay(count: Int): String = if (count == 1) "it stays" else "they stay"

    /** ": "x", "y" and 2 more", or an empty string when there is nothing to quote. */
    private fun mentionList(messages: List<ForgetMessageCandidate>): String {
        if (messages.isEmpty()) return ""
        val shown = messages.take(MAX_QUOTES).map { "\"${it.quote}\"" }
        val rest = messages.size - shown.size
        val list = when {
            rest > 0 -> shown.joinToString(", ") + " and $rest more"
            shown.size == 1 -> shown[0]
            else -> shown.dropLast(1).joinToString(", ") + " and " + shown.last()
        }
        return ": $list"
    }

    private const val MAX_QUOTES = 3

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
