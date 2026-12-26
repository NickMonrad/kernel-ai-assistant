package com.kernel.ai

import android.app.Application
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.kernel.ai.alarm.ClockStopwatchNotificationCoordinator
import com.kernel.ai.alarm.ClockTimerNotificationCoordinator
import com.kernel.ai.core.datetime.DateTimeSettingsRepository
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.memory.worker.ArchiveCleanupWorker
import com.kernel.ai.core.memory.worker.MemoryEmbeddingWorker
import com.kernel.ai.core.memory.worker.WORK_NAME_ARCHIVE_CLEANUP
import com.kernel.ai.core.memory.worker.NextcloudSyncScheduler
import com.kernel.ai.core.memory.worker.WORK_NAME_BACKFILL
import com.kernel.ai.feature.chat.isScreenOffOrLocked
import com.kernel.ai.feature.settings.installUncaughtExceptionCaptureIfDebuggable
import com.kernel.ai.feature.settings.lastUncaughtExceptionRecordFile
import dagger.hilt.android.HiltAndroidApp
import com.kernel.ai.assistant.JandalActivityVisibility
import com.kernel.ai.assistant.WakeWordService
import com.kernel.ai.core.inference.diagnostics.JANDAL_EVENTS_FILE_NAME
import com.kernel.ai.core.inference.diagnostics.WAKE_DAILY_FILE_NAME
import com.kernel.ai.core.inference.diagnostics.WakeBatteryReading
import com.kernel.ai.core.inference.diagnostics.WakeDailyMeterHolder
import com.kernel.ai.core.voice.kokoro.KokoroVoiceOutputController
import com.kernel.ai.core.voice.SherpaOnnxVoiceOutputController
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.memory.usecase.ChatModelLoadResult
import com.kernel.ai.core.memory.usecase.ChatModelLoader
import com.kernel.ai.core.voice.InflectMicroAutoCheck
import com.kernel.ai.core.voice.InflectMicroSetup
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.memory.usecase.EpisodicSweepActivity
import com.kernel.ai.core.inference.thermal.ThermalGovernor
import com.kernel.ai.core.inference.thermal.ThermalTier
import com.kernel.ai.core.memory.usecase.episodicSweepBlockReason
import com.kernel.ai.core.memory.usecase.sweepUntilCaughtUp
import com.kernel.ai.core.memory.usecase.CatchUpResult
import com.kernel.ai.core.memory.usecase.CatchUpState
import com.kernel.ai.core.memory.usecase.EPISODIC_SWEEP_UNPLUGGED_RUNS
import com.kernel.ai.core.memory.usecase.launchIdleSweep
import com.kernel.ai.core.voice.kokoro.KokoroAutoCheck
import com.kernel.ai.core.voice.kokoro.KokoroChatModelState
import com.kernel.ai.core.voice.kokoro.KokoroSetup
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider

private fun ChatModelLoadResult.toKokoroChatModelState(): KokoroChatModelState = when (this) {
    ChatModelLoadResult.Loaded -> KokoroChatModelState.READY
    ChatModelLoadResult.NoModelDownloaded -> KokoroChatModelState.NO_MODEL
    is ChatModelLoadResult.Failed -> KokoroChatModelState.FAILED
}

/**
 * Application entry point.
 *
 * Implements [Configuration.Provider] to supply [HiltWorkerFactory], which is required
 * so WorkManager can inject dependencies into [androidx.work.ListenableWorker] subclasses
 * annotated with [@HiltWorker][androidx.hilt.work.HiltWorker].
 */
