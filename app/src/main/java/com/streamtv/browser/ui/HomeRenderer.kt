package com.streamtv.browser.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.streamtv.browser.R
import com.streamtv.browser.model.Bookmark
import com.streamtv.browser.model.InstalledApp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

data class HomeState(
    val bookmarks: List<Bookmark>,
    val apps: List<InstalledApp>,
    val picks: List<Bookmark>,
    val streaming: Boolean,
    val adBlockOn: Boolean,
    val blockedCount: Int,
    val remoteRunning: Boolean
)

enum class HomeNav(val label: String) {
    FOR_YOU("For you"), STREAMING("Streaming"), SEARCH_WEB("Search Web"),
    QR("QR"), TABS("Tabs"), EXTENSIONS("Extensions"), HISTORY("History"),
    DESIGN("Design"), TOUR("? Tour")
}

interface HomeActions {
    fun onNav(item: HomeNav)
    fun onSearch()
    fun onVoice()
    fun onEngine(engine: ThemeManager.SearchEngine)
    fun onOpenUrl(url: String)
    fun onOpenApp(app: InstalledApp)
    fun onAppMenu(app: InstalledApp)
    fun onBookmarkMenu(bookmark: Bookmark)
    fun onAddSite()
}

/**
 * Builds the Home screen for the active design into [root]. Every focusable view is tagged with
 * a stable key so focus survives a rebuild.
 */
