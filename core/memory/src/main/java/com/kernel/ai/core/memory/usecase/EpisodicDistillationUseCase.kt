package com.kernel.ai.core.memory.usecase

import android.util.Log
import com.kernel.ai.core.inference.ContextOverflowException
import com.kernel.ai.core.inference.ContextWindowManager
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.OneShotOutcome
import com.kernel.ai.core.inference.TOKEN_UNITS
import com.kernel.ai.core.inference.tokenCost
import com.kernel.ai.core.inference.tokenUnits
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.dao.ConversationDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.MemoryRepositoryImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import com.kernel.ai.core.memory.turn.isInterruptedTurnNotice
import com.kernel.ai.core.memory.turn.withoutHelpExchanges

private val INPUT_TOO_LONG_MARKERS = listOf(
    "Input token ids are too long",
    "Not enough space left in the context window",
    "Prefill input length exceeds available state entries",
)
private const val STATUS_MARKER = "Status Code:"
private const val INPUT_TOO_LONG_TEXT = "Input token ids are too long"

/**
 * True when [error] or a cause in its chain reports that the input exceeded the context window (#2555). The engine passes
 * the native error through unmapped, so this matches the message text and the LiteRT status code, not only
 * ContextOverflowException. Status 8 and 9 are overflow on their own. Status 3 counts only with the input-too-long text,
 * as the engine's liteRtGenerationFailure does.
 */
internal fun isInputTooLong(error: Throwable): Boolean {
    val chain = generateSequence(error) { it.cause }.take(8).toList()
    if (chain.any { it is ContextOverflowException }) return true
    val messages = chain.mapNotNull { it.message }
    if (messages.any { message -> INPUT_TOO_LONG_MARKERS.any { message.contains(it) } }) return true
    val statuses = messages.mapNotNull { message ->
        val start = message.indexOf(STATUS_MARKER)
        if (start < 0) null
        else message.substring(start + STATUS_MARKER.length).trimStart().takeWhile { it in '0'..'9' }.takeIf { it.isNotEmpty() }
    }
    if (statuses.any { it == "8" || it == "9" }) return true
    return statuses.any { it == "3" } && messages.any { it.contains(INPUT_TOO_LONG_TEXT) }
}

/**
 * Distils a conversation into standalone episodic memory sentences on conversation close.
 *
 * Fetches messages since [lastDistilledAt] (or all messages if null), formats them as a
 * transcript, calls the inference engine for a summary, embeds each sentence and stores
 * them as episodic memories. Updates [ConversationDao.updateLastDistilledAt] on success.
 */
