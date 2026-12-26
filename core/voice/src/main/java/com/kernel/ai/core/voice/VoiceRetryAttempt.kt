package com.kernel.ai.core.voice

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext

/**
 * #2944: marks a capture start that is the retry of a request (its second listen). A retry never hands a stall to the
 * offline model, so a request hands off at most once. A hand-off in which the offline model hears nothing still gets this
 * retry ([handOffBlocksRetry]). A retry that stalls ends with the normal error.
 */
class VoiceRetryAttempt : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<VoiceRetryAttempt>
}

/** Runs [block] as a retry start when [retry] is true. Wrap the `startListening` call of every retry. */
suspend fun <T> withVoiceRetryAttempt(retry: Boolean, block: suspend () -> T): T =
    if (retry) withContext(VoiceRetryAttempt()) { block() } else block()
