package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMessageSource

/** What is stored, read once for one forget turn (#2954). [userName] is the user's name in stems. */
data class ForgetStore(
    val core: List<ForgetMemoryCandidate>,
    val summaries: List<ForgetMemoryCandidate>,
    val messages: List<ForgetMessageSource>,
    val userName: Set<String> = emptySet(),
)

/** A chat summary a forget deletes. [saysMore]: it says more than what is being forgotten, so it is quoted in full. */
data class ForgetSummary(val row: ForgetMemoryCandidate, val saysMore: Boolean)

/** Exactly what one answer deletes ([memories], [summaries]) and marks as forgotten ([messages]). */
data class ForgetDeletion(
    val memories: List<ForgetMemoryCandidate>,
    val messages: List<ForgetMessageCandidate>,
    val summaries: List<ForgetSummary>,
) {
    val isEmpty: Boolean get() = memories.isEmpty() && messages.isEmpty() && summaries.isEmpty()

    /** Every id with the text it had. */
    val texts: Map<String, String> by lazy(LazyThreadSafetyMode.NONE) {
        memories.associate { it.id to it.text } + messages.associate { it.id to it.text } + summaries.associate { it.row.id to it.row.text }
    }
}

/**
 * What a request would forget, from what is stored (#2954). The question and the yes both read their answer from
 * [deletion], so what is shown is what goes.
 *
 * [messageOwners] and [summaryOwners] say which of [memories] each item belongs to: the one it matches best, or several
 * on a tie. When all of [memories] are [oneFact], everything here goes together and the owners only matter if the user
 * still picks one of the copies.
 */
data class ForgetPlan(
    val query: String,
    val specific: Boolean = true,
    val memories: List<ForgetMemoryCandidate> = emptyList(),
    val messages: List<ForgetMessageCandidate> = emptyList(),
    val messageOwners: Map<String, Set<String>> = emptyMap(),
    val summaries: List<ForgetMemoryCandidate> = emptyList(),
    val summaryOwners: Map<String, Set<String>> = emptyMap(),
    val userName: Set<String> = emptySet(),
) {
    /** No memory, one memory, or copies of one: a plain yes is enough. Otherwise the user must choose. */
    val oneFact: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        memories.size <= 1 || ForgetMemoryMatcher.nearDuplicates(memories)
    }

    val isEmpty: Boolean get() = memories.isEmpty() && messages.isEmpty() && summaries.isEmpty()

    /** What goes when the user picks the memories with the ids [picked], or everything when it is null. */
    fun deletion(picked: Set<String>?): ForgetDeletion {
        fun goes(owners: Set<String>?) = picked == null || owners.orEmpty().any { it in picked }
        val taken = memories.filter { picked == null || it.id in picked }
        val facts = factsFor(taken, whole = picked == null).map(::ForgetText)
        return ForgetDeletion(
            memories = taken,
            messages = messages.filter { goes(messageOwners[it.id]) },
            summaries = summaries.filter { goes(summaryOwners[it.id]) }.map { row ->
                ForgetSummary(row, ForgetSummaryMatcher.saysMore(facts, ForgetText(row.text), userName))
            },
        )
    }

    /** How many messages and summaries go when only [memory] is picked. */
    fun countsFor(memory: ForgetMemoryCandidate): Pair<Int, Int> =
        messages.count { memory.id in messageOwners[it.id].orEmpty() } to summaries.count { memory.id in summaryOwners[it.id].orEmpty() }

    /** The texts being forgotten: the memories, and the request itself when it states a fact and nothing was left out. */
    private fun factsFor(taken: List<ForgetMemoryCandidate>, whole: Boolean): List<String> =
        taken.map { it.text } + listOf(query).filter { (whole && oneFact && specific) || taken.isEmpty() }

    /** True when the user's profile still states what [deletion] forgot. The profile is never changed. */
    fun profileStates(profile: String, deletion: ForgetDeletion): Boolean {
        if (profile.isBlank()) return false
        val facts = factsFor(deletion.memories, whole = deletion.memories.size == memories.size).map(::ForgetText)
        return ForgetMemoryMatcher.clauses(profile).map(::ForgetText).any { clause ->
            facts.any { clause.statesAsProfile(it, userName) }
        }
    }
}

