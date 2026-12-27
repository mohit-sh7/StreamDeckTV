package com.streamtv.browser.extensions

import android.content.Context
import android.webkit.WebView
import com.streamtv.browser.model.TvExtension
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Userscript & Web Extension engine for StreamTV Browser.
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
     * Injects all enabled extensions whose matchPattern matches [url] into [webView].
     */
    fun injectMatchingExtensions(webView: WebView, url: String?) {
        if (url.isNullOrBlank()) return
        val matching = extensions.filter { it.enabled && matchesPattern(url, it.matchPattern) }
        if (matching.isEmpty()) return

        val scriptBuilder = StringBuilder()
        scriptBuilder.append("(function(){try{")
        matching.forEach { ext ->
            if (ext.css.isNotBlank()) {
                val safeCss = JSONObject.quote(ext.css)
                val styleId = JSONObject.quote("streamtv-ext-css-${ext.id}")
                scriptBuilder.append(
                    "if(!document.getElementById($styleId)){" +
                        "var s=document.createElement('style');" +
                        "s.id=$styleId;" +
                        "s.textContent=$safeCss;" +
                        "(document.head||document.documentElement).appendChild(s);" +
                        "}"
                )
            }
            if (ext.js.isNotBlank()) {
                scriptBuilder.append("try{${ext.js}}catch(e){console.warn('StreamTV ext error',e);}")
            }
        }
        scriptBuilder.append("}catch(err){console.warn('StreamTV injector error',err);}})();")
        webView.evaluateJavascript(scriptBuilder.toString(), null)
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

    private fun matchesPattern(url: String, pattern: String): Boolean {
        val clean = pattern.trim()
        if (clean.isEmpty() || clean == "*" || clean == "*://*/*" || clean == "<all_urls>") {
            return true
        }
        val regexStr = buildString {
            append("^")
            clean.forEach { ch ->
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
            Regex(regexStr, RegexOption.IGNORE_CASE).containsMatchIn(url)
        } catch (_: Exception) {
            url.contains(clean, ignoreCase = true)
        }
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
            description = "Adds high-contrast cyan focus rings to links & buttons for 10-foot viewing.",
            version = "1.0",
            matchPattern = "*://*/*",
            css = """
                a:focus, button:focus, input:focus, select:focus, [tabindex]:focus {
                    outline: 3px solid #00D4FF !important;
                    outline-offset: 2px !important;
                    box-shadow: 0 0 12px rgba(0, 212, 255, 0.7) !important;
                }
            """.trimIndent(),
            enabled = true,
            builtIn = true
        ),
        TvExtension(
            id = "builtin-cookie-dismiss",
            name = "Cookie Banner Auto-Dismiss",
            description = "Automatically hides common cookie consent popups so TV browsing stays smooth.",
            version = "1.0",
            matchPattern = "*://*/*",
            css = """
                [id*="cookie-banner"], [class*="cookie-banner"],
                [id*="cookieConsent"], [class*="cookie-consent"],
                #onetrust-banner-sdk, .fc-consent-root {
                    display: none !important;
                }
            """.trimIndent(),
            js = """
                var selectors = ['[aria-label*="Accept" i]', 'button[id*="accept" i]', '#onetrust-accept-btn-handler'];
                selectors.forEach(function(sel){
                    var btn = document.querySelector(sel);
                    if(btn) btn.click();
                });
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
    }
}
