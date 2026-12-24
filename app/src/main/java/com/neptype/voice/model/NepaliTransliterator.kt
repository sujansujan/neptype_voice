package com.neptype.voice.model

/**
 * Deterministic, zero-latency (<1 ms) Devanagari -> Natural Everyday Romanized Nepali converter.
 *
 * Designed to run after the high-accuracy Mixed Devanagari (`-l ne`) + Cadence-Fast pipeline:
 * - Keeps all English loanwords, brand names, and ASCII numbers 100% intact.
 * - Cleans Mixed-mode suffix hyphens (e.g. "hazelnut -को" -> "hazelnut ko").
 * - Applies Nepali-specific schwa deletion, case-suffix schwa dropping ("घरमा" -> "gharma"),
 *   chandrabindu cleanup ("चाहिँ" -> "chahi"), and natural Nepali chat spellings ("छ" -> "chha").
 * - Always normalizes Devanagari danda / pipe stops (।, ॥, |, ᱾) to regular ASCII full stops (.).
 */
object NepaliTransliterator {

    private val HIGH_FREQ_WORDS: Map<String, String> = mapOf(
        // Pronouns & demonstratives
        "म" to "ma",
        "मलाई" to "malai",
        "मेरो" to "mero",
        "मेरा" to "mera",
        "मेरी" to "meri",
        "हामी" to "hami",
        "हामीलाई" to "hamilai",
        "हाम्रो" to "hamro",
        "तिमी" to "timi",
        "तिमीलाई" to "timilai",
        "तिम्रो" to "timro",
        "तपाईं" to "tapai",
        "तपाईँ" to "tapai",
        "तपाइँ" to "tapai",
        "तपाईंको" to "tapaiko",
        "तपाईँको" to "tapaiko",
        "तपाईंलाई" to "tapailai",
        "तपाईँलाई" to "tapailai",
        "उहाँ" to "uha",
        "उहाँको" to "uhako",
        "उहाँलाई" to "uhalai",
        "ऊ" to "u",
        "उसलाई" to "uslai",
        "उसको" to "usko",
        "यो" to "yo",
        "त्यो" to "tyo",
        "यी" to "yi",
        "ती" to "ti",
        "यिनी" to "yini",
        "तिनी" to "tini",
        "यहाँ" to "yaha",
        "त्यहाँ" to "tyaha",
        "जहाँ" to "jaha",
        "कता" to "kata",
        "यता" to "yata",
        "उता" to "uta",
        "त्यता" to "tyata",
        "जता" to "jata",
        "अरू" to "aru",
        "अरु" to "aru",

        // Core verbs & auxiliaries (chha/ho/hunu/garnu/janu/aaunu/parnu)
        "छ" to "chha",
        "छु" to "chhu",
        "छन्" to "chhan",
        "छौ" to "chhau",
        "छस्" to "chhas",
        "छे" to "chhe",
        "छैन" to "chhaina",
        "छैनन्" to "chhainan",
        "छैनौ" to "chhainau",
        "हो" to "ho",
        "होइन" to "hoina",
        "हैन" to "haina",
        "होला" to "hola",
        "हुन्छ" to "hunchha",
        "हुन्न" to "hunna",
        "हुनुहुन्छ" to "hunuhunchha",
        "हुनुहुन्थ्यो" to "hunuhunthyo",
        "हुनुहुन्न" to "hunuhunna",
        "हुन" to "huna",
        "हुने" to "hune",
        "हुँदै" to "hudai",
        "थियो" to "thiyo",
        "थिएँ" to "thiye",
        "थिए" to "thiye",
        "थियौ" to "thiyau",
        "थिएन" to "thiyena",
        "थिएनन्" to "thiyenan",
        "भयो" to "bhayo",
        "भए" to "bhaye",
        "भएन" to "bhayena",
        "भएको" to "bhayeko",
        "भएर" to "bhayera",
        "गर्न" to "garna",
        "गर्ने" to "garne",
        "गर्छ" to "garchha",
        "गर्छु" to "garchhu",
        "गर्छन्" to "garchhan",
        "गर्दै" to "gardai",
        "गर्दा" to "garda",
        "गरे" to "gare",
        "गरेँ" to "gare",
        "गरेको" to "gareko",
        "गर्नु" to "garnu",
        "गर्नुभयो" to "garnubhayo",
        "गर्नुहोस्" to "garnuhos",
        "भने" to "bhane",
        "भनेर" to "bhanera",
        "भन्छ" to "bhanchha",
        "भन्छु" to "bhanchhu",
        "भन्नु" to "bhannu",
        "भन्नुभयो" to "bhannubhayo",
        "आउन" to "aauna",
        "आउने" to "aaune",
        "आउँछ" to "aauchha",
        "आउँछु" to "aauchhu",
        "आउँदै" to "aaudai",
        "आयो" to "aayo",
        "आए" to "aaye",
        "आएँ" to "aaye",
        "आएको" to "aaeko",
        "आउनु" to "aaunu",
        "जान" to "jana",
        "जाने" to "jane",
        "जान्छ" to "janchha",
        "जान्छु" to "janchhu",
        "जाँदै" to "jadai",
        "गयो" to "gayo",
        "गए" to "gaye",
        "गएँ" to "gaye",
        "गएको" to "gayeko",
        "जानु" to "janu",
        "पर्छ" to "parchha",
        "पर्दैन" to "pardaina",
        "पर्‍यो" to "paryo",
        "परेको" to "pareko",
        "परेन" to "parena",
        "सक्छ" to "sakchha",
        "सक्छु" to "sakchhu",
        "सकिन्छ" to "sakinchha",
        "सकिँदैन" to "sakidaina",
        "सकिनँ" to "sakina",
        "सकेँ" to "sake",
        "लिन" to "lina",
        "लिने" to "line",
        "दिन" to "din",
        "दिने" to "dine",
        "खान" to "khana",
        "खाने" to "khane",
        "खाना" to "khana",
        "खाइस्" to "khais",
        "खायौ" to "khayau",
        "खानुभयो" to "khanubhayo",
        "हेर्न" to "herna",
        "हेर्ने" to "herne",
        "बस्न" to "basna",
        "बस्ने" to "basne",
        "सुन्न" to "sunna",
        "बोल्न" to "bolna",
        "चाहिने" to "chahine",
        "चाहिन्छ" to "chahinchha",

        // Particles, conjunctions, adverbs, interrogatives
        "त" to "ta",
        "न" to "na",
        "नि" to "ni",
        "र" to "ra",
        "वा" to "wa",
        "कि" to "ki",
        "पनि" to "pani",
        "तर" to "tara",
        "अनि" to "ani",
        "अब" to "aba",
        "तब" to "taba",
        "जब" to "jaba",
        "सब" to "sab",
        "सबै" to "sabai",
        "धेरै" to "dherai",
        "थोरै" to "thorai",
        "बढी" to "badhi",
        "कम" to "kam",
        "अझै" to "ajhai",
        "सधैं" to "sadhai",
        "सधैँ" to "sadhai",
        "कहिल्यै" to "kahilyai",
        "चाहिँ" to "chahi",
        "चाहीं" to "chahi",
        "चाहि" to "chahi",
        "पहिले" to "pahile",
        "अहिले" to "ahile",
        "अहिलेसम्म" to "ahilesamma",
        "अघि" to "aghi",
        "अगाडि" to "agadi",
        "पछाडि" to "pachhadi",
        "त्यसपछि" to "tyaspachhi",
        "यसपछि" to "yaspachhi",
        "त्यसैले" to "tyasaile",
        "त्यसरी" to "tyasari",
        "यसरी" to "yasari",
        "मात्र" to "matra",
        "मात्रै" to "matrai",
        "एक्लै" to "eklai",
        "पक्कै" to "pakkai",
        "बिहीबार" to "bihibar",
        "बिहिबार" to "bihibar",
        "आज" to "aaja",
        "भोलि" to "bholi",
        "हिजो" to "hijo",
        "पर्सि" to "parsi",
        "एकदम" to "ekdam",
        "एकदमै" to "ekdamai",
        "के" to "ke",
        "को" to "ko",
        "कहाँ" to "kaha",
        "कति" to "kati",
        "कस्तो" to "kasto",
        "किन" to "kina",
        "किनभने" to "kinabhane",
        "कहिले" to "kahile",
        "कुन" to "kun",
        "कुनै" to "kunai",
        "केही" to "kehi",
        "कोही" to "kohi",
        "कुन्नि" to "kunni",
        "त्यति" to "tyati",
        "यति" to "yati",
        "जति" to "jati",
        "जस्तो" to "jasto",
        "त्यस्तो" to "tyasto",
        "यस्तो" to "yasto",
        "है" to "hai",
        "ल" to "la",
        "हजुर" to "hajur",
        "अँ" to "aa",
        "ओइ" to "oi",

        // Common everyday nouns & adjectives
        "राम्रो" to "ramro",
        "राम्री" to "ramri",
        "नराम्रो" to "naramro",
        "ठीक" to "thik",
        "ठिक" to "thik",
        "सञ्चै" to "sanchai",
        "थाहा" to "thaha",
        "मन" to "man",
        "घर" to "ghar",
        "कुरा" to "kura",
        "काम" to "kam",
        "नाम" to "nam",
        "समय" to "samaya",
        "मान्छे" to "manchhe",
        "साथी" to "sathi",
        "पानी" to "pani",
        "चिया" to "chiya",
        "पैसा" to "paisa",
        "रात" to "rat",
        "बेलुका" to "beluka",
        "बिहान" to "bihana",
        "दिउँसो" to "diuso",
        "मिठो" to "mitho",
        "मीठो" to "mitho",
        "मजा" to "maja",
        "मज्जा" to "majja",
        "ठूलो" to "thulo",
        "सानो" to "sano",
        "नयाँ" to "naya",
        "पुरानो" to "purano",
        "नमस्ते" to "namaste",
        "धन्यवाद" to "dhanyabad",
        "नेपाल" to "Nepal",
        "नेपाली" to "Nepali",
        "काठमाडौं" to "Kathmandu",
        "काठमाडौँ" to "Kathmandu",
        "पोखरा" to "Pokhara",

        // Standalone postpositions (often emitted after English words in Mix mode)
        "ले" to "le",
        "मा" to "ma",
        "लाई" to "lai",
        "बाट" to "bata",
        "का" to "ka",
        "की" to "ki",
        "सँग" to "sanga",
        "सित" to "sita",
        "माथि" to "mathi",
        "तल" to "tala",
        "भित्र" to "bhitra",
        "बाहिर" to "bahira",
        "तिर" to "tira",
        "पट्टि" to "patti",
        "भन्दा" to "bhanda",
        "लागि" to "lagi",
        "बारे" to "bare",
        "देखि" to "dekhi",
        "सम्म" to "samma"
    )

