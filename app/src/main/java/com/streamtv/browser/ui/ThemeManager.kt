package com.streamtv.browser.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import com.streamtv.browser.R
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Manages StreamDeckTV visual themes (Google TV, iOS Glass UI, Nothing UI)
 * and home wallpapers (Bing Daily Wallpaper + curated gradients).
 */
class ThemeManager(context: Context) {

    enum class UiTheme(val id: String, val label: String, val description: String) {
        GOOGLE_TV("google_tv", "Google TV Cinematic", "Classic dark scrim with crisp white pills"),
        GLASS_IOS("glass_ios", "Glass UI (iPhone)", "Frosted translucent glass cards & bright borders"),
        NOTHING_OS("nothing_os", "Nothing UI", "Minimalist monochrome with Nothing Red accents")
    }

    enum class WallpaperPreset(val id: String, val label: String) {
        BING_DAILY("bing_daily", "Bing Daily Wallpaper"),
        AURORA_GRADIENT("aurora", "Gradient: Aurora Night"),
        SUNSET_GRADIENT("sunset", "Gradient: Crimson Sunset"),
        NOTHING_MONO("nothing_mono", "Nothing Monochrome"),
        EMERALD_GRADIENT("emerald", "Gradient: Emerald Mist")
    }

    enum class SearchEngine(
        val id: String,
        val label: String,
        val searchUrlPrefix: String,
        val logoRes: Int
    ) {
        GOOGLE("google", "Google", "https://www.google.com/search?q=", R.drawable.ic_logo_google),
        YAHOO("yahoo", "Yahoo", "https://search.yahoo.com/search?p=", R.drawable.ic_logo_yahoo),
        BING("bing", "Bing", "https://www.bing.com/search?q=", R.drawable.ic_logo_bing),
        DUCKDUCKGO("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q=", R.drawable.ic_logo_duckduckgo)
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val executor = Executors.newSingleThreadExecutor()

    var currentTheme: UiTheme
        get() {
            val id = prefs.getString(KEY_THEME, UiTheme.GLASS_IOS.id)
            return UiTheme.values().firstOrNull { it.id == id } ?: UiTheme.GLASS_IOS
        }
        set(value) = prefs.edit().putString(KEY_THEME, value.id).apply()

    var currentWallpaper: WallpaperPreset
        get() {
            val id = prefs.getString(KEY_WALLPAPER, WallpaperPreset.BING_DAILY.id)
            return WallpaperPreset.values().firstOrNull { it.id == id } ?: WallpaperPreset.BING_DAILY
        }
        set(value) = prefs.edit().putString(KEY_WALLPAPER, value.id).apply()

    var onboardingCompleted: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDING_DONE, value).apply()

    var currentSearchEngine: SearchEngine
        get() {
            val id = prefs.getString(KEY_SEARCH_ENGINE, SearchEngine.GOOGLE.id)
            return SearchEngine.values().firstOrNull { it.id == id } ?: SearchEngine.GOOGLE
        }
        set(value) = prefs.edit().putString(KEY_SEARCH_ENGINE, value.id).apply()

    fun createGradientDrawable(preset: WallpaperPreset): GradientDrawable {
        val colors = when (preset) {
            WallpaperPreset.AURORA_GRADIENT, WallpaperPreset.BING_DAILY -> intArrayOf(
                Color.parseColor("#0B1026"),
                Color.parseColor("#132A4A"),
                Color.parseColor("#093A4E")
            )
            WallpaperPreset.SUNSET_GRADIENT -> intArrayOf(
                Color.parseColor("#1A0B1E"),
                Color.parseColor("#4A153B"),
                Color.parseColor("#8A2B3B")
            )
            WallpaperPreset.NOTHING_MONO -> intArrayOf(
                Color.parseColor("#000000"),
                Color.parseColor("#121212"),
                Color.parseColor("#1E1E1E")
            )
            WallpaperPreset.EMERALD_GRADIENT -> intArrayOf(
                Color.parseColor("#071714"),
                Color.parseColor("#0E3B2E"),
                Color.parseColor("#125E4A")
            )
        }
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, colors)
    }

    /**
     * Fetches the current Bing Daily Wallpaper bitmap asynchronously.
     */
    fun fetchBingDailyWallpaper(onResult: (Bitmap?) -> Unit) {
        executor.execute {
            try {
                val apiUrl = URL("https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=1&mkt=en-US")
                val conn = (apiUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 6000
                }
                val jsonText = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val images = JSONObject(jsonText).getJSONArray("images")
                if (images.length() == 0) {
                    onResult(null)
                    return@execute
                }
                val relUrl = images.getJSONObject(0).getString("url")
                val fullUrl = URL("https://www.bing.com$relUrl")
                val imgConn = (fullUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                val bmp = imgConn.inputStream.use { BitmapFactory.decodeStream(it) }
                imgConn.disconnect()
                onResult(bmp)
            } catch (_: Exception) {
                onResult(null)
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "streamdecktv_theme"
        private const val KEY_THEME = "ui_theme"
        private const val KEY_WALLPAPER = "wallpaper_preset"
        private const val KEY_ONBOARDING_DONE = "onboarding_done"
        private const val KEY_SEARCH_ENGINE = "search_engine"
    }
}
