package com.kernel.ai.core.memory.rag

import android.util.Log
import com.kernel.ai.core.inference.ContextWindowManager
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.memory.dao.ChatSummaryDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.dao.MessageMarker
import com.kernel.ai.core.memory.entity.ChatSummaryEntity
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.ForgetState
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.MemorySearchResult
import com.kernel.ai.core.memory.repository.MemoryStatus
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.VectorStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the RAG (Retrieval-Augmented Generation) memory pipeline.
 *
 * Responsibilities:
 * - Index each message into the sqlite-vec vector store after it is saved.
 * - Retrieve the most semantically relevant past messages for a given query.
 * - Format retrieved context into a prefix that can be prepended to the user prompt,
 *   merging core memories, distilled episodic conversation summaries, and per-message
 *   episodic memories.
 *
 * The embedding table is created lazily on first use, once the [EmbeddingEngine] has
 * loaded its model and the embedding dimensions are known.
 */
@Singleton
class RagRepository @Inject constructor(
    private val embeddingEngine: EmbeddingEngine,
    private val vectorStore: VectorStore,
    private val messageDao: MessageDao,
    private val embeddingDao: MessageEmbeddingDao,
    private val memoryRepository: MemoryRepository,
    private val episodicMemoryDao: EpisodicMemoryDao,
    private val indexMigration: EmbeddingIndexMigration,
    private val jandalPersona: JandalPersona,
    private val chatSummaryDao: ChatSummaryDao,
) {
    companion object {
        private const val TAG = "RagRepository"
        private const val TABLE = "message_embeddings"
        // Section headings for the long-term block. Culture entries are general NZ knowledge, not facts about
        // the user; they must not sit under the user-facts heading (#3052).
        private const val CORE_HEADER = "[Core Memories — permanent facts about the user]\n"
        private const val CORE_FOOTER = "[End of core memories]"
        private const val CULTURAL_HEADER = "[NZ Cultural Context — general New Zealand knowledge, not facts about the user]\n"
        private const val CULTURAL_FOOTER = "[End of NZ cultural context]"
        private const val DEFAULT_TOP_K = 3
        private const val LONG_TERM_MEMORY_TOP_K = 6
        private const val FULL_KIWI_MEMORY_TOP_K = 6
        private const val HALF_KIWI_MEMORY_TOP_K = 2

        /** Max NZ-corpus entries surfaced by [getCulturalContext]. Kept small so cultural
         *  follow-ups add at most a line or two to the prompt (#kumara recall). */
        private const val CULTURAL_CONTEXT_TOP_K = 2
        /** Per-entry definition cap (chars) for [getCulturalContext]. */
        private const val CULTURAL_CONTEXT_DEFINITION_CHARS = 300
        private const val FULL_MAX_LONG_TERM_MEMORY_LINES = 6
        private const val HALF_MAX_LONG_TERM_MEMORY_LINES = 5
        private const val BORING_MAX_LONG_TERM_MEMORY_LINES = 4
        /** Minimum message content length to surface in search results.
         *  Prevents short conversational acknowledgements ("Choice bro", "The above")
         *  from polluting search_memory responses. */
        private const val MIN_MESSAGE_CONTENT_LENGTH = 20

        /** Message-history cosine-distance cutoff selected on separate calibration/held-out queries. */
        private const val MESSAGE_MAX_DISTANCE = 0.65f

        /** Sibling expansion caps for searchCoreAndEpisodic. */
        private const val SIBLING_MAX_PER_CONVERSATION = 3
        private const val SIBLING_MAX_CONVERSATIONS = 2

        /** #2875: this chat's message history always gets this percent of the RAG budget. Core and distilled lines
         *  share the rest, so they cannot take all of it. */
        private const val MESSAGE_HISTORY_BUDGET_PERCENT = 40

        /** #2875: section header and footer of this chat's history; its lines keep at most [HISTORY_LINE_CHARS] of content. */
        private const val HISTORY_HEADER = "[Message History — earlier in this conversation]\n"
        private const val HISTORY_FOOTER = "[End of message history]"
        private const val HISTORY_LINE_CHARS = 300
        /** #2881: the label and the longest text of the line for this chat's stored summary, in the same section. */
        private const val SUMMARY_LABEL = "Summary of earlier messages"
        private const val SUMMARY_LINE_CHARS = 400
        /** #2875: a history line is shortened to fit the budget only while at least this much content remains. */
        private const val MIN_SHORTENED_CONTENT_CHARS = 40

        /** #2875: most candidate rowIds bound into one filtered search. SQLite allows 32766 bound variables; this cap
         *  keeps well under it. A chat past the cap keeps its newest rows. */
        private const val MAX_CHAT_CANDIDATES = 10_000
    }

    private var tableCreated = false
    private var verboseLoggingEnabled = false

    fun setVerboseLogging(enabled: Boolean) {
        verboseLoggingEnabled = enabled
    }

    private fun logVerbose(msg: String) {
        if (verboseLoggingEnabled) {
            Log.v(TAG, msg)
        }
    }

    /**
     * Embed [content] and store it in the vector index for later retrieval.
     * No-op if [content] is blank, the embedding engine is not ready, or the
     * message is already indexed.
     */
    suspend fun indexMessage(
        messageId: String,
        conversationId: String,
        content: String,
    ) = withContext(Dispatchers.IO) {
        if (!ensureIndexCurrent()) return@withContext
        if (content.isBlank()) return@withContext
        if (embeddingDao.getRowIdForMessage(messageId) != null) return@withContext

        val vector = embeddingEngine.embedDocument(content)
        if (vector.isEmpty()) {
            Log.w(TAG, "Embedding engine not ready for message $messageId — skipping index")
            return@withContext
        }

        ensureTable(vector.size)

        val entity = MessageEmbeddingEntity(messageId = messageId, conversationId = conversationId)
        // The row is written only while the message is model-facing (#2939). A forget that lands during the embedding
        // leaves no row, and the check below drops a vector written before it.
        val rowId = embeddingDao.insertIfModelFacing(entity) ?: return@withContext
        vectorStore.upsert(TABLE, rowId, vector)
        if (embeddingDao.indexBlockById(messageId)?.isNotEmpty() != false) {
            runCatching { vectorStore.delete(TABLE, rowId) }
            return@withContext
        }
        Log.d(TAG, "Indexed message $messageId → rowId=$rowId")
    }

    /**
     * Find the [topK] most semantically relevant past messages and core memories for [query].
     * Returns a formatted context block ready to prepend to a prompt, or an
     * empty string when no relevant context is available.
     *
     * @param conversationId Only message history from this conversation is
     *   considered for the [Message History] section. The search itself is filtered to this
     *   conversation's rows (#2875), so other chats cannot take its slots, however many there are.
     *   Episodic memories (distilled conversation summaries) are cross-conversation by design.
     * @param excludeMessageIds Messages to leave out of the [Message History] section: the live window
     *   (still in the model's context) and the current turn's user message. Turns the last reset dropped
     *   are what remain eligible.
     * @param injectedSummary The chat summary that is already in the prompt, or null (#2881). The messages it covers are left
     *   out, and so is a stored summary that covers nothing more.
     * @param maxTokens Maximum token budget for the returned context block (estimated at chars/3).
     *   Results are truncated to fit within the budget. Scaled to the active context window via
     *   [ContextWindowManager.episodicBudget] — callers should pass that value explicitly.
     */
    suspend fun getRelevantContext(
        query: String,
        conversationId: String,
        topK: Int = DEFAULT_TOP_K,
        excludeMessageIds: Set<String> = emptySet(),
        maxTokens: Int = ContextWindowManager.episodicBudget(4096),
        injectedSummary: ChatSummaryEntity? = null,
    ): String = withContext(Dispatchers.IO) {
        if (!ensureIndexCurrent()) {
            Log.d(TAG, RagTrace(status = "index_not_ready").line())
            return@withContext ""
        }
        val queryVector = embeddingEngine.embedQuery(query)
        if (queryVector.isEmpty()) {
            Log.d(TAG, RagTrace(status = "no_query_vector").line())
            return@withContext ""
        }

        val charsPerToken = 3
        // Reserve tokens for the framing header that wraps the entire RAG block.
        val framingHeader = "The following context has been retrieved from memory. " +
            "Use it to inform your response where relevant — do not repeat it verbatim.\n\n"
        val framingTokenCost = (framingHeader.length + charsPerToken - 1) / charsPerToken
        var tokenBudgetRemaining = maxTokens - framingTokenCost
        val personaMode = jandalPersona.currentPersonaMode
        val kiwiTopK = when (personaMode) {
            PersonaMode.FULL -> FULL_KIWI_MEMORY_TOP_K
            PersonaMode.HALF -> HALF_KIWI_MEMORY_TOP_K
            PersonaMode.BORING -> 0
        }
        val maxLongTermMemoryLines = when (personaMode) {
            PersonaMode.FULL -> FULL_MAX_LONG_TERM_MEMORY_LINES
            PersonaMode.HALF -> HALF_MAX_LONG_TERM_MEMORY_LINES
            PersonaMode.BORING -> BORING_MAX_LONG_TERM_MEMORY_LINES
        }

        // --- This chat's message history (#2875): searched inside the vector scan, live window excluded ---
        var rawMessageHits = 0
        var withinDistance = 0
        var afterChatFilter = 0
        val chatMessages = mutableListOf<MessageEntity>()
        val alreadyInPrompt = excludeMessageIds + coveredBy(injectedSummary, conversationId)
        if (tableCreated) {
            runCatching {
                val candidateRowIds = chatCandidateRowIds(conversationId, alreadyInPrompt)
                if (candidateRowIds.isNotEmpty()) {
                    val hits = vectorStore.searchInRowIds(TABLE, queryVector, topK, searchableRowIds(candidateRowIds))
                    rawMessageHits = hits.size
                    Log.d(TAG, "Message vec search: ${candidateRowIds.size} candidates, ${hits.size} hits, distances=${hits.map { "%.4f".format(it.distance) }}")
                    val nearRowIds = hits.filter { it.distance <= MESSAGE_MAX_DISTANCE }.map { it.rowId }
                    withinDistance = nearRowIds.size
                    val entities = if (nearRowIds.isEmpty()) {
                        emptyList()
                    } else {
                        embeddingDao.getByRowIdsForConversation(nearRowIds, conversationId)
                            .filter { it.messageId !in alreadyInPrompt }
                            .sortedBy { nearRowIds.indexOf(it.rowId) }
                    }
                    afterChatFilter = entities.size
                    val messagesById = messageDao.getModelFacingByIds(entities.map { it.messageId }).associateBy { it.id }
                    chatMessages += entities.mapNotNull { messagesById[it.messageId] }
                }
            }.onFailure { Log.w(TAG, "Episodic retrieval failed: ${it.message}") }
        }
        // The messages first: they are exact, so the summary takes only the room they leave (#2881).
        val historyHits = chatMessages.map { HistoryHit(if (it.role == "user") "User" else "Assistant", it.content, HISTORY_LINE_CHARS, it.timestamp, it.id) } +
            listOfNotNull(relevantSummary(conversationId, queryVector, alreadyInPrompt))

        // Set aside this chat's share before core and distilled lines are costed (#2875). The share is capped at what the
        // hits really cost, so an unused share goes to core and distilled instead of being held back.
        val historyOverhead = historyTokens(HISTORY_HEADER.length + HISTORY_FOOTER.length)
        val historyRealCost = historyHits.sumOf { lineTokens(it.line()) } + historyOverhead
        val messageShare = if (historyHits.isEmpty()) {
            0
        } else {
            minOf(tokenBudgetRemaining * MESSAGE_HISTORY_BUDGET_PERCENT / 100, historyRealCost)
        }
        tokenBudgetRemaining -= messageShare

        // --- Core + Distilled Episodic Memories ---
        val coreMemoryLines = mutableListOf<String>()
        val culturalMemoryLines = mutableListOf<String>()
        val distilledMemoryLines = mutableListOf<String>()
        // Core-tier lines split by source: "kiwi" is the NZ cultural corpus, the rest is user core memory.
        var coreLines = 0
        var culturalLines = 0
        var distilledOtherChats = 0
        runCatching {
            val allMemoryResults = memoryRepository.searchMemories(
                queryVector,
                coreTopK = LONG_TERM_MEMORY_TOP_K,
                episodicTopK = 3,
                kiwiTopK = kiwiTopK,
            )
            val coreResults = allMemoryResults
                .filter { result ->
                    result.source == "core" || (personaMode != PersonaMode.BORING && result.source == "kiwi")
                }
                // Primary: semantic relevance. Secondary: recency (recently-accessed facts win ties).
                .sortedWith(compareByDescending<MemorySearchResult> { it.score }.thenByDescending { it.lastAccessedAt })
            val distilledResults = allMemoryResults
                .filter { it.source == "episodic" }
                .sortedByDescending { it.score }

            // Verbose: log full candidate lists before budget filtering
            if (coreResults.isNotEmpty()) {
                val coreLog = coreResults.mapIndexed { i, r ->
                    val snippet = if (r.term.isNotEmpty()) "[${r.term}] ${r.definition}" else r.content
                    "rank=$i term=${r.term} src=${r.source} score=${r.score} dist=${String.format("%.3f", 1f - r.score)} access=${r.lastAccessedAt} chars=${snippet.length}"
                }.joinToString(" | ")
                logVerbose("Long-term candidates (${coreResults.size}): $coreLog")
            }
            if (distilledResults.isNotEmpty()) {
                val distilledLog = distilledResults.mapIndexed { i, r ->
                    val convId = r.conversationId ?: "none"
                    "rank=$i conv=$convId src=${r.source} score=${r.score} dist=${String.format("%.3f", 1f - r.score)} chars=${r.content.length}"
                }.joinToString(" | ")
                logVerbose("Distilled candidates (${distilledResults.size}): $distilledLog")
            }

            // Each section's header is charged to the budget only when that section has its first line,
            // so an empty section costs nothing (same accounting as before the split).
            val coreOverhead = (CORE_HEADER.length + CORE_FOOTER.length + charsPerToken - 1) / charsPerToken
            val culturalOverhead = (CULTURAL_HEADER.length + CULTURAL_FOOTER.length + charsPerToken - 1) / charsPerToken
            var coreBudget = tokenBudgetRemaining
            // Selection stays by score. Budgeting and output then put user facts before culture entries, so a
            // culture entry with a higher score cannot push a user fact out of the budget (#3052 review).
            val selectedCore = coreResults.take(maxLongTermMemoryLines)
            val budgetOrder = selectedCore.filter { it.source != "kiwi" } + selectedCore.filter { it.source == "kiwi" }
            for (result in budgetOrder) {
                val isCultural = result.source == "kiwi"
                val line = if (result.term.isNotEmpty() && result.definition.isNotEmpty()) {
                    Log.d(TAG, "NZ truth injected: [${result.term}] vibe=${result.source} dist=~${String.format("%.3f", 1f - result.score)}")
                    "[NZ Context: ${result.term}] ${result.definition}".take(400)
                } else {
                    result.content.take(300)
                }
                val sectionEmpty = if (isCultural) culturalMemoryLines.isEmpty() else coreMemoryLines.isEmpty()
                val headerCost = if (sectionEmpty) (if (isCultural) culturalOverhead else coreOverhead) else 0
                val cost = (line.length + 1 + charsPerToken - 1) / charsPerToken
                if (coreBudget - cost - headerCost < 0) {
                    logVerbose("Core OUT (budget): [${result.term}] cost=$cost budgetRemaining=$coreBudget")
                    break
                }
                if (isCultural) {
                    culturalMemoryLines.add(line)
                    culturalLines++
                } else {
                    coreMemoryLines.add(line)
                    coreLines++
                }
                coreBudget -= cost + headerCost
                logVerbose("Core IN: [${result.term}] cost=$cost budgetRemaining=$coreBudget")
            }
            if (coreMemoryLines.isNotEmpty() || culturalMemoryLines.isNotEmpty()) {
                tokenBudgetRemaining = coreBudget
            }

            val distilledHeader = "[Episodic Memories — summaries of past conversations]\n"
            val distilledFooter = "[End of episodic memories]"
            val distilledOverhead = (distilledHeader.length + distilledFooter.length + charsPerToken - 1) / charsPerToken
            var distilledBudget = tokenBudgetRemaining - distilledOverhead
            for (result in distilledResults) {
                val prefix = result.conversationId?.let { "conversation:$it | " } ?: ""
                val line = "$prefix${result.content.take(400)}"
                val cost = (line.length + 1 + charsPerToken - 1) / charsPerToken
                if (distilledBudget - cost < 0) {
                    logVerbose("Distilled OUT (budget): conv=${result.conversationId} cost=$cost budgetRemaining=$distilledBudget")
                    break
                }
                distilledMemoryLines.add(line)
                if (result.conversationId != null && result.conversationId != conversationId) distilledOtherChats++
                distilledBudget -= cost
                logVerbose("Distilled IN: conv=${result.conversationId} cost=$cost budgetRemaining=$distilledBudget")
            }
            if (distilledMemoryLines.isNotEmpty()) {
                tokenBudgetRemaining = distilledBudget
            }
        }.onFailure { Log.w(TAG, "Core/distilled memory retrieval failed: ${it.message}") }
        tokenBudgetRemaining += messageShare

        // --- Episodic (message) Memories: this chat's history, from the share set aside above ---
        val episodicLines = mutableListOf<String>()
        val injectedMessageIds = mutableListOf<String>()
        var budgetDropped = 0
        if (historyHits.isNotEmpty()) {
            var episodicBudget = tokenBudgetRemaining - historyOverhead
            // Hits are taken in relevance order. A hit that does not fit is shortened to fit, and a hit that cannot take a
            // useful length is skipped, so a later shorter hit still goes in (#2875).
            val chosen = mutableListOf<Pair<HistoryHit, String>>()
            for (hit in historyHits) {
                var line = hit.line()
                var cost = lineTokens(line)
                if (episodicBudget - cost < 0) {
                    // A line costs ceil((length + 1) / 3) tokens, so at most 3 * budget - 1 characters fit.
                    val room = 3 * episodicBudget - 1 - "${hit.label}: ".length
                    if (room < MIN_SHORTENED_CONTENT_CHARS) continue
                    line = hit.line(minOf(hit.maxChars, room))
                    cost = lineTokens(line)
                    if (episodicBudget - cost < 0) continue
                }
                chosen += hit to line
                episodicBudget -= cost
            }
            // Injected in time order, so a correction follows the statement it corrects.
            for ((hit, line) in chosen.sortedBy { it.first.timestamp }) {
                episodicLines.add(line)
                hit.messageId?.let(injectedMessageIds::add)
            }
            budgetDropped = historyHits.size - chosen.size
        }

        // Counts and message ids only, one line per retrieval (#2878). Same level as turn_context. No content.
        Log.d(
            TAG,
            RagTrace(
                status = "ok",
                core = coreLines,
                cultural = culturalLines,
                distilled = distilledMemoryLines.size,
                distilledOtherChats = distilledOtherChats,
                messages = injectedMessageIds.size,
                withinDistance = withinDistance,
                rawMessageHits = rawMessageHits,
                afterChatFilter = afterChatFilter,
                budgetDropped = budgetDropped,
                injectedMessageIds = injectedMessageIds,
            ).line(),
        )

        if (coreMemoryLines.isEmpty() && culturalMemoryLines.isEmpty() &&
            distilledMemoryLines.isEmpty() && episodicLines.isEmpty()
        ) return@withContext ""

        buildString {
            append(framingHeader)
            if (coreMemoryLines.isNotEmpty()) {
                append(CORE_HEADER)
                coreMemoryLines.forEach { appendLine(it) }
                append(CORE_FOOTER)
            }
            if (culturalMemoryLines.isNotEmpty()) {
                if (coreMemoryLines.isNotEmpty()) append("\n\n")
                append(CULTURAL_HEADER)
                culturalMemoryLines.forEach { appendLine(it) }
                append(CULTURAL_FOOTER)
            }
            if (distilledMemoryLines.isNotEmpty()) {
                if (coreMemoryLines.isNotEmpty() || culturalMemoryLines.isNotEmpty()) append("\n\n")
                append("[Episodic Memories — summaries of past conversations]\n")
                distilledMemoryLines.forEach { appendLine(it) }
                append("[End of episodic memories]")
            }
            if (episodicLines.isNotEmpty()) {
                if (coreMemoryLines.isNotEmpty() || culturalMemoryLines.isNotEmpty() || distilledMemoryLines.isNotEmpty()) append("\n\n")
                append(HISTORY_HEADER)
                episodicLines.forEach { appendLine(it) }
                append(HISTORY_FOOTER)
            }
        }
    }

    /**
     * Retrieve ONLY New Zealand cultural-corpus (kiwi) memories relevant to [query], formatted
     * as a compact context block. Used for short anaphoric follow-ups that carry a cultural cue
     * (e.g. "what are they called in New Zealand?") where full RAG is suppressed to keep the model
     * anchored to the live conversation, but the NZ corpus still needs to surface (#kumara recall).
     *
     * Core, episodic and message-history tiers are deliberately excluded so the prompt grows by at
     * most [CULTURAL_CONTEXT_TOP_K] short lines. Returns "" when the persona is in BORING mode
     * (NZ corpus disabled by design), when the embedder is unavailable, or when nothing relevant
     * is found.
     */
    suspend fun getCulturalContext(
        query: String,
        maxEntries: Int = CULTURAL_CONTEXT_TOP_K,
        maxTokens: Int = 220,
    ): String = withContext(Dispatchers.IO) {
        if (jandalPersona.currentPersonaMode == PersonaMode.BORING) return@withContext ""
        if (!ensureIndexCurrent()) return@withContext ""
        val queryVector = embeddingEngine.embedQuery(query)
        if (queryVector.isEmpty()) return@withContext ""

        val kiwiResults = runCatching {
            memoryRepository.searchMemories(
                queryVector,
                coreTopK = 0,
                episodicTopK = 0,
                identityTopK = 0,
                kiwiTopK = maxEntries,
            ).filter { it.source == "kiwi" }
                .sortedByDescending { it.score }
                .take(maxEntries)
        }.getOrElse {
            Log.w(TAG, "Cultural context retrieval failed: ${it.message}")
            emptyList()
        }
        if (kiwiResults.isEmpty()) return@withContext ""

        val charsPerToken = 3
        val framingHeader = "The following New Zealand cultural context may be relevant. " +
            "Use it where it helps; do not repeat it verbatim.\n\n"
        var budget = maxTokens - (framingHeader.length + charsPerToken - 1) / charsPerToken
        val lines = mutableListOf<String>()
        for (result in kiwiResults) {
            val line = if (result.term.isNotEmpty() && result.definition.isNotEmpty()) {
                "[NZ Context: ${result.term}] ${result.definition}".take(CULTURAL_CONTEXT_DEFINITION_CHARS + 32)
            } else {
                result.content.take(CULTURAL_CONTEXT_DEFINITION_CHARS)
            }
            val cost = (line.length + 1 + charsPerToken - 1) / charsPerToken
            if (budget - cost < 0) break
            Log.d(TAG, "Cultural context injected: [${result.term}] dist=~${String.format("%.3f", 1f - result.score)}")
            lines.add(line)
            budget -= cost
        }
        if (lines.isEmpty()) return@withContext ""

        buildString {
            append(framingHeader)
            append("[NZ Cultural Context]\n")
            lines.forEach { appendLine(it) }
            append("[End of NZ cultural context]")
        }
    }

    /**
     * Search [message_embeddings] for messages semantically similar to [query].
     *
     * @param query Natural-language search query to embed and compare against stored messages.
     * @param conversationId When provided, restricts results to that conversation (summary-to-detail
     *   path). When null, searches across all conversations (cross-conversation recall).
     * @param topK Maximum number of results to return.
     * @return List of matching messages with role, content, and conversationId; empty if none found
     *   or if the embedding engine is not ready.
     */
    suspend fun searchMessages(
        query: String,
        conversationId: String? = null,
        topK: Int = DEFAULT_TOP_K,
    ): List<MessageSearchResult> = withContext(Dispatchers.IO) {
        if (!ensureIndexCurrent()) return@withContext emptyList()
        val queryVector = embeddingEngine.embedQuery(query)
        if (queryVector.isEmpty()) return@withContext emptyList()
        if (!tableCreated) return@withContext emptyList()

        runCatching {
            val matches = vectorStore.search(TABLE, queryVector, topK * 2)
                .filter { it.distance <= MESSAGE_MAX_DISTANCE }
            val rawResults = matches.map { it.rowId }
            if (rawResults.isEmpty()) return@runCatching emptyList()
            val distanceMap = matches.associate { it.rowId to it.distance }

            val hits = if (conversationId != null) {
                embeddingDao.getByRowIdsForConversation(rawResults, conversationId)
            } else {
                embeddingDao.getByRowIds(rawResults)
            }
            // Jandal's reply to a forgotten message is not marked itself, but it can repeat the fact (#2939).
            val hidden = hits.map { it.conversationId }.distinct().flatMap { forgottenExchangeIds(it) }.toSet()
            val entities = hits
                .filter { it.messageId !in hidden }
                .sortedBy { rawResults.indexOf(it.rowId) }
                .take(topK)

            val messageIds = entities.map { it.messageId }
            val fetchedMessages = messageDao.getModelFacingByIds(messageIds).associateBy { it.id }

            entities.mapNotNull { entity ->
                val msg = fetchedMessages[entity.messageId] ?: return@mapNotNull null
                if (msg.content.length < MIN_MESSAGE_CONTENT_LENGTH) return@mapNotNull null
                MessageSearchResult(
                    role = msg.role,
                    content = msg.content,
                    conversationId = entity.conversationId,
                    timestamp = msg.timestamp,
                    score = 1f - (distanceMap[entity.rowId] ?: 1f),
                )
            }
        }.getOrElse {
            Log.w(TAG, "searchMessages failed: ${it.message}")
            emptyList()
        }
    }

    /**
     * Search [core_memories_vec] and [episodic_memories_vec] for memories semantically
     * similar to [query]. This is the path used by [SearchMemorySkill] to surface facts
     * that were explicitly saved via `save_memory`.
     *
     * @param query Natural-language search query.
     * @param topK Maximum results per tier (core and episodic each contribute up to this many).
     * @return Combined list of matching memories; empty if the embedding engine is not ready
     *   or no results pass the relevance threshold.
     */
    /**
     * Snapshot of the user's explicitly-saved core memories, most-recently-accessed first.
     *
     * Used for generic self-referential recall (e.g. "what do you remember about me") where a
     * topical similarity search has no content words to match against. Filtered to user facts
     * (category=="user") saved by the user or by the assistant on their behalf (source=="user"
     * or "agent"), so agent-identity / NZ-truth / persona-seed rows are not surfaced. Returns
     * up to [limit] entries.
     */
    suspend fun getAllUserCoreMemories(limit: Int = 20): List<MemorySearchResult> = withContext(Dispatchers.IO) {
        runCatching {
            memoryRepository.getAllCoreMemories()
                .asSequence()
                .filter { it.status == MemoryStatus.ACTIVE && it.category == "user" && (it.source == "user" || it.source == "agent") }
                .sortedByDescending { it.lastAccessedAt }
                .take(limit.coerceAtLeast(1))
                .map { entity ->
                    MemorySearchResult(
                        id = entity.id,
                        content = entity.content,
                        source = "core",
                        score = 1f,
                        lastAccessedAt = entity.lastAccessedAt,
                    )
                }
                .toList()
        }.getOrElse {
            Log.w(TAG, "getAllUserCoreMemories failed: ${it.message}")
            emptyList()
        }
    }

    suspend fun searchCoreAndEpisodic(
        query: String,
        topK: Int = DEFAULT_TOP_K,
        includeSiblingContext: Boolean = false,
    ): List<MemorySearchResult> = withContext(Dispatchers.IO) {
        if (!ensureIndexCurrent()) return@withContext emptyList()
        val queryVector = embeddingEngine.embedQuery(query)
        if (queryVector.isEmpty()) return@withContext emptyList()
        runCatching {
            val initialResults = memoryRepository.searchMemories(
                queryVector = queryVector,
                coreTopK = topK,
                episodicTopK = topK,
                identityTopK = 0,
                kiwiTopK = 0,
            )
            if (!includeSiblingContext) return@runCatching initialResults

            // Sibling expansion: fetch all episodic entries from the same conversations as
            // the initial episodic hits, capped to avoid bloating the result set.
            val episodicHitConversationIds = initialResults
                .filter { it.source == "episodic" && it.conversationId != null }
                .mapNotNull { it.conversationId }
                .distinct()
                .take(SIBLING_MAX_CONVERSATIONS)

            if (episodicHitConversationIds.isEmpty()) return@runCatching initialResults

            val alreadyReturnedIds = initialResults.map { it.id }.toSet()
            val siblings = episodicMemoryDao.getByConversationIds(episodicHitConversationIds)
                .filter { it.id !in alreadyReturnedIds }
                .groupBy { it.conversationId }
                .flatMap { (_, entries) -> entries.take(SIBLING_MAX_PER_CONVERSATION) }
                .map { entity ->
                    MemorySearchResult(
                        id = entity.id,
                        content = entity.content,
                        source = "episodic",
                        score = -0.5f, // below all initial hits (floor is ~-0.10f at max distance)
                        lastAccessedAt = entity.lastAccessedAt,
                        conversationId = entity.conversationId,
                    )
                }

            Log.d(TAG, "searchCoreAndEpisodic: ${initialResults.size} initial + ${siblings.size} siblings from ${episodicHitConversationIds.size} conversation(s)")
            initialResults + siblings
        }.getOrElse {
            Log.w(TAG, "searchCoreAndEpisodic failed: ${it.message}")
            emptyList()
        }
    }

    /**
     * The rowIds that a same-chat history search may return (#2875): every embedding row of [conversationId] except the
     * messages in [excludeMessageIds] (the live window) and every message of a forgotten exchange (#2939). Rows are
     * ascending; past [MAX_CHAT_CANDIDATES] the newest are kept. The count does not depend on the other chats.
     */
    private suspend fun chatCandidateRowIds(conversationId: String, excludeMessageIds: Set<String>): List<Long> {
        val hidden = excludeMessageIds + forgottenExchangeIds(conversationId)
        val rowIds = embeddingDao.getForConversation(conversationId)
            .filter { it.messageId !in hidden }
            .map { it.rowId }
        return if (rowIds.size > MAX_CHAT_CANDIDATES) rowIds.takeLast(MAX_CHAT_CANDIDATES) else rowIds
    }

    private suspend fun forgottenExchangeIds(conversationId: String): Set<String> =
        forgottenExchangeIds(messageDao.chatMarkers(conversationId))

    private suspend fun coveredBy(summary: ChatSummaryEntity?, conversationId: String): Set<String> =
        if (summary == null || summary.conversationId != conversationId) {
            emptySet()
        } else {
            runCatching { chatSummaryDao.coveredMessageIds(summary) }
                .onFailure { Log.w(TAG, "Chat summary range failed: ${it.message}") }.getOrDefault(emptySet())
        }

    /**
     * This chat's stored summary (#2881), when it is near the query and covers a message that is not in [alreadyInPrompt]. Only
     * its own row is searched. The row is read after the search, so one that a forget deleted meanwhile is not used.
     */
    private suspend fun relevantSummary(conversationId: String, queryVector: FloatArray, alreadyInPrompt: Set<String>): HistoryHit? =
        runCatching {
            val rowId = chatSummaryDao.latest(conversationId)?.rowId ?: return null
            val hit = vectorStore.searchInRowIds(EmbeddingIndexMigration.CHAT_SUMMARY_TABLE, queryVector, 1, searchableRowIds(listOf(rowId)))
                .firstOrNull { it.distance <= MESSAGE_MAX_DISTANCE } ?: return null
            chatSummaryDao.latest(conversationId)
                ?.takeIf { it.rowId == hit.rowId && !alreadyInPrompt.containsAll(chatSummaryDao.coveredMessageIds(it)) }
                // Before every message, so a later correction follows it.
                ?.let { HistoryHit(SUMMARY_LABEL, it.text, SUMMARY_LINE_CHARS, Long.MIN_VALUE, null) }
        }.onFailure { Log.w(TAG, "Chat summary retrieval failed: ${it.message}") }.getOrNull()

    /**
     * SQLite plans `rowid IN (?)` with one item as `rowid = ?`, and vec0 ignores an equality on rowid in a KNN plan
     * (#2875). A single candidate is therefore passed twice; the list means the same rows.
     */
    private fun searchableRowIds(rowIds: List<Long>): List<Long> =
        if (rowIds.size == 1) listOf(rowIds[0], rowIds[0]) else rowIds

    /** One line for the history section. [messageId] is null for the chat's summary. */
    private class HistoryHit(val label: String, val content: String, val maxChars: Int, val timestamp: Long, val messageId: String?) {
        fun line(max: Int = maxChars): String = "$label: ${clipAtBoundary(content, max)}"
    }

    /** Tokens for one line of text, as the budget counts them (chars / 3, rounded up, plus its newline). */
    private fun lineTokens(line: String): Int = (line.length + 1 + 3 - 1) / 3

    private fun historyTokens(chars: Int): Int = (chars + 3 - 1) / 3

    private suspend fun ensureIndexCurrent(): Boolean {
        val current = indexMigration.ensureCurrent()
        if (current) tableCreated = true
        return current
    }
    private fun ensureTable(dimensions: Int) {
        if (!tableCreated) {
            vectorStore.createTable(TABLE, dimensions)
            tableCreated = true
            Log.i(TAG, "Created vector table '$TABLE' with dim=$dimensions")
        }
    }
}

