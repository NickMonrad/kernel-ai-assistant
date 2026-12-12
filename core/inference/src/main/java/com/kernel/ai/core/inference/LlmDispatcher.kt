package com.kernel.ai.core.inference

import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

/**
 * Dedicated single-threaded dispatcher for all LiteRT-LM operations.
 *
 * LiteRT-LM's [com.google.ai.edge.litertlm.Conversation] is NOT thread-safe.
 * Pinning all inference work to a single named thread ensures safety and makes
 * profiling/debugging straightforward (look for "llm-inference" in traces).
 *
 * Exception (#2562): a conversation create or close under the generation mutex runs on a separate native-call thread
 * with a bound, because a native call that never returns cannot be interrupted and would wedge this thread. The
 * engine abandons such a call and does not wait on it here. Everything else still runs on this thread.
 */
val LlmDispatcher = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "llm-inference").apply { isDaemon = true }
}.asCoroutineDispatcher()
