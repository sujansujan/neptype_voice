package com.neptype.voice.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Captures 16 kHz mono 16-bit PCM directly into an in-memory FloatArray [-1.0, 1.0]
 * for zero-disk-I/O inference with transcribe.cpp.
 *
 * When [pauseSplitMs] > 0 and [onClauseReady] is provided, completed spoken clauses are
 * sliced and emitted mid-recording whenever the user pauses, enabling background
 * pipelined transcription while the user keeps holding the mic button.
 */
class PcmAudioRecorder {

    data class CaptureResult(
        val pcm: FloatArray,
        val durationMs: Long,
        val emittedClauseCount: Int = 0
    )

    private val isRecording = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var capturedSamples: FloatArray = FloatArray(0)

    @Volatile
    private var capturedDurationMs: Long = 0L

    @Volatile
    private var emittedClauses: Int = 0

    @SuppressLint("MissingPermission")
    fun start(
        maxDurationMs: Long = DEFAULT_MAX_DURATION_MS,
        pauseSplitMs: Int = 0,
        onLevelUpdate: (rmsNormalized: Float, elapsedMs: Long) -> Unit,
        onClauseReady: ((clausePcm: FloatArray) -> Unit)? = null,
        onMaxDurationReached: () -> Unit
    ): Boolean {
        if (!isRecording.compareAndSet(false, true)) {
            return false
        }

        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val bufferSize = maxOf(minBuf * 2, SAMPLE_RATE / 5 * 2) // >= 200ms

        val record = createAudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufferSize)
            ?: createAudioRecord(MediaRecorder.AudioSource.MIC, bufferSize)

        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            isRecording.set(false)
            Log.e(TAG, "AudioRecord failed to initialize")
            return false
        }

        audioRecord = record
        capturedSamples = FloatArray(0)
        capturedDurationMs = 0L
        emittedClauses = 0

        val maxSamples = ((maxDurationMs.coerceIn(5_000L, 120_000L) * SAMPLE_RATE) / 1000L).toInt()
        val liveSplitEnabled = (pauseSplitMs >= 400 && onClauseReady != null)

        try {
            record.startRecording()
        } catch (e: Exception) {
            Log.e(TAG, "startRecording failed", e)
            record.release()
            audioRecord = null
            isRecording.set(false)
            return false
        }

        workerThread = Thread({
            val chunk = ShortArray(CHUNK_SAMPLES)
            val pcmList = ArrayList<ShortArray>(64)
            var totalSamples = 0
            val startMs = System.currentTimeMillis()
            var hitCap = false

            // Live pause-pipelining state (50ms chunks)
            var clauseStartChunkIdx = 0
            var clauseSpeechMs = 0
            var trailingSilenceMs = 0
            var clausesEmittedLocal = 0

            try {
                while (isRecording.get()) {
                    val read = record.read(chunk, 0, chunk.size)
                    if (read > 0) {
                        val copy = chunk.copyOf(read)
                        pcmList.add(copy)
                        totalSamples += read

                        var sumSq = 0.0
                        for (i in 0 until read) {
                            val v = copy[i] / 32768.0
                            sumSq += v * v
                        }
                        val rms = sqrt(sumSq / read).toFloat()
                        val normalized = (rms * 5.5f).coerceIn(0f, 1f)
                        val elapsed = System.currentTimeMillis() - startMs
                        onLevelUpdate(normalized, elapsed)

                        if (liveSplitEnabled) {
                            val chunkMs = (read * 1000) / SAMPLE_RATE
                            if (rms >= LIVE_SPEECH_RMS_THRESHOLD) {
                                clauseSpeechMs += chunkMs
                                trailingSilenceMs = 0
                            } else if (clauseSpeechMs > 0) {
                                trailingSilenceMs += chunkMs
                                if (clauseSpeechMs >= MIN_LIVE_CLAUSE_SPEECH_MS && trailingSilenceMs >= pauseSplitMs) {
                                    // Keep ~150ms of natural tail padding on the emitted clause
                                    val silenceChunks = (trailingSilenceMs / CHUNK_MS).coerceAtLeast(1)
                                    val keepTailChunks = 3 // ~150ms
                                    val trimBack = (silenceChunks - keepTailChunks).coerceAtLeast(0)
                                    val endChunkIdx = (pcmList.size - trimBack).coerceAtLeast(clauseStartChunkIdx + 1)

                                    val clauseFloats = sliceChunksToFloat(pcmList, clauseStartChunkIdx, endChunkIdx)
                                    if (clauseFloats.size >= (SAMPLE_RATE * MIN_VALID_DURATION_MS) / 1000L) {
                                        clausesEmittedLocal++
                                        emittedClauses = clausesEmittedLocal
                                        // Release already-emitted audio chunks immediately to keep long-hold RAM minimal
                                        pcmList.clear()
                                        clauseStartChunkIdx = 0
                                        clauseSpeechMs = 0
                                        trailingSilenceMs = 0
                                        runCatching { onClauseReady?.invoke(clauseFloats) }
                                    }
                                }
                            }
                        }

                        if (totalSamples >= maxSamples) {
                            hitCap = true
                            isRecording.set(false)
                            break
                        }
                    } else if (read < 0) {
                        Log.w(TAG, "AudioRecord.read returned $read")
                        break
                    }
                }
            } finally {
                runCatching { record.stop() }
                runCatching { record.release() }
                audioRecord = null

                // Only convert uncommitted tail samples when live clauses were already emitted
                val tailFloats = sliceChunksToFloat(pcmList, clauseStartChunkIdx, pcmList.size)
                capturedSamples = if (clausesEmittedLocal > 0 && clauseSpeechMs < 150) {
                    // Remaining tail is pure trailing silence after the last emitted clause
                    FloatArray(0)
                } else {
                    tailFloats
                }
                capturedDurationMs = (totalSamples * 1000L) / SAMPLE_RATE
                emittedClauses = clausesEmittedLocal

                if (hitCap) {
                    onMaxDurationReached()
                }
            }
        }, "NepTypeAudioCapture").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }

        return true
    }

    fun stop(): CaptureResult {
        isRecording.set(false)
        val t = workerThread
        workerThread = null
        if (t != null && t != Thread.currentThread()) {
            runCatching { t.join(1_500L) }
        }
        return CaptureResult(capturedSamples, capturedDurationMs, emittedClauses)
    }

    fun cancel() {
        isRecording.set(false)
        val t = workerThread
        workerThread = null
        if (t != null && t != Thread.currentThread()) {
            runCatching { t.join(1_000L) }
        }
        capturedSamples = FloatArray(0)
        capturedDurationMs = 0L
        emittedClauses = 0
    }

    val recording: Boolean get() = isRecording.get()

    private fun sliceChunksToFloat(chunks: List<ShortArray>, fromIdx: Int, toIdx: Int): FloatArray {
        val start = fromIdx.coerceIn(0, chunks.size)
        val end = toIdx.coerceIn(start, chunks.size)
        if (start >= end) return FloatArray(0)
        var total = 0
        for (i in start until end) {
            total += chunks[i].size
        }
        val floats = FloatArray(total)
        var offset = 0
        for (i in start until end) {
            val buf = chunks[i]
            for (s in buf) {
                floats[offset++] = s / 32768.0f
            }
        }
        return floats
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(source: Int, bufferSize: Int): AudioRecord? {
        return try {
            val rec = AudioRecord(source, SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT, bufferSize)
            if (rec.state == AudioRecord.STATE_INITIALIZED) rec else {
                rec.release()
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "AudioSource $source unavailable: ${e.message}")
            null
        }
    }

    companion object {
        private const val TAG = "NepTypeRecorder"
        const val SAMPLE_RATE = 16_000
        const val MIN_VALID_DURATION_MS = 250L
        private const val DEFAULT_MAX_DURATION_MS = 45_000L
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val CHUNK_SAMPLES = 800 // 50ms chunks for responsive level meter
        private const val CHUNK_MS = 50
        private const val LIVE_SPEECH_RMS_THRESHOLD = 0.018f
        private const val MIN_LIVE_CLAUSE_SPEECH_MS = 450
    }
}
