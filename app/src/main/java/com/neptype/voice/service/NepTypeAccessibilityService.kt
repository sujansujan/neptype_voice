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
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyOverlayVisibility()
        } else {
            mainHandler.post { applyOverlayVisibility() }
        }
    }

    private fun applyOverlayVisibility() {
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

    private fun evaluateKeyboardState() {
        val imeState = detectSoftKeyboardState()
        val imePresent = imeState.visibleTopY > 0
        if (imePresent == keyboardActive) {
            if (imePresent) {
                pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
                pendingHideRunnable = null
                if (imeState.visibleTopY != lastImeTopY) {
                    lastImeTopY = imeState.visibleTopY
                    overlayController?.adjustForImeTop(imeState.visibleTopY)
                }
            }
            return
        }

        if (imePresent) {
            pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingHideRunnable = null
            keyboardActive = true
            lastImeTopY = imeState.visibleTopY
            OverlayCoordinator.setKeyboardActive(true)
            refreshOverlayVisibility()
        } else {
            pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingHideRunnable = null
            if (!imeState.imeWindowExists) {
                // Keyboard window is completely gone -> hide immediately (0 ms delay)
                hideKeyboardOverlayNow()
            } else {
                // Keyboard window is still animating/resizing -> tiny 20ms guard to avoid layout-switch flicker
                val r = Runnable {
                    if (detectSoftKeyboardState().visibleTopY <= 0 && keyboardActive) {
                        hideKeyboardOverlayNow()
                    }
                }
                pendingHideRunnable = r
                mainHandler.postDelayed(r, KEYBOARD_HIDE_DEBOUNCE_MS)
            }
        }
    }

    private fun hideKeyboardOverlayNow() {
        if (!keyboardActive) return
        keyboardActive = false
        lastImeTopY = -1
        OverlayCoordinator.setKeyboardActive(false)
        refreshOverlayVisibility()
    }

    private data class ImeWindowState(
        val imeWindowExists: Boolean,
        val visibleTopY: Int
    )

    private fun detectSoftKeyboardState(): ImeWindowState {
        val winList = runCatching { windows }.getOrNull() ?: return ImeWindowState(false, -1)
        val dm = resources.displayMetrics
        val screenHeight = dm.heightPixels
        val minVisibleHeight = (MIN_VISIBLE_IME_HEIGHT_DP * dm.density).toInt()
        val rect = Rect()
        var foundImeWindow = false
        for (w in winList) {
            if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                foundImeWindow = true
                w.getBoundsInScreen(rect)
                // Measure actual ON-SCREEN visible height so the overlay hides as soon as
                // the keyboard slides down rather than waiting for the full animation to end.
                val visibleTop = rect.top.coerceAtLeast(0)
                val visibleBottom = rect.bottom.coerceAtMost(screenHeight)
                val visibleHeight = visibleBottom - visibleTop
                if (visibleHeight >= minVisibleHeight && rect.width() > 0) {
                    return ImeWindowState(imeWindowExists = true, visibleTopY = visibleTop)
                }
            }
        }
        return ImeWindowState(imeWindowExists = foundImeWindow, visibleTopY = -1)
    }

    companion object {
        private const val TAG = "NepTypeA11y"
        private const val KEYBOARD_HIDE_DEBOUNCE_MS = 20L
        private const val MIN_VISIBLE_IME_HEIGHT_DP = 130

        @Volatile
        var instance: NepTypeAccessibilityService? = null
            private set
    }
}
