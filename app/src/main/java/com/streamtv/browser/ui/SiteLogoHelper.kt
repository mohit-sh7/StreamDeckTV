package com.streamtv.browser.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.streamtv.browser.R
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Collections
import java.util.concurrent.Executors

/**
 * Dynamically extracts and caches each website's real icon/banner in both memory and disk:
 * priority order: manifest.json icons -> apple-touch-icon -> <link rel="icon"> -> og:image -> /favicon.ico.
 */
object SiteLogoHelper {

    private val logoCache = LruCache<String, Bitmap>(128)
    private val failedCache = Collections.synchronizedSet(HashSet<String>())
    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var diskCacheDir: File? = null

    fun init(context: Context) {
        diskCacheDir = File(context.applicationContext.cacheDir, "site_logos").apply { mkdirs() }
    }

    fun bindLogo(imageView: ImageView, url: String, preferredIconUrl: String? = null) {
        if (diskCacheDir == null) {
            init(imageView.context)
        }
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
        if (failedCache.contains(cacheKey)) {
            imageView.setImageResource(R.drawable.ic_logo_web)
            return
        }

        imageView.setImageResource(R.drawable.ic_logo_web)
        val useHttp = url.startsWith("http://", ignoreCase = true)
        executor.execute {
            val diskBmp = readFromDisk(cacheKey)
            val bitmap = diskBmp ?: if (!preferredIconUrl.isNullOrBlank()) {
                downloadBitmap(preferredIconUrl) ?: if (host.isNotBlank()) fetchSiteDefaultLogo(url, host, useHttp) else null
            } else {
                fetchSiteDefaultLogo(url, host, useHttp)
            }
            if (bitmap != null) {
                logoCache.put(cacheKey, bitmap)
                if (diskBmp == null) writeToDisk(cacheKey, bitmap)
                mainHandler.post {
                    if (imageView.tag == tagKey) {
                        imageView.setImageBitmap(bitmap)
                    }
                }
            } else {
                failedCache.add(cacheKey)
            }
        }
    }

    private fun diskFileFor(key: String): File? {
        val dir = diskCacheDir ?: return null
        val safeName = key.hashCode().toUInt().toString(16) + ".png"
        return File(dir, safeName)
    }

    private fun readFromDisk(key: String): Bitmap? {
        return try {
            val file = diskFileFor(key) ?: return null
            if (!file.exists() || file.length() == 0L) return null
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Exception) {
            null
        }
    }

    private fun writeToDisk(key: String, bmp: Bitmap) {
        try {
            val file = diskFileFor(key) ?: return
            file.outputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
        } catch (_: Exception) {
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

    private fun fetchSiteDefaultLogo(pageUrl: String, host: String, preferHttp: Boolean): Bitmap? {
        val scheme = if (preferHttp) "http" else "https"
        val baseUrl = "$scheme://$host/"

        // 1. Try parsing homepage HTML for manifest.json, apple-touch-icon, <link rel="icon">, og:image
        val html = fetchText(pageUrl, maxBytes = 65_536) ?: fetchText(baseUrl, maxBytes = 65_536)
        val discoveredCandidates = if (html != null) extractIconCandidatesFromHtml(baseUrl, html) else emptyList()

        // 2. Fallback direct site paths
        val orderedCandidates = discoveredCandidates + listOf(
            "$scheme://$host/apple-touch-icon.png",
            "$scheme://$host/apple-touch-icon-precomposed.png",
            "$scheme://$host/favicon.ico"
        )

        for (candidate in orderedCandidates.distinct()) {
            val bmp = downloadBitmap(candidate)
            if (bmp != null && bmp.width > 1 && bmp.height > 1) {
                return bmp
            }
        }
        return null
    }

    private fun extractIconCandidatesFromHtml(baseUrl: String, html: String): List<String> {
        val results = mutableListOf<String>()
        // 1. manifest.json icons
        val manifestRegex = Regex("""<link[^>]+rel=["']manifest["'][^>]+href=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        manifestRegex.find(html)?.groupValues?.getOrNull(1)?.let { href ->
            resolveUrl(baseUrl, href)?.let { manifestUrl ->
                val manifestJson = fetchText(manifestUrl, maxBytes = 32_768)
                if (manifestJson != null) {
                    results.addAll(extractIconsFromManifest(manifestUrl, manifestJson))
                }
            }
        }
        // 2. apple-touch-icon
        Regex("""<link[^>]+rel=["']apple-touch-icon[^"']*["'][^>]+href=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { m ->
                resolveUrl(baseUrl, m.groupValues[1])?.let { results.add(it) }
            }
        // 3. <link rel="icon">
        Regex("""<link[^>]+rel=["'](?:shortcut )?icon["'][^>]+href=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { m ->
                resolveUrl(baseUrl, m.groupValues[1])?.let { results.add(it) }
            }
        // 4. og:image / twitter:image
        Regex("""<meta[^>]+(?:property|name)=["'](?:og:image|twitter:image)["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { m ->
                resolveUrl(baseUrl, m.groupValues[1])?.let { results.add(it) }
            }
        return results
    }

    private fun extractIconsFromManifest(manifestUrl: String, jsonText: String): List<String> {
        return try {
            val icons = JSONObject(jsonText).optJSONArray("icons") ?: return emptyList()
            val scored = mutableListOf<Pair<Int, String>>()
            for (i in 0 until icons.length()) {
                val obj = icons.optJSONObject(i) ?: continue
                val src = obj.optString("src", "").takeIf { it.isNotBlank() } ?: continue
                val type = obj.optString("type", "")
                if (type.contains("svg", ignoreCase = true) || src.endsWith(".svg", ignoreCase = true)) {
                    continue // BitmapFactory decodes PNG/WEBP/ICO/JPG
                }
                val sizes = obj.optString("sizes", "")
                val sizeScore = sizes.substringBefore('x').toIntOrNull() ?: 64
                resolveUrl(manifestUrl, src)?.let { scored.add(sizeScore to it) }
            }
            scored.sortedByDescending { it.first }.map { it.second }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun resolveUrl(base: String, relative: String): String? {
        return try {
            val trimmed = relative.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("data:")) return null
            URI(base).resolve(trimmed).toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchText(urlStr: String, maxBytes: Int): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 3500
                readTimeout = 3500
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { input ->
                    val buf = ByteArray(maxBytes)
                    var read = 0
                    while (read < maxBytes) {
                        val n = input.read(buf, read, maxBytes - read)
                        if (n <= 0) break
                        read += n
                    }
                    String(buf, 0, read, Charsets.UTF_8)
                }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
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
