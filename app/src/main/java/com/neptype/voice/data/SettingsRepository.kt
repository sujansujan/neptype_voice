package com.neptype.voice.data

import android.content.Context
import android.content.SharedPreferences
import com.neptype.voice.model.NepaliMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RamPolicy(val id: String, val label: String, val description: String, val idleTimeoutMs: Long) {
    UNLOAD_IMMEDIATELY(
        id = "immediate",
        label = "Unload immediately",
        description = "Matches desktop AHK script: frees RAM right after each transcription",
        idleTimeoutMs = 0L
    ),
    WHILE_OVERLAY_VISIBLE(
        id = "overlay",
        label = "While overlay active",
        description = "Keeps model warm while keyboard/overlay is visible; unloads 15s after hiding",
        idleTimeoutMs = 15_000L
    ),
    IDLE_2_MIN(
        id = "idle_2m",
        label = "Keep warm 2 min",
        description = "Fast repeat dictations, then auto-unloads after 2 minutes idle (Recommended)",
        idleTimeoutMs = 120_000L
    ),
    IDLE_5_MIN(
        id = "idle_5m",
        label = "Keep warm 5 min",
        description = "Stays warm for 5 minutes after last dictation",
        idleTimeoutMs = 300_000L
    ),
    ALWAYS_LOADED(
        id = "always",
        label = "Stay loaded",
        description = "Instant response until manually unloaded or system low memory",
        idleTimeoutMs = -1L
    );

    companion object {
        fun fromId(id: String?): RamPolicy =
            entries.firstOrNull { it.id == id } ?: IDLE_2_MIN
    }
}

enum class ComputeBackend(val id: String, val nativeCode: Int, val label: String, val description: String) {
    AUTO(
        id = "auto",
        nativeCode = 0,
        label = "Auto (Fastest)",
        description = "Picks fastest accelerator automatically (KleidiAI I8MM CPU on Mali/Dimensity, Vulkan GPU where faster)"
    ),
    VULKAN(
        id = "vulkan",
        nativeCode = 1,
        label = "Vulkan GPU",
        description = "Forces mobile Vulkan GPU offload (falls back to CPU if unsupported)"
    ),
    CPU(
        id = "cpu",
        nativeCode = 2,
        label = "CPU (KleidiAI)",
        description = "Runs on ARM64 prime cores with KleidiAI I8MM + 2D Q8_0 optimization"
    );

