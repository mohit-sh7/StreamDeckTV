package com.streamtv.browser.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.widget.ImageView
import com.caverock.androidsvg.SVG
import com.streamtv.browser.R
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Loads each site's real icon (and share image) from the site itself and caches it in memory and
 * on disk, so Home draws instantly and without flicker after the first visit.
 */
object SiteLogoHelper {

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    private const val MAX_HTML_BYTES = 1_000_000
    private const val MAX_IMAGE_BYTES = 4_000_000
    private const val RETRY_AFTER_MS = 5 * 60_000L
    private const val REFRESH_AFTER_MS = 7 * 24 * 3_600_000L

    private val memory = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var cacheDir: File? = null

    fun init(context: Context) {
        cacheDir = File(context.applicationContext.cacheDir, "site_logos").apply { mkdirs() }
    }

    fun bindLogo(imageView: ImageView, url: String, preferredIconUrl: String? = null) {
        val host = hostOf(url)
        if (host.isBlank() && preferredIconUrl.isNullOrBlank()) {
            imageView.tag = null
            imageView.setImageResource(R.drawable.ic_logo_web)
            return
        }
        val key = "icon:" + (preferredIconUrl ?: host)
        bind(imageView, key, R.drawable.ic_logo_web, 256) {
            preferredIconUrl?.let { download(it, 256) } ?: fetchIcon(pageUrlOf(url))
        }
    }

    /** The site's og:image / twitter:image, for Top picks backgrounds. Stays empty if it has none. */
    fun bindBanner(imageView: ImageView, url: String) {
        val host = hostOf(url)
        if (host.isBlank()) return
        bind(imageView, "banner:$host", 0, 640) {
            val page = pageUrlOf(url)
            fetchPage(page)?.let { (html, finalUrl) ->
                SiteIconParser.parse(html, finalUrl).shareImage?.let { download(it, 640) }
            }
        }
    }

    private fun bind(view: ImageView, key: String, placeholder: Int, maxEdge: Int, load: () -> Bitmap?) {
        view.tag = key
        memory.get(key)?.let {
            view.setImageBitmap(it)
            return
        }
        if (placeholder != 0) view.setImageResource(placeholder) else view.setImageDrawable(null)
        val failed = failedAt[key]
        if (failed != null && SystemClock.elapsedRealtime() - failed < RETRY_AFTER_MS) return

        executor.execute {
            val file = cacheFile(key)
            val stored = file?.takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }
            if (stored != null) publish(view, key, stored)
            val stale = stored == null || System.currentTimeMillis() - file!!.lastModified() > REFRESH_AFTER_MS
            if (!stale) return@execute

            // Another view may have fetched it while this task waited.
            val fresh = (if (stored == null) memory.get(key) else null)
                ?: try {
                    load()
                } catch (_: Exception) {
                    null
                }
            if (fresh == null) {
                if (stored == null) failedAt[key] = SystemClock.elapsedRealtime()
                return@execute
            }
            failedAt.remove(key)
            try {
                file?.outputStream()?.use { fresh.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } catch (_: Exception) {
            }
            publish(view, key, fresh)
        }
    }

    private fun publish(view: ImageView, key: String, bitmap: Bitmap) {
        memory.put(key, bitmap)
        mainHandler.post { if (view.tag == key) view.setImageBitmap(bitmap) }
    }

    private fun cacheFile(key: String): File? {
        val dir = cacheDir ?: return null
        val name = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(dir, "$name.png")
    }

    private fun fetchIcon(pageUrl: String): Bitmap? {
        val fetched = fetchPage(pageUrl)
        val base = fetched?.second ?: pageUrl
        val page = fetched?.let { SiteIconParser.parse(it.first, base) }
        val manifestIcons = page?.manifestUrl?.let { fetchManifestIcons(it) }.orEmpty()
        return SiteIconParser.candidates(manifestIcons, page, base)
            .take(8)
            .firstNotNullOfOrNull { download(it, 256) }
    }

    /** Manifest icons, largest first, skipping monochrome-only entries. */
    private fun fetchManifestIcons(manifestUrl: String): List<String> = try {
        val body = read(manifestUrl, MAX_HTML_BYTES)
        val icons = body?.let { JSONObject(String(it.first, Charsets.UTF_8)).optJSONArray("icons") }
        (0 until (icons?.length() ?: 0))
            .map { icons!!.getJSONObject(it) }
            .filter { it.optString("purpose", "any") != "monochrome" }
            .sortedByDescending { SiteIconParser.sizeOf(it.optString("sizes")) }
            .mapNotNull { SiteIconParser.resolve(manifestUrl, it.optString("src")) }
    } catch (_: Exception) {
        emptyList()
    }

    private fun fetchPage(url: String): Pair<String, String>? =
        read(url, MAX_HTML_BYTES)?.let { String(it.first, Charsets.UTF_8) to it.second }

    private fun download(url: String, maxEdge: Int): Bitmap? {
        val bytes = read(url, MAX_IMAGE_BYTES)?.first ?: return null
        val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8)
        if (head.contains("<svg") || head.startsWith("<?xml")) return renderSvg(bytes, maxEdge)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?.takeIf { it.width > 1 && it.height > 1 }
    }

    private fun renderSvg(bytes: ByteArray, edge: Int): Bitmap? = try {
        val svg = SVG.getFromInputStream(bytes.inputStream())
        if (svg.documentViewBox == null && svg.documentWidth > 0 && svg.documentHeight > 0) {
            svg.setDocumentViewBox(0f, 0f, svg.documentWidth, svg.documentHeight)
        }
        svg.setDocumentWidth("100%")
        svg.setDocumentHeight("100%")
        Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888).also { svg.renderToCanvas(Canvas(it)) }
    } catch (_: Exception) {
        null
    }

    /** Returns the body (truncated at [limit] bytes) and the URL after redirects. */
    private fun read(url: String, limit: Int): Pair<ByteArray, String>? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", DESKTOP_UA)
            }
            if (conn.responseCode !in 200..299) return null
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            conn.inputStream.use { input ->
                while (out.size() < limit) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    out.write(buffer, 0, count)
                }
            }
            out.toByteArray() to conn.url.toString()
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun pageUrlOf(url: String): String =
        if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"

    private fun hostOf(url: String): String = try {
        (java.net.URI(pageUrlOf(url).replace(" ", "%20")).host ?: "").lowercase()
    } catch (_: Exception) {
        ""
    }
}