/**
 * The ids of every message in a forgotten exchange (#2939), from the messages of one chat in order. A forgotten message (or a forget command) takes its
 * adjacent reply with it, and the reply's own unmarked row must not return the fact in other words. The exchange partner is
 * the adjacent message of the other role. A forgotten reply alone takes nothing with it (#3050): the message before it
 * was read by the same forget and does not state the fact, and it can hold another fact that must still be found.
 */
internal fun forgottenExchangeIds(markers: List<MessageMarker>): Set<String> {
    // Grouped like dropForgottenExchanges (#2939): a user message opens an exchange, and the exchange runs to the next
    // user message. A forgotten user message or a forget command in it takes every message of it.
    val out = HashSet<String>()
    var exchange = mutableListOf<MessageMarker>()
    fun flush() {
        val takesAll = exchange.any { it.forgetState == ForgetState.COMMAND || (it.forgetState != null && it.role == "user") }
        exchange.filter { takesAll || it.forgetState != null }.forEach { out += it.id }
        exchange = mutableListOf()
    }
    for (marker in markers) {
        if (marker.role == "user" && exchange.isNotEmpty()) flush()
        exchange += marker
    }
    flush()
    return out
}

/**
 * The RAG trace for one retrieval (#2878): counts and message ids only, never message or memory content.
 *
 * - status: ok, index_not_ready (the message index is not current) or no_query_vector (the query did not embed).
 * - core / cultural: core-tier lines injected (user core memories / NZ cultural corpus).
 * - distilled / distilled_other_chats: episodic summaries injected, and how many came from other chats.
 * - messages: message-history lines injected. Only this chat's messages are eligible (SQL filter).
 * - within_distance: this chat's hits inside the distance cut. The search is filtered to this chat (#2875).
 * - raw_message_hits: this chat's top-k hits before the distance cut. after_chat_filter: hits that resolve to a message
 *   of this chat, outside the live window.
 * - budget_dropped: hits that fitted topK but not the token budget.
 * - injected_message_ids: ids of the message lines injected, "none" when there are none.
 */