/** What a yes would take now that the last question did not mention. */
data class ForgetChanges(val newMemories: Int = 0, val newSummaries: Int = 0, val newMessages: Int = 0, val edited: Int = 0) {
    companion object {
        val NONE = ForgetChanges()

        fun between(shown: ForgetDeletion, now: ForgetDeletion): ForgetChanges = ForgetChanges(
            newMemories = now.memories.count { it.id !in shown.texts },
            newSummaries = now.summaries.count { it.row.id !in shown.texts },
            newMessages = now.messages.count { it.id !in shown.texts },
            edited = now.texts.count { (id, text) -> id in shown.texts && shown.texts[id] != text },
        )
    }
}

sealed interface ForgetAnswer {
    /** Ask [ask]: a choice is still open, or a yes would take something the last question did not show. */
    data class AskAgain(val ask: ForgetAsk, val changes: ForgetChanges) : ForgetAnswer

    /** The last question showed all of [deletion]. */
    data class Delete(val deletion: ForgetDeletion) : ForgetAnswer
}

/** One forget question: the [plan] it was asked from, and the memories the user has [picked] so far (null: none). */
data class ForgetAsk(val plan: ForgetPlan, val picked: Set<String>? = null) {
    val mustChoose: Boolean get() = picked == null && !plan.oneFact

    /** What a yes takes; for a which-one question, what any of its answers could take. */
    val deletion: ForgetDeletion by lazy(LazyThreadSafetyMode.NONE) { plan.deletion(picked) }

    /** The memories as the question lists them; a number points into this list. */
    val offered: List<ForgetMemoryCandidate> get() = deletion.memories

    val ids: List<String> get() = deletion.texts.keys.toList()

    /** What the user's answer leads to: [choice] is a number, "all", "both", "last", or null for a plain yes. */
    fun answer(choice: String?, now: ForgetPlan): ForgetAnswer {
        val selected = if (choice == null) null else ForgetMemoryMatcher.selection(offered, choice)
        val unanswered = if (choice == null) mustChoose else selected == null
        val pick = when {
            selected.isNullOrEmpty() -> picked
            // Every copy of one fact is the same as a plain yes.
            plan.oneFact && selected.size == plan.memories.size -> null
            else -> selected.mapTo(LinkedHashSet()) { it.id }
        }
        val shown = plan.deletion(pick)
        val next = ForgetAsk(now, pick)
        val changes = ForgetChanges.between(shown, next.deletion)
        // A which-one question only counts the summaries, so one that says more is still to be quoted.
        val quoted = if (mustChoose) emptySet() else deletion.summaries.filter { it.saysMore }.map { it.row.id }.toSet()
        val unquoted = next.deletion.summaries.any { it.saysMore && it.row.id !in quoted }
        return if (unanswered || next.mustChoose || changes != ForgetChanges.NONE || unquoted) {
            ForgetAnswer.AskAgain(next, changes)
        } else {
            ForgetAnswer.Delete(next.deletion)
        }
    }
}

/** Decides what a forget request would delete or mark (#2954). Pure: the same input always gives the same plan. */
object ForgetPlanner {

    /**
     * [before] is the plan the user was last asked about, when this is the answer to it. What it held stays in the plan
     * while it is still stored with the same text, so a yes never leaves behind something the question promised to take.
     */
    fun plan(query: String, stored: ForgetStore, before: ForgetPlan? = null): ForgetPlan {
        val specific = ForgetMemoryMatcher.isSpecificEnough(query)
        val texts = (stored.core + stored.summaries).associate { it.id to it.text }
        val kept = before?.memories.orEmpty().filter { texts[it.id] == it.text }
        // A vague phrase with no core memory numbers the summaries it matches; otherwise summaries are never numbered.
        val matched = ForgetMemoryMatcher.coreMatches(query, stored.core, stored.userName)
            .ifEmpty { if (specific) emptyList() else ForgetMemoryMatcher.matches(query, stored.summaries) }
        val memories = (kept + matched).distinctBy { it.id }.take(ForgetMemoryMatcher.MAX_MATCHES)
        val empty = ForgetPlan(query, specific, memories, userName = stored.userName)
        if (memories.isEmpty() && !specific) return empty.keeping(before, stored)

        val found = ForgetMessageMatcher.matchingMessages(query, stored.messages)
        val facts = memories.map { ForgetText(it.text) }
        val messageOwners = found.associate { m ->
            m.id to owners(memories, facts) { i ->
                if (ForgetMessageMatcher.statingFact(listOf(m), memories[i].text).isEmpty()) null else {
                    m.sentenceTokens.maxOf { ForgetText.similarity(it - stored.userName, facts[i].content - stored.userName) }
                }
            }
        }
        // A specific request for one fact takes every message it found; otherwise only those that state a memory.
        val messages = if (empty.oneFact && specific) found else found.filter { messageOwners.getValue(it.id).isNotEmpty() }
        val plan = empty.copy(messages = messages, messageOwners = messageOwners)
        return plan.withSummaries(stored, facts).keeping(before, stored)
    }

