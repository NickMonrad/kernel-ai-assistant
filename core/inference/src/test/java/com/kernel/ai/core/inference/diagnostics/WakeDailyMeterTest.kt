package com.kernel.ai.core.inference.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Executor

class WakeDailyMeterTest {

    @TempDir
    lateinit var dir: File

    private val hour = 60L * 60 * 1000
    private val today = "2026-12-23"
    private val lineShape = Regex("""\d{4}-\d{2}-\d{2}(\|[a-z][a-z0-9_]*=[0-9]+)*""")
    private val zone: ZoneId = ZoneOffset.UTC
    private var wall = Instant.parse("2026-12-23T10:00:00Z").toEpochMilli()
    private var elapsed = 1_000_000L
    private var reading: WakeBatteryReading? = WakeBatteryReading(90, false)
    private var batteryThrows = false
    private val events = mutableListOf<Map<String, Any?>>()
    private lateinit var file: File
    private lateinit var meter: WakeDailyMeter

    @BeforeEach
    fun setUp() {
        file = File(dir, WAKE_DAILY_FILE_NAME)
        meter = newMeter()
        meter.load()
    }

    // Synchronous executor: every task runs at once, in call order, so results are checked right away.
    private fun newMeter() = WakeDailyMeter(
        file = file,
        zone = { zone },
        wallClockMs = { wall },
        elapsedMs = { elapsed },
        battery = {
            if (batteryThrows) throw IllegalStateException("battery unreadable")
            reading
        },
        executor = Executor { it.run() },
        recordAcceptedWake = { events += it },
    )

    private fun counts(rest: Long, eligible: Long, high: Long) = WakeDailyCounts(rest, eligible, high)

    private fun savedDay(day: String): Map<String, Long> =
        WakeDailyLedger.parse(file.readLines()).snapshot().getValue(day)

    private fun writeSavedFile(vararg lines: String) = file.writeText(lines.joinToString("") { it + "\n" })

    @Test
    fun `hourly checkpoint and stop write listening, rest, wakes and battery for the day`() {
        val id = meter.runStarted(85)
        elapsed += hour
        assertTrue(meter.checkpointDue())
        assertFalse(meter.checkpointDue(), "not due again straight away")
        reading = WakeBatteryReading(88, false)
        meter.checkpoint(id, counts(40, 100, 2))

        elapsed += hour / 2
        reading = WakeBatteryReading(87, false)
        meter.runStopped(id, counts(50, 150, 2))

        val fields = savedDay(today)
        assertEquals(hour + hour / 2, fields[WakeDailyField.LISTEN_MS])
        assertEquals(hour + hour / 2, fields[WakeDailyField.listenMsFor(85)])
        assertEquals(50L, fields[WakeDailyField.REST_FRAMES])
        assertEquals(150L, fields[WakeDailyField.ELIGIBLE_FRAMES])
        assertEquals(2L, fields[WakeDailyField.ACCEPTED_AT_ONCE])
        // 90 to 88 over an hour, then 88 to 87 over half an hour: 3 points over 90 minutes.
        assertEquals(3L, fields[WakeDailyField.BATTERY_ON_POINTS])
        assertEquals(hour + hour / 2, fields[WakeDailyField.BATTERY_ON_MS])
    }

    @Test
    fun `a day change during listening moves new time to the new day and leaves the old day alone`() {
        wall = Instant.parse("2026-12-23T23:00:00Z").toEpochMilli()
        val id = meter.runStarted(85)
        elapsed += hour
        meter.checkpoint(id, counts(0, 0, 0)) // sampled at 23:00 on 23 Dec: the hour is counted there
        elapsed += hour
        wall += 2 * hour // sampled at 01:00 on 24 Dec: the hour is counted there
        meter.checkpoint(id, counts(0, 0, 0))
        meter.runStopped(id, counts(0, 0, 0))

        val days = WakeDailyLedger.parse(file.readLines()).snapshot()
        assertEquals(hour, days.getValue("2026-12-23").getValue(WakeDailyField.LISTEN_MS))
        assertEquals(hour, days.getValue("2026-12-24").getValue(WakeDailyField.LISTEN_MS))
    }

