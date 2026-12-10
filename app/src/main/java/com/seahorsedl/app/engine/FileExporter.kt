package com.seahorsedl.app.engine

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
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
 *  - cache/downloads/<taskId>/            scratch space (kept on pause, wiped on cancel)
 *  - external files .../SeahorseDL/       default destination (no runtime permission needed)
 *  - user chosen SAF tree                 preferred destination when configured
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
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        val dir = File(base, "SeahorseDL")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * Moves a finished download into the destination chosen by the user (SAF) or into
     * the app's external media folder. Never deletes the source unless the copy worked.
     */
    suspend fun export(tempFile: File, preset: QualityPreset, title: String): ExportedFile {
        val mime = PresetMapper.mimeTypeFor(preset)
        val fileName = buildFileName(title, tempFile.extension.ifBlank { PresetMapper.extensionFor(preset) })
        val settings = settingsRepository.current()

        val treeUri = settings.downloadFolderUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (treeUri != null) {
            val copied = copyToSaf(treeUri, tempFile, fileName, mime)
            if (copied != null) {
                runCatching { tempFile.delete() }
                return copied
            }
        }

        return copyToLocal(tempFile, fileName, mime)
    }

    private fun copyToLocal(file: File, fileName: String, mime: String): ExportedFile {
        val destination = uniqueFile(localRoot(), fileName)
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
            runCatching { resolver.takePersistableUriPermission(treeUri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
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

    private fun buildFileName(title: String, extension: String): String {
        val cleaned = title
            .replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.')
            .take(120)
            .ifBlank { "SeahorseDL download" }
        return "$cleaned.$extension"
    }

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

    @Suppress("unused")
    private fun displayNameOf(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }
}