internal data class RagTrace(
    val status: String = "ok",
    val core: Int = 0,
    val cultural: Int = 0,
    val distilled: Int = 0,
    val distilledOtherChats: Int = 0,
    val messages: Int = 0,
    val withinDistance: Int = 0,
    val rawMessageHits: Int = 0,
    val afterChatFilter: Int = 0,
    val budgetDropped: Int = 0,
    val injectedMessageIds: List<String> = emptyList(),
) {
    fun line(): String =
        "rag_trace status=$status core=$core cultural=$cultural distilled=$distilled " +
            "distilled_other_chats=$distilledOtherChats messages=$messages within_distance=$withinDistance " +
            "raw_message_hits=$rawMessageHits after_chat_filter=$afterChatFilter budget_dropped=$budgetDropped " +
            "injected_message_ids=${injectedMessageIds.ifEmpty { listOf("none") }.joinToString(",")}"
}

/**
 * Shortens [content] to at most [maxChars] characters, ending with "…" when it is cut (#2875). The cut is at the end of a
 * sentence when one keeps at least half of the room, else at a space that is not next to a digit, so a number such as a phone number or an amount
 * is never split. Without such a point the cut moves back out of the digit run it would land in.
 */
internal fun clipAtBoundary(content: String, maxChars: Int): String {
    if (content.length <= maxChars) return content
    val room = maxChars - 1 // the ellipsis takes one character
    if (room <= 0) return ""
    fun digitAt(i: Int) = i >= 0 && i < content.length && content[i].isDigit()
    // A sentence end counts only when it keeps at least half the room, so a short opening sentence does not cut the rest off.
    val sentence = (room downTo maxOf(1, room / 2)).firstOrNull { e -> content[e - 1] in ".!?" && content[e].isWhitespace() }
    val space = (room downTo 1).firstOrNull { e -> content[e] == ' ' && !digitAt(e - 1) && !digitAt(e + 1) }
    val cut = sentence
        ?: space
        ?: (room downTo 1).firstOrNull { e -> !(digitAt(e - 1) && digitAt(e)) }
        ?: room
    return content.take(cut).trimEnd() + "…"
}
