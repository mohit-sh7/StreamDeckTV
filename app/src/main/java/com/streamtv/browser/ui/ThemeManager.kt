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
        val activeTextHex: String,
        val railHex: String? = null,
        val isMonospace: Boolean = false,
        val isSerif: Boolean = false,
        val isLight: Boolean = false
    ) {
        SOFT_DARK("soft_dark", "Soft dark", "#05121C", "#142A3C", "#34506A", "#2FD57A", "#FFFFFF", "#B9C6D3", 18f, 1f, activeTextHex = "#03150B", railHex = "#092019"),
        DOT_STYLE("dot_style", "Dot style", "#000000", "#111111", "#444444", "#FF3B30", "#FFFFFF", "#FF6B62", 28f, 1f, activeTextHex = "#000000"),
        GLASS("glass", "Glass", "#0E1320", "#1FFFFFFF", "#47FFFFFF", "#8B6CFF", "#FFFFFF", "#C8CEF0", 24f, 1f, activeTextHex = "#0D0620"),
        MATERIAL("material", "Material", "#141218", "#211F26", "#49454F", "#D0BCFF", "#E6E0E9", "#CAC4D0", 20f, 1f, activeTextHex = "#21005D"),
        LIVE_TILES("live_tiles", "Live tiles", "#101010", "#222222", "#444444", "#FFB900", "#FFFFFF", "#B8B8B8", 4f, 1f, activeTextHex = "#000000"),
        CINEMA_ROWS("cinema_rows", "Cinema rows", "#0F0F10", "#1F1F22", "#333338", "#E5A00D", "#F5F5F5", "#ABABAF", 10f, 1f, activeTextHex = "#1A1200"),
        CONSOLE("console", "Console", "#0A1622", "#122538", "#24435F", "#80D4FF", "#EAF6FF", "#9DBBD3", 14f, 1f, activeTextHex = "#00263A"),
        ONE_HAND_SOFT("one_hand_soft", "One-hand soft", "#10151F", "#1B2333", "#2E3B55", "#3E91FF", "#F2F6FF", "#A9B5CC", 24f, 1f, activeTextHex = "#001633", railHex = "#161E2C"),
        BRUTALIST("brutalist", "Brutalist", "#FFE500", "#FFFFFF", "#000000", "#000000", "#000000", "#222222", 0f, 3f, activeTextHex = "#FFE500", isLight = true),
        TERMINAL("terminal", "Terminal", "#000000", "#07140A", "#1F6B33", "#33FF66", "#B8FFC8", "#6FBF82", 2f, 1f, activeTextHex = "#002208", railHex = "#030B05", isMonospace = true),
        SWISS("swiss", "Swiss", "#FFFFFF", "#F4F4F2", "#CFCFCB", "#C4170C", "#111111", "#55554F", 0f, 1f, activeTextHex = "#FFFFFF", railHex = "#F4F4F2", isLight = true),
        SYNTHWAVE("synthwave", "Synthwave", "#1A0B2E", "#2A1247", "#6D2C91", "#FF4FD8", "#FFF0FC", "#D3AEDD", 16f, 1f, activeTextHex = "#2B0022"),
        PAPER("paper", "Paper", "#F5F0E6", "#FFFBF2", "#D8CFBC", "#2F6B4F", "#26231D", "#665F52", 12f, 1f, activeTextHex = "#FFFFFF", isSerif = true, isLight = true)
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

    fun activeTextColor(theme: UiTheme): Int = Color.parseColor(theme.activeTextHex)

    fun isReducedMotion(): Boolean {
        return try {
            val scale = android.provider.Settings.Global.getFloat(
                appContext.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
            scale == 0f
        } catch (_: Exception) {
            false
        }
    }

    fun isSidebarTheme(theme: UiTheme): Boolean = theme.railHex != null

    fun createGlassHeroDrawable(density: Float): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.parseColor("#6A3FD0"), Color.parseColor("#1C2A6B"))
        ).apply {
            cornerRadius = 28f * density
            setStroke((1f * density).toInt(), Color.parseColor("#47FFFFFF"))
        }
    }

    fun toolbarBackgroundDrawable(theme: UiTheme, density: Float): GradientDrawable {
        val fill = when {
            theme == UiTheme.GLASS -> Color.parseColor("#C714163E")
            theme == UiTheme.SOFT_DARK -> Color.parseColor("#E6092019")
            theme.isLight -> Color.parseColor("#F012141A")
            else -> Color.parseColor("#E60A121C")
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = (if (theme.cornerDp == 0f) 4f else 34f) * density
            setColor(fill)
            if (theme == UiTheme.DOT_STYLE) {
                setStroke((2f * density).toInt(), Color.parseColor(theme.accentHex), 5f * density, 4f * density)
            } else {
                setStroke((1.5f * density).toInt(), Color.parseColor(theme.accentHex))
            }
        }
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
        val strokePx = if (focused) (3.5f * density).toInt() else (theme.borderWidthDp * density).toInt()
        val strokeColor = if (focused) {
            Color.parseColor(theme.accentHex)
        } else {
            Color.parseColor(theme.borderHex)
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.parseColor(theme.surfaceHex))
            if (strokePx > 0) {
                if (theme == UiTheme.DOT_STYLE && !focused) {
                    setStroke(strokePx, strokeColor, 4f * density, 4f * density)
                } else {
                    setStroke(strokePx, strokeColor)
                }
            }
        }
    }

    fun createInteractiveSurfaceDrawable(
        theme: UiTheme,
        density: Float,
        isActive: Boolean = false
    ): Drawable {
        val radiusPx = theme.cornerDp * density
        val accent = Color.parseColor(theme.accentHex)
        val glowColor = Color.argb(66, Color.red(accent), Color.green(accent), Color.blue(accent))
        val focusFillColor = if (isActive) accent else Color.parseColor(theme.surfaceHex)

        val focusGlow = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx + 4f * density
            setColor(Color.TRANSPARENT)
            setStroke((5f * density).toInt(), glowColor)
        }
        val focusRing = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(focusFillColor)
            setStroke((3.5f * density).toInt(), if (theme == UiTheme.BRUTALIST) Color.BLACK else accent)
        }
        val focusedDrawable = android.graphics.drawable.LayerDrawable(arrayOf(focusGlow, focusRing)).apply {
            val inset = (3f * density).toInt()
            setLayerInset(1, inset, inset, inset, inset)
        }

        val normalFillColor = if (isActive) accent else Color.parseColor(theme.surfaceHex)
        val normalStrokePx = (theme.borderWidthDp * density).toInt()
        val normalCore = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(normalFillColor)
            if (normalStrokePx > 0) {
                if (theme == UiTheme.DOT_STYLE) {
                    setStroke(normalStrokePx, Color.parseColor(theme.borderHex), 4f * density, 4f * density)
                } else {
                    setStroke(normalStrokePx, Color.parseColor(theme.borderHex))
                }
            }
        }
        val normalDrawable: Drawable = if (theme == UiTheme.BRUTALIST) {
            val shadow = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 0f
                setColor(Color.BLACK)
            }
            val off = (4f * density).toInt()
            android.graphics.drawable.LayerDrawable(arrayOf(shadow, normalCore)).apply {
                setLayerInset(0, off, off, 0, 0)
                setLayerInset(1, 0, 0, off, off)
            }
        } else {
            normalCore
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
                color = Color.parseColor("#333333")
            }
            canvas.drawCircle(step / 2f, step / 2f, (1f * density).coerceAtLeast(1f), dotPaint)
            return ShapeDrawable(RectShape()).apply {
                paint.shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            }
        }
        if (theme == UiTheme.GLASS) {
            return object : Drawable() {
                private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun draw(canvas: Canvas) {
                    val b = bounds
                    val w = b.width().toFloat().coerceAtLeast(1f)
                    val h = b.height().toFloat().coerceAtLeast(1f)
                    canvas.drawColor(Color.parseColor("#0E1320"))
                    val radiusBase = maxOf(w, h)
                    // Pink glow at 18% 32%
                    paint.shader = android.graphics.RadialGradient(
                        b.left + w * 0.18f, b.top + h * 0.32f, radiusBase * 0.45f,
                        Color.argb(199, 235, 65, 130), Color.TRANSPARENT, Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(b, paint)
                    // Violet glow at 82% 28%
                    paint.shader = android.graphics.RadialGradient(
                        b.left + w * 0.82f, b.top + h * 0.28f, radiusBase * 0.45f,
                        Color.argb(191, 115, 70, 245), Color.TRANSPARENT, Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(b, paint)
                    // Cyan glow at 50% 98%
                    paint.shader = android.graphics.RadialGradient(
                        b.left + w * 0.50f, b.top + h * 0.98f, radiusBase * 0.42f,
                        Color.argb(166, 0, 195, 220), Color.TRANSPARENT, Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(b, paint)
                    paint.shader = null
                }
                override fun setAlpha(alpha: Int) { paint.alpha = alpha }
                override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
                @Deprecated("Deprecated in Java")
                override fun getOpacity(): Int = android.graphics.PixelFormat.OPAQUE
            }
        }
        val colors = when (theme) {
            UiTheme.SOFT_DARK -> intArrayOf(
                Color.parseColor("#04100F"),
                Color.parseColor("#05121C"),
                Color.parseColor("#071925")
            )
            UiTheme.SYNTHWAVE -> intArrayOf(
                Color.parseColor("#1A0B2E"),
                Color.parseColor("#35145B"),
                Color.parseColor("#1A0B2E")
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
