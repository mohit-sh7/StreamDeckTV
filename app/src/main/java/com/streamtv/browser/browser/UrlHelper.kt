package com.streamtv.browser.browser

import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/**
 * Normalizes address-bar and search inputs, distinguishing URLs with paths or ports
 * from search queries and defaulting private LAN hosts to http://.
 */
object UrlHelper {

    fun normalizeInputToUrl(input: String, searchUrlPrefix: String): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return searchUrlPrefix

        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return trimmed
        }

        if (!trimmed.contains(" ") && looksLikeAddress(trimmed)) {
            val host = extractHostFromInput(trimmed)
            val scheme = if (isPrivateLanHost(host)) "http" else "https"
            return "$scheme://$trimmed"
        }

        return "$searchUrlPrefix${URLEncoder.encode(trimmed, "UTF-8")}"
    }

    private fun looksLikeAddress(value: String): Boolean {
        val hostPart = extractHostFromInput(value)
        if (hostPart.isEmpty()) return false
        if (hostPart.equals("localhost", ignoreCase = true)) return true
        if (hostPart.contains(".")) {
            val tldOrOctet = hostPart.substringAfterLast('.')
            if (tldOrOctet.isNotEmpty() && !value.endsWith(".")) return true
        }
        return value.contains(":") && value.substringAfter(":").substringBefore("/").toIntOrNull() != null
    }

    private fun extractHostFromInput(value: String): String {
        val withoutPath = value.substringBefore('/').substringBefore('?').substringBefore('#')
        return if (withoutPath.startsWith("[")) {
            withoutPath.substringAfter('[').substringBefore(']')
        } else {
            withoutPath.substringBefore(':')
        }
    }

    fun isPrivateLanHost(rawHost: String?): Boolean {
        val host = rawHost?.trim()?.lowercase(Locale.ROOT)?.removePrefix("[")?.removeSuffix("]")
            ?: return false
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "::1") return true
        if (host.endsWith(".local") || host.endsWith(".lan") ||
            host.endsWith(".home") || host.endsWith(".internal")
        ) {
            return true
        }

        val parts = host.split('.')
        if (parts.size == 4) {
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            val (a, b) = octets[0] to octets[1]
            return a == 10 ||
                a == 127 ||
                (a == 192 && b == 168) ||
                (a == 172 && b in 16..31) ||
                (a == 169 && b == 254)
        }
        return false
    }

    fun isPrivateLanUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return try {
            isPrivateLanHost(URI(url).host)
        } catch (_: Exception) {
            false
        }
    }

    fun upgradePublicHttpToHttps(url: String): String {
        if (!url.startsWith("http://", ignoreCase = true)) return url
        return if (isPrivateLanUrl(url)) url else "https://" + url.substring(7)
    }
}
