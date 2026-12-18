package com.kernel.ai.core.skills.intent

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Smoke test for #2720: a freshly constructed instance picks up the stored opt-in through its `init` collector.
 *
 * This test cannot catch the init-order race. The collector runs on Dispatchers.IO, which is hard-coded in the
 * class with no injected scope, so no reliable red test exists without a production scope seam. The guard is the
 * comment above the `init` block in [LockedActionPreferences], which keeps it below every property it reads.
 *
 * The preferences DataStore is a per-JVM singleton (the `preferencesDataStore` delegate), so every test shares one
 * directory and resets state through the public API rather than building a new store.
 */
class LockedActionPreferencesTest {

    private val context: Context = mockk<Context>()

    @BeforeEach
    fun setUp() {
        File(sharedFilesDir, "datastore").mkdirs()
        every { context.applicationContext } returns context
        every { context.filesDir } returns sharedFilesDir
    }

    @AfterEach
    fun tearDown() = runBlocking {
        LockedActionPreferences(context).setOptIn(false)
    }

    @Test
    fun `cachedOptIn follows the stored opt-in right after construction`() = runBlocking {
        LockedActionPreferences(context).setOptIn(true)

        // A new instance has to load the stored value from DataStore through its init collector.
        val fresh = LockedActionPreferences(context)

        withTimeout(TIMEOUT_MS) {
            while (!fresh.cachedOptIn) delay(POLL_MS)
        }
        assertTrue(fresh.cachedOptIn)
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val POLL_MS = 10L

        val sharedFilesDir: File by lazy { Files.createTempDirectory("locked-action-prefs").toFile() }
    }
}
