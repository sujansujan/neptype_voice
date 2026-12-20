package com.neptype.voice.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.content.ContextCompat
import com.neptype.voice.R
import kotlin.math.cos
import kotlin.math.sin

/**
 * Nepali-flag-inspired hold-to-talk mic button:
 * - Simrik Crimson (#DC143C) core framed by Himalayan Navy (#003893) ring.
 * - Live 12-ray Surya (sun) pulse halo driven by voice RMS amplitude during recording.
 * - Always draws strictly within its padded bounds so it is never clipped.
 */
class AudioPulseMicView(context: Context) : View(context) {

    enum class VisualState {
        IDLE,
        RECORDING,
        CANCEL_TARGET,
        TRANSCRIBING,
        SUCCESS
    }

    private var state: VisualState = VisualState.IDLE
    private var smoothedLevel: Float = 0f
    private var spinnerAngle: Float = 0f
    private var rayAngleOffset: Float = 0f

    private val micDrawable: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_mic)
    private val checkDrawable: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_check)
    private val stopDrawable: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_stop)

    private val density = context.resources.displayMetrics.density

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.2f * density
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * density
    }
    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val spinnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.WHITE
        strokeWidth = 2.6f * density
    }
    private val spinnerRect = RectF()

    fun setState(newState: VisualState) {
        if (state != newState) {
            state = newState
            if (newState != VisualState.RECORDING) {
                smoothedLevel = 0f
            }
            invalidate()
        }
    }

    fun setAudioLevel(level: Float) {
        val target = level.coerceIn(0f, 1f)
        smoothedLevel = smoothedLevel * 0.50f + target * 0.50f
        if (state == VisualState.RECORDING) {
            rayAngleOffset = (rayAngleOffset + 2.5f) % 360f
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxRadius = (minOf(width, height) / 2f) - 2f * density
        val coreRadius = maxRadius * 0.72f

        when (state) {
            VisualState.IDLE -> {
                circlePaint.color = COLOR_SIMRIK_CRIMSON
                canvas.drawCircle(cx, cy, coreRadius, circlePaint)

                ringPaint.color = COLOR_HIMALAYAN_BLUE_LIGHT
                canvas.drawCircle(cx, cy, coreRadius + 1.5f * density, ringPaint)

                drawIcon(canvas, micDrawable, cx, cy, (20 * density).toInt())
            }

            VisualState.RECORDING -> {
                // Soft crimson-gold aura strictly within maxRadius
                val auraR = coreRadius + (maxRadius - coreRadius) * (0.28f + 0.72f * smoothedLevel)
                haloPaint.color = Color.argb(85, 220, 20, 60)
                canvas.drawCircle(cx, cy, auraR, haloPaint)

                // 12 Nepali Surya rays radiating cleanly around the core
                val innerRay = coreRadius + 2.5f * density
                val outerRay = innerRay + (maxRadius - innerRay) * (0.35f + 0.65f * smoothedLevel)
                rayPaint.color = Color.argb(210, 255, 214, 102)
                for (i in 0 until 12) {
                    val rad = Math.toRadians((i * 30.0) + rayAngleOffset)
                    val sx = cx + (innerRay * cos(rad)).toFloat()
                    val sy = cy + (innerRay * sin(rad)).toFloat()
                    val ex = cx + (outerRay * cos(rad)).toFloat()
                    val ey = cy + (outerRay * sin(rad)).toFloat()
                    canvas.drawLine(sx, sy, ex, ey, rayPaint)
                }

                circlePaint.color = COLOR_SIMRIK_BRIGHT
                canvas.drawCircle(cx, cy, coreRadius, circlePaint)

                ringPaint.color = Color.WHITE
                canvas.drawCircle(cx, cy, coreRadius, ringPaint)

                drawIcon(canvas, micDrawable, cx, cy, (21 * density).toInt())
            }

            VisualState.CANCEL_TARGET -> {
                haloPaint.color = Color.argb(110, 245, 158, 11)
                canvas.drawCircle(cx, cy, maxRadius * 0.94f, haloPaint)

                circlePaint.color = Color.parseColor("#334155")
                canvas.drawCircle(cx, cy, coreRadius, circlePaint)

                ringPaint.color = Color.parseColor("#F59E0B")
                canvas.drawCircle(cx, cy, coreRadius, ringPaint)

                drawIcon(canvas, micDrawable, cx, cy, (19 * density).toInt())
            }

            VisualState.TRANSCRIBING -> {
                circlePaint.color = COLOR_HIMALAYAN_BLUE
                canvas.drawCircle(cx, cy, coreRadius, circlePaint)

                val inset = coreRadius - 4.5f * density
                spinnerRect.set(cx - inset, cy - inset, cx + inset, cy + inset)
                canvas.drawArc(spinnerRect, spinnerAngle, 115f, false, spinnerPaint)
                drawIcon(canvas, stopDrawable, cx, cy, (13 * density).toInt())

                spinnerAngle = (spinnerAngle + 9f) % 360f
                postInvalidateOnAnimation()
            }

            VisualState.SUCCESS -> {
                circlePaint.color = Color.parseColor("#16A34A")
                canvas.drawCircle(cx, cy, coreRadius, circlePaint)
                drawIcon(canvas, checkDrawable, cx, cy, (20 * density).toInt())
            }
        }
    }

    private fun drawIcon(canvas: Canvas, drawable: Drawable?, cx: Float, cy: Float, sizePx: Int) {
        if (drawable == null) return
        val half = sizePx / 2
        drawable.setBounds(
            (cx - half).toInt(),
            (cy - half).toInt(),
            (cx + half).toInt(),
            (cy + half).toInt()
        )
        drawable.draw(canvas)
    }

    companion object {
        private val COLOR_SIMRIK_CRIMSON = Color.parseColor("#DC143C")
        private val COLOR_SIMRIK_BRIGHT = Color.parseColor("#F4244C")
        private val COLOR_HIMALAYAN_BLUE = Color.parseColor("#003893")
        private val COLOR_HIMALAYAN_BLUE_LIGHT = Color.parseColor("#2B6CE4")
    }
}
