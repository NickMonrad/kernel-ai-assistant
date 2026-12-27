package com.kernel.ai.core.inference

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.google.ai.edge.litertlm.ActivationDataType
import com.kernel.ai.core.inference.diagnostics.DebugVerboseLog
import com.kernel.ai.core.inference.thermal.thermalLogFields
import com.kernel.ai.core.inference.diagnostics.EngineActivation
import com.kernel.ai.core.inference.diagnostics.EngineInitReason
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.diagnostics.ModelInitStage
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.QuantizationVerifier
import com.kernel.ai.core.inference.hardware.effectiveContextTokens
import com.kernel.ai.core.inference.hardware.recommendedMaxTokensFor
import java.io.File
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.Channel
import com.google.ai.edge.litertlm.LlmCapability
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.tool
import com.google.ai.edge.litertlm.ToolProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONException
import org.json.JSONObject
import com.google.gson.GsonBuilder
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "LiteRtInferenceEngine"

/** A daemon thread for native conversation calls (#2562). A stuck call must not keep the JVM alive. */
private fun newNativeCallExecutor(): ExecutorService =
    Executors.newSingleThreadExecutor { r -> Thread(r, "LiteRtNativeCall").apply { isDaemon = true } }
private val toolCallJsonSerializer = GsonBuilder().serializeNulls().create()
private const val SCREEN_INTERACTIVE_POLL_MS = 500L
private const val SCREEN_INTERACTIVE_TIMEOUT_MS = 10_000L
private const val GPU_INIT_TIMEOUT_MS = 60_000L
/** Bound on one native conversation create or close (#2562). It matches GPU_INIT_TIMEOUT_MS: past it the handle is abandoned. */
private const val NATIVE_REBUILD_TIMEOUT_MS = 60_000L
/** How long a lock held by a native close may block the llm-inference thread before the close is skipped (#2562). */
private const val CLOSE_LOCK_WAIT_MS = 2_000L
/** Debug-only global setting for same-build A/B; releases never restart periodically. */
private const val DEBUG_GPU_RESTART_SETTING = "pr1756_gpu_restart"
/** Debug-only global setting (ms): a shorter thinking wall clock, so a device run can force the cut and retry (#2419). */
private const val DEBUG_THINKING_WALL_CLOCK_SETTING = "pr2419_thinking_wallclock_ms"

/** Debug-only global setting: 1 turns on the thinking cap and the real delimiters `<|channel>thought` / `<channel|>` (#2884). */
private const val DEBUG_THINKING_CAP_SETTING = "pr2884_thinking_cap"

/** Debug-only global setting: a forced thinking budget in tokens, applied when [DEBUG_THINKING_CAP_SETTING] is 1 (#2884). */
private const val DEBUG_THINKING_CAP_BUDGET_SETTING = "pr2884_thinking_cap_budget"
/** Historical #1293 cadence, retained only for the debug comparison. */
private const val GPU_ENGINE_RESTART_INTERVAL = 5
/** Mirrors LiteRT-LM's per-conversation tool-call limit. */
private const val RECURRING_TOOL_CALL_LIMIT = 25

/**
 * Longest wait for cancelled native work to report its terminal callback before the conversation is closed (#2418).
 */
private const val NATIVE_SETTLE_TIMEOUT_MS = 5_000L

/**
 * Thinking budget for a pass that has produced no visible text (#2419). Past it the pass is cut and the caller retries
 * with thinking off. Tokens are estimated at [THINKING_CHARS_PER_TOKEN] characters, the same rate as the token estimator.
 */
internal const val THINKING_BUDGET_TOKENS = 1536
internal const val THINKING_CHARS_PER_TOKEN = 3

/** True when a pass has produced thinking past [THINKING_BUDGET_TOKENS] and no visible text yet (#2419). */
internal fun isThinkingBudgetExceeded(visibleChunks: Int, thinkingChars: Int): Boolean =
    visibleChunks == 0 && thinkingChars > THINKING_BUDGET_TOKENS * THINKING_CHARS_PER_TOKEN

/**
 * Wall-clock backstop for a thinking pass with no visible text (#2419). Timed from the first fed thought callback, so prefill
 * is excluded. The char budget never fired on a real 164 s stall, so this runs on a timer and does not need a callback.
 *
 * The same value bounds a send with no visible text from its start (#2591), plus a [prefillAllowanceMs] for its prompt, so
 * a long-context prefill on CPU or a hot phone is not cut.
 */
internal const val THINKING_WALL_CLOCK_MS = 100_000L

/** Debug-only trace cadence while a pass has no visible text (#2419). */
internal const val THINKING_TRACE_EVERY_CHARS = 1_000
internal const val THINKING_SILENCE_WATCHDOG_MS = 10_000L
internal const val THINKING_WATCHDOG_TICK_MS = 1_000L

/** True when a pass with no visible text has been thinking for [THINKING_WALL_CLOCK_MS] since its first fed thought callback. */
internal fun isThinkingWallClockExceeded(
    visibleChunks: Int,
    thinkingStartedMs: Long?,
    nowMs: Long,
    limitMs: Long = THINKING_WALL_CLOCK_MS,
): Boolean = visibleChunks == 0 && thinkingStartedMs != null && nowMs - thinkingStartedMs >= limitMs

/**
 * Time bound for a send with no visible text, timed from the start of that send (#2591). Unlike the thinking clock it does
 * not wait for a thought callback, so a native pass that never reports anything still ends. Used for a thinking pass with no
 * thought, the final retry, and a pass after a side-effecting tool.
 */
internal fun isSendWithoutVisibleTextTimedOut(visibleChunks: Int, sendStartMs: Long, nowMs: Long, limitMs: Long): Boolean =
    visibleChunks == 0 && nowMs - sendStartMs >= limitMs

/** Watchdog reasons that come from [isSendWithoutVisibleTextTimedOut] start with this prefix (#2591). */
internal const val WATCHDOG_SEND_TIMEOUT_PREFIX = "pass_timeout_"

/** Conservative prefill speed used to size the send timeout for a long prompt, so a slow CPU or hot phone is not cut (#2591). */
internal const val PREFILL_CPU_SAFE_TOKENS_PER_SEC = 20L

/**
 * Extra time a send may spend on prefill before the send timeout applies (#2591). Sized from the prompt's characters at
 * [THINKING_CHARS_PER_TOKEN] per token, which overestimates tokens and so errs toward a longer allowance.
 * The native tool declarations (about 1k tokens) are not counted here; the base limit covers them (#2591).
 */
internal fun prefillAllowanceMs(promptChars: Int): Long =
    (promptChars / THINKING_CHARS_PER_TOKEN) * 1_000L / PREFILL_CPU_SAFE_TOKENS_PER_SEC

/**
 * Idle bound for a pass that has shown visible text (#2595). Measured from the last visible token, not the send start, and
 * never while a tool runs. Generous on purpose: a long CPU pause is not a stall, but a silent native stream holds the lock.
 */
internal const val PASS_IDLE_AFTER_TEXT_MS = 90_000L

/**
 * A pass with no visible text that has produced no LiteRT callback for this long is silent: it is cut (#2833). The bound
 * is well under the send timeouts, which can run past 200 s with a long prompt.
 */
internal const val PASS_NO_CALLBACK_TIMEOUT_MS = 30_000L

/** True when a pass with no visible text has been silent since [silentSinceMs] for [limitMs] (#2833). */
internal fun isNoCallbackPassTimedOut(
    visibleChunks: Int,
    silentSinceMs: Long,
    nowMs: Long,
    limitMs: Long = PASS_NO_CALLBACK_TIMEOUT_MS,
): Boolean = visibleChunks == 0 && nowMs - silentSinceMs >= limitMs

/**
 * Silence limit for a pass with no visible text (#2833). Before the send's first callback, prefill is silent (tool
 * declarations and the prompt), so the limit is the existing send timeout [sendTimeoutMs]: the cut never fires earlier
 * than the old send timeout during prefill. After a callback, the plain [PASS_NO_CALLBACK_TIMEOUT_MS] applies.
 */
internal fun noCallbackLimitMs(callbackSinceSend: Boolean, sendTimeoutMs: Long): Long =
    if (callbackSinceSend) PASS_NO_CALLBACK_TIMEOUT_MS else sendTimeoutMs

/** Debug-only override for [PASS_IDLE_AFTER_TEXT_MS], read from Settings.Global like [DEBUG_THINKING_WALL_CLOCK_SETTING] (#2595). */
private const val DEBUG_IDLE_AFTER_TEXT_SETTING = "pr2595_idle_after_text_ms"

/** True when a pass with visible text has had no visible token for [limitMs] (#2595). */
internal fun isIdleAfterTextTimedOut(visibleChunks: Int, lastVisibleMs: Long, nowMs: Long, limitMs: Long): Boolean =
    visibleChunks > 0 && nowMs - lastVisibleMs >= limitMs

/** The one tool with no side effect: it only loads skill instructions. Any other tool call stops the thinking cuts (#2419). */
private const val READ_ONLY_TOOL_NAME = "load_skill"

/**
 * Characters one native callback adds to the thinking budget (#2419). A callback carries the thought channel and the
 * message text side by side; counting the larger keeps a callback that repeats its text in both from counting twice.
 */
internal fun fedCharsForCallback(channelDelta: String?, raw: String): Int = maxOf(channelDelta?.length ?: 0, raw.length)
/** Preferences for bounded, one-shot lifecycle probes in debuggable builds only (#1758). */
private const val DEBUG_INIT_PROBE_PREFS = "pr1758_init_probe"
private const val DEBUG_INIT_PROBE_FAIL_NEXT = "fail_next"
private const val DEBUG_INIT_PROBE_STALL_NEXT_MS = "stall_next_ms"
private const val LITERT_STATUS_MARKER = "Status Code:"
private val LITERT_CONTEXT_OVERFLOW_STATUSES = setOf("8", "9")
/** Status 3 text for a fresh conversation's first prefill (replayed preface plus message) longer than the window. */
private const val LITERT_INPUT_TOO_LONG_MESSAGE = "Input token ids are too long"
private enum class DebugLoadSkillProbeMode {
    ABORT_BEFORE_NATIVE_CONTINUATION,
    SEND_NATIVE_CONTINUATION,
}

private fun safeDebugGenerationId(value: String?): String? =
    value?.takeIf { id ->
        BuildConfig.DEBUG &&
            id.length in 1..48 &&
            id.all { character ->
                character in 'a'..'z' ||
                    character in 'A'..'Z' ||
                    character in '0'..'9' ||
                    character == '-' ||
                    character == '_'
            }
    }

private fun liteRtStatusCode(throwable: Throwable): String =
    generateSequence(throwable) { it.cause }
        .take(8)
        .mapNotNull { cause ->
            val message = cause.message ?: return@mapNotNull null
            val markerStart = message.indexOf(LITERT_STATUS_MARKER)
            if (markerStart < 0) return@mapNotNull null
            var statusStart = markerStart + LITERT_STATUS_MARKER.length
            while (statusStart < message.length && message[statusStart].isWhitespace()) statusStart++
            var statusEnd = statusStart
            while (statusEnd < message.length && message[statusEnd] in '0'..'9') statusEnd++
            message.substring(statusStart, statusEnd).takeIf { statusEnd > statusStart }
        }
        .firstOrNull() ?: "unknown"

/**
 * Maps a native generation failure to [ContextOverflowException] when LiteRT reports a context overflow
 * (status 8: "Not enough space left in the context window"; status 9: "Prefill input length exceeds available
 * state entries", both seen on device at ~7000 tokens; status 3 "Input token ids are too long", seen on the S21
 * when the first prefill after a proactive reset overflowed), else [InferenceException].
 */
private fun liteRtGenerationFailure(message: String, throwable: Throwable): InferenceException {
    val status = liteRtStatusCode(throwable)
    val overflow = status in LITERT_CONTEXT_OVERFLOW_STATUSES ||
        (status == "3" && message.contains(LITERT_INPUT_TOO_LONG_MESSAGE))
    return if (overflow) ContextOverflowException(message, throwable) else InferenceException(message, throwable)
}

/**
 * Decision result from [checkGpuRestartNeeded].
 * @property shouldRestart true when a full GPU engine restart should be performed.
 * @property updatedCount the new [LiteRtInferenceEngine.gpuResetCount] value to store.
 */
internal data class GpuRestartDecision(
    val shouldRestart: Boolean,
    val updatedCount: Int,
)

/**
 * Pure function: given current state, decide whether a GPU full engine restart
 * is needed and compute the new counter value.
 *
 * - GPU backend: increments count; resets to 0 and returns shouldRestart=true at threshold.
 * - Non-GPU backend or disabled restart: resets count to 0, never triggers restart.
 *
 * Extracted for testability — see [LiteRtInferenceEngineGpuRestartTest].
 */
internal fun checkGpuRestartNeeded(
    gpuResetCount: Int,
    backend: BackendType,
    threshold: Int = GPU_ENGINE_RESTART_INTERVAL,
    restartEnabled: Boolean = false,
): GpuRestartDecision {
    if (!restartEnabled) return GpuRestartDecision(shouldRestart = false, updatedCount = 0)
    return when (backend) {
        BackendType.GPU -> {
            val newCount = gpuResetCount + 1
            if (newCount >= threshold) {
                GpuRestartDecision(shouldRestart = true, updatedCount = 0)
            } else {
                GpuRestartDecision(shouldRestart = false, updatedCount = newCount)
            }
        }
        else -> GpuRestartDecision(shouldRestart = false, updatedCount = 0)
    }
}

/** Runtime opt-in is intentionally unavailable to release builds. */
internal fun shouldEnableGpuEngineRestart(
    debuggableBuild: Boolean,
    preferenceEnabled: Boolean,
): Boolean = debuggableBuild && preferenceEnabled

internal const val THINKING_CHANNEL_HEADER = "<|channel>thought"
internal const val THINKING_CLOSE_MARKER = "<channel|>"
/** Exact malformed close marker observed in the S21 Journey 1 regression. */
internal const val MALFORMED_THINK_CLOSE_MARKER = "</|/think|>"
/** Truncated close-marker tail emitted by the same callback protocol. */
internal const val TRUNCATED_THINK_CLOSE_MARKER = "|/think>"
/** Exact malformed thought opener observed after a channel close on S21. */
internal const val MALFORMED_THINK_REOPEN_MARKER = "<|/think>"
/** Exact malformed thought close observed after that S21 callback sequence. */
internal const val MALFORMED_HTML_THINK_CLOSE_MARKER = "</think>"

@OptIn(ExperimentalApi::class)
internal inline fun <T> withSpeculativeDecodingEnabledForInit(enabled: Boolean, block: () -> T): T {
    ExperimentalFlags.enableSpeculativeDecoding = enabled
    return try {
        block()
    } finally {
        ExperimentalFlags.enableSpeculativeDecoding = false
    }
}

@OptIn(ExperimentalApi::class)
internal inline fun <T> withBenchmarkingEnabledForInit(block: () -> T): T {
    ExperimentalFlags.enableBenchmark = true
    return try {
        block()
    } finally {
        ExperimentalFlags.enableBenchmark = false
    }
}

internal fun resolveSpeculativeDecodingForInit(
    requested: Boolean,
    modelPath: String,
    capabilityProbe: (String) -> Boolean = ::modelSupportsSpeculativeDecoding,
    onProbeFailure: (String, Exception) -> Unit = { _, _ -> },
): Boolean {
    if (!requested) return false
    return try {
        capabilityProbe(modelPath)
    } catch (e: Exception) {
        onProbeFailure(modelPath, e)
        false
    }
}

private fun modelSupportsSpeculativeDecoding(modelPath: String): Boolean =
    ModelInfo.from(modelPath).use { info -> (info as? LlmCapability)?.hasSpeculativeDecodingSupport() == true }

@OptIn(ExperimentalApi::class)
private fun logLiteRtBenchmarkInfo(conversation: Conversation, backend: BackendType?): Int? {
    try {
        val info = conversation.getBenchmarkInfo()
        Log.i(
            TAG,
            "LiteRT benchmark: init=${info.initTimeInSecond}s, " +
                "TTFT=${info.timeToFirstTokenInSecond}s, " +
                "prefill=${info.lastPrefillTokenCount} tokens @ ${info.lastPrefillTokensPerSecond} tokens/s, " +
                "decode=${info.lastDecodeTokenCount} tokens @ ${info.lastDecodeTokensPerSecond} tokens/s " +
                "[backend=$backend]",
        )
        return info.lastPrefillTokenCount.takeIf { it > 0 }
    } catch (e: Exception) {
        Log.w(TAG, "LiteRT benchmark metrics unavailable: ${e.message}")
        return null
    }
}

internal suspend fun waitForInteractiveState(
    isInteractive: () -> Boolean,
    pollMs: Long = SCREEN_INTERACTIVE_POLL_MS,
    timeoutMs: Long = SCREEN_INTERACTIVE_TIMEOUT_MS,
): Boolean {
    if (isInteractive()) return true
    return try {
        withTimeout(timeoutMs) {
            while (!isInteractive()) {
                delay(pollMs)
            }
        }
        true
    } catch (_: TimeoutCancellationException) {
        false
    }
}

internal fun isValidJsonObject(raw: String): Boolean =
    try {
        JSONObject(raw)
        true
    } catch (_: JSONException) {
        false
    }

internal fun serializeToolCallArguments(arguments: Map<String, Any?>): String =
    toolCallJsonSerializer.toJson(arguments)

internal class JsonObjectAccumulator(
    private val validator: (String) -> Boolean = ::isValidJsonObject,
) {
    private val buffer = StringBuilder()
    private var started = false
    private var depth = 0
    private var insideString = false
    private var escaping = false
    private var completedJson: String? = null

    fun append(chunk: String): String? {
        completedJson?.let { return it }
        for (ch in chunk) {
            if (!started) {
                if (ch.isWhitespace()) continue
                if (ch != '{') continue
                started = true
                depth = 1
                buffer.append(ch)
                continue
            }

            buffer.append(ch)

            if (escaping) {
                escaping = false
                continue
            }
            if (insideString && ch == '\\') {
                escaping = true
                continue
            }
            if (ch == '"') {
                insideString = !insideString
                continue
            }
            if (insideString) continue

            when (ch) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        val candidate = buffer.toString()
                        if (validator(candidate)) {
                            completedJson = candidate
                            return candidate
                        }
                    }
                }
            }
        }
        return null
    }
}


internal data class ThinkingStreamEmission(
    val thinkingDeltas: List<String> = emptyList(),
    val responseDeltas: List<String> = emptyList(),
)

