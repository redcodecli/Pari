package com.pari.assistant.core.lifecycle

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks whether Pari currently has a resumed Activity in the foreground.
 * Used to decide between in-app confirmation chips vs actionable notifications,
 * and to detect when Android blocks background activity launches.
 */
@Singleton
class AppVisibilityTracker @Inject constructor() : Application.ActivityLifecycleCallbacks {

    private var startedCount = 0

    private val _isForeground = MutableStateFlow(false)
    val isForeground: StateFlow<Boolean> = _isForeground.asStateFlow()

    override fun onActivityStarted(activity: Activity) {
        startedCount++
        _isForeground.value = startedCount > 0
        currentlyForeground = _isForeground.value
    }

    override fun onActivityStopped(activity: Activity) {
        startedCount = (startedCount - 1).coerceAtLeast(0)
        _isForeground.value = startedCount > 0
        currentlyForeground = _isForeground.value
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    companion object {
        @Volatile
        var currentlyForeground: Boolean = false
            private set
    }
}
