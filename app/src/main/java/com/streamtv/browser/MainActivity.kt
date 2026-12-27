package com.streamtv.browser

import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.streamtv.browser.browser.AdBlocker
import com.streamtv.browser.browser.SiteProfileManager
import com.streamtv.browser.browser.TvWebViewFactory
import com.streamtv.browser.data.BrowserStorage
import com.streamtv.browser.databinding.ActivityMainBinding
import com.streamtv.browser.extensions.ExtensionManager
import com.streamtv.browser.model.Bookmark
import com.streamtv.browser.model.BrowserTab
import com.streamtv.browser.player.NativePlayerActivity
import com.streamtv.browser.player.StreamSniffer
import com.streamtv.browser.remote.PhoneRemoteServer
import com.streamtv.browser.ui.CircleSiteAdapter
import com.streamtv.browser.ui.HeroCardAdapter
import com.streamtv.browser.ui.SiteLogoHelper
import com.streamtv.browser.ui.ThemeManager
import java.net.URLEncoder
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var storage: BrowserStorage
    private lateinit var adBlocker: AdBlocker
    private lateinit var extensionManager: ExtensionManager
    private lateinit var themeManager: ThemeManager
    private val toolbarHandler = Handler(Looper.getMainLooper())
    private val autoHideToolbarRunnable = Runnable {
        if (!activeTab().isHome && !binding.etUrl.hasFocus()) {
            hideFloatingToolbar()
        }
    }
    private lateinit var heroCardAdapter: HeroCardAdapter
    private lateinit var circleSiteAdapter: CircleSiteAdapter

    private var featuredBookmark: Bookmark? = null

    private val tabs = mutableListOf<BrowserTab>()
    private var activeTabIndex = 0
    private var currentInputMode = SiteProfileManager.InputMode.CURSOR

    private var customVideoView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var phoneRemoteServer: PhoneRemoteServer? = null

    private val voiceSearchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val query = matches?.firstOrNull()?.trim()
            if (!query.isNullOrEmpty()) {
                loadUrlInActiveTab(normalizeInputToUrl(query))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        storage = BrowserStorage(this)
        adBlocker = AdBlocker(this)
        extensionManager = ExtensionManager(this)
        themeManager = ThemeManager(this)

        setupToolbar()
        setupHomeGrid()
        setupCursorLayout()
        applyThemeAndWallpaper()
        createNewTab(openHome = true)

        handleIntentUrl(intent)
        if (!themeManager.onboardingCompleted) {
            showOnboardingTour()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntentUrl(intent)
    }

    private fun handleIntentUrl(intent: Intent?) {
        val data = intent?.dataString ?: return
        if (data.startsWith("http://") || data.startsWith("https://")) {
            loadUrlInActiveTab(data)
        }
    }

    private fun setupToolbar() {
        binding.btnBack.setOnClickListener {
            val wv = activeTab().webView
            if (wv != null && wv.canGoBack()) {
                wv.goBack()
            } else {
                showHomeInActiveTab()
            }
        }
        binding.btnForward.setOnClickListener {
            activeTab().webView?.takeIf { it.canGoForward() }?.goForward()
        }
        binding.btnReload.setOnClickListener {
            val tab = activeTab()
            if (!tab.isHome) tab.webView?.reload()
        }
        binding.btnHome.setOnClickListener {
            showHomeInActiveTab()
        }
        binding.etUrl.setOnEditorActionListener { v, actionId, event ->
            val isGo = actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isGo) {
                val query = v.text.toString().trim()
                if (query.isNotEmpty()) {
                    loadUrlInActiveTab(normalizeInputToUrl(query))
                }
                true
            } else {
                false
            }
        }
        binding.btnVoice.setOnClickListener {
            launchVoiceSearch()
        }
        binding.btnPlayNative.setOnClickListener {
            val streamUrl = activeTab().detectedStreamUrl
            if (!streamUrl.isNullOrBlank()) {
                startActivity(
                    Intent(this, NativePlayerActivity::class.java)
                        .putExtra(NativePlayerActivity.EXTRA_STREAM_URL, streamUrl)
                )
            }
        }
        binding.btnBookmarkPage.setOnClickListener {
            val tab = activeTab()
            if (tab.isHome || tab.url.isBlank()) {
                Toast.makeText(this, "Open a webpage first to bookmark it", Toast.LENGTH_SHORT).show()
            } else {
                val updated = storage.addBookmark(tab.title, tab.url)
                heroCardAdapter.update(updated)
                circleSiteAdapter.update(updated)
                Toast.makeText(this, "Bookmarked: ${tab.title}", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnCursorMode.setOnClickListener {
            currentInputMode = when (currentInputMode) {
                SiteProfileManager.InputMode.CURSOR -> SiteProfileManager.InputMode.SPATIAL_DPAD
                SiteProfileManager.InputMode.SPATIAL_DPAD -> SiteProfileManager.InputMode.NATIVE_DPAD
                SiteProfileManager.InputMode.NATIVE_DPAD -> SiteProfileManager.InputMode.CURSOR
            }
            applyInputMode(currentInputMode)
        }
        binding.btnAdBlock.setOnClickListener {
            showAdBlockDialog()
        }
        binding.btnTabs.setOnClickListener {
            showTabsDialog()
        }
        binding.btnExtensions.setOnClickListener {
            showExtensionsDialog()
        }
        binding.btnPhoneRemote.setOnClickListener {
            showPhoneRemoteDialog()
        }
        binding.btnDesign.setOnClickListener {
            showThemeAndWallpaperDialog()
        }
        binding.btnHistory.setOnClickListener {
            showHistoryDialog()
        }
        binding.etUrl.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
            } else {
                scheduleToolbarAutoHide()
            }
        }
        val toolbarButtons: List<ImageButton> = listOf(
            binding.btnBack,
            binding.btnForward,
            binding.btnReload,
            binding.btnHome,
            binding.btnVoice,
            binding.btnBookmarkPage,
            binding.btnCursorMode,
            binding.btnAdBlock,
            binding.btnTabs,
            binding.btnExtensions,
            binding.btnPhoneRemote,
            binding.btnDesign,
            binding.btnHistory
        )
        toolbarButtons.forEach { btn ->
            btn.setOnFocusChangeListener { v, hasFocus ->
                val ib = v as ImageButton
                if (hasFocus) {
                    ib.setColorFilter(Color.BLACK)
                    binding.tvToolbarTooltip.text = ib.contentDescription
                    binding.tvToolbarTooltip.visibility = View.VISIBLE
                    scheduleToolbarAutoHide()
                } else {
                    ib.setColorFilter(Color.parseColor("#F5F5F7"))
                    if (toolbarButtons.none { it.hasFocus() }) {
                        binding.tvToolbarTooltip.visibility = View.GONE
                    }
                }
            }
        }
        binding.cursorLayout.onTopEdgeReached = {
            if (!activeTab().isHome && binding.floatingToolbarWrap.visibility != View.VISIBLE) {
                showFloatingToolbar(focusSearch = false)
            }
        }
        refreshAdBlockBadge()
    }

    private fun showFloatingToolbar(focusSearch: Boolean = true) {
        toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
        if (binding.floatingToolbarWrap.visibility != View.VISIBLE) {
            binding.floatingToolbarWrap.visibility = View.VISIBLE
            binding.floatingToolbarWrap.translationY = -120f
            binding.floatingToolbarWrap.alpha = 0f
            binding.floatingToolbarWrap.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(200)
                .start()
        }
        if (focusSearch) {
            binding.etUrl.requestFocus()
        }
        scheduleToolbarAutoHide()
    }

    private fun hideFloatingToolbar() {
        toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
        binding.tvToolbarTooltip.visibility = View.GONE
        if (binding.floatingToolbarWrap.visibility == View.VISIBLE) {
            binding.floatingToolbarWrap.animate()
                .translationY(-120f)
                .alpha(0f)
                .setDuration(180)
                .withEndAction {
                    binding.floatingToolbarWrap.visibility = View.GONE
                    activeTab().webView?.requestFocus()
                }
                .start()
        }
    }

    private fun scheduleToolbarAutoHide() {
        toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
        if (!activeTab().isHome && !binding.etUrl.hasFocus()) {
            toolbarHandler.postDelayed(autoHideToolbarRunnable, 4000L)
        }
    }

    private fun setupHomeGrid() {
        val bookmarks = storage.getBookmarks()
        featuredBookmark = bookmarks.firstOrNull()
        updateHeroSection(featuredBookmark)

        val onRemoveBookmark: (Bookmark) -> Unit = { bookmark ->
            AlertDialog.Builder(this)
                .setTitle("Remove Bookmark")
                .setMessage("Remove \"${bookmark.title}\" from bookmarks?")
                .setPositiveButton("Remove") { _, _ ->
                    val updated = storage.removeBookmark(bookmark.id)
                    heroCardAdapter.update(updated)
                    circleSiteAdapter.update(updated)
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        heroCardAdapter = HeroCardAdapter(
            items = bookmarks,
            onClick = { bookmark -> loadUrlInActiveTab(bookmark.url) },
            onFocusChanged = { bookmark ->
                featuredBookmark = bookmark
                updateHeroSection(bookmark)
            },
            onLongClick = onRemoveBookmark
        )
        circleSiteAdapter = CircleSiteAdapter(
            items = bookmarks,
            onClick = { bookmark -> loadUrlInActiveTab(bookmark.url) },
            onLongClick = onRemoveBookmark,
            onAddClick = { showAddBookmarkDialog() }
        )

        binding.rvTopPicks.apply {
            layoutManager = LinearLayoutManager(this@MainActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = heroCardAdapter
        }
        binding.rvCircleSites.apply {
            layoutManager = LinearLayoutManager(this@MainActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = circleSiteAdapter
        }

        binding.navForYou.setOnClickListener {
            heroCardAdapter.update(storage.getBookmarks())
        }
        binding.navStreaming.setOnClickListener {
            val streaming = storage.getBookmarks().filter {
                it.url.contains("youtube") || it.url.contains("hotstar") ||
                    it.url.contains("plex") || it.url.contains("twitch")
            }
            heroCardAdapter.update(if (streaming.isNotEmpty()) streaming else storage.getBookmarks())
        }
        binding.navGoogle.setOnClickListener {
            loadUrlInActiveTab(themeManager.currentSearchEngine.homepageUrl)
        }
        binding.btnHomeSearch.setOnClickListener {
            showFloatingToolbar(focusSearch = true)
        }
        binding.btnHomeVoice.setOnClickListener {
            launchVoiceSearch()
        }
        binding.btnHomeTheme.setOnClickListener {
            showThemeAndWallpaperDialog()
        }
        binding.btnHomeTour.setOnClickListener {
            showOnboardingTour()
        }
        binding.pillEngineGoogle.setOnClickListener { selectSearchEngine(ThemeManager.SearchEngine.GOOGLE) }
        binding.pillEngineYahoo.setOnClickListener { selectSearchEngine(ThemeManager.SearchEngine.YAHOO) }
        binding.pillEngineBing.setOnClickListener { selectSearchEngine(ThemeManager.SearchEngine.BING) }
        binding.pillEngineDuckDuckGo.setOnClickListener { selectSearchEngine(ThemeManager.SearchEngine.SAFARI) }
        SiteLogoHelper.bindLogo(binding.ivEngineGoogle, ThemeManager.SearchEngine.GOOGLE.homepageUrl)
        SiteLogoHelper.bindLogo(binding.ivEngineYahoo, ThemeManager.SearchEngine.YAHOO.homepageUrl)
        SiteLogoHelper.bindLogo(binding.ivEngineBing, ThemeManager.SearchEngine.BING.homepageUrl)
        SiteLogoHelper.bindLogo(binding.ivEngineDuckDuckGo, ThemeManager.SearchEngine.SAFARI.homepageUrl)
        updateSearchEngineUi()
    }

    private fun selectSearchEngine(engine: ThemeManager.SearchEngine) {
        themeManager.currentSearchEngine = engine
        updateSearchEngineUi()
    }

    private fun updateSearchEngineUi() {
        val active = themeManager.currentSearchEngine
        SiteLogoHelper.bindLogo(binding.ivActiveSearchLogo, active.homepageUrl)
        binding.tvHomeSearchPrompt.text = "Search ${active.label} or type a URL"
        binding.etUrl.hint = "Search ${active.label} or enter URL"

        val pills = listOf(
            ThemeManager.SearchEngine.GOOGLE to Pair(binding.pillEngineGoogle, binding.tvEngineGoogle),
            ThemeManager.SearchEngine.YAHOO to Pair(binding.pillEngineYahoo, binding.tvEngineYahoo),
            ThemeManager.SearchEngine.BING to Pair(binding.pillEngineBing, binding.tvEngineBing),
            ThemeManager.SearchEngine.SAFARI to Pair(binding.pillEngineDuckDuckGo, binding.tvEngineDuckDuckGo)
        )
        pills.forEach { (engine, views) ->
            val (pill, label) = views
            val isSelected = engine == active
            if (isSelected) {
                pill.setBackgroundResource(R.drawable.gtv_pill_bg)
                pill.alpha = 1f
                label.setTextColor(android.graphics.Color.WHITE)
            } else {
                pill.setBackgroundResource(R.drawable.glass_pill_bg)
                pill.alpha = 0.78f
                label.setTextColor(getColor(R.color.tv_text_primary))
            }
        }
    }

    private fun showAddBookmarkDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etTitle = EditText(this).apply {
            hint = "Site name (e.g. Netflix)"
        }
        val etSiteUrl = EditText(this).apply {
            hint = "URL (e.g. netflix.com)"
        }
        container.addView(etTitle)
        container.addView(etSiteUrl)

        AlertDialog.Builder(this)
            .setTitle("Add Site Bookmark")
            .setView(container)
            .setPositiveButton("Add") { _, _ ->
                val rawUrl = etSiteUrl.text.toString().trim()
                if (rawUrl.isBlank()) return@setPositiveButton
                val url = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "https://$rawUrl"
                val title = etTitle.text.toString().trim().ifBlank {
                    Uri.parse(url).host?.removePrefix("www.") ?: "Site"
                }
                val updated = storage.addBookmark(title, url)
                heroCardAdapter.update(updated)
                circleSiteAdapter.update(updated)
                Toast.makeText(this, "Added $title", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateHeroSection(bookmark: Bookmark?) {
        // Headline remains "What do you want to watch?" to keep the glass home clean.
    }

    private fun applyThemeAndWallpaper() {
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val textSecondary = Color.parseColor(theme.textSecondaryHex)
        val typeface = themeManager.typefaceFor(theme)

        binding.homeContainer.background = themeManager.createBackgroundDrawable(theme)
        binding.homeScrim.visibility = if (theme.isLight) View.GONE else View.VISIBLE
        binding.tvBrandWordmark.setTextColor(textPrimary)
        binding.tvBrandWordmark.typeface = typeface
        binding.tvHeroTitle.setTextColor(textPrimary)
        binding.tvHeroTitle.typeface = typeface
        binding.tvHomeSearchPrompt.setTextColor(textSecondary)
        binding.tvHomeSearchPrompt.typeface = typeface

        listOf(
            binding.navForYou,
            binding.navStreaming,
            binding.navGoogle,
            binding.btnHomeTheme,
            binding.btnHomeTour
        ).forEach { pill ->
            pill.background = themeManager.createSurfaceDrawable(theme, density)
            pill.setTextColor(textPrimary)
            pill.typeface = typeface
        }
        binding.btnHomeSearch.background = themeManager.createSurfaceDrawable(theme, density, focused = false)

        val preset = themeManager.currentWallpaper
        if (preset == ThemeManager.WallpaperPreset.BING_DAILY) {
            binding.ivHomeWallpaper.visibility = View.VISIBLE
            binding.ivHomeWallpaper.setImageDrawable(themeManager.createBackgroundDrawable(theme))
            themeManager.fetchBingDailyWallpaper { bmp ->
                if (bmp != null) {
                    runOnUiThread { binding.ivHomeWallpaper.setImageBitmap(bmp) }
                }
            }
        } else {
            binding.ivHomeWallpaper.setImageDrawable(themeManager.createBackgroundDrawable(theme))
        }
    }

    private fun showThemeAndWallpaperDialog() {
        val themes = ThemeManager.UiTheme.values()
        val themeLabels = themes.map {
            val mark = if (it == themeManager.currentTheme) "● " else "   "
            "$mark${it.label}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Choose your look")
            .setItems(themeLabels) { _, which ->
                themeManager.currentTheme = themes[which]
                applyThemeAndWallpaper()
                Toast.makeText(this, "Design: ${themes[which].label}", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Wallpaper") { _, _ ->
                showWallpaperPickerDialog()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showWallpaperPickerDialog() {
        val presets = ThemeManager.WallpaperPreset.values()
        val labels = presets.map {
            val mark = if (it == themeManager.currentWallpaper) "● " else ""
            "$mark${it.label}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Choose Home Wallpaper")
            .setItems(labels) { _, which ->
                themeManager.currentWallpaper = presets[which]
                applyThemeAndWallpaper()
                Toast.makeText(this, "Wallpaper: ${presets[which].label}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Back", null)
            .show()
    }

    private fun showOnboardingTour() {
        var step = 0
        val steps = listOf(
            Triple(
                "INTRODUCING STREAMDECKTV",
                "The web, reimagined for your TV.",
                "Pick your aesthetic right now — watch the home screen adapt live behind this card."
            ),
            Triple(
                "EFFORTLESS NAVIGATION",
                "Type with your phone. Search with Google.",
                "Press '/' anytime to search Google, use Arrow keys + Enter to browse rows, or scan a QR code to type from your phone."
            ),
            Triple(
                "BRAVE-STYLE SHIELDS",
                "Ad-free YouTube & Hotstar.",
                "Network filtering, JSON player pruning, and IMA ad-SDK blocking run automatically so you just watch."
            ),
            Triple(
                "READY TO STREAM",
                "You're all set.",
                "Jump straight into YouTube TV, Hotstar, or explore your customized home screen."
            )
        )

        fun addInteractiveChip(label: String, onClick: () -> Unit) {
            val chip = TextView(this).apply {
                text = label
                setTextColor(getColor(R.color.tv_text_primary))
                textSize = 13f
                setPadding(28, 16, 28, 16)
                setBackgroundResource(R.drawable.glass_pill_bg)
                isFocusable = true
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 14 }
                setOnClickListener { onClick() }
            }
            binding.onboardInteractiveRow.addView(chip)
        }

        fun renderStep() {
            val (badge, title, body) = steps[step]
            binding.tvOnboardStep.text = badge
            binding.tvOnboardTitle.text = title
            binding.tvOnboardBody.text = body
            binding.tvOnboardDots.text = (0..steps.lastIndex).joinToString(" ") { idx ->
                if (idx == step) "●" else "○"
            }
            binding.btnOnboardNext.text = if (step == steps.lastIndex) "Start Browsing" else "Continue →"

            binding.onboardInteractiveRow.removeAllViews()
            when (step) {
                0 -> {
                    ThemeManager.UiTheme.values().forEach { t ->
                        val mark = if (t == themeManager.currentTheme) "✓ " else ""
                        addInteractiveChip("$mark${t.label}") {
                            themeManager.currentTheme = t
                            applyThemeAndWallpaper()
                            renderStep()
                        }
                    }
                }
                1 -> {
                    addInteractiveChip("🔍 Try Google Search") {
                        themeManager.onboardingCompleted = true
                        binding.onboardingOverlay.visibility = View.GONE
                        showFloatingToolbar(focusSearch = true)
                    }
                    addInteractiveChip("📱 Pair Phone QR") {
                        showPhoneRemoteDialog()
                    }
                }
                2 -> {
                    val shieldState = if (adBlocker.isEnabled) "ON" else "OFF"
                    addInteractiveChip("🛡 Shields: $shieldState") {
                        adBlocker.isEnabled = !adBlocker.isEnabled
                        refreshAdBlockBadge()
                        renderStep()
                    }
                    addInteractiveChip("🖼 Bing Daily Wallpaper") {
                        themeManager.currentWallpaper = ThemeManager.WallpaperPreset.BING_DAILY
                        applyThemeAndWallpaper()
                        Toast.makeText(this, "Bing Daily Wallpaper active", Toast.LENGTH_SHORT).show()
                    }
                }
                3 -> {
                    addInteractiveChip("▶ Open YouTube TV") {
                        themeManager.onboardingCompleted = true
                        binding.onboardingOverlay.visibility = View.GONE
                        loadUrlInActiveTab("https://www.youtube.com/tv")
                    }
                    addInteractiveChip("★ Open Hotstar") {
                        themeManager.onboardingCompleted = true
                        binding.onboardingOverlay.visibility = View.GONE
                        loadUrlInActiveTab("https://www.hotstar.com")
                    }
                }
            }

            // Apple-style subtle fade & slide-up transition
            binding.onboardingCard.alpha = 0f
            binding.onboardingCard.translationY = 22f
            binding.onboardingCard.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(260)
                .start()
        }

        binding.onboardingOverlay.visibility = View.VISIBLE
        binding.onboardingCard.visibility = View.GONE
        binding.wvOnboarding.visibility = View.VISIBLE
        binding.wvOnboarding.alpha = 1f
        binding.wvOnboarding.apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            removeJavascriptInterface("StreamDeckIntro")
            addJavascriptInterface(object {
                @JavascriptInterface
                fun onComplete(designId: String, searchId: String) {
                    runOnUiThread {
                        val pickedTheme = ThemeManager.UiTheme.values().firstOrNull { it.id == designId }
                            ?: ThemeManager.UiTheme.SOFT_DARK
                        val pickedEngine = ThemeManager.SearchEngine.values().firstOrNull { it.id == searchId }
                            ?: ThemeManager.SearchEngine.GOOGLE
                        themeManager.currentTheme = pickedTheme
                        themeManager.currentSearchEngine = pickedEngine
                        themeManager.onboardingCompleted = true
                        applyThemeAndWallpaper()
                        updateSearchEngineUi()

                        binding.wvOnboarding.animate()
                            .alpha(0f)
                            .setDuration(250)
                            .withEndAction {
                                binding.wvOnboarding.visibility = View.GONE
                                binding.wvOnboarding.loadUrl("about:blank")
                                binding.onboardingOverlay.visibility = View.GONE
                                binding.btnHomeSearch.requestFocus()
                            }
                            .start()
                    }
                }

                @JavascriptInterface
                fun onContinue() {
                    onComplete("soft_dark", themeManager.currentSearchEngine.id)
                }
            }, "StreamDeckIntro")
            loadUrl("file:///android_asset/welcome.html")
            requestFocus()
        }

        binding.btnOnboardSkip.setOnClickListener {
            themeManager.onboardingCompleted = true
            binding.onboardingOverlay.visibility = View.GONE
            binding.rvTopPicks.requestFocus()
        }
        binding.btnOnboardNext.setOnClickListener {
            if (step < steps.lastIndex) {
                step++
                renderStep()
            } else {
                themeManager.onboardingCompleted = true
                binding.onboardingOverlay.visibility = View.GONE
                binding.rvTopPicks.requestFocus()
            }
        }
    }

    private fun setupCursorLayout() {
        binding.cursorLayout.targetWebViewProvider = {
            val tab = tabs.getOrNull(activeTabIndex)
            if (tab != null && !tab.isHome) tab.webView else null
        }
        binding.cursorLayout.onTopEdgeReached = {
            if (!activeTab().isHome) {
                showFloatingToolbar(focusSearch = true)
            }
        }
    }

    private fun activeTab(): BrowserTab = tabs[activeTabIndex]

    private fun createNewTab(openHome: Boolean = true, urlToLoad: String? = null) {
        val tab = BrowserTab(id = UUID.randomUUID().toString(), isHome = openHome)
        tabs.add(tab)
        switchToTab(tabs.lastIndex)
        if (!urlToLoad.isNullOrBlank()) {
            loadUrlInActiveTab(urlToLoad)
        }
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return
        activeTabIndex = index
        val tab = activeTab()

        binding.webViewContainer.removeAllViews()
        if (tab.isHome) {
            binding.homeContainer.visibility = View.VISIBLE
            binding.etUrl.setText("")
            binding.progressBar.visibility = View.GONE
            toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
            binding.floatingToolbarWrap.visibility = View.VISIBLE
            binding.floatingToolbarWrap.translationY = 0f
            binding.floatingToolbarWrap.alpha = 1f
        } else {
            binding.homeContainer.visibility = View.GONE
            val wv = ensureWebView(tab)
            binding.webViewContainer.addView(wv)
            binding.etUrl.setText(tab.url)
            applyInputMode(SiteProfileManager.resolveProfile(tab.url).inputMode)
            toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
            binding.floatingToolbarWrap.visibility = View.GONE
        }
        binding.tvTabsBadge.text = "${tabs.size}"
        refreshNativeStreamButton()
        binding.cursorLayout.invalidate()
    }

    private fun showHomeInActiveTab() {
        val tab = activeTab()
        tab.isHome = true
        tab.title = "Home"
        binding.homeContainer.visibility = View.VISIBLE
        binding.webViewContainer.removeAllViews()
        binding.etUrl.setText("")
        binding.progressBar.visibility = View.GONE
        toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
        binding.floatingToolbarWrap.visibility = View.VISIBLE
        binding.floatingToolbarWrap.translationY = 0f
        binding.floatingToolbarWrap.alpha = 1f
        binding.cursorLayout.invalidate()
    }

    private fun applyInputMode(mode: SiteProfileManager.InputMode) {
        currentInputMode = mode
        binding.cursorLayout.cursorEnabled = (mode == SiteProfileManager.InputMode.CURSOR)
        val label = when (mode) {
            SiteProfileManager.InputMode.NATIVE_DPAD -> "TV D-Pad mode"
            SiteProfileManager.InputMode.SPATIAL_DPAD -> "Spatial D-Pad mode"
            SiteProfileManager.InputMode.CURSOR -> "Cursor mode"
        }
        binding.btnCursorMode.contentDescription = label
        if (binding.btnCursorMode.hasFocus()) {
            binding.tvToolbarTooltip.text = label
        }
    }

    private fun loadUrlInActiveTab(url: String) {
        val profile = SiteProfileManager.resolveProfile(url)
        val targetUrl = profile.redirectUrl ?: url

        val tab = activeTab()
        tab.isHome = false
        tab.url = targetUrl
        tab.detectedStreamUrl = null
        refreshNativeStreamButton()
        val wv = ensureWebView(tab)

        if (wv.settings.userAgentString != profile.userAgent) {
            wv.settings.userAgentString = profile.userAgent
        }
        applyInputMode(profile.inputMode)

        toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
        binding.floatingToolbarWrap.visibility = View.GONE
        binding.tvToolbarTooltip.visibility = View.GONE
        binding.homeContainer.visibility = View.GONE
        if (wv.parent == null) {
            binding.webViewContainer.removeAllViews()
            binding.webViewContainer.addView(wv)
        }
        binding.etUrl.setText(targetUrl)
        wv.loadUrl(targetUrl)
        wv.requestFocus()
        binding.cursorLayout.invalidate()
    }

    private fun ensureWebView(tab: BrowserTab): WebView {
        tab.webView?.let { return it }
        val webView = TvWebViewFactory.create(this, useDesktopUa = true)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val nextUrl = request?.url?.toString() ?: return false
                if (request.isForMainFrame && (nextUrl.startsWith("http://") || nextUrl.startsWith("https://"))) {
                    val profile = SiteProfileManager.resolveProfile(nextUrl)
                    if (view != null && view.settings.userAgentString != profile.userAgent) {
                        view.settings.userAgentString = profile.userAgent
                    }
                    if (view != null) {
                        adBlocker.injectSiteAdBlockScriptlets(view, nextUrl)
                    }
                    if (tab == activeTab()) {
                        applyInputMode(profile.inputMode)
                    }
                    if (profile.redirectUrl != null && profile.redirectUrl != nextUrl) {
                        view?.loadUrl(profile.redirectUrl)
                        return true
                    }
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString()
                if (adBlocker.shouldBlock(reqUrl)) {
                    adBlocker.recordBlocked()
                    runOnUiThread { refreshAdBlockBadge() }
                    return adBlocker.emptyResponse()
                }
                if (StreamSniffer.isStreamUrl(reqUrl)) {
                    tab.detectedStreamUrl = reqUrl
                    if (tab == activeTab()) {
                        runOnUiThread { refreshNativeStreamButton() }
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!url.isNullOrBlank()) {
                    tab.url = url
                    tab.detectedStreamUrl = null
                    val profile = SiteProfileManager.resolveProfile(url)
                    if (view != null && view.settings.userAgentString != profile.userAgent) {
                        view.settings.userAgentString = profile.userAgent
                    }
                    if (view != null) {
                        adBlocker.injectSiteAdBlockScriptlets(view, url)
                    }
                    if (tab == activeTab()) {
                        binding.etUrl.setText(url)
                        applyInputMode(profile.inputMode)
                        refreshNativeStreamButton()
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (view != null && !url.isNullOrBlank()) {
                    tab.url = url
                    tab.title = view.title ?: url
                    storage.addHistory(tab.title, url)
                    adBlocker.injectCosmeticFilters(view)
                    adBlocker.injectSiteAdBlockScriptlets(view, url)
                    SiteProfileManager.injectSiteOptimizations(view, url)
                    extensionManager.injectMatchingExtensions(view, url)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (tab == activeTab()) {
                    if (newProgress in 1..99) {
                        binding.progressBar.visibility = View.VISIBLE
                        binding.progressBar.progress = newProgress
                    } else {
                        binding.progressBar.visibility = View.GONE
                    }
                }
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                val drmGranted = request.resources.filter {
                    it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                }.toTypedArray()
                runOnUiThread {
                    if (drmGranted.isNotEmpty()) {
                        request.grant(drmGranted)
                    } else {
                        request.deny()
                    }
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) tab.title = title
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                // Block unsolicited popups when AdBlocker is enabled
                if (adBlocker.isEnabled && !isUserGesture) {
                    adBlocker.recordBlocked()
                    refreshAdBlockBadge()
                    return false
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val newTab = BrowserTab(id = UUID.randomUUID().toString(), isHome = false)
                tabs.add(newTab)
                val newWv = ensureWebView(newTab)
                transport.webView = newWv
                resultMsg.sendToTarget()
                switchToTab(tabs.lastIndex)
                return true
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customVideoView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                customVideoView = view
                customViewCallback = callback
                binding.fullscreenVideoContainer.addView(view)
                binding.fullscreenVideoContainer.visibility = View.VISIBLE
            }

            override fun onHideCustomView() {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                customVideoView?.let { binding.fullscreenVideoContainer.removeView(it) }
                customVideoView = null
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                binding.fullscreenVideoContainer.visibility = View.GONE
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            enqueueDownload(url, userAgent, contentDisposition, mimeType)
        }

        tab.webView = webView
        return webView
    }

    private fun normalizeInputToUrl(input: String): String {
        val trimmed = input.trim()
        return when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "${themeManager.currentSearchEngine.searchUrlPrefix}${URLEncoder.encode(trimmed, "UTF-8")}"
        }
    }

    private fun refreshAdBlockBadge() {
        val status = if (adBlocker.isEnabled) "${adBlocker.blockedCount.get()}" else "OFF"
        binding.tvAdBlockBadge.text = status
        binding.btnAdBlock.contentDescription = "Ads blocked: $status"
    }

    private fun refreshNativeStreamButton() {
        val tab = tabs.getOrNull(activeTabIndex)
        val hasStream = tab != null && !tab.isHome && !tab.detectedStreamUrl.isNullOrBlank()
        binding.btnPlayNative.visibility = if (hasStream) View.VISIBLE else View.GONE
    }

    private fun launchVoiceSearch() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak URL or search query")
        }
        try {
            voiceSearchLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Voice search service not available on this device", Toast.LENGTH_SHORT).show()
        }
    }

    private fun enqueueDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        try {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimeType)
                addRequestHeader("User-Agent", userAgent ?: SiteProfileManager.DESKTOP_USER_AGENT)
                setTitle(fileName)
                setDescription("Downloading via StreamDeckTV")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(this, "Downloading $fileName…", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Download failed: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showPhoneRemoteDialog() {
        if (phoneRemoteServer == null) {
            phoneRemoteServer = PhoneRemoteServer(
                onUrlReceived = { urlInput ->
                    runOnUiThread { loadUrlInActiveTab(normalizeInputToUrl(urlInput)) }
                },
                onRemoteKeyReceived = { keyName ->
                    runOnUiThread { handlePhoneRemoteKey(keyName) }
                }
            )
        }
        val remoteUrl = phoneRemoteServer?.start()
        if (remoteUrl == null) {
            Toast.makeText(this, "Connect TV to Wi-Fi/LAN to use Phone Remote", Toast.LENGTH_LONG).show()
            return
        }

        val qrBitmap = phoneRemoteServer!!.generateQrBitmap(remoteUrl)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(36, 28, 36, 20)
        }
        val iv = ImageView(this).apply {
            setImageBitmap(qrBitmap)
            layoutParams = LinearLayout.LayoutParams(420, 420)
        }
        val tv = TextView(this).apply {
            text = "Scan QR or open on your phone:\n$remoteUrl"
            gravity = Gravity.CENTER
            textSize = 15f
            setPadding(0, 18, 0, 0)
        }
        container.addView(iv)
        container.addView(tv)

        AlertDialog.Builder(this)
            .setTitle("Phone-to-TV Remote Keyboard")
            .setView(container)
            .setPositiveButton("Keep Running", null)
            .setNegativeButton("Stop Server") { _, _ ->
                phoneRemoteServer?.stop()
            }
            .show()
    }

    private fun handlePhoneRemoteKey(keyName: String) {
        val code = when (keyName) {
            "UP" -> KeyEvent.KEYCODE_DPAD_UP
            "DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
            "LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
            "RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "OK" -> KeyEvent.KEYCODE_DPAD_CENTER
            "BACK" -> KeyEvent.KEYCODE_BACK
            "MENU" -> KeyEvent.KEYCODE_MENU
            "PLAY_PAUSE" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            else -> return
        }
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun showTabsDialog() {
        val titles = tabs.mapIndexed { idx, t ->
            val prefix = if (idx == activeTabIndex) "● " else ""
            "$prefix${t.title.take(32)}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Tabs (${tabs.size})")
            .setItems(titles) { _, which -> switchToTab(which) }
            .setPositiveButton("+ New Tab") { _, _ -> createNewTab(openHome = true) }
            .setNegativeButton("Close Current") { _, _ ->
                if (tabs.size > 1) {
                    tabs.removeAt(activeTabIndex).webView?.destroy()
                    switchToTab((activeTabIndex - 1).coerceAtLeast(0))
                } else {
                    showHomeInActiveTab()
                }
            }
            .show()
    }

    private fun showHistoryDialog() {
        val history = storage.getHistory()
        if (history.isEmpty()) {
            Toast.makeText(this, "No browsing history yet", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = history.map { "${it.title}\n${it.url}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Browsing History")
            .setItems(labels) { _, which -> loadUrlInActiveTab(history[which].url) }
            .setNeutralButton("Clear History") { _, _ ->
                storage.clearHistory()
                Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showAdBlockDialog() {
        val state = if (adBlocker.isEnabled) "Enabled" else "Disabled"
        AlertDialog.Builder(this)
            .setTitle("Ad & Popup Blocker ($state)")
            .setMessage("Blocked ${adBlocker.blockedCount.get()} requests this session.")
            .setPositiveButton(if (adBlocker.isEnabled) "Disable" else "Enable") { _, _ ->
                adBlocker.isEnabled = !adBlocker.isEnabled
                refreshAdBlockBadge()
            }
            .setNeutralButton("+ Import EasyList") { _, _ ->
                val input = EditText(this).apply {
                    hint = "Paste EasyList rules (||ads.com^, ##.ad-banner)"
                    minLines = 3
                }
                AlertDialog.Builder(this)
                    .setTitle("Import EasyList / Block Rules")
                    .setView(input)
                    .setPositiveButton("Import") { _, _ ->
                        val count = adBlocker.importEasyListRules(input.text.toString())
                        Toast.makeText(this, "Imported $count rules", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showExtensionsDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_extensions, null)
        val container = dialogView.findViewById<LinearLayout>(R.id.extensionsListContainer)
        val btnAdd = dialogView.findViewById<TextView>(R.id.btnAddExtension)

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setNegativeButton("Close", null)
            .create()

        fun populate() {
            container.removeAllViews()
            extensionManager.getExtensions().forEach { ext ->
                val row = TextView(this).apply {
                    val status = if (ext.enabled) "ON" else "OFF"
                    val tag = if (ext.builtIn) "Built-in" else "Custom"
                    text = "[$status] ${ext.name} ($tag)\n${ext.description}\nMatch: ${ext.matchPattern}"
                    setTextColor(getColor(R.color.tv_text_primary))
                    textSize = 14f
                    setPadding(24, 18, 24, 18)
                    setBackgroundResource(R.drawable.tv_focus_bg)
                    isFocusable = true
                    isClickable = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = 12 }

                    setOnClickListener {
                        val nowEnabled = extensionManager.toggleExtension(ext.id)
                        Toast.makeText(
                            this@MainActivity,
                            "${ext.name}: ${if (nowEnabled) "ON" else "OFF"} (reload page to apply)",
                            Toast.LENGTH_SHORT
                        ).show()
                        populate()
                    }
                    if (!ext.builtIn) {
                        setOnLongClickListener {
                            extensionManager.removeExtension(ext.id)
                            populate()
                            true
                        }
                    }
                }
                container.addView(row)
            }
        }

        btnAdd.setOnClickListener {
            dialog.dismiss()
            showAddExtensionDialog()
        }

        populate()
        dialog.show()
    }

    private fun showAddExtensionDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 16)
        }
        val etName = EditText(this).apply { hint = "Extension Name (optional if UserScript)" }
        val etMatch = EditText(this).apply {
            hint = "Match URL Pattern (default: *://*/*)"
            setText("*://*/*")
        }
        val etCss = EditText(this).apply { hint = "Custom CSS (optional)" }
        val etJs = EditText(this).apply {
            hint = "JavaScript or ==UserScript== code"
            minLines = 4
        }
        layout.addView(etName)
        layout.addView(etMatch)
        layout.addView(etCss)
        layout.addView(etJs)

        AlertDialog.Builder(this)
            .setTitle("Install Userscript / Extension")
            .setView(layout)
            .setPositiveButton("Install") { _, _ ->
                val ext = extensionManager.addCustomExtension(
                    name = etName.text.toString(),
                    description = "Custom TV Userscript",
                    matchPattern = etMatch.text.toString(),
                    css = etCss.text.toString(),
                    js = etJs.text.toString()
                )
                Toast.makeText(this, "Installed: ${ext.name}", Toast.LENGTH_SHORT).show()
                val tab = activeTab()
                if (!tab.isHome) {
                    tab.webView?.let { extensionManager.injectMatchingExtensions(it, tab.url) }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (binding.floatingToolbarWrap.visibility == View.VISIBLE && !activeTab().isHome) {
            scheduleToolbarAutoHide()
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_MENU) {
                if (binding.floatingToolbarWrap.visibility == View.VISIBLE) {
                    hideFloatingToolbar()
                } else {
                    showFloatingToolbar(focusSearch = true)
                }
                return true
            }
            val isEditingText = currentFocus is EditText
            val isCtrl = event.isCtrlPressed
            if ((event.keyCode == KeyEvent.KEYCODE_SLASH && !isEditingText) ||
                (isCtrl && event.keyCode == KeyEvent.KEYCODE_L)
            ) {
                showFloatingToolbar(focusSearch = true)
                binding.etUrl.selectAll()
                return true
            }
            if (isCtrl && event.keyCode == KeyEvent.KEYCODE_T) {
                createNewTab(openHome = true)
                return true
            }
            if (isCtrl && event.keyCode == KeyEvent.KEYCODE_W) {
                if (tabs.size > 1) {
                    tabs.removeAt(activeTabIndex).webView?.destroy()
                    switchToTab((activeTabIndex - 1).coerceAtLeast(0))
                } else {
                    showHomeInActiveTab()
                }
                return true
            }
        }

        // Only route D-pad to active web mode when WebView itself has focus
        val currentFocusView = currentFocus
        val tab = tabs.getOrNull(activeTabIndex)
        if (tab != null && !tab.isHome && currentFocusView == tab.webView) {
            val wv = tab.webView
            if (event.action == KeyEvent.ACTION_DOWN && wv != null) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        SiteProfileManager.dispatchPlayPause(wv)
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        SiteProfileManager.dispatchMediaSeek(wv, 10)
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        SiteProfileManager.dispatchMediaSeek(wv, -10)
                        return true
                    }
                }
            }

            when (currentInputMode) {
                SiteProfileManager.InputMode.CURSOR -> {
                    if (binding.cursorLayout.handleKeyEvent(event)) return true
                }
                SiteProfileManager.InputMode.SPATIAL_DPAD -> {
                    if (wv != null && event.action == KeyEvent.ACTION_DOWN) {
                        if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && wv.scrollY == 0 &&
                            binding.floatingToolbarWrap.visibility != View.VISIBLE
                        ) {
                            showFloatingToolbar(focusSearch = true)
                            return true
                        }
                        val dir = when (event.keyCode) {
                            KeyEvent.KEYCODE_DPAD_UP -> "UP"
                            KeyEvent.KEYCODE_DPAD_DOWN -> "DOWN"
                            KeyEvent.KEYCODE_DPAD_LEFT -> "LEFT"
                            KeyEvent.KEYCODE_DPAD_RIGHT -> "RIGHT"
                            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> "ENTER"
                            else -> null
                        }
                        if (dir != null) {
                            SiteProfileManager.dispatchSpatialKey(wv, dir)
                            return true
                        }
                    } else if (event.action == KeyEvent.ACTION_UP && event.keyCode in setOf(
                            KeyEvent.KEYCODE_DPAD_UP,
                            KeyEvent.KEYCODE_DPAD_DOWN,
                            KeyEvent.KEYCODE_DPAD_LEFT,
                            KeyEvent.KEYCODE_DPAD_RIGHT,
                            KeyEvent.KEYCODE_DPAD_CENTER,
                            KeyEvent.KEYCODE_ENTER
                        )
                    ) {
                        return true
                    }
                }
                SiteProfileManager.InputMode.NATIVE_DPAD -> {
                    // Pass D-pad events straight through to YouTube TV / Plex native handlers
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customVideoView != null) {
            activeTab().webView?.webChromeClient?.onHideCustomView()
            return
        }
        val tab = activeTab()
        if (!tab.isHome && binding.floatingToolbarWrap.visibility == View.VISIBLE) {
            hideFloatingToolbar()
            return
        }
        val wv = tab.webView
        if (!tab.isHome && wv != null && wv.canGoBack()) {
            wv.goBack()
            return
        }
        if (!tab.isHome) {
            showHomeInActiveTab()
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        phoneRemoteServer?.stop()
        binding.wvOnboarding.destroy()
        tabs.forEach { it.webView?.destroy() }
        super.onDestroy()
    }
}
