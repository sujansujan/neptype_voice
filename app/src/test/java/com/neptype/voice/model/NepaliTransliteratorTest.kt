package com.neptype.voice.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NepaliTransliteratorTest {

    @Test
    fun convertsMixedNepaliEnglishWithHyphenSuffixesAndDanda() {
        val input = "त्यो hazelnut -को paste -को sample ready छ।"
        val out = NepaliTransliterator.toRomanized(input)
        assertEquals("Tyo hazelnut ko paste ko sample ready chha.", out)
    }

    @Test
    fun preservesMixedEnglishNamesAndApostrophes() {
        val input = "अनि Srishti Ma'am -ले म पनि जाने type -को कुरा गर्दै हुनुहुन्थ्यो।"
        val out = NepaliTransliterator.toRomanized(input)
        assertEquals("Ani Srishti Ma'am le ma pani jane type ko kura gardai hunuhunthyo.", out)
    }

    @Test
    fun dropsSchwaBeforeCaseSuffixesAndWordFinal() {
        val input = "घरमा किताबको काम सकिन्छ।"
        val out = NepaliTransliterator.toRomanized(input)
        assertEquals("Gharma kitabko kam sakinchha.", out)
    }

    @Test
    fun handlesSimpleQuestionsAndDigits() {
        assertEquals("Khana khais?", NepaliTransliterator.toRomanized("खाना खाइस्?"))
        assertEquals("Nepal 2026.", NepaliTransliterator.toRomanized("नेपाल २०२६।"))
    }

    @Test
    fun normalizesPipeAndDoubleDandaStopsToRegularPeriod() {
        assertEquals("Ma ghar janchhu.", NepaliTransliterator.toRomanized("म घर जान्छु|"))
        assertEquals("Ma ghar janchhu.", NepaliTransliterator.toRomanized("म घर जान्छु |"))
        assertEquals("Thik chha. Aaja ramro din chha.", NepaliTransliterator.toRomanized("ठीक छ॥ आज राम्रो दिन छ।"))
        assertFalse(NepaliTransliterator.toRomanized("यो काम भयो|").contains("|"))
    }

    @Test
    fun dropsChandrabinduCleanlyAndHandlesNoSpaceHyphenSuffix() {
        assertEquals("Tyo chahi ready chha.", NepaliTransliterator.toRomanized("त्यो चाहिँ ready छ।"))
        assertEquals("Report ko file ready chha.", NepaliTransliterator.toRomanized("report-को file ready छ।"))
    }

    @Test
    fun capitalizesMultipleSentences() {
        val input = "नमस्ते। तपाईंलाई कस्तो छ? म सन्चै छु!"
        val out = NepaliTransliterator.toRomanized(input)
        assertEquals("Namaste. Tapailai kasto chha? Ma sanchai chhu!", out)
    }

    @Test
    fun keepsFinalAOnNepaliConjunctiveParticiplesAndNaturalWords() {
        assertEquals(
            "Bholi herera, measure garera, ani tyaspachhi banaera kinaula.",
            NepaliTransliterator.toRomanized("भोलि हेरेर, measure गरेर, अनि त्यसपछि बनाएर किनौँला।")
        )
        assertEquals("Napera kinera.", NepaliTransliterator.toRomanized("नापेर किनेर।"))
        // Single-syllable nouns ending in -ेर still drop final 'a'
        assertEquals("Sher ra ghar.", NepaliTransliterator.toRomanized("शेर र घर।"))
    }
}
