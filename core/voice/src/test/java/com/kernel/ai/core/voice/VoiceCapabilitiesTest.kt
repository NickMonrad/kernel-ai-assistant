package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VoiceCapabilitiesTest {

    private val full = VoiceCapabilities(
        platformRecognizerPresent = true,
        onDeviceRecognitionAvailable = true,
    )

    @Test
    fun `fully capable device with online off warns about stall risk`() {
        assertEquals(
            AndroidNativeWarning.OnlineOff,
            androidNativeWarning(full, localeReady = true, onlineAllowed = false),
        )
    }

    @Test
    fun `fully capable device with online on has no warning`() {
        assertNull(androidNativeWarning(full, localeReady = true, onlineAllowed = true))
    }

    @Test
    fun `missing recognition service outranks every other reason`() {
        val none = full.copy(platformRecognizerPresent = false, onDeviceRecognitionAvailable = false)
        assertEquals(
            AndroidNativeWarning.NoRecognitionService,
            androidNativeWarning(none, localeReady = false, onlineAllowed = false),
        )
    }

    @Test
    fun `no on-device recognizer outranks language pack and online`() {
        val noOnDevice = full.copy(onDeviceRecognitionAvailable = false)
        assertEquals(
            AndroidNativeWarning.NoOnDeviceRecognizer,
            androidNativeWarning(noOnDevice, localeReady = false, onlineAllowed = false),
        )
    }

    @Test
    fun `missing language pack outranks online off`() {
        assertEquals(
            AndroidNativeWarning.LanguagePackMissing,
            androidNativeWarning(full, localeReady = false, onlineAllowed = false),
        )
    }

    @Test
    fun `unknown locale is not a missing language pack (#2086)`() {
        assertTrue(AndroidNativeRecognitionLocaleStatus.Unknown.isLocaleReadyForWarning())
        assertNull(androidNativeWarning(full, localeReady = AndroidNativeRecognitionLocaleStatus.Unknown.isLocaleReadyForWarning(), onlineAllowed = true))
    }

    @Test
    fun `unknown locale with online recognition off still warns about stall risk (#2086)`() {
        assertEquals(
            AndroidNativeWarning.OnlineOff,
            androidNativeWarning(full, localeReady = AndroidNativeRecognitionLocaleStatus.Unknown.isLocaleReadyForWarning(), onlineAllowed = false),
        )
    }

    @Test
    fun `ready and unknown locales pass the locale check, not-supported and unavailable fail it (#2086)`() {
        assertTrue(AndroidNativeRecognitionLocaleStatus.Ready.isLocaleReadyForWarning())
        assertFalse(AndroidNativeRecognitionLocaleStatus.NotSupported.isLocaleReadyForWarning())
        assertFalse(AndroidNativeRecognitionLocaleStatus.Unavailable.isLocaleReadyForWarning())
    }

    @Test
    fun `not-supported locale keeps the language pack warning`() {
        assertEquals(
            AndroidNativeWarning.LanguagePackMissing,
            androidNativeWarning(full, localeReady = AndroidNativeRecognitionLocaleStatus.NotSupported.isLocaleReadyForWarning(), onlineAllowed = true),
        )
    }

    @Test
    fun `native hand-off is allowed only for not-ready and stalled categories before speech`() {
        assertTrue(isAsr4allHandoffEligible(NATIVE_NOT_READY, hadSpeechProgress = false))
        assertTrue(isAsr4allHandoffEligible(NATIVE_STALLED, hadSpeechProgress = false))
        assertFalse(isAsr4allHandoffEligible(PLATFORM_NOT_READY, hadSpeechProgress = false))
    }

    @Test
    fun `recognizer-reported errors are never handed off`() {
        assertFalse(isAsr4allHandoffEligible(null, hadSpeechProgress = false))
        assertFalse(isAsr4allHandoffEligible(NO_SPEECH_WINDOW_EXHAUSTED, hadSpeechProgress = false))
    }

    @Test
    fun `no pre-speech hand-off once speech progress was seen`() {
        assertFalse(isAsr4allHandoffEligible(NATIVE_STALLED, hadSpeechProgress = true))
    }

    // #2944 owner decision (22 Dec): a stall after speech also hands off to the offline model when it is ready.
    @Test
    fun `a stall after speech is handed off by its own rule, not the pre-speech rule (#2944)`() {
        assertFalse(isAsr4allHandoffEligible(NATIVE_STALLED_AFTER_SPEECH, hadSpeechProgress = true))
        assertFalse(isAsr4allHandoffEligible(NATIVE_STALLED_AFTER_SPEECH, hadSpeechProgress = false))
        assertTrue(isAsr4allStallAfterSpeechEligible(NATIVE_STALLED_AFTER_SPEECH))
    }

    @Test
    fun `only the after-speech stall category uses the after-speech rule (#2944)`() {
        assertFalse(isAsr4allStallAfterSpeechEligible(NATIVE_STALLED))
        assertFalse(isAsr4allStallAfterSpeechEligible(NATIVE_NOT_READY))
        assertFalse(isAsr4allStallAfterSpeechEligible(null))
        assertFalse(isAsr4allStallAfterSpeechEligible(NO_SPEECH_WINDOW_EXHAUSTED))
    }
}
