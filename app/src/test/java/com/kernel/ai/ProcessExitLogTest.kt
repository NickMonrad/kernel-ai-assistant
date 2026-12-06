package com.kernel.ai

import android.app.ApplicationExitInfo
import android.content.SharedPreferences
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.diagnostics.ProcessExitKind
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProcessExitLogTest {

    private fun exitInfo(timestamp: Long, reason: Int, pssKb: Int, pid: Int = 4242): ApplicationExitInfo {
        val info = mockk<ApplicationExitInfo>()
        every { info.timestamp } returns timestamp
        every { info.pid } returns pid
        every { info.reason } returns reason
        every { info.importance } returns 125
        every { info.pss } returns pssKb.toLong()
        every { info.rss } returns pssKb.toLong() + 1
        return info
    }

    private fun prefsBackedBy(values: MutableMap<String, Long>): SharedPreferences {
        val editor = mockk<SharedPreferences.Editor>()
        every { editor.putLong(any(), any()) } answers {
            values[firstArg()] = secondArg()
            editor
        }
        every { editor.commit() } returns true
        val prefs = mockk<SharedPreferences>()
        every { prefs.getLong(any(), any()) } answers { values[firstArg()] ?: secondArg() }
        every { prefs.edit() } returns editor
        return prefs
    }

    @Test
    fun `last process exit is recorded once per exit timestamp`() {
        val prefs = prefsBackedBy(mutableMapOf())
        // A memory figure no other test uses, so the export lines below can only come from this test.
        val pssKb = 987_654
        val exits = listOf(exitInfo(timestamp = 5_000L, reason = ApplicationExitInfo.REASON_LOW_MEMORY, pssKb = pssKb))

        logLastProcessExitOnce(exits, prefs)
        logLastProcessExitOnce(exits, prefs)

        val lines = JandalEvents.exportLines().filter { it.contains("pss_kb=$pssKb") }
        assertEquals(1, lines.size, lines.toString())
        assertTrue(lines.single().contains("process exit_reason"), lines.single())
        assertTrue(lines.single().contains("reason=LOW_MEMORY"), lines.single())
    }

    @Test
    fun `an exit whose timestamp is earlier than the last logged one is still recorded`() {
        val prefs = prefsBackedBy(mutableMapOf())
        val pssKb = 987_655
        logLastProcessExitOnce(
            listOf(exitInfo(timestamp = 9_000L, reason = ApplicationExitInfo.REASON_OTHER, pssKb = pssKb)),
            prefs,
        )
        // The wall clock stepped backwards: the later exit carries an earlier timestamp.
        logLastProcessExitOnce(
            listOf(exitInfo(timestamp = 3_000L, reason = ApplicationExitInfo.REASON_LOW_MEMORY, pssKb = pssKb, pid = 5151)),
            prefs,
        )

        val lines = JandalEvents.exportLines().filter { it.contains("pss_kb=$pssKb") }
        assertEquals(2, lines.size, lines.toString())
    }

    @Test
    fun `exits sharing a timestamp but not a pid are both recorded`() {
        val prefs = prefsBackedBy(mutableMapOf())
        val pssKb = 987_656
        logLastProcessExitOnce(
            listOf(exitInfo(timestamp = 7_000L, reason = ApplicationExitInfo.REASON_LOW_MEMORY, pssKb = pssKb, pid = 6001)),
            prefs,
        )
        logLastProcessExitOnce(
            listOf(exitInfo(timestamp = 7_000L, reason = ApplicationExitInfo.REASON_LOW_MEMORY, pssKb = pssKb, pid = 6002)),
            prefs,
        )

        val lines = JandalEvents.exportLines().filter { it.contains("pss_kb=$pssKb") }
        assertEquals(2, lines.size, lines.toString())
    }

    @Test
    fun `exit reasons map to fixed kinds and unlisted reasons to OTHER`() {
        assertEquals(ProcessExitKind.LOW_MEMORY, processExitKind(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertEquals(ProcessExitKind.ANR, processExitKind(ApplicationExitInfo.REASON_ANR))
        assertEquals(ProcessExitKind.OTHER, processExitKind(ApplicationExitInfo.REASON_OTHER))
    }
}
