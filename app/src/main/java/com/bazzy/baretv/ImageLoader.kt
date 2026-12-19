package com.bazzy.baretv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object ImageLoader {
    private val cache = object : LruCache<String, Bitmap>(40 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun load(urlStr: String, imageView: ImageView) {
        imageView.tag = urlStr
        val cached = cache.get(urlStr)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            return
        }
        imageView.setImageDrawable(null)
        fetchBitmapWithFallback(urlStr) { bmp ->
            if (imageView.tag == urlStr) {
                imageView.setImageBitmap(bmp)
            }
        }
    }

    fun loadIntoBannerCard(urlStr: String, cardView: SquircleBannerCardView) {
        cardView.tag = urlStr
        val cached = cache.get(urlStr)
        if (cached != null) {
            cardView.setBannerBitmap(cached)
            return
        }
        cardView.setBannerBitmap(null)
        fetchBitmapWithFallback(urlStr) { bmp ->
            if (cardView.tag == urlStr) {
                cardView.setBannerBitmap(bmp)
            }
        }
    }

    private fun fetchBitmapWithFallback(urlStr: String, onLoaded: (Bitmap) -> Unit) {
        executor.execute {
            var bmp = downloadBitmap(urlStr)
            if (bmp == null && urlStr.endsWith("/maxresdefault.jpg")) {
                val fallback = urlStr.replace("/maxresdefault.jpg", "/mqdefault.jpg")
                bmp = downloadBitmap(fallback)
            }
            val finalBmp = bmp ?: return@execute
            cache.put(urlStr, finalBmp)
            mainHandler.post { onLoaded(finalBmp) }
        }
    }

    private fun downloadBitmap(urlStr: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode == 200) {
                val bytes = conn.inputStream.use { it.readBytes() }
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                // Downsample 1280x720 to 640x360 (still sharper than 220x124dp card, 4x faster GPU upload)
                var sample = 1
                while (opts.outWidth / (sample * 2) >= 520) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
