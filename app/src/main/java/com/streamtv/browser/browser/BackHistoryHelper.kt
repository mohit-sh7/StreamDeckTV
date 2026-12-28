package com.streamtv.browser.browser

/**
 * Pure helper for finding the previous non-redirect history entry in a WebView BackForwardList.
 */
object BackHistoryHelper {
    fun findPreviousTargetIndex(urls: List<String>, currentIndex: Int): Int? {
        if (currentIndex <= 0 || currentIndex >= urls.size) return null
        val currentUrl = normalizeForLoop(urls[currentIndex])
        var idx = currentIndex - 1
        while (idx >= 0) {
            val candidate = normalizeForLoop(urls[idx])
            if (candidate.isNotEmpty() && candidate != currentUrl) {
                return idx
            }
            idx--
        }
        return null
    }

    private fun normalizeForLoop(raw: String): String {
        val trimmed = raw.trim().lowercase()
        return trimmed.substringBefore('#').trimEnd('/')
    }
}
