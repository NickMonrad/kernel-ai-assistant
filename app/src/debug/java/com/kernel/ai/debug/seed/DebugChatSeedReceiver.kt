package com.kernel.ai.debug.seed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Debug-only synthetic chat seeder (#2878). DUMP-gated, so only adb shell can send it. Actions:
 *
 *  - SEED: `--ei chats 40 --ei turns 6 --ei seed 7 --es topic similar|mixed` (chats 1..200, turns 1..50, seed default 1,
 *    topic default similar). Replies "started" at once; the seeding runs in the background. Logcat line
 *    `debug_chat_seed done ... complete=true` means every seeded message has its embedding. Otherwise
 *    `complete=false` with the missing count.
 *  - CLEAR: deletes only chats created by SEED, with their messages, embeddings and episodic memories.
 *  - STATUS: replies with counts as JSON in the result data, and logs them.
 *
 * Example (see .docs/agents/debugging.md):
 *   adb -s <serial> shell am broadcast -n ai.jandal.assistant.debug/com.kernel.ai.debug.seed.DebugChatSeedReceiver \
 *     -a com.kernel.ai.debug.action.SEED_DEBUG_CHATS --ei chats 40 --ei turns 6 --ei seed 7 --es topic similar
 */
class DebugChatSeedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        when (intent.action) {
            ACTION_SEED -> startSeed(app, intent, pending)
            ACTION_CLEAR -> startClear(app, pending)
            ACTION_STATUS -> runStatus(app, pending)
            else -> finish(pending, RESULT_ERROR, "unknown_action")
        }
    }

    private fun startSeed(app: Context, intent: Intent, pending: PendingResult) {
        val request = try {
            parseSeedRequest(intent)
        } catch (error: IllegalArgumentException) {
            finish(pending, RESULT_ERROR, "invalid: ${error.message}")
            return
        }
        if (!running.compareAndSet(false, true)) {
            finish(pending, RESULT_ERROR, "busy")
            return
        }
        finish(
            pending,
            RESULT_OK,
            "started chats=${request.chats} turns=${request.turnsPerChat} seed=${request.seed} topic=${request.topic.wire}",
        )
        scope.launch {
            try {
                val report = seederFor(app).seed(request) { Log.i(TAG, it) }
                val missing = report.missingMessageIds.size
                Log.i(
                    TAG,
                    "debug_chat_seed done chats=${report.chats} messages=${report.messages} " +
                        "embedded=${report.embedded} missing=$missing complete=${report.complete}",
                )
            } catch (error: Exception) {
                Log.e(TAG, "debug_chat_seed failed", error)
            } finally {
                running.set(false)
            }
        }
    }

    private fun startClear(app: Context, pending: PendingResult) {
        if (!running.compareAndSet(false, true)) {
            finish(pending, RESULT_ERROR, "busy")
            return
        }
        finish(pending, RESULT_OK, "started")
        scope.launch {
            try {
                val report = seederFor(app).clear()
                Log.i(
                    TAG,
                    "debug_chat_seed clear done chats=${report.chatsDeleted} episodic=${report.episodicDeleted}",
                )
            } catch (error: Exception) {
                Log.e(TAG, "debug_chat_seed clear failed", error)
            } finally {
                running.set(false)
            }
        }
    }

    private fun runStatus(app: Context, pending: PendingResult) {
        scope.launch {
            try {
                val json = seederFor(app).status().toJson().toString()
                Log.i(TAG, "debug_chat_seed status $json")
                finish(pending, RESULT_OK, json)
            } catch (error: Exception) {
                Log.e(TAG, "debug_chat_seed status failed", error)
                finish(pending, RESULT_ERROR, "status_failed")
            }
        }
    }

    private fun seederFor(app: Context): DebugChatSeeder {
        val entryPoint = EntryPointAccessors.fromApplication(app, DebugChatSeedEntryPoint::class.java)
        return DebugChatSeeder(
            RoomSeedStore(
                db = entryPoint.database(),
                conversations = entryPoint.conversations(),
                rag = entryPoint.rag(),
                memory = entryPoint.memory(),
            ),
        )
    }

    private fun parseSeedRequest(intent: Intent): SeedRequest {
        val topicRaw = intent.getStringExtra(EXTRA_TOPIC)
        val topic = if (topicRaw == null) SeedTopic.SIMILAR else {
            SeedTopic.parse(topicRaw) ?: throw IllegalArgumentException("topic must be similar or mixed, got $topicRaw")
        }
        return SeedRequest(
            chats = intent.getIntExtra(EXTRA_CHATS, DebugChatSeedPlan.DEFAULT_CHATS),
            turnsPerChat = intent.getIntExtra(EXTRA_TURNS, DebugChatSeedPlan.DEFAULT_TURNS),
            seed = intent.getLongExtra(EXTRA_SEED, DebugChatSeedPlan.DEFAULT_SEED),
            topic = topic,
        )
    }

    private fun finish(pending: PendingResult, code: Int, data: String) {
        pending.setResultCode(code)
        pending.setResultData(data)
        pending.finish()
    }

    companion object {
        const val ACTION_SEED = "com.kernel.ai.debug.action.SEED_DEBUG_CHATS"
        const val ACTION_CLEAR = "com.kernel.ai.debug.action.CLEAR_DEBUG_CHATS"
        const val ACTION_STATUS = "com.kernel.ai.debug.action.STATUS_DEBUG_CHATS"
        const val EXTRA_CHATS = "chats"
        const val EXTRA_TURNS = "turns"
        const val EXTRA_SEED = "seed"
        const val EXTRA_TOPIC = "topic"
        private const val TAG = "KernelAI"
        private const val RESULT_OK = 0
        private const val RESULT_ERROR = 1

        private val running = AtomicBoolean(false)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun SeedStatus.toJson(): JSONObject = JSONObject()
            .put("seeded_chats", seededChats)
            .put("all_chats", allChats)
            .put("seeded_messages", seededMessages)
            .put("seeded_messages_with_embedding", seededMessagesEmbedded)
            .put("seeded_messages_without_embedding", seededMessagesWithoutEmbedding)
            .put("all_messages", allMessages)
            .put("all_messages_with_embedding", allMessagesEmbedded)
            .put("all_messages_without_embedding", allMessagesWithoutEmbedding)
            .put("episodic_rows", episodicRows)
            .put("seeded_episodic_rows", seededEpisodicRows)
            .put("core_rows", coreRows)
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface DebugChatSeedEntryPoint {
    fun database(): KernelDatabase
    fun conversations(): ConversationRepository
    fun rag(): RagRepository
    fun memory(): MemoryRepository
}