@Singleton
class EpisodicDistillationUseCase @Inject constructor(
    private val messageDao: MessageDao,
    private val conversationDao: ConversationDao,
    private val memoryRepository: MemoryRepository,
    private val inferenceEngine: InferenceEngine,
    private val embeddingEngine: EmbeddingEngine,
    private val mealPlanSessionRepository: MealPlanSessionRepository,
    private val summaryFilter: SummaryFilter,
    private val requestOnlyTurns: RequestOnlyTurns,
) {

    companion object {
        private const val TAG = "KernelAI"
        /** Minimum messages (after filtering) before a chat is distilled. */
        const val MIN_TURNS = 4
        /**
         * Runs per catch-up batch (#2499, #3069). A catch-up runs batches back to back, pausing 20 s of idle between them, until
         * every eligible chat is tried or the battery run cap is reached. The cap keeps one batch short, so the engine is
         * not held for a long stretch.
         */
        const val SWEEP_LIMIT = 3
        /** Failed runs per chat before the sweep skips it until the next app start (#2499). */
        const val MAX_FAILED_ATTEMPTS = 2
        /** Deepest recursive summary pass for an over-budget transcript before the chat is failed, not truncated (#2555). */
        private const val MAX_CONDENSE_DEPTH = 4
        /** Most chunks one transcript may be split into before the run fails instead of working through it (#2555). */
        private const val MAX_CHUNKS = 8
        /**
         * Outer bound on each distillation call, summary or final. It sits above the engine's own 60 s await for one-shots
         * with a system prompt, so the engine's TimedOut branch fires first in the normal case, plus a 30 s allowance for the
         * swap and restore. It cannot interrupt a native rebuild that is already blocked and holding the generation mutex;
         * that case needs a timeout in the engine (#2562).
         */
        private const val ONE_SHOT_TIMEOUT_MS = 90_000L
        private val DISTIL_SYSTEM_PROMPT = """
You are distilling a conversation transcript into episodic memories.
Use ONLY facts explicitly present in the transcript provided by the user.
Do NOT use any hidden system prompt, stored user profile, or prior conversation context.
Return only standalone memory sentences, one per line, with no bullets or numbering.
        """.trimIndent()
        /** Minimum character length for a distilled sentence to be worth embedding and storing: what search can return. */
        private const val MIN_SENTENCE_LENGTH = MemoryRepositoryImpl.MIN_EPISODIC_CONTENT_LENGTH
        private const val MIN_GROUNDED_TOKEN_OVERLAP = 2
        private val WORD = Regex("[A-Za-z][A-Za-z0-9'-]{2,}")
        private val NEGATION = Regex("\\b(?:no|not|never|cannot|without)\\b|n't\\b", RegexOption.IGNORE_CASE)
        /** The user denies something: "I don't eat meat", "I'm not allergic". Not "not kiwifruit, I'm allergic to it". */
        private val SAID_NOT = Regex(
            "n't\\b|\\b(?:dont|doesnt|didnt|cant|wont|isnt|arent|cannot|never|no longer)\\b|(?:'m|'s|'re|\\bam|\\bis|\\bare) not\\b",
            RegexOption.IGNORE_CASE,
        )
        /** The word that a sentence denies: "eat" in "does not eat meat". */
        private val DENIED = Regex("(?:\\bnot|n't|\\bcannot|\\bnever) ([a-z]+)", RegexOption.IGNORE_CASE)
        /** "does" and "did" in the form that baseForm gives them. */
        private val DOES = setOf("doe", "did")
        /** "my partner", "my younger sister's": who or what the user speaks of. */
        private val OWNED = Regex("\\b(?:my|our) ((?:[a-z-]+ ){0,2}[a-z-]+'s\\b|[a-z-]+)", RegexOption.IGNORE_CASE)
        /** The 's of these is always "is", "has" or "us", so "there's" is no evidence for a sentence with "there" (#3307). */
        private val CONTRACTED = setOf("she", "there", "here", "who", "how", "let")
        /** Ids per SQL IN list, well below SQLite's variable limit. */
        private const val MARK_CHUNK = 500
        private val LEADING_JUNK = Regex("""^[\s\d]+[.)]\s*|^[-•*]\s*""")

        /**
         * Skills whose results are ephemeral device/system state — distilled sentences about
         * these pollute future RAG with stale facts like "The torch is on" (#614).
         */
        private val EPHEMERAL_SKILLS = setOf(
            "run_intent", "toggle_flashlight_on", "toggle_flashlight_off",
            "get_weather", "get_system_info", "get_time", "get_date",
            "set_alarm", "change_alarm", "set_timer", "set_volume", "set_brightness",
            "toggle_dnd", "toggle_wifi", "toggle_bluetooth",
        )

        /**
         * Sentence-level post-filter: returns true if the sentence describes transient device
         * state that would be stale and misleading when retrieved in future conversations.
         */
        private fun isEphemeralSentence(sentence: String): Boolean {
            val lower = sentence.lowercase()
            return EPHEMERAL_PATTERNS.any { lower.contains(it) }
        }

        private val EPHEMERAL_PATTERNS = listOf(
            "torch", "flashlight", "turned on the light", "turned off the light",
            "lights on", "lights off", "light on", "light off", "illuminat",
            "smart home", "smart_home", "couldn't turn", "could not turn",
            "unable to turn", "set an alarm", "set a timer", "alarm set",
            "timer set", "volume set", "brightness set", "wi-fi", "wifi",
            "bluetooth", "do not disturb", "dnd",
        )

        /** Log line when a catch-up run starts with [waiting] chats that still need a summary (#3069). No chat content. */
        internal fun sweepStartedLine(waiting: Int): String =
            "Episodic sweep starting: $waiting chats waiting for a summary"

        /** Log line when a catch-up run gives up, with the runs it made, the chats still waiting and why it stopped (#3069). */
        internal fun sweepEndedLine(generated: Int, waiting: Int, reason: String): String =
            "Episodic sweep ended: $generated runs, $waiting chats still waiting, reason: $reason"

        private val STOP_WORDS = setOf(
            "the", "and", "for", "that", "with", "this", "from", "have", "has",
            "had", "was", "were", "are", "you", "your", "about", "into", "they",
            "them", "their", "just", "than", "then", "only", "been", "being",
            "while", "when", "where", "what", "which", "after", "before", "user",
            "assistant", "jandal", "nick",
        )
    }

    /** One distillation at a time: the chat-close run and the sweep share the engine (#2499). */
    private val distilLock = Mutex()

    /**
     * #3299: a call of the current run was answered by an engine that can get numbers wrong
     * ([InferenceEngine.canGetNumbersWrong]). Only used under [distilLock].
     */
    private var checkNumbers = false

    /** Failed runs per conversation id, this process only. Reaching [MAX_FAILED_ATTEMPTS] skips the chat until restart. */
    private val failedRuns = ConcurrentHashMap<String, Int>()

    /** How one distillation run ended. */
    private sealed interface Step {
        /**
         * The chat was resolved, or there was nothing to store. [generated] is true when the engine was asked to
         * generate, which is what the sweep counts against its cap.
         */
        data class Settled(val generated: Boolean) : Step

        /**
         * The engine could not run the one-shot (busy, not ready, service refused). The chat stays eligible.
         */
        data object Deferred : Step

        /** The run timed out or failed. The chat stays eligible and counts toward [MAX_FAILED_ATTEMPTS]. */
        data object Failed : Step
    }

    /**
     * Distil the conversation identified by [conversationId].
     *
     * @param conversationId The conversation to distil.
     * @param lastDistilledAt Timestamp of the last distillation run, or null to distil everything.
     */
    suspend fun distil(conversationId: String, lastDistilledAt: Long?) {
        distilLock.withLock { distilOne(conversationId, lastDistilledAt) }
    }

    /**
     * Re-distils chats whose distillation never completed, because it was cancelled, deferred or came back blank
     * (#2499). Such chats keep `lastDistilledAt` unset or older than `updatedAt`, so the catch-up retries them.
     *
     * One batch makes at most [limit] runs (#3069). It skips [excludeConversationIds] (open chats), meal-planner chats,
     * and chats at [MAX_FAILED_ATTEMPTS] failed runs. It also skips [tried] chats, so each chat is tried at most once per
     * catch-up. A failed chat does not stop the batch, and a deferred one ends it with [CatchUpResult.Deferred].
     * Settled and failed chats go into [tried]. Deferred ones do not, so a later batch retries them.
     * [runBudget] caps the runs left for the whole catch-up (battery rule); null means no cap.
     *
     * @param releaseDue read before each chat: true ends the batch, because the model is about to be freed (#3264). The chat
     *   being summarised finishes first.
     * @param tried chats already tried in this catch-up. The caller keeps the same set across batches and clears it only
     *   when the gate closes.
     */
    suspend fun sweepBatch(
        limit: Int = SWEEP_LIMIT,
        excludeConversationIds: Set<String> = emptySet(),
        tried: MutableSet<String> = mutableSetOf(),
        runBudget: Int? = null,
        releaseDue: () -> Boolean = { false },
    ): CatchUpBatch = distilLock.withLock {
        val candidates = eligibleCandidates(excludeConversationIds)
        CatchUpLog.sink(sweepStartedLine(candidates.size))
        val batchLimit = if (runBudget == null) limit else minOf(limit, maxOf(0, runBudget))
        var generated = 0
        var result = CatchUpResult.CaughtUp
        for (candidate in candidates) {
            if (candidate.id in tried) continue
            if (releaseDue()) {
                result = CatchUpResult.ReleaseDue
                break
            }
            if (generated >= batchLimit) {
                result = if (runBudget != null && generated >= runBudget) CatchUpResult.CapReached else CatchUpResult.MoreToDo
                break
            }
            when (val step = distilOne(candidate.id, candidate.lastDistilledAt, candidate.updatedAt)) {
                is Step.Settled -> {
                    tried += candidate.id
                    if (step.generated) generated++
                }
                Step.Failed -> {
                    // The chat is tried and stays waiting for the next catch-up. The batch goes on to the next chat.
                    tried += candidate.id
                    generated++
                }
                Step.Deferred -> {
                    // Not tried: the engine could not run it, so the next batch retries it after the idle pause.
                    result = CatchUpResult.Deferred
                    break
                }
            }
        }
        val waiting = eligibleCandidates(excludeConversationIds).size
        CatchUpLog.sink(sweepEndedLine(generated = generated, waiting = waiting, reason = result.reason(batchLimit, runBudget)))
        CatchUpBatch(generated = generated, result = result, waiting = waiting)
    }

    /** Runs of one batch, as [sweepBatch] returns them without the result. Kept for callers that only need the count. */
    suspend fun sweepPending(limit: Int = SWEEP_LIMIT, excludeConversationIds: Set<String> = emptySet()): Int =
        sweepBatch(limit = limit, excludeConversationIds = excludeConversationIds).generated

    /** Chats the catch-up may still summarise: not open, not meal-planner, under the failure limit. */
    private suspend fun eligibleCandidates(excludeConversationIds: Set<String>): List<ConversationEntity> =
        conversationDao.getUndistilledCandidates(MIN_TURNS).filter { candidate ->
            candidate.id !in excludeConversationIds &&
                (failedRuns[candidate.id] ?: 0) < MAX_FAILED_ATTEMPTS &&
                !mealPlanSessionRepository.hasAnySessionForConversation(candidate.id)
        }

    private fun CatchUpResult.reason(batchLimit: Int, runBudget: Int?): String = when (this) {
        CatchUpResult.CaughtUp -> "every chat was tried"
        CatchUpResult.MoreToDo -> "batch limit of $batchLimit runs reached"
        CatchUpResult.Deferred -> "engine busy, not ready or refused"
        CatchUpResult.ReleaseDue -> "the model is about to be freed"
        CatchUpResult.CapReached -> "battery run cap reached for this catch-up"
    }

    private suspend fun distilOne(conversationId: String, lastDistilledAt: Long?, updatedAt: Long? = null): Step {
        checkNumbers = false
        try {
            // Read before the messages: a forget that runs during this run makes the store discard it (#2939).
            val forgetEpochAtRead = memoryRepository.forgetEpoch()
            // The interrupted-reply notice is not conversation content (#2389).
            // Nor is a message about suicide, with the fixed reply to it (#3198).
            val messages = withoutHelpExchanges(
                if (lastDistilledAt != null) {
                    messageDao.getModelFacingByConversationSince(conversationId, lastDistilledAt)
                } else {
                    messageDao.getModelFacingByConversation(conversationId)
                }.filterNot { isInterruptedTurnNotice(it.role, it.content) },
            )
            // The chat counts as distilled up to the newest moment it holds (#3069). Clock-ahead case: if the device clock
            // is behind a chat's own timestamps (a clock reset, a restored backup), `now` is earlier than those timestamps.
            // Stamping with `now` alone would leave the chat's messages newer than `lastDistilledAt`, so every catch-up would
            // summarise it again and write duplicate memories. The newest of now, the chat's updatedAt and its newest message
            // time is always at or past everything the candidate query checks.
            val distilledAt = maxOf(System.currentTimeMillis(), updatedAt ?: 0L, messages.maxOfOrNull { it.timestamp } ?: 0L)

            if (messages.size < MIN_TURNS) {
                // Not marked: these messages must stay in the window until the chat has enough of them.
                Log.d(TAG, "Episodic distillation skipped for $conversationId: only ${messages.size} messages (min $MIN_TURNS)")
                return Step.Settled(generated = false)
            }

            // Drop device-action assistant turns: they carry ephemeral device state ("Torch
            // enabled") that would be misleading as a memory (#614).
            val nonEphemeral = messages.filterNot { m ->
                m.role == "assistant" && m.toolCallJson != null &&
                    runCatching { JSONObject(m.toolCallJson).getString("skillName") }.getOrNull() in EPHEMERAL_SKILLS
            }
            if (nonEphemeral.size < MIN_TURNS) {
                Log.d(TAG, "Episodic distillation skipped for $conversationId: only ${nonEphemeral.size} non-ephemeral messages (min $MIN_TURNS)")
                markAttempted(conversationId, messages, distilledAt)
                return Step.Settled(generated = false)
            }

            // Only user turns feed distillation (#1823). Assistant turns, tool results and
            // tool-backed replies (Wikipedia, weather, email, ...) can state things the user never
            // said, so they stay out until #1824's explicit user-confirmation flow exists.
            // A turn that only asked for an action ("remind me to walk the dog") is no fact about the user either (#2922).
            val requests = requestOnlyTurns.find(messages)
            val userTurns = nonEphemeral.filter { it.role == "user" && it.id !in requests }
            if (userTurns.isEmpty()) {
                Log.d(TAG, "Episodic distillation skipped for $conversationId: no user turns")
                markAttempted(conversationId, messages, distilledAt)
                return Step.Settled(generated = false)
            }

            val turnLines = userTurns.map { "User: ${it.content}" }
            val transcript = turnLines.joinToString("\n")

            val sentenceRange = when {
                userTurns.size >= 17 -> "6–10 sentences"
                userTurns.size >= 9  -> "5–8 sentences"
                else                 -> "3–5 sentences"
            }

            // An over-budget transcript is condensed in chunks before the distillation call (#2555). The grounding
            // check below still runs against the full transcript.
            val distilInput = when (
                val fitted = fitTranscript(conversationId, turnLines, sentenceRange)
            ) {
                is Reply.Text -> fitted.text
                is Reply.Halted -> return fitted.step
            }

            // Distillation runs when the chat VM is closing. Pass its system prompt to the one-shot so
            // the summariser only sees the transcript below rather than the active chat session's
            // user profile or prior KV-cache context. generateOnce swaps and restores the config
            // without resetting the live conversation, so an open chat's reply is not cancelled (#2499).
            val response = when (val reply = distillOnce(conversationId, turnLines, sentenceRange, distilInput)) {
                is Reply.Text -> reply.text
                is Reply.Halted -> return reply.step
            }
            if (response.isBlank()) {
                Log.w(TAG, "Episodic distillation returned blank response for $conversationId")
                markAttempted(conversationId, messages, distilledAt)
                return Step.Settled(generated = true)
            }

            val transcriptTokens = tokenize(transcript)
            val saidByUser = userTurns.map { it.content.replace('\u2019', '\'') }
            val sentences = response.lines()
                .map { LEADING_JUNK.replace(it.trim(), "") }
                // First, so that no later step sees or logs an unasked code (#2981).
                .let { summaryFilter.keep(it, messages) }
                .filter { it.length >= MIN_SENTENCE_LENGTH }
                .filterNot { isEphemeralSentence(it) }
                .filter { sentence ->
                    val grounded = isGroundedInTranscript(sentence, transcriptTokens) || isGroundedInOtherForms(sentence, saidByUser)
                    if (!grounded) {
                        Log.w(TAG, "Episodic distillation dropped an ungrounded sentence (len=${sentence.length})")
                    }
                    grounded
                }
                .let { if (checkNumbers) dropUnknownNumbers(it, userTurns) else it }

            if (sentences.isEmpty()) {
                Log.w(TAG, "Episodic distillation: no sentences parsed for $conversationId")
                markAttempted(conversationId, messages, distilledAt)
                return Step.Settled(generated = true)
            }

            val memories = sentences.map { it to embeddingEngine.embedDocument(it) }
            // One transaction in the repository: a forget that marked a source message, or ran since the read, discards the
            // whole run and the chat stays eligible for a later sweep (#2939). A discarded run still used the engine.
            val stored = memoryRepository.storeDistillation(
                conversationId = conversationId,
                sourceMessageIds = messages.map { it.id },
                forgetEpochAtRead = forgetEpochAtRead,
                memories = memories,
                distilledAtMs = distilledAt,
            )
            if (!stored) {
                Log.i(TAG, "Episodic distillation discarded for $conversationId: a forget ran during the run")
                return Step.Settled(generated = true)
            }
            Log.i(TAG, "Episodic distillation complete for $conversationId: ${sentences.size} memories stored")
            return Step.Settled(generated = true)
        } catch (e: CancellationException) {
            // A user action or teardown stopped this run. The chat stays eligible for the next window (#2499).
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Episodic distillation failed for $conversationId: ${e.message}")
            recordFailure(conversationId)
            return Step.Failed
        }
    }

    /** Result of one engine call, or of condensing a transcript before one (#2555). */
    private sealed interface Reply {
        data class Text(val text: String) : Reply
        data class Halted(val step: Step) : Reply
    }

    private fun distilPrompt(sentenceRange: String, transcript: String): String = """
Summarise the key facts, preferences, and events from this conversation in $sentenceRange. Each sentence should be a standalone fact about the user's interests, preferences, or knowledge. Do not include device control commands, smart home actions, alarms, timers, or other transient device state. Output only the sentences, one per line, with no numbering or bullet points.

[CONVERSATION]
$transcript
[END CONVERSATION]
    """.trimIndent()

    private fun summaryPrompt(notes: String): String = """
Summarise the facts, preferences, and events about the user in this part of a conversation. Keep every distinct fact as a short standalone sentence. Do not include device control commands or other transient device state. Output at most five sentences, one per line, with no numbering or bullet points.

[CONVERSATION]
$notes
[END CONVERSATION]
    """.trimIndent()

    /**
     * Prompt tokens one engine call may use: the engine's resolved context window less [ContextWindowManager.RESPONSE_RESERVE]
     * for the output. [InferenceEngine.resolvedMaxTokens] has already passed through safeTokenCount. Null when the engine
     * reports no capacity yet, and the transcript then goes through unchanged, as before.
     */
    private fun inputBudgetTokens(): Int? {
        val maxTokens = inferenceEngine.resolvedMaxTokens.value
        if (maxTokens <= 0) return null
        return maxTokens - ContextWindowManager.RESPONSE_RESERVE
    }

    /**
     * Splits [line] into pieces that each cost at most [maxTokens] tokens. Cuts fall only between code points, so no surrogate
     * pair is split and no text is dropped.
     */
    internal fun splitByCost(line: String, maxTokens: Int): List<String> {
        val maxUnits = maxTokens * TOKEN_UNITS
        val pieces = mutableListOf<String>()
        var start = 0
        var units = 0
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            val next = i + Character.charCount(cp)
            val cpUnits = tokenUnits(line.substring(i, next))
            if (units + cpUnits > maxUnits && i > start) {
                pieces += line.substring(start, i)
                start = i
                units = 0
            }
            units += cpUnits
            i = next
        }
        if (start < line.length) pieces += line.substring(start)
        return pieces
    }

    /**
     * Groups [lines] into bodies that each cost at most [maxTokens] tokens, joined by newlines. A line that is too large on its
     * own is split by [splitByCost] first, so no text is dropped.
     */
    internal fun packLines(lines: List<String>, maxTokens: Int): List<String> {
        val maxUnits = maxTokens * TOKEN_UNITS
        val newlineUnits = tokenUnits("\n")
        val groups = mutableListOf<String>()
        val current = StringBuilder()
        var currentUnits = 0
        for (line in lines) {
            for (piece in splitByCost(line, maxTokens)) {
                val pieceUnits = tokenUnits(piece)
                val joined = if (current.isEmpty()) pieceUnits else currentUnits + newlineUnits + pieceUnits
                if (current.isNotEmpty() && joined > maxUnits) {
                    groups += current.toString()
                    current.clear()
                    currentUnits = 0
                }
                if (current.isNotEmpty()) {
                    current.append('\n')
                    currentUnits += newlineUnits
                }
                current.append(piece)
                currentUnits += pieceUnits
            }
        }
        if (current.isNotEmpty()) groups += current.toString()
        return groups
    }

    /**
     * Returns the transcript lines as one body that fits the engine budget. An over-budget body is split into chunks, each
     * chunk is summarised, and the summaries are condensed the same way until they fit (#2555). Nothing is truncated: a chunk
     * whose summary is blank, or a pass that does not shrink the text, fails the run, so the chat stays eligible.
     */
    private suspend fun fitTranscript(
        conversationId: String,
        lines: List<String>,
        sentenceRange: String,
        depth: Int = 0,
        halved: Boolean = false,
    ): Reply {
        // No known budget means the engine is not ready. Defer rather than send an unbounded transcript.
        val full = inputBudgetTokens() ?: return Reply.Halted(Step.Deferred)
        // A retry after the engine reported the input too long works at half the budget.
        val budget = if (halved) full / 2 else full
        val whole = lines.joinToString("\n")
        val wholeCost = tokenCost(distilPrompt(sentenceRange, whole)) + tokenCost(DISTIL_SYSTEM_PROMPT)
        Log.i(TAG, "Episodic distillation budget $budget tokens, transcript cost $wholeCost tokens for $conversationId (depth $depth)")
        if (wholeCost <= budget) {
            return Reply.Text(whole)
        }
        val overhead = tokenCost(DISTIL_SYSTEM_PROMPT) + tokenCost(summaryPrompt("")) + 1
        val chunkTokens = budget - overhead
        if (depth >= MAX_CONDENSE_DEPTH || chunkTokens <= 0) {
            Log.w(TAG, "Episodic distillation cannot fit transcript for $conversationId: depth $depth, budget $budget tokens")
            recordFailure(conversationId)
            return Reply.Halted(Step.Failed)
        }

        val chunks = packLines(lines, chunkTokens)
        if (chunks.size > MAX_CHUNKS) {
            Log.w(TAG, "Episodic distillation needs ${chunks.size} chunks for $conversationId, over the $MAX_CHUNKS cap; skipped")
            recordFailure(conversationId)
            return Reply.Halted(Step.Failed)
        }
        Log.i(TAG, "Episodic distillation condensing ${chunks.size} chunks for $conversationId (depth $depth)")
        val notes = mutableListOf<String>()
        for (chunk in chunks) {
            val reply = try {
                askOnce(conversationId, summaryPrompt(chunk), DISTIL_SYSTEM_PROMPT)
            } catch (e: Exception) {
                if (e is CancellationException || !isInputTooLong(e)) throw e
                if (halved) {
                    Log.w(TAG, "Episodic distillation input still too long at half budget for $conversationId")
                    recordFailure(conversationId)
                    return Reply.Halted(Step.Failed)
                }
                Log.w(TAG, "Episodic distillation input too long for $conversationId; retrying at half budget")
                return fitTranscript(conversationId, lines, sentenceRange, depth, halved = true)
            }
            when (reply) {
                is Reply.Halted -> return reply
                is Reply.Text -> {
                    // A chunk with no facts contributes nothing; the run fails only if every chunk is blank.
                    notes += reply.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                }
            }
        }
        if (notes.isEmpty()) {
            Log.w(TAG, "Episodic distillation found no facts in any chunk for $conversationId")
            recordFailure(conversationId)
            return Reply.Halted(Step.Failed)
        }
        if (notes.joinToString("\n").length >= whole.length) {
            Log.w(TAG, "Episodic distillation summaries did not shrink the transcript for $conversationId")
            recordFailure(conversationId)
            return Reply.Halted(Step.Failed)
        }
        return fitTranscript(conversationId, notes, sentenceRange, depth + 1, halved)
    }

    /**
     * The final distillation call. If the engine reports the input too long, the transcript is condensed at half the budget
     * and the call is retried once; a second overflow fails the run (#2555).
     */
    private suspend fun distillOnce(
        conversationId: String,
        turnLines: List<String>,
        sentenceRange: String,
        distilInput: String,
    ): Reply {
        try {
            return askOnce(conversationId, distilPrompt(sentenceRange, distilInput), DISTIL_SYSTEM_PROMPT)
        } catch (e: Exception) {
            if (e is CancellationException || !isInputTooLong(e)) throw e
        }
        Log.w(TAG, "Episodic distillation input too long for $conversationId; retrying at half budget")
        val halved = when (val reply = fitTranscript(conversationId, turnLines, sentenceRange, halved = true)) {
            is Reply.Halted -> return reply
            is Reply.Text -> reply.text
        }
        return try {
            askOnce(conversationId, distilPrompt(sentenceRange, halved), DISTIL_SYSTEM_PROMPT)
        } catch (e: Exception) {
            if (e is CancellationException || !isInputTooLong(e)) throw e
            Log.w(TAG, "Episodic distillation input still too long at half budget for $conversationId")
            recordFailure(conversationId)
            Reply.Halted(Step.Failed)
        }
    }

    /** One isolated one-shot call, with the engine outcome mapped to a [Reply]. */
    private suspend fun askOnce(conversationId: String, prompt: String, systemPrompt: String): Reply {
        // Read before and after the call: the engine may be loading before it, or be released after it.
        if (inferenceEngine.canGetNumbersWrong) checkNumbers = true
        val outcome = withTimeoutOrNull(ONE_SHOT_TIMEOUT_MS) {
            inferenceEngine.generateOnceOutcome(prompt, systemPrompt = systemPrompt, thinkingEnabled = false)
        }
        if (inferenceEngine.canGetNumbersWrong) checkNumbers = true
        if (outcome == null) {
            // Nothing is dropped: the chat stays eligible, and the run counts toward MAX_FAILED_ATTEMPTS.
            Log.w(TAG, "Episodic distillation call exceeded ${ONE_SHOT_TIMEOUT_MS / 1000}s for $conversationId")
            recordFailure(conversationId)
            return Reply.Halted(Step.Failed)
        }
        return when (outcome) {
            is OneShotOutcome.Completed -> Reply.Text(outcome.text)
            OneShotOutcome.TimedOut -> {
                Log.w(TAG, "Episodic distillation timed out for $conversationId")
                recordFailure(conversationId)
                Reply.Halted(Step.Failed)
            }
            OneShotOutcome.Busy, OneShotOutcome.NotReady, OneShotOutcome.ServiceRefused, OneShotOutcome.Stopped -> {
                Log.i(TAG, "Episodic distillation deferred for $conversationId: engine ${outcome.javaClass.simpleName}")
                Reply.Halted(Step.Deferred)
            }
        }
    }

    /**
     * Records that a finished run produced nothing to store, so the sweep stops retrying this chat (#2499). Only blank or
     * unparseable output reaches here. Busy, not-ready, timed-out and cancelled runs stay eligible.
     */
    private suspend fun markAttempted(conversationId: String, messages: List<MessageEntity>, distilledAt: Long) {
        // The messages first: if the app dies in between, the chat is only tried again (#1828).
        messages.map { it.id }.chunked(MARK_CHUNK).forEach { messageDao.markDistilled(it, distilledAt) }
        conversationDao.updateLastDistilledAt(conversationId, distilledAt)
    }

    private fun recordFailure(conversationId: String) {
        failedRuns.merge(conversationId, 1, Int::plus)
    }

    /** A memory is permanent, so a sentence with a number that the user did not write in [userTurns] is not stored (#3299). */
    private fun dropUnknownNumbers(sentences: List<String>, userTurns: List<MessageEntity>): List<String> {
        val known = userTurns.flatMapTo(mutableSetOf()) { SummaryNumbers.inText(it.content) }
        val kept = sentences.filter { known.containsAll(SummaryNumbers.inText(it)) }
        if (kept.size < sentences.size) {
            Log.i(TAG, "Episodic distillation dropped ${sentences.size - kept.size} sentences with a number that is not in the chat")
        }
        return kept
    }

    private fun tokenize(text: String): Set<String> = words(text).filter { it !in STOP_WORDS }.toSet()

    private fun words(text: String): Sequence<String> = WORD.findAll(text.lowercase()).map { it.value.trim('\'', '-') }

    private fun isGroundedInTranscript(sentence: String, transcriptTokens: Set<String>): Boolean =
        sharesEnough(tokenize(sentence), transcriptTokens)

    private fun sharesEnough(sentenceTokens: Set<String>, transcriptTokens: Set<String>): Boolean {
        if (transcriptTokens.isEmpty()) return false
        if (sentenceTokens.isEmpty()) return false
        val overlap = sentenceTokens.count { it in transcriptTokens }
        val requiredOverlap = maxOf(
            MIN_GROUNDED_TOKEN_OVERLAP,
            kotlin.math.ceil(sentenceTokens.size * 0.3).toInt(),
        )
        return overlap >= requiredOverlap
    }

    /**
     * The same check with "partner's" as "partner" and "allergic" as "allergy", for a sentence that fails it word for word (#3307).
     * Looser words must not let in a wrong version of what the user said. So a message about "my partner" counts only for a sentence
     * that names the partner, a message with "I don't" counts only for a sentence with a negation, and such a sentence needs a
     * negation in a message that it shares a word with. After "I don't eat", the "does not" of "does not eat" is no
     * word to look for. "I don't have any eggs" is no such message, because the user did not say "eat".
     */
    private fun isGroundedInOtherForms(sentence: String, saidByUser: List<String>): Boolean {
        val plain = sentence.replace('\u2019', '\'')
        val tokens = baseForms(plain)
        val negated = NEGATION.containsMatchIn(plain)
        val sources = saidByUser.filter { said ->
            baseForms(said).any { it in tokens } && (negated || !SAID_NOT.containsMatchIn(said)) &&
                OWNED.findAll(said).all { owned -> baseForms(owned.groupValues[1]).let { it.isEmpty() || it.any(tokens::contains) } }
        }
        val said = sources.flatMapTo(mutableSetOf(), ::baseForms)
        if (!negated) return sharesEnough(tokens, said)
        val withoutNot = tokens.filterNotTo(mutableSetOf()) { it in DOES || NEGATION.containsMatchIn(it) }
        val denied = DENIED.find(plain)?.let { baseForms(it.groupValues[1]) }.orEmpty()
        val saidSo = sources.any(SAID_NOT::containsMatchIn) && denied.any { it in said }
        return sources.any(NEGATION::containsMatchIn) &&
            (sharesEnough(tokens, said) || (saidSo && sharesEnough(withoutNot, said)))
    }

    private fun baseForms(text: String): Set<String> =
        words(text).map { word -> word.removeSuffix("'s").let { if (it in CONTRACTED) word else it } }
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .map(::baseForm)
            .toSet()

    /** Plural or third-person "-s", "-ie" and "-ic" endings only. "-ed" and "-ing" stay, to keep the check strict. */
    private fun baseForm(word: String): String {
        val single = when {
            word.length <= 3 || word.endsWith("ss") || word.endsWith("us") || word.endsWith("is") -> word
            listOf("sses", "shes", "ches", "xes").any(word::endsWith) -> word.dropLast(2)
            else -> word.removeSuffix("s")
        }
        return if ((single.length > 4 && single.endsWith("ie")) || (single.length > 6 && single.endsWith("ic"))) single.dropLast(2) + "y" else single
    }
}
