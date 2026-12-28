package com.streamtv.browser.extensions

import android.content.Context
import android.webkit.WebView
import com.streamtv.browser.model.TvExtension
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Userscript & CSS extension engine for StreamDeckTV.
 * Supports built-in TV compatibility extensions as well as custom JS/CSS extensions
 * and standard Userscript metadata blocks.
 */
class ExtensionManager(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val extensions = mutableListOf<TvExtension>()

    init {
        loadExtensions()
    }

    fun getExtensions(): List<TvExtension> = extensions.toList()

    fun toggleExtension(id: String): Boolean {
        val ext = extensions.find { it.id == id } ?: return false
        ext.enabled = !ext.enabled
        saveExtensions()
        return ext.enabled
    }

    fun addCustomExtension(
        name: String,
        description: String,
        matchPattern: String,
        css: String,
        js: String
    ): TvExtension {
        val parsed = parseUserscriptIfPresent(name, description, matchPattern, css, js)
        extensions.add(parsed)
        saveExtensions()
        return parsed
    }

    fun removeExtension(id: String): Boolean {
        val removed = extensions.removeAll { it.id == id && !it.builtIn }
        if (removed) saveExtensions()
        return removed
    }

    /**
     * Injects each enabled matching extension independently into [webView] so a syntax error
     * or trailing comment in one userscript never breaks other extensions.
     */
    fun injectMatchingExtensions(webView: WebView, url: String?) {
        if (url.isNullOrBlank()) return
        val matching = extensions.filter { it.enabled && matchesPattern(url, it.matchPattern) }
        matching.forEach { ext ->
            if (ext.css.isNotBlank()) {
                val safeCss = JSONObject.quote(ext.css)
                val styleId = JSONObject.quote("streamdecktv-ext-css-${ext.id}")
                val cssScript = "(function(){try{" +
                    "if(!document.getElementById($styleId)){" +
                    "var s=document.createElement('style');" +
                    "s.id=$styleId;" +
                    "s.textContent=$safeCss;" +
                    "(document.head||document.documentElement).appendChild(s);" +
                    "}" +
                    "}catch(e){console.warn('StreamDeckTV CSS ext error',e);}})();"
                webView.evaluateJavascript(cssScript, null)
            }
            if (ext.js.isNotBlank()) {
                // Newline before closing IIFE ensures a trailing // comment cannot break the wrapper
                val jsScript = "(function(){\ntry{\n${ext.js}\n}catch(e){console.warn('StreamDeckTV JS ext error',e);}\n})();"
                webView.evaluateJavascript(jsScript, null)
            }
        }
    }

    private fun parseUserscriptIfPresent(
        fallbackName: String,
        fallbackDesc: String,
        fallbackMatch: String,
        css: String,
        js: String
    ): TvExtension {
        var name = fallbackName.ifBlank { "Custom Extension" }
        var desc = fallbackDesc.ifBlank { "User-installed script" }
        var match = fallbackMatch.ifBlank { "*://*/*" }
        var version = "1.0"

        if (js.contains("==UserScript==")) {
            js.lines().forEach { line ->
                val trimmed = line.trim()
                when {
                    trimmed.startsWith("// @name") ->
                        name = trimmed.removePrefix("// @name").trim().ifBlank { name }
                    trimmed.startsWith("// @description") ->
                        desc = trimmed.removePrefix("// @description").trim().ifBlank { desc }
                    trimmed.startsWith("// @match") ->
                        match = trimmed.removePrefix("// @match").trim().ifBlank { match }
                    trimmed.startsWith("// @version") ->
                        version = trimmed.removePrefix("// @version").trim().ifBlank { version }
                }
            }
        }

        return TvExtension(
            id = "custom-${UUID.randomUUID()}",
            name = name,
            description = desc,
            version = version,
            matchPattern = match,
            css = css,
            js = js,
            enabled = true,
            builtIn = false
        )
    }

    private fun loadExtensions() {
        extensions.clear()
        val defaults = builtInExtensions()
        val raw = prefs.getString(KEY_EXTENSIONS, null)
        if (raw == null) {
            extensions.addAll(defaults)
            saveExtensions()
            return
        }

        val savedMap = mutableMapOf<String, Boolean>()
        val customList = mutableListOf<TvExtension>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.getString("id")
                val builtIn = obj.optBoolean("builtIn", false)
                val enabled = obj.optBoolean("enabled", true)
                if (builtIn) {
                    savedMap[id] = enabled
                } else {
                    customList.add(
                        TvExtension(
                            id = id,
                            name = obj.getString("name"),
                            description = obj.optString("description", ""),
                            version = obj.optString("version", "1.0"),
                            matchPattern = obj.optString("matchPattern", "*://*/*"),
                            css = obj.optString("css", ""),
                            js = obj.optString("js", ""),
                            enabled = enabled,
                            builtIn = false
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // Fall back to defaults on parse error
        }

        defaults.forEach { ext ->
            ext.enabled = savedMap[ext.id] ?: ext.enabled
            extensions.add(ext)
        }
        extensions.addAll(customList)
    }

    private fun saveExtensions() {
        val arr = JSONArray()
        extensions.forEach { ext ->
            arr.put(JSONObject().apply {
                put("id", ext.id)
                put("name", ext.name)
                put("description", ext.description)
                put("version", ext.version)
                put("matchPattern", ext.matchPattern)
                put("css", ext.css)
                put("js", ext.js)
                put("enabled", ext.enabled)
                put("builtIn", ext.builtIn)
            })
        }
        prefs.edit().putString(KEY_EXTENSIONS, arr.toString()).apply()
    }

    private fun builtInExtensions(): List<TvExtension> = listOf(
        TvExtension(
            id = "builtin-tv-focus",
            name = "TV Focus Highlighter",
            description = "Adds a thin red-and-white focus ring to links & buttons (skips video sliders).",
            version = "1.1",
            matchPattern = "*://*/*",
            css = """
                a:focus:not([role="slider"]),
                button:focus:not([role="slider"]),
                input:focus,
                select:focus {
                    outline: 1.5px solid #FF2D2D !important;
                    outline-offset: 2px !important;
                    box-shadow: 0 0 8px rgba(255, 255, 255, 0.55) !important;
                }
            """.trimIndent(),
            enabled = true,
            builtIn = true
        ),
        TvExtension(
            id = "builtin-cookie-dismiss",
            name = "Cookie Banner Hider",
            description = "Hides common cookie consent overlays via CSS without clicking Accept.",
            version = "1.0",
            matchPattern = "*://*/*",
            css = """
                [id*="cookie-banner"], [class*="cookie-banner"],
                [id*="cookieConsent"], [class*="cookie-consent"],
                #onetrust-banner-sdk, .fc-consent-root {
                    display: none !important;
                }
            """.trimIndent(),
            enabled = true,
            builtIn = true
        ),
        TvExtension(
            id = "builtin-dark-mode",
            name = "Dark Mode Everywhere",
            description = "Applies a comfortable dark theme to bright websites for living-room TVs.",
            version = "1.0",
            matchPattern = "*://*/*",
            css = """
                html { filter: invert(0.9) hue-rotate(180deg) !important; background: #111 !important; }
                img, video, picture, canvas, iframe { filter: invert(1) hue-rotate(180deg) !important; }
            """.trimIndent(),
            enabled = false,
            builtIn = true
        ),
        TvExtension(
            id = "builtin-yt-clean",
            name = "YouTube TV Enhancer",
            description = "Cleans up distractions and optimizes YouTube video playback on TV.",
            version = "1.0",
            matchPattern = "*://*.youtube.com/*",
            css = """
                .ytp-ce-element, ytd-merch-shelf-renderer, #masthead-ad { display: none !important; }
            """.trimIndent(),
            enabled = true,
            builtIn = true
        )
    )

    companion object {
        private const val PREFS_NAME = "streamtv_extensions"
        private const val KEY_EXTENSIONS = "extensions_json"

        internal fun matchesPattern(url: String, pattern: String): Boolean {
            val clean = pattern.trim()
            if (clean.isEmpty() || clean == "*" || clean == "*://*/*" || clean == "<all_urls>") {
                return true
            }
            val parsedUrl = try {
                java.net.URI(url)
            } catch (_: Exception) {
                return false
            }
            val urlScheme = parsedUrl.scheme?.lowercase() ?: return false
            val urlHost = parsedUrl.host?.lowercase() ?: return false
            val urlPath = (parsedUrl.rawPath?.ifEmpty { "/" } ?: "/")

            val schemeEnd = clean.indexOf("://")
            if (schemeEnd <= 0) {
                return false
            }
            val patScheme = clean.substring(0, schemeEnd).lowercase()
            val afterScheme = clean.substring(schemeEnd + 3)
            val pathStart = afterScheme.indexOf('/')
            val patHost = (if (pathStart >= 0) afterScheme.substring(0, pathStart) else afterScheme).lowercase()
            val patPath = if (pathStart >= 0) afterScheme.substring(pathStart) else "/*"

            // 1. Scheme check
            val schemeOk = when (patScheme) {
                "*" -> urlScheme == "http" || urlScheme == "https"
                else -> urlScheme == patScheme
            }
            if (!schemeOk) return false

            // 2. Host check (exact, "*", or "*.example.com")
            val hostOk = when {
                patHost == "*" -> true
                patHost.startsWith("*.") -> {
                    val base = patHost.removePrefix("*.")
                    urlHost == base || urlHost.endsWith(".$base")
                }
                else -> urlHost == patHost
            }
            if (!hostOk) return false

            // 3. Path check (wildcard "*" supported inside path only)
            val pathRegex = buildString {
                append("^")
                patPath.forEach { ch ->
                    when (ch) {
                        '*' -> append(".*")
                        '.', '?', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|', '\\' -> {
                            append('\\').append(ch)
                        }
                        else -> append(ch)
                    }
                }
                append("$")
            }
            return try {
                Regex(pathRegex, RegexOption.IGNORE_CASE).matches(urlPath)
            } catch (_: Exception) {
                false
            }
        }
    }
}
