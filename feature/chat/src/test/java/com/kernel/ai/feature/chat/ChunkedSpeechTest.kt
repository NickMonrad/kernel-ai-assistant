package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.skills.SpeechPause
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ChunkedSpeechTest {
    @BeforeEach
    fun setUp() {
        // Debug timing lines call android.util.Log, which a plain JVM test cannot run.
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    /** Appended text as (text, isFinal); a pause shows up as ("<pause N>", false). */
    private val appended = mutableListOf<Pair<String, Boolean>>()
    private val session = object : VoiceOutputStreamingSession {
        override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
            appended += text to isFinal
            return VoiceOutputResult.Spoken
        }

        override suspend fun appendPause(durationMs: Long) {
            appended += "<pause $durationMs>" to false
        }
    }
    private val controller: VoiceOutputController = mockk {
        coEvery { openStreamingSession(any()) } returns session
    }

    @Test
    fun `a pause marker ends the intro chunk, pauses, then speaks the next sentence on its own`() = runTest {
        val reply = "You have 3 events today.${SpeechPause.MARKER}10:00 to 10:15 AM, Test standup. " +
            "11:00 to 11:30 AM, Test design review. 1:00 to 1:45 PM, Test lunch with Sam."

        speakInSentenceChunks(controller, reply)

        assertEquals("You have 3 events today." to false, appended[0])
        assertEquals("<pause ${SpeechPause.DURATION_MS}>" to false, appended[1])
        assertEquals("10:00 to 10:15 AM, Test standup." to false, appended[2])
        assertTrue(appended.last().second, "last chunk must be final: $appended")
        assertTrue(appended.none { SpeechPause.MARKER in it.first }, "marker never reaches the voice: $appended")
    }

    @Test
    fun `a first sentence over 80 characters is not cut at a comma`() = runTest {
        val reply = "In Palmerston North, Manawatu-Wanganui, it's 24 degrees with partly cloudy skies " +
            "and a light breeze, feeling like 25 degrees. Today's high is 28 degrees, low is 21 degrees."

        assertEquals(VoiceOutputResult.Spoken, speakInSentenceChunks(controller, reply))

        assertTrue(appended.first().first.endsWith("feeling like 25 degrees."), "first chunk: ${appended.first().first}")
        assertTrue(appended.last().second, "last chunk must be final")
    }

    @Test
    fun `a multi-day forecast never starts a chunk with degrees`() = runTest {
        val reply = "In Palmerston North, it's 12 degrees, thunderstorm with hail, feeling like 9 degrees. " +
            "Today's high is 18 degrees, low is 10 degrees. " +
            "Sun 16 Nov: high 28 degrees, low 21 degrees. " +
            "Mon 17 Nov: high 26 degrees, low 19 degrees."

        speakInSentenceChunks(controller, reply)

        assertTrue(appended.none { it.first.trimStart().startsWith("degrees") }, "chunks: $appended")
    }

    @Test
    fun `abbreviations and clock times do not end a chunk`() = runTest {
        val reply = "Your project review meeting with the design team starts at 10:30 a.m. tomorrow, " +
            "so bring the notes. Dr. Smith will confirm the room."

        speakInSentenceChunks(controller, reply)

        assertTrue(appended.first().first.contains("tomorrow"), "first chunk split at a.m.: $appended")
        assertTrue(appended.none { it.first.trimEnd().endsWith("Dr.") }, "split after Dr.: $appended")
        assertTrue(appended.last().second, "last chunk must be final")
    }

    @Test
    fun `a long weather reply is spoken in several chunks with the last one final`() = runTest {
        val weather = "In Brisbane, it's 22 degrees, drizzle, feeling like 25 degrees. " +
            "Today's high is 28 degrees, low is 21 degrees. " +
            "Rain chance is 87 percent, so take an umbrella if you're heading out this afternoon."

        assertEquals(VoiceOutputResult.Spoken, speakInSentenceChunks(controller, weather))

        assertTrue(appended.size > 1, "expected more than one chunk, got $appended")
        assertTrue(appended.last().second, "last chunk must be final")
        assertTrue(appended.dropLast(1).none { it.second }, "only the last chunk is final")
        assertEquals(
            weather.replace(Regex("""\s+"""), " ").trim(),
            appended.joinToString(" ") { it.first }.replace(Regex("""\s+"""), " ").trim(),
        )
    }

    @Test
    fun `a short reply is one final chunk`() = runTest {
        speakInSentenceChunks(controller, "It's 6:22 AM.")
        assertEquals(listOf("It's 6:22 AM." to true), appended)
    }

    @Test
    fun `a short final sentence is folded into the chunk before it`() = runTest {
        val reply = "In Palmerston North, Manawatu-Wanganui, it's 24 degrees with partly cloudy skies " +
            "and a light breeze, feeling like 25 degrees. Thanks."

        speakInSentenceChunks(controller, reply)

        assertEquals(1, appended.size, "a 7-character tail must not be its own chunk: $appended")
        assertTrue(appended.single().first.endsWith("feeling like 25 degrees. Thanks."), "chunks: $appended")
        assertTrue(appended.single().second, "the only chunk must be final")
    }

    @Test
    fun `a chunk the engine rejects closes the session and reports unavailable`() = runTest {
        val calls = mutableListOf<Pair<String, Boolean>>()
        val failing = object : VoiceOutputStreamingSession {
            override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
                calls += text to isFinal
                return if (calls.size == 1) VoiceOutputResult.Unavailable("engine gone") else VoiceOutputResult.Spoken
            }
        }
        val failingController: VoiceOutputController = mockk {
            coEvery { openStreamingSession(any()) } returns failing
        }
        val text = "In Brisbane, it's 22 degrees, drizzle, feeling like 25 degrees. " +
            "Today's high is 28 degrees, low is 21 degrees. " +
            "Rain chance is 87 percent, so take an umbrella if you're heading out this afternoon."

        assertEquals(
            VoiceOutputResult.Unavailable("engine gone"),
            speakInSentenceChunks(failingController, text),
        )
        assertEquals(2, calls.size, "expected the failed chunk then a closing final append: $calls")
        assertEquals("" to true, calls.last())
    }

    @Test
    fun `cancellation mid-loop sends a final close to the session`() = runTest {
        val firstChunkAppended = CompletableDeferred<Unit>()
        val hangingSession = object : VoiceOutputStreamingSession {
            override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
                appended += text to isFinal
                if (appended.size == 1) {
                    firstChunkAppended.complete(Unit)
                    awaitCancellation() // Hold between chunks so cancellation lands mid-loop.
                }
                return VoiceOutputResult.Spoken
            }
        }
        coEvery { controller.openStreamingSession(any()) } returns hangingSession
        val longText = "First sentence of a long enough reply to need chunking. " +
            "Second sentence that would otherwise keep streaming. Third sentence for good measure."

        val job = launch { speakInSentenceChunks(controller, longText) }
        firstChunkAppended.await()
        job.cancel()
        job.join()

        // The default VoiceOutputStreamingSession.cancel() closes with an empty final append,
        // so Android TTS marks the final chunk queued and Sherpa closes its chunk channel.
        assertEquals("" to true, appended.last(), "cancellation must close the session, got $appended")
        assertTrue(appended.dropLast(1).none { it.second }, "no content chunk may be final: $appended")
    }

    @Test
    fun `cancellation invokes a session cancel override instead of appending`() = runTest {
        val firstChunkAppended = CompletableDeferred<Unit>()
        var cancelled = false
        val hangingSession = object : VoiceOutputStreamingSession {
            override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
                appended += text to isFinal
                firstChunkAppended.complete(Unit)
                awaitCancellation()
            }

            override suspend fun cancel() {
                cancelled = true
            }
        }
        coEvery { controller.openStreamingSession(any()) } returns hangingSession

        val job = launch {
            speakInSentenceChunks(controller, "A reply long enough to be split into chunks, with more than one sentence. Second sentence here.")
        }
        firstChunkAppended.await()
        job.cancel()
        job.join()

        assertTrue(cancelled, "session.cancel() must run on cancellation")
        assertTrue(appended.none { it.second }, "no final append expected when cancel() is overridden: $appended")
    }

    @Test
    fun `non-streamed first chunk ends at the first full stop from 40 characters`() {
        val buffer = StringBuilder("Sure, that's right. It is 24 degrees in Palmerston North today, with a light breeze.")

        val chunk = popNextStreamingSpeechChunk(
            buffer = buffer,
            minChunkLength = VOICE_FIRST_CHUNK_MIN_LENGTH,
            preferredChunkLength = Int.MAX_VALUE,
        )

        assertEquals("Sure, that's right. It is 24 degrees in Palmerston North today, with a light breeze.", chunk)
        assertEquals("", buffer.toString())
    }

    @Test
    fun `number ranges keep their dash so Sherpa reads them as a range`() {
        assertEquals("Open days 1–7 this week.", normalizeChatTextForSpeech("Open days 1–7 this week."))
    }

    @Test
    fun `a spaced dash between words becomes a comma pause`() {
        assertEquals("Yes, no.", normalizeChatTextForSpeech("Yes – no."))
    }

    @Test
    fun `a forced chunk ending in a curly closing quote gets no second full stop`() {
        assertEquals("He said the ground.\u201D", finalizeChatTextForSpeech("He said the ground.\u201D"))
    }

    @Test
    fun `a forced chunk ending in a curly closing apostrophe gets no second full stop`() {
        assertEquals("it's mine.\u2019", finalizeChatTextForSpeech("it's mine.\u2019"))
    }

    @Test
    fun `a forced chunk ending in a curly quote with no stop gets its full stop before the quote`() {
        assertEquals("He said the ground.\u201D", finalizeChatTextForSpeech("He said the ground\u201D"))
    }

    @Test
    fun `a whitespace boundary after a curly-quoted sentence adds no comma`() {
        assertEquals(
            "the ground.\u201D",
            shapeSpeechChunkForPlayback("the ground.\u201D", SpeechChunkBoundaryType.WHITESPACE),
        )
    }

    @Test
    fun `a whitespace boundary after a curly-quoted word adds the comma before the quote`() {
        assertEquals(
            "the ground,\u201D",
            shapeSpeechChunkForPlayback("the ground\u201D", SpeechChunkBoundaryType.WHITESPACE),
        )
    }

    @Test
    fun `a closing brace after a full stop gets no second full stop`() {
        assertEquals("it is ready.}", shapeSpeechChunkForPlayback("it is ready.}", SpeechChunkBoundaryType.FORCED))
    }

    // #2651: the heat start rule speaks the chunker's first chunk, so the cut never splits a value.

    @Test
    fun `firstSpeechChunk does not cut inside a decimal number`() {
        val chunk = firstSpeechChunk("It's 12.5 degrees in Auckland today and sunny. Rain is later in the evening.")
        assertTrue(chunk.contains("12.5"), "the cut split the number: $chunk")
        assertFalse(chunk.contains("Rain"), "the cut did not stop at the sentence end: $chunk")
    }

    @Test
    fun `firstSpeechChunk keeps a whole price`() {
        val chunk = firstSpeechChunk("The total comes to $4.99 for the whole bundle today. The price may change later.")
        assertTrue(chunk.contains("$4.99"), "the cut split the price: $chunk")
        assertFalse(chunk.contains("may change"), "the cut did not stop at the sentence end: $chunk")
    }

    @Test
    fun `firstSpeechChunk returns normalized text without raw markdown`() {
        val chunk = firstSpeechChunk("**Important** notice for you today and tomorrow. It explains the whole change.")
        assertFalse(chunk.contains("*"), "raw markdown survived the cut: $chunk")
    }
}
