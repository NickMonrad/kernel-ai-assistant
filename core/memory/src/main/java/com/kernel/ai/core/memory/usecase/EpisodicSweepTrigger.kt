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

/**
 * Runs one sweep batch, then another after [pauseMs] of idle, for as long as a batch fills its cap (#3069).
 *
 * A sweep ends when its batch is capped, so without this a backlog larger than the cap waits for the gate to close and
 * reopen. The gate stays open for hours on a cool, idle phone, so the rest of the backlog would wait for good. Closing the
 * gate or a user action cancels the loop, as it cancels a sweep.
 *
 * [batch] returns the number of runs it asked the engine to generate. A batch under [cap] ends the loop.
 */
suspend fun sweepUntilCaughtUp(
    cap: Int,
    pauseMs: Long = EPISODIC_SWEEP_IDLE_MS,
    batch: suspend () -> Int,
) {
    while (batch() >= cap) delay(pauseMs)
}

/** Log line for a close that skipped its summary because the phone is hot (#3069). Holds the chat id and heat level only. */
fun summarySkippedForHeatLine(conversationId: String, heatLevel: String): String =
    "Summary skipped for chat $conversationId: heat $heatLevel. The catch-up run makes it once the phone cools"

/**
 * Runs [sweep] once [gate] has stayed open for [idleMs] (#2499). Closing the gate cancels a running sweep, because
 * `collectLatest` cancels the previous block. Each [userActions] emission also closes the gate for one instant, so a
 * mic tap, voice submit or typed send cancels the sweep at once. The cancelled chat stays eligible for a later window.
 *
 * A gate that stays open does not restart the sweep. Only a fresh open does, so a sweep's own generation never re-arms it.
 * A sweep failure is logged and does not end the trigger. Cancellation propagates.
 */
fun launchIdleSweep(
    scope: CoroutineScope,
    gate: Flow<Boolean>,
    userActions: Flow<Unit>,
    idleMs: Long = EPISODIC_SWEEP_IDLE_MS,
    sweep: suspend () -> Unit,
): Job = scope.launch {
    val closedByUser = userActions.map { false }
    merge(gate.distinctUntilChanged().onEach { Log.d(SWEEP_TAG, "Episodic sweep gate ${if (it) "open" else "closed"}") }, closedByUser)
        .collectLatest { open ->
        if (!open) return@collectLatest
        delay(idleMs)
        Log.d(SWEEP_TAG, "Episodic sweep starting after idle")
        try {
            sweep()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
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
