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
                val bytes = readBytes(context, job) ?: return@forEach
                val safeDir = job.relativeDir.trim('/').ifBlank { "jm" }
                val name = "$safeDir/${job.fileName.ifBlank { "image_$index.jpg" }}"
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
                index++
            }
        }
    }

    private fun writePdf(context: Context, jobs: List<DownloadJob>, output: File) {
        val document = PdfDocument()
        try {
            var pageNumber = 1
            jobs.forEach { job ->
                val bytes = readBytes(context, job) ?: return@forEach
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@forEach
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
                bitmap.recycle()
                pageNumber++
            }
            FileOutputStream(output).use { document.writeTo(it) }
        } finally {
            document.close()
        }
    }

    private fun writeLongImage(context: Context, jobs: List<DownloadJob>, output: File) {
        val bitmaps = jobs.mapNotNull { job ->
            readBytes(context, job)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }
        if (bitmaps.isEmpty()) error("没有可合并的图片")
        val width = bitmaps.maxOf { it.width }
        val maxHeight = 16000
        val scaled = bitmaps.map { bitmap ->
            if (bitmap.width > width) {
                val h = bitmap.height * width / bitmap.width
                Bitmap.createScaledBitmap(bitmap, width, h, true)
            } else {
                bitmap
            }
        }
        var totalHeight = scaled.sumOf { it.height }
        if (totalHeight <= 0) error("图片尺寸无效")
        // Keep long-image export bounded to avoid OOM on very long chapters.
        val ratio = if (totalHeight > maxHeight) maxHeight.toFloat() / totalHeight else 1f
        totalHeight = (totalHeight * ratio).toInt().coerceAtLeast(1)
        val targetWidth = (width * ratio).toInt().coerceAtLeast(1)
        val result = Bitmap.createBitmap(targetWidth, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(Color.WHITE)
        var y = 0
        scaled.forEach { bitmap ->
            val h = if (ratio < 1f) (bitmap.height * ratio).toInt() else bitmap.height
            val w = if (ratio < 1f) (bitmap.width * ratio).toInt() else bitmap.width
            canvas.drawBitmap(
                bitmap,
                null,
                android.graphics.RectF(0f, y.toFloat(), w.toFloat(), (y + h).toFloat()),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            y += h
        }
        FileOutputStream(output).use { out ->
            result.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        result.recycle()
    }

    private fun readBytes(context: Context, job: DownloadJob): ByteArray? {
        if (job.savedUri.startsWith("content:")) {
            return runCatching {
                context.contentResolver.openInputStream(Uri.parse(job.savedUri))?.use { it.readBytes() }
            }.getOrNull()
        }
        if (job.savedPath.isNotBlank()) {
            val file = File(job.savedPath)
            if (file.exists()) return runCatching { file.readBytes() }.getOrNull()
        }
        return null
    }
}
