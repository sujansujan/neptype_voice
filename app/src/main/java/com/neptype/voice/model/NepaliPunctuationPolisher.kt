package com.neptype.voice.model

/**
 * Grammar-aware Nepali punctuation polisher that runs after Cadence-Fast:
 * 1. Demotes false-positive '?' on declarative/causal/exclamation clauses that contain
 *    interrogative words (e.g. "मलाई थाहा छैन ऊ कहाँ गयो।", "आज कति राम्रो मौसम छ!",
 *    "म आउन सकिनँ किनभने म व्यस्त थिएँ।", "त्यो कुरा होइन।").
 * 2. Upgrades missed '?' on unmistakable conversational Nepali & Romanized question
 *    constructions (tag endings like "हो र"/"ho ra"/"कि नाइँ", and direct 2nd-person
 *    casual questions like "खाना खाइस्?"/"khana khais?"/"के गर्दै हो?").
 * 3. Capitalizes sentence starts for Latin / Romanized text.
 */
object NepaliPunctuationPolisher {

    // Clauses with these markers are indirect/causal statements, NOT direct questions.
    private val nonQuestionGuardsDeva = Regex(
        "(किनभने|थाहा\\s+छैन|थाहा\\s+भएन|थाहा\\s+थिएन|भनेर|जे\\s+भए\\s+पनि|जहाँ\\s+पनि|जति\\s+पनि|जस्तो\\s+लाग्छ)"
    )
    private val nonQuestionGuardsLatin = Regex(
        "\\b(kina\\s+bhane|kinabhane|thaha\\s+chhaina|thaha\\s+bhayena|thaha\\s+thiyena|bhanera|je\\s+bhaye\\s+pani|jaha\\s+pani|jati\\s+pani|jasto\\s+lagchha)\\b",
        RegexOption.IGNORE_CASE
    )

    // Exclamatory intensifiers ("कति राम्रो", "कस्तो मजा", "kati ramro", "kasto maja") — never questions.
    private val exclamationDeva = Regex(
        "(कति|कस्तो)\\s+(राम्रो|धेरै|मजा|मज्जा|मिठो|मीठो|ठूलो|सानो|खुसी|दुःख|रमाइलो|अचम्म|गाहो|गाह्रो|सजिलो)"
    )
    private val exclamationLatin = Regex(
        "\\b(kati|kasto)\\s+(ramro|dherai|maja|majja|mitho|thulo|sano|khusi|ramailo|achamma|gahro|sajilo)\\b",
        RegexOption.IGNORE_CASE
    )

    // Unmistakable Nepali question tag endings (clause-final)
    private val tagQuestionEndDeva = Regex(
        "(हो\\s+र|हैन\\s+र|होइन\\s+र|कि\\s+नाइँ|कि\\s+नाइ|कि\\s+क्या\\s+हो|कि\\s+होइन)\\s*[।.!?]?$"
    )
    private val tagQuestionEndLatin = Regex(
        "\\b(ho\\s+ra|haina\\s+ra|hoina\\s+ra|ki\\s+nai|ki\\s+kya\\s+ho|ki\\s+hoina)\\s*[।.!?]?$",
        RegexOption.IGNORE_CASE
    )

    // Unmistakable direct spoken Nepali question predicates (high precision, avoids declarative statements)
    private val directQuestionDeva = Regex(
        "(के\\s+गर्दै\\s+(हो|छौ|छस्|हुनुहुन्छ)|के\\s+भयो|के\\s+छ\\s+खबर|कस्तो\\s+छ\\s*$|कस्तो\\s+हुनुहुन्छ|कहाँ\\s+(जाँदै|गयौ|छौ|छस्|हुनुहुन्छ)|कति\\s+बजे\\s+.{0,24}(आउँछौ|भेट्ने|जाने|हो)|खाना\\s+(खाइस्|खायौ|खानुभयो)|चिया\\s+(खायौ|खाइस्|खानुभयो)|सञ्चै\\s+(छौ|छस्|हुनुहुन्छ)|ठीक\\s+(छौ|छस्|हुनुहुन्छ)|बुझ्यौ|पुग्यौ|आइपुग्यौ)\\s*[।.]?$"
    )
    private val directQuestionLatin = Regex(
        "\\b(ke\\s+gardai\\s+(ho|chhau|chhas|hunuhunchha)|ke\\s+bhayo|ke\\s+chha\\s+khabar|kasto\\s+chha|kasto\\s+hunuhunchha|kaha\\s+(jadai|gayau|chhau|chhas|hunuhunchha)|kati\\s+baje\\s+\\S+(\\s+\\S+){0,2}|khana\\s+(khais|khayau|khanubhayo)|chiya\\s+(khayau|khais|khanubhayo)|sanchai\\s+(chhau|chhas|hunuhunchha)|thik\\s+(chhau|chhas|hunuhunchha)|bujhyau|pugyau|aaipugyau)\\s*[।.]?$",
        RegexOption.IGNORE_CASE
    )

