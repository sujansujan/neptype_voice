package com.neptype.voice.model

import com.neptype.voice.engine.NativeTranscribeEngine

/**
 * Mirrors the exact 3 Nepali transcription modes from voice-transcribe.ahk:
 * 1. Mixed Devanagari (-l ne)
 * 2. Pure Devanagari  (-l ne --no-itn)
 * 3. Romanized        (-l ne-Latn + CleanRomanizedNepali)
 */
enum class NepaliMode(
    val id: String,
    val displayName: String,
    val shortBadge: String,
    val subtitle: String,
    val languageCode: String,
    val itnMode: Int,
    val applyRomanizedCleaner: Boolean
) {
    MIXED_DEVANAGARI(
        id = "mixed",
        displayName = "Mixed Devanagari",
        shortBadge = "Mix",
        subtitle = "-l ne (ITN on)",
        languageCode = "ne",
        itnMode = NativeTranscribeEngine.ITN_DEFAULT,
        applyRomanizedCleaner = false
    ),
    PURE_DEVANAGARI(
        id = "pure",
        displayName = "Pure Devanagari",
        shortBadge = "शुद्ध",
        subtitle = "-l ne --no-itn",
        languageCode = "ne",
        itnMode = NativeTranscribeEngine.ITN_OFF,
        applyRomanizedCleaner = false
    ),
    ROMANIZED(
        id = "romanized",
        displayName = "Romanized",
        shortBadge = "Rom",
        subtitle = "-l ne-Latn",
        languageCode = "ne-Latn",
        itnMode = NativeTranscribeEngine.ITN_DEFAULT,
        applyRomanizedCleaner = true
    ),
    ENGLISH(
        id = "english",
        displayName = "English",
        shortBadge = "EN",
        subtitle = "-l en (South Asian English)",
        languageCode = "en",
        itnMode = NativeTranscribeEngine.ITN_DEFAULT,
        applyRomanizedCleaner = false
    );

    fun next(): NepaliMode {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }

    companion object {
        fun fromId(id: String?): NepaliMode? {
            if (id.isNullOrBlank()) return null
            val norm = id.trim().lowercase()
            return entries.firstOrNull {
                it.id == norm || it.name.lowercase() == norm || it.languageCode.lowercase() == norm
            }
        }
    }
}