internal class ThinkingStreamStateMachine(
    private val thinkingEnabled: Boolean = true,
    private val closeMarker: String = THINKING_CLOSE_MARKER,
    private val thinkingHeader: String = THINKING_CHANNEL_HEADER,
    private val onAmbiguousProtocol: (Int) -> Unit = {},
) {
    private enum class RawMode {
        VISIBLE,
        THOUGHT,
        CHANNEL_HEADER,
        CHANNEL_THOUGHT,
        CHANNEL_VISIBLE,
        MALFORMED_THOUGHT_CANDIDATE,
    }

    private enum class MarkerType {
        THINK_OPEN,
        THINK_CLOSE,
        CHANNEL_OPEN,
        CHANNEL_CLOSE,
    }

    private data class MarkerMatch(
        val type: MarkerType,
        val start: Int,
        val endExclusive: Int,
        val complete: Boolean,
    )

    private val structuredPending = StringBuilder()
    private val rawPending = StringBuilder()
    private val malformedThoughtCandidate = StringBuilder()
    private var malformedReopenEligible = false
    private var rawMode = RawMode.VISIBLE

    fun consume(channelDelta: String?, rawMessage: String): ThinkingStreamEmission {
        val thinking = mutableListOf<String>()
        val response = mutableListOf<String>()

        // Callbacks are per-token deltas, not cumulative snapshots (physical fixture
        // physical_callback_fixture.json has 0 replayed events). Append verbatim;
        // overlap-based de-duplication dropped digits and letters that repeat a tail.
        channelDelta
            ?.takeIf { it.isNotEmpty() }
            ?.let { channel ->
                structuredPending.append(channel)
                processStructuredThinking(thinking)
            }

        rawMessage
            .takeIf { it.isNotEmpty() }
            ?.let { raw ->
                rawPending.append(raw)
                processRaw(thinking, response)
            }

        return ThinkingStreamEmission(
            thinkingDeltas = thinking,
            responseDeltas = response,
        )
    }

    /**
     * Completes the stream without turning unresolved protocol or thought
     * content into visible response text.
     */
    fun finish(): ThinkingStreamEmission {
        val thinking = mutableListOf<String>()
        val response = mutableListOf<String>()

        if (rawMode == RawMode.MALFORMED_THOUGHT_CANDIDATE) {
            // The confirmed malformed-thought candidate is private reasoning. If its
            // closing marker never arrives, fail closed and let the blank-response
            // fallback handle the generation instead of exposing it as visible text.
            malformedThoughtCandidate.clear()
            malformedReopenEligible = false
            rawMode = RawMode.VISIBLE
        }

        processRaw(thinking, response)
        processStructuredThinking(thinking)

        if (rawPending.isNotEmpty()) {
            if (rawMode == RawMode.VISIBLE && !hasTrailingProtocolPrefix(rawPending.toString())) {
                emitResponse(rawPending.toString(), response)
            } else {
                warnAmbiguous(rawPending.length)
            }
            rawPending.clear()
        }
        if (structuredPending.isNotEmpty()) {
            warnAmbiguous(structuredPending.length)
            structuredPending.clear()
        }

        return ThinkingStreamEmission(
            thinkingDeltas = thinking,
            responseDeltas = response,
        )
    }

    private fun processStructuredThinking(thinking: MutableList<String>) {
        while (structuredPending.isNotEmpty()) {
            val text = structuredPending.toString()

            when {
                text.startsWith(thinkingHeader) -> {
                    deletePrefix(structuredPending, thinkingHeader.length)
                    deleteLeadingWhitespace(structuredPending)
                    continue
                }
                text.startsWith(THINK_OPEN_MARKER) -> {
                    deletePrefix(structuredPending, THINK_OPEN_MARKER.length)
                    continue
                }
            }

            val marker = findStructuredMarker(text)
            if (marker == null) {
                emitThinking(text, thinking)
                structuredPending.clear()
                return
            }
            if (marker.start > 0) {
                emitThinking(text.substring(0, marker.start), thinking)
                deletePrefix(structuredPending, marker.start)
                continue
            }
            if (!marker.complete) return

            deletePrefix(structuredPending, marker.endExclusive)
            deleteLeadingWhitespace(structuredPending)
        }
    }

    private fun processRaw(
        thinking: MutableList<String>,
        response: MutableList<String>,
    ) {
        while (rawPending.isNotEmpty()) {
            val beforeLength = rawPending.length
            val beforeMode = rawMode

            when (rawMode) {
                RawMode.VISIBLE -> processVisible(thinking, response)
                RawMode.THOUGHT -> processThought(thinking)
                RawMode.CHANNEL_HEADER -> processChannelHeader()
                RawMode.CHANNEL_THOUGHT -> processChannelThought(thinking)
                RawMode.CHANNEL_VISIBLE -> processChannelVisible(response)
                RawMode.MALFORMED_THOUGHT_CANDIDATE -> processMalformedThoughtCandidate(thinking)
            }
            if (beforeLength == rawPending.length && beforeMode == rawMode) return
            if (rawPending.isNotEmpty() && rawMode == RawMode.VISIBLE) {
                val marker = findRawMarker(rawPending.toString())
                if (marker == null && hasTrailingProtocolPrefix(rawPending.toString())) return
            }
        }
    }

    private fun processVisible(
        thinking: MutableList<String>,
        response: MutableList<String>,
    ) {
        val text = rawPending.toString()
        if (malformedReopenEligible && text.startsWith(MALFORMED_THINK_REOPEN_MARKER)) {
            deletePrefix(rawPending, MALFORMED_THINK_REOPEN_MARKER.length)
            malformedReopenEligible = false
            rawMode = RawMode.MALFORMED_THOUGHT_CANDIDATE
            return
        }
        val marker = findRawMarker(text)
        if (marker == null) {
            val stableEnd = trailingProtocolPrefixStart(text)
            if (stableEnd == 0) return
            emitResponse(text.substring(0, stableEnd ?: text.length), response)
            deletePrefix(rawPending, stableEnd ?: text.length)
            return
        }
        if (marker.start > 0) {
            emitResponse(text.substring(0, marker.start), response)
            deletePrefix(rawPending, marker.start)
            return
        }
        if (!marker.complete) return

        deletePrefix(rawPending, marker.endExclusive)
        rawMode = when (marker.type) {
            MarkerType.THINK_OPEN -> RawMode.THOUGHT
            MarkerType.CHANNEL_OPEN -> RawMode.CHANNEL_HEADER
            MarkerType.THINK_CLOSE, MarkerType.CHANNEL_CLOSE -> RawMode.VISIBLE
        }
    }

    private fun processThought(thinking: MutableList<String>) {
        val text = rawPending.toString()
        val marker = findExpectedClose(text, channel = false)
        if (marker?.complete == true) {
            emitThinking(text.substring(0, marker.start), thinking)
            deletePrefix(rawPending, marker.endExclusive)
            rawMode = RawMode.VISIBLE
            return
        }

        val stableEnd = trailingProtocolPrefixStart(text)
        if (stableEnd == 0) return
        emitThinking(text.substring(0, stableEnd ?: text.length), thinking)
        deletePrefix(rawPending, stableEnd ?: text.length)
    }
    private fun processMalformedThoughtCandidate(thinking: MutableList<String>) {
        malformedThoughtCandidate.append(rawPending)
        rawPending.clear()

        val candidate = malformedThoughtCandidate.toString()
        val closeStart = candidate.indexOf(MALFORMED_HTML_THINK_CLOSE_MARKER)
        if (closeStart < 0) return

        emitThinking(candidate.substring(0, closeStart), thinking)
        val closeEnd = closeStart + MALFORMED_HTML_THINK_CLOSE_MARKER.length
        rawPending.append(candidate.substring(closeEnd))
        malformedThoughtCandidate.clear()
        rawMode = RawMode.VISIBLE
    }

    private fun processChannelHeader() {
        val text = rawPending.toString()
        val separator = text.indexOfFirst { it.isWhitespace() }
        val close = findChannelClose(text)

        if (separator < 0) {
            val thoughtClose = close?.takeIf { it.complete && it.start == "thought".length }
            if (thoughtClose != null || text.startsWith("thought") && text.length > "thought".length) {
                deletePrefix(rawPending, "thought".length)
                rawMode = RawMode.CHANNEL_THOUGHT
            }
            return
        }

        val channelName = text.substring(0, separator)
        deletePrefix(rawPending, separator + 1)
        deleteLeadingWhitespace(rawPending)
        rawMode = if (channelName == "thought") {
            RawMode.CHANNEL_THOUGHT
        } else {
            RawMode.CHANNEL_VISIBLE
        }
    }

    private fun processChannelThought(thinking: MutableList<String>) {
        val text = rawPending.toString()
        val marker = findExpectedClose(text, channel = true)
        if (marker?.complete == true) {
            emitThinking(text.substring(0, marker.start), thinking)
            deletePrefix(rawPending, marker.endExclusive)
            malformedReopenEligible = true
            rawMode = RawMode.VISIBLE
            return
        }

        val stableEnd = trailingProtocolPrefixStart(text)
        if (stableEnd == 0) return
        emitThinking(text.substring(0, stableEnd ?: text.length), thinking)
        deletePrefix(rawPending, stableEnd ?: text.length)
    }
    private fun processChannelVisible(response: MutableList<String>) {
        val text = rawPending.toString()
        val marker = findChannelClose(text)
        if (marker?.complete != true) return

        emitResponse(text.substring(0, marker.start), response)
        deletePrefix(rawPending, marker.endExclusive)
        rawMode = RawMode.VISIBLE
    }

    private fun emitThinking(
        candidate: String,
        thinking: MutableList<String>,
    ) {
        val clean = stripThinkingSyntax(candidate)
        if (clean.isEmpty() || !thinkingEnabled) return
        thinking += clean
    }

    private fun emitResponse(
        candidate: String,
        response: MutableList<String>,
    ) {
        if (candidate.isEmpty()) return
        malformedReopenEligible = false
        if (containsProtocolSyntaxOrPrefix(candidate)) {
            warnAmbiguous(candidate.length)
            return
        }
        if (candidate.startsWith("<ctrl")) return
        response += candidate
    }

    private fun findStructuredMarker(text: String): MarkerMatch? =
        findMarker(
            text = text,
            includeChannelOpen = true,
            includeChannelClose = true,
            includeThinkOpen = true,
            includeThinkClose = true,
        )

    private fun findRawMarker(text: String): MarkerMatch? =
        findMarker(
            text = text,
            includeChannelOpen = true,
            includeChannelClose = true,
            includeThinkOpen = true,
            includeThinkClose = true,
        )

    private fun findExpectedClose(text: String, channel: Boolean): MarkerMatch? =
        if (channel) {
            findChannelClose(text)
        } else {
            for (index in text.indices) {
                val close = findThinkClose(text, index) ?: continue
                return close.copy(
                    start = close.start + index,
                    endExclusive = close.endExclusive + index,
                )
            }
            null
        }

    private fun findThinkClose(text: String, offset: Int = 0): MarkerMatch? {
        val completeMarker = THINK_CLOSE_MARKERS.firstOrNull { text.startsWith(it, offset) }
        if (completeMarker != null) {
            return MarkerMatch(
                type = MarkerType.THINK_CLOSE,
                start = 0,
                endExclusive = completeMarker.length,
                complete = true,
            )
        }
        val remainingLength = text.length - offset
        val partialMarker = THINK_CLOSE_MARKERS.firstOrNull {
            remainingLength >= 1 &&
                remainingLength < it.length &&
                it.regionMatches(0, text, offset, remainingLength)
        }
        return partialMarker?.let {
            MarkerMatch(
                type = MarkerType.THINK_CLOSE,
                start = 0,
                endExclusive = remainingLength,
                complete = false,
            )
        }
    }

    private fun findTruncatedThinkClose(text: String, offset: Int = 0): MarkerMatch? {
        if (offset > 0 && text[offset - 1] == '<') return null
        if (text.startsWith(TRUNCATED_THINK_CLOSE_MARKER, offset)) {
            return MarkerMatch(
                type = MarkerType.THINK_CLOSE,
                start = 0,
                endExclusive = TRUNCATED_THINK_CLOSE_MARKER.length,
                complete = true,
            )
        }
        val remainingLength = text.length - offset
        return if (remainingLength >= 1 &&
            remainingLength < TRUNCATED_THINK_CLOSE_MARKER.length &&
            TRUNCATED_THINK_CLOSE_MARKER.regionMatches(0, text, offset, remainingLength)
        ) {
            MarkerMatch(
                type = MarkerType.THINK_CLOSE,
                start = 0,
                endExclusive = remainingLength,
                complete = false,
            )
        } else {
            null
        }
    }

    private fun findChannelClose(text: String): MarkerMatch? {
        for (index in text.indices) {
            if (!text.startsWith(CHANNEL_CLOSE_PREFIX, index)) continue
            var end = index + CHANNEL_CLOSE_PREFIX.length
            while (end < text.length && text[end].isWhitespace()) end++
            if (end < text.length && text[end] == '>') {
                return MarkerMatch(
                    type = MarkerType.CHANNEL_CLOSE,
                    start = index,
                    endExclusive = end + 1,
                    complete = true,
                )
            }
            if (end == text.length) {
                return MarkerMatch(
                    type = MarkerType.CHANNEL_CLOSE,
                    start = index,
                    endExclusive = end,
                    complete = false,
                )
            }
        }
        return null
    }

    private fun findMarker(
        text: String,
        includeChannelOpen: Boolean,
        includeChannelClose: Boolean,
        includeThinkOpen: Boolean,
        includeThinkClose: Boolean,
    ): MarkerMatch? {
        for (index in text.indices) {
            if (includeThinkOpen && text.startsWith(THINK_OPEN_MARKER, index)) {
                return MarkerMatch(MarkerType.THINK_OPEN, index, index + THINK_OPEN_MARKER.length, true)
            }
            if (includeThinkClose) {
                findThinkClose(text, index)?.let { close ->
                    return close.copy(
                        start = close.start + index,
                        endExclusive = close.endExclusive + index,
                    )
                }
                findTruncatedThinkClose(text, index)?.let { close ->
                    return close.copy(
                        start = close.start + index,
                        endExclusive = close.endExclusive + index,
                    )
                }
            }
            if (includeChannelOpen && text.startsWith(CHANNEL_OPEN_PREFIX, index)) {
                return MarkerMatch(MarkerType.CHANNEL_OPEN, index, index + CHANNEL_OPEN_PREFIX.length, true)
            }
            if (includeChannelClose) {
                findChannelClose(text.substring(index))?.let { close ->
                    return close.copy(
                        start = close.start + index,
                        endExclusive = close.endExclusive + index,
                    )
                }
            }

            val suffix = text.substring(index)
            val partialType = when {
                includeThinkOpen && suffix.length >= 1 && THINK_OPEN_MARKER.startsWith(suffix) -> MarkerType.THINK_OPEN
                includeChannelOpen && suffix.length >= 1 && CHANNEL_OPEN_PREFIX.startsWith(suffix) -> MarkerType.CHANNEL_OPEN
                else -> null
            }
            if (partialType != null) {
                return MarkerMatch(partialType, index, text.length, false)
            }
            if (includeChannelClose && (
                (suffix.length >= 1 && CHANNEL_CLOSE_PREFIX.startsWith(suffix)) ||
                    (suffix.startsWith(CHANNEL_CLOSE_PREFIX) &&
                        suffix.drop(CHANNEL_CLOSE_PREFIX.length).all(Char::isWhitespace))
                )
            ) {
                return MarkerMatch(MarkerType.CHANNEL_CLOSE, index, text.length, false)
            }
        }
        return null
    }

    private fun trailingProtocolPrefixStart(text: String): Int? {
        for (start in text.indices.reversed()) {
            val suffix = text.substring(start)
            if (suffix.length >= 1 && PROTOCOL_MARKERS.any { it.startsWith(suffix) }) {
                return start
            }
            if ((suffix.length >= 1 && CHANNEL_CLOSE_PREFIX.startsWith(suffix)) ||
                (suffix.startsWith(CHANNEL_CLOSE_PREFIX) &&
                    suffix.drop(CHANNEL_CLOSE_PREFIX.length).all(Char::isWhitespace))
            ) {
                return start
            }
        }
        return null
    }

    private fun hasTrailingProtocolPrefix(text: String): Boolean =
        trailingProtocolPrefixStart(text) != null

    private fun stripThinkingSyntax(text: String): String =
        stripStructuredSyntax(text)

    private fun stripStructuredSyntax(text: String): String =
        text
            .replace(thinkingHeader, "")
            .replace(THINK_OPEN_MARKER, "")
            .replace(THINK_CLOSE_MARKER, "")
            .replace(MALFORMED_THINK_CLOSE_MARKER, "")
            .replace(MALFORMED_THINK_REOPEN_MARKER, "")
            .replace(MALFORMED_HTML_THINK_CLOSE_MARKER, "")
            .replace(TRUNCATED_THINK_CLOSE_MARKER, "")
            .replace(closeMarker, "")

    private fun deletePrefix(target: StringBuilder, count: Int) {
        if (count > 0) target.delete(0, minOf(count, target.length))
    }

    private fun deleteLeadingWhitespace(target: StringBuilder) {
        while (target.isNotEmpty() && target[0].isWhitespace()) target.deleteCharAt(0)
    }

    private fun warnAmbiguous(length: Int) {
        onAmbiguousProtocol(length.coerceAtMost(MAX_AMBIGUOUS_LENGTH))
    }

    private companion object {
        const val CHANNEL_OPEN_PREFIX = "<|channel>"
        const val CHANNEL_CLOSE_PREFIX = "<channel|"
        const val THINK_OPEN_MARKER = "<|think|>"
        const val THINK_CLOSE_MARKER = "<|/think|>"
        const val MAX_AMBIGUOUS_LENGTH = 256
        val THINK_CLOSE_MARKERS = listOf(
            THINK_CLOSE_MARKER,
            MALFORMED_THINK_CLOSE_MARKER,
        )
        val PROTOCOL_MARKERS = listOf(
            THINKING_CHANNEL_HEADER,
            CHANNEL_OPEN_PREFIX,
            CHANNEL_CLOSE_PREFIX + ">",
            THINK_OPEN_MARKER,
            THINK_CLOSE_MARKER,
            MALFORMED_THINK_CLOSE_MARKER,
        )
    }
}

internal fun containsProtocolSyntaxOrPrefix(text: String): Boolean {
    if (PROTOCOL_MARKERS_FOR_BOUNDARY.any(text::contains)) return true
    for (start in text.indices) {
        val suffix = text.substring(start)
        if (suffix.length >= 2) {
            if (PROTOCOL_MARKERS_FOR_BOUNDARY.any { suffix.startsWith(it) }) return true
            if (PROTOCOL_MARKERS_FOR_BOUNDARY.any { it.startsWith(suffix) }) return true
        }
    }
    return false
}

private val PROTOCOL_MARKERS_FOR_BOUNDARY = listOf(
    "<|channel>",
    "<|channel>thought",
    "<channel|>",
    "<|think|>",
    "<|/think|>",
    MALFORMED_THINK_CLOSE_MARKER,
    "<|think",
)

/**
 * LiteRT-LM implementation of [InferenceEngine].
 *
 * Engine is a thread-safe singleton; Conversation is NOT thread-safe.
 * All operations are dispatched to [LlmDispatcher] (single named thread)
 * to guarantee safety and keep the "llm-inference" thread visible in profiling.
 *
 * Backend selection: AUTO resolves to [HardwareProfileDetector.profile]'s recommended
 * backend (GPU for FLAGSHIP/MID_RANGE, CPU for LOW_POWER — see [HardwareProfileDetector]).
 * SamplerConfig must be null for NPU (hardware sampler is used instead).
 */
