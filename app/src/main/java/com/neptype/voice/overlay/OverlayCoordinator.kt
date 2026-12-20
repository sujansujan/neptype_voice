package com.neptype.voice.overlay

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import com.neptype.voice.NepTypeApplication
import com.neptype.voice.model.NepaliMode
import com.neptype.voice.service.NepTypeAccessibilityService
import com.neptype.voice.service.OverlayForegroundService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class OverlayRuntimeState(
    val accessibilityConnected: Boolean = false,
    val keyboardActive: Boolean = false,
    val manuallySummoned: Boolean = false,
    val overlayVisible: Boolean = false,
    val oneShotAutoHide: Boolean = false
)

/**
 * Central coordinator bridging AccessibilityService, standalone fallback service,
 * App Intents, Quick Settings tile, and Companion UI.
 */
object OverlayCoordinator {

    private val _state = MutableStateFlow(OverlayRuntimeState())
    val state: StateFlow<OverlayRuntimeState> = _state.asStateFlow()

    fun setAccessibilityConnected(connected: Boolean) {
        _state.value = _state.value.copy(accessibilityConnected = connected)
        if (!connected) {
            _state.value = _state.value.copy(keyboardActive = false)
        }
    }

    fun setKeyboardActive(active: Boolean) {
        _state.value = _state.value.copy(keyboardActive = active)
    }

    fun setOverlayVisible(visible: Boolean) {
        _state.value = _state.value.copy(overlayVisible = visible)
    }

    fun showOverlayManually(
        context: Context,
        modeOverride: NepaliMode? = null,
        autoHideAfterDictation: Boolean? = null
    ) {
        val app = NepTypeApplication.instance
        if (modeOverride != null) {
            app.settingsRepository.setActiveMode(modeOverride)
        }
        val oneShot = autoHideAfterDictation ?: app.settingsRepository.current.autoHideAfterIntentDictation
        _state.value = _state.value.copy(
            manuallySummoned = true,
            oneShotAutoHide = oneShot
        )

        val a11y = NepTypeAccessibilityService.instance
        if (a11y != null) {
            a11y.refreshOverlayVisibility()
            return
        }

        // Fallback when AccessibilityService isn't enabled yet: use SYSTEM_ALERT_WINDOW foreground service
        if (Settings.canDrawOverlays(context)) {
            val intent = Intent(context, OverlayForegroundService::class.java).apply {
                action = OverlayForegroundService.ACTION_SHOW_FALLBACK_OVERLAY
            }
            startForegroundSafe(context, intent)
        } else {
            Toast.makeText(
                context,
                "Enable NepType Accessibility Service (or Draw Over Apps) to show overlay",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    fun hideOverlayManually(context: Context) {
        _state.value = _state.value.copy(
            manuallySummoned = false,
            oneShotAutoHide = false
        )
        val a11y = NepTypeAccessibilityService.instance
        if (a11y != null) {
            a11y.refreshOverlayVisibility()
        } else {
            val intent = Intent(context, OverlayForegroundService::class.java).apply {
                action = OverlayForegroundService.ACTION_HIDE_FALLBACK_OVERLAY
            }
            runCatching { context.startService(intent) }
        }
    }

    fun toggleOverlayManually(
        context: Context,
        modeOverride: NepaliMode? = null,
        autoHideAfterDictation: Boolean? = null
    ) {
        if (_state.value.manuallySummoned || _state.value.overlayVisible) {
            hideOverlayManually(context)
        } else {
            showOverlayManually(context, modeOverride, autoHideAfterDictation)
        }
    }

    fun cycleMode(context: Context): NepaliMode {
        val newMode = NepTypeApplication.instance.settingsRepository.cycleMode()
        NepTypeAccessibilityService.instance?.notifyModeChanged(newMode)
        return newMode
    }

    fun onDictationCompleted(context: Context) {
        val cur = _state.value
        if (cur.manuallySummoned && cur.oneShotAutoHide && !cur.keyboardActive) {
            hideOverlayManually(context)
        }
    }

    fun startForegroundSafe(context: Context, intent: Intent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (_: Exception) {
            // Best-effort when invoked from background on strict OEMs
        }
    }
}
