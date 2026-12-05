package com.kernel.ai.assistant

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * #2081: whether any Jandal activity is started, i.e. has a visible window. A wake with no visible
 * window cannot start an activity without a background launch, so the wake route avoids the direct
 * start then. Counts onStart/onStop across the process; [register] must run before any activity starts.
 */
object JandalActivityVisibility {
    private val started = AtomicInteger(0)
    private val foregroundActivities = HashSet<Activity>()
    private val _foreground = MutableStateFlow(false)

    /**
     * Whether a Jandal activity is started. A configuration change (rotation, theme) stops the old activity and starts a new
     * one; that stop does not flip this to false, so a measurement in progress is not restarted (#2370). Lifecycle callbacks run
     * on the main thread, so [foregroundActivities] needs no lock.
     */
    val foreground: StateFlow<Boolean> = _foreground.asStateFlow()

    val isVisible: Boolean get() = started.get() > 0

    fun register(application: Application) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) {
                started.incrementAndGet()
                foregroundActivities += activity
                _foreground.value = true
            }
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                started.updateAndGet { if (it > 0) it - 1 else 0 }
                if (!activity.isChangingConfigurations) {
                    foregroundActivities -= activity
                    _foreground.value = foregroundActivities.isNotEmpty()
                }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                // A configuration change destroys the stopped activity before its replacement starts: keep the foreground state.
                if (foregroundActivities.remove(activity) && !activity.isChangingConfigurations) {
                    _foreground.value = foregroundActivities.isNotEmpty()
                }
            }
        })
    }
}
