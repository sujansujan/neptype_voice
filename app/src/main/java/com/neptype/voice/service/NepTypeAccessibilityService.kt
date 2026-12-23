package com.neptype.voice.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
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
 * 2. Shows the floating hold-to-talk overlay INSTANTLY as soon as the keyboard begins
 *    appearing (or via App Intent / Quick Settings Tile), and hides it INSTANTLY the
 *    moment the keyboard starts closing — without waiting for animations.
 * 3. Inserts transcribed text directly into the focused input field.
 */
class NepTypeAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayController: FloatingOverlayController? = null
    private var keyboardActive = false
    private var lastImeTopY = -1
    private var peakImeVisibleHeight = 0
    private var isImeClosing = false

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
        NepTypeApplication.instance.autoVocabularyLearner.onWordLearned = { from, to ->
            overlayController?.showBriefStatus(
                message = "Learned: $from → $to",
                durationMs = 2200L,
                accentColor = Color.parseColor("#22C55E")
            )
        }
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
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> handleFieldTextChanged(event)
        }
    }

    private fun handleFieldTextChanged(event: AccessibilityEvent) {
        val app = NepTypeApplication.instance
        if (!app.settingsRepository.current.autoLearnWords) return
        if (!app.autoVocabularyLearner.hasActiveSession()) return

        val pkg = event.packageName?.toString()
        val currentText = runCatching {
            val src = event.source
            if (src != null) {
                try {
                    src.text?.toString()
                } finally {
                    runCatching { src.recycle() }
                }
            } else {
                null
            }
        }.getOrNull() ?: event.text?.joinToString("")

        app.autoVocabularyLearner.onFieldTextChanged(pkg, currentText, enabled = true)
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        NepTypeApplication.instance.autoVocabularyLearner.onWordLearned = null
        NepTypeApplication.instance.autoVocabularyLearner.clearSession()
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
        val dm = resources.displayMetrics
        val openThresholdPx = (IME_OPEN_THRESHOLD_DP * dm.density).toInt()
        val slideOffBottomPx = (IME_SLIDE_OFF_BOTTOM_DP * dm.density).toInt()
        val collapsedHeightPx = (IME_COLLAPSED_HEIGHT_DP * dm.density).toInt()

        val ime = detectSoftKeyboardState()

        if (!ime.exists || ime.visibleHeight < openThresholdPx) {
            isImeClosing = false
            peakImeVisibleHeight = 0
            if (keyboardActive && overlayController?.isBusy != true) {
                hideKeyboardOverlayNow()
            }
            return
        }

        // Detect keyboard starting to slide down off the bottom edge OR collapsing below normal IME height
        // (ignores normal emoji-bar <-> letter-keyboard height switches where bottom stays flush at screenHeight).
        val slidingOffBottom = ime.offscreenBottomPx >= slideOffBottomPx
        val collapsedInPlace = peakImeVisibleHeight >= collapsedHeightPx && ime.visibleHeight < collapsedHeightPx

        if (keyboardActive) {
            if (ime.visibleHeight > peakImeVisibleHeight) {
                peakImeVisibleHeight = ime.visibleHeight
            }
            if ((slidingOffBottom || collapsedInPlace) && overlayController?.isBusy != true) {
                isImeClosing = true
                hideKeyboardOverlayNow()
                return
            }

            if (ime.visibleTopY != lastImeTopY) {
                lastImeTopY = ime.visibleTopY
                overlayController?.adjustForImeTop(ime.visibleTopY)
            }
        } else {
            if (isImeClosing) {
                if (ime.visibleHeight > peakImeVisibleHeight && !slidingOffBottom) {
                    isImeClosing = false
                } else {
                    peakImeVisibleHeight = ime.visibleHeight
                    return
                }
            }

            // Show IMMEDIATELY on the very first visible keyboard frame (>= 8dp) — zero wait for open animation!
            keyboardActive = true
            peakImeVisibleHeight = ime.visibleHeight
            lastImeTopY = ime.visibleTopY
            OverlayCoordinator.setKeyboardActive(true)
            refreshOverlayVisibility()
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
        val exists: Boolean,
        val visibleTopY: Int,
        val visibleHeight: Int,
        val offscreenBottomPx: Int
    )

    private fun detectSoftKeyboardState(): ImeWindowState {
        val winList = runCatching { windows }.getOrNull() ?: return ImeWindowState(false, -1, 0, 0)
        val screenHeight = resources.displayMetrics.heightPixels
        val rect = Rect()
        for (w in winList) {
            if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                w.getBoundsInScreen(rect)
                val visibleTop = rect.top.coerceAtLeast(0)
                val visibleBottom = rect.bottom.coerceAtMost(screenHeight)
                val visibleHeight = (visibleBottom - visibleTop).coerceAtLeast(0)
                val offscreenBottom = (rect.bottom - screenHeight).coerceAtLeast(0)
                val valid = rect.width() > 0 && visibleHeight > 0
                return ImeWindowState(
                    exists = valid,
                    visibleTopY = if (valid) visibleTop else -1,
                    visibleHeight = visibleHeight,
                    offscreenBottomPx = offscreenBottom
                )
            }
        }
        return ImeWindowState(exists = false, visibleTopY = -1, visibleHeight = 0, offscreenBottomPx = 0)
    }

    companion object {
        private const val TAG = "NepTypeA11y"
        private const val IME_OPEN_THRESHOLD_DP = 8
        private const val IME_SLIDE_OFF_BOTTOM_DP = 12
        private const val IME_COLLAPSED_HEIGHT_DP = 150

        @Volatile
        var instance: NepTypeAccessibilityService? = null
            private set
    }
}
