package com.streamtv.browser.ui

/** Floating toolbar pill colours per design, as #AARRGGBB. */
object ToolbarStyle {
    fun background(theme: ThemeManager.UiTheme): String = when {
        theme == ThemeManager.UiTheme.GLASS -> "#C714163E" // rgba(20,22,62,0.78)
        theme == ThemeManager.UiTheme.SOFT_DARK -> "#E6092019" // rgba(9,32,25,0.90)
        theme.isLight -> "#F012141A" // rgba(18,20,26,0.94)
        else -> "#E60A121C" // rgba(10,18,28,0.90)
    }
}
