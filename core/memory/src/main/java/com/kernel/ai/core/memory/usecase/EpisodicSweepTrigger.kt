package com.kernel.ai.core.memory.usecase

import android.util.Log
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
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
    /** The app was left and the model is about to be freed (#3264). The rest waits until the model is loaded and idle again. */
    ReleaseDue,
    /** The battery run cap for this catch-up was reached and untried chats remain. The catch-up stays owed (#3069). */
    CapReached,
}

/** One batch's outcome: the runs the engine was asked to generate, the explicit result, and the chats still waiting. */
data class CatchUpBatch(val generated: Int, val result: CatchUpResult, val waiting: Int)

/**
 * What one catch-up keeps across its batches, and across the sweeps a user action or a plug-in starts again (#3069).
 * [tried] holds the chats this catch-up tried, settled or failed, so each is tried once. [runs] counts the runs the engine
 * was asked to generate, for the battery cap. Both clear together, when the sweep gate closes.
 */
class CatchUpState {
    val tried: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    val runs = AtomicInteger(0)

    fun clear() {
        tried.clear()
        runs.set(0)
    }
}

/** Log line when the battery cap ends a catch-up early (#3069). */
fun capStoppedLine(cap: Int, waiting: Int): String =
    "Episodic sweep stopped at the battery cap of $cap runs: $waiting chats wait for the next catch-up"

/**
 * Runs catch-up batches back to back until a batch returns [CatchUpResult.CaughtUp] or [CatchUpResult.CapReached] (#3069).
 * After any other result the loop waits [pauseMs] of idle.
 *
 * [running] is true only while a batch runs, so the pauses do not count as the sweep's own generation.
 * [maxRuns] is read before each batch: null means no cap, otherwise the catch-up stops once [state] has counted that many
 * runs. The count lives in [state], so a restart does not give the catch-up a new cap. A cancelled batch throws and ends the loop.
 *
 * @return [CatchUpResult.CaughtUp] when every chat was tried, or [CatchUpResult.CapReached] when the cap stopped it.
 */
suspend fun sweepUntilCaughtUp(
    state: CatchUpState,
    maxRuns: suspend () -> Int?,
    pauseMs: Long = EPISODIC_SWEEP_IDLE_MS,
    running: (Boolean) -> Unit,
    batch: suspend (runBudget: Int?) -> CatchUpBatch,
): CatchUpResult {
    while (true) {
        val cap = maxRuns()
        // Never negative: a catch-up that ran more than the cap while charging is simply out of budget.
        val budget = cap?.let { maxOf(0, it - state.runs.get()) }
        running(true)
        val result = try {
            batch(budget)
        } finally {
            running(false)
        }
        state.runs.addAndGet(result.generated)
        when (result.result) {
            CatchUpResult.CaughtUp -> return CatchUpResult.CaughtUp
            CatchUpResult.CapReached -> {
                CatchUpLog.sink(capStoppedLine(cap ?: 0, result.waiting))
                return CatchUpResult.CapReached
            }
            CatchUpResult.MoreToDo, CatchUpResult.Deferred, CatchUpResult.ReleaseDue -> delay(pauseMs)
        }
    }
}

/** Log line for a close that skipped its summary because the phone is hot (#3069). Holds the chat id and heat level only. */
fun summarySkippedForHeatLine(conversationId: String, heatLevel: String): String =
    "Summary skipped for chat $conversationId: heat $heatLevel. The catch-up run makes it once the phone cools"

/** What starts or re-arms a catch-up in [launchIdleSweep] (#3069). */
private sealed interface SweepEvent {
    data object GateOpened : SweepEvent
    data object GateClosed : SweepEvent
    data object UserAction : SweepEvent
    data object PluggedIn : SweepEvent
}

/**
 * Runs [sweep] once [gate] has stayed open for [idleMs] (#2499). [sweep] returns true when the catch-up is finished, and
 * false when it stopped at the battery cap, so it is still owed (#3069).
 *
 * A catch-up is owed from the moment the gate opens until a sweep finishes. A cancelled or capped sweep leaves it owed.
 * While owed and the gate is open, a user action (a mic tap, voice submit or typed send) or a plug-in starts it again after
 * [idleMs]. Closing the gate cancels a running sweep, because `collectLatest` cancels the previous block. A finished
 * catch-up is not re-run by chat activity. Nothing listens to [charging] unless a catch-up is owed. A sweep failure is
 * logged and ends the debt. Cancellation propagates. A sweep's own generation never counts as user activity.
 */
fun launchIdleSweep(
    scope: CoroutineScope,
    gate: Flow<Boolean>,
    userActions: Flow<Unit>,
    charging: Flow<Boolean> = emptyFlow(),
    idleMs: Long = EPISODIC_SWEEP_IDLE_MS,
    sweep: suspend () -> Boolean,
): Job = scope.launch {
    var gateOpen = false
    val owed = MutableStateFlow(false)
    // Subscribed only while a catch-up is owed, so the plug-in listener is idle otherwise.
    val pluggedIn: Flow<SweepEvent> = owed.flatMapLatest { isOwed ->
        if (isOwed) charging.distinctUntilChanged().filter { it }.map { SweepEvent.PluggedIn } else emptyFlow()
    }
    val events = merge(
        gate.distinctUntilChanged().onEach {
            gateOpen = it
            if (it) owed.value = true
            Log.d(SWEEP_TAG, "Episodic sweep gate ${if (it) "open" else "closed"}")
        }.map { if (it) SweepEvent.GateOpened else SweepEvent.GateClosed },
        userActions.map { SweepEvent.UserAction },
        pluggedIn,
    )
    events.collectLatest { event ->
        // Only an open gate with a catch-up owed starts a run. A closed gate just cancels the running one above.
        if (event == SweepEvent.GateClosed || !gateOpen || !owed.value) return@collectLatest
        delay(idleMs)
        Log.d(SWEEP_TAG, "Episodic sweep starting after idle")
        try {
            owed.value = !sweep()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            owed.value = false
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
