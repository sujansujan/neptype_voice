package com.neptype.voice.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max

/**
 * Watches quick manual user edits right after NepType Voice inserts text into any app
 * (within a 20-second window) and automatically learns repeated word corrections locally:
 *
 * - 1st time you fix a word (e.g. "sristi" -> "Srishti" or "हेजलनट" -> "hazelnut"):
 *   recorded silently as a candidate.
 * - 2nd time you make that exact same correction:
 *   automatically promoted to Personal Dictionary (tagged autoLearned = true).
 *
 * 100% offline, zero idle overhead outside the 20s post-insert window, and guarded against
 * stopwords, unrelated rewrites, and deletions so your dictionary never gets polluted.
 */
class AutoVocabularyLearner(
    context: Context,
    private val dictionary: DictionaryRepository
) {
    data class CorrectionPair(
        val from: String,
        val to: String
    )

    private data class Candidate(
        val from: String,
        val to: String,
        val count: Int,
        val lastSeenMs: Long
    )

    private data class ActiveSession(
        val packageName: String,
        val insertedText: String,
        val prefixBeforeInsert: String,
        val suffixAfterInsert: String,
        val createdAtMs: Long,
        var latestFieldText: String
    )

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val lock = Any()

    @Volatile
    private var activeSession: ActiveSession? = null
    private var settleRunnable: Runnable? = null

    @Volatile
    var onWordLearned: ((from: String, to: String) -> Unit)? = null

    fun hasActiveSession(): Boolean {
        val s = activeSession ?: return false
        if (System.currentTimeMillis() - s.createdAtMs > WATCH_WINDOW_MS) {
            clearSession()
            return false
        }
        return true
    }

    /**
     * Call right after text is inserted into the focused field.
     * [fieldTextAfterInsert] is the full text of the field immediately after insertion (if known).
     */
    fun recordInsertion(
        packageName: String?,
        insertedText: String,
        fieldTextAfterInsert: String? = null
    ) {
        val clean = insertedText.trim()
        if (clean.isEmpty() || packageName.isNullOrBlank()) return

        var prefix = ""
        var suffix = ""
        val snapshot = fieldTextAfterInsert ?: clean
        val idx = snapshot.lastIndexOf(clean)
        if (idx >= 0) {
            prefix = snapshot.substring(0, idx)
            suffix = snapshot.substring(idx + clean.length)
        }

        synchronized(lock) {
            settleRunnable?.let { mainHandler.removeCallbacks(it) }
            settleRunnable = null
            activeSession = ActiveSession(
                packageName = packageName,
                insertedText = clean,
                prefixBeforeInsert = prefix,
                suffixAfterInsert = suffix,
                createdAtMs = System.currentTimeMillis(),
                latestFieldText = snapshot
            )
        }
    }

    /**
     * Called from AccessibilityService on TYPE_VIEW_TEXT_CHANGED.
     * Returns immediately in <1 microsecond if no post-insert watch window is active.
     */
    fun onFieldTextChanged(packageName: String?, newText: String?, enabled: Boolean) {
        if (!enabled || !hasActiveSession()) return
        if (packageName.isNullOrBlank() || newText == null) return

        val session = activeSession ?: return
        if (session.packageName != packageName) return
        if (newText == session.latestFieldText) return

        synchronized(lock) {
            val cur = activeSession ?: return
            if (System.currentTimeMillis() - cur.createdAtMs > WATCH_WINDOW_MS) {
                activeSession = null
                return
            }
            cur.latestFieldText = newText
            settleRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable { evaluatePendingEdit() }
            settleRunnable = r
            mainHandler.postDelayed(r, EDIT_SETTLE_DELAY_MS)
        }
    }

    fun clearSession() {
        synchronized(lock) {
            settleRunnable?.let { mainHandler.removeCallbacks(it) }
            settleRunnable = null
            activeSession = null
        }
    }

    private fun evaluatePendingEdit() {
        val session: ActiveSession
        synchronized(lock) {
            session = activeSession ?: return
            settleRunnable = null
        }

        val currentFull = session.latestFieldText
        if (currentFull.isBlank()) {
            // User cleared or sent the message -> stop watching
            clearSession()
            return
        }

        // Slice out the region corresponding to our inserted text (preserving surrounding existing text)
        val editedSlice = extractEditedSlice(
            fullText = currentFull,
            prefix = session.prefixBeforeInsert,
            suffix = session.suffixAfterInsert
        )

        val corrections = extractSafeWordCorrections(session.insertedText, editedSlice)
        if (corrections.isEmpty()) return

        for (pair in corrections) {
            val promoted = recordCandidateAndMaybePromote(pair.from, pair.to)
            if (promoted) {
                Log.i(TAG, "Auto-learned vocabulary rule: '${pair.from}' -> '${pair.to}'")
                onWordLearned?.invoke(pair.from, pair.to)
            }
        }
        // Once we've observed settled corrections for this insertion, close the session
        // so further edits to the same word don't double-count from a single message.
        clearSession()
    }

    private fun recordCandidateAndMaybePromote(from: String, to: String): Boolean {
        // Already in dictionary with same target? Skip.
        val existing = dictionary.current.firstOrNull { it.from.equals(from, ignoreCase = true) }
        if (existing != null && existing.to == to) {
            return false
        }

        val now = System.currentTimeMillis()
        val candidates = loadCandidates()
            .filter { now - it.lastSeenMs <= CANDIDATE_TTL_MS }
            .toMutableList()

        val matchIdx = candidates.indexOfFirst {
            it.from.equals(from, ignoreCase = true) && it.to == to
        }

        val newCount = if (matchIdx >= 0) {
            val updated = candidates[matchIdx].copy(count = candidates[matchIdx].count + 1, lastSeenMs = now)
            candidates[matchIdx] = updated
            updated.count
        } else {
            // Replace any conflicting candidate for the same `from`
            candidates.removeAll { it.from.equals(from, ignoreCase = true) }
            candidates.add(0, Candidate(from = from, to = to, count = 1, lastSeenMs = now))
            1
        }

        if (newCount >= PROMOTION_THRESHOLD) {
            candidates.removeAll { it.from.equals(from, ignoreCase = true) }
            saveCandidates(candidates)
            dictionary.addRule(from = from, to = to, autoLearned = true)
            return true
        }

        saveCandidates(candidates.take(MAX_CANDIDATES))
        return false
    }

    private fun loadCandidates(): List<Candidate> {
        val raw = prefs.getString(KEY_CANDIDATES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val f = obj.optString("from", "").trim()
                    val t = obj.optString("to", "").trim()
                    val c = obj.optInt("count", 1)
                    val ts = obj.optLong("ts", 0L)
                    if (f.isNotEmpty() && t.isNotEmpty() && f.lowercase() !in STOPWORDS) {
                        add(Candidate(f, t, c, ts))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveCandidates(items: List<Candidate>) {
        val arr = JSONArray()
        items.forEach { c ->
            arr.put(
                JSONObject().apply {
                    put("from", c.from)
                    put("to", c.to)
                    put("count", c.count)
                    put("ts", c.lastSeenMs)
                }
            )
        }
        prefs.edit().putString(KEY_CANDIDATES, arr.toString()).apply()
    }

    companion object {
        private const val TAG = "NepTypeAutoLearn"
        private const val PREFS_NAME = "neptype_voice_autolearn"
        private const val KEY_CANDIDATES = "candidates_json"
        private const val WATCH_WINDOW_MS = 20_000L
        private const val EDIT_SETTLE_DELAY_MS = 1_400L
        private const val CANDIDATE_TTL_MS = 30L * 24 * 60 * 60 * 1000L // 30 days
        private const val MAX_CANDIDATES = 100
        const val PROMOTION_THRESHOLD = 2

        private val OUTER_PUNCT = Regex("^[\\p{Punct}।॥\"'“”‘’()\\[\\]{}]+|[\\p{Punct}।॥\"'“”‘’()\\[\\]{}]+$")

        private val STOPWORDS = setOf(
            // English
            "the", "and", "for", "are", "but", "not", "you", "all", "can", "had",
            "her", "was", "one", "our", "out", "has", "his", "how", "man", "new",
            "now", "old", "see", "two", "way", "who", "did", "its", "let", "put",
            "say", "she", "too", "use", "this", "that", "with", "from", "have",
            // Romanized Nepali particles, pronouns, time/common words (never hijack everyday words)
            "chha", "chhu", "chhan", "ho", "hoina", "haina", "pani", "tara", "ani",
            "aba", "tyo", "yo", "ma", "ko", "le", "lai", "bata", "ke", "kina",
            "kaha", "kati", "kasto", "ni", "ta", "na", "ra", "ki", "hai", "tapai", "timi",
            "kahile", "kun", "kehi", "kohi", "aaja", "bholi", "hijo", "parsi",
            "ahile", "pahile", "tyaha", "yaha", "jaha", "mero", "timro", "hamro",
            "malai", "timilai", "hamilai", "sabai", "dherai", "thorai", "ramro", "thik",
            "kura", "kam", "ghar", "manchhe", "bhayo", "thiyo", "hunchha", "garchha",
            "gayo", "aayo", "garne", "jane", "aaune", "khana", "khane", "matra", "matrai",
            "pachhi", "aghi", "chahi", "hola", "hunna", "thaha", "sanchai", "namaste", "hajur",
            // Devanagari particles, pronouns, time/common words
            "छ", "छु", "छन्", "हो", "होइन", "हैन", "पनि", "तर", "अनि", "अब",
            "त्यो", "यो", "म", "को", "ले", "लाई", "बाट", "के", "किन", "कहाँ",
            "कति", "कस्तो", "नि", "त", "न", "र", "कि", "है", "तपाईं", "तिमी",
            "कहिले", "कुन", "केही", "कोही", "आज", "भोलि", "हिजो", "पर्सि",
            "अहिले", "पहिले", "त्यहाँ", "यहाँ", "जहाँ", "मेरो", "तिम्रो", "हाम्रो",
            "मलाई", "तिमीलाई", "हामीलाई", "सबै", "धेरै", "थोरै", "राम्रो", "ठीक", "ठिक",
            "कुरा", "काम", "घर", "मान्छे", "भयो", "थियो", "हुन्छ", "गर्छ",
            "गयो", "आयो", "गर्ने", "जाने", "आउने", "खाना", "खाने", "मात्र", "मात्रै",
            "पछि", "अघि", "चाहिँ", "होला", "हुन्न", "थाहा", "सञ्चै", "नमस्ते", "हजुर"
        )

        internal fun extractEditedSlice(fullText: String, prefix: String, suffix: String): String {
            var start = 0
            if (prefix.isNotEmpty() && fullText.startsWith(prefix)) {
                start = prefix.length
            }
            var end = fullText.length
            if (suffix.isNotEmpty() && fullText.endsWith(suffix) && fullText.length - suffix.length >= start) {
                end = fullText.length - suffix.length
            }
            return fullText.substring(start, end).trim()
        }

        /**
         * Pure, unit-testable word diff that extracts high-confidence word corrections
         * from a user's post-insertion edit while ignoring normal appended typing, deletions,
         * stopwords, and unrelated full rewrites.
         */
        internal fun extractSafeWordCorrections(beforeText: String, afterText: String): List<CorrectionPair> {
            val beforeWords = tokenizeWords(beforeText)
            val afterWords = tokenizeWords(afterText)
            if (beforeWords.isEmpty() || afterWords.isEmpty()) return emptyList()

            // Trim matching prefix words
            var p = 0
            while (p < beforeWords.size && p < afterWords.size && beforeWords[p] == afterWords[p]) {
                p++
            }
            // Trim matching suffix words
            var s = 0
            while (
                s < (beforeWords.size - p) &&
                s < (afterWords.size - p) &&
                beforeWords[beforeWords.size - 1 - s] == afterWords[afterWords.size - 1 - s]
            ) {
                s++
            }

            val changedBefore = beforeWords.subList(p, beforeWords.size - s)
            val changedAfter = afterWords.subList(p, afterWords.size - s)

            // Ignore pure additions/deletions or large multi-word rewrites
            if (changedBefore.size != 1 || changedAfter.size !in 1..2) {
                return emptyList()
            }

            val from = changedBefore[0]
            val to = changedAfter.joinToString(" ")

            if (from == to) return emptyList()
            if (from.length < 3 || to.length < 2 || to.length > 32) return emptyList()
            if (from.lowercase() in STOPWORDS) return emptyList()
            // Don't learn pure numbers
            if (from.all { it.isDigit() } || to.all { it.isDigit() }) return emptyList()

            val fromIsDeva = hasDevanagari(from)
            val toIsDeva = hasDevanagari(to)
            val anchored = (p > 0 || s > 0)

            val isPlausible = if (fromIsDeva == toIsDeva) {
                // Same script (e.g. sristi -> Srishti, hejalnat -> hazelnut, huncha -> hunchha):
                // require reasonable spelling similarity so unrelated word swaps aren't learned.
                similarity(from.lowercase(), to.lowercase()) >= 0.45
            } else {
                // Cross-script replacement (e.g. हेजलनट -> hazelnut, सृष्टि -> Srishti):
                // allowed when anchored by at least one unchanged neighbor word in the sentence.
                anchored && changedAfter.size in 1..2 && from.length >= 3
            }

            return if (isPlausible) listOf(CorrectionPair(from, to)) else emptyList()
        }

        private fun tokenizeWords(text: String): List<String> {
            return text.trim()
                .split(Regex("\\s+"))
                .map { OUTER_PUNCT.replace(it, "").trim() }
                .filter { it.isNotEmpty() }
        }

        private fun hasDevanagari(s: String): Boolean = s.any { it in '\u0900'..'\u097F' }

        internal fun similarity(a: String, b: String): Double {
            if (a == b) return 1.0
            val maxLen = max(a.length, b.length)
            if (maxLen == 0) return 1.0
            if (abs(a.length - b.length) > maxLen * 0.6) return 0.0
            val dist = levenshtein(a, b)
            return 1.0 - (dist.toDouble() / maxLen.toDouble())
        }

        private fun levenshtein(a: String, b: String): Int {
            val prev = IntArray(b.length + 1) { it }
            val curr = IntArray(b.length + 1)
            for (i in 1..a.length) {
                curr[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    curr[j] = minOf(
                        curr[j - 1] + 1,
                        prev[j] + 1,
                        prev[j - 1] + cost
                    )
                }
                System.arraycopy(curr, 0, prev, 0, prev.size)
            }
            return prev[b.length]
        }
    }
}
