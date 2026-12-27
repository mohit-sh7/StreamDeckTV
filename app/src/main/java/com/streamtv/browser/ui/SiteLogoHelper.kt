package com.streamtv.browser.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.streamtv.browser.R
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Fetches and caches each website's own default icon/favicon asynchronously
 * so every preloaded or newly bookmarked site displays its real site logo.
 */
object SiteLogoHelper {

    private val logoCache = LruCache<String, Bitmap>(128)
    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun bindLogo(imageView: ImageView, url: String, preferredIconUrl: String? = null) {
        val tagKey = preferredIconUrl ?: url
        imageView.tag = tagKey
        val host = extractHost(url)
        if (host.isBlank() && preferredIconUrl.isNullOrBlank()) {
            imageView.setImageResource(R.drawable.ic_logo_web)
            return
        }

        val cacheKey = preferredIconUrl ?: host
        val cached = logoCache.get(cacheKey)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            return
        }

        imageView.setImageResource(R.drawable.ic_logo_web)
        executor.execute {
            val bitmap = if (!preferredIconUrl.isNullOrBlank()) {
                downloadBitmap(preferredIconUrl) ?: if (host.isNotBlank()) fetchSiteDefaultLogo(host) else null
            } else {
                fetchSiteDefaultLogo(host)
            }
            if (bitmap != null) {
                logoCache.put(cacheKey, bitmap)
                mainHandler.post {
                    if (imageView.tag == tagKey) {
                        imageView.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }

    private fun extractHost(url: String): String {
        return try {
            val normalized = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
            (Uri.parse(normalized).host ?: "").lowercase()
        } catch (_: Exception) {
            ""
        }
    }

    private fun fetchSiteDefaultLogo(host: String): Bitmap? {
        val candidates = listOf(
            "https://www.google.com/s2/favicons?domain=$host&sz=128",
            "https://icons.duckduckgo.com/ip3/$host.ico",
            "https://$host/favicon.ico"
        )
        for (candidate in candidates) {
            val bmp = downloadBitmap(candidate)
            if (bmp != null && bmp.width > 1 && bmp.height > 1) {
                return bmp
            }
        }
        return null
    }

    private fun downloadBitmap(urlStr: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { stream -> BitmapFactory.decodeStream(stream) }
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
