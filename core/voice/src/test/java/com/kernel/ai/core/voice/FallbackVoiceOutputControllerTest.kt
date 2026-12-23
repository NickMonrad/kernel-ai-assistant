package com.kernel.ai.core.voice

import com.kernel.ai.core.voice.kokoro.KokoroVoiceOutputController
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FallbackVoiceOutputControllerTest {

    private val dispatcher = StandardTestDispatcher()

    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val sherpa: SherpaOnnxVoiceOutputController = mockk(relaxed = true)
    private val kokoro: KokoroVoiceOutputController = mockk(relaxed = true)
    private val inflect: InflectMicroVoiceOutputController = mockk(relaxed = true)
    private val androidTts: AndroidTextToSpeechController = mockk(relaxed = true)
    private val selectedEngine = MutableStateFlow(VoiceOutputEngine.AndroidTts)

    private val sherpaEvents = MutableSharedFlow<VoiceOutputEvent>(extraBufferCapacity = 8)
    private val inflectEvents = MutableSharedFlow<VoiceOutputEvent>(extraBufferCapacity = 8)
    private val androidEvents = MutableSharedFlow<VoiceOutputEvent>(extraBufferCapacity = 8)
    private val kokoroEvents = MutableSharedFlow<VoiceOutputEvent>(extraBufferCapacity = 8)
    private val sherpaModel = EngineModel(sherpaEvents)
    private val inflectModel = EngineModel(inflectEvents)
    private val kokoroModel = EngineModel(kokoroEvents)
    @BeforeEach
    fun setup() {
        every { voiceOutputPreferences.selectedEngine } returns selectedEngine
        every { sherpa.events } returns sherpaEvents
        every { inflect.events } returns inflectEvents
        every { androidTts.events } returns androidEvents
        every { kokoro.events } returns kokoroEvents
    }

    @Test
    fun `stopAfterCurrentChunk finishes a Kokoro chunk and stops no other engine`() = runTest(dispatcher) {
        every { kokoro.stopAfterCurrentChunk() } returns true
        val controller = buildController()

        assertTrue(controller.stopAfterCurrentChunk())
        verify(exactly = 0) { sherpa.stop() }
        verify(exactly = 0) { inflect.stop() }
        verify(exactly = 0) { androidTts.stop() }
    }

    @Test
    fun `stopAfterCurrentChunk finishes a Sherpa chunk when Kokoro is not playing`() = runTest(dispatcher) {
        every { kokoro.stopAfterCurrentChunk() } returns false
        every { sherpa.stopAfterCurrentChunk() } returns true
        val controller = buildController()

        assertTrue(controller.stopAfterCurrentChunk())
        verify(exactly = 0) { androidTts.stop() }
    }

    @Test
    fun `stopAfterCurrentChunk stops every engine at once and returns false when nothing is audible`() = runTest(dispatcher) {
        every { kokoro.stopAfterCurrentChunk() } returns false
        every { sherpa.stopAfterCurrentChunk() } returns false
        val controller = buildController()

        assertFalse(controller.stopAfterCurrentChunk())
        verify(atLeast = 1) { inflect.stop() }
        verify(atLeast = 1) { androidTts.stop() }
    }

    @Test
    fun `warmUp selects Android TTS when Android engine is preferred`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken

        val controller = buildController()
        val result = controller.warmUp()

        assertEquals(VoiceOutputResult.Spoken, result)
        coVerify(exactly = 0) { sherpa.warmUp() }
        coVerify(exactly = 1) { androidTts.warmUp() }
    }

    @Test
    fun `warmUp selects Sherpa when Sherpa engine is preferred and available`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            coEvery { sherpa.warmUp() } returns VoiceOutputResult.Spoken

            val controller = buildController()
            val result = controller.warmUp()

            assertEquals(VoiceOutputResult.Spoken, result)
            coVerify(exactly = 1) { sherpa.warmUp() }
            coVerify(exactly = 0) { androidTts.warmUp() }
        }

    @Test
    fun `warmUp falls back to Android TTS when Sherpa is unavailable`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        coEvery { sherpa.warmUp() } returns VoiceOutputResult.Unavailable("AAR missing")
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken

        val controller = buildController()
        val result = controller.warmUp()

        assertEquals(VoiceOutputResult.Spoken, result)
        coVerify(exactly = 1) { sherpa.warmUp() }
        coVerify(exactly = 1) { androidTts.warmUp() }
    }

    @Test
    fun `warmUp returns Unavailable when both backends fail`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        coEvery { sherpa.warmUp() } returns VoiceOutputResult.Unavailable("no AAR")
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Unavailable("no TTS engine")

        val controller = buildController()
        val result = controller.warmUp()

        assertInstanceOf(VoiceOutputResult.Unavailable::class.java, result)
        coVerify(exactly = 1) { sherpa.warmUp() }
        coVerify(exactly = 1) { androidTts.warmUp() }
    }

    @Test
    fun `warmUp with Kokoro selected and low memory never loads Kokoro and falls back without a notice`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.KokoroExperimental
            coEvery { kokoro.warmUpIfHeadroom() } returns VoiceOutputResult.Unavailable("low memory")
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken

            val controller = buildController()
            val result = controller.warmUp()

            assertEquals(VoiceOutputResult.Spoken, result)
            coVerify(exactly = 1) { kokoro.warmUpIfHeadroom() }
            coVerify(exactly = 0) { kokoro.warmUp() }
            coVerify(exactly = 0) { kokoro.warmUpForReply() }
            coVerify(exactly = 1) { inflect.warmUp() }
        }

    @Test
    fun `warmUp with Kokoro selected and enough memory uses the Kokoro load`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.KokoroExperimental
        coEvery { kokoro.warmUpIfHeadroom() } returns VoiceOutputResult.Spoken

        val controller = buildController()
        val result = controller.warmUp()

        assertEquals(VoiceOutputResult.Spoken, result)
        coVerify(exactly = 1) { kokoro.warmUpIfHeadroom() }
        coVerify(exactly = 0) { inflect.warmUp() }
    }

    @Test
    fun `speak routes to Android TTS when Android engine is selected`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        val request = VoiceSpeakRequest("Hello fallback")
        coEvery { androidTts.speak(request) } returns VoiceOutputResult.Spoken

        val controller = buildController()
        val result = controller.speak(request)

        assertEquals(VoiceOutputResult.Spoken, result)
        coVerify(exactly = 0) { sherpa.readyForNewReply() }
        coVerify(exactly = 0) { sherpa.speak(any()) }
        coVerify(exactly = 1) { androidTts.speak(request) }
    }

    @Test
    fun `speak routes to Sherpa when Sherpa engine is selected and available`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            val request = VoiceSpeakRequest("Kia ora")
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
            coEvery { sherpa.speak(request) } returns VoiceOutputResult.Spoken

            val controller = buildController()
            val result = controller.speak(request)

            assertEquals(VoiceOutputResult.Spoken, result)
            coVerify(exactly = 1) { sherpa.readyForNewReply() }
            coVerify(exactly = 1) { sherpa.speak(request) }
            coVerify(exactly = 0) { androidTts.speak(any()) }
        }

    @Test
    fun `speak routes to Kokoro when Kokoro engine is selected`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.KokoroExperimental
        val request = VoiceSpeakRequest("Kokoro regression")
        coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
        coEvery { kokoro.speakWithRemainder(request, any()) } returns VoiceOutputResult.Spoken

        val controller = buildController()
        val result = controller.speak(request)

        assertEquals(VoiceOutputResult.Spoken, result)
        coVerify(exactly = 1) { kokoro.warmUpForReply() }
        coVerify(exactly = 1) { kokoro.speakWithRemainder(request, any()) }
        coVerify(exactly = 0) { sherpa.speak(any()) }
        coVerify(exactly = 0) { inflect.speak(any()) }
        coVerify(exactly = 0) { androidTts.speak(any()) }
    }

    @Test
    fun `speak falls back to Android TTS when Sherpa warmUp is unavailable`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        val request = VoiceSpeakRequest("Lazy init")
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Unavailable("no AAR")
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { androidTts.speak(request) } returns VoiceOutputResult.Spoken

        val controller = buildController()
        val result = controller.speak(request)

        assertEquals(VoiceOutputResult.Spoken, result)
        coVerify(exactly = 1) { sherpa.readyForNewReply() }
        coVerify(exactly = 1) { androidTts.warmUp() }
        coVerify(exactly = 1) { androidTts.speak(request) }
    }

    @Test
    fun `speak falls back to Android TTS when the selected Sherpa voice pack is not downloaded`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            val request = VoiceSpeakRequest("Fallback voice pack")
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Unavailable("Voice pack not downloaded")
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(request) } returns VoiceOutputResult.Spoken

            val controller = buildController()
            val result = controller.speak(request)

            assertEquals(VoiceOutputResult.Spoken, result)
            coVerify(exactly = 1) { sherpa.readyForNewReply() }
            coVerify(exactly = 1) { androidTts.warmUp() }
            coVerify(exactly = 1) { androidTts.speak(request) }
        }

    @Test
    fun `speak falls back to Android TTS when Sherpa speak fails`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        val request = VoiceSpeakRequest("Fallback after Sherpa error")
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        coEvery { sherpa.speak(request) } returns VoiceOutputResult.Unavailable("generation failed")
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { androidTts.speak(request) } returns VoiceOutputResult.Spoken

        val controller = buildController()
        val result = controller.speak(request)

        assertEquals(VoiceOutputResult.Spoken, result)
        coVerify(exactly = 1) { sherpa.speak(request) }
        coVerify(exactly = 1) { androidTts.speak(request) }
    }

    @Test
    fun `openStreamingSession routes to Sherpa when Sherpa is selected and available`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            val request = VoiceSpeakRequest("Kia ora")
            val session = mockk<VoiceOutputStreamingSession>()
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
            coEvery { session.append("Kia ora", true) } returns VoiceOutputResult.Spoken
            coEvery { sherpa.openStreamingSession(request) } returns session

            val controller = buildController()
            val result = controller.openStreamingSession(request)

            assertEquals(VoiceOutputResult.Spoken, result.append("Kia ora", isFinal = true))
            coVerify(exactly = 1) { sherpa.openStreamingSession(request) }
            coVerify(exactly = 0) { androidTts.openStreamingSession(any()) }
        }

    @Test
    fun `Sherpa streaming session records speak start and end with the engine`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            val request = VoiceSpeakRequest("Kia ora")
            val session = mockk<VoiceOutputStreamingSession>()
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
            coEvery { sherpa.openStreamingSession(request) } returns session
            coEvery { session.append("Kia ora", true) } returns VoiceOutputResult.Unavailable("generation failed")
            com.kernel.ai.core.inference.diagnostics.JandalEvents.install(
                java.io.File.createTempFile("jandal-tts-stream", ".log"),
            )
            val mark = System.nanoTime() % 999_999_999L
            com.kernel.ai.core.inference.diagnostics.JandalEvents.record("test", "mark", "id" to mark)

            val result = buildController().openStreamingSession(request).append("Kia ora", isFinal = true)
            com.kernel.ai.core.inference.diagnostics.JandalEvents.awaitWritesForTest()

            assertEquals(VoiceOutputResult.Unavailable("generation failed"), result)
            val exported = com.kernel.ai.core.inference.diagnostics.JandalEvents.exportLines()
            val lines = exported.drop(exported.indexOfLast { " test mark " in it && "id=$mark" in it } + 1)
            org.junit.jupiter.api.Assertions.assertTrue(
                lines.any { " tts speak_start " in it && "engine=SHERPA_EXPERIMENTAL" in it && "streaming=true" in it },
                lines.toString(),
            )
            org.junit.jupiter.api.Assertions.assertTrue(
                lines.any { " tts speak_failed " in it && "category=UNAVAILABLE" in it },
                lines.toString(),
            )
            org.junit.jupiter.api.Assertions.assertTrue(
                lines.any { " tts speak_end " in it && "spoken=false" in it && "reason=ERROR" in it },
                lines.toString(),
            )
        }

    /** A Sherpa-like session whose playback outcome the test decides. */
    private class OutcomeSession : VoiceOutputStreamingSession, ReportsStreamPlaybackOutcome {
        override val playbackOutcome = kotlinx.coroutines.CompletableDeferred<StreamPlaybackOutcome>()
        override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult = VoiceOutputResult.Spoken
    }

    /** Records a unique mark and returns a reader for the `tts` lines logged after it. */
    private fun ttsLinesAfterMark(): () -> List<String> {
        com.kernel.ai.core.inference.diagnostics.JandalEvents.install(java.io.File.createTempFile("jandal-tts", ".log"))
        val mark = System.nanoTime() % 999_999_999L
        com.kernel.ai.core.inference.diagnostics.JandalEvents.record("test", "mark", "id" to mark)
        return {
            com.kernel.ai.core.inference.diagnostics.JandalEvents.awaitWritesForTest()
            val exported = com.kernel.ai.core.inference.diagnostics.JandalEvents.exportLines()
            exported.drop(exported.indexOfLast { " test mark " in it && "id=$mark" in it } + 1).filter { " tts " in it }
        }
    }

    /** The watcher resumes on the controller's IO scope, so wait (real time) for its line. */
    private fun awaitSpeakEnd(lines: () -> List<String>): String {
        repeat(100) {
            lines().firstOrNull { " tts speak_end " in it }?.let { return it }
            Thread.sleep(20)
        }
        error("no speak_end in ${lines()}")
    }

    /** Opens a Sherpa stream through [controller]; returns the wrapped stream and the engine session behind it. */
    private suspend fun openSherpaStream(
        controller: FallbackVoiceOutputController,
    ): Pair<VoiceOutputStreamingSession, OutcomeSession> {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        val session = OutcomeSession()
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        coEvery { sherpa.openStreamingSession(any()) } returns session
        return controller.openStreamingSession(VoiceSpeakRequest("You have 2 events today.")) to session
    }

    @Test
    fun `streamed speak_end waits for playback to end, not for the final chunk to be queued`() = runTest(dispatcher) {
        val lines = ttsLinesAfterMark()
        val (stream, session) = openSherpaStream(buildController())

        stream.append("Last chunk.", isFinal = true)
        Thread.sleep(100)
        assertEquals(emptyList<String>(), lines().filter { " tts speak_end " in it }, "no speak_end before playback ends")

        session.playbackOutcome.complete(StreamPlaybackOutcome.COMPLETED)

        val end = awaitSpeakEnd(lines)
        org.junit.jupiter.api.Assertions.assertTrue("spoken=true" in end && "reason=COMPLETED" in end, end)
    }

    @Test
    fun `a synthesis failure mid-reply ends the event with ERROR`() = runTest(dispatcher) {
        val lines = ttsLinesAfterMark()
        val (stream, session) = openSherpaStream(buildController())
        stream.append("First chunk.", isFinal = false)

        session.playbackOutcome.complete(StreamPlaybackOutcome.FAILED)

        val end = awaitSpeakEnd(lines)
        org.junit.jupiter.api.Assertions.assertTrue("spoken=false" in end && "reason=ERROR" in end, end)
        org.junit.jupiter.api.Assertions.assertTrue(lines().any { " tts speak_failed " in it }, lines().toString())
    }

    @Test
    fun `stop ends the event at once, with the reason the caller gave`() = runTest(dispatcher) {
        val cases = listOf<Pair<(FallbackVoiceOutputController) -> Unit, String>>(
            { c: FallbackVoiceOutputController -> c.stop() } to "reason=STOPPED",
            { c: FallbackVoiceOutputController -> c.stopFor(SpeechStopReason.USER) } to "reason=STOPPED_BY_USER",
            { c: FallbackVoiceOutputController -> c.stopFor(SpeechStopReason.BACKGROUND) } to "reason=INTERRUPTED_BACKGROUND",
            { c: FallbackVoiceOutputController -> c.stopFor(SpeechStopReason.NEW_REPLY) } to "reason=REPLACED",
        )
        for ((stop, expected) in cases) {
            val lines = ttsLinesAfterMark()
            val controller = buildController()
            val (_, session) = openSherpaStream(controller)

            stop(controller)
            // The engine then reports its own cancel; the event has already ended and is not logged twice.
            session.playbackOutcome.complete(StreamPlaybackOutcome.CANCELLED)
            Thread.sleep(50)

            val ends = lines().filter { " tts speak_end " in it }
            assertEquals(1, ends.size, ends.toString())
            org.junit.jupiter.api.Assertions.assertTrue(ends.single().hasTokens("spoken=false", expected), ends.single())
        }
    }

    @Test
    fun `a one-shot speak during a streamed reply ends that reply as REPLACED`() = runTest(dispatcher) {
        val lines = ttsLinesAfterMark()
        val controller = buildController()
        openSherpaStream(controller)
        coEvery { sherpa.speak(any()) } returns VoiceOutputResult.Spoken

        controller.speak(VoiceSpeakRequest("What time?"))

        val end = awaitSpeakEnd(lines)
        org.junit.jupiter.api.Assertions.assertTrue(end.hasTokens("reason=REPLACED"), end)
    }

    @Test
    fun `a stop that bypasses this controller still ends the event, as STOPPED`() = runTest(dispatcher) {
        val lines = ttsLinesAfterMark()
        val (_, session) = openSherpaStream(buildController())

        session.playbackOutcome.complete(StreamPlaybackOutcome.CANCELLED)

        val end = awaitSpeakEnd(lines)
        org.junit.jupiter.api.Assertions.assertTrue(end.hasTokens("spoken=false", "reason=STOPPED"), end)
    }

    /** True when every token is a whole space-separated field ("reason=STOPPED" does not match "reason=STOPPED_BY_USER"). */
    private fun String.hasTokens(vararg tokens: String): Boolean {
        val fields = split(' ')
        return tokens.all { it in fields }
    }

    @Test
    fun `engine switch mid-speech delivers the outgoing Sherpa SpeakingStopped, emitted after the switch`() =
        runTest(dispatcher) {
            val testScope = this
            every { sherpa.stop() } answers { sherpaModel.stopLater(testScope) }
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
            coEvery { sherpa.speak(any()) } returns VoiceOutputResult.Spoken
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(any()) } returns VoiceOutputResult.Spoken
            val controller = buildController()
            val coordinator = SpeechStopCoordinator(controller)
            coordinator.observe(CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))
            val received = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
            runCurrent()

            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            controller.speak(VoiceSpeakRequest("First reply."))
            sherpaModel.start("First reply.")
            runCurrent()
            assertTrue(coordinator.isSpeaking.value)

            selectedEngine.value = VoiceOutputEngine.AndroidTts
            controller.speak(VoiceSpeakRequest("Second reply."))
            advanceUntilIdle()

            assertEquals(
                listOf(VoiceOutputEvent.SpeakingStarted("First reply."), VoiceOutputEvent.SpeakingStopped),
                received,
            )
            assertFalse(coordinator.isSpeaking.value)
        }

    @Test
    fun `engine switch mid-speech delivers the outgoing Kokoro SpeakingStopped, emitted after the switch`() =
        runTest(dispatcher) {
            val testScope = this
            every { kokoro.stop() } answers { kokoroModel.stopLater(testScope) }
            coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
            coEvery { kokoro.speakWithRemainder(any(), any()) } returns VoiceOutputResult.Spoken
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(any()) } returns VoiceOutputResult.Spoken
            val controller = buildController()
            val received = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
            runCurrent()

            selectedEngine.value = VoiceOutputEngine.KokoroExperimental
            controller.speak(VoiceSpeakRequest("First reply."))
            kokoroModel.start("First reply.")
            runCurrent()

            selectedEngine.value = VoiceOutputEngine.AndroidTts
            controller.speak(VoiceSpeakRequest("Second reply."))
            advanceUntilIdle()

            assertEquals(
                listOf(VoiceOutputEvent.SpeakingStarted("First reply."), VoiceOutputEvent.SpeakingStopped),
                received,
            )
        }

    @Test
    fun `engine switch mid-speech delivers the outgoing Inflect SpeakingStopped, emitted after the switch`() =
        runTest(dispatcher) {
            val testScope = this
            every { inflect.stop() } answers { inflectModel.stopLater(testScope) }
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
            coEvery { inflect.speak(any()) } returns VoiceOutputResult.Spoken
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(any()) } returns VoiceOutputResult.Spoken
            val controller = buildController()
            val received = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
            runCurrent()

            selectedEngine.value = VoiceOutputEngine.InflectMicroExperimental
            controller.speak(VoiceSpeakRequest("First reply."))
            inflectModel.start("First reply.")
            runCurrent()

            selectedEngine.value = VoiceOutputEngine.AndroidTts
            controller.speak(VoiceSpeakRequest("Second reply."))
            advanceUntilIdle()

            assertEquals(
                listOf(VoiceOutputEvent.SpeakingStarted("First reply."), VoiceOutputEvent.SpeakingStopped),
                received,
            )
        }

    @Test
    fun `a late outgoing SpeakingStopped after the new engine started is dropped`() = runTest(dispatcher) {
        val testScope = this
        every { sherpa.stop() } answers { sherpaModel.stopLater(testScope) }
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        coEvery { sherpa.speak(any()) } returns VoiceOutputResult.Spoken
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { androidTts.speak(any()) } returns VoiceOutputResult.Spoken
        val controller = buildController()
        val received = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
        runCurrent()

        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        controller.speak(VoiceSpeakRequest("First reply."))
        sherpaModel.start("First reply.")
        runCurrent()

        selectedEngine.value = VoiceOutputEngine.AndroidTts
        controller.speak(VoiceSpeakRequest("Second reply."))
        androidEvents.emit(VoiceOutputEvent.SpeakingStarted("Second reply."))
        // Sherpa's unwind lands after Android TTS has started the new reply: it must not end that reply.
        advanceUntilIdle()
        assertEquals(
            listOf(VoiceOutputEvent.SpeakingStarted("First reply."), VoiceOutputEvent.SpeakingStarted("Second reply.")),
            received,
        )

        androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        assertEquals(
            listOf(
                VoiceOutputEvent.SpeakingStarted("First reply."),
                VoiceOutputEvent.SpeakingStarted("Second reply."),
                VoiceOutputEvent.SpeakingStopped,
            ),
            received,
        )
    }

    @Test
    fun `an idle engine's stop between replies adds no SpeakingStopped`() = runTest(dispatcher) {
        val testScope = this
        every { sherpa.stop() } answers { sherpaModel.stopLater(testScope) }
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        coEvery { sherpa.speak(any()) } returns VoiceOutputResult.Spoken
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { androidTts.speak(any()) } returns VoiceOutputResult.Spoken
        val controller = buildController()
        val received = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
        runCurrent()

        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        controller.speak(VoiceSpeakRequest("First reply."))
        sherpaModel.start("First reply.")
        sherpaModel.finish()
        runCurrent()

        // Sherpa is idle when the switch stops it: its stop() emits nothing.
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        controller.speak(VoiceSpeakRequest("Second reply."))
        advanceUntilIdle()
        androidEvents.emit(VoiceOutputEvent.SpeakingStarted("Second reply."))
        androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()

        assertEquals(
            listOf(
                VoiceOutputEvent.SpeakingStarted("First reply."),
                VoiceOutputEvent.SpeakingStopped,
                VoiceOutputEvent.SpeakingStarted("Second reply."),
                VoiceOutputEvent.SpeakingStopped,
            ),
            received,
        )
    }

    @Test
    fun `a Sherpa failure after start keeps the reply's SpeakingStopped until the Android remainder stops`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
            // The real Sherpa controller emits SpeakingStopped inside its failed speak, before it returns Unavailable.
            coEvery { sherpa.speak(any()) } coAnswers {
                sherpaEvents.emit(VoiceOutputEvent.SpeakingStarted("First part."))
                sherpaEvents.emit(VoiceOutputEvent.SpeakingStopped)
                VoiceOutputResult.Unavailable("generation failed")
            }
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(any()) } coAnswers {
                androidEvents.emit(VoiceOutputEvent.SpeakingStarted("Rest of reply."))
                androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
                VoiceOutputResult.Spoken
            }
            val controller = buildController()
            val received = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
            runCurrent()

            controller.speak(VoiceSpeakRequest("First part. Rest of reply."))
            runCurrent()

            assertEquals(
                listOf(
                    VoiceOutputEvent.SpeakingStarted("First part."),
                    VoiceOutputEvent.SpeakingStarted("Rest of reply."),
                    VoiceOutputEvent.SpeakingStopped,
                ),
                received,
            )
        }

    @Test
    fun `a Kokoro hand-off to Android TTS keeps the reply's SpeakingStopped until the remainder stops`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.KokoroExperimental
            coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Unavailable("not installed")
            // The real Kokoro controller emits SpeakingStopped when its playback ends, before it hands the remainder on.
            coEvery { kokoro.speakWithRemainder(any(), any()) } coAnswers {
                kokoroEvents.emit(VoiceOutputEvent.SpeakingStarted("First part."))
                kokoroEvents.emit(VoiceOutputEvent.SpeakingStopped)
                arg<suspend (String) -> VoiceOutputResult>(1).invoke("Rest of reply.")
            }
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(any()) } coAnswers {
                androidEvents.emit(VoiceOutputEvent.SpeakingStarted("Rest of reply."))
                androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
                VoiceOutputResult.Spoken
            }
            val controller = buildController()
            val received = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
            runCurrent()

            controller.speak(VoiceSpeakRequest("First part. Rest of reply."))
            runCurrent()

            assertEquals(
                listOf(
                    VoiceOutputEvent.SpeakingStarted("First part."),
                    VoiceOutputEvent.SpeakingStarted("Rest of reply."),
                    VoiceOutputEvent.SpeakingStopped,
                ),
                received,
            )
        }

    @Test
    fun `a hand-off target that stays unavailable still delivers the reply's SpeakingStopped once`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
            coEvery { sherpa.speak(any()) } coAnswers {
                sherpaEvents.emit(VoiceOutputEvent.SpeakingStarted("First part."))
                sherpaEvents.emit(VoiceOutputEvent.SpeakingStopped)
                VoiceOutputResult.Unavailable("generation failed")
            }
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Unavailable("no engine")
            val controller = buildController()
            val received = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
            runCurrent()

            controller.speak(VoiceSpeakRequest("First part. Rest of reply."))
            runCurrent()

            assertEquals(
                listOf(VoiceOutputEvent.SpeakingStarted("First part."), VoiceOutputEvent.SpeakingStopped),
                received,
            )
        }

    @Test
    fun `an outgoing Android stop for a reply that never started is dropped`() = runTest(dispatcher) {
        coEvery { androidTts.speak(any()) } returns VoiceOutputResult.Spoken
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        coEvery { sherpa.speak(any()) } returns VoiceOutputResult.Spoken
        val controller = buildController()
        val received = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
        runCurrent()

        // Android TTS reports SpeakingStopped for chunks that were queued but never started.
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        controller.speak(VoiceSpeakRequest("Queued only."))
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        controller.speak(VoiceSpeakRequest("Next reply."))
        androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()

        assertEquals(emptyList<VoiceOutputEvent>(), received)
    }

    @Test
    fun `openStreamingSession falls back to Android TTS when Sherpa is unavailable`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            val request = VoiceSpeakRequest("Fallback stream")
            val session = mockk<VoiceOutputStreamingSession>()
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Unavailable("no AAR")
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.openStreamingSession(request) } returns session

            val controller = buildController()
            val result = controller.openStreamingSession(request)

            coEvery { session.append("Fallback stream", isFinal = true) } returns VoiceOutputResult.Spoken
            assertEquals(VoiceOutputResult.Spoken, result.append("Fallback stream", isFinal = true))
            coVerify(exactly = 1) { session.append("Fallback stream", isFinal = true) }
            coVerify(exactly = 1) { sherpa.readyForNewReply() }
            coVerify(exactly = 1) { androidTts.warmUp() }
            coVerify(exactly = 1) { androidTts.openStreamingSession(request) }
        }

    @Test
    fun `speak routes to Inflect when Inflect engine is selected and available`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.InflectMicroExperimental
        val request = VoiceSpeakRequest("Inflect debug")
        coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
        coEvery { inflect.speak(request) } returns VoiceOutputResult.Spoken

        val controller = buildController()
        val result = controller.speak(request)

        assertEquals(VoiceOutputResult.Spoken, result)
        coVerify(exactly = 1) { inflect.prepareForReply() }
        coVerify(exactly = 1) { inflect.speak(request) }
        coVerify(exactly = 0) { androidTts.speak(any()) }
    }
    @Test
    fun `streaming Inflect success does not use Android TTS`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.InflectMicroExperimental
        val request = VoiceSpeakRequest("Inflect stream")
        val inflectSession = mockk<VoiceOutputStreamingSession>()
        coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
        coEvery { inflect.openStreamingSession(request) } returns inflectSession
        coEvery { inflectSession.append("Inflect stream", true) } returns VoiceOutputResult.Spoken

        val session = buildController().openStreamingSession(request)
        val result = session.append("Inflect stream", isFinal = true)

        assertEquals(VoiceOutputResult.Spoken, result)
        coVerify(exactly = 1) { inflectSession.append("Inflect stream", true) }
        coVerify(exactly = 0) { androidTts.warmUp() }
        coVerify(exactly = 0) { androidTts.speak(any()) }
    }

    @Test
    fun `cancelling an Inflect streaming session never starts Android TTS`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.InflectMicroExperimental
        val request = VoiceSpeakRequest("Inflect cancel")
        val inflectSession = mockk<VoiceOutputStreamingSession>()
        coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
        coEvery { inflect.openStreamingSession(request) } returns inflectSession
        coEvery { inflectSession.append(any(), any()) } returns VoiceOutputResult.Spoken
        coEvery { inflectSession.cancel() } just runs

        val session = buildController().openStreamingSession(request)
        session.append("partial reply ", isFinal = false)
        session.cancel()

        coVerify(exactly = 1) { inflectSession.cancel() }
        coVerify(exactly = 0) { androidTts.warmUp() }
        coVerify(exactly = 0) { androidTts.speak(any()) }
    }

    @Test
    fun `streaming Inflect fallback separates buffered sentences with a single space`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.InflectMicroExperimental
        val request = VoiceSpeakRequest(text = "")
        val inflectSession = mockk<VoiceOutputStreamingSession>()
        val fullText = "It's 22 degrees. Today's high is 28."
        coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
        coEvery { inflect.openStreamingSession(request) } returns inflectSession
        coEvery { inflectSession.append("It's 22 degrees.", false) } returns VoiceOutputResult.Spoken
        coEvery { inflectSession.append("Today's high is 28.", true) } returns
            VoiceOutputResult.Unavailable("phonemizer failed")
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { androidTts.speak(request.copy(text = fullText)) } returns VoiceOutputResult.Spoken

        val session = buildController().openStreamingSession(request)
        session.append("It's 22 degrees.", isFinal = false)
        session.append("Today's high is 28.", isFinal = true)

        coVerify(exactly = 1) { androidTts.speak(request.copy(text = fullText)) }
    }

    @Test
    fun `streaming Inflect final failure speaks the full buffered response with Android TTS`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.InflectMicroExperimental
            val request = VoiceSpeakRequest(text = "")
            val inflectSession = mockk<VoiceOutputStreamingSession>()
            val fullText = "The sky appears blue due to Rayleigh scattering."
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
            coEvery { inflect.openStreamingSession(request) } returns inflectSession
            coEvery { inflectSession.append("The sky appears blue due to ", false) } returns
                VoiceOutputResult.Spoken
            coEvery { inflectSession.append("Rayleigh scattering.", true) } returns
                VoiceOutputResult.Unavailable("phonemizer failed")
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(request.copy(text = fullText)) } returns VoiceOutputResult.Spoken

            val session = buildController().openStreamingSession(request)
            session.append("The sky appears blue due to ", isFinal = false)
            val result = session.append("Rayleigh scattering.", isFinal = true)

            assertEquals(VoiceOutputResult.Spoken, result)
            coVerify(exactly = 1) { androidTts.warmUp() }
            coVerify(exactly = 1) { androidTts.speak(request.copy(text = fullText)) }
            coVerify(exactly = 1) { inflectSession.append("The sky appears blue due to ", false) }
            coVerify(exactly = 1) { inflectSession.append("Rayleigh scattering.", true) }
            assertEquals(VoiceOutputResult.Spoken, session.append("ignored", isFinal = true))
            coVerify(exactly = 1) { androidTts.warmUp() }
        }

    @Test
    fun `streaming Kokoro final failure speaks the full buffered reply with Inflect Micro, not Android TTS`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.KokoroExperimental
            val request = VoiceSpeakRequest(text = "")
            val kokoroSession = mockk<VoiceOutputStreamingSession>()
            val fullText = "The sky appears blue due to Rayleigh scattering."
            coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
            coEvery { kokoro.openStreamingSessionWithRemainder(request, any()) } returns kokoroSession
            coEvery { kokoroSession.append("The sky appears blue due to ", false) } returns VoiceOutputResult.Spoken
            coEvery { kokoroSession.append("Rayleigh scattering.", true) } returns
                VoiceOutputResult.Unavailable("Kokoro synthesis failed")
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
            coEvery { inflect.speak(request.copy(text = fullText)) } returns VoiceOutputResult.Spoken

            val session = buildController().openStreamingSession(request)
            session.append("The sky appears blue due to ", isFinal = false)
            val result = session.append("Rayleigh scattering.", isFinal = true)

            assertEquals(VoiceOutputResult.Spoken, result)
            coVerify(exactly = 1) { inflect.speak(request.copy(text = fullText)) }
            coVerify(exactly = 0) { androidTts.warmUp() }
            coVerify(exactly = 0) { androidTts.speak(any()) }
            assertEquals(VoiceOutputResult.Spoken, session.append("ignored", isFinal = true))
            coVerify(exactly = 1) { inflect.speak(any()) }
        }

    @Test
    fun `a one-shot Kokoro speak that falls back to Inflect Micro records the fallback`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.KokoroExperimental
        val request = VoiceSpeakRequest("Kia ora")
        val lines = ttsLinesAfterMark()
        coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Unavailable("Kokoro stopped responding")
        coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
        coEvery { inflect.speak(request) } returns VoiceOutputResult.Spoken

        buildController().speak(request)

        assertEquals(1, lines().count(::isKokoroToInflectFallback), lines().toString())
    }

    @Test
    fun `opening a Kokoro stream while Kokoro is unavailable records the fallback to Inflect Micro`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.KokoroExperimental
            val request = VoiceSpeakRequest("Kia ora")
            val lines = ttsLinesAfterMark()
            coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Unavailable("Kokoro stopped responding")
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
            coEvery { inflect.openStreamingSession(any()) } returns mockk<VoiceOutputStreamingSession>(relaxed = true)

            buildController().openStreamingSession(request)

            assertEquals(1, lines().count(::isKokoroToInflectFallback), lines().toString())
        }

    @Test
    fun `a streamed Kokoro final failure that falls back to Inflect Micro records the fallback`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.KokoroExperimental
        val request = VoiceSpeakRequest(text = "")
        val lines = ttsLinesAfterMark()
        val kokoroSession = mockk<VoiceOutputStreamingSession>()
        coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
        coEvery { kokoro.openStreamingSessionWithRemainder(request, any()) } returns kokoroSession
        coEvery { kokoroSession.append("Kia ora.", true) } returns VoiceOutputResult.Unavailable("Kokoro synthesis failed")
        coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
        coEvery { inflect.speak(request.copy(text = "Kia ora.")) } returns VoiceOutputResult.Spoken

        val session = buildController().openStreamingSession(request)
        session.append("Kia ora.", isFinal = true)

        assertEquals(1, lines().count(::isKokoroToInflectFallback), lines().toString())
    }

    @Test
    fun `a streamed Kokoro mid-reply hand-off records the hop once and never speaks on Android`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.KokoroExperimental
        val request = VoiceSpeakRequest(text = "")
        val lines = ttsLinesAfterMark()
        val kokoroSession = mockk<VoiceOutputStreamingSession>()
        var remainder: suspend (String) -> VoiceOutputResult = { VoiceOutputResult.Spoken }
        coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
        coEvery { kokoro.openStreamingSessionWithRemainder(request, any()) } coAnswers {
            remainder = arg(1)
            kokoroSession
        }
        coEvery { kokoroSession.append("Kia ora.", true) } coAnswers {
            remainder("Rest of reply.")
            VoiceOutputResult.Spoken
        }
        coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
        coEvery { inflect.speak(request.copy(text = "Rest of reply.")) } returns VoiceOutputResult.Spoken

        val session = buildController().openStreamingSession(request)
        session.append("Kia ora.", isFinal = true)

        assertEquals(1, lines().count(::isKokoroToInflectFallback), lines().toString())
        coVerify(exactly = 0) { androidTts.speak(any()) }
    }

    @Test
    fun `a Kokoro chunk that fails after audio hands the rest to Inflect Micro and records that hop once`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.KokoroExperimental
            val request = VoiceSpeakRequest("First part. Rest of reply.")
            val lines = ttsLinesAfterMark()
            coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
            coEvery { kokoro.speakWithRemainder(any(), any()) } coAnswers {
                arg<suspend (String) -> VoiceOutputResult>(1).invoke("Rest of reply.")
            }
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
            coEvery { inflect.speak(request.copy(text = "Rest of reply.")) } returns VoiceOutputResult.Spoken

            buildController().speak(request)

            assertEquals(1, lines().count(::isKokoroToInflectFallback), lines().toString())
            coVerify(exactly = 0) { androidTts.speak(any()) }
        }

    @Test
    fun `an Inflect Micro fallback to Android TTS records the hop from Inflect Micro, not Kokoro`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.InflectMicroExperimental
            val request = VoiceSpeakRequest("Kia ora")
            val lines = ttsLinesAfterMark()
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Unavailable("Inflect model missing")
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Unavailable("Inflect model missing")
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(request) } returns VoiceOutputResult.Spoken

            buildController().speak(request)

            assertEquals(
                1,
                lines().count {
                    " tts fallback " in it && "from=INFLECT_MICRO_EXPERIMENTAL" in it && "to=ANDROID_TTS" in it
                },
                lines().toString(),
            )
            assertEquals(0, lines().count { "from=KOKORO_EXPERIMENTAL" in it }, lines().toString())
        }

    @Test
    fun `a Kokoro warm-up that falls back to Inflect Micro records no reply fallback`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.KokoroExperimental
        val lines = ttsLinesAfterMark()
        coEvery { kokoro.warmUp() } returns VoiceOutputResult.Unavailable("Kokoro stopped responding")
        coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken

        buildController().warmUp()

        assertEquals(0, lines().count(::isKokoroToInflectFallback), lines().toString())
    }

    private fun isKokoroToInflectFallback(line: String): Boolean =
        " tts fallback " in line && "from=KOKORO_EXPERIMENTAL" in line && "to=INFLECT_MICRO_EXPERIMENTAL" in line

    @Test
    fun `streaming Kokoro final failure uses Android TTS only when Inflect Micro is unavailable too`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.KokoroExperimental
            val request = VoiceSpeakRequest(text = "")
            val kokoroSession = mockk<VoiceOutputStreamingSession>()
            coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
            coEvery { kokoro.openStreamingSessionWithRemainder(request, any()) } returns kokoroSession
            coEvery { kokoroSession.append("Kia ora.", true) } returns
                VoiceOutputResult.Unavailable("Kokoro synthesis failed")
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Unavailable("Inflect model missing")
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Unavailable("Inflect model missing")
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(request.copy(text = "Kia ora.")) } returns VoiceOutputResult.Spoken

            val result = buildController().openStreamingSession(request).append("Kia ora.", isFinal = true)

            assertEquals(VoiceOutputResult.Spoken, result)
            coVerify(exactly = 0) { inflect.speak(any()) }
            coVerify(exactly = 1) { androidTts.speak(request.copy(text = "Kia ora.")) }
        }

    @Test
    fun `streaming Inflect preparation failure speaks the full buffered reply with Android TTS on the final append`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.InflectMicroExperimental
            val request = VoiceSpeakRequest(text = "")
            val inflectSession = mockk<VoiceOutputStreamingSession>()
            val bufferedText = "The sky appears blue due to"
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
            coEvery { inflect.openStreamingSession(request) } returns inflectSession
            coEvery { inflectSession.append("The sky appears blue due to ", false) } returns
                VoiceOutputResult.Spoken
            coEvery { inflectSession.append("", true) } returns VoiceOutputResult.Unavailable("models missing")
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(request.copy(text = bufferedText)) } returns VoiceOutputResult.Spoken

            val session = buildController().openStreamingSession(request)
            val nonFinal = session.append("The sky appears blue due to ", isFinal = false)

            assertEquals(VoiceOutputResult.Spoken, nonFinal)
            coVerify(exactly = 0) { androidTts.speak(any()) }

            session.append("", isFinal = true)

            coVerify(exactly = 1) { androidTts.speak(request.copy(text = bufferedText)) }
        }

    @Test
    fun `streaming Inflect warmUp failure still uses Android TTS session`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.InflectMicroExperimental
        val request = VoiceSpeakRequest("Fallback stream")
        val androidSession = mockk<VoiceOutputStreamingSession>()
        coEvery { inflect.warmUp() } returns VoiceOutputResult.Unavailable("models missing")
        coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Unavailable("models missing")
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { androidTts.openStreamingSession(request) } returns androidSession

        val result = buildController().openStreamingSession(request)

        coEvery { androidSession.append("Fallback stream", isFinal = true) } returns VoiceOutputResult.Spoken
        assertEquals(VoiceOutputResult.Spoken, result.append("Fallback stream", isFinal = true))
        coVerify(exactly = 1) { androidSession.append("Fallback stream", isFinal = true) }
        coVerify(exactly = 1) { androidTts.warmUp() }
        coVerify(exactly = 1) { androidTts.openStreamingSession(request) }
        coVerify(exactly = 0) { inflect.openStreamingSession(any()) }
    }

    @Test
    fun `streaming Inflect failure returns Android Unavailable when fallback warmUp fails`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.InflectMicroExperimental
            val request = VoiceSpeakRequest(text = "")
            val inflectSession = mockk<VoiceOutputStreamingSession>()
            val androidUnavailable = VoiceOutputResult.Unavailable("Android TTS unavailable")
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
            coEvery { inflect.openStreamingSession(request) } returns inflectSession
            coEvery { inflectSession.append("Response text", true) } returns
                VoiceOutputResult.Unavailable("phonemizer failed")
            coEvery { androidTts.warmUp() } returns androidUnavailable

            val session = buildController().openStreamingSession(request)
            val result = session.append("Response text", isFinal = true)

            assertEquals(androidUnavailable, result)
            coVerify(exactly = 1) { androidTts.warmUp() }
            coVerify(exactly = 0) { androidTts.speak(any()) }
        }

    @Test
    fun `streaming Inflect failure does not change selected engine for the next turn`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.InflectMicroExperimental
            val request = VoiceSpeakRequest(text = "")
            val firstInflectSession = mockk<VoiceOutputStreamingSession>()
            val secondInflectSession = mockk<VoiceOutputStreamingSession>()
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
            coEvery { inflect.openStreamingSession(request) } returnsMany
                listOf(firstInflectSession, secondInflectSession)
            coEvery { firstInflectSession.append("First response", true) } returns
                VoiceOutputResult.Unavailable("phonemizer failed")
            coEvery { secondInflectSession.append("Second response", true) } returns
                VoiceOutputResult.Spoken
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(request.copy(text = "First response")) } returns
                VoiceOutputResult.Spoken

            val controller = buildController()
            val firstSession = controller.openStreamingSession(request)
            assertEquals(
                VoiceOutputResult.Spoken,
                firstSession.append("First response", isFinal = true),
            )
            val secondSession = controller.openStreamingSession(request)
            val secondResult = secondSession.append("Second response", isFinal = true)

            assertEquals(VoiceOutputResult.Spoken, secondResult)
            assertEquals(VoiceOutputEngine.InflectMicroExperimental, selectedEngine.value)
            coVerify(exactly = 2) { inflect.prepareForReply() }
            coVerify(exactly = 2) { inflect.openStreamingSession(request) }
            coVerify(exactly = 1) { androidTts.speak(any()) }
        }

    @Test
    fun `stop stops all controllers defensively`() = runTest(dispatcher) {
        every { sherpa.stop() } just runs
        every { inflect.stop() } just runs
        every { androidTts.stop() } just runs

        val controller = buildController()
        controller.stop()

        verify(exactly = 1) { sherpa.stop() }
        verify(exactly = 1) { inflect.stop() }
        verify(exactly = 1) { androidTts.stop() }
    }

    @Test
    fun `events come from Sherpa when Sherpa is selected`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        coEvery { sherpa.warmUp() } returns VoiceOutputResult.Spoken

        val controller = buildController()
        controller.warmUp()
        advanceUntilIdle()

        val received = mutableListOf<VoiceOutputEvent>()
        val collectJob = launch { controller.events.collect { received += it } }
        advanceUntilIdle()

        sherpaEvents.emit(VoiceOutputEvent.SpeakingStarted("Sherpa speaking"))
        androidEvents.emit(VoiceOutputEvent.SpeakingStarted("Android speaking"))
        advanceUntilIdle()

        assertEquals(
            listOf(VoiceOutputEvent.SpeakingStarted("Sherpa speaking")),
            received,
        )
        collectJob.cancel()
    }

    @Test
    fun `the Kokoro memory notice reaches the events while Kokoro is the active engine`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.KokoroExperimental
        coEvery { kokoro.warmUp() } returns VoiceOutputResult.Spoken

        val controller = buildController()
        controller.warmUp()
        advanceUntilIdle()

        val received = mutableListOf<VoiceOutputEvent>()
        val collectJob = launch { controller.events.collect { received += it } }
        advanceUntilIdle()

        kokoroEvents.emit(VoiceOutputEvent.KokoroMemoryFallback)
        advanceUntilIdle()

        assertEquals(listOf<VoiceOutputEvent>(VoiceOutputEvent.KokoroMemoryFallback), received)
        collectJob.cancel()
    }

    @Test
    fun `a refused Kokoro reply forwards the notice once and falls back to Inflect Micro`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.KokoroExperimental
        // The refusal emits the notice from inside the gated load, as the real controller does (#2522).
        coEvery { kokoro.warmUpForReply() } answers {
            kokoroEvents.tryEmit(VoiceOutputEvent.KokoroMemoryFallback)
            VoiceOutputResult.Unavailable("This phone doesn't have enough free memory for Kokoro right now.")
        }
        coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
        coEvery { inflect.speak(any()) } returns VoiceOutputResult.Spoken

        val controller = buildController()
        val received = mutableListOf<VoiceOutputEvent>()
        val collectJob = launch { controller.events.collect { received += it } }
        advanceUntilIdle()

        val result = controller.speak(VoiceSpeakRequest(text = "Hello there."))
        advanceUntilIdle()

        assertEquals(VoiceOutputResult.Spoken, result)
        assertEquals(1, received.count { it == VoiceOutputEvent.KokoroMemoryFallback }, "got $received")
        coVerify(exactly = 0) { kokoro.speakWithRemainder(any(), any()) }
        coVerify(exactly = 1) { inflect.speak(any()) }
        collectJob.cancel()
    }

    @Test
    fun `the Kokoro memory notice is dropped when the phone voice is the chosen engine`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken

        val controller = buildController()
        controller.warmUp()
        advanceUntilIdle()

        val received = mutableListOf<VoiceOutputEvent>()
        val collectJob = launch { controller.events.collect { received += it } }
        advanceUntilIdle()

        kokoroEvents.emit(VoiceOutputEvent.KokoroMemoryFallback)
        advanceUntilIdle()

        assertEquals(emptyList<VoiceOutputEvent>(), received)
        collectJob.cancel()
    }

    @Test
    fun `events come from Android TTS when it is the fallback`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        coEvery { sherpa.warmUp() } returns VoiceOutputResult.Unavailable("no AAR")
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken

        val controller = buildController()
        controller.warmUp()
        advanceUntilIdle()

        val received = mutableListOf<VoiceOutputEvent>()
        val collectJob = launch { controller.events.collect { received += it } }
        advanceUntilIdle()

        sherpaEvents.emit(VoiceOutputEvent.SpeakingStarted("Sherpa (should be ignored)"))
        androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals(listOf(VoiceOutputEvent.SpeakingStopped), received)
        collectJob.cancel()
    }

    @Test
    fun `speakRetryPrompt returns on Android TTS start and stop, before the start timeout`() = runTest(dispatcher) {
        val prompt = "Did you mean Porirua?"
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        coEvery { sherpa.warmUp() } returns VoiceOutputResult.Spoken
        val controller = buildController()
        controller.warmUp()
        advanceUntilIdle()

        // Active is Sherpa before the prompt, so a cold events flow would miss the Android start.
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        coEvery { androidTts.speak(any()) } coAnswers {
            androidEvents.emit(VoiceOutputEvent.SpeakingStarted(prompt))
            androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
            VoiceOutputResult.Spoken
        }

        clearMocks(androidTts, answers = false)
        val ok = controller.speakRetryPrompt(prompt)

        assertTrue(ok)
        assertTrue(currentTime < RETRY_PROMPT_PLAYBACK_SAFETY_MS)
        verify(exactly = 0) { androidTts.stop() }
    }

    @Test
    fun `speakRetryPrompt returns after a Sherpa failure switches to Android TTS and it stops`() =
        runTest(dispatcher) {
            val prompt = "Which Porirua?"
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
            coEvery { sherpa.speak(any()) } returns VoiceOutputResult.Unavailable("generation failed")
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(any()) } coAnswers {
                androidEvents.emit(VoiceOutputEvent.SpeakingStarted(prompt))
                androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
                VoiceOutputResult.Spoken
            }

            val ok = buildController().speakRetryPrompt(prompt)

            assertTrue(ok)
            assertTrue(currentTime < RETRY_PROMPT_PLAYBACK_SAFETY_MS)
        }

    @Test
    fun `cancelling speakRetryPrompt while it waits for stop never calls stop`() = runTest(dispatcher) {
        val prompt = "Which one?"
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        coEvery { androidTts.speak(any()) } coAnswers {
            androidEvents.emit(VoiceOutputEvent.SpeakingStarted(prompt))
            VoiceOutputResult.Spoken
        }
        val controller = buildController()

        val job = launch { controller.speakRetryPrompt(prompt) }
        runCurrent()
        job.cancel()
        advanceUntilIdle()

        verify(exactly = 0) { androidTts.stop() }
    }

    @Test
    fun `a streamed reply's stop that unwinds during the next reply's first append is forwarded before that reply starts`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.KokoroExperimental
            val request = VoiceSpeakRequest(text = "")
            val oldReply = mockk<VoiceOutputStreamingSession>()
            val newReply = mockk<VoiceOutputStreamingSession>()
            coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
            coEvery { kokoro.openStreamingSessionWithRemainder(request, any()) } returnsMany listOf(oldReply, newReply)
            coEvery { oldReply.append("Old reply.", false) } coAnswers {
                kokoroEvents.emit(VoiceOutputEvent.SpeakingStarted("Old reply."))
                VoiceOutputResult.Spoken
            }
            coEvery { newReply.append("New reply.", false) } coAnswers {
                delay(100)
                kokoroEvents.emit(VoiceOutputEvent.SpeakingStopped) // the old reply unwinds
                delay(200)
                kokoroEvents.emit(VoiceOutputEvent.SpeakingStarted("New reply."))
                VoiceOutputResult.Spoken
            }
            coEvery { newReply.append("Done.", true) } coAnswers {
                delay(3400)
                kokoroEvents.emit(VoiceOutputEvent.SpeakingStopped)
                VoiceOutputResult.Spoken
            }
            val controller = buildController()
            val received = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
            runCurrent()

            controller.openStreamingSession(request).append("Old reply.", isFinal = false)
            val session = controller.openStreamingSession(request)
            session.append("New reply.", isFinal = false)
            session.append("Done.", isFinal = true)

            assertEquals(
                listOf(
                    VoiceOutputEvent.SpeakingStarted("Old reply."),
                    VoiceOutputEvent.SpeakingStopped,
                    VoiceOutputEvent.SpeakingStarted("New reply."),
                    VoiceOutputEvent.SpeakingStopped,
                ),
                received,
            )
        }

    @Test
    fun `a one-shot Kokoro speak that replaces a playing stream pairs each start with its own stop`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.KokoroExperimental
        val request = VoiceSpeakRequest(text = "")
        val oldReply = mockk<VoiceOutputStreamingSession>()
        coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
        coEvery { kokoro.openStreamingSessionWithRemainder(request, any()) } returns oldReply
        coEvery { oldReply.append("Old reply.", false) } coAnswers {
            kokoroEvents.emit(VoiceOutputEvent.SpeakingStarted("Old reply."))
            VoiceOutputResult.Spoken
        }
        coEvery { kokoro.speakWithRemainder(any(), any()) } coAnswers {
            kokoroEvents.emit(VoiceOutputEvent.SpeakingStopped) // openReply() stops the playing stream inside the attempt
            delay(300)
            kokoroEvents.emit(VoiceOutputEvent.SpeakingStarted("New reply."))
            delay(1000)
            kokoroEvents.emit(VoiceOutputEvent.SpeakingStopped)
            VoiceOutputResult.Spoken
        }
        val controller = buildController()
        val received = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
        runCurrent()

        controller.openStreamingSession(request).append("Old reply.", isFinal = false)
        controller.speak(VoiceSpeakRequest("New reply."))

        assertEquals(
            listOf(
                VoiceOutputEvent.SpeakingStarted("Old reply."),
                VoiceOutputEvent.SpeakingStopped,
                VoiceOutputEvent.SpeakingStarted("New reply."),
                VoiceOutputEvent.SpeakingStopped,
            ),
            received,
        )
    }

    @Test
    fun `a Sherpa failure hands the rest to Android TTS, whose events arrive after speak returns`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        coEvery { sherpa.speak(any()) } coAnswers {
            sherpaEvents.emit(VoiceOutputEvent.SpeakingStarted("First part."))
            sherpaEvents.emit(VoiceOutputEvent.SpeakingStopped)
            VoiceOutputResult.Unavailable("generation failed")
        }
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { androidTts.speak(any()) } returns VoiceOutputResult.Spoken
        val controller = buildController()
        val received = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
        runCurrent()

        controller.speak(VoiceSpeakRequest("First part. Rest of reply."))
        backgroundScope.launch {
            delay(50)
            androidEvents.emit(VoiceOutputEvent.SpeakingStarted("Rest of reply."))
            delay(1000)
            androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
        }
        advanceTimeBy(1100)
        runCurrent()

        assertEquals(
            listOf(
                VoiceOutputEvent.SpeakingStarted("First part."),
                VoiceOutputEvent.SpeakingStarted("Rest of reply."),
                VoiceOutputEvent.SpeakingStopped,
            ),
            received,
        )
    }

    @Test
    fun `a Kokoro hand-off to Inflect Micro, whose events arrive later, ends with one stop after the rest`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.KokoroExperimental
            coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
            coEvery { kokoro.speakWithRemainder(any(), any()) } coAnswers {
                kokoroEvents.emit(VoiceOutputEvent.SpeakingStarted("First part."))
                kokoroEvents.emit(VoiceOutputEvent.SpeakingStopped) // playback of the first part ends
                arg<suspend (String) -> VoiceOutputResult>(1).invoke("Rest of reply.")
            }
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Spoken
            coEvery { inflect.speak(any()) } coAnswers {
                delay(500)
                inflectEvents.emit(VoiceOutputEvent.SpeakingStarted("Rest of reply."))
                delay(700)
                inflectEvents.emit(VoiceOutputEvent.SpeakingStopped)
                VoiceOutputResult.Spoken
            }
            val controller = buildController()
            val received = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
            runCurrent()

            controller.speak(VoiceSpeakRequest("First part. Rest of reply."))

            assertEquals(
                listOf(
                    VoiceOutputEvent.SpeakingStarted("First part."),
                    VoiceOutputEvent.SpeakingStarted("Rest of reply."),
                    VoiceOutputEvent.SpeakingStopped,
                ),
                received,
            )
        }

    @Test
    fun `a streamed Kokoro reply handed to Android TTS in its final append ends with one stop after the rest`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.KokoroExperimental
            val request = VoiceSpeakRequest(text = "")
            val kokoroSession = mockk<VoiceOutputStreamingSession>()
            val remainder = slot<suspend (String) -> VoiceOutputResult>()
            coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
            coEvery { kokoro.openStreamingSessionWithRemainder(request, capture(remainder)) } returns kokoroSession
            coEvery { kokoroSession.append("First part.", false) } coAnswers {
                kokoroEvents.emit(VoiceOutputEvent.SpeakingStarted("First part."))
                VoiceOutputResult.Spoken
            }
            coEvery { kokoroSession.append("Rest of reply.", true) } coAnswers {
                kokoroEvents.emit(VoiceOutputEvent.SpeakingStopped) // playback of the first part ends before the hand-off
                remainder.captured("Rest of reply.")
            }
            coEvery { inflect.warmUp() } returns VoiceOutputResult.Unavailable("not installed")
            coEvery { inflect.prepareForReply() } returns VoiceOutputResult.Unavailable("not installed")
            coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
            coEvery { androidTts.speak(request.copy(text = "Rest of reply.")) } coAnswers {
                delay(550)
                androidEvents.emit(VoiceOutputEvent.SpeakingStarted("Rest of reply."))
                delay(800)
                androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
                VoiceOutputResult.Spoken
            }
            val controller = buildController()
            val received = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
            runCurrent()

            val session = controller.openStreamingSession(request)
            session.append("First part.", isFinal = false)
            session.append("Rest of reply.", isFinal = true)

            assertEquals(
                listOf(
                    VoiceOutputEvent.SpeakingStarted("First part."),
                    VoiceOutputEvent.SpeakingStarted("Rest of reply."),
                    VoiceOutputEvent.SpeakingStopped,
                ),
                received,
            )
        }

    @Test
    fun `a user stop during a one-shot Kokoro speak is forwarded at once, not after the attempt returns`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.KokoroExperimental
            every { kokoro.stop() } answers { kokoroEvents.tryEmit(VoiceOutputEvent.SpeakingStopped) }
            coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
            coEvery { kokoro.speakWithRemainder(any(), any()) } coAnswers {
                kokoroEvents.emit(VoiceOutputEvent.SpeakingStarted("Long reply."))
                delay(800)
                VoiceOutputResult.Spoken
            }
            val controller = buildController()
            val received = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { received += it } }
            runCurrent()

            launch { controller.speak(VoiceSpeakRequest("Long reply.")) }
            advanceTimeBy(100)
            controller.stop()
            runCurrent()

            assertEquals(
                listOf(VoiceOutputEvent.SpeakingStarted("Long reply."), VoiceOutputEvent.SpeakingStopped),
                received,
            )
        }

    @Test
    fun `a one-shot reply is not accepted, so an early volume press falls through to the system`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        val controller = buildController()
        var acceptedWhileSpeaking = true
        coEvery { androidTts.speak(any()) } coAnswers {
            acceptedWhileSpeaking = controller.replyAccepted.first()
            VoiceOutputResult.Spoken
        }

        controller.speak(VoiceSpeakRequest("Kia ora."))

        assertFalse(acceptedWhileSpeaking)
    }

    @Test
    fun `a one-shot Sherpa warm-up is not accepted, so a volume press during it falls through`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        val controller = buildController()
        var acceptedDuringWarmUp = true
        coEvery { sherpa.readyForNewReply() } coAnswers {
            acceptedDuringWarmUp = controller.replyAccepted.value
            VoiceOutputResult.Spoken
        }
        coEvery { sherpa.speak(any()) } returns VoiceOutputResult.Spoken

        controller.speak(VoiceSpeakRequest("Kia ora."))

        assertFalse(acceptedDuringWarmUp)
    }

    @Test
    fun `a streamed reply stays accepted before its audio starts and until the engine reports SpeakingStopped`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        val session = mockk<VoiceOutputStreamingSession>()
        coEvery { session.append(any(), any()) } returns VoiceOutputResult.Spoken
        coEvery { androidTts.openStreamingSession(any()) } returns session
        val controller = buildController()

        val streamed = controller.openStreamingSession(VoiceSpeakRequest("Kia ora."))
        assertTrue(controller.replyAccepted.first())
        streamed.append("Kia ora.", isFinal = true)
        assertTrue(controller.replyAccepted.first())

        androidEvents.emit(VoiceOutputEvent.SpeakingStarted("Kia ora."))
        androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertFalse(controller.replyAccepted.first())
    }

    @Test
    fun `a one-shot that replaces an unstarted streamed reply is not accepted`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        val session = mockk<VoiceOutputStreamingSession>()
        coEvery { session.append(any(), any()) } returns VoiceOutputResult.Spoken
        coEvery { androidTts.openStreamingSession(any()) } returns session
        coEvery { androidTts.warmUp() } returns VoiceOutputResult.Spoken
        val controller = buildController()
        controller.openStreamingSession(VoiceSpeakRequest("Kia ora."))
        assertTrue(controller.replyAccepted.first())
        var acceptedDuringSpeak: Boolean? = null
        coEvery { androidTts.speak(any()) } coAnswers {
            acceptedDuringSpeak = controller.replyAccepted.value
            VoiceOutputResult.Spoken
        }

        controller.speak(VoiceSpeakRequest("Slot prompt."))

        assertEquals(false, acceptedDuringSpeak)
        assertFalse(controller.replyAccepted.first())
    }

    @Test
    fun `openStreamingSession delegates playbackEnded playbackStarted and release to the engine session`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            val request = VoiceSpeakRequest("Kia ora.")
            val session = mockk<VoiceOutputStreamingSession>(relaxed = true)
            every { session.playbackEnded } returns true
            every { session.playbackStarted } returns true
            coEvery { session.release(request) } returns true
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
            coEvery { sherpa.openStreamingSession(request) } returns session

            val streamed = buildController().openStreamingSession(request)

            assertTrue(streamed.playbackEnded)
            assertTrue(streamed.playbackStarted)
            assertTrue(streamed.release(request))
        }

    @Test
    fun `a streamed open stopped by the user reports its session ended and never started`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        val request = VoiceSpeakRequest("Kia ora.")
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        val controller = buildController()
        coEvery { sherpa.openStreamingSession(request) } coAnswers {
            controller.stop(SpeechStopReason.USER)
            mockk<VoiceOutputStreamingSession>(relaxed = true)
        }

        val streamed = controller.openStreamingSession(request)

        assertTrue(streamed.playbackEnded)
        assertFalse(streamed.playbackStarted)
    }

    @Test
    fun `a held Sherpa reply is accepted from its release until its audio stops`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        val held = mockk<VoiceOutputStreamingSession>(relaxed = true)
        coEvery { held.release(any()) } returns true
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        coEvery { sherpa.openPreSynthesisedSession(any()) } returns held
        val controller = buildController()

        val session = controller.openPreSynthesisedSession(VoiceSpeakRequest(text = ""))!!
        assertFalse(controller.replyAccepted.value)
        assertTrue(session.release(VoiceSpeakRequest("Kia ora.")))
        assertTrue(controller.replyAccepted.value)

        sherpaEvents.emit(VoiceOutputEvent.SpeakingStarted("Kia ora."))
        sherpaEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertFalse(controller.replyAccepted.value)
    }

    @Test
    fun `a held Sherpa reply whose release fails is not accepted`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        val held = mockk<VoiceOutputStreamingSession>(relaxed = true)
        coEvery { held.release(any()) } returns false
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        coEvery { sherpa.openPreSynthesisedSession(any()) } returns held
        val controller = buildController()

        val session = controller.openPreSynthesisedSession(VoiceSpeakRequest(text = ""))!!

        assertFalse(session.release(VoiceSpeakRequest("Kia ora.")))
        assertFalse(controller.replyAccepted.value)
    }

    @Test
    fun `cancelling a released held Sherpa reply clears its acceptance`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        val held = mockk<VoiceOutputStreamingSession>(relaxed = true)
        coEvery { held.release(any()) } returns true
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        coEvery { sherpa.openPreSynthesisedSession(any()) } returns held
        val controller = buildController()
        val session = controller.openPreSynthesisedSession(VoiceSpeakRequest(text = ""))!!
        session.release(VoiceSpeakRequest("Kia ora."))
        assertTrue(controller.replyAccepted.value)

        session.cancel()

        assertFalse(controller.replyAccepted.value)
    }

    @Test
    fun `a user stop during a released held Sherpa reply clears its acceptance`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        val held = mockk<VoiceOutputStreamingSession>(relaxed = true)
        coEvery { held.release(any()) } returns true
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        coEvery { sherpa.openPreSynthesisedSession(any()) } returns held
        val controller = buildController()
        val session = controller.openPreSynthesisedSession(VoiceSpeakRequest(text = ""))!!
        session.release(VoiceSpeakRequest("Kia ora."))
        assertTrue(controller.replyAccepted.value)

        controller.stop(SpeechStopReason.USER)
        advanceUntilIdle()

        assertFalse(controller.replyAccepted.value)
    }

    @Test
    fun `a confirmed reply that adds no text keeps the released held reply accepted until its audio starts`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            val held = mockk<VoiceOutputStreamingSession>(relaxed = true)
            coEvery { held.append(any(), any()) } returns VoiceOutputResult.Spoken
            coEvery { held.release(any()) } returns true
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
            coEvery { sherpa.openPreSynthesisedSession(any()) } returns held
            val controller = buildController()
            val session = controller.openPreSynthesisedSession(VoiceSpeakRequest(text = ""))!!

            session.append("The first sentence.", isFinal = false)
            assertTrue(session.release(VoiceSpeakRequest("The first sentence.")))
            session.append("", isFinal = true)

            assertTrue(controller.replyAccepted.value)
        }

    @Test
    fun `a held Sherpa session reports its engine session's playbackStarted and playbackEnded before and after release`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.SherpaExperimental
            val held = mockk<VoiceOutputStreamingSession>(relaxed = true)
            coEvery { held.release(any()) } returns true
            coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
            coEvery { sherpa.openPreSynthesisedSession(any()) } returns held
            val controller = buildController()
            val session = controller.openPreSynthesisedSession(VoiceSpeakRequest(text = ""))!!

            every { held.playbackStarted } returns false
            every { held.playbackEnded } returns false
            assertFalse(session.playbackStarted)
            assertFalse(session.playbackEnded)

            every { held.playbackStarted } returns true
            every { held.playbackEnded } returns true
            session.release(VoiceSpeakRequest("Kia ora."))
            assertTrue(session.playbackStarted)
            assertTrue(session.playbackEnded)
        }

    @Test
    fun `a user stop during the held release does not accept it`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.SherpaExperimental
        val held = mockk<VoiceOutputStreamingSession>(relaxed = true)
        val controller = buildController()
        coEvery { held.release(any()) } coAnswers {
            controller.stop(SpeechStopReason.USER)
            true
        }
        coEvery { sherpa.readyForNewReply() } returns VoiceOutputResult.Spoken
        coEvery { sherpa.openPreSynthesisedSession(any()) } returns held
        val session = controller.openPreSynthesisedSession(VoiceSpeakRequest(text = ""))!!

        assertTrue(session.release(VoiceSpeakRequest("Kia ora.")))
        assertFalse(controller.replyAccepted.value)
    }

    @Test
    fun `a streamed reply with no text is not left accepted`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        val session = mockk<VoiceOutputStreamingSession>()
        coEvery { session.append(any(), any()) } returns VoiceOutputResult.Spoken
        coEvery { androidTts.openStreamingSession(any()) } returns session
        val controller = buildController()

        controller.openStreamingSession(VoiceSpeakRequest("")).append("", isFinal = true)

        assertFalse(controller.replyAccepted.first())
    }

    @Test
    fun `a failed streamed append clears the accepted reply`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        val session = mockk<VoiceOutputStreamingSession>()
        coEvery { session.append(any(), any()) } returns VoiceOutputResult.Unavailable("engine failed")
        coEvery { androidTts.openStreamingSession(any()) } returns session
        val controller = buildController()

        controller.openStreamingSession(VoiceSpeakRequest("Kia ora.")).append("Kia ora.", isFinal = true)

        assertFalse(controller.replyAccepted.first())
    }

    @Test
    fun `stop clears a streamed reply that has not started`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        val session = mockk<VoiceOutputStreamingSession>(relaxed = true)
        coEvery { androidTts.openStreamingSession(any()) } returns session
        val controller = buildController()
        controller.openStreamingSession(VoiceSpeakRequest("Kia ora."))

        controller.stop()

        assertFalse(controller.replyAccepted.first())
    }

    @Test
    fun `a stop during streamed open cancels the reply before any text reaches the engine`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        val session = mockk<VoiceOutputStreamingSession>(relaxed = true)
        val controller = buildController()
        coEvery { androidTts.openStreamingSession(any()) } coAnswers {
            controller.stop(SpeechStopReason.USER)
            session
        }

        val streamed = controller.openStreamingSession(VoiceSpeakRequest("Kia ora."))
        assertEquals(VoiceOutputResult.Spoken, streamed.append("Kia ora.", isFinal = true))

        coVerify(exactly = 1) { session.cancel() }
        coVerify(exactly = 0) { session.append(any(), any()) }
        assertFalse(controller.replyAccepted.first())
    }

    @Test
    fun `a plain stop during a streamed open leaves the reply live`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        val session = mockk<VoiceOutputStreamingSession>(relaxed = true)
        coEvery { session.append(any(), any()) } returns VoiceOutputResult.Spoken
        val controller = buildController()
        coEvery { androidTts.openStreamingSession(any()) } coAnswers {
            controller.stop()
            session
        }

        val streamed = controller.openStreamingSession(VoiceSpeakRequest("Kia ora."))
        assertEquals(VoiceOutputResult.Spoken, streamed.append("Kia ora.", isFinal = true))

        coVerify(exactly = 0) { session.cancel() }
        coVerify(exactly = 1) { session.append("Kia ora.", true) }
    }

    @Test
    fun `a late stop of an earlier reply does not clear a newer accepted reply`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.AndroidTts
        coEvery { androidTts.openStreamingSession(any()) } returns mockk<VoiceOutputStreamingSession>(relaxed = true)
        val controller = buildController()
        controller.openStreamingSession(VoiceSpeakRequest("First."))
        androidEvents.emit(VoiceOutputEvent.SpeakingStarted("First."))
        controller.openStreamingSession(VoiceSpeakRequest("Second."))

        androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertTrue(controller.replyAccepted.first())

        androidEvents.emit(VoiceOutputEvent.SpeakingStarted("Second."))
        androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertFalse(controller.replyAccepted.first())
    }

    @Test
    fun `a streamed Kokoro reply is accepted until its audio stops`() = runTest(dispatcher) {
        selectedEngine.value = VoiceOutputEngine.KokoroExperimental
        val request = VoiceSpeakRequest("Kia ora.")
        val kokoroSession = mockk<VoiceOutputStreamingSession>()
        coEvery { kokoro.warmUpForReply() } returns VoiceOutputResult.Spoken
        coEvery { kokoro.openStreamingSessionWithRemainder(request, any()) } returns kokoroSession
        coEvery { kokoroSession.append(any(), any()) } returns VoiceOutputResult.Spoken
        val controller = buildController()

        val streamed = controller.openStreamingSession(request)
        assertTrue(controller.replyAccepted.first())
        streamed.append("Kia ora.", isFinal = true)
        kokoroEvents.emit(VoiceOutputEvent.SpeakingStarted("Kia ora."))
        assertTrue(controller.replyAccepted.first())
        kokoroEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertFalse(controller.replyAccepted.first())
    }

    @Test
    fun `a Sherpa reply that plays nothing is not left accepted once its playback ends`() = runTest(dispatcher) {
        val controller = buildController()
        val (stream, session) = openSherpaStream(controller)
        stream.append("Kia ora.", isFinal = true)
        assertTrue(controller.replyAccepted.value)

        session.playbackOutcome.complete(StreamPlaybackOutcome.FAILED)

        assertTrue(awaitNotAccepted(controller), "a reply that played nothing stayed accepted")
    }

    /** The playback watcher resumes on the controller's IO scope, so wait (real time) for acceptance to end. */
    private fun awaitNotAccepted(controller: FallbackVoiceOutputController): Boolean {
        repeat(100) {
            if (!controller.replyAccepted.value) return true
            Thread.sleep(20)
        }
        return false
    }

    private fun buildController() = FallbackVoiceOutputController(
        voiceOutputPreferences = voiceOutputPreferences,
        sherpa = sherpa,
        inflect = inflect,
        kokoro = kokoro,
        androidTts = androidTts,
    )

    /**
     * Stands in for a real engine (#2239). [stopLater] models stop(): a playing engine unwinds its playback on another
     * coroutine and reports SpeakingStopped only then, after stop() has returned. An idle engine emits nothing.
     */
    private class EngineModel(private val events: MutableSharedFlow<VoiceOutputEvent>) {
        private var playing = false

        suspend fun start(text: String) {
            playing = true
            events.emit(VoiceOutputEvent.SpeakingStarted(text))
        }

        /** The reply finishes on its own, so the engine is idle again. */
        suspend fun finish() {
            playing = false
            events.emit(VoiceOutputEvent.SpeakingStopped)
        }

        fun stopLater(scope: CoroutineScope) {
            if (!playing) return
            playing = false
            scope.launch {
                delay(UNWIND_DELAY_MS)
                events.emit(VoiceOutputEvent.SpeakingStopped)
            }
        }

        private companion object {
            const val UNWIND_DELAY_MS = 10L
        }
    }

    @Test
    fun `a refused streamed reply clears its volume-key acceptance at the stop, so the next press is not swallowed (#2372)`() =
        runTest(dispatcher) {
            selectedEngine.value = VoiceOutputEngine.AndroidTts
            val session = mockk<VoiceOutputStreamingSession>()
            coEvery { session.append(any(), any()) } returns VoiceOutputResult.Spoken
            coEvery { androidTts.openStreamingSession(any()) } returns session
            val controller = buildController()

            controller.openStreamingSession(VoiceSpeakRequest("Kia ora."))
            assertTrue(controller.replyAccepted.first())

            androidEvents.emit(VoiceOutputEvent.SpeakingRefused)
            androidEvents.emit(VoiceOutputEvent.SpeakingStopped)
            advanceUntilIdle()
            assertFalse(controller.replyAccepted.first())
        }
}
