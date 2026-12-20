package com.neptype.voice.model

/**
 * Direct 1:1 port of CleanRomanizedNepali() from voice-transcribe.ahk.
 * Strips unwanted trailing 'n' produced from chandrabindu in ne-Latn output
 * while remaining safe for English loanwords.
 */
object RomanizedNepaliCleaner {

    private val stems = listOf(
        "chahi", "yahi", "tyahi", "kahi", "tahi", "jahi", "uhi", "kehi", "kohi", "pani",
        "yaha", "tyaha", "kaha", "jaha", "taha", "uha", "waha",
        "sadhai", "ajhai", "dherai", "sabai", "tyasai", "yasai", "kasai", "kunai", "nikai",
        "chhitai", "ekdamai", "ramrai", "thikkai", "kahilyai", "pahilyai", "ahilyai",
        "bhete", "gare", "dekhe", "here", "sune", "rakhe", "sake", "bhane", "puge", "base",
        "uthe", "bole", "soche", "sodhe", "kine", "beche", "chhode", "bujhe", "sike", "khele", "sute",
        "likhe", "padhe", "mage", "farke", "laute", "hide", "khole", "thape", "ghume", "chale",
        "roke", "thame", "tane", "jode", "kate", "hase", "dare", "thake", "birshe", "samjhe",
        "mane", "jane", "tire", "jite", "hare", "mare", "bhare", "sare", "pare", "lage", "jage",
        "bhage", "nache", "bache", "lute", "phute", "tute", "chhute", "jute", "chine", "gine",
        "chire", "phake", "laje", "chhane", "chhine", "bire", "pire", "khose", "pose", "tare",
        "chare", "jare", "gire", "phire", "bage", "dage", "sage", "tage", "rache", "sache", "pachhe",
        "kache", "khache", "pache", "kute", "bhute", "ute", "pine", "dine", "line", "bujha",
        "garne", "hune", "jane", "aaune", "khane", "basne", "herne", "sunne", "bolne"
    ).distinct().joinToString("|")

    private val stemRegex = Regex("\\b($stems)n\\b", RegexOption.IGNORE_CASE)
    private val inanRegex = Regex("\\b([a-z]{2,})inan\\b", RegexOption.IGNORE_CASE)
    private val dinanRegex = Regex("\\b([a-z]{2,})dinan\\b", RegexOption.IGNORE_CASE)
    private val yenRegex = Regex("\\b([a-z]{2,})yen\\b", RegexOption.IGNORE_CASE)
    private val aunRegex = Regex("\\b([a-z]{2,})aun\\b", RegexOption.IGNORE_CASE)

    fun clean(input: String): String {
        var text = input
        text = stemRegex.replace(text, "$1")
        text = inanRegex.replace(text, "$1ina")
        text = dinanRegex.replace(text, "$1dina")
        text = yenRegex.replace(text, "$1ye")
        text = aunRegex.replace(text, "$1au")
        return text
    }
}
