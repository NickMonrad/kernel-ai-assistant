package com.kernel.ai.core.voice

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.voice.kokoro.KokoroVoice
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val TAG = "KernelAI"
private val Context.voiceOutputPrefsDataStore by preferencesDataStore(name = "voice_output_preferences")

@Singleton
class VoiceOutputPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
    private val hardwareProfileDetector: HardwareProfileDetector,
) {
    private val isReleaseBuild: Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0
    private val inflectReleaseEligible: Boolean =
        InflectMicroModelSpec.isReleaseEligible()
    private val defaultEngine: VoiceOutputEngine =
        VoiceOutputEngine.defaultForTier(hardwareProfileDetector.profile.tier)

    private val spokenResponsesEnabledKey =
        booleanPreferencesKey("quick_actions_spoken_responses_enabled")
    private val selectedEngineKey = stringPreferencesKey("selected_voice_output_engine")
    private val selectedSherpaVoiceKey = stringPreferencesKey("selected_sherpa_piper_voice")
    private val selectedKokoroVoiceKey = stringPreferencesKey("selected_kokoro_voice")
    private val sherpaSpeedKey = floatPreferencesKey("sherpa_speed")
    private val kokoroSpeechSpeedKey = floatPreferencesKey("kokoro_speech_speed")
    private val voicePitchKey = floatPreferencesKey("voice_pitch")
    private val voiceGainKey = floatPreferencesKey("voice_gain")
    private val autoSpeakKey = booleanPreferencesKey("voice_auto_speak")
    private val maxSpokenSentencesKey = intPreferencesKey("voice_max_spoken_sentences")
    private val activeSpeakerIdKey = intPreferencesKey("voice_active_speaker_id")
    private val placeDidYouMeanKey = booleanPreferencesKey("place_did_you_mean_enabled")
    private val pendingKokoroCheckKey = booleanPreferencesKey("pending_kokoro_check")
    private val pendingInflectCheckKey = booleanPreferencesKey("pending_inflect_check")
    private val kokoroSpeedPassKey = stringPreferencesKey("kokoro_speed_pass")
    private val inflectSpeedPassKey = stringPreferencesKey("inflect_speed_pass")
    private val sherpaSpeedGateKey = stringPreferencesKey("sherpa_speed_gate_result")
    private val sherpaSpeedGateCandidateKey = stringPreferencesKey("sherpa_speed_gate_candidate")
    private val sherpaGateMediumRequestedKey = booleanPreferencesKey("sherpa_gate_medium_requested")
    private val sherpaGateMediumSuppressedKey = booleanPreferencesKey("sherpa_gate_medium_suppressed")

    val spokenResponsesEnabled: Flow<Boolean> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[spokenResponsesEnabledKey] ?: true }
        .distinctUntilChanged()

    /** #2079 experimental: ask "Did you mean <place>?" for near-miss NZ place names. Off by default. */
    val placeDidYouMeanEnabled: Flow<Boolean> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[placeDidYouMeanKey] ?: false }

    suspend fun setPlaceDidYouMeanEnabled(enabled: Boolean) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[placeDidYouMeanKey] = enabled
        }
    }

    val selectedEngine: Flow<VoiceOutputEngine> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs ->
            VoiceOutputEngine.resolveForBuild(
                value = prefs[selectedEngineKey],
                isRelease = isReleaseBuild,
                inflectEligible = inflectReleaseEligible,
                default = defaultEngine,
            )
        }

    /** True once an output engine has been stored, by the user or an earlier build (#1868). */
    suspend fun hasStoredEngine(): Boolean =
        context.voiceOutputPrefsDataStore.data.first()[selectedEngineKey] != null

    val selectedSherpaVoice: Flow<SherpaPiperVoice> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs ->
            sherpaVoiceFor(
                explicit = storedExplicitSherpaVoice(prefs),
                decision = storedSherpaSpeedGateResult(prefs),
                mediumDownloaded = SHERPA_SLOW_DEFAULT_VOICE.isDownloaded(context),
                isReleaseBuild = isReleaseBuild,
                applyDecision = SHERPA_SPEED_GATE_APPLY_DECISION,
            )
        }

    val selectedKokoroVoice: Flow<KokoroVoice> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> KokoroVoice.fromStorage(prefs[selectedKokoroVoiceKey]) }

    val sherpaSpeed: Flow<Float> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> (prefs[sherpaSpeedKey] ?: 0.85f).coerceIn(0.5f, 1.5f) }

    /** Speech speed for Kokoro and Inflect Micro (#2509). Separate from [sherpaSpeed]: Kokoro's natural rate is 1.0. */
    val kokoroSpeechSpeed: Flow<Float> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> resolveKokoroSpeed(prefs[kokoroSpeechSpeedKey]) }

    suspend fun setSpokenResponsesEnabled(enabled: Boolean) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[spokenResponsesEnabledKey] = enabled
        }
    }

    suspend fun setSelectedEngine(engine: VoiceOutputEngine) {
        val effectiveEngine = VoiceOutputEngine.resolveForBuild(
            value = engine.name,
            isRelease = isReleaseBuild,
            inflectEligible = inflectReleaseEligible,
            default = defaultEngine,
        )
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[selectedEngineKey] = effectiveEngine.name
        }
    }

    /** The user's explicit Sherpa voice choice, release-mapped; null until the user picks one (#2267). */
    suspend fun explicitSherpaVoice(): SherpaPiperVoice? =
        context.voiceOutputPrefsDataStore.data.first().let(::storedExplicitSherpaVoice)

    /** The speed gate decision for this app version, or null when none is stored for it (#2267). */
    suspend fun sherpaSpeedGateResult(): SherpaSpeedGateResult? =
        context.voiceOutputPrefsDataStore.data.first().let(::storedSherpaSpeedGateResult)

    suspend fun setSherpaSpeedGateResult(result: SherpaSpeedGateResult) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[sherpaSpeedGateKey] = result.toStorage()
        }
    }

    /** The speed gate's pending slow measurement for this app version, held until a second one confirms it (#2267). */
    suspend fun sherpaSpeedGateCandidate(): SherpaSpeedGateResult? =
        context.voiceOutputPrefsDataStore.data.first().let { prefs ->
            SherpaSpeedGateResult.fromStorage(prefs[sherpaSpeedGateCandidateKey])
        }

    /** Stores or, with null, clears the speed gate's pending slow measurement (#2267). */
    suspend fun setSherpaSpeedGateCandidate(result: SherpaSpeedGateResult?) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            if (result == null) prefs.remove(sherpaSpeedGateCandidateKey) else prefs[sherpaSpeedGateCandidateKey] = result.toStorage()
        }
    }

    /** True once the user deleted the medium pack the speed gate had requested; the gate then stops requesting it (#2370). */
    suspend fun isMediumDownloadSuppressed(): Boolean =
        context.voiceOutputPrefsDataStore.data.first()[sherpaGateMediumSuppressedKey] == true

    /** Records that the speed gate asked for the medium pack, so a later user delete suppresses further requests (#2370). */
    suspend fun recordMediumDownloadRequested() {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[sherpaGateMediumRequestedKey] = true
        }
    }

    /**
     * Called when the user removes a voice pack, by deleting it or cancelling its download. Removing the medium pack the gate
     * requested suppresses the gate's future requests for it, so a removed pack does not return on the next launch (#2370).
     */
    suspend fun recordVoicePackRemovedByUser(voice: SherpaPiperVoice) {
        if (voice != SHERPA_SLOW_DEFAULT_VOICE) return
        context.voiceOutputPrefsDataStore.edit { prefs ->
            if (prefs[sherpaGateMediumRequestedKey] == true) prefs[sherpaGateMediumSuppressedKey] = true
        }
    }

    private fun storedExplicitSherpaVoice(prefs: Preferences): SherpaPiperVoice? =
        prefs[selectedSherpaVoiceKey]?.let { resolveReleaseBuildVoice(SherpaPiperVoice.fromStorage(it), isReleaseBuild) }

    private fun storedSherpaSpeedGateResult(prefs: Preferences): SherpaSpeedGateResult? =
        SherpaSpeedGateResult.fromStorage(prefs[sherpaSpeedGateKey])?.takeIf {
            it.versionCode == appVersionCode && it.packStamp == SHERPA_SPEED_GATE_VOICE.installStamp(context)
        }

    private val appVersionCode: Long by lazy {
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
    }

    suspend fun setSelectedSherpaVoice(voice: SherpaPiperVoice) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[selectedSherpaVoiceKey] = voice.name
        }
    }

    suspend fun setSelectedKokoroVoice(voice: KokoroVoice) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[selectedKokoroVoiceKey] = voice.name
        }
    }

    /** Set when Kokoro is picked in setup: the once-only speed check runs when the pack and chat model are ready (#2173). */
    val pendingKokoroCheck: Flow<Boolean> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[pendingKokoroCheckKey] ?: false }

    suspend fun setPendingKokoroCheck(pending: Boolean) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[pendingKokoroCheckKey] = pending
        }
    }

    /** The last Kokoro speed-check pass, keyed by app version, pack version and threshold; null when the last check did not pass (#2174). */
    val kokoroSpeedPass: Flow<String?> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[kokoroSpeedPassKey] }

    suspend fun setKokoroSpeedPass(key: String?) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            if (key == null) prefs.remove(kokoroSpeedPassKey) else prefs[kokoroSpeedPassKey] = key
        }
    }

    /** The last Inflect speed-check pass (#2494), keyed like the Kokoro pass; null until a check on this build passes. */
    val inflectSpeedPass: Flow<String?> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[inflectSpeedPassKey] }

    suspend fun setInflectSpeedPass(key: String?) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            if (key == null) prefs.remove(inflectSpeedPassKey) else prefs[inflectSpeedPassKey] = key
        }
    }

    suspend fun setSherpaSpeed(speed: Float) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[sherpaSpeedKey] = speed.coerceIn(0.5f, 1.5f)
        }
    }

    suspend fun setKokoroSpeechSpeed(speed: Float) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[kokoroSpeechSpeedKey] = resolveKokoroSpeed(speed)
        }
    }

    val voicePitch: Flow<Float> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> (prefs[voicePitchKey] ?: 1.0f).coerceIn(0.5f, 2.0f) }

    val autoSpeak: Flow<Boolean> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[autoSpeakKey] ?: true }

    val maxSpokenSentences: Flow<Int> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> (prefs[maxSpokenSentencesKey] ?: 0).coerceIn(0, 10) }

    suspend fun setVoicePitch(pitch: Float) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[voicePitchKey] = pitch.coerceIn(0.5f, 2.0f)
        }
    }

    val voiceGain: Flow<Float> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> (prefs[voiceGainKey] ?: 1.5f).coerceIn(0.5f, 3.0f) }

    suspend fun setVoiceGain(gain: Float) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[voiceGainKey] = gain.coerceIn(0.5f, 3.0f)
        }
    }

    suspend fun setAutoSpeak(enabled: Boolean) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[autoSpeakKey] = enabled
        }
    }

    suspend fun setMaxSpokenSentences(count: Int) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[maxSpokenSentencesKey] = count.coerceIn(0, 10)
        }
    }

    val activeSpeakerId: Flow<Int> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> (prefs[activeSpeakerIdKey] ?: 0).coerceIn(0, 108) }

    suspend fun setActiveSpeakerId(sid: Int) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[activeSpeakerIdKey] = sid.coerceIn(0, 108)
        }
    }

    /**
     * Persists release migrations for hidden engines and non-release-visible stored voices.
     *
     * Called once at construction time in release builds via [init]. The runtime
     * mappings also handle this case as a safety net.
     */
    private suspend fun migrateReleasePreferences() {
        val prefs = context.voiceOutputPrefsDataStore.data.first()
        val storedSherpa = SherpaPiperVoice.fromStorage(prefs[selectedSherpaVoiceKey])
        val resolvedSherpa = resolveReleaseBuildVoice(storedSherpa, isReleaseBuild)
        val storedEngineName = prefs[selectedEngineKey]
        val resolvedEngine = VoiceOutputEngine.resolveForBuild(
            value = storedEngineName,
            isRelease = isReleaseBuild,
            inflectEligible = inflectReleaseEligible,
            default = defaultEngine,
        )
        val sherpaChanged = resolvedSherpa != storedSherpa
        val engineChanged = storedEngineName != null && resolvedEngine.name != storedEngineName
        if (!sherpaChanged && !engineChanged) return

        Log.i(TAG, "Persisting release voice migration: " +
            "${storedSherpa.name} → ${resolvedSherpa.name}; " +
            "${storedEngineName ?: VoiceOutputEngine.AndroidTts.name} → ${resolvedEngine.name}")
        context.voiceOutputPrefsDataStore.edit { editor ->
            if (sherpaChanged) {
                editor[selectedSherpaVoiceKey] = resolvedSherpa.name
            }
            if (engineChanged) {
                editor[selectedEngineKey] = resolvedEngine.name
            }
        }
    }

    private val verboseLoggingKey = booleanPreferencesKey("verbose_logging_enabled")

    private val defaultVerboseLogging: Boolean
        get() = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    val verboseLogging: Flow<Boolean> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[verboseLoggingKey] ?: defaultVerboseLogging }

    suspend fun setVerboseLogging(enabled: Boolean) {
        context.voiceOutputPrefsDataStore.edit { prefs ->
            prefs[verboseLoggingKey] = enabled
        }
    }

    companion object {
        /** Kokoro/Inflect speech speed: a missing value is 1.0, anything else is clamped to 0.7..1.4 (#2509). */
        const val KOKORO_MIN_SPEED = 0.7f
        const val KOKORO_MAX_SPEED = 1.4f
        const val KOKORO_DEFAULT_SPEED = 1.0f

        internal fun resolveKokoroSpeed(stored: Float?): Float =
            (stored?.takeUnless { it.isNaN() } ?: KOKORO_DEFAULT_SPEED).coerceIn(KOKORO_MIN_SPEED, KOKORO_MAX_SPEED)

        /** Maps a non-release-visible voice to [CoriHigh] in release builds; otherwise passes through. */
        internal fun resolveReleaseBuildVoice(
            stored: SherpaPiperVoice,
            isReleaseBuild: Boolean,
        ): SherpaPiperVoice = if (isReleaseBuild && !stored.releaseVisible) {
            SherpaPiperVoice.CoriHigh
        } else {
            stored
        }
    }

    /** True while a setup Inflect pick waits for its background speed check (#2494). */
    val pendingInflectCheck: Flow<Boolean> = context.voiceOutputPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading voice output preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[pendingInflectCheckKey] ?: false }

    suspend fun setPendingInflectCheck(pending: Boolean) {
        context.voiceOutputPrefsDataStore.edit { prefs -> prefs[pendingInflectCheckKey] = pending }
    }

    // Must stay below every property it uses: this IO launch reads and writes them, and a property is null until its initialiser runs (#2720).
    init {
        if (isReleaseBuild) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                migrateReleasePreferences()
            }
        }
    }
}
