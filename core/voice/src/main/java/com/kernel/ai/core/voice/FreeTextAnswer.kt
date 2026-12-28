package com.kernel.ai.core.voice

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext

/**
 * #2877: marks a capture start whose answer is saved or sent as the user's own words (a reminder, a note, a message).
 * When native speech-to-text gives no result, its last partial stands in for the answer only if the last two partials
 * were the same: a partial that was still growing can miss the last words. Without this mark a slot reply uses any
 * partial (#2865).
 */
class FreeTextAnswer : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<FreeTextAnswer>
}

/** Runs [block] as the start of a free-text capture when [freeText] is true. Wrap the `startListening` call. */
suspend fun <T> withFreeTextAnswer(freeText: Boolean, block: suspend () -> T): T =
    if (freeText) withContext(FreeTextAnswer()) { block() } else block()
