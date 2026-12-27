package com.streamtv.browser.player

import java.net.URI

/**
 * Detects HLS (.m3u8), DASH (.mpd), and direct video streams from WebView network requests
 * so they can be handed off to the native Media3/ExoPlayer for smooth TV playback.
 */
object StreamSniffer {

    fun isStreamUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val path = try {
            URI(url).path?.lowercase()
        } catch (_: Exception) {
            null
        } ?: url.substringBefore('?').substringBefore('#').lowercase()

        return path.endsWith(".m3u8") ||
            path.endsWith(".mpd") ||
            path.endsWith(".mp4") ||
            path.endsWith(".mkv") ||
            path.endsWith(".webm")
    }
}
