package com.streamtv.browser.ui

/** The five Home arrangements, and the column rules they share. Pure logic, unit tested. */
enum class HomeLayout {
    SIDEBAR, DOT, GLASS, BRUTALIST, GRID;

    /**
     * Columns for the bookmark row. [bookmarkCount] excludes the "Add site" card, so six
     * bookmarks plus "Add site" always share one seven-column row.
     */
    fun bookmarkColumns(bookmarkCount: Int): Int = when {
        this == SIDEBAR -> 3
        bookmarkCount <= 6 -> 7
        else -> 6
    }

    companion object {
        fun of(theme: ThemeManager.UiTheme): HomeLayout = when {
            theme.railHex != null -> SIDEBAR
            theme == ThemeManager.UiTheme.DOT_STYLE -> DOT
            theme == ThemeManager.UiTheme.GLASS -> GLASS
            theme == ThemeManager.UiTheme.BRUTALIST -> BRUTALIST
            else -> GRID
        }
    }
}
