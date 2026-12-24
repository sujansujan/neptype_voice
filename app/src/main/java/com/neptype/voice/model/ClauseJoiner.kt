package com.neptype.voice.model

/**
 * Joins pause-split spoken clauses smoothly into a single transcript.
 *
 * When a speaker hesitates briefly mid-sentence right after an unfinished word
 * (e.g. "they have sent the" + pause + "sheet only" or "Usle uta" + pause + "pack gareko"),
 * the punctuator running independently on clause 1 may append a trailing '.' or '।'.
 * [join] detects those dangling function-word endings, strips the false stop, and
 * stitches the next clause naturally.
 */
object ClauseJoiner {

    private val DANGLING_ENDERS = setOf(
        // English articles, prepositions, conjunctions, possessives, auxiliaries
        "the", "a", "an", "to", "of", "at", "in", "on", "for", "with", "from", "by",
        "as", "into", "about", "and", "or", "but", "that", "this", "these", "those",
        "my", "your", "his", "her", "their", "our", "its", "is", "are", "was", "were",
        "have", "has", "had", "will", "would", "can", "could", "should", "not", "no",
        // Romanized Nepali postpositions, demonstratives, connectors
        "ko", "ka", "ki", "le", "ma", "lai", "bata", "dekhi", "samma", "sanga", "sita",
        "ra", "tara", "ani", "bhane", "uta", "yata", "tyo", "yo", "mero", "timro",
        "hamro", "usle", "maile", "uhale", "chahi",
        // Devanagari postpositions, demonstratives, connectors
        "को", "का", "की", "ले", "मा", "लाई", "बाट", "देखि", "सम्म", "सँग", "सित",
        "र", "तर", "अनि", "कि", "भने", "उता", "यता", "त्यो", "यो", "मेरो", "तिम्रो",
        "हाम्रो", "उसले", "मैले", "उहाँले", "चाहिँ"
    )

    fun join(parts: List<String>): String {
        val clean = parts.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return ""
        if (clean.size == 1) return clean[0]

        val sb = StringBuilder(clean[0])
        for (i in 1 until clean.size) {
            val next = clean[i]
            if (endsWithDanglingStop(sb)) {
                // Strip the bogus trailing '.' or '।'
                sb.setLength(sb.length - 1)
                while (sb.isNotEmpty() && sb[sb.length - 1].isWhitespace()) {
                    sb.setLength(sb.length - 1)
                }
                sb.append(' ')
                sb.append(lowercaseClauseContinuation(next))
            } else {
                sb.append(' ')
                sb.append(next)
            }
        }
        return sb.toString().trim()
    }

    private fun endsWithDanglingStop(sb: StringBuilder): Boolean {
        val len = sb.length
        if (len < 2) return false
        val last = sb[len - 1]
        if (last != '.' && last != '।') return false
        // Never strip an ellipsis ("...")
        if (last == '.' && len >= 3 && sb[len - 2] == '.' && sb[len - 3] == '.') return false

        // Extract the word right before the stop
        var end = len - 1
        while (end > 0 && sb[end - 1].isWhitespace()) end--
        var start = end
        while (start > 0 && !sb[start - 1].isWhitespace() && sb[start - 1] !in ",;:\"'()[]{}") {
            start--
        }
        if (start >= end) return false
        val lastWord = sb.substring(start, end).lowercase()
        return lastWord in DANGLING_ENDERS
    }

    private fun lowercaseClauseContinuation(next: String): String {
        // Lowercase normal sentence-start capitalization ("Seat" -> "seat", "It's" -> "it's")
        // while keeping standalone "I", contractions like "I'm"/"I'll", and acronyms like "PDF"/"OK".
        if (next.length >= 2 && next[0] in 'A'..'Z' && next[1] in 'a'..'z') {
            return next[0].lowercaseChar() + next.substring(1)
        }
        return next
    }
}
