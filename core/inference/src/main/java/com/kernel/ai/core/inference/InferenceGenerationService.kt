package com.kernel.ai.core.inference

import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import com.kernel.ai.core.inference.diagnostics.LifecycleOutcome
import com.kernel.ai.core.inference.diagnostics.JandalEvents

/**
 * Defers stop requests until `startForeground()` has completed in `onStartCommand()`.
 */
class ForegroundServiceLifecycle {
    private val lock = Any()
    private var promotionPending = false
    private var stopAfterPromotion = false

    fun start(startService: () -> Unit) {
        synchronized(lock) {
            stopAfterPromotion = false
            if (promotionPending) return
            promotionPending = true
            try {
                startService()
            } catch (e: RuntimeException) {
                promotionPending = false
                stopAfterPromotion = false
                throw e
            }
        }
    }

    fun stop(stopService: () -> Unit) {
        synchronized(lock) {
            if (promotionPending) {
                stopAfterPromotion = true
                return
            }
            stopService()
        }
    }

    fun promoted(stopService: () -> Unit): Boolean = synchronized(lock) {
        promotionPending = false
        if (!stopAfterPromotion) return@synchronized false
        stopAfterPromotion = false
        stopService()
        true
    }
}

/** Cancels an action scheduled with a delay. */
internal fun interface CancelDelayed {
    fun cancel()
}

/**
 * Decides when the generation service stops (#2000).
 *
 * While speech plays ([onSpeechHeld]) the service stays promoted, so the process keeps foreground priority for the
 * speech even after the screen turns off. A reply that completes normally with the screen off or locked keeps the
 * service promoted for [lingerMs] (`lingerAfterCompletion`), which covers the gap before speech starts. The linger is
 * scheduled even while earlier speech is held: that speech ending must not stop the service before this reply's speech
 * starts. Any other reply end stops the service at once, or waits for speech to end when speech is held. A new reply
 * cancels a pending linger. Speech that starts during a linger cancels it, and the speech hold then covers that speech.
 *
 * A speech hold is bounded: it is released [maxSpeechHoldMs] after the latest speech start if speech end was never
 * reported, as a safety bound against a missing end. The cap releases only the service hold, never speech.
 *
 * Internal generations (chat title, meal planner, note title) never cancel a pending linger, and they do not stop
 * the service while one is pending: the linger runs to its deadline.
 *
 * [log] receives one line per hold set, hold release, deferred stop and service stop. It never receives text content.
 * A voice handoff ([onHandoffStart]) is a hold started while the voice turn or quick action is still foreground. It keeps
 * the service promoted until its owner ends it with [onHandoffEnd], or its cap passes. A reply start does not end it, so
 * the hold covers the whole turn. Speech holds never cancel it, and a stop request defers while it is pending.
 */