    // 1st-person Nepali future/intention verbs ("किनौँला", "जाऔँला", "kinaula", "bhetaula")
    // are declarative statements unless paired with an explicit question word.
    private val futureDeclarativeDeva = Regex("(औँला|औंला|उँला|उंला|नेछु|नेछौँ|नेछौं)\\s*$")
    private val futureDeclarativeLatin = Regex("\\b\\w*(aula|aaula|unla|nechhu|nechhau)\\s*$", RegexOption.IGNORE_CASE)
    private val explicitQuestionWordDeva = Regex("(?:^|[\\s,])(के|कहाँ|कहिले|किन|कति|कस्तो|कुन|को)(?:[\\s,]|$)")
    private val explicitQuestionWordLatin = Regex("\\b(ke|kaha|kahile|kina|kati|kasto|kun|ko)\\b", RegexOption.IGNORE_CASE)

    // Noisy punctuation artifacts from Cadence-Fast on casual speech
    private val devaApostropheRegex = Regex("([\\u0900-\\u097F])'+|'+([\\u0900-\\u097F])")
    private val reduplicatedHyphenRegex = Regex("([\\u0900-\\u097F]+)-\\s+\\1(?=$|[\\s,।.!?])")
    private val strayDevaHyphenSpaceRegex = Regex("([\\u0900-\\u097F])-\\s+")

    private val englishEndingStopRegex = Regex(
        "([A-Za-z0-9'’\\-]*[A-Za-z][A-Za-z0-9'’\\-]*[\"'”’\\)\\]]*)\\s*[।॥|｜᱾۔]+"
    )
    private val dotThenIndicStopRegex = Regex("\\.\\s*[।॥|｜᱾۔]+")
    private val qeThenExtraStopRegex = Regex("([?!])\\s*[।॥|｜᱾۔.]+")
    private val indicThenQeRegex = Regex("[।॥|｜᱾۔]+\\s*([?!])")
    private val duplicateIndicStopRegex = Regex("([।॥])\\s*[।॥|｜᱾۔.]+")

    fun polish(input: String, isRomanized: Boolean): String {
        val trimmed = cleanNoisyPunctuation(input.trim())
        if (trimmed.isEmpty()) return ""

        // Clean stacked stops (e.g. ".।", "?।", "।।") and apply script-appropriate stop normalization.
        val normalized = if (isRomanized) {
            normalizeLatinStops(trimmed)
        } else {
            normalizeEnglishEndingStops(trimmed)
        }

        // Split into sentence-like chunks while keeping their ending punctuation
        val sentenceRegex = Regex("[^।.!?]+[।.!?]*")
        val rebuilt = StringBuilder()

        for (match in sentenceRegex.findAll(normalized)) {
            val rawSentence = match.value.trim()
            if (rawSentence.isEmpty()) continue
            val polished = polishSingleSentence(rawSentence, isRomanized)
            if (rebuilt.isNotEmpty()) rebuilt.append(' ')
            rebuilt.append(polished)
        }

        val result = rebuilt.toString().trim()
        return if (isRomanized) {
            capitalizeLatinSentences(normalizeLatinStops(result))
        } else {
            normalizeEnglishEndingStops(result)
        }
    }

    /**
     * Cleans stray unmatched brackets ('kinnuhola('), stray apostrophes on Devanagari
     * ("ल' ल"), and dangling space-after-hyphen artifacts ("ए काली- ए- बुढी", "तातो- तातो").
     */
    fun cleanNoisyPunctuation(text: String): String {
        if (text.isEmpty()) return text
        var out = text

        // 1. Strip stray ASCII apostrophes attached directly to Devanagari letters (never valid in Devanagari)
        if (out.contains('\'')) {
            out = devaApostropheRegex.replace(out) { m ->
                m.groupValues[1].ifEmpty { m.groupValues[2] }
            }
        }

        // 2. Fix reduplicated Nepali hyphens ("तातो- तातो" -> "तातो-तातो") and remove stray "word- " hyphens
        if (out.contains('-')) {
            out = reduplicatedHyphenRegex.replace(out, "$1-$1")
            out = strayDevaHyphenSpaceRegex.replace(out, "$1 ")
        }

        // 3. Remove unmatched '(' or ')' (e.g. "kinnuhola( measure" -> "kinnuhola, measure")
        if (out.contains('(') || out.contains(')')) {
            val openCount = out.count { it == '(' }
            val closeCount = out.count { it == ')' }
            if (openCount != closeCount) {
                out = out
                    .replace(Regex("(\\S)\\(\\s+"), "$1, ")
                    .replace("(", "")
                    .replace(")", "")
            }
        }

        return out.replace(Regex("[ \\t]{2,}"), " ").trim()
    }

