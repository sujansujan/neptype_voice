package com.neptype.voice.model

import com.neptype.voice.engine.NativeTranscribeEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NepaliModeTest {

    @Test
    fun cyclesThroughAllThreeModesMatchingAhkOrder() {
        val m1 = NepaliMode.MIXED_DEVANAGARI
        val m2 = m1.next()
        val m3 = m2.next()
        val back = m3.next()

        assertEquals(NepaliMode.PURE_DEVANAGARI, m2)
        assertEquals(NepaliMode.ROMANIZED, m3)
        assertEquals(NepaliMode.MIXED_DEVANAGARI, back)
    }

    @Test
    fun matchesAhkFlagsExactly() {
        assertEquals("ne", NepaliMode.MIXED_DEVANAGARI.languageCode)
        assertEquals(NativeTranscribeEngine.ITN_DEFAULT, NepaliMode.MIXED_DEVANAGARI.itnMode)
        assertFalse(NepaliMode.MIXED_DEVANAGARI.applyRomanizedCleaner)

        assertEquals("ne", NepaliMode.PURE_DEVANAGARI.languageCode)
        assertEquals(NativeTranscribeEngine.ITN_OFF, NepaliMode.PURE_DEVANAGARI.itnMode)
        assertFalse(NepaliMode.PURE_DEVANAGARI.applyRomanizedCleaner)

        assertEquals("ne-Latn", NepaliMode.ROMANIZED.languageCode)
        assertEquals(NativeTranscribeEngine.ITN_DEFAULT, NepaliMode.ROMANIZED.itnMode)
        assertTrue(NepaliMode.ROMANIZED.applyRomanizedCleaner)
    }

    @Test
    fun resolvesIntentModeIds() {
        assertEquals(NepaliMode.MIXED_DEVANAGARI, NepaliMode.fromId("mixed"))
        assertEquals(NepaliMode.PURE_DEVANAGARI, NepaliMode.fromId("pure"))
        assertEquals(NepaliMode.ROMANIZED, NepaliMode.fromId("romanized"))
        assertEquals(NepaliMode.ROMANIZED, NepaliMode.fromId("ne-Latn"))
    }
}
