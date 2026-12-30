package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.profile.ProfileSentence
import com.kernel.ai.core.memory.repository.ForgetMessageSource
import com.kernel.ai.core.memory.repository.ForgetProfileEdit

/**
 * What is stored, read once for one forget turn (#2954). [messages] leaves out the request, whose id is
 * [requestMessageId]. [userName] is the user's first name in stems; see [ForgetUserName].
 */
data class ForgetStore(
    val core: List<ForgetMemoryCandidate>,
    val summaries: List<ForgetMemoryCandidate>,
    val messages: List<ForgetMessageSource>,
    val name: ForgetUserName = ForgetUserName(null),
    val requestMessageId: String? = null,
    /** The rows of the important dates list whose label is what the request names (#2958). */
    val dates: List<ForgetDate> = emptyList(),
    /** Every row of the important dates list, for a request about a birthday or anniversary. */
    val savedDates: List<ForgetDate> = emptyList(),
    /** The user profile as the user wrote it (#3009). */
    val profile: String = "",
    /** What was just saved in place of the thing to forget (#3051). It is not in [core]. */
    val replacement: ForgetReplacement.Saved? = null,
)

/**
 * The user's name, which the matchers leave out. Only the first name on its own: a surname can be an ordinary word, so
 * it is left out only directly after the first name (Nick Bird's own bird is still a bird).
 */
class ForgetUserName(fullName: String?) {
    private val parts = fullName.orEmpty().trim().split(' ').filter { it.isNotEmpty() }
    val stems: Set<String> = parts.take(1).flatMap { ForgetText(it).tokens }.toSet()
    private val whole = if (parts.size < 2) null else Regex(
        "(?<![\\p{L}\\p{N}])(" + Regex.escape(parts[0]) + ")" +
            parts.drop(1).joinToString("") { "(?:\\s+" + Regex.escape(it) + ")?" } + "(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )

    /** [text] with "Nick Bird" as "Nick". */
    fun shorten(text: String): String = whole?.replace(text) { it.groupValues[1] } ?: text
}

/** A chat summary a forget deletes. [saysMore]: it says more than what is being forgotten, so it is quoted in full. */
data class ForgetSummary(val row: ForgetMemoryCandidate, val saysMore: Boolean)

/** A sentence of the user profile that says just the fact (#3009). The id is made from the text, so an edited one is a new one. */
data class ForgetProfileSentence(val sentence: ProfileSentence) {
    val text: String get() = sentence.text
    val id: String get() = "profile-" + Integer.toHexString(text.hashCode())
}

/** Exactly what one answer deletes ([memories], [summaries], [dates], [profile]) and marks as forgotten ([messages]). */
data class ForgetDeletion(
    val memories: List<ForgetMemoryCandidate>,
    val messages: List<ForgetMessageCandidate>,
    val summaries: List<ForgetSummary>,
    val dates: List<ForgetDate> = emptyList(),
    val profile: List<ForgetProfileSentence> = emptyList(),
) {
    val isEmpty: Boolean
        get() = memories.isEmpty() && messages.isEmpty() && summaries.isEmpty() && dates.isEmpty() && profile.isEmpty()

    /** The ids of what says more than the fact. A question about one choice quotes all of these. */
    val sayingMore: Set<String>
        get() = (summaries.filter { it.saysMore }.map { it.row.id } + messages.filter { it.saysMore }.map { it.id }).toSet()

    /** Every id with the text it had. */
    val texts: Map<String, String> by lazy(LazyThreadSafetyMode.NONE) {
        memories.associate { it.id to it.text } + messages.associate { it.id to it.text } +
            summaries.associate { it.row.id to it.row.text } + dates.associate { it.id to it.text } +
            profile.associate { it.id to it.text }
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
    val name: ForgetUserName = ForgetUserName(null),
    /** The message with the request. No later plan may find it, whatever the user has answered since (#2939). */
    val requestMessageId: String? = null,
    /** Memories that match too, beyond the [ForgetMemoryMatcher.MAX_MATCHES] listed. */
    val unlisted: Int = 0,
    /** Memories that the same request would find once the listed ones are gone. */
    val left: Int = 0,
    /** Memories the last question listed that now say something else and no longer match. They are kept. */
    val changed: Set<String> = emptySet(),
    /** Saved dates with the label the request names. They go with a yes, or with "all", never with one picked memory (#2958). */
    val dates: List<ForgetDate> = emptyList(),
    /** The request is about a birthday or anniversary: what goes is decided by [days], not by one memory. */
    val aboutDate: Boolean = false,
    /** The different days found, as the user picks them: "Dave Smith's birthday, 3 June" (#2958). */
    val days: List<ForgetMemoryCandidate> = emptyList(),
    /** The [days] that each memory, message, summary and saved date gives, by id. It goes only when all of these are picked. */
    val daysOfItem: Map<String, Set<String>> = emptyMap(),
    /** The request can mean more than one of [days]. */
    val mustPickDay: Boolean = false,
    /** The user profile. [deletion] says which of its sentences go. */
    val profile: String = "",
    /** What the request said beside the forget. It is not saved, and the reply after the yes says so (#3006). */
    val newStatements: List<String> = emptyList(),
    /** The memory saved in place of the forgotten one (#3051). No later plan for this request may find it. */
    val replacement: ForgetReplacement.Saved? = null,
    /** The messages that each of [memories] was made from, by its id (#3278). They go with it, whatever their words. */
    val sources: Map<String, List<ForgetMessageCandidate>> = emptyMap(),
) {
    /** The request states a fact of its own: "I'm allergic to nuts", not "nuts" or "Nick likes". */
    val statesFact: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        specific && ForgetText(name.shorten(query)).let { (it.on(it.basis) - name.stems - ForgetSummaryMatcher.GENERIC).isNotEmpty() }
    }

    private fun textOf(text: String) = ForgetText(name.shorten(text))

    /** No memory, one memory, or copies of one: a plain yes is enough. Otherwise the user must choose. */
    val oneFact: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        if (aboutDate) !mustPickDay else memories.size <= 1 || ForgetMemoryMatcher.nearDuplicates(memories)
    }

