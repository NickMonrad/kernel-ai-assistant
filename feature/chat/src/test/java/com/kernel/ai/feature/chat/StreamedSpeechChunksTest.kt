package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Streamed sentence chunks (#2265): the chunks a streamed prefix fixes must be the confirmed reply's first chunks. */
class StreamedSpeechChunksTest {
    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private val reply = "Tides come from the Moon's gravity, which pulls the oceans toward it. " +
        "The Sun adds its own pull, about half as strong, so spring tides form when they line up. " +
        "Neap tides happen at quarter moon, when the two pulls cancel. " +
        "Mark the time at 10:30 a.m. and check the 3.14 metre range. Dr. Smith agrees."

    private fun recordingSession(queued: MutableList<Pair<String, Boolean>>) = object : VoiceOutputStreamingSession {
        override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
            queued += text to isFinal
            return VoiceOutputResult.Spoken
        }
    }

    private fun controllerReturning(session: VoiceOutputStreamingSession): VoiceOutputController = mockk {
        coEvery { openStreamingSession(any()) } returns session
    }

    @Test
    fun `every prefix of a reply streams only chunks the confirmed reply speaks first`() = runTest {
        val queued = mutableListOf<Pair<String, Boolean>>()
        speakInSentenceChunks(controllerReturning(recordingSession(queued)), reply)
        val planned = queued.map { it.first }.filter { it.isNotEmpty() }
        assertTrue(planned.size > 2, "reply must split into several chunks: $planned")

        var longestStreamed = 0
        for (end in 0..reply.length) {
            val streamed = streamedSpeechChunks(reply.substring(0, end))
            assertTrue(streamed.size <= planned.size, "prefix ending at $end streams more than the reply: $streamed")
            streamed.forEachIndexed { index, chunk ->
                // A streamed sentence is the start of its planned chunk when a short tail folds into it later.
                assertTrue(planned[index].startsWith(chunk), "prefix ending at $end, chunk $index: $chunk")
            }
            longestStreamed = maxOf(longestStreamed, streamed.size)
        }
        assertTrue(longestStreamed >= 2, "streaming must release chunks before the reply ends: $longestStreamed")
    }

    @Test
    fun `the confirmed reply queues only the chunks the stream did not already queue`() = runTest {
        val full = mutableListOf<Pair<String, Boolean>>()
        speakInSentenceChunks(controllerReturning(recordingSession(full)), reply)

        val streamed = streamedSpeechChunks(reply.substring(0, reply.indexOf("Neap")))
        assertTrue(streamed.isNotEmpty(), "the prefix must fix at least one chunk")

        val queued = mutableListOf<Pair<String, Boolean>>()
        // No controller stub: opening a second session would throw, so the streamed session must be reused.
        val unused: VoiceOutputController = mockk()
        val result = speakInSentenceChunks(
            unused,
            reply,
            PresynthesisedSpeech(recordingSession(queued), streamed),
        )

        assertEquals(VoiceOutputResult.Spoken, result)
        assertEquals(full.drop(streamed.size), queued)
    }

    @Test
    fun `a folded final sentence queues only its remainder after the streamed chunk`() = runTest {
        val first = "In Palmerston North, Manawatu-Wanganui, it's 24 degrees with partly cloudy skies " +
            "and a light breeze, feeling like 25 degrees."
        val folded = "$first Thanks."
        val streamed = streamedSpeechChunks("$first Th")
        assertEquals(1, streamed.size, "the first sentence is streamed before the tail arrives: $streamed")

        val queued = mutableListOf<Pair<String, Boolean>>()
        val unused: VoiceOutputController = mockk()
        speakInSentenceChunks(unused, folded, PresynthesisedSpeech(recordingSession(queued), streamed))

        assertEquals(listOf("Thanks." to true), queued)
    }

    @Test
    fun `a streamed chunk the confirmed reply does not start with cancels the stream and speaks the reply from the start`() = runTest {
        val full = mutableListOf<Pair<String, Boolean>>()
        speakInSentenceChunks(controllerReturning(recordingSession(full)), reply)

        val cancels = mutableListOf<Unit>()
        val streamedSession = object : VoiceOutputStreamingSession {
            override suspend fun append(text: String, isFinal: Boolean) = VoiceOutputResult.Spoken
            override suspend fun cancel() {
                cancels += Unit
            }
        }
        val queued = mutableListOf<Pair<String, Boolean>>()
        speakInSentenceChunks(
            controllerReturning(recordingSession(queued)),
            reply,
            PresynthesisedSpeech(streamedSession, listOf("Something else entirely.")),
        )

        assertEquals(1, cancels.size)
        assertEquals(full, queued)
    }

    @Test
    fun `a revised streamed prefix hands its held session to dropHeld`() = runTest {
        val full = mutableListOf<Pair<String, Boolean>>()
        speakInSentenceChunks(controllerReturning(recordingSession(full)), reply)

        val streamedSession = recordingSession(mutableListOf())
        val dropped = mutableListOf<VoiceOutputStreamingSession>()
        val queued = mutableListOf<Pair<String, Boolean>>()
        speakInSentenceChunks(
            controllerReturning(recordingSession(queued)),
            reply,
            PresynthesisedSpeech(streamedSession, listOf("Something else entirely.")),
            dropHeld = { dropped += it },
        )

        assertEquals(listOf(streamedSession), dropped)
        assertEquals(full, queued)
    }

    @Test
    fun `a streamed prefix whose held playback already ended speaks only the rest on a new session`() = runTest {
        val full = mutableListOf<Pair<String, Boolean>>()
        speakInSentenceChunks(controllerReturning(recordingSession(full)), reply)

        val streamed = streamedSpeechChunks(reply.substring(0, reply.indexOf("Neap")))
        val queued = mutableListOf<Pair<String, Boolean>>()
        speakInSentenceChunks(controllerReturning(recordingSession(queued)), reply, PresynthesisedSpeech(null, streamed))

        assertEquals(full.drop(streamed.size), queued)
    }
}