@HiltAndroidApp
class KernelAIApplication : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var inferenceEngine: InferenceEngine
    @Inject lateinit var clockTimerNotificationCoordinator: ClockTimerNotificationCoordinator
    @Inject lateinit var asr4allSizeSwitcher: Provider<com.kernel.ai.core.voice.Asr4allSizeSwitcher>
    @Inject lateinit var clockStopwatchNotificationCoordinator: ClockStopwatchNotificationCoordinator
    @Inject lateinit var nextcloudSyncScheduler: Provider<NextcloudSyncScheduler>
    @Inject lateinit var wakeWordPreferences: com.kernel.ai.core.voice.WakeWordPreferences
    @Inject lateinit var lockedActionPreferences: com.kernel.ai.core.skills.intent.LockedActionPreferences
    @Inject lateinit var speechStopSessionManager: com.kernel.ai.speech.SpeechStopSessionManager
    @Inject lateinit var voiceDefaultsProvisioner: Provider<com.kernel.ai.core.voice.VoiceDefaultsProvisioner>
    @Inject lateinit var kokoroBackgroundWarmUp: com.kernel.ai.core.voice.kokoro.KokoroBackgroundWarmUp
    @Inject lateinit var kokoroVoiceOutputController: KokoroVoiceOutputController
    @Inject lateinit var kokoroAutoCheck: KokoroAutoCheck
    @Inject lateinit var inflectMicroAutoCheck: InflectMicroAutoCheck
    @Inject lateinit var sherpaOnnxVoiceOutput: dagger.Lazy<SherpaOnnxVoiceOutputController>
    @Inject lateinit var chatModelLoader: ChatModelLoader
    @Inject lateinit var episodicDistillationUseCase: EpisodicDistillationUseCase
    @Inject lateinit var thermalGovernor: ThermalGovernor
    @Inject lateinit var backgroundEngineReleaseCoordinator: BackgroundEngineReleaseCoordinator

    /** True while the sweep's own generation runs. That generation is excluded from user-activity gating (#2499). */
    private val episodicSweepRunning = MutableStateFlow(false)

    /** The current catch-up's tried chats and battery run count (#3069). Cleared when the sweep gate closes. */
    private val catchUp = CatchUpState()

    /** Battery temperature in °C (null when unknown), whether Battery Saver is on, and whether the phone is charging (#2499, #3069). */
    private data class BatteryState(val tempC: Double?, val batterySaver: Boolean, val charging: Boolean)

    /** Emits on battery and power-save changes. Reads the temperature from the sticky battery intent each time. */
    private fun batteryState(): Flow<BatteryState> = callbackFlow {
        fun read(): BatteryState {
            val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tenthsC = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
            val saver = getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
            val charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            return BatteryState(tempC = tenthsC.takeIf { it >= 0 }?.div(10.0), batterySaver = saver, charging = charging)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(read())
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this@KernelAIApplication,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        trySend(read())
        awaitClose { unregisterReceiver(receiver) }
    }.distinctUntilChanged()
    @Inject lateinit var modelDownloadManager: ModelDownloadManager
    /** Primes the Date & time snapshot so the first formatted string already uses the saved choice (#2202). */
    @Inject lateinit var dateTimeSettingsRepository: DateTimeSettingsRepository

    /** Process-lifetime scope for the Kokoro warm-up. A failure in it is logged; the app keeps running. */
    private val kokoroWarmUpScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
            Log.e("KernelAI", "Kokoro background warm-up failed", error)
        },
    )

    /** Process-lifetime scope that follows the thermal status (#2324). */
    private val thermalScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Process-lifetime scope for the episodic distillation sweep. A failure in it is logged; the app keeps running. */
    private val episodicSweepScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
            Log.e("KernelAI", "Episodic distillation sweep failed", error)
        },
    )

    /**
     * Test-only application variants may retain Hilt/WorkManager setup while avoiding normal
     * account sync, maintenance, clock, and wake-word startup. Production variants keep this true.
     */
    internal val shouldStartNormalBackgroundWork =
        shouldRunNormalBackgroundWork(BuildConfig.IS_INFLECT_PROBE)
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        com.kernel.ai.assistant.JandalActivityVisibility.register(this)
        com.kernel.ai.core.inference.InferenceGenerationService.attach(this)
        // In-app event log (#1870): MagicOS hides app logcat, so the support export reads this instead.
        com.kernel.ai.core.inference.diagnostics.JandalEvents.install(
            java.io.File(filesDir, JANDAL_EVENTS_FILE_NAME),
        )
        com.kernel.ai.core.inference.diagnostics.JandalEvents.record(
            "lifecycle", "app_start", "release" to (BuildConfig.BUILD_TYPE == "release"),
        )
        // Daily Hey Jandal numbers, 7 days at most (#3057). Battery is read only when a write already happens.
        WakeDailyMeterHolder.install(java.io.File(filesDir, WAKE_DAILY_FILE_NAME)) { readWakeBatteryReading() }
        // Last process exit (#2389): a low-memory kill leaves no logcat, so the support export reads this instead.
        // Off the main thread: the exit list and the last-logged timestamp are read from disk.
        val activityManager = getSystemService(ActivityManager::class.java)
        GlobalScope.launch(Dispatchers.IO) {
            logLastProcessExitOnce(
                exits = activityManager.getHistoricalProcessExitReasons(packageName, 0, 1),
                prefs = getSharedPreferences(PROCESS_EXIT_PREFS_NAME, MODE_PRIVATE),
            )
        }

        com.kernel.ai.core.skills.EmergencyCall.install(this)

        // #2673: the lock-screen gate reads the screen state and the opt-in before any skill runs.
        com.kernel.ai.core.skills.intent.LockedActionGate.install(
            locked = { applicationContext.isScreenOffOrLocked() },
            optIn = { lockedActionPreferences.cachedOptIn },
            blockedWhileLocked = {
                GlobalScope.launch(Dispatchers.IO) { lockedActionPreferences.markBlockedWhileLocked() }
            },
            // The answer to a held question is heard by the lock-screen voice overlay, opened through the assistant session.
            openAnswerMic = { com.kernel.ai.assistant.JandalVoiceInteractionService.showLockedAnswerSession() },
        )

        // #2575: typed "how do you pronounce X" reads the TTS lexicon for te reo place names. The lexicon otherwise
        // loads only when a voice engine loads, so load it here, off the main thread (idempotent).
        GlobalScope.launch(Dispatchers.IO) {
            com.kernel.ai.core.voice.PronunciationWords.ensureLoaded(applicationContext)
        }

        // Debug builds only (#1736): let the showcase capture runner log what the voice engines
        // start speaking. It also needs `setprop log.tag.KernelAI_TTS DEBUG`, which only the
        // runner sets, so spoken text stays out of logcat and diagnostic exports otherwise.
        com.kernel.ai.core.voice.VoiceOutputTrace.enabled = BuildConfig.DEBUG
        // Debug-build-only diagnostic capture (#1461): retain the most recent uncaught
        // managed exception across process restart for the Settings -> About export.
        // Never installed in release builds and never alters normal crash handling —
        // the wrapper delegates to the previously installed handler after the write.
        installUncaughtExceptionCaptureIfDebuggable(
            debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            recordFile = lastUncaughtExceptionRecordFile(this),
            currentHandler = Thread.getDefaultUncaughtExceptionHandler(),
            setHandler = Thread::setDefaultUncaughtExceptionHandler,
        )
        // Preload ORT so libsherpa-onnx-jni.so (built against ORT as an external shared lib)
        // can resolve OrtGetApiBase at dlopen time. Must happen before any Sherpa TTS or
        // wake word ONNX session init, otherwise OfflineTts.<clinit> fails with UnsatisfiedLinkError.
        try { System.loadLibrary("onnxruntime") } catch (_: UnsatisfiedLinkError) { }
        if (!shouldStartNormalBackgroundWork) return

        // Volume-key and media Stop for speech (#1873). Observes speech events only.
        speechStopSessionManager.start(GlobalScope)

        clockTimerNotificationCoordinator.start()
        clockStopwatchNotificationCoordinator.start()
        // #1008: queue the default speech model (asr4all) and Cori TTS with the other
        // first-run downloads, and remove the unpacked model left by the removed Vosk engine.
        voiceDefaultsProvisioner.get().start()
        WorkManager.getInstance(this).enqueueUniqueWork(
            WORK_NAME_BACKFILL,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<MemoryEmbeddingWorker>().build(),
        )
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            WORK_NAME_ARCHIVE_CLEANUP,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ArchiveCleanupWorker>(1, TimeUnit.DAYS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .build(),
        )
        nextcloudSyncScheduler.get().apply {
            enqueuePeriodic()
            enqueueNow()
        }
        // Observe heyJandalEnabled and start/stop WakeWordService accordingly.
        // This runs on a background thread via GlobalScope-equivalent — using a process-lifetime
        // coroutine scope is intentional here (Application lifecycle = process lifetime).
        GlobalScope.launch(Dispatchers.Default) {
            wakeWordPreferences.heyJandalEnabled.collect { enabled ->
                if (enabled) {
                    WakeWordService.start(this@KernelAIApplication)
                } else {
                    WakeWordService.stop(this@KernelAIApplication)
                }
            }
        }
        // Resumes an asr4all size switch that was pending when the process ended, and keeps inactive sizes swept.
        asr4allSizeSwitcher.get().start()
        // Loads the Kokoro engine ahead of the first reply when Kokoro is the active voice, once the chat model is ready.
        kokoroBackgroundWarmUp.start(kokoroWarmUpScope, inferenceEngine.isReady)
        // Follows the device thermal status for the whole process (#2324). Background work reads its tier.
        thermalScope.launch { thermalGovernor.observe() }
        // Re-distils chats whose distillation never completed (#2499). It runs only when the engine is ready and idle for
        // 20 s, and either the app is in the background or no chat screen is open. Heat and Battery Saver skip it. A user
        // action cancels a running sweep. The sweep's own generation does not count as user activity, so it never re-arms.
        if (shouldStartNormalBackgroundWork) {
            val userGenerating = combine(inferenceEngine.isGenerating, episodicSweepRunning) { generating, sweeping ->
                generating && !sweeping
            }
            val heatState = combine(batteryState(), thermalGovernor.tier) { battery, tier -> battery to tier }
            // The reason the sweep is held, or null when it may run (#3069). A change of reason is logged, so the log shows
            // why a backlog is waiting. The reason has no numbers and no chat content.
            val sweepHold = combine(
                inferenceEngine.isReady,
                userGenerating,
                JandalActivityVisibility.foreground.map { !it },
                EpisodicSweepActivity.chatOpen,
                heatState,
            ) { ready, busy, background, chatOpen, (battery, thermal) ->
                episodicSweepBlockReason(
                    engineReady = ready,
                    userGenerating = busy,
                    appInBackground = background,
                    chatOpen = chatOpen,
                    batteryTempC = battery.tempC,
                    batterySaver = battery.batterySaver,
                    thermalSevere = thermal == ThermalTier.SEVERE || thermal == ThermalTier.CRITICAL,
                )
            }.distinctUntilChanged().onEach { reason ->
                if (reason != null) {
                    Log.i("KernelAI", "Episodic sweep held: $reason")
                    // The gate closed, so the next open starts a new catch-up: its chats may be tried again and its run cap resets (#3069).
                    catchUp.clear()
                }
            }
            launchIdleSweep(
                scope = episodicSweepScope,
                gate = sweepHold.map { it == null },
                userActions = EpisodicSweepActivity.userActions,
                // Plugging in re-arms a catch-up that stopped at the battery cap (#3069). Nothing listens unless one is owed.
                charging = batteryState().map { it.charging }.distinctUntilChanged(),
                sweep = {
                    // Batches run back to back until the catch-up is finished, with the idle pause between them (#3069).
                    // The battery cap applies only while unplugged. episodicSweepRunning is true only inside a batch.
                    val result = sweepUntilCaughtUp(
                        state = catchUp,
                        maxRuns = { if (batteryState().first().charging) null else EPISODIC_SWEEP_UNPLUGGED_RUNS },
                        running = { episodicSweepRunning.value = it },
                    ) { runBudget ->
                        episodicDistillationUseCase.sweepBatch(
                            excludeConversationIds = EpisodicSweepActivity.openConversationIds(),
                            tried = catchUp.tried,
                            runBudget = runBudget,
                        )
                    }
                    result == CatchUpResult.CaughtUp
                },
            )
        }
        // Runs the Kokoro speed check a setup pick left pending, once the chat model and the Kokoro pack are ready (#2173).
        kokoroAutoCheck.start(
            scope = kokoroWarmUpScope,
            chatModelReady = inferenceEngine.isReady,
            // The measurement waits for a reply in progress to finish, so it times Kokoro alone (#2173).
            inferenceIdle = inferenceEngine.isGenerating.map { !it },
            packReady = modelDownloadManager.downloadStates.map { states ->
                KokoroSetup.kernelModels().all { states[it] is DownloadState.Downloaded }
            },
            loadChatModel = { chatModelLoader.ensureLoaded().toKokoroChatModelState() },
        )
        // Runs the Inflect speed check a setup pick left pending, once the chat model and the Inflect graphs are ready (#2494).
        inflectMicroAutoCheck.start(
            scope = kokoroWarmUpScope,
            chatModelReady = inferenceEngine.isReady,
            inferenceIdle = inferenceEngine.isGenerating.map { !it },
            graphsReady = modelDownloadManager.downloadStates.map { states ->
                InflectMicroSetup.kernelModels().all { states[it] is DownloadState.Downloaded }
            },
            loadChatModel = { chatModelLoader.ensureLoaded().toKokoroChatModelState() },
        )
        // #2674: on LOW_POWER devices, release the inference engine promptly when the app leaves the
        // foreground, so background anonymous RSS + swap stays under the 1 GB limit. No-op on other tiers.
        backgroundEngineReleaseCoordinator.start()
        // Speed gate (#2370): the Sherpa speed measurement runs only while the app is in the foreground. The controller is built
        // on the first foreground change, so a process started for boot or the wake word does not build it.
        GlobalScope.launch(Dispatchers.Default) {
            var sherpaVoiceOutput: SherpaOnnxVoiceOutputController? = null
            JandalActivityVisibility.foreground.collect { foreground ->
                // Backgrounding before the controller exists has nothing to tell it: its foreground starts false.
                if (!foreground && sherpaVoiceOutput == null) return@collect
                (sherpaVoiceOutput ?: sherpaOnnxVoiceOutput.get().also { sherpaVoiceOutput = it }).setAppForeground(foreground)
            }
        }
    }

    /**
     * Release the LLM inference session under genuine memory pressure only.
     *
     * Two triggers:
     *  - RUNNING_CRITICAL (15): device is critically low on RAM while the app is foregrounded.
     *  - BACKGROUND (40+): app has been backgrounded long enough that the OS may kill it.
     *
     * Deliberately excluded: TRIM_MEMORY_UI_HIDDEN (20), which fires the moment the user
     * switches to another app. Releasing here would wipe the KV cache and destroy conversation
     * context on every app switch — not a memory emergency, just a visibility change.
     *
     * LOW_POWER background release (#2674): this path is not the only background release. On LOW_POWER
     * devices [BackgroundEngineReleaseCoordinator] releases the engine on its own timer once the app has
     * been backgrounded with the engine ready and idle for LOW_POWER_BACKGROUND_RELEASE_DELAY_MS. It does
     * not wait for BACKGROUND (40+). FLAGSHIP and MID_RANGE have no timer and rely on this path alone.
     * Both paths call the same [InferenceEngine.releaseForMemoryPressure]. Overlap is safe: the engine claims
     * its ready flag with a compare-and-set under generationMutex (LOW-4, #2674), so only one caller tears
     * the engine down, and the other is a no-op.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Log.i("KernelAI", "onTrimMemory level=$level")
        com.kernel.ai.core.inference.diagnostics.JandalEvents.record("lifecycle", "trim_memory", "level" to level)
        val shouldRelease = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (shouldRelease) {
            Log.w("KernelAI", "onTrimMemory level=$level — releasing inference session")
            inferenceEngine.releaseForMemoryPressure()
        }
        // Kokoro's engine (~0.95 GB) is released from BACKGROUND on, the same level as the chat model above; it reloads at the next Kokoro reply (#2117).
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) kokoroVoiceOutputController.unloadEngine("trim-memory-level-$level")
    }
}
internal fun shouldRunNormalBackgroundWork(isInflectProbeBuild: Boolean): Boolean =
    !isInflectProbeBuild

/** Whole-phone battery level and charger state for the daily Hey Jandal summary (#3057); null when unreadable. */
private fun Application.readWakeBatteryReading(): WakeBatteryReading? = runCatching {
    val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return@runCatching null
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (level < 0 || scale <= 0) return@runCatching null
    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    WakeBatteryReading(percent = level * 100 / scale, onCharger = plugged)
}.getOrNull()
