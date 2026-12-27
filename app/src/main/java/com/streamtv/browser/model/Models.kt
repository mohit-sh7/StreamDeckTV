package com.streamtv.browser.model

import android.webkit.WebView

data class Bookmark(
    val id: String,
    val title: String,
    val url: String,
    val accentHex: String = "#00D4FF"
)

data class InstalledApp(
    val id: String,
    val title: String,
    val url: String,
    val iconUrl: String? = null
)

data class HistoryEntry(
    val id: String,
    val title: String,
    val url: String,
    val timestamp: Long
)

data class BrowserTab(
    val id: String,
    var title: String = "Home",
    var url: String = "",
    var isHome: Boolean = true,
    var detectedStreamUrl: String? = null,
    var webView: WebView? = null
)

data class TvExtension(
    val id: String,
    val name: String,
    val description: String,
    val version: String = "1.0",
    val matchPattern: String = "*://*/*",
    val css: String = "",
    val js: String = "",
    var enabled: Boolean = true,
    val builtIn: Boolean = false
)
