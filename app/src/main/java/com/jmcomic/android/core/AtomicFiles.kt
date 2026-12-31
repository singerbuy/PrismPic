package com.jmcomic.android.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Atomic file replacement helpers shared by caches, cookie storage and image
 * media files. Each write uses a unique temp sibling so concurrent writers to
 * the same target never share an inode, and a crash mid-write can never leave
 * a truncated file behind.
 */
object AtomicFiles {

    fun writeText(target: File, text: String): Boolean = writeTemp(target) { tmp ->
        tmp.writeText(text, Charsets.UTF_8)
    }

    fun writeBytes(target: File, bytes: ByteArray): Boolean = writeTemp(target) { tmp ->
        tmp.writeBytes(bytes)
    }

    /**
     * Streaming variant for large payloads (e.g. compressed thumbnails) that
     * should not be buffered in a ByteArray first. [writer] receives the temp
     * file's output stream; the temp file is moved over [target] on success.
     */
    fun write(target: File, writer: (OutputStream) -> Unit): Boolean = writeTemp(target) { tmp ->
        FileOutputStream(tmp).use { out ->
            writer(out)
            out.flush()
        }
    }

    private inline fun writeTemp(target: File, write: (File) -> Unit): Boolean {
        val parent = target.parentFile
            ?: throw IOException("AtomicFiles target has no parent directory: ${target.path}")
        if (!parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw IOException("AtomicFiles cannot create parent directory: ${parent.path}")
        }
        val safeName = target.name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(48)
        val tmp = Files.createTempFile(
            parent.toPath(),
            "atomic-$safeName-${UUID.randomUUID()}",
            ".tmp",
        ).toFile()
        return try {
            write(tmp)
            move(tmp, target)
            true
        } catch (error: Exception) {
            runCatching { tmp.delete() }
            throw error
        } finally {
            // No-op after a successful move (temp path no longer exists),
            // guarantees no stray temp file if move failed after all.
            runCatching { tmp.delete() }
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
