package com.streamtv.browser.model

import android.webkit.WebView

/**
 * Represents a pinned website shortcut shown on the TV home screen
 * and mirrored to the Android TV Preview Channel.
 */
data class Bookmark(
    val id: String,
    val title: String,
    val url: String,
    val accentHex: String = "#00D4FF"
)

/**
 * Represents a website installed as a standalone full-screen app card
 * in the "Your apps" row on the home screen.
 */
data class InstalledApp(
    val id: String,
    val title: String,
    val url: String,
    val iconUrl: String? = null
)

/**
 * Single visited page record persisted by [com.streamtv.browser.data.BrowserStorage].
 */
data class HistoryEntry(
    val id: String,
    val title: String,
    val url: String,
    val timestamp: Long
)

/**
 * Runtime state for an open browser tab. [webView] is lazily created or
 * detached under memory pressure while metadata remains in memory.
 */
data class BrowserTab(
    val id: String,
    var title: String = "Home",
    var url: String = "",
    var isHome: Boolean = true,
    var detectedStreamUrl: String? = null,
    var webView: WebView? = null
)

/**
 * User or built-in CSS/JS userscript injected independently per matching URL
 * so a syntax error in one extension cannot break others on the same page.
 */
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
