package com.kernel.ai.core.memory.usecase

import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.memory.dao.ConversationDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import com.kernel.ai.core.memory.turn.isInterruptedTurnNotice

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
) {

    companion object {
        private const val TAG = "KernelAI"
        private const val MIN_TURNS = 4
        /** Chats re-distilled per sweep, so a backlog never holds the engine for long (#2499). */
        const val SWEEP_LIMIT = 3
        /** Minimum character length for a distilled sentence to be worth embedding and storing. */
        private const val MIN_SENTENCE_LENGTH = 20
        private const val MIN_GROUNDED_TOKEN_OVERLAP = 2
        private val LEADING_JUNK = Regex("""^[\s\d]+[.)]\s*|^[-•*]\s*""")

        /**
         * Skills whose results are ephemeral device/system state — distilled sentences about
         * these pollute future RAG with stale facts like "The torch is on" (#614).
         */
        private val EPHEMERAL_SKILLS = setOf(
            "run_intent", "toggle_flashlight_on", "toggle_flashlight_off",
            "get_weather", "get_system_info", "get_time", "get_date",
            "set_alarm", "set_timer", "set_volume", "set_brightness",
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
     * Distil the conversation identified by [conversationId].
     *
     * @param conversationId The conversation to distil.
     * @param lastDistilledAt Timestamp of the last distillation run, or null to distil everything.
     */
    suspend fun distil(conversationId: String, lastDistilledAt: Long?) =
        distilLock.withLock { distilOne(conversationId, lastDistilledAt) }

    /**
     * Re-distils up to [limit] chats whose distillation never completed, because it was cancelled or came back blank
     * (#2499). Those keep `lastDistilledAt` unset or older than `updatedAt`, so each sweep retries them, one at a time.
     * Skips [excludeConversationId] (the chat being closed), meal-planner chats and chats under [MIN_TURNS] messages.
     *
     * @return the number of distillations attempted.
     */
    suspend fun sweepPending(limit: Int = SWEEP_LIMIT, excludeConversationId: String? = null): Int =
        distilLock.withLock {
            var attempted = 0
            for (candidate in conversationDao.getUndistilledCandidates()) {
                if (attempted >= limit) break
                if (candidate.id == excludeConversationId) continue
                if (mealPlanSessionRepository.hasAnySessionForConversation(candidate.id)) continue
                val messageCount = messageDao.getByConversation(candidate.id)
                    .count { !isInterruptedTurnNotice(it.role, it.content) }
                if (messageCount < MIN_TURNS) continue
                attempted++
                distilOne(candidate.id, candidate.lastDistilledAt)
            }
            attempted
        }

    private suspend fun distilOne(conversationId: String, lastDistilledAt: Long?) {
        try {
            // The interrupted-reply notice is not conversation content (#2389).
            val messages = (
                if (lastDistilledAt != null) {
                    messageDao.getByConversationSince(conversationId, lastDistilledAt)
                } else {
                    messageDao.getByConversation(conversationId)
                }
                ).filterNot { isInterruptedTurnNotice(it.role, it.content) }

            if (messages.size < MIN_TURNS) {
                Log.d(TAG, "Episodic distillation skipped for $conversationId: only ${messages.size} messages (min $MIN_TURNS)")
                return
            }

            // Drop device-action assistant turns: they carry ephemeral device state ("Torch
            // enabled") that would be misleading as a memory (#614).
            val nonEphemeral = messages.filterNot { m ->
                m.role == "assistant" && m.toolCallJson != null &&
                    runCatching { JSONObject(m.toolCallJson).getString("skillName") }.getOrNull() in EPHEMERAL_SKILLS
            }
            if (nonEphemeral.size < MIN_TURNS) {
                Log.d(TAG, "Episodic distillation skipped for $conversationId: only ${nonEphemeral.size} non-ephemeral messages (min $MIN_TURNS)")
                markAttempted(conversationId)
                return
            }

            // Only user turns feed distillation (#1823). Assistant turns, tool results and
            // tool-backed replies (Wikipedia, weather, email, ...) can state things the user never
            // said, so they stay out until #1824's explicit user-confirmation flow exists.
            val userTurns = nonEphemeral.filter { it.role == "user" }
            if (userTurns.isEmpty()) {
                Log.d(TAG, "Episodic distillation skipped for $conversationId: no user turns")
                markAttempted(conversationId)
                return
            }

            val transcript = userTurns.joinToString("\n") { "User: ${it.content}" }

            val sentenceRange = when {
                userTurns.size >= 17 -> "6–10 sentences"
                userTurns.size >= 9  -> "5–8 sentences"
                else                 -> "3–5 sentences"
            }

            val prompt = """
Summarise the key facts, preferences, and events from this conversation in $sentenceRange. Each sentence should be a standalone fact about the user's interests, preferences, or knowledge. Do not include device control commands, smart home actions, alarms, timers, or other transient device state. Output only the sentences, one per line, with no numbering or bullet points.

[CONVERSATION]
$transcript
[END CONVERSATION]
            """.trimIndent()

            // Distillation runs when the chat VM is closing. Pass its system prompt to the one-shot so
            // the summariser only sees the transcript below rather than the active chat session's
            // user profile or prior KV-cache context. generateOnce swaps and restores the config
            // without resetting the live conversation, so an open chat's reply is not cancelled (#2499).
            val response = inferenceEngine.generateOnce(
                prompt,
                systemPrompt = """
You are distilling a conversation transcript into episodic memories.
Use ONLY facts explicitly present in the transcript provided by the user.
Do NOT use any hidden system prompt, stored user profile, or prior conversation context.
Return only standalone memory sentences, one per line, with no bullets or numbering.
                """.trimIndent(),
                thinkingEnabled = false,
            )
            if (response.isBlank()) {
                Log.w(TAG, "Episodic distillation returned blank response for $conversationId")
                markAttempted(conversationId)
                return
            }

            val transcriptTokens = tokenize(transcript)
            val sentences = response.lines()
                .map { LEADING_JUNK.replace(it.trim(), "") }
                .filter { it.length >= MIN_SENTENCE_LENGTH }
                .filterNot { isEphemeralSentence(it) }
                .filter { sentence ->
                    val grounded = isGroundedInTranscript(sentence, transcriptTokens)
                    if (!grounded) {
                        Log.w(TAG, "Episodic distillation dropped ungrounded sentence: $sentence")
                    }
                    grounded
                }

            if (sentences.isEmpty()) {
                Log.w(TAG, "Episodic distillation: no sentences parsed for $conversationId")
                markAttempted(conversationId)
                return
            }

            sentences.forEach { sentence ->
                val vector = embeddingEngine.embedDocument(sentence)
                memoryRepository.addEpisodicMemory(conversationId, sentence, vector)
            }

            conversationDao.updateLastDistilledAt(conversationId, System.currentTimeMillis())
            Log.i(TAG, "Episodic distillation complete for $conversationId: ${sentences.size} memories stored")
        } catch (e: Exception) {
            Log.w(TAG, "Episodic distillation failed for $conversationId: ${e.message}")
        }
    }

    /**
     * Records that a finished run produced nothing to store, so the sweep stops retrying this chat (#2499). Only blank or
     * unparseable output reaches here. A cancelled run throws before this point and stays eligible.
     */
    private suspend fun markAttempted(conversationId: String) {
        conversationDao.updateLastDistilledAt(conversationId, System.currentTimeMillis())
    }

    private fun tokenize(text: String): Set<String> =
        Regex("[A-Za-z][A-Za-z0-9'-]{2,}")
            .findAll(text.lowercase())
            .map { it.value.trim('\'', '-') }
            .filter { it !in STOP_WORDS }
            .toSet()

    private fun isGroundedInTranscript(sentence: String, transcriptTokens: Set<String>): Boolean {
        if (transcriptTokens.isEmpty()) return false
        val sentenceTokens = tokenize(sentence)
        if (sentenceTokens.isEmpty()) return false
        val overlap = sentenceTokens.count { it in transcriptTokens }
        val requiredOverlap = maxOf(
            MIN_GROUNDED_TOKEN_OVERLAP,
            kotlin.math.ceil(sentenceTokens.size * 0.3).toInt(),
        )
        return overlap >= requiredOverlap
    }
}