    val isEmpty: Boolean by lazy(LazyThreadSafetyMode.NONE) { deletion(null).isEmpty }

    /** What goes when the user picks the memories with the ids [picked], or everything when it is null. */
    fun deletion(picked: Set<String>?): ForgetDeletion {
        fun dayGoes(id: String) = picked == null || daysOfItem[id].orEmpty().let { it.isNotEmpty() && picked.containsAll(it) }
        fun goes(id: String, owners: Map<String, Set<String>>) =
            if (aboutDate) dayGoes(id) else picked == null || owners[id].orEmpty().any { it in picked }
        val taken = memories.filter { if (aboutDate) dayGoes(it.id) else picked == null || it.id in picked }
        val facts = factsFor(taken).map(::textOf)
        val all = picked == null || memories.all { it.id in picked }
        val byWords = messages.filter { goes(it.id, messageOwners) }
        val linked = taken.flatMap { sources[it.id].orEmpty() }.map { it.copy(isLinkOnly = true) }
        return ForgetDeletion(
            dates = dates.filter { if (aboutDate) dayGoes(it.id) else all },
            memories = taken,
            messages = (byWords + linked).distinctBy { it.id }.map { m ->
                m.copy(saysMore = ForgetSummaryMatcher.saysMore(facts, textOf(m.sentence), name.stems, ForgetText.OTHER_PEOPLE))
            },
            summaries = summaries.filter { goes(it.id, summaryOwners) }.map { row ->
                ForgetSummary(row, ForgetSummaryMatcher.saysMore(facts, textOf(row.text), name.stems, ForgetText.HE_OR_SHE))
            },
            // A picked memory or day takes only what its own memories say, never the request, which can mean another one.
            profile = ForgetProfileMatcher.sentencesSaying(
                profile, taken.map { it.text } + listOf(query).filter { picked == null || (all && !aboutDate) }, name,
            ).map(::ForgetProfileSentence),
        )
    }

    /** Adds the messages of [stored] that each memory was made from: [links] has their ids by memory (#3278). */
    fun withSources(links: Map<String, List<String>>, stored: List<ForgetMessageSource>): ForgetPlan {
        val byId = stored.associateBy { it.id }
        return copy(
            sources = memories.associate { memory ->
                val words = textOf(memory.text).content - name.stems
                memory.id to links[memory.id].orEmpty().mapNotNull(byId::get).map { m ->
                    // The question quotes the sentence that is most like the memory.
                    val sentence = ForgetMessageMatcher.sentences(m.content).maxByOrNull { ForgetText.similarity(textOf(it).content - name.stems, words) }
                    ForgetMessageMatcher.candidate(m, sentence ?: m.content, wanted = words)
                }
            },
        )
    }

    /** The texts being forgotten: the memories, and the request itself when it states a fact. */
    private fun factsFor(taken: List<ForgetMemoryCandidate>): List<String> =
        taken.map { it.text } + listOf(query).filter { statesFact || taken.isEmpty() } + dates.map { it.text }

