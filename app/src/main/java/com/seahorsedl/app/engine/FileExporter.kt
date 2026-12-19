package com.seahorsedl.app.engine

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.documentfile.provider.DocumentFile
import com.seahorsedl.app.data.datastore.SettingsRepository
import com.seahorsedl.app.data.model.QualityPreset
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

data class ExportedFile(
    val filePath: String?,
    val contentUri: String?,
    val mimeType: String,
    val sizeBytes: Long
)

/**
 * Owns the on-disk layout:
 *  - cache/downloads/<taskId>/                  scratch space (kept on pause)
 *  - Download/SeahorseDL/                       public destination (MediaStore on 29+)
 *  - user chosen SAF tree                       preferred destination when configured
 *
 * The finished file is written to exactly one destination. There is no second
 * app-private media copy and no duplicate MediaStore row.
 */
@Singleton
class FileExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository
) {

    fun tempDir(taskId: String): File {
        val dir = File(File(context.cacheDir, "downloads"), taskId)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun clearTemp(taskId: String) {
        runCatching { tempDir(taskId).deleteRecursively() }
    }

    fun localRoot(): File {
        val publicDownloads = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS
        )
        val dir = File(publicDownloads, "SeahorseDL")
        if (!dir.exists()) dir.mkdirs()
        if (dir.canWrite()) return dir
        val fallback = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
        val appDir = File(fallback, "SeahorseDL")
        if (!appDir.exists()) appDir.mkdirs()
        return appDir
    }

    suspend fun export(
        tempFile: File,
        preset: QualityPreset,
        title: String,
        deterministicName: String? = null
    ): ExportedFile {
        val mime = when (tempFile.extension.lowercase()) {
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            else -> PresetMapper.mimeTypeFor(preset)
        }
        val fileName = deterministicName?.let { sanitizeFileName(it, tempFile.extension) }
            ?: buildFileName(title, tempFile.extension.ifBlank { PresetMapper.extensionFor(preset) })
        val settings = settingsRepository.current()

        val treeUri = settings.downloadFolderUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (treeUri != null) {
            val copied = copyToSaf(treeUri, tempFile, fileName, mime)
            if (copied != null) {
                runCatching { tempFile.delete() }
                return copied
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            copyToMediaStore(tempFile, fileName, mime)?.let { exported ->
                runCatching { tempFile.delete() }
                return exported
            }
        }

        return copyToLocal(tempFile, fileName, mime)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun copyToMediaStore(file: File, fileName: String, mime: String): ExportedFile? {
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOWNLOADS}/SeahorseDL"
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: run {
                resolver.delete(uri, null, null)
                return null
            }
            val done = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
            val size = runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            }.getOrNull()?.takeIf { it > 0L } ?: file.length()
            ExportedFile(
                filePath = null,
                contentUri = uri.toString(),
                mimeType = mime,
                sizeBytes = size
            )
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    private fun copyToLocal(file: File, fileName: String, mime: String): ExportedFile {
        val root = localRoot()
        val destination = uniqueFile(root, fileName)
        try {
            file.copyTo(destination, overwrite = true)
        } catch (e: IOException) {
            // Keep the scratch copy rather than losing the download.
            return ExportedFile(
                filePath = file.absolutePath,
                contentUri = null,
                mimeType = mime,
                sizeBytes = file.length()
            )
        }
        runCatching { file.delete() }
        if (root.absolutePath.startsWith(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    .absolutePath
            )
        ) {
            runCatching {
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(destination.absolutePath),
                    arrayOf(mime),
                    null
                )
            }
        }
        return ExportedFile(
            filePath = destination.absolutePath,
            contentUri = null,
            mimeType = mime,
            sizeBytes = destination.length()
        )
    }

    private fun copyToSaf(treeUri: Uri, file: File, fileName: String, mime: String): ExportedFile? {
        return try {
            val resolver = context.contentResolver
            runCatching {
                resolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val tree = DocumentFile.fromTreeUri(context, treeUri) ?: return null
            if (!tree.canWrite()) return null
            val target = tree.createFile(mime, fileName) ?: return null
            resolver.openOutputStream(target.uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: return null
            val size = target.length().takeIf { it > 0L } ?: file.length()
            ExportedFile(
                filePath = null,
                contentUri = target.uri.toString(),
                mimeType = mime,
                sizeBytes = size
            )
        } catch (t: Throwable) {
            null
        }
    }

    private fun sanitizeFileName(name: String, fallbackExtension: String): String {
        val dot = name.lastIndexOf('.')
        val rawStem = if (dot > 0) name.substring(0, dot) else name
        val rawExt = if (dot > 0) name.substring(dot + 1) else fallbackExtension
        val stem = rawStem
            .replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.')
            .take(120)
            .ifBlank { "SeahorseDL download" }
        val ext = rawExt.ifBlank { fallbackExtension }.take(8)
        return "$stem.$ext"
    }

    private fun buildFileName(title: String, extension: String): String =
        sanitizeFileName("$title.$extension", extension)

    private fun uniqueFile(dir: File, fileName: String): File {
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var candidate = File(dir, fileName)
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "$stem ($index)$ext")
            index++
        }
        return candidate
    }
}
