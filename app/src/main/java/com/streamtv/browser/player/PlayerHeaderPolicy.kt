package com.streamtv.browser.player

import java.net.URI
import java.util.Locale

/**
 * Pure-Kotlin helper that decides which HTTP headers (Referer, User-Agent, Cookie)
 * are safe to attach when handing a stream URL to ExoPlayer.
 * Cookies are only attached when the stream host matches the source page host or shares
 * the same registrable domain, preventing cookie leaks to unrelated third-party CDNs.
 */
object PlayerHeaderPolicy {

    fun buildHeaders(
        streamUrl: String,
        sourcePageUrl: String?,
        userAgent: String?,
        cookiesForStream: String?
    ): Map<String, String> {
        val headers = linkedMapOf<String, String>()
        if (!userAgent.isNullOrBlank()) {
            headers["User-Agent"] = userAgent
        }
        if (!sourcePageUrl.isNullOrBlank()) {
            headers["Referer"] = sourcePageUrl
            if (!cookiesForStream.isNullOrBlank() && shouldShareCookies(sourcePageUrl, streamUrl)) {
                headers["Cookie"] = cookiesForStream
            }
        }
        return headers
    }

    fun shouldShareCookies(sourcePageUrl: String?, streamUrl: String?): Boolean {
        val pageHost = extractHost(sourcePageUrl) ?: return false
        val streamHost = extractHost(streamUrl) ?: return false
        if (pageHost == streamHost) return true
        val pageBase = registrableDomain(pageHost)
        val streamBase = registrableDomain(streamHost)
        return pageBase.isNotEmpty() && pageBase == streamBase
    }

    private fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            URI(url).host?.lowercase(Locale.ROOT)?.trimEnd('.')
        } catch (_: Exception) {
            null
        }
    }

    private fun registrableDomain(host: String): String {
        val parts = host.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return host
        val secondLast = parts[parts.size - 2]
        val last = parts.last()
        val isTwoPartTld = last.length == 2 && secondLast in setOf("co", "com", "org", "net", "gov", "ac")
        val takeCount = if (isTwoPartTld && parts.size >= 3) 3 else 2
        return parts.takeLast(takeCount).joinToString(".")
    }
}