    /** Takes the profile sentences of [deletion] out, or null when there are none (#3009). */
    fun profileEdit(deletion: ForgetDeletion): ForgetProfileEdit? =
        deletion.profile.map { it.sentence }.takeIf { it.isNotEmpty() }?.let { ForgetProfileMatcher.edit(profile, it, name) }

    /**
     * Whether the user's profile still says what [deletion] forgets, after its own sentences are gone. For the reply only, so
     * it is wider than the check for removing: in doubt it is [ForgetProfileRest.MAYBE], never [ForgetProfileRest.NONE] (#3009).
     */
    fun profileRest(deletion: ForgetDeletion): ForgetProfileRest {
        val profile = profileEdit(deletion)?.newText ?: profile
        if (profile.isBlank()) return ForgetProfileRest.NONE
        val facts = factsFor(deletion.memories)
        return when {
            states(profile, facts.map(::textOf)) -> ForgetProfileRest.STATED
            ForgetProfileMatcher.mayMention(profile, facts, name) -> ForgetProfileRest.MAYBE
            else -> ForgetProfileRest.NONE
        }
    }

    private fun states(profile: String, facts: List<ForgetText>): Boolean =
        (ForgetMemoryMatcher.clauses(profile) + ForgetProfileMatcher.sharedSubjectClauses(profile)).map(::textOf).any { clause ->
            facts.any { clause.statesAsProfile(it, name.stems) }
        }
}

/** What the profile has of a fact after a forget: it states it, it may mention it, or nothing. */
enum class ForgetProfileRest { STATED, MAYBE, NONE }

/** What a yes would take now that the last question did not mention. */
data class ForgetChanges(
    val newMemories: Int = 0, val newSummaries: Int = 0, val newMessages: Int = 0, val edited: Int = 0, val newDates: Int = 0,
    val newProfile: Int = 0,
) {
    companion object {
        val NONE = ForgetChanges()

        fun between(shown: ForgetDeletion, now: ForgetDeletion): ForgetChanges = ForgetChanges(
            newMemories = now.memories.count { it.id !in shown.texts },
            newSummaries = now.summaries.count { it.row.id !in shown.texts },
            newMessages = now.messages.count { it.id !in shown.texts },
            newDates = now.dates.count { it.id !in shown.texts },
            newProfile = now.profile.count { it.id !in shown.texts },
            edited = now.texts.count { (id, text) -> id in shown.texts && shown.texts[id] != text },
        )
    }
}

sealed interface ForgetAnswer {
    /** Ask [ask]: a choice is still open, or a yes would take something the last question did not show. */
    data class AskAgain(val ask: ForgetAsk, val changes: ForgetChanges) : ForgetAnswer

    /**
     * The last question showed all of [deletion]. [changedMemories] were in it too, but now say something else and stay;
     * [unlisted] match as well but were never listed.
     */
    data class Delete(val deletion: ForgetDeletion, val changedMemories: Int = 0, val unlisted: Int = 0) : ForgetAnswer
}

/** One forget question: the [plan] it was asked from, and the memories the user has [picked] so far (null: none). */
data class ForgetAsk(val plan: ForgetPlan, val picked: Set<String>? = null) {
    val mustChoose: Boolean get() = picked == null && !plan.oneFact

    /** What a yes takes; for a which-one question, what any of its answers could take. */
    val deletion: ForgetDeletion by lazy(LazyThreadSafetyMode.NONE) { plan.deletion(picked) }

