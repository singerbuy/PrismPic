package com.jmcomic.android.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.MediaKind
import java.io.File

/**
 * Publishes finished downloads on API 29+.
 *
 * Default target is MediaStore (Pictures/JMComic/... for images,
 * Movies/JMComic/... for video) so files survive app uninstall and show up in
 * the gallery; the alternative is the app-specific external directory.
 */
class MediaPublisher(private val context: Context) {

    data class Published(val uri: String, val path: String, val skipped: Boolean)

    fun exists(
        relativeDir: String,
        fileName: String,
        kind: MediaKind,
        useMediaStore: Boolean,
    ): Boolean {
        return if (useMediaStore) {
            val collection = if (kind == MediaKind.VIDEO) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val base = if (kind == MediaKind.VIDEO) {
                Environment.DIRECTORY_MOVIES
            } else {
                Environment.DIRECTORY_PICTURES
            }
            val dir = buildRelativeDir(relativeDir)
            val relativePath = "$base/JMComic${if (dir.isBlank()) "" else "/$dir"}"
            findExisting(collection, relativePath, fileName) != null
        } else {
            val base = if (kind == MediaKind.VIDEO) {
                Environment.DIRECTORY_MOVIES
            } else {
                Environment.DIRECTORY_PICTURES
            }
            val root = context.getExternalFilesDir(base) ?: context.filesDir
            File(File(root, "JMComic/" + buildRelativeDir(relativeDir)), fileName).exists()
        }
    }

    fun publish(
        temp: File,
        relativeDir: String,
        fileName: String,
        mime: String,
        kind: MediaKind,
        useMediaStore: Boolean,
        overwrite: Boolean,
    ): Published {
        return if (useMediaStore) {
            publishToMediaStore(temp, relativeDir, fileName, mime, kind, overwrite)
        } else {
            publishToAppDir(temp, relativeDir, fileName, kind, overwrite)
        }
    }

    private fun publishToMediaStore(
        temp: File,
        relativeDir: String,
        fileName: String,
        mime: String,
        kind: MediaKind,
        overwrite: Boolean,
    ): Published {
        val collection = if (kind == MediaKind.VIDEO) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val base = if (kind == MediaKind.VIDEO) {
            Environment.DIRECTORY_MOVIES
        } else {
            Environment.DIRECTORY_PICTURES
        }
        val dir = buildRelativeDir(relativeDir)
        val relativePath = "$base/JMComic${if (dir.isBlank()) "" else "/$dir"}"
        val resolver = context.contentResolver
        val existing = findExisting(collection, relativePath, fileName)
        if (existing != null && !overwrite) {
            return Published(existing.toString(), "", skipped = true)
        }
        if (existing != null) {
            runCatching { resolver.delete(existing, null, null) }
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: throw IllegalStateException("无法创建媒体条目")
        try {
            resolver.openOutputStream(uri)?.use { output ->
                temp.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IllegalStateException("无法写入媒体条目")
            val clear = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, clear, null, null)
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
        return Published(uri.toString(), relativePath, skipped = false)
    }

    private fun publishToAppDir(
        temp: File,
        relativeDir: String,
        fileName: String,
        kind: MediaKind,
        overwrite: Boolean,
    ): Published {
        val base = if (kind == MediaKind.VIDEO) {
            Environment.DIRECTORY_MOVIES
        } else {
            Environment.DIRECTORY_PICTURES
        }
        val root = context.getExternalFilesDir(base) ?: context.filesDir
        val dir = File(root, "JMComic/" + buildRelativeDir(relativeDir))
        dir.mkdirs()
        val target = File(dir, fileName)
        if (target.exists() && target.length() > 0 && !overwrite) {
            return Published(fileUri(target), target.absolutePath, skipped = true)
        }
        val tmp = File(dir, "$fileName.part")
        temp.inputStream().use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            throw IllegalStateException("无法重命名下载文件")
        }
        return Published(fileUri(target), target.absolutePath, skipped = false)
    }

    private fun buildRelativeDir(raw: String): String =
        raw.split('/')
            .map { TextUtils.safeName(it, 48, "") }
            .filter { it.isNotBlank() }
            .joinToString("/")

    private fun findExisting(collection: Uri, relativePath: String, fileName: String): Uri? {
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH)
        // Narrow by folder first: a DISPLAY_NAME-only query scans every image in
        // the collection. LIKE covers stored paths with or without a trailing slash.
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND " + MediaLikePattern.SELECTION
        return context.contentResolver.query(
            collection,
            projection,
            selection,
            arrayOf(fileName, MediaLikePattern.prefix(relativePath)),
            null,
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
            val pathColumn = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
            while (cursor.moveToNext()) {
                val path = if (pathColumn >= 0) cursor.getString(pathColumn) else null
                if (MediaStorePathMatcher.matches(relativePath, path)) {
                    return Uri.withAppendedPath(collection, cursor.getLong(idColumn).toString())
                }
            }
            null
        }
    }

    /** Best-effort open intent for a published item. */
    fun openUri(context: Context, uri: String, mime: String) {
        runCatching {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(uri), mime)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure { Logx.w("Download", "open failed", it) }
    }

    fun openPath(context: Context, path: String, mime: String) {
        if (path.isBlank()) return
        openUri(context, fileUri(File(path)), mime)
    }

    private fun fileUri(file: File): String =
        runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.files",
                file,
            ).toString()
        }.getOrElse { Uri.fromFile(file).toString() }

    companion object {
        fun mediaStoreAvailable(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    }
}

/** Escaped SQL LIKE prefix so folder names containing `_`, `%` or `\` never widen the scan. */
internal object MediaLikePattern {
    val ESCAPE = "\\"
    val SELECTION = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? ESCAPE '\\'"

    fun prefix(relativePath: String): String =
        relativePath.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
}