@OptIn(ExperimentalApi::class)
@Singleton
class LiteRtInferenceEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val hardwareProfileDetector: HardwareProfileDetector,
    private val heyJandalSwitch: HeyJandalSwitch = HeyJandalSwitch { false },
) : InferenceEngine {

    private val _isReady = MutableStateFlow(false)
    override val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    override val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    /**
     * #2692: nesting count for a multi-call job's hold. The last end runs a release that was refused while held, so
     * it is not lost. Teardown runs in [releaseForMemoryPressure], on LlmDispatcher, as for any other release.
     */
    private val engineHold = EngineHoldCounter(
        onHoldEndedAfterSkip = { releaseForMemoryPressure() },
        onHoldEnded = { deferredRelease ->
            Log.i("KernelAI", "engine hold ended (deferred release: ${if (deferredRelease) "yes" else "no"})")
        },
    )
    override val isHeld: StateFlow<Boolean> get() = engineHold.isHeld

    override fun beginEngineHold() = engineHold.begin()

    override fun endEngineHold() = engineHold.end()

    private val _activeBackend = MutableStateFlow<BackendType?>(null)
    override val activeBackend: StateFlow<BackendType?> = _activeBackend.asStateFlow()

    private val _conversationEpoch = MutableStateFlow(0L)
    override val conversationEpoch: StateFlow<Long> = _conversationEpoch.asStateFlow()

    private val _resolvedMaxTokens = MutableStateFlow(0)
    override val resolvedMaxTokens: StateFlow<Int> = _resolvedMaxTokens.asStateFlow()

    private val _evictionEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val evictionEvents: Flow<Unit> = _evictionEvents

    private var engine: Engine? = null
    @Volatile
    private var conversation: com.google.ai.edge.litertlm.Conversation? = null
    private var chatConfig: ModelConfig? = null
    /**
     * The config [conversation] was actually built with (#2418). Set only after a native conversation is created with
     * it. [chatConfig] is the config the chat needs and is never set to a one-shot's config. A send rebuilds first
     * when the two differ.
     */
    private var installedConfig: ModelConfig? = null
    /** True once a message has been sent into [conversation]; cleared when it is rebuilt (#1920). */
    private var conversationDirty = false
    /**
     * True once a native task on [conversation] was cancelled or failed. LiteRT-LM does not support reusing a
     * poisoned session: every later task depends on the broken one and ends CANCELLED at once, so the
     * conversation is replaced before its next send (#2409). Cleared when [conversation] is replaced.
     */
    @Volatile
    private var conversationPoisoned = false
    /** Native conversation rebuilds since engine init, logged with a reason (#1920). */
    private var conversationRebuildCount = 0

    /** Activation of the engine that reached READY; the #2665 M3 generation hook checks it. */
    @Volatile
    private var activeEngineActivation: ActivationDataType? = null

    /** #2665 M2: a guarded launch counts at most one clean launch per process. */
    private var killGuardLaunchCounted = false

    /** #2665 M3: a FLOAT32 engine reached READY; the marker clears on the first completed FLOAT32 generation or the survival timer. */
    @Volatile
    private var killGuardFloat32ProofPending = false

    /** #2665: the survival timer job. Kept so shutdown, release and re-init can cancel it (MEDIUM). */
    private var killGuardSurvivalJob: Job? = null

    /**
     * #2665 MEDIUM: this process wrote the marker during a FLOAT32 attempt. A marker found at a
     * lazy re-init is then this process's own, not a kill from a previous launch, so the re-init
     * retries FLOAT32 instead of running guarded at default precision.
     */
    private var float32MarkerWrittenThisProcess = false

    /**
     * #3264: a FLOAT32 engine survived in this process. Later loads write no marker: reloads are common since the background
     * release, and Android killing the cached app soon after one would read as a FLOAT32 init that died.
     */
    @Volatile
    private var float32ProvenThisProcess = false

    /** #3264: [releaseForMemoryPressure] released an engine in this process, so a later load is a reload. */
    @Volatile
    private var releasedThisProcess = false

    /** Why the loaded engine has its precision, null without an engine. Set before [isReady] turns true. */
    @Volatile
    private var loadReason: EngineInitReason? = null

    override val isReducedPrecisionLoad: Boolean
        get() = when (loadReason) {
            EngineInitReason.LOCKED_RELOAD, EngineInitReason.SPOKEN_REQUEST, EngineInitReason.HEY_JANDAL_ON -> true
            else -> false
        }

    override val canGetNumbersWrong: Boolean
        get() = isReducedPrecisionLoad || when (loadReason) {
            EngineInitReason.MEMORY_SHORT, EngineInitReason.FLOAT32_PREVIOUS_INIT_DIED,
            EngineInitReason.RETRY_AFTER_FLOAT32_FAILURE -> true
            else -> false
        }

    override suspend fun needsReloadForTypedMessage(): Boolean =
        isReducedPrecisionLoad && !engineHold.isHeld.value && reducedPrecisionReasonNow(spokenRequest = false) == null

    /** The lock state and the "Hey Jandal" switch are read here, at load time. */
    private suspend fun reducedPrecisionReasonNow(spokenRequest: Boolean): String? = hardwareProfileDetector.profile.let {
        reducedPrecisionReason(it.tier, it.totalRamBytes, releasedThisProcess, spokenRequest, heyJandalSwitch.isOn()) {
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        }
    }

    /** The model currently loaded by the engine, from the resolved [initialize] config. */
    override val loadedModelPath: String? get() = chatConfig?.modelPath

    /** Ensures only one generation (chat or isolated) runs at a time. */
    private val generationMutex = Mutex()
    /**
     * Serializes terminal callbacks against cancellation so late LiteRT callbacks cannot emit
     * after cancellation has claimed the stream.
     */
    private inner class ActiveStreamGeneration(
        private val conv: Conversation,
        private val closeFlow: (Throwable?) -> Unit,
    ) {
        private val terminalLock = Any()
        private var terminal = false
        private val resetConversationAfterToolAbort = AtomicBoolean(false)
        private val normalCompletion = AtomicBoolean(false)

        fun whileActive(block: () -> Unit): Boolean = synchronized(terminalLock) {
            if (terminal) {
                false
            } else {
                block()
                true
            }
        }

        fun isActive(): Boolean = synchronized(terminalLock) { !terminal }

        /**
         * Ends the caller flow without native cancellation. LiteRT-LM can submit a pending
         * tool response after the synchronous provider callback returns, so the caller must not
         * cancel from that callback; the conversation is closed and replaced by the flow finalizer.
         */
        fun abortBeforeToolContinuation(): Boolean {
            val claimed = synchronized(terminalLock) {
                if (terminal) {
                    false
                } else {
                    terminal = true
                    resetConversationAfterToolAbort.set(true)
                    true
                }
            }
            if (claimed) closeFlow(null)
            return claimed
        }

        fun requiresConversationReset(): Boolean = resetConversationAfterToolAbort.get()

        /** True only when the reply finished normally: cancellation, tool abort and error leave it false. */
        fun completedNormally(): Boolean = normalCompletion.get()

        fun finish(block: () -> Unit): Boolean = synchronized(terminalLock) {
            if (terminal) {
                false
            } else {
                terminal = true
                block()
                true
            }
        }

        /** Normal completion: [finish] that also marks the reply as completed normally. */
        fun finishNormally(block: () -> Unit): Boolean = finish {
            normalCompletion.set(true)
            block()
        }

        fun cancelAndClose(): Boolean {
            val claimed = synchronized(terminalLock) {
                if (terminal) {
                    false
                } else {
                    terminal = true
                    true
                }
            }
            if (!claimed) return false

            _isGenerating.value = false
            cancelNative()
            closeFlow(null)
            return true
        }

        /**
         * Cuts a runaway thinking pass that has produced no visible text: cancels native work, then runs [onCut], which
         * sends the terminal result and closes the flow. [stillRunaway] is checked under the terminal lock, which every
         * visible token is emitted under, so a pass whose visible text has just started is never cut. Returns false when
         * the stream already ended or [stillRunaway] is false.
         */
        fun cutThinkingBudget(stillRunaway: () -> Boolean, onCut: () -> Unit): Boolean {
            val claimed = synchronized(terminalLock) {
                if (terminal || !stillRunaway()) {
                    false
                } else {
                    terminal = true
                    true
                }
            }
            if (!claimed) return false
            _isGenerating.value = false
            cancelNative()
            onCut()
            return true
        }

        fun cancelFromCollector() {
            val claimed = synchronized(terminalLock) {
                if (terminal) {
                    false
                } else {
                    terminal = true
                    true
                }
            }
            if (claimed) {
                _isGenerating.value = false
                cancelNative()
            }
        }

        private fun cancelNative() {
            try {
                cancelConversation(conv)
            } catch (e: Exception) {
                Log.w(TAG, "cancelProcess failed while cancelling stream — ignoring", e)
            }
        }
    }

    private val activeStreamGeneration = AtomicReference<ActiveStreamGeneration?>(null)


    /** Counts GPU conversation resets only while the debug-only restart A/B flag is enabled.
     *  Disabled/default behavior clears the counter and never schedules an engine restart.
     *  Exposed as internal for test observation. */
    internal var gpuResetCount = 0

    /** Overrides the one-shot generation timeout so tests can exercise the timeout path. */
    internal var generateOnceTimeoutOverrideMs: Long? = null

    /** Overrides [THINKING_WALL_CLOCK_MS] so tests can exercise the wall-clock cut (#2419). */
    internal var thinkingWallClockOverrideMs: Long? = null

    /** Overrides [PASS_IDLE_AFTER_TEXT_MS] so tests can cut a pass that went silent after visible text (#2595). */
    internal var idleAfterTextOverrideMs: Long? = null

    /** Overrides [NATIVE_SETTLE_TIMEOUT_MS] for the thinking-cut settle so tests can exercise its timeout (#2419). */
    internal var thinkingCutSettleOverrideMs: Long? = null

    /**
     * Wall clock for the generation watchdog and its send, thought and idle timers (#2919). Defaults to the system clock.
     * Tests replace it with a clock they advance, so a cut depends on the test's steps, not on how fast the test thread runs.
     */
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    /** Overrides [THINKING_WATCHDOG_TICK_MS] so tests do not wait for real one-second ticks (#2490). */
    internal var thinkingWatchdogTickOverrideMs: Long? = null

    /** Overrides [NATIVE_SETTLE_TIMEOUT_MS] for [cancelAndSettle] so tests exercise its bound without a 5 s wait (#2490). */
    internal var nativeSettleTimeoutOverrideMs: Long? = null

    /** Overrides [FLOAT32_KILL_GUARD_SURVIVAL_MS] so tests exercise the #2665 M3 survival timer. */
    internal var float32KillGuardSurvivalOverrideMs: Long? = null

    /**
     * Held while a native conversation is closed, and by [cancelGeneration] while it cancels a one-shot. That cancel
     * runs on the caller's thread without [generationMutex], so without this lock the one-shot's restore could close
     * the conversation between cancelProcess()'s alive check and its native call (#2490).
     */
    @Volatile
    private var conversationCloseLock = java.util.concurrent.locks.ReentrantLock()

    /** Id of the one-shot holding [generationMutex], or 0. Read by [cancelGeneration] (#2490). */
    private val activeOneShotId = java.util.concurrent.atomic.AtomicLong(0L)
    private val oneShotIds = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Id of a one-shot that [cancelGeneration] asked to stop. The one-shot checks it after its install and before its
     * send, so a Stop that could not cancel native work (no send yet, or a close in progress) is not lost (#2490).
     */
    private val pendingOneShotCancelId = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * The shared conversation the one-shot installed, or null. [cancelGeneration] cancels only this handle, never whatever
     * [conversation] is at that moment (#2833). Set by the one-shot without a lock; read under [conversationCloseLock].
     */
    @Volatile
    private var oneShotConversation: Conversation? = null

    /** Test seam: runs in [cancelGeneration] after it reads the one-shot id and before it takes the lock (#2833). */
    internal var cancelGenerationRaceTestHook: (() -> Unit)? = null

    /** Test seam: runs at the end of a one-shot's terminal callback, before it settles (#2490). Null in production. */
    internal var terminalCallbackTestHook: (() -> Unit)? = null

    /**
     * A conversation whose cancelled native task did not settle after a thinking cut (#2419). [safeClose] leaves it open
     * once (a leak) rather than closing it under a running decode.
     */
    @Volatile
    private var unsettledConversation: Conversation? = null

    /** Serializes initialization; duplicate callers wait and reuse a successful initialization. */
    private val initializationMutex = Mutex()

    /**
     * Set when a native conversation create or close did not return within [NATIVE_REBUILD_TIMEOUT_MS] (#2562). The
     * handles are abandoned, not closed. Native calls throw and the engine reports not ready until a later [initialize]
     * succeeds, which is refused while the abandoned engine is still open or after a second hang.
     */
    @Volatile
    private var nativeBroken = false

    /** Native calls abandoned in this process. A second one leaves the engine unavailable until restart (#2562). */
    private val nativeHangCount = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * True while an abandoned engine is still open. Its close is queued behind the stuck native call, so it runs only
     * once that call returns, and [initialize] is refused until then (#2562).
     */
    private val abandonedEngineOpen = AtomicBoolean(false)

    /** Test seam: overrides [NATIVE_REBUILD_TIMEOUT_MS] so the bound is exercised without a 60 s wait (#2562). */
    internal var nativeRebuildTimeoutOverrideMs: Long? = null

    /**
     * Single thread for native conversation creates and closes under generationMutex. One thread keeps those calls on the
     * same thread across rebuilds. After an abandonment it is replaced, because the stuck call still occupies the old one.
     */
    @Volatile
    private var nativeCallExecutor: ExecutorService = newNativeCallExecutor()

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    /**
     * Suspends until the screen is on and the device is interactive.
     *
     * GPU hardware is suspended when the screen is off — calling [createEngineWithFallback]
     * while the screen is off hangs indefinitely. This guard is called at the top of
     * [initialize] to prevent that. If Android does not report an interactive screen within
     * [SCREEN_INTERACTIVE_TIMEOUT_MS], the init proceeds anyway so the single-threaded
     * [LlmDispatcher] does not stay wedged forever after sleep/wake.
     */
    private suspend fun waitForScreenInteractive(): Boolean {
        val pm = context.getSystemService(PowerManager::class.java)
        if (pm.isInteractive) return true
        Log.i(TAG, "Screen is off — waiting before GPU init (#609)")
        val becameInteractive = waitForInteractiveState(
            isInteractive = { pm.isInteractive },
            pollMs = SCREEN_INTERACTIVE_POLL_MS,
            timeoutMs = SCREEN_INTERACTIVE_TIMEOUT_MS,
        )
        if (becameInteractive) {
            Log.i(TAG, "Screen is on — proceeding with GPU init")
        } else {
            Log.w(
                TAG,
                "Screen did not become interactive within ${SCREEN_INTERACTIVE_TIMEOUT_MS}ms — proceeding with GPU init anyway",
            )
        }
        return becameInteractive
    }

    override suspend fun initialize(config: ModelConfig) {
        initializationMutex.withLock {
            // #3299: a typed message replaces an engine that was loaded at default precision for a spoken request.
            val replacesReady = _isReady.value && !config.spokenRequest && needsReloadForTypedMessage()
            if (_isReady.value && !replacesReady) return@withLock
            // Re-initialising after a stuck native call is refused while the abandoned engine still holds its memory, and
            // after a second hang (#2562). The caller gets a clear error and does not load a second engine on top of it.
            if (nativeHangCount.get() >= 2) {
                throw InferenceException("Engine is unavailable after repeated stuck native calls; restart the app (#2562)")
            }
            if (abandonedEngineOpen.get()) {
                throw InferenceException("The previous engine is still releasing after a stuck native call; try again later (#2562)")
            }
            // #2665 MEDIUM: cancel a stale survival timer and reset the proof state before a new
            // init, so a timer from a previous engine cannot clear this engine's marker.
            killGuardSurvivalJob?.cancel()
            killGuardFloat32ProofPending = false
            activeEngineActivation = null

            try {
                JandalEvents.record("engine", "init_stage", "stage" to ModelInitStage.START)
                // Start foreground service on the calling thread (typically main) BEFORE entering
                // the background dispatcher. Android 15+ requires startForegroundService() to be
                // called within ~5 seconds of the app being brought to foreground, and only from
                // the main thread.
                InferenceLoadingService.start(context)
                try {
                    // #3264: a started load runs to its end, even if the caller is cancelled. The native load cannot be
                    // interrupted, so a chat closed during it used to throw away about 16 s of loading, and the next chat
                    // started from zero. Now the next caller waits behind the mutex and finds the engine ready.
                    withContext(LlmDispatcher + NonCancellable) {
                        if (replacesReady) {
                            // Under generationMutex, so a running reply ends first and none starts on the old engine.
                            // loadReason stays set until the new engine is ready: a summary that the old one
                            // has just finished still reads it.
                            generationMutex.withLock { _isReady.value = false }
                            Log.i(TAG, "Typed message: replacing the default precision engine (#3299)")
                        }
                        closeUnreadyNativeState()
                        // GPU hardware is suspended when the screen is off; delay init until screen is on.
                        if (!waitForScreenInteractive()) {
                            JandalEvents.record("engine", "init_stage", "stage" to ModelInitStage.SCREEN_WAIT_EXPIRED)
                        }
                        _isReady.value = false
                        if (BuildConfig.DEBUG &&
                            (context.applicationInfo.flags and
                                android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                        ) {
                            val probe = context.getSharedPreferences(
                                DEBUG_INIT_PROBE_PREFS,
                                Context.MODE_PRIVATE,
                            )
                            if (probe.getBoolean(DEBUG_INIT_PROBE_FAIL_NEXT, false)) {
                                probe.edit().remove(DEBUG_INIT_PROBE_FAIL_NEXT).apply()
                                Log.w(TAG, "PR1758 debug probe forcing initialization failure")
                                throw InferenceException("PR1758 debug probe forced initialization failure")
                            }
                            val stallMs = probe.getLong(DEBUG_INIT_PROBE_STALL_NEXT_MS, 0L)
                                .coerceIn(0L, 180_000L)
                            if (stallMs > 0L) {
                                probe.edit().remove(DEBUG_INIT_PROBE_STALL_NEXT_MS).apply()
                                Log.w(TAG, "PR1758 debug probe stalling initialization for ${stallMs}ms")
                                Thread.sleep(stallMs)
                                Log.i(TAG, "PR1758 debug probe initialization stall completed")
                            }
                        }

                        // Apply hardware-aware defaults when AUTO is specified.
                        val profile = hardwareProfileDetector.profile
                        val kernelModel = com.kernel.ai.core.inference.download.KernelModel.entries
                            .firstOrNull { it.fileName == File(config.modelPath).name }
                        val resolvedConfig = config.copy(
                            backendType = if (config.backendType == BackendType.AUTO) {
                                profile.recommendedBackend
                            } else {
                                config.backendType
                            },
                            maxTokens = effectiveContextTokens(
                                requested = config.maxTokens,
                                tierCap = recommendedMaxTokensFor(profile.tier, kernelModel),
                                backend = config.backendType,
                            ),
                        )

                        Log.i(TAG, "Initializing engine — model: ${resolvedConfig.modelPath}, " +
                            "backend: ${resolvedConfig.backendType}, tier: ${profile.tier}, " +
                            "maxTokens: ${resolvedConfig.maxTokens} (requested: ${config.maxTokens})")

                        // Sanity-check quantization before spending 10-30s initializing.
                        QuantizationVerifier.verify(
                            modelFile = File(resolvedConfig.modelPath),
                            expectedBytes = estimateExpectedBytes(resolvedConfig.modelPath),
                        )

                        val created = createEngineWithFallback(resolvedConfig)
                        val eng = created.engine
                        val backendType = created.backend
                        val createdConversation = try {
                            eng.createConversation(buildConversationConfig(backendType, resolvedConfig))
                        } catch (e: Throwable) {
                            safeClose(eng, "engine")
                            // L3 (#2665): a handled failure — clear the marker unless the guard was
                            // active (M1 rule), so the next launch stays guarded until the guard clears.
                            // L2: the back-off retries stay.
                            if (!created.killGuardActive) {
                                persistFloat32KillGuard(float32KillGuardOnFailure(readFloat32KillGuardState()))
                            }
                            throw e
                        } finally {
                            resetExperimentalFlags()
                        }
                        engine = eng
                        conversation = createdConversation
                        installedConfig = resolvedConfig
                        _conversationEpoch.update { it + 1 }
                        conversationDirty = false
                        conversationPoisoned = false
                        chatConfig = resolvedConfig
                        _activeBackend.value = backendType
                        _resolvedMaxTokens.value = resolvedConfig.maxTokens
                        gpuResetCount = 0
                        nativeBroken = false
                        loadReason = created.reason
                        _isReady.value = true
                        activeEngineActivation = created.activation

                        // #2665 kill guard: READY alone is not proof a FLOAT32 init survived — the
                        // process can be killed soon after (M3). The marker clears on the first
                        // completed FLOAT32 generation or the survival timer. A guarded
                        // default-precision launch counts at most one clean launch per process (M2).
                        val countCleanLaunch =
                            created.reason == EngineInitReason.FLOAT32_PREVIOUS_INIT_DIED && !killGuardLaunchCounted
                        if (countCleanLaunch) killGuardLaunchCounted = true
                        val updatedKillGuard = float32KillGuardOnReady(created.killGuardState, countCleanLaunch)
                        if (updatedKillGuard != created.killGuardState) persistFloat32KillGuard(updatedKillGuard)
                        if (created.activation == ActivationDataType.FLOAT32) {
                            killGuardFloat32ProofPending = true
                            val survivalMs = float32KillGuardSurvivalOverrideMs ?: FLOAT32_KILL_GUARD_SURVIVAL_MS
                            killGuardSurvivalJob = CoroutineScope(LlmDispatcher + SupervisorJob()).launch {
                                delay(survivalMs)
                                clearFloat32KillGuardProof()
                            }
                        }

                        Log.i(TAG, "Engine ready — backend: $backendType, maxTokens: ${resolvedConfig.maxTokens}")
                        val activation = when (created.activation) {
                            null -> EngineActivation.DEFAULT
                            ActivationDataType.FLOAT32 -> EngineActivation.FLOAT32
                            else -> EngineActivation.OTHER
                        }
                        // Read after the conversation exists, so the figure includes its buffers (#2392).
                        val memAvailableAfterBytes = readMemAvailableBytes()
                        // READY logs seven fields; JANDAL_EVENT_MAX_FIELDS (8) drops extra keys silently.
                        // Raise the cap before adding one (the READY test guards these keys).
                        JandalEvents.record(
                            "engine", "init_stage",
                            "stage" to ModelInitStage.READY,
                            "backend" to backendType,
                            "activation" to activation,
                            "reason" to created.reason,
                            "total_ram_mb" to created.totalRamBytes / (1024 * 1024),
                            "mem_before_mb" to created.memAvailableBeforeBytes?.div(1024 * 1024),
                            "mem_after_mb" to memAvailableAfterBytes?.div(1024 * 1024),
                        )
                    }
                } finally {
                    InferenceLoadingService.stop(context)
                }
            } catch (error: CancellationException) {
                if (engine == null || conversation == null) {
                    _isReady.value = false
                    JandalEvents.record("engine", "init_stage", "stage" to ModelInitStage.CANCELLED)
                }
                throw error
            } catch (error: Exception) {
                _isReady.value = false
                JandalEvents.record("engine", "init_stage", "stage" to ModelInitStage.FAILED)
                throw error
            }
        }
    }

    /**
     * Release native objects left behind by a failed reset/restart before allocating a replacement.
     * Wait for any in-flight generation before closing, since its conversation is not thread-safe.
     */
    private suspend fun closeUnreadyNativeState() {
        if (_isReady.value || (engine == null && conversation == null)) return

        generationMutex.withLock {
            if (_isReady.value) return@withLock

            val staleConversation = conversation
            val staleEngine = engine
            chatConfig = null
            installedConfig = null
            _activeBackend.value = null
            _resolvedMaxTokens.value = 0

            var closeFailure: Exception? = null
            var conversationCloseFailure: Conversation? = null
            var engineCloseFailure: Engine? = null
            try {
                // Bounded (#2562): a stuck close abandons the handles instead of hanging initialize().
                if (staleConversation != null) boundedNative("close stale conversation") { staleConversation.close() }
            } catch (error: Exception) {
                conversationCloseFailure = staleConversation
                closeFailure = error
            }
            // Detached before its close: an abandonment then never queues a second close for this engine.
            engine = null
            try {
                if (staleEngine != null) boundedNative("close stale engine") { staleEngine.close() }
            } catch (error: Exception) {
                engineCloseFailure = staleEngine
                if (closeFailure == null) {
                    closeFailure = error
                } else {
                    closeFailure.addSuppressed(error)
                }
            }

            if (nativeBroken) {
                // A stuck close abandoned the handles. They must not be restored, or they would be closed again (#2562).
                conversation = null
                engine = null
            } else {
                // Preserve any object whose close failed so a later retry can release it again.
                conversation = conversationCloseFailure
                engine = engineCloseFailure
            }
            closeFailure?.let {
                throw InferenceException(
                    "Could not release the previous native engine before retrying initialization.",
                    it,
                )
            }
        }
    }

    private fun isPeriodicGpuRestartEnabled(): Boolean {
        if (!BuildConfig.DEBUG) return false
        val enabled = Settings.Global.getInt(
            context.contentResolver,
            DEBUG_GPU_RESTART_SETTING,
            0,
        ) == 1
        return shouldEnableGpuEngineRestart(BuildConfig.DEBUG, enabled)
    }

    /** Debug builds only: the [DEBUG_THINKING_WALL_CLOCK_SETTING] override in ms, or null when unset (#2419). */
    private fun debugThinkingWallClockMs(): Long? = debugSettingMs(DEBUG_THINKING_WALL_CLOCK_SETTING)

    /** Debug builds only: the thinking cap is on, with the real Gemma-4 thought delimiters (#2884). Never in a release build. */
    private fun debugThinkingCapEnabled(): Boolean =
        BuildConfig.DEBUG && debugSettingMs(DEBUG_THINKING_CAP_SETTING) == 1L

    /** Debug builds only: a forced thinking budget in tokens, or null when unset (#2884). */
    private fun debugThinkingCapBudget(): Int? =
        if (BuildConfig.DEBUG && debugThinkingCapEnabled()) debugSettingMs(DEBUG_THINKING_CAP_BUDGET_SETTING)?.toInt() else null

    /** Debug builds only: the [DEBUG_IDLE_AFTER_TEXT_SETTING] override in ms, or null when unset (#2595). */
    private fun debugIdleAfterTextMs(): Long? = debugSettingMs(DEBUG_IDLE_AFTER_TEXT_SETTING)

    private fun debugSettingMs(name: String): Long? {
        if (!BuildConfig.DEBUG) return null
        return try {
            Settings.Global.getLong(context.contentResolver, name, 0L).takeIf { it > 0 }
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun resetConversation() {
        withContext(LlmDispatcher) {
            val eng = engine ?: return@withContext
            val config = chatConfig ?: return@withContext
            val backend = _activeBackend.value ?: BackendType.CPU

            // Periodic full restarts are disabled by default; the debug-only global setting
            // enables the historical #1293 interval for same-build A/B validation in #1756.
            val restartDecision = checkGpuRestartNeeded(
                gpuResetCount,
                backend,
                restartEnabled = isPeriodicGpuRestartEnabled(),
            )
            if (restartDecision.shouldRestart) {
                Log.i(TAG, "resetConversation: full engine restart after " +
                    "$GPU_ENGINE_RESTART_INTERVAL GPU resets")
                if (_isGenerating.value) {
                    Log.d(TAG, "resetConversation: signalling cancellation before full engine restart")
                    cancelGeneration()
                }
                generationMutex.withLock {
                    _isGenerating.value = false
                }
                restartEngine(config, "resetConversation")
                gpuResetCount = restartDecision.updatedCount
                return@withContext
            }
            gpuResetCount = restartDecision.updatedCount
            if (!conversationDirty && conversation != null && !_isGenerating.value && installedConfig == config) {
                Log.d(TAG, "resetConversation: conversation clean, skipping rebuild")
                return@withContext
            }

            // Signal any active generation to stop so it releases generationMutex promptly.
            if (_isGenerating.value) {
                Log.d(TAG, "resetConversation: signalling cancellation to active generation")
                cancelGeneration()
            }

            // Wait for generationMutex so we don't close the conversation while
            // generate() or generateOnce() is suspended mid-flight using it.
            generationMutex.withLock {
                val old = conversation
                conversation = null
                closeConversationBounded(old, "conversation")
                try {
                    conversation = createConversationRebuild(eng, backend, config, "resetConversation")
                } finally {
                    resetExperimentalFlags()
                }
                _isGenerating.value = false
            }
        }
    }

    /**
     * Finish a full restart even if the UI coroutine that requested it is cancelled. On failure,
     * leave the engine unavailable and propagate a retryable initialization error to the caller.
     */
    private suspend fun restartEngine(config: ModelConfig, reason: String) {
        withContext(NonCancellable) {
            try {
                shutdown()
                initialize(config)
                check(_isReady.value) { "Initialization completed without a ready engine" }
                Log.i(TAG, "$reason: full engine restart complete")
            } catch (error: CancellationException) {
                _isReady.value = false
                throw InferenceException("Engine restart failed; retry model initialization.", error)
            } catch (error: Exception) {
                _isReady.value = false
                throw InferenceException("Engine restart failed; retry model initialization.", error)
            }
        }
    }


    /**
     * Discard the partially processed conversation after a tool result was withheld.
     *
     * Called by generate() while it still owns generationMutex. Conversation.close() deletes the
     * native conversation; LiteRT-LM's SessionAdvanced destructor waits for its session
     * tasks before releasing the session, so the next generation cannot reuse this partial turn.
     */
    private suspend fun resetConversationAfterToolAbort() {
        val oldConversation = conversation
        conversation = null
        try {
            if (oldConversation != null) boundedNative("close aborted conversation") { oldConversation.close() }
        } catch (e: Exception) {
            _isReady.value = false
            throw InferenceException("Failed to close aborted native conversation; engine is unavailable", e)
        }

        val eng = engine ?: run {
            _isReady.value = false
            return
        }
        val config = chatConfig ?: run {
            _isReady.value = false
            return
        }
        val backend = _activeBackend.value ?: BackendType.CPU

        val restartDecision = checkGpuRestartNeeded(
            gpuResetCount,
            backend,
            restartEnabled = isPeriodicGpuRestartEnabled(),
        )
        if (restartDecision.shouldRestart) {
            Log.i(
                TAG,
                "resetConversationAfterToolAbort: full engine restart after " +
                    "$GPU_ENGINE_RESTART_INTERVAL GPU resets",
            )
            restartEngine(config, "resetConversationAfterToolAbort")
            gpuResetCount = restartDecision.updatedCount
            return
        }
        gpuResetCount = restartDecision.updatedCount

        try {
            conversation = createConversationRebuild(eng, backend, config, "toolAbort")
        } catch (e: Exception) {
            _isReady.value = false
            throw e
        } finally {
            resetExperimentalFlags()
        }
    }

    override suspend fun updateSystemPrompt(systemPrompt: String) {
        withContext(LlmDispatcher) {
            val config = chatConfig ?: return@withContext
            resetConversationForConfig(config.copy(systemPrompt = systemPrompt), "updateSystemPrompt")
        }
    }

    override suspend fun reconfigureConversation(config: ModelConfig) {
        withContext(LlmDispatcher) {
            val eng = engine ?: throw InferenceException(
                "Engine not initialized — cannot reconfigure conversation. Call initialize() first."
            )
            resetConversationForConfig(config, "reconfigure")
            Log.i(TAG, "Conversation reconfigured with new settings")
        }
    }

    override suspend fun shutdown() {
        withContext(LlmDispatcher) {
            _isReady.value = false
            loadReason = null
            _isGenerating.value = false
            // #2665 MEDIUM: the survival timer and proof state belong to the engine being shut down.
            killGuardSurvivalJob?.cancel()
            // L1 (#2665): the shutdown cancels the survival timer before the M3 proof completes.
            // The process was healthy enough to shut down, so a later cached-process kill is not an
            // FP32-init kill: clear the marker but keep the back-off retries.
            if (killGuardFloat32ProofPending) {
                persistFloat32KillGuard(float32KillGuardOnRelease(readFloat32KillGuardState()))
            }
            killGuardFloat32ProofPending = false
            activeEngineActivation = null
            // Detached before it is closed, so cancelGeneration never reaches it while the engine goes (#2490).
            val conv = detachConversation()
            safeCancel(conv)
            safeClose(conv, "conversation")
            safeClose(engine, "engine")
            installedConfig = null
            engine = null
            _activeBackend.value = null
            _resolvedMaxTokens.value = 0
            chatConfig = null
            Log.i(TAG, "Engine shut down")
        }
    }

    /**
     * Fire-and-forget release triggered by Android memory pressure.
     * Marks the engine as not-ready immediately (so callers stop sending work),
     * then tears down the session and weights on [LlmDispatcher].
     * The engine can be reloaded lazily via [initialize] on the next use.
     */
    override fun releaseForMemoryPressure() {
        if (!_isReady.value) return // Already unloaded — nothing to do
        if (_isGenerating.value) return // Don't interrupt active generation
        // #2674 LOW-4: the background timer and onTrimMemory can both call this. Hold generationMutex across the
        // flip, so a generation cannot start between the checks and the flip, and claim the ready flag with a
        // compare-and-set, so only one caller tears the engine down.
        if (!generationMutex.tryLock()) {
            // A native rebuild or close may be stuck under the mutex. Teardown would wait on the Engine monitor from
            // LlmDispatcher, so skip it: the engine stays loaded and the next memory-pressure event can retry (#2562).
            Log.w(TAG, "releaseForMemoryPressure skipped: generation mutex is held")
            return
        }
        try {
            if (engineHold.isHeld.value) { // #2692: a multi-call job is between its calls; retry when it ends
                engineHold.noteSkippedRelease()
                Log.i(TAG, "releaseForMemoryPressure skipped: a multi-call job holds the engine (#2692)")
                return
            }
            if (!_isReady.compareAndSet(true, false)) return // Another caller already claimed the release
            releasedThisProcess = true
            loadReason = null
            _isGenerating.value = false
        } finally {
            generationMutex.unlock()
        }
        _evictionEvents.tryEmit(Unit) // Notify observers before async teardown
        _conversationEpoch.update { it + 1 }
        CoroutineScope(LlmDispatcher + SupervisorJob()).launch {
            // #3264: under initializationMutex, so a user who comes back at this moment cannot start a load between the
            // flag above and this teardown. If a load did get in first, it closed the old engine itself
            // (closeUnreadyNativeState), and the engine here is the new one: leave it alone.
            initializationMutex.withLock {
                if (_isReady.value) return@withLock
                // #2665 MEDIUM: cancel the survival timer and reset the proof state with the engine,
                // before the teardown suspends on the native closes.
                killGuardSurvivalJob?.cancel()
                // L1 (#2665): the release cancels the survival timer before the M3 proof completes.
                // The process was healthy enough to handle the release, so a later cached-process kill
                // is not an FP32-init kill: clear the marker but keep the back-off retries.
                if (killGuardFloat32ProofPending) {
                    persistFloat32KillGuard(float32KillGuardOnRelease(readFloat32KillGuardState()))
                }
                killGuardFloat32ProofPending = false
                activeEngineActivation = null
                val conv = detachConversation()
                safeCancel(conv)
                safeClose(conv, "conversation")
                safeClose(engine, "engine")
                installedConfig = null
                engine = null
                _activeBackend.value = null
                chatConfig = null
                Log.i(TAG, "Engine released due to memory pressure")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Generation
    // -------------------------------------------------------------------------

    override fun generate(userMessage: String): Flow<GenerationResult> =
        generateInternal(
            userMessage = userMessage,
            debugLoadSkillProbeMode = null,
            debugTraceId = null,
        )

    override fun generateWithoutThinking(
        userMessage: String,
        debugTraceId: String?,
        finalRetry: Boolean,
    ): Flow<GenerationResult> =
        generateInternal(
            userMessage = userMessage,
            debugLoadSkillProbeMode = null,
            debugTraceId = debugTraceId,
            thinkingOverride = false,
            finalRetry = finalRetry,
        )

    override val thinkingCapDebugOverride: Boolean
        get() = debugThinkingCapEnabled()

    override fun generateWithThinkingBudget(
        userMessage: String,
        thinkingTokenBudget: Int,
        debugTraceId: String?,
    ): Flow<GenerationResult> =
        generateInternal(
            userMessage = userMessage,
            debugLoadSkillProbeMode = null,
            debugTraceId = debugTraceId,
            thinkingTokenBudget = thinkingTokenBudget,
        )

    override fun generateWithDebugTrace(
        userMessage: String,
        debugTraceId: String,
    ): Flow<GenerationResult> =
        generateInternal(
            userMessage = userMessage,
            debugLoadSkillProbeMode = null,
            debugTraceId = debugTraceId,
        )

    override fun generateDebugLoadSkillAbortProbe(debugTraceId: String?): Flow<GenerationResult> =
        generateInternal(
            userMessage = "",
            debugLoadSkillProbeMode = DebugLoadSkillProbeMode.ABORT_BEFORE_NATIVE_CONTINUATION,
            debugTraceId = debugTraceId,
        )

    override fun generateDebugLoadSkillNativeContinuationProbe(
        debugTraceId: String?,
    ): Flow<GenerationResult> {
        check(BuildConfig.DEBUG) { "Native load_skill continuation probe is DEBUG-only" }
        return generateInternal(
            userMessage = "",
            debugLoadSkillProbeMode = DebugLoadSkillProbeMode.SEND_NATIVE_CONTINUATION,
            debugTraceId = debugTraceId,
        )
    }

    private fun generateInternal(
        userMessage: String,
        debugLoadSkillProbeMode: DebugLoadSkillProbeMode?,
        debugTraceId: String?,
        thinkingOverride: Boolean? = null,
        finalRetry: Boolean = false,
        thinkingTokenBudget: Int? = null,
    ): Flow<GenerationResult> = callbackFlow {
        val lockRequestedAt = clockMs()
        generationMutex.lock()
        Log.d(TAG, "TTFT_STAGE engine generation_lock_wait_ms=${clockMs() - lockRequestedAt}")
        val lockReleased = AtomicBoolean(false)
        var serviceStarted = false

        fun releaseGenerationLock(stream: ActiveStreamGeneration?, lingerAfterCompletion: Boolean = false) {
            if (!lockReleased.compareAndSet(false, true)) return
            // #2665 M3: a normally completed chat generation is survival proof for a FLOAT32 init.
            if (lingerAfterCompletion) noteFloat32GenerationCompleted()
            activeStreamGeneration.compareAndSet(stream, null)
            _isGenerating.value = false
            try {
                if (serviceStarted) {
                    if (lingerAfterCompletion) InferenceGenerationService.stopAfterReply(context)
                    else InferenceGenerationService.stop(context)
                }
            } finally {
                generationMutex.unlock()
            }
        }

        // The final retry runs on a conversation built without the thought channel or the thinking instruction (#2419).
        // Withholding enable_thinking alone does not stop chain-of-thought. chatConfig keeps thinking on, so the next normal
        // send rebuilds back (installedConfigMismatch).
        val thinkingOffRetryConfig = chatConfig
            ?.takeIf { finalRetry && thinkingOverride == false && it.thinkingEnabled }
            ?.copy(thinkingEnabled = false)
        val conv = try {
            if (thinkingOffRetryConfig != null) {
                installConversationLocked(thinkingOffRetryConfig, freshHistory = false, reason = "thinkingOffRetry")
            } else if (conversationNeedsRebuildBeforeSend()) {
                replaceCancelledConversation()
            }
            conversation
        } catch (e: Exception) {
            close(InferenceException("Failed to replace cancelled conversation: ${e.message}", e))
            releaseGenerationLock(null)
            return@callbackFlow
        }
        if (conv == null) {
            close(InferenceException("Engine not initialized — call initialize() first"))
            releaseGenerationLock(null)
            return@callbackFlow
        }

        val start = clockMs()
        var firstTokenMs: Long = -1
        // Read from the watchdog coroutine as well as the native callback thread, so these are atomic (#2419).
        val visibleChunkCount = AtomicInteger(0)
        // Written on the native callback thread and read by the watchdog coroutine (#2419).
        val thinkingCharCount = AtomicInteger(0)
        // Everything the stream has fed to the thinking parser before any visible text (#2419). Thought can arrive as raw text the
        // parser holds back, so thinkingCharCount alone can stay at zero on a runaway pass.
        val fedCharsBeforeVisible = AtomicInteger(0)
        // Wall-clock backstop inputs (#2419): when the first thought callback arrived, and when any callback last arrived.
        val thinkingStartedMs = AtomicLong(-1L)
        // When the current send began. Reset per send, like thinkingStartedMs, so a tool continuation is timed from its own start (#2591).
        val sendStartedMs = AtomicLong(start)
        // Prefill allowance for the send timeout, from this pass's prompt size. An explicit override drops it, so a short
        // test or device value bounds the whole pass (#2591).
        // An explicit override (test or debug setting) drops every prefill allowance, so the value bounds the whole pass (#2591, #2603).
        val prefillOverridden = thinkingWallClockOverrideMs != null || debugThinkingWallClockMs() != null
        val sendAllowanceMs = if (prefillOverridden) {
            0L
        } else {
            prefillAllowanceMs((chatConfig?.systemPrompt?.length ?: 0) + userMessage.length)
        }
        val lastCallbackMs = AtomicLong(start)
        // True once a callback has arrived since the current send started. Before it, the send is still prefilling (#2833).
        val callbackSinceSend = AtomicBoolean(false)
        // When the last visible token was emitted, or when a tool finished (#2595). The idle cut after text is measured from this.
        val lastVisibleMs = AtomicLong(start)
        val idleAfterTextMs = idleAfterTextOverrideMs ?: debugIdleAfterTextMs() ?: PASS_IDLE_AFTER_TEXT_MS
        // Extra idle time for the first visible token after a tool: the continuation prefills the tool's response (#2603, M2).
        // Set when a tool ends, cleared by the next visible token.
        val idleAllowanceMs = AtomicLong(0L)
        // The idle bound from the last activity. Activity is a visible token or any callback, so steady thought after text is not cut (#2603, L1).
        fun lastActivityMs(): Long = maxOf(lastVisibleMs.get(), lastCallbackMs.get())
        fun idleLimitMs(): Long = idleAfterTextMs + idleAllowanceMs.get()
        var lastTracedFedChars = 0
        // Set once a runaway pass is cut; completed by the last send's terminal native callback (#2419). The cut waits for it
        // before releasing the lock, so the retry's conversation rebuild never closes the conversation under a running decode.
        val thinkingCut = AtomicBoolean(false)
        // The current send's terminal callback. Each send (the prompt, then each tool continuation) gets its own.
        val sendSettled = AtomicReference(CompletableDeferred(Unit))
        // A tool other than load_skill has run in this pass: it may have had side effects, so the pass is never cut (#2419).
        val sideEffectToolRan = AtomicBoolean(false)
        // A tool is executing now. Set under the terminal lock with sideEffectToolRan, and never cut while set: a cut
        // during a tool would end the turn while the action still runs, and the user would repeat it (#2591).
        // A tool that never returns blocks the cut by design, so each tool relies on its own IO or network timeout (#2591).
        val toolInFlight = AtomicBoolean(false)
        // thinkingOverride = false drops thinking for this send only: the per-send enable_thinking flag is withheld below (#2419).
        val thinkingEnabledForGeneration = chatConfig?.thinkingEnabled == true && thinkingOverride != false
        val thinkingStateMachine = ThinkingStreamStateMachine(
            thinkingEnabled = thinkingEnabledForGeneration,
            onAmbiguousProtocol = { length ->
                Log.w(TAG, "thinking_parser: withheld ambiguous protocol fragment len=$length")
            },
        )
        val eventSeq = java.util.concurrent.atomic.AtomicInteger(0)
        val generationId = if (BuildConfig.DEBUG) {
            safeDebugGenerationId(debugTraceId) ?: "gen_$start"
        } else {
            "gen_$start"
        }

        fun emitVisibleToken(delta: String) {
            if (delta.isEmpty()) return
            if (containsProtocolSyntaxOrPrefix(delta)) {
                Log.w(TAG, "thinking_parser: blocked unsafe visible delta len=${delta.length.coerceAtMost(256)}")
                return
            }
            if (firstTokenMs < 0) {
                firstTokenMs = clockMs() - start
                Log.i(TAG, "TTFT (Time to First Token): ${firstTokenMs}ms [backend=${_activeBackend.value}]")
            }
            visibleChunkCount.incrementAndGet()
            lastVisibleMs.set(clockMs())
            idleAllowanceMs.set(0L)
            trySend(GenerationResult.Token(delta))
        }

        // A pass that showed visible text then went silent past the idle bound (#2595). The partial text is kept and the
        // flow ends with Complete(interruptedAfterText). Checked under the terminal lock, and never while a tool runs.
        // Returns false when the cut was refused (a tool started or a token raced the locked check), so the watchdog keeps running (#2603 review H2).
        fun cutIdleAfterText(stream: ActiveStreamGeneration): Boolean {
            val cut = stream.cutThinkingBudget(
                stillRunaway = {
                    !toolInFlight.get() && isIdleAfterTextTimedOut(
                        visibleChunks = visibleChunkCount.get(),
                        lastVisibleMs = lastActivityMs(),
                        nowMs = clockMs(),
                        limitMs = idleLimitMs(),
                    )
                },
            ) {
                thinkingCut.set(true)
                Log.w(
                    TAG,
                    "thinking_trace watchdog_cut reason=pass_idle_after_text visibleChunks=${visibleChunkCount.get()} " +
                        "idle_ms=${clockMs() - lastActivityMs()} " +
                        "elapsed_ms=${clockMs() - start} send_elapsed_ms=${clockMs() - sendStartedMs.get()} " +
                        "side_effect_tool=${sideEffectToolRan.get()}",
                )
                trySend(
                    GenerationResult.Complete(
                        durationMs = clockMs() - start,
                        interruptedAfterText = true,
                    ),
                )
                close()
            }
            if (!cut) Log.d(TAG, "thinking_trace idle_after_text_cut_skipped")
            return cut
        }

        // Shared by the char budget, the wall-clock backstop, and the send timeouts (#2591). A send timeout ends a pass that
        // ran a side-effecting tool too: the cut keeps the tool's result, and the caller never re-runs the tool.
        // Returns false when the cut was refused, so the watchdog keeps running (#2603 review H2).
        fun cutRunawayThinking(stream: ActiveStreamGeneration, reason: String): Boolean {
            val sendTimeout = reason.startsWith(WATCHDOG_SEND_TIMEOUT_PREFIX)
            return stream.cutThinkingBudget(
                // Checked under the terminal lock, the same lock the tool-in-flight flag is set under (#2591).
                stillRunaway = {
                    visibleChunkCount.get() == 0 && !toolInFlight.get() && (sendTimeout || !sideEffectToolRan.get())
                },
            ) {
                thinkingCut.set(true)
                Log.w(
                    TAG,
                    "thinking_trace watchdog_cut reason=$reason thought_tokens=" +
                        "${maxOf(thinkingCharCount.get(), fedCharsBeforeVisible.get()) / THINKING_CHARS_PER_TOKEN} " +
                        "elapsed_ms=${clockMs() - start} send_elapsed_ms=${clockMs() - sendStartedMs.get()} " +
                        "budget_tokens=$THINKING_BUDGET_TOKENS thought_started=${thinkingStartedMs.get() >= 0} " +
                        "side_effect_tool=${sideEffectToolRan.get()} final_retry=$finalRetry visibleChunks=0",
                )
                trySend(GenerationResult.Complete(durationMs = clockMs() - start))
                close()
            }
        }

        fun emitEmission(emission: ThinkingStreamEmission) {
            emission.thinkingDeltas.forEach { delta ->
                if (delta.isEmpty()) return@forEach
                thinkingCharCount.addAndGet(delta.length)
                trySend(GenerationResult.Thinking(delta))
            }
            emission.responseDeltas.forEach(::emitVisibleToken)
        }

        val thinkingContext: Map<String, Any> =
            if (thinkingEnabledForGeneration) mapOf("enable_thinking" to true) else emptyMap()
        // The cap rides on the initial send only, per send (#2884). A tool continuation carries none, as on dev. Debug builds may force a budget.
        val capState = thinkingCapState(debugThinkingCapEnabled())
        val cappedBudget = if (capState.capped && thinkingEnabledForGeneration && !finalRetry) {
            debugThinkingCapBudget() ?: thinkingTokenBudget
        } else {
            null
        }
        val initialThinkingConfig = thinkingConfigFor(cappedBudget)
        val stream = ActiveStreamGeneration(conv) { cause -> close(cause) }
        activeStreamGeneration.set(stream)

        // Timer-based watchdog (#2419). A stuck native stream sends no callbacks, so this cannot depend on one. Both cuts run
        // here, never inside a native callback, so native cancel is not called from LiteRT-LM's own callback thread.
        // Debug builds log a trace line every THINKING_TRACE_EVERY_CHARS fed chars and when callbacks go silent. Every build
        // cuts a pass with no visible text that has thought past THINKING_BUDGET_TOKENS or THINKING_WALL_CLOCK_MS. A send with
        // no visible text past its send timeout is cut too, including the final retry, a tool continuation, and a pass that
        // never reports a thought (#2591). Never while a tool is executing (toolInFlight).
        val wallClockMs = thinkingWallClockOverrideMs ?: debugThinkingWallClockMs() ?: THINKING_WALL_CLOCK_MS
        val watchdogTickMs = thinkingWatchdogTickOverrideMs ?: THINKING_WATCHDOG_TICK_MS
        val thinkingWatchdog = launch {
            var lastSilenceLogMs = 0L
            while (true) {
                delay(watchdogTickMs)
                if (!stream.isActive()) return@launch
                if (visibleChunkCount.get() > 0) {
                    // Visible text has started: only the idle bound from the last token applies (#2595). The thought
                    // budgets below never cut a pass with visible text.
                    if (!toolInFlight.get() &&
                        isIdleAfterTextTimedOut(
                            visibleChunks = visibleChunkCount.get(),
                            lastVisibleMs = lastActivityMs(),
                            nowMs = clockMs(),
                            limitMs = idleLimitMs(),
                        ) &&
                        cutIdleAfterText(stream)
                    ) {
                        return@launch
                    }
                    continue
                }
                val now = clockMs()
                if (BuildConfig.DEBUG) {
                    val silentMs = now - lastCallbackMs.get()
                    if (silentMs >= THINKING_SILENCE_WATCHDOG_MS && now - lastSilenceLogMs >= THINKING_SILENCE_WATCHDOG_MS) {
                        lastSilenceLogMs = now
                        Log.w(
                            TAG,
                            "thinking_trace watchdog_no_callback silent_ms=$silentMs fed_chars=${fedCharsBeforeVisible.get()} " +
                                "elapsed_ms=${now - start} thought_started=${thinkingStartedMs.get() >= 0}",
                        )
                    }
                }
                val thoughtStarted = thinkingStartedMs.get().takeIf { it >= 0 }
                val sendTimedOut = isSendWithoutVisibleTextTimedOut(
                    visibleChunks = visibleChunkCount.get(),
                    sendStartMs = sendStartedMs.get(),
                    nowMs = now,
                    limitMs = wallClockMs + sendAllowanceMs,
                )
                val reason = when {
                    // A side-effecting tool ran: the char budget and thought clock stay off, so a cut cannot make the
                    // blank-response retry run the tool again. Only the send timeout ends the pass, with the tool's result (#2591).
                    sideEffectToolRan.get() ->
                        if (sendTimedOut) "${WATCHDOG_SEND_TIMEOUT_PREFIX}side_effect" else null
                    // The final retry has no thought channel, so the thought budgets do not apply. It is still bounded (#2591).
                    finalRetry -> if (sendTimedOut) "${WATCHDOG_SEND_TIMEOUT_PREFIX}final_retry" else null
                    isThinkingBudgetExceeded(visibleChunkCount.get(), fedCharsBeforeVisible.get()) -> "thinking_budget_exceeded"
                    isThinkingWallClockExceeded(visibleChunkCount.get(), thoughtStarted, now, wallClockMs) ->
                        "thinking_wallclock_exceeded"
                    // One send-timeout branch for every other pass with no visible text (#2591). A thinking pass with a
                    // started thought is bounded by the thought clock above; this branch covers the rest, including
                    // thinking-off passes, which had no bound before.
                    sendTimedOut && (!thinkingEnabledForGeneration || thoughtStarted == null) ->
                        if (thinkingEnabledForGeneration) "${WATCHDOG_SEND_TIMEOUT_PREFIX}no_thought"
                        else "${WATCHDOG_SEND_TIMEOUT_PREFIX}no_visible_text"
                    else -> null
                } ?: if (
                    // Silent past the bound with no visible text (#2833). It is the fallback, so the existing reasons above keep
                    // their names. Before the first callback the limit is the old send timeout; after one, the plain 30 s.
                    isNoCallbackPassTimedOut(
                        visibleChunks = visibleChunkCount.get(),
                        silentSinceMs = maxOf(lastCallbackMs.get(), sendStartedMs.get()),
                        nowMs = now,
                        limitMs = noCallbackLimitMs(callbackSinceSend.get(), sendTimeoutMs = wallClockMs + sendAllowanceMs),
                    )
                ) {
                    "${WATCHDOG_SEND_TIMEOUT_PREFIX}no_callback"
                } else {
                    null
                }
                // A refused cut keeps the watchdog running: the next tick checks again (#2603 review H2).
                if (reason != null && cutRunawayThinking(stream, reason)) return@launch
            }
        }

        val toolCallCount = AtomicInteger(0)
        val sendAttemptCounter = if (BuildConfig.DEBUG) AtomicInteger(0) else null

        fun sendMessageToConversation(
            stage: String,
            startEvent: String = "send_start",
            send: (MessageCallback) -> Unit,
        ) {
            conversationDirty = true
            stream.whileActive {
                // Budget and clock are per send: a tool continuation starts from zero (#2419).
                fedCharsBeforeVisible.set(0)
                thinkingStartedMs.set(-1L)
                sendStartedMs.set(clockMs())
                callbackSinceSend.set(false)
                lastTracedFedChars = 0
                val settled = CompletableDeferred<Unit>()
                sendSettled.set(settled)
                val sendAttempt = sendAttemptCounter?.incrementAndGet() ?: 0
                if (BuildConfig.DEBUG) {
                    Log.d(
                        TAG,
                        "generation_diagnostic generation_id=$generationId send_attempt=$sendAttempt " +
                            "stage=$stage event=$startEvent",
                    )
                }
                try {
                    val callback =
                        object : MessageCallback {
                            @Volatile
                            private var pendingToolResponse: Message? = null
                            @Volatile
                            private var continuationScheduled = false

                            override fun onMessage(message: Message) {
                                if (continuationScheduled || !stream.isActive()) return
                                if (message.toolCalls.isNotEmpty()) {
                                    if (BuildConfig.DEBUG) {
                                        val toolNames = message.toolCalls.joinToString(",") { it.name.take(64) }
                                        Log.d(
                                            TAG,
                                            "generation_diagnostic generation_id=$generationId " +
                                                "send_attempt=$sendAttempt stage=$stage event=tool_call_received " +
                                                "tool_names=$toolNames count=${message.toolCalls.size}",
                                        )
                                    }
                                    if (toolCallCount.incrementAndGet() > RECURRING_TOOL_CALL_LIMIT) {
                                        stream.finish {
                                            close(
                                                InferenceException(
                                                    "Exceeded recurring tool call limit of " +
                                                        RECURRING_TOOL_CALL_LIMIT,
                                                ),
                                            )
                                        }
                                        return
                                    }

                                    // The clock pauses while tools run; the continuation send restarts it (#2419).
                                    thinkingStartedMs.set(-1L)
                                    // Marked under the terminal lock, so a cut decided at the same moment sees it (#2419).
                                    val sideEffecting = message.toolCalls.any { it.name != READ_ONLY_TOOL_NAME }
                                    // toolInFlight is set in the same locked call, so no cut can land between the two flags (#2591).
                                    if (!stream.whileActive {
                                            if (sideEffecting) sideEffectToolRan.set(true)
                                            toolInFlight.set(true)
                                        }
                                    ) return
                                    val toolResponses = ArrayList<Content>(message.toolCalls.size)
                                    var activeToolName = "unknown"
                                    // Size of the responses the continuation prefills, for its idle allowance (#2603, M2).
                                    var toolResultChars = 0
                                    try {
                                        for (toolCall in message.toolCalls) {
                                            if (!stream.isActive()) return
                                            val arguments = toolCallJsonSerializer
                                                .toJsonTree(toolCall.arguments)
                                                .asJsonObject
                                            val result = conv.toolManager.execute(toolCall.name, arguments)
                                            if (BuildConfig.DEBUG) {
                                                activeToolName = toolCall.name.take(64)
                                                val resultTokens = ContextWindowManager()
                                                    .estimateTokens(result.toString())
                                                Log.d(
                                                    TAG,
                                                    "generation_diagnostic generation_id=$generationId " +
                                                        "send_attempt=$sendAttempt stage=$stage " +
                                                        "event=tool_dispatch_result tool=$activeToolName " +
                                                        "returned=true serialized_result_tokens_estimate=$resultTokens",
                                                )
                                            }
                                            if (!stream.isActive()) return
                                            toolResultChars += result.toString().length
                                            toolResponses += Content.ToolResponse(toolCall.name, result)
                                        }
                                    } catch (e: Exception) {
                                        stream.finish {
                                            if (BuildConfig.DEBUG) {
                                                Log.d(
                                                    TAG,
                                                    "generation_diagnostic generation_id=$generationId " +
                                                        "send_attempt=$sendAttempt stage=$stage " +
                                                        "event=tool_dispatch_result tool=$activeToolName " +
                                                        "returned=false exception=${e.javaClass.simpleName} " +
                                                        "status=${liteRtStatusCode(e)}",
                                                )
                                            }
                                            Log.e(TAG, "Tool execution failed", e)
                                            close(InferenceException("Tool execution failed: ${e.message}", e))
                                        }
                                        return
                                    } finally {
                                        // The tool returned or failed: the send clock restarts from here, so a slow tool
                                        // does not count against the continuation's timeout (#2591). The clock restarts
                                        // before the flag clears, so a cut check never sees a stale start with the flag down.
                                        sendStartedMs.set(clockMs())
                                        callbackSinceSend.set(false)
                                        // The idle clock restarts too: the time a tool ran is not silence (#2595).
                                        lastVisibleMs.set(clockMs())
                                        // The continuation's first visible token gets the prefill allowance for the tool response (#2603, M2).
                                        idleAllowanceMs.set(if (prefillOverridden) 0L else prefillAllowanceMs(toolResultChars))
                                        toolInFlight.set(false)
                                    }

                                    if (stream.isActive()) {
                                        pendingToolResponse = Message.tool(Contents.of(toolResponses))
                                    }
                                    return
                                }

                                stream.whileActive {
                                    val channelDelta = message.channels["thought"]
                                    val raw = message.toString()
                                    Log.d(
                                        TAG,
                                        "event_seq: $generationId seq=${eventSeq.incrementAndGet()} type=callback " +
                                            "channels=${message.channels.keys.sorted()} " +
                                            (if (DebugVerboseLog.active()) "thought=\"${channelDelta.orEmpty().replace("\n", "\\n").replace("\"", "\\\"").take(256)}\" " + "raw=\"${raw.replace("\n", "\\n").replace("\"", "\\\"").take(256)}\" " else "thoughtLen=${channelDelta.orEmpty().length} rawLen=${raw.length} ") +
                                            "toolCalls=${message.toolCalls.joinToString(";") { it.name }}",
                                    )
                                    lastCallbackMs.set(clockMs())
                                    callbackSinceSend.set(true)
                                    if (visibleChunkCount.get() == 0) {
                                        val addedChars = fedCharsForCallback(channelDelta, raw)
                                        val fed = fedCharsBeforeVisible.addAndGet(addedChars)
                                        if (addedChars > 0 && thinkingStartedMs.get() < 0) {
                                            thinkingStartedMs.set(clockMs())
                                        }
                                        if (BuildConfig.DEBUG && fed - lastTracedFedChars >= THINKING_TRACE_EVERY_CHARS) {
                                            lastTracedFedChars = fed
                                            Log.i(
                                                TAG,
                                                "thinking_trace fed_chars=$fed thinking_chars=${thinkingCharCount.get()} " +
                                                    "elapsed_ms=${clockMs() - start} " +
                                                    "since_thought_ms=${clockMs() - thinkingStartedMs.get()}",
                                            )
                                        }
                                    }
                                    emitEmission(
                                        thinkingStateMachine.consume(
                                            channelDelta = channelDelta,
                                            rawMessage = raw,
                                        ),
                                    )
                                }
                            }

                            override fun onDone() {
                                // This send's native task has ended, whatever the branch below (#2419).
                                try {
                                    onDoneInner()
                                } finally {
                                    settled.complete(Unit)
                                }
                            }

                            private fun onDoneInner() {
                                if (BuildConfig.DEBUG) {
                                    Log.d(
                                        TAG,
                                        "generation_diagnostic generation_id=$generationId " +
                                            "send_attempt=$sendAttempt stage=$stage event=on_done " +
                                            "tool_response_pending=${pendingToolResponse != null}",
                                    )
                                }
                                if (debugLoadSkillProbeMode ==
                                    DebugLoadSkillProbeMode.ABORT_BEFORE_NATIVE_CONTINUATION
                                ) {
                                    if (!stream.requiresConversationReset()) {
                                        stream.finish {
                                            close(
                                                InferenceException(
                                                    "DEBUG load_skill abort probe did not exceed its result budget",
                                                ),
                                            )
                                        }
                                    }
                                    return
                                }
                                val toolResponse = pendingToolResponse
                                if (toolResponse != null) {
                                    stream.whileActive {
                                        continuationScheduled = true
                                        sendMessageToConversation("tool_response") { callback ->
                                            conv.sendMessageAsync(toolResponse, callback, emptyMap())
                                        }
                                    }
                                    return
                                }
                                if (continuationScheduled) return
                                stream.finishNormally {
                                    try {
                                        emitEmission(thinkingStateMachine.finish())
                                        val durationMs = clockMs() - start
                                        val prefillTokenCount = logLiteRtBenchmarkInfo(conv, _activeBackend.value)
                                        val contextTokenCount = readContextTokenCount(conv)
                                        if (thinkingCharCount.get() > 0) {
                                            Log.d("KernelAI", "Thinking tokens: ${thinkingCharCount.get()} chars")
                                        }
                                        if (cappedBudget != null) {
                                            // Length only, never content (#2884).
                                            Log.i(TAG, "thinking_cap budget=$cappedBudget delimiters=${capState.delimiterName} thought_chars=${thinkingCharCount.get()}")
                                        }
                                        Log.i(
                                            TAG,
                                            "Generation complete: total=${durationMs}ms, TTFT=${firstTokenMs}ms, " +
                                                "visibleChunks=${visibleChunkCount.get()} [backend=${_activeBackend.value}] " +
                                                thermalLogFields(context),
                                        )
                                        Log.d(
                                            TAG,
                                            "event_seq: $generationId seq=${eventSeq.incrementAndGet()} type=complete " +
                                                "callbacks=${visibleChunkCount.get()} thinkingChars=${thinkingCharCount.get()}",
                                        )
                                        if (BuildConfig.DEBUG) Log.d(TAG, "VoiceTiming lastToken epochMs=${clockMs()}")
                                        trySend(
                                            GenerationResult.Complete(
                                                durationMs = durationMs,
                                                prefillTokenCount = prefillTokenCount,
                                                contextTokenCount = contextTokenCount,
                                            ),
                                        )
                                    } finally {
                                        close()
                                    }
                                }
                            }

                            override fun onError(throwable: Throwable) {
                                try {
                                    onErrorInner(throwable)
                                } finally {
                                    settled.complete(Unit)
                                }
                            }

                            private fun onErrorInner(throwable: Throwable) {
                                if (continuationScheduled) return
                                markConversationPoisoned(conv)
                                if (BuildConfig.DEBUG) {
                                    Log.d(
                                        TAG,
                                        "generation_diagnostic generation_id=$generationId " +
                                            "send_attempt=$sendAttempt stage=$stage event=on_error " +
                                            "exception=${throwable.javaClass.simpleName} " +
                                            "status=${liteRtStatusCode(throwable)}",
                                    )
                                }
                                stream.finish {
                                    if (throwable is CancellationException) {
                                        Log.i(TAG, "Generation cancelled by user ${thermalLogFields(context)}")
                                        close()
                                    } else {
                                        Log.e(TAG, "Generation error ${thermalLogFields(context)}", throwable)
                                        close(liteRtGenerationFailure("Generation failed: ${throwable.message}", throwable))
                                    }
                                }
                            }
                        }
                    send(callback)
                    if (BuildConfig.DEBUG &&
                        debugLoadSkillProbeMode == DebugLoadSkillProbeMode.SEND_NATIVE_CONTINUATION &&
                        stage == "tool_response"
                    ) {
                        Log.i(
                            TAG,
                            "debug_load_skill_native_continuation_probe=tool_response_submitted " +
                                "send_attempt=$sendAttempt",
                        )
                    }
                } catch (e: Exception) {
                    if (BuildConfig.DEBUG) {
                        Log.d(
                            TAG,
                            "generation_diagnostic generation_id=$generationId " +
                                "send_attempt=$sendAttempt stage=$stage event=send_throw " +
                                "exception=${e.javaClass.simpleName} status=${liteRtStatusCode(e)}",
                        )
                    }
                    stream.finish {
                        close(liteRtGenerationFailure("sendMessageAsync failed: ${e.message}", e))
                    }
                }
            }
        }

        try {
            var replyHeld = false
            if (stream.whileActive {
                    replyHeld = InferenceGenerationService.start(context)
                    serviceStarted = replyHeld
                    _isGenerating.value = true
                }
            ) {
                if (!replyHeld) {
                    stream.finish { close(BackgroundStartRefusedException()) }
                } else if (debugLoadSkillProbeMode != null) {
                    sendMessageToConversation("synthetic_tool_callback", startEvent = "callback_start") { callback ->
                        val probeMarker =
                            if (debugLoadSkillProbeMode ==
                                DebugLoadSkillProbeMode.ABORT_BEFORE_NATIVE_CONTINUATION
                            ) {
                                "debug_load_skill_abort_probe=synthetic_tool_callback"
                            } else {
                                "debug_load_skill_native_continuation_probe=synthetic_tool_callback"
                            }
                        Log.i(TAG, probeMarker)
                        callback.onMessage(
                            Message.model(
                                toolCalls = listOf(
                                    ToolCall(
                                        name = "load_skill",
                                        arguments = mapOf("skill_name" to "run_intent"),
                                    ),
                                ),
                            ),
                        )
                        callback.onDone()
                    }
                } else {
                    sendMessageToConversation("initial_prompt") { callback ->
                        conv.sendMessageAsync(
                            Contents.of(Content.Text(userMessage)),
                            callback,
                            thinkingContext,
                            thinkingConfig = initialThinkingConfig,
                        )
                    }
                }
            }
        } catch (e: Exception) {
            stream.finish {
                close(liteRtGenerationFailure("sendMessageAsync failed: ${e.message}", e))
            }
        }

        try {
            awaitClose {
                thinkingWatchdog.cancel()
                stream.cancelFromCollector()
            }
        } finally {
            try {
                if (thinkingCut.get()) {
                    // The cut cancelled native work. Wait, bounded, for its terminal callback before the lock goes to the
                    // retry, whose rebuild closes this conversation (#2419, as #2418 does for one-shots).
                    withContext(kotlinx.coroutines.NonCancellable) {
                        val settleMs = thinkingCutSettleOverrideMs ?: NATIVE_SETTLE_TIMEOUT_MS
                        if (withTimeoutOrNull(settleMs) { sendSettled.get().await() } == null) {
                            // Closing it now could free it under a running decode: the next rebuild leaves it open instead.
                            unsettledConversation = conv
                            Log.w(TAG, "thinking cut: native work did not settle within ${settleMs}ms; its close will be skipped")
                        }
                    }
                }
                if (stream.requiresConversationReset()) {
                    if (serviceStarted) {
                        serviceStarted = false
                        try {
                            InferenceGenerationService.stop(context)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to stop generation service before tool-abort reset", e)
                        }
                    }
                    withContext(kotlinx.coroutines.NonCancellable) {
                        resetConversationAfterToolAbort()
                    }
                    if (debugLoadSkillProbeMode ==
                        DebugLoadSkillProbeMode.ABORT_BEFORE_NATIVE_CONTINUATION
                    ) {
                        Log.i(TAG, "debug_load_skill_abort_probe=conversation_recreated")
                    }
                }
            } catch (e: Exception) {
                _isReady.value = false
                Log.e(TAG, "Failed to reset conversation after tool-result abort", e)
                throw e
            } finally {
                releaseGenerationLock(stream, lingerAfterCompletion = stream.completedNormally())
            }
        }
    }.flowOn(LlmDispatcher)

    /**
     * Sets [oneShotConversation]. No lock: a blocking lock here would hang the one-shot on LlmDispatcher while it holds
     * generationMutex, if a native close holds the close lock (#2562). [cancelGeneration] re-checks the handle under the lock.
     */
    private fun setOneShotConversation(conv: Conversation?) {
        oneShotConversation = conv
    }

    override fun cancelGeneration() {
        val activeStream = activeStreamGeneration.get()
        if (activeStream != null) {
            activeStream.cancelAndClose()
            return
        }
        // No chat stream: a one-shot generation may be running on the shared conversation. Record the Stop first, so a
        // one-shot that has not sent yet stops before its send (#2490).
        val readOneShotId = activeOneShotId.get()
        readOneShotId.takeIf { it != 0L }?.let { pendingOneShotCancelId.set(it) }
        cancelGenerationRaceTestHook?.invoke()
        // A close in progress holds the lock: never block the caller on it. The one-shot then still owns _isGenerating
        // and clears it when it ends. Clearing it here would let a later Stop or a teardown treat a running decode as
        // idle (#2490).
        val lock = conversationCloseLock
        if (lock.tryLock()) {
            try {
                // Re-checked under the lock (#2833). Only the handle the one-shot installed is cancelled, and only while
                // that same one-shot is still active and no chat stream has started since the read.
                val oneShotConv = oneShotConversation
                if (readOneShotId != 0L &&
                    oneShotConv != null &&
                    activeOneShotId.get() == readOneShotId &&
                    activeStreamGeneration.get() == null &&
                    _isGenerating.value
                ) {
                    cancelConversation(oneShotConv)
                }
            } catch (e: Exception) {
                // Closed after the read: cancelProcess() throws before any native call.
                Log.w(TAG, "cancelGeneration: one-shot cancel failed — ignoring", e)
            } finally {
                lock.unlock()
            }
            // Cleared only if the one-shot read above is still the active one, and no chat stream has taken over (#2833).
            if (activeOneShotId.get() == readOneShotId && activeStreamGeneration.get() == null) {
                _isGenerating.value = false
            }
        } else {
            Log.d(TAG, "cancelGeneration: conversation close in progress; one-shot stop deferred to its send")
        }
        InferenceGenerationService.stop(context)
    }

    override fun abortGenerationBeforeToolContinuation() {
        activeStreamGeneration.get()?.abortBeforeToolContinuation()
    }


    /**
     * Generate a response using an **isolated conversation** that does not share KV
     * cache state with the active chat. Acquires [generationMutex] — if the engine
     * is currently generating, this suspends until the active generation completes.
     */
    override suspend fun generateOnce(
        prompt: String,
        systemPrompt: String?,
        thinkingEnabled: Boolean?,
        stopOnFirstJsonObject: Boolean,
    ): String =
        when (val outcome = generateOnceOutcome(prompt, systemPrompt, thinkingEnabled, stopOnFirstJsonObject)) {
            is OneShotOutcome.Completed -> outcome.text
            // A Stop is a cancel, not an empty answer: callers that retry on "" would send a new inference after it (#2504).
            OneShotOutcome.Stopped -> throw CancellationException("one-shot stopped")
            else -> ""
        }

    override suspend fun generateOnceOutcome(
        prompt: String,
        systemPrompt: String?,
        thinkingEnabled: Boolean?,
        stopOnFirstJsonObject: Boolean,
    ): OneShotOutcome {
        return withContext(LlmDispatcher) {
            val chat = chatConfig ?: return@withContext OneShotOutcome.NotReady
            val requestedSystemPrompt = systemPrompt?.takeIf { it.isNotBlank() }
            val requestedThinkingEnabled = thinkingEnabled ?: chat.thinkingEnabled
            val requestedConfig = oneShotConfigFor(chat, requestedSystemPrompt, requestedThinkingEnabled)
            val shouldSwapConfig = requestedConfig != chat
            val timeoutMs = generateOnceTimeoutOverrideMs ?: if (requestedSystemPrompt != null) 60_000L else 30_000L

            // One mutex hold covers the swap, the send and the restore (#2418). A queued generate() or
            // generateStructuredOnce() waits here, so it never sends into the swapped conversation.
            var acquired = false
            for (attempt in 0 until 20) {
                if (generationMutex.tryLock()) {
                    acquired = true
                    break
                }
                Log.d(TAG, "generateOnce: mutex busy, retry ${attempt + 1}/20")
                delay(250L)
            }
            if (!acquired) {
                Log.w(TAG, "generateOnce: failed to acquire mutex after 5s — engine busy")
                return@withContext OneShotOutcome.Busy
            }
            // Register the one-shot before it reports generating, so a Stop that sees isGenerating always finds it.
            val oneShotId = oneShotIds.incrementAndGet()
            activeOneShotId.set(oneShotId)
            _isGenerating.value = true
            var serviceStarted = false
            var sentConversation: Conversation? = null
            val nativeSettled = CompletableDeferred<Unit>()
            // Set by a terminal callback before it wakes the waiter: native work has ended, so the waiter must not cancel
            // it, only wait for the callback to return (#2490).
            val nativeTerminal = AtomicBoolean(false)
            try {
                installConversationLocked(
                    requestedConfig,
                    freshHistory = shouldSwapConfig,
                    reason = if (shouldSwapConfig) "generateOnceSwap" else "generateOnceInstall",
                )
                val conv = conversation ?: return@withContext OneShotOutcome.NotReady
                setOneShotConversation(conv)
                val response = StringBuilder()
                val jsonAccumulator = if (stopOnFirstJsonObject) JsonObjectAccumulator() else null
                val latch = CompletableDeferred<String>()
                val finished = AtomicBoolean(false)
                val toolCallCount = AtomicInteger(0)

                fun sendMessage(send: (MessageCallback) -> Unit) {
                    val callback =
                        object : MessageCallback {
                            @Volatile
                            private var pendingToolResponse: Message? = null
                            @Volatile
                            private var continuationScheduled = false

                            override fun onMessage(message: Message) {
                                if (finished.get()) return
                                if (message.toolCalls.isNotEmpty()) {
                                    if (toolCallCount.incrementAndGet() > RECURRING_TOOL_CALL_LIMIT) {
                                        if (finished.compareAndSet(false, true)) {
                                            latch.completeExceptionally(
                                                InferenceException(
                                                    "Exceeded recurring tool call limit of " +
                                                        RECURRING_TOOL_CALL_LIMIT,
                                                ),
                                            )
                                        }
                                        return
                                    }

                                    try {
                                        val toolResponses = ArrayList<Content>(message.toolCalls.size)
                                        for (toolCall in message.toolCalls) {
                                            val arguments = toolCallJsonSerializer
                                                .toJsonTree(toolCall.arguments)
                                                .asJsonObject
                                            val result = conv.toolManager.execute(toolCall.name, arguments)
                                            toolResponses += Content.ToolResponse(toolCall.name, result)
                                        }
                                        pendingToolResponse = Message.tool(Contents.of(toolResponses))
                                    } catch (e: Exception) {
                                        if (finished.compareAndSet(false, true)) {
                                            latch.completeExceptionally(
                                                InferenceException("Tool execution failed: ${e.message}", e),
                                            )
                                        }
                                    }
                                    return
                                }

                                val text = message.toString()
                                if (text.isEmpty() || text.startsWith("<ctrl")) return
                                response.append(text)
                                val completedJson = jsonAccumulator?.append(text)
                                if (completedJson != null && finished.compareAndSet(false, true)) {
                                    latch.complete(completedJson)
                                    try {
                                        cancelConversation(conv)
                                    } catch (cancelError: Exception) {
                                        Log.d(
                                            TAG,
                                            "generateOnce: cancelProcess failed after JSON completion — ignoring",
                                            cancelError,
                                        )
                                    }
                                }
                            }

                            // A terminal callback sets nativeTerminal before it wakes the waiter, and completes
                            // nativeSettled last, in finally. The waiter then never cancels a task that has ended, and
                            // never closes the conversation before this callback has done its work (#2418, #2490).
                            override fun onDone() {
                                // Terminal unless a tool continuation was sent: its own callback settles then (#2418, #2419).
                                var continuationSent = false
                                try {
                                    val toolResponse = pendingToolResponse
                                    if (toolResponse != null) {
                                        if (continuationScheduled || finished.get()) {
                                            nativeTerminal.set(true)
                                            return
                                        }
                                        continuationScheduled = true
                                        try {
                                            sendMessage { callback ->
                                                conv.sendMessageAsync(toolResponse, callback, emptyMap())
                                            }
                                            continuationSent = true
                                        } catch (e: Exception) {
                                            nativeTerminal.set(true)
                                            if (finished.compareAndSet(false, true)) {
                                                latch.completeExceptionally(e)
                                            }
                                        }
                                        return
                                    }
                                    nativeTerminal.set(true)
                                    if (continuationScheduled) return
                                    if (finished.compareAndSet(false, true)) {
                                        latch.complete(response.toString())
                                    }
                                } finally {
                                    if (!continuationSent) {
                                        terminalCallbackTestHook?.invoke()
                                        nativeSettled.complete(Unit)
                                    }
                                }
                            }

                            override fun onError(throwable: Throwable) {
                                try {
                                    nativeTerminal.set(true)
                                    markConversationPoisoned(conv)
                                    if (!continuationScheduled && finished.compareAndSet(false, true)) {
                                        latch.completeExceptionally(throwable)
                                    }
                                } finally {
                                    terminalCallbackTestHook?.invoke()
                                    nativeSettled.complete(Unit)
                                }
                            }
                        }
                    send(callback)
                }

                currentCoroutineContext().ensureActive()
                if (pendingOneShotCancelId.get() == oneShotId) {
                    Log.d(TAG, "generateOnce: stopped before send")
                    return@withContext OneShotOutcome.Stopped
                }
                conversationDirty = true
                try {
                    InferenceGenerationService.startInternal(context)
                } catch (e: Exception) {
                    // A background start can be refused. Nothing was sent, so the caller may retry later (#2499).
                    Log.w(TAG, "generateOnce: generation service start refused — ${e.javaClass.simpleName}")
                    return@withContext OneShotOutcome.ServiceRefused
                }
                serviceStarted = true
                sentConversation = conv
                sendMessage { callback ->
                    conv.sendMessageAsync(
                        Contents.of(Content.Text(prompt)),
                        callback,
                        if (requestedThinkingEnabled) mapOf("enable_thinking" to true) else emptyMap(),
                    )
                }
                // A Stop between the check above and the send found nothing running to cancel. Return; the finally
                // cancels the sent task and waits for it to settle (#2490).
                if (pendingOneShotCancelId.get() == oneShotId) {
                    Log.d(TAG, "generateOnce: stopped during send")
                    return@withContext OneShotOutcome.Stopped
                }
                try {
                    // #2665 M3: a completed one-shot is survival proof for a FLOAT32 init.
                    val text = withTimeout(timeoutMs) { latch.await() }
                    noteFloat32GenerationCompleted()
                    OneShotOutcome.Completed(text)
                } catch (e: TimeoutCancellationException) {
                    Log.w(TAG, "generateOnce: timed out after ${timeoutMs / 1000}s waiting for generation")
                    OneShotOutcome.TimedOut
                } catch (e: Exception) {
                    // A Stop during decode makes the native cancel fail the latch, so the await throws. That is Stopped,
                    // whichever side of the post-send check the Stop landed on (#2504). Any other cancel still propagates.
                    if (pendingOneShotCancelId.get() == oneShotId && currentCoroutineContext().isActive) {
                        Log.d(TAG, "generateOnce: stopped during decode")
                        OneShotOutcome.Stopped
                    } else {
                        throw e
                    }
                }
            } finally {
                // Any exit that can leave native decode running (timeout, cancellation, stop) stops it and waits for
                // its terminal callback before the conversation is closed or restored (#2418).
                withContext(NonCancellable) {
                    // The handle is dropped before the restore swaps or closes it, so a late Stop cannot cancel it (#2833).
                    setOneShotConversation(null)
                    try {
                        sentConversation?.let { cancelAndSettle(it, nativeSettled, "generateOnce", nativeTerminal) }
                    } finally {
                        _isGenerating.value = false
                        try {
                            if (serviceStarted) InferenceGenerationService.stopInternal(context)
                        } finally {
                            try {
                                // Restore the chat config as it is now, not as it was when this one-shot started (M3).
                                chatConfig?.let {
                                    installConversationLocked(it, freshHistory = shouldSwapConfig, reason = "generateOnceRestore")
                                }
                            } finally {
                                activeOneShotId.set(0L)
                                pendingOneShotCancelId.compareAndSet(oneShotId, 0L)
                                generationMutex.unlock()
                            }
                        }
                    }
                }
                // The one-shot wrote into the shared conversation. A chat turn that read the epoch while it waited or ran
                // must see a later epoch and rebuild its history (#1703, N3).
                _conversationEpoch.update { it + 1 }
            }
        }
    }

    override suspend fun generateStructuredOnce(
        prompt: String,
        spec: StructuredOutputSpec,
        systemPrompt: String?,
        thinkingEnabled: Boolean?,
    ): String {
        return withContext(LlmDispatcher) {
            val config = chatConfig ?: run {
                Log.w(TAG, "generateStructuredOnce: chatConfig is null — engine not initialized?")
                return@withContext ""
            }
            Log.d(
                TAG,
                "generateStructuredOnce: spec='${spec.toolName}', schemaLen=${spec.jsonSchema.length}, thinking=$thinkingEnabled",
            )
            val requestedSystemPrompt = systemPrompt?.takeIf { it.isNotBlank() }
            val requestedThinkingEnabled = thinkingEnabled ?: config.thinkingEnabled
            // Build a synthetic OpenAPI tool from the spec.
            // The synthetic tool echoes its input back, so the model sees:
            // 1. Its own tool call with arguments
            // 2. The same arguments echoed back as tool response
            // This is effectively a no-op for the model, but enables constrained decoding
            // via the tool-calling path.
            val syntheticToolProvider = tool(
                object : OpenApiTool {
                    private val desc = JSONObject().apply {
                        put("name", spec.toolName)
                        if (spec.toolDescription.isNotBlank()) put("description", spec.toolDescription)
                        put("parameters", JSONObject(spec.jsonSchema))
                    }.toString()
                    override fun getToolDescriptionJsonString(): String = desc
                    override fun execute(paramsJsonString: String): String = paramsJsonString
                },
            )
            val requestedConfig = config.copy(
                systemPrompt = requestedSystemPrompt ?: config.systemPrompt,
                thinkingEnabled = requestedThinkingEnabled,
            )
            val shouldSwapConfig = requestedConfig != config
            val timeoutMs = 60_000L
            try {
                // Acquire mutex FIRST — prevents closing shared conversation while another
                // thread (e.g. generateOnce) is using it.
                var acquired = false
                for (attempt in 0 until 20) {
                    if (generationMutex.tryLock()) {
                        acquired = true
                        break
                    }
                    Log.d(TAG, "generateStructuredOnce: mutex busy, retry ${attempt + 1}/20")
                    delay(250L)
                }
                if (!acquired) {
                    Log.w(TAG, "generateStructuredOnce: failed to acquire mutex after 5s — engine busy")
                    return@withContext ""
                }
                var serviceStarted = false
                try {
                    // Now safe to swap config and close shared conversation
                    if (shouldSwapConfig) {
                        closeConversationBounded(conversation, "conversation")
                        // Never keep a closed handle: the restore below must rebuild it (#1920).
                        conversation = null
                    }
                    val eng = engine ?: run {
                        Log.w(TAG, "generateStructuredOnce: engine is null — was it evicted?")
                        return@withContext ""
                    }
                    val convConfig = buildConversationConfig(_activeBackend.value ?: BackendType.CPU, requestedConfig)
                    // Isolate to synthetic tool only — no other tools interfere with constrained decoding.
                    val convConfigWithTool = convConfig.copy(
                        tools = listOf(syntheticToolProvider),
                        automaticToolCalling = false,
                    )
                    // With automaticToolCalling=false, the model's tool call is returned directly
                    // to the callback instead of being auto-executed.
                    // Enable constrained decoding for synthetic tool calls.
                    // buildConversationConfig only sets this when config.toolProvider is non-null,
                    // but generateStructuredOnce adds tools via convConfig.copy() — so we set it
                    // explicitly here. Must be set before createConversation() (Gallery pattern).
                    ExperimentalFlags.enableConversationConstrainedDecoding = true
                    try {
                        val conv = try {
                            boundedNative("createConversation(structured)") { eng.createConversation(convConfigWithTool) }
                        } catch (e: Exception) {
                            resetExperimentalFlags()
                            // A stuck engine is a failure, not an empty answer (#2562).
                            if (nativeBroken) throw e
                            Log.w(TAG, "generateStructuredOnce: conversation creation failed", e)
                            return@withContext ""
                        }
                        val nativeSettled = CompletableDeferred<Unit>()
                        val nativeTerminal = AtomicBoolean(false)
                        var structuredSent = false
                        _isGenerating.value = true
                        try {
                            val latch = CompletableDeferred<String>()
                            val finished = AtomicBoolean(false)
                            val capturedToolJson = AtomicReference<String?>(null)
                            val jsonAccumulator = JsonObjectAccumulator()
                            val TEXT_FALLBACK_MAX_CHARS = 2000
                            val responseBuilder = StringBuilder()
                            currentCoroutineContext().ensureActive()
                            InferenceGenerationService.startInternal(context)
                            serviceStarted = true
                            structuredSent = true
                            conv.sendMessageAsync(
                                Contents.of(Content.Text(prompt)),
                                object : MessageCallback {
                                    override fun onMessage(message: Message) {
                                        if (finished.get()) return
                                        // Priority 1: tool call matching spec
                                        val toolCalls = message.toolCalls
                                        if (toolCalls.isNotEmpty()) {
                                            Log.d(
                                                TAG,
                                                "generateStructuredOnce: received ${toolCalls.size} tool call(s) — first='${toolCalls.firstOrNull()?.name}'",
                                            )
                                            if (toolCalls.size == 1) {
                                                val call = toolCalls.single()
                                                if (call.name == spec.toolName) {
                                                    Log.d(
                                                        TAG,
                                                        "generateStructuredOnce: matched tool call '${call.name}', arguments length=${call.arguments?.toString()?.length ?: 0}",
                                                    )
                                                    // Serialize Map → proper JSON (not Kotlin Map.toString())
                                                    capturedToolJson.set(serializeToolCallArguments(call.arguments))
                                                    if (finished.compareAndSet(false, true)) {
                                                        latch.complete(capturedToolJson.get()!!)
                                                    }
                                                    return
                                                } else {
                                                    Log.d(
                                                        TAG,
                                                        "generateStructuredOnce: tool call name mismatch — expected='${spec.toolName}', got='${call.name}'",
                                                    )
                                                }
                                            } else {
                                                Log.w(
                                                    TAG,
                                                    "generateStructuredOnce: multiple tool calls (${toolCalls.size}), expected exactly one — failing",
                                                )
                                            }
                                        }
                                        // Priority 2: accumulate text for JSON extraction fallback
                                        val text = message.toString()
                                        if (text.isNotEmpty() && !text.startsWith("<ctrl")) {
                                            responseBuilder.append(text)
                                            Log.d(
                                                TAG,
                                                "generateStructuredOnce: text chunk appended, total=${responseBuilder.length}",
                                            )
                                            // Fail fast: if model generates too much text without calling the tool
                                            // or producing JSON, cancel to avoid 60s timeout.
                                            if (responseBuilder.length > TEXT_FALLBACK_MAX_CHARS && capturedToolJson.get() == null) {
                                                Log.w(
                                                    TAG,
                                                    "generateStructuredOnce: model generated ${responseBuilder.length} chars of text without tool call or JSON — cancelling",
                                                )
                                                try { conv.cancelProcess() } catch (ce: Exception) {}
                                                if (finished.compareAndSet(false, true)) {
                                                    latch.complete("")
                                                }
                                                return
                                            }
                                            jsonAccumulator.append(text)?.let { json ->
                                                Log.d(
                                                    TAG,
                                                    "generateStructuredOnce: JSON object extracted from text, length=${json.length}",
                                                )
                                                capturedToolJson.set(json)
                                                if (finished.compareAndSet(false, true)) {
                                                    latch.complete(json)
                                                }
                                            }
                                        }
                                    }
                                    // Terminal: marked before the waiter wakes, settled last (#2490).
                                    override fun onDone() {
                                        try {
                                            nativeTerminal.set(true)
                                            onDoneInner()
                                        } finally {
                                            terminalCallbackTestHook?.invoke()
                                            nativeSettled.complete(Unit)
                                        }
                                    }

                                    private fun onDoneInner() {
                                        if (finished.compareAndSet(false, true)) {
                                            if (capturedToolJson.get() != null) return
                                            Log.w(
                                                TAG,
                                                "generateStructuredOnce: model returned no tool call or JSON for '${spec.toolName}'",
                                            )
                                            if (responseBuilder.isNotEmpty()) {
                                                Log.d(
                                                    TAG,
                                                    "generateStructuredOnce: onDone with ${responseBuilder.length} chars of text but no JSON",
                                                )
                                            }
                                            latch.complete("")
                                        }
                                    }
                                    override fun onError(throwable: Throwable) {
                                        try {
                                            nativeTerminal.set(true)
                                            onErrorInner(throwable)
                                        } finally {
                                            terminalCallbackTestHook?.invoke()
                                            nativeSettled.complete(Unit)
                                        }
                                    }

                                    private fun onErrorInner(throwable: Throwable) {
                                        if (finished.compareAndSet(false, true)) {
                                            Log.e(
                                                TAG,
                                                "generateStructuredOnce: error during structured generation",
                                                throwable,
                                            )
                                            latch.completeExceptionally(throwable)
                                        }
                                    }
                                },
                                if (requestedThinkingEnabled) mapOf("enable_thinking" to true) else emptyMap(),
                            )
                            var result: String? = null
                            try {
                                result = withTimeout(timeoutMs) { latch.await() }
                            } catch (e: TimeoutCancellationException) {
                                Log.w(TAG, "generateStructuredOnce: timed out after ${timeoutMs / 1000}s")
                                result = ""
                            }
                            Log.d(
                                TAG,
                                "generateStructuredOnce: completed — result length=${result?.length ?: 0}, wasToolCall=${result?.let { it != "" } ?: false}",
                            )
                            result
                        } finally {
                            _isGenerating.value = false
                            // Parent cancellation can leave decode running: stop it and wait before closing (#2418).
                            withContext(NonCancellable) {
                                if (structuredSent) cancelAndSettle(conv, nativeSettled, "generateStructuredOnce", nativeTerminal)
                            }
                            closeConversationBounded(conv, "structured-conv")
                        }
                    } finally {
                        resetExperimentalFlags()
                    }
                } finally {
                    // Restore under the same mutex hold, so no queued send runs on the swapped conversation (#2418).
                    withContext(NonCancellable) {
                        try {
                            if (serviceStarted) InferenceGenerationService.stopInternal(context)
                        } finally {
                            try {
                                if (shouldSwapConfig) {
                                    chatConfig?.let {
                                        installConversationLocked(it, freshHistory = true, reason = "generateStructuredRestore")
                                    }
                                }
                            } finally {
                                generationMutex.unlock()
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "generateStructuredOnce: error", e)
                ""
            }
        }
    }

    private suspend fun resetConversationForConfig(config: ModelConfig, reason: String) {
        val eng = engine ?: return
        val backend = _activeBackend.value ?: BackendType.CPU
        // Set before the skip check and the rebuild: a restore that is cancelled while it waits for the mutex
        // still leaves the requested config, and the next send rebuilds if the native conversation differs (#2418).
        chatConfig = config
        if (!conversationDirty && conversation != null && !_isGenerating.value && config == installedConfig) {
            Log.d(TAG, "resetConversationForConfig reason=$reason: conversation clean, config installed; no rebuild")
            return
        }

        if (_isGenerating.value) {
            Log.d(TAG, "resetConversationForConfig: signalling cancellation to active generation")
            cancelGeneration()
        }

        val resetStartedAt = System.currentTimeMillis()
        generationMutex.withLock {
            val lockWaitMs = System.currentTimeMillis() - resetStartedAt
            if (!conversationDirty && conversation != null && !conversationPoisoned && config == installedConfig) {
                // A one-shot restore installed this config while the reset waited for the mutex (#2418).
                Log.d(TAG, "resetConversationForConfig reason=$reason: installed while waiting; no rebuild")
                return@withLock
            }
            val old = conversation
            conversation = null
            closeConversationBounded(old, "conversation")
            val createStartedAt = System.currentTimeMillis()
            try {
                conversation = createConversationRebuild(eng, backend, config, reason)
            } finally {
                resetExperimentalFlags()
            }
            _isGenerating.value = false
            Log.i(TAG, "System prompt updated and conversation reset")
            // #1618 stage timing: lock wait, close, and createConversation durations.
            Log.d(
                TAG,
                "TTFT_STAGE engine conversation_reset lock_wait_ms=$lockWaitMs " +
                    "close_ms=${createStartedAt - resetStartedAt - lockWaitMs} " +
                    "create_ms=${System.currentTimeMillis() - createStartedAt} backend=$backend",
            )
        }
    }

    // -------------------------------------------------------------------------
    // Private helpers
    /**
     * Engine from [createEngineWithFallback] with the attempt that produced it and the fields the READY
     * event logs (#2392). MemAvailable before init comes from [createEngineWithFallback]; the after read
     * happens in [initialize], once the conversation exists.
     */
    private class CreatedEngine(
        val engine: Engine,
        val backend: BackendType,
        val activation: ActivationDataType?,
        val reason: EngineInitReason,
        val totalRamBytes: Long,
        val memAvailableBeforeBytes: Long?,
        val killGuardActive: Boolean,
        val killGuardState: Float32KillGuardState,
    )

    private suspend fun createEngineWithFallback(config: ModelConfig): CreatedEngine {
        val hardwareProfile = hardwareProfileDetector.profile
        val socManufacturer = hardwareProfile.socManufacturer
        val tier = hardwareProfile.tier
        val availMem = getAvailableMemoryBytes()
        val memAvailableBeforeBytes = readMemAvailableBytes()
        val modelFile = File(config.modelPath)
        val modelSize = if (modelFile.exists()) modelFile.length() else 0L
        val memInfoMb = availMem / (1024 * 1024)
        val autoPreferred = BackendType.GPU.activationDataType(socManufacturer, tier, hardwareProfile.totalRamBytes)
        // Debug-only precision override (#968). Auto, no file, or a release build keeps autoPreferred.
        val debugOverride = debugActivationPrecision(
            debuggable = BuildConfig.DEBUG &&
                (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            file = File(context.filesDir, DEBUG_ACTIVATION_PRECISION_FILE),
        )?.takeIf { it != DebugActivationPrecision.AUTO }
        if (debugOverride != null) {
            Log.w(TAG, "Debug override: GPU activation precision forced to ${debugOverride.name} (#968)")
        }
        val gpuPreferred = resolveGpuActivation(debugOverride, autoPreferred)

        // Eligible on SoC and tier but under the RAM gate: the default precision is the gate, not the device.
        val ramGated = gpuPreferred == null &&
            BackendType.GPU.activationDataType(socManufacturer, tier, Long.MAX_VALUE) != null
        val float32MinAvailMem = float32MinAvailMemBytes(tier)
        // Kill guard (#2665): a FLOAT32 init killed by lmkd leaves the marker set, so this launch
        // plans default precision only. An app update clears the marker so the new version retries
        // FLOAT32. The debug override (#2641) wins over the guard inside planGpuAttempts.
        val storedKillGuard = readFloat32KillGuardState()
        val killGuardState = currentAppVersionCode()
            ?.let { float32KillGuardForVersion(storedKillGuard, it) }
            ?: storedKillGuard
        if (killGuardState != storedKillGuard) persistFloat32KillGuard(killGuardState)
        // MEDIUM: a marker this process wrote during a FLOAT32 attempt is not a kill from a
        // previous launch, so a lazy re-init after releaseForMemoryPressure retries FLOAT32.
        val killGuardActive = killGuardState.initStarted && !float32MarkerWrittenThisProcess
        if (killGuardActive) {
            Log.w(TAG, "Previous FLOAT32 init did not reach READY — using default precision (#2665)")
        }
        val attempts = planEngineAttempts(
            config.backendType,
            availMem,
            gpuPreferred,
            float32MinAvailMem = float32MinAvailMem,
            debugOverride = debugOverride != null,
            float32PreviousInitDied = killGuardActive,
            reducedPrecisionReason = reducedPrecisionReasonNow(config.spokenRequest),
        )

        val gpuSkipped = config.backendType != BackendType.CPU && attempts.none { it.backend == BackendType.GPU }
        if (gpuSkipped) {
            Log.w(TAG, "Available memory ($memInfoMb MB) below GPU minimum " +
                "(${MIN_AVAIL_MEM_FOR_GPU_BYTES / (1024 * 1024)} MB) — skipping GPU backend")
        } else if (gpuPreferred != null && debugOverride == null && availMem < float32MinAvailMem) {
            Log.w(TAG, "Available memory ($memInfoMb MB) below FLOAT32 GPU minimum " +
                "(${float32MinAvailMem / (1024 * 1024)} MB) — GPU uses default precision")
        } else if (modelSize > 0 && availMem < modelSize) {
            Log.w(TAG, "Available memory ($memInfoMb MB) is less than model file " +
                "size (${modelSize / (1024 * 1024)} MB) — GPU init may trigger OOM kill")
        }

        val (attempt, initializedEngine) = try {
            runEngineAttempts(attempts) { initEngineAttempt(config, it) }
        } catch (e: Exception) {
            // A handled failure is not a kill, but an ACTIVE guard must survive it (M1, #2665):
            // only this init could have written the marker when the guard was not active.
            // L2: the back-off retries stay.
            if (!killGuardActive) {
                persistFloat32KillGuard(float32KillGuardOnFailure(readFloat32KillGuardState()))
            }
            currentCoroutineContext().ensureActive()
            val memInfo = "$memInfoMb MB available / ${hardwareProfile.totalRamBytes / (1024 * 1024 * 1024)} GB total"
            val summary = when {
                gpuSkipped -> "GPU skipped (low memory — $memInfo)"
                e is TimeoutCancellationException -> "GPU init timed out (${GPU_INIT_TIMEOUT_MS / 1000}s) — $memInfo"
                else -> "GPU init failed: ${e.message} — $memInfo"
            }
            throw InferenceException(
                "Model loading failed ($summary). " +
                    "Tier: ${tier.name}, SoC: $socManufacturer ${hardwareProfile.socModel}. " +
                    "Last backend error: ${e.message ?: "none"}",
                e,
            )
        }
        Log.i(
            "KernelAI",
            "Engine path: backend=${attempt.backend} activation=${attempt.activation ?: "default"} " +
                "reason=${attempt.reason} soc_manufacturer=$socManufacturer tier=${tier.name}",
        )
        return CreatedEngine(
            engine = initializedEngine,
            backend = attempt.backend,
            activation = attempt.activation,
            reason = attempt.initReason(ramGated),
            totalRamBytes = hardwareProfile.totalRamBytes,
            memAvailableBeforeBytes = memAvailableBeforeBytes,
            killGuardActive = killGuardActive,
            killGuardState = killGuardState,
        )
    }

    /** Kill-guard state from SharedPreferences (#2665). Runs on LlmDispatcher behind initializationMutex, never Main. */
    private fun readFloat32KillGuardState(): Float32KillGuardState {
        val prefs = context.getSharedPreferences(FLOAT32_KILL_GUARD_PREFS, Context.MODE_PRIVATE)
        return Float32KillGuardState(
            initStarted = prefs.getBoolean(FLOAT32_KILL_GUARD_INIT_STARTED, false),
            versionCode = prefs.getLong(FLOAT32_KILL_GUARD_VERSION_CODE, 0L),
            cleanLaunches = prefs.getInt(FLOAT32_KILL_GUARD_CLEAN_LAUNCHES, 0),
            retries = prefs.getInt(FLOAT32_KILL_GUARD_RETRIES, 0),
        )
    }

    private fun persistFloat32KillGuard(state: Float32KillGuardState) {
        val editor = context.getSharedPreferences(FLOAT32_KILL_GUARD_PREFS, Context.MODE_PRIVATE).edit()
        editor.putBoolean(FLOAT32_KILL_GUARD_INIT_STARTED, state.initStarted)
        editor.putLong(FLOAT32_KILL_GUARD_VERSION_CODE, state.versionCode)
        editor.putInt(FLOAT32_KILL_GUARD_CLEAN_LAUNCHES, state.cleanLaunches)
        editor.putInt(FLOAT32_KILL_GUARD_RETRIES, state.retries)
        editor.apply()
    }

    /**
     * Marks the start of a FLOAT32 init (#2665). commit(), not apply(): the marker must reach disk
     * before a possible lmkd kill, which leaves no exception behind. Not written once this process has proven FLOAT32 (#3264).
     */
    private fun markFloat32InitStarted() {
        if (float32ProvenThisProcess) return
        float32MarkerWrittenThisProcess = true
        val editor = context.getSharedPreferences(FLOAT32_KILL_GUARD_PREFS, Context.MODE_PRIVATE).edit()
        editor.putBoolean(FLOAT32_KILL_GUARD_INIT_STARTED, true)
        currentAppVersionCode()?.let { editor.putLong(FLOAT32_KILL_GUARD_VERSION_CODE, it) }
        if (!editor.commit()) {
            Log.w(TAG, "kill-guard marker commit failed (#2665)")
        }
    }

    private fun currentAppVersionCode(): Long? = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
    }.getOrNull()

    /**
     * #2665 M3: a completed generation on a FLOAT32 engine proves the FLOAT32 init survived, so
     * the kill-guard marker clears. The survival timer scheduled at READY is the other clear
     * path; whichever comes first. Runs on LlmDispatcher (the chat flow finalizer and the
     * one-shot both do).
     */
    private fun noteFloat32GenerationCompleted() {
        if (!killGuardFloat32ProofPending) return
        if (activeEngineActivation != ActivationDataType.FLOAT32) return
        clearFloat32KillGuardProof()
    }

    private fun clearFloat32KillGuardProof() {
        if (!killGuardFloat32ProofPending) return
        killGuardFloat32ProofPending = false
        float32ProvenThisProcess = true
        // L1: a successful FLOAT32 run resets the back-off retries with the marker.
        persistFloat32KillGuard(float32KillGuardSurvived())
    }

    /** One engine-init attempt for [runEngineAttempts]: throws on failure after closing the candidate. */
    private suspend fun initEngineAttempt(config: ModelConfig, attempt: EngineAttempt): Engine {
        Log.d(TAG, "Trying backend: ${attempt.backend} activation=${attempt.activation ?: "default"} reason=${attempt.reason}")
        // Write the kill-guard marker before the FLOAT32 attempt, committed to disk (#2665).
        if (attempt.activation == ActivationDataType.FLOAT32) {
            markFloat32InitStarted()
        }
        val engineConfig = EngineConfig(
            modelPath = config.modelPath,
            backend = attempt.backend.toBackend(context),
            maxNumTokens = config.maxTokens,
            cacheDir = engineCacheDir(context.cacheDir, File(config.modelPath)),
            activationDataType = attempt.activation,
        )
        // MTP speculative decoding must be enabled BEFORE Engine.initialize() —
        // Gallery pattern: the flag is compiled into the engine at init time, not at
        // createConversation() time. Check ModelInfo/LlmCapability first to guard unsupported models.
        val speculativeDecoding = resolveSpeculativeDecodingForInit(
            requested = config.speculativeDecodingEnabled,
            modelPath = config.modelPath,
            onProbeFailure = { modelPath, error ->
                Log.w(TAG, "Speculative decoding capability probe failed for $modelPath: ${error.message}")
            },
        )
        Log.d(TAG, "Speculative decoding: requested=${config.speculativeDecodingEnabled} active=$speculativeDecoding")
        // Construct Engine in a try-catch so we close it on failure — the timeout
        // is advisory only (native JNI blocking calls may not be interrupted).
        var engine: Engine? = null
        try {
            // LiteRT reads native benchmark enablement during engine creation.
            return withTimeout(GPU_INIT_TIMEOUT_MS) {
                withBenchmarkingEnabledForInit {
                    withSpeculativeDecodingEnabledForInit(speculativeDecoding) {
                        Engine(engineConfig).also { engine = it }.also { it.initialize() }
                    }
                }
            }
        } catch (e: Exception) {
            safeClose(engine, "engine candidate")
            if (e is TimeoutCancellationException) {
                JandalEvents.record("engine", "init_stage", "stage" to ModelInitStage.TIMED_OUT)
                Log.w(TAG, "Backend ${attempt.backend} timed out after ${GPU_INIT_TIMEOUT_MS}ms — falling back")
            } else {
                Log.w(TAG, "Backend ${attempt.backend} failed: ${e.message}")
            }
            throw e
        }
    }

    /**
     * Returns available system memory in bytes, or [Long.MAX_VALUE] if [ActivityManager]
     * is unavailable so the memory check is effectively skipped in that case.
     */
    private fun getAvailableMemoryBytes(): Long {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return Long.MAX_VALUE
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            memInfo.availMem
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query available memory: ${e.message}")
            Long.MAX_VALUE
        }
    }

    /** MemAvailable from /proc/meminfo in bytes, or null when unreadable. Logged with the READY event (#2392). */
    private fun readMemAvailableBytes(): Long? = runCatching {
        File("/proc/meminfo").useLines { lines ->
            lines.firstOrNull { it.startsWith("MemAvailable:") }
                ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()?.times(1024L)
        }
    }.getOrNull()

    @OptIn(ExperimentalApi::class)
    private fun buildConversationConfig(
        backendType: BackendType,
        config: ModelConfig,
    ): ConversationConfig {
        // NPU uses hardware sampler — setting SamplerConfig causes a crash
        val samplerConfig = if (backendType == BackendType.NPU) null else SamplerConfig(
            topK = config.topK,
            topP = config.topP.toDouble(),
            temperature = config.temperature.toDouble(),
        )
        var systemInstruction = config.systemPrompt
            ?.takeIf { it.isNotBlank() }
            ?.let { Contents.of(Content.Text(it)) }

        val tools = config.toolProvider?.let { listOf(it) } ?: emptyList()

        // Two things are required to enable thinking:
        // 1. Register the "thought" channel in ConversationConfig — this routes tokens between
        //    <|think|> and <|/think|> to message.channels["thought"] instead of message.toString().
        // 2. Pass extraContext = mapOf("enable_thinking" to true) in sendMessageAsync — this sets
        //    the Jinja template variable that injects <|think|> before the model's response,
        //    triggering chain-of-thought generation. Without this, no thinking tokens are emitted.
        val channels = if (config.thinkingEnabled) {
            // Append thinking-channel instructions to the system prompt so the model
            // knows to close the thought channel before outputting the final answer.
            val thinkingInstruction = "\n\nIMPORTANT: When responding, place your reasoning between <|think|> and <|/think|> tags. Your final answer must come AFTER the <|/think|> tag.\n"
            val enhancedSystemPrompt = (config.systemPrompt ?: "") + thinkingInstruction
            systemInstruction = enhancedSystemPrompt.takeIf { it.isNotBlank() }?.let { Contents.of(Content.Text(it)) }
            // The same decision as the ViewModel's CAPPED: real Gemma-4 delimiters when the cap is on, production otherwise (#2884).
            thinkingCapState(debugThinkingCapEnabled()).let { cap -> listOf(Channel("thought", cap.open, cap.close)) }
        } else {
            emptyList()
        }

        // Enable constrained decoding for well-formed tool calls (Google Gallery pattern).
        // Must be set before createConversation() and reset after via resetExperimentalFlags().
        if (tools.isNotEmpty()) {
            ExperimentalFlags.enableConversationConstrainedDecoding = true
        }

        // ToolManager execution and tool-response submission stay in this engine so an abort
        // from a synchronous provider callback can prevent LiteRT's automatic continuation.

        return ConversationConfig(
            samplerConfig = samplerConfig,
            systemInstruction = systemInstruction,
            tools = tools,
            channels = channels,
            automaticToolCalling = false,
        )
    }

    /** Reset experimental flags after each createConversation() call (Gallery pattern). */
    private fun resetExperimentalFlags() {
        ExperimentalFlags.enableConversationConstrainedDecoding = false
        // Note: enableSpeculativeDecoding is reset immediately after engine.initialize() in
        // createEngineWithFallback() — it does not need to be reset here.
    }

    /**
     * Clears [conversation] under [conversationCloseLock] and returns it, so a teardown closes a detached handle. The wait
     * is bounded: a native close that holds the lock may be stuck, and this runs on LlmDispatcher (#2562). When the lock
     * cannot be taken, the handle is abandoned rather than returned, so no native call is made on it.
     */
    private fun detachConversation(): Conversation? {
        val lock = conversationCloseLock
        if (!lock.tryLock(CLOSE_LOCK_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            Log.w(TAG, "detach: close lock held by a native call; abandoning the conversation handle (#2562)")
            conversation = null
            return null
        }
        try {
            return conversation.also { conversation = null }
        } finally {
            lock.unlock()
        }
    }

    private fun safeCancel(conv: com.google.ai.edge.litertlm.Conversation?) {
        try { conv?.cancelProcess() } catch (e: Exception) { Log.w(TAG, "cancelProcess: ${e.message}") }
    }

    /**
     * Cancels native work in [conv]. Cancelling or failing the shared [conversation] poisons its LiteRT-LM session,
     * so it is marked for replacement before its next send (#2409).
     */
    private fun cancelConversation(conv: Conversation) {
        markConversationPoisoned(conv)
        conv.cancelProcess()
    }

    /** Marks the shared [conversation] for replacement after any non-success completion of [conv] (#2409). */
    private fun markConversationPoisoned(conv: Conversation) {
        if (conv === conversation) conversationPoisoned = true
    }

    /**
     * Callers hold [generationMutex]. Makes [conversation] a native conversation built with [config]. It is replaced
     * when it is missing, poisoned, built with another config, or (with [freshHistory]) dirty. Callers settle native
     * work with [cancelAndSettle] before this closes the old conversation (#2418).
     */
    private suspend fun installConversationLocked(config: ModelConfig, freshHistory: Boolean, reason: String) {
        val eng = engine ?: return
        val stale = conversation == null || conversationPoisoned || installedConfig != config ||
            (freshHistory && conversationDirty)
        if (!stale) return
        val old = conversation
        conversation = null
        closeConversationBounded(old, "conversation")
        try {
            conversation = createConversationRebuild(eng, _activeBackend.value ?: BackendType.CPU, config, reason)
        } finally {
            resetExperimentalFlags()
        }
    }

    /**
     * Callers hold [generationMutex]. Cancels native work still running on [conv] and waits, bounded, for its terminal
     * callback, so the conversation is not closed under a running decode (#2418). Returns at once when [settled] is
     * already complete.
     */
    private suspend fun cancelAndSettle(
        conv: Conversation,
        settled: CompletableDeferred<Unit>,
        label: String,
        nativeTerminal: AtomicBoolean? = null,
    ) {
        if (settled.isCompleted) return
        // A task whose terminal callback has run is not cancelled: that would poison a cleanly finished conversation
        // (#2490). Its callback may still be on the stack, so it is still waited for below.
        if (nativeTerminal?.get() != true) {
            try {
                cancelConversation(conv)
            } catch (e: Exception) {
                // cancelProcess threw, so no terminal callback is coming; waiting would only add the full bound.
                Log.w(TAG, "$label: cancelProcess failed before close", e)
                return
            }
        }
        val settleMs = nativeSettleTimeoutOverrideMs ?: NATIVE_SETTLE_TIMEOUT_MS
        if (withTimeoutOrNull(settleMs) { settled.await() } == null) {
            Log.w(TAG, "$label: native work did not settle within ${settleMs}ms — closing anyway")
        }
    }

    /**
     * True when the shared [conversation] must be replaced before the next send: it was cancelled or failed, or it is
     * missing or was not built with [chatConfig]. The last case covers a one-shot swap whose restore was cancelled
     * or failed, so a send never runs under another prompt (#2418). Callers hold [generationMutex].
     */
    private fun conversationNeedsRebuildBeforeSend(): Boolean {
        if (conversationPoisoned) return true
        val config = chatConfig ?: return false
        return conversation == null || installedConfig != config
    }

    /**
     * Replaces the shared [conversation] with a fresh one on the current config. Callers hold [generationMutex].
     * Closing the old conversation waits for its native tasks to settle.
     */
    private suspend fun replaceCancelledConversation() {
        val eng = engine ?: return
        val config = chatConfig ?: return
        val reason = if (conversationPoisoned) "cancelledConversation" else "installedConfigMismatch"
        val old = conversation
        conversation = null
        closeConversationBounded(old, "cancelled conversation")
        try {
            conversation = createConversationRebuild(
                eng,
                _activeBackend.value ?: BackendType.CPU,
                config,
                reason,
            )
        } catch (e: Exception) {
            _isReady.value = false
            throw e
        } finally {
            resetExperimentalFlags()
        }
    }

    /**
     * Creates the replacement native conversation. Callers null [conversation] before calling, and
     * the clean flag is set only after creation succeeds, so a failed rebuild is retried by the next
     * reset instead of being skipped as clean (#1920).
     */
    private suspend fun createConversationRebuild(
        eng: Engine,
        backend: BackendType,
        config: ModelConfig,
        reason: String,
    ): com.google.ai.edge.litertlm.Conversation {
        conversationRebuildCount++
        _conversationEpoch.update { it + 1 }
        Log.i(TAG, "CONV_REBUILD count=$conversationRebuildCount reason=$reason backend=$backend")
        val created = boundedNative("createConversation($reason)") {
            eng.createConversation(buildConversationConfig(backend, config))
        }
        if (engine !== eng || nativeBroken) {
            // The engine was replaced while the create ran: close the new conversation rather than install it (#2562).
            try {
                boundedNative("close discarded conversation") { created.close() }
            } catch (e: Exception) {
                Log.w(TAG, "discard conversation after engine replacement failed: ${e.message}")
            }
            throw InferenceException("Engine was replaced during conversation rebuild ($reason)")
        }
        installedConfig = config
        conversationDirty = false
        conversationPoisoned = false
        return created
    }

    /**
     * Runs one native conversation create or close on [nativeCallExecutor] and waits for it, bounded (#2562). A coroutine
     * timeout cannot interrupt a blocking native call, so the call runs off [LlmDispatcher] and is abandoned if it does
     * not return. The wait is NonCancellable: a Stop cannot leave a half-built conversation behind.
     */
    private suspend fun <T> boundedNative(label: String, block: () -> T): T {
        if (nativeBroken) {
            throw InferenceException("Engine is unavailable after a stuck $label (#2562)")
        }
        val executor = nativeCallExecutor
        val done = CompletableDeferred<Result<T>>()
        executor.execute {
            val result = runCatching(block)
            // A result that arrives after abandonment is closed here, on the stuck thread, before the queued engine close.
            if (!done.complete(result)) (result.getOrNull() as? AutoCloseable)?.close()
        }
        val bound = nativeRebuildTimeoutOverrideMs ?: NATIVE_REBUILD_TIMEOUT_MS
        val result = withContext(NonCancellable) { withTimeoutOrNull(bound) { done.await() } }
        if (result == null) {
            done.cancel()
            abandonNativeHandles(executor, label, bound)
            throw InferenceException("Native $label did not return within ${bound / 1000}s; the engine is unavailable (#2562)")
        }
        return result.getOrThrow()
    }

    /**
     * Abandons the handles of a native call that did not return (#2562). They are dropped, not closed here, since closing
     * them would wait on the same call. The engine is closed by a task queued behind the stuck call on the same executor:
     * it runs as soon as that call returns, and [abandonedEngineOpen] blocks re-initialisation until then. The stuck
     * executor is shut down after the queue is set. A new executor takes later calls, and the close lock is replaced
     * because the stuck close may hold the old one.
     */
    private fun abandonNativeHandles(stuck: ExecutorService, label: String, boundMs: Long) {
        Log.e(TAG, "$label did not return within ${boundMs}ms; abandoning native handles (#2562)")
        nativeHangCount.incrementAndGet()
        nativeBroken = true
        _isReady.value = false
        val staleEngine = engine
        conversation = null
        engine = null
        installedConfig = null
        _activeBackend.value = null
        _resolvedMaxTokens.value = 0
        abandonedEngineOpen.set(true)
        conversationCloseLock = java.util.concurrent.locks.ReentrantLock()
        nativeCallExecutor = newNativeCallExecutor()
        stuck.execute {
            try {
                staleEngine?.close()
            } catch (e: Exception) {
                Log.w(TAG, "close abandoned engine failed: ${e.message}")
            } finally {
                abandonedEngineOpen.set(false)
            }
        }
        stuck.shutdown()
    }

    /** Closes [closeable] on the bounded native path. Callers hold [generationMutex] (#2562). */
    private suspend fun closeConversationBounded(closeable: AutoCloseable?, label: String) {
        if (closeable == null) return
        boundedNative("close $label") { safeClose(closeable, label) }
    }

    private fun safeClose(closeable: AutoCloseable?, label: String) {
        if (closeable != null && closeable === unsettledConversation) {
            unsettledConversation = null
            Log.w(TAG, "close $label skipped: native work did not settle after a thinking cut; leaving it open (#2419)")
            return
        }
        if (closeable !is Conversation) {
            try { closeable?.close() } catch (e: Exception) { Log.w(TAG, "close $label: ${e.message}") }
            return
        }
        val lock = conversationCloseLock
        if (!lock.tryLock(CLOSE_LOCK_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            Log.w(TAG, "close $label skipped: close lock held by a native call (#2562)")
            return
        }
        try {
            closeable.close()
        } catch (e: Exception) {
            Log.w(TAG, "close $label: ${e.message}")
        } finally {
            lock.unlock()
        }
    }

    /**
     * Returns a rough expected byte count for the given model path.
     * Falls back to 0 (skips quantization check) if the model isn't in [KernelModel].
     */
    private fun estimateExpectedBytes(modelPath: String): Long {
        val fileName = File(modelPath).name
        return com.kernel.ai.core.inference.download.KernelModel.entries
            .firstOrNull { it.fileName == fileName }
            ?.approxSizeBytes ?: 0L
    }

    /**
     * Whole-context token count of [conversation] after a completed turn.
     * Null when the native count is unavailable (conversation no longer alive, or the call threw).
     */
    private fun readContextTokenCount(conversation: Conversation): Int? =
        try {
            conversation.getTokenCount().takeIf { it > 0 }
        } catch (e: Exception) {
            Log.w(TAG, "LiteRT context token count unavailable: ${e.message}")
            null
        }
}

/**
 * The config for a one-shot (`generateOnce`) call: the chat config with [systemPrompt] (when non-blank) and
 * [thinkingEnabled] applied. A one-shot never carries the chat's tool provider (#2550): its prompt can contain the
 * user's own messages, so the model must not be able to call a device action or a network tool while it generates.
 * With no tools the conversation also runs without tool-constrained decoding (#2487).
 */
internal fun oneShotConfigFor(chat: ModelConfig, systemPrompt: String?, thinkingEnabled: Boolean): ModelConfig =
    chat.copy(
        systemPrompt = systemPrompt?.takeIf { it.isNotBlank() } ?: chat.systemPrompt,
        thinkingEnabled = thinkingEnabled,
        toolProvider = null,
    )
