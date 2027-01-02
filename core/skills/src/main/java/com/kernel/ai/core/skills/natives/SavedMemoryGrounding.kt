package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.MemoryStatus
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.skills.ContactLookupRecovery
import com.kernel.ai.core.skills.ForgetWording
import com.kernel.ai.core.skills.OutsideContent
import com.kernel.ai.core.skills.natives.SavedMemoryText.Relation
import com.kernel.ai.core.skills.slot.SlotAnswers
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** Why a memory text written by the model may or may not be saved (#2452). Safe to log: it holds no memory text. */
enum class SavedMemoryVerdict { SUPPORTED, NOT_SAID, CODE_NOT_SAID, CONTRADICTS_USER, PERSON_FROM_OLDER_MEMORY, NOT_THIS_TURN }

/** Collects what [SavedMemoryGrounding] compares: the user's messages in this chat, and older texts the model can have read. */
@Singleton
class SavedMemoryCheck @Inject constructor(
    private val messageDao: MessageDao,
    private val memoryRepository: MemoryRepository,
    private val userProfileRepository: UserProfileRepository,
) {
    private val storedTurns = StoredRequestTurns()

    /** The verdict for [content]. Without a [conversationId] there is nothing to compare with, so it is not supported. */
    suspend fun verdict(content: String, conversationId: String?, userName: String?): SavedMemoryVerdict {
        if (conversationId == null) return SavedMemoryVerdict.NOT_SAID
        val messages = messageDao.getModelFacingByConversation(conversationId)
        // "Forget the milk" is never a memory, also not as "User asked to forget the milk" (#3179). Only what stands beside it can be one.
        val beside = messages.lastOrNull { it.role == "user" }?.let { ForgetWording.besideForget(it.content) }
        if (beside != null && beside.isBlank()) return SavedMemoryVerdict.NOT_SAID
        val confirmed = confirmedReply(messages, beside)
        // "Yes, remember that" states nothing, so it supports no memory: "User agreed to remember that" (#3146).
        // "Forget the plan and remember that" is about the messages before it.
        val said = if (beside != null && confirmed == null && !SaveRequest.isOnlyAsk(beside)) listOf(beside) else
            messages.filter { it.role == "user" && !SaveRequest.isOnlyAsk(it.content) }.map { it.content }.let { if (beside != null) it.dropLast(1) else it } + listOfNotNull(confirmed?.text)
        val grounding = SavedMemoryGrounding(content, said, userName, confirmed?.picked.orEmpty())
        val older = buildList {
            memoryRepository.getAllCoreMemories().filter { it.category == "user" }.mapTo(this) { it.content }
            // The model is no longer shown an archived one (#1828).
            memoryRepository.observeEpisodicMemories().first().filter { it.status == MemoryStatus.ACTIVE }.mapTo(this) { it.content }
            add(userProfileRepository.get())
            // search_memory also reads other chats to the model. Only messages with an unexplained name matter here.
            grounding.unexplainedNames.forEach { addAll(messageDao.modelFacingTextsWith(it, conversationId, MAX_MESSAGES)) }
        }
        val verdict = grounding.verdict(older)
        return if (verdict == SavedMemoryVerdict.SUPPORTED && !thisTurn(messages, beside, said, confirmed != null, userName).carries(content, older)) SavedMemoryVerdict.NOT_THIS_TURN else verdict
    }

    /** The user's last message, or its part [beside] a request to forget, with what came before it (#3422). */
    private fun thisTurn(messages: List<MessageEntity>, beside: String?, said: List<String>, isConfirmed: Boolean, userName: String?): SavedMemoryTurn {
        val last = messages.indexOfLast { it.role == "user" }
        val earlier = (0 until maxOf(last, 0)).filter { messages[it].role == "user" }.map { EarlierMessage(messages[it].content, storedTurns.ranAction(messages, it)) }
        return SavedMemoryTurn(beside ?: messages.getOrNull(last)?.content.orEmpty(), messages.getOrNull(last - 1)?.takeIf { it.role == "assistant" }?.content, earlier, said, isConfirmed, userName)
    }

    /** The messages of the chat, for [UnaskedSecrets]. Empty without a chat, so that no secret counts as asked for. */
    suspend fun chat(conversationId: String?): List<UnaskedSecrets.Said> =
        conversationId?.let { messageDao.getModelFacingByConversation(it) }.orEmpty().map { UnaskedSecrets.Said(it.role == "user", it.content) }

    /**
     * What the user's last message confirms of Jandal's reply before it ("yes, remember that"). Nothing when an earlier reply
     * in this chat used a tool that can bring in other people's text: a web page or an email must not get into memory this way.
     */
    private fun confirmedReply(messages: List<MessageEntity>, beside: String?): SaveRequest.Confirmed? {
        val last = messages.indexOfLast { it.role == "user" }
        val replies = messages.take(maxOf(last, 0)).filter { it.role == "assistant" }
        val reply = replies.lastOrNull() ?: return null
        val confirmed = SaveRequest.confirmed(beside ?: messages[last].content, reply.content) ?: return null
        return confirmed.takeIf { replies.none { OutsideContent.isMarked(it.toolCallJson) } }
    }

    /**
     * The user's own message before "save that", when it is a statement (#3103). Only the message directly before counts: after a
     * question or a command, "that" is something else. Outside content in the chat rules it out, as for [confirmedReply].
     */
    suspend fun statementBeforeSaveThat(conversationId: String?): String? {
        if (conversationId == null) return null
        // All rows, so that a forgotten message or a forget request is seen and not skipped over.
        val messages = messageDao.getByConversation(conversationId)
        val last = messages.indexOfLast { it.role == "user" }
        if (last < 1) return null
        // "Yes please" to the app's own line about a code (#3162).
        val keepsCode = messages[last - 1].role == "assistant" && UnaskedSecrets.wantsKept(messages[last].content, messages[last - 1].content) == true
        if (!keepsCode && !SaveRequest.isSaveThat(messages[last].content)) return null
        val earlier = messages.take(last)
        if (earlier.any { it.role == "assistant" && OutsideContent.isMarked(it.toolCallJson) }) return null
        val at = earlier.indexOfLast { it.role == "user" }
        if (at < 0 || earlier[at].forgetState != null || answersQuestion(earlier, at)) return null
        return SaveThat.statement(earlier[at].content) ?: if (keepsCode) UnaskedSecrets.onlyCode(earlier[at].content) else null
    }

    /** The fact in the user's last [message], which asks to keep it, or why there is none (#3135). */
    internal suspend fun askedFact(message: String, conversationId: String): AskedFact.Reading = AskedFact.read(message).let { reading ->
        if (reading != AskedFact.Reading.Before) reading else statementBeforeSaveThat(conversationId)?.let(AskedFact::own) ?: AskedFact.Reading.Unclear()
    }

    /** The user said nothing before "save that", or only a question or a command: there is nothing of theirs to save (#3143). */
    suspend fun nothingBeforeSaveThat(conversationId: String): Boolean {
        val said = messageDao.getByConversation(conversationId).filter { it.role == "user" }.dropLast(1)
        return said.isEmpty() || SaveThat.holdsNoFact(said.last().content)
    }

    /**
     * The message at [at] only fills in what Jandal asked: "I'm running late" after "What should the text say?". The chat notes
     * these ([SlotAnswers]) while the app runs. The model asks such questions too, so a reply that is only one short question
     * counts as well. The question after a greeting ("Hi! How can I help?") asks for nothing.
     */
    private fun answersQuestion(messages: List<MessageEntity>, at: Int): Boolean {
        if (messages[at].id in SlotAnswers) return true
        val reply = messages.getOrNull(at - 1)?.takeIf { it.role == "assistant" } ?: return false
        val before = messages.take(at - 1).lastOrNull { it.role == "user" } ?: return false
        return SaveThat.isShortQuestion(reply.content) && !SaveThat.isGreeting(before.content)
    }

    private companion object {
        const val MAX_MESSAGES = 20
    }
}

/**
 * Is a memory text that the MODEL wrote supported by what the user said in this chat (#2452)?
 *
 * 1. Each sentence shares enough words with the user's messages. This is the idea of the distillation check, but that code
 *    does not fit: it needs two shared words, so "Nick is vegetarian" would fail, and it ignores names and numbers.
 * 2. A code (PIN, phone number) was said by the user.
 * 3. It does not say the opposite of the user's words ([SavedMemoryContradiction]).
 * 4. A person or pet the user did not mention, and that an older text names, was brought in by the model. "She" in a chat
 *    about a cat must not become a sister from an older memory. A name is fine when the user said the name, or said the
 *    relationship that an older text gives for it ("my sister" for "Nick's sister is called Ana").
 *
 * The person check needs proof from an older text, so an unknown capitalised word alone never refuses a save.
 */
internal class SavedMemoryGrounding(
    private val content: String,
    private val said: List<String>,
    userName: String?,
    /** Words the memory must hold, because the user picked them in a short answer. */
    private val picked: Set<String> = emptySet(),
) {

    private val text = SavedMemoryText
    private val sentences = text.sentences(content)
    private val ownName = text.words(userName.orEmpty()).map { it.norm }.toSet()
    private val saidWords = said.flatMap { text.words(it) }
    private val saidNorms = saidWords.map { it.norm }.toSet()
    private val saidStems = saidNorms.map(text::stem).toSet()
    private val saidNumbers = text.numbers(saidWords).toSet()
    private val saidRelations = saidNorms.mapNotNull(text::relation).toSet()

    private val contradiction = SavedMemoryContradiction(said.flatMap { text.sentences(it) }, ownName)

    /** The capitalised names in the memory text that the user did not say. */
    private val names: List<List<SavedWord>> = sentences.flatMap(::unexplainedNames)

    val unexplainedNames: Set<String> = names.flatMap { name -> name.map { it.raw.removeSuffix("'s") } }.toSet()

    fun verdict(older: List<String>): SavedMemoryVerdict {
        val olderSentences = older.flatMap { text.sentences(it) }
        return when {
            sentences.isEmpty() || !sentences.all(::isSaid) -> SavedMemoryVerdict.NOT_SAID
            !codesAreSaid() -> SavedMemoryVerdict.CODE_NOT_SAID
            !holdsPicked() || sentences.any(contradiction::isIn) -> SavedMemoryVerdict.CONTRADICTS_USER
            names.any { isFromOlder(it, olderSentences) } || sentences.any { hasOlderRelation(it, olderSentences) } ->
                SavedMemoryVerdict.PERSON_FROM_OLDER_MEMORY
            else -> SavedMemoryVerdict.SUPPORTED
        }
    }

    private fun holdsPicked(): Boolean {
        val words = sentences.flatten()
        val numbers = text.numbers(words)
        return picked.all { pick -> pick in numbers || words.any { text.sameStem(text.stem(it.norm), text.stem(pick)) } }
    }

    // 1. Shared words

    private fun strong(sentence: List<SavedWord>) =
        sentence.filter { it.norm !in SavedMemoryText.SMALL && it.norm !in ownName && it.norm !in SavedMemoryText.REWORDING }

    /** Dates and numbers are often worked out ("tomorrow" becomes a date), so they help but are not required. */
    private fun needed(strong: List<SavedWord>) = strong.filter { it.norm !in SavedMemoryText.DATES && text.leadingNumber(it.norm) == null }.map { it.norm }.distinct()

    /** The words of the fact that were not said. A name is left out: it has its own check. */
    val unsaidWords: List<String> get() = (needed(sentences.flatMap(::strong)) - unexplainedNames.map { it.lowercase() }.toSet()).filterNot(::isSaidWord)

    /** Every word of the memory was said, other than the small ones, the user's name and a date or a number that may be worked out. */
    val saysNothingMore: Boolean get() = sentences.flatten().all { word ->
        word.norm in SavedMemoryText.SMALL || word.norm in ownName || word.norm in SavedMemoryText.DATES || text.leadingNumber(word.norm) != null || isSaidWord(word.norm)
    }

    /** The memory lists one of [words] with something else: "shellfish and eggs", "eggs, shellfish". */
    fun joins(words: Set<String>): Boolean = sentences.any { sentence ->
        fun isJoint(at: Int) = sentence.getOrNull(at)?.let { it.norm == "and" || it.norm == "or" } == true
        sentence.indices.any { at -> sentence[at].norm in words && (isJoint(at - 1) || isJoint(at + 1) || (at > 0 && sentence[at].afterBreak) || sentence.getOrNull(at + 1)?.afterBreak == true) }
    }

    private fun isSaid(sentence: List<SavedWord>): Boolean {
        val facts = sentence.filter { it.norm !in SavedMemoryText.SMALL && it.norm !in ownName }
        val strong = strong(sentence)
        val needed = needed(strong)
        val shared = strong.map { it.norm }.distinct().count(::isSaidWord)
        return when {
            strong.isEmpty() -> facts.isEmpty() || facts.any { isSaidWord(it.norm) }
            needed.size < MANY_WORDS -> shared >= 1
            else -> shared >= maxOf(2, (needed.size * 3 + 9) / 10)
        }
    }

    private fun isSaidWord(word: String): Boolean {
        text.leadingNumber(word)?.let { return it.trimStart('0') in saidNumbers.map { n -> n.trimStart('0') } }
        val relation = text.relation(word)
        if (relation != null && saidRelations.any { text.fits(it, relation) }) return true
        val stem = text.stem(word)
        return saidStems.any { text.sameStem(it, stem) }
    }

    // 2. Codes

    private fun codesAreSaid(): Boolean {
        val codes = text.codes(content)
        if (codes.isEmpty() || (!text.namesCode(content) && text.saysLargeNumber(saidWords))) return true
        val digits = said.map { text.numbers(text.words(it)).joinToString("") }
        // The start of a phone number may be rewritten (021, +64 21), so a long one is compared by its last digits.
        return codes.all { code -> digits.any { it.contains(if (code.length >= PHONE_DIGITS) code.takeLast(PHONE_TAIL) else code) } }
    }

    // 4. People

    private fun unexplainedNames(sentence: List<SavedWord>): List<List<SavedWord>> {
        fun canBeName(word: SavedWord) = word.capital && word.norm !in SavedMemoryText.SMALL && word.norm !in SavedMemoryText.DATES &&
            word.norm !in ownName && text.relation(word.norm) == null
        val found = mutableListOf<List<SavedWord>>()
        var i = 0
        while (i < sentence.size) {
            if (!canBeName(sentence[i])) {
                i++
                continue
            }
            var end = i + 1
            while (end < sentence.size && canBeName(sentence[end]) && !sentence[end].afterBreak && !sentence[end - 1].possessive) end++
            val run = sentence.subList(i, end)
            if (!isSaidName(run)) found += run
            i = end
        }
        return found
    }

    private fun isSaidName(run: List<SavedWord>): Boolean =
        run.any { isSaidName(it.norm) } || (run.size > 1 && run.joinToString("") { it.norm.take(1) } in saidNorms)

    private fun isSaidName(name: String): Boolean = saidWords.any { word ->
        val heard = word.norm
        when {
            heard == name || heard == name + "s" -> true
            heard in SavedMemoryText.SMALL -> false
            // "Sam" for "Samantha".
            name.startsWith(heard) && heard.length >= (if (word.capital) 3 else 4) -> true
            // Another spelling of the same sound, as speech recognition writes it: "Kristen" and "Kristin".
            else -> heard.length >= 5 && name.length >= 5 && ContactLookupRecovery.phoneticKey(heard) == ContactLookupRecovery.phoneticKey(name)
        }
    }

    private fun isFromOlder(name: List<SavedWord>, older: List<List<SavedWord>>): Boolean {
        var isNamed = false
        for (sentence in older) for (word in name) for (at in sentence.indices) {
            if (sentence[at].norm != word.norm) continue
            val link = linkAt(sentence, at)
            if (link != null) {
                if (link in saidNorms || text.relation(link)?.let { r -> saidRelations.any { text.fits(it, r) } } == true) return false
                isNamed = true
            } else if (sentence.getOrNull(at - 1)?.norm in SavedMemoryText.NAMING || isNameAt(sentence, at)) {
                isNamed = true
            }
        }
        return isNamed
    }

    /** What an older sentence says the name at [at] is: "sister" for "Nick's sister is called Ana" and "Ana is Nick's sister". */
    private fun linkAt(sentence: List<SavedWord>, at: Int): String? {
        var before = at - 1
        while (before >= 0 && isBeforeName(sentence[before])) before--
        sentence.getOrNull(before)?.let { word ->
            val isNaming = (before + 1 until at).any { sentence[it].norm in SavedMemoryText.NAMING }
            if (text.relation(word.norm) != null || (isNaming && word.norm !in ownName && word.norm !in SavedMemoryText.SMALL)) return word.norm
        }
        // "Ana is Nick's older sister", "Ana, Nick's sister". Not "Ana is allergic to cats" or "Ana is a cat person".
        if (sentence[at].possessive) return null
        val next = sentence.getOrNull(at + 1) ?: return null
        val start = if (next.norm == "is" || next.norm == "was") at + 2 else if (next.afterBreak) at + 1 else return null
        val first = sentence.getOrNull(start) ?: return null
        if (!first.possessive && first.norm !in SavedMemoryText.DETERMINERS) return null
        val noun = (start + 1..start + 3).firstOrNull { i -> sentence.getOrNull(i)?.let { text.relation(it.norm) } != null } ?: return null
        val after = sentence.getOrNull(noun + 1)
        return sentence[noun].norm.takeIf { after == null || after.afterBreak || after.norm in SavedMemoryText.AFTER_NOUN }
    }

    private fun isBeforeName(word: SavedWord): Boolean = text.relation(word.norm) == null && word.norm !in ownName &&
        (word.norm in SavedMemoryText.BEFORE_NAME || (word.capital && !word.possessive))

    /** A capitalised word used as a name: inside a sentence (but not a place, "in Hamilton"), or before a verb. */
    private fun isNameAt(sentence: List<SavedWord>, at: Int): Boolean {
        val word = sentence[at]
        if (!word.capital) return false
        if (at > 0) return sentence[at - 1].norm !in SavedMemoryText.PLACE_WORDS
        return word.possessive || sentence.getOrNull(1)?.let { text.looksLikeVerb(it.norm) } == true
    }

    /** The text says "Nick's sister", an older text knows a sister, and the user mentioned neither her nor her name. */
    private fun hasOlderRelation(sentence: List<SavedWord>, older: List<List<SavedWord>>): Boolean = sentence.indices.any { at ->
        val relation = text.relation(sentence[at].norm) ?: return@any false
        val isOwned = (maxOf(0, at - 2) until at).any { sentence[it].possessive || sentence[it].norm in SavedMemoryText.OWNERS }
        if (!isOwned || saidRelations.any { text.fits(it, relation) }) return@any false
        val known = older.filter { s -> s.any { w -> text.relation(w.norm)?.let { text.fits(it, relation) } == true } }
        known.isNotEmpty() && known.none { s -> s.indices.any { i -> isSaidRelative(s, i, relation) } }
    }

    private fun isSaidRelative(sentence: List<SavedWord>, at: Int, relation: Relation): Boolean {
        val linked = linkAt(sentence, at)?.let(text::relation) ?: return false
        return text.fits(linked, relation) && sentence[at].norm !in ownName && text.relation(sentence[at].norm) == null && isSaidName(sentence[at].norm)
    }

    private companion object {
        const val MANY_WORDS = 4
        const val PHONE_DIGITS = 9
        const val PHONE_TAIL = 7
    }
}
