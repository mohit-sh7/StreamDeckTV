package com.streamtv.browser.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import androidx.core.content.res.ResourcesCompat
import com.streamtv.browser.R
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Manages StreamDeckTV's 13 browser designs, search engine choice, and wallpapers.
 */
class ThemeManager(context: Context) {

    enum class UiTheme(
        val id: String,
        val label: String,
        val bgHex: String,
        val surfaceHex: String,
        val borderHex: String,
        val accentHex: String,
        val textPrimaryHex: String,
        val textSecondaryHex: String,
        val cornerDp: Float,
        val borderWidthDp: Float,
        val activeTextHex: String,
        val isMonospace: Boolean = false,
        val isSerif: Boolean = false,
        val isLight: Boolean = false,
        /** Left-rail colour. Non-null means the theme uses the sidebar layout. */
        val railHex: String? = null
    ) {
        SOFT_DARK("soft_dark", "Soft dark", "#05121C", "#142A3C", "#34506A", "#2FD57A", "#FFFFFF", "#B9C6D3", 18f, 1f, "#03150B", railHex = "#092019"),
        DOT_STYLE("dot_style", "Dot style", "#000000", "#111111", "#444444", "#FF3B30", "#FFFFFF", "#FF6B62", 28f, 1f, "#000000"),
        GLASS("glass", "Glass", "#0E1320", "#1FFFFFFF", "#47FFFFFF", "#8B6CFF", "#FFFFFF", "#C8CEF0", 24f, 1f, "#0D0620"),
        MATERIAL("material", "Material", "#141218", "#211F26", "#49454F", "#D0BCFF", "#E6E0E9", "#CAC4D0", 20f, 1f, "#21005D"),
        LIVE_TILES("live_tiles", "Live tiles", "#101010", "#222222", "#444444", "#FFB900", "#FFFFFF", "#B8B8B8", 4f, 1f, "#000000"),
        CINEMA_ROWS("cinema_rows", "Cinema rows", "#0F0F10", "#1F1F22", "#333338", "#E5A00D", "#F5F5F5", "#ABABAF", 10f, 1f, "#1A1200"),
        CONSOLE("console", "Console", "#0A1622", "#122538", "#24435F", "#80D4FF", "#EAF6FF", "#9DBBD3", 14f, 1f, "#00263A"),
        ONE_HAND_SOFT("one_hand_soft", "One-hand soft", "#10151F", "#1B2333", "#2E3B55", "#3E91FF", "#F2F6FF", "#A9B5CC", 24f, 1f, "#001633", railHex = "#161E2C"),
        BRUTALIST("brutalist", "Brutalist", "#FFE500", "#FFFFFF", "#000000", "#000000", "#000000", "#222222", 0f, 3f, "#FFE500", isLight = true),
        TERMINAL("terminal", "Terminal", "#000000", "#07140A", "#1F6B33", "#33FF66", "#B8FFC8", "#6FBF82", 2f, 1f, "#002208", isMonospace = true, railHex = "#030B05"),
        SWISS("swiss", "Swiss", "#FFFFFF", "#F4F4F2", "#CFCFCB", "#C4170C", "#111111", "#55554F", 0f, 1f, "#FFFFFF", isLight = true, railHex = "#F4F4F2"),
        SYNTHWAVE("synthwave", "Synthwave", "#1A0B2E", "#2A1247", "#6D2C91", "#FF4FD8", "#FFF0FC", "#D3AEDD", 16f, 1f, "#2B0022"),
        PAPER("paper", "Paper", "#F5F0E6", "#FFFBF2", "#D8CFBC", "#2F6B4F", "#26231D", "#665F52", 12f, 1f, "#FFFFFF", isSerif = true, isLight = true)
    }

    enum class WallpaperPreset(val id: String, val label: String) {
        DESIGN_DEFAULT("design_default", "Design default"),
        BING_DAILY("bing_daily", "Bing Daily Wallpaper"),
        AURORA_GRADIENT("aurora", "Gradient: Aurora Night"),
        SUNSET_GRADIENT("sunset", "Gradient: Crimson Sunset"),
        NOTHING_MONO("nothing_mono", "Nothing Monochrome"),
        EMERALD_GRADIENT("emerald", "Gradient: Emerald Mist")
    }

    enum class SearchEngine(
        val id: String,
        val label: String,
        val homepageUrl: String,
        val searchUrlPrefix: String
    ) {
        GOOGLE("google", "Google", "https://www.google.com", "https://www.google.com/search?q="),
        YAHOO("yahoo", "Yahoo", "https://www.yahoo.com", "https://search.yahoo.com/search?p="),
        BING("bing", "Bing", "https://www.bing.com", "https://www.bing.com/search?q="),
        DUCKDUCKGO("duckduckgo", "DuckDuckGo", "https://duckduckgo.com", "https://duckduckgo.com/?q=")
    }

