package com.neptype.voice.model

import org.junit.Assert.assertEquals
import org.junit.Test

class NepaliPunctuationPolisherTest {

    @Test
    fun keepsNonQuestionsWithInterrogativeWordsAsStatementsOrExclamations() {
        // Indirect statement with kaha
        assertEquals(
            "मलाई थाहा छैन, ऊ कहाँ गयो।",
            NepaliPunctuationPolisher.polish("मलाई थाहा छैन, ऊ कहाँ गयो?", isRomanized = false)
        )
        assertEquals(
            "Malai thaha chhaina u kaha gayo.",
            NepaliPunctuationPolisher.polish("malai thaha chhaina u kaha gayo?", isRomanized = true)
        )

        // Causal clause with kina bhane
        assertEquals(
            "म आउन सकिनँ, किनभने म व्यस्त थिएँ।",
            NepaliPunctuationPolisher.polish("म आउन सकिनँ, किनभने म व्यस्त थिएँ?", isRomanized = false)
        )
        assertEquals(
            "Ma aauna sakina kina bhane ma busy thiye.",
            NepaliPunctuationPolisher.polish("ma aauna sakina kina bhane ma busy thiye.", isRomanized = true)
        )

        // Exclamations with kati / kasto (NOT questions!)
        assertEquals(
            "आज कति राम्रो मौसम छ!",
            NepaliPunctuationPolisher.polish("आज कति राम्रो मौसम छ?", isRomanized = false)
        )
        assertEquals(
            "कस्तो मजा आयो आज!",
            NepaliPunctuationPolisher.polish("कस्तो मजा आयो आज।", isRomanized = false)
        )
        assertEquals(
            "Kati ramro chha!",
            NepaliPunctuationPolisher.polish("kati ramro chha.", isRomanized = true)
        )

        // Plain declarative negation with hoina / haina (NOT a question!)
        assertEquals(
            "त्यो कुरा होइन, म घरमै थिएँ।",
            NepaliPunctuationPolisher.polish("त्यो कुरा होइन, म घरमै थिएँ।", isRomanized = false)
        )
        assertEquals(
            "Tyo kura hoina.",
            NepaliPunctuationPolisher.polish("tyo kura hoina.", isRomanized = true)
        )
        assertEquals(
            "Ma tyasto manchhe haina.",
            NepaliPunctuationPolisher.polish("ma tyasto manchhe haina.", isRomanized = true)
        )
    }

    @Test
    fun upgradesUnmistakableConversationalNepaliQuestions() {
        assertEquals(
            "ओइ काली के गर्दै हो?",
            NepaliPunctuationPolisher.polish("ओइ काली के गर्दै हो।", isRomanized = false)
        )
        assertEquals(
            "ओइ काली खाना खाइस्?",
            NepaliPunctuationPolisher.polish("ओइ काली खाना खाइस्।", isRomanized = false)
        )
        assertEquals(
            "Ahi kali ke gardai ho? Khana khais?",
            NepaliPunctuationPolisher.polish("ahi kali ke gardai ho. khana khais.", isRomanized = true)
        )
        assertEquals(
            "Timi ghar janchhau ho ra?",
            NepaliPunctuationPolisher.polish("timi ghar janchhau ho ra.", isRomanized = true)
        )
        assertEquals(
            "तिमी आउँछौ कि नाइँ?",
            NepaliPunctuationPolisher.polish("तिमी आउँछौ कि नाइँ।", isRomanized = false)
        )
    }

    @Test
    fun preservesNormalDevanagariStatements() {
        assertEquals(
            "बिल छ मसित, तर कोटेसन चाहिँ छैन।",
            NepaliPunctuationPolisher.polish("बिल छ मसित, तर कोटेसन चाहिँ छैन।", isRomanized = false)
        )
    }

    @Test
    fun replacesDevanagariDandaWithFullStopInLatinMode() {
        assertEquals(
            "Ma ghar jandai chhu. Bholi bhetaula.",
            NepaliPunctuationPolisher.polish("ma ghar jandai chhu। bholi bhetaula॥", isRomanized = true)
        )
        assertEquals(
            "Ma ghar jandai chhu. Bholi bhetaula.",
            NepaliPunctuationPolisher.polish("ma ghar jandai chhu | bholi bhetaula|", isRomanized = true)
        )
        assertEquals(
            "Thik chha.",
            NepaliPunctuationPolisher.normalizeLatinStops("Thik chha |.")
        )
        assertEquals(
            "Thik chha.",
            NepaliPunctuationPolisher.normalizeLatinStops("Thik chha ᱾।")
        )
        assertEquals(
            "Thik chha...",
            NepaliPunctuationPolisher.normalizeLatinStops("Thik chha...")
        )
    }