@SuppressLint("SetTextI18n")
class HomeRenderer(
    private val root: FrameLayout,
    private val themeManager: ThemeManager,
    private val actions: HomeActions
) {
    private val context: Context = root.context
    private val density = context.resources.displayMetrics.density

    private lateinit var theme: ThemeManager.UiTheme
    private lateinit var state: HomeState
    private lateinit var face: Typeface
    private var textPrimary = 0
    private var textSecondary = 0
    private var onAccent = 0
    private val clockViews = mutableListOf<Pair<TextView, String>>()
    private var defaultFocus: View? = null

    fun render(newState: HomeState) {
        val focusedTag = root.findFocus()?.tag as? String
        theme = themeManager.currentTheme
        state = newState
        face = themeManager.typefaceFor(theme)
        textPrimary = Color.parseColor(theme.textPrimaryHex)
        textSecondary = Color.parseColor(theme.textSecondaryHex)
        onAccent = themeManager.activeTextColor(theme)
        clockViews.clear()
        defaultFocus = null
        root.removeAllViews()

        val layout = HomeLayout.of(theme)
        val screenDp = context.resources.displayMetrics.widthPixels / density
        val width = if (screenDp > MAX_WIDTH_DP) dp(MAX_WIDTH_DP) else MATCH
        val content = when (layout) {
            HomeLayout.SIDEBAR -> sidebar()
            HomeLayout.DOT -> dot()
            HomeLayout.GLASS -> glass()
            HomeLayout.BRUTALIST -> brutalist()
            HomeLayout.GRID -> grid()
        }
        root.addView(content, FrameLayout.LayoutParams(width, WRAP, Gravity.CENTER_HORIZONTAL))
        tickClock()
        focusedTag?.let { focusTag(it) }
    }

    fun focusTag(tag: String): Boolean = root.findViewWithTag<View>(tag)?.requestFocus() == true

    /** Focuses the first item on Home. */
    fun focusDefault() {
        defaultFocus?.requestFocus()
    }

    fun tickClock() {
        val now = Date()
        clockViews.forEach { (view, pattern) ->
            view.text = SimpleDateFormat(pattern, Locale.getDefault()).format(now)
        }
    }

    // ---------------------------------------------------------------- layouts

    private fun grid(): View = page().apply {
        addView(topNav(centered = false))
        addView(column(Gravity.CENTER_HORIZONTAL).apply {
            addView(brandRow(17f), lp(WRAP, WRAP))
            addView(headline("What do you want to watch?", 32f), lp(WRAP, WRAP, top = 6, bottom = 14))
            addView(searchRow(), lp(dp(640), WRAP))
            addView(enginePills(), lp(WRAP, WRAP, top = 10))
        }, lp(MATCH, WRAP, top = 14))
        sections(this, HomeLayout.GRID)
    }

    private fun glass(): View = page().apply {
        addView(topNav(centered = true))
        val hero = column(Gravity.CENTER_HORIZONTAL).apply {
            background = SurfaceDrawable(
                density, 28f, 0, Color.parseColor("#47FFFFFF"), 1f, glass = true,
                gradientColors = intArrayOf(Color.parseColor("#6A3FD0"), Color.parseColor("#1C2A6B"))
            )
            setPadding(dp(24), dp(18), dp(24), dp(18))
            addView(headline("What do you want to watch?", 30f))
            addView(statusLabel(), lp(WRAP, WRAP, top = 4, bottom = 12))
            addView(searchRow(), lp(dp(640), WRAP))
            addView(enginePills(), lp(WRAP, WRAP, top = 10))
        }
        addView(hero, lp(MATCH, WRAP, top = 14))
        sections(this, HomeLayout.GLASS)
    }

    private fun dot(): View = page().apply {
        addView(topNav(centered = false))
        val clock = column(Gravity.CENTER).apply {
            background = themeManager.surface(theme, density)
            setPadding(dp(18), dp(18), dp(18), dp(18))
            listOf("HH", "mm").forEach { pattern ->
                addView(text("", 76f, textPrimary).also {
                    it.includeFontPadding = false
                    it.gravity = Gravity.CENTER
                    clockViews += it to pattern
                })
            }
            val date = text("", 13f, textSecondary).also { clockViews += it to "EEE d MMM" }
            addView(date, lp(WRAP, WRAP, top = 8))
            addView(statusLabel(), lp(WRAP, WRAP, top = 2))
        }
        val right = column(Gravity.START).apply {
            addView(text("STREAMDECKTV", 24f, textPrimary))
            addView(searchRow(), lp(MATCH, WRAP, top = 10))
            addView(enginePills(), lp(WRAP, WRAP, top = 8))
            addView(bookmarkRow(HomeLayout.DOT), lp(MATCH, WRAP, top = 14))
        }
        addView(row().apply {
            gravity = Gravity.TOP
            addView(clock, lp(dp(290), MATCH, end = 20))
            addView(right, weighted())
        }, lp(MATCH, WRAP, top = 14))
        sections(this, HomeLayout.DOT, includeBookmarks = false)
    }

    private fun brutalist(): View = page().apply {
        addView(topNav(centered = false))
        val title = headline("WHAT DO YOU WANT TO WATCH?", 46f).apply {
            gravity = Gravity.START
            maxLines = 5
        }
        val sites = column(Gravity.START).apply {
            state.bookmarks.forEachIndexed { index, bookmark ->
                val number = String.format(Locale.US, "%02d", index + 1)
                val line = listCard("$number   ${bookmark.title}", bookmark.url, themeManager.surface(theme, density))
                line.tag = "bm:${bookmark.id}"
                line.setOnClickListener { actions.onOpenUrl(bookmark.url) }
                line.setOnLongClickListener { actions.onBookmarkMenu(bookmark); true }
                addView(withMore(line, bookmark.id) { actions.onBookmarkMenu(bookmark) }, lp(MATCH, dp(48), bottom = 8))
            }
            addView(addSiteCard(), lp(MATCH, dp(48)))
        }
        addView(row().apply {
            gravity = Gravity.TOP
            addView(title, weighted(end = 24))
            addView(sites, weighted())
        }, lp(MATCH, WRAP, top = 18))
        addView(searchRow(), lp(MATCH, WRAP, top = 18))
        addView(enginePills(), lp(WRAP, WRAP, top = 12))
        sections(this, HomeLayout.BRUTALIST, includeBookmarks = false)
    }

    private fun sidebar(): View {
        val rail = column(Gravity.START).apply {
            setBackgroundColor(Color.parseColor(theme.railHex))
            setPadding(dp(14), dp(18), dp(14), dp(18))
            addView(brandRow(16f), lp(WRAP, WRAP, bottom = 14))
            listOf(HomeNav.FOR_YOU, HomeNav.STREAMING, HomeNav.SEARCH_WEB).forEach {
                addView(navPill(it, leftAligned = true), lp(MATCH, dp(36), bottom = 6))
            }
            addView(View(context).apply { setBackgroundColor(Color.parseColor(theme.borderHex)) }, lp(MATCH, dp(1), top = 6, bottom = 12))
            listOf(HomeNav.QR, HomeNav.TABS, HomeNav.EXTENSIONS, HomeNav.HISTORY, HomeNav.DESIGN, HomeNav.TOUR).forEach {
                addView(navPill(it, leftAligned = true), lp(MATCH, dp(34), bottom = 5))
            }
        }
        val main = page().apply {
            setPadding(dp(24), dp(20), dp(28), dp(16))
            addView(row().apply {
                addView(headline("What do you want to watch?", 26f).apply { gravity = Gravity.START }, weighted())
                addView(column(Gravity.END).apply {
                    addView(text("", 22f, textPrimary).also { clockViews += it to "HH:mm" })
                    addView(statusLabel())
                }, lp(WRAP, WRAP, start = 12))
            }, lp(MATCH, WRAP, bottom = 14))
            addView(searchRow(), lp(MATCH, WRAP))
            addView(enginePills(), lp(WRAP, WRAP, top = 10))
            sections(this, HomeLayout.SIDEBAR)
        }
        return row().apply {
            gravity = Gravity.TOP
            minimumHeight = context.resources.displayMetrics.heightPixels
            addView(rail, lp(dp(204), MATCH))
            addView(main, weighted())
        }
    }

    /** Installed apps, bookmark row, Top picks and the remote legend. */
    private fun sections(parent: LinearLayout, layout: HomeLayout, includeBookmarks: Boolean = true) {
        val sidebar = layout == HomeLayout.SIDEBAR
        val liveTiles = theme == ThemeManager.UiTheme.LIVE_TILES

        if (state.apps.isNotEmpty()) {
            parent.addView(sectionTitle("Your apps"), lp(WRAP, WRAP, top = 18, bottom = 8))
            val cards = state.apps.map { app ->
                val card = tile(app.title, app.url, app.iconUrl)
                card.tag = "app:${app.id}"
                card.setOnClickListener { actions.onOpenApp(app) }
                card.setOnLongClickListener { actions.onAppMenu(app); true }
                withMore(card, app.id) { actions.onAppMenu(app) }
            }
            parent.addView(gridOf(cards, if (sidebar) 3 else if (liveTiles) 4 else 7, 96))
        }

        if (includeBookmarks) {
            parent.addView(sectionTitle("Your sites & bookmarks"), lp(WRAP, WRAP, top = 18, bottom = 8))
            parent.addView(bookmarkRow(layout))
        }

        parent.addView(
            sectionTitle(if (state.streaming) "Streaming apps" else "Top picks for you"),
            lp(WRAP, WRAP, top = 18, bottom = 8)
        )
        val picks = state.picks.map { pick -> pickCard(pick) }
        val pickColumns = if (sidebar || liveTiles) 4 else maxOf(picks.size, 6)
        parent.addView(gridOf(picks, pickColumns, 104))

        parent.addView(legend(), lp(MATCH, WRAP, top = 18))
    }

    private fun bookmarkRow(layout: HomeLayout): View {
        val height = when (layout) {
            HomeLayout.DOT -> 112
            HomeLayout.GLASS -> 140
            HomeLayout.SIDEBAR -> 92
            else -> 112
        }
        val cards = state.bookmarks.map { bookmark ->
            val card = tile(bookmark.title, bookmark.url, null)
            card.tag = "bm:${bookmark.id}"
            card.setOnClickListener { actions.onOpenUrl(bookmark.url) }
            card.setOnLongClickListener { actions.onBookmarkMenu(bookmark); true }
            withMore(card, bookmark.id) { actions.onBookmarkMenu(bookmark) }
        } + addSiteCard()
        return gridOf(cards, layout.bookmarkColumns(state.bookmarks.size), height)
    }

    // ---------------------------------------------------------------- pieces

    private fun topNav(centered: Boolean): View = row().apply {
        if (centered) gravity = Gravity.CENTER
        HomeNav.values().forEachIndexed { index, item ->
            if (!centered && item == HomeNav.QR) {
                addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            }
            addView(navPill(item, leftAligned = false), lp(WRAP, dp(36), start = if (index == 0) 0 else 8))
        }
    }

    private fun navPill(item: HomeNav, leftAligned: Boolean): TextView {
        val active = when (item) {
            HomeNav.FOR_YOU -> !state.streaming
            HomeNav.STREAMING -> state.streaming
            HomeNav.QR -> state.remoteRunning
            else -> false
        }
        val label = if (item == HomeNav.QR && state.remoteRunning) "QR • ON" else item.label
        return text(label, 13f, if (active) onAccent else textPrimary).apply {
            gravity = if (leftAligned) Gravity.CENTER_VERTICAL else Gravity.CENTER
            setPadding(dp(13), 0, dp(13), 0)
            background = themeManager.surface(theme, density, active = active, shadow = false)
            focusable(this, "nav:${item.name}")
            setOnClickListener { actions.onNav(item) }
            if (defaultFocus == null) defaultFocus = this
        }
    }

    private fun brandRow(size: Float): View = row().apply {
        addView(ImageView(context).apply { setImageResource(R.drawable.ic_streamdeck_logo) }, lp(dp(26), dp(26), end = 8))
        addView(text(context.getString(R.string.app_name), size, textPrimary).apply { setTypeface(face, Typeface.BOLD) })
    }

    private fun headline(value: String, size: Float) = text(value, size, textPrimary).apply {
        setTypeface(face, Typeface.BOLD)
        gravity = Gravity.CENTER
        maxLines = 2
    }

    private fun sectionTitle(value: String) = text(value, 15f, textPrimary).apply { setTypeface(face, Typeface.BOLD) }

    private fun statusLabel(): View {
        val status = if (state.adBlockOn) "Shields on · ${state.blockedCount} blocked" else "Shields off"
        return text(status, 12f, textSecondary)
    }

    private fun searchRow(): View {
        val engine = themeManager.currentSearchEngine
        val height = 52
        val bar = row().apply {
            background = themeManager.surface(theme, density)
            setPadding(dp(20), 0, dp(20), 0)
            focusable(this, "search")
            setOnClickListener { actions.onSearch() }
            val logo = ImageView(context)
            SiteLogoHelper.bindLogo(logo, engine.homepageUrl)
            addView(logo, lp(dp(22), dp(22), end = 12))
            addView(text("Search ${engine.label} or type a URL", 16f, textSecondary), weighted())
        }
        val voice = row().apply {
            gravity = Gravity.CENTER
            background = themeManager.surface(theme, density)
            setPadding(dp(16), 0, dp(16), 0)
            focusable(this, "voice")
            contentDescription = "Voice search"
            setOnClickListener { actions.onVoice() }
            addView(text("Voice", 14f, textPrimary))
        }
        return row().apply {
            addView(bar, LinearLayout.LayoutParams(0, dp(height), 1f))
            addView(voice, lp(WRAP, dp(height), start = 10))
        }
    }

    private fun enginePills(): View = row().apply {
        ThemeManager.SearchEngine.values().forEachIndexed { index, engine ->
            val active = engine == themeManager.currentSearchEngine
            val pill = row().apply {
                gravity = Gravity.CENTER
                background = themeManager.surface(theme, density, active = active, shadow = false)
                setPadding(dp(14), 0, dp(14), 0)
                focusable(this, "engine:${engine.id}")
                setOnClickListener { actions.onEngine(engine) }
                val logo = ImageView(context)
                SiteLogoHelper.bindLogo(logo, engine.homepageUrl)
                addView(logo, lp(dp(16), dp(16), end = 6))
                addView(text(engine.label, 13f, if (active) onAccent else textPrimary))
            }
            addView(pill, lp(WRAP, dp(34), start = if (index == 0) 0 else 8))
        }
    }

    private fun tile(title: String, url: String, iconUrl: String?): LinearLayout = column(Gravity.CENTER).apply {
        background = themeManager.surface(theme, density)
        setPadding(dp(8), dp(8), dp(8), dp(8))
        focusable(this)
        val logo = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        SiteLogoHelper.bindLogo(logo, url, iconUrl)
        addView(logo, lp(dp(40), dp(40), bottom = 8))
        addView(text(title, 13f, textPrimary).apply {
            gravity = Gravity.CENTER
            maxLines = 2
        }, lp(MATCH, WRAP))
    }

    /** A Top pick: the site's share image, when it has one, dimmed behind its logo and name. */
    private fun pickCard(pick: Bookmark): View = FrameLayout(context).apply {
        background = themeManager.surface(theme, density)
        focusable(this, "pick:${pick.url}")
        setOnClickListener { actions.onOpenUrl(pick.url) }
        val inset = dp(theme.borderWidthDp.toInt())
        setPadding(inset, inset, inset, inset)
        val art = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.35f
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val radius = minOf(theme.cornerDp * density, view.height / 2f)
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
        }
        SiteLogoHelper.bindBanner(art, pick.url)
        addView(art, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(column(Gravity.CENTER).apply {
            val logo = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            SiteLogoHelper.bindLogo(logo, pick.url)
            addView(logo, lp(dp(36), dp(36), bottom = 8))
            addView(text(pick.title, 13f, textPrimary).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP))
        }, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun listCard(title: String, url: String, surface: Drawable): LinearLayout = row().apply {
        background = surface
        setPadding(dp(14), 0, dp(40), 0)
        focusable(this)
        val logo = ImageView(context)
        SiteLogoHelper.bindLogo(logo, url)
        addView(logo, lp(dp(24), dp(24), end = 12))
        addView(text(title, 15f, textPrimary).apply { setTypeface(face, Typeface.BOLD) }, weighted())
    }

    private fun addSiteCard(): View = column(Gravity.CENTER).apply {
        val dash = SurfaceDrawable(
            density, theme.cornerDp, Color.TRANSPARENT, textSecondary, 1.5f, dashOnDp = 6f, dashOffDp = 4f
        )
        background = dash
        focusable(this, "add")
        setOnClickListener { actions.onAddSite() }
        addView(text("+ Add site", 13f, textPrimary).apply {
            gravity = Gravity.CENTER
            maxLines = 2
        })
    }

    /** Adds the always-visible "⋮" button, reached by pressing Up from the card. */
    private fun withMore(card: View, key: String, onMore: () -> Unit): View {
        card.id = View.generateViewId()
        val more = text("⋮", 16f, textPrimary).apply {
            id = View.generateViewId()
            gravity = Gravity.CENTER
            alpha = 0.7f
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            focusable(this, "more:$key")
            contentDescription = "Options"
            nextFocusDownId = card.id
            setOnClickListener { onMore() }
            setOnFocusChangeListener { v, has -> v.alpha = if (has) 1f else 0.7f }
        }
        card.nextFocusUpId = more.id
        return FrameLayout(context).apply {
            clipChildren = false
            addView(card, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(more, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(4)
                marginEnd = dp(6)
            })
        }
    }

    private fun legend(): View = text(
        "D-Pad Navigate  ·  OK Open  ·  Back Return  ·  Menu Controls  ·  R TV Reader  ·  Q Phone Remote",
        11f, textSecondary
    ).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = themeManager.surface(theme, density, shadow = false)
    }

    /** Equal-width columns. Short final rows are padded so cards keep the same width. */
    private fun gridOf(cards: List<View>, columns: Int, heightDp: Int): LinearLayout = column(Gravity.START).apply {
        cards.chunked(columns).forEachIndexed { rowIndex, chunk ->
            val line = row()
            for (i in 0 until columns) {
                line.addView(
                    chunk.getOrNull(i) ?: View(context),
                    LinearLayout.LayoutParams(0, dp(heightDp), 1f).apply { marginStart = if (i == 0) 0 else dp(10) }
                )
            }
            addView(line, lp(MATCH, WRAP, top = if (rowIndex == 0) 0 else 10))
        }
    }

    // ---------------------------------------------------------------- view helpers

    private fun dp(value: Int): Int = (value * density).toInt()

    private fun page(): LinearLayout = column(Gravity.START).apply { setPadding(dp(32), dp(20), dp(32), dp(16)) }

    private fun column(align: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = align
        clipChildren = false
        clipToPadding = false
    }

    private fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    private fun text(value: String, size: Float, color: Int) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = face
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun focusable(view: View, key: String? = null) {
        view.isFocusable = true
        view.isClickable = true
        if (key != null) view.tag = key
    }

    private fun lp(width: Int, height: Int, top: Int = 0, bottom: Int = 0, start: Int = 0, end: Int = 0) =
        LinearLayout.LayoutParams(width, height).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
            marginStart = dp(start)
            marginEnd = dp(end)
        }

    private fun weighted(end: Int = 0) =
        LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginEnd = dp(end) }

    private companion object {
        const val MAX_WIDTH_DP = 1440
    }
}
