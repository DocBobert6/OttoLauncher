package com.otto.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * P134 (Otto Feed): card images, hand-rolled — no image library.
 * A small memory cache in front of a disk cache in the app cache
 * directory, downsampled to card width with BitmapFactory so a
 * full-size press photo never lands in memory whole. A failed
 * image is simply no image on the card.
 */
internal object OttoFeedImages {
    private val memory = LruCache<String, Bitmap>(24)

    fun load(context: Context, url: String): Bitmap? {
        memory.get(url)?.let { return it }
        val dir = File(context.cacheDir, "otto-feed-images")
        val file = File(dir, ottoFeedImageKey(url))
        if (file.isFile) {
            val cached = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            if (cached != null) {
                memory.put(url, cached)
                return cached
            }
        }
        val bytes = ottoFeedHttpGetBytes(url) ?: return null
        val bitmap = ottoFeedDecodeDownsampled(bytes, 720) ?: return null
        runCatching {
            dir.mkdirs()
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
        }
        memory.put(url, bitmap)
        return bitmap
    }

    private fun ottoFeedImageKey(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return digest.joinToString("") { "%02x".format(it) } + ".jpg"
    }

    private fun ottoFeedHttpGetBytes(url: String): ByteArray? {
        var current = url
        repeat(4) {
            val conn = runCatching { URL(current).openConnection() as HttpURLConnection }
                .getOrNull() ?: return null
            try {
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", "OttoFeed/1.8 (Android)")
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: return null
                    current = URL(URL(current), location).toString()
                    return@repeat
                }
                if (code != HttpURLConnection.HTTP_OK) return null
                val bytes = conn.inputStream.use { it.readBytes() }
                // A card image is never megabytes of payload.
                if (bytes.size > 4_000_000) return null
                return bytes
            } catch (_: Exception) {
                return null
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun ottoFeedDecodeDownsampled(bytes: ByteArray, maxWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}
