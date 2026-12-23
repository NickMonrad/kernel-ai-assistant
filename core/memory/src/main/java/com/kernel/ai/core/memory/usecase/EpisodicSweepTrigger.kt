package com.kernel.ai.core.memory.usecase

import android.util.Log
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** How long the gate must stay open before the episodic sweep runs (#2499). */
const val EPISODIC_SWEEP_IDLE_MS = 20_000L

/** Runs one catch-up may make while the phone is unplugged, so a backlog does not drain the battery (#3069). Charging has no cap. */
const val EPISODIC_SWEEP_UNPLUGGED_RUNS = 12

/** Battery temperature in °C at or above which the sweep is skipped (device heat rule, #2499). */
const val EPISODIC_SWEEP_MAX_BATTERY_C = 42.0

private const val SWEEP_TAG = "KernelAI"

/**
 * Why a sweep may not start now, or null when it may (#2499, #3069). The engine must be ready and not running a user
 * generation. The app must be in the background, or no chat screen may be open. The device must not be hot and Battery
 * Saver must be off. A null [batteryTempC] (unknown) does not block the sweep.
 *
 * [thermalSevere] is true at thermal status SEVERE or above (#2324), and the sweep waits until the phone cools.
 *
 * [userGenerating] must exclude the sweep's own generation, or the sweep would close its own gate and re-arm itself.
 *
 * The reason is a fixed phrase with no numbers or content, so the log shows why the catch-up is held.
 */
fun episodicSweepBlockReason(
    engineReady: Boolean,
    userGenerating: Boolean,
    appInBackground: Boolean,
    chatOpen: Boolean,
    batteryTempC: Double?,
    batterySaver: Boolean,
    thermalSevere: Boolean = false,
): String? = when {
    !engineReady -> "engine not ready"
    userGenerating -> "a reply is being generated"
    batterySaver -> "Battery Saver is on"
    thermalSevere -> "phone is at SEVERE heat or above"
    batteryTempC != null && batteryTempC >= EPISODIC_SWEEP_MAX_BATTERY_C -> "battery is at or above 42 C"
    !(appInBackground || !chatOpen) -> "a chat is open in the foreground"
    else -> null
}

/** Whether a sweep may start now (#2499). See [episodicSweepBlockReason]. */
fun episodicSweepAllowed(
    engineReady: Boolean,
    userGenerating: Boolean,
    appInBackground: Boolean,
    chatOpen: Boolean,
    batteryTempC: Double?,
    batterySaver: Boolean,
    thermalSevere: Boolean = false,
): Boolean = episodicSweepBlockReason(
    engineReady = engineReady,
    userGenerating = userGenerating,
    appInBackground = appInBackground,
    chatOpen = chatOpen,
    batteryTempC = batteryTempC,
    batterySaver = batterySaver,
    thermalSevere = thermalSevere,
) == null

/** Where catch-up log lines go. The app logs them under the KernelAI tag, so Export logs carry them (#3069). Tests replace it. */
object CatchUpLog {
    var sink: (String) -> Unit = { Log.i(SWEEP_TAG, it) }
}

/** What one catch-up batch ended with (#3069). */
enum class CatchUpResult {
    /** Every eligible chat was tried in this catch-up. The catch-up is finished. */
    CaughtUp,
    /** The batch run limit was reached and untried chats remain. Another batch follows after the idle pause. */
    MoreToDo,
    /** The engine was busy, not ready or refused a run. The next batch follows after the idle pause. */
    Deferred,
    /** The run cap for this catch-up (battery rule) was reached and untried chats remain. The rest waits for the next catch-up. */
    CapReached,
}

/** One batch's outcome: the runs the engine was asked to generate, the explicit result, and the chats still waiting. */
data class CatchUpBatch(val generated: Int, val result: CatchUpResult, val waiting: Int)

/** Log line when the battery cap ends a catch-up early (#3069). */
fun capStoppedLine(cap: Int, waiting: Int): String =
    "Episodic sweep stopped at the battery cap of $cap runs: $waiting chats wait for the next catch-up"

/**
 * Runs catch-up batches back to back until a batch returns [CatchUpResult.CaughtUp] or [CatchUpResult.CapReached] (#3069).
 * After a [CatchUpResult.MoreToDo] or [CatchUpResult.Deferred] batch the loop waits [pauseMs] of idle.
 *
 * [running] is true only while a batch runs, so the pauses do not count as the sweep's own generation.
 * [maxRuns] is read before each batch: null means no cap, otherwise the catch-up stops at that many runs in total.
 * A cancelled batch throws, which ends the loop, as the gate or a user action cancels the sweep.
 *
 * @return the runs the engine was asked to generate across the catch-up.
 */
suspend fun sweepUntilCaughtUp(
    maxRuns: suspend () -> Int?,
    pauseMs: Long = EPISODIC_SWEEP_IDLE_MS,
    running: (Boolean) -> Unit,
    batch: suspend (runBudget: Int?) -> CatchUpBatch,
): Int {
    var total = 0
    while (true) {
        val cap = maxRuns()
        running(true)
        val result = try {
            batch(cap?.let { it - total })
        } finally {
            running(false)
        }
        total += result.generated
        when (result.result) {
            CatchUpResult.CaughtUp -> return total
            CatchUpResult.CapReached -> {
                CatchUpLog.sink(capStoppedLine(cap ?: total, result.waiting))
                return total
            }
            CatchUpResult.MoreToDo, CatchUpResult.Deferred -> delay(pauseMs)
        }
    }
}

/** Log line for a close that skipped its summary because the phone is hot (#3069). Holds the chat id and heat level only. */
fun summarySkippedForHeatLine(conversationId: String, heatLevel: String): String =
    "Summary skipped for chat $conversationId: heat $heatLevel. The catch-up run makes it once the phone cools"

/**
 * Runs [sweep] once [gate] has stayed open for [idleMs] (#2499). Closing the gate cancels a running sweep, because
 * `collectLatest` cancels the previous block. A mic tap, voice submit or typed send (a [userActions] emission) cancels
 * the sweep at once too.
 *
 * A catch-up is owed from the moment the gate opens until a sweep finishes. A cancelled sweep, whether by the gate or by
 * a user action, leaves it owed, so a user action with the gate still open starts it again after [idleMs] (#3069).
 * A user action with nothing owed does nothing, so a finished catch-up is not re-run by chat activity. A sweep's own
 * generation never counts as user activity. A sweep failure is logged and ends the debt. Cancellation propagates.
 */
fun launchIdleSweep(
    scope: CoroutineScope,
    gate: Flow<Boolean>,
    userActions: Flow<Unit>,
    idleMs: Long = EPISODIC_SWEEP_IDLE_MS,
    sweep: suspend () -> Unit,
): Job = scope.launch {
    var gateOpen = false
    var owed = false
    val events = merge(
        gate.distinctUntilChanged().onEach {
            gateOpen = it
            if (it) owed = true
            Log.d(SWEEP_TAG, "Episodic sweep gate ${if (it) "open" else "closed"}")
        }.map { it as Boolean? },
        userActions.map { null },
    )
    events.collectLatest { event ->
        // A gate open starts a catch-up. A user action restarts only one that is still owed with the gate open.
        val run = gateOpen && (event == true || (event == null && owed))
        if (!run) return@collectLatest
        delay(idleMs)
        Log.d(SWEEP_TAG, "Episodic sweep starting after idle")
        try {
            sweep()
            owed = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            owed = false
            Log.w(SWEEP_TAG, "Episodic sweep failed: ${e.message}")
        }
    }
}

/**
 * Tracks what the sweep must stay clear of: open chat screens and user actions (#2499). ChatViewModel reports its
 * lifecycle, conversation and user actions here.
 */
object EpisodicSweepActivity {

    /** Open chat screens, keyed by owner, with the conversation each shows (null until it exists). */
    private val openChats = MutableStateFlow<Map<Any, String?>>(emptyMap())

    /** True while any chat screen is open. */
    val chatOpen: Flow<Boolean> = openChats.map { it.isNotEmpty() }.distinctUntilChanged()

    /** Conversations shown by open chat screens. The sweep never distils these. */
    fun openConversationIds(): Set<String> = openChats.value.values.filterNotNull().toSet()

    fun chatOpened(owner: Any) = openChats.update { it + (owner to null) }

    fun chatConversation(owner: Any, conversationId: String?) =
        openChats.update { if (owner in it) it + (owner to conversationId) else it }

    fun chatClosed(owner: Any) = openChats.update { it - owner }

    private val actions = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Mic tap, voice submit or typed send. */
    val userActions: Flow<Unit> = actions.asSharedFlow()

    fun userActed() {
        actions.tryEmit(Unit)
    }
}
