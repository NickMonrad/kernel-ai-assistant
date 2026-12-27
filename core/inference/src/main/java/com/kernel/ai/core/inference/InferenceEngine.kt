package com.kernel.ai.core.inference

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.Mutex

/**
 * Process-wide serialization for initialization of the singleton conversation engine.
 * Chat startup and note-title generation can both be the first caller on a cold launch.
 */
object Gemma4InitLock {
    val mutex = Mutex()
}

/**
 * Result of a one-shot generation ([InferenceEngine.generateOnceOutcome]).
 */
sealed interface OneShotOutcome {
    /** The run finished. [text] may be blank or unparseable; that is the model's answer, not an engine failure. */
    data class Completed(val text: String) : OneShotOutcome

    /** The shared generation slot stayed busy for the whole wait. Nothing ran. */
    data object Busy : OneShotOutcome

    /** The engine has no loaded model or conversation. Nothing ran. */
    data object NotReady : OneShotOutcome

    /** The run started but did not finish within its time budget. */
    data object TimedOut : OneShotOutcome

    /** The background service that keeps generation alive could not start (for example, a background start was refused). Nothing ran. */
    data object ServiceRefused : OneShotOutcome

    /** A Stop (cancelGeneration) ended the run before it sent, while it was being sent, or during decode. No answer was produced (#2490, #2504). */
    data object Stopped : OneShotOutcome
}

/**
 * Core interface for on-device LLM inference backed by LiteRT-LM.
 *
 * Lifecycle:
 * 1. [initialize] — loads model weights onto the chosen hardware backend (10–30 s).
 * 2. [generate] — streams [GenerationResult] tokens for one or more turns.
 * 3. [reconfigureConversation] — recreates the conversation with new sampler/thinking settings (warm).
 * 4. [resetConversation] — clears context window while keeping the engine warm.
 * 5. [shutdown] — releases all native resources.
 *
 * Thread-safety: implementations pin all work to [LlmDispatcher].
 */
interface InferenceEngine {

    /** True once the engine has initialized and is ready to generate. */
    val isReady: StateFlow<Boolean>

    /** True while a [generate] call is in flight. */
    val isGenerating: StateFlow<Boolean>

    /** The hardware backend currently in use, or null before initialization. */
    val activeBackend: StateFlow<BackendType?>

    /**
     * True while the loaded engine runs at default precision for a locked reload (#3264), a spoken request or
     * "Hey Jandal" on (#3299) on an 8 GB phone, and can get numbers wrong (ADR 0022).
     * Set before [isReady] turns true, false again on release. The model
     * then makes no copy of the user profile.
     */
    val isReducedPrecisionLoad: Boolean get() = false

    /**
     * True while the loaded engine runs at default precision on a phone that otherwise uses FLOAT32, for any reason:
     * [isReducedPrecisionLoad], too little memory, or a FLOAT32 load that failed or died. Set and cleared with it. Numbers in a
     * summary made by such an engine are checked against the user's messages before it becomes a permanent memory (#3299).
     */
    val canGetNumbersWrong: Boolean get() = false

    /**
     * True when a typed message must load the model again at FLOAT32 first (#3299): the engine [isReducedPrecisionLoad] and
     * a load now would be exact. False while "Hey Jandal" is on, on a phone that is still locked, and while a multi-call job holds the engine.
     * [initialize] with a config that is not for a spoken request then replaces the engine, after a running reply.
     */
    suspend fun needsReloadForTypedMessage(): Boolean = false

    /**
     * Bumped whenever the native conversation is replaced or foreign turns are written into it: engine
     * re-init after eviction, rebuilds, and one-shot generation on the shared conversation. ChatViewModel
     * compares it with the value it last saw to notice a change it did not request (H1, #1703).
     */
    val conversationEpoch: StateFlow<Long>

    /**
     * The actual KV-cache capacity passed to LiteRT after [safeTokenCount] clamping and
     * hardware-tier [coerceAtMost]. Zero before [initialize] completes.
     *
     * Use this instead of the raw [ModelConfig.maxTokens] value to drive proactive-reset
     * thresholds — the two values diverge when the user sets a power-of-2 context window
     * (e.g. 4096→4000, 8192→8000) or when the hardware profile caps the request.
     */
    val resolvedMaxTokens: StateFlow<Int>

    /**
     * Absolute path of the model currently loaded by the engine, or null before
     * [initialize] completes. Authoritative for clients that attach to an
     * already-ready singleton engine: the engine keeps running the model it was
     * initialized with even if the user changed their preferred conversation model
     * (preference changes take effect on next launch).
     */
    val loadedModelPath: String?

    /**
     * Load model weights and initialize the LiteRT-LM engine.
     * Blocks the [LlmDispatcher] thread; observe [isReady] for completion.
     *
     * If the engine is already ready, this is a no-op and the supplied [ModelConfig] is ignored.
     * Call [shutdown] before initializing with a different configuration.
     *
     * @throws [InferenceException] if all backends fail.
     */
    suspend fun initialize(config: ModelConfig)

