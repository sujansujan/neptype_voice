package com.neptype.voice.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.neptype.voice.NepTypeApplication
import com.neptype.voice.model.NepaliMode
import com.neptype.voice.overlay.FloatingOverlayController
import com.neptype.voice.overlay.OverlayCoordinator

/**
 * Primary NepType Voice service:
 * 1. Detects active soft keyboard (TYPE_INPUT_METHOD) via interactive windows.
 * 2. Shows the floating hold-to-talk overlay ONLY when the keyboard is active
 *    OR when brought forward via an App Intent / Quick Settings Tile.
 * 3. Inserts transcribed text directly into the focused input field.
 */
class NepTypeAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayController: FloatingOverlayController? = null
    private var keyboardActive = false
    private var lastImeTopY = -1
    private var pendingHideRunnable: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlayController = FloatingOverlayController(
            context = this,
            accessibilityService = this,
            windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            onDismissRequested = {
                OverlayCoordinator.hideOverlayManually(this)
            }
        )
        OverlayCoordinator.setAccessibilityConnected(true)
        evaluateKeyboardState()
        refreshOverlayVisibility()
        Log.i(TAG, "NepTypeAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_CLICKED -> evaluateKeyboardState()
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingHideRunnable = null
        overlayController?.destroy()
        overlayController = null
        OverlayCoordinator.setAccessibilityConnected(false)
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun notifyModeChanged(mode: NepaliMode) {
        overlayController?.showBriefStatus(mode.displayName, 1400L)
    }

    fun refreshOverlayVisibility() {
        mainHandler.post {
            val settings = NepTypeApplication.instance.settingsRepository.current
            val runtime = OverlayCoordinator.state.value
            val shouldShowForKeyboard = keyboardActive && settings.autoShowWithKeyboard
            val shouldShow = shouldShowForKeyboard || runtime.manuallySummoned

            if (shouldShow) {
                overlayController?.show(showDismissButton = runtime.manuallySummoned)
                overlayController?.adjustForImeTop(if (keyboardActive) lastImeTopY else -1)
            } else {
                overlayController?.hide()
            }
        }
    }

    private fun evaluateKeyboardState() {
        val imeTop = detectSoftKeyboardTopY()
        val imePresent = imeTop > 0
        if (imePresent == keyboardActive) {
            if (imePresent) {
                pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
                pendingHideRunnable = null
                if (imeTop != lastImeTopY) {
                    lastImeTopY = imeTop
                    overlayController?.adjustForImeTop(imeTop)
                }
            }
            return
        }

        if (imePresent) {
            pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingHideRunnable = null
            keyboardActive = true
            lastImeTopY = imeTop
            OverlayCoordinator.setKeyboardActive(true)
            refreshOverlayVisibility()
        } else {
            // Short debounce prevents flickering when switching keyboard layouts or emoji tabs
            pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable {
                val stillTop = detectSoftKeyboardTopY()
                if (stillTop <= 0 && keyboardActive) {
                    keyboardActive = false
                    lastImeTopY = -1
                    OverlayCoordinator.setKeyboardActive(false)
                    refreshOverlayVisibility()
                }
            }
            pendingHideRunnable = r
            mainHandler.postDelayed(r, KEYBOARD_HIDE_DEBOUNCE_MS)
        }
    }

    private fun detectSoftKeyboardTopY(): Int {
        val winList = runCatching { windows }.getOrNull() ?: return -1
        val rect = Rect()
        for (w in winList) {
            if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                w.getBoundsInScreen(rect)
                // Ignore 0-height hidden IME windows kept warm by some keyboards
                if (rect.height() > MIN_IME_HEIGHT_PX && rect.width() > 0) {
                    return rect.top
                }
            }
        }
        return -1
    }

    companion object {
        private const val TAG = "NepTypeA11y"
        private const val KEYBOARD_HIDE_DEBOUNCE_MS = 180L
        private const val MIN_IME_HEIGHT_PX = 80

        @Volatile
        var instance: NepTypeAccessibilityService? = null
            private set
    }
}
