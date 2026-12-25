package com.kernel.ai.core.inference.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class WakeDailySummaryTest {

    private val lineShape = Regex("""\d{4}-\d{2}-\d{2}(\|[a-z][a-z0-9_]*=[0-9]+)*""")
    private fun day(back: Int): String = LocalDate.of(2026, 12, 23).minusDays(back.toLong()).toString()
    private val hour = 60L * 60 * 1000

    @Test
    fun `keepWindow keeps six days before today and one day after, and reports what it removed`() {
        val ledger = WakeDailyLedger()
        for (back in -2..8) ledger.add(day(back), WakeDailyField.ACCEPTED_AT_ONCE, 1L)

        assertTrue(ledger.keepWindow(day(0)))

        assertEquals((-1..6).map { day(it) }.sorted(), ledger.snapshot().keys.toList())
        assertFalse(ledger.keepWindow(day(0)), "nothing left to remove")
    }

    @Test
    fun `add keeps only allowlisted fields, valid days and bounded non-negative whole numbers`() {
        val ledger = WakeDailyLedger()
        val today = day(0)

        ledger.add(today, "transcript", 5)
        ledger.add(today, "Listen_ms", 5)
        ledger.add(today, WakeDailyField.LISTEN_MS, -3)
        ledger.add(today, WakeDailyField.LISTEN_MS, WAKE_DAILY_MAX_VALUE + 1)
        ledger.add("not a day", WakeDailyField.LISTEN_MS, 4)
        ledger.add(today, WakeDailyField.ACCEPTED_AT_ONCE, 2)

        assertEquals(mapOf(today to mapOf(WakeDailyField.ACCEPTED_AT_ONCE to 2L)), ledger.snapshot())
    }

    @Test
    fun `stored lines hold only allowlisted names and digits`() {
        val ledger = WakeDailyLedger()
        val fields = listOf(
            WakeDailyField.LISTEN_MS, WakeDailyField.REST_FRAMES, WakeDailyField.ELIGIBLE_FRAMES,
            WakeDailyField.ACCEPTED_AT_ONCE, WakeDailyField.CHECK_PASSED_HIGH, WakeDailyField.CHECK_PASSED_LOW,
            WakeDailyField.CHECK_FAILED_HIGH, WakeDailyField.CHECK_FAILED_LOW, WakeDailyField.NO_SPEECH,
            WakeDailyField.ENDED_OTHER, WakeDailyField.BATTERY_ON_MS, WakeDailyField.BATTERY_ON_POINTS,
            WakeDailyField.listenMsFor(85),
        )
        for (f in fields) ledger.add(day(0), f, 7L)

        val lines = ledger.toLines()

        assertEquals(1, lines.size)
        assertTrue(lines.all { lineShape.matches(it) }, "unexpected text in $lines")
        for (pair in lines.single().split('|').drop(1)) {
            assertTrue(WakeDailyField.isAllowed(pair.substringBefore('=')), "field outside allowlist: $pair")
        }
    }

    @Test
    fun `parse skips damaged lines, unknown fields and bad values without throwing`() {
        val parsed = WakeDailyLedger.parse(
            listOf(
                "",
                "garbage",
                "2026-13-40|listen_ms=5",
                "${day(0)}|secret=5|listen_ms=abc|listen_ms=-4|accepted_at_once=3|turned_down_hi=99999999999999999999",
                "${day(1)}|listen_ms=7",
            ),
        )

        assertEquals(
            mapOf(
                day(0) to mapOf(WakeDailyField.ACCEPTED_AT_ONCE to 3L),
                day(1) to mapOf(WakeDailyField.LISTEN_MS to 7L),
            ),
            parsed.snapshot(),
        )
    }

    @Test
    fun `battery counts only off the charger at both ends, with no rise and a sensible gap`() {
        fun r(percent: Int, charger: Boolean = false) = WakeBatteryReading(percent, charger)

        assertNull(wakeBatteryStretch(r(90, charger = true), r(88), hour))
        assertNull(wakeBatteryStretch(r(90), r(88, charger = true), hour))
        assertNull(wakeBatteryStretch(r(90), r(91), hour))
        assertNull(wakeBatteryStretch(r(90), r(88), 0L))
        assertNull(wakeBatteryStretch(r(90), r(88), 3 * hour))
        assertNull(wakeBatteryStretch(null, r(88), hour))
        assertEquals(WakeBatteryStretch(2, hour), wakeBatteryStretch(r(90), r(88), hour))
    }

    @Test
    fun `day key follows the local zone`() {
        val epoch = Instant.parse("2026-12-22T23:30:00Z").toEpochMilli()

        assertEquals("2026-12-22", wakeDayKey(epoch, ZoneOffset.UTC))
        assertEquals("2026-12-23", wakeDayKey(epoch, ZoneOffset.ofHours(13)))
    }

    @Test
    fun `table lists newest first, splits checks by confidence, and says turned down counts checks`() {
        val lines = renderWakeDailyTable(
            mapOf(
                day(1) to mapOf(
                    WakeDailyField.LISTEN_MS to hour,
                    WakeDailyField.listenMsFor(85) to hour,
                    WakeDailyField.REST_FRAMES to 30L,
                    WakeDailyField.ELIGIBLE_FRAMES to 60L,
                    WakeDailyField.ACCEPTED_AT_ONCE to 4L,
                    WakeDailyField.CHECK_PASSED_HIGH to 2L,
                    WakeDailyField.CHECK_PASSED_LOW to 1L,
                    WakeDailyField.CHECK_FAILED_HIGH to 6L,
                    WakeDailyField.CHECK_FAILED_LOW to 5L,
                    WakeDailyField.NO_SPEECH to 3L,
                    WakeDailyField.ENDED_OTHER to 2L,
                    WakeDailyField.BATTERY_ON_MS to hour,
                    WakeDailyField.BATTERY_ON_POINTS to 2L,
                ),
                day(0) to mapOf(WakeDailyField.ACCEPTED_AT_ONCE to 1L),
            ),
        )

        assertTrue(lines.any { it.contains("Turned down counts checks, not wakes") }, lines.joinToString("\n"))
        assertTrue(lines.any { it.startsWith("No speech: woke, but heard nothing") }, lines.joinToString("\n"))
        assertTrue(lines.any { it.startsWith("Kept on this phone; shared only when you export or email it.") || it.contains("Kept on this phone") }, lines.joinToString("\n"))
        assertTrue(lines.any { it.contains("0.75") }, lines.joinToString("\n"))
        val newest = lines.first { it.startsWith(day(0)) }
        val older = lines.first { it.startsWith(day(1)) }
        assertTrue(newest.contains("n/a"), newest)
        assertTrue(older.contains("50%"), older)
        assertTrue(older.contains("1.0 h"), older)
        assertTrue(older.contains("2.0"), older)
        assertTrue(older.contains("0.85: 1.0 h"), older)
        assertTrue(lines.none { it.contains("NaN") || it.contains("Infinity") })
    }

    @Test
    fun `table without data says so`() {
        assertEquals("No Hey Jandal numbers recorded yet.", renderWakeDailyTable(emptyMap()).last())
    }
}
