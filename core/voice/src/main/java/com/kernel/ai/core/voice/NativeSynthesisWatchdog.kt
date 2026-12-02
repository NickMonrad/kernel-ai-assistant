package com.kernel.ai.core.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeoutException

private const val NATIVE_SYNTHESIS_BASE_BUDGET_MS = 30_000L

/** Typical speech: about 150 words a minute at about 6 characters a word with its space, so about 15 characters a second (#2330). */
private const val TYPICAL_SPEECH_CHARS_PER_SECOND = 15L

/** A call may take this many times the estimated audio length before it counts as stuck: RTF up to 5 still fits (#2330). */
private const val NATIVE_SYNTHESIS_AUDIO_FACTOR = 6L

/** Absolute backstop for one call (#2257): no budget, however long the text, exceeds it. */
internal const val NATIVE_SYNTHESIS_MAX_BUDGET_MS = 180_000L

/**
 * Wall budget for one native synthesis call of [textLength] characters (#2255, #2330): the larger of the base and
 * [NATIVE_SYNTHESIS_AUDIO_FACTOR] times the audio length estimated at [TYPICAL_SPEECH_CHARS_PER_SECOND], capped at
 * [NATIVE_SYNTHESIS_MAX_BUDGET_MS]. Native Piper gives no progress callbacks, so audio length is the only progress proxy.
 */
internal fun nativeSynthesisBudgetMs(textLength: Int): Long {
    val estimatedAudioMs = textLength * 1_000L / TYPICAL_SPEECH_CHARS_PER_SECOND
    return maxOf(NATIVE_SYNTHESIS_BASE_BUDGET_MS, NATIVE_SYNTHESIS_AUDIO_FACTOR * estimatedAudioMs)
        .coerceAtMost(NATIVE_SYNTHESIS_MAX_BUDGET_MS)
}

/**
 * The native calls of one engine instance that outlived their budget and may still be running (#2330). A timed-out call
 * ends only its reply. The next call on the same instance waits here for it, so two calls never run inside one instance.
 * A call still running at the cap is a stuck engine.
 */
internal class NativeCallSlot {
    @Volatile private var stalled: StalledCall? = null

    /** Records a call that timed out or was cancelled while still running. */
    internal fun stall(startedNs: Long, done: CompletableDeferred<*>) {
        stalled = StalledCall(startedNs, done)
    }

    /** True when no earlier call is still running here, or it returns before [capMs] from its start. */
    suspend fun awaitStalled(capMs: Long): Boolean {
        val call = stalled ?: return true
        if (!call.done.isCompleted) {
            val remainingMs = capMs - (System.nanoTime() - call.startedNs) / 1_000_000L
            withTimeoutOrNull(remainingMs) { call.done.join() }
        }
        val returned = call.done.isCompleted
        if (returned && stalled === call) stalled = null
        return returned
    }

    private class StalledCall(val startedNs: Long, val done: CompletableDeferred<*>)
}

/**
 * Runs a native call (Kokoro, Sherpa/Piper, Inflect) that a coroutine cannot cancel. The call runs on its own daemon
 * thread, so a call that never returns keeps only that thread blocked (#2257).
 *
 * - Past [budgetMs] the caller gets a [TimeoutException]. Without [slot], [onStuck] runs first, once, so the owner can
 *   mark its engine as stuck. With [slot], the call is recorded there instead: it ends only this reply, and a later call
 *   on the instance waits for it up to [capMs]. [onStuck] then runs only if the call is still running at that cap (#2330).
 * - A caller cancelled mid-call, when [awaitNativeOnCancel] is set, keeps waiting for the call up to the remaining
 *   budget before it rethrows. The caller's locks then cover the native call that still runs; [onStuck] runs if the
 *   call is still running at that point. Callers that hold no lock pass false and rethrow at once.
 * - An error thrown by the call propagates unchanged.
 */
internal suspend fun <T> withNativeSynthesisWatchdog(
    engine: String,
    budgetMs: Long,
    onStuck: () -> Unit = {},
    awaitNativeOnCancel: Boolean = true,
    slot: NativeCallSlot? = null,
    capMs: Long = NATIVE_SYNTHESIS_MAX_BUDGET_MS,
    synthesize: () -> T,
): T {
    if (slot != null && !slot.awaitStalled(capMs)) {
        onStuck()
        throw TimeoutException("$engine native synthesis is still running from an earlier call")
    }
    val startedNs = System.nanoTime()
    val result = startNativeCall(engine, synthesize)
    val finished = try {
        withTimeoutOrNull(budgetMs) { Finished(result.await()) }
    } catch (cancelled: CancellationException) {
        if (awaitNativeOnCancel) {
            val remainingMs = budgetMs - (System.nanoTime() - startedNs) / 1_000_000L
            withContext(NonCancellable) { withTimeoutOrNull(remainingMs) { result.join() } }
            if (!result.isCompleted) onStuck()
        }
        if (slot != null && !result.isCompleted) slot.stall(startedNs, result)
        throw cancelled
    }
    if (finished != null) return finished.value
    val timeout = TimeoutException("$engine native synthesis did not finish within ${budgetMs}ms")
    if (slot != null) {
        slot.stall(startedNs, result)
        throw timeout
    }
    onStuck()
    throw timeout
}

/** [withNativeSynthesisWatchdog] for callers that cannot suspend (phonemizer, constructors, measurement loops). */
internal fun <T> withNativeSynthesisWatchdogBlocking(
    engine: String,
    budgetMs: Long,
    onStuck: () -> Unit = {},
    synthesize: () -> T,
): T = runBlocking { withNativeSynthesisWatchdog(engine, budgetMs, onStuck, synthesize = synthesize) }

private fun <T> startNativeCall(engine: String, synthesize: () -> T): CompletableDeferred<T> {
    val result = CompletableDeferred<T>()
    Thread {
        try {
            result.complete(synthesize())
        } catch (error: Throwable) {
            result.completeExceptionally(error)
        }
    }.apply {
        isDaemon = true
        name = "native-synthesis-${engine.lowercase()}"
    }.start()
    return result
}

/** Wraps a value that may be null, so a timed wait can tell "finished with null" from "timed out". */
private class Finished<T>(val value: T)