    // Common attached Nepali postposition / plural suffixes (longest first)
    private val CASE_SUFFIXES = listOf(
        "भन्दा", "माथि", "भित्र", "बाहिर", "देखि", "सम्म",
        "लाई", "बाट", "सँग", "सित", "हरू", "हरु", "तिर",
        "मा", "को", "का", "की", "ले", "नै"
    )

    private val CONSONANTS: Map<Char, String> = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "ng",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "ny",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "w",
        'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
        'ळ' to "l"
    )

    private val NUKTA_CONSONANTS: Map<Char, String> = mapOf(
        'क' to "q", 'ख' to "kh", 'ग' to "gh", 'ज' to "z",
        'ड' to "r", 'ढ' to "rh", 'फ' to "f"
    )

    private val IND_VOWELS: Map<Char, String> = mapOf(
        'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "i",
        'उ' to "u", 'ऊ' to "u", 'ऋ' to "ri", 'ए' to "e",
        'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऑ' to "o"
    )

    private val MATRAS: Map<Char, String> = mapOf(
        'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u",
        'ू' to "u", 'ृ' to "ri", 'े' to "e", 'ै' to "ai",
        'ो' to "o", 'ौ' to "au", 'ॉ' to "o"
    )

    private val BILABIALS = setOf('प', 'फ', 'ब', 'भ', 'म')

    private val MIX_HYPHEN_SUFFIX = Regex("(?:\\s+|(?<=[A-Za-z0-9]))-([\\u0900-\\u0963\\u0966-\\u097F]+)")
    private val DEVANAGARI_WORD = Regex("[\\u0900-\\u0963\\u0966-\\u097F\\u200C\\u200D]+")

    /**
     * Converts mixed Devanagari + English text into clean, natural Romanized Nepali:
     * - Leaves English words untouched
     * - Fixes Mix-mode suffix hyphens ("hazelnut -को" -> "hazelnut ko")
     * - Converts Devanagari digits and stops (।, ॥, |, ᱾) to ASCII
     * - Capitalizes sentence beginnings cleanly
     */
    fun toRomanized(input: String): String {
        if (input.isBlank()) return ""

        // 1. Clean Mix-mode space+hyphen before attached Nepali postpositions ("hazelnut -को" -> "hazelnut को")
        var text = MIX_HYPHEN_SUFFIX.replace(input, " $1")

        // 2. Replace Devanagari runs word-by-word, keeping all Latin/English words & punctuation untouched
        text = DEVANAGARI_WORD.replace(text) { m ->
            transliterateDevanagariToken(m.value)
        }

        // 3. Normalize all Indic/bar stops to ASCII '.' and tidy spaces
        text = NepaliPunctuationPolisher.normalizeLatinStops(text)
            .replace(Regex("[ \\t]{2,}"), " ")
            .replace(Regex("\\s+([,?!.;:])"), "$1")
            .trim()

        return capitalizeSentences(text)
    }

    internal fun transliterateDevanagariToken(rawWord: String): String {
        val word = rawWord.replace("\u200C", "").replace("\u200D", "")
        if (word.isEmpty()) return ""

        // Pure Devanagari digits (e.g. २०२६ -> 2026)
        if (word.all { it in '०'..'९' }) {
            return word.map { ('0'.code + (it.code - '०'.code)).toChar() }.joinToString("")
        }

        // Handle Devanagari punctuation tokens
        if (word.all { it == '।' || it == '॥' }) {
            return "."
        }

        // Fast exact match for high-frequency Nepali words
        HIGH_FREQ_WORDS[word]?.let { return it }

        // Check if word = known/general stem + attached Nepali case suffix (e.g. घरमा -> ghar + ma)
        for (suffix in CASE_SUFFIXES) {
            if (word.length > suffix.length + 1 && word.endsWith(suffix)) {
                val stem = word.substring(0, word.length - suffix.length)
                // Avoid splitting if stem ends with halant (part of consonant cluster, not suffix)
                if (stem.last() != '्') {
                    val romStem = HIGH_FREQ_WORDS[stem] ?: transliterateWordPhonetic(stem)
                    val romSuffix = HIGH_FREQ_WORDS[suffix] ?: transliterateWordPhonetic(suffix)
                    return romStem + romSuffix
                }
            }
        }

        return transliterateWordPhonetic(word)
    }

    private fun transliterateWordPhonetic(word: String): String {
        val n = word.length
        val sb = StringBuilder(n * 2)
        var i = 0
        var syllableCount = 0

        while (i < n) {
            val ch = word[i]

            // Digits mixed into a token
            if (ch in '०'..'९') {
                sb.append(('0'.code + (ch.code - '०'.code)).toChar())
                i++
                continue
            }

            if (ch == '।' || ch == '॥') {
                sb.append('.')
                i++
                continue
            }

            // Chandrabindu (ँ): drop in natural Nepali Romanization (avoids trailing 'n' bugs)
            if (ch == 'ँ') {
                i++
                continue
            }

            // Anusvara (ं): 'm' before bilabials, 'n' before other consonants, silent at word end
            if (ch == 'ं') {
                val next = word.getOrNull(i + 1)
                if (next != null && next in CONSONANTS) {
                    sb.append(if (next in BILABIALS) 'm' else 'n')
                }
                i++
                continue
            }

            // Visarga (ः)
            if (ch == 'ः') {
                sb.append('h')
                i++
                continue
            }

            // Independent vowel
            val indVowel = IND_VOWELS[ch]
            if (indVowel != null) {
                sb.append(indVowel)
                syllableCount++
                i++
                continue
            }

            // Consonant (including conjuncts क्ष, त्र, ज्ञ and nukta forms)
            if (ch in CONSONANTS) {
                // Check special 3-char conjuncts: क्ष, त्र, ज्ञ
                var consStr: String? = null
                var step = 1
                if (i + 2 < n && word[i + 1] == '्') {
                    when {
                        ch == 'क' && word[i + 2] == 'ष' -> { consStr = "ksh"; step = 3 }
                        ch == 'त' && word[i + 2] == 'र' -> { consStr = "tr"; step = 3 }
                        ch == 'ज' && word[i + 2] == 'ञ' -> { consStr = "gy"; step = 3 }
                    }
                }
                if (consStr == null) {
                    if (i + 1 < n && word[i + 1] == '़' && ch in NUKTA_CONSONANTS) {
                        consStr = NUKTA_CONSONANTS[ch]!!
                        step = 2
                    } else {
                        consStr = CONSONANTS[ch]!!
                    }
                }

                val prevWasHalant = (i > 0 && word[i - 1] == '्')
                sb.append(consStr)
                i += step

                // Inspect what follows this consonant
                val next = word.getOrNull(i)
                when {
                    next == '्' -> {
                        // Explicit halant suppresses inherent 'a'
                        i++
                    }
                    next != null && next in MATRAS -> {
                        sb.append(MATRAS[next]!!)
                        syllableCount++
                        i++
                    }
                    else -> {
                        // Bare consonant with inherent schwa 'a' — apply Nepali schwa deletion!
                        val isEndOfWord = (i >= n) ||
                            (i == n - 1 && (word[i] == 'ँ' || word[i] == 'ं'))

                        val keepSchwa = when {
                            // Single-consonant word always keeps 'a' (म, त, न, र, छ)
                            syllableCount == 0 && isEndOfWord -> true
                            // Word-final consonant cluster keeps 'a' (मन्त्र -> mantra, केन्द्र -> kendra, अन्त -> anta)
                            isEndOfWord && (prevWasHalant || step == 3) -> true
                            // Word-final 'य' keeps 'a' (समय -> samaya, विजय -> bijaya)
                            isEndOfWord && ch == 'य' -> true
                            // Nepali conjunctive participles ending in -एर / -ेर ALWAYS keep final 'a'
                            // (हेरेर -> herera, गरेर -> garera, बनाएर -> banaera, नापेर -> napera),
                            // while 1-syllable nouns like शेर (sher) still drop final 'a'.
                            isEndOfWord && ch == 'र' && (
                                word.endsWith("एर") ||
                                    (word.endsWith("ेर") && syllableCount >= 2)
                                ) -> true
                            // Normal word-final consonant drops schwa (घर -> ghar, किताब -> kitab, नेपाल -> nepal)
                            isEndOfWord -> false
                            // Non-final consonant keeps 'a'
                            else -> true
                        }
                        if (keepSchwa) {
                            sb.append('a')
                            syllableCount++
                        }
                    }
                }
                continue
            }

            // Fallback: skip stray marks, keep anything else
            if (ch !in MATRAS && ch != '्' && ch != '़') {
                sb.append(ch)
            }
            i++
        }

        return sb.toString()
    }

    private fun capitalizeSentences(text: String): String {
        val sb = StringBuilder(text.length)
        var capNext = true
        for (ch in text) {
            if (capNext && ch in 'a'..'z') {
                sb.append(ch.uppercaseChar())
                capNext = false
            } else {
                sb.append(ch)
                if (ch == '.' || ch == '?' || ch == '!') {
                    capNext = true
                } else if (!ch.isWhitespace() && ch != '"' && ch != '\'' && ch != '(') {
                    capNext = false
                }
            }
        }
        return sb.toString()
    }
}