    /**
     * Send [userMessage] to the model and stream back [GenerationResult] events.
     * The conversation history is preserved across calls until [resetConversation].
     *
     * Cancel the returned [Flow] to abort generation mid-stream.
     */
    fun generate(userMessage: String): Flow<GenerationResult>

    /**
     * [generate] with model thinking off for this send only (#2419). The conversation's thinking setting is unchanged, so the
     * next [generate] thinks again. Used for a turn with little window room left, and for the blank-response or overflow retry.
     *
     * Without [finalRetry] only the per-send `enable_thinking` flag is withheld; the model can still think, and the thinking
     * cuts apply. With [finalRetry] the send runs on a conversation built with thinking off (no thought channel, no thinking
     * instruction) and is never cut: it is the last pass before the fallback.
     */
    fun generateWithoutThinking(
        userMessage: String,
        debugTraceId: String? = null,
        finalRetry: Boolean = false,
    ): Flow<GenerationResult> =
        if (debugTraceId == null) generate(userMessage) else generateWithDebugTrace(userMessage, debugTraceId)

    /**
     * [generate] with thinking capped at [thinkingTokenBudget] tokens for the initial send of this pass (#2884). The cap is
     * sent per send: the conversation is not rebuilt, and the tool continuations of the pass carry no cap.
     */
    fun generateWithThinkingBudget(
        userMessage: String,
        thinkingTokenBudget: Int,
        debugTraceId: String? = null,
    ): Flow<GenerationResult>

    /** True in a debug build when the thinking cap is forced on for device runs (#2884). Always false in release. */
    val thinkingCapDebugOverride: Boolean

    /**
     * DEBUG diagnostic variant of [generate] that correlates app budget estimates with native sends.
     * [debugTraceId] is emitted only in DEBUG builds and must not contain user or model content.
     */
    fun generateWithDebugTrace(
        userMessage: String,
        debugTraceId: String,
    ): Flow<GenerationResult> = generate(userMessage)

    /**
     * DEBUG harness entrypoint that invokes the configured `load_skill("run_intent")`
     * provider through the normal app callback without asking the model to select a tool.
     *
     * @param debugTraceId Optional safe identifier for correlating the probe with app budget logs.
     */
    fun generateDebugLoadSkillAbortProbe(debugTraceId: String? = null): Flow<GenerationResult>
    /**
     * DEBUG harness entrypoint that invokes `load_skill("run_intent")` through the configured
     * ToolManager and sends its response through the native LiteRT conversation continuation.
     * The initial tool call is synthetic; this does not claim model-driven tool selection.
     */
    fun generateDebugLoadSkillNativeContinuationProbe(
        debugTraceId: String? = null,
    ): Flow<GenerationResult>

    /** Cancel any in-flight generation immediately. */
    fun cancelGeneration()
    /**
     * Stop an active generation before a tool result is sent back to LiteRT.
     *
     * Unlike [cancelGeneration], this must not call native `cancelProcess()` from inside
     * LiteRT's synchronous tool-provider callback. Implementations discard and settle the
     * current conversation before allowing the next generation to use the engine.
     */
    fun abortGenerationBeforeToolContinuation()

    /**
     * Generate a response for [prompt] using an **isolated conversation** that does
     * not share KV cache state with the active chat. Safe to call for side tasks such
     * as title generation — the chat context is not affected.
     *
     * @param systemPrompt Optional system prompt for the isolated conversation. Pass a
     *   directive prompt (e.g. "Reply with only a title, no explanation") to constrain
     *   the model's output format. Defaults to null (no system instruction).
     * @param thinkingEnabled Optional override for the isolated conversation's thinking
     *   channel. Pass false for bounded JSON generation paths that should skip reasoning
     *   tokens and respond directly.
     * @param stopOnFirstJsonObject When true, isolated generation returns as soon as a
     *   complete top-level JSON object has been streamed, without waiting for EOS.
     *   Use this for strict JSON contracts where trailing chatter is invalid.
     *
     * Blocks until generation completes. Returns an empty string on error. A Stop (cancelGeneration) that ends the run,
     * before the send or during decode, throws CancellationException (#2504).
     */
    suspend fun generateOnce(
        prompt: String,
        systemPrompt: String? = null,
        thinkingEnabled: Boolean? = null,
        stopOnFirstJsonObject: Boolean = false,
    ): String

