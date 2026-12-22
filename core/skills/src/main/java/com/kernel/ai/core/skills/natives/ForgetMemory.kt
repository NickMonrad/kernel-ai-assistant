package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMessageSource
import com.kernel.ai.core.skills.QuickIntentRouter
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** A saved memory the forget intent can match: a core memory or an episodic one (#2581). */
data class ForgetMemoryCandidate(val id: String, val text: String, val isCore: Boolean, val conversationId: String? = null)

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
        data class Held(val ask: ForgetAsk) : Hold
        object Expired : Hold
        object None : Hold
    }

    private data class Offer(val ask: ForgetAsk, val offeredAtMs: Long)

    private val held = AtomicReference<Offer?>(null)

    /** What the last forget turn did. The chat reads this flag, not the reply's words (#2939). */
    @Volatile var lastOutcome: ForgetOutcome = ForgetOutcome.NOT_ACTED

    /** The router's query for the last forget request, as the handler received it (#2939). */
    @Volatile var lastQuery: String = ""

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

    /**
     * A forget phrase needs two words that say something to hide chat messages; one ("my car", "I've got a dog") is too
     * broad (#2939, #2954). A naming word counts as the second one: "my dog's name".
     */
    fun isSpecificEnough(clause: String): Boolean =
        ForgetText(clause).let { it.on(it.basis).size } >= 2 || STATEMENT.containsMatchIn(clause)

    /** "I'm diabetic" states a fact, and the question quotes it, so one word of it is enough to check messages (#2939). */
    private val STATEMENT = Regex("\\b(?:i'm|i’m|i am)\\b", RegexOption.IGNORE_CASE)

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
        val asked = ForgetText(query)
        val basis = asked.basis
        val memories = candidates.map { it to ForgetText(it.text) }
        val queryWords = asked.on(basis) - commonWords(memories.map { it.second.on(basis) }, commonMinDocuments)
        return memories.mapNotNull { (candidate, text) -> score(candidate, asked, text, queryWords, text.on(basis)) }
            .sortedWith(BEST_FIRST)
            .map { it.candidate }
    }

    private fun commonWords(texts: List<Set<String>>, minDocuments: Int = 0): Set<String> {
        if (texts.size < COMMON_MIN_CANDIDATES) return emptySet()
        val documentFrequency = HashMap<String, Int>()
        texts.forEach { words -> words.forEach { documentFrequency[it] = (documentFrequency[it] ?: 0) + 1 } }
        return documentFrequency.filterValues { it > texts.size * COMMON_SHARE && it >= minDocuments }.keys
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
     * The core memories that [query] names, best first, at most [MAX_MATCHES] (#2954). A core memory has no chat link that
     * could confirm a loose match, so on top of [allMatches]:
     * - the user's name ([userName]) never counts, except in a request about the name itself;
     * - a word that most memories have still has to be found; it only can't be the one word that makes the match;
     * - a general verb is left out only when two other words are left, and the memory does not say a different one
     *   ("I hate coriander" is not "loves coriander");
     * - "I have / own / got a boat" needs a memory that says someone has it.
     */
    fun coreMatches(query: String, core: List<ForgetMemoryCandidate>, userName: Set<String>): List<ForgetMemoryCandidate> {
        val asked = ForgetText(query)
        val memories = core.map { it to ForgetText(it.text) }
        if (asked.isAboutMyName(userName)) {
            val value = asked.bare - userName
            return memories.filter { (_, m) ->
                m.givesUserName(userName + asked.bare) && m.content.containsAll(value) &&
                    asked.negates(userName) { it in value } == m.negates(userName) { it in value }
            }.map { it.first }.take(MAX_MATCHES)
        }
        val basis = asked.basis
        fun wordsOf(t: ForgetText) = (t.on(basis) - userName).ifEmpty { t.on(basis) }
        val all = wordsOf(asked)
        val rare = all - commonWords(memories.map { wordsOf(it.second) })
        val verbs = all intersect ForgetSummaryMatcher.GENERIC
        val things = all - verbs
        val fits = memories.filter { (_, m) ->
            if (all.size == 1) {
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
        return (scored + stated).distinctBy { it.id }.take(MAX_MATCHES)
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
    /** The whole message, to tell at the yes whether it is still the one that was asked about (#2954). */
    val text: String = "",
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
        // "I'm Hana" states "my name is Hana" with no naming word: the sentence says nothing but the name (#2954).
        val asked = ForgetText(query)
        if (asked.bare.isNotEmpty() && asked.isAboutMyName(emptySet())) {
            split.forEachIndexed { i, ss ->
                ss.firstOrNull { s -> ForgetText(s).let { it.bare == asked.bare && it.hasNegation == asked.hasNegation } }
                    ?.let { quotes.putIfAbsent(i, it) }
            }
        }
        return eligible.indices.filter { quotes.containsKey(it) }.map { i ->
            ForgetMessageCandidate(
                id = eligible[i].id,
                conversationId = eligible[i].conversationId,
                sentenceTokens = split[i].map { ForgetMemoryMatcher.tokens(it).toSet() }.filter { it.isNotEmpty() },
                quote = shorten(quotes.getValue(i)),
                text = eligible[i].content,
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

    /** True when [row] says more than each of [facts]: a word that the fact lacks, or a different negation (#2954). */
    internal fun saysMore(facts: List<ForgetText>, row: ForgetText, ignore: Set<String>): Boolean = facts.none { fact ->
        fact.content.containsAll(row.content - ignore) && fact.hasNegation == row.hasNegation
    }

    /** [words] of [fact] are in [row] with the same negation; one word alone must also be half of the row. */
    internal fun covers(words: Set<String>, fact: ForgetText, row: ForgetText, rowWords: Set<String>, userName: Set<String>): Boolean {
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
    const val NOTHING_PENDING = "There's no memory waiting to be forgotten."
    const val EXPIRED = "That's expired. Say 'forget that …' again."

    /** Everything the question was about went away on another screen before the yes (#2954). */
    const val ALREADY_GONE = "That's already gone, so there was nothing left to forget."

    /**
     * The question before a yes (#2581, #2939, #2954). It mentions everything that a yes, or any answer it offers, would
     * delete or stop using: a summary that says more than the fact in full, the rest by quote or by count.
     * [changes] is what is new since the last question. The wording is checked to read well aloud.
     */
    fun question(ask: ForgetAsk, changes: ForgetChanges = ForgetChanges.NONE): String {
        val d = ask.deletion
        val matches = ask.offered
        val lead = changesNote(changes)
        if (matches.isEmpty()) return lead + withoutMemory(d.messages, d.summaries)
        if (ask.mustChoose) {
            return "${lead}I found ${matches.size} memories about that: ${numbered(matches) { ask.plan.countsFor(it) }} " +
                "Which one should I forget? Say the number, or say all of them."
        }
        val notes = summaryNote(d.summaries) + if (d.messages.isEmpty()) "" else {
            " It also stops using ${chatMessages(d.messages.size)} that ${mentionVerb(d.messages.size)} it${mentionList(d.messages)}."
        }
        return lead + if (matches.size == 1) {
            "I found this memory: \"${matches[0].text}\". Shall I forget it? Say yes to delete it.$notes"
        } else {
            "I found ${matches.size} memories about that: ${numbered(matches)} Shall I forget them all? Say yes to delete them.$notes"
        }
    }

    /** No saved memory: only chat messages, chat summaries or both. */
    private fun withoutMemory(messages: List<ForgetMessageCandidate>, summaries: List<ForgetSummary>): String {
        val n = messages.size
        val mention = "${chatMessages(n)} ${mentionVerb(n)} it${mentionList(messages)}."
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

    /** "1. "…" (1 chat message, 1 chat summary)." with [counts] for a which-one question, where each number takes its own. */
    private fun numbered(
        matches: List<ForgetMemoryCandidate>,
        counts: (ForgetMemoryCandidate) -> Pair<Int, Int> = { 0 to 0 },
    ): String = matches.withIndex().joinToString(" ") { (i, memory) ->
        val (messages, summaries) = counts(memory)
        val parts = listOfNotNull(
            chatMessages(messages).takeIf { messages > 0 },
            chatSummaries(summaries).takeIf { summaries > 0 },
        )
        "${i + 1}. \"${memory.text}\"${if (parts.isEmpty()) "" else parts.joinToString(", ", " (", ")")}."
    }

    /** The reply after a forget (#2581, #2939): [markedCount] chat messages stopped being used; they stay visible. */
    fun forgotten(
        matches: List<ForgetMemoryCandidate>,
        markedCount: Int = 0,
        summaryCount: Int = 0,
        profileStillMentions: Boolean = false,
    ): String {
        val profilePart = if (profileStillMentions) " Your profile still mentions it. You can change it in Settings, under User Profile." else ""
        val stopped = if (markedCount == 0) "" else
            "that ${mentionVerb(markedCount)} it; ${stay(markedCount)} visible in the chat."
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

    /** "it stays" for one message, "they stay" for more (#2939). */
    private fun stay(count: Int): String = if (count == 1) "it stays" else "they stay"

    /** ": "x", "y" and 2 more", or an empty string when there is nothing to quote. */
    private fun mentionList(messages: List<ForgetMessageCandidate>): String {
        if (messages.isEmpty()) return ""
        val shown = messages.take(MAX_QUOTES).map { "\"${it.quote}\"" }
        val rest = messages.size - shown.size
        val list = if (rest > 0) shown.joinToString(", ") + " and $rest more" else listed(shown)
        return ": $list"
    }

    /** "a", "a and b", "a, b and c". */
    private fun listed(items: List<String>): String =
        if (items.size == 1) items[0] else items.dropLast(1).joinToString(", ") + " and " + items.last()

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
