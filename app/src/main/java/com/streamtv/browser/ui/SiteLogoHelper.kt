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
 * Resolves crisp brand logos for known streaming/search sites and asynchronously
 * fetches & caches favicons for any custom bookmarked website.
 */
object SiteLogoHelper {

    private val logoCache = LruCache<String, Bitmap>(64)
    private val executor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun getBuiltInLogoRes(url: String): Int? {
        val host = extractHost(url)
        return when {
            host.contains("youtube.com") || host.contains("youtu.be") -> R.drawable.ic_logo_youtube
            host.contains("hotstar.com") -> R.drawable.ic_logo_hotstar
            host.contains("plex.tv") -> R.drawable.ic_logo_plex
            host.contains("twitch.tv") -> R.drawable.ic_logo_twitch
            host.contains("google.") -> R.drawable.ic_logo_google
            host.contains("yahoo.") -> R.drawable.ic_logo_yahoo
            host.contains("bing.com") -> R.drawable.ic_logo_bing
            host.contains("duckduckgo.com") -> R.drawable.ic_logo_duckduckgo
            host.contains("wikipedia.org") -> R.drawable.ic_logo_wikipedia
            host.contains("netflix.com") -> R.drawable.ic_logo_netflix
            host.contains("primevideo.com") || host.contains("amazon.") -> R.drawable.ic_logo_prime
            host.contains("spotify.com") -> R.drawable.ic_logo_spotify
            else -> null
        }
    }

    fun bindLogo(imageView: ImageView, url: String) {
        imageView.tag = url
        val builtIn = getBuiltInLogoRes(url)
        if (builtIn != null) {
            imageView.setImageResource(builtIn)
            return
        }

        val host = extractHost(url)
        if (host.isBlank()) {
            imageView.setImageResource(R.drawable.ic_logo_web)
            return
        }

        val cached = logoCache.get(host)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            return
        }

        imageView.setImageResource(R.drawable.ic_logo_web)
        executor.execute {
            val bitmap = fetchFavicon(host)
            if (bitmap != null) {
                logoCache.put(host, bitmap)
                mainHandler.post {
                    if (imageView.tag == url) {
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

    private fun fetchFavicon(host: String): Bitmap? {
        return try {
            val faviconUrl = URL("https://www.google.com/s2/favicons?domain=$host&sz=128")
            val conn = (faviconUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                instanceFollowRedirects = true
            }
            conn.inputStream.use { stream ->
                BitmapFactory.decodeStream(stream)
            }.also { conn.disconnect() }
        } catch (_: Exception) {
            null
        }
    }
}
