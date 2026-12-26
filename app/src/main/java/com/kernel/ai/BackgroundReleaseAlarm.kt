package com.kernel.ai

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * #3264: thaws the process when a background release is due.
 *
 * Android freezes a cached app about 10 s after it becomes cached, and a frozen process runs no coroutine timer. An
 * alarm broadcast thaws it. Three choices matter here:
 * - Inexact ([AlarmManager.setAndAllowWhileIdle]): it can fire up to 75% of the delay late, and needs no exact-alarm
 *   permission. `USE_EXACT_ALARM` is declared for the user's own alarms and reminders only (ADR 0019).
 * - Not a wake-up alarm: while the CPU sleeps no other app needs the memory, so it fires at the next wake.
 * - A receiver registered in code: an alarm that outlives a killed process does not start the app again.
 */
@Singleton
class BackgroundReleaseAlarm @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val alarmManager by lazy { context.getSystemService(AlarmManager::class.java) }

    private val pendingIntent by lazy {
        PendingIntent.getBroadcast(
            context,
            0,
            Intent(ACTION).setPackage(context.packageName).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Runs [onAlarm] on [scope] each time the alarm fires. The process is not frozen again until it returns. */
    fun register(scope: CoroutineScope, onAlarm: suspend () -> Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val result = goAsync()
                scope.launch {
                    try {
                        onAlarm()
                    } finally {
                        result.finish()
                    }
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Sets the alarm [delayMs] from now, replacing an earlier one. A refusal leaves the coroutine timer in charge. */
    fun schedule(delayMs: Long) {
        try {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + delayMs,
                pendingIntent,
            )
        } catch (e: RuntimeException) {
            Log.w("KernelAI", "Background release alarm could not be set (#3264)", e)
        }
    }

    /** Whether the screen is off (Doze display included). */
    fun isScreenOff(): Boolean = context.getSystemService(PowerManager::class.java)?.isInteractive == false

    fun cancel() = alarmManager.cancel(pendingIntent)

    private companion object {
        const val ACTION = "com.kernel.ai.BACKGROUND_ENGINE_RELEASE_DUE"
    }
}
