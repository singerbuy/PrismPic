package com.jmcomic.android.net

import com.jmcomic.android.core.NetworkException
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Reads a response stream while enforcing the byte cap before buffering it all. */
object BoundedStreams {

    fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw NetworkException("返回内容过大", noRetry = true)
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
