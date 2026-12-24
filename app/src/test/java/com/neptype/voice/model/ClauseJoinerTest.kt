package com.neptype.voice.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ClauseJoinerTest {

    @Test
    fun stitchesEnglishMidSentenceHesitationsAfterDanglingArticles() {
        val parts = listOf(
            "Good afternoon, got the shrink wrap from the new supplier, but they have sent the.",
            "Sheet only there is no sealing at the.",
            "It's not cylindrical in shape, basically."
        )
        assertEquals(
            "Good afternoon, got the shrink wrap from the new supplier, but they have sent the sheet only there is no sealing at the it's not cylindrical in shape, basically.",
            ClauseJoiner.join(parts)
        )
    }

    @Test
    fun stitchesNepaliAndRomanizedDanglingWords() {
        val parts = listOf(
            "Bihibar Saurabh aauchha.",
            "Usle uta.",
            "Pack gareko manchhesita kura garchha, ani tyaspachhi jane."
        )
        assertEquals(
            "Bihibar Saurabh aauchha. Usle uta pack gareko manchhesita kura garchha, ani tyaspachhi jane.",
            ClauseJoiner.join(parts)
        )

        val devaParts = listOf("मेरो घरको।", "चाबी हरायो।")
        assertEquals("मेरो घरको। चाबी हरायो।", ClauseJoiner.join(devaParts))

        val devaDangling = listOf("मेरो।", "किताब यतै छ।")
        assertEquals("मेरो किताब यतै छ।", ClauseJoiner.join(devaDangling))
    }

    @Test
    fun preservesStandaloneIAndAcronymsWhenStitching() {
        assertEquals(
            "But I think it's ready.",
            ClauseJoiner.join(listOf("But.", "I think it's ready."))
        )
        assertEquals(
            "Send the PDF today.",
            ClauseJoiner.join(listOf("Send the.", "PDF today."))
        )
    }
}
