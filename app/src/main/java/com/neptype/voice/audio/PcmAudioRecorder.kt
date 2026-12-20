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
 */
class PcmAudioRecorder {

    data class CaptureResult(
        val pcm: FloatArray,
        val durationMs: Long
    )

    private val isRecording = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var capturedSamples: FloatArray = FloatArray(0)

    @Volatile
    private var capturedDurationMs: Long = 0L

    @SuppressLint("MissingPermission")
    fun start(
        maxDurationMs: Long = DEFAULT_MAX_DURATION_MS,
        onLevelUpdate: (rmsNormalized: Float, elapsedMs: Long) -> Unit,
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

        val maxSamples = ((maxDurationMs.coerceIn(5_000L, 120_000L) * SAMPLE_RATE) / 1000L).toInt()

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

                val floats = FloatArray(totalSamples)
                var offset = 0
                for (buf in pcmList) {
                    for (s in buf) {
                        floats[offset++] = s / 32768.0f
                    }
                }
                capturedSamples = floats
                capturedDurationMs = (totalSamples * 1000L) / SAMPLE_RATE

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
        return CaptureResult(capturedSamples, capturedDurationMs)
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
    }

    val recording: Boolean get() = isRecording.get()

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
    }
}
