package com.jmcomic.android.core

import java.io.File

/** Pure filesystem helpers for sharded caches; safe to exercise on a JVM. */
object PageCacheFiles {

    /**
     * Delete every cached file inside [dir] and its two-character shard folders.
     * Returns the number of deleted files. Unlike deleting shard directories
     * directly, this works on non-empty directories.
     */
    fun clearSharded(dir: File): Int {
        if (!dir.exists()) return 0
        var deleted = 0
        dir.listFiles()?.forEach { entry ->
            if (entry.isDirectory) {
                entry.listFiles()?.forEach { child ->
                    if (child.isFile && child.delete()) deleted++
                }
                if (entry.delete()) deleted++
            } else if (entry.isFile && entry.delete()) {
                deleted++
            }
        }
        return deleted
    }
}
