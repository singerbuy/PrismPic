package com.jmcomic.android.net

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Base64
import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.TextUtils
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.math.max

/**
 * JM (18comic) protocol primitives, ported from jmcomic 2.7.x:
 * - API payloads are AES/ECB encrypted with `md5(ts + APP_DATA_SECRET)`
 * - images are stored as vertically cut strips that must be pasted back in reverse
 */
object JmCrypto {

    const val APP_DATA_SECRET = "185Hcomic3PAPP7R"
    const val APP_TOKEN_SECRET = "185Hcomic3PAPP7R"
    const val APP_VERSION = "2.1.15"

    private const val SCRAMBLE_268850 = 268850
    private const val SCRAMBLE_421926 = 421926

    fun token(ts: Long): String = md5Hex("$ts$APP_TOKEN_SECRET")

    fun tokenParam(ts: Long): String = "$ts,$APP_VERSION"

    fun decryptResponse(base64: String, ts: Long): String {
        val key = md5Hex("$ts$APP_DATA_SECRET").toByteArray(Charsets.UTF_8)
        return try {
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
            trimJson(
                String(cipher.doFinal(Base64.decode(base64, Base64.DEFAULT)), Charsets.UTF_8),
            )
        } catch (error: Exception) {
            // Some mirrors still answer plain JSON; surfacing the raw payload is
            // better than failing the whole album.
            Logx.w("JmCrypto", "decrypt failed", error)
            trimJson(String(Base64.decode(base64, Base64.DEFAULT), Charsets.UTF_8))
        }
    }

    /** Some mirrors append padding bytes after the JSON document. */
    private fun trimJson(raw: String): String {
        val end = maxOf(raw.lastIndexOf('}'), raw.lastIndexOf(']'))
        return if (end >= 0) raw.substring(0, end + 1).trim() else raw.trim()
    }

    /**
     * Number of vertical strips for `aid` / `fileName` (without extension).
     * 0 means the image is not scrambled.
     */
    fun segments(aid: String, scrambleId: Int, fileName: String): Int {
        val albumId = aid.toIntOrNull() ?: return 0
        if (scrambleId <= 0) return 0
        if (albumId < scrambleId) return 0
        if (albumId < SCRAMBLE_268850) return 10
        val mod = if (albumId < SCRAMBLE_421926) 10 else 8
        val digest = md5Hex("$albumId$fileName")
        val value = digest.last().code % mod
        return value * 2 + 2
    }

    /** Reassemble the original image (desktop `decode_and_save` equivalent). */
    fun descramble(source: Bitmap, segments: Int): Bitmap {
        if (segments <= 1) return source
        val width = source.width
        val height = source.height
        if (width <= 0 || height <= 0) return source
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val over = height % segments
        val move0 = height / segments
        if (move0 <= 0) return source
        try {
            for (i in 0 until segments) {
                val srcY = height - move0 * (i + 1) - over
                var dstY = move0 * i
                val move = move0 + if (i == 0) over else 0
                if (i != 0) dstY += over
                if (srcY < 0 || dstY < 0 || srcY + move > height || dstY + move > height) continue
                val strip = Bitmap.createBitmap(source, 0, srcY, width, move)
                canvas.drawBitmap(strip, 0f, dstY.toFloat(), paint)
                strip.recycle()
            }
        } catch (error: Exception) {
            Logx.w("JmCrypto", "descramble failed", error)
            return source
        }
        return output
    }

    fun md5Hex(value: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** AES-CBC used by cosplaytele's `decryptLink(videoURL, key)` helper. */
    fun decryptAesCbcBase64(cipherTextBase64: String, keyHex: String): String {
        val raw = Base64.decode(cipherTextBase64, Base64.DEFAULT)
        val iv = raw.copyOfRange(0, 16)
        val payload = raw.copyOfRange(16, raw.size)
        val key = keyHex.toByteArray(Charsets.US_ASCII)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv))
        return String(cipher.doFinal(payload), Charsets.UTF_8)
    }

    /** Pick a plausible image file name for the strip hash (without suffix). */
    fun fileNameWithoutExt(url: String): String {
        val name = url.substringAfterLast('/').substringBefore('?')
        return if (name.contains('.')) name.substringBeforeLast('.') else name
    }

    fun ensureNotTooLarge(width: Int, height: Int, maxEdge: Int = 8192): Boolean =
        width > 0 && height > 0 && max(width, height) <= maxEdge
}
