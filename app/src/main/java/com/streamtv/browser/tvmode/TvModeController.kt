package com.streamtv.browser.tvmode

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamtv.browser.browser.AdBlockRules
import com.streamtv.browser.ui.SiteLogoHelper
import com.streamtv.browser.ui.SurfaceDrawable
import com.streamtv.browser.ui.ThemeManager
import com.streamtv.browser.ui.ToolbarStyle
import org.json.JSONObject

/**
 * Native Android TV Mode renderer (Part D):
 *   - Grid: still hero banner + horizontal RecyclerView rows + episode numbered tiles + filters
 *   - Article: centered 840dp readable column, 80%-160% text scale, accent blockquotes
 *   - Video: enlarged player bar (max 1180dp) with -10s / Play-Pause / +10s
 *   - Other: raises text size, clear focus ring, hides clutter (never auto-accepts cookies)
 *   - Floating bottom control pill: A-, %, A+, PgUp, PgDn, Comfort Filter, Menu, Original
 */
class TvModeController(
    private val context: Context,
    private val themeManager: ThemeManager,
    private val hostContainer: FrameLayout,
    private val onOriginalRequested: () -> Unit,
    private val onMediaSeek: (Int) -> Unit,
    private val onMediaPlayPause: () -> Unit
) {
    private val prefs = context.getSharedPreferences("streamtv_tv_mode", Context.MODE_PRIVATE)
    private var textScalePercent = 100
    private var comfortFilter = PageReaderModels.ComfortFilter.NORMAL
    private var lastSnapshot: PageReaderModels.PageSnapshot? = null
    private var lastPageType: PageReaderModels.PageType = PageReaderModels.PageType.OTHER
    private var lastWebView: WebView? = null
    private var lastFocusedRow = 0
    private var lastFocusedCard = 0

    val isVisible: Boolean get() = hostContainer.visibility == View.VISIBLE

    /**
     * Returns whether a per-host TV Mode preference was saved by the user.
     * Used to automatically re-enter TV Mode on revisit for opted-in sites.
     */
    fun isRememberedForHost(url: String?): Boolean {
        val host = AdBlockRules.extractHost(url) ?: return false
        return prefs.getBoolean("tvmode_$host", false)
    }

    fun setRememberedForHost(url: String?, enabled: Boolean) {
        val host = AdBlockRules.extractHost(url) ?: return
        prefs.edit().putBoolean("tvmode_$host", enabled).apply()
    }

    fun enterTvMode(webView: WebView, url: String?) {
        lastWebView = webView
        val recipe = loadRecipeForUrl(url)
        val script = try {
            context.assets.open("page_reader.js").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            Toast.makeText(context, "Page reader asset missing", Toast.LENGTH_SHORT).show()
            return
        }
        val inject = if (recipe != null) {
            "window.__sdtvActiveRecipe = ${recipe.toJsObject()}; $script"
        } else {
            "window.__sdtvActiveRecipe = null; $script"
        }

        webView.evaluateJavascript(inject) { raw ->
            val snapshot = PageReaderModels.parseUntrustedSnapshot(raw)
            if (snapshot == null) {
                Toast.makeText(context, "Couldn't read page — staying in Original view", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            val type = PageReaderModels.classifyPage(snapshot)
            if (PageReaderModels.shouldStayInOriginalView(snapshot, type)) {
                val msg = if (snapshot.hasFormOrPayment) {
                    "Login/payment page — keeping Original view"
                } else {
                    "Too little structured content — keeping Original view"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            lastSnapshot = snapshot
            lastPageType = type
            setRememberedForHost(url, true)
            if (type == PageReaderModels.PageType.OTHER) {
                applyOtherModeCss(webView)
                Toast.makeText(context, "TV Other view active (text enlarged, clutter hidden)", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            renderNativeOverlay(snapshot, type)
        }
    }

    fun exitTvMode(url: String? = null) {
        if (url != null) setRememberedForHost(url, false)
        hostContainer.visibility = View.GONE
        hostContainer.removeAllViews()
        onOriginalRequested()
    }

    private fun loadRecipeForUrl(url: String?): PageReaderModels.SiteRecipe? {
        val host = AdBlockRules.extractHost(url) ?: return null
        if (!host.endsWith("hotstar.com")) return null
        return try {
            val json = context.assets.open("recipes/hotstar.json").bufferedReader().use { it.readText() }
            PageReaderModels.parseRecipe(json)
        } catch (_: Exception) {
            null
        }
    }

    private fun applyOtherModeCss(webView: WebView) {
        val js = """
            (function(){
              var s=document.getElementById('sdtv-other-mode');
              if(!s){ s=document.createElement('style'); s.id='sdtv-other-mode'; (document.head||document.documentElement).appendChild(s); }
              s.textContent='body{font-size:120%!important;line-height:1.6!important;}'
                +'*:focus{outline:3px solid #2FD57A!important;outline-offset:2px!important;}'
                +'[class*="smart-banner" i],[class*="app-banner" i]{display:none!important;}';
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun renderNativeOverlay(snapshot: PageReaderModels.PageSnapshot, type: PageReaderModels.PageType) {
        val theme = themeManager.currentTheme
        val density = context.resources.displayMetrics.density
        val textPrimary = if (comfortFilter == PageReaderModels.ComfortFilter.HIGH_CONTRAST) Color.WHITE else Color.parseColor(theme.textPrimaryHex)
        val textSecondary = if (comfortFilter == PageReaderModels.ComfortFilter.HIGH_CONTRAST) Color.LTGRAY else Color.parseColor(theme.textSecondaryHex)
        val accent = Color.parseColor(theme.accentHex)
        val typeface = themeManager.typefaceFor(theme)

        hostContainer.removeAllViews()
        hostContainer.background = when (comfortFilter) {
            PageReaderModels.ComfortFilter.NIGHT_DIM -> GradientDrawable().apply { setColor(Color.parseColor("#0B0D12")) }
            PageReaderModels.ComfortFilter.WARM_NIGHT -> GradientDrawable().apply { setColor(Color.parseColor("#1B140C")) }
            PageReaderModels.ComfortFilter.HIGH_CONTRAST -> GradientDrawable().apply { setColor(Color.BLACK) }
            PageReaderModels.ComfortFilter.NORMAL -> themeManager.createBackgroundDrawable(theme, density)
        }

        val root = FrameLayout(context)
        val scrollView = ScrollView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setPadding((28 * density).toInt(), (24 * density).toInt(), (28 * density).toInt(), (92 * density).toInt())
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        scrollView.addView(body)

        when (type) {
            PageReaderModels.PageType.GRID -> renderGrid(body, snapshot, density, textPrimary, textSecondary, accent, typeface)
            PageReaderModels.PageType.ARTICLE -> renderArticle(body, snapshot, density, textPrimary, textSecondary, accent, typeface)
            PageReaderModels.PageType.VIDEO -> renderVideoBar(body, snapshot, density, textPrimary, textSecondary, accent, typeface)
            PageReaderModels.PageType.OTHER -> {}
        }

        val controlPill = buildFloatingPill(scrollView, snapshot, density, textPrimary, accent, typeface)
        root.addView(scrollView)
        root.addView(controlPill)
        hostContainer.addView(root)
        hostContainer.visibility = View.VISIBLE
    }

    private fun renderGrid(
        body: LinearLayout,
        snapshot: PageReaderModels.PageSnapshot,
        density: Float,
        textPrimary: Int,
        textSecondary: Int,
        accent: Int,
        typeface: android.graphics.Typeface
    ) {
        val theme = themeManager.currentTheme
        // Single still hero banner (zero auto-rotation)
        val heroCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = themeManager.createSurfaceDrawable(theme, density)
            val p = (20 * density).toInt()
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (18 * density).toInt() }
        }
        heroCard.addView(TextView(context).apply {
            text = snapshot.title.ifBlank { "Featured" }
            textSize = 24f
            setTextColor(textPrimary)
            this.typeface = typeface
        })
        val heroBtns = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * density).toInt() }
        }
        val firstCard = snapshot.rows.firstOrNull()?.cards?.firstOrNull()
        heroBtns.addView(makePillButton("▶ Watch", true, density, textPrimary, accent, typeface) {
            if (firstCard != null) clickCardInWebView(firstCard.id)
        })
        heroBtns.addView(makePillButton("Menu", false, density, textPrimary, accent, typeface) {
            showLinksMenu(snapshot)
        }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.marginStart = (10 * density).toInt()
        })
        heroCard.addView(heroBtns)
        body.addView(heroCard)

        // Episode numbered tiles with filter pills
        if (snapshot.episodes.isNotEmpty()) {
            val epFilterRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            listOf("All", "Season", "Sub", "Dub").forEach { label ->
                epFilterRow.addView(makePillButton(label, label == "All", density, textPrimary, accent, typeface) {
                    Toast.makeText(context, "Filter: $label", Toast.LENGTH_SHORT).show()
                }.apply {
                    val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    lp.marginEnd = (8 * density).toInt()
                    layoutParams = lp
                })
            }
            body.addView(epFilterRow)
            val epRv = RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
                adapter = SimpleCardAdapter(
                    snapshot.episodes.map { PageReaderModels.CardItem(it.id, "${it.number}. ${it.title}", "", "") },
                    themeManager,
                    onClick = { card -> clickCardInWebView(card.id) }
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * density).toInt(); bottomMargin = (16 * density).toInt() }
            }
            body.addView(epRv)
        }

        // Horizontal RecyclerView rows
        snapshot.rows.forEachIndexed { rIdx, row ->
            body.addView(TextView(context).apply {
                text = row.title
                textSize = 16f
                setTextColor(textPrimary)
                this.typeface = typeface
                setPadding(0, (8 * density).toInt(), 0, (6 * density).toInt())
            })
            val rv = RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
                adapter = SimpleCardAdapter(
                    items = row.cards,
                    themeManager = themeManager,
                    onClick = { card ->
                        lastFocusedRow = rIdx
                        clickCardInWebView(card.id)
                    }
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (14 * density).toInt() }
            }
            body.addView(rv)
        }
    }

    private fun renderArticle(
        body: LinearLayout,
        snapshot: PageReaderModels.PageSnapshot,
        density: Float,
        textPrimary: Int,
        textSecondary: Int,
        accent: Int,
        typeface: android.graphics.Typeface
    ) {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val maxW = (840 * density).toInt()
            val screenW = context.resources.displayMetrics.widthPixels - (56 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(minOf(maxW, screenW), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        column.addView(TextView(context).apply {
            text = snapshot.title
            textSize = 26f * (textScalePercent / 100f)
            setTextColor(textPrimary)
            this.typeface = typeface
            setPadding(0, 0, 0, (16 * density).toInt())
        })
        snapshot.articleBlocks.forEach { block ->
            val tv = TextView(context).apply {
                text = block.text
                setLineSpacing(0f, 1.7f)
                this.typeface = typeface
                when (block.kind) {
                    "h1", "h2", "h3" -> {
                        textSize = 20f * (textScalePercent / 100f)
                        setTextColor(textPrimary)
                        setPadding(0, (14 * density).toInt(), 0, (6 * density).toInt())
                    }
                    "blockquote" -> {
                        textSize = 16f * (textScalePercent / 100f)
                        setTextColor(textSecondary)
                        setPadding((16 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
                        background = GradientDrawable().apply {
                            setColor(Color.TRANSPARENT)
                            setStroke((3 * density).toInt(), accent)
                        }
                    }
                    else -> {
                        textSize = 16f * (textScalePercent / 100f)
                        setTextColor(textPrimary)
                        setPadding(0, (4 * density).toInt(), 0, (10 * density).toInt())
                    }
                }
            }
            column.addView(tv)
        }
        body.addView(column)
    }

    private fun renderVideoBar(
        body: LinearLayout,
        snapshot: PageReaderModels.PageSnapshot,
        density: Float,
        textPrimary: Int,
        textSecondary: Int,
        accent: Int,
        typeface: android.graphics.Typeface
    ) {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val maxW = (1180 * density).toInt()
            val screenW = context.resources.displayMetrics.widthPixels - (56 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(minOf(maxW, screenW), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            background = themeManager.createSurfaceDrawable(themeManager.currentTheme, density)
            setPadding((24 * density).toInt(), (24 * density).toInt(), (24 * density).toInt(), (24 * density).toInt())
        }
        card.addView(TextView(context).apply {
            text = snapshot.title.ifBlank { "Now Playing" }
            textSize = 22f
            setTextColor(textPrimary)
            this.typeface = typeface
        })
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (18 * density).toInt() }
        }
        controls.addView(makePillButton("-10s", false, density, textPrimary, accent, typeface) { onMediaSeek(-10) })
        controls.addView(makePillButton("Play / Pause", true, density, textPrimary, accent, typeface) { onMediaPlayPause() }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.marginStart = (12 * density).toInt()
            (layoutParams as? LinearLayout.LayoutParams)?.marginEnd = (12 * density).toInt()
        })
        controls.addView(makePillButton("+10s", false, density, textPrimary, accent, typeface) { onMediaSeek(10) })
        card.addView(controls)
        body.addView(card)
    }

    private fun buildFloatingPill(
        scrollView: ScrollView,
        snapshot: PageReaderModels.PageSnapshot,
        density: Float,
        textPrimary: Int,
        accent: Int,
        typeface: android.graphics.Typeface
    ): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val theme = themeManager.currentTheme
            val dotted = theme == ThemeManager.UiTheme.DOT_STYLE
            background = SurfaceDrawable(
                density = density,
                radiusDp = if (theme.cornerDp == 0f) 4f else 34f,
                fillColor = Color.parseColor(ToolbarStyle.background(theme)),
                borderColor = Color.parseColor(theme.accentHex),
                borderDp = if (dotted) 2f else 1.5f,
                dashOnDp = if (dotted) 0.1f else 0f,
                dashOffDp = if (dotted) 5f else 0f
            )
            val pH = (12 * density).toInt()
            val pV = (6 * density).toInt()
            setPadding(pH, pV, pH, pV)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = (18 * density).toInt() }

            addView(makePillButton("A−", false, density, textPrimary, accent, typeface) {
                textScalePercent = (textScalePercent - 10).coerceIn(80, 160)
                lastSnapshot?.let { renderNativeOverlay(it, lastPageType) }
            })
            addView(TextView(context).apply {
                text = " ${textScalePercent}% "
                setTextColor(textPrimary)
                this.typeface = typeface
                textSize = 12f
            })
            addView(makePillButton("A+", false, density, textPrimary, accent, typeface) {
                textScalePercent = (textScalePercent + 10).coerceIn(80, 160)
                lastSnapshot?.let { renderNativeOverlay(it, lastPageType) }
            })
            addView(makePillButton("PgUp", false, density, textPrimary, accent, typeface) {
                scrollView.smoothScrollBy(0, -400)
            })
            addView(makePillButton("PgDn", false, density, textPrimary, accent, typeface) {
                scrollView.smoothScrollBy(0, 400)
            })
            addView(makePillButton(comfortFilter.label, false, density, textPrimary, accent, typeface) {
                val values = PageReaderModels.ComfortFilter.values()
                comfortFilter = values[(comfortFilter.ordinal + 1) % values.size]
                lastSnapshot?.let { renderNativeOverlay(it, lastPageType) }
            })
            addView(makePillButton("Menu", false, density, textPrimary, accent, typeface) {
                showLinksMenu(snapshot)
            })
            addView(makePillButton("Original", true, density, textPrimary, accent, typeface) {
                exitTvMode(snapshot.url)
            })
        }
    }

    private fun makePillButton(
        label: String,
        active: Boolean,
        density: Float,
        textPrimary: Int,
        accent: Int,
        typeface: android.graphics.Typeface,
        onClick: () -> Unit
    ): TextView {
        return TextView(context).apply {
            text = label
            textSize = 12f
            isFocusable = true
            isClickable = true
            this.typeface = typeface
            val activeTxt = themeManager.activeTextColor(themeManager.currentTheme)
            setTextColor(if (active) activeTxt else textPrimary)
            background = themeManager.createInteractiveSurfaceDrawable(themeManager.currentTheme, density, isActive = active)
            setPadding((12 * density).toInt(), (7 * density).toInt(), (12 * density).toInt(), (7 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (4 * density).toInt() }
            setOnClickListener { onClick() }
        }
    }

    private fun showLinksMenu(snapshot: PageReaderModels.PageSnapshot) {
        val links = snapshot.sidebarLinks + snapshot.footerLinks
        if (links.isEmpty()) {
            Toast.makeText(context, "No sidebar or footer links found", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = links.map { it.title }.toTypedArray()
        AlertDialog.Builder(context, themeManager.dialogThemeRes(themeManager.currentTheme))
            .setTitle("Page Menu")
            .setItems(labels) { _, idx ->
                lastWebView?.loadUrl(links[idx].href)
                exitTvMode()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun clickCardInWebView(cardId: String) {
        val q = JSONObject.quote(cardId)
        lastWebView?.evaluateJavascript(
            "(function(){var el=document.querySelector('[data-sdtv-card-id='+$q+']');if(el){el.click();return true;}return false;})();",
            null
        )
        hostContainer.visibility = View.GONE
        onOriginalRequested()
    }

    private class SimpleCardAdapter(
        private val items: List<PageReaderModels.CardItem>,
        private val themeManager: ThemeManager,
        private val onClick: (PageReaderModels.CardItem) -> Unit
    ) : RecyclerView.Adapter<SimpleCardAdapter.VH>() {

        class VH(val root: LinearLayout, val img: ImageView, val title: TextView) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val density = ctx.resources.displayMetrics.density
            val theme = themeManager.currentTheme
            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true
                isClickable = true
                background = themeManager.createInteractiveSurfaceDrawable(theme, density)
                val w = (176 * density).toInt()
                layoutParams = RecyclerView.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = (10 * density).toInt()
                }
                setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            }
            val img = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (96 * density).toInt()
                )
            }
            val title = TextView(ctx).apply {
                maxLines = 2
                textSize = 12f
                setTextColor(Color.parseColor(theme.textPrimaryHex))
                typeface = themeManager.typefaceFor(theme)
                setPadding(0, (6 * density).toInt(), 0, 0)
            }
            root.addView(img)
            root.addView(title)
            return VH(root, img, title)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.title
            if (item.imageUrl.startsWith("https://") || item.imageUrl.startsWith("http://")) {
                SiteLogoHelper.bindLogo(holder.img, item.imageUrl)
            } else {
                holder.img.setImageDrawable(null)
            }
            holder.root.setOnClickListener { onClick(item) }
        }
    }
}
