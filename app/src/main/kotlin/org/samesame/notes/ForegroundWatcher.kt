package org.samesame.notes

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Calls [onForeground] when the first activity of the app starts (app opened or brought back) and [onBackground] when
 * the last one stops (app left; a rotation stops and starts again right away, which the caller's grace period covers).
 */
internal class ForegroundWatcher(
    private val onForeground: () -> Unit,
    private val onBackground: () -> Unit = {},
) : Application.ActivityLifecycleCallbacks {
    private var started = 0

    override fun onActivityStarted(activity: Activity) {
        if (started++ == 0) onForeground()
    }

    override fun onActivityStopped(activity: Activity) {
        val wasStarted = started > 0
        started = (started - 1).coerceAtLeast(0)
        if (wasStarted && started == 0) onBackground()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
