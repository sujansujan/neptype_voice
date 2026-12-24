package com.neptype.voice.audio

import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioNormalizerTest {

    private fun sineWave(amplitude: Float, samples: Int = 16_000): FloatArray {
        return FloatArray(samples) { i ->
            (amplitude * sin(2.0 * PI * 220.0 * i / 16_000.0)).toFloat()
        }
    }

    @Test
    fun boostsQuietWhisperWithoutClipping() {
        val quiet = sineWave(amplitude = 0.02f) // active RMS ~ 0.014
        val boosted = AudioNormalizer.normalizeQuietSpeech(quiet)
        val outPeak = boosted.maxOf { abs(it) }
        assertTrue("Expected significant boost above 0.08, got $outPeak", outPeak > 0.08f)
        assertTrue("Expected safe headroom <= 0.96, got $outPeak", outPeak <= 0.96f)
    }

    @Test
    fun leavesDeadSilenceUntouched() {
        val silence = sineWave(amplitude = 0.001f)
        val result = AudioNormalizer.normalizeQuietSpeech(silence)
        assertSame(silence, result)
    }

    @Test
    fun leavesNormalLoudSpeechUntouched() {
        val normal = sineWave(amplitude = 0.35f) // active RMS ~ 0.25 > target 0.085
        val result = AudioNormalizer.normalizeQuietSpeech(normal)
        assertSame(normal, result)
    }

    @Test
    fun respectsMaxGainCapOnVerySoftSpeech() {
        val verySoft = sineWave(amplitude = 0.008f)
        val boosted = AudioNormalizer.normalizeQuietSpeech(verySoft)
        val outPeak = boosted.maxOf { abs(it) }
        // Max gain is 6x -> 0.008 * 6 = 0.048
        assertTrue("Expected boost ~6x (0.04..0.055), got $outPeak", outPeak in 0.04f..0.055f)
    }
}
