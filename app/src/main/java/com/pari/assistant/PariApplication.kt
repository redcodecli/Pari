package com.pari.assistant

import android.app.Application
import android.provider.Settings
import com.pari.assistant.core.lifecycle.AppVisibilityTracker
import com.pari.assistant.core.settings.SettingsRepository
import com.pari.assistant.service.OverlayBubbleService
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Registers AppVisibilityTracker and restores the optional floating bubble service
 * on launch if the user left it enabled (Bug #30).
 */
@HiltAndroidApp
class PariApplication : Application() {

    @Inject
    lateinit var appVisibilityTracker: AppVisibilityTracker

    @Inject
    lateinit var settingsRepository: SettingsRepository

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(appVisibilityTracker)
        appScope.launch {
            val settings = settingsRepository.settingsFlow.first()
            if (settings.floatingBubbleEnabled && Settings.canDrawOverlays(this@PariApplication)) {
                OverlayBubbleService.start(this@PariApplication)
            }
        }
    }
}
