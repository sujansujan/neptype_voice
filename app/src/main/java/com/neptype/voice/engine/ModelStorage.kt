package com.neptype.voice.engine

import android.content.Context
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
                compareByDescending<File> { it.name.equals(DEFAULT_MODEL_FILENAME, ignoreCase = true) }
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
     * Extracts the APK-bundled cadence-fast-q8_0.gguf once into app storage so native mmap()
     * works out of the box on fresh installs while still allowing users to import a newer model later.
     */
    @Synchronized
    fun ensureBundledPunctuatorExtracted(context: Context): File? {
        val existing = listInstalledPunctuators(context).firstOrNull()?.file
        if (existing != null) {
            return existing
        }
        val assetPath = "models/$DEFAULT_PUNCTUATOR_FILENAME"
        val dir = modelsDir(context)
        val target = File(dir, DEFAULT_PUNCTUATOR_FILENAME)
        if (target.exists() && target.length() > 1024L) {
            return target
        }

        val temp = File(dir, "$DEFAULT_PUNCTUATOR_FILENAME.extracting")
        if (temp.exists()) {
            temp.delete()
        }

        return runCatching {
            context.assets.open(assetPath).use { input ->
                FileOutputStream(temp).use { output ->
                    val buf = ByteArray(2 * 1024 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                    output.flush()
                }
            }
            if (target.exists()) target.delete()
            if (temp.renameTo(target)) target else {
                temp.delete()
                null
            }
        }.getOrElse {
            temp.delete()
            null
        }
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