    private val appContext = context.applicationContext
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val executor = Executors.newSingleThreadExecutor()
    private val dotoFont: Typeface? by lazy {
        try { ResourcesCompat.getFont(appContext, R.font.doto_black) } catch (_: Exception) { null }
    }
    private val interFont: Typeface? by lazy {
        try { ResourcesCompat.getFont(appContext, R.font.inter_semibold) } catch (_: Exception) { null }
    }

    /**
     * Applies a newly selected theme and resets wallpaper to [WallpaperPreset.DESIGN_DEFAULT]
     * so the theme's signature background appears immediately until the user overrides it.
     */
    var currentTheme: UiTheme
        get() {
            val id = prefs.getString(KEY_THEME, UiTheme.SOFT_DARK.id)
            return UiTheme.values().firstOrNull { it.id == id } ?: UiTheme.SOFT_DARK
        }
        set(value) {
            prefs.edit()
                .putString(KEY_THEME, value.id)
                .putString(KEY_WALLPAPER, WallpaperPreset.DESIGN_DEFAULT.id)
                .putBoolean(KEY_WALLPAPER_USER_PICKED, false)
                .apply()
        }

    /**
     * Returns the active wallpaper preset, automatically migrating legacy users who never
     * explicitly picked a wallpaper from the old Aurora default to [WallpaperPreset.DESIGN_DEFAULT].
     */
    var currentWallpaper: WallpaperPreset
        get() {
            if (!prefs.getBoolean(KEY_WALLPAPER_USER_PICKED, false)) {
                val existing = prefs.getString(KEY_WALLPAPER, null)
                if (existing == null || existing == WallpaperPreset.AURORA_GRADIENT.id) {
                    prefs.edit().putString(KEY_WALLPAPER, WallpaperPreset.DESIGN_DEFAULT.id).apply()
                    return WallpaperPreset.DESIGN_DEFAULT
                }
            }
            val id = prefs.getString(KEY_WALLPAPER, WallpaperPreset.DESIGN_DEFAULT.id)
            return WallpaperPreset.values().firstOrNull { it.id == id } ?: WallpaperPreset.DESIGN_DEFAULT
        }
        set(value) = prefs.edit()
            .putString(KEY_WALLPAPER, value.id)
            .putBoolean(KEY_WALLPAPER_USER_PICKED, true)
            .apply()

