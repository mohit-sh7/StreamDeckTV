package com.streamtv.browser.browser

import java.net.URI
import java.net.URLEncoder

/**
 * Normalizes browser address-bar input while rejecting non-web URL schemes.
 * Keep this pure and separately testable from the Android UI.
 */
object BrowserUrlPolicy {

    fun normalize(input: String, searchUrlPrefix: String): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return searchUrlPrefix + URLEncoder.encode("", "UTF-8")

        val lower = trimmed.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            val host = try {
                URI(trimmed).host
            } catch (_: Exception) {
                null
            }
            if (!host.isNullOrBlank()) {
                val normalizedScheme = if (lower.startsWith("http://")) "https://" else "https://"
                val rest = trimmed.substringAfter("://")
                return normalizedScheme + rest
            }
            return searchUrlPrefix + URLEncoder.encode(trimmed, "UTF-8")
        }

        val firstSegment = trimmed.substringBefore(':').lowercase()
        if (trimmed.contains(':') &&
            (firstSegment == "javascript" || firstSegment == "file" ||
                firstSegment == "data" || firstSegment == "content" ||
                firstSegment == "intent")
        ) {
            return searchUrlPrefix + URLEncoder.encode(trimmed, "UTF-8")
        }

        val looksLikeHost = trimmed.contains('.') &&
            !trimmed.contains(' ') &&
            !trimmed.contains('/')
        val isLocalHost = trimmed.equals("localhost", ignoreCase = true) ||
            trimmed.startsWith("localhost:")

        return if (looksLikeHost || isLocalHost) {
            "https://$trimmed"
        } else {
            searchUrlPrefix + URLEncoder.encode(trimmed, "UTF-8")
        }
    }

    fun isSafeWebUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        if (!lower.startsWith("https://")) return false
        return try {
            !URI(url).host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }
}
