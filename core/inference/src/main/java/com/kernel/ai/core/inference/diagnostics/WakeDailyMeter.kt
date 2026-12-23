package com.kernel.ai.core.inference.diagnostics

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.ZoneId
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** File under filesDir holding the daily Hey Jandal summary (#3057). */
const val WAKE_DAILY_FILE_NAME = "wake_daily.txt"

/** Hourly checkpoint interval. The file is written at most once per checkpoint, plus once when the detector stops. */
internal const val WAKE_DAILY_CHECKPOINT_MS = 60L * 60 * 1000

private const val WAKE_DAILY_EXPORT_WAIT_MS = 5_000L

/** Largest file that is read back. A bigger file is ignored and replaced on the next write. */
private const val WAKE_DAILY_MAX_FILE_BYTES = 16L * 1024

/** Which detector path accepted a wake. Fixed enum values only. */
enum class WakePath { HIGH, LOW }

/**
 * Counts Hey Jandal listening for the daily summary (#3057). Detector-side calls only pass primitives and
 * increment nothing themselves; the detector's own counters are read at checkpoints. Disk work and battery reads run
 * on [executor], never on the detection thread. Every call is safe when the meter is not installed.
 */
internal class WakeDailyMeter(
    private val file: File?,
    private val zone: () -> ZoneId,
    private val wallClockMs: () -> Long,
    private val elapsedMs: () -> Long,
    private val battery: () -> WakeBatteryReading?,
    private val executor: Executor,
    private val recordAcceptedWake: (Map<String, Any?>) -> Unit,
) {
    private class Activation(val generationId: Long, val confidenceHundredths: Int, val path: WakePath, val sensitivity: Int)

    /** Detector run in progress. Touched only on [executor]. */
    private class RunState(
        val sensitivity: Int,
        var elapsed: Long,
        var rest: Long,
        var eligible: Long,
        var high: Long,
        var verified: Long,
        var rejects: Long,
        var battery: WakeBatteryReading?,
    )

    private val lock = Any()
    private var pending: Activation? = null // guarded by lock

    @Volatile
    private var lastCheckpointElapsed = 0L

    // Touched only on the executor thread.
    private var ledger = WakeDailyLedger()
    private var run: RunState? = null

    /** Reads the saved file in the background. Tasks run in order, so later tasks see the loaded ledger. */
    fun load() {
        executor.execute {
            ledger = readLedger()
            ledger.keepWindow(wakeDayKey(wallClockMs(), zone()))
        }
    }

    /** A detector run started with [sensitivity] (threshold in hundredths). */
    fun runStarted(sensitivity: Int) {
        val now = elapsedMs()
        lastCheckpointElapsed = now
        executor.execute {
            run = RunState(sensitivity, now, 0L, 0L, 0L, 0L, 0L, battery())
        }
    }

    /**
     * Called from the detection loop with its counters. Cheap compare on most frames; once an hour it hands
     * the totals to the executor. Allocates only when a checkpoint is due.
     */
    fun checkpointIfDue(elapsed: Long, rest: Long, eligible: Long, high: Long, verified: Long, rejects: Long) {
        if (elapsed - lastCheckpointElapsed < WAKE_DAILY_CHECKPOINT_MS) return
        lastCheckpointElapsed = elapsed
        val wall = wallClockMs()
        executor.execute { sample(elapsed, wall, rest, eligible, high, verified, rejects, final = false) }
    }

    /** The detector run ended. Writes the summary now, so a service stop leaves the file current. */
    fun runStopped(rest: Long, eligible: Long, high: Long, verified: Long, rejects: Long) {
        val now = elapsedMs()
        val wall = wallClockMs()
        executor.execute { sample(now, wall, rest, eligible, high, verified, rejects, final = true) }
    }

    /** The detector accepted a wake and is about to call back. Kept until the capture ends. */
    fun noteActivation(generationId: Long, confidence: Float, path: WakePath, sensitivity: Int) {
        val hundredths = Math.round(confidence * 100f)
        synchronized(lock) { pending = Activation(generationId, hundredths, path, sensitivity) }
    }

    /**
     * The capture that a wake started has ended. [speech] is true when a transcript came back. Records one
     * `accepted` event for the wake, and counts a no-speech wake for the day.
     */
    fun captureEnded(generationId: Long, speech: Boolean) {
        val act = synchronized(lock) {
            val p = pending
            if (p != null && p.generationId == generationId) {
                pending = null
                p
            } else {
                null
            }
        }
        if (act != null) {
            recordAcceptedWake(
                mapOf(
                    "confidence" to act.confidenceHundredths / 100.0,
                    "path" to act.path,
                    "sensitivity" to act.sensitivity / 100.0,
                    "speech" to speech,
                ),
            )
        }
        if (!speech) {
            val wall = wallClockMs()
            executor.execute { ledger.add(wakeDayKey(wall, zone()), WakeDailyField.NO_SPEECH, 1L) }
        }
    }

    /** Table lines for Export logs. Waits briefly for queued work and prunes to the 7-day window first. */
    fun exportLines(): List<String> {
        val wall = wallClockMs()
        val future = CompletableFuture.supplyAsync({
            ledger.keepWindow(wakeDayKey(wall, zone()))
            renderWakeDailyTable(ledger.snapshot())
        }, executor)
        return try {
            future.get(WAKE_DAILY_EXPORT_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            listOf("Hey Jandal daily numbers are not available right now.")
        }
    }

    /** Executor thread only. Adds the listening, rest and battery since the last sample of this run. */
    private fun sample(elapsed: Long, wall: Long, rest: Long, eligible: Long, high: Long, verified: Long, rejects: Long, final: Boolean) {
        val r = run ?: return
        val day = wakeDayKey(wall, zone())
        val gap = elapsed - r.elapsed
        val counted = if (gap in 0L..WAKE_DAILY_MAX_GAP_MS) gap else 0L
        val reading = battery()

        ledger.add(day, WakeDailyField.LISTEN_MS, counted)
        ledger.add(day, WakeDailyField.listenMsFor(r.sensitivity), counted)
        ledger.add(day, WakeDailyField.REST_FRAMES, (rest - r.rest).coerceAtLeast(0L))
        ledger.add(day, WakeDailyField.ELIGIBLE_FRAMES, (eligible - r.eligible).coerceAtLeast(0L))
        ledger.add(day, WakeDailyField.ACCEPTED_AT_ONCE, (high - r.high).coerceAtLeast(0L))
        ledger.add(day, WakeDailyField.ACCEPTED_AFTER_CHECK, (verified - r.verified).coerceAtLeast(0L))
        ledger.add(day, WakeDailyField.TURNED_DOWN, (rejects - r.rejects).coerceAtLeast(0L))
        wakeBatteryStretch(r.battery, reading, counted)?.let {
            ledger.add(day, WakeDailyField.BATTERY_ON_MS, it.ms)
            ledger.add(day, WakeDailyField.BATTERY_ON_POINTS, it.points)
        }

        r.elapsed = elapsed
        r.rest = rest
        r.eligible = eligible
        r.high = high
        r.verified = verified
        r.rejects = rejects
        r.battery = reading
        if (final) run = null
        write(wakeDayKey(wall, zone()))
    }

    private fun readLedger(): WakeDailyLedger {
        val f = file ?: return WakeDailyLedger()
        return try {
            if (!f.isFile || f.length() > WAKE_DAILY_MAX_FILE_BYTES) WakeDailyLedger()
            else WakeDailyLedger.parse(f.readLines())
        } catch (e: IOException) {
            WakeDailyLedger()
        }
    }

    /** Executor thread only. Writes via a temp file so a crash cannot leave half a file. */
    private fun write(today: String) {
        val f = file ?: return
        ledger.keepWindow(today)
        val tmp = File(f.parentFile, f.name + ".tmp")
        try {
            tmp.writeText(ledger.toLines().joinToString(separator = "") { it + "\n" })
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            tmp.delete()
        }
    }
}

/**
 * App-wide entry point for the daily Hey Jandal summary (#3057). Installed once at app start. Before that, and
 * in unit tests, every call does nothing.
 */
object WakeDailyMeterHolder {
    @Volatile
    private var meter: WakeDailyMeter? = null

    private val writer: Executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "jandal-wake-daily").apply { isDaemon = true }
    }

    /** [readBattery] returns the phone's battery state, or null when it cannot be read. */
    fun install(file: File, readBattery: () -> WakeBatteryReading?) {
        if (meter != null) return
        val created = WakeDailyMeter(
            file = file,
            zone = ZoneId::systemDefault,
            wallClockMs = System::currentTimeMillis,
            elapsedMs = android.os.SystemClock::elapsedRealtime,
            battery = readBattery,
            executor = writer,
            recordAcceptedWake = { fields -> JandalEvents.record("wake", "accepted", fields) },
        )
        created.load()
        meter = created
    }

    fun runStarted(sensitivity: Int) {
        meter?.runStarted(sensitivity)
    }

    fun checkpointIfDue(elapsed: Long, rest: Long, eligible: Long, high: Long, verified: Long, rejects: Long) {
        meter?.checkpointIfDue(elapsed, rest, eligible, high, verified, rejects)
    }

    fun runStopped(rest: Long, eligible: Long, high: Long, verified: Long, rejects: Long) {
        meter?.runStopped(rest, eligible, high, verified, rejects)
    }

    fun noteActivation(generationId: Long, confidence: Float, path: WakePath, sensitivity: Int) {
        meter?.noteActivation(generationId, confidence, path, sensitivity)
    }

    fun captureEnded(generationId: Long, speech: Boolean) {
        meter?.captureEnded(generationId, speech)
    }

    /** Lines for Export logs; empty when the summary is not installed. */
    fun exportLines(): List<String> = meter?.exportLines() ?: emptyList()
}
