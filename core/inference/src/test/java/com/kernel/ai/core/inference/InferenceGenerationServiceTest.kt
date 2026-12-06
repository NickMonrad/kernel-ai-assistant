package com.kernel.ai.core.inference

import android.app.ActivityManager
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.util.Log
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class InferenceGenerationServiceTest {
    private lateinit var context: Context

    /** Importance the mocked process reports to [InferenceGenerationService.start]'s refusal path. */
    private var processImportance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED

    @BeforeEach
    fun setUp() {
        context = mockk()
        every { context.applicationContext } returns context
        every { context.stopService(any()) } returns true
        every { context.startForegroundService(any()) } throws
            ForegroundServiceStartNotAllowedException("background start restricted")

        mockkStatic(Log::class)
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>(), any<Throwable>()) } returns 0

        mockkStatic(ActivityManager::class)
        every { ActivityManager.getMyMemoryState(any()) } answers {
            firstArg<ActivityManager.RunningAppProcessInfo>().importance = processImportance
        }
    }

    @AfterEach
    fun tearDown() {
        InferenceGenerationService.setServicePromoted(false)
        InferenceGenerationService.stop(context)
        unmockkStatic(ActivityManager::class)
        unmockkStatic(Log::class)
    }

    @Test
    fun `start reports refusal without throwing when no service is promoted and the process is background`() {
        processImportance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
        val mark = mark()

        assertFalse(InferenceGenerationService.start(context))
        assertEquals(1, refusedLines(mark, "held=false").size)
    }

    @Test
    fun `refused start ends the reply's hold and stops the service`() {
        processImportance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED

        InferenceGenerationService.start(context)

        verify(exactly = 1) { context.stopService(any()) }
    }

    @Test
    fun `start holds when another foreground service keeps the process at foreground-service importance`() {
        processImportance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
        val mark = mark()

        assertTrue(InferenceGenerationService.start(context))
        assertEquals(1, refusedLines(mark, "held=true").size)
        verify(exactly = 0) { context.stopService(any()) }
    }

    @Test
    fun `start keeps the hold when a promoted service refuses a fresh start`() {
        InferenceGenerationService.setServicePromoted(true)

        assertTrue(InferenceGenerationService.start(context))
        verify(exactly = 0) { context.stopService(any()) }
    }

    @Test
    fun `start surfaces unrelated security failures`() {
        every { context.startForegroundService(any()) } throws SecurityException("invalid service type")

        assertThrows(SecurityException::class.java) {
            InferenceGenerationService.start(context)
        }
    }

    @Test
    fun `a visible process does not count as held for a refused background start`() {
        assertTrue(
            InferenceGenerationService.isHeldAtForegroundServiceImportance(
                ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
            ),
        )
        assertFalse(
            InferenceGenerationService.isHeldAtForegroundServiceImportance(
                ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE,
            ),
        )
    }

    @Test
    fun `stop before promotion is deferred until service is foreground`() {
        val lifecycle = ForegroundServiceLifecycle()
        var starts = 0
        var stops = 0

        lifecycle.start { starts++ }
        lifecycle.stop { stops++ }

        assertEquals(1, starts)
        assertEquals(0, stops)
        assertTrue(lifecycle.promoted { stops++ })
        assertEquals(1, stops)
    }

    @Test
    fun `new generation keeps a pending service start alive`() {
        val lifecycle = ForegroundServiceLifecycle()
        var starts = 0
        var stops = 0

        lifecycle.start { starts++ }
        lifecycle.stop { stops++ }
        lifecycle.start { starts++ }

        assertEquals(1, starts)
        assertFalse(lifecycle.promoted { stops++ })
        assertEquals(0, stops)

        lifecycle.stop { stops++ }
        assertEquals(1, stops)
    }

    @Test
    fun `failed start does not leave a promotion pending`() {
        val lifecycle = ForegroundServiceLifecycle()
        assertThrows(SecurityException::class.java) {
            lifecycle.start { throw SecurityException("invalid service type") }
        }

        var stops = 0
        lifecycle.stop { stops++ }
        assertEquals(1, stops)
    }

    @Test
    fun `stop after promotion immediately stops service`() {
        val lifecycle = ForegroundServiceLifecycle()
        lifecycle.start {}
        assertFalse(lifecycle.promoted {})

        var stops = 0
        lifecycle.stop { stops++ }
        assertEquals(1, stops)
    }

    private fun mark(): Long = (System.nanoTime() % 999_999_999L).also { JandalEvents.record("test", "mark", "id" to it) }

    private fun linesAfter(mark: Long): List<String> {
        JandalEvents.awaitWritesForTest()
        val exported = JandalEvents.exportLines()
        return exported.drop(exported.indexOfLast { " test mark " in it && "id=$mark" in it } + 1)
    }

    private fun refusedLines(mark: Long, held: String): List<String> =
        linesAfter(mark).filter { it.contains("service generation_fg outcome=REFUSED $held") }
}