internal class ReplyLingerGate(
    private val lingerMs: Long,
    private val handoffMs: Long,
    private val maxSpeechHoldMs: Long,
    private val isScreenOffOrLocked: () -> Boolean,
    private val schedule: (delayMs: Long, action: () -> Unit) -> CancelDelayed,
    private val stopService: () -> Unit,
    private val log: (String) -> Unit,
) {
    private val lock = Any()
    private var generationRunning = false
    private var speechHeld = false

    /** Increments on every speech hold change; a hold cap only acts when its sequence is still current. */
    private var holdSeq = 0

    /** True when a reply end or a linger deadline was deferred because speech was still held. */
    private var holdingForSpeech = false
    private var pendingLinger: CancelDelayed? = null
    private var pendingHoldCap: CancelDelayed? = null

    /** Live voice handoff holds by sequence. Each has its own cap; the service stops only when none is live (#2000). */
    private val handoffs = HashMap<Int, CancelDelayed>()

    /** Numbers each handoff start. An end or cap that names a released seq is ignored (#2000). */
    private var handoffSeq = 0

    /** True while any voice handoff hold is live. */
    val isHandoffPending: Boolean
        get() = synchronized(lock) { handoffs.isNotEmpty() }

    /** True while a linger is scheduled. */
    val isLingering: Boolean
        get() = synchronized(lock) { pendingLinger != null }

    /** A reply starts: it cancels any pending linger. A voice handoff is not ended by a reply start. */
    fun onReplyStart() {
        synchronized(lock) {
            generationRunning = true
            cancelLinger()
        }
    }

    /** An internal generation starts: a pending linger is left to run. */
    fun onInternalStart() {
        synchronized(lock) { generationRunning = true }
    }

    /** Ends a reply. [lingerAfterCompletion] is true only when the reply completed normally. */
    fun onReplyEnd(lingerAfterCompletion: Boolean) {
        synchronized(lock) {
            generationRunning = false
            cancelLinger()
            if (lingerAfterCompletion && isScreenOffOrLocked()) {
                pendingLinger = schedule(lingerMs) {
                    synchronized(lock) {
                        pendingLinger = null
                        if (!generationRunning) stopIfIdle()
                    }
                }
            } else {
                stopIfIdle()
            }
        }
    }

    /** Ends an internal generation. A pending reply linger keeps the service up until its deadline. */
    fun onInternalEnd() {
        synchronized(lock) {
            generationRunning = false
            if (pendingLinger == null) stopIfIdle()
        }
    }

    /**
     * A voice quick action or accepted voice turn reached the foreground: hold the service until its owner ends it with
     * the returned sequence, or its cap passes. Holds are independent: a later start does not end an earlier one.
     */
    fun onHandoffStart(): Int = synchronized(lock) {
        cancelLinger()
        val seq = ++handoffSeq
        handoffs[seq] = schedule(handoffMs) { onHandoffCap(seq) }
        log("voice handoff hold set")
        seq
    }

    /** True while handoff [seq] is held; false once it has ended, been capped, or was never started (#2389). */
    fun isHandoffLive(seq: Int): Boolean = synchronized(lock) { handoffs.containsKey(seq) }

    /** The owner of handoff [seq] ends it without a reply, or after its reply. A seq that is not live is ignored. */
    fun onHandoffEnd(seq: Int) {
        synchronized(lock) {
            val cap = handoffs.remove(seq) ?: return
            cap.cancel()
            log("voice handoff hold released")
            if (!generationRunning && pendingLinger == null) stopIfIdle()
        }
    }

    private fun onHandoffCap(seq: Int) {
        synchronized(lock) {
            if (handoffs.remove(seq) == null) return
            log("voice handoff hold released at cap")
            if (!generationRunning && pendingLinger == null) stopIfIdle()
        }
    }

    /**
     * Speech starts ([held] = true) or finishes. A start (re)arms the [maxSpeechHoldMs] cap. When speech finishes and
     * nothing else keeps the service up, a service that was kept only for speech stops. A linger still pending runs to
     * its deadline instead.
     */
    fun onSpeechHeld(held: Boolean) {
        synchronized(lock) {
            speechHeld = held
            holdSeq++
            pendingHoldCap?.cancel()
            pendingHoldCap = null
            if (held && pendingLinger != null) {
                // This reply's speech now holds the service, so the linger's gap is over.
                cancelLinger()
                holdingForSpeech = true
            }
            if (held) {
                val seq = holdSeq
                pendingHoldCap = schedule(maxSpeechHoldMs) { onHoldCap(seq) }
                log("speech hold set")
            } else {
                log("speech hold released")
                if (holdingForSpeech && !generationRunning && pendingLinger == null) stopIfIdle()
            }
        }
    }

    private fun onHoldCap(seq: Int) {
        synchronized(lock) {
            if (seq != holdSeq || !speechHeld) return
            pendingHoldCap = null
            speechHeld = false
            log("speech hold released at cap")
            if (holdingForSpeech && !generationRunning && pendingLinger == null) stopIfIdle()
        }
    }

    private fun stopIfIdle() {
        if (handoffs.isNotEmpty()) {
            log("service stop deferred: voice handoff")
            return
        }
        if (speechHeld) {
            holdingForSpeech = true
            log("service stop deferred: speech held")
            return
        }
        holdingForSpeech = false
        log("generation service stop")
        stopService()
    }

    private fun cancelLinger() {
        pendingLinger?.cancel()
        pendingLinger = null
    }
}

/**
 * Foreground service that keeps the process at high OOM priority during
 * on-device response generation.
 *
 * Without this, switching away from the app during generation could trigger
 * onTrimMemory at BACKGROUND+ levels and cancel the active generation.
 *
 * Start when a reply, internal generation or voice handoff needs the process held (see the companion `start*` functions);
 * stop when generation closes (completion, error, or user cancellation) and no linger or handoff hold remains.
 */
class InferenceGenerationService : Service() {

