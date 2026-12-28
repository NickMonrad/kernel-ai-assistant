package com.kernel.ai.memoryeval

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kernel.ai.core.inference.Gemma4InitLock
import com.kernel.ai.core.inference.ModelConfig
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.localFile
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.skills.natives.StoredRequestTurns
import com.kernel.ai.core.skills.natives.UnaskedSecretsFilter
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

/**
 * The phone run (#1813). Needs the model files in this app's own folder; see docs/testing/memory-eval.md. It passes when the
 * run finishes. The scores are in report.json and never fail the test: a weak model is a result, not a broken harness.
 *
 * Arguments (`-e name value`): `set` fast (default) or all; `scenarios` a comma list of ids instead of a set; `model`
 * gemma_4_e4b or gemma_4_e2b (default: E4B when its file is there); `repeats` 1 to 5 (default 1). The commit is the one the
 * APK was built from (BuildConfig.GIT_SHA), so a run cannot claim a commit it was not built from.
 */
@RunWith(AndroidJUnit4::class)
class MemoryEvalRunTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args: Bundle = InstrumentationRegistry.getArguments()

    @Test
    fun distilAndScoreScenarios() = runBlocking {
        val context = instrumentation.targetContext.applicationContext
        assertEquals("Only ever run in the memory evaluation app", OWN_PACKAGE, context.packageName)

        val all = ScenarioSet.parse(context.assets.open(ScenarioSet.ASSET).bufferedReader().use { it.readText() })
        val planned = plannedScenarios(all)
        val repeats = (args.getString("repeats") ?: "1").toInt()
        require(repeats in 1..5) { "repeats must be 1 to 5" }
        val model = chosenModel(context)
        requireFiles(context, model, KernelModel.ARCTIC_EMBED_M_V1_5, KernelModel.ARCTIC_EMBED_V1_5_VOCAB)

        val activity = instrumentation.startActivitySync(
            Intent(context, MemoryEvalActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val app = EntryPointAccessors.fromApplication(context, MemoryEvalEntryPoint::class.java)
        val realEngine = app.inferenceEngine()
        try {
            val settings = app.modelSettingsRepository().getSettings(model.modelId)
            // The chat's own start-up settings. Distillation swaps in its own prompt and never carries tools (#2550).
            Gemma4InitLock.mutex.withLock {
                realEngine.initialize(
                    ModelConfig(
                        modelPath = model.localFile(context).absolutePath,
                        maxTokens = settings.contextWindowSize,
                        temperature = settings.temperature,
                        topP = settings.topP,
                        topK = settings.topK,
                        thinkingEnabled = settings.showThinkingProcess,
                        speculativeDecodingEnabled = settings.speculativeDecodingEnabled,
                    ),
                )
            }
            val engine = RecordingEngine(realEngine, SystemClock::elapsedRealtime)
            val runner = ScenarioRunner(
                distillation = EpisodicDistillationUseCase(
                    messageDao = app.messageDao(),
                    conversationDao = app.conversationDao(),
                    memoryRepository = app.memoryRepository(),
                    inferenceEngine = engine,
                    embeddingEngine = app.embeddingEngine(),
                    mealPlanSessionRepository = app.mealPlanSessionRepository(),
                    summaryFilter = UnaskedSecretsFilter(),
                    requestOnlyTurns = StoredRequestTurns(),
                ),
                engine = engine,
                embedding = app.embeddingEngine(),
                conversationDao = app.conversationDao(),
                messageDao = app.messageDao(),
                episodicDao = app.episodicMemoryDao(),
                conversations = app.conversationRepository(),
                memories = app.memoryRepository(),
                wallClockMs = System::currentTimeMillis,
                elapsedMs = SystemClock::elapsedRealtime,
            )
            var info = RunInfo(
                scenarioSet = all.set,
                commit = BuildConfig.GIT_SHA,
                modelName = model.displayName,
                backend = checkNotNull(realEngine.activeBackend.value) { "The engine reports no backend" }.name,
                contextTokens = realEngine.resolvedMaxTokens.value,
                androidDevice = Build.MODEL,
                androidApi = Build.VERSION.SDK_INT,
                hardwareTier = app.hardwareProfileDetector().profile.tier.name,
                startedAt = Instant.now().toString(),
                plannedRuns = planned.size * repeats,
                canGetNumbersWrong = realEngine.canGetNumbersWrong,
                reducedPrecisionLoad = realEngine.isReducedPrecisionLoad,
            )
            val folder = File(checkNotNull(context.getExternalFilesDir("memory-eval")), info.startedAt.replace(':', '-'))
            check(folder.mkdirs()) { "Could not create $folder" }

            val runs = mutableListOf<ScenarioRun>()
            val work = (1..repeats).flatMap { repeat -> planned.map { repeat to it } }
            for ((index, item) in work.withIndex()) {
                val (repeat, scenario) = item
                val heat = coolDown { app.thermalStatusSource().status.value }
                info = info.copy(maxThermalStatus = maxOf(info.maxThermalStatus, heat.highest))
                if (!heat.cooled) {
                    info = info.copy(stoppedEarly = "too hot for ${COOL_DOWN_LIMIT_MS / 60_000} minutes")
                } else {
                    runs += runner.run(scenario, repeat)
                    Log.i(TAG, "memory_eval ${index + 1}/${work.size} ${scenario.id} repeat=$repeat")
                }
                info = info.copy(
                    // Either precision seen at any point in the run counts: the run is only comparable with runs that had none.
                    canGetNumbersWrong = info.canGetNumbersWrong || realEngine.canGetNumbersWrong,
                    reducedPrecisionLoad = info.reducedPrecisionLoad || realEngine.isReducedPrecisionLoad,
                    promptVersions = engine.promptVersions,
                    peakRssKb = peakRssKb(),
                    maxThermalStatus = maxOf(info.maxThermalStatus, app.thermalStatusSource().status.value),
                )
                // Written after every scenario, so a run that dies still leaves what it had.
                save(folder, Recording(info, runs), all)
                if (info.stoppedEarly != null) break
            }
            runner.clear()
            Log.i(TAG, "memory_eval finished folder=$folder")
            assertTrue("Stopped early: ${info.stoppedEarly}. Partial results are in $folder", info.stoppedEarly == null)
        } finally {
            realEngine.shutdown()
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun plannedScenarios(all: ScenarioSet): List<Scenario> {
        args.getString("scenarios")?.let { wanted ->
            val byId = all.scenarios.associateBy { it.id }
            return wanted.split(',').map { requireNotNull(byId[it.trim()]) { "Unknown scenario '$it'" } }
        }
        return when (val set = args.getString("set") ?: "fast") {
            "fast" -> all.scenarios.filter { it.fast }
            "all" -> all.scenarios
            else -> error("set must be fast or all, not '$set'")
        }
    }

    private fun chosenModel(context: Context): KernelModel {
        val choices = listOf(KernelModel.GEMMA_4_E4B, KernelModel.GEMMA_4_E2B)
        val wanted = args.getString("model") ?: return choices.firstOrNull { it.localFile(context).length() > 0 } ?: choices.last()
        return requireNotNull(choices.firstOrNull { it.modelId == wanted }) { "model must be one of ${choices.map { it.modelId }}" }
    }

    private fun requireFiles(context: Context, vararg models: KernelModel) {
        val missing = models.map { it.localFile(context) }.filter { it.length() == 0L }
        check(missing.isEmpty()) { "Copy these files to the phone first (docs/testing/memory-eval.md): $missing" }
    }

    private class Heat(val highest: Int, val cooled: Boolean)

    /** Waits while the phone reports moderate heat or more. Gives up after [COOL_DOWN_LIMIT_MS]. */
    private suspend fun coolDown(status: () -> Int): Heat {
        val deadline = SystemClock.elapsedRealtime() + COOL_DOWN_LIMIT_MS
        var highest = status()
        while (status() >= PowerManager.THERMAL_STATUS_MODERATE) {
            if (SystemClock.elapsedRealtime() >= deadline) return Heat(highest, cooled = false)
            delay(10_000)
            highest = maxOf(highest, status())
        }
        return Heat(highest, cooled = true)
    }

    private fun save(folder: File, recording: Recording, set: ScenarioSet) {
        File(folder, "recording.json").writeText(recording.toJson().toString(1))
        File(folder, "report.json").writeText(Report(recording, set).toJson().toString(1))
    }

    /** The kernel's own peak for this process. GPU memory is not in it. */
    private fun peakRssKb(): Long = File("/proc/self/status").readLines()
        .first { it.startsWith("VmHWM:") }.filter(Char::isDigit).toLong()

    private companion object {
        const val TAG = "KernelAI"
        const val OWN_PACKAGE = "ai.jandal.assistant.debug.memoryeval"
        const val COOL_DOWN_LIMIT_MS = 15 * 60_000L
    }
}
