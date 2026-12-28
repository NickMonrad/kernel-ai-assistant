package com.kernel.ai.assistant

import com.kernel.ai.core.voice.NATIVE_NOT_READY
import com.kernel.ai.core.voice.NATIVE_STALLED
import com.kernel.ai.core.voice.NATIVE_STALLED_AFTER_SPEECH
import com.kernel.ai.core.voice.NO_SPEECH_WINDOW_EXHAUSTED
import com.kernel.ai.core.voice.PLATFORM_NOT_READY
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * #2944 part 2: which wake-word failures skip the bounded second attempt. A stall after speech keeps the retry when
 * no offline hand-off happened (today's behaviour), and a hand-off already gives the second recogniser, so no
 * further attempt starts. Attempts never grow past the existing two.
 */
class WakeStallRetryPolicyTest {
    @Test
    fun `a stall after speech keeps the bounded retry when no hand-off happened (#2944)`() {
        assertEquals(false, wakeSkipsRetryAfterError(NATIVE_STALLED_AFTER_SPEECH, handedOff = false))
    }

    @Test
    fun `a handed-off capture never starts a second wake attempt (#2944)`() {
        assertEquals(true, wakeSkipsRetryAfterError(NATIVE_STALLED_AFTER_SPEECH, handedOff = true))
        assertEquals(true, wakeSkipsRetryAfterError(NATIVE_STALLED, handedOff = true))
        assertEquals(true, wakeSkipsRetryAfterError(null, handedOff = true))
    }

    @Test
    fun `a stall before speech still skips the retry when no hand-off happened (#2944)`() {
        assertEquals(true, wakeSkipsRetryAfterError(NATIVE_STALLED, handedOff = false))
    }

    @Test
    fun `existing no-retry categories are unchanged (#2944)`() {
        assertEquals(true, wakeSkipsRetryAfterError(NO_SPEECH_WINDOW_EXHAUSTED, handedOff = false))
        assertEquals(true, wakeSkipsRetryAfterError(NATIVE_NOT_READY, handedOff = false))
        assertEquals(true, wakeSkipsRetryAfterError(PLATFORM_NOT_READY, handedOff = false))
    }

    @Test
    fun `other failures keep the bounded retry (#2944)`() {
        assertEquals(false, wakeSkipsRetryAfterError(null, handedOff = false))
    }
}
