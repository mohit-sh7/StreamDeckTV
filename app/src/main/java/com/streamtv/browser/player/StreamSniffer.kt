package com.streamtv.browser.player

import android.net.Uri

/**
 * Detects HLS (.m3u8), DASH (.mpd), and direct video streams from WebView network requests
 * so they can be handed off to the native Media3/ExoPlayer for smooth TV playback.
 */
object StreamSniffer {

    fun isStreamUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val path = Uri.parse(url).path?.lowercase() ?: url.lowercase()
        return path.contains(".m3u8") ||
            path.contains(".mpd") ||
            path.endsWith(".mp4") ||
            path.endsWith(".mkv") ||
            path.endsWith(".webm")
    }
}
