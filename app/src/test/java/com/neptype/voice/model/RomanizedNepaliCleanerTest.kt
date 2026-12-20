package com.neptype.voice.model

import org.junit.Assert.assertEquals
import org.junit.Test

class RomanizedNepaliCleanerTest {

    @Test
    fun stripsTrailingNFromCommonNepaliStems() {
        assertEquals("ma pani yaha base", RomanizedNepaliCleaner.clean("ma panin yahan basen"))
        assertEquals("kaha chahi gare", RomanizedNepaliCleaner.clean("kahan chahin garen"))
        assertEquals("sadhai dherai ramrai hune", RomanizedNepaliCleaner.clean("sadhain dherain ramrain hunen"))
    }

    @Test
    fun stripsMorphologicalVerbConjugations() {
        assertEquals("garina", RomanizedNepaliCleaner.clean("garinan"))
        assertEquals("khandina", RomanizedNepaliCleaner.clean("khandinan"))
        assertEquals("bhanaye", RomanizedNepaliCleaner.clean("bhanayen"))
        assertEquals("jaau", RomanizedNepaliCleaner.clean("jaaun"))
    }

    @Test
    fun preservesCaseAndEnglishLoanwords() {
        assertEquals("Yaha meeting plan gare", RomanizedNepaliCleaner.clean("Yahan meeting plan garen"))
        assertEquals("train station green screen", RomanizedNepaliCleaner.clean("train station green screen"))
    }
}
