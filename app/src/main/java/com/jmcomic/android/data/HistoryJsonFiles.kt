package com.jmcomic.android.data

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Atomic write helper for local JSON history files; safe on a JVM. */
object HistoryJsonFiles {

    /**
     * Write via a temp sibling and replace [target] so a crash mid-write cannot
     * truncate the existing history file. Uses ATOMIC_MOVE where supported and
     * REPLACE_EXISTING otherwise (Windows File.renameTo cannot replace a file).
     */
    fun writeAtomically(target: File, content: String): Boolean {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        return try {
            tmp.writeText(content, Charsets.UTF_8)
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
            true
        } catch (error: Exception) {
            runCatching { tmp.delete() }
            throw error
        }
    }
}
