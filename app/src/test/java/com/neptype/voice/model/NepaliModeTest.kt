package com.neptype.voice.model

import org.junit.Assert.assertEquals
import org.junit.Test

class NepaliModeTest {

    @Test
    fun cyclesCleanlyAcrossAllFourModesIncludingEnglish() {
        assertEquals(NepaliMode.PURE_DEVANAGARI, NepaliMode.MIXED_DEVANAGARI.next())
        assertEquals(NepaliMode.ROMANIZED, NepaliMode.PURE_DEVANAGARI.next())
        assertEquals(NepaliMode.ENGLISH, NepaliMode.ROMANIZED.next())
        assertEquals(NepaliMode.MIXED_DEVANAGARI, NepaliMode.ENGLISH.next())
    }

    @Test
    fun resolvesEnglishModeByIdAndLanguageCode() {
        assertEquals(NepaliMode.ENGLISH, NepaliMode.fromId("en"))
        assertEquals(NepaliMode.ENGLISH, NepaliMode.fromId("EN"))
        assertEquals(NepaliMode.ENGLISH, NepaliMode.fromId("english"))
        assertEquals("en", NepaliMode.ENGLISH.languageCode)
        assertEquals("EN", NepaliMode.ENGLISH.shortBadge)
    }
}