    @Test
    fun `a clock moved back does not produce negative numbers`() {
        val id = meter.runStarted(85)
        elapsed += hour
        wall -= 3 * 24 * hour
        meter.checkpoint(id, counts(10, 20, 0))
        meter.runStopped(id, counts(5, 5, 0))

        val text = file.readText()
        assertTrue(!text.contains("=-"), "negative number written: $text")
        assertTrue(file.readLines().all { lineShape.matches(it) }, text)
    }

    @Test
    fun `a gap longer than the counted limit is not counted as listening`() {
        val id = meter.runStarted(85)
        elapsed += 5 * hour
        meter.runStopped(id, counts(0, 0, 0))

        assertNull(WakeDailyLedger.parse(file.readLines()).snapshot()[today]?.get(WakeDailyField.LISTEN_MS))
    }

    @Test
    fun `a late stop for an older run does not close the newer run`() {
        val first = meter.runStarted(85)
        elapsed += hour
        val second = meter.runStarted(90)
        meter.runStopped(first, counts(10, 10, 10)) // ignored: the older run is already replaced
        elapsed += hour
        meter.runStopped(second, counts(0, 0, 0))

        val fields = savedDay(today)
        assertEquals(hour, fields[WakeDailyField.listenMsFor(90)])
        assertNull(fields[WakeDailyField.listenMsFor(85)])
    }

    @Test
    fun `accepted wakes are recorded with allowlisted values only when noted, and each end is counted by outcome`() {
        meter.runStarted(85)
        meter.noteActivation(generationId = 7L, confidence = 0.874f, path = WakePath.HIGH, sensitivity = 85)

        meter.captureEnded(generationId = 8L, outcome = WakeCaptureOutcome.NO_SPEECH) // not the noted wake
        assertTrue(events.isEmpty())

        meter.captureEnded(generationId = 7L, outcome = WakeCaptureOutcome.NO_SPEECH)
        val event = events.single()
        assertEquals(0.87, event["confidence"])
        assertEquals(WakePath.HIGH, event["path"])
        assertEquals(0.85, event["sensitivity"])
        assertEquals(false, event["speech"])
        for (value in event.values) {
            assertTrue(sanitizeJandalValue(value) != JANDAL_EVENT_REDACTED, "value would be redacted: $value")
        }

        meter.noteActivation(generationId = 9L, confidence = 0.80f, path = WakePath.LOW, sensitivity = 85)
        meter.captureEnded(generationId = 9L, outcome = WakeCaptureOutcome.SPEECH)
        assertEquals(true, events.last()["speech"])
        assertEquals(WakePath.LOW, events.last()["path"])

        meter.captureEnded(generationId = 10L, outcome = WakeCaptureOutcome.OTHER)

        // Written at capture end, with no detector stop: a process kill now keeps these counts.
        val fields = savedDay(today)
        assertEquals(2L, fields[WakeDailyField.NO_SPEECH])
        assertEquals(1L, fields[WakeDailyField.ENDED_OTHER])
    }

    @Test
    fun `speech checks are split at the 75 mark and drained into the day`() {
        val id = meter.runStarted(85)
        meter.noteCheck(0.75f, true)
        meter.noteCheck(0.746f, true) // just under the split: counts as below 0.75
        meter.noteCheck(0.70f, true)
        meter.noteCheck(0.90f, false)
        meter.noteCheck(0.60f, false)
        meter.runStopped(id, counts(0, 0, 0))

        val fields = savedDay(today)
        assertEquals(1L, fields[WakeDailyField.CHECK_PASSED_HIGH])
        assertEquals(2L, fields[WakeDailyField.CHECK_PASSED_LOW])
        assertEquals(1L, fields[WakeDailyField.CHECK_FAILED_HIGH])
        assertEquals(1L, fields[WakeDailyField.CHECK_FAILED_LOW])
    }

