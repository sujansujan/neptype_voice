package com.neptype.voice.engine

import android.content.Context
import android.util.Log
import com.neptype.voice.audio.AudioClauseSplitter
import com.neptype.voice.audio.AudioNormalizer
import com.neptype.voice.data.AppSettings
import com.neptype.voice.data.ComputeBackend
import com.neptype.voice.data.DictionaryRepository
import com.neptype.voice.data.RamPolicy
import com.neptype.voice.data.SettingsRepository
import com.neptype.voice.model.ClauseJoiner
import com.neptype.voice.model.NepaliMode
import com.neptype.voice.model.NepaliPunctuationPolisher
import com.neptype.voice.model.NepaliTransliterator
import com.neptype.voice.model.RomanizedNepaliCleaner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

sealed class EngineState {
    data object Unloaded : EngineState()
    data class Loading(val modelName: String) : EngineState()
    data class Ready(val modelName: String, val info: NativeModelInfo, val punctuatorLoaded: Boolean) : EngineState()
    data class Transcribing(val modelName: String, val mode: NepaliMode) : EngineState()
    data class Error(val message: String) : EngineState()
}

data class TranscriptionOutcome(
    val text: String,
    val mode: NepaliMode,
    val audioDurationMs: Long,
    val inferenceMs: Long,
    val wasTruncated: Boolean,
    val aborted: Boolean = false,
    val errorMessage: String? = null
)