    companion object {
        fun fromId(id: String?): ComputeBackend =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class PunctuationSensitivity(val level: Int, val label: String, val description: String) {
    CONSERVATIVE(0, "Conservative", "Raw Cadence-Fast output with minimal punctuation"),
    BALANCED(1, "Balanced", "Recovers natural commas at clause boundaries without false '?' (Recommended)"),
    EXPRESSIVE(2, "Expressive", "More commas and question marks for fast conversational chat");

    companion object {
        fun fromLevel(level: Int): PunctuationSensitivity =
            entries.firstOrNull { it.level == level } ?: BALANCED
    }
}

data class AppSettings(
    val activeMode: NepaliMode = NepaliMode.MIXED_DEVANAGARI,
    val modelPath: String = "",
    val punctuatorPath: String = "",
    val punctuationEnabled: Boolean = true,
    val punctuateRomanized: Boolean = true,
    val punctuationSensitivity: PunctuationSensitivity = PunctuationSensitivity.BALANCED,
    val smartNepaliPolisher: Boolean = true,
    val pauseSplitMs: Int = 650,
    val cleanRomanized: Boolean = true,
    val smartRomanizedPipeline: Boolean = true,
    val autoLearnWords: Boolean = true,
    val autoShowWithKeyboard: Boolean = true,
    val autoHideAfterIntentDictation: Boolean = false,
    val autoFadeOverlay: Boolean = true,
    val edgeSnapOverlay: Boolean = true,
    val quietSpeechBoost: Boolean = true,
    val ramPolicy: RamPolicy = RamPolicy.IDLE_2_MIN,
    val computeBackend: ComputeBackend = ComputeBackend.AUTO,
    val livePausePipeline: Boolean = true,
    val cpuThreads: Int = 0,
    val useMmap: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val smartSpacing: Boolean = true,
    val restoreClipboardAfterPaste: Boolean = true,
    val overlayX: Int = Int.MIN_VALUE,
    val overlayY: Int = Int.MIN_VALUE
)

class SettingsRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(readAll())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val current: AppSettings get() = _settings.value

    private fun readAll(): AppSettings = AppSettings(
        activeMode = NepaliMode.fromId(prefs.getString(KEY_MODE, null)) ?: NepaliMode.MIXED_DEVANAGARI,
        modelPath = prefs.getString(KEY_MODEL_PATH, "") ?: "",
        punctuatorPath = prefs.getString(KEY_PUNCT_PATH, "") ?: "",
        punctuationEnabled = prefs.getBoolean(KEY_PUNCT_ENABLED, true),
        punctuateRomanized = prefs.getBoolean(KEY_PUNCT_ROMANIZED, true),
        punctuationSensitivity = PunctuationSensitivity.fromLevel(prefs.getInt(KEY_PUNCT_SENSITIVITY, PunctuationSensitivity.BALANCED.level)),
        smartNepaliPolisher = prefs.getBoolean(KEY_SMART_POLISHER, true),
        pauseSplitMs = prefs.getInt(KEY_PAUSE_SPLIT_MS, 650),
        cleanRomanized = prefs.getBoolean(KEY_CLEAN_ROMANIZED, true),
        smartRomanizedPipeline = prefs.getBoolean(KEY_SMART_ROMANIZED, true),
        autoLearnWords = prefs.getBoolean(KEY_AUTO_LEARN_WORDS, true),
        autoShowWithKeyboard = prefs.getBoolean(KEY_AUTO_SHOW_KEYBOARD, true),
        autoHideAfterIntentDictation = prefs.getBoolean(KEY_AUTO_HIDE_INTENT, false),
        autoFadeOverlay = prefs.getBoolean(KEY_AUTO_FADE_OVERLAY, true),
        edgeSnapOverlay = prefs.getBoolean(KEY_EDGE_SNAP_OVERLAY, true),
        quietSpeechBoost = prefs.getBoolean(KEY_QUIET_SPEECH_BOOST, true),
        ramPolicy = RamPolicy.fromId(prefs.getString(KEY_RAM_POLICY, null)),
        computeBackend = ComputeBackend.fromId(prefs.getString(KEY_COMPUTE_BACKEND, null)),
        livePausePipeline = prefs.getBoolean(KEY_LIVE_PIPELINE, true),
        cpuThreads = prefs.getInt(KEY_CPU_THREADS, 0),
        useMmap = prefs.getBoolean(KEY_USE_MMAP, true),
        hapticsEnabled = prefs.getBoolean(KEY_HAPTICS, true),
        smartSpacing = prefs.getBoolean(KEY_SMART_SPACING, true),
        restoreClipboardAfterPaste = prefs.getBoolean(KEY_RESTORE_CLIPBOARD, true),
        overlayX = prefs.getInt(KEY_OVERLAY_X, Int.MIN_VALUE),
        overlayY = prefs.getInt(KEY_OVERLAY_Y, Int.MIN_VALUE)
    )

    fun setActiveMode(mode: NepaliMode) {
        prefs.edit().putString(KEY_MODE, mode.id).apply()
        _settings.value = _settings.value.copy(activeMode = mode)
    }

    fun cycleMode(): NepaliMode {
        val next = _settings.value.activeMode.next()
        setActiveMode(next)
        return next
    }

    fun setModelPath(path: String) {
        prefs.edit().putString(KEY_MODEL_PATH, path).apply()
        _settings.value = _settings.value.copy(modelPath = path)
    }

    fun setPunctuatorPath(path: String) {
        prefs.edit().putString(KEY_PUNCT_PATH, path).apply()
        _settings.value = _settings.value.copy(punctuatorPath = path)
    }

    fun setPunctuationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PUNCT_ENABLED, enabled).apply()
        _settings.value = _settings.value.copy(punctuationEnabled = enabled)
    }

    fun setPunctuateRomanized(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PUNCT_ROMANIZED, enabled).apply()
        _settings.value = _settings.value.copy(punctuateRomanized = enabled)
    }

    fun setPunctuationSensitivity(sensitivity: PunctuationSensitivity) {
        prefs.edit().putInt(KEY_PUNCT_SENSITIVITY, sensitivity.level).apply()
        _settings.value = _settings.value.copy(punctuationSensitivity = sensitivity)
    }

    fun setSmartNepaliPolisher(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SMART_POLISHER, enabled).apply()
        _settings.value = _settings.value.copy(smartNepaliPolisher = enabled)
    }

    fun setPauseSplitMs(ms: Int) {
        prefs.edit().putInt(KEY_PAUSE_SPLIT_MS, ms).apply()
        _settings.value = _settings.value.copy(pauseSplitMs = ms)
    }

    fun setCleanRomanized(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CLEAN_ROMANIZED, enabled).apply()
        _settings.value = _settings.value.copy(cleanRomanized = enabled)
    }

    fun setSmartRomanizedPipeline(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SMART_ROMANIZED, enabled).apply()
        _settings.value = _settings.value.copy(smartRomanizedPipeline = enabled)
    }

    fun setAutoLearnWords(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_LEARN_WORDS, enabled).apply()
        _settings.value = _settings.value.copy(autoLearnWords = enabled)
    }

    fun setAutoShowWithKeyboard(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SHOW_KEYBOARD, enabled).apply()
        _settings.value = _settings.value.copy(autoShowWithKeyboard = enabled)
    }

    fun setAutoHideAfterIntentDictation(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_HIDE_INTENT, enabled).apply()
        _settings.value = _settings.value.copy(autoHideAfterIntentDictation = enabled)
    }

    fun setAutoFadeOverlay(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_FADE_OVERLAY, enabled).apply()
        _settings.value = _settings.value.copy(autoFadeOverlay = enabled)
    }

    fun setEdgeSnapOverlay(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_EDGE_SNAP_OVERLAY, enabled).apply()
        _settings.value = _settings.value.copy(edgeSnapOverlay = enabled)
    }

    fun setQuietSpeechBoost(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QUIET_SPEECH_BOOST, enabled).apply()
        _settings.value = _settings.value.copy(quietSpeechBoost = enabled)
    }

    fun setRamPolicy(policy: RamPolicy) {
        prefs.edit().putString(KEY_RAM_POLICY, policy.id).apply()
        _settings.value = _settings.value.copy(ramPolicy = policy)
    }

    fun setComputeBackend(backend: ComputeBackend) {
        prefs.edit().putString(KEY_COMPUTE_BACKEND, backend.id).apply()
        _settings.value = _settings.value.copy(computeBackend = backend)
    }

    fun setLivePausePipeline(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LIVE_PIPELINE, enabled).apply()
        _settings.value = _settings.value.copy(livePausePipeline = enabled)
    }

    fun setCpuThreads(threads: Int) {
        val clamped = threads.coerceIn(0, 12)
        prefs.edit().putInt(KEY_CPU_THREADS, clamped).apply()
        _settings.value = _settings.value.copy(cpuThreads = clamped)
    }

    fun setUseMmap(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_USE_MMAP, enabled).apply()
        _settings.value = _settings.value.copy(useMmap = enabled)
    }

    fun setHapticsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HAPTICS, enabled).apply()
        _settings.value = _settings.value.copy(hapticsEnabled = enabled)
    }

    fun setSmartSpacing(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SMART_SPACING, enabled).apply()
        _settings.value = _settings.value.copy(smartSpacing = enabled)
    }

    fun setRestoreClipboardAfterPaste(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_RESTORE_CLIPBOARD, enabled).apply()
        _settings.value = _settings.value.copy(restoreClipboardAfterPaste = enabled)
    }

    fun saveOverlayPosition(x: Int, y: Int) {
        prefs.edit().putInt(KEY_OVERLAY_X, x).putInt(KEY_OVERLAY_Y, y).apply()
        _settings.value = _settings.value.copy(overlayX = x, overlayY = y)
    }

    companion object {
        private const val PREFS_NAME = "neptype_voice_prefs"
        private const val KEY_MODE = "active_mode"
        private const val KEY_MODEL_PATH = "model_path"
        private const val KEY_PUNCT_PATH = "punctuator_path"
        private const val KEY_PUNCT_ENABLED = "punctuation_enabled"
        private const val KEY_PUNCT_ROMANIZED = "punctuate_romanized"
        private const val KEY_PUNCT_SENSITIVITY = "punct_sensitivity"
        private const val KEY_SMART_POLISHER = "smart_nepali_polisher"
        private const val KEY_PAUSE_SPLIT_MS = "pause_split_ms"
        private const val KEY_CLEAN_ROMANIZED = "clean_romanized"
        private const val KEY_SMART_ROMANIZED = "smart_romanized_pipeline"
        private const val KEY_AUTO_LEARN_WORDS = "auto_learn_words"
        private const val KEY_AUTO_SHOW_KEYBOARD = "auto_show_keyboard"
        private const val KEY_AUTO_HIDE_INTENT = "auto_hide_intent"
        private const val KEY_AUTO_FADE_OVERLAY = "auto_fade_overlay"
        private const val KEY_EDGE_SNAP_OVERLAY = "edge_snap_overlay"
        private const val KEY_QUIET_SPEECH_BOOST = "quiet_speech_boost"
        private const val KEY_RAM_POLICY = "ram_policy"
        private const val KEY_COMPUTE_BACKEND = "compute_backend"
        private const val KEY_LIVE_PIPELINE = "live_pause_pipeline"
        private const val KEY_CPU_THREADS = "cpu_threads"
        private const val KEY_USE_MMAP = "use_mmap"
        private const val KEY_HAPTICS = "haptics_enabled"
        private const val KEY_SMART_SPACING = "smart_spacing"
        private const val KEY_RESTORE_CLIPBOARD = "restore_clipboard"
        private const val KEY_OVERLAY_X = "overlay_x"
        private const val KEY_OVERLAY_Y = "overlay_y"
    }
}