    private fun ForgetPlan.withSummaries(stored: ForgetStore, facts: List<ForgetText>): ForgetPlan {
        if (memories.any { !it.isCore }) return this
        val taken = messages.map { it.id }.toSet()
        val linked = messages.map { it.conversationId }.toSet()
        // Only a chat with a message that goes can say where a summary came from, so only those chats are split into words.
        val chats = stored.messages.filter { it.conversationId in linked }.groupBy({ it.conversationId }) {
            ChatWords(it.id, it.role == "user", ForgetText(it.content).tokens.toSet())
        }
        /** Per chat, the words of [fact] that only the messages in [marked] have; no entry for a chat with none of them. */
        fun traces(fact: ForgetText, marked: Set<String>): Map<String, Set<String>> = buildMap {
            for ((chat, said) in chats) {
                val (own, rest) = said.partition { it.id in marked }
                if (own.isEmpty()) continue
                put(chat, ForgetSummaryMatcher.tracesOf(fact, own.map { it.words }, rest.filter { it.isUser }.map { it.words }, userName))
            }
        }
        val byMemory = memories.mapIndexed { i, memory ->
            traces(facts[i], messages.filter { memory.id in messageOwners[it.id].orEmpty() }.map { it.id }.toSet())
        }
        val wholeFacts = when {
            !oneFact -> emptyList()
            specific -> facts + ForgetText(query)
            else -> facts
        }.map { it to traces(it, taken) }

        val owners = HashMap<String, Set<String>>()
        val rows = stored.summaries.filter { row ->
            val text = ForgetText(row.text)
            val rowOwners = owners(memories, facts) { i ->
                if (!ForgetSummaryMatcher.states(facts[i], text, byMemory[i][row.conversationId], userName)) null else {
                    ForgetText.similarity(text.content - userName, facts[i].content - userName)
                }
            }
            owners[row.id] = rowOwners
            rowOwners.isNotEmpty() ||
                wholeFacts.any { (fact, traces) -> ForgetSummaryMatcher.states(fact, text, traces[row.conversationId], userName) }
        }
        return copy(summaries = rows, summaryOwners = owners)
    }

    private class ChatWords(val id: String, val isUser: Boolean, val words: Set<String>)

    /**
     * The memories an item belongs to: of those it states ([score] is not null), the best match, or all that tie. So a
     * picked memory takes an item only when no memory that was not picked matches it better.
     */
    private fun owners(memories: List<ForgetMemoryCandidate>, facts: List<ForgetText>, score: (Int) -> Double?): Set<String> {
        val scores = facts.indices.map(score)
        val best = scores.filterNotNull().maxOrNull() ?: return emptySet()
        return memories.indices.filter { scores[it] == best }.mapTo(LinkedHashSet()) { memories[it].id }
    }

    /** Adds what [before] held and this plan lacks, while it is still stored with the text that was shown. */
    private fun ForgetPlan.keeping(before: ForgetPlan?, stored: ForgetStore): ForgetPlan {
        if (before == null) return this
        val messageTexts = stored.messages.associate { it.id to it.content }
        val summaryTexts = stored.summaries.associate { it.id to it.text }
        val used = memories.map { it.id }.toSet()
        return copy(
            messages = (messages + before.messages.filter { messageTexts[it.id] == it.text }).distinctBy { it.id },
            messageOwners = messageOwners.joined(before.messageOwners),
            summaries = (summaries + before.summaries.filter { summaryTexts[it.id] == it.text && it.id !in used }).distinctBy { it.id },
            summaryOwners = summaryOwners.joined(before.summaryOwners),
        )
    }

    private fun Map<String, Set<String>>.joined(other: Map<String, Set<String>>): Map<String, Set<String>> =
        (keys + other.keys).associateWith { this[it].orEmpty() + other[it].orEmpty() }
}