    @Test
    fun `a battery that cannot be read keeps listening and the no-speech count`() {
        batteryThrows = true
        val id = meter.runStarted(85)
        elapsed += hour
        meter.checkpoint(id, counts(0, 0, 0))
        elapsed += hour
        meter.runStopped(id, counts(0, 0, 0))
        meter.captureEnded(generationId = 1L, outcome = WakeCaptureOutcome.NO_SPEECH)

        val fields = savedDay(today)
        assertEquals(2 * hour, fields[WakeDailyField.LISTEN_MS], "listening is kept without a battery reading")
        assertNull(fields[WakeDailyField.BATTERY_ON_MS])
        assertEquals(1L, fields[WakeDailyField.NO_SPEECH])
    }

    @Test
    fun `loading the file drops days outside the window and rewrites it, even if the detector never runs`() {
        writeSavedFile("2026-12-10|listen_ms=3600000", "2026-12-23|listen_ms=3600000", "2026-12-24|listen_ms=60000", "2026-12-25|listen_ms=60000")

        meter = newMeter()
        meter.load()

        val text = file.readText()
        assertFalse(text.contains("2026-12-10"), text)
        assertFalse(text.contains("2026-12-25"), text)
        assertTrue(text.contains("2026-12-23"), text)
        assertTrue(text.contains("2026-12-24"), "one day ahead is kept: $text")
    }

    @Test
    fun `a write drops days that fell outside the window after a clock change`() {
        writeSavedFile("2026-12-23|listen_ms=3600000")
        meter = newMeter()
        meter.load()

        wall = Instant.parse("2027-01-10T10:00:00Z").toEpochMilli()
        val id = meter.runStarted(85)
        elapsed += hour
        meter.checkpoint(id, counts(0, 0, 0))

        assertFalse(file.readText().contains("2026-12-23"), file.readText())
    }

    @Test
    fun `export drops days outside the window and does not show them`() {
        writeSavedFile("2026-12-23|listen_ms=3600000")
        meter = newMeter()
        meter.load()

        wall = Instant.parse("2027-01-10T10:00:00Z").toEpochMilli()
        val lines = meter.exportLines()

        assertTrue(lines.none { it.startsWith("2026-12-23") }, lines.joinToString("\n"))
        assertFalse(file.readText().contains("2026-12-23"), file.readText())
    }

    @Test
    fun `a damaged saved file starts empty and exports the empty table`() {
        file.writeText("\u0000garbage\n2026-12-23|listen_ms=abc|secret=1\n")
        meter = newMeter()
        meter.load()

        assertEquals("No Hey Jandal numbers recorded yet.", meter.exportLines().last())
    }

    @Test
    fun `saved file holds only allowlisted names and digits after a full run`() {
        val id = meter.runStarted(85)
        elapsed += hour
        reading = WakeBatteryReading(80, false)
        meter.checkpoint(id, counts(3, 9, 1))
        meter.noteCheck(0.8f, true)
        meter.runStopped(id, counts(4, 10, 2))

        val lines = file.readLines()
        assertTrue(lines.isNotEmpty())
        assertTrue(lines.all { lineShape.matches(it) }, "unexpected text in $lines")
        for (line in lines) {
            for (pair in line.split('|').drop(1)) {
                assertTrue(WakeDailyField.isAllowed(pair.substringBefore('=')), "field outside allowlist: $pair")
            }
        }
    }

    @Test
    fun `export shows the day table after a run`() {
        val id = meter.runStarted(85)
        elapsed += hour
        meter.runStopped(id, counts(0, 0, 1))

        val lines = meter.exportLines()
        assertTrue(lines.any { it.startsWith(today) && it.contains("1.0 h") }, lines.joinToString("\n"))
    }
}
