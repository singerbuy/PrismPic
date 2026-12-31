package com.jmcomic.android.data

import com.jmcomic.android.core.AtomicFiles
import java.io.File

/** Atomic write helper for local JSON history files; safe on a JVM. */
object HistoryJsonFiles {

    /**
     * Write via a unique temp sibling and replace [target] so a crash mid-write
     * cannot truncate the existing history file and concurrent writers never
     * collide on the same temp file.
     */
    fun writeAtomically(target: File, content: String): Boolean =
        AtomicFiles.writeText(target, content)
}
