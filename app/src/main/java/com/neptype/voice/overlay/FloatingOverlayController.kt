package com.neptype.voice.overlay

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.neptype.voice.MainActivity
import com.neptype.voice.NepTypeApplication
import com.neptype.voice.R
import com.neptype.voice.audio.AudioFocusHelper
import com.neptype.voice.audio.PcmAudioRecorder
import com.neptype.voice.model.ClauseJoiner
import com.neptype.voice.model.NepaliMode
import com.neptype.voice.service.OverlayForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Nepali-flag-inspired floating hold-to-talk overlay:
 * - Main pill window has FIXED width/height so switching Nepali modes updates in <1ms
 *   with zero WindowManager surface reallocation and zero thumb-shift while holding.
 * - Status HUD (timer, slide-to-cancel, transcribing, mode toast) renders in a separate
 *   non-touchable WindowManager HUD clamped strictly inside screen bounds so it is never cut off.
 */
class FloatingOverlayController(
    private val context: Context,
    private val accessibilityService: AccessibilityService?,
    private val windowType: Int,
    private val onDismissRequested: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val app = NepTypeApplication.instance
    private val settings = app.settingsRepository
    private val engine = app.engineManager
    private val history = app.historyRepository
    private val recorder = PcmAudioRecorder()
    private val audioFocus = AudioFocusHelper(context)
    private var imeNudged = false
    private var preNudgeY = Int.MIN_VALUE

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Main interactive pill window (fixed size -> zero relayout lag)
    private var pillContainer: LinearLayout? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var modeButton: TextView? = null
    private var micView: AudioPulseMicView? = null
    private var closeButton: ImageView? = null

    // Separate non-touchable floating HUD banner (never shifts pill or clips off-screen)
    private var hudView: TextView? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private var isHudAttached = false
    private var lastHudText: String = ""
    private var lastHudBorderColor: Int = 0

    private var isShowing = false
    private var showCloseButton = false
    private var isTranscribing = false
    private var isHoldingMic = false
    val isBusy: Boolean get() = isHoldingMic || isTranscribing
    private var isSlideCancelled = false
    private var micDownRawX = 0f
    private var activeTranscribeJob: Job? = null
    private var settingsJob: Job? = null
    private var hudHideRunnable: Runnable? = null
    private var idleFadeRunnable: Runnable? = null
    private var edgeSnapAnimator: ValueAnimator? = null
    private var isDraggingPill = false

    // Live pause-pipelined dictation state (transcribes completed clauses while still holding mic)
    private var pipelineChannel: Channel<FloatArray>? = null
    private var pipelineJob: Job? = null
    private val pipelineParts = CopyOnWriteArrayList<String>()
    private val pipelineCompletedCount = AtomicInteger(0)
    private val pipelineError = AtomicReference<String?>(null)
    private var pipelineAborted = false
    private var pipelineMode: NepaliMode = NepaliMode.MIXED_DEVANAGARI

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).toInt()

    fun show(showDismissButton: Boolean) {
        showCloseButton = showDismissButton
        if (isShowing) {
            closeButton?.visibility = if (showDismissButton) View.VISIBLE else View.GONE
            return
        }

        val pill = buildPillView()
        val metrics = context.resources.displayMetrics
        val approxW = dp(if (showDismissButton) 168 else 138)
        val approxH = dp(64)
        val margin = dp(10)
        val defaultX = (metrics.widthPixels - approxW - margin).coerceAtLeast(margin)
        val defaultY = (metrics.heightPixels * 0.48f).toInt()

        val savedX = settings.current.overlayX
        val savedY = settings.current.overlayY
        val startX = if (savedX != Int.MIN_VALUE) {
            savedX.coerceIn(margin, (metrics.widthPixels - approxW - margin).coerceAtLeast(margin))
        } else {
            defaultX
        }
        val startY = if (savedY != Int.MIN_VALUE) {
            savedY.coerceIn(dp(36), (metrics.heightPixels - approxH - dp(24)).coerceAtLeast(dp(36)))
        } else {
            defaultY
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
            windowAnimations = 0
        }

        try {
            windowManager.addView(pill, params)
            pill.alpha = 1.0f
            pillContainer = pill
            pillParams = params
            isShowing = true
            OverlayCoordinator.setOverlayVisible(true)
            engine.onOverlayShown()
            startObservingSettings()
            scheduleIdleFade()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to add floating overlay window", e)
        }
    }

    fun hide() {
        if (!isShowing) return
        if (recorder.recording) {
            recorder.cancel()
            cancelLivePipeline()
            audioFocus.abandon()
            isHoldingMic = false
            stopMicGuardService()
        }
        isShowing = false
        imeNudged = false
        preNudgeY = Int.MIN_VALUE
        settingsJob?.cancel()
        settingsJob = null
        cancelIdleFade()
        cancelEdgeSnap()
        isDraggingPill = false
        dismissHud()

        val view = pillContainer
        pillContainer = null
        pillParams = null
        modeButton = null
        micView = null
        closeButton = null
        OverlayCoordinator.setOverlayVisible(false)
        engine.onOverlayHidden()

        if (view != null) {
            // Hide view immediately before removing so WindowManager never flashes an exit animation frame
            view.visibility = View.GONE
            runCatching { windowManager.removeViewImmediate(view) }
        }
    }

    /**
     * Nudges the overlay cleanly above the active soft keyboard if it would overlap
     * the keyboard or suggestion strip, restoring the saved Y once the keyboard closes.
     */
    fun adjustForImeTop(imeTopY: Int) {
        val apply = {
            val params = pillParams
            val container = pillContainer
            if (params != null && container != null && isShowing) {
                val pillH = container.height.takeIf { it > 0 } ?: dp(64)
                if (imeTopY > 0) {
                    val maxAllowedY = (imeTopY - pillH - dp(10)).coerceAtLeast(dp(36))
                    if (params.y > maxAllowedY) {
                        if (!imeNudged) {
                            preNudgeY = params.y
                            imeNudged = true
                        }
                        params.y = maxAllowedY
                        runCatching { windowManager.updateViewLayout(container, params) }
                    }
                } else if (imeNudged && preNudgeY != Int.MIN_VALUE) {
                    params.y = preNudgeY
                    imeNudged = false
                    preNudgeY = Int.MIN_VALUE
                    runCatching { windowManager.updateViewLayout(container, params) }
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply()
        } else {
            mainHandler.post { apply() }
        }
    }

    fun showBriefStatus(message: String, durationMs: Long = 1500L, accentColor: Int = COLOR_HIMALAYAN_BLUE_LIGHT) {
        mainHandler.post {
            showHud(message, accentColor, autoHideMs = durationMs)
        }
    }

    fun destroy() {
        activeTranscribeJob?.cancel()
        hide()
        scope.cancel()
    }

    private fun startObservingSettings() {
        settingsJob?.cancel()
        settingsJob = scope.launch {
            settings.settings.collectLatest { s ->
                updateModeBadge(s.activeMode)
                if (!s.autoFadeOverlay) {
                    wakePill(scheduleFadeAgain = false)
                } else if (isShowing && !isHoldingMic && !isTranscribing && !isDraggingPill && !isHudAttached) {
                    scheduleIdleFade()
                }
            }
        }
    }

    private fun cancelIdleFade() {
        idleFadeRunnable?.let { mainHandler.removeCallbacks(it) }
        idleFadeRunnable = null
        pillContainer?.animate()?.cancel()
    }

    private fun wakePill(scheduleFadeAgain: Boolean = false) {
        cancelIdleFade()
        pillContainer?.alpha = 1.0f
        if (scheduleFadeAgain) {
            scheduleIdleFade()
        }
    }

    private fun scheduleIdleFade() {
        cancelIdleFade()
        if (!isShowing || !settings.current.autoFadeOverlay) return
        if (isHoldingMic || isTranscribing || isDraggingPill || isHudAttached) return
        val r = Runnable {
            val pill = pillContainer ?: return@Runnable
            if (isShowing && settings.current.autoFadeOverlay && !isHoldingMic && !isTranscribing && !isDraggingPill && !isHudAttached) {
                pill.animate().alpha(IDLE_PILL_ALPHA).setDuration(IDLE_FADE_ANIM_MS).start()
            }
        }
        idleFadeRunnable = r
        mainHandler.postDelayed(r, IDLE_FADE_DELAY_MS)
    }

    private fun cancelEdgeSnap() {
        edgeSnapAnimator?.cancel()
        edgeSnapAnimator = null
    }

    private fun finishPillDrag(params: WindowManager.LayoutParams) {
        isDraggingPill = false
        if (!settings.current.edgeSnapOverlay) {
            settings.saveOverlayPosition(params.x, params.y)
            scheduleIdleFade()
            return
        }

        val metrics = context.resources.displayMetrics
        val margin = dp(8)
        val rootW = pillContainer?.width?.takeIf { it > 0 } ?: dp(140)
        val leftX = margin
        val rightX = (metrics.widthPixels - rootW - margin).coerceAtLeast(margin)
        val centerX = params.x + rootW / 2
        val targetX = if (centerX < metrics.widthPixels / 2) leftX else rightX

        // Save final destination right away so position is preserved even if keyboard closes mid-snap
        settings.saveOverlayPosition(targetX, params.y)

        if (abs(params.x - targetX) <= dp(2)) {
            params.x = targetX
            runCatching { windowManager.updateViewLayout(pillContainer, params) }
            scheduleIdleFade()
            return
        }

        cancelEdgeSnap()
        edgeSnapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = EDGE_SNAP_ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val container = pillContainer ?: return@addUpdateListener
                val p = pillParams ?: return@addUpdateListener
                if (!isShowing || isDraggingPill) return@addUpdateListener
                p.x = anim.animatedValue as Int
                runCatching { windowManager.updateViewLayout(container, p) }
            }
            start()
        }
        scheduleIdleFade()
    }

    private fun updateModeBadge(mode: NepaliMode) {
        val btn = modeButton ?: return
        if (btn.text != mode.shortBadge) {
            btn.text = mode.shortBadge
        }
        btn.contentDescription = "Nepali mode: ${mode.displayName}. Tap to switch."
        val bg = btn.background as? GradientDrawable ?: return
        val tint = when (mode) {
            NepaliMode.MIXED_DEVANAGARI -> Color.parseColor("#183063")
            NepaliMode.PURE_DEVANAGARI -> Color.parseColor("#6B122A")
            NepaliMode.ROMANIZED -> Color.parseColor("#1D3B5C")
            NepaliMode.ENGLISH -> Color.parseColor("#14532D")
        }
        bg.setColor(tint)
    }

    private fun showHud(message: String, borderColor: Int, autoHideMs: Long?) {
        if (!isShowing) return
        wakePill(scheduleFadeAgain = false)
        if (isHudAttached && message == lastHudText && borderColor == lastHudBorderColor && autoHideMs == null) {
            return
        }
        lastHudText = message
        lastHudBorderColor = borderColor
        hudHideRunnable?.let { mainHandler.removeCallbacks(it) }
        hudHideRunnable = null

        val tv = hudView ?: TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), dp(6), dp(12), dp(6))
            elevation = dp(10).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#F20B162C"))
                setStroke(dp(1), borderColor)
            }
        }.also { hudView = it }

        tv.text = message
        (tv.background as? GradientDrawable)?.setStroke(dp(1), borderColor)

        val metrics = context.resources.displayMetrics
        val maxHudWidth = (metrics.widthPixels - dp(24)).coerceAtLeast(dp(140))
        tv.measure(
            View.MeasureSpec.makeMeasureSpec(maxHudWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dp(44), View.MeasureSpec.AT_MOST)
        )
        val hudW = tv.measuredWidth.coerceIn(dp(64), maxHudWidth)
        val hudH = tv.measuredHeight.coerceAtLeast(dp(28))

        val pParams = pillParams
        val pillW = pillContainer?.width?.takeIf { it > 0 } ?: dp(140)
        val pillH = pillContainer?.height?.takeIf { it > 0 } ?: dp(64)
        val pillX = pParams?.x ?: (metrics.widthPixels - pillW - dp(12))
        val pillY = pParams?.y ?: (metrics.heightPixels / 2)

        // Center HUD above the pill (or below if near the top of the screen), strictly clamped inside screen margins
        val margin = dp(10)
        val desiredX = pillX + (pillW - hudW) / 2
        val clampedX = desiredX.coerceIn(margin, (metrics.widthPixels - hudW - margin).coerceAtLeast(margin))
        val aboveY = pillY - hudH - dp(8)
        val clampedY = if (aboveY >= dp(36)) aboveY else (pillY + pillH + dp(8))

        if (!isHudAttached) {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = clampedX
                y = clampedY
                windowAnimations = 0
            }
            runCatching {
                windowManager.addView(tv, params)
                hudParams = params
                isHudAttached = true
            }
        } else {
            val params = hudParams
            if (params != null && (params.x != clampedX || params.y != clampedY)) {
                params.x = clampedX
                params.y = clampedY
                runCatching { windowManager.updateViewLayout(tv, params) }
            }
        }

        if (autoHideMs != null) {
            val r = Runnable {
                if (!isHoldingMic && !isTranscribing) {
                    dismissHud()
                }
            }
            hudHideRunnable = r
            mainHandler.postDelayed(r, autoHideMs)
        }
    }

    private fun dismissHud() {
        hudHideRunnable?.let { mainHandler.removeCallbacks(it) }
        hudHideRunnable = null
        val tv = hudView
        if (isHudAttached && tv != null) {
            tv.visibility = View.GONE
            runCatching { windowManager.removeViewImmediate(tv) }
        }
        isHudAttached = false
        hudView = null
        hudParams = null
        lastHudText = ""
        lastHudBorderColor = 0
        scheduleIdleFade()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildPillView(): LinearLayout {
        // Nepali-flag-inspired pill: deep Himalayan Navy body, Royal Blue border, Simrik Crimson mic
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(6), dp(4), dp(6), dp(4))
            elevation = dp(10).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(32).toFloat()
                setColor(Color.parseColor("#F20B162C"))
                setStroke(dp(1.5f), COLOR_HIMALAYAN_BLUE_LIGHT)
            }
        }

        // 1. Drag handle
        val dragHandle = ImageView(context).apply {
            setImageResource(R.drawable.ic_drag)
            setPadding(dp(4), dp(8), dp(2), dp(8))
            contentDescription = "Drag overlay"
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(36))
        }
        attachDragListener(dragHandle)
        pill.addView(dragHandle)

        // 2. Fixed-width mode switcher badge (Mix / शुद्ध / Rom) -> zero relayout lag on tap!
        val modeBtn = TextView(context).apply {
            text = settings.current.activeMode.shortBadge
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            maxLines = 1
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(17).toFloat()
                setColor(Color.parseColor("#183063"))
                setStroke(dp(1), Color.parseColor("#3B82F6"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(34)).apply {
                marginEnd = dp(6)
            }
        }
        attachModeTouchListener(modeBtn)
        modeButton = modeBtn
        updateModeBadge(settings.current.activeMode)
        pill.addView(modeBtn)

        // 3. Generously padded Hold-to-Talk Mic Button (56dp so 12-ray Surya halo never clips!)
        val mic = AudioPulseMicView(context).apply {
            contentDescription = "Hold to talk"
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
        }
        attachHoldToTalkListener(mic)
        micView = mic
        pill.addView(mic)

        // 4. Dismiss button (visible when summoned manually via App Intent)
        val closeBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_close)
            setPadding(dp(5), dp(5), dp(5), dp(5))
            contentDescription = "Dismiss overlay"
            visibility = if (showCloseButton) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                marginStart = dp(2)
            }
            setOnClickListener {
                wakePill(scheduleFadeAgain = false)
                performHapticTick()
                onDismissRequested()
            }
        }
        closeButton = closeBtn
        pill.addView(closeBtn)

        return pill
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(view: View) {
        var initialX = 0
        var initialY = 0
        var downRawX = 0f
        var downRawY = 0f

        view.setOnTouchListener { _, event ->
            val params = pillParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelEdgeSnap()
                    isDraggingPill = true
                    wakePill(scheduleFadeAgain = false)
                    initialX = params.x
                    initialY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    movePillTo(params, initialX + (event.rawX - downRawX).toInt(), initialY + (event.rawY - downRawY).toInt())
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    finishPillDrag(params)
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachModeTouchListener(view: View) {
        var initialX = 0
        var initialY = 0
        var downRawX = 0f
        var downRawY = 0f
        var dragging = false
        val touchSlop = dp(10).toFloat()

        view.setOnTouchListener { _, event ->
            val params = pillParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelEdgeSnap()
                    wakePill(scheduleFadeAgain = false)
                    initialX = params.x
                    initialY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        isDraggingPill = true
                    }
                    if (dragging) {
                        movePillTo(params, initialX + dx.toInt(), initialY + dy.toInt())
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        finishPillDrag(params)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && !isHoldingMic && !isTranscribing) {
                        // Instant synchronous visual update (<1ms) before persisting/HUD
                        val next = settings.cycleMode()
                        updateModeBadge(next)
                        performHapticTick()
                        showHud(next.displayName, COLOR_SIMRIK_CRIMSON, autoHideMs = 1100L)
                    } else {
                        scheduleIdleFade()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun movePillTo(params: WindowManager.LayoutParams, rawX: Int, rawY: Int) {
        val metrics = context.resources.displayMetrics
        val margin = dp(8)
        val rootW = pillContainer?.width?.takeIf { it > 0 } ?: dp(140)
        val rootH = pillContainer?.height?.takeIf { it > 0 } ?: dp(64)
        params.x = rawX.coerceIn(margin, (metrics.widthPixels - rootW - margin).coerceAtLeast(margin))
        params.y = rawY.coerceIn(dp(36), (metrics.heightPixels - rootH - dp(20)).coerceAtLeast(dp(36)))
        imeNudged = false
        preNudgeY = Int.MIN_VALUE
        runCatching { windowManager.updateViewLayout(pillContainer, params) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachHoldToTalkListener(view: AudioPulseMicView) {
        val cancelThresholdPx = dp(60).toFloat()

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelEdgeSnap()
                    wakePill(scheduleFadeAgain = false)
                    if (isTranscribing) {
                        engine.requestAbort()
                        performHapticTick()
                        showHud("Cancelling…", Color.parseColor("#F59E0B"), autoHideMs = 900L)
                        return@setOnTouchListener true
                    }
                    micDownRawX = event.rawX
                    isSlideCancelled = false
                    beginHoldRecording()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!isHoldingMic) return@setOnTouchListener true
                    val dx = event.rawX - micDownRawX
                    val shouldCancel = dx < -cancelThresholdPx
                    if (shouldCancel != isSlideCancelled) {
                        isSlideCancelled = shouldCancel
                        performHapticTick()
                        if (shouldCancel) {
                            micView?.setState(AudioPulseMicView.VisualState.CANCEL_TARGET)
                            showHud("Release to cancel", Color.parseColor("#F59E0B"), autoHideMs = null)
                        } else {
                            micView?.setState(AudioPulseMicView.VisualState.RECORDING)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!isHoldingMic) return@setOnTouchListener true
                    val cancelled = isSlideCancelled || event.actionMasked == MotionEvent.ACTION_CANCEL
                    finishHoldRecording(cancelled)
                    true
                }

                else -> false
            }
        }
    }

    private fun cancelLivePipeline() {
        pipelineChannel?.close()
        pipelineChannel = null
        if (pipelineJob?.isActive == true) {
            engine.requestAbort()
        }
        pipelineJob?.cancel()
        pipelineJob = null
        pipelineParts.clear()
        pipelineCompletedCount.set(0)
        pipelineError.set(null)
        pipelineAborted = false
    }

    private fun beginHoldRecording() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(context, "Grant Microphone permission in NepType Voice", Toast.LENGTH_LONG).show()
            val i = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(i) }
            return
        }

        startMicGuardService()
        audioFocus.request()
        cancelLivePipeline()

        val curSettings = settings.current
        val activeMode = curSettings.activeMode
        val useLivePipeline = curSettings.livePausePipeline && curSettings.pauseSplitMs >= 400
        pipelineMode = activeMode

        if (useLivePipeline) {
            val ch = Channel<FloatArray>(Channel.UNLIMITED)
            pipelineChannel = ch
            pipelineJob = scope.launch(Dispatchers.IO) {
                for (clausePcm in ch) {
                    val res = engine.transcribeClause(clausePcm, activeMode)
                    if (res.aborted) {
                        pipelineAborted = true
                        break
                    }
                    if (res.errorMessage != null) {
                        pipelineError.compareAndSet(null, res.errorMessage)
                        break
                    }
                    if (res.text.isNotBlank()) {
                        pipelineParts.add(res.text)
                        pipelineCompletedCount.incrementAndGet()
                    }
                }
            }
        }

        val maxMs = engine.getMaxAudioMsOrDefault()
        val started = recorder.start(
            maxDurationMs = maxMs,
            pauseSplitMs = if (useLivePipeline) curSettings.pauseSplitMs else 0,
            onLevelUpdate = { level, elapsedMs ->
                mainHandler.post {
                    if (!isHoldingMic) return@post
                    micView?.setAudioLevel(level)
                    if (!isSlideCancelled) {
                        val secs = elapsedMs / 1000L
                        val rem = (secs % 60L).toInt()
                        val mins = (secs / 60L).toInt()
                        val modeBadge = activeMode.shortBadge
                        val ready = pipelineCompletedCount.get()
                        val suffix = if (ready > 0) " · $ready ready" else ""
                        showHud(
                            String.format("● %d:%02d  [%s]%s  ← Cancel", mins, rem, modeBadge, suffix),
                            COLOR_SIMRIK_CRIMSON,
                            autoHideMs = null
                        )
                    }
                }
            },
            onClauseReady = if (useLivePipeline) {
                { clausePcm ->
                    pipelineChannel?.trySend(clausePcm)
                }
            } else {
                null
            },
            onMaxDurationReached = {
                mainHandler.post {
                    if (isHoldingMic) {
                        finishHoldRecording(cancelled = false)
                    }
                }
            }
        )

        if (!started) {
            cancelLivePipeline()
            audioFocus.abandon()
            stopMicGuardService()
            showBriefStatus("Mic busy or unavailable", 2000L, Color.parseColor("#F59E0B"))
            return
        }

        isHoldingMic = true
        performHapticStrong()
        micView?.setState(AudioPulseMicView.VisualState.RECORDING)
        val modeBadge = activeMode.shortBadge
        showHud("● 0:00  [$modeBadge]  ← Cancel", COLOR_SIMRIK_CRIMSON, autoHideMs = null)

        engine.warmUpAsync()
    }

    private fun finishHoldRecording(cancelled: Boolean) {
        isHoldingMic = false
        audioFocus.abandon()
        if (cancelled) {
            recorder.cancel()
            cancelLivePipeline()
            stopMicGuardService()
            micView?.setState(AudioPulseMicView.VisualState.IDLE)
            showBriefStatus("Cancelled", 850L, Color.parseColor("#64748B"))
            return
        }

        val releaseNs = System.nanoTime()
        val capture = recorder.stop()
        val usedPipeline = (pipelineChannel != null && capture.emittedClauseCount > 0)

        if (!usedPipeline && (capture.durationMs < PcmAudioRecorder.MIN_VALID_DURATION_MS || capture.pcm.isEmpty())) {
            cancelLivePipeline()
            stopMicGuardService()
            micView?.setState(AudioPulseMicView.VisualState.IDLE)
            showBriefStatus("Hold longer to speak", 1100L, Color.parseColor("#F59E0B"))
            return
        }

        performHapticTick()
        isTranscribing = true
        val mode = if (usedPipeline) pipelineMode else settings.current.activeMode
        micView?.setState(AudioPulseMicView.VisualState.TRANSCRIBING)
        showHud("Transcribing (${mode.shortBadge})… · Tap to stop", COLOR_HIMALAYAN_BLUE_LIGHT, autoHideMs = null)

        activeTranscribeJob?.cancel()
        if (usedPipeline) {
            val ch = pipelineChannel
            val pJob = pipelineJob
            pipelineChannel = null
            pipelineJob = null

            if (capture.pcm.isNotEmpty()) {
                ch?.trySend(capture.pcm)
            }
            ch?.close()

            activeTranscribeJob = scope.launch {
                try {
                    pJob?.join()
                    engine.finishPipelinedSession()
                    val waitMs = (System.nanoTime() - releaseNs) / 1_000_000L
                    val text = ClauseJoiner.join(pipelineParts)
                    val errMsg = pipelineError.get()
                    val aborted = pipelineAborted
                    pipelineParts.clear()
                    pipelineCompletedCount.set(0)
                    pipelineError.set(null)
                    pipelineAborted = false

                    val outcome = com.neptype.voice.engine.TranscriptionOutcome(
                        text = text,
                        mode = mode,
                        audioDurationMs = capture.durationMs,
                        inferenceMs = waitMs,
                        wasTruncated = false,
                        aborted = aborted,
                        errorMessage = errMsg
                    )
                    handleTranscriptionOutcome(outcome)
                } catch (e: Exception) {
                    Log.e(TAG, "Pipelined transcription error", e)
                    isTranscribing = false
                    stopMicGuardService()
                    micView?.setState(AudioPulseMicView.VisualState.IDLE)
                    showBriefStatus("Error: ${e.message?.take(34) ?: "unknown"}", 2500L, Color.parseColor("#F59E0B"))
                }
            }
        } else {
            // No clauses emitted mid-hold -> close idle channel and run normal single-shot path
            cancelLivePipeline()
            activeTranscribeJob = scope.launch {
                try {
                    val outcome = engine.transcribe(capture.pcm, mode)
                    handleTranscriptionOutcome(outcome)
                } catch (e: Exception) {
                    Log.e(TAG, "Transcription pipeline error", e)
                    isTranscribing = false
                    stopMicGuardService()
                    micView?.setState(AudioPulseMicView.VisualState.IDLE)
                    showBriefStatus("Error: ${e.message?.take(34) ?: "unknown"}", 2500L, Color.parseColor("#F59E0B"))
                }
            }
        }
    }

    private fun handleTranscriptionOutcome(outcome: com.neptype.voice.engine.TranscriptionOutcome) {
        isTranscribing = false
        stopMicGuardService()

        when {
            outcome.aborted -> {
                micView?.setState(AudioPulseMicView.VisualState.IDLE)
                showBriefStatus("Aborted", 900L, Color.parseColor("#64748B"))
            }
            outcome.errorMessage != null -> {
                micView?.setState(AudioPulseMicView.VisualState.IDLE)
                showBriefStatus(outcome.errorMessage.take(44), 2800L, Color.parseColor("#F59E0B"))
            }
            outcome.text.isBlank() -> {
                micView?.setState(AudioPulseMicView.VisualState.IDLE)
                showBriefStatus("No speech detected", 1300L, Color.parseColor("#64748B"))
            }
            else -> {
                val insertRes = TextInserter.insertText(
                    service = accessibilityService,
                    context = context,
                    text = outcome.text,
                    smartSpacing = settings.current.smartSpacing,
                    restoreClipboardAfterPaste = settings.current.restoreClipboardAfterPaste
                )
                if (insertRes.insertedDirectly && settings.current.autoLearnWords) {
                    app.autoVocabularyLearner.recordInsertion(
                        packageName = insertRes.targetPackage,
                        insertedText = outcome.text,
                        fieldTextAfterInsert = insertRes.fieldTextAfter
                    )
                }
                history.add(
                    mode = outcome.mode,
                    text = outcome.text,
                    audioDurationMs = outcome.audioDurationMs,
                    inferenceMs = outcome.inferenceMs,
                    insertedDirectly = insertRes.insertedDirectly
                )
                performHapticSuccess()
                micView?.setState(AudioPulseMicView.VisualState.SUCCESS)
                val banner = if (insertRes.insertedDirectly) {
                    String.format("Inserted · %.2fs", outcome.inferenceMs / 1000.0)
                } else {
                    "Copied: ${outcome.text.take(26)}"
                }
                showBriefStatus(banner, 1500L, Color.parseColor("#22C55E"))
                mainHandler.postDelayed({
                    if (!isHoldingMic && !isTranscribing) {
                        micView?.setState(AudioPulseMicView.VisualState.IDLE)
                        OverlayCoordinator.onDictationCompleted(context)
                    }
                }, 600L)
            }
        }
    }

    private fun startMicGuardService() {
        if (accessibilityService != null) {
            val intent = Intent(context, OverlayForegroundService::class.java).apply {
                action = OverlayForegroundService.ACTION_START_MIC_GUARD
            }
            OverlayCoordinator.startForegroundSafe(context, intent)
        }
    }

    private fun stopMicGuardService() {
        if (accessibilityService != null) {
            val intent = Intent(context, OverlayForegroundService::class.java).apply {
                action = OverlayForegroundService.ACTION_STOP_MIC_GUARD
            }
            runCatching { context.startService(intent) }
        }
    }

    private fun performHapticTick() {
        if (!settings.current.hapticsEnabled) return
        vibrate(14L, 90)
    }

    private fun performHapticStrong() {
        if (!settings.current.hapticsEnabled) return
        vibrate(26L, 180)
    }

    private fun performHapticSuccess() {
        if (!settings.current.hapticsEnabled) return
        vibrate(18L, 140)
    }

    @Suppress("DEPRECATION")
    private fun vibrate(durationMs: Long, amplitude: Int) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
            } else {
                vibrator.vibrate(durationMs)
            }
        }
    }

    companion object {
        private const val TAG = "NepTypeOverlay"
        private const val IDLE_FADE_DELAY_MS = 3_000L
        private const val IDLE_FADE_ANIM_MS = 260L
        private const val IDLE_PILL_ALPHA = 0.42f
        private const val EDGE_SNAP_ANIM_MS = 180L
        private val COLOR_SIMRIK_CRIMSON = Color.parseColor("#DC143C")
        private val COLOR_HIMALAYAN_BLUE_LIGHT = Color.parseColor("#2B6CE4")
    }
}
