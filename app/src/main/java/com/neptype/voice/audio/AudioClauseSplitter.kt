package com.neptype.voice.audio

import kotlin.math.sqrt

/**
 * Lightweight energy-based silence trimmer and mid-hold pause clause splitter
 * operating on 16 kHz mono float32 PCM.
 *
 * - Trims dead leading/trailing silence (preserving 120ms speech padding) to speed up Canary.
 * - When pauseSplitMs > 0, splits a single long hold into separate clauses wherever two
 *   substantial speech segments (>= 420ms) are separated by a genuine silence gap (>= pauseSplitMs).
 */
object AudioClauseSplitter {

    private const val SAMPLE_RATE = 16_000
    private const val FRAME_MS = 20
    private const val FRAME_SAMPLES = (SAMPLE_RATE * FRAME_MS) / 1000 // 320 samples
    private const val EDGE_PAD_FRAMES = 6 // 120ms
    private const val MIN_SPEECH_FRAMES = 21 // 420ms minimum speech per split clause
    private const val MIN_THRESHOLD = 0.012f
    private const val MAX_THRESHOLD = 0.055f

    fun splitAndTrim(pcm: FloatArray, pauseSplitMs: Int): List<FloatArray> {
        val totalFrames = pcm.size / FRAME_SAMPLES
        if (totalFrames < 15) {
            return listOf(pcm)
        }

        val rms = FloatArray(totalFrames)
        for (f in 0 until totalFrames) {
            val start = f * FRAME_SAMPLES
            var sumSq = 0.0
            for (i in start until start + FRAME_SAMPLES) {
                val v = pcm[i].toDouble()
                sumSq += v * v
            }
            rms[f] = sqrt(sumSq / FRAME_SAMPLES).toFloat()
        }

        // Estimate adaptive noise floor from 15th percentile frame energy
        val sorted = rms.copyOf().also { it.sort() }
        val p15 = sorted[(totalFrames * 15) / 100]
        val peak = sorted[totalFrames - 1]
        if (peak < MIN_THRESHOLD) {
            // Very quiet clip: return unmodified so ASR can decide
            return listOf(pcm)
        }

        val threshold = (p15 * 2.8f).coerceIn(MIN_THRESHOLD, MAX_THRESHOLD).coerceAtMost(peak * 0.45f)
        val active = BooleanArray(totalFrames) { rms[it] >= threshold }

        val firstActive = active.indexOfFirst { it }
        val lastActive = active.indexOfLast { it }
        if (firstActive < 0 || lastActive < firstActive) {
            return listOf(pcm)
        }

        // Always trim dead leading/trailing silence (with 120ms pad)
        val trimStartFrame = (firstActive - EDGE_PAD_FRAMES).coerceAtLeast(0)
        val trimEndFrame = (lastActive + EDGE_PAD_FRAMES + 1).coerceAtMost(totalFrames)

        if (pauseSplitMs <= 0) {
            return listOf(sliceFrames(pcm, trimStartFrame, trimEndFrame))
        }

        val minPauseFrames = (pauseSplitMs / FRAME_MS).coerceAtLeast(15)

        // Find genuine silence gaps >= minPauseFrames strictly inside [firstActive..lastActive]
        val splitPoints = ArrayList<Int>()
        var speechRun = 0
        var silenceRun = 0
        var silenceStart = -1

        for (f in firstActive..lastActive) {
            if (active[f]) {
                if (silenceStart >= 0 && silenceRun >= minPauseFrames && speechRun >= MIN_SPEECH_FRAMES) {
                    val remainingSpeech = countActive(active, f, lastActive)
                    if (remainingSpeech >= MIN_SPEECH_FRAMES) {
                        splitPoints.add(silenceStart + silenceRun / 2)
                        speechRun = 0
                    }
                }
                silenceRun = 0
                silenceStart = -1
                speechRun++
            } else {
                if (silenceStart < 0) {
                    silenceStart = f
                }
                silenceRun++
            }
        }

        if (splitPoints.isEmpty()) {
            return listOf(sliceFrames(pcm, trimStartFrame, trimEndFrame))
        }

        val clauses = ArrayList<FloatArray>(splitPoints.size + 1)
        var segStart = trimStartFrame
        for (mid in splitPoints) {
            val endFrame = (mid + 2).coerceAtMost(trimEndFrame)
            if (endFrame - segStart >= MIN_SPEECH_FRAMES) {
                clauses.add(sliceFrames(pcm, segStart, endFrame))
                segStart = (mid - 2).coerceAtLeast(trimStartFrame)
            }
        }
        if (trimEndFrame - segStart >= 10) {
            clauses.add(sliceFrames(pcm, segStart, trimEndFrame))
        }
        return if (clauses.isEmpty()) listOf(sliceFrames(pcm, trimStartFrame, trimEndFrame)) else clauses
    }

    private fun countActive(active: BooleanArray, from: Int, toInclusive: Int): Int {
        var c = 0
        for (i in from..toInclusive) {
            if (active[i]) c++
        }
        return c
    }

    private fun sliceFrames(pcm: FloatArray, startFrame: Int, endFrame: Int): FloatArray {
        val startSample = (startFrame * FRAME_SAMPLES).coerceIn(0, pcm.size)
        val endSample = (endFrame * FRAME_SAMPLES).coerceIn(startSample, pcm.size)
        return pcm.copyOfRange(startSample, endSample)
    }
}
