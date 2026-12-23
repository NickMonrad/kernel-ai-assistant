package com.kernel.ai.core.inference.diagnostics

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** Days kept on the phone, today included (#3057). */
const val WAKE_DAILY_MAX_DAYS = 7

/** Largest value stored for one field. A bigger value is damage, so it is not stored. */
internal const val WAKE_DAILY_MAX_VALUE = 1_000_000_000_000L

/** Longest gap between two samples that is counted. A longer gap means nothing was sampling, so it is skipped. */
internal const val WAKE_DAILY_MAX_GAP_MS = 2L * 60 * 60 * 1000

/** Battery-use time needed before a per-hour rate is shown. */
internal const val WAKE_DAILY_MIN_RATE_MS = 30L * 60 * 1000

/** Lines read from the summary file. A file with more is cut, so a damaged file cannot grow without limit. */
internal const val WAKE_DAILY_MAX_LINES = 64

private val DAY_KEY = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
private val SENSITIVITY_FIELD = Regex("listen_s[0-9]{1,3}_ms")

/**
 * The only field names the daily summary stores. Values are whole, non-negative numbers.
 * Nothing else is accepted, so no text can reach the file.
 */
object WakeDailyField {
    const val ACCEPTED_AT_ONCE = "accepted_at_once"
    const val ACCEPTED_AFTER_CHECK = "accepted_after_check"
    const val TURNED_DOWN = "turned_down"
    const val NO_SPEECH = "no_speech"
    const val REST_FRAMES = "rest_frames"
    const val ELIGIBLE_FRAMES = "eligible_frames"
    const val LISTEN_MS = "listen_ms"
    const val BATTERY_ON_MS = "battery_on_ms"
    const val BATTERY_ON_POINTS = "battery_on_points"

    /** Listening time for one sensitivity setting, in hundredths (0.85 is 85). */
    fun listenMsFor(sensitivityHundredths: Int): String = "listen_s${sensitivityHundredths}_ms"

    private val FIXED = setOf(
        ACCEPTED_AT_ONCE, ACCEPTED_AFTER_CHECK, TURNED_DOWN, NO_SPEECH,
        REST_FRAMES, ELIGIBLE_FRAMES, LISTEN_MS, BATTERY_ON_MS, BATTERY_ON_POINTS,
    )

    internal fun isAllowed(field: String): Boolean = field in FIXED || SENSITIVITY_FIELD.matches(field)
}

/** Local calendar day (`yyyy-MM-dd`) for a wall-clock time in [zone]. */
fun wakeDayKey(epochMs: Long, zone: ZoneId): String =
    Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate().toString()

internal fun isWakeDayKey(text: String): Boolean =
    DAY_KEY.matches(text) && runCatching { LocalDate.parse(text) }.isSuccess

/** One battery reading: whole percent, and whether the phone was on a charger. */
data class WakeBatteryReading(val percent: Int, val onCharger: Boolean)

/** Battery used between two readings: whole percentage points over a counted time. */
internal data class WakeBatteryStretch(val points: Long, val ms: Long)

/**
 * Battery used between [prev] and [now] over [gapMs]. Counted only when the phone was off the charger at both
 * ends, the gap is sensible, and the level did not rise. A charge that starts and ends between two readings
 * is not seen, so the result is an estimate for the whole phone.
 */
internal fun wakeBatteryStretch(prev: WakeBatteryReading?, now: WakeBatteryReading?, gapMs: Long): WakeBatteryStretch? {
    if (prev == null || now == null || prev.onCharger || now.onCharger) return null
    if (gapMs <= 0L || gapMs > WAKE_DAILY_MAX_GAP_MS) return null
    if (prev.percent !in 0..100 || now.percent !in 0..100) return null
    val points = prev.percent - now.percent
    return if (points < 0) null else WakeBatteryStretch(points.toLong(), gapMs)
}

/**
 * Per-day totals, keyed by day then field. Only allowlisted fields and bounded values are added.
 * Pure: no Android, no disk. The caller owns the clock and the file.
 */
internal class WakeDailyLedger {
    private val days = sortedMapOf<String, MutableMap<String, Long>>()

    /** Adds [amount] to one field of [day]. Anything outside the allowlist or bounds is ignored. */
    fun add(day: String, field: String, amount: Long) {
        if (amount <= 0L || amount > WAKE_DAILY_MAX_VALUE) return
        if (!WakeDailyField.isAllowed(field) || !isWakeDayKey(day)) return
        val fields = days.getOrPut(day) { sortedMapOf() }
        fields[field] = ((fields[field] ?: 0L) + amount).coerceAtMost(WAKE_DAILY_MAX_VALUE)
    }

    /** Keeps only [WAKE_DAILY_MAX_DAYS] days ending on [today]. A date after [today] is dropped too (clock moved back). */
    fun keepWindow(today: String) {
        if (!isWakeDayKey(today)) return
        val oldest = LocalDate.parse(today).minusDays((WAKE_DAILY_MAX_DAYS - 1).toLong()).toString()
        days.keys.removeAll { it < oldest || it > today }
    }

    /** Copy of the totals, oldest day first. */
    fun snapshot(): Map<String, Map<String, Long>> = days.mapValues { it.value.toMap() }

    /** One line per day: `yyyy-MM-dd|field=value|...`. */
    fun toLines(): List<String> = days.map { (day, fields) ->
        (listOf(day) + fields.map { "${it.key}=${it.value}" }).joinToString(separator = "|")
    }

    companion object {
        /** Reads lines written by [toLines]. Bad lines, unknown fields and bad values are skipped, never thrown. */
        fun parse(lines: List<String>): WakeDailyLedger {
            val ledger = WakeDailyLedger()
            for (line in lines.take(WAKE_DAILY_MAX_LINES)) {
                val parts = line.split('|')
                val day = parts.first()
                if (!isWakeDayKey(day)) continue
                for (pair in parts.drop(1)) {
                    val eq = pair.indexOf('=')
                    if (eq <= 0) continue
                    val text = pair.substring(eq + 1)
                    if (text.isEmpty() || text.length > 13 || !text.all { it in '0'..'9' }) continue
                    ledger.add(day, pair.substring(0, eq), text.toLong())
                }
            }
            return ledger
        }
    }
}

/**
 * Plain-text table of the daily totals, newest day first. Battery figures cover the whole phone, not Jandal
 * alone. Battery with Hey Jandal off is not measured, and the header says so.
 */
fun renderWakeDailyTable(days: Map<String, Map<String, Long>>): List<String> {
    val out = mutableListOf(
        "Hey Jandal numbers, last $WAKE_DAILY_MAX_DAYS days, newest first. This phone only; nothing is sent.",
        "Battery %/h is for the whole phone, not Jandal alone. Battery with Hey Jandal off is not measured.",
    )
    if (days.isEmpty()) {
        out += "No Hey Jandal numbers recorded yet."
        return out
    }
    out += "Day         Listen   Rest  At once  After check  Turned down  No speech  Battery %/h  Listen by setting"
    for (day in days.keys.sortedDescending()) {
        val f = days.getValue(day)
        val listen = String.format(Locale.ROOT, "%.1f h", (f[WakeDailyField.LISTEN_MS] ?: 0L) / 3_600_000.0)
        val eligible = f[WakeDailyField.ELIGIBLE_FRAMES] ?: 0L
        val rest = if (eligible > 0L) {
            "${(f[WakeDailyField.REST_FRAMES] ?: 0L) * 100L / eligible}%"
        } else {
            "n/a"
        }
        val batteryMs = f[WakeDailyField.BATTERY_ON_MS] ?: 0L
        val battery = if (batteryMs >= WAKE_DAILY_MIN_RATE_MS) {
            val points = f[WakeDailyField.BATTERY_ON_POINTS] ?: 0L
            String.format(Locale.ROOT, "%.1f", points * 3_600_000.0 / batteryMs)
        } else {
            "n/a"
        }
        val bySetting = f.keys
            .filter { SENSITIVITY_FIELD.matches(it) }
            .sorted()
            .joinToString(separator = ", ") { key ->
                val h = key.substring("listen_s".length, key.length - "_ms".length).toInt()
                String.format(Locale.ROOT, "%d.%02d: %.1f h", h / 100, h % 100, f.getValue(key) / 3_600_000.0)
            }
            .ifEmpty { "-" }
        out += listOf(
            day.padEnd(12),
            listen.padEnd(9),
            rest.padStart(5).padEnd(7),
            (f[WakeDailyField.ACCEPTED_AT_ONCE] ?: 0L).toString().padEnd(9),
            (f[WakeDailyField.ACCEPTED_AFTER_CHECK] ?: 0L).toString().padEnd(14),
            (f[WakeDailyField.TURNED_DOWN] ?: 0L).toString().padEnd(13),
            (f[WakeDailyField.NO_SPEECH] ?: 0L).toString().padEnd(11),
            battery.padEnd(13),
            bySetting,
        ).joinToString(separator = "").trimEnd()
    }
    return out
}
