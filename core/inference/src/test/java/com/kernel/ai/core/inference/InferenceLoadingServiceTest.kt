package com.kernel.ai.core.inference

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.util.Log
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class InferenceLoadingServiceTest {
    private val context = mockk<Context>()

    @BeforeEach
    fun setUp() {
        every { context.startForegroundService(any()) } throws
            ForegroundServiceStartNotAllowedException("background start restricted")
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Test
    fun `refused loading start is recorded as a loading_fg refusal`() {
        val mark = mark()

        InferenceLoadingService.start(context)

        assertEquals(1, linesAfter(mark).count { it.contains("service loading_fg outcome=REFUSED") })
    }

    private fun mark(): Long = (System.nanoTime() % 999_999_999L).also { JandalEvents.record("test", "mark", "id" to it) }

    private fun linesAfter(mark: Long): List<String> {
        JandalEvents.awaitWritesForTest()
        val exported = JandalEvents.exportLines()
        return exported.drop(exported.indexOfLast { " test mark " in it && "id=$mark" in it } + 1)
    }
}
