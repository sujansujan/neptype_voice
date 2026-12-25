package com.neptype.voice.engine

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class LocalModelFile(
    val file: File,
    val name: String,
    val sizeBytes: Long
)

object ModelStorage {
    const val DEFAULT_MODEL_FILENAME = "indic-transcribe-flex-Q8_0.gguf"
    const val DEFAULT_PUNCTUATOR_FILENAME = "cadence-fast-q8_0.gguf"
    const val BUNDLED_PUNCTUATOR_ASSET = "models/$DEFAULT_PUNCTUATOR_FILENAME"
    const val BUNDLED_PUNCTUATOR_URI = "asset://$BUNDLED_PUNCTUATOR_ASSET"

    private fun isPunctuatorFile(name: String): Boolean =
        name.contains("cadence", ignoreCase = true) || name.contains("punct", ignoreCase = true)

    fun modelsDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(base, "models")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun adbPushTargetPath(context: Context): String {
        return File(modelsDir(context), DEFAULT_MODEL_FILENAME).absolutePath
    }

    fun listInstalledModels(context: Context): List<LocalModelFile> {
        val searchDirs = listOfNotNull(
            modelsDir(context),
            context.getExternalFilesDir(null),
            File(context.filesDir, "models")
        ).distinctBy { it.absolutePath }

        val files = searchDirs.flatMap { dir ->
            dir.listFiles { f ->
                f.isFile && f.name.endsWith(".gguf", ignoreCase = true) && !isPunctuatorFile(f.name) && f.length() > 1024L && f.canRead()
            }?.toList().orEmpty()
        }.distinctBy { it.absolutePath }

        return files
            .sortedWith(
                compareByDescending<File> { it.name.contains("q4_0", ignoreCase = true) }
                    .thenByDescending { it.name.equals(DEFAULT_MODEL_FILENAME, ignoreCase = true) }
                    .thenByDescending { it.lastModified() }
            )
            .map { LocalModelFile(it, it.name, it.length()) }
    }

    fun findBestAvailableModel(context: Context, configuredPath: String): File? {
        if (configuredPath.isNotBlank()) {
            val f = File(configuredPath)
            if (f.exists() && f.isFile && f.canRead() && !isPunctuatorFile(f.name) && f.length() > 1024L) {
                return f
            }
        }
        return listInstalledModels(context).firstOrNull()?.file
    }

    fun listInstalledPunctuators(context: Context): List<LocalModelFile> {
        val searchDirs = listOfNotNull(
            modelsDir(context),
            context.getExternalFilesDir(null),
            File(context.filesDir, "models")
        ).distinctBy { it.absolutePath }

        val files = searchDirs.flatMap { dir ->
            dir.listFiles { f ->
                f.isFile && f.name.endsWith(".gguf", ignoreCase = true) && isPunctuatorFile(f.name) && f.length() > 1024L && f.canRead()
            }?.toList().orEmpty()
        }.distinctBy { it.absolutePath }

        return files
            .sortedWith(
                compareByDescending<File> { it.name.equals(DEFAULT_PUNCTUATOR_FILENAME, ignoreCase = true) }
                    .thenByDescending { it.lastModified() }
            )
            .map { LocalModelFile(it, it.name, it.length()) }
    }

    fun findBestAvailablePunctuator(context: Context, configuredPath: String): File? {
        if (configuredPath.isNotBlank()) {
            val f = File(configuredPath)
            if (f.exists() && f.isFile && f.canRead() && f.length() > 1024L) {
                return f
            }
        }
        return listInstalledPunctuators(context).firstOrNull()?.file
    }

    /**
     * Opens the APK-bundled Cadence-Fast GGUF as a zero-copy AssetFileDescriptor (uncompressed
     * in APK via noCompress += "gguf"), avoiding 282 MB of duplicate disk extraction.
     */
    fun openBundledPunctuatorAssetFd(context: Context): AssetFileDescriptor? {
        return runCatching { context.assets.openFd(BUNDLED_PUNCTUATOR_ASSET) }.getOrNull()
    }

    fun bundledPunctuatorSizeBytes(context: Context): Long {
        return runCatching {
            context.assets.openFd(BUNDLED_PUNCTUATOR_ASSET).use { it.declaredLength }
        }.getOrDefault(-1L)
    }

    /**
     * Deletes any legacy auto-extracted copy of cadence-fast-q8_0.gguf when its byte size
     * matches the APK asset (reclaiming 282 MB immediately on upgrade while never touching
     * user-imported custom punctuators).
     */
    fun cleanupLegacyExtractedPunctuator(context: Context): Boolean {
        val assetLen = bundledPunctuatorSizeBytes(context)
        if (assetLen <= 0L) return false
        val legacyFile = File(modelsDir(context), DEFAULT_PUNCTUATOR_FILENAME)
        if (legacyFile.exists() && legacyFile.isFile && legacyFile.length() == assetLen) {
            return runCatching { legacyFile.delete() }.getOrDefault(false)
        }
        return false
    }

    fun canOptimizeToQ4_0(file: File): Boolean {
        return file.exists() &&
            file.isFile &&
            file.length() > 900L * 1024L * 1024L &&
            !file.name.contains("q4", ignoreCase = true)
    }

    fun buildOptimizedQ4TargetFile(srcFile: File): File {
        val base = srcFile.name
        val dstName = when {
            base.contains("Q8_0", ignoreCase = true) ->
                base.replace(Regex("Q8_0", RegexOption.IGNORE_CASE), "Q4_0")
            base.endsWith(".gguf", ignoreCase = true) ->
                base.dropLast(5) + "-Q4_0.gguf"
            else -> "$base-Q4_0.gguf"
        }
        return File(srcFile.parentFile ?: srcFile.absoluteFile.parentFile, dstName)
    }

    suspend fun importModelFromUri(
        context: Context,
        uri: Uri,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var displayName = DEFAULT_MODEL_FILENAME
        var totalBytes = -1L

        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) {
                        val queried = cursor.getString(nameIdx)
                        if (!queried.isNullOrBlank()) {
                            displayName = queried.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                        }
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        totalBytes = cursor.getLong(sizeIdx)
                    }
                }
            }

        if (!displayName.endsWith(".gguf", ignoreCase = true)) {
            displayName = "$displayName.gguf"
        }

        val dir = modelsDir(context)
        val target = File(dir, displayName)
        // Write to a temporary file and atomically rename so an active mmap is never mutated in place.
        val tempFile = File(dir, "$displayName.importing")
        if (tempFile.exists()) {
            tempFile.delete()
        }

        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output ->
                val buffer = ByteArray(1024 * 1024) // 1 MiB chunks for fast 1.4 GB copy
                var copied = 0L
                var lastReport = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    copied += read
                    if (copied - lastReport >= 4L * 1024L * 1024L || (totalBytes > 0 && copied >= totalBytes)) {
                        lastReport = copied
                        onProgress(copied, totalBytes)
                    }
                }
                output.flush()
                onProgress(copied, if (totalBytes > 0) totalBytes else copied)
            }
        } ?: error("Unable to open selected file")

        if (target.exists()) {
            target.delete()
        }
        if (!tempFile.renameTo(target)) {
            tempFile.delete()
            error("Failed to finalize model file")
        }
        target
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) {
            String.format("%.2f GB", mb / 1024.0)
        } else {
            String.format("%.1f MB", mb)
        }
    }
}