    /**
     * [generateOnce] with the reason a run produced no text. Use this when a caller must tell "the model answered
     * nothing" apart from "the engine could not run" (#2499). Same parameters and isolation as [generateOnce].
     *
     * The default wraps [generateOnce] and so never reports [OneShotOutcome.Busy], [OneShotOutcome.NotReady] or
     * [OneShotOutcome.TimedOut]; implementations that can tell them apart override it.
     */
    suspend fun generateOnceOutcome(
        prompt: String,
        systemPrompt: String? = null,
        thinkingEnabled: Boolean? = null,
        stopOnFirstJsonObject: Boolean = false,
    ): OneShotOutcome = OneShotOutcome.Completed(
        generateOnce(prompt, systemPrompt, thinkingEnabled, stopOnFirstJsonObject),
    )
    /**
     * Generate a response for [prompt] using an **isolated conversation** with
     * **schema-constrained decoding**. The model is forced to produce JSON that
     * matches [spec]'s [StructuredOutputSpec.jsonSchema] — no post-hoc parsing
     * or repair is needed.
     *
     * Implementation: creates a synthetic one-shot OpenAPI tool call, enables
     * constrained decoding for the conversation, calls the model with
     * [automaticToolCalling] = false, and extracts the guaranteed-valid JSON
     * from [com.google.ai.edge.litertlm.Message.toolCalls].single().arguments.
     *
     * @param spec The JSON schema to constrain generation against.
     * @param systemPrompt Optional system prompt. The synthetic tool description
     *   is injected alongside this prompt.
     * @param thinkingEnabled Pass false for bounded JSON generation paths that
     *   should skip reasoning tokens and respond directly.
     *
     * Returns guaranteed-valid JSON string on success, empty string on error.
     */
    suspend fun generateStructuredOnce(
        prompt: String,
        spec: StructuredOutputSpec,
        systemPrompt: String? = null,
        thinkingEnabled: Boolean? = null,
    ): String

    /**
     * Clear the conversation context window and start fresh.
     * The engine stays warm — no model reload required.
     */
    suspend fun resetConversation()

    /**
     * Update the system prompt and reset the conversation with the new prompt.
     * The engine stays warm — no model reload required.
     */
    suspend fun updateSystemPrompt(systemPrompt: String)

    /**
     * Recreate the conversation with a new [ModelConfig] while keeping the engine warm.
     *
     * Closes the active LiteRT conversation and creates a new one with the updated
     * [ModelConfig] settings (temperature, top-p, top-k, thinking mode). The engine
     * itself is **not** shut down or re-initialised — only the conversation/session
     * is rebuilt.
     *
     * Safe to call while [isReady] is true and a [generate] call is in flight — the
     * active generation is cancelled before the conversation is reset. After this
     * returns, the next [generate] call starts a fresh conversation with the new
     * configuration.
     *
     * Only conversation-scoped settings are applied. Engine-level settings
     * (model path, backend type, max tokens, speculative decoding) from the original
     * [initialize] call remain in effect — use the full [shutdown]/[initialize] cycle
     * to change those.
     *
     * @throws [InferenceException] if conversation creation fails.
     */
    suspend fun reconfigureConversation(config: ModelConfig)

    /** Release the engine and all native resources. Safe to call multiple times. */
    suspend fun shutdown()

    /**
     * Emits a single [Unit] each time [releaseForMemoryPressure] fires, before the async
     * engine teardown begins. Observers can use this to schedule a re-initialisation so the
     * user sees the loading screen resolve automatically after the eviction, rather than
     * staying stuck until they next interact.
     *
     * Default implementation returns [emptyFlow] so test fakes don't need to override.
     */
    val evictionEvents: Flow<Unit> get() = emptyFlow()

    /**
     * Release the inference session in response to Android memory pressure
     * ([android.content.ComponentCallbacks2.onTrimMemory] level ≥
     * [android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL]).
     *
     * Clears the KV cache and unloads model weights so the system can reclaim RAM.
     * The engine will be re-initialised lazily on the next [initialize] call.
     * This is a fire-and-forget, non-suspending call safe to invoke from the main thread.
     *
     * Two callers (#2674). The memory-pressure path above, from [android.app.Application.onTrimMemory],
     * and the background release in the app module, both on every tier (#3264). The second calls this on its own
     * timer after the app has been backgrounded with the engine ready and idle, instead of waiting for
     * TRIM_MEMORY_BACKGROUND. Both are no-ops when the engine is not ready, is generating, or holds the
     * generation mutex. Embedding and classifier models are not released by either caller.
     *
     * #2692: also a no-op while a multi-call job holds the engine ([beginEngineHold]). The refused release is
     * remembered and runs when the last hold ends. Since API 34, Android no longer delivers TRIM_MEMORY_RUNNING_CRITICAL,
     * so this path is effectively TRIM_MEMORY_BACKGROUND and the deferred retry matters only for that path.
     */
    fun releaseForMemoryPressure() { /* no-op default for test fakes */ }

    /**
     * #2692: true while a multi-call job holds the engine (see [beginEngineHold]). While held,
     * [releaseForMemoryPressure] is a no-op, and the background release waits, so the release
     * cannot land between one job's model calls. Turns back to false when the last hold ends.
     */
    val isHeld: StateFlow<Boolean>

    /**
     * #2692: start a multi-call job, such as a meal plan's sequential [generateOnce] calls. Calls nest.
     * Every call must be paired with [endEngineHold] in a `finally`, so a cancelled or failed job still
     * releases its hold. Holds only stop the release; they do not block generation or init.
     */
    fun beginEngineHold()

    /**
     * #2692: end the hold taken by [beginEngineHold]. An unpaired call is ignored. When the last hold ends and a
     * [releaseForMemoryPressure] was refused while held, that release runs now, once. A hold that refused nothing
     * ends with no release.
     */
    fun endEngineHold()
}