    var onboardingCompleted: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDING_DONE, value).apply()

    var currentSearchEngine: SearchEngine
        get() {
            val id = prefs.getString(KEY_SEARCH_ENGINE, SearchEngine.GOOGLE.id)
            if (id == "safari") {
                prefs.edit().putString(KEY_SEARCH_ENGINE, SearchEngine.GOOGLE.id).apply()
                return SearchEngine.GOOGLE
            }
            return SearchEngine.values().firstOrNull { it.id == id } ?: SearchEngine.GOOGLE
        }
        set(value) = prefs.edit().putString(KEY_SEARCH_ENGINE, value.id).apply()

    fun typefaceFor(theme: UiTheme): Typeface = when {
        theme == UiTheme.DOT_STYLE -> dotoFont ?: Typeface.MONOSPACE
        theme.isMonospace -> Typeface.MONOSPACE
        theme.isSerif -> Typeface.SERIF
        else -> interFont ?: Typeface.SANS_SERIF
    }

    fun activeTextColor(theme: UiTheme): Int = Color.parseColor(theme.activeTextHex)

    /**
     * Resting surface of a card, chip or panel. [active] fills it with the accent.
     * The focus ring is drawn separately by FocusRingView.
     */
    fun surface(
        theme: UiTheme,
        density: Float,
        active: Boolean = false,
        radiusDp: Float = theme.cornerDp,
        shadow: Boolean = true
    ): SurfaceDrawable {
        val dotted = theme == UiTheme.DOT_STYLE
        return SurfaceDrawable(
            density = density,
            radiusDp = radiusDp,
            fillColor = Color.parseColor(if (active) theme.accentHex else theme.surfaceHex),
            borderColor = Color.parseColor(theme.borderHex),
            borderDp = theme.borderWidthDp,
            dashOnDp = if (dotted) 2f else 0f,
            dashOffDp = if (dotted) 3f else 0f,
            glass = shadow && theme == UiTheme.GLASS,
            hardShadow = shadow && theme == UiTheme.BRUTALIST
        )
    }

    fun createSurfaceDrawable(theme: UiTheme, density: Float, focused: Boolean = false): Drawable =
        if (focused) {
            SurfaceDrawable(
                density, theme.cornerDp, Color.parseColor(theme.surfaceHex),
                Color.parseColor(theme.accentHex), 2.5f
            )
        } else {
            surface(theme, density, shadow = false)
        }

    fun createInteractiveSurfaceDrawable(
        theme: UiTheme,
        density: Float,
        isActive: Boolean = false
    ): Drawable = surface(theme, density, active = isActive)

    fun dialogThemeRes(theme: UiTheme): Int =
        if (theme.isLight) android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        else android.R.style.Theme_DeviceDefault_Dialog_Alert

    fun createBackgroundDrawable(theme: UiTheme, density: Float = 1f): Drawable {
        val bg = Color.parseColor(theme.bgHex)
        return when (theme) {
            UiTheme.SOFT_DARK -> BackdropDrawable(
                colors(listOf("#04100F", "#05121C", "#071925")),
                listOf(Glow(0.85f, 0.05f, Color.parseColor("#1A2FD57A"), 0.55f))
            )
            UiTheme.DOT_STYLE -> BackdropDrawable(
                intArrayOf(bg),
                dotColor = Color.parseColor("#333333"),
                dotSpacingPx = 16f * density
            )
            UiTheme.GLASS -> BackdropDrawable(
                intArrayOf(bg),
                listOf(
                    Glow(0.18f, 0.32f, Color.argb(199, 235, 65, 130), 0.45f),
                    Glow(0.82f, 0.28f, Color.argb(191, 115, 70, 245), 0.45f),
                    Glow(0.50f, 0.98f, Color.argb(166, 0, 195, 220), 0.42f)
                )
            )
            UiTheme.SYNTHWAVE -> BackdropDrawable(
                colors(listOf("#1A0B2E", "#240F40", "#130822")),
                listOf(Glow(0.5f, 0f, Color.parseColor("#40FF4FD8"), 0.6f))
            )
            else -> BackdropDrawable(intArrayOf(bg))
        }
    }

    private fun colors(hex: List<String>): IntArray = hex.map { Color.parseColor(it) }.toIntArray()

    fun createGradientDrawable(preset: WallpaperPreset): GradientDrawable {
        val colors = colors(
            when (preset) {
                WallpaperPreset.DESIGN_DEFAULT,
                WallpaperPreset.AURORA_GRADIENT,
                WallpaperPreset.BING_DAILY -> listOf("#03060F", "#0D2B2E", "#0B3A78")
                WallpaperPreset.SUNSET_GRADIENT -> listOf("#1A0B1E", "#4A153B", "#8A2B3B")
                WallpaperPreset.NOTHING_MONO -> listOf("#000000", "#121212", "#1E1E1E")
                WallpaperPreset.EMERALD_GRADIENT -> listOf("#071714", "#0E3B2E", "#125E4A")
            }
        )
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, colors)
    }

    fun fetchBingDailyWallpaper(onResult: (Bitmap?) -> Unit) {
        executor.execute {
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val cacheFile = File(appContext.cacheDir, "bing_daily_wallpaper.jpg")
            val cachedDate = prefs.getString(KEY_BING_CACHE_DATE, null)
            if (cachedDate == today && cacheFile.exists() && cacheFile.length() > 0L) {
                val cachedBmp = BitmapFactory.decodeFile(cacheFile.absolutePath)
                if (cachedBmp != null) {
                    onResult(cachedBmp)
                    return@execute
                }
            }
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
                val bytes = imgConn.inputStream.use { it.readBytes() }
                imgConn.disconnect()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp != null) {
                    try {
                        cacheFile.writeBytes(bytes)
                        prefs.edit().putString(KEY_BING_CACHE_DATE, today).apply()
                    } catch (_: Exception) {
                    }
                }
                onResult(bmp)
            } catch (_: Exception) {
                val fallback = if (cacheFile.exists()) BitmapFactory.decodeFile(cacheFile.absolutePath) else null
                onResult(fallback)
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "streamdecktv_theme"
        private const val KEY_THEME = "ui_theme"
        private const val KEY_WALLPAPER = "wallpaper_preset"
        private const val KEY_WALLPAPER_USER_PICKED = "wallpaper_user_picked"
        private const val KEY_ONBOARDING_DONE = "onboarding_done"
        private const val KEY_SEARCH_ENGINE = "search_engine"
        private const val KEY_BING_CACHE_DATE = "bing_cache_date"
    }
}
