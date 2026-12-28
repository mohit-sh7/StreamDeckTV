package com.streamtv.browser.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.StateListDrawable
import android.graphics.drawable.shapes.RectShape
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
        val isMonospace: Boolean = false,
        val isSerif: Boolean = false,
        val isLight: Boolean = false
    ) {
        SOFT_DARK("soft_dark", "Soft dark", "#03060F", "#1AFFFFFF", "#2EFFFFFF", "#30D178", "#F5F5F7", "#B9BDC7", 22f, 1f),
        DOT_STYLE("dot_style", "Dot style", "#000000", "#1B1B1D", "#33FFFFFF", "#FF3B30", "#FFFFFF", "#A8A8AD", 24f, 1f),
        GLASS("glass", "Glass", "#0B1030", "#28FFFFFF", "#48FFFFFF", "#7B5CFF", "#FFFFFF", "#D6D9E6", 22f, 1f),
        MATERIAL("material", "Material", "#141218", "#2B2930", "#49454F", "#D0BCFF", "#E6E0E9", "#CAC4D0", 18f, 0f),
        LIVE_TILES("live_tiles", "Live tiles", "#101418", "#0063B1", "#33FFFFFF", "#FFB900", "#FFFFFF", "#D8E8F8", 0f, 0f),
        CINEMA_ROWS("cinema_rows", "Cinema rows", "#0B0B0B", "#232323", "#38FFFFFF", "#E5A00D", "#FFFFFF", "#B8B8B8", 6f, 0f),
        CONSOLE("console", "Console", "#06215C", "#123A8A", "#4F7BD0", "#7FD4FF", "#FFFFFF", "#BBD4FF", 10f, 1f),
        ONE_HAND_SOFT("one_hand_soft", "One-hand soft", "#000000", "#1C1C1F", "#30FFFFFF", "#3E91FF", "#F5F5F5", "#A1A1A6", 26f, 0f),
        BRUTALIST("brutalist", "Brutalist", "#FFE600", "#FFFFFF", "#000000", "#000000", "#000000", "#222222", 0f, 3f, isLight = true),
        TERMINAL("terminal", "Terminal", "#000000", "#001A08", "#33FF66", "#33FF66", "#33FF66", "#1FB84A", 0f, 1f, isMonospace = true),
        SWISS("swiss", "Swiss", "#F4F4F2", "#E4E4E0", "#C8C8C2", "#C4160F", "#111111", "#444444", 2f, 0f, isLight = true),
        SYNTHWAVE("synthwave", "Synthwave", "#1B0B38", "#34155F", "#27E7FF", "#FF4FD8", "#FDF0FF", "#D6B4FC", 8f, 1f),
        PAPER("paper", "Paper", "#EFE7D8", "#FBF7EE", "#B9AD96", "#2F6B4F", "#2B241A", "#5D5242", 14f, 1f, isSerif = true, isLight = true)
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
        theme == UiTheme.SOFT_DARK || theme == UiTheme.GLASS -> interFont ?: Typeface.SANS_SERIF
        theme.isMonospace -> Typeface.MONOSPACE
        theme.isSerif -> Typeface.SERIF
        else -> Typeface.SANS_SERIF
    }

    fun activeTextColor(theme: UiTheme): Int = when {
        theme == UiTheme.LIVE_TILES ||
            theme == ThemeManager.UiTheme.SWISS ||
            theme == ThemeManager.UiTheme.PAPER ||
            theme == ThemeManager.UiTheme.GLASS -> Color.WHITE
        theme == UiTheme.BRUTALIST -> Color.parseColor("#FFE600")
        else -> Color.BLACK
    }

    fun isLightColor(hex: String): Boolean {
        return try {
            val c = Color.parseColor(hex)
            val lum = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0
            lum > 0.6
        } catch (_: Exception) {
            false
        }
    }

    fun createSurfaceDrawable(theme: UiTheme, density: Float, focused: Boolean = false): GradientDrawable {
        val radiusPx = theme.cornerDp * density
        val strokePx = if (focused) (2.5f * density).toInt() else (theme.borderWidthDp * density).toInt()
        val strokeColor = if (focused) {
            Color.parseColor(theme.accentHex)
        } else {
            Color.parseColor(theme.borderHex)
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.parseColor(theme.surfaceHex))
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }
    }

    fun createInteractiveSurfaceDrawable(
        theme: UiTheme,
        density: Float,
        isActive: Boolean = false
    ): StateListDrawable {
        val radiusPx = theme.cornerDp * density
        val focusStrokeColor = if (theme == UiTheme.BRUTALIST) Color.BLACK else Color.parseColor(theme.accentHex)
        val focusFillColor = if (isActive) {
            Color.parseColor(theme.accentHex)
        } else {
            Color.parseColor(theme.surfaceHex)
        }
        val focusedDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(focusFillColor)
            setStroke((2.5f * density).toInt(), focusStrokeColor)
        }

        val normalFillColor = if (isActive) {
            Color.parseColor(theme.accentHex)
        } else {
            Color.parseColor(theme.surfaceHex)
        }
        val normalStrokePx = (theme.borderWidthDp * density).toInt()
        val normalDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(normalFillColor)
            if (normalStrokePx > 0) setStroke(normalStrokePx, Color.parseColor(theme.borderHex))
        }

        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focusedDrawable)
            addState(intArrayOf(android.R.attr.state_pressed), focusedDrawable)
            addState(intArrayOf(), normalDrawable)
        }
    }

    fun dialogThemeRes(theme: UiTheme): Int =
        if (theme.isLight) android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        else android.R.style.Theme_DeviceDefault_Dialog_Alert

    fun createBackgroundDrawable(theme: UiTheme, density: Float = 1f): Drawable {
        if (theme == UiTheme.DOT_STYLE) {
            val step = (16f * density).toInt().coerceAtLeast(12)
            val tile = Bitmap.createBitmap(step, step, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(tile)
            canvas.drawColor(Color.BLACK)
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#2A2A2D")
            }
            canvas.drawCircle(step / 2f, step / 2f, (1.4f * density).coerceAtLeast(1.5f), dotPaint)
            return ShapeDrawable(RectShape()).apply {
                paint.shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            }
        }
        val colors = when (theme) {
            UiTheme.SOFT_DARK -> intArrayOf(
                Color.parseColor("#03060F"),
                Color.parseColor("#091E2C"),
                Color.parseColor("#0B3A78")
            )
            UiTheme.GLASS -> intArrayOf(
                Color.parseColor("#2A124C"),
                Color.parseColor("#16154A"),
                Color.parseColor("#0B2A4A")
            )
            UiTheme.SYNTHWAVE -> intArrayOf(
                Color.parseColor("#1B0B38"),
                Color.parseColor("#2D1057"),
                Color.parseColor("#120728")
            )
            else -> {
                val c = Color.parseColor(theme.bgHex)
                intArrayOf(c, c)
            }
        }
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, colors)
    }

    fun createGradientDrawable(preset: WallpaperPreset): GradientDrawable {
        val colors = when (preset) {
            WallpaperPreset.DESIGN_DEFAULT,
            WallpaperPreset.AURORA_GRADIENT,
            WallpaperPreset.BING_DAILY -> intArrayOf(
                Color.parseColor("#03060F"),
                Color.parseColor("#0D2B2E"),
                Color.parseColor("#0B3A78")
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
