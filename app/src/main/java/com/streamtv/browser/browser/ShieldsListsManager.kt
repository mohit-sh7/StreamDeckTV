package com.streamtv.browser.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Manages bundled & remote HTTPS filter lists with validation, atomic swap, and rollback.
 */
class ShieldsListsManager(private val context: Context) {

    data class FilterListSpec(
        val id: String,
        val name: String,
        val url: String,
        val license: String,
        val category: String,
        val enabledByDefault: Boolean,
        val custom: Boolean = false
    )

    data class ListStatus(
        val spec: FilterListSpec,
        val enabled: Boolean,
        val ruleCount: Int,
        val lastError: String? = null
    )

    private val prefs = context.getSharedPreferences("streamtv_shields_lists", Context.MODE_PRIVATE)
    private val cacheDir = File(context.filesDir, "filter_lists").apply { mkdirs() }
    private val executor = Executors.newSingleThreadExecutor()

    var lastUpdatedMillis: Long
        get() = prefs.getLong(KEY_LAST_UPDATED, 0L)
        private set(value) = prefs.edit().putLong(KEY_LAST_UPDATED, value).apply()

    fun getAllSpecs(): List<FilterListSpec> = BUNDLED_LISTS + getCustomLists()

    private fun getCustomLists(): List<FilterListSpec> {
        val raw = prefs.getString(KEY_CUSTOM_LISTS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                val url = obj.optString("url")
                if (!url.startsWith("https://")) return@mapNotNull null
                FilterListSpec(
                    id = obj.optString("id"),
                    name = obj.optString("name", url),
                    url = url,
                    license = obj.optString("license", "Custom"),
                    category = "Custom",
                    enabledByDefault = true,
                    custom = true
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addCustomListUrl(name: String, httpsUrl: String): Boolean {
        val clean = httpsUrl.trim()
        if (!clean.startsWith("https://")) return false
        val current = getCustomLists().toMutableList()
        if (current.any { it.url.equals(clean, ignoreCase = true) }) return false
        val id = "custom_${System.currentTimeMillis()}"
        current.add(
            FilterListSpec(
                id = id,
                name = name.trim().ifBlank { clean.substringAfter("https://").substringBefore("/") },
                url = clean,
                license = "Custom",
                category = "Custom",
                enabledByDefault = true,
                custom = true
            )
        )
        saveCustomLists(current)
        return true
    }

    fun removeCustomList(id: String) {
        val updated = getCustomLists().filterNot { it.id == id }
        saveCustomLists(updated)
        File(cacheDir, "$id.txt").delete()
    }

    private fun saveCustomLists(lists: List<FilterListSpec>) {
        val arr = JSONArray()
        lists.forEach { l ->
            arr.put(JSONObject().apply {
                put("id", l.id)
                put("name", l.name)
                put("url", l.url)
                put("license", l.license)
            })
        }
        prefs.edit().putString(KEY_CUSTOM_LISTS, arr.toString()).apply()
    }

    fun isListEnabled(spec: FilterListSpec): Boolean {
        return prefs.getBoolean("enabled_${spec.id}", spec.enabledByDefault)
    }

    fun setListEnabled(id: String, enabled: Boolean) {
        prefs.edit().putBoolean("enabled_$id", enabled).apply()
    }

    fun getStatuses(): List<ListStatus> {
        return getAllSpecs().map { spec ->
            ListStatus(
                spec = spec,
                enabled = isListEnabled(spec),
                ruleCount = prefs.getInt("count_${spec.id}", 0),
                lastError = prefs.getString("err_${spec.id}", null)
            )
        }
    }

    fun loadCombinedRulesText(): String {
        val sb = StringBuilder()
        getAllSpecs().forEach { spec ->
            if (!isListEnabled(spec)) return@forEach
            val file = File(cacheDir, "${spec.id}.txt")
            if (file.exists()) {
                try {
                    sb.append(file.readText()).append('\n')
                } catch (_: Exception) {
                }
            }
        }
        return sb.toString()
    }

    fun needsScheduledUpdate(): Boolean {
        val elapsed = System.currentTimeMillis() - lastUpdatedMillis
        return elapsed >= UPDATE_INTERVAL_MS
    }

    fun updateAllEnabledAsync(onComplete: (updatedCount: Int, errorCount: Int) -> Unit) {
        executor.execute {
            var ok = 0
            var errs = 0
            getAllSpecs().forEach { spec ->
                if (!isListEnabled(spec)) return@forEach
                val result = downloadAndSwapWithRollback(spec)
                if (result) ok++ else errs++
            }
            if (ok > 0) lastUpdatedMillis = System.currentTimeMillis()
            onComplete(ok, errs)
        }
    }

    /**
     * Downloads a list over HTTPS, validates rule count, swaps atomically, and keeps the
     * previous file intact (rollback) if download or validation fails.
     */
    internal fun downloadAndSwapWithRollback(spec: FilterListSpec): Boolean {
        if (!spec.url.startsWith("https://")) {
            prefs.edit().putString("err_${spec.id}", "Only HTTPS list URLs are allowed").apply()
            return false
        }
        val target = File(cacheDir, "${spec.id}.txt")
        val tmp = File(cacheDir, "${spec.id}.tmp")
        return try {
            val conn = (URL(spec.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "StreamDeckTV-Shields/1.5")
            }
            if (conn.responseCode !in 200..299) {
                prefs.edit().putString("err_${spec.id}", "HTTP ${conn.responseCode} (rolled back)").apply()
                return false
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            if (!AdBlockRules.validateFilterList(text, minRules = 5)) {
                prefs.edit().putString("err_${spec.id}", "Validation failed (rolled back)").apply()
                return false
            }
            val ruleCount = text.lineSequence().count {
                val t = it.trim()
                t.isNotEmpty() && !t.startsWith("!") && !t.startsWith("[")
            }
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.writeText(text)
                tmp.delete()
            }
            prefs.edit()
                .putInt("count_${spec.id}", ruleCount)
                .remove("err_${spec.id}")
                .apply()
            true
        } catch (e: Exception) {
            tmp.delete()
            prefs.edit().putString("err_${spec.id}", "${e.message ?: "Update failed"} (rolled back)").apply()
            false
        }
    }

    companion object {
        private const val KEY_LAST_UPDATED = "last_updated_ms"
        private const val KEY_CUSTOM_LISTS = "custom_lists_json"
        private const val UPDATE_INTERVAL_MS = 12L * 60L * 60L * 1000L // 12 hours (within 6-24h window)

        val BUNDLED_LISTS = listOf(
            FilterListSpec(
                id = "easylist",
                name = "EasyList",
                url = "https://easylist.to/easylist/easylist.txt",
                license = "GPL-3.0 / CC BY-SA 3.0",
                category = "Ads",
                enabledByDefault = true
            ),
            FilterListSpec(
                id = "easyprivacy",
                name = "EasyPrivacy",
                url = "https://easylist.to/easylist/easyprivacy.txt",
                license = "GPL-3.0 / CC BY-SA 3.0",
                category = "Privacy",
                enabledByDefault = true
            ),
            FilterListSpec(
                id = "ubo_filters",
                name = "uBlock Origin Filters",
                url = "https://ublockorigin.github.io/uAssets/filters/filters.txt",
                license = "GPL-3.0",
                category = "Ads",
                enabledByDefault = true
            ),
            FilterListSpec(
                id = "ubo_unbreak",
                name = "uBlock Unbreak",
                url = "https://ublockorigin.github.io/uAssets/filters/unbreak.txt",
                license = "GPL-3.0",
                category = "Fixes",
                enabledByDefault = true
            ),
            FilterListSpec(
                id = "brave_unbreak",
                name = "Brave Unbreak",
                url = "https://raw.githubusercontent.com/brave/adblock-lists/master/brave-unbreak.txt",
                license = "MPL-2.0",
                category = "Fixes",
                enabledByDefault = true
            ),
            FilterListSpec(
                id = "ubo_quick_fixes",
                name = "uBlock Quick-Fixes",
                url = "https://ublockorigin.github.io/uAssets/filters/quick-fixes.txt",
                license = "GPL-3.0",
                category = "Anti-adblock",
                enabledByDefault = true
            ),
            FilterListSpec(
                id = "easylist_india",
                name = "EasyList India (Hindi)",
                url = "https://easylist-downloads.adblockplus.org/indianlist.txt",
                license = "GPL-3.0 / CC BY-SA 3.0",
                category = "Regional",
                enabledByDefault = false
            ),
            FilterListSpec(
                id = "fanboy_annoyance",
                name = "Fanboy Annoyance",
                url = "https://secure.fanboy.co.nz/fanboy-annoyance.txt",
                license = "GPL-3.0 / CC BY-SA 3.0",
                category = "Annoyances",
                enabledByDefault = false
            )
        )
    }
}
