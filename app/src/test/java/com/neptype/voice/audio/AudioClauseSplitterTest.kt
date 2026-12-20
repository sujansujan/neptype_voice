package com.neptype.voice.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class AudioClauseSplitterTest {

    private fun makeTone(durationMs: Int, amp: Float = 0.25f): FloatArray {
        val n = (16_000 * durationMs) / 1000
        return FloatArray(n) { i -> (amp * sin(2.0 * Math.PI * 440.0 * i / 16_000.0)).toFloat() }
    }

    private fun makeSilence(durationMs: Int): FloatArray = FloatArray((16_000 * durationMs) / 1000)

    private fun concat(vararg parts: FloatArray): FloatArray {
        val total = parts.sumOf { it.size }
        val out = FloatArray(total)
        var pos = 0
        for (p in parts) {
            p.copyInto(out, pos)
            pos += p.size
        }
        return out
    }

    @Test
    fun trimsLeadingAndTrailingDeadSilence() {
        val pcm = concat(makeSilence(1000), makeTone(800), makeSilence(1000))
        val clauses = AudioClauseSplitter.splitAndTrim(pcm, pauseSplitMs = 650)
        assertEquals(1, clauses.size)
        // Trimmed clip should be much shorter than 2800ms (~1040ms with 120ms pads)
        assertTrue("Expected trimmed length < 1400ms, got ${clauses[0].size * 1000 / 16000}ms", clauses[0].size < 16_000 * 14 / 10)
    }

    @Test
    fun splitsTwoClausesSeparatedByLongPause() {
        val pcm = concat(makeSilence(300), makeTone(900), makeSilence(800), makeTone(900), makeSilence(300))
        val clauses = AudioClauseSplitter.splitAndTrim(pcm, pauseSplitMs = 650)
        assertEquals(2, clauses.size)
    }

    @Test
    fun doesNotSplitOnBriefNaturalBreath() {
        val pcm = concat(makeTone(900), makeSilence(250), makeTone(900))
        val clauses = AudioClauseSplitter.splitAndTrim(pcm, pauseSplitMs = 650)
        assertEquals(1, clauses.size)
    }

    @Test
    fun respectsPauseSplitOff() {
        val pcm = concat(makeTone(900), makeSilence(900), makeTone(900))
        val clauses = AudioClauseSplitter.splitAndTrim(pcm, pauseSplitMs = 0)
        assertEquals(1, clauses.size)
    }
}
