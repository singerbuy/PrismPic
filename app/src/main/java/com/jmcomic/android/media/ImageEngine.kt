package com.jmcomic.android.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.SystemClock
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import com.jmcomic.android.core.AtomicFiles
import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.net.JmCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Image/video-frame pipeline: memory + disk caches, request dedupe, EXIF
 * rotation, JM strip descrambling and video poster extraction.
 */
class ImageEngine(
    private val context: Context,
    private val http: HttpEngine,
    private val settings: Settings,
    private val headerProvider: (String) -> Map<String, String>,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Semaphore(6)

    private val cacheBudgets = CacheBudget.forDevice(Runtime.getRuntime().maxMemory())

    private val thumbCache = object : LruCache<String, Bitmap>(cacheBudgets.first) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val originalCache = object : LruCache<String, Bitmap>(cacheBudgets.second) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()
    private val thumbDir = File(context.cacheDir, "thumbs").apply { mkdirs() }
    private val mediaDir = File(context.cacheDir, "media").apply { mkdirs() }

    @Volatile
    private var lastTrim = 0L
    private val bytesSinceTrim = java.util.concurrent.atomic.AtomicLong(0L)

    // -- thumbnails ------------------------------------------------------
    fun loadThumb(
        siteId: String,
        item: MediaItem,
        targetPx: Int,
        isActive: () -> Boolean,
        onLoaded: (Bitmap?) -> Unit,
    ): Job? {
        val bucket = bucketFor(targetPx)
        val url = item.thumbUrl.ifBlank { item.url }
        if (url.isBlank()) {
            onLoaded(null)
            return null
        }
        val key = "thumb|$url|$bucket"
        thumbCache.get(key)?.let {
            onLoaded(it)
            return null
        }
        return scope.launch {
            val bitmap = runCatching {
                gate.withPermit {
                    loadDedup(key) { loadThumbInternal(siteId, item, url, bucket) }
                }
            }.getOrNull()
            withContext(Dispatchers.Main) {
                if (isActive()) onLoaded(bitmap)
            }
        }
    }

    private suspend fun loadThumbInternal(
        siteId: String,
        item: MediaItem,
        url: String,
        bucket: Int,
    ): Bitmap? {
        val file = thumbFile(url, bucket)
        readThumb(file)?.let { bitmap ->
            thumbCache.put("thumb|$url|$bucket", bitmap)
            return bitmap
        }
        var bitmap = when {
            item.needsFrame -> videoFrame(siteId, item, bucket)
            else -> {
                // JM pages have no separate thumbnail endpoint: keep the bytes so
                // opening the viewer reuses the same download.
                val bytes = mediaBytes(
                    siteId,
                    url,
                    item.ext,
                    cacheToDisk = item.descramble != null,
                    referer = item.pageUrl,
                )
                if (bytes == null) null else decode(bytes, bucket, item)
            }
        }
        if (bitmap == null) {
            // Some sites (e.g. Gelbooru) only generate a medium sample for
            // large posts; smaller ones return 404 for the derived sample URL.
            // Try the low-res thumbnail first, then the original file. This
            // also covers AVIF previews that cannot be decoded on API 29/30.
            val fallbacks = linkedSetOf(item.fallbackUrl, item.previewUrl, item.sampleUrl, item.url)
                .filter { it.isNotBlank() && it != url }
            for (candidate in fallbacks) {
                val bytes = mediaBytes(
                    siteId,
                    candidate,
                    item.ext,
                    cacheToDisk = false,
                    referer = item.pageUrl,
                )
                bitmap = bytes?.let { decode(it, bucket, item) }
                if (bitmap != null) break
            }
        }
        val decoded = bitmap ?: return null
        val scaled = scaleToBucket(decoded, bucket)
        thumbCache.put("thumb|$url|$bucket", scaled)
        writeThumb(file, scaled)
        trimIfNeeded()
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    // -- originals (viewer) ----------------------------------------------
    fun cachedOriginal(siteId: String, item: MediaItem): Bitmap? =
        originalCache.get("orig|$siteId|${item.url}")

    /**
     * Decode the original file at full resolution (no sample-size / resize).
     * A sampled decode is only used as an OOM fallback so the app cannot crash
     * on extreme scans; the normal path never compresses the image.
     */
    data class LoadedImage(val bitmap: Bitmap, val fallback: Boolean)

    suspend fun loadOriginal(siteId: String, item: MediaItem): Bitmap =
        loadOriginalImage(siteId, item).bitmap

    /**
     * Like [loadOriginal] but also reports whether the returned bitmap is only a
     * preview/thumbnail fallback, so the viewer can retry the original later.
     */
    suspend fun loadOriginalImage(siteId: String, item: MediaItem): LoadedImage {
        val key = "orig|$siteId|${item.url}"
        originalCache.get(key)?.let { return LoadedImage(it, false) }
        val bitmap = withContext(Dispatchers.IO) {
            gate.withPermit {
                loadDedup("full|$key") {
                        val bytes = if (siteId == "animepictures") {
                            withTimeoutOrNull(8_000) {
                                mediaBytes(
                                    siteId,
                                    item.url,
                                    item.ext,
                                    cacheToDisk = true,
                                    referer = item.pageUrl,
                                )
                            }
                        } else {
                            mediaBytes(
                                siteId,
                                item.url,
                                item.ext,
                                cacheToDisk = true,
                                referer = item.pageUrl,
                            )
                        }
                        if (bytes == null) {
                            // Anime-Pictures serves originals through a Cloudflare
                            // endpoint that can hang/403 outside a verified WebView.
                            // Fall back to its large preview so the viewer is not blank.
                            val fallback = if (siteId == "animepictures") {
                                item.sampleUrl.takeIf { it.isNotBlank() && it != item.url }
                            } else {
                                null
                            }
                            val fallbackBytes = fallback?.let {
                                withTimeoutOrNull(8_000) {
                                    mediaBytes(siteId, it, item.ext, cacheToDisk = false, referer = item.pageUrl)
                                }
                            }
                            val fallbackBitmap = fallbackBytes?.let {
                                decodeFull(it, item) ?: decodeLarge(it, item) ?: decode(it, 2048, item)
                            } ?: originalCache.get(key)
                                ?: thumbCache.get("thumb|${item.thumbUrl}|${bucketFor(720)}")
                            if (fallbackBitmap != null) {
                                Logx.w("Image", "original failed; using large preview site=$siteId url=${item.url}")
                            }
                            fallbackBitmap
                        } else {
                        // Show high-resolution originals at native resolution;
                        // only fall back to bounded sampling when memory forbids it.
                        val decoded = decodeFull(bytes, item) ?: decodeLarge(bytes, item)
                        if (decoded != null) {
                            originalCache.put(key, decoded)
                            decoded
                        } else {
                            // Unsupported codec (e.g. AVIF on API 29): keep the preview.
                            thumbCache.get("thumb|${item.thumbUrl}|${bucketFor(720)}")
                        }
                    }
                }
            }
        } ?: throw com.jmcomic.android.core.NetworkException("图片加载失败")
        return LoadedImage(bitmap, originalCache.get(key) == null)
    }

    // -- bytes -----------------------------------------------------------
    private suspend fun mediaBytes(
        siteId: String,
        url: String,
        ext: String,
        cacheToDisk: Boolean,
        referer: String = "",
    ): ByteArray? {
        if (cacheToDisk) {
            val file = mediaFile(siteId, url, ext)
            val length = if (file.exists()) file.length() else 0L
            if (MediaReadPolicy.shouldDropOversized(length)) {
                // Stale/oversized cache entry: drop it and re-fetch through the
                // bounded network path instead of reading it all into memory.
                runCatching { file.delete() }
            } else if (MediaReadPolicy.shouldReadDisk(length)) {
                runCatching { file.setLastModified(System.currentTimeMillis()) }
                return runCatching { file.readBytes() }.getOrNull()
            }
            val downloaded = fetchBytes(siteId, url, referer) ?: return null
            if (downloaded.size > 8) {
                runCatching { AtomicFiles.writeBytes(file, downloaded) }
                bytesSinceTrim.addAndGet(downloaded.size.toLong())
                trimIfNeeded()
            }
            return downloaded
        }
        return fetchBytes(siteId, url, referer)
    }

    private suspend fun fetchBytes(siteId: String, url: String, referer: String): ByteArray? {
        if (siteId == "gyno") {
            // Gynodiversity's image host rate-limits bursts (HTTP 503).
            // Serialize gently and back off, like the source app's limiter.
            repeat(4) { attempt ->
                val bytes = runCatching {
                    http.getBytes(
                        siteId = siteId,
                        url = url,
                        headers = headersFor(siteId, url),
                        referer = referer.ifBlank { headerProvider(siteId)["Referer"].orEmpty() },
                        timeoutSec = 25,
                        retries = 1,
                        limiterKey = "gyno-img",
                        limiterIntervalSec = 0.35,
                    )
                }.onFailure { error ->
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    Logx.w("Image", "fetch failed site=$siteId url=$url err=${error.message}")
                }.getOrNull()
                if (bytes != null) return bytes
                kotlinx.coroutines.delay(900L * (attempt + 1))
            }
            return null
        }
        return runCatching {
            http.getBytes(
                siteId = siteId,
                url = url,
                headers = headersFor(siteId, url),
                referer = referer.ifBlank { headerProvider(siteId)["Referer"].orEmpty() },
                timeoutSec = 20,
                retries = 1,
            )
        }.onSuccess { bytes ->
            if (bytes.size < 4096) {
                val head = runCatching {
                    String(bytes.copyOfRange(0, minOf(bytes.size, 256)), Charsets.UTF_8)
                }.getOrDefault("")
                if (head.trimStart().startsWith("<")) {
                    Logx.w("Image", "non-image HTML response site=$siteId url=$url head=${head.take(120)}")
                }
            }
        }.onFailure { error ->
            if (error !is kotlinx.coroutines.CancellationException) {
                Logx.w("Image", "fetch failed site=$siteId url=$url err=${error.message}")
            }
        }.getOrNull()
    }

    private fun headersFor(siteId: String, url: String): Map<String, String> {
        val headers = headerProvider(siteId).toMutableMap()
        headers.putIfAbsent("User-Agent", settings.userAgent(siteId))
        headers.putIfAbsent("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
        val cookie = http.cookies.cookieHeader(url)
        if (cookie.isNotEmpty()) headers["Cookie"] = cookie
        return headers
    }

    // -- decoding --------------------------------------------------------
    /**
     * Decode large originals with a bounded pixel budget. A 4840×6224 JPEG at
     * ARGB_8888 is ~120 MB and can OOM/crash a tablet; cap at 10 MP and a 4096
     * px edge, which still preserves far more detail than a thumbnail.
     */
    private fun decodeLarge(bytes: ByteArray, item: MediaItem?): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return decodeAvif(bytes, 0)?.let { descrambleIfNeeded(it, item) }
            }
            var sample = 1
            while (sample < 16) {
                val w = bounds.outWidth / sample
                val h = bounds.outHeight / sample
                val tooWide = max(w, h) > MAX_ORIGINAL_EDGE
                val tooManyPixels = w.toLong() * h.toLong() > MAX_ORIGINAL_PIXELS
                if (!tooWide && !tooManyPixels) break
                sample *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            var bitmap = decodeWithCodec(bytes, options, 0) ?: return null
            bitmap = applyExif(bitmap, bytes)
            descrambleIfNeeded(bitmap, item)
        } catch (oom: OutOfMemoryError) {
            Logx.w("Image", "OOM decoding large original")
            null
        } catch (error: Exception) {
            Logx.w("Image", "decode large original failed", error)
            null
        }
    }

    private fun decodeFull(bytes: ByteArray, item: MediaItem?): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return decodeAvif(bytes, 0)?.let { descrambleIfNeeded(it, item) }
            }
            if (max(bounds.outWidth, bounds.outHeight) > MAX_FULL_EDGE ||
                bounds.outWidth.toLong() * bounds.outHeight.toLong() > MAX_FULL_PIXELS
            ) {
                return null
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = 1
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            var bitmap = decodeWithCodec(bytes, options, 0) ?: return null
            bitmap = applyExif(bitmap, bytes)
            descrambleIfNeeded(bitmap, item)
        } catch (oom: OutOfMemoryError) {
            Logx.w("Image", "OOM decoding original; falling back to sampled decode")
            null
        } catch (error: Exception) {
            Logx.w("Image", "decode original failed", error)
            null
        }
    }

    private fun descrambleIfNeeded(bitmap: Bitmap, item: MediaItem?): Bitmap {
        val descramble = item?.descramble ?: return bitmap
        val segments = JmCrypto.segments(
            descramble.aid,
            descramble.scrambleId,
            descramble.fileName,
        )
        if (segments <= 1) return bitmap
        val decoded = JmCrypto.descramble(bitmap, segments)
        if (decoded !== bitmap) bitmap.recycle()
        return decoded
    }

    /** BitmapFactory cannot decode AVIF; ImageDecoder (API 31+) handles it. */
    private fun isAvif(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val brand = String(bytes, 4, 8, Charsets.US_ASCII)
        return brand.startsWith("ftypavif") || brand.startsWith("ftypavis") || brand.startsWith("ftypmif1")
    }

    private fun decodeAvif(bytes: ByteArray, targetPx: Int): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !isAvif(bytes)) return null
        return try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                if (targetPx > 0) {
                    val edge = maxOf(info.size.width, info.size.height)
                    if (edge > targetPx) {
                        val scale = targetPx.toFloat() / edge
                        decoder.setTargetSize(
                            (info.size.width * scale).roundToInt().coerceAtLeast(1),
                            (info.size.height * scale).roundToInt().coerceAtLeast(1),
                        )
                    }
                }
            }
        } catch (error: Exception) {
            Logx.w("Image", "AVIF decode failed", error)
            null
        }
    }

    private fun decodeWithCodec(
        bytes: ByteArray,
        options: BitmapFactory.Options,
        targetPx: Int,
    ): Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: decodeAvif(bytes, targetPx)

    private fun decode(bytes: ByteArray, targetPx: Int, item: MediaItem?): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return decodeAvif(bytes, targetPx)?.let { descrambleIfNeeded(it, item) }
            }
            var sample = 1
            val edge = max(bounds.outWidth, bounds.outHeight)
            while (edge / (sample * 2) >= targetPx && sample < 16) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            var bitmap = decodeWithCodec(bytes, options, targetPx) ?: return null
            bitmap = applyExif(bitmap, bytes)
            bitmap = descrambleIfNeeded(bitmap, item)
            if (targetPx > 0 && max(bitmap.width, bitmap.height) > targetPx * 2) {
                val ratio = targetPx.toFloat() / max(bitmap.width, bitmap.height)
                val scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
                    (bitmap.height * ratio).roundToInt().coerceAtLeast(1),
                    true,
                )
                if (scaled !== bitmap) bitmap.recycle()
                bitmap = scaled
            }
            bitmap
        } catch (oom: OutOfMemoryError) {
            Logx.w("Image", "OOM decoding image")
            null
        } catch (error: Exception) {
            Logx.w("Image", "decode failed", error)
            null
        }
    }

    private fun applyExif(bitmap: Bitmap, bytes: ByteArray): Bitmap {
        return try {
            val exif = ExifInterface(ByteArrayInputStream(bytes))
            val orientation = exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
            val degrees = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (degrees == 0f) {
                bitmap
            } else {
                val matrix = Matrix().apply { postRotate(degrees) }
                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (rotated !== bitmap) bitmap.recycle()
                rotated
            }
        } catch (_: Exception) {
            bitmap
        }
    }

    private fun scaleToBucket(bitmap: Bitmap, bucket: Int): Bitmap {
        val edge = max(bitmap.width, bitmap.height)
        if (edge <= bucket || edge <= 0) return bitmap
        val ratio = bucket.toFloat() / edge
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
            (bitmap.height * ratio).roundToInt().coerceAtLeast(1),
            true,
        )
    }

    // -- video frames ----------------------------------------------------
    private fun videoFrame(siteId: String, item: MediaItem, bucket: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(item.url, headersFor(siteId, item.url))
            val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            frame?.let { scaleToBucket(it, bucket) }
        } catch (error: Exception) {
            Logx.d("Image", "video frame failed: ${error.message}")
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    // -- dedupe ----------------------------------------------------------
    private suspend fun loadDedup(key: String, block: suspend () -> Bitmap?): Bitmap? {
        val existing = inFlight[key]
        if (existing != null) return existing.await()
        val deferred = CompletableDeferred<Bitmap?>()
        val prior = inFlight.putIfAbsent(key, deferred)
        if (prior != null) return prior.await()
        return try {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val result = block()
            deferred.complete(result)
            result
        } catch (error: Throwable) {
            deferred.complete(null)
            throw error
        } finally {
            inFlight.remove(key, deferred)
        }
    }

    // -- disk ------------------------------------------------------------
    private fun thumbFile(url: String, bucket: Int): File {
        val name = TextUtils.sha1("$url|$bucket") + ".jpg"
        return File(File(thumbDir, name.take(2)), name)
    }

    private fun readThumb(file: File): Bitmap? {
        if (!file.exists() || file.length() <= 256) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    private fun writeThumb(file: File, bitmap: Bitmap) {
        runCatching {
            // Stream straight into the temp file: avoids the ByteArrayOutputStream
            // + toByteArray() double copy for every thumbnail.
            AtomicFiles.write(file) { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }
            bytesSinceTrim.addAndGet(file.length())
        }
    }

    private fun mediaFile(siteId: String, url: String, ext: String): File {
        val safeExt = ext.lowercase(Locale.ROOT).removePrefix(".").takeIf {
            it.isNotEmpty() && it.length <= 8 && it.all(Char::isLetterOrDigit)
        } ?: "bin"
        return File(File(mediaDir, siteId.ifBlank { "site" }), TextUtils.sha1("$siteId\u0000$url") + ".$safeExt")
    }

    fun sizeOnDisk(): Long = (dirSize(thumbDir) + dirSize(mediaDir))

    fun thumbSizeOnDisk(): Long = dirSize(thumbDir)

    fun mediaSizeOnDisk(): Long = dirSize(mediaDir)

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun trimIfNeeded() {
        val now = SystemClock.elapsedRealtime()
        if (!CacheTrimPolicy.shouldTrim(now, lastTrim, bytesSinceTrim.get())) return
        lastTrim = now
        bytesSinceTrim.set(0L)
        // The directory scans walk both cache trees twice; keep them off the
        // thread that is currently decoding/writing images.
        scope.launch {
            runCatching {
                trimDir(thumbDir, settings.thumbCacheMb.toLong() * 1024 * 1024)
                trimDir(mediaDir, settings.mediaCacheMb.toLong() * 1024 * 1024)
            }
        }
    }

    private fun trimDir(dir: File, maxBytes: Long) {
        if (!dir.exists() || maxBytes <= 0) return
        // First pass only sums sizes; the file list is materialised solely when
        // the cache is actually over budget.
        var total = 0L
        dir.walkTopDown().forEach { if (it.isFile) total += it.length() }
        if (total <= maxBytes) return
        val files = dir.walkTopDown().filter { it.isFile }.sortedBy { it.lastModified() }
        for (file in files) {
            if (total <= maxBytes) break
            val length = file.length()
            if (file.delete()) total -= length
        }
    }

    fun clearMemory() {
        thumbCache.evictAll()
        originalCache.evictAll()
    }

    fun clearAll() {
        clearMemory()
        thumbDir.deleteRecursively()
        mediaDir.deleteRecursively()
        thumbDir.mkdirs()
        mediaDir.mkdirs()
    }

    fun clearThumbnails() {
        thumbCache.evictAll()
        thumbDir.deleteRecursively()
        thumbDir.mkdirs()
    }

    fun clearMediaCache() {
        originalCache.evictAll()
        mediaDir.deleteRecursively()
        mediaDir.mkdirs()
    }

    fun shutdown() {
        clearMemory()
    }

    fun trimDisk() {
        trimDir(thumbDir, settings.thumbCacheMb.toLong() * 1024 * 1024)
        trimDir(mediaDir, settings.mediaCacheMb.toLong() * 1024 * 1024)
    }

    companion object {
        private val BUCKETS = intArrayOf(120, 180, 240, 360, 480, 720, 1080, 1600, 2560)
        private const val MAX_ORIGINAL_EDGE = 4096
        private const val MAX_ORIGINAL_PIXELS = 10_000_000L
        private const val MAX_FULL_EDGE = 16384
        private const val MAX_FULL_PIXELS = 60_000_000L

        fun bucketFor(px: Int): Int = BUCKETS.firstOrNull { it >= px } ?: BUCKETS.last()
    }
}
