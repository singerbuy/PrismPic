package com.jmcomic.android.download

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Post-processing for completed downloads: ZIP / PDF / long-image ("一图流").
 * Mirrors jmcomic's zip, pdf and long_img plugins on Android without external
 * Python dependencies.
 */
object DownloadExporter {

    enum class Format { PDF, ZIP, LONG_IMAGE }

    fun export(context: Context, jobs: List<DownloadJob>, format: Format): File {
        val images = jobs.filter {
            it.status == DownloadStatus.COMPLETED && it.kind == com.jmcomic.android.data.model.MediaKind.IMAGE
        }.sortedWith(compareBy({ it.relativeDir }, { it.fileName }))
        if (images.isEmpty()) error("没有已完成的图片可导出")

        val dir = File(context.getExternalFilesDir(null), "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val suffix = when (format) {
            Format.PDF -> "pdf"
            Format.ZIP -> "zip"
            Format.LONG_IMAGE -> "jpg"
        }
        val output = File(dir, "jm_export_$stamp.$suffix")
        when (format) {
            Format.PDF -> writePdf(context, images, output)
            Format.ZIP -> writeZip(context, images, output)
            Format.LONG_IMAGE -> writeLongImage(context, images, output)
        }
        return output
    }

    private fun writeZip(context: Context, jobs: List<DownloadJob>, output: File) {
        ZipOutputStream(FileOutputStream(output)).use { zip ->
            var index = 1
            jobs.forEach { job ->
                // Stream entry by entry: never materialise a whole page in memory.
                val stream = openStream(context, job) ?: return@forEach
                stream.use { input ->
                    val safeDir = job.relativeDir.trim('/').ifBlank { "jm" }
                    val name = "$safeDir/${job.fileName.ifBlank { "image_$index.jpg" }}"
                    zip.putNextEntry(ZipEntry(name))
                    input.copyTo(zip)
                    zip.closeEntry()
                }
                index++
            }
        }
    }

    private fun writePdf(context: Context, jobs: List<DownloadJob>, output: File) {
        val document = PdfDocument()
        try {
            var pageNumber = 1
            jobs.forEach { job ->
                // Sample oversized pages down to ~150dpi at A4 width; decoding
                // full-resolution originals into a PDF page can OOM on large albums.
                val bound = bounds(context, job) ?: return@forEach
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sampleSizeFor(bound.first, PDF_TARGET_WIDTH)
                }
                val bitmap = openStream(context, job)?.use { stream ->
                    runCatching { BitmapFactory.decodeStream(stream, null, options) }.getOrNull()
                } ?: return@forEach
                try {
                    val pageWidth = 595
                    val pageHeight = (pageWidth * bitmap.height / bitmap.width).coerceAtLeast(1)
                    val page = document.startPage(
                        PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create(),
                    )
                    val canvas: Canvas = page.canvas
                    canvas.drawColor(Color.WHITE)
                    canvas.drawBitmap(
                        bitmap,
                        null,
                        android.graphics.RectF(0f, 0f, pageWidth.toFloat(), pageHeight.toFloat()),
                        Paint(Paint.FILTER_BITMAP_FLAG),
                    )
                    document.finishPage(page)
                    pageNumber++
                } finally {
                    bitmap.recycle()
                }
            }
            FileOutputStream(output).use { document.writeTo(it) }
        } finally {
            document.close()
        }
    }

    /**
     * Streams pages instead of decoding all of them up front:
     * pass 1 reads bounds only, pass 2 decodes one page at a time, draws it and
     * recycles it immediately. Peak memory is the result bitmap plus one page.
     */
    private fun writeLongImage(context: Context, jobs: List<DownloadJob>, output: File) {
        val valid = jobs.mapIndexedNotNull { index, job ->
            bounds(context, job)?.let { bound -> Triple(index, bound.first, bound.second) }
        }
        val plan = LongImageLayout.plan(
            valid.map { it.second },
            valid.map { it.third },
        ) ?: error("没有可合并的图片")
        val result = Bitmap.createBitmap(plan.targetWidth, plan.targetHeight, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(result)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            var y = 0
            valid.forEachIndexed { planIndex, entry ->
                val job = jobs[entry.first]
                if (y >= plan.targetHeight) return@forEachIndexed
                val pageHeight = plan.pageHeights[planIndex].coerceAtMost(plan.targetHeight - y)
                if (pageHeight <= 0) return@forEachIndexed
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sampleSizeFor(entry.second, plan.targetWidth)
                }
                val bitmap = openStream(context, job)?.use { stream ->
                    runCatching { BitmapFactory.decodeStream(stream, null, options) }.getOrNull()
                } ?: return@forEachIndexed
                try {
                    canvas.drawBitmap(
                        bitmap,
                        null,
                        android.graphics.RectF(
                            0f,
                            y.toFloat(),
                            plan.targetWidth.toFloat(),
                            (y + pageHeight).toFloat(),
                        ),
                        paint,
                    )
                } finally {
                    bitmap.recycle()
                }
                y += pageHeight
            }
            FileOutputStream(output).use { out ->
                result.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
        } finally {
            result.recycle()
        }
    }

    /** Largest power-of-two sample that keeps the decoded width >= [targetWidth]. */
    private fun sampleSizeFor(width: Int, targetWidth: Int): Int {
        if (width <= 0 || targetWidth <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= targetWidth) sample *= 2
        return sample
    }

    private fun bounds(context: Context, job: DownloadJob): Pair<Int, Int>? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream(context, job)?.use { stream ->
            runCatching { BitmapFactory.decodeStream(stream, null, options) }
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        return options.outWidth to options.outHeight
    }

    private fun openStream(context: Context, job: DownloadJob): InputStream? {
        if (job.savedUri.startsWith("content:")) {
            return runCatching {
                context.contentResolver.openInputStream(Uri.parse(job.savedUri))
            }.getOrNull()
        }
        if (job.savedPath.isNotBlank()) {
            val file = File(job.savedPath)
            if (file.exists()) return runCatching { file.inputStream() }.getOrNull()
        }
        return null
    }

    private fun readBytes(context: Context, job: DownloadJob): ByteArray? =
        openStream(context, job)?.use { stream ->
            runCatching { stream.readBytes() }.getOrNull()
        }

    /** ~150dpi at A4 width (595pt ≈ 8.26in). */
    private const val PDF_TARGET_WIDTH = 1240
}