    @Test
    fun usesFullStopWhenDevanagariSentenceEndsWithEnglishWord() {
        assertEquals(
            "मेरो phone ready.",
            NepaliPunctuationPolisher.polish("मेरो phone ready।", isRomanized = false)
        )
        assertEquals(
            "यो sample ready. अब अर्को काम गरौं।",
            NepaliPunctuationPolisher.polish("यो sample ready। अब अर्को काम गरौं।", isRomanized = false)
        )
        assertEquals(
            "Meeting 5pm.",
            NepaliPunctuationPolisher.polish("Meeting 5pm।", isRomanized = false)
        )
        assertEquals(
            "त्यो \"done\".",
            NepaliPunctuationPolisher.normalizeEnglishEndingStops("त्यो \"done\"।")
        )
        assertEquals(
            "मलाई थाहा छैन त्यो ready.",
            NepaliPunctuationPolisher.polish("मलाई थाहा छैन त्यो ready?", isRomanized = false)
        )
        // Sentence ending with Nepali word keeps purna viram even if it contains English words earlier
        assertEquals(
            "मेरो phone ready छ।",
            NepaliPunctuationPolisher.polish("मेरो phone ready छ।", isRomanized = false)
        )
        // Pure Devanagari digits keep purna viram
        assertEquals(
            "नेपाल २०२६।",
            NepaliPunctuationPolisher.polish("नेपाल २०२६।", isRomanized = false)
        )
    }

    @Test
    fun collapsesStackedTerminalPunctuationFromAsrPlusCadence() {
        assertEquals(
            "के हुँदैछ मलाई थाहा छैन, तर I think it will be all right.",
            NepaliPunctuationPolisher.polish(
                "के हुँदैछ मलाई थाहा छैन, तर I think it will be all right.।",
                isRomanized = false
            )
        )
        assertEquals(
            "के छ आजको plan?",
            NepaliPunctuationPolisher.polish("के छ आजको plan?।", isRomanized = false)
        )
        assertEquals(
            "ल ल Good Night. almond र बनानाको cake बनाएर खायो भने चाहिँ।",
            NepaliPunctuationPolisher.polish(
                "ल' ल Good Night। almond र बनानाको cake बनाएर खायो भने चाहिँ।",
                isRomanized = false
            )
        )
        assertEquals(
            "Happy Birthday, Sister.",
            NepaliPunctuationPolisher.polish("Happy Birthday, Sister।", isRomanized = false)
        )
        assertEquals(
            "जिरा मसाला for home.",
            NepaliPunctuationPolisher.polish("जिरा मसाला for home।", isRomanized = false)
        )
    }

    @Test
    fun cleansStrayBracketsApostrophesHyphensAndFalseFutureQuestions() {
        // Stray unmatched '(' from Cadence-Fast
        assertEquals(
            "Bholi herera kinnuhola, measure gareko chhaina, bholi herera matrai kinne garne ho.",
            NepaliPunctuationPolisher.polish(
                "Bholi herera kinnuhola( measure gareko chhaina, bholi herera matrai kinne garne ho.",
                isRomanized = true
            )
        )
        // Stray apostrophe attached to Devanagari + English ending full stop
        assertEquals(
            "ल ल Good Night.",
            NepaliPunctuationPolisher.polish("ल' ल Good Night।", isRomanized = false)
        )
        // Reduplicated hyphen tightened, stray non-reduplicated hyphens cleaned
        assertEquals(
            "तातो-तातो खानु।",
            NepaliPunctuationPolisher.polish("तातो- तातो खानु।", isRomanized = false)
        )
        assertEquals(
            "ए काली ए बुढी, तिमीलाई रुघा लाग्यो।",
            NepaliPunctuationPolisher.polish("ए काली- ए- बुढी, तिमीलाई रुघा लाग्यो।", isRomanized = false)
        )
        // False '?' on 1st-person Nepali future statements demoted, real question preserved
        assertEquals(
            "Bholi herera kinaula.",
            NepaliPunctuationPolisher.polish("Bholi herera kinaula?", isRomanized = true)
        )
        assertEquals(
            "Aaja nakin bholi herera kinaula.",
            NepaliPunctuationPolisher.polish("Aaja nakin bholi herera kinaula?", isRomanized = true)
        )
        assertEquals(
            "कहिले किनौँला?",
            NepaliPunctuationPolisher.polish("कहिले किनौँला?", isRomanized = false)
        )
    }
}
