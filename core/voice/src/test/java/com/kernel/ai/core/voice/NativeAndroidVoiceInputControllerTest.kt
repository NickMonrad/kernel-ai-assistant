package com.kernel.ai.core.voice

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import io.mockk.every
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class NativeAndroidVoiceInputControllerTest {
    @Test
    fun `shouldUseCachedCaptureAvailability only for alert commands`() {
        assertEquals(false, shouldUseCachedCaptureAvailability(VoiceCaptureMode.Command))
        assertEquals(false, shouldUseCachedCaptureAvailability(VoiceCaptureMode.SlotReply))
        assertEquals(true, shouldUseCachedCaptureAvailability(VoiceCaptureMode.AlertCommand))
    }


    @Test
    fun `pure fallback helpers never choose the platform when fallback is disallowed`() {
        assertEquals(RecognizerBackend.OnDevice, initialRecognizerBackend(VoiceCaptureMode.AlertCommand, allowPlatformFallback = false))
        assertEquals(false, shouldRetryWithPlatformAfterStartupTimeout(RecognizerBackend.OnDevice, allowPlatformFallback = false))
        assertEquals(false, shouldRetryWithPlatformAfterWatchdogTimeout(RecognizerBackend.OnDevice, false, allowPlatformFallback = false))
        assertEquals(
            false,
            shouldRetryWithPlatformAfterRecognitionError(
                backend = RecognizerBackend.OnDevice,
                mode = VoiceCaptureMode.Command,
                error = SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
                heardSpeech = false,
                sawPartialTranscript = false,
                allowPlatformFallback = false,
            ),
        )
    }

    @Test
    fun `initialRecognizerBackend starts alert commands on platform and other modes on device`() {
        assertEquals(RecognizerBackend.OnDevice, initialRecognizerBackend(VoiceCaptureMode.Command))
        assertEquals(RecognizerBackend.OnDevice, initialRecognizerBackend(VoiceCaptureMode.SlotReply))
        assertEquals(RecognizerBackend.Platform, initialRecognizerBackend(VoiceCaptureMode.AlertCommand))
    }

    @Test
    fun `only on-device initial backend arms startup-timeout platform fallback`() {
        assertEquals(true, shouldRetryWithPlatformAfterStartupTimeout(initialRecognizerBackend(VoiceCaptureMode.Command)))
        assertEquals(true, shouldRetryWithPlatformAfterStartupTimeout(initialRecognizerBackend(VoiceCaptureMode.SlotReply)))
        assertEquals(false, shouldRetryWithPlatformAfterStartupTimeout(initialRecognizerBackend(VoiceCaptureMode.AlertCommand)))
    }


    @Test
    fun `sessionResultTimeoutMs keeps alert pre-speech timeout within the cue-to-command handoff but allows more time after progress`() {
        assertEquals(6_000L, sessionResultTimeoutMs(VoiceCaptureMode.Command))
        assertEquals(6_000L, sessionResultTimeoutMs(VoiceCaptureMode.SlotReply))
        // #1433: the first wake-command attempt must survive the cue-to-command
        // handoff (measured command arrival 7.4-9.0 s after readiness on both
        // devices), so the pre-speech alert budget is 10 s, not 2.5 s.
        assertEquals(10_000L, sessionResultTimeoutMs(VoiceCaptureMode.AlertCommand))
        assertEquals(6_000L, sessionResultTimeoutMs(VoiceCaptureMode.AlertCommand, hasSpeechProgress = true))
    }


    @Test
    fun `shouldRetryWithPlatformAfterWatchdogTimeout retries only on-device sessions without partials`() {
        assertEquals(true, shouldRetryWithPlatformAfterWatchdogTimeout(RecognizerBackend.OnDevice, false))
        assertEquals(false, shouldRetryWithPlatformAfterWatchdogTimeout(RecognizerBackend.OnDevice, true))
        assertEquals(false, shouldRetryWithPlatformAfterWatchdogTimeout(RecognizerBackend.Platform, false))
    }

    @Test
    fun `shouldRefreshAlertRecognizerOnNoSpeech refreshes only silent alert sessions on either backend`() {
        // #1433: a no-speech ERROR_NO_MATCH within an alert session is the only
        // in-place-refresh case. #1008: on-device alert sessions refresh too.
        assertEquals(true, shouldRefreshAlertRecognizerOnNoSpeech(
            RecognizerBackend.Platform, VoiceCaptureMode.AlertCommand,
            heardSpeech = false, sawPartialTranscript = false,
        ))
        assertEquals(false, shouldRefreshAlertRecognizerOnNoSpeech(
            RecognizerBackend.Platform, VoiceCaptureMode.AlertCommand,
            heardSpeech = true, sawPartialTranscript = false,
        ))
        assertEquals(false, shouldRefreshAlertRecognizerOnNoSpeech(
            RecognizerBackend.Platform, VoiceCaptureMode.AlertCommand,
            heardSpeech = false, sawPartialTranscript = true,
        ))
        assertEquals(true, shouldRefreshAlertRecognizerOnNoSpeech(
            RecognizerBackend.OnDevice, VoiceCaptureMode.AlertCommand,
            heardSpeech = false, sawPartialTranscript = false,
        ))
        assertEquals(false, shouldRefreshAlertRecognizerOnNoSpeech(
            RecognizerBackend.Platform, VoiceCaptureMode.Command,
            heardSpeech = false, sawPartialTranscript = false,
        ))
    }


    @Test
    fun `shouldRetryWithPlatformAfterStartupTimeout retries only on-device recognizer`() {
        assertEquals(true, shouldRetryWithPlatformAfterStartupTimeout(RecognizerBackend.OnDevice))
        assertEquals(false, shouldRetryWithPlatformAfterStartupTimeout(RecognizerBackend.Platform))
    }

    @Test
    fun `shouldRetryWithPlatformAfterRecognitionError keeps normal command fallback conservative`() {
        assertEquals(
            true,
            shouldRetryWithPlatformAfterRecognitionError(
                backend = RecognizerBackend.OnDevice,
                mode = VoiceCaptureMode.Command,
                error = SpeechRecognizer.ERROR_NO_MATCH,
                heardSpeech = false,
                sawPartialTranscript = false,
            ),
        )
        assertEquals(
            false,
            shouldRetryWithPlatformAfterRecognitionError(
                backend = RecognizerBackend.OnDevice,
                mode = VoiceCaptureMode.Command,
                error = SpeechRecognizer.ERROR_NO_MATCH,
                heardSpeech = true,
                sawPartialTranscript = false,
            ),
        )
        assertEquals(
            false,
            shouldRetryWithPlatformAfterRecognitionError(
                backend = RecognizerBackend.Platform,
                mode = VoiceCaptureMode.Command,
                error = SpeechRecognizer.ERROR_NO_MATCH,
                heardSpeech = false,
                sawPartialTranscript = false,
            ),
        )
    }

    @Test
    fun `shouldRetryWithPlatformAfterRecognitionError retries alert no-match after speech without partials`() {
        assertEquals(
            true,
            shouldRetryWithPlatformAfterRecognitionError(
                backend = RecognizerBackend.OnDevice,
                mode = VoiceCaptureMode.AlertCommand,
                error = SpeechRecognizer.ERROR_NO_MATCH,
                heardSpeech = true,
                sawPartialTranscript = false,
            ),
        )
        assertEquals(
            false,
            shouldRetryWithPlatformAfterRecognitionError(
                backend = RecognizerBackend.OnDevice,
                mode = VoiceCaptureMode.AlertCommand,
                error = SpeechRecognizer.ERROR_NO_MATCH,
                heardSpeech = true,
                sawPartialTranscript = true,
            ),
        )
    }


    // #2944: the debug-only switch that forces a native stall. Off unless the file says before or after.
    @Test
    fun `parseDebugForcedStall reads only before, after, nomatch or partial`() {
        assertEquals(DebugForcedStall.BeforeSpeech, parseDebugForcedStall("before"))
        assertEquals(DebugForcedStall.AfterSpeech, parseDebugForcedStall(" after\n"))
        assertEquals(DebugForcedStall.NoMatchAfterWords, parseDebugForcedStall("nomatch\n"))
        assertEquals(DebugForcedStall.AfterFirstPartial, parseDebugForcedStall("partial\n"))
        assertEquals(null, parseDebugForcedStall(null))
        assertEquals(null, parseDebugForcedStall(""))
        assertEquals(null, parseDebugForcedStall("maybe"))
    }

    // #2944: a stall after speech is its own category, so the selectable controller can hand it to the offline model.
    @Test
    fun `nativeStallCategory labels a stall after speech, and keeps the pre-speech and window categories`() {
        assertEquals(
            NATIVE_STALLED_AFTER_SPEECH,
            nativeStallCategory(VoiceCaptureMode.Command, heardSpeech = true, sawPartialTranscript = false, isRefreshed = false),
        )
        assertEquals(
            NATIVE_STALLED_AFTER_SPEECH,
            nativeStallCategory(VoiceCaptureMode.AlertCommand, heardSpeech = false, sawPartialTranscript = true, isRefreshed = true),
        )
        assertEquals(
            NATIVE_STALLED,
            nativeStallCategory(VoiceCaptureMode.Command, heardSpeech = false, sawPartialTranscript = false, isRefreshed = false),
        )
        assertEquals(
            NO_SPEECH_WINDOW_EXHAUSTED,
            nativeStallCategory(VoiceCaptureMode.AlertCommand, heardSpeech = false, sawPartialTranscript = false, isRefreshed = true),
        )
    }

    @Test
    fun `shouldForceRecognizerLanguage only forces verified locale`() {
        val unknownAvailability = createRecognitionAvailability(
            isRecognitionAvailable = true,
            isOnDeviceRecognitionAvailable = true,
            languageTag = "en-AU",
            languageDisplayName = "English (Australia)",
        )
        val readyAvailability = createRecognitionAvailability(
            isRecognitionAvailable = true,
            isOnDeviceRecognitionAvailable = true,
            languageTag = "en-AU",
            languageDisplayName = "English (Australia)",
            localeStatus = AndroidNativeRecognitionLocaleStatus.Ready,
        )

        assertEquals(false, shouldForceRecognizerLanguage(unknownAvailability))
        assertEquals(true, shouldForceRecognizerLanguage(readyAvailability))
    }
}

