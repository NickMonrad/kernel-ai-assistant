package com.kernel.ai.core.inference

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.util.Log
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class InferenceLoadingServiceTest {
    @Test
    fun `start tolerates temporary foreground-service background-start restriction`() {
        val context = mockk<Context>()
        every { context.startForegroundService(any()) } throws
            ForegroundServiceStartNotAllowedException("background start restricted")

        mockkStatic(Log::class)
        every { Log.w(any(), any(), any<Throwable>()) } returns 0

        try {
            InferenceLoadingService.start(context)
        } finally {
            unmockkStatic(Log::class)
        }

        verify(exactly = 1) { context.startForegroundService(any()) }
    }

    @Test
    fun `refused loading start is recorded as a loading_fg refusal`() {
        val context = mockk<Context>()
        every { context.startForegroundService(any()) } throws
            ForegroundServiceStartNotAllowedException("background start restricted")
        val mark = mark()

        mockkStatic(Log::class)
        every { Log.w(any(), any(), any<Throwable>()) } returns 0
        try {
            InferenceLoadingService.start(context)
        } finally {
            unmockkStatic(Log::class)
        }

        assertEquals(1, linesAfter(mark).count { it.contains("service loading_fg outcome=REFUSED") })
    }

    @Test
    fun `start surfaces unrelated security failures`() {
        val context = mockk<Context>()
        every { context.startForegroundService(any()) } throws SecurityException("invalid service type")

        assertThrows(SecurityException::class.java) {
            InferenceLoadingService.start(context)
        }
    }

    private fun mark(): Long = (System.nanoTime() % 999_999_999L).also { JandalEvents.record("test", "mark", "id" to it) }

    private fun linesAfter(mark: Long): List<String> {
        JandalEvents.awaitWritesForTest()
        val exported = JandalEvents.exportLines()
        return exported.drop(exported.indexOfLast { " test mark " in it && "id=$mark" in it } + 1)
    }
}
