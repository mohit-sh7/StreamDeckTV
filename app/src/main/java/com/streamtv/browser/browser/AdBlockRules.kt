package com.streamtv.browser.browser

import java.net.URI

/**
 * Pure-Kotlin host, URL-pattern, and EasyList rule matcher for unit testing and AdBlocker.
 */
internal object AdBlockRules {

    data class ParsedEasyList(
        val domains: Set<String>,
        val urlSubstrings: Set<String>,
        val cosmeticSelectors: Set<String>
    )

    fun extractHost(url: String): String? {
        return try {
            URI(url).host?.lowercase()
        } catch (_: Exception) {
            null
        }
    }

    fun isHotstarAdRequest(lowerUrl: String): Boolean {
        val host = extractHost(lowerUrl) ?: ""
        if (host.endsWith("hotstar.com")) {
            if (host.startsWith("bifrost.") ||
                host.startsWith("hes.") ||
                host.startsWith("persona.") ||
                host.startsWith("adserver.") ||
                host.startsWith("ads.")
            ) {
                return true
            }
            if (lowerUrl.contains("/vast/") ||
                lowerUrl.contains("/vmap/") ||
                lowerUrl.contains("/ssai/") ||
                lowerUrl.contains("/adbreak") ||
                lowerUrl.contains("/ad-beacon") ||
                lowerUrl.contains("/ads/v1/")
            ) {
                return true
            }
        }
        return lowerUrl.contains("imasdk.googleapis.com") ||
            lowerUrl.contains("/ima3.js")
    }

    fun isYouTubeAdRequest(lowerUrl: String): Boolean {
        if (lowerUrl.contains("youtube.com/")) {
            if (lowerUrl.contains("/api/stats/ads") ||
                lowerUrl.contains("/api/stats/atr") ||
                lowerUrl.contains("/pagead/") ||
                lowerUrl.contains("/ptracking") ||
                lowerUrl.contains("/get_midroll_info") ||
                lowerUrl.contains("/youtubei/v1/log_event")
            ) {
                return true
            }
        }
        if (lowerUrl.contains("googlevideo.com/videoplayback")) {
            if (lowerUrl.contains("&oad=") ||
                lowerUrl.contains("?oad=") ||
                lowerUrl.contains("&ctier=l") ||
                lowerUrl.contains("&adformat=")
            ) {
                return true
            }
        }
        return false
    }

    fun isHostBlocked(host: String, blockedHosts: Set<String>): Boolean {
        var current = host.lowercase()
        while (current.contains('.')) {
            if (blockedHosts.contains(current)) return true
            val dotIndex = current.indexOf('.')
            if (dotIndex == -1 || dotIndex + 1 >= current.length) break
            current = current.substring(dotIndex + 1)
        }
        return false
    }

    fun parseEasyList(rawText: String): ParsedEasyList {
        val domains = mutableSetOf<String>()
        val urlSubstrings = mutableSetOf<String>()
        val cosmeticSelectors = mutableSetOf<String>()

        rawText.lineSequence().forEach { line ->
            val rule = line.trim()
            if (rule.isEmpty() || rule.startsWith("!") || rule.startsWith("[")) return@forEach
            when {
                rule.startsWith("##") -> {
                    val sel = rule.removePrefix("##").trim()
                    if (sel.isNotEmpty()) cosmeticSelectors.add(sel)
                }
                rule.startsWith("||") -> {
                    val host = rule.removePrefix("||")
                        .substringBefore("^")
                        .substringBefore("/")
                        .substringBefore("$")
                        .lowercase()
                        .trim()
                    if (host.contains('.')) domains.add(host)
                }
                !rule.startsWith("@@") && rule.length >= 5 -> {
                    val clean = rule.substringBefore("$").replace("*", "")
                    if (clean.length >= 5) urlSubstrings.add(clean.lowercase())
                }
            }
        }
        return ParsedEasyList(domains, urlSubstrings, cosmeticSelectors)
    }
}
