package com.streamtv.browser.browser

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Pure-Kotlin Brave-precedence rule engine & parser (unit-testable without Android framework).
 * Precedence order (matching brave/adblock-rust):
 *   1. $important block rules (highest priority, override @@ exceptions)
 *   2. $redirect block rules (return harmless stub: noopjs, noopcss, noopjson, 1x1-transparent.gif)
 *   3. Standard block rules
 *   4. @@ exception rules (override non-important block rules)
 *
 * Main-frame navigation ("document") is never blocked.
 */
object AdBlockRules {

    data class ParsedEasyList(
        val domains: Set<String>,
        val urlSubstrings: Set<String>,
        val cosmeticSelectors: Set<String>,
        val networkRules: List<NetworkRule> = emptyList(),
        val exceptionRules: List<NetworkRule> = emptyList(),
        val cosmeticRules: List<CosmeticRule> = emptyList(),
        val proceduralRules: List<ProceduralRule> = emptyList()
    )

    data class NetworkRule(
        val raw: String,
        val isException: Boolean = false,
        val isImportant: Boolean = false,
        val isThirdPartyOnly: Boolean = false,
        val isFirstPartyOnly: Boolean = false,
        val redirect: String? = null,
        val removeParam: String? = null,
        val domainAnchor: String? = null,
        val urlPattern: String = "",
        val includedDomains: Set<String> = emptySet(),
        val excludedDomains: Set<String> = emptySet(),
        val allowedTypes: Set<String> = emptySet()
    )

    data class CosmeticRule(
        val domains: Set<String>,
        val excludedDomains: Set<String>,
        val selector: String,
        val isException: Boolean = false
    ) {
        val isGeneric: Boolean get() = domains.isEmpty()
    }

    data class ProceduralRule(
        val domains: Set<String>,
        val selector: String,
        val kind: String, // "has-text", "upward", "remove"
        val arg: String
    )

    data class MatchDecision(
        val blocked: Boolean = false,
        val important: Boolean = false,
        val redirect: String? = null,
        val matchedRule: String? = null,
        val strippedUrl: String? = null,
        val isException: Boolean = false
    )

    private val TRACKING_PARAMS = setOf("fbclid", "gclid", "msclkid", "dclid", "yclid", "twclid")
    private val SEARCH_ENGINE_HOSTS = setOf(
        "google.com", "www.google.com", "bing.com", "www.bing.com",
        "search.yahoo.com", "duckduckgo.com", "www.duckduckgo.com"
    )
    private val BOUNCE_REDIRECT_HOSTS = mapOf(
        "l.facebook.com" to "u",
        "lm.facebook.com" to "u",
        "out.reddit.com" to "url",
        "www.google.com" to "url"
    )

    fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            URI(url).host?.lowercase()?.removeSuffix(".")
        } catch (_: Exception) {
            null
        }
    }

    fun isHotstarHost(urlOrHost: String?): Boolean {
        if (urlOrHost.isNullOrBlank()) return false
        val host = if (urlOrHost.contains("://")) extractHost(urlOrHost) ?: "" else urlOrHost.lowercase()
        return host == "hotstar.com" || host.endsWith(".hotstar.com")
    }

    fun isSearchEngineHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val lower = host.lowercase()
        return SEARCH_ENGINE_HOSTS.any { lower == it || lower.endsWith(".$it") }
    }

    fun isThirdParty(requestUrl: String, sourceUrl: String): Boolean {
        val reqHost = extractHost(requestUrl) ?: return false
        val srcHost = extractHost(sourceUrl) ?: return false
        return baseDomain(reqHost) != baseDomain(srcHost)
    }

    private fun baseDomain(host: String): String {
        val parts = host.lowercase().split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return parts.joinToString(".")
        val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (lastTwo in setOf("co.uk", "co.in", "org.in", "com.au", "co.jp") && parts.size >= 3) {
            "${parts[parts.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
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
        return lowerUrl.contains("imasdk.googleapis.com") || lowerUrl.contains("/ima3.js")
    }

    fun isHotstarAdImpression(lowerUrl: String): Boolean {
        return isHotstarHost(lowerUrl) && (
            lowerUrl.contains("ad-beacon") ||
                lowerUrl.contains("/impression") ||
                lowerUrl.contains("/ad_impression") ||
                lowerUrl.contains("/vast/") ||
                lowerUrl.contains("bifrost.hotstar.com")
            )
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
            if (lowerUrl.contains("&adformat=") || lowerUrl.contains("?adformat=")) {
                return true
            }
        }
        return false
    }

    fun stripTrackingParams(url: String, extraRemoveParams: Set<String> = emptySet()): String {
        val qIdx = url.indexOf('?')
        if (qIdx == -1) return url
        val fragIdx = url.indexOf('#', qIdx)
        val base = url.substring(0, qIdx)
        val query = if (fragIdx == -1) url.substring(qIdx + 1) else url.substring(qIdx + 1, fragIdx)
        val frag = if (fragIdx == -1) "" else url.substring(fragIdx)
        if (query.isEmpty()) return url

        val kept = query.split('&').filter { pair ->
            if (pair.isEmpty()) return@filter false
            val key = pair.substringBefore('=').lowercase()
            !(key in TRACKING_PARAMS || key.startsWith("utm_") || key in extraRemoveParams)
        }
        return if (kept.isEmpty()) "$base$frag" else "$base?${kept.joinToString("&")}$frag"
    }

    fun unwrapBounceRedirect(url: String): String {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return url
        }
        val host = uri.host?.lowercase() ?: return url
        val paramName = BOUNCE_REDIRECT_HOSTS[host] ?: return url
        if (host == "www.google.com" && uri.path != "/url") return url
        val query = uri.rawQuery ?: return url
        for (pair in query.split('&')) {
            val k = pair.substringBefore('=')
            if (k == paramName) {
                val rawVal = pair.substringAfter('=', "")
                val decoded = try {
                    URLDecoder.decode(rawVal, "UTF-8")
                } catch (_: Exception) {
                    return url
                }
                if (decoded.startsWith("https://") || decoded.startsWith("http://")) {
                    return decoded
                }
            }
        }
        return url
    }

    fun parseRuleLine(rawLine: String): NetworkRule? {
        var rule = rawLine.trim()
        if (rule.isEmpty() || rule.startsWith("!") || rule.startsWith("[")) return null
        if (rule.contains("##") || rule.contains("#@#") || rule.contains("#?#")) return null

        val isException = rule.startsWith("@@")
        if (isException) rule = rule.removePrefix("@@")

        var optionsPart = ""
        val dollarIdx = rule.lastIndexOf('$')
        if (dollarIdx != -1) {
            optionsPart = rule.substring(dollarIdx + 1)
            rule = rule.substring(0, dollarIdx)
        }

        var isImportant = false
        var isThirdParty = false
        var isFirstParty = false
        var redirect: String? = null
        var removeParam: String? = null
        val includedDomains = mutableSetOf<String>()
        val excludedDomains = mutableSetOf<String>()
        val allowedTypes = mutableSetOf<String>()

        if (optionsPart.isNotEmpty()) {
            optionsPart.split(',').forEach { rawOpt ->
                val opt = rawOpt.trim().lowercase()
                when {
                    opt == "important" -> isImportant = true
                    opt == "third-party" || opt == "3p" -> isThirdParty = true
                    opt == "~third-party" || opt == "first-party" || opt == "1p" -> isFirstParty = true
                    opt.startsWith("redirect=") -> redirect = opt.removePrefix("redirect=").trim()
                    opt.startsWith("redirect-rule=") -> redirect = opt.removePrefix("redirect-rule=").trim()
                    opt.startsWith("removeparam=") -> removeParam = opt.removePrefix("removeparam=").trim()
                    opt.startsWith("domain=") -> {
                        opt.removePrefix("domain=").split('|').forEach { d ->
                            val clean = d.trim()
                            if (clean.startsWith("~")) {
                                excludedDomains.add(clean.removePrefix("~"))
                            } else if (clean.isNotEmpty()) {
                                includedDomains.add(clean)
                            }
                        }
                    }
                    opt in setOf("script", "stylesheet", "image", "xmlhttprequest", "xhr", "media", "subdocument", "font") -> {
                        allowedTypes.add(if (opt == "xhr") "xmlhttprequest" else opt)
                    }
                }
            }
        }

        var domainAnchor: String? = null
        var pattern = rule
        if (pattern.startsWith("||")) {
            val rest = pattern.removePrefix("||")
            domainAnchor = rest.substringBefore("^").substringBefore("/").substringBefore("*").lowercase().trim()
            pattern = rest.replace("^", "")
        } else {
            pattern = pattern.replace("^", "")
        }

        return NetworkRule(
            raw = rawLine.trim(),
            isException = isException,
            isImportant = isImportant,
            isThirdPartyOnly = isThirdParty,
            isFirstPartyOnly = isFirstParty,
            redirect = redirect,
            removeParam = removeParam,
            domainAnchor = domainAnchor?.takeIf { it.contains('.') },
            urlPattern = pattern.lowercase().replace("*", ""),
            includedDomains = includedDomains,
            excludedDomains = excludedDomains,
            allowedTypes = allowedTypes
        )
    }

    fun parseEasyList(rawText: String): ParsedEasyList {
        val domains = mutableSetOf<String>()
        val urlSubstrings = mutableSetOf<String>()
        val cosmeticSelectors = mutableSetOf<String>()
        val networkRules = mutableListOf<NetworkRule>()
        val exceptionRules = mutableListOf<NetworkRule>()
        val cosmeticRules = mutableListOf<CosmeticRule>()
        val proceduralRules = mutableListOf<ProceduralRule>()

        rawText.lineSequence().forEach { line ->
            val rule = line.trim()
            if (rule.isEmpty() || rule.startsWith("!") || rule.startsWith("[")) return@forEach

            // Cosmetic & procedural filters
            when {
                rule.contains("#@#") -> {
                    val domainPart = rule.substringBefore("#@#")
                    val sel = rule.substringAfter("#@#").trim()
                    val inc = domainPart.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
                    if (sel.isNotEmpty()) cosmeticRules.add(CosmeticRule(inc, emptySet(), sel, isException = true))
                    return@forEach
                }
                rule.contains("##") -> {
                    val domainPart = rule.substringBefore("##")
                    val sel = rule.substringAfter("##").trim()
                    if (sel.isEmpty()) return@forEach
                    val inc = mutableSetOf<String>()
                    val exc = mutableSetOf<String>()
                    if (domainPart.isNotEmpty()) {
                        domainPart.split(',').forEach { d ->
                            val clean = d.trim().lowercase()
                            if (clean.startsWith("~")) exc.add(clean.removePrefix("~"))
                            else if (clean.isNotEmpty()) inc.add(clean)
                        }
                    }
                    when {
                        sel.contains(":has-text(") -> {
                            val base = sel.substringBefore(":has-text(").ifBlank { "*" }
                            val arg = sel.substringAfter(":has-text(").substringBeforeLast(")")
                            proceduralRules.add(ProceduralRule(inc, base, "has-text", arg))
                        }
                        sel.contains(":upward(") -> {
                            val base = sel.substringBefore(":upward(").ifBlank { "*" }
                            val arg = sel.substringAfter(":upward(").substringBeforeLast(")")
                            proceduralRules.add(ProceduralRule(inc, base, "upward", arg))
                        }
                        sel.endsWith(":remove()") -> {
                            val base = sel.removeSuffix(":remove()").ifBlank { "*" }
                            proceduralRules.add(ProceduralRule(inc, base, "remove", ""))
                        }
                        else -> {
                            cosmeticRules.add(CosmeticRule(inc, exc, sel))
                            if (inc.isEmpty() && exc.isEmpty()) cosmeticSelectors.add(sel)
                        }
                    }
                    return@forEach
                }
            }

            val parsed = parseRuleLine(rule) ?: return@forEach
            if (parsed.isException) {
                exceptionRules.add(parsed)
            } else {
                networkRules.add(parsed)
                // Only add plain host-only block rules to legacy domain set so optioned/exception/path
                // rules are never flattened into blunt domain blocks.
                val isPlainDomainRule = parsed.domainAnchor != null &&
                    !parsed.isImportant &&
                    !parsed.isThirdPartyOnly &&
                    !parsed.isFirstPartyOnly &&
                    parsed.redirect == null &&
                    parsed.removeParam == null &&
                    parsed.includedDomains.isEmpty() &&
                    parsed.excludedDomains.isEmpty() &&
                    parsed.allowedTypes.isEmpty() &&
                    !parsed.urlPattern.contains("/")
                if (isPlainDomainRule) {
                    domains.add(parsed.domainAnchor!!)
                } else if (parsed.domainAnchor == null && parsed.urlPattern.length >= 5 &&
                    parsed.removeParam == null && parsed.redirect == null &&
                    parsed.includedDomains.isEmpty() && !parsed.isThirdPartyOnly
                ) {
                    urlSubstrings.add(parsed.urlPattern)
                }
            }
        }
        return ParsedEasyList(
            domains = domains,
            urlSubstrings = urlSubstrings,
            cosmeticSelectors = cosmeticSelectors,
            networkRules = networkRules,
            exceptionRules = exceptionRules,
            cosmeticRules = cosmeticRules,
            proceduralRules = proceduralRules
        )
    }

    /**
     * Evaluates a request using Brave precedence:
     *   1. Never block main-frame "document" navigation.
     *   2. Apply $removeparam rules.
     *   3. $important block rules (always win over @@ exceptions).
     *   4. @@ exception rules (override non-important block/redirect rules).
     *   5. $redirect block rules.
     *   6. Standard block rules.
     */
    fun evaluateRequest(
        requestUrl: String,
        sourceUrl: String,
        requestType: String,
        parsed: ParsedEasyList,
        aggressiveMode: Boolean = false
    ): MatchDecision {
        val type = requestType.lowercase()
        val lowerReq = requestUrl.lowercase()
        val reqHost = extractHost(lowerReq) ?: return MatchDecision()
        val srcHost = extractHost(sourceUrl) ?: ""
        val thirdParty = srcHost.isNotEmpty() && isThirdParty(lowerReq, sourceUrl)

        // Apply $removeparam even on main-frame document navigations
        val extraRemoveParams = mutableSetOf<String>()
        for (rule in parsed.networkRules) {
            if (rule.removeParam != null && ruleMatchesContext(rule, lowerReq, reqHost, srcHost, thirdParty, type)) {
                extraRemoveParams.add(rule.removeParam)
            }
        }
        val stripped = stripTrackingParams(requestUrl, extraRemoveParams)
        val strippedChanged = stripped != requestUrl

        // Never block main-frame navigation
        if (type == "document") {
            return MatchDecision(blocked = false, strippedUrl = if (strippedChanged) stripped else null)
        }

        // 1. $important block rules win over @@ exceptions
        for (rule in parsed.networkRules) {
            if (rule.isImportant && rule.removeParam == null &&
                ruleMatchesContext(rule, lowerReq, reqHost, srcHost, thirdParty, type)
            ) {
                return MatchDecision(
                    blocked = true,
                    important = true,
                    redirect = rule.redirect,
                    matchedRule = rule.raw,
                    strippedUrl = if (strippedChanged) stripped else null
                )
            }
        }

        // 2. @@ exception rules override non-important block/redirect rules
        for (exc in parsed.exceptionRules) {
            if (ruleMatchesContext(exc, lowerReq, reqHost, srcHost, thirdParty, type)) {
                return MatchDecision(
                    blocked = false,
                    isException = true,
                    matchedRule = exc.raw,
                    strippedUrl = if (strippedChanged) stripped else null
                )
            }
        }

        // 3. $redirect rules
        for (rule in parsed.networkRules) {
            if (!rule.isImportant && rule.redirect != null && rule.removeParam == null &&
                ruleMatchesContext(rule, lowerReq, reqHost, srcHost, thirdParty, type)
            ) {
                return MatchDecision(
                    blocked = true,
                    redirect = rule.redirect,
                    matchedRule = rule.raw,
                    strippedUrl = if (strippedChanged) stripped else null
                )
            }
        }

        // 4. Standard block rules (in Standard mode skip generic first-party unless rule says 1p)
        for (rule in parsed.networkRules) {
            if (!rule.isImportant && rule.redirect == null && rule.removeParam == null &&
                ruleMatchesContext(rule, lowerReq, reqHost, srcHost, thirdParty, type)
            ) {
                if (!aggressiveMode && !thirdParty && !rule.isFirstPartyOnly && rule.includedDomains.isEmpty()) {
                    // Allow non-explicit first-party matches in Standard mode
                    continue
                }
                return MatchDecision(
                    blocked = true,
                    matchedRule = rule.raw,
                    strippedUrl = if (strippedChanged) stripped else null
                )
            }
        }

        return MatchDecision(blocked = false, strippedUrl = if (strippedChanged) stripped else null)
    }

    private fun ruleMatchesContext(
        rule: NetworkRule,
        lowerReq: String,
        reqHost: String,
        srcHost: String,
        thirdParty: Boolean,
        type: String
    ): Boolean {
        if (rule.isThirdPartyOnly && !thirdParty) return false
        if (rule.isFirstPartyOnly && thirdParty) return false
        if (rule.allowedTypes.isNotEmpty() && type !in rule.allowedTypes) return false
        if (rule.excludedDomains.any { srcHost == it || srcHost.endsWith(".$it") }) return false
        if (rule.includedDomains.isNotEmpty() &&
            rule.includedDomains.none { srcHost == it || srcHost.endsWith(".$it") }
        ) {
            return false
        }
        return if (rule.domainAnchor != null) {
            val hostOk = isHostBlocked(reqHost, setOf(rule.domainAnchor))
            if (!hostOk) return false
            if (rule.urlPattern.length > rule.domainAnchor.length) {
                lowerReq.contains(rule.urlPattern)
            } else {
                true
            }
        } else {
            rule.urlPattern.isNotEmpty() && lowerReq.contains(rule.urlPattern)
        }
    }

    fun stubForRedirect(redirectName: String): Pair<String, ByteArray>? {
        return when (redirectName.lowercase()) {
            "noopjs", "noop.js", "empty" ->
                "application/javascript" to "/* StreamDeckTV noopjs */".toByteArray()
            "noopcss", "noop.css" ->
                "text/css" to "/* StreamDeckTV noopcss */".toByteArray()
            "noopjson", "noop.json" ->
                "application/json" to "{}".toByteArray()
            "1x1-transparent.gif", "1x1.gif", "noop.gif" ->
                "image/gif" to byteArrayOf(
                    0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00,
                    0x80.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
                    0x21, 0xF9.toByte(), 0x04, 0x01, 0x00, 0x00, 0x00, 0x00,
                    0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
                    0x02, 0x02, 0x44, 0x01, 0x00, 0x3B
                )
            else -> null
        }
    }

    fun validateFilterList(rawText: String, minRules: Int = 5): Boolean {
        val trimmed = rawText.trim()
        if (trimmed.length < 20) return false
        val ruleCount = trimmed.lineSequence().count { line ->
            val t = line.trim()
            t.isNotEmpty() && !t.startsWith("!") && !t.startsWith("[")
        }
        return ruleCount >= minRules
    }
}
