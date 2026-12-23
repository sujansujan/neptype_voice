package com.neptype.voice.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoVocabularyLearnerTest {

    @Test
    fun learnsSingleWordSpellingFix() {
        val fixes = AutoVocabularyLearner.extractSafeWordCorrections(
            beforeText = "Ani sristi ma'am le bhanubhayo.",
            afterText = "Ani Srishti ma'am le bhanubhayo."
        )
        assertEquals(listOf(AutoVocabularyLearner.CorrectionPair("sristi", "Srishti")), fixes)
    }

    @Test
    fun learnsAnchoredCrossScriptReplacement() {
        val fixes = AutoVocabularyLearner.extractSafeWordCorrections(
            beforeText = "त्यो हेजलनट को पेस्ट तयार छ।",
            afterText = "त्यो hazelnut को पेस्ट तयार छ।"
        )
        assertEquals(listOf(AutoVocabularyLearner.CorrectionPair("हेजलनट", "hazelnut")), fixes)
    }

    @Test
    fun rejectsUnanchoredCrossScriptReplacement() {
        val fixes = AutoVocabularyLearner.extractSafeWordCorrections(
            beforeText = "हेजलनट",
            afterText = "hazelnut"
        )
        assertTrue(fixes.isEmpty())
    }

    @Test
    fun rejectsStopwordsAndParticles() {
        val romFixes = AutoVocabularyLearner.extractSafeWordCorrections(
            beforeText = "Ma ghar janchhu chha.",
            afterText = "Ma ghar janchhu cha."
        )
        assertTrue(romFixes.isEmpty())

        val devaFixes = AutoVocabularyLearner.extractSafeWordCorrections(
            beforeText = "म पनि जान्छु।",
            afterText = "म पनी जान्छु।"
        )
        assertTrue(devaFixes.isEmpty())
    }

    @Test
    fun rejectsUnrelatedWordSwapAndAppendedTyping() {
        val unrelated = AutoVocabularyLearner.extractSafeWordCorrections(
            beforeText = "Ma Kathmandu janchhu.",
            afterText = "Ma Pokhara janchhu."
        )
        assertTrue(unrelated.isEmpty())

        val appended = AutoVocabularyLearner.extractSafeWordCorrections(
            beforeText = "Ma ghar janchhu.",
            afterText = "Ma ghar janchhu ani khana khanchhu."
        )
        assertTrue(appended.isEmpty())
    }

    @Test
    fun extractsEditedSliceUsingPrefixAndSuffix() {
        val slice = AutoVocabularyLearner.extractEditedSlice(
            fullText = "Hello! Ani Srishti le bhanubhayo. Thanks",
            prefix = "Hello! ",
            suffix = " Thanks"
        )
        assertEquals("Ani Srishti le bhanubhayo.", slice)
    }
}
