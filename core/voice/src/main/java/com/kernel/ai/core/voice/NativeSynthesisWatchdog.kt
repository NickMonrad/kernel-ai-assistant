package com.kernel.ai.core.voice

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeoutException

private const val TAG = "KernelAI"

private const val NATIVE_SYNTHESIS_BASE_BUDGET_MS = 30_000L

/** #2307's per-character allowance. The budget never drops below it, so a chunk never gets less time than before (#2330). */
private const val NATIVE_SYNTHESIS_MS_PER_CHAR = 200L

/** Conservative speaking rate: measured chunks run 7.4–21 characters a second, so 10 keeps the audio estimate long (#2330). */
private const val CONSERVATIVE_SPEECH_CHARS_PER_SECOND = 10f

/** A call may take this many times the estimated audio length before it counts as stuck: RTF up to 5 still fits (#2330). */
private const val NATIVE_SYNTHESIS_AUDIO_FACTOR = 6L

/** Absolute backstop for one call (#2257): no budget, however long the text, exceeds it. */
internal const val NATIVE_SYNTHESIS_MAX_BUDGET_MS = 180_000L

/** Wall budget for a model load (#2327). A load is not paced by audio, so this is generous and still bounded. */
internal const val NATIVE_LOAD_BUDGET_MS = 60_000L

/**
 * Wall budget for one native synthesis call of [textLength] characters at [speed] (#2255, #2330): the larger of the
 * #2307 floor (30 s + 200 ms a character) and [NATIVE_SYNTHESIS_AUDIO_FACTOR] times the conservative audio length, capped
 * at [NATIVE_SYNTHESIS_MAX_BUDGET_MS]. [speed] is the playback speed setting (0.5–1.5); slower speech is longer audio.
 * Native Piper gives no progress callbacks, so audio length is the only progress proxy.
 */
internal fun nativeSynthesisBudgetMs(textLength: Int, speed: Float = 1f): Long {
    val estimatedAudioMs = (textLength * 1_000f / CONSERVATIVE_SPEECH_CHARS_PER_SECOND / speed.coerceIn(0.5f, 1.5f)).toLong()
    return maxOf(
        NATIVE_SYNTHESIS_BASE_BUDGET_MS + NATIVE_SYNTHESIS_MS_PER_CHAR * textLength,
        NATIVE_SYNTHESIS_AUDIO_FACTOR * estimatedAudioMs,
    ).coerceAtMost(NATIVE_SYNTHESIS_MAX_BUDGET_MS)
}

/** One native call of an engine instance, from its start until its native code returns. */
internal class NativeCall(val startedNs: Long, val stuckDeadlineNs: Long)

/** A native call is still running on the instance, so the new call is refused rather than run beside it (#2330). */
internal class NativeCallBusyException(engine: String) : Exception("$engine native synthesis is still running an earlier call")

/**
 * The native call of one engine instance that has not returned yet (#2330). A call is recorded when it starts and
 * removed when its native code returns, so a timed-out or stopped call stays here until it really ends. One call runs
 * per instance: a call starts only when none is running. Past its stuck deadline a running call counts as stuck.
 */
internal class NativeCallSlot {
    private var running: NativeCall? = null

    /** Records [call] as running, unless another call still runs here; returns that call. */
    @Synchronized
    fun begin(call: NativeCall): NativeCall? {
        running?.let { return it }
        running = call
        return null
    }

    @Synchronized
    fun end(call: NativeCall) {
        if (running === call) running = null
    }

    /** The call still running on this instance, or null. */
    @Synchronized
    fun current(): NativeCall? = running
}

/**
 * Runs a native call (Kokoro, Sherpa/Piper, Inflect) that a coroutine cannot cancel. The call runs on its own daemon
 * thread, so a call that never returns keeps only that thread blocked (#2257).
 *
 * - Past [budgetMs] the caller gets a [TimeoutException]. Without [slot], [onStuck] runs first, once, so the owner can
 *   mark its engine as stuck. With [slot], the call stays registered there until it returns: the timeout ends only this
 *   reply, and a later call on the instance is refused with [NativeCallBusyException] while it runs. Past
 *   `max([capMs], 2 × [budgetMs])` from its start, a running call is stuck: [onStuck] runs when the next call finds it (#2330).
 *   Without [slot], a call that returns later is passed to [onLateResult], so its owner can release what it holds (#2327).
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
    onLateResult: (Result<T>) -> Unit = {},
    synthesize: () -> T,
): T {
    val startedNs = System.nanoTime()
    val call = slot?.let { NativeCall(startedNs, startedNs + maxOf(capMs, 2 * budgetMs) * 1_000_000L) }
    if (slot != null && call != null) {
        slot.begin(call)?.let { earlier ->
            if (System.nanoTime() > earlier.stuckDeadlineNs) {
                onStuck()
                throw TimeoutException("$engine native synthesis is still stuck from an earlier call")
            }
            throw NativeCallBusyException(engine)
        }
    }
    val result = startNativeCall(engine, synthesize)
    if (slot != null && call != null) result.invokeOnCompletion { slot.end(call) }
    val finished = try {
        withTimeoutOrNull(budgetMs) { Finished(result.await()) }
    } catch (cancelled: CancellationException) {
        if (awaitNativeOnCancel) {
            val remainingMs = budgetMs - (System.nanoTime() - startedNs) / 1_000_000L
            withContext(NonCancellable) { withTimeoutOrNull(remainingMs) { result.join() } }
            if (!result.isCompleted) {
                onStuck()
                result.reportLateResult(onLateResult)
            }
        }
        throw cancelled
    }
    if (finished != null) return finished.value
    val timeout = TimeoutException("$engine native synthesis did not finish within ${budgetMs}ms")
    if (slot == null) {
        onStuck()
        result.reportLateResult(onLateResult)
    }
    throw timeout
}

/** [withNativeSynthesisWatchdog] for callers that cannot suspend (phonemizer, constructors, measurement loops). */
internal fun <T> withNativeSynthesisWatchdogBlocking(
    engine: String,
    budgetMs: Long,
    onStuck: () -> Unit = {},
    onLateResult: (Result<T>) -> Unit = {},
    synthesize: () -> T,
): T = runBlocking {
    withNativeSynthesisWatchdog(engine, budgetMs, onStuck, onLateResult = onLateResult, synthesize = synthesize)
}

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

/** Runs [onLate] with the call's outcome once it returns, even when it returns after its caller gave up (#2327). */
private fun <T> CompletableDeferred<T>.reportLateResult(onLate: (Result<T>) -> Unit) {
    invokeOnCompletion {
        runCatching { onLate(runCatching { getCompleted() }) }.onFailure { Log.e(TAG, "late release failed", it) }
    }
}

/** Wraps a value that may be null, so a timed wait can tell "finished with null" from "timed out". */
private class Finished<T>(val value: T)
