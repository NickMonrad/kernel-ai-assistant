package com.kernel.ai.core.voice

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private const val TAG = "WakeWordPrefs"
private val Context.wakeWordPrefsDataStore by preferencesDataStore(name = "wake_word_preferences")

/**
 * Detection fires without STT verification when confidence ≥ this value. Below it, frames in
 * the verifier band are verified.
 *
 * Owner pick, interim (#2018): 0.75 from the sweep table in
 * docs/evidence/wake-verifier/fast-path-sweep-2018.md, not the knee rule (the rule selects
 * 0.69). On the #2012 corpus, versus the old 0.65: near-miss accepts 90/700 → 76/700
 * (12.9% → 10.9%), genuine 444/625 → 435/625 (71.0% → 69.6%), owner-natural 4/5 and
 * owner-clone 19/20 unchanged, background and non-speech 0. Mean verifier time per genuine
 * utterance is 97 ms on S21 (+45 ms over 0.65), 42 ms on S23U. Replace after the #1669
 * retrain by re-running scripts/wake_threshold_sweep.py.
 */
const val WAKE_WORD_DEFAULT_THRESHOLD = 0.75f

/**
 * Secondary (lower) threshold for the dual-threshold verification path.
 *
 * When confidence is in [LOW_THRESHOLD, HIGH_THRESHOLD), the detector captures the
 * last [WAKE_WORD_VERIFY_WINDOW_S] seconds of PCM and passes it to the [verifyWindow]
 * callback supplied to [WakeWordDetector.start].  If no verifier is wired, this
 * secondary band is ignored.
 *
 * Default of 0.50 is a conservative starting point; tune down after real-device
 * false positive measurements (issue #986).
 */
const val WAKE_WORD_DEFAULT_LOW_THRESHOLD = 0.50f

/** Duration of PCM retained in the pre-detection ring buffer for verification (seconds). */
const val WAKE_WORD_VERIFY_WINDOW_S = 3

/**
 * RMS threshold below which a frame is treated as silence for wake-word gating (#2961).
 *
 * 300 dropped quiet wakes after about 5 s of silence: they peaked at RMS 180-205. 150 lets those
 * wakes through and keeps the gate working in a quiet room. In simulation, a room above about
 * 135 holds the gate open most of the time, so the margin is smaller than it looks. Phone checks: #2961.
 */
const val WAKE_WORD_DEFAULT_SILENCE_RMS_THRESHOLD = 150f

/** Continue full-rate inference this long after the last voiced frame before gating back down. */
const val WAKE_WORD_DEFAULT_SILENCE_HANGOVER_SECONDS = 5.0f

/** Minimum buffered audio required before replaying into the detector after silence. */
const val WAKE_WORD_DEFAULT_SILENCE_REARM_SECONDS = 2.5f

/** Maximum buffered audio to replay when speech resumes after silence. */
const val WAKE_WORD_MAX_REPLAY_SECONDS = 3.0f

/** Maximum sustained-silence interval between full inferences while gated down. */
const val WAKE_WORD_MAX_SILENCE_SKIP_SECONDS = 1.0f

/** Frame size used by the detector loop (80 ms). Shared here for silence-gating defaults. */
const val WAKE_WORD_FRAME_SAMPLES = 1_280
const val WAKE_WORD_SAMPLE_RATE = 16_000
const val WAKE_WORD_FRAME_DURATION_SECONDS = WAKE_WORD_FRAME_SAMPLES.toFloat() / WAKE_WORD_SAMPLE_RATE.toFloat()

@Singleton
class WakeWordPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val enabledKey = booleanPreferencesKey("hey_jandal_enabled")
    private val thresholdKey = floatPreferencesKey("hey_jandal_threshold")
    private val lowThresholdKey = floatPreferencesKey("hey_jandal_low_threshold")
    private val silenceRmsThresholdKey = floatPreferencesKey("hey_jandal_silence_rms_threshold")
    private val silenceHangoverSecondsKey = floatPreferencesKey("hey_jandal_silence_hangover_seconds")
    private val silenceRearmSecondsKey = floatPreferencesKey("hey_jandal_silence_rearm_seconds")


    /** Whether always-on "Hey Jandal" detection is enabled. Defaults to false. */
    val heyJandalEnabled: Flow<Boolean> = context.wakeWordPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading wake word preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[enabledKey] ?: false }

    /** Detection confidence threshold in [0, 1]. Defaults to [WAKE_WORD_DEFAULT_THRESHOLD]. */
    val confidenceThreshold: Flow<Float> = context.wakeWordPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading wake word preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[thresholdKey] ?: WAKE_WORD_DEFAULT_THRESHOLD }

    /**
     * Lower threshold for the dual-threshold verification path.
     * Confidence in [lowConfidenceThreshold, confidenceThreshold) triggers STT verification
     * rather than immediate activation.  Defaults to [WAKE_WORD_DEFAULT_LOW_THRESHOLD].
     */
    val lowConfidenceThreshold: Flow<Float> = context.wakeWordPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading wake word preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[lowThresholdKey] ?: WAKE_WORD_DEFAULT_LOW_THRESHOLD }

    /** RMS below which a frame is considered silent for detector gating. */
    val silenceRmsThreshold: Flow<Float> = context.wakeWordPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading wake word preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[silenceRmsThresholdKey] ?: WAKE_WORD_DEFAULT_SILENCE_RMS_THRESHOLD }

    /** Hangover before returning to low-duty silence mode. */
    val silenceHangoverSeconds: Flow<Float> = context.wakeWordPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading wake word preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[silenceHangoverSecondsKey] ?: WAKE_WORD_DEFAULT_SILENCE_HANGOVER_SECONDS }

    /** Minimum buffered audio to replay when speech resumes after silence. */
    val silenceRearmSeconds: Flow<Float> = context.wakeWordPrefsDataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading wake word preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> prefs[silenceRearmSecondsKey] ?: WAKE_WORD_DEFAULT_SILENCE_REARM_SECONDS }

    suspend fun setHeyJandalEnabled(enabled: Boolean) {
        context.wakeWordPrefsDataStore.edit { prefs ->
            prefs[enabledKey] = enabled
        }
    }

    suspend fun setConfidenceThreshold(threshold: Float) {
        context.wakeWordPrefsDataStore.edit { prefs ->
            prefs[thresholdKey] = threshold.coerceIn(0f, 1f)
        }
    }

    suspend fun setLowConfidenceThreshold(threshold: Float) {
        context.wakeWordPrefsDataStore.edit { prefs ->
            prefs[lowThresholdKey] = threshold.coerceIn(0f, 1f)
        }
    }
}