    /**
     * Collapses stacked terminal punctuation produced when ASR emits '.'/'?'/'!' and
     * Cadence-Fast appends '।' on top (e.g. "all right.।" -> "all right.", "plan?।" -> "plan?").
     */
    fun deduplicateTerminalStops(text: String): String {
        if (text.isEmpty()) return text
        var out = text
        out = qeThenExtraStopRegex.replace(out, "$1")
        out = indicThenQeRegex.replace(out, "$1")
        out = dotThenIndicStopRegex.replace(out, ".")
        out = duplicateIndicStopRegex.replace(out, "$1")
        out = out.replace(Regex("(?<!\\.)\\.\\.(?!\\.)"), ".")
        return out
    }

    /**
     * In Mixed / Devanagari output, cleans stacked terminal stops (".।", "?।") and replaces
     * Devanagari danda (। / ॥) or pipe (|) with a regular full stop '.' whenever a sentence
     * ends with an English/Latin word (e.g. "मेरो phone ready।" -> "मेरो phone ready.").
     */
    fun normalizeEnglishEndingStops(text: String): String {
        if (text.isEmpty()) return text
        val hasIndicOrBarStop = text.any {
            it == '।' || it == '॥' || it == '|' || it == '｜' || it == '᱾' || it == '۔'
        }
        if (!hasIndicOrBarStop) return text
        val deduped = deduplicateTerminalStops(text)
        return englishEndingStopRegex.replace(deduped, "$1.")
    }

    fun normalizeLatinStops(text: String): String {
        val hasBarOrIndicStop = text.any {
            it == '।' || it == '॥' || it == '|' || it == '｜' || it == '᱾' || it == '۔'
        }
        if (!hasBarOrIndicStop && !text.contains(" .")) return deduplicateTerminalStops(text)
        val replaced = text
            .replace('॥', '.')
            .replace('।', '.')
            .replace('|', '.')
            .replace('｜', '.')
            .replace('᱾', '.')
            .replace('۔', '.')
            .replace(Regex("\\s+\\."), ".")
        return deduplicateTerminalStops(replaced)
    }

    private fun polishSingleSentence(sentence: String, isRomanized: Boolean): String {
        val endChar = sentence.lastOrNull()
        val hasTerminal = endChar == '।' || endChar == '.' || endChar == '?' || endChar == '!'
        val body = if (hasTerminal) sentence.dropLast(1).trimEnd() else sentence
        val defaultStop = if (isRomanized || isPredominantlyLatin(body) || endsWithEnglishWord(body)) "." else "।"

        val hasNonQuestionGuard = nonQuestionGuardsDeva.containsMatchIn(body) ||
            nonQuestionGuardsLatin.containsMatchIn(body)
        val isExclamation = exclamationDeva.containsMatchIn(body) ||
            exclamationLatin.containsMatchIn(body)

        // 1. Demote false-positive '?' on indirect/causal/exclamation/1st-person-future clauses
        if (endChar == '?') {
            if (isExclamation) {
                return "$body!"
            }
            if (hasNonQuestionGuard) {
                return "$body$defaultStop"
            }
            val isFutureDecl = futureDeclarativeDeva.containsMatchIn(body) ||
                futureDeclarativeLatin.containsMatchIn(body)
            val hasExplicitQ = explicitQuestionWordDeva.containsMatchIn(body) ||
                explicitQuestionWordLatin.containsMatchIn(body)
            val isTagQ = tagQuestionEndDeva.containsMatchIn(body) ||
                tagQuestionEndLatin.containsMatchIn(body)
            if (isFutureDecl && !hasExplicitQ && !isTagQ) {
                return "$body$defaultStop"
            }
            return sentence
        }

        // 2. Do NOT upgrade to '?' if blocked by non-question guards or exclamation
        if (hasNonQuestionGuard) {
            return sentence
        }
        if (isExclamation) {
            return if (hasTerminal) "$body!" else "$body!"
        }

        // 3. Upgrade unmistakable tag questions & direct conversational Nepali questions
        val isStrongQuestion = tagQuestionEndDeva.containsMatchIn(body) ||
            tagQuestionEndLatin.containsMatchIn(body) ||
            directQuestionDeva.containsMatchIn(body) ||
            directQuestionLatin.containsMatchIn(body)

        if (isStrongQuestion && endChar != '!') {
            return "$body?"
        }

        return sentence
    }

    private fun endsWithEnglishWord(text: String): Boolean {
        val trimmed = text.trimEnd { it.isWhitespace() || it in "\"'”’)]}" }
        if (trimmed.isEmpty()) return false
        val lastToken = trimmed.substringAfterLast(' ').substringAfterLast('\n')
        return lastToken.any { it in 'A'..'Z' || it in 'a'..'z' } &&
            lastToken.none { it in '\u0900'..'\u097F' }
    }

    private fun isPredominantlyLatin(text: String): Boolean {
        var latin = 0
        var deva = 0
        for (ch in text) {
            when {
                ch in 'A'..'Z' || ch in 'a'..'z' -> latin++
                ch in '\u0900'..'\u097F' -> deva++
            }
        }
        return latin > deva
    }

    private fun capitalizeLatinSentences(text: String): String {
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
