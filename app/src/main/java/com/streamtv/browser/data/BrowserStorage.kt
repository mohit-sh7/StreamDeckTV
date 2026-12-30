package com.streamtv.browser.data

import android.content.Context
import com.streamtv.browser.model.Bookmark
import com.streamtv.browser.model.BrowserTab
import com.streamtv.browser.model.HistoryEntry
import com.streamtv.browser.model.InstalledApp
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Persists bookmarks and browsing history using SharedPreferences + JSON.
 */
class BrowserStorage(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Returns saved bookmarks, seeding defaults on first launch.
     * Falls back to defaults if stored JSON is corrupted or unreadable.
     */
    fun getBookmarks(): MutableList<Bookmark> {
        val raw = prefs.getString(KEY_BOOKMARKS, null) ?: return defaultBookmarks().also { saveBookmarks(it) }
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                Bookmark(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    title = obj.getString("title"),
                    url = obj.getString("url"),
                    accentHex = obj.optString("accentHex", "#00D4FF")
                )
            }
        } catch (_: Exception) {
            defaultBookmarks()
        }
    }

    fun saveBookmarks(list: List<Bookmark>) {
        val arr = JSONArray()
        list.forEach { b ->
            arr.put(JSONObject().apply {
                put("id", b.id)
                put("title", b.title)
                put("url", b.url)
                put("accentHex", b.accentHex)
            })
        }
        prefs.edit().putString(KEY_BOOKMARKS, arr.toString()).apply()
    }

    /**
     * Inserts a bookmark at the top of the list if no matching URL already exists.
     * Cycles through [ACCENT_PALETTE] to assign a deterministic accent color.
     */
    fun addBookmark(title: String, url: String): List<Bookmark> {
        val current = getBookmarks()
        if (current.none { it.url.equals(url, ignoreCase = true) }) {
            current.add(
                0,
                Bookmark(
                    id = UUID.randomUUID().toString(),
                    title = title.ifBlank { url },
                    url = url,
                    accentHex = ACCENT_PALETTE[current.size % ACCENT_PALETTE.size]
                )
            )
            saveBookmarks(current)
        }
        return current
    }

    fun removeBookmark(id: String): List<Bookmark> {
        val current = getBookmarks().filterNot { it.id == id }
        saveBookmarks(current)
        return current
    }

    fun getHistory(): MutableList<HistoryEntry> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                HistoryEntry(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    title = obj.optString("title", obj.getString("url")),
                    url = obj.getString("url"),
                    timestamp = obj.optLong("timestamp", System.currentTimeMillis())
                )
            }
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    /**
     * Records a visited page at the front of history, deduplicating by exact URL
     * and skipping internal `about:` pages.
     */
    fun addHistory(title: String, url: String) {
        if (url.isBlank() || url.startsWith("about:")) return
        val current = getHistory()
        current.removeAll { it.url == url }
        current.add(
            0,
            HistoryEntry(
                id = UUID.randomUUID().toString(),
                title = title.ifBlank { url },
                url = url,
                timestamp = System.currentTimeMillis()
            )
        )
        val trimmed = current.take(MAX_HISTORY)
        val arr = JSONArray()
        trimmed.forEach { h ->
            arr.put(JSONObject().apply {
                put("id", h.id)
                put("title", h.title)
                put("url", h.url)
                put("timestamp", h.timestamp)
            })
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun clearHistory() {
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    fun removeHistory(id: String): List<HistoryEntry> {
        val current = getHistory().filterNot { it.id == id }
        val arr = JSONArray()
        current.forEach { h ->
            arr.put(JSONObject().apply {
                put("id", h.id)
                put("title", h.title)
                put("url", h.url)
                put("timestamp", h.timestamp)
            })
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
        return current
    }

    fun getInstalledApps(): MutableList<InstalledApp> {
        val raw = prefs.getString(KEY_INSTALLED_APPS, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                InstalledApp(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    title = obj.getString("title"),
                    url = obj.getString("url"),
                    iconUrl = obj.optString("iconUrl", "").ifBlank { null }
                )
            }
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveInstalledApps(list: List<InstalledApp>) {
        val arr = JSONArray()
        list.forEach { app ->
            arr.put(JSONObject().apply {
                put("id", app.id)
                put("title", app.title)
                put("url", app.url)
                put("iconUrl", app.iconUrl ?: "")
            })
        }
        prefs.edit().putString(KEY_INSTALLED_APPS, arr.toString()).apply()
    }

    fun addInstalledApp(title: String, url: String, iconUrl: String? = null): List<InstalledApp> {
        val current = getInstalledApps()
        val existing = current.indexOfFirst { it.url.equals(url, ignoreCase = true) }
        val item = InstalledApp(
            id = if (existing >= 0) current[existing].id else UUID.randomUUID().toString(),
            title = title.ifBlank { url },
            url = url,
            iconUrl = iconUrl?.ifBlank { null } ?: if (existing >= 0) current[existing].iconUrl else null
        )
        if (existing >= 0) {
            current[existing] = item
        } else {
            current.add(0, item)
        }
        saveInstalledApps(current)
        return current
    }

    fun removeInstalledApp(id: String): List<InstalledApp> {
        val current = getInstalledApps().filterNot { it.id == id }
        saveInstalledApps(current)
        return current
    }

    fun saveTabs(tabs: List<BrowserTab>, activeIndex: Int) {
        val arr = JSONArray()
        tabs.forEach { t ->
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("url", t.url)
                put("title", t.title)
                put("isHome", t.isHome)
            })
        }
        prefs.edit()
            .putString(KEY_SAVED_TABS, arr.toString())
            .putInt(KEY_ACTIVE_TAB_INDEX, activeIndex.coerceAtLeast(0))
            .apply()
    }

    fun getSavedTabs(): Pair<MutableList<BrowserTab>, Int> {
        val raw = prefs.getString(KEY_SAVED_TABS, null) ?: return Pair(mutableListOf(), 0)
        val list = try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                BrowserTab(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    url = obj.optString("url", ""),
                    title = obj.optString("title", "Home"),
                    isHome = obj.optBoolean("isHome", true)
                )
            }
        } catch (_: Exception) {
            mutableListOf()
        }
        val activeIdx = prefs.getInt(KEY_ACTIVE_TAB_INDEX, 0)
            .coerceIn(0, (list.size - 1).coerceAtLeast(0))
        return Pair(list, activeIdx)
    }

    fun getSiteZoom(host: String?): Int {
        val key = host?.trim()?.lowercase() ?: return 100
        if (key.isEmpty()) return 100
        return prefs.getInt("$KEY_ZOOM_PREFIX$key", 100).coerceIn(50, 200)
    }

    fun setSiteZoom(host: String?, zoomPercent: Int): Int {
        val clamped = zoomPercent.coerceIn(50, 200)
        val key = host?.trim()?.lowercase() ?: return clamped
        if (key.isNotEmpty()) {
            prefs.edit().putInt("$KEY_ZOOM_PREFIX$key", clamped).apply()
        }
        return clamped
    }

    fun getDrmPermission(origin: String?): Boolean? {
        val key = origin?.trim()?.lowercase() ?: return null
        if (key.isEmpty()) return null
        val prefKey = "$KEY_DRM_PREFIX$key"
        return if (prefs.contains(prefKey)) prefs.getBoolean(prefKey, false) else null
    }

    fun setDrmPermission(origin: String?, allowed: Boolean) {
        val key = origin?.trim()?.lowercase() ?: return
        if (key.isNotEmpty()) {
            prefs.edit().putBoolean("$KEY_DRM_PREFIX$key", allowed).apply()
        }
    }

    private fun defaultBookmarks(): MutableList<Bookmark> = mutableListOf(
        Bookmark("yt", "YouTube TV", "https://www.youtube.com/tv", "#FF3B30"),
        Bookmark("hotstar", "Hotstar", "https://www.hotstar.com", "#1F80E0"),
        Bookmark("plex", "Plex", "https://app.plex.tv", "#E5A00D"),
        Bookmark("twitch", "Twitch", "https://www.twitch.tv", "#9146FF"),
        Bookmark("google", "Google", "https://www.google.com", "#4285F4"),
        Bookmark("wiki", "Wikipedia", "https://en.wikipedia.org", "#00D4FF")
    )

    companion object {
        private const val PREFS_NAME = "streamtv_storage"
        private const val KEY_BOOKMARKS = "bookmarks_json"
        private const val KEY_HISTORY = "history_json"
        private const val KEY_INSTALLED_APPS = "installed_apps_json"
        private const val KEY_SAVED_TABS = "saved_tabs_json"
        private const val KEY_ACTIVE_TAB_INDEX = "saved_active_tab_index"
        private const val KEY_ZOOM_PREFIX = "site_zoom_"
        private const val KEY_DRM_PREFIX = "drm_perm_"
        private const val MAX_HISTORY = 100
        private val ACCENT_PALETTE = listOf("#00D4FF", "#FF3B30", "#9146FF", "#E5A00D", "#34C759", "#FF9500")
    }
}
