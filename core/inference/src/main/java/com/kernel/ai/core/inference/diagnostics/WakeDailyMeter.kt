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
import java.util.concurrent.atomic.AtomicLong

/** File under filesDir holding the daily Hey Jandal summary (#3057). */
const val WAKE_DAILY_FILE_NAME = "wake_daily.txt"

/** Hourly checkpoint interval. Writes happen at each checkpoint, at each capture end, and when the detector stops. */
internal const val WAKE_DAILY_CHECKPOINT_MS = 60L * 60 * 1000

private const val WAKE_DAILY_EXPORT_WAIT_MS = 5_000L

/** Largest file that is read back. A bigger file is ignored and replaced on the next write. */
private const val WAKE_DAILY_MAX_FILE_BYTES = 16L * 1024

/** Which detector path accepted a wake. Fixed enum values only. */
enum class WakePath { HIGH, LOW }

/**
 * Counts Hey Jandal listening for the daily summary (#3057). Detector-side calls pass primitives or
 * increment in-memory atomics. Disk work and battery reads run on [executor], never on the detection thread.
 * Every background task is guarded: a failure there is dropped, never thrown into the app.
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

    /** Detector run in progress. Touched only on [executor]. [id] tells apart a run and a late stop for an older one. */
    private class RunState(
        val id: Long,
        val sensitivity: Int,
        var elapsed: Long,
        var counts: WakeDailyCounts,
        var battery: WakeBatteryReading?,
    )

    private val lock = Any()
    private var pending: Activation? = null // guarded by lock

    private val runIds = AtomicLong(0)

    @Volatile
    private var lastCheckpointElapsed = 0L

    // Speech checks, counted on the detection thread and drained on the executor.
    private val checkPassedHigh = AtomicLong(0)
    private val checkPassedLow = AtomicLong(0)
    private val checkFailedHigh = AtomicLong(0)
    private val checkFailedLow = AtomicLong(0)

    // Touched only on the executor thread.
    private var ledger = WakeDailyLedger()
    private var run: RunState? = null

    /** Reads the saved file in the background, drops days outside the window, and rewrites only if that removed any. */
    fun load() {
        offThread {
            ledger = readLedger()
            val today = wakeDayKey(wallClockMs(), zone())
            if (ledger.keepWindow(today)) write(today)
        }
    }

    /** A detector run started with [sensitivity] (threshold in hundredths). Returns the run's id. */
    fun runStarted(sensitivity: Int): Long {
        val id = runIds.incrementAndGet()
        val now = elapsedMs()
        lastCheckpointElapsed = now
        offThread { run = RunState(id, sensitivity, now, WakeDailyCounts(0L, 0L, 0L), readBattery()) }
        return id
    }

    /** True once an hour of detector time has passed since the last checkpoint. Compare only; no allocation. */
    fun checkpointDue(): Boolean {
        val now = elapsedMs()
        if (now - lastCheckpointElapsed < WAKE_DAILY_CHECKPOINT_MS) return false
        lastCheckpointElapsed = now
        return true
    }

    /** Hourly checkpoint of run [runId] with its counts so far. */
    fun checkpoint(runId: Long, counts: WakeDailyCounts) {
        val now = elapsedMs()
        val wall = wallClockMs()
        offThread { sample(runId, now, wall, counts, final = false) }
    }

    /** The detector run [runId] ended. Writes the summary now, so a service stop leaves the file current. */
    fun runStopped(runId: Long, counts: WakeDailyCounts) {
        val now = elapsedMs()
        val wall = wallClockMs()
        offThread { sample(runId, now, wall, counts, final = true) }
    }

    /** A speech check ran. [confidence] is the wake confidence it checked; [passed] is its result. Counts only. */
    fun noteCheck(confidence: Float, passed: Boolean) {
        val high = confidence >= WAKE_CHECK_SPLIT
        when {
            passed && high -> checkPassedHigh.incrementAndGet()
            passed -> checkPassedLow.incrementAndGet()
            high -> checkFailedHigh.incrementAndGet()
            else -> checkFailedLow.incrementAndGet()
        }
    }

    /** The detector accepted a wake and is about to call back. Kept until the capture ends. A null [path] is no wake. */
    fun noteActivation(generationId: Long, confidence: Float, path: WakePath?, sensitivity: Int) {
        if (path == null) return
        val hundredths = Math.round(confidence * 100f)
        synchronized(lock) { pending = Activation(generationId, hundredths, path, sensitivity) }
    }

    /**
     * The capture that a wake started has ended with [outcome]. Records one `accepted` event for the wake
     * when it was noted, counts the outcome for the day, and writes the file so a later process kill keeps it.
     */
    fun captureEnded(generationId: Long, outcome: WakeCaptureOutcome) {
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
                    "speech" to (outcome == WakeCaptureOutcome.SPEECH),
                ),
            )
        }
        val wall = wallClockMs()
        offThread {
            val day = wakeDayKey(wall, zone())
            when (outcome) {
                WakeCaptureOutcome.SPEECH -> Unit
                WakeCaptureOutcome.NO_SPEECH -> ledger.add(day, WakeDailyField.NO_SPEECH, 1L)
                WakeCaptureOutcome.OTHER -> ledger.add(day, WakeDailyField.ENDED_OTHER, 1L)
            }
            flush(day)
        }
    }

    /** Table lines for Export logs. Prunes the window first, and rewrites the file if that removed days. */
    fun exportLines(): List<String> {
        val wall = wallClockMs()
        val future = CompletableFuture.supplyAsync({
            val today = wakeDayKey(wall, zone())
            if (ledger.keepWindow(today)) write(today)
            renderWakeDailyTable(ledger.snapshot())
        }, executor)
        return try {
            future.get(WAKE_DAILY_EXPORT_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            listOf("Hey Jandal daily numbers are not available right now.")
        }
    }

    /** Executor thread only. Adds listening, rest, accepted wakes and battery since the run's last sample. */
    private fun sample(runId: Long, elapsed: Long, wall: Long, counts: WakeDailyCounts, final: Boolean) {
        val r = run ?: return
        if (r.id != runId) return // a late stop for an older run must not close the newer one
        val day = wakeDayKey(wall, zone())
        val gap = elapsed - r.elapsed
        val counted = if (gap in 0L..WAKE_DAILY_MAX_GAP_MS) gap else 0L
        val reading = readBattery()

        ledger.add(day, WakeDailyField.LISTEN_MS, counted)
        ledger.add(day, WakeDailyField.listenMsFor(r.sensitivity), counted)
        ledger.add(day, WakeDailyField.REST_FRAMES, (counts.restFrames - r.counts.restFrames).coerceAtLeast(0L))
        ledger.add(day, WakeDailyField.ELIGIBLE_FRAMES, (counts.eligibleFrames - r.counts.eligibleFrames).coerceAtLeast(0L))
        ledger.add(day, WakeDailyField.ACCEPTED_AT_ONCE, (counts.highAccepted - r.counts.highAccepted).coerceAtLeast(0L))
        wakeBatteryStretch(r.battery, reading, counted)?.let {
            ledger.add(day, WakeDailyField.BATTERY_ON_MS, it.ms)
            ledger.add(day, WakeDailyField.BATTERY_ON_POINTS, it.points)
        }

        r.elapsed = elapsed
        r.counts = counts
        r.battery = reading
        if (final) run = null
        flush(day)
    }

    /** Executor thread only. Moves the drained speech-check counts into [day], then writes. */
    private fun flush(day: String) {
        ledger.add(day, WakeDailyField.CHECK_PASSED_HIGH, checkPassedHigh.getAndSet(0L))
        ledger.add(day, WakeDailyField.CHECK_PASSED_LOW, checkPassedLow.getAndSet(0L))
        ledger.add(day, WakeDailyField.CHECK_FAILED_HIGH, checkFailedHigh.getAndSet(0L))
        ledger.add(day, WakeDailyField.CHECK_FAILED_LOW, checkFailedLow.getAndSet(0L))
        write(day)
    }

    /** A battery failure drops only the battery figures for this update; listening and counts are still kept. */
    private fun readBattery(): WakeBatteryReading? = try {
        battery()
    } catch (e: Exception) {
        null
    }

    /** Runs [block] on the executor. Any exception is dropped: this is diagnostics and must never reach the app. */
    private fun offThread(block: () -> Unit) {
        executor.execute {
            try {
                block()
            } catch (e: Exception) {
                // Best-effort: the summary is skipped for this update.
            }
        }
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

    /** Executor thread only. Drops days outside the window, then writes via a temp file so a crash leaves no half file. */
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
 * in unit tests, every call does nothing and run id 0 means "no run".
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

    /** Starts a run; returns its id for [runStopped] and [checkpoint]. */
    fun runStarted(sensitivity: Int): Long = meter?.runStarted(sensitivity) ?: 0L

    fun checkpointDue(): Boolean = meter?.checkpointDue() ?: false

    fun checkpoint(runId: Long, counts: WakeDailyCounts) {
        meter?.checkpoint(runId, counts)
    }

    fun runStopped(runId: Long, counts: WakeDailyCounts) {
        meter?.runStopped(runId, counts)
    }

    fun noteCheck(confidence: Float, passed: Boolean) {
        meter?.noteCheck(confidence, passed)
    }

    fun noteActivation(generationId: Long, confidence: Float, path: WakePath?, sensitivity: Int) {
        meter?.noteActivation(generationId, confidence, path, sensitivity)
    }

    fun captureEnded(generationId: Long, outcome: WakeCaptureOutcome) {
        meter?.captureEnded(generationId, outcome)
    }

    /** Lines for Export logs; empty when the summary is not installed. */
    fun exportLines(): List<String> = meter?.exportLines() ?: emptyList()
}
