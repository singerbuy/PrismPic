package com.jmcomic.android.download

import android.content.Context
import com.jmcomic.android.core.Logx
import com.jmcomic.android.data.model.MediaKind
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Persisted download history (max 300 entries, newest last like the desktop). */
class DownloadHistory(context: Context) {

    private val file = File(context.filesDir, "downloads_history.json")
    private val lock = Any()

    fun load(): List<DownloadJob> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText(Charsets.UTF_8))
            val result = mutableListOf<DownloadJob>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                result.add(
                    DownloadJob(
                        id = item.optString("id"),
                        site = item.optString("site"),
                        siteName = item.optString("site_name"),
                        title = item.optString("title"),
                        url = item.optString("url"),
                        referer = item.optString("referer"),
                        relativeDir = item.optString("relative_dir"),
                        fileName = item.optString("file_name"),
                        mime = item.optString("mime"),
                        kind = runCatching {
                            MediaKind.valueOf(item.optString("kind"))
                        }.getOrDefault(MediaKind.IMAGE),
                        status = runCatching {
                            DownloadStatus.valueOf(item.optString("status"))
                        }.getOrDefault(DownloadStatus.COMPLETED),
                        bytes = item.optLong("bytes"),
                        total = item.optLong("total"),
                        savedUri = item.optString("uri"),
                        savedPath = item.optString("path"),
                        createdAt = item.optLong("created_at"),
                        finishedAt = item.optLong("finished_at"),
                    )
                )
            }
            result
        }.getOrElse {
            Logx.w("History", "load failed", it)
            emptyList()
        }
    }

    fun record(job: DownloadJob) {
        if (!job.status.isTerminal) return
        synchronized(lock) {
            val current = load().filter { it.id != job.id }.toMutableList()
            current.add(job)
            val trimmed = current.takeLast(300)
            runCatching {
                val array = JSONArray()
                trimmed.forEach { entry ->
                    array.put(
                        JSONObject().apply {
                            put("id", entry.id)
                            put("site", entry.site)
                            put("site_name", entry.siteName)
                            put("title", entry.title)
                            put("url", entry.url)
                            put("referer", entry.referer)
                            put("relative_dir", entry.relativeDir)
                            put("file_name", entry.fileName)
                            put("mime", entry.mime)
                            put("kind", entry.kind.name)
                            put("status", entry.status.name)
                            put("bytes", entry.bytes)
                            put("total", entry.total)
                            put("uri", entry.savedUri)
                            put("path", entry.savedPath)
                            put("created_at", entry.createdAt)
                            put("finished_at", entry.finishedAt)
                        }
                    )
                }
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(array.toString(), Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(array.toString(), Charsets.UTF_8)
                    tmp.delete()
                }
            }.onFailure { Logx.w("History", "save failed", it) }
        }
    }

    fun clear() {
        synchronized(lock) {
            runCatching { file.delete() }
        }
    }
}
