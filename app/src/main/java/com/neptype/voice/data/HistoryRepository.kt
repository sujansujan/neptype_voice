package com.neptype.voice.data

import android.content.Context
import com.neptype.voice.model.NepaliMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class TranscriptEntry(
    val id: Long,
    val timestampMs: Long,
    val mode: NepaliMode,
    val text: String,
    val audioDurationMs: Long,
    val inferenceMs: Long,
    val insertedDirectly: Boolean
)

class HistoryRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<TranscriptEntry>> = _entries.asStateFlow()

    fun add(
        mode: NepaliMode,
        text: String,
        audioDurationMs: Long,
        inferenceMs: Long,
        insertedDirectly: Boolean
    ) {
        val now = System.currentTimeMillis()
        val item = TranscriptEntry(
            id = now,
            timestampMs = now,
            mode = mode,
            text = text,
            audioDurationMs = audioDurationMs,
            inferenceMs = inferenceMs,
            insertedDirectly = insertedDirectly
        )
        val updated = (listOf(item) + _entries.value).take(MAX_ENTRIES)
        _entries.value = updated
        save(updated)
    }

    fun clear() {
        _entries.value = emptyList()
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    private fun load(): List<TranscriptEntry> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        TranscriptEntry(
                            id = obj.optLong("id", i.toLong()),
                            timestampMs = obj.optLong("ts", 0L),
                            mode = NepaliMode.fromId(obj.optString("mode")) ?: NepaliMode.MIXED_DEVANAGARI,
                            text = obj.optString("text", ""),
                            audioDurationMs = obj.optLong("audioMs", 0L),
                            inferenceMs = obj.optLong("infMs", 0L),
                            insertedDirectly = obj.optBoolean("inserted", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun save(items: List<TranscriptEntry>) {
        val arr = JSONArray()
        items.forEach { entry ->
            arr.put(
                JSONObject().apply {
                    put("id", entry.id)
                    put("ts", entry.timestampMs)
                    put("mode", entry.mode.id)
                    put("text", entry.text)
                    put("audioMs", entry.audioDurationMs)
                    put("infMs", entry.inferenceMs)
                    put("inserted", entry.insertedDirectly)
                }
            )
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "neptype_voice_history"
        private const val KEY_HISTORY = "entries_json"
        private const val MAX_ENTRIES = 25
    }
}
