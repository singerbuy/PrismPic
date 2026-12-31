package com.jmcomic.android.core

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Atomic file replacement helpers shared by caches, cookie storage and image
 * media files. Writes go to a temp sibling and are moved over the target so a
 * crash mid-write can never leave a truncated file behind.
 */
object AtomicFiles {

    fun writeText(target: File, text: String): Boolean {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        return try {
            tmp.writeText(text, Charsets.UTF_8)
            move(tmp, target)
            true
        } catch (error: Exception) {
            runCatching { tmp.delete() }
            throw error
        }
    }

    fun writeBytes(target: File, bytes: ByteArray): Boolean {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        return try {
            tmp.writeBytes(bytes)
            move(tmp, target)
            true
        } catch (error: Exception) {
            runCatching { tmp.delete() }
            throw error
        }
    }

    /**
     * Streaming variant for large payloads (e.g. compressed thumbnails) that
     * should not be buffered in a ByteArray first. [writer] receives the temp
     * file's output stream; the temp file is moved over [target] on success.
     */
    fun write(target: File, writer: (java.io.OutputStream) -> Unit): Boolean {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        return try {
            java.io.FileOutputStream(tmp).use { out ->
                writer(out)
                out.flush()
            }
            move(tmp, target)
            true
        } catch (error: Exception) {
            runCatching { tmp.delete() }
            throw error
        }
    }

    private fun move(tmp: File, target: File) {
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
