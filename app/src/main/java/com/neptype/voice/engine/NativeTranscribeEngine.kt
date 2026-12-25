package com.neptype.voice.engine

data class NativeModelInfo(
    val arch: String,
    val variant: String,
    val backend: String,
    val maxAudioMs: Long,
    val loadMs: Float
)

data class NativeTranscribeResult(
    val statusCode: Int,
    val statusMessage: String,
    val text: String,
    val wasTruncated: Boolean,
    val melMs: Float,
    val encodeMs: Float,
    val decodeMs: Float
) {
    val isUsable: Boolean
        get() = statusCode == STATUS_OK ||
            statusCode == STATUS_OUTPUT_TRUNCATED ||
            statusCode == STATUS_OUTPUT_REPETITION

    val isAborted: Boolean
        get() = statusCode == STATUS_ABORTED

    companion object {
        const val STATUS_OK = 0
        const val STATUS_ABORTED = 13
        const val STATUS_INPUT_TOO_LONG = 17
        const val STATUS_OUTPUT_TRUNCATED = 18
        const val STATUS_OUTPUT_REPETITION = 19
    }
}

fun interface ModelOptimizeProgressListener {
    fun onProgress(doneBytes: Long, totalBytes: Long)
}

object NativeTranscribeEngine {
    const val ITN_DEFAULT = 0
    const val ITN_OFF = 1
    const val ITN_ON = 2

    init {
        System.loadLibrary("neptype_jni")
    }

    external fun nativeInitLogging()
    external fun nativeVersion(): String
    external fun nativeGetLastError(): String
    external fun nativeGetGpuInfo(): String
    external fun nativeSetPrimeCores(cores: IntArray)
    external fun nativeLoadModel(modelPath: String, threads: Int, useMmap: Boolean, backendMode: Int): Long
    external fun nativeGetModelInfo(handle: Long): NativeModelInfo?
    external fun nativeTranscribe(
        handle: Long,
        pcm: FloatArray,
        language: String,
        itnMode: Int
    ): NativeTranscribeResult
    external fun nativeRequestAbort(handle: Long)
    external fun nativeUnloadModel(handle: Long)

    // Native Cadence-Fast (Gemma-3-270M) Punctuation Restoration
    external fun nativeLoadPunctuator(modelPath: String, threads: Int): Long
    external fun nativeLoadPunctuatorFd(fd: Int, offset: Long, length: Long, threads: Int): Long
    external fun nativePunctuate(handle: Long, text: String, latinOnly: Boolean, sensitivity: Int): String
    external fun nativeUnloadPunctuator(handle: Long)

    // On-device Q8_0 -> Q4_0 GGUF optimizer (preserves all KV metadata)
    external fun nativeOptimizeModelQ4_0(
        srcPath: String,
        dstPath: String,
        threads: Int,
        listener: ModelOptimizeProgressListener?
    ): Boolean
}
