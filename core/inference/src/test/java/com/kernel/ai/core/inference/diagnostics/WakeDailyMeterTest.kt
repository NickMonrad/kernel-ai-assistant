package com.kernel.ai.core.inference.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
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
    private val lineShape = Regex("""\d{4}-\d{2}-\d{2}(\|[a-z][a-z0-9_]*=[0-9]+)*""")
    private val zone: ZoneId = ZoneOffset.UTC
    private var wall = Instant.parse("2026-12-23T10:00:00Z").toEpochMilli()
    private var elapsed = 1_000_000L
    private var reading: WakeBatteryReading? = WakeBatteryReading(90, false)
    private val events = mutableListOf<Map<String, Any?>>()
    private lateinit var file: File
    private lateinit var meter: WakeDailyMeter

    @BeforeEach
    fun setUp() {
        file = File(dir, WAKE_DAILY_FILE_NAME)
        // Synchronous executor: every task runs at once, in call order, so results are checked right away.
        meter = WakeDailyMeter(
            file = file,
            zone = { zone },
            wallClockMs = { wall },
            elapsedMs = { elapsed },
            battery = { reading },
            executor = Executor { it.run() },
            recordAcceptedWake = { events += it },
        )
        meter.load()
    }

    private fun savedDay(day: String): Map<String, Long> =
        WakeDailyLedger.parse(file.readLines()).snapshot().getValue(day)

    @Test
    fun `hourly checkpoint and stop write listening, rest, wakes and battery for the day`() {
        meter.runStarted(85)
        elapsed += hour
        reading = WakeBatteryReading(88, false)
        meter.checkpointIfDue(elapsed, rest = 40, eligible = 100, high = 2, verified = 1, rejects = 3)

        elapsed += hour / 2
        reading = WakeBatteryReading(87, false)
        meter.runStopped(rest = 50, eligible = 150, high = 2, verified = 1, rejects = 3)

        val fields = savedDay("2026-12-23")
        assertEquals(hour + hour / 2, fields[WakeDailyField.LISTEN_MS])
        assertEquals(hour + hour / 2, fields[WakeDailyField.listenMsFor(85)])
        assertEquals(50L, fields[WakeDailyField.REST_FRAMES])
        assertEquals(150L, fields[WakeDailyField.ELIGIBLE_FRAMES])
        assertEquals(2L, fields[WakeDailyField.ACCEPTED_AT_ONCE])
        assertEquals(1L, fields[WakeDailyField.ACCEPTED_AFTER_CHECK])
        assertEquals(3L, fields[WakeDailyField.TURNED_DOWN])
        // 90 to 88 over an hour, then 88 to 87 over half an hour: 3 points over 90 minutes.
        assertEquals(3L, fields[WakeDailyField.BATTERY_ON_POINTS])
        assertEquals(hour + hour / 2, fields[WakeDailyField.BATTERY_ON_MS])
    }

    @Test
    fun `a day change during listening moves new time to the new day and leaves the old day alone`() {
        wall = Instant.parse("2026-12-23T23:00:00Z").toEpochMilli()
        meter.runStarted(85)
        elapsed += hour
        meter.checkpointIfDue(elapsed, 0, 0, 0, 0, 0) // sampled at 23:00 on 23 Dec: the hour is counted there
        elapsed += hour
        wall += 2 * hour // sampled at 01:00 on 24 Dec: the hour is counted there
        meter.checkpointIfDue(elapsed, 0, 0, 0, 0, 0)
        meter.runStopped(0, 0, 0, 0, 0)

        val days = WakeDailyLedger.parse(file.readLines()).snapshot()
        assertEquals(hour, days.getValue("2026-12-23").getValue(WakeDailyField.LISTEN_MS))
        assertEquals(hour, days.getValue("2026-12-24").getValue(WakeDailyField.LISTEN_MS))
    }

    @Test
    fun `a clock moved back does not produce negative numbers or lose the window`() {
        meter.runStarted(85)
        elapsed += hour
        wall -= 3 * 24 * hour
        meter.checkpointIfDue(elapsed, rest = 10, eligible = 20, high = 0, verified = 0, rejects = 0)
        meter.runStopped(rest = 5, eligible = 5, high = 0, verified = 0, rejects = 0)

        val text = file.readText()
        assertTrue(!text.contains("=-"), "negative number written: $text")
        assertTrue(file.readLines().all { lineShape.matches(it) }, text)
    }

    @Test
    fun `a gap longer than the counted limit is not counted as listening`() {
        meter.runStarted(85)
        elapsed += 5 * hour
        meter.runStopped(0, 0, 0, 0, 0)

        val saved = WakeDailyLedger.parse(file.readLines()).snapshot()
        assertNull(saved["2026-12-23"]?.get(WakeDailyField.LISTEN_MS))
    }

    @Test
    fun `accepted wake is recorded once with allowlisted values, and a silent capture counts as no speech`() {
        meter.runStarted(85)
        meter.noteActivation(generationId = 7L, confidence = 0.874f, path = WakePath.HIGH, sensitivity = 85)

        meter.captureEnded(generationId = 8L, speech = false) // another wake: nothing recorded for it
        assertTrue(events.isEmpty())

        meter.captureEnded(generationId = 7L, speech = false)
        val event = events.single()
        assertEquals(0.87, event["confidence"])
        assertEquals(WakePath.HIGH, event["path"])
        assertEquals(0.85, event["sensitivity"])
        assertEquals(false, event["speech"])
        for (value in event.values) {
            assertTrue(sanitizeJandalValue(value) != JANDAL_EVENT_REDACTED, "value would be redacted: $value")
        }

        meter.runStopped(0, 0, 0, 0, 0)
        // Both silent captures count as no speech; only the matched wake got an event.
        assertEquals(2L, savedDay("2026-12-23")[WakeDailyField.NO_SPEECH])
    }

    @Test
    fun `saved file holds only allowlisted names and digits after a full run`() {
        meter.runStarted(85)
        elapsed += hour
        reading = WakeBatteryReading(80, false)
        meter.checkpointIfDue(elapsed, 3, 9, 1, 1, 1)
        meter.runStopped(4, 10, 2, 1, 1)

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
    fun `a damaged saved file starts empty and does not crash`() {
        file.writeText("\u0000garbage\n2026-12-23|listen_ms=abc|secret=1\n")
        meter = WakeDailyMeter(
            file = file,
            zone = { zone },
            wallClockMs = { wall },
            elapsedMs = { elapsed },
            battery = { reading },
            executor = Executor { it.run() },
            recordAcceptedWake = { events += it },
        )
        meter.load()

        assertEquals(listOf("Hey Jandal numbers, last 7 days, newest first. This phone only; nothing is sent.",
            "Battery %/h is for the whole phone, not Jandal alone. Battery with Hey Jandal off is not measured.",
            "No Hey Jandal numbers recorded yet."), meter.exportLines())
    }

    @Test
    fun `export shows the day table after a run`() {
        meter.runStarted(85)
        elapsed += hour
        meter.runStopped(0, 0, 1, 0, 0)

        val lines = meter.exportLines()
        assertTrue(lines.any { it.startsWith("2026-12-23") && it.contains("1.0 h") }, lines.joinToString("\n"))
    }
}