    /** Set once STARTED is recorded, so a service instance logs one start however many start commands reach it (#2390). */
    private var startRecorded = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()
        val notification = buildNotification()
        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        setServicePromoted(true)
        if (!startRecorded) {
            startRecorded = true
            JandalEvents.record("service", "generation_fg", "outcome" to LifecycleOutcome.STARTED)
        }
        if (lifecycle.promoted { setServicePromoted(false); stopSelfResult(startId) }) {
            Log.i(TAG, "Generation service stopped after foreground promotion")
        } else {
            Log.i(TAG, "Generation foreground service started — process OOM priority elevated")
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        setServicePromoted(false)
        JandalEvents.record("service", "generation_fg", "outcome" to LifecycleOutcome.STOPPED)
        Log.i(TAG, "Generation foreground service stopped")
    }

    private fun buildNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Jandal is responding…")
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setOngoing(true)
            .build()

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AI Response",
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = "Shown while Jandal is generating a response" }
        nm.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "InferenceGenerationService"
        private const val CHANNEL_ID = "kernel_inference_generation"
        private const val NOTIFICATION_ID = 9002

        /**
         * How long the promoted service outlives a spoken reply that ends with the screen off or locked (#2000),
         * so speech that starts shortly after generation still runs at foreground priority.
         */
        private const val REPLY_LINGER_MS = 30_000L

        /**
         * Cap on a voice handoff hold without a reply. It must outlast the model init watchdog
         * (MODEL_INITIALIZATION_WATCHDOG_MS, 150 s) plus route and navigation time, or a slow init (first boot after an
         * update, CPU fallback, lazy embedding load) would lose the promoted service before the reply starts (#2264).
         * A local answer releases the hold earlier through [endVoiceHandoff].
         */
        private const val VOICE_HANDOFF_MS = 180_000L

        private const val SPEECH_HOLD_MARGIN_MS = 30_000L

        /**
         * Safety net for a missing speech end (see [ReplyLingerGate]). It releases only the service hold, never speech, and
         * is not an upper bound on reply length: a longer reply, or one whose chain runs past it, loses the hold while still
         * speaking. Each speech start re-arms it, so it runs from the latest start. Sized for the #2307 native chain after
         * that start (Kokoro split, Inflect load, Inflect phonemise and synthesis, each capped by
         * [NATIVE_SYNTHESIS_MAX_BUDGET_MS] or [NATIVE_LOAD_BUDGET_MS]) plus a margin (#2327).
         */
        internal const val MAX_SPEECH_HOLD_MS =
            3 * NATIVE_SYNTHESIS_MAX_BUDGET_MS + NATIVE_LOAD_BUDGET_MS + SPEECH_HOLD_MARGIN_MS

        /** Sequence returned when no hold was started (see [holdForAcceptedReply]). */
        const val NO_HANDOFF = 0

        private val lifecycle = ForegroundServiceLifecycle()
        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

        @Volatile private var appContext: Context? = null

        /** True once the service has run startForeground(); cleared on stop and destroy. */
        @Volatile private var servicePromoted = false

        internal fun setServicePromoted(promoted: Boolean) {
            servicePromoted = promoted
        }

        private val gate = ReplyLingerGate(
            lingerMs = REPLY_LINGER_MS,
            handoffMs = VOICE_HANDOFF_MS,
            maxSpeechHoldMs = MAX_SPEECH_HOLD_MS,
            isScreenOffOrLocked = { isScreenOffOrLocked(checkNotNull(appContext)) },
            schedule = { delayMs, action ->
                val runnable = Runnable(action)
                mainHandler.postDelayed(runnable, delayMs)
                CancelDelayed { mainHandler.removeCallbacks(runnable) }
            },
            stopService = { stopNow(checkNotNull(appContext)) },
            log = { Log.i(TAG, it) },
        )

        /**
         * Starts the service for a reply. Cancels a pending linger. Returns false when the OS refuses the start and no
         * generation service or other foreground service holds the process, so the reply cannot keep running with the
         * screen off (#2000, #2293).
         */
        fun start(context: Context): Boolean {
            appContext = context.applicationContext
            gate.onReplyStart()
            val held = startService(context)
            // A refused start leaves no service to stop, so the reply's hold ends with the refusal (#2000).
            if (!held) gate.onReplyEnd(lingerAfterCompletion = false)
            return held
        }

        /** Starts the service for an internal generation (title, meal planner, note title). Leaves a pending linger alone. */
        fun startInternal(context: Context) {
            gate.onInternalStart()
            startService(context)
        }

        /**
         * Holds the service from a voice quick action that is still in the foreground (#2264). Starting it while the
         * activity is visible is what lets the reply run after the screen turns off, because a background
         * foreground-service start is refused. Returns the hold's sequence for [endVoiceHandoff]. A refused start ends
         * the hold at once, since nothing would keep the service up.
         */
        fun startVoiceHandoff(context: Context): Int {
            appContext = context.applicationContext
            val seq = gate.onHandoffStart()
            if (!startService(context)) gate.onHandoffEnd(seq)
            return seq
        }

        /**
         * Holds the service from the moment a chat turn is accepted, typed or spoken, while the UI is still visible (#2000, #2293).
         * Routing and model init run before the reply's own start, and a foreground start is refused once the screen
         * is off. Returns the hold's sequence, or [NO_HANDOFF] until [attach] has run.
         */
        fun holdForAcceptedReply(): Int = appContext?.let { startVoiceHandoff(it) } ?: NO_HANDOFF

        /** Records the application context for [holdForAcceptedReply]. Called once from the Application. */
        fun attach(context: Context) {
            appContext = context.applicationContext
        }

        /**
         * Ends voice handoff [seq] without a reply (for example a local answer), or after its reply. A [seq] that is not
         * live is ignored.
         */
        fun endVoiceHandoff(seq: Int) {
            gate.onHandoffEnd(seq)
        }

        /** True while any voice handoff hold is live (see [startVoiceHandoff]). */
        fun isVoiceHandoffPending(): Boolean = gate.isHandoffPending

        /** True while handoff [seq] is still held: a refused start has already ended its hold (#2389). */
        fun isVoiceHandoffLive(seq: Int): Boolean = gate.isHandoffLive(seq)

        /** True at foreground-service importance or higher: another foreground service keeps the process up. */
        internal fun isHeldAtForegroundServiceImportance(importance: Int): Boolean =
            importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE

        private fun startService(context: Context): Boolean = try {
            lifecycle.start {
                context.startForegroundService(
                    Intent(context, InferenceGenerationService::class.java),
                )
            }
            true
        } catch (e: ForegroundServiceStartNotAllowedException) {
            // A promoted service, or another foreground service that holds the process (speech, wake word), keeps the reply
            // at foreground priority, so the refusal does not stop it (#2000).
            val held = servicePromoted || isHeldAtForegroundServiceImportance(processImportance())
            JandalEvents.record("service", "generation_fg", "outcome" to LifecycleOutcome.REFUSED, "held" to held)
            if (!held) {
                Log.w(TAG, "Foreground service start not allowed on this device state — " +
                    "generation may be killed if process is backgrounded", e)
            }
            held
        }

        private fun processImportance(): Int {
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            return info.importance
        }

        /** Ends a reply now: cancel, tool abort, error. */
        fun stop(context: Context) {
            appContext = context.applicationContext
            gate.onReplyEnd(lingerAfterCompletion = false)
        }

        /**
         * Ends a reply that completed normally. With the screen off or locked the service stays promoted
         * for [REPLY_LINGER_MS] unless another reply starts (#2000).
         */
        fun stopAfterReply(context: Context) {
            appContext = context.applicationContext
            gate.onReplyEnd(lingerAfterCompletion = true)
            if (gate.isLingering) Log.i(TAG, "Reply ended with screen off or locked; service kept promoted for ${REPLY_LINGER_MS}ms")
        }

        /** Ends an internal generation. A pending reply linger runs to its deadline instead of stopping the service. */
        fun stopInternal(context: Context) {
            appContext = context.applicationContext
            gate.onInternalEnd()
        }

        /**
         * Marks speech as playing ([held] = true) or finished. While held, a promoted service stays up past any
         * linger deadline, so speech that runs with the screen off keeps foreground priority (#2000).
         */
        fun setSpeechHeld(context: Context, held: Boolean) {
            appContext = context.applicationContext
            gate.onSpeechHeld(held)
        }

        private fun isScreenOffOrLocked(context: Context): Boolean {
            val interactive = context.getSystemService(PowerManager::class.java)?.isInteractive != false
            val locked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
            return !interactive || locked
        }

        private fun stopNow(context: Context) {
            setServicePromoted(false)
            lifecycle.stop {
                context.stopService(
                    Intent(context, InferenceGenerationService::class.java),
                )
            }
        }
    }
}