    /** What a number points into: the memories as the question lists them, or the days for a birthday or anniversary. */
    val offered: List<ForgetMemoryCandidate>
        get() = if (plan.aboutDate) plan.days.filter { picked == null || it.id in picked } else deletion.memories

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
        // A which-one question only counts, so what says more, or is about someone else, is still to be quoted.
        val quoted = if (mustChoose) emptySet() else deletion.sayingMore
        val unquoted = (next.deletion.sayingMore - quoted).isNotEmpty()
        return if (unanswered || next.mustChoose || changes != ForgetChanges.NONE || unquoted) {
            ForgetAnswer.AskAgain(next, changes)
        } else {
            ForgetAnswer.Delete(
                deletion = next.deletion,
                changedMemories = shown.memories.count { it.id in now.changed },
                unlisted = if (offered.all { m -> pick == null || m.id in pick }) now.left else 0,
            )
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
        (ForgetDateRequest.read(query, stored.name.stems) as? ForgetDateRequest.Reading.Asked)?.let { return datePlan(query, it.request, stored, before) }
        val specific = ForgetMemoryMatcher.isSpecificEnough(query)
        val name = stored.name
        val asked = name.shorten(query)
        fun shortened(list: List<ForgetMemoryCandidate>) = list.map { it.copy(text = name.shorten(it.text)) }
        // A vague phrase with no core memory numbers the summaries it matches; otherwise summaries are never numbered.
        val matched = ForgetMemoryMatcher.coreMatches(asked, shortened(stored.core), name.stems, stored.replacement?.value)
            .ifEmpty { if (specific) emptyList() else ForgetMemoryMatcher.allMatches(asked, shortened(stored.summaries)) }
        val current = (stored.core + stored.summaries).associateBy { it.id }
        val kept = before?.memories.orEmpty().filter { current[it.id]?.text == it.text }
        val all = (kept + matched.map { current.getValue(it.id) }).distinctBy { it.id }
        val memories = all.take(ForgetMemoryMatcher.MAX_MATCHES)
        val listed = memories.map { it.id }.toSet()
        val empty = ForgetPlan(
            query = query,
            specific = specific,
            memories = memories,
            name = name,
            requestMessageId = stored.requestMessageId,
            unlisted = all.size - memories.size,
            left = if (memories.any { !it.isCore }) all.size - memories.size else {
                ForgetMemoryMatcher.coreMatches(asked, shortened(stored.core.filter { it.id !in listed }), name.stems).size
            },
            changed = before?.memories.orEmpty().map { it.id }.filterTo(HashSet()) { it in current && it !in listed },
            dates = stored.dates,
            profile = stored.profile,
            replacement = stored.replacement,
        )
        if (memories.isEmpty() && !specific) return empty.keeping(before, stored)

        val facts = memories.map { ForgetText(name.shorten(it.text)) }
        val found = ForgetMessageMatcher.matchingMessages(asked, stored.messages, name.stems, facts.map { it.text })
        val messageOwners = found.associate { m ->
            fun likeness(i: Int) = m.sentenceTokens.maxOfOrNull { ForgetText.similarity(it - name.stems, facts[i].content - name.stems) } ?: 0.0
            val stated = owners(memories) { i -> likeness(i).takeIf { ForgetMessageMatcher.statingFact(listOf(m), facts[i].text).isNotEmpty() } }
            // It states the request but too little of any memory, as a short message does next to a long one.
            m.id to stated.ifEmpty {
                // A reply that says it in other words, or only uses the name, still belongs to a memory it states (#3050).
                owners(memories) { i -> likeness(i).takeIf { i in m.statedMemories } }
                    .ifEmpty { if (empty.statesFact) owners(memories, ::likeness) else stated }
            }
        }
        // A request that states a fact takes every message it found; otherwise only those that state a memory.
        val messages = found.filter { memories.isEmpty() || messageOwners.getValue(it.id).isNotEmpty() }
        val plan = empty.copy(messages = messages, messageOwners = messageOwners)
        return plan.withSummaries(stored, facts).keeping(before, stored)
    }