class EngineManager(
    private val context: Context,
    private val settings: SettingsRepository,
    private val dictionary: DictionaryRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val opMutex = Mutex()
    private val punctMutex = Mutex()

    @Volatile
    private var nativeHandle: Long = 0L
    private var loadedModelPath: String = ""
    private var loadedThreads: Int = -1
    private var loadedUseMmap: Boolean = true
    private var loadedBackend: ComputeBackend = ComputeBackend.AUTO
    private var cachedInfo: NativeModelInfo? = null

    val detectedGpuName: String by lazy {
        runCatching { NativeTranscribeEngine.nativeGetGpuInfo().trim() }.getOrDefault("")
    }

    @Volatile
    private var punctuatorHandle: Long = 0L
    private var loadedPunctuatorPath: String = ""
    private var loadedPunctuatorThreads: Int = -1

    private var idleUnloadJob: Job? = null

    private val _state = MutableStateFlow<EngineState>(EngineState.Unloaded)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    init {
        runCatching {
            NativeTranscribeEngine.nativeInitLogging()
            NativeTranscribeEngine.nativeSetPrimeCores(PerfCoreDetector.topology.primeCoreIndices)
        }.onFailure { Log.e(TAG, "Failed to init native engine", it) }
        // Reclaim legacy 282 MB extracted Cadence-Fast duplicate now that we mmap straight from APK
        scope.launch {
            if (ModelStorage.cleanupLegacyExtractedPunctuator(context)) {
                val cur = settings.current.punctuatorPath
                if (cur.isNotBlank() && !File(cur).exists()) {
                    settings.setPunctuatorPath("")
                }
            }
        }
    }

    fun getMaxAudioMsOrDefault(): Long {
        val max = cachedInfo?.maxAudioMs ?: 0L
        return if (max > 5_000L) max else DEFAULT_MAX_AUDIO_MS
    }

    suspend fun ensureModelLoaded(): Result<NativeModelInfo> = withContext(Dispatchers.IO) {
        val punctJob = if (settings.current.punctuationEnabled) {
            scope.async { ensurePunctuatorLoaded() }
        } else {
            null
        }
        val res = opMutex.withLock {
            ensureLoadedLocked()
        }
        punctJob?.await()
        if (res.isSuccess) {
            opMutex.withLock { refreshReadyStateLocked() }
        }
        res
    }

    /**
     * Optimizes an imported Q8_0 GGUF model to Q4_0 directly on-device (~50% less RAM & storage,
     * faster ARMv9 KleidiAI I8MM). Unloads active models first so no mmap holds the file open.
     */
    suspend fun optimizeModelToQ4_0(
        srcFile: File,
        deleteOriginal: Boolean,
        onProgress: (doneBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        opMutex.withLock {
            unloadLocked()
            val dstFile = ModelStorage.buildOptimizedQ4TargetFile(srcFile)
            val threads = PerfCoreDetector.resolveThreadCount(settings.current.cpuThreads)
            val ok = NativeTranscribeEngine.nativeOptimizeModelQ4_0(
                srcPath = srcFile.absolutePath,
                dstPath = dstFile.absolutePath,
                threads = threads,
                listener = ModelOptimizeProgressListener { done, total -> onProgress(done, total) }
            )
            if (!ok || !dstFile.exists() || dstFile.length() <= 1024L) {
                val err = NativeTranscribeEngine.nativeGetLastError().ifBlank { "Model optimization failed" }
                return@withLock Result.failure(IllegalStateException(err))
            }
            settings.setModelPath(dstFile.absolutePath)
            if (deleteOriginal && srcFile.absolutePath != dstFile.absolutePath) {
                runCatching { srcFile.delete() }
            }
            Result.success(dstFile)
        }
    }

    fun warmUpAsync() {
        scope.launch {
            val file = ModelStorage.findBestAvailableModel(context, settings.current.modelPath)
            if (file != null && nativeHandle == 0L) {
                ensureModelLoaded()
            }
        }
    }

    fun requestAbort() {
        val h = nativeHandle
        if (h != 0L) {
            NativeTranscribeEngine.nativeRequestAbort(h)
        }
    }

    /**
     * Transcribes a single pre-sliced spoken clause (used by live pause-pipelined dictation
     * while the user is still holding the mic). Does not trigger idle-unload between clauses;
     * call [finishPipelinedSession] once the full dictation finishes or cancels.
     */
    suspend fun transcribeClause(pcm: FloatArray, mode: NepaliMode): TranscriptionOutcome = withContext(Dispatchers.IO) {
        val audioDurationMs = (pcm.size * 1000L) / 16_000L
        opMutex.withLock {
            idleUnloadJob?.cancel()
            idleUnloadJob = null

            val loadResult = ensureLoadedLocked()
            if (loadResult.isFailure) {
                val msg = loadResult.exceptionOrNull()?.message ?: "Model failed to load"
                return@withLock TranscriptionOutcome(
                    text = "",
                    mode = mode,
                    audioDurationMs = audioDurationMs,
                    inferenceMs = 0L,
                    wasTruncated = false,
                    errorMessage = msg
                )
            }

            val curSettings = settings.current
            // Trim leading/trailing silence only (pauseSplitMs = 0 since already sliced on pause)
            val trimmed = AudioClauseSplitter.splitAndTrim(pcm, pauseSplitMs = 0).firstOrNull() ?: pcm
            if (trimmed.size < (16_000 * 200) / 1000) {
                return@withLock TranscriptionOutcome(
                    text = "",
                    mode = mode,
                    audioDurationMs = audioDurationMs,
                    inferenceMs = 0L,
                    wasTruncated = false
                )
            }
            val preparedPcm = if (curSettings.quietSpeechBoost) {
                AudioNormalizer.normalizeQuietSpeech(trimmed)
            } else {
                trimmed
            }

            val startNs = System.nanoTime()
            val useSmartRomanized = (mode == NepaliMode.ROMANIZED && curSettings.smartRomanizedPipeline)
            val asrMode = if (useSmartRomanized) NepaliMode.MIXED_DEVANAGARI else mode
            val shouldPunctuate = curSettings.punctuationEnabled &&
                (mode != NepaliMode.ROMANIZED || curSettings.punctuateRomanized)
            // Load Cadence-Fast concurrently while ASR runs so cold-start punctuation adds 0ms wait!
            val punctLoadDeferred: Deferred<Boolean>? = if (shouldPunctuate && punctuatorHandle == 0L) {
                scope.async { ensurePunctuatorLoaded() }
            } else {
                null
            }

            val nativeRes = NativeTranscribeEngine.nativeTranscribe(
                handle = nativeHandle,
                pcm = preparedPcm,
                language = asrMode.languageCode,
                itnMode = asrMode.itnMode
            )

            if (nativeRes.isAborted) {
                return@withLock TranscriptionOutcome(
                    text = "",
                    mode = mode,
                    audioDurationMs = audioDurationMs,
                    inferenceMs = (System.nanoTime() - startNs) / 1_000_000L,
                    wasTruncated = false,
                    aborted = true
                )
            }

            if (!nativeRes.isUsable) {
                return@withLock TranscriptionOutcome(
                    text = "",
                    mode = mode,
                    audioDurationMs = audioDurationMs,
                    inferenceMs = (System.nanoTime() - startNs) / 1_000_000L,
                    wasTruncated = false,
                    errorMessage = nativeRes.statusMessage.ifBlank { "Transcription error (${nativeRes.statusCode})" }
                )
            }

            val punctReady = if (shouldPunctuate) {
                punctLoadDeferred?.await() ?: ensurePunctuatorLoaded()
            } else {
                false
            }

            val piece = postProcessClauseLocked(
                rawText = nativeRes.text,
                mode = mode,
                useSmartRomanized = useSmartRomanized,
                curSettings = curSettings,
                punctReady = punctReady,
                shouldPunctuate = shouldPunctuate
            )

            TranscriptionOutcome(
                text = piece,
                mode = mode,
                audioDurationMs = audioDurationMs,
                inferenceMs = (System.nanoTime() - startNs) / 1_000_000L,
                wasTruncated = nativeRes.wasTruncated
            )
        }
    }

    suspend fun finishPipelinedSession() = withContext(Dispatchers.IO) {
        opMutex.withLock {
            refreshReadyStateLocked()
            if (settings.current.ramPolicy == RamPolicy.UNLOAD_IMMEDIATELY) {
                unloadLocked()
            } else {
                scheduleIdleUnloadIfNeeded()
            }
        }
    }

    suspend fun transcribe(pcm: FloatArray, mode: NepaliMode): TranscriptionOutcome = withContext(Dispatchers.IO) {
        val audioDurationMs = (pcm.size * 1000L) / 16_000L
        opMutex.withLock {
            idleUnloadJob?.cancel()
            idleUnloadJob = null

            val loadResult = ensureLoadedLocked()
            if (loadResult.isFailure) {
                val msg = loadResult.exceptionOrNull()?.message ?: "Model failed to load"
                return@withLock TranscriptionOutcome(
                    text = "",
                    mode = mode,
                    audioDurationMs = audioDurationMs,
                    inferenceMs = 0L,
                    wasTruncated = false,
                    errorMessage = msg
                )
            }

            val modelName = File(loadedModelPath).name
            _state.value = EngineState.Transcribing(modelName, mode)

            val curSettings = settings.current
            val clauses = AudioClauseSplitter.splitAndTrim(pcm, curSettings.pauseSplitMs)

            val startNs = System.nanoTime()
            val useSmartRomanized = (mode == NepaliMode.ROMANIZED && curSettings.smartRomanizedPipeline)
            val asrMode = if (useSmartRomanized) NepaliMode.MIXED_DEVANAGARI else mode
            val shouldPunctuate = curSettings.punctuationEnabled &&
                (mode != NepaliMode.ROMANIZED || curSettings.punctuateRomanized)
            // Hide cold-start punctuator load behind ASR inference!
            val punctLoadDeferred: Deferred<Boolean>? = if (shouldPunctuate && punctuatorHandle == 0L) {
                scope.async { ensurePunctuatorLoaded() }
            } else {
                null
            }
            var punctReadyResolved: Boolean? = if (!shouldPunctuate) false else null

            val finalParts = ArrayList<String>(clauses.size)
            var anyTruncated = false

            for (clausePcm in clauses) {
                val preparedClause = if (curSettings.quietSpeechBoost) {
                    AudioNormalizer.normalizeQuietSpeech(clausePcm)
                } else {
                    clausePcm
                }
                val nativeRes = NativeTranscribeEngine.nativeTranscribe(
                    handle = nativeHandle,
                    pcm = preparedClause,
                    language = asrMode.languageCode,
                    itnMode = asrMode.itnMode
                )

                if (nativeRes.isAborted) {
                    refreshReadyStateLocked()
                    scheduleIdleUnloadIfNeeded()
                    return@withLock TranscriptionOutcome(
                        text = "",
                        mode = mode,
                        audioDurationMs = audioDurationMs,
                        inferenceMs = (System.nanoTime() - startNs) / 1_000_000L,
                        wasTruncated = false,
                        aborted = true
                    )
                }

                if (!nativeRes.isUsable) {
                    refreshReadyStateLocked()
                    scheduleIdleUnloadIfNeeded()
                    return@withLock TranscriptionOutcome(
                        text = "",
                        mode = mode,
                        audioDurationMs = audioDurationMs,
                        inferenceMs = (System.nanoTime() - startNs) / 1_000_000L,
                        wasTruncated = false,
                        errorMessage = nativeRes.statusMessage.ifBlank { "Transcription error (${nativeRes.statusCode})" }
                    )
                }

                if (nativeRes.wasTruncated) {
                    anyTruncated = true
                }

                val punctReady = punctReadyResolved ?: (punctLoadDeferred?.await() ?: ensurePunctuatorLoaded()).also {
                    punctReadyResolved = it
                }

                val piece = postProcessClauseLocked(
                    rawText = nativeRes.text,
                    mode = mode,
                    useSmartRomanized = useSmartRomanized,
                    curSettings = curSettings,
                    punctReady = punctReady,
                    shouldPunctuate = shouldPunctuate
                )
                if (piece.isNotEmpty()) {
                    finalParts.add(piece)
                }
            }

            val cleaned = ClauseJoiner.join(finalParts)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            refreshReadyStateLocked()

            if (curSettings.ramPolicy == RamPolicy.UNLOAD_IMMEDIATELY) {
                unloadLocked()
            } else {
                scheduleIdleUnloadIfNeeded()
            }

            TranscriptionOutcome(
                text = cleaned,
                mode = mode,
                audioDurationMs = audioDurationMs,
                inferenceMs = elapsedMs,
                wasTruncated = anyTruncated
            )
        }
    }

    fun onOverlayHidden() {
        if (settings.current.ramPolicy == RamPolicy.WHILE_OVERLAY_VISIBLE && (nativeHandle != 0L || punctuatorHandle != 0L)) {
            scheduleIdleUnload(RamPolicy.WHILE_OVERLAY_VISIBLE.idleTimeoutMs)
        }
    }

    fun onOverlayShown() {
        if (settings.current.ramPolicy == RamPolicy.WHILE_OVERLAY_VISIBLE) {
            idleUnloadJob?.cancel()
            idleUnloadJob = null
        }
    }

    fun unloadAsync() {
        scope.launch {
            opMutex.withLock {
                unloadLocked()
            }
        }
    }

    fun onLowMemory() {
        Log.w(TAG, "Low memory callback received; unloading native models if idle")
        scope.launch {
            if (opMutex.tryLock()) {
                try {
                    unloadLocked()
                } finally {
                    opMutex.unlock()
                }
            }
        }
    }

    private fun postProcessClauseLocked(
        rawText: String,
        mode: NepaliMode,
        useSmartRomanized: Boolean,
        curSettings: AppSettings,
        punctReady: Boolean,
        shouldPunctuate: Boolean
    ): String {
        var piece = rawText.trim()
        if (piece.isEmpty()) return ""

        val dictRules = dictionary.current
        val sensitivity = curSettings.punctuationSensitivity.level

        if (useSmartRomanized) {
            // Smart Romanized: Mix Devanagari ASR -> pre-rules -> native Devanagari Cadence-Fast
            // -> Devanagari grammar polisher -> deterministic Devanagari->Romanized -> post-rules.
            if (dictRules.isNotEmpty()) {
                piece = DictionaryRepository.applyRules(piece, dictRules)
            }
            if (punctReady) {
                piece = NativeTranscribeEngine.nativePunctuate(
                    handle = punctuatorHandle,
                    text = piece,
                    latinOnly = false,
                    sensitivity = sensitivity
                ).trim()
            }
            if (shouldPunctuate && curSettings.smartNepaliPolisher) {
                piece = NepaliPunctuationPolisher.polish(piece, isRomanized = false)
            }
            piece = NepaliTransliterator.toRomanized(piece)
            if (dictRules.isNotEmpty()) {
                piece = DictionaryRepository.applyRules(piece, dictRules)
            }
            return piece
        }

        val latinOnly = (mode == NepaliMode.ROMANIZED || mode == NepaliMode.ENGLISH)
        if (mode.applyRomanizedCleaner && curSettings.cleanRomanized) {
            piece = RomanizedNepaliCleaner.clean(piece)
        }
        if (dictRules.isNotEmpty()) {
            piece = DictionaryRepository.applyRules(piece, dictRules)
        }
        if (punctReady) {
            piece = NativeTranscribeEngine.nativePunctuate(
                handle = punctuatorHandle,
                text = piece,
                latinOnly = latinOnly,
                sensitivity = sensitivity
            ).trim()
        }
        if (shouldPunctuate && curSettings.smartNepaliPolisher) {
            piece = NepaliPunctuationPolisher.polish(piece, isRomanized = latinOnly)
        }
        if (latinOnly) {
            piece = NepaliPunctuationPolisher.normalizeLatinStops(piece)
        } else {
            piece = NepaliPunctuationPolisher.normalizeEnglishEndingStops(piece)
        }
        if (dictRules.isNotEmpty()) {
            piece = DictionaryRepository.applyRules(piece, dictRules)
        }
        return piece
    }

    private fun refreshReadyStateLocked() {
        val info = cachedInfo
        if (info != null && nativeHandle != 0L) {
            _state.value = EngineState.Ready(
                modelName = File(loadedModelPath).name,
                info = info,
                punctuatorLoaded = punctuatorHandle != 0L
            )
        }
    }

    private fun ensureLoadedLocked(): Result<NativeModelInfo> {
        val currentSettings = settings.current
        val modelFile = ModelStorage.findBestAvailableModel(context, currentSettings.modelPath)
            ?: return Result.failure(IllegalStateException("No GGUF model selected. Open NepType Voice to pick indic-transcribe-flex-Q8_0.gguf."))

        if (currentSettings.modelPath != modelFile.absolutePath) {
            settings.setModelPath(modelFile.absolutePath)
        }

        val effectiveThreads = PerfCoreDetector.resolveThreadCount(currentSettings.cpuThreads)

        val needsReload = nativeHandle == 0L ||
            loadedModelPath != modelFile.absolutePath ||
            loadedThreads != effectiveThreads ||
            loadedUseMmap != currentSettings.useMmap ||
            loadedBackend != currentSettings.computeBackend

        if (!needsReload && cachedInfo != null) {
            return Result.success(cachedInfo!!)
        }

        if (nativeHandle != 0L) {
            unloadAsrLocked()
        }

        _state.value = EngineState.Loading(modelFile.name)

        val handle = NativeTranscribeEngine.nativeLoadModel(
            modelPath = modelFile.absolutePath,
            threads = effectiveThreads,
            useMmap = currentSettings.useMmap,
            backendMode = currentSettings.computeBackend.nativeCode
        )
        if (handle == 0L) {
            val err = NativeTranscribeEngine.nativeGetLastError().ifBlank { "Failed to load GGUF model" }
            _state.value = EngineState.Error(err)
            return Result.failure(IllegalStateException(err))
        }

        val info = NativeTranscribeEngine.nativeGetModelInfo(handle)
            ?: NativeModelInfo(arch = "unknown", variant = "", backend = "cpu", maxAudioMs = 0L, loadMs = 0f)

        nativeHandle = handle
        loadedModelPath = modelFile.absolutePath
        loadedThreads = effectiveThreads
        loadedUseMmap = currentSettings.useMmap
        loadedBackend = currentSettings.computeBackend
        cachedInfo = info
        refreshReadyStateLocked()
        return Result.success(info)
    }

    private suspend fun ensurePunctuatorLoaded(): Boolean = punctMutex.withLock {
        val currentSettings = settings.current
        val effectiveThreads = PerfCoreDetector.resolveThreadCount(currentSettings.cpuThreads)

        // 1. Prefer custom user-imported punctuator file on disk if present
        val diskFile = ModelStorage.findBestAvailablePunctuator(context, currentSettings.punctuatorPath)
        val desiredId = diskFile?.absolutePath ?: ModelStorage.BUNDLED_PUNCTUATOR_URI

        val needsReload = punctuatorHandle == 0L ||
            loadedPunctuatorPath != desiredId ||
            loadedPunctuatorThreads != effectiveThreads

        if (!needsReload) {
            return@withLock true
        }

        unloadPunctuatorLocked()

        val h = if (diskFile != null) {
            if (currentSettings.punctuatorPath != diskFile.absolutePath) {
                settings.setPunctuatorPath(diskFile.absolutePath)
            }
            NativeTranscribeEngine.nativeLoadPunctuator(diskFile.absolutePath, effectiveThreads)
        } else {
            // Zero-copy mmap straight from uncompressed APK asset (saves 282 MB disk storage!)
            ModelStorage.openBundledPunctuatorAssetFd(context)?.use { afd ->
                NativeTranscribeEngine.nativeLoadPunctuatorFd(
                    fd = afd.parcelFileDescriptor.fd,
                    offset = afd.startOffset,
                    length = afd.declaredLength,
                    threads = effectiveThreads
                )
            } ?: 0L
        }

        if (h == 0L) {
            Log.w(TAG, "Failed to load Cadence-Fast punctuator: ${NativeTranscribeEngine.nativeGetLastError()}")
            return@withLock false
        }
        punctuatorHandle = h
        loadedPunctuatorPath = desiredId
        loadedPunctuatorThreads = effectiveThreads
        true
    }

    private fun unloadAsrLocked() {
        val h = nativeHandle
        nativeHandle = 0L
        loadedModelPath = ""
        cachedInfo = null
        if (h != 0L) {
            NativeTranscribeEngine.nativeUnloadModel(h)
        }
    }

    private fun unloadPunctuatorLocked() {
        val h = punctuatorHandle
        punctuatorHandle = 0L
        loadedPunctuatorPath = ""
        loadedPunctuatorThreads = -1
        if (h != 0L) {
            NativeTranscribeEngine.nativeUnloadPunctuator(h)
        }
    }

    private suspend fun unloadLocked() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        unloadAsrLocked()
        punctMutex.withLock {
            unloadPunctuatorLocked()
        }
        _state.value = EngineState.Unloaded
    }

    private suspend fun scheduleIdleUnloadIfNeeded() {
        val policy = settings.current.ramPolicy
        when (policy) {
            RamPolicy.UNLOAD_IMMEDIATELY -> unloadLocked()
            RamPolicy.IDLE_2_MIN, RamPolicy.IDLE_5_MIN -> scheduleIdleUnload(policy.idleTimeoutMs)
            RamPolicy.WHILE_OVERLAY_VISIBLE, RamPolicy.ALWAYS_LOADED -> {
                idleUnloadJob?.cancel()
                idleUnloadJob = null
            }
        }
    }

    private fun scheduleIdleUnload(delayMs: Long) {
        idleUnloadJob?.cancel()
        idleUnloadJob = scope.launch {
            delay(delayMs)
            opMutex.withLock {
                if (nativeHandle != 0L || punctuatorHandle != 0L) {
                    Log.i(TAG, "Auto-unloading models after ${delayMs}ms idle")
                    unloadLocked()
                }
            }
        }
    }

    companion object {
        private const val TAG = "NepTypeEngineManager"
        private const val DEFAULT_MAX_AUDIO_MS = 45_000L
    }
}