/**
 * Integration-level tests for [NativeAndroidVoiceInputController.startListening].
 *
 * These tests construct a real controller with a mocked [AndroidNativeRecognitionSupport] so
 * they exercise the actual dispatch/retry logic rather than just pure helper functions.
 * Android framework stubs return default values (isReturnDefaultValues = true in build.gradle.kts),
 * so SpeechRecognizer methods that are not explicitly stubbed are safe no-ops.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAndroidVoiceInputControllerStartListeningTest {

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var context: Context
    private lateinit var audioManager: AudioManager
    private lateinit var recognitionSupport: AndroidNativeRecognitionSupport
    private lateinit var controller: NativeAndroidVoiceInputController

    private val availability = createRecognitionAvailability(
        isRecognitionAvailable = true,
        isOnDeviceRecognitionAvailable = true,
        languageTag = "en-AU",
        languageDisplayName = "English (Australia)",
        localeStatus = AndroidNativeRecognitionLocaleStatus.Ready,
    )

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)

        context = mockk(relaxed = true)
        audioManager = mockk<AudioManager>(relaxed = true)
        every { context.getSystemService(Context.AUDIO_SERVICE) } returns audioManager
        val mainExecutor = mockk<java.util.concurrent.Executor>(relaxed = true)
        every { context.mainExecutor } returns mainExecutor
        every { mainExecutor.execute(any()) } answers { firstArg<Runnable>().run() }
        recognitionSupport = mockk(relaxed = true)

        // getAvailability / getCaptureAvailability both return the ready availability
        coEvery { recognitionSupport.getAvailability() } returns availability
        every { recognitionSupport.getCaptureAvailability() } returns availability

        controller = NativeAndroidVoiceInputController(context, recognitionSupport)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `startListening falls back to platform recognizer when on-device start throws`() = runTest {
        // Arrange: on-device recognizer throws on startListening(); platform recognizer succeeds.
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val platformRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val platformListener = slot<RecognitionListener>()

        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platformRecognizer
        every { platformRecognizer.setRecognitionListener(capture(platformListener)) } just runs

        every { onDeviceRecognizer.startListening(any()) } throws
            RuntimeException("on-device recognizer unavailable")
        val nextEvent = async { controller.events.first() }
        runCurrent()

        // Act
        val result = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true)

        // Assert: overall result is Started (platform succeeded)
        val started = result as VoiceInputStartResult.Started
        assertTrue(started.captureSessionId > 0L)
        platformListener.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        assertEquals(started.captureSessionId, nextEvent.await().captureSessionId)

        // Platform recognizer was started
        verify(exactly = 1) { recognitionSupport.createPlatformSpeechRecognizer() }
        verify(exactly = 1) { platformRecognizer.startListening(any()) }

        // Orphaned on-device recognizer was cleaned up before the retry
        verify(atLeast = 1) { onDeviceRecognizer.cancel() }
        verify(atLeast = 1) { onDeviceRecognizer.destroy() }
    }

    @Test
    fun `superseded during recognizer listener setup never starts the framework recognizer`() = runTest {
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        var wanted = true
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns recognizer
        every { recognizer.setRecognitionListener(any()) } answers { wanted = false }
        val terminal = async {
            controller.events.first { it is VoiceInputEvent.ListeningStopped }
        }
        runCurrent()

        val result = controller.startListening(
            VoiceCaptureMode.Command,
            allowPlatformFallback = true,
            isWanted = { wanted },
        )

        val stopped = terminal.await() as VoiceInputEvent.ListeningStopped
        assertEquals(VoiceInputStartResult.Cancelled(stopped.captureSessionId), result)
        verify(exactly = 0) { recognizer.startListening(any()) }
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
    }

    @Test
    fun `superseded while cleaning failed on-device recognizer skips platform retry`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        var wanted = true
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.startListening(any()) } throws RuntimeException("on-device unavailable")
        every { onDeviceRecognizer.cancel() } answers { wanted = false }
        val terminal = async {
            controller.events.first { it is VoiceInputEvent.ListeningStopped }
        }
        runCurrent()

        val result = controller.startListening(
            VoiceCaptureMode.Command,
            allowPlatformFallback = true,
            isWanted = { wanted },
        )

        val stopped = terminal.await() as VoiceInputEvent.ListeningStopped
        assertEquals(VoiceInputStartResult.Cancelled(stopped.captureSessionId), result)
        verify(exactly = 1) { onDeviceRecognizer.startListening(any()) }
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
    }

    @Test
    fun `failed admitted native start emits terminal after cleanup without fallback`() = runTest {
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns recognizer
        every { recognizer.startListening(any()) } throws RuntimeException("on-device unavailable")
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val result = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)

        assertInstanceOf(VoiceInputStartResult.Unavailable::class.java, result)
        val stopped = events.filterIsInstance<VoiceInputEvent.ListeningStopped>().single()
        assertTrue(stopped.cancelled)
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        verify(atLeast = 1) { recognizer.destroy() }
        collector.cancel()
    }

    @Test
    fun `session scoped cancellation emits a cancelled terminal for the matched session`() = runTest {
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns recognizer
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val result = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)
        val sessionId = (result as VoiceInputStartResult.Started).captureSessionId
        controller.cancelListeningForSession(sessionId)
        runCurrent()

        val stopped = events.filterIsInstance<VoiceInputEvent.ListeningStopped>().single()
        assertEquals(sessionId, stopped.captureSessionId)
        assertTrue(stopped.cancelled)
        verify(atLeast = 1) { recognizer.destroy() }
        collector.cancel()
    }

    @Test
    fun `without platform fallback an on-device start failure never touches the platform recognizer`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.startListening(any()) } throws RuntimeException("on-device unavailable")

        val result = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)

        assertInstanceOf(VoiceInputStartResult.Unavailable::class.java, result)
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
    }
    @Test
    fun `the single-argument start is on-device only`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.startListening(any()) } throws RuntimeException("on-device unavailable")

        controller.startListening(VoiceCaptureMode.Command)

        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
    }

    @Test
    fun `without platform fallback alert commands start on the on-device recognizer`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer

        val result = controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = false)

        assertInstanceOf(VoiceInputStartResult.Started::class.java, result)
        verify(exactly = 1) { onDeviceRecognizer.startListening(any()) }
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
    }

    private fun unconfirmedAvailability(onDeviceAvailable: Boolean = true) = createRecognitionAvailability(
        isRecognitionAvailable = true,
        isOnDeviceRecognitionAvailable = onDeviceAvailable,
        languageTag = "en-NZ",
        languageDisplayName = "English (New Zealand)",
        localeStatus = AndroidNativeRecognitionLocaleStatus.Unknown,
    )

    @Test
    fun `with online on an answered but unconfirmed language check starts on the platform without checking again`() = runTest {
        // #1973: the live check (up to 5 s) and the on-device attempt (1.5 s ready timeout) must not
        // run before every online command once the check has already failed to confirm the language.
        every { recognitionSupport.getCaptureAvailability() } returns unconfirmedAvailability()
        every { recognitionSupport.hasLocaleCheckResult("en-NZ") } returns true
        every { recognitionSupport.hasExternalPlatformRecognizer() } returns true
        val platformRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platformRecognizer

        val result = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true)

        assertInstanceOf(VoiceInputStartResult.Started::class.java, result)
        coVerify(exactly = 0) { recognitionSupport.getAvailability() }
        verify(exactly = 0) { recognitionSupport.createOnDeviceSpeechRecognizer() }
        verify(exactly = 1) { platformRecognizer.startListening(any()) }
    }

    @Test
    fun `with online off an unconfirmed language is checked again on each start`() = runTest {
        every { recognitionSupport.getCaptureAvailability() } returns unconfirmedAvailability()
        every { recognitionSupport.hasLocaleCheckResult("en-NZ") } returns true
        coEvery { recognitionSupport.getAvailability() } returns unconfirmedAvailability()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns mockk(relaxed = true)

        controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)

        coVerify(exactly = 1) { recognitionSupport.getAvailability() }
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
    }

    @Test
    fun `with online on a phone without an on-device recognizer starts on the platform instead of failing`() = runTest {
        every { recognitionSupport.getCaptureAvailability() } returns unconfirmedAvailability(onDeviceAvailable = false)
        coEvery { recognitionSupport.getAvailability() } returns unconfirmedAvailability(onDeviceAvailable = false)
        every { recognitionSupport.hasLocaleCheckResult("en-NZ") } returns true
        every { recognitionSupport.hasExternalPlatformRecognizer() } returns true
        val platformRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platformRecognizer

        val online = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true)
        val offline = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)

        assertInstanceOf(VoiceInputStartResult.Started::class.java, online)
        verify(exactly = 1) { platformRecognizer.startListening(any()) }
        assertInstanceOf(VoiceInputStartResult.Unavailable::class.java, offline)
    }

    @Test
    fun `with online on but no outside speech service a phone without an on-device recognizer stays unavailable`() = runTest {
        // Jandal's own recognition service makes isRecognitionAvailable true everywhere, so only an
        // outside speech service may lift the on-device block; otherwise asr4all takes over upstream.
        every { recognitionSupport.getCaptureAvailability() } returns unconfirmedAvailability(onDeviceAvailable = false)
        every { recognitionSupport.hasLocaleCheckResult("en-NZ") } returns true
        every { recognitionSupport.hasExternalPlatformRecognizer() } returns false

        val result = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true)

        assertInstanceOf(VoiceInputStartResult.Unavailable::class.java, result)
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        verify(exactly = 0) { recognitionSupport.createOnDeviceSpeechRecognizer() }
    }

    @Test
    fun `a start just after a finished language check waits out the rest of its settle`() = runTest {
        // #1008: the check's throwaway recognizer is still tearing down, which can kill the shared service.
        every { recognitionSupport.liveCheckSettleRemainingMs(any()) } returns 300L
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns recognizer

        val start = async { controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true) }
        advanceTimeBy(299)
        runCurrent()
        verify(exactly = 0) { recognizer.startListening(any()) }
        advanceTimeBy(1)
        runCurrent()

        verify(exactly = 1) { recognizer.startListening(any()) }
        assertInstanceOf(VoiceInputStartResult.Started::class.java, start.await())
    }

    @Test
    fun `native start invalidated during live-check readiness never requests focus or opens mic`() = runTest {
        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { recognitionSupport.awaitInFlightLiveCheck() } coAnswers {
            waiting.complete(Unit)
            release.await()
        }
        var wanted = true

        val start = async {
            controller.startListening(
                VoiceCaptureMode.Command,
                allowPlatformFallback = true,
                isWanted = { wanted },
            )
        }
        runCurrent()
        assertTrue(waiting.isCompleted)
        wanted = false
        release.complete(Unit)
        runCurrent()

        assertEquals(VoiceInputStartResult.Cancelled(), start.await())
        verify(exactly = 0) { audioManager.requestAudioFocus(any<android.media.AudioFocusRequest>()) }
        verify(exactly = 0) { audioManager.requestAudioFocus(any(), any(), any()) }
        verify(exactly = 0) { recognitionSupport.createOnDeviceSpeechRecognizer() }
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
    }

    @Test
    fun `native start invalidated during live-check settle never requests focus or opens mic`() = runTest {
        every { recognitionSupport.liveCheckSettleRemainingMs(any()) } returns 400L
        var wanted = true
        val start = async {
            controller.startListening(
                VoiceCaptureMode.Command,
                allowPlatformFallback = true,
                isWanted = { wanted },
            )
        }
        runCurrent()
        advanceTimeBy(200)
        runCurrent()
        wanted = false
        advanceTimeBy(200)
        runCurrent()

        assertEquals(VoiceInputStartResult.Cancelled(), start.await())
        verify(exactly = 0) { audioManager.requestAudioFocus(any<android.media.AudioFocusRequest>()) }
        verify(exactly = 0) { audioManager.requestAudioFocus(any(), any(), any()) }
        verify(exactly = 0) { recognitionSupport.createOnDeviceSpeechRecognizer() }
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
    }

    /** A language check (the prewarm's stale re-check) that keeps running for 5 s, then a full 400 ms settle. */
    private fun stallingLanguageCheck() {
        coEvery { recognitionSupport.awaitInFlightLiveCheck() } coAnswers { delay(5_000) }
        every { recognitionSupport.liveCheckSettleRemainingMs(any()) } returns 400L
    }

    @Test
    fun `with online on a platform-first start waits for no running language check or settle`() = runTest {
        // #1973 round 2: the prewarm's 10-minute re-check must not put the multi-second wait back.
        stallingLanguageCheck()
        every { recognitionSupport.getCaptureAvailability() } returns unconfirmedAvailability()
        every { recognitionSupport.hasLocaleCheckResult("en-NZ") } returns true
        every { recognitionSupport.hasExternalPlatformRecognizer() } returns true
        val platformRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platformRecognizer

        val start = async { controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true) }
        runCurrent()

        verify(exactly = 1) { platformRecognizer.startListening(any()) }
        assertEquals(0L, currentTime)
        assertInstanceOf(VoiceInputStartResult.Started::class.java, start.await())
    }

    @Test
    fun `with online on an alert command waits for no running language check or settle`() = runTest {
        stallingLanguageCheck()
        val platformRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platformRecognizer

        val start = async { controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true) }
        runCurrent()

        verify(exactly = 1) { platformRecognizer.startListening(any()) }
        assertEquals(0L, currentTime)
        start.await()
    }

    @Test
    fun `an on-device start waits for a running language check and then its settle`() = runTest {
        // #1008: the cached answer is Ready, so this start uses the on-device service.
        stallingLanguageCheck()
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns recognizer

        val start = async { controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true) }
        advanceTimeBy(5_399)
        runCurrent()
        verify(exactly = 0) { recognizer.startListening(any()) }
        advanceTimeBy(1)
        runCurrent()

        verify(exactly = 1) { recognizer.startListening(any()) }
        start.await()
    }

    @Test
    fun `without platform fallback a no-speech on-device error surfaces instead of retrying`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)
        listener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()

        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        assertTrue(events.any { it is VoiceInputEvent.Error })
        collector.cancel()
    }

    @Test
    fun `superseded asynchronous onError skips platform retry teardown and emits no error`() = runTest {
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        var wanted = true
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns recognizer
        every { recognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(
            VoiceCaptureMode.Command,
            allowPlatformFallback = true,
            isWanted = { wanted },
        )
        wanted = false
        listener.captured.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        runCurrent()

        verify(exactly = 0) { recognizer.cancel() }
        verify(exactly = 0) { recognizer.destroy() }
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        assertTrue(events.none { it is VoiceInputEvent.Error })
        collector.cancel()
    }

    @Test
    fun `watchdog superseded during old recognizer teardown skips platform construction and error`() = runTest {
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        var wanted = true
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns recognizer
        every { recognizer.setRecognitionListener(capture(listener)) } just runs
        every { recognizer.cancel() } answers { wanted = false }
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(
            VoiceCaptureMode.Command,
            allowPlatformFallback = true,
            isWanted = { wanted },
        )
        listener.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        verify(exactly = 1) { recognizer.cancel() }
        verify(exactly = 1) { recognizer.destroy() }
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        assertTrue(events.none { it is VoiceInputEvent.Error })
        collector.cancel()
    }

    @Test
    fun `genuine asynchronous platform retry failure still emits one terminal error`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val platformRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platformRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        every { platformRecognizer.startListening(any()) } throws IllegalStateException("platform unavailable")
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true)
        listener.captured.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        runCurrent()

        verify(exactly = 1) { recognitionSupport.createPlatformSpeechRecognizer() }
        assertEquals(1, events.filterIsInstance<VoiceInputEvent.Error>().size)
        assertEquals(1, events.filterIsInstance<VoiceInputEvent.ListeningStopped>().size)
        collector.cancel()
    }

    @Test
    fun `retired watchdog cannot cancel replacement startup fallback`() = runTest {
        val firstRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val secondRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val platformRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val firstListener = slot<RecognitionListener>()
        val secondListener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returnsMany
            listOf(firstRecognizer, secondRecognizer)
        every { firstRecognizer.setRecognitionListener(capture(firstListener)) } just runs
        every { secondRecognizer.setRecognitionListener(capture(secondListener)) } just runs
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platformRecognizer
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val first = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true) as
            VoiceInputStartResult.Started
        firstListener.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()
        advanceTimeBy(5_000)
        controller.stopListening()
        val second = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true) as
            VoiceInputStartResult.Started
        assertTrue(second.captureSessionId > first.captureSessionId)

        // A's six-second watchdog expires before B's 1.5-second readiness fallback.
        advanceTimeBy(1_000)
        runCurrent()
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        advanceTimeBy(499)
        runCurrent()
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        advanceTimeBy(1)
        runCurrent()

        verify(exactly = 1) { recognitionSupport.createPlatformSpeechRecognizer() }
        verify(exactly = 1) { platformRecognizer.startListening(any()) }
        assertTrue(events.none { it is VoiceInputEvent.Error })
        collector.cancel()
    }

    @Test
    fun `superseded platform setup exception emits one cancelled terminal for its session`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val platformRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        var wanted = true
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platformRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        every { platformRecognizer.setRecognitionListener(any()) } answers {
            wanted = false
            throw IllegalStateException("capture superseded during setup")
        }
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val started = controller.startListening(
            VoiceCaptureMode.Command,
            allowPlatformFallback = true,
            isWanted = { wanted },
        ) as VoiceInputStartResult.Started
        listener.captured.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        runCurrent()

        val stopped = events.filterIsInstance<VoiceInputEvent.ListeningStopped>()
        assertEquals(1, stopped.size)
        assertEquals(started.captureSessionId, stopped.single().captureSessionId)
        assertTrue(stopped.single().cancelled)
        assertTrue(events.none { it is VoiceInputEvent.Error })
        verify(exactly = 0) { platformRecognizer.startListening(any()) }
        collector.cancel()
    }
    @Test
    fun `without platform fallback an alert no-speech refresh stays on the on-device recognizer`() = runTest {
        val first = mockk<SpeechRecognizer>(relaxed = true)
        val second = mockk<SpeechRecognizer>(relaxed = true)
        val firstListener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returnsMany listOf(first, second)
        every { first.setRecognitionListener(capture(firstListener)) } just runs

        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = false)
        firstListener.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        firstListener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        advanceTimeBy(1_000)
        runCurrent()

        verify(exactly = 2) { recognitionSupport.createOnDeviceSpeechRecognizer() }
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        verify(exactly = 1) { second.startListening(any()) }
    }

    @Test
    fun `without platform fallback a recognizer that never becomes ready ends the session`() = runTest {
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns recognizer
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val started = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false) as
            VoiceInputStartResult.Started
        advanceTimeBy(ON_DEVICE_READY_TIMEOUT_NO_FALLBACK_MS - 100)
        runCurrent()
        assertTrue(events.none { it is VoiceInputEvent.Error }, "no error before the timeout")

        advanceTimeBy(200)
        runCurrent()
        val error = events.filterIsInstance<VoiceInputEvent.Error>().single()
        assertEquals(started.captureSessionId, error.captureSessionId)
        assertEquals(NATIVE_NOT_READY, error.category)
        val stopped = events.filterIsInstance<VoiceInputEvent.ListeningStopped>().single()
        assertEquals(started.captureSessionId, stopped.captureSessionId)
        assertFalse(stopped.cancelled)
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        collector.cancel()
    }

    @Test
    fun `a platform recognizer that never becomes ready ends the session with one error and one ListeningStopped`() = runTest {
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns recognizer
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val started = controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true) as
            VoiceInputStartResult.Started
        advanceTimeBy(PLATFORM_READY_TIMEOUT_MS - 100)
        runCurrent()
        assertTrue(events.none { it is VoiceInputEvent.Error }, "no error before the platform readiness timeout")

        advanceTimeBy(200)
        runCurrent()
        val error = events.filterIsInstance<VoiceInputEvent.Error>().single()
        assertEquals(started.captureSessionId, error.captureSessionId)
        assertEquals(PLATFORM_NOT_READY, error.category)
        val stopped = events.filterIsInstance<VoiceInputEvent.ListeningStopped>().single()
        assertEquals(started.captureSessionId, stopped.captureSessionId)
        assertFalse(stopped.cancelled)
        verify(exactly = 1) { recognitionSupport.createPlatformSpeechRecognizer() }
        collector.cancel()
    }

    @Test
    fun `platform speech starting before readiness keeps the session open past the readiness timeout (#2030)`() = runTest {
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns recognizer
        every { recognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true)
        advanceTimeBy(1_000)
        runCurrent()
        listener.captured.onBeginningOfSpeech()
        advanceTimeBy(PLATFORM_READY_TIMEOUT_MS)
        runCurrent()

        assertTrue(events.none { it is VoiceInputEvent.Error })
        assertTrue(events.none { it is VoiceInputEvent.ListeningStopped })
        collector.cancel()
    }

    @Test
    fun `platform partial transcript before readiness keeps the session open past the readiness timeout (#2030)`() = runTest {
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns recognizer
        every { recognizer.setRecognitionListener(capture(listener)) } just runs
        val partial = mockk<Bundle>(relaxed = true) {
            every { getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) } returns arrayListOf("hello")
        }
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true)
        advanceTimeBy(1_000)
        runCurrent()
        listener.captured.onPartialResults(partial)
        advanceTimeBy(PLATFORM_READY_TIMEOUT_MS)
        runCurrent()

        assertTrue(events.none { it is VoiceInputEvent.Error })
        assertTrue(events.none { it is VoiceInputEvent.ListeningStopped })
        collector.cancel()
    }

    /** #3127: one capture on the on-device recognizer, [callbacks] played on it, and the events it gave. */
    private fun kotlinx.coroutines.test.TestScope.eventsOf(
        mode: VoiceCaptureMode,
        freeText: Boolean = false,
        thenWaitMs: Long = 0L,
        callbacks: RecognitionListener.() -> Unit,
    ): List<VoiceInputEvent> {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()
        launch { withFreeTextAnswer(freeText) { controller.startListening(mode, allowPlatformFallback = false) } }
        runCurrent()
        listener.captured.callbacks()
        advanceTimeBy(thenWaitMs)
        runCurrent()
        collector.cancel()
        return events
    }

    // #2877: a free-text answer (a reminder, a note, a message) uses a partial only when the last two partials were the same.
    @Test
    fun `#2877 a free-text answer whose partial was still growing is not used after a stall`() = runTest {
        val events = eventsOf(VoiceCaptureMode.SlotReply, freeText = true, thenWaitMs = 60_000) {
            onPartialResults(partialBundle("Check"))
            onPartialResults(partialBundle("Check the test"))
        }
        assertTrue(events.none { it is VoiceInputEvent.Transcript })
        val error = events.filterIsInstance<VoiceInputEvent.Error>().single()
        assertEquals(NATIVE_STALLED_AFTER_SPEECH, error.category)
        assertEquals("Check the test", error.heardText)
        assertEquals(1, events.count { it is VoiceInputEvent.ListeningStopped })
    }

    @Test
    fun `#2877 a free-text answer whose partial was still growing is not used after error 7`() = runTest {
        val events = eventsOf(VoiceCaptureMode.SlotReply, freeText = true) {
            onPartialResults(partialBundle("Check the test"))
            onError(SpeechRecognizer.ERROR_NO_MATCH)
        }
        assertTrue(events.none { it is VoiceInputEvent.Transcript })
        val error = events.filterIsInstance<VoiceInputEvent.Error>().single()
        assertEquals(SILENCE_MESSAGE_NATIVE_NO_MATCH, error.message)
        assertEquals("Check the test", error.heardText)
        assertEquals(1, events.count { it is VoiceInputEvent.ListeningStopped })
    }

    @Test
    fun `#2877 a free-text answer whose last two partials were the same is used after a stall or error 7`() = runTest {
        for (stall in listOf(true, false)) {
            val events = eventsOf(VoiceCaptureMode.SlotReply, freeText = true, thenWaitMs = if (stall) 60_000 else 0) {
                onPartialResults(partialBundle("Check the test"))
                onPartialResults(partialBundle("Check the test oven"))
                onPartialResults(partialBundle("  "))
                onPartialResults(partialBundle("Check the test oven"))
                if (!stall) onError(SpeechRecognizer.ERROR_NO_MATCH)
            }
            val used = events.filterIsInstance<VoiceInputEvent.Transcript>().single()
            assertEquals("Check the test oven", used.text)
            assertTrue(used.fromPartial)
            assertTrue(events.none { it is VoiceInputEvent.Error })
        }
    }

    @Test
    fun `#2877 a stalled command carries the words that were heard`() = runTest {
        for (mode in listOf(VoiceCaptureMode.Command, VoiceCaptureMode.Dictation, VoiceCaptureMode.AlertCommand)) {
            val events = eventsOf(mode, thenWaitMs = 60_000) { onPartialResults(partialBundle("Call 111")) }
            assertTrue(events.none { it is VoiceInputEvent.Transcript }, "$mode")
            val error = events.filterIsInstance<VoiceInputEvent.Error>().single()
            assertEquals(NATIVE_STALLED_AFTER_SPEECH to "Call 111", error.category to error.heardText, "$mode")
        }
    }

    @Test
    fun `#2877 a repeat that then grew again does not count`() = runTest {
        val events = eventsOf(VoiceCaptureMode.SlotReply, freeText = true, thenWaitMs = 60_000) {
            onPartialResults(partialBundle("Remind me to"))
            onPartialResults(partialBundle("Remind me to"))
            onPartialResults(partialBundle("Remind me to feed"))
        }
        assertTrue(events.none { it is VoiceInputEvent.Transcript })
        assertEquals(1, events.count { it is VoiceInputEvent.Error })
    }

    @Test
    fun `#2877 a short slot answer still uses a partial seen once`() = runTest {
        val events = eventsOf(VoiceCaptureMode.SlotReply, thenWaitMs = 60_000) { onPartialResults(partialBundle("Sarah")) }
        assertEquals("Sarah", events.filterIsInstance<VoiceInputEvent.Transcript>().single().text)
    }

    @Test
    fun `#2877 the free-text mark ends with its capture`() = runTest {
        eventsOf(VoiceCaptureMode.SlotReply, freeText = true) { onResults(partialBundle("Check the test oven")) }
        val next = eventsOf(VoiceCaptureMode.SlotReply, thenWaitMs = 60_000) { onPartialResults(partialBundle("Sarah")) }
        assertEquals("Sarah", next.filterIsInstance<VoiceInputEvent.Transcript>().single().text)
    }

    @Test
    fun `#2877 the debug switch keeps the first partial and lets the capture stall, only in a debug build`(
        @org.junit.jupiter.api.io.TempDir files: java.io.File,
    ) = runTest {
        java.io.File(files, DEBUG_FORCED_STALL_FILE).writeText("partial")
        every { context.filesDir } returns files
        for (debuggable in listOf(true, false)) {
            every { context.applicationInfo } returns android.content.pm.ApplicationInfo().apply {
                flags = if (debuggable) android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE else 0
            }
            val events = eventsOf(VoiceCaptureMode.SlotReply, freeText = true, thenWaitMs = 60_000) {
                onPartialResults(partialBundle("Check"))
                onPartialResults(partialBundle("Check the test oven"))
                onResults(partialBundle("Check the test oven"))
            }
            assertEquals(!debuggable, events.any { it is VoiceInputEvent.Transcript })
            assertEquals(
                if (debuggable) listOf("Check") else emptyList(),
                events.filterIsInstance<VoiceInputEvent.Error>().map { it.heardText },
            )
        }
    }

    @Test
    fun `#3127 a command partial then error 7 ends with the error and carries the last partial`() = runTest {
        for (mode in listOf(VoiceCaptureMode.Command, VoiceCaptureMode.Dictation, VoiceCaptureMode.AlertCommand)) {
            val events = eventsOf(mode) {
                onPartialResults(partialBundle("Remind me"))
                onPartialResults(partialBundle("Remind me to feed the cat"))
                onError(SpeechRecognizer.ERROR_NO_MATCH)
            }
            val error = events.filterIsInstance<VoiceInputEvent.Error>().single()
            assertEquals("Remind me to feed the cat", error.heardText, "$mode")
            assertEquals(SILENCE_MESSAGE_NATIVE_NO_MATCH, error.message)
            assertTrue(events.none { it is VoiceInputEvent.Transcript })
            assertEquals(1, events.count { it is VoiceInputEvent.ListeningStopped })
        }
    }

    @Test
    fun `#3127 the debug switch turns recognised words into a partial and error 7, only in a debug build`(
        @org.junit.jupiter.api.io.TempDir files: java.io.File,
    ) = runTest {
        java.io.File(files, DEBUG_FORCED_STALL_FILE).writeText("nomatch")
        every { context.filesDir } returns files
        for (debuggable in listOf(true, false)) {
            every { context.applicationInfo } returns android.content.pm.ApplicationInfo().apply {
                flags = if (debuggable) android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE else 0
            }
            val events = eventsOf(VoiceCaptureMode.Command) {
                onBeginningOfSpeech()
                onResults(partialBundle("Remind me to feed the cat"))
            }
            assertEquals(!debuggable, events.any { it is VoiceInputEvent.Transcript })
            assertEquals(
                if (debuggable) listOf("Remind me to feed the cat") else emptyList(),
                events.filterIsInstance<VoiceInputEvent.Error>().map { it.heardText },
            )
            assertEquals(1, events.count { it is VoiceInputEvent.ListeningStopped })
        }
    }

    @Test
    fun `#3127 error 7 without a partial, and another error after one, carry no text`() = runTest {
        val silent = eventsOf(VoiceCaptureMode.Command) {
            onBeginningOfSpeech()
            onError(SpeechRecognizer.ERROR_NO_MATCH)
        }
        assertEquals(null, silent.filterIsInstance<VoiceInputEvent.Error>().single().heardText)
        val audio = eventsOf(VoiceCaptureMode.Command) {
            onPartialResults(partialBundle("Remind me"))
            onError(SpeechRecognizer.ERROR_AUDIO)
        }
        assertEquals(null, audio.filterIsInstance<VoiceInputEvent.Error>().single().heardText)
    }

    @Test
    fun `#2865 a slot reply partial then error 7 delivers the partial as the transcript`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.SlotReply, allowPlatformFallback = true)
        listener.captured.onPartialResults(partialBundle("Sarah"))
        listener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()

        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        assertFalse(events.any { it is VoiceInputEvent.Error })
        val promoted = events.filterIsInstance<VoiceInputEvent.Transcript>().single()
        assertEquals("Sarah", promoted.text)
        assertTrue(promoted.fromPartial)
        assertEquals(1, events.count { it is VoiceInputEvent.ListeningStopped })
        collector.cancel()
    }

    @Test
    fun `#2865 a short-answer yes partial then error 7 delivers the partial as the transcript`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false, shortAnswer = true)
        listener.captured.onPartialResults(partialBundle("Yes please"))
        listener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()

        assertFalse(events.any { it is VoiceInputEvent.Error })
        assertEquals("Yes please", events.filterIsInstance<VoiceInputEvent.Transcript>().single().text)
        collector.cancel()
    }

    @Test
    fun `#2865 a short-answer partial then a watchdog stall delivers the partial without a platform retry`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.SlotReply, allowPlatformFallback = true)
        listener.captured.onPartialResults(partialBundle("Sarah"))
        advanceTimeBy(60_000)
        runCurrent()

        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        assertFalse(events.any { it is VoiceInputEvent.Error })
        assertEquals("Sarah", events.filterIsInstance<VoiceInputEvent.Transcript>().single().text)
        assertEquals(1, events.count { it is VoiceInputEvent.ListeningStopped })
        collector.cancel()
    }

    @Test
    fun `#2865 a late onResults after promotion adds no second transcript`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.SlotReply, allowPlatformFallback = false)
        listener.captured.onPartialResults(partialBundle("Sarah"))
        listener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        listener.captured.onResults(partialBundle("Sara"))
        runCurrent()

        assertEquals(listOf("Sarah"), events.filterIsInstance<VoiceInputEvent.Transcript>().map { it.text })
        collector.cancel()
    }

    /**
     * #2944: a capture whose recognizer reports speech and then stalls. [answer] is what the recognizer does [answerAfterMs]
     * after Jandal asks it to finish.
     */
    private fun kotlinx.coroutines.test.TestScope.stalledCapture(
        mode: VoiceCaptureMode = VoiceCaptureMode.Command,
        platformFallback: Boolean = false,
        freeText: Boolean = false,
        answerAfterMs: Long = 220L,
        beforeStall: RecognitionListener.() -> Unit = {},
        answer: RecognitionListener.() -> Unit = {},
    ): StalledCapture {
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        val capture = StalledCapture(recognizer, mutableListOf())
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns recognizer
        every { recognizer.setRecognitionListener(capture(listener)) } just runs
        every { recognizer.stopListening() } answers {
            if (capture.askedAtMs == null) {
                capture.askedAtMs = currentTime
                launch {
                    delay(answerAfterMs)
                    listener.captured.answer()
                }
            }
        }
        backgroundScope.launch { controller.events.collect { capture.events += currentTime to it } }
        runCurrent()
        launch { withFreeTextAnswer(freeText) { controller.startListening(mode, allowPlatformFallback = platformFallback) } }
        runCurrent()
        listener.captured.onReadyForSpeech(null)
        listener.captured.onBeginningOfSpeech()
        listener.captured.beforeStall()
        runCurrent()
        return capture
    }

    private class StalledCapture(val recognizer: SpeechRecognizer, val events: MutableList<Pair<Long, VoiceInputEvent>>) {
        var askedAtMs: Long? = null
        val transcripts get() = events.map { it.second }.filterIsInstance<VoiceInputEvent.Transcript>().map { it.text }
        val errors get() = events.filter { it.second is VoiceInputEvent.Error }
        val stops get() = events.count { it.second is VoiceInputEvent.ListeningStopped }
    }

    @Test
    fun `#2944 a result that a stalled recognizer gives when told to finish is used, once`() = runTest {
        for (mode in listOf(VoiceCaptureMode.Command, VoiceCaptureMode.SlotReply)) {
            val stalled = stalledCapture(mode) {
                onEndOfSpeech()
                onResults(partialBundle("What time is it"))
                onResults(partialBundle("What time is it"))
            }
            advanceTimeBy(60_000)

            assertEquals(listOf("What time is it"), stalled.transcripts, "$mode")
            assertTrue(stalled.errors.isEmpty(), "$mode")
            assertEquals(1, stalled.stops, "$mode")
        }
    }

    @Test
    fun `#2944 a late result keeps the capture from moving to the platform recognizer`() = runTest {
        val stalled = stalledCapture(platformFallback = true) { onResults(partialBundle("What time is it")) }
        advanceTimeBy(60_000)

        assertEquals(listOf("What time is it"), stalled.transcripts)
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
    }

    @Test
    fun `#2944 an empty late result or an error ends the wait at once with the stall error`() = runTest {
        val answers = listOf<RecognitionListener.() -> Unit>(
            { onResults(partialBundle("")) },
            { onError(SpeechRecognizer.ERROR_NO_MATCH) },
        )
        for (answer in answers) {
            val stalled = stalledCapture(answerAfterMs = 50, answer = answer)
            advanceTimeBy(60_000)

            val (atMs, error) = stalled.errors.single()
            assertEquals(NATIVE_STALLED_AFTER_SPEECH, (error as VoiceInputEvent.Error).category)
            assertEquals(50L, atMs - stalled.askedAtMs!!)
            assertTrue(stalled.transcripts.isEmpty())
            assertEquals(1, stalled.stops)
        }
    }

    @Test
    fun `#2944 without words the platform recognizer takes over and the screens never see an end of speech`() = runTest {
        val platform = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platform
        val stalled = stalledCapture(platformFallback = true) {
            onEndOfSpeech()
            onError(SpeechRecognizer.ERROR_NO_MATCH)
        }
        advanceTimeBy(6_300)

        verify(exactly = 1) { platform.startListening(any()) }
        assertTrue(stalled.errors.isEmpty())
        assertTrue(stalled.events.none { it.second is VoiceInputEvent.SpeechEnded })
        controller.stopListening()
    }

    @Test
    fun `#2944 a recognizer that stays silent holds the stall up by the wait only, and a later result is ignored`() = runTest {
        val stalled = stalledCapture(answerAfterMs = STALLED_RESULT_WAIT_MS + 1) { onResults(partialBundle("What time is it")) }
        advanceTimeBy(60_000)

        assertEquals(STALLED_RESULT_WAIT_MS, stalled.errors.single().first - stalled.askedAtMs!!)
        assertTrue(stalled.transcripts.isEmpty())
        assertEquals(1, stalled.stops)
    }

    @Test
    fun `#2944 a stall after a partial does not wait, so a call for help acts at once`() = runTest {
        val stalled = stalledCapture(VoiceCaptureMode.AlertCommand, beforeStall = { onPartialResults(partialBundle("Call 111")) })
        val spokenAtMs = currentTime
        advanceTimeBy(60_000)

        val (atMs, error) = stalled.errors.single()
        assertEquals(6_000L, atMs - spokenAtMs)
        assertEquals("Call 111", (error as VoiceInputEvent.Error).heardText)
    }

    @Test
    fun `#2944 a free-text answer does not take a late result, because finishing early can cut it off`() = runTest {
        val stalled = stalledCapture(VoiceCaptureMode.SlotReply, freeText = true) { onResults(partialBundle("Feed the")) }
        advanceTimeBy(60_000)

        assertTrue(stalled.transcripts.isEmpty())
        assertEquals(1, stalled.errors.size)
    }

    @Test
    fun `#2944 a request cancelled during the wait takes no late result into the next one`() = runTest {
        val first = stalledCapture { onResults(partialBundle("What time is it")) }
        advanceTimeBy(6_100)
        assertTrue(first.askedAtMs != null)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns mockk(relaxed = true)
        launch { controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false) }
        advanceTimeBy(1_000)

        assertTrue(first.transcripts.isEmpty())
        assertTrue(first.errors.isEmpty())
        advanceTimeBy(60_000)
    }

    @Test
    fun `#2865 a dictation partial then error 7 still reports no-match`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.Dictation, allowPlatformFallback = false)
        listener.captured.onPartialResults(partialBundle("Add flower"))
        listener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()

        assertEquals(1, events.count { it is VoiceInputEvent.Error })
        assertFalse(events.any { it is VoiceInputEvent.Transcript })
        collector.cancel()
    }

    @Test
    fun `#2865 a command partial then error 7 still reports no-match`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)
        listener.captured.onPartialResults(partialBundle("Add flower"))
        listener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()

        assertEquals(1, events.count { it is VoiceInputEvent.Error })
        assertFalse(events.any { it is VoiceInputEvent.Transcript })
        collector.cancel()
    }

    @Test
    fun `#2865 an alert command partial then error 7 still reports no-match`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = false)
        listener.captured.onPartialResults(partialBundle("Set a timer"))
        listener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()

        assertEquals(1, events.count { it is VoiceInputEvent.Error })
        assertFalse(events.any { it is VoiceInputEvent.Transcript })
        collector.cancel()
    }

    @Test
    fun `#2865 a command partial then a watchdog stall still reports the stall`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)
        listener.captured.onPartialResults(partialBundle("Add flower"))
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(1, events.count { it is VoiceInputEvent.Error })
        assertFalse(events.any { it is VoiceInputEvent.Transcript })
        collector.cancel()
    }

    @Test
    fun `#2865 a blank partial then error 7 still reports no-match`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.SlotReply, allowPlatformFallback = false)
        listener.captured.onPartialResults(partialBundle("   "))
        listener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()

        assertEquals(1, events.count { it is VoiceInputEvent.Error })
        assertFalse(events.any { it is VoiceInputEvent.Transcript })
        collector.cancel()
    }

    @Test
    fun `#2865 a final result still wins over an earlier partial`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { onDeviceRecognizer.setRecognitionListener(capture(listener)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.SlotReply, allowPlatformFallback = false)
        listener.captured.onPartialResults(partialBundle("Sarah"))
        listener.captured.onResults(partialBundle("Sarah Jones"))
        listener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()

        val final = events.filterIsInstance<VoiceInputEvent.Transcript>().single()
        assertEquals("Sarah Jones", final.text)
        assertFalse(final.fromPartial)
        assertFalse(events.any { it is VoiceInputEvent.Error })
        collector.cancel()
    }

    private fun partialBundle(text: String): Bundle = mockk<Bundle>(relaxed = true) {
        every { getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) } returns arrayListOf(text)
    }

    @Test
    fun `superseded offline startup timeout retires its current session as cancelled`() = runTest {
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        var wanted = true
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns recognizer
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val started = controller.startListening(
            VoiceCaptureMode.Command,
            allowPlatformFallback = false,
            isWanted = { wanted },
        ) as VoiceInputStartResult.Started
        wanted = false
        advanceTimeBy(ON_DEVICE_READY_TIMEOUT_NO_FALLBACK_MS)
        runCurrent()

        val stopped = events.filterIsInstance<VoiceInputEvent.ListeningStopped>()
        assertEquals(1, stopped.size)
        assertEquals(started.captureSessionId, stopped.single().captureSessionId)
        assertTrue(stopped.single().cancelled)
        assertTrue(events.none { it is VoiceInputEvent.Error })
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        collector.cancel()
    }
    @Test
    fun `separate logical starts receive distinct capture session identifiers`() = runTest {
        val firstRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val secondRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returnsMany
            listOf(firstRecognizer, secondRecognizer)

        val first = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true) as
            VoiceInputStartResult.Started
        val second = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true) as
            VoiceInputStartResult.Started

        assertTrue(first.captureSessionId > 0L)
        assertTrue(second.captureSessionId > first.captureSessionId)
    }

    @Test
    fun `native replacement retires the prior capture before a new admission fails`() = runTest {
        val firstRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val secondRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returnsMany
            listOf(firstRecognizer, secondRecognizer)
        every { secondRecognizer.startListening(any()) } throws IllegalStateException("replacement failed")
        val order = mutableListOf<String>()
        every { firstRecognizer.destroy() } answers { order += "first-destroy" }
        every { audioManager.abandonAudioFocus(null) } answers { order += "focus-abandon"; 0 }
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch {
            controller.events.collect {
                events += it
                if (it is VoiceInputEvent.ListeningStopped) order += "stopped"
            }
        }
        runCurrent()

        val first = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)
            as VoiceInputStartResult.Started
        val failed = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)
        runCurrent()

        assertInstanceOf(VoiceInputStartResult.Unavailable::class.java, failed)
        assertEquals(
            listOf(
                VoiceInputEvent.ListeningRequested(VoiceCaptureMode.Command, first.captureSessionId),
                VoiceInputEvent.ListeningRequested(VoiceCaptureMode.Command, first.captureSessionId + 1L),
                VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Command, first.captureSessionId),
                VoiceInputEvent.ListeningStopped(
                    VoiceCaptureMode.Command,
                    first.captureSessionId + 1L,
                    cancelled = true,
                ),
            ),
            events,
        )
        assertTrue(order.indexOf("first-destroy") < order.indexOf("stopped"))
        assertTrue(order.indexOf("focus-abandon") < order.indexOf("stopped"))
        collector.cancel()
    }

    @Test
    fun `startListening returns Unavailable when both on-device and platform recognizers throw`() = runTest {
        val onDeviceRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val platformRecognizer = mockk<SpeechRecognizer>(relaxed = true)

        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDeviceRecognizer
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platformRecognizer

        every { onDeviceRecognizer.startListening(any()) } throws RuntimeException("on-device unavailable")
        every { platformRecognizer.startListening(any()) } throws RuntimeException("platform unavailable")

        val result = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true)

        assertEquals(true, result is VoiceInputStartResult.Unavailable)
    }

    @Test
    fun `alert session survives the cue-to-command handoff and errors only at the extended budget`() = runTest {
        // #1433: the first wake-command attempt reaches readiness, plays the cue, and
        // then must still be listening when the command arrives (measured 7.4-9.0 s
        // after readiness on both devices).  The pre-fix 2.5 s budget expired the
        // first attempt before the command, forcing a retry session to become the
        // normal path.  This test pins the corrected budget: no error at the old
        // 2.5 s point, terminal error only at the extended alert budget.
        val platformRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platformRecognizer
        every { platformRecognizer.setRecognitionListener(capture(listener)) } just runs

        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val result = controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true) as
            VoiceInputStartResult.Started
        listener.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()
        assertTrue(
            events.any { it is VoiceInputEvent.ListeningStarted },
            "attempt must reach readiness",
        )

        advanceTimeBy(3_000)
        runCurrent()
        assertFalse(
            events.any { it is VoiceInputEvent.Error },
            "first attempt must still be listening at the old 2.5 s deadline",
        )

        advanceTimeBy(7_000)
        runCurrent()
        assertTrue(
            events.any { it is VoiceInputEvent.Error },
            "session must end at the extended alert budget",
        )
        assertTrue(
            events.filterIsInstance<VoiceInputEvent.Error>()
                .all { it.captureSessionId == result.captureSessionId },
            "the terminal error must belong to the same capture session",
        )
        collector.cancel()
    }

    @Test
    fun `alert session no-speech no-match refreshes the recognizer in place without erroring`() = runTest {
        // #1433: the platform recognizer's own ~5 s no-speech timeout fires
        // ERROR_NO_MATCH before the alert-session budget.  The controller must
        // refresh the recognizer in place (same capture session, no Error event,
        // no session-level retry) so the first wake session accepts the command.
        val firstRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val secondRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val firstListener = slot<RecognitionListener>()
        val secondListener = slot<RecognitionListener>()
        every { recognitionSupport.createPlatformSpeechRecognizer() } returnsMany
            listOf(firstRecognizer, secondRecognizer)
        every { firstRecognizer.setRecognitionListener(capture(firstListener)) } just runs
        every { secondRecognizer.setRecognitionListener(capture(secondListener)) } just runs

        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val result = controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true) as
            VoiceInputStartResult.Started
        val sessionId = result.captureSessionId
        firstListener.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()
        assertTrue(events.any { it is VoiceInputEvent.ListeningStarted })

        // Platform no-speech timeout: no Error must surface; the recognizer is
        // replaced in place (after the settle) and the same session keeps listening.
        firstListener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()
        assertFalse(
            events.any { it is VoiceInputEvent.Error },
            "no-speech no-match must not surface as an error",
        )
        verify(atLeast = 1) { firstRecognizer.destroy() }
        verify(exactly = 1) { recognitionSupport.createPlatformSpeechRecognizer() }

        // The in-place replacement starts after the settle and reaches readiness on
        // the SAME capture session.
        advanceTimeBy(300)
        runCurrent()
        verify(exactly = 2) { recognitionSupport.createPlatformSpeechRecognizer() }

        // The refreshed recognizer reaches readiness on the SAME capture session
        // and captures the command.
        secondListener.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        secondListener.captured.onResults(
            mockk<Bundle>(relaxed = true).apply {
                every { getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) } returns
                    arrayListOf("what time is it")
            },
        )
        runCurrent()
        val transcript = events.filterIsInstance<VoiceInputEvent.Transcript>().single()
        assertEquals(sessionId, transcript.captureSessionId)
        assertEquals("what time is it", transcript.text)
        collector.cancel()
    }

    @Test
    fun `alert session no-speech refresh budget is bounded and then surfaces the error`() = runTest {
        // #1433: a false wake must still terminate.  After the bounded in-place
        // refreshes are exhausted, the next platform no-speech no-match surfaces as
        // a genuine session error on the same capture session.
        val recognizers = (1..2).map { mockk<SpeechRecognizer>(relaxed = true) }
        val listeners = (1..2).map { slot<RecognitionListener>() }
        every { recognitionSupport.createPlatformSpeechRecognizer() } returnsMany recognizers
        listeners.forEachIndexed { i, slot ->
            every { recognizers[i].setRecognitionListener(capture(slot)) } just runs
        }

        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val result = controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true) as
            VoiceInputStartResult.Started
        val sessionId = result.captureSessionId

        // One in-place refresh extends the window.
        listeners[0].captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()
        listeners[0].captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertFalse(events.any { it is VoiceInputEvent.Error })

        // The second recognizer reaches readiness, then its no-speech no-match is
        // past the refresh budget and surfaces as an error on the same session.
        listeners[1].captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()
        listeners[1].captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()
        val error = events.filterIsInstance<VoiceInputEvent.Error>().single()
        assertEquals(sessionId, error.captureSessionId)
        verify(exactly = 2) { recognitionSupport.createPlatformSpeechRecognizer() }
        collector.cancel()
    }

    @Test
    fun `a blank native result emits the shared silence message (#2712)`() = runTest {
        // #2712: the native recognizer reports a blank result as an Error. It must carry the shared silence
        // constant so the lock-screen answer overlay re-asks once instead of cancelling the hold.
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns recognizer
        every { recognizer.setRecognitionListener(capture(listener)) } just runs

        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val result = controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true) as
            VoiceInputStartResult.Started
        val sessionId = result.captureSessionId
        listener.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()
        listener.captured.onResults(
            mockk<Bundle>(relaxed = true).apply {
                every { getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) } returns arrayListOf("   ")
            },
        )
        runCurrent()

        val error = events.filterIsInstance<VoiceInputEvent.Error>().single()
        assertEquals(sessionId, error.captureSessionId)
        assertEquals(SILENCE_MESSAGE_NATIVE_BLANK_RESULT, error.message)
        assertTrue(
            SILENCE_MESSAGES.contains(error.message),
            "a blank native result is silence the lock-screen overlay must re-ask on",
        )
        collector.cancel()
    }

    @Test
    fun `a native no-match surfaces the shared silence message (#2712)`() = runTest {
        // #2712: ERROR_NO_MATCH on a command session is not the in-place-refresh case, so it surfaces as an
        // error. It must carry the shared silence constant, not a copied string.
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns recognizer
        every { recognizer.setRecognitionListener(capture(listener)) } just runs

        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)
        listener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()

        val error = events.filterIsInstance<VoiceInputEvent.Error>().single()
        assertEquals(SILENCE_MESSAGE_NATIVE_NO_MATCH, error.message)
        assertTrue(
            SILENCE_MESSAGES.contains(error.message),
            "a native no-match is silence the lock-screen overlay must re-ask on",
        )
        collector.cancel()
    }

    @Test
    fun `refreshed alert recognizer no-speech window is bounded by the shorter budget`() = runTest {
        // #1433: the platform's second no-speech timeout is not guaranteed, so the
        // refreshed recognizer's own watchdog must end a silent session within the
        // shorter refreshed budget (5 s) — keeping the whole session (original +
        // refresh) inside the acoustic runner's 15 s terminal window.
        val recognizers = (1..2).map { mockk<SpeechRecognizer>(relaxed = true) }
        val listeners = (1..2).map { slot<RecognitionListener>() }
        every { recognitionSupport.createPlatformSpeechRecognizer() } returnsMany recognizers
        listeners.forEachIndexed { i, slot ->
            every { recognizers[i].setRecognitionListener(capture(slot)) } just runs
        }

        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true)
        listeners[0].captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()
        listeners[0].captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        listeners[1].captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()

        // No platform no-match arrives; the refreshed watchdog must still end the
        // silent session inside the shorter budget.
        advanceTimeBy(4_900)
        runCurrent()
        assertFalse(events.any { it is VoiceInputEvent.Error })
        advanceTimeBy(500)
        runCurrent()
        assertTrue(events.any { it is VoiceInputEvent.Error }, "refreshed session must end at the shorter budget")
        collector.cancel()
    }

    @Test
    fun `refreshed watchdog exhaustion emits the exhausted category and stops the session`() = runTest {
        // #1433 (review 4836608504 finding 1): the refreshed recognizer's own
        // no-speech watchdog expiry must be classified as NO_SPEECH_WINDOW_EXHAUSTED
        // (alert command, refreshed recognizer, no speech, no partials) so the wake
        // session skips attempt 2, with exactly one error + one stopped event and
        // normal cleanup.
        val recognizers = (1..2).map { mockk<SpeechRecognizer>(relaxed = true) }
        val listeners = (1..2).map { slot<RecognitionListener>() }
        every { recognitionSupport.createPlatformSpeechRecognizer() } returnsMany recognizers
        listeners.forEachIndexed { i, slot ->
            every { recognizers[i].setRecognitionListener(capture(slot)) } just runs
        }

        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        val result = controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true) as
            VoiceInputStartResult.Started
        val sessionId = result.captureSessionId
        listeners[0].captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()
        listeners[0].captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        listeners[1].captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()

        advanceTimeBy(4_900)
        runCurrent()
        assertFalse(events.any { it is VoiceInputEvent.Error })
        advanceTimeBy(500)
        runCurrent()

        val errors = events.filterIsInstance<VoiceInputEvent.Error>()
        assertEquals(1, errors.size, "exactly one terminal error")
        assertEquals(NO_SPEECH_WINDOW_EXHAUSTED, errors.single().category)
        assertEquals(sessionId, errors.single().captureSessionId)
        assertEquals(1, events.filterIsInstance<VoiceInputEvent.ListeningStopped>().size)
        assertEquals(sessionId, events.filterIsInstance<VoiceInputEvent.ListeningStopped>().single().captureSessionId)
        verify(atLeast = 1) { recognizers[1].destroy() }
        collector.cancel()
    }

    @Test
    fun `refresh recognizer creation throwing emits one error and one stopped event and clears the session`() = runTest {
        // #1433 (review 4836608504 finding 2): a refresh-start failure for the
        // still-active session must not strand it — one error (NOT the exhausted
        // category), one stopped event, recognizer/audio-focus cleanup, and the
        // exception must not escape the scheduler.
        val firstRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val firstListener = slot<RecognitionListener>()
        var createCalls = 0
        every { recognitionSupport.createPlatformSpeechRecognizer() } answers {
            createCalls++
            if (createCalls == 1) {
                firstRecognizer
            } else {
                throw RuntimeException("platform recognizer creation failed")
            }
        }
        every { firstRecognizer.setRecognitionListener(capture(firstListener)) } just runs

        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true)
        firstListener.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()
        firstListener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()

        val errors = events.filterIsInstance<VoiceInputEvent.Error>()
        assertEquals(1, errors.size)
        assertEquals(null, errors.single().category, "startup failure must not be labelled exhausted")
        assertEquals(1, events.filterIsInstance<VoiceInputEvent.ListeningStopped>().size)
        verify(atLeast = 1) { firstRecognizer.destroy() }
        // JVM unit tests run below API 26, so audio focus release uses the
        // deprecated abandonAudioFocus(null) path.
        verify(atLeast = 1) { audioManager.abandonAudioFocus(null) }
        collector.cancel()
    }

    @Test
    fun `refresh startListening throwing cleans up the partial recognizer`() = runTest {
        // #1433 (review 4836608504 finding 2): if startListening() throws after the
        // replacement recognizer was created, the partial recognizer is destroyed and
        // exactly one terminal error + stopped event are emitted.
        val firstRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val secondRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val firstListener = slot<RecognitionListener>()
        val secondListener = slot<RecognitionListener>()
        every { recognitionSupport.createPlatformSpeechRecognizer() } returnsMany
            listOf(firstRecognizer, secondRecognizer)
        every { firstRecognizer.setRecognitionListener(capture(firstListener)) } just runs
        every { secondRecognizer.setRecognitionListener(capture(secondListener)) } just runs
        every { secondRecognizer.startListening(any()) } throws RuntimeException("start failed")

        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true)
        firstListener.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()
        firstListener.captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()

        val errors = events.filterIsInstance<VoiceInputEvent.Error>()
        assertEquals(1, errors.size)
        assertEquals(1, events.filterIsInstance<VoiceInputEvent.ListeningStopped>().size)
        verify(atLeast = 1) { secondRecognizer.destroy() }
        collector.cancel()
    }

    /**
     * #3017: an alert capture on the platform recognizer. Its first recognizer has been ready and heard nothing until
     * the platform gave up; [restartReady] brings the replacement to readiness.
     */
    private inner class SilentRestart(private val scope: TestScope) {
        val recognizers = (1..2).map { mockk<SpeechRecognizer>(relaxed = true) }
        private val listeners = (1..2).map { slot<RecognitionListener>() }
        val second: RecognitionListener get() = listeners[1].captured
        val events = mutableListOf<VoiceInputEvent>()
        val restartCues get() = events.filterIsInstance<VoiceInputEvent.ListeningStarted>().filter { it.afterSilenceRestart }
        var sessionId = 0L

        init {
            every { recognitionSupport.createPlatformSpeechRecognizer() } returnsMany recognizers
            listeners.forEachIndexed { i, slot -> every { recognizers[i].setRecognitionListener(capture(slot)) } just runs }
            scope.backgroundScope.launch { controller.events.collect { events += it } }
        }

        suspend fun silenceEndsFirst() {
            scope.runCurrent()
            sessionId = (
                controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true) as
                    VoiceInputStartResult.Started
                ).captureSessionId
            listeners[0].captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
            listeners[0].captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
            scope.runCurrent()
        }

        suspend fun restartReady() {
            silenceEndsFirst()
            scope.advanceTimeBy(300)
            scope.runCurrent()
            second.onReadyForSpeech(mockk<Bundle>(relaxed = true))
            scope.runCurrent()
        }

        fun advance(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }
    }

    @Test
    fun `a restart after silence reports readiness again exactly once and then takes the command (#3017)`() = runTest {
        val run = SilentRestart(this)
        run.restartReady()

        run.advance(RESTART_CUE_HOLD_MS - 1)
        assertEquals(0, run.restartCues.size, "the user may still turn out to be speaking")
        run.advance(1)
        assertEquals(
            listOf(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, run.sessionId, afterSilenceRestart = true)),
            run.restartCues,
        )

        run.advance(1_000)
        run.second.onBeginningOfSpeech()
        run.second.onResults(
            mockk<Bundle>(relaxed = true).apply {
                every { getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) } returns arrayListOf("what time is it")
            },
        )
        run.advance(10_000)

        assertEquals("what time is it", run.events.filterIsInstance<VoiceInputEvent.Transcript>().single().text)
        assertEquals(1, run.restartCues.size, "one cue per restart")
        assertEquals(2, run.events.count { it is VoiceInputEvent.ListeningStarted }, "the first readiness and the restart")
    }

    @Test
    fun `speech that began during the restart gets no cue over it (#3017)`() = runTest {
        val run = SilentRestart(this)
        run.restartReady()
        // Measured on the S23U: speech already under way is reported 269 ms after the restarted recognizer is ready.
        run.advance(269)
        run.second.onBeginningOfSpeech()
        run.advance(2_000)

        assertTrue(run.events.any { it is VoiceInputEvent.SpeechDetected })
        assertEquals(emptyList<VoiceInputEvent>(), run.restartCues)
    }

    @Test
    fun `a partial during the hold counts as speech and gets no cue (#3017)`() = runTest {
        val run = SilentRestart(this)
        run.restartReady()
        run.second.onPartialResults(
            mockk<Bundle>(relaxed = true).apply {
                every { getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) } returns arrayListOf("what")
            },
        )
        run.advance(2_000)

        assertEquals(emptyList<VoiceInputEvent>(), run.restartCues)
    }

    @Test
    fun `cancel after the restarted recognizer is ready plays no cue and releases the microphone (#3017)`() = runTest {
        val run = SilentRestart(this)
        run.restartReady()
        run.advance(100)
        controller.cancelListeningForSession(run.sessionId)
        run.advance(2_000)

        assertEquals(emptyList<VoiceInputEvent>(), run.restartCues)
        verify(exactly = 1) { run.recognizers[1].destroy() }
        assertEquals(1, run.events.count { it is VoiceInputEvent.ListeningStopped })
    }

    @Test
    fun `a replacement recognizer for another reason than silence reports no second readiness (#3017)`() = runTest {
        // The on-device service disconnects after it was ready; the platform recognizer takes over the capture.
        val onDevice = mockk<SpeechRecognizer>(relaxed = true)
        val platform = mockk<SpeechRecognizer>(relaxed = true)
        val first = slot<RecognitionListener>()
        val second = slot<RecognitionListener>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDevice
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platform
        every { onDevice.setRecognitionListener(capture(first)) } just runs
        every { platform.setRecognitionListener(capture(second)) } just runs
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true)
        first.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        first.captured.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        second.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        advanceTimeBy(2_000)
        runCurrent()

        assertEquals(1, events.count { it is VoiceInputEvent.ListeningStarted })
        collector.cancel()
    }

    @Test
    fun `replacement ready emits the first readiness when the original never became ready`() = runTest {
        // #1433 (review 4836608504 finding 3): suppressing duplicates must not
        // suppress the FIRST readiness — a replacement recognizer that becomes ready
        // when the original failed before readiness still emits it.
        val recognizers = (1..2).map { mockk<SpeechRecognizer>(relaxed = true) }
        val listeners = (1..2).map { slot<RecognitionListener>() }
        every { recognitionSupport.createPlatformSpeechRecognizer() } returnsMany recognizers
        listeners.forEachIndexed { i, slot ->
            every { recognizers[i].setRecognitionListener(capture(slot)) } just runs
        }

        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true)
        // The original recognizer errors with no-speech before ever becoming ready.
        listeners[0].captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        listeners[1].captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()

        val ready = events.filterIsInstance<VoiceInputEvent.ListeningStarted>()
        assertEquals(1, ready.size)
        collector.cancel()
    }

    @Test
    fun `pending refresh is cancelled by stopListening and stale refresh cannot start after a new session`() = runTest {
        // #1433 (review 4836608504 finding 2): the pending refresh job is cancelled
        // by stopListening, and a stale refresh can never start for a replaced session.
        val recognizers = (1..3).map { mockk<SpeechRecognizer>(relaxed = true) }
        val listeners = (1..3).map { slot<RecognitionListener>() }
        every { recognitionSupport.createPlatformSpeechRecognizer() } returnsMany recognizers
        listeners.forEachIndexed { i, slot ->
            every { recognizers[i].setRecognitionListener(capture(slot)) } just runs
        }
        val collector = launch { controller.events.collect { } }
        runCurrent()

        // Session 1: ready, then a no-match schedules an in-place refresh.
        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true)
        listeners[0].captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        listeners[0].captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()

        // stopListening() cancels the pending refresh.
        controller.stopListening()
        advanceTimeBy(300)
        runCurrent()
        verify(exactly = 1) { recognitionSupport.createPlatformSpeechRecognizer() }

        // Session 2 replaces session 1 while another refresh is pending; the stale
        // refresh must not create a recognizer for the old session.
        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true)
        listeners[1].captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        listeners[1].captured.onError(SpeechRecognizer.ERROR_NO_MATCH)
        runCurrent()
        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        verify(exactly = 3) { recognitionSupport.createPlatformSpeechRecognizer() }
        collector.cancel()
    }

    @Test
    fun `alert session errors other than no-speech no-match still surface`() = runTest {
        val platformRecognizer = mockk<SpeechRecognizer>(relaxed = true)
        val listener = slot<RecognitionListener>()
        every { recognitionSupport.createPlatformSpeechRecognizer() } returns platformRecognizer
        every { platformRecognizer.setRecognitionListener(capture(listener)) } just runs

        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true)
        listener.captured.onReadyForSpeech(mockk<Bundle>(relaxed = true))
        runCurrent()

        listener.captured.onError(SpeechRecognizer.ERROR_AUDIO)
        runCurrent()

        assertTrue(events.any { it is VoiceInputEvent.Error })
        assertEquals(1, events.filterIsInstance<VoiceInputEvent.Error>().size)
        collector.cancel()
    }

    @Test
    fun `native start announces ListeningRequested before the recognizer is created`() = runTest {
        // #2027: the wake-word detector must release the mic before the recognizer is built, because
        // readiness cannot come while another capture holds the microphone.
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        val events = mutableListOf<VoiceInputEvent>()
        val eventsSeenAtCreate = mutableListOf<List<VoiceInputEvent>>()
        every { recognitionSupport.createPlatformSpeechRecognizer() } answers {
            eventsSeenAtCreate += events.toList()
            recognizer
        }
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { events += it } }
        runCurrent()

        val result = controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true) as
            VoiceInputStartResult.Started

        val announced = eventsSeenAtCreate.single().single()
        assertEquals(VoiceInputEvent.ListeningRequested(VoiceCaptureMode.AlertCommand, result.captureSessionId), announced)
        collector.cancel()
    }

    @Test
    fun `a start that throws before readiness ends with ListeningStopped so the wake detector re-arms`() = runTest {
        // #2027: ListeningRequested was announced, so the failed start must close it with ListeningStopped;
        // otherwise the wake detector stays released for the rest of the process.
        every { recognitionSupport.createPlatformSpeechRecognizer() } throws IllegalStateException("no recognizer")
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { events += it } }
        runCurrent()

        val result = controller.startListening(VoiceCaptureMode.AlertCommand, allowPlatformFallback = true)

        assertEquals(true, result is VoiceInputStartResult.Unavailable)
        assertEquals(2, events.size)
        assertTrue(events[0] is VoiceInputEvent.ListeningRequested)
        assertTrue(events[1] is VoiceInputEvent.ListeningStopped)
        assertEquals(events[0].captureSessionId, events[1].captureSessionId)
        collector.cancel()
    }

    @Test
    fun `without platform fallback the announcement precedes the recognizer and the not-ready end closes it once`() = runTest {
        // #2027 device path: on-device only. The wake detector must hear ListeningRequested before the
        // recognizer exists, and the not-ready end must close the announced session with one ListeningStopped.
        val recognizer = mockk<SpeechRecognizer>(relaxed = true)
        val events = mutableListOf<VoiceInputEvent>()
        val eventsSeenAtCreate = mutableListOf<List<VoiceInputEvent>>()
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } answers {
            eventsSeenAtCreate += events.toList()
            recognizer
        }
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { events += it } }
        runCurrent()

        val started = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)
            as VoiceInputStartResult.Started
        assertEquals(
            listOf<VoiceInputEvent>(VoiceInputEvent.ListeningRequested(VoiceCaptureMode.Command, started.captureSessionId)),
            eventsSeenAtCreate.single(),
        )

        advanceTimeBy(ON_DEVICE_READY_TIMEOUT_NO_FALLBACK_MS + 100)
        runCurrent()

        assertEquals(1, events.count { it is VoiceInputEvent.ListeningStopped })
        assertTrue(events.last() is VoiceInputEvent.ListeningStopped)
        assertEquals(NATIVE_NOT_READY, events.filterIsInstance<VoiceInputEvent.Error>().single().category)
        verify(exactly = 0) { recognitionSupport.createPlatformSpeechRecognizer() }
        collector.cancel()
    }

    @Test
    fun `a failed platform retry after the startup timeout ends the session with one ListeningStopped`() = runTest {
        // #2027: the retry re-announces, then throws. Nothing else would close the announcement.
        val onDevice = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns onDevice
        every { recognitionSupport.createPlatformSpeechRecognizer() } throws IllegalStateException("no platform recognizer")
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = true)
        advanceTimeBy(2_000L)
        runCurrent()

        verify(exactly = 1) { recognitionSupport.createPlatformSpeechRecognizer() }
        assertEquals(1, events.count { it is VoiceInputEvent.ListeningStopped })
        assertTrue(events.last() is VoiceInputEvent.ListeningStopped)
        assertTrue(events.filterIsInstance<VoiceInputEvent.Error>().isNotEmpty())
        collector.cancel()
    }

    @Test
    fun `a replacement blocked before it announces closes the session it replaced`() = runTest {
        // Double-tap during the not-ready window: the second start is blocked, so nothing else closes session 1.
        val first = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returns first
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { events += it } }
        runCurrent()
        val firstStart = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)
            as VoiceInputStartResult.Started

        val blocked = createRecognitionAvailability(
            isRecognitionAvailable = false,
            isOnDeviceRecognitionAvailable = false,
            languageTag = "en-AU",
            languageDisplayName = "English (Australia)",
            localeStatus = AndroidNativeRecognitionLocaleStatus.Ready,
        )
        every { recognitionSupport.getCaptureAvailability() } returns blocked
        coEvery { recognitionSupport.getAvailability() } returns blocked
        val second = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)

        assertInstanceOf(VoiceInputStartResult.Unavailable::class.java, second)
        val lifecycle = events.filter { it is VoiceInputEvent.ListeningRequested || it is VoiceInputEvent.ListeningStopped }
        assertEquals(
            listOf<VoiceInputEvent>(
                VoiceInputEvent.ListeningRequested(VoiceCaptureMode.Command, firstStart.captureSessionId),
                VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Command, firstStart.captureSessionId),
            ),
            lifecycle,
        )
        collector.cancel()
    }

    @Test
    fun `a replacement that starts does not close the session it replaced, so the wake yield carries over`() = runTest {
        val first = mockk<SpeechRecognizer>(relaxed = true)
        val second = mockk<SpeechRecognizer>(relaxed = true)
        every { recognitionSupport.createOnDeviceSpeechRecognizer() } returnsMany listOf(first, second)
        val events = mutableListOf<VoiceInputEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.collect { events += it } }
        runCurrent()

        controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)
        val replacement = controller.startListening(VoiceCaptureMode.Command, allowPlatformFallback = false)
            as VoiceInputStartResult.Started

        assertTrue(events.none { it is VoiceInputEvent.ListeningStopped })
        assertEquals(replacement.captureSessionId, events.filterIsInstance<VoiceInputEvent.ListeningRequested>().last().captureSessionId)
        collector.cancel()
    }
}
