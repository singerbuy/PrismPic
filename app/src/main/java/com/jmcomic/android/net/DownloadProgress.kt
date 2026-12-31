package com.jmcomic.android.net

/** Pure progress accounting for resumed HTTP downloads. */
object DownloadProgress {

    /**
     * Only append [existing] when the server honoured Range (HTTP 206). When it
     * ignores Range and answers 200, the file is rewritten from zero, so adding
     * [existing] inflates the denominator and the bar never completes.
     */
    fun totalBytes(existing: Long, append: Boolean, contentLength: Long): Long {
        val length = contentLength.coerceAtLeast(0L)
        return if (append) existing.coerceAtLeast(0L) + length else length
    }
}