    /**
     * A birthday or anniversary (#2958): everything that gives the asked person's day, and the saved date, in one question.
     * Two people with one name, or two dates for one person, are listed as [ForgetPlan.days] for the user to pick from.
     */
    private fun datePlan(query: String, request: ForgetDateRequest, stored: ForgetStore, before: ForgetPlan?): ForgetPlan {
        val userName = stored.name.stems
        val found = LinkedHashMap<String, List<ForgetDateRequest.Mention>>()
        fun read(id: String, text: String, voice: ForgetDateRequest.Voice) {
            request.mentionsIn(stored.name.shorten(text), voice, userName).takeIf { it.isNotEmpty() }?.let { found[id] = it }
        }
        for (date in stored.savedDates) request.mentionIn(date, userName)?.let { found[date.id] = listOf(it) }
        for (row in stored.core + stored.summaries) read(row.id, row.text, ForgetDateRequest.Voice.MEMORY)
        for (m in stored.messages) {
            read(m.id, m.content, if (m.role == "user") ForgetDateRequest.Voice.USER else ForgetDateRequest.Voice.JANDAL)
        }
        val days = request.narrowed(daysOf(found.values.flatten())).take(ForgetMemoryMatcher.MAX_MATCHES)
        val dayIds = days.map(::dayId)
        // A text with no date of its own belongs to every day of its owner, so it goes only when all of those go.
        val sentences = HashMap<String, String>()
        val reworded = stored.messages.filter { it.id !in found }.associate { m ->
            m.id to days.indices.filter { i ->
                request.sentenceAbout(days[i], m, userName, stored.name::shorten)?.also { sentences.putIfAbsent(m.id, it) } != null
            }.map { dayIds[it] }.toSet()
        }
        val daysOfItem = (found.mapValues { (_, mentions) ->
            mentions.flatMap { m -> days.indices.filter { isOneDay(days[it], m) }.map { dayIds[it] } }.toSet()
        } + reworded).filterValues { it.isNotEmpty() }
        val all = stored.core.filter { it.id in daysOfItem }
        val memories = all.take(ForgetMemoryMatcher.MAX_MATCHES)
        return ForgetPlan(
            query = query,
            memories = memories,
            messages = stored.messages.filter { it.id in daysOfItem }.map { m -> ForgetMessageMatcher.candidate(m, sentences[m.id] ?: found.getValue(m.id).first().sentence) },
            summaries = stored.summaries.filter { it.id in daysOfItem },
            name = stored.name,
            requestMessageId = stored.requestMessageId,
            unlisted = all.size - memories.size,
            left = all.size - memories.size,
            changed = stored.core.filter { m -> before?.memories.orEmpty().any { it.id == m.id } && m.id !in daysOfItem }.mapTo(HashSet()) { it.id },
            dates = stored.savedDates.filter { it.id in daysOfItem },
            aboutDate = true,
            days = days.map { ForgetMemoryCandidate(id = dayId(it), text = it.label, isCore = false) },
            daysOfItem = daysOfItem,
            mustPickDay = request.isAmbiguous(days),
            profile = stored.profile,
        )
    }

    private fun dayId(day: ForgetDateRequest.Mention) = "day-${day.isBirthday}-${day.owner.links.joinToString(">") { it.joinToString(" ") }}-${day.date ?: 0}"

    private fun isOneDay(a: ForgetDateRequest.Mention, b: ForgetDateRequest.Mention) = a.isBirthday == b.isBirthday &&
        (a.owner.isSame(b.owner) || a.owner.canMean(b.owner) || b.owner.canMean(a.owner)) && a.isSameDate(b.date)

    /** The different days in [mentions]. A full date comes before a month, and a month before no date, so the vaguer ones join. */
    private fun daysOf(mentions: List<ForgetDateRequest.Mention>): List<ForgetDateRequest.Mention> {
        val days = mutableListOf<ForgetDateRequest.Mention>()
        // Longer names first, so "Dave" joins "Dave Smith" when the date is the same.
        for (m in mentions.sortedWith(compareBy({ it.date == null }, { (it.date ?: 0) % 100 == 0 }, { -it.owner.links.sumOf { l -> l.size } }))) {
            if (days.none { isOneDay(it, m) }) days += m
        }
        return days
    }

    private fun ForgetPlan.withSummaries(stored: ForgetStore, facts: List<ForgetText>): ForgetPlan {
        if (memories.any { !it.isCore }) return this
        val userName = name.stems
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
        // Copies of one fact also share their messages, so a trace of any of them counts for all.
        val shared = if (oneFact) facts.map { it to traces(it, taken) } else emptyList()
        val request = if (statesFact || memories.isEmpty()) ForgetText(name.shorten(query)).let { it to traces(it, taken) } else null

        val owners = HashMap<String, Set<String>>()
        val rows = stored.summaries.filter { row ->
            val text = ForgetText(name.shorten(row.text))
            fun likeness(i: Int) = ForgetText.similarity(text.content - userName, facts[i].content - userName)
            val stated = owners(memories) { i ->
                likeness(i).takeIf { ForgetSummaryMatcher.states(facts[i], text, byMemory[i][row.conversationId], userName) }
            }
            val goes = stated.isNotEmpty() ||
                (shared + listOfNotNull(request)).any { (fact, traces) -> ForgetSummaryMatcher.states(fact, text, traces[row.conversationId], userName) }
            if (goes) owners[row.id] = stated.ifEmpty { owners(memories, ::likeness) }
            goes
        }
        return copy(summaries = rows, summaryOwners = owners)
    }

    private class ChatWords(val id: String, val isUser: Boolean, val words: Set<String>)

    /**
     * The memories an item belongs to: of those it fits ([score] is not null), the best match, or all that tie. So a
     * picked memory takes an item only when no memory that was not picked matches it better.
     */
    private fun owners(memories: List<ForgetMemoryCandidate>, score: (Int) -> Double?): Set<String> {
        val scores = memories.indices.map(score)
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
