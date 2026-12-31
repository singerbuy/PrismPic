package com.jmcomic.android.download

import android.content.Context
import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.Settings
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.site.SiteRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Queue + resumable download workers + MediaStore publishing.
 *
 * Lifecycle: [enqueue] starts [DownloadService] (foreground, dataSync); the
 * service observes [jobs] and stops itself when every job is terminal.
 */
class DownloadManager(
    context: Context,
    private val http: HttpEngine,
    private val settings: Settings,
    private val registry: SiteRegistry,
) {

    private val appContext = context.applicationContext
    private val publisher = MediaPublisher(appContext)
    private val history = DownloadHistory(appContext)
    private val tempDir = File(appContext.cacheDir, "downloads").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val semaphore = Semaphore(6)

    private val map = LinkedHashMap<String, DownloadJob>()
    private val mutableJobs = MutableStateFlow<List<DownloadJob>>(emptyList())
    val jobs: StateFlow<List<DownloadJob>> = mutableJobs
    /** Sorted snapshot kept in sync with [map]; guarded by [map]'s monitor. */
    private var snapshot: List<DownloadJob> = emptyList()
    private var lastEmitAt = 0L

    private val mutableActive = MutableStateFlow(0)
    val active: StateFlow<Int> = mutableActive

    private val jobRefs = ConcurrentHashMap<String, Job>()
    private val lastProgress = ConcurrentHashMap<String, Long>()
    private val slotPool = DownloadSlotPool { settings.downloadThreads }

    init {
        history.load().forEach { map[it.id] = it }
        emit()
    }

    // -- queue -----------------------------------------------------------
    fun enqueue(requests: List<DownloadRequest>, startService: Boolean = true): List<DownloadJob> {
        if (requests.isEmpty()) return emptyList()
        val created = mutableListOf<DownloadJob>()
        synchronized(map) {
            val inFlightKeys = map.values
                .filter { !it.status.isTerminal }
                .map { it.key }
                .toMutableSet()
            requests.forEach { request ->
                if (request.url.isBlank()) return@forEach
                val probe = DownloadJob(
                    site = request.site,
                    siteName = request.siteName,
                    title = request.title,
                    url = request.url,
                    referer = request.referer,
                    relativeDir = request.relativeDir,
                    fileName = request.fileName,
                    mime = request.mime,
                    kind = request.kind,
                    expectedSize = request.sizeBytes,
                )
                if (probe.key in inFlightKeys) return@forEach
                inFlightKeys.add(probe.key)
                map[probe.id] = probe
                created.add(probe)
            }
        }
        if (created.isEmpty()) return emptyList()
        emit()
        if (startService) DownloadService.start(appContext)
        created.forEach { job ->
            val ref = scope.launch {
                semaphore.withPermit {
                    slotPool.acquire()
                    mutableActive.value = slotPool.active()
                    try {
                        runJob(job)
                    } finally {
                        mutableActive.value = slotPool.release()
                        jobRefs.remove(job.id)
                        if (slotPool.active() == 0) DownloadService.stopIfIdle(appContext)
                    }
                }
            }
            jobRefs[job.id] = ref
        }
        return created
    }

    fun cancel(id: String) {
        val current = synchronized(map) { map[id] } ?: return
        if (current.status.isTerminal) return
        jobRefs[id]?.cancel()
        update(id) {
            it.copy(status = DownloadStatus.CANCELLED, finishedAt = System.currentTimeMillis())
        }
        File(tempDir, "$id.part").delete()
    }

    fun cancelAll() {
        jobRefs.keys.toList().forEach { cancel(it) }
    }

    fun retry(id: String) {
        val job = synchronized(map) { map[id] } ?: return
        if (!job.status.isTerminal) return
        val reset = job.copy(
            status = DownloadStatus.QUEUED,
            bytes = 0,
            total = 0,
            speed = 0,
            error = "",
            savedUri = "",
            savedPath = "",
            finishedAt = 0,
            createdAt = System.currentTimeMillis(),
        )
        synchronized(map) { map[id] = reset }
        emit()
        DownloadService.start(appContext)
        val ref = scope.launch {
            semaphore.withPermit {
                slotPool.acquire()
                mutableActive.value = slotPool.active()
                try {
                    runJob(reset)
                } finally {
                    mutableActive.value = slotPool.release()
                    jobRefs.remove(id)
                    if (slotPool.active() == 0) DownloadService.stopIfIdle(appContext)
                }
            }
        }
        jobRefs[id] = ref
    }

    fun clearFinished() {
        synchronized(map) {
            val iterator = map.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value.status.isTerminal) iterator.remove()
            }
        }
        history.clear()
        emit()
    }

    fun remove(id: String) {
        cancel(id)
        synchronized(map) { map.remove(id) }
        emit()
    }

    fun open(context: Context, job: DownloadJob) {
        when {
            job.savedUri.startsWith("content:") -> publisher.openUri(context, job.savedUri, job.mime)
            job.savedPath.isNotBlank() -> publisher.openPath(context, job.savedPath, job.mime)
        }
    }

    // -- worker ----------------------------------------------------------
    private suspend fun runJob(job: DownloadJob) {
        if (!settings.overwriteExisting && publisher.exists(
                relativeDir = job.relativeDir,
                fileName = job.fileName,
                kind = job.kind,
                useMediaStore = settings.useMediaStore,
            )
        ) {
            update(job.id) {
                it.copy(
                    status = DownloadStatus.SKIPPED,
                    finishedAt = System.currentTimeMillis(),
                )
            }
            synchronized(map) { map[job.id] }?.let { history.record(it) }
            return
        }
        update(job.id) {
            it.copy(status = DownloadStatus.RUNNING, error = "", finishedAt = 0)
        }
        val temp = File(tempDir, "${job.id}.part")
        try {
            val headers = registry.get(job.site)?.mediaHeaders().orEmpty()
            val written = http.download(
                siteId = job.site,
                url = job.url,
                destination = temp,
                referer = job.referer,
                headers = headers,
                resume = true,
            ) { done, total ->
                val now = System.currentTimeMillis()
                val last = lastProgress[job.id] ?: 0L
                if (now - last > 180 || done == total) {
                    lastProgress[job.id] = now
                    update(job.id) {
                        it.copy(
                            bytes = done,
                            total = if (total > 0) total else it.total,
                            speed = if (total > 0 && done >= total) 0 else it.speed,
                        )
                    }
                }
            }
            if (written <= 0 || !temp.exists() || temp.length() == 0L) {
                throw IllegalStateException("下载内容为空")
            }
            val published = publisher.publish(
                temp = temp,
                relativeDir = job.relativeDir,
                fileName = job.fileName,
                mime = job.mime,
                kind = job.kind,
                useMediaStore = settings.useMediaStore,
                overwrite = settings.overwriteExisting,
            )
            if (published.skipped) {
                update(job.id) {
                    it.copy(
                        status = DownloadStatus.SKIPPED,
                        savedUri = published.uri,
                        savedPath = published.path,
                        bytes = temp.length(),
                        total = temp.length(),
                        finishedAt = System.currentTimeMillis(),
                        speed = 0,
                    )
                }
            } else {
                update(job.id) {
                    it.copy(
                        status = DownloadStatus.COMPLETED,
                        savedUri = published.uri,
                        savedPath = published.path,
                        bytes = maxOf(it.bytes, temp.length()),
                        total = maxOf(it.total, temp.length()),
                        finishedAt = System.currentTimeMillis(),
                        speed = 0,
                    )
                }
            }
            temp.delete()
            synchronized(map) { map[job.id] }?.let { history.record(it) }
        } catch (cancel: CancellationException) {
            temp.delete()
            update(job.id) {
                it.copy(
                    status = DownloadStatus.CANCELLED,
                    finishedAt = System.currentTimeMillis(),
                    speed = 0,
                )
            }
            throw cancel
        } catch (error: Exception) {
            Logx.w("Download", "job ${job.id} failed: ${error.message}")
            update(job.id) {
                it.copy(
                    status = DownloadStatus.FAILED,
                    error = error.message.orEmpty().take(220),
                    speed = 0,
                    finishedAt = System.currentTimeMillis(),
                )
            }
            synchronized(map) { map[job.id] }?.let { history.record(it) }
        } finally {
            // Also covers cancelled/failed jobs so the throttle map never grows
            // with every retry.
            lastProgress.remove(job.id)
        }
    }

    // -- state -----------------------------------------------------------
    private fun update(id: String, transform: (DownloadJob) -> DownloadJob) {
        val now = System.currentTimeMillis()
        synchronized(map) {
            val current = map[id] ?: return
            val next = transform(current)
            if (next == current) return
            map[id] = next
            snapshot = DownloadSnapshot.upsert(snapshot, next)
            if (DownloadEmitPolicy.shouldEmit(current.status, next.status, now - lastEmitAt)) {
                lastEmitAt = now
                mutableJobs.value = snapshot
            }
        }
    }

    private fun emit() {
        synchronized(map) {
            snapshot = DownloadSnapshot.sorted(map.values)
            lastEmitAt = System.currentTimeMillis()
            mutableJobs.value = snapshot
        }
    }

    fun stats(): Pair<Int, Int> {
        val snapshot = mutableJobs.value
        return snapshot.count { !it.status.isTerminal } to snapshot.count { it.status == DownloadStatus.COMPLETED }
    }

    fun shutdown() {
        scope.coroutineContext[Job]?.cancel()
    }

    companion object {
        fun preview(job: DownloadJob): String = when (job.status) {
            DownloadStatus.QUEUED -> "排队中"
            DownloadStatus.RUNNING -> "下载中"
            DownloadStatus.COMPLETED -> "已完成"
            DownloadStatus.FAILED -> "失败"
            DownloadStatus.CANCELLED -> "已取消"
            DownloadStatus.SKIPPED -> "已跳过"
        }

        fun kindLabel(kind: MediaKind): String =
            if (kind == MediaKind.VIDEO) "视频" else "图片"
    }
}
