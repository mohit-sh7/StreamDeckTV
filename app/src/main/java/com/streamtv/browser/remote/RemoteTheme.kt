package com.streamtv.browser.remote

import com.streamtv.browser.ui.ThemeManager

/** Translates a TV design into the CSS the phone remote mirrors. */
object RemoteTheme {

    /** Converts Android #AARRGGBB to CSS; #RRGGBB passes through. */
    fun css(hex: String): String {
        if (hex.length != 9) return hex
        val v = hex.substring(1).toLong(16)
        val alpha = ((v shr 24) and 0xFF) / 255.0
        return "rgba(${(v shr 16) and 0xFF},${(v shr 8) and 0xFF},${v and 0xFF},${"%.2f".format(java.util.Locale.US, alpha)})"
    }

    fun backgroundImage(theme: ThemeManager.UiTheme): String = when (theme) {
        ThemeManager.UiTheme.GLASS ->
            "radial-gradient(circle at 18% 32%, rgba(235, 65, 130, 0.78) 0%, transparent 45%)," +
                "radial-gradient(circle at 82% 28%, rgba(115, 70, 245, 0.75) 0%, transparent 45%)," +
                "radial-gradient(circle at 50% 98%, rgba(0, 195, 220, 0.65) 0%, transparent 42%)"
        ThemeManager.UiTheme.SOFT_DARK ->
            "radial-gradient(circle at 85% 5%, rgba(47,213,122,0.10) 0%, transparent 55%)," +
                "linear-gradient(160deg, #04100F, #05121C, #071925)"
        ThemeManager.UiTheme.SYNTHWAVE ->
            "radial-gradient(circle at 50% 0%, rgba(255,79,216,0.25) 0%, transparent 60%)," +
                "linear-gradient(160deg, #1A0B2E, #240F40, #130822)"
        ThemeManager.UiTheme.DOT_STYLE -> "radial-gradient(#333333 1px, transparent 1.5px)"
        else -> "none"
    }

    fun font(theme: ThemeManager.UiTheme): String = when {
        theme.isMonospace || theme == ThemeManager.UiTheme.DOT_STYLE -> "ui-monospace, Menlo, Consolas, monospace"
        theme.isSerif -> "Georgia, 'Times New Roman', serif"
        else -> "'Inter', -apple-system, BlinkMacSystemFont, system-ui, sans-serif"
    }
}
