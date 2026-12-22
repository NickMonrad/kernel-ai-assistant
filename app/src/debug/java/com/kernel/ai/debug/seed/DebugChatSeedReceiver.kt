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
 *  - SEED: `--ei chats 40 --ei turns 6 --ei seed 7 --es topic similar|mixed|competing` (chats 1..200, turns 1..50,
 *    seed default 1, topic default similar). Integers must be `--ei`; a wrong extra type is an error, not a default.
 *    Refused with `seeded_chats_exist` when seeded chats are already present (run CLEAR first). Otherwise replies
 *    "started" and seeds in the background. Logcat line `debug_chat_seed done ... complete=true` means every seeded
 *    message has a Room embedding row. Ready only when that line says complete=true AND seeded_chats equals the
 *    number asked for. Keep Jandal in the foreground until `done`: a kill stops the run; then CLEAR and SEED again.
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
            SeedArgs.parse { key -> readExtra(intent, key) }
        } catch (error: IllegalArgumentException) {
            finish(pending, RESULT_ERROR, "invalid: ${error.message}")
            return
        }
        if (!running.compareAndSet(false, true)) {
            finish(pending, RESULT_ERROR, "busy")
            return
        }
        scope.launch {
            var replied = false
            fun reply(code: Int, data: String) {
                if (replied) return
                replied = true
                finish(pending, code, data)
            }
            try {
                val seeder = seederFor(app)
                val existing = seeder.seededChatCount()
                if (existing > 0) {
                    reply(RESULT_ERROR, "seeded_chats_exist=$existing: run CLEAR before SEED")
                    return@launch
                }
                reply(
                    RESULT_OK,
                    "started chats=${request.chats} turns=${request.turnsPerChat} seed=${request.seed} topic=${request.topic.wire}",
                )
                val report = seeder.seed(request) { Log.i(TAG, it) }
                Log.i(
                    TAG,
                    "debug_chat_seed done chats=${report.chats} messages=${report.messages} " +
                        "embedded=${report.embedded} missing=${report.missingMessageIds.size} complete=${report.complete}",
                )
            } catch (error: Exception) {
                Log.e(TAG, "debug_chat_seed failed", error)
                reply(RESULT_ERROR, "failed: ${error.message}")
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

    /** Raw extra for [key]: Int for --ei, Long for --el, String for --es. Typed so SeedArgs can reject a wrong type. */
    @Suppress("DEPRECATION") // Bundle.get(key) is the only way to read an extra's runtime type; SeedArgs checks it.
    private fun readExtra(intent: Intent, key: String): Any? = intent.extras?.get(key)

    private fun finish(pending: PendingResult, code: Int, data: String) {
        pending.setResultCode(code)
        pending.setResultData(data)
        pending.finish()
    }

    companion object {
        const val ACTION_SEED = "com.kernel.ai.debug.action.SEED_DEBUG_CHATS"
        const val ACTION_CLEAR = "com.kernel.ai.debug.action.CLEAR_DEBUG_CHATS"
        const val ACTION_STATUS = "com.kernel.ai.debug.action.STATUS_DEBUG_CHATS"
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
