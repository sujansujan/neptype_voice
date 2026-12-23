package com.neptype.voice.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class DictionaryRule(
    val from: String,
    val to: String,
    val autoLearned: Boolean = false
)

/**
 * Stores user-defined word/phrase replacements (names, places, domain terms, slang)
 * applied cleanly after transcription across Devanagari and Romanized modes.
 */
class DictionaryRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _rules = MutableStateFlow(load())
    val rules: StateFlow<List<DictionaryRule>> = _rules.asStateFlow()

    val current: List<DictionaryRule> get() = _rules.value

    fun addRule(from: String, to: String, autoLearned: Boolean = false): Boolean {
        val f = from.trim()
        val t = to.trim()
        if (f.isEmpty() || t.isEmpty()) return false
        val filtered = _rules.value.filterNot { it.from.equals(f, ignoreCase = true) }
        val updated = listOf(DictionaryRule(f, t, autoLearned)) + filtered
        _rules.value = updated
        save(updated)
        return true
    }

    fun removeRule(from: String) {
        val updated = _rules.value.filterNot { it.from == from }
        _rules.value = updated
        save(updated)
    }

    private fun load(): List<DictionaryRule> {
        val raw = prefs.getString(KEY_RULES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val f = obj.optString("from", "").trim()
                    val t = obj.optString("to", "").trim()
                    val auto = obj.optBoolean("auto", false)
                    if (f.isNotEmpty() && t.isNotEmpty()) {
                        add(DictionaryRule(f, t, auto))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun save(items: List<DictionaryRule>) {
        val arr = JSONArray()
        items.forEach { rule ->
            arr.put(
                JSONObject().apply {
                    put("from", rule.from)
                    put("to", rule.to)
                    if (rule.autoLearned) {
                        put("auto", true)
                    }
                }
            )
        }
        prefs.edit().putString(KEY_RULES, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "neptype_voice_dictionary"
        private const val KEY_RULES = "rules_json"

        fun applyRules(input: String, rules: List<DictionaryRule>): String {
            if (input.isEmpty() || rules.isEmpty()) return input
            var text = input
            for (rule in rules) {
                if (rule.from.isBlank()) continue
                val isAsciiWord = rule.from.all { it.code < 128 }
                text = if (isAsciiWord) {
                    val rx = Regex("\\b${Regex.escape(rule.from)}\\b", RegexOption.IGNORE_CASE)
                    rx.replace(text, Regex.escapeReplacement(rule.to))
                } else {
                    text.replace(rule.from, rule.to)
                }
            }
            return text
        }
    }
}
