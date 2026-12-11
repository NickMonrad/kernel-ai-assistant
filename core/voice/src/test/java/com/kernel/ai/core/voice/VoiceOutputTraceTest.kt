package com.kernel.ai.core.voice

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VoiceOutputTraceTest {
    @AfterEach
    fun tearDown() {
        VoiceOutputTrace.enabled = false
        VoiceOutputTrace.sink = null
    }

    @Test
    fun `line has engine, cleaned length and single-line text`() {
        assertEquals(
            listOf("speaking_started engine=sherpa chars=19 part=1/1 text=It's 4:21 pm. Sweet"),
            VoiceOutputTrace.lines("sherpa", "It's 4:21 pm.\n Sweet"),
        )
    }

    @Test
    fun `long text is split into numbered parts that join back`() {
        val text = "a".repeat(VoiceOutputTrace.MAX_TEXT_PER_LINE + 10)
        val lines = VoiceOutputTrace.lines("inflect", text)
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("speaking_started engine=inflect chars=${text.length} part=1/2 text="))
        assertTrue(lines[1].startsWith("speaking_started engine=inflect chars=${text.length} part=2/2 text="))
        assertEquals(text, lines.joinToString("") { it.substringAfter(" text=") })
    }

    @Test
    fun `nothing is traced unless the app enables it`() {
        val seen = mutableListOf<String>()
        VoiceOutputTrace.sink = { seen += it }
        VoiceOutputTrace.speakingStarted("sherpa", "hello")
        assertEquals(emptyList<String>(), seen)
        VoiceOutputTrace.enabled = true
        VoiceOutputTrace.speakingStarted("sherpa", "hello")
        assertEquals(listOf("speaking_started engine=sherpa chars=5 part=1/1 text=hello"), seen)
    }

    @Test
    fun `timing lines carry engine, memory and milliseconds`() {
        val proc = VoiceOutputTrace.ProcMem(rssMb = 2100L, hwmMb = 2300L)
        assertEquals(
            "TTS first audio engine=inflect ms=812 firstSentenceMs=300 sentenceToPcmMs=512 chunkSynthMs=? chunkAudioMs=? rssMb=2100 hwmMb=2300",
            VoiceOutputTrace.firstAudioLine("inflect", 812L, 300L, proc),
        )
        assertEquals(
            "TTS first audio engine=kokoro ms=812 firstSentenceMs=? sentenceToPcmMs=? chunkSynthMs=? chunkAudioMs=? rssMb=? hwmMb=?",
            VoiceOutputTrace.firstAudioLine("kokoro", 812L, null, VoiceOutputTrace.ProcMem(null, null)),
        )
        assertEquals(
            "TTS load engine=kokoro memAvailBefore=1529 memAvailAfter=812 " +
                "rssBeforeMb=1900 rssAfterMb=2100 hwmBeforeMb=1950 hwmAfterMb=2300 ms=4100",
            VoiceOutputTrace.loadLine(
                "kokoro",
                1529L,
                812L,
                VoiceOutputTrace.ProcMem(1900L, 1950L),
                VoiceOutputTrace.ProcMem(2100L, 2300L),
                4100L,
            ),
        )
        assertEquals(
            "TTS load engine=inflect memAvailBefore=? memAvailAfter=? " +
                "rssBeforeMb=? rssAfterMb=? hwmBeforeMb=? hwmAfterMb=? ms=90",
            VoiceOutputTrace.loadLine(
                "inflect",
                null,
                null,
                VoiceOutputTrace.ProcMem(null, null),
                VoiceOutputTrace.ProcMem(null, null),
                90L,
            ),
        )
    }

    @Test
    fun `gap line and reply summary carry engine, counts and milliseconds`() {
        assertEquals("TTS gap engine=inflect gapMs=340", VoiceOutputTrace.gapLine("inflect", 340L))
        assertEquals(
            "TTS reply engine=inflect chunks=6 gaps=2 maxGapMs=410 totalGapMs=520 underruns=3",
            VoiceOutputTrace.replySummaryLine("inflect", 6, 2, 410L, 520L, 3),
        )
        assertEquals(
            "TTS reply engine=sherpa chunks=1 gaps=0 maxGapMs=0 totalGapMs=0 underruns=0",
            VoiceOutputTrace.replySummaryLine("sherpa", 1, 0, 0L, 0L, 0),
        )
    }

    @Test
    fun `meter counts only starvation longer than the jitter threshold`() {
        val rate = 1_000 // 1 kHz so one sample is one millisecond
        val meter = PlaybackGapMeter(rate)
        // First waveform: 100 ms of audio, arrives at t=0. Not a gap (nothing played before it).
        assertEquals(0L, meter.onWaveform(0L, 100))
        // Next arrives at t=150 ms, after the first ended at 100 ms: 50 ms starvation.
        assertEquals(50_000_000L, meter.onWaveform(150_000_000L, 100))
        // Next arrives at t=200 ms; the second played until 250 ms, so it arrives early: no gap.
        assertEquals(0L, meter.onWaveform(200_000_000L, 100))
        // Next arrives at t=260 ms; the third ends at 350 ms, so it is early again.
        assertEquals(0L, meter.onWaveform(260_000_000L, 100))
        // The third ends at 450 ms; this one arrives 10 ms later, under the 20 ms threshold: not counted.
        assertEquals(0L, meter.onWaveform(460_000_000L, 100))
        assertEquals(5, meter.chunks)
        assertEquals(1, meter.gaps)
        assertEquals(50_000_000L, meter.maxGapNanos)
        assertEquals(50_000_000L, meter.totalGapNanos)
    }

    @Test
    fun `meter totals several gaps and keeps the largest`() {
        val meter = PlaybackGapMeter(1_000)
        meter.onWaveform(0L, 100) // ends at 100 ms
        meter.onWaveform(120_000_000L, 100) // gap 20 ms (threshold is inclusive), ends at 220 ms
        meter.onWaveform(400_000_000L, 100) // gap 180 ms, ends at 500 ms
        assertEquals(2, meter.gaps)
        assertEquals(180_000_000L, meter.maxGapNanos)
        assertEquals(200_000_000L, meter.totalGapNanos)
    }
}
