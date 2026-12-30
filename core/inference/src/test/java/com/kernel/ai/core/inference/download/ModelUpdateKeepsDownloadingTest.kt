package com.kernel.ai.core.inference.download

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.common.util.concurrent.ListenableFuture
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.inference.prefs.DownloadNetworkPreferences
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.inference.terms.TermsAcceptancePreferences
import com.kernel.ai.core.inference.terms.TermsAcceptanceRecord
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.File
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Runs the real [ModelDownloadManager] on an in-memory job store. The store outlives the manager, as WorkManager's
 * database outlives the app, so a second manager stands for the app being closed and opened (#3100).
 */
class ModelUpdateKeepsDownloadingTest {

    @TempDir
    lateinit var dir: Path

    private val model = KernelModel.GEMMA_4_E2B
    private val jobs = MutableStateFlow<List<WorkInfo>>(emptyList())
    private val requests = mutableListOf<OneTimeWorkRequest>()
    private val choice = MutableStateFlow<DownloadNetworkChoice?>(null)
    private val workManager = mockk<WorkManager>()
    private val context = mockk<Context>(relaxed = true)
    private lateinit var modelFile: File
    private var openManager: ModelDownloadManager? = null

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.d(any(), any()) } returns 0
        mockkConstructor(ConnectivityManager.NetworkCallback::class)
        mockkObject(WorkManager.Companion)
        every { WorkManager.getInstance(any()) } returns workManager

        every { context.getExternalFilesDir(any()) } returns dir.toFile()
        every { context.getSystemService(ConnectivityManager::class.java) } returns null
        modelFile = File(dir.toFile(), model.fileName)

        val name = "download_${model.name.lowercase()}"
        every { workManager.getWorkInfosByTagFlow(any()) } answers {
            val tag = firstArg<String>()
            jobs.map { all -> all.filter { tag in it.tags } }
        }
        every { workManager.getWorkInfosForUniqueWork(any()) } answers {
            val tag = firstArg<String>()
            mockk<ListenableFuture<List<WorkInfo>>> { every { get() } returns jobs.value.filter { tag in it.tags } }
        }
        every { workManager.enqueueUniqueWork(name, any<ExistingWorkPolicy>(), any<OneTimeWorkRequest>()) } answers {
            val request = thirdArg<OneTimeWorkRequest>()
            requests += request
            jobs.value = listOf(WorkInfo(request.id, WorkInfo.State.ENQUEUED, request.tags))
            mockk<Operation>()
        }
        every { workManager.cancelUniqueWork(any()) } answers {
            val tag = firstArg<String>()
            setState(WorkInfo.State.CANCELLED) { tag in it.tags }
            mockk<Operation>()
        }
        every { workManager.cancelWorkById(any()) } answers {
            val id = firstArg<UUID>()
            setState(WorkInfo.State.CANCELLED) { it.id == id }
            mockk<Operation>()
        }
    }

    @AfterEach
    fun tearDown() {
        // Before the mocks go: a manager still at work would fail in whatever test runs next.
        closeApp()
        unmockkAll()
    }

    @Test
    fun `the first tap on Update keeps its job while the old file is in place`() = runBlocking<Unit> {
        putModelFile("old")
        val manager = openApp()

        manager.startDownload(model, force = true)
        awaitJobQueued()
        settle()

        assertEquals(WorkInfo.State.ENQUEUED, jobs.value.single().state)
        assertTrue(manager.downloadStates.value[model] is DownloadState.Downloading)
        assertEquals("old", modelFile.readText())
        assertEquals(modelFile.absolutePath, manager.getModelPath(model))
    }

    @Test
    fun `an update goes on after the app is closed and opened`() = runBlocking<Unit> {
        putModelFile("old")
        openApp().startDownload(model, force = true)
        awaitJobQueued()
        setState(WorkInfo.State.RUNNING) { true }

        val reopened = openApp()
        settle()

        assertEquals(WorkInfo.State.RUNNING, jobs.value.single().state)
        assertTrue(reopened.downloadStates.value[model] is DownloadState.Downloading)
        assertEquals(modelFile.absolutePath, reopened.getModelPath(model))
    }

    @Test
    fun `a leftover job is cancelled when the file was copied there by hand`() = runBlocking<Unit> {
        openApp().startDownload(model)
        awaitJobQueued()
        settle()
        putModelFile("copied")

        val reopened = openApp()
        awaitState(WorkInfo.State.CANCELLED)

        withTimeout(5_000) { reopened.downloadStates.first { it[model] is DownloadState.Downloaded } }
        assertEquals("copied", modelFile.readText())
    }

    @Test
    fun `an update job whose file was already swapped in is a leftover`() = runBlocking<Unit> {
        putModelFile("old")
        openApp().startDownload(model, force = true)
        awaitJobQueued()
        settle()
        assertEquals(WorkInfo.State.ENQUEUED, jobs.value.single().state)
        putModelFile("new model")

        openApp()

        awaitState(WorkInfo.State.CANCELLED)
    }

    @Test
    fun `a change of download network gives a waiting update the new rule`() = runBlocking<Unit> {
        putModelFile("old")
        choice.value = DownloadNetworkChoice.WIFI_ONLY
        val manager = openApp()
        manager.startDownload(model, force = true)
        awaitJobQueued()
        settle()
        assertEquals(NetworkType.UNMETERED, requests.last().workSpec.constraints.requiredNetworkType)

        choice.value = DownloadNetworkChoice.MOBILE_DATA_ALLOWED
        withTimeout(5_000) { while (requests.size < 2) delay(10) }
        settle()

        assertEquals(NetworkType.CONNECTED, requests.last().workSpec.constraints.requiredNetworkType)
        assertEquals(WorkInfo.State.ENQUEUED, jobs.value.single().state)

        // The re-queued job is still known as an update after a restart.
        openApp()
        settle()
        assertEquals(WorkInfo.State.ENQUEUED, jobs.value.single().state)
    }

    @Test
    fun `cancelling an update leaves the old model ready`() = runBlocking<Unit> {
        putModelFile("old")
        val manager = openApp()
        manager.startDownload(model, force = true)
        awaitJobQueued()
        settle()

        manager.cancelDownload(model)

        awaitState(WorkInfo.State.CANCELLED)
        withTimeout(5_000) { manager.downloadStates.first { it[model] is DownloadState.Downloaded } }
        assertEquals("old", modelFile.readText())
    }

    /** Ends the open manager's background work, as the end of the app process does. */
    private fun closeApp() {
        val manager = openManager ?: return
        openManager = null
        val scope = ModelDownloadManager::class.java.getDeclaredField("scope").apply { isAccessible = true }.get(manager)
        runBlocking { (scope as CoroutineScope).coroutineContext.job.cancelAndJoin() }
    }

    /** A new manager on the same jobs and files, as after the app process was restarted. */
    private fun openApp(): ModelDownloadManager {
        closeApp()
        return newManager().also { openManager = it }
    }

    private fun newManager(): ModelDownloadManager = ModelDownloadManager(
        context = context,
        hardwareProfileDetector = mockk<HardwareProfileDetector> {
            every { profile } returns mockk { every { tier } returns HardwareTier.MID_RANGE }
        },
        modelPreferences = mockk<ModelPreferences>(relaxed = true) {
            // Never emits: these tests queue only the job they ask for, not the required models missing from the folder.
            every { suppressedOptionalModelIds } returns flow { awaitCancellation() }
        },
        downloadNetworkPreferences = mockk<DownloadNetworkPreferences> { every { choice } returns this@ModelUpdateKeepsDownloadingTest.choice },
        termsAcceptancePreferences = mockk<TermsAcceptancePreferences> {
            every { record } returns MutableStateFlow(TermsAcceptanceRecord())
        },
    )

    private fun putModelFile(text: String) = modelFile.writeText(text)

    private fun setState(state: WorkInfo.State, matches: (WorkInfo) -> Boolean) {
        jobs.value = jobs.value.map { if (matches(it)) WorkInfo(it.id, state, it.tags) else it }
    }

    private suspend fun awaitJobQueued() = withTimeout(5_000) { jobs.first { it.isNotEmpty() } }

    private suspend fun awaitState(state: WorkInfo.State) = withTimeout(5_000) { jobs.first { all -> all.all { it.state == state } } }

    /** The manager reacts on background threads. This gives the leftover check time to run, so a wrong cancel shows. */
    private suspend fun settle() = delay(500)
}
