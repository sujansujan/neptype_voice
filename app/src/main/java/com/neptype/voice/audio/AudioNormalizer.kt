package com.neptype.voice.audio

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Gentle automatic gain normalizer for quiet or whispered 16 kHz float32 PCM speech.
 *
 * - Leaves normal/loud speech completely untouched.
 * - Refuses to boost dead silence or pure low-level room noise (prevents ASR hallucinations).
 * - Boosts soft/whispered speech up toward a comfortable ASR energy level with peak headroom
 *   and soft-knee limiting so clipping never occurs.
 */
object AudioNormalizer {

    private const val FRAME_SAMPLES = 320 // 20 ms at 16 kHz
    private const val SILENCE_PEAK_FLOOR = 0.0045f // ~ -47 dBFS
    private const val SILENCE_RMS_FLOOR = 0.0015f
    private const val TARGET_ACTIVE_RMS = 0.085f // ~ -21 dBFS
    private const val MAX_TARGET_PEAK = 0.88f
    private const val MAX_GAIN = 6.0f // up to ~ +15.5 dB
    private const val MIN_WORTHWHILE_GAIN = 1.08f
    private const val ALREADY_LOUD_PEAK = 0.65f

    fun normalizeQuietSpeech(pcm: FloatArray): FloatArray {
        if (pcm.isEmpty()) return pcm

        var peak = 0f
        for (v in pcm) {
            val a = abs(v)
            if (a > peak) peak = a
        }

        // Pure silence / digital floor -> never amplify room hiss
        if (peak < SILENCE_PEAK_FLOOR) return pcm
        // Already strong signal -> no change needed
        if (peak >= ALREADY_LOUD_PEAK) return pcm

        val activeRms = computeActiveSpeechRms(pcm)
        if (activeRms < SILENCE_RMS_FLOOR || activeRms >= TARGET_ACTIVE_RMS) {
            return pcm
        }

        val desiredGain = TARGET_ACTIVE_RMS / activeRms
        val peakSafeGain = MAX_TARGET_PEAK / peak
        val gain = minOf(desiredGain, peakSafeGain, MAX_GAIN)
        if (gain < MIN_WORTHWHILE_GAIN) {
            return pcm
        }

        val out = FloatArray(pcm.size)
        for (i in pcm.indices) {
            val scaled = pcm[i] * gain
            out[i] = softLimit(scaled)
        }
        return out
    }

    private fun computeActiveSpeechRms(pcm: FloatArray): Float {
        val totalFrames = pcm.size / FRAME_SAMPLES
        if (totalFrames <= 0) {
            var sumSq = 0.0
            for (v in pcm) sumSq += v.toDouble() * v.toDouble()
            return sqrt(sumSq / pcm.size).toFloat()
        }

        val frameRms = FloatArray(totalFrames)
        var maxFrameRms = 0f
        for (f in 0 until totalFrames) {
            val start = f * FRAME_SAMPLES
            var sumSq = 0.0
            for (i in start until start + FRAME_SAMPLES) {
                val v = pcm[i].toDouble()
                sumSq += v * v
            }
            val r = sqrt(sumSq / FRAME_SAMPLES).toFloat()
            frameRms[f] = r
            if (r > maxFrameRms) maxFrameRms = r
        }

        if (maxFrameRms <= 0f) return 0f
        val activeCutoff = maxFrameRms * 0.25f
        var activeSumSq = 0.0
        var activeCount = 0
        for (r in frameRms) {
            if (r >= activeCutoff) {
                activeSumSq += r.toDouble() * r.toDouble()
                activeCount++
            }
        }
        if (activeCount == 0) return maxFrameRms
        return sqrt(activeSumSq / activeCount).toFloat()
    }

    private fun softLimit(x: Float): Float {
        val a = abs(x)
        if (a <= 0.90f) return x
        val sign = if (x >= 0f) 1f else -1f
        // Smooth saturation asymptotically approaching 0.96
        val excess = (a - 0.90f) / 0.06f
        return sign * (0.90f + 0.06f * tanh(excess.toDouble()).toFloat())
    }
}
