package com.streamtv.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import com.streamtv.browser.browser.AdBlocker
import com.streamtv.browser.browser.BackHistoryHelper
import com.streamtv.browser.browser.BrowserUrlPolicy
import com.streamtv.browser.browser.DoublePressFullscreenHelper
import com.streamtv.browser.browser.SiteProfileManager
import com.streamtv.browser.browser.TvWebViewFactory
import com.streamtv.browser.browser.UrlHelper
import com.streamtv.browser.tvmode.TvModeController
import com.streamtv.browser.ui.TvShieldsDialog
import com.streamtv.browser.data.BrowserStorage
import com.streamtv.browser.databinding.ActivityMainBinding
import com.streamtv.browser.extensions.ExtensionManager
import com.streamtv.browser.model.Bookmark
import com.streamtv.browser.model.BrowserTab
import com.streamtv.browser.model.InstalledApp
import com.streamtv.browser.player.NativePlayerActivity
import com.streamtv.browser.player.PlayerHeaderPolicy
import com.streamtv.browser.player.StreamSniffer
import com.streamtv.browser.remote.PhoneRemoteServer
import com.streamtv.browser.remote.RemoteKeyMapper
import com.streamtv.browser.remote.RemoteTheme
import com.streamtv.browser.tv.TvChannelHelper
import com.streamtv.browser.ui.AppOpeningSplash
import com.streamtv.browser.ui.DesignPreviewAdapter
import com.streamtv.browser.ui.FocusRingView
import com.streamtv.browser.ui.HomeActions
import com.streamtv.browser.ui.HomeNav
import com.streamtv.browser.ui.HomeRenderer
import com.streamtv.browser.ui.HomeState
import com.streamtv.browser.ui.HistoryAdapter
import com.streamtv.browser.ui.SiteLogoHelper
import com.streamtv.browser.ui.SurfaceDrawable
import com.streamtv.browser.ui.TabsAdapter
import com.streamtv.browser.ui.ThemeManager
import com.streamtv.browser.ui.ToolbarStyle
import com.streamtv.browser.ui.TvReader
import com.streamtv.browser.ui.VoiceSearchPanel
import com.streamtv.browser.update.AppUpdater
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var storage: BrowserStorage
    private lateinit var adBlocker: AdBlocker
    private lateinit var extensionManager: ExtensionManager
    private lateinit var themeManager: ThemeManager
    private lateinit var tvModeController: TvModeController
    private var hotstarMuteRestoreRunnable: Runnable? = null
    private val toolbarHandler = Handler(Looper.getMainLooper())
    private val autoHideToolbarRunnable = Runnable {
        if (!activeTab().isHome && !binding.etUrl.hasFocus()) {
            hideFloatingToolbar()
        }
    }
    private lateinit var homeRenderer: HomeRenderer

    private var activeInstalledApp: InstalledApp? = null
    private val appWebViews = mutableMapOf<String, WebView>()
    private var appPopupWebView: WebView? = null
    private var homeFilterStreaming = false
    private var backLongPressConsumed = false
    private var previousFocusView: View? = null
    private var pendingFailedUrl: String? = null
    private var wallpaperRequestGen = 0L
    private val clockHandler = Handler(Looper.getMainLooper())
    private val clockRunnable = object : Runnable {
        override fun run() {
            if (binding.homeContainer.visibility == View.VISIBLE) {
                homeRenderer.tickClock()
                val delayMs = 60_000L - (System.currentTimeMillis() % 60_000L)
                clockHandler.postDelayed(this, delayMs.coerceAtLeast(1_000L))
            }
        }
    }

    private data class PendingDownload(
        val url: String,
        val userAgent: String?,
        val contentDisposition: String?,
        val mimeType: String?
    )

    private var pendingDownload: PendingDownload? = null
    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingDownload
        pendingDownload = null
        if (granted && pending != null) {
            enqueueDownload(pending.url, pending.userAgent, pending.contentDisposition, pending.mimeType)
        } else if (!granted && pending != null) {
            Toast.makeText(this, "Storage permission is required to download files", Toast.LENGTH_SHORT).show()
        }
    }

    private val tabs = mutableListOf<BrowserTab>()
    private var activeTabIndex = 0
    private var currentInputMode = SiteProfileManager.InputMode.SPATIAL_DPAD

    private var preferCursor = false
    private var customVideoView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var activeCustomViewChromeClient: WebChromeClient? = null
    private var phoneRemoteServer: PhoneRemoteServer? = null
    private var openingInternalScreen = false
    private val remoteStopHandler = Handler(Looper.getMainLooper())
    private val stopRemoteRunnable = Runnable {
        if (phoneRemoteServer?.isRunning() == true) {
            phoneRemoteServer?.stop()
            updatePhoneRemoteIndicator()
        }
    }
    private val tabWebViewLru = mutableListOf<String>()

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

    private var voiceSearchPanel: VoiceSearchPanel? = null

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            showNativeVoicePanel()
        } else {
            launchSystemVoiceOrKeyboardFallback()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        storage = BrowserStorage(this)
        adBlocker = AdBlocker(this)
        adBlocker.onHotstarAdImpressionDetected = { durationMs ->
            runOnUiThread {
                val wv = currentVisibleWebView() ?: return@runOnUiThread
                wv.evaluateJavascript("document.querySelectorAll('video').forEach(function(v){if(!v.muted){v.dataset.sdtvMutedByAd='1';v.muted=true;}});", null)
                hotstarMuteRestoreRunnable?.let { toolbarHandler.removeCallbacks(it) }
                val restore = Runnable {
                    wv.evaluateJavascript("document.querySelectorAll('video[data-sdtv-muted-by-ad=\"1\"]').forEach(function(v){v.muted=false;delete v.dataset.sdtvMutedByAd;});", null)
                }
                hotstarMuteRestoreRunnable = restore
                toolbarHandler.postDelayed(restore, durationMs)
            }
        }
        adBlocker.installServiceWorkerFilter { runOnUiThread { refreshAdBlockBadge() } }
        extensionManager = ExtensionManager(this)
        themeManager = ThemeManager(this)
        SiteLogoHelper.init(this)
        tvModeController = TvModeController(
            context = this,
            themeManager = themeManager,
            hostContainer = binding.readerOverlay,
            onOriginalRequested = {
                setBackgroundFocusBlocked(false)
                restoreFocusAfterOverlay()
            },
            onMediaSeek = { sec ->
                currentVisibleWebView()?.let { SiteProfileManager.dispatchMediaSeek(it, sec) }
            },
            onMediaPlayPause = {
                currentVisibleWebView()?.let { SiteProfileManager.dispatchPlayPause(it) }
            }
        )

        attachFocusRing(window)
        setupToolbar()
        setupHomeGrid()
        setupCursorLayout()
        setupWebErrorOverlay()

        val savedOk = restoreTabsIntoMemory()
        val openedFromIntent = handleIntentUrl(intent)
        if (!openedFromIntent) {
            if (savedOk) {
                switchToTab(activeTabIndex)
            } else {
                switchToTab(0)
            }
            if (!themeManager.onboardingCompleted) {
                showOnboardingTour()
            } else if (savedInstanceState == null) {
                AppOpeningSplash.showIfEligible(this, binding.root)
            }
        }

        // Defer non-critical first-frame work so cold start renders immediately
        window.decorView.post {
            applyThemeAndWallpaper()
            syncTvChannel()
            if (savedInstanceState == null && themeManager.onboardingCompleted) {
                AppUpdater.checkForUpdate(this, themeManager.dialogThemeRes(themeManager.currentTheme))
            }
            if (!openedFromIntent && activeTab().isHome) {
                focusFirstHomeItemIfIdle()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentUrl(intent)
    }

    private fun handleIntentUrl(intent: Intent?): Boolean {
        val dataUrl = intent?.dataString?.takeIf {
            it.startsWith("http://") || it.startsWith("https://")
        }
        val aliasUrl = try {
            intent?.component?.let { comp ->
                packageManager.getActivityInfo(comp, PackageManager.GET_META_DATA)
                    .metaData?.getString(TvChannelHelper.META_TARGET_URL)
            }
        } catch (_: Exception) {
            null
        }
        val targetUrl = dataUrl ?: aliasUrl ?: return false

        if (customVideoView != null) {
            activeCustomViewChromeClient?.onHideCustomView()
        }
        binding.designPickerOverlay.visibility = View.GONE
        binding.tabsHistoryOverlay.visibility = View.GONE
        binding.onboardingOverlay.visibility = View.GONE
        setBackgroundFocusBlocked(false)
        hideWebErrorScreen()

        val isAppMode = intent?.getBooleanExtra(TvChannelHelper.EXTRA_APP_MODE, false) == true
        if (isAppMode) {
            val title = intent?.getStringExtra(TvChannelHelper.EXTRA_APP_TITLE)
                ?: storage.getInstalledApps().firstOrNull { it.url.equals(targetUrl, ignoreCase = true) }?.title
                ?: (Uri.parse(targetUrl).host ?: "App")
            val iconUrl = storage.getInstalledApps().firstOrNull { it.url.equals(targetUrl, ignoreCase = true) }?.iconUrl
            openInstalledApp(InstalledApp("intent_app", title, targetUrl, iconUrl))
        } else {
            exitAppModeIfActive()
            loadUrlInActiveTab(targetUrl)
        }
        return true
    }

    private fun syncTvChannel() {
        TvChannelHelper.syncChannelPrograms(this, storage.getBookmarks(), storage.getInstalledApps())
    }

    private fun currentVisibleWebView(): WebView? {
        return appPopupWebView
            ?: activeInstalledApp?.let { appWebViews[it.url] }
            ?: tabs.getOrNull(activeTabIndex)?.takeIf { !it.isHome }?.webView
    }

    private fun currentVisibleUrl(): String {
        return currentVisibleWebView()?.url
            ?: activeInstalledApp?.url
            ?: tabs.getOrNull(activeTabIndex)?.takeIf { !it.isHome }?.url
            ?: ""
    }

    private fun applySiteZoom(wv: WebView?, url: String?) {
        if (wv == null) return
        val host = try {
            if (url.isNullOrBlank()) null else Uri.parse(url).host?.lowercase()
        } catch (_: Exception) {
            null
        }
        wv.settings.textZoom = storage.getSiteZoom(host)
    }

    private fun adjustCurrentSiteZoom(mode: String) {
        val wv = currentVisibleWebView() ?: return
        val url = currentVisibleUrl()
        val host = try {
            if (url.isBlank()) null else Uri.parse(url).host?.lowercase()
        } catch (_: Exception) {
            null
        }
        val current = storage.getSiteZoom(host)
        val next = when (mode) {
            "reset" -> 100
            "+10" -> current + 10
            "-10" -> current - 10
            else -> mode.toIntOrNull() ?: current
        }
        val saved = storage.setSiteZoom(host, next)
        wv.settings.textZoom = saved
        Toast.makeText(this, "Zoom: $saved%", Toast.LENGTH_SHORT).show()
    }

    private fun setupToolbar() {
        binding.btnBack.setOnClickListener {
            val wv = currentVisibleWebView()
            if (wv != null && goBackSkippingRedirectLoop(wv)) {
                return@setOnClickListener
            }
            if (activeInstalledApp != null) {
                confirmExitApp(activeInstalledApp!!)
            } else {
                showHomeInActiveTab()
            }
        }
        binding.btnForward.setOnClickListener {
            currentVisibleWebView()?.takeIf { it.canGoForward() }?.goForward()
        }
        binding.btnReload.setOnClickListener {
            val wv = currentVisibleWebView()
            if (wv != null) {
                resumeWebView(wv)
                wv.reload()
            }
        }
        binding.btnHome.setOnClickListener {
            if (activeInstalledApp != null) {
                confirmExitApp(activeInstalledApp!!)
            } else {
                showHomeInActiveTab()
            }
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
            val tab = activeTab()
            val streamUrl = tab.detectedStreamUrl
            if (!streamUrl.isNullOrBlank()) {
                val pageUrl = currentVisibleUrl()
                val userAgent = currentVisibleWebView()?.settings?.userAgentString
                    ?: SiteProfileManager.DESKTOP_USER_AGENT
                val cookiesForStream = try {
                    CookieManager.getInstance().getCookie(streamUrl)
                } catch (_: Exception) {
                    null
                }
                val headers = PlayerHeaderPolicy.buildHeaders(
                    streamUrl = streamUrl,
                    sourcePageUrl = pageUrl.ifBlank { null },
                    userAgent = userAgent,
                    cookiesForStream = cookiesForStream
                )
                openingInternalScreen = true
                startActivity(
                    Intent(this, NativePlayerActivity::class.java)
                        .putExtra(NativePlayerActivity.EXTRA_STREAM_URL, streamUrl)
                        .putExtra(NativePlayerActivity.EXTRA_USER_AGENT, headers["User-Agent"])
                        .putExtra(NativePlayerActivity.EXTRA_REFERER, headers["Referer"])
                        .putExtra(NativePlayerActivity.EXTRA_COOKIE, headers["Cookie"])
                )
            }
        }
        binding.btnBookmarkPage.setOnClickListener {
            val url = currentVisibleUrl()
            val title = currentVisibleWebView()?.title?.ifBlank { url }
                ?: activeInstalledApp?.title
                ?: activeTab().title
            if (url.isBlank()) {
                Toast.makeText(this, "Open a webpage first to bookmark it", Toast.LENGTH_SHORT).show()
            } else {
                storage.addBookmark(title, url)
                renderHome()
                syncTvChannel()
                Toast.makeText(this, "Bookmarked: $title", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnInstallApp.setOnClickListener {
            installCurrentPageAsApp()
        }
        binding.btnCursorMode.setOnClickListener {
            cycleInputMode()
        }
        binding.btnTvMode.setOnClickListener {
            hideFloatingToolbar()
            toggleTvReader()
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
            binding.btnInstallApp,
            binding.btnTvMode,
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
        binding.btnPlayNative.setOnFocusChangeListener { _, hasFocus ->
            binding.btnPlayNative.setTextColor(if (hasFocus) Color.BLACK else Color.parseColor("#64D2FF"))
            if (hasFocus) scheduleToolbarAutoHide()
        }
        refreshAdBlockBadge()
    }

    private fun showFloatingToolbar(focusSearch: Boolean = true) {
        toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
        binding.floatingToolbarWrap.animate().cancel()
        if (binding.floatingToolbarWrap.visibility != View.VISIBLE) {
            binding.floatingToolbarWrap.visibility = View.VISIBLE
            val still = FocusRingView.reducedMotion(this)
            binding.floatingToolbarWrap.translationY = if (still) 0f else -48f
            binding.floatingToolbarWrap.alpha = if (still) 1f else 0f
            binding.floatingToolbarWrap.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(90)
                .start()
        } else {
            binding.floatingToolbarWrap.translationY = 0f
            binding.floatingToolbarWrap.alpha = 1f
        }
        if (focusSearch) {
            binding.etUrl.requestFocus()
        } else {
            binding.btnBack.requestFocus()
        }
        scheduleToolbarAutoHide()
    }

    private fun hideFloatingToolbar() {
        toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
        binding.tvToolbarTooltip.visibility = View.GONE
        binding.floatingToolbarWrap.animate().cancel()
        if (binding.floatingToolbarWrap.visibility == View.VISIBLE) {
            binding.floatingToolbarWrap.visibility = View.GONE
            binding.floatingToolbarWrap.translationY = 0f
            binding.floatingToolbarWrap.alpha = 1f
            val target = activeInstalledApp?.let { appWebViews[it.url] } ?: activeTab().webView
            target?.requestFocus()
        }
    }

    private fun scheduleToolbarAutoHide() {
        toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
        if (!activeTab().isHome && !binding.etUrl.hasFocus()) {
            toolbarHandler.postDelayed(autoHideToolbarRunnable, 4500L)
        }
    }

    private val curatedTopPicks = listOf(
        Bookmark("pick_yt", "YouTube TV", "https://www.youtube.com/tv", "#FF0000"),
        Bookmark("pick_hs", "Hotstar", "https://www.hotstar.com", "#0A84FF"),
        Bookmark("pick_nf", "Netflix", "https://www.netflix.com", "#E50914"),
        Bookmark("pick_pv", "Prime Video", "https://www.primevideo.com", "#00A8E1"),
        Bookmark("pick_pl", "Plex", "https://app.plex.tv", "#E5A00D"),
        Bookmark("pick_tw", "Twitch", "https://www.twitch.tv", "#9146FF"),
        Bookmark("pick_sp", "Spotify", "https://open.spotify.com", "#1DB954")
    )

    private fun setupHomeGrid() {
        homeRenderer = HomeRenderer(binding.homeContent, themeManager, object : HomeActions {
            override fun onNav(item: HomeNav) {
                when (item) {
                    HomeNav.FOR_YOU, HomeNav.STREAMING -> {
                        homeFilterStreaming = item == HomeNav.STREAMING
                        renderHome()
                    }
                    HomeNav.SEARCH_WEB -> loadUrlInActiveTab(themeManager.currentSearchEngine.homepageUrl)
                    HomeNav.QR -> showPhoneRemoteDialog()
                    HomeNav.TABS -> showTabsDialog()
                    HomeNav.EXTENSIONS -> showExtensionsDialog()
                    HomeNav.HISTORY -> showHistoryDialog()
                    HomeNav.DESIGN -> showThemeAndWallpaperDialog()
                    HomeNav.TOUR -> showOnboardingTour()
                }
            }

            override fun onSearch() = showFloatingToolbar(focusSearch = true)
            override fun onVoice() = launchVoiceSearch()
            override fun onEngine(engine: ThemeManager.SearchEngine) = selectSearchEngine(engine)
            override fun onOpenUrl(url: String) = loadUrlInActiveTab(url)
            override fun onOpenApp(app: InstalledApp) = openInstalledApp(app)
            override fun onAppMenu(app: InstalledApp) = showAppModeMenu(app)
            override fun onBookmarkMenu(bookmark: Bookmark) = showBookmarkMenu(bookmark)
            override fun onAddSite() = showAddBookmarkDialog()
        })
        renderHome()
    }

    private fun renderHome() {
        val streaming = homeFilterStreaming
        homeRenderer.render(
            HomeState(
                bookmarks = storage.getBookmarks(),
                apps = storage.getInstalledApps(),
                picks = if (streaming) curatedTopPicks.filterNot { it.url.contains("spotify") } else curatedTopPicks,
                streaming = streaming,
                adBlockOn = adBlocker.isEnabled,
                blockedCount = adBlocker.blockedCount.get(),
                remoteRunning = phoneRemoteServer?.isRunning() == true
            )
        )
    }

    /** Shows Home with up-to-date content and, if no dialog is open, focus on an item. */
    private fun openHomeScreen() {
        binding.homeContainer.visibility = View.VISIBLE
        renderHome()
        startClockIfNeeded()
        val overlayOpen = binding.tabsHistoryOverlay.visibility == View.VISIBLE ||
            binding.designPickerOverlay.visibility == View.VISIBLE ||
            binding.onboardingOverlay.visibility == View.VISIBLE
        if (!overlayOpen) {
            binding.homeScroll.scrollTo(0, 0)
            binding.homeContent.post { homeRenderer.focusDefault() }
        }
    }

    private fun showBookmarkMenu(bookmark: Bookmark) {
        themedDialogBuilder()
            .setTitle(bookmark.title)
            .setItems(arrayOf("Open", "Install as app", "Remove")) { _, which ->
                when (which) {
                    0 -> loadUrlInActiveTab(bookmark.url)
                    1 -> {
                        storage.addInstalledApp(bookmark.title, bookmark.url, null)
                        renderHome()
                        syncTvChannel()
                        Toast.makeText(this, "Installed ${bookmark.title} as app", Toast.LENGTH_SHORT).show()
                    }
                    2 -> {
                        storage.removeBookmark(bookmark.id)
                        renderHome()
                        syncTvChannel()
                    }
                }
            }
            .showTv()
    }

    private fun selectSearchEngine(engine: ThemeManager.SearchEngine) {
        themeManager.currentSearchEngine = engine
        updateSearchEngineUi()
    }

    private fun updateSearchEngineUi() {
        binding.etUrl.hint = "Search ${themeManager.currentSearchEngine.label} or enter URL"
        renderHome()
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

        themedDialogBuilder()
            .setTitle("Add Site Bookmark")
            .setView(container)
            .setPositiveButton("Add") { _, _ ->
                val rawUrl = etSiteUrl.text.toString().trim()
                if (rawUrl.isBlank()) return@setPositiveButton
                val url = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "https://$rawUrl"
                val title = etTitle.text.toString().trim().ifBlank {
                    Uri.parse(url).host?.removePrefix("www.") ?: "Site"
                }
                storage.addBookmark(title, url)
                renderHome()
                syncTvChannel()
                Toast.makeText(this, "Added $title", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .showTv()
    }

    private fun applyThemeAndWallpaper() {
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val typeface = themeManager.typefaceFor(theme)

        attachFocusRing(window)
        SiteProfileManager.focusAccentHex = theme.accentHex

        binding.homeContainer.background = themeManager.createBackgroundDrawable(theme, density)
        updateSearchEngineUi()
        if (binding.homeContainer.visibility == View.VISIBLE) startClockIfNeeded()

        // Style floating toolbar to match design
        val dotted = theme == ThemeManager.UiTheme.DOT_STYLE
        binding.topToolbar.background = SurfaceDrawable(
            density = density,
            radiusDp = if (theme.cornerDp == 0f) 4f else 34f,
            fillColor = Color.parseColor(ToolbarStyle.background(theme)),
            borderColor = Color.parseColor(theme.accentHex),
            borderDp = if (dotted) 2f else 1.5f,
            dashOnDp = if (dotted) 0.1f else 0f,
            dashOffDp = if (dotted) 5f else 0f
        )
        binding.etUrl.setTextColor(Color.parseColor("#F5F5F7"))
        binding.etUrl.setHintTextColor(Color.parseColor("#B9BDC7"))
        binding.etUrl.typeface = typeface

        val reqGen = ++wallpaperRequestGen
        val preset = themeManager.currentWallpaper
        if (preset == ThemeManager.WallpaperPreset.DESIGN_DEFAULT) {
            binding.ivHomeWallpaper.visibility = View.GONE
            binding.homeScrim.visibility = View.GONE
        } else if (preset == ThemeManager.WallpaperPreset.BING_DAILY) {
            binding.ivHomeWallpaper.visibility = View.VISIBLE
            binding.homeScrim.visibility = View.VISIBLE
            if (theme.isLight) {
                binding.homeScrim.setBackgroundColor(Color.parseColor("#CC" + theme.bgHex.removePrefix("#")))
            } else {
                binding.homeScrim.setBackgroundResource(R.drawable.hero_scrim)
            }
            binding.ivHomeWallpaper.setImageDrawable(themeManager.createBackgroundDrawable(theme, density))
            themeManager.fetchBingDailyWallpaper { bmp ->
                if (bmp != null) {
                    runOnUiThread {
                        if (reqGen == wallpaperRequestGen &&
                            themeManager.currentWallpaper == ThemeManager.WallpaperPreset.BING_DAILY
                        ) {
                            binding.ivHomeWallpaper.setImageBitmap(bmp)
                        }
                    }
                }
            }
        } else {
            binding.ivHomeWallpaper.visibility = View.VISIBLE
            binding.ivHomeWallpaper.setImageDrawable(themeManager.createGradientDrawable(preset))
            if (theme.isLight) {
                binding.homeScrim.visibility = View.VISIBLE
                binding.homeScrim.setBackgroundColor(Color.parseColor("#CC" + theme.bgHex.removePrefix("#")))
            } else {
                binding.homeScrim.visibility = View.GONE
            }
        }
    }

    private fun attachFocusRing(target: android.view.Window) {
        val theme = themeManager.currentTheme
        FocusRingView.attach(target, Color.parseColor(theme.accentHex), theme.cornerDp)
    }

    /** Shows a dialog with the TV focus ring, optionally focusing one of its buttons first. */
    private fun AlertDialog.Builder.showTv(focusButton: Int? = null): AlertDialog {
        val dialog = create()
        dialog.setOnShowListener {
            dialog.window?.let { attachFocusRing(it) }
            focusButton?.let { dialog.getButton(it)?.requestFocus() }
        }
        dialog.show()
        return dialog
    }

    private fun themedDialogBuilder(): AlertDialog.Builder {
        return AlertDialog.Builder(this, themeManager.dialogThemeRes(themeManager.currentTheme))
    }

    private var okHintShows = 0
    private var okKeyController: DoublePressFullscreenHelper.OkKeyController? = null
    @Volatile
    private var cachedVideoPlaying = false
    private var lastPromptedVideoUrl: String? = null
    private var fullscreenPromptShowing = false
    private var candidateKey = ""
    private var candidateHits = 0
    private val videoPollRunnable = object : Runnable {
        override fun run() {
            val wv = currentVisibleWebView()
            if (wv != null && !isFinishing) {
                DoublePressFullscreenHelper.detectPlayingVideo(wv) { playing ->
                    cachedVideoPlaying = playing
                    if (playing || customVideoView != null) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    // Item 3: Ask "Watch in full screen?" once per playing video (skip YouTube / native TV sites & already-fullscreen)
                    val curHost = wv.url?.let { Uri.parse(it).host }?.lowercase().orEmpty()
                    val isYouTube = curHost == "youtube.com" || curHost.endsWith(".youtube.com") || curHost == "youtu.be"
                    if (playing && customVideoView == null && !fullscreenPromptShowing &&
                        currentInputMode != SiteProfileManager.InputMode.NATIVE_DPAD && !isYouTube &&
                        binding.tabsHistoryOverlay.visibility != View.VISIBLE &&
                        binding.designPickerOverlay.visibility != View.VISIBLE &&
                        binding.readerOverlay.visibility != View.VISIBLE &&
                        binding.onboardingOverlay.visibility != View.VISIBLE
                    ) {
                        wv.evaluateJavascript(DoublePressFullscreenHelper.PROMPTABLE_VIDEO_JS) { res ->
                            val src = res?.trim('"').orEmpty()
                            val key = if (src.isEmpty() || src == "null") "" else "${wv.url}|$src"
                            candidateHits = if (key == candidateKey) candidateHits + 1 else 1
                            candidateKey = key
                            if (key.isNotEmpty() && candidateHits >= 3 && key != lastPromptedVideoUrl && !fullscreenPromptShowing) {
                                lastPromptedVideoUrl = key
                                showWatchFullscreenPrompt(wv)
                            }
                        }
                    }
                }
            } else {
                cachedVideoPlaying = false
                if (customVideoView == null) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            toolbarHandler.postDelayed(this, 1000L)
        }
    }

    private fun showWatchFullscreenPrompt(wv: WebView) {
        if (isFinishing || isDestroyed) return
        fullscreenPromptShowing = true
        val dialog = themedDialogBuilder()
            .setTitle("Watch in full screen?")
            .setMessage("Expand this video to fill the TV screen.")
            .setPositiveButton("Yes") { _, _ ->
                DoublePressFullscreenHelper.toggleFullscreen(wv)
            }
            .setNegativeButton("No", null)
            .create()
        dialog.setOnDismissListener { fullscreenPromptShowing = false }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
        }
        dialog.show()
    }

    private fun performSpatialTapOn(wv: WebView) {
        SiteProfileManager.dispatchSpatialTap(
            wv,
            onTap = { cssX, cssY, vw, vh ->
                val px = (cssX / vw) * wv.width.toFloat()
                val py = (cssY / vh) * wv.height.toFloat()
                val now = android.os.SystemClock.uptimeMillis()
                val down = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, px, py, 0)
                val up = android.view.MotionEvent.obtain(now, now + 45, android.view.MotionEvent.ACTION_UP, px, py, 0)
                wv.dispatchTouchEvent(down)
                wv.dispatchTouchEvent(up)
                down.recycle()
                up.recycle()
            },
            onFallbackClick = {
                SiteProfileManager.triggerSpatialClickFallback(wv)
            }
        )
    }

    private fun handleWebOkPress(wv: WebView, keyCode: Int, repeatCount: Int): Boolean {
        val nowMs = System.currentTimeMillis()
        val playing = cachedVideoPlaying
        if (playing && repeatCount == 0 && okHintShows < DoublePressFullscreenHelper.MAX_HINT_SHOWS) {
            okHintShows++
            Toast.makeText(this, DoublePressFullscreenHelper.HINT_MESSAGE, Toast.LENGTH_SHORT).show()
        }
        val ctrl = okKeyController ?: DoublePressFullscreenHelper.OkKeyController(
            onSingleOk = {
                val curWv = currentVisibleWebView() ?: return@OkKeyController
                if (currentInputMode == SiteProfileManager.InputMode.CURSOR) {
                    binding.cursorLayout.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                } else {
                    performSpatialTapOn(curWv)
                }
            },
            onDoubleOkFullscreen = {
                currentVisibleWebView()?.let { DoublePressFullscreenHelper.toggleFullscreen(it) }
            }
        ).also { okKeyController = it }
        return ctrl.handleOkDown(repeatCount, isVideoPlaying = playing, nowMs = nowMs)
    }

    private fun openTvReaderMode() {
        val wv = currentVisibleWebView() ?: run {
            Toast.makeText(this, "Open a webpage first to use TV Mode", Toast.LENGTH_SHORT).show()
            return
        }
        tvModeController.enterTvMode(wv, currentVisibleUrl())
    }

    private fun closeTvReaderMode() {
        if (tvModeController.isVisible) {
            tvModeController.exitTvMode(currentVisibleUrl())
        } else {
            closeTvReader()
        }
    }

    private fun focusFirstHomeItemIfIdle() {
        if (binding.homeContainer.visibility == View.VISIBLE &&
            binding.designPickerOverlay.visibility != View.VISIBLE &&
            binding.tabsHistoryOverlay.visibility != View.VISIBLE &&
            binding.onboardingOverlay.visibility != View.VISIBLE &&
            binding.readerOverlay.visibility != View.VISIBLE &&
            binding.webErrorOverlay.visibility != View.VISIBLE
        ) {
            binding.homeContainer.post {
                if (binding.homeContainer.visibility == View.VISIBLE &&
                    (currentFocus == null || currentFocus == binding.homeContainer || currentFocus == binding.homeScroll)
                ) {
                    homeRenderer.focusDefault()
                }
            }
        }
    }

    private fun startClockIfNeeded() {
        clockHandler.removeCallbacks(clockRunnable)
        if (binding.homeContainer.visibility == View.VISIBLE) {
            homeRenderer.tickClock()
            val delayMs = 60_000L - (System.currentTimeMillis() % 60_000L)
            clockHandler.postDelayed(clockRunnable, delayMs.coerceAtLeast(1_000L))
        }
    }

    private fun stopClock() {
        clockHandler.removeCallbacks(clockRunnable)
    }

    private fun captureFocusBeforeOverlay() {
        if (binding.designPickerOverlay.visibility != View.VISIBLE &&
            binding.tabsHistoryOverlay.visibility != View.VISIBLE &&
            binding.onboardingOverlay.visibility != View.VISIBLE &&
            binding.readerOverlay.visibility != View.VISIBLE
        ) {
            previousFocusView = currentFocus
        }
    }

    private fun setBackgroundFocusBlocked(blocked: Boolean) {
        val mode = if (blocked) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        binding.homeContainer.descendantFocusability = mode
        binding.webViewContainer.descendantFocusability = mode
        binding.floatingToolbarWrap.descendantFocusability = mode
        binding.webErrorOverlay.descendantFocusability = mode
    }

    private fun restoreFocusAfterOverlay() {
        val target = previousFocusView
        previousFocusView = null
        if (activeInstalledApp != null) {
            (appPopupWebView ?: appWebViews[activeInstalledApp?.url])?.requestFocus()
            return
        }
        val tab = activeTab()
        if (!tab.isHome) {
            if (binding.webErrorOverlay.visibility == View.VISIBLE) {
                binding.btnWebErrorRetry.requestFocus()
            } else {
                tab.webView?.requestFocus()
            }
            return
        }
        if (target != null && target.isAttachedToWindow && target.visibility == View.VISIBLE && target.isFocusable) {
            target.requestFocus()
        } else if ((target?.tag as? String)?.let { homeRenderer.focusTag(it) } != true) {
            homeRenderer.focusDefault()
        }
    }

    private fun closeOverlayAndRestoreFocus(overlay: View) {
        overlay.visibility = View.GONE
        setBackgroundFocusBlocked(false)
        restoreFocusAfterOverlay()
    }

    private fun setupWebErrorOverlay() {
        binding.btnWebErrorRetry.setOnClickListener {
            val urlToRetry = pendingFailedUrl
            hideWebErrorScreen()
            val app = activeInstalledApp
            if (app != null) {
                val wv = appPopupWebView ?: appWebViews[app.url]
                if (wv != null) {
                    resumeWebView(wv)
                    wv.reload()
                } else {
                    openInstalledApp(app)
                }
            } else {
                val tab = activeTab()
                val wv = ensureWebView(tab)
                resumeWebView(wv)
                if (wv.parent == null) {
                    binding.webViewContainer.removeAllViews()
                    binding.webViewContainer.addView(wv)
                }
                if (!urlToRetry.isNullOrBlank()) {
                    wv.loadUrl(urlToRetry)
                } else if (tab.url.isNotBlank()) {
                    wv.loadUrl(tab.url)
                } else {
                    wv.reload()
                }
                wv.requestFocus()
            }
        }
        binding.btnWebErrorHome.setOnClickListener {
            hideWebErrorScreen()
            if (activeInstalledApp != null) {
                exitAppModeIfActive()
            } else {
                showHomeInActiveTab()
            }
        }
    }

    private fun showWebErrorScreen(title: String, detail: String, failedUrl: String?) {
        pendingFailedUrl = failedUrl
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        binding.webErrorOverlay.background = themeManager.createBackgroundDrawable(theme, density)
        binding.webErrorCard.background = themeManager.createSurfaceDrawable(theme, density)
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val textSecondary = Color.parseColor(theme.textSecondaryHex)
        val typeface = themeManager.typefaceFor(theme)
        binding.tvWebErrorTitle.text = title
        binding.tvWebErrorTitle.setTextColor(textPrimary)
        binding.tvWebErrorTitle.typeface = typeface
        binding.tvWebErrorDetail.text = detail
        binding.tvWebErrorDetail.setTextColor(textSecondary)
        binding.tvWebErrorDetail.typeface = typeface
        listOf(binding.btnWebErrorRetry, binding.btnWebErrorHome).forEach { btn ->
            btn.background = themeManager.createInteractiveSurfaceDrawable(theme, density)
            btn.setTextColor(textPrimary)
            btn.typeface = typeface
        }
        binding.webErrorOverlay.visibility = View.VISIBLE
        binding.btnWebErrorRetry.post { binding.btnWebErrorRetry.requestFocus() }
    }

    private fun hideWebErrorScreen() {
        pendingFailedUrl = null
        binding.webErrorOverlay.visibility = View.GONE
    }

    private fun saveTabsState() {
        if (tabs.isNotEmpty()) {
            storage.saveTabs(tabs, activeTabIndex)
        }
    }

    private fun restoreTabsIntoMemory(): Boolean {
        val (savedTabs, savedActive) = storage.getSavedTabs()
        if (savedTabs.isEmpty()) {
            if (tabs.isEmpty()) {
                tabs.add(BrowserTab(id = UUID.randomUUID().toString(), isHome = true))
                activeTabIndex = 0
            }
            return false
        }
        if (tabs.isEmpty()) {
            tabs.addAll(savedTabs)
            activeTabIndex = savedActive.coerceIn(0, tabs.lastIndex)
        }
        return true
    }

    private fun showThemeAndWallpaperDialog() {
        captureFocusBeforeOverlay()
        setBackgroundFocusBlocked(true)
        val activeTheme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        binding.designPickerOverlay.background = themeManager.createBackgroundDrawable(activeTheme, density)
        binding.tvDesignPickerTitle.setTextColor(Color.parseColor(activeTheme.textPrimaryHex))
        binding.tvDesignPickerTitle.typeface = themeManager.typefaceFor(activeTheme)

        listOf(binding.btnDesignWallpaper, binding.btnDesignClose).forEach { btn ->
            btn.background = themeManager.createInteractiveSurfaceDrawable(activeTheme, density)
            btn.setTextColor(Color.parseColor(activeTheme.textPrimaryHex))
        }

        binding.rvDesignPreviews.layoutManager = GridLayoutManager(this, 3)
        binding.rvDesignPreviews.adapter = DesignPreviewAdapter(themeManager) { picked ->
            themeManager.currentTheme = picked
            applyThemeAndWallpaper()
            closeOverlayAndRestoreFocus(binding.designPickerOverlay)
            Toast.makeText(this, "Design: ${picked.label}", Toast.LENGTH_SHORT).show()
        }
        binding.btnDesignWallpaper.setOnClickListener {
            showWallpaperPickerDialog()
        }
        binding.btnDesignClose.setOnClickListener {
            closeOverlayAndRestoreFocus(binding.designPickerOverlay)
        }
        binding.designPickerOverlay.visibility = View.VISIBLE
        binding.rvDesignPreviews.post {
            binding.rvDesignPreviews.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                ?: binding.rvDesignPreviews.requestFocus()
        }
    }

    private fun showWallpaperPickerDialog() {
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val textSecondary = Color.parseColor(theme.textSecondaryHex)
        val accent = Color.parseColor(theme.accentHex)
        val surfaceColor = Color.parseColor(theme.surfaceHex)
        val borderColor = Color.parseColor(theme.borderHex)
        val typeface = themeManager.typefaceFor(theme)
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = themeManager.createBackgroundDrawable(theme, density)
            setPadding(dp(24), dp(20), dp(24), dp(20))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }
        header.addView(TextView(this).apply {
            text = "Home wallpaper"
            textSize = 20f
            setTextColor(textPrimary)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        lateinit var dialog: AlertDialog
        val backBtn = TextView(this).apply {
            text = "Back"
            textSize = 13f
            isFocusable = true
            isClickable = true
            setTextColor(textPrimary)
            this.typeface = typeface
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * density
                setColor(surfaceColor)
                setStroke(dp(1), borderColor)
            }
            setOnClickListener { dialog.dismiss() }
        }
        header.addView(backBtn)
        root.addView(header)

        val presets = ThemeManager.WallpaperPreset.values()
        val current = themeManager.currentWallpaper
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var firstCard: View? = null

        presets.toList().chunked(3).forEachIndexed { rIdx, rowPresets ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = if (rIdx == 0) 0 else dp(12) }
            }
            rowPresets.forEachIndexed { cIdx, preset ->
                val selected = preset == current
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    isFocusable = true
                    isClickable = true
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 12f * density
                        setColor(surfaceColor)
                        setStroke(dp(if (selected) 2 else 1), if (selected) accent else borderColor)
                    }
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = if (cIdx < 2) dp(12) else 0
                    }
                }
                val swatch = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(76)
                    )
                    background = when (preset) {
                        ThemeManager.WallpaperPreset.DESIGN_DEFAULT -> GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = 8f * density
                            setColor(Color.parseColor(theme.bgHex))
                        }
                        ThemeManager.WallpaperPreset.BING_DAILY -> GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            intArrayOf(Color.parseColor("#355C7D"), Color.parseColor("#6C5B7B"))
                        ).apply { cornerRadius = 8f * density }
                        else -> themeManager.createGradientDrawable(preset).apply {
                            cornerRadius = 8f * density
                        }
                    }
                }
                card.addView(swatch)
                card.addView(TextView(this).apply {
                    text = if (selected) "${preset.label} · Selected" else preset.label
                    textSize = 11.5f
                    maxLines = 1
                    gravity = Gravity.CENTER
                    setTextColor(if (selected) accent else textPrimary)
                    setTypeface(typeface, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                    setPadding(0, dp(7), 0, dp(2))
                })
                card.setOnClickListener {
                    themeManager.currentWallpaper = preset
                    applyThemeAndWallpaper()
                    Toast.makeText(this, "Wallpaper: ${preset.label}", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
                if (firstCard == null) firstCard = card
                row.addView(card)
            }
            grid.addView(row)
        }
        root.addView(grid)

        dialog = AlertDialog.Builder(this, themeManager.dialogThemeRes(theme))
            .setView(root)
            .create()
        dialog.setOnShowListener {
            val maxW = dp(640)
            dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            dialog.window?.setLayout(
                minOf(maxW, (resources.displayMetrics.widthPixels * 0.90f).toInt()),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            dialog.window?.let { attachFocusRing(it) }
            firstCard?.requestFocus()
        }
        dialog.show()
    }

    private fun showOnboardingTour() {
        captureFocusBeforeOverlay()
        setBackgroundFocusBlocked(true)
        binding.onboardingOverlay.visibility = View.VISIBLE
        binding.wvOnboarding.visibility = View.VISIBLE
        binding.wvOnboarding.alpha = 1f
        val lookId = themeManager.currentTheme.id
        val searchId = themeManager.currentSearchEngine.id
        val reopen = if (themeManager.onboardingCompleted) 1 else 0

        binding.wvOnboarding.apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            removeJavascriptInterface("StreamDeckIntro")
            addJavascriptInterface(object {
                @JavascriptInterface
                fun onComplete(designId: String, engineId: String) {
                    runOnUiThread {
                        val pickedTheme = ThemeManager.UiTheme.values().firstOrNull { it.id == designId }
                            ?: ThemeManager.UiTheme.SOFT_DARK
                        val pickedEngine = ThemeManager.SearchEngine.values().firstOrNull { it.id == engineId }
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
                                closeOverlayAndRestoreFocus(binding.onboardingOverlay)
                            }
                            .start()
                    }
                }

                @JavascriptInterface
                fun onContinue() {
                    onComplete("soft_dark", themeManager.currentSearchEngine.id)
                }
            }, "StreamDeckIntro")
            loadUrl("file:///android_asset/welcome.html?look=$lookId&search=$searchId&reopen=$reopen")
            requestFocus()
        }
    }

    private fun setupCursorLayout() {
        binding.cursorLayout.targetWebViewProvider = {
            val appWv = activeInstalledApp?.let { appWebViews[it.url] }
            if (appWv != null) {
                appWv
            } else {
                val tab = tabs.getOrNull(activeTabIndex)
                if (tab != null && !tab.isHome) tab.webView else null
            }
        }
        binding.cursorLayout.onTopEdgeReached = {
            if (activeInstalledApp == null && !activeTab().isHome) {
                showFloatingToolbar(focusSearch = false)
            }
        }
    }

    private fun installCurrentPageAsApp() {
        val tab = activeTab()
        val wv = tab.webView
        if (tab.isHome || tab.url.isBlank() || wv == null) {
            Toast.makeText(this, "Open a webpage first to install it as an app", Toast.LENGTH_SHORT).show()
            return
        }
        val extractIconJs = """
            (function(){
              try {
                var apple = document.querySelector('link[rel*="apple-touch-icon"]');
                if (apple && apple.href) return apple.href;
                var icon = document.querySelector('link[rel="icon"], link[rel="shortcut icon"]');
                if (icon && icon.href) return icon.href;
                var mf = document.querySelector('link[rel="manifest"]');
                if (mf && mf.href) return mf.href;
              } catch(e) {}
              return '';
            })();
        """.trimIndent()
        wv.evaluateJavascript(extractIconJs) { raw ->
            val cleaned = raw?.trim('"')?.takeIf { it.isNotBlank() && it != "null" }
            if (cleaned != null && cleaned.endsWith(".json", ignoreCase = true)) {
                // Fetch manifest JSON asynchronously to resolve icons[0].src
                Thread {
                    val resolved = fetchManifestIconUrl(cleaned)
                    runOnUiThread {
                        saveAndNotifyInstalledApp(tab.title, tab.url, resolved)
                    }
                }.start()
            } else {
                saveAndNotifyInstalledApp(tab.title, tab.url, cleaned)
            }
        }
    }

    private fun fetchManifestIconUrl(manifestUrl: String): String? {
        return try {
            val conn = (java.net.URL(manifestUrl).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 3500
                readTimeout = 3500
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val icons = org.json.JSONObject(text).optJSONArray("icons") ?: return null
            if (icons.length() == 0) return null
            val src = icons.getJSONObject(icons.length() - 1).optString("src", "")
            if (src.isBlank()) null else java.net.URL(java.net.URL(manifestUrl), src).toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun saveAndNotifyInstalledApp(title: String, url: String, iconUrl: String?) {
        storage.addInstalledApp(title, url, iconUrl)
        renderHome()
        syncTvChannel()
        Toast.makeText(this, "Installed \"$title\" as an app", Toast.LENGTH_SHORT).show()
    }

    private fun openInstalledApp(app: InstalledApp) {
        closeTvReader()
        pauseActiveWebMedia()
        hideWebErrorScreen()
        stopClock()
        activeInstalledApp = app
        toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
        binding.floatingToolbarWrap.visibility = View.GONE
        binding.tvToolbarTooltip.visibility = View.GONE
        binding.homeContainer.visibility = View.GONE
        binding.progressBar.visibility = View.GONE

        val wv = appWebViews.getOrPut(app.url) {
            val profile = SiteProfileManager.resolveProfile(app.url)
            val targetUrl = profile.redirectUrl ?: app.url
            TvWebViewFactory.create(this).apply {
                settings.userAgentString = profile.userAgent
                adBlocker.attachDocumentStartScripts(this)
                applySiteZoom(this, targetUrl)
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                        val reqUrl = request?.url?.toString()
                        val decision = adBlocker.evaluate(
                            requestUrl = reqUrl,
                            sourceUrl = app.url,
                            requestType = adBlocker.inferResourceType(request)
                        )
                        if (decision.blocked) {
                            adBlocker.recordBlocked()
                            runOnUiThread { refreshAdBlockBadge() }
                            return adBlocker.buildResponseForDecision(decision)
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val nextUrl = request?.url?.toString() ?: return false
                        if (request.isForMainFrame && nextUrl.startsWith("http://", ignoreCase = true) &&
                            !UrlHelper.isPrivateLanUrl(nextUrl)
                        ) {
                            val upgraded = UrlHelper.upgradePublicHttpToHttps(nextUrl)
                            view?.loadUrl(upgraded)
                            return true
                        }
                        if (view != null) {
                            val nextProfile = SiteProfileManager.resolveProfile(nextUrl)
                            if (view.settings.userAgentString != nextProfile.userAgent) {
                                view.settings.userAgentString = nextProfile.userAgent
                            }
                            applyInputMode(nextProfile.inputMode)
                            adBlocker.injectSiteAdBlockScriptlets(view, nextUrl)
                        }
                        return false
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        if (activeInstalledApp?.url == app.url) {
                            hideWebErrorScreen()
                        }
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (view != null && !url.isNullOrBlank()) {
                            adBlocker.injectCosmeticFilters(view)
                            adBlocker.injectSiteAdBlockScriptlets(view, url)
                            SiteProfileManager.injectSiteOptimizations(view, url)
                            extensionManager.injectMatchingExtensions(view, url)
                            injectVideoLoadingOverlay(view)
                        }
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        super.onReceivedError(view, request, error)
                        if (request?.isForMainFrame == true && error?.errorCode != -1) {
                            val failUrl = request.url?.toString() ?: app.url
                            val detail = error?.description?.toString()?.takeIf { it.isNotBlank() }
                                ?: "Unable to reach $failUrl"
                            if (activeInstalledApp?.url == app.url) {
                                showWebErrorScreen("Couldn't load ${app.title}", detail, failUrl)
                            }
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        if (view != null) {
                            binding.webViewContainer.removeView(view)
                            view.destroy()
                        }
                        appWebViews.remove(app.url)
                        if (activeInstalledApp?.url == app.url) {
                            showWebErrorScreen(
                                "App page crashed",
                                "The page stopped responding. Retry or return Home.",
                                app.url
                            )
                        }
                        return true
                    }
                }
                webChromeClient = createTvWebChromeClient(tab = null)
                setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                    enqueueDownload(url, userAgent, contentDisposition, mimeType)
                }
                loadUrl(targetUrl)
            }
        }

        resumeWebView(wv)
        applyInputMode(SiteProfileManager.resolveProfile(app.url).inputMode)
        binding.webViewContainer.removeAllViews()
        binding.webViewContainer.addView(wv)
        wv.requestFocus()
        binding.cursorLayout.invalidate()
    }

    private fun exitAppModeIfActive() {
        val app = activeInstalledApp ?: return
        dismissAppPopupWebView()
        hideWebErrorScreen()
        pauseWebView(appWebViews[app.url])
        activeInstalledApp = null
        binding.webViewContainer.removeAllViews()
        binding.floatingToolbarWrap.visibility = View.GONE
        if (tabs.isNotEmpty() && !activeTab().isHome) {
            switchToTab(activeTabIndex)
        } else {
            openHomeScreen()
            binding.cursorLayout.invalidate()
        }
    }

    private fun dismissAppPopupWebView() {
        val popup = appPopupWebView ?: return
        appPopupWebView = null
        binding.webViewContainer.removeView(popup)
        popup.destroy()
        activeInstalledApp?.let { app ->
            appWebViews[app.url]?.requestFocus()
        }
    }

    private fun showAppModeMenu(app: InstalledApp) {
        val options = arrayOf("Reload", "Home", "Uninstall")
        AlertDialog.Builder(this, themeManager.dialogThemeRes(themeManager.currentTheme))
            .setTitle(app.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        if (activeInstalledApp?.url == app.url) {
                            appWebViews[app.url]?.let {
                                resumeWebView(it)
                                it.reload()
                            }
                        } else {
                            openInstalledApp(app)
                        }
                    }
                    1 -> exitAppModeIfActive()
                    2 -> {
                        if (activeInstalledApp?.url == app.url) {
                            exitAppModeIfActive()
                        }
                        appWebViews.remove(app.url)?.destroy()
                        storage.removeInstalledApp(app.id)
                        renderHome()
                        syncTvChannel()
                        Toast.makeText(this, "Uninstalled ${app.title}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .showTv()
    }

    private fun injectVideoLoadingOverlay(view: WebView) {
        val js = """
            (function(){
              if (window.__streamDeckVideoLoader) return;
              window.__streamDeckVideoLoader = true;

              var style = document.createElement('style');
              style.textContent = '@keyframes sdtvSpin{to{transform:rotate(360deg)}}';
              (document.head || document.documentElement).appendChild(style);

              var wrap = document.createElement('div');
              wrap.id = 'sdtv-video-loader';
              wrap.style.cssText = 'position:fixed;inset:0;display:none;align-items:center;justify-content:center;flex-direction:column;z-index:2147483646;pointer-events:none;background:rgba(0,0,0,0.35)';

              var spinner = document.createElement('div');
              spinner.style.cssText = 'width:52px;height:52px;border-radius:50%;border:4px solid rgba(255,255,255,0.22);border-top-color:#FFFFFF;animation:sdtvSpin 0.8s linear infinite';

              var errBox = document.createElement('div');
              errBox.style.cssText = 'display:none;flex-direction:column;align-items:center;gap:12px;padding:20px 28px;border-radius:18px;background:rgba(16,18,28,0.92);color:#F5F5F7;font-family:system-ui,sans-serif;pointer-events:auto';

              var errMsg = document.createElement('div');
              errMsg.textContent = "Couldn't load video";
              errMsg.style.cssText = 'font-size:16px;font-weight:600';

              var retryBtn = document.createElement('button');
              retryBtn.type = 'button';
              retryBtn.tabIndex = 0;
              retryBtn.textContent = 'Retry';
              retryBtn.style.cssText = 'padding:10px 24px;border-radius:18px;border:2px solid transparent;background:#F5F5F7;color:#000;font-size:14px;font-weight:600;cursor:pointer;outline:none';
              retryBtn.addEventListener('focus', function(){
                retryBtn.style.borderColor = '#64D2FF';
                retryBtn.style.boxShadow = '0 0 0 3px rgba(100,210,255,0.45)';
              });
              retryBtn.addEventListener('blur', function(){
                retryBtn.style.borderColor = 'transparent';
                retryBtn.style.boxShadow = 'none';
              });
              function triggerRetry() {
                errBox.style.display = 'none';
                spinner.style.display = 'block';
                wrap.style.display = 'flex';
                wrap.style.pointerEvents = 'none';
                var v = document.querySelector('video');
                if (v) {
                  v.dataset.sdtvPlayRequested = '1';
                  try {
                    var s = v.currentSrc || v.src || '';
                    if (s && s.indexOf('blob:') !== 0) { v.load(); }
                    v.play();
                  } catch(e) {}
                } else { location.reload(); }
              }
              retryBtn.addEventListener('click', triggerRetry);
              retryBtn.addEventListener('keydown', function(e){
                if (e.key === 'Enter' || e.key === ' ' || e.keyCode === 13 || e.keyCode === 23) {
                  e.preventDefault();
                  e.stopPropagation();
                  triggerRetry();
                }
              });

              errBox.appendChild(errMsg);
              errBox.appendChild(retryBtn);
              wrap.appendChild(spinner);
              wrap.appendChild(errBox);
              (document.body || document.documentElement).appendChild(wrap);

              var timer = null;
              function showSpinner() {
                wrap.style.display = 'flex';
                wrap.style.pointerEvents = 'none';
                spinner.style.display = 'block';
                errBox.style.display = 'none';
                if (timer) clearTimeout(timer);
                timer = setTimeout(function() {
                  spinner.style.display = 'none';
                  errBox.style.display = 'flex';
                  wrap.style.pointerEvents = 'auto';
                  try { retryBtn.focus(); } catch(e) {}
                }, 15000);
              }
              function hideSpinner() {
                if (timer) { clearTimeout(timer); timer = null; }
                wrap.style.display = 'none';
                wrap.style.pointerEvents = 'none';
                errBox.style.display = 'none';
              }

              document.addEventListener('play', function(e){
                if (e.target && e.target.tagName === 'VIDEO') {
                  e.target.dataset.sdtvPlayRequested = '1';
                  if (e.target.readyState < 3) showSpinner();
                }
              }, true);
              document.addEventListener('loadstart', function(e){
                var v = e.target;
                if (v && v.tagName === 'VIDEO' && (!v.paused || v.autoplay || v.dataset.sdtvPlayRequested === '1')) {
                  showSpinner();
                }
              }, true);
              ['waiting','seeking'].forEach(function(ev){
                document.addEventListener(ev, function(e){
                  var v = e.target;
                  if (v && v.tagName === 'VIDEO' && (!v.paused || v.dataset.sdtvPlayRequested === '1')) {
                    showSpinner();
                  }
                }, true);
              });
              ['playing','canplay','seeked','pause','ended','error','emptied'].forEach(function(ev){
                document.addEventListener(ev, function(e){
                  var v = e.target;
                  if (v && v.tagName === 'VIDEO') {
                    if (ev === 'pause' || ev === 'ended' || ev === 'error' || ev === 'emptied') {
                      v.dataset.sdtvPlayRequested = '';
                    }
                    hideSpinner();
                  }
                }, true);
              });
            })();
        """.trimIndent()
        view.evaluateJavascript(js, null)
    }

    private fun activeTab(): BrowserTab = tabs[activeTabIndex]

    private fun createNewTab(openHome: Boolean = true, urlToLoad: String? = null) {
        val tab = BrowserTab(id = UUID.randomUUID().toString(), isHome = openHome)
        tabs.add(tab)
        switchToTab(tabs.lastIndex)
        if (!urlToLoad.isNullOrBlank()) {
            loadUrlInActiveTab(urlToLoad)
        }
        saveTabsState()
    }

    private fun pauseWebView(wv: WebView?) {
        if (wv == null) return
        wv.evaluateJavascript(
            "document.querySelectorAll('video,audio').forEach(function(m){try{m.pause()}catch(e){}})",
            null
        )
        wv.onPause()
    }

    private fun resumeWebView(wv: WebView?) {
        wv?.onResume()
    }

    private fun pauseActiveWebMedia() {
        val appWv = activeInstalledApp?.let { appWebViews[it.url] }
        if (appWv != null) {
            pauseWebView(appWv)
            return
        }
        val tab = tabs.getOrNull(activeTabIndex)
        if (tab != null && !tab.isHome) {
            pauseWebView(tab.webView)
        }
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return
        closeTvReader()
        hideWebErrorScreen()
        if (index != activeTabIndex) {
            tabs.getOrNull(activeTabIndex)?.let { prev ->
                if (!prev.isHome) pauseWebView(prev.webView)
            }
        }
        activeTabIndex = index
        val tab = activeTab()

        binding.webViewContainer.removeAllViews()
        if (tab.isHome) {
            pauseWebView(tab.webView)
            openHomeScreen()
            binding.etUrl.setText("")
            binding.progressBar.visibility = View.GONE
            toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
            binding.floatingToolbarWrap.visibility = View.GONE
        } else {
            stopClock()
            binding.homeContainer.visibility = View.GONE
            val hadWebView = tab.webView != null
            val wv = ensureWebView(tab)
            resumeWebView(wv)
            binding.webViewContainer.addView(wv)
            if (!hadWebView && tab.url.isNotBlank()) {
                wv.loadUrl(tab.url)
            }
            binding.etUrl.setText(tab.url)
            applyInputMode(SiteProfileManager.resolveProfile(tab.url).inputMode)
            toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
            binding.floatingToolbarWrap.visibility = View.GONE
        }
        binding.tvTabsBadge.text = "${tabs.size}"
        refreshNativeStreamButton()
        binding.cursorLayout.invalidate()
        saveTabsState()
    }

    private fun showHomeInActiveTab() {
        closeTvReader()
        hideWebErrorScreen()
        val tab = activeTab()
        pauseWebView(tab.webView)
        tab.isHome = true
        tab.title = "Home"
        openHomeScreen()
        binding.webViewContainer.removeAllViews()
        binding.etUrl.setText("")
        binding.progressBar.visibility = View.GONE
        toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
        binding.floatingToolbarWrap.visibility = View.GONE
        binding.cursorLayout.invalidate()
        saveTabsState()
        focusFirstHomeItemIfIdle()
    }

    private fun cycleInputMode() {
        setUserInputMode(
            when (currentInputMode) {
                SiteProfileManager.InputMode.CURSOR -> SiteProfileManager.InputMode.SPATIAL_DPAD
                SiteProfileManager.InputMode.SPATIAL_DPAD -> SiteProfileManager.InputMode.NATIVE_DPAD
                SiteProfileManager.InputMode.NATIVE_DPAD -> SiteProfileManager.InputMode.CURSOR
            }
        )
    }

    /** A mode the viewer picked. Cursor stays on across pages until they switch back. */
    private fun setUserInputMode(mode: SiteProfileManager.InputMode) {
        preferCursor = mode == SiteProfileManager.InputMode.CURSOR
        applyInputMode(mode)
    }

    private fun applyInputMode(requested: SiteProfileManager.InputMode) {
        val mode = if (preferCursor && requested == SiteProfileManager.InputMode.SPATIAL_DPAD) {
            SiteProfileManager.InputMode.CURSOR
        } else {
            requested
        }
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
        closeTvReader()
        hideWebErrorScreen()
        stopClock()
        val candidateUrl = if (BrowserUrlPolicy.isSafeWebUrl(url) || UrlHelper.isPrivateLanUrl(url)) {
            url
        } else {
            UrlHelper.normalizeInputToUrl(url, themeManager.currentSearchEngine.searchUrlPrefix)
        }
        val safeUrl = UrlHelper.upgradePublicHttpToHttps(candidateUrl)
        val profile = SiteProfileManager.resolveProfile(safeUrl)
        val targetUrl = profile.redirectUrl ?: safeUrl

        val tab = activeTab()
        tab.isHome = false
        tab.url = targetUrl
        tab.detectedStreamUrl = null
        refreshNativeStreamButton()
        val wv = ensureWebView(tab)
        resumeWebView(wv)

        if (wv.settings.userAgentString != profile.userAgent) {
            wv.settings.userAgentString = profile.userAgent
        }
        applyInputMode(profile.inputMode)
        applySiteZoom(wv, targetUrl)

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
        saveTabsState()
    }

    private fun ensureWebView(tab: BrowserTab): WebView {
        tab.webView?.let {
            touchTabLru(tab.id)
            return it
        }
        trimInactiveWebViews(maxInactive = MAX_LIVE_INACTIVE_TABS)
        val webView = TvWebViewFactory.create(this, useDesktopUa = true)
        adBlocker.attachDocumentStartScripts(webView)
        applySiteZoom(webView, tab.url)
        touchTabLru(tab.id)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val nextUrl = request?.url?.toString() ?: return false
                if (request.isForMainFrame && nextUrl.startsWith("http://", ignoreCase = true) &&
                    !UrlHelper.isPrivateLanUrl(nextUrl)
                ) {
                    val upgraded = UrlHelper.upgradePublicHttpToHttps(nextUrl)
                    view?.loadUrl(upgraded)
                    return true
                }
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
                        applySiteZoom(view, nextUrl)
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
                val decision = adBlocker.evaluate(
                    requestUrl = reqUrl,
                    sourceUrl = tab.url,
                    requestType = adBlocker.inferResourceType(request)
                )
                if (decision.blocked) {
                    adBlocker.recordBlocked()
                    runOnUiThread { refreshAdBlockBadge() }
                    return adBlocker.buildResponseForDecision(decision)
                }
                if (StreamSniffer.isStreamUrl(reqUrl)) {
                    tab.detectedStreamUrl = reqUrl
                    runOnUiThread {
                        if (tabs.getOrNull(activeTabIndex) == tab) {
                            refreshNativeStreamButton()
                        }
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (tab == activeTab()) {
                    hideWebErrorScreen()
                }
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
                        applySiteZoom(view, url)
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
                    injectVideoLoadingOverlay(view)
                    saveTabsState()
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true && error?.errorCode != -1) {
                    val failUrl = request.url?.toString() ?: tab.url
                    val detail = error?.description?.toString()?.takeIf { it.isNotBlank() }
                        ?: "Unable to reach $failUrl"
                    if (tab == activeTab() && !tab.isHome) {
                        showWebErrorScreen("Couldn't load this page", detail, failUrl)
                    }
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                if (view != null) {
                    binding.webViewContainer.removeView(view)
                    view.destroy()
                }
                tab.webView = null
                if (tab == activeTab() && !tab.isHome) {
                    showWebErrorScreen(
                        "Page crashed",
                        "The page stopped responding. Retry or return Home.",
                        tab.url
                    )
                }
                return true
            }
        }

        webView.webChromeClient = createTvWebChromeClient(tab)

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            enqueueDownload(url, userAgent, contentDisposition, mimeType)
        }

        tab.webView = webView
        return webView
    }

    private fun createTvWebChromeClient(tab: BrowserTab?): WebChromeClient {
        return object : WebChromeClient() {
            override fun getDefaultVideoPoster(): Bitmap {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (tab != null && tab == activeTab()) {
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
                if (drmGranted.isEmpty()) {
                    runOnUiThread { request.deny() }
                    return
                }
                val origin = request.origin?.toString()?.ifBlank { currentVisibleUrl() } ?: currentVisibleUrl()
                val hostLabel = try {
                    Uri.parse(origin).host?.lowercase() ?: origin
                } catch (_: Exception) {
                    origin
                }
                runOnUiThread {
                    val saved = storage.getDrmPermission(hostLabel)
                    when (saved) {
                        true -> request.grant(drmGranted)
                        false -> request.deny()
                        null -> {
                            themedDialogBuilder()
                                .setTitle("Allow Protected Media?")
                                .setMessage("Allow $hostLabel to play DRM-protected video?")
                                .setNegativeButton("Deny") { _, _ ->
                                    storage.setDrmPermission(hostLabel, false)
                                    request.deny()
                                }
                                .setPositiveButton("Allow") { _, _ ->
                                    storage.setDrmPermission(hostLabel, true)
                                    request.grant(drmGranted)
                                }
                                .setOnCancelListener { request.deny() }
                                .showTv()
                        }
                    }
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (tab != null && !title.isNullOrBlank()) {
                    tab.title = title
                    saveTabsState()
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val host = view?.url?.let { Uri.parse(it).host }?.lowercase().orEmpty()
                val noPopups = NO_POPUP_HOSTS.any { host == it || host.endsWith(".$it") }
                if (adBlocker.isEnabled && (!isUserGesture || noPopups)) {
                    adBlocker.recordBlocked()
                    refreshAdBlockBadge()
                    return false
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                if (tab == null && activeInstalledApp != null) {
                    dismissAppPopupWebView()
                    val popupWv = TvWebViewFactory.create(this@MainActivity).apply {
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                val reqUrl = request?.url?.toString()
                                if (adBlocker.shouldBlock(reqUrl)) {
                                    adBlocker.recordBlocked()
                                    runOnUiThread { refreshAdBlockBadge() }
                                    return adBlocker.emptyResponse()
                                }
                                return super.shouldInterceptRequest(view, request)
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                dismissAppPopupWebView()
                                Toast.makeText(
                                    this@MainActivity,
                                    "Sign-in popup stopped responding and was closed",
                                    Toast.LENGTH_SHORT
                                ).show()
                                return true
                            }
                        }
                        webChromeClient = createTvWebChromeClient(tab = null)
                    }
                    appPopupWebView = popupWv
                    binding.webViewContainer.addView(popupWv)
                    popupWv.requestFocus()
                    transport.webView = popupWv
                    resultMsg.sendToTarget()
                    return true
                }
                val newTab = BrowserTab(id = UUID.randomUUID().toString(), isHome = false)
                tabs.add(newTab)
                val newWv = ensureWebView(newTab)
                transport.webView = newWv
                resultMsg.sendToTarget()
                switchToTab(tabs.lastIndex)
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                if (window != null && window == appPopupWebView) {
                    dismissAppPopupWebView()
                    return
                }
                val idx = tabs.indexOfFirst { it.webView == window }
                if (idx >= 0 && tabs.size > 1) {
                    val removed = tabs.removeAt(idx)
                    removed.webView?.destroy()
                    val nextIdx = activeTabIndex.coerceAtMost(tabs.lastIndex)
                    switchToTab(nextIdx)
                }
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customVideoView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                customVideoView = view
                customViewCallback = callback
                activeCustomViewChromeClient = this
                binding.fullscreenVideoContainer.addView(view)
                binding.fullscreenVideoContainer.visibility = View.VISIBLE
            }

            override fun onHideCustomView() {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                customVideoView?.let { binding.fullscreenVideoContainer.removeView(it) }
                customVideoView = null
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                activeCustomViewChromeClient = null
                binding.fullscreenVideoContainer.visibility = View.GONE
            }
        }
    }

    private fun normalizeInputToUrl(input: String): String {
        return UrlHelper.normalizeInputToUrl(input, themeManager.currentSearchEngine.searchUrlPrefix)
    }

    private fun toggleTvReader() {
        if (binding.readerOverlay.visibility == View.VISIBLE) {
            closeTvReader()
            return
        }
        val wv = currentVisibleWebView()
        if (wv == null || binding.homeContainer.visibility == View.VISIBLE) {
            Toast.makeText(this, "Open a webpage first to use TV Mode", Toast.LENGTH_SHORT).show()
            return
        }
        wv.evaluateJavascript(TvReader.EXTRACT_JS) { raw ->
            val article = TvReader.parse(raw)
            if (article == null || currentVisibleWebView() !== wv) {
                Toast.makeText(this, "No readable text on this page", Toast.LENGTH_SHORT).show()
            } else {
                showTvReader(article)
            }
        }
    }

    private fun showTvReader(article: TvReader.Article) {
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val face = themeManager.typefaceFor(theme)
        hideFloatingToolbar()
        setBackgroundFocusBlocked(true)
        binding.readerOverlay.background = themeManager.createBackgroundDrawable(theme, density)
        binding.readerColumn.removeAllViews()

        fun line(value: String, size: Float, hex: String, bold: Boolean) {
            val view = TextView(this).apply {
                text = value
                textSize = size
                setTextColor(Color.parseColor(hex))
                setTypeface(face, if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setLineSpacing(0f, 1.3f)
                setPadding(0, 0, 0, (14 * density).toInt())
            }
            binding.readerColumn.addView(view)
        }
        line(article.title, 28f, theme.textPrimaryHex, true)
        article.blocks.forEach { block ->
            if (block.heading) {
                line(block.text, 21f, theme.textPrimaryHex, true)
            } else {
                line(block.text, 17f, theme.textPrimaryHex, false)
            }
        }
        binding.readerOverlay.visibility = View.VISIBLE
        binding.readerOverlay.scrollTo(0, 0)
        FocusRingView.excludeFromRing(binding.readerOverlay)
        binding.readerOverlay.requestFocus()
    }

    private fun closeTvReader() {
        if (binding.readerOverlay.visibility != View.VISIBLE) return
        binding.readerOverlay.visibility = View.GONE
        binding.readerColumn.removeAllViews()
        setBackgroundFocusBlocked(false)
        currentVisibleWebView()?.requestFocus()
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
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            showNativeVoicePanel()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun showNativeVoicePanel() {
        captureFocusBeforeOverlay()
        setBackgroundFocusBlocked(true)
        val panel = voiceSearchPanel ?: VoiceSearchPanel(
            activity = this,
            host = binding.root,
            onQuerySubmitted = { query ->
                setBackgroundFocusBlocked(false)
                previousFocusView = null
                loadUrlInActiveTab(normalizeInputToUrl(query))
            },
            onFallbackSystemOrKeyboard = {
                setBackgroundFocusBlocked(false)
                launchSystemVoiceOrKeyboardFallback()
            },
            onDismissed = {
                setBackgroundFocusBlocked(false)
                restoreFocusAfterOverlay()
            }
        ).also { voiceSearchPanel = it }
        panel.show()
    }

    private fun launchSystemVoiceOrKeyboardFallback() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak URL or search query")
        }
        try {
            voiceSearchLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Voice search unavailable — opening keyboard", Toast.LENGTH_SHORT).show()
            showFloatingToolbar(focusSearch = true)
        }
    }

    private fun enqueueDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
        val host = try { Uri.parse(url).host ?: url } catch (_: Exception) { url }
        themedDialogBuilder()
            .setTitle("Download file?")
            .setMessage("$fileName\nFrom: $host")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Download") { _, _ ->
                startDownloadNow(url, userAgent, contentDisposition, mimeType, fileName)
            }
            .showTv(focusButton = AlertDialog.BUTTON_NEGATIVE)
    }

    private fun startDownloadNow(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        fileName: String
    ) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownload = PendingDownload(url, userAgent, contentDisposition, mimeType)
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        try {
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimeType)
                addRequestHeader("User-Agent", userAgent ?: SiteProfileManager.DESKTOP_USER_AGENT)
                val cookies = try {
                    CookieManager.getInstance().getCookie(url)
                } catch (_: Exception) {
                    null
                }
                if (!cookies.isNullOrBlank()) {
                    addRequestHeader("Cookie", cookies)
                }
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
                pageTemplate = assets.open("remote.html").bufferedReader().use { it.readText() },
                onUrlReceived = { urlInput ->
                    runOnUiThread {
                        exitAppModeIfActive()
                        loadUrlInActiveTab(normalizeInputToUrl(urlInput))
                    }
                },
                onRemoteKeyReceived = { keyName ->
                    runOnUiThread { handlePhoneRemoteKey(keyName) }
                },
                onCommandReceived = { action, value ->
                    runOnUiThread { handlePhoneRemoteCommand(action, value) }
                },
                stateProvider = {
                    val task = FutureTask { buildPhoneRemoteStateJson() }
                    runOnUiThread(task)
                    task.get(2, TimeUnit.SECONDS)
                }
            )
        }
        val remoteUrl = phoneRemoteServer?.start()
        if (remoteUrl == null) {
            updatePhoneRemoteIndicator()
            Toast.makeText(this, "Connect TV to Wi-Fi/LAN to use Phone Remote", Toast.LENGTH_LONG).show()
            return
        }
        updatePhoneRemoteIndicator()

        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val textSecondary = Color.parseColor(theme.textSecondaryHex)
        val accent = Color.parseColor(theme.accentHex)
        val onAccent = themeManager.activeTextColor(theme)
        val surfaceColor = Color.parseColor(theme.surfaceHex)
        val borderColor = Color.parseColor(theme.borderHex)
        val typeface = themeManager.typefaceFor(theme)
        fun dp(v: Int): Int = (v * density).toInt()

        val qrBitmap = phoneRemoteServer!!.generateQrBitmap(remoteUrl)
        val qrSizePx = dp(196)

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = themeManager.createBackgroundDrawable(theme, density)
            setPadding(dp(26), dp(24), dp(26), dp(24))
        }
        val qrFrame = LinearLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                setColor(Color.WHITE)
            }
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(24) }
        }
        qrFrame.addView(ImageView(this).apply {
            setImageBitmap(qrBitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(qrSizePx, qrSizePx)
        })

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        right.addView(TextView(this).apply {
            text = "Use your phone as a remote"
            textSize = 21f
            setTextColor(textPrimary)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        right.addView(TextView(this).apply {
            text = "1. Join the same Wi-Fi as the TV\n2. Scan the code with your camera\n3. Control the TV from your browser"
            textSize = 13f
            setLineSpacing(dp(4).toFloat(), 1.1f)
            setTextColor(textSecondary)
            this.typeface = typeface
            setPadding(0, dp(10), 0, dp(12))
        })
        right.addView(TextView(this).apply {
            text = remoteUrl
            textSize = 12f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setTextColor(textPrimary)
            this.typeface = android.graphics.Typeface.MONOSPACE
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(surfaceColor)
                setStroke(dp(1), borderColor)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        })

        lateinit var dialog: AlertDialog
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val keepBtn = TextView(this).apply {
            text = "Keep running"
            textSize = 13f
            isFocusable = true
            isClickable = true
            setTextColor(onAccent)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20f * density
                setColor(accent)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(10) }
            setOnClickListener {
                updatePhoneRemoteIndicator()
                dialog.dismiss()
            }
        }
        val stopBtn = TextView(this).apply {
            text = "Stop server"
            textSize = 13f
            isFocusable = true
            isClickable = true
            setTextColor(textPrimary)
            this.typeface = typeface
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20f * density
                setColor(surfaceColor)
                setStroke(dp(1), borderColor)
            }
            setOnClickListener {
                phoneRemoteServer?.stop()
                updatePhoneRemoteIndicator()
                dialog.dismiss()
            }
        }
        btnRow.addView(keepBtn)
        btnRow.addView(stopBtn)
        right.addView(btnRow)

        outer.addView(qrFrame)
        outer.addView(right)

        dialog = AlertDialog.Builder(this, themeManager.dialogThemeRes(theme))
            .setView(outer)
            .create()
        dialog.setOnShowListener {
            val maxW = dp(640)
            dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            dialog.window?.setLayout(
                minOf(maxW, (resources.displayMetrics.widthPixels * 0.90f).toInt()),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            dialog.window?.let { attachFocusRing(it) }
            animateToolOpen(outer)
            keepBtn.requestFocus()
        }
        dialog.show()
    }

    private fun animateToolOpen(view: View) {
        if (FocusRingView.reducedMotion(this)) return
        val density = resources.displayMetrics.density
        view.alpha = 0f
        view.scaleX = 0.95f
        view.scaleY = 0.95f
        view.translationY = 14f * density
        view.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(220L)
            .setInterpolator(android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f))
            .start()
    }

    private fun updatePhoneRemoteIndicator() {
        val running = phoneRemoteServer?.isRunning() == true
        binding.btnPhoneRemote.alpha = if (running) 1f else 0.85f
        binding.btnPhoneRemote.contentDescription = if (running) "Phone Remote (Running)" else "Phone Remote"
        renderHome()
    }

    private fun handlePhoneRemoteKey(keyName: String) {
        val code = RemoteKeyMapper.keyCode(keyName) ?: return
        if (code == KeyEvent.KEYCODE_BACK) {
            handleBackPress()
            return
        }
        if (currentInputMode == SiteProfileManager.InputMode.CURSOR &&
            binding.readerOverlay.visibility != View.VISIBLE &&
            binding.tabsHistoryOverlay.visibility != View.VISIBLE &&
            binding.designPickerOverlay.visibility != View.VISIBLE &&
            binding.onboardingOverlay.visibility != View.VISIBLE &&
            binding.webErrorOverlay.visibility != View.VISIBLE &&
            binding.floatingToolbarWrap.visibility != View.VISIBLE &&
            binding.cursorLayout.nudgeFromRemote(code)
        ) {
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    private fun handlePhoneRemoteCommand(action: String, value: String) {
        when (action) {
            "home" -> {
                if (activeInstalledApp != null) exitAppModeIfActive() else showHomeInActiveTab()
            }
            "reload" -> {
                currentVisibleWebView()?.let { resumeWebView(it); it.reload() }
            }
            "forward" -> {
                currentVisibleWebView()?.takeIf { it.canGoForward() }?.goForward()
            }
            "new_tab" -> {
                exitAppModeIfActive()
                createNewTab(openHome = true)
            }
            "switch_tab" -> {
                val idx = value.toIntOrNull() ?: return
                exitAppModeIfActive()
                switchToTab(idx)
            }
            "close_tab" -> {
                val idx = value.toIntOrNull() ?: return
                if (tabs.size > 1 && idx in tabs.indices) {
                    tabs.removeAt(idx).webView?.destroy()
                    switchToTab(activeTabIndex.coerceAtMost(tabs.lastIndex))
                }
            }
            "clear_history" -> storage.clearHistory()
            "theme" -> {
                val picked = ThemeManager.UiTheme.values().firstOrNull { it.id == value } ?: return
                themeManager.currentTheme = picked
                applyThemeAndWallpaper()
            }
            "engine" -> {
                val picked = ThemeManager.SearchEngine.values().firstOrNull { it.id == value } ?: return
                selectSearchEngine(picked)
            }
            "toggle_adblock" -> {
                adBlocker.isEnabled = !adBlocker.isEnabled
                refreshAdBlockBadge()
                if (binding.homeContainer.visibility == View.VISIBLE) renderHome()
            }
            "toggle_site_shields" -> {
                val url = currentVisibleUrl()
                if (url.isNotBlank()) {
                    val currentlyDisabled = adBlocker.isSiteDisabled(url)
                    adBlocker.setSiteDisabled(url, !currentlyDisabled)
                    refreshAdBlockBadge()
                    currentVisibleWebView()?.let { resumeWebView(it); it.reload() }
                }
            }
            "toggle_aggressive" -> {
                adBlocker.isAggressiveMode = !adBlocker.isAggressiveMode
                refreshAdBlockBadge()
            }
            "bypass_once" -> {
                val url = currentVisibleUrl()
                if (url.isNotBlank()) {
                    adBlocker.setBypassOnce(url)
                    refreshAdBlockBadge()
                    currentVisibleWebView()?.let { resumeWebView(it); it.reload() }
                }
            }
            "reset_blocked" -> {
                adBlocker.resetCount()
                refreshAdBlockBadge()
            }
            "open_shields" -> showAdBlockDialog()
            "zoom" -> adjustCurrentSiteZoom(value)
            "cycle_input" -> cycleInputMode()
            "set_input" -> setUserInputMode(
                if (value == SiteProfileManager.InputMode.CURSOR.name) {
                    SiteProfileManager.InputMode.CURSOR
                } else {
                    SiteProfileManager.InputMode.SPATIAL_DPAD
                }
            )
            "pointer_move" -> {
                val parts = value.split(",").mapNotNull { it.toFloatOrNull() }
                if (parts.size == 2) binding.cursorLayout.moveFromRemote(parts[0], parts[1])
            }
            "pointer_click" -> binding.cursorLayout.clickFromRemote()
            "pointer_long" -> binding.cursorLayout.longPressFromRemote()
            "pointer_scroll" -> value.toIntOrNull()?.let {
                currentVisibleWebView()?.evaluateJavascript("window.scrollBy(0,${it.coerceIn(-2000, 2000)})", null)
            }
            "toggle_ext" -> {
                if (value.isNotBlank()) extensionManager.toggleExtension(value)
            }
        }
    }

    private fun buildPhoneRemoteStateJson(): String {
        val theme = themeManager.currentTheme
        val url = currentVisibleUrl()
        val host = try { if (url.isBlank()) null else Uri.parse(url).host?.lowercase() } catch (_: Exception) { null }
        val root = org.json.JSONObject().apply {
            put("title", currentVisibleWebView()?.title ?: activeInstalledApp?.title ?: activeTab().title)
            put("url", url)
            put("inputMode", currentInputMode.name)
            put("adBlockEnabled", adBlocker.isEnabled)
            put("blockedCount", adBlocker.blockedCount.get())
            put("host", host ?: "")
            put("siteShieldsEnabled", host == null || !adBlocker.isSiteDisabled(url))
            put("aggressiveMode", adBlocker.isAggressiveMode)
            put("zoom", storage.getSiteZoom(host))
            put("theme", org.json.JSONObject().apply {
                put("id", theme.id)
                put("bg", theme.bgHex)
                put("surface", RemoteTheme.css(theme.surfaceHex))
                put("border", RemoteTheme.css(theme.borderHex))
                put("accent", theme.accentHex)
                put("on", theme.activeTextHex)
                put("text", theme.textPrimaryHex)
                put("text2", theme.textSecondaryHex)
                put("corner", theme.cornerDp.toInt())
                put("borderWidth", theme.borderWidthDp.toInt())
                put("font", RemoteTheme.font(theme))
                put("backgroundImage", RemoteTheme.backgroundImage(theme))
            })
            put("tabs", org.json.JSONArray().apply {
                tabs.forEachIndexed { idx, t ->
                    put(org.json.JSONObject().apply {
                        put("title", t.title.ifBlank { if (t.isHome) "Home" else "Tab ${idx + 1}" })
                        put("url", t.url)
                        put("active", idx == activeTabIndex && activeInstalledApp == null)
                    })
                }
            })
            put("history", org.json.JSONArray().apply {
                storage.getHistory().take(15).forEach { h ->
                    put(org.json.JSONObject().apply {
                        put("title", h.title)
                        put("url", h.url)
                    })
                }
            })
            put("themes", org.json.JSONArray().apply {
                ThemeManager.UiTheme.values().forEach { x ->
                    put(org.json.JSONObject().apply {
                        put("id", x.id)
                        put("label", x.label)
                        put("accent", x.accentHex)
                        put("bg", x.bgHex)
                        put("active", x == theme)
                    })
                }
            })
            put("engines", org.json.JSONArray().apply {
                ThemeManager.SearchEngine.values().forEach { e ->
                    put(org.json.JSONObject().apply {
                        put("id", e.id)
                        put("label", e.label)
                        put("active", e == themeManager.currentSearchEngine)
                    })
                }
            })
            put("extensions", org.json.JSONArray().apply {
                extensionManager.getExtensions().forEach { ex ->
                    put(org.json.JSONObject().apply {
                        put("id", ex.id)
                        put("name", ex.name)
                        put("match", ex.matchPattern)
                        put("enabled", ex.enabled)
                    })
                }
            })
        }
        return root.toString()
    }

    private fun stylePanelOverlayHeader(title: String, actionLabel: String) {
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val typeface = themeManager.typefaceFor(theme)

        binding.tabsHistoryOverlay.background = themeManager.createBackgroundDrawable(theme, density)
        binding.tvPanelTitle.text = title
        binding.tvPanelTitle.setTextColor(textPrimary)
        binding.tvPanelTitle.typeface = typeface

        binding.btnPanelAction.text = actionLabel
        listOf(binding.btnPanelAction, binding.btnPanelClose).forEach { btn ->
            btn.background = themeManager.createInteractiveSurfaceDrawable(theme, density)
            btn.setTextColor(textPrimary)
            btn.typeface = typeface
        }
        binding.btnPanelClose.setOnClickListener {
            closeOverlayAndRestoreFocus(binding.tabsHistoryOverlay)
        }
    }

    private fun showTabsDialog() {
        captureFocusBeforeOverlay()
        setBackgroundFocusBlocked(true)
        stylePanelOverlayHeader("Open Tabs (${tabs.size})", "+ New Tab")
        binding.btnPanelAction.visibility = View.VISIBLE
        binding.btnPanelAction.setOnClickListener {
            binding.tabsHistoryOverlay.visibility = View.GONE
            setBackgroundFocusBlocked(false)
            previousFocusView = null
            createNewTab(openHome = true)
        }

        binding.rvPanelItems.layoutManager = GridLayoutManager(this, 2)
        binding.rvPanelItems.adapter = TabsAdapter(
            tabs = tabs,
            activeIndex = activeTabIndex,
            themeManager = themeManager,
            onSelect = { idx ->
                binding.tabsHistoryOverlay.visibility = View.GONE
                setBackgroundFocusBlocked(false)
                previousFocusView = null
                switchToTab(idx)
            },
            onClose = { idx ->
                if (tabs.size > 1) {
                    tabs.removeAt(idx).webView?.destroy()
                    val nextIdx = if (activeTabIndex >= tabs.size) tabs.lastIndex else activeTabIndex
                    switchToTab(nextIdx.coerceAtLeast(0))
                    showTabsDialog()
                }
            }
        )
        binding.tabsHistoryOverlay.visibility = View.VISIBLE
        binding.rvPanelItems.post { binding.rvPanelItems.requestFocus() }
    }

    private fun showHistoryDialog() {
        val history = storage.getHistory()
        if (history.isEmpty()) {
            Toast.makeText(this, "No browsing history yet", Toast.LENGTH_SHORT).show()
            return
        }
        captureFocusBeforeOverlay()
        setBackgroundFocusBlocked(true)
        val dialogTheme = themeManager.dialogThemeRes(themeManager.currentTheme)
        stylePanelOverlayHeader("Browsing History (${history.size})", "Clear History")
        binding.btnPanelAction.visibility = View.VISIBLE

        lateinit var historyAdapter: HistoryAdapter
        historyAdapter = HistoryAdapter(
            items = history,
            themeManager = themeManager,
            onClick = { entry ->
                binding.tabsHistoryOverlay.visibility = View.GONE
                setBackgroundFocusBlocked(false)
                previousFocusView = null
                loadUrlInActiveTab(entry.url)
            },
            onLongClick = { entry ->
                val options = arrayOf("Open", "Open in New Tab", "Remove from History")
                AlertDialog.Builder(this, dialogTheme)
                    .setTitle(entry.title)
                    .setItems(options) { _, which ->
                        when (which) {
                            0 -> {
                                binding.tabsHistoryOverlay.visibility = View.GONE
                                setBackgroundFocusBlocked(false)
                                previousFocusView = null
                                loadUrlInActiveTab(entry.url)
                            }
                            1 -> {
                                binding.tabsHistoryOverlay.visibility = View.GONE
                                setBackgroundFocusBlocked(false)
                                previousFocusView = null
                                createNewTab(openHome = false, urlToLoad = entry.url)
                            }
                            2 -> {
                                val updated = storage.removeHistory(entry.id)
                                if (updated.isEmpty()) {
                                    closeOverlayAndRestoreFocus(binding.tabsHistoryOverlay)
                                    Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
                                } else {
                                    binding.tvPanelTitle.text = "Browsing History (${updated.size})"
                                    historyAdapter.update(updated)
                                }
                            }
                        }
                    }
                    .showTv()
            }
        )

        binding.btnPanelAction.setOnClickListener {
            val count = storage.getHistory().size
            AlertDialog.Builder(this, dialogTheme)
                .setTitle("Clear History?")
                .setMessage("Remove all $count visited pages from history?")
                .setPositiveButton("Clear") { _, _ ->
                    storage.clearHistory()
                    closeOverlayAndRestoreFocus(binding.tabsHistoryOverlay)
                    Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .showTv(focusButton = AlertDialog.BUTTON_NEGATIVE)
        }

        binding.rvPanelItems.layoutManager = GridLayoutManager(this, 2)
        binding.rvPanelItems.adapter = historyAdapter
        binding.tabsHistoryOverlay.visibility = View.VISIBLE
        binding.rvPanelItems.post { binding.rvPanelItems.requestFocus() }
    }

    private fun showAdBlockDialog() {
        TvShieldsDialog(
            context = this,
            adBlocker = adBlocker,
            themeManager = themeManager,
            currentPageUrl = currentVisibleUrl(),
            onReloadCurrentPage = { currentVisibleWebView()?.reload() },
            onReloadWithoutBlockingOnce = {
                val url = currentVisibleUrl()
                adBlocker.setBypassOnce(url)
                currentVisibleWebView()?.reload()
            },
            onStartElementPicker = {
                currentVisibleWebView()?.let { wv ->
                    adBlocker.startElementPicker(wv) {
                        Toast.makeText(this, "Tap an element on the page to hide it", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onBadgeChanged = {
                refreshAdBlockBadge()
                if (binding.homeContainer.visibility == View.VISIBLE) renderHome()
            },
            onAttachFocusRing = { attachFocusRing(it) }
        ).show()
    }

    private fun showExtensionsDialog() {
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val textSecondary = Color.parseColor(theme.textSecondaryHex)
        val accent = Color.parseColor(theme.accentHex)
        val onAccent = themeManager.activeTextColor(theme)
        val surfaceColor = Color.parseColor(theme.surfaceHex)
        val borderColor = Color.parseColor(theme.borderHex)
        val typeface = themeManager.typefaceFor(theme)
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * density
                setColor(Color.parseColor(theme.bgHex))
                setStroke(dp(1), borderColor)
            }
            setPadding(dp(26), dp(22), dp(26), dp(20))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "Extensions & userscripts"
            textSize = 20f
            setTextColor(textPrimary)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        val statusSub = TextView(this).apply {
            textSize = 12f
            setTextColor(textSecondary)
            this.typeface = typeface
            setPadding(0, dp(2), 0, 0)
        }
        titleCol.addView(statusSub)
        header.addView(titleCol)
        lateinit var dialog: AlertDialog
        val addBtn = TextView(this).apply {
            text = "+ Add script"
            textSize = 12.5f
            isFocusable = true
            isClickable = true
            setTextColor(onAccent)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * density
                setColor(accent)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
            setOnClickListener {
                dialog.dismiss()
                showAddExtensionDialog()
            }
        }
        val closeBtn = TextView(this).apply {
            text = "Close"
            textSize = 12.5f
            isFocusable = true
            isClickable = true
            setTextColor(textPrimary)
            this.typeface = typeface
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * density
                setColor(surfaceColor)
                setStroke(dp(1), borderColor)
            }
            setOnClickListener { dialog.dismiss() }
        }
        header.addView(addBtn)
        header.addView(closeBtn)
        root.addView(header)

        val scroll = android.widget.ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(330)
            )
            clipToPadding = false
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(container)
        root.addView(scroll)

        fun rowBg(focused: Boolean, enabled: Boolean) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * density
            setColor(surfaceColor)
            setStroke(dp(if (focused) 2 else 1), if (focused) accent else if (enabled) Color.argb(110, Color.red(accent), Color.green(accent), Color.blue(accent)) else borderColor)
        }

        fun populate(restoreFocusKey: String? = null) {
            container.removeAllViews()
            val allExts = extensionManager.getExtensions()
            val activeCount = allExts.count { it.enabled }
            statusSub.text = "$activeCount of ${allExts.size} active · Reload page to apply changes"
            var firstRow: View? = null
            allExts.forEach { ext ->
                val key = "ext_${ext.id}"
                val row = LinearLayout(this).apply {
                    tag = key
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isFocusable = true
                    isClickable = true
                    background = rowBg(false, ext.enabled)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(10) }
                    setOnFocusChangeListener { v, has ->
                        v.background = rowBg(has, ext.enabled)
                        if (!FocusRingView.reducedMotion(this@MainActivity)) {
                            v.animate().scaleX(if (has) 1.015f else 1f).scaleY(if (has) 1.015f else 1f).setDuration(120L).start()
                        }
                    }
                }
                val badgeLabel = when {
                    ext.js.isNotBlank() && ext.css.isNotBlank() -> "JS"
                    ext.css.isNotBlank() -> "CSS"
                    else -> "★"
                }
                row.addView(TextView(this).apply {
                    text = badgeLabel
                    textSize = 11f
                    gravity = Gravity.CENTER
                    setTextColor(if (ext.enabled) onAccent else textSecondary)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 10f * density
                        setColor(if (ext.enabled) accent else Color.argb(40, 255, 255, 255))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(14) }
                })
                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(12)
                    }
                }
                val titleRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                titleRow.addView(TextView(this).apply {
                    text = ext.name
                    textSize = 14f
                    setTextColor(textPrimary)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                titleRow.addView(TextView(this).apply {
                    text = if (ext.builtIn) "v${ext.version}" else "Custom"
                    textSize = 10f
                    setTextColor(if (ext.builtIn) textSecondary else accent)
                    setPadding(dp(7), dp(2), dp(7), dp(2))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 8f * density
                        setColor(Color.argb(35, 255, 255, 255))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(8) }
                })
                textCol.addView(titleRow)
                textCol.addView(TextView(this).apply {
                    text = ext.description
                    textSize = 11.5f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(textSecondary)
                    this.typeface = typeface
                    setPadding(0, dp(2), 0, dp(3))
                })
                textCol.addView(TextView(this).apply {
                    text = if (ext.builtIn) ext.matchPattern else "${ext.matchPattern} · Hold OK to remove"
                    textSize = 10.5f
                    setTextColor(Color.argb(175, Color.red(textSecondary), Color.green(textSecondary), Color.blue(textSecondary)))
                    this.typeface = android.graphics.Typeface.MONOSPACE
                })
                row.addView(textCol)
                row.addView(TextView(this).apply {
                    text = if (ext.enabled) "ON" else "OFF"
                    textSize = 11f
                    gravity = Gravity.CENTER
                    setTextColor(if (ext.enabled) onAccent else textSecondary)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(dp(16), dp(6), dp(16), dp(6))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 999f * density
                        setColor(if (ext.enabled) accent else Color.argb(35, 255, 255, 255))
                        if (!ext.enabled) setStroke(dp(1), borderColor)
                    }
                })
                row.setOnClickListener {
                    val nowEnabled = extensionManager.toggleExtension(ext.id)
                    Toast.makeText(
                        this@MainActivity,
                        "${ext.name}: ${if (nowEnabled) "ON" else "OFF"} (reload page to apply)",
                        Toast.LENGTH_SHORT
                    ).show()
                    populate(key)
                }
                if (!ext.builtIn) {
                    row.setOnLongClickListener {
                        extensionManager.removeExtension(ext.id)
                        populate()
                        true
                    }
                }
                if (firstRow == null) firstRow = row
                container.addView(row)
            }
            val targetKey = restoreFocusKey
            container.post {
                val target = targetKey?.let { container.findViewWithTag<View>(it) } ?: firstRow
                target?.requestFocus()
            }
        }

        populate()
        dialog = AlertDialog.Builder(this, themeManager.dialogThemeRes(theme))
            .setView(root)
            .create()
        dialog.setOnShowListener {
            val maxW = dp(680)
            dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            dialog.window?.setLayout(
                minOf(maxW, (resources.displayMetrics.widthPixels * 0.90f).toInt()),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            dialog.window?.let { attachFocusRing(it) }
            animateToolOpen(root)
        }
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

        themedDialogBuilder()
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
            .showTv()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (binding.floatingToolbarWrap.visibility == View.VISIBLE && !activeTab().isHome) {
            scheduleToolbarAutoHide()
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && backLongPressConsumed) {
            backLongPressConsumed = false
            return true
        }
        if (binding.readerOverlay.visibility == View.VISIBLE) {
            if (event.keyCode == KeyEvent.KEYCODE_R && event.action == KeyEvent.ACTION_DOWN) {
                closeTvReaderMode()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (binding.tabsHistoryOverlay.visibility == View.VISIBLE ||
            binding.designPickerOverlay.visibility == View.VISIBLE ||
            binding.onboardingOverlay.visibility == View.VISIBLE ||
            binding.readerOverlay.visibility == View.VISIBLE ||
            binding.webErrorOverlay.visibility == View.VISIBLE
        ) {
            if (event.action == KeyEvent.ACTION_DOWN &&
                event.keyCode == KeyEvent.KEYCODE_BACK &&
                binding.readerOverlay.visibility == View.VISIBLE
            ) {
                closeTvReaderMode()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0) {
                backLongPressConsumed = false
            }
            val app = activeInstalledApp
            if (app != null) {
                val isAppMenuKey = event.keyCode == KeyEvent.KEYCODE_MENU ||
                    event.keyCode == KeyEvent.KEYCODE_INFO ||
                    event.keyCode == KeyEvent.KEYCODE_GUIDE ||
                    event.keyCode == KeyEvent.KEYCODE_MEDIA_TOP_MENU ||
                    (event.keyCode == KeyEvent.KEYCODE_BACK && (event.isLongPress || event.repeatCount == 5))
                if (isAppMenuKey) {
                    if (event.keyCode == KeyEvent.KEYCODE_BACK) backLongPressConsumed = true
                    showAppModeMenu(app)
                    return true
                }
            } else {
                if (event.keyCode == KeyEvent.KEYCODE_MENU ||
                    event.keyCode == KeyEvent.KEYCODE_INFO ||
                    event.keyCode == KeyEvent.KEYCODE_GUIDE ||
                    event.keyCode == KeyEvent.KEYCODE_MEDIA_TOP_MENU ||
                    (event.keyCode == KeyEvent.KEYCODE_BACK && (event.isLongPress || event.repeatCount == 5))
                ) {
                    if (event.keyCode == KeyEvent.KEYCODE_BACK) backLongPressConsumed = true
                    if (binding.floatingToolbarWrap.visibility == View.VISIBLE) {
                        hideFloatingToolbar()
                    } else {
                        showFloatingToolbar(focusSearch = false)
                    }
                    return true
                }
            }
            val isEditingText = currentFocus is EditText
            val isCtrl = event.isCtrlPressed
            if (event.keyCode == KeyEvent.KEYCODE_Q && !isCtrl && !isEditingText &&
                binding.homeContainer.visibility == View.VISIBLE
            ) {
                showPhoneRemoteDialog()
                return true
            }
            if ((event.keyCode == KeyEvent.KEYCODE_SLASH && !isEditingText) ||
                (isCtrl && event.keyCode == KeyEvent.KEYCODE_L)
            ) {
                showFloatingToolbar(focusSearch = true)
                binding.etUrl.selectAll()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_R && !isCtrl && !isEditingText &&
                currentVisibleWebView()?.onCheckIsTextEditor() == false
            ) {
                if (tvModeController.isVisible) {
                    closeTvReaderMode()
                } else {
                    openTvReaderMode()
                }
                return true
            }
            if (!isEditingText && !isCtrl && event.keyCode == KeyEvent.KEYCODE_Q) {
                showPhoneRemoteDialog()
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

        // Dismiss floating toolbar immediately on DPAD_DOWN from any toolbar control
        if (binding.floatingToolbarWrap.visibility == View.VISIBLE && event.action == KeyEvent.ACTION_DOWN) {
            scheduleToolbarAutoHide()
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN &&
                currentFocus != null &&
                isDescendantOf(currentFocus!!, binding.floatingToolbarWrap)
            ) {
                hideFloatingToolbar()
                return true
            }
        }

        // Item 4: D-pad controls directly operate fullscreen video player
        if (customVideoView != null && event.action == KeyEvent.ACTION_DOWN) {
            val wv = currentVisibleWebView()
            val audio = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    wv?.let { SiteProfileManager.dispatchMediaSeek(it, -10) }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    wv?.let { SiteProfileManager.dispatchMediaSeek(it, 10) }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (event.repeatCount == 0) wv?.let { SiteProfileManager.dispatchPlayPause(it) }
                    return true
                }
            }
        }

        // Route D-pad to active web mode when WebView has focus or focus fell off onto its container
        val currentFocusView = currentFocus
        val appWv = activeInstalledApp?.let { appWebViews[it.url] }
        val tab = tabs.getOrNull(activeTabIndex)
        val activeWv = appWv ?: if (tab != null && !tab.isHome) tab.webView else null
        val focusOnWeb = currentFocusView == activeWv ||
            (currentFocusView == null || currentFocusView == binding.cursorLayout || currentFocusView == binding.webViewContainer) &&
            binding.floatingToolbarWrap.visibility != View.VISIBLE
        if (activeWv != null && focusOnWeb) {
            if (currentFocusView != activeWv) {
                activeWv.requestFocus()
            }
            val wv = activeWv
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
                    if (event.action == KeyEvent.ACTION_DOWN &&
                        (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)
                    ) {
                        return handleWebOkPress(wv, event.keyCode, event.repeatCount)
                    }
                    if (binding.cursorLayout.handleKeyEvent(event)) return true
                }
                SiteProfileManager.InputMode.SPATIAL_DPAD -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                        event.repeatCount == 4 && activeInstalledApp == null
                    ) {
                        showFloatingToolbar(focusSearch = false)
                        return true
                    }
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) {
                            return handleWebOkPress(wv, event.keyCode, event.repeatCount)
                        }
                        val dir = when (event.keyCode) {
                            KeyEvent.KEYCODE_DPAD_UP -> "UP"
                            KeyEvent.KEYCODE_DPAD_DOWN -> "DOWN"
                            KeyEvent.KEYCODE_DPAD_LEFT -> "LEFT"
                            KeyEvent.KEYCODE_DPAD_RIGHT -> "RIGHT"
                            else -> null
                        }
                        if (dir != null) {
                            SiteProfileManager.dispatchSpatialKey(wv, dir) {
                                if (binding.floatingToolbarWrap.visibility != View.VISIBLE &&
                                    activeInstalledApp == null
                                ) {
                                    showFloatingToolbar(focusSearch = true)
                                }
                            }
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
                    // Hold UP on YouTube TV / Plex to reveal the floating toolbar
                    if (event.action == KeyEvent.ACTION_DOWN &&
                        event.keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                        (event.isLongPress || event.repeatCount == 4) &&
                        activeInstalledApp == null
                    ) {
                        showFloatingToolbar(focusSearch = false)
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isDescendantOf(child: View, parent: View): Boolean {
        var cur: Any? = child
        while (cur is View) {
            if (cur == parent) return true
            cur = cur.parent
        }
        return false
    }

    private fun showExitConfirmDialog(title: String, message: String, onLeave: () -> Unit) {
        themedDialogBuilder()
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Stay", null)
            .setPositiveButton("Leave") { _, _ -> onLeave() }
            .showTv(focusButton = AlertDialog.BUTTON_NEGATIVE)
    }

    private fun confirmExitApp(app: InstalledApp) {
        showExitConfirmDialog(
            title = "Do you want to leave?",
            message = "Exit ${app.title} and return to StreamDeckTV?",
            onLeave = { exitAppModeIfActive() }
        )
    }

    private fun goBackSkippingRedirectLoop(wv: WebView): Boolean {
        val history = wv.copyBackForwardList()
        if (history.currentIndex <= 0) return false
        val urls = (0 until history.size).map { history.getItemAtIndex(it).url ?: "" }
        val targetIndex = BackHistoryHelper.findPreviousTargetIndex(urls, history.currentIndex)
            ?: return false
        val steps = targetIndex - history.currentIndex
        return if (wv.canGoBackOrForward(steps)) {
            wv.goBackOrForward(steps)
            true
        } else {
            false
        }
    }

    private fun tryCloseActiveSitePopup(wv: WebView, onResult: (Boolean) -> Unit) {
        val js = """
            (function(){
              var d = document.querySelector('[data-testid="modalContent"], [role="dialog"], [aria-modal="true"]');
              if (!d) return false;
              var btn = d.querySelector('[data-testid="closeButton"], button[aria-label*="close" i], button[aria-label*="dismiss" i], [data-testid*="close" i], .close-btn');
              if (btn) { btn.click(); return true; }
              document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', keyCode: 27, bubbles: true }));
              return true;
            })();
        """.trimIndent()
        wv.evaluateJavascript(js) { res -> onResult(res == "true") }
    }

    private fun handleBackPress() {
        okKeyController?.cancelPending()
        // a. Close browser's own overlay or dialog
        if (voiceSearchPanel?.isShowing == true) {
            voiceSearchPanel?.cancel()
            return
        }
        if (binding.readerOverlay.visibility == View.VISIBLE) {
            closeTvReaderMode()
            return
        }
        if (binding.tabsHistoryOverlay.visibility == View.VISIBLE) {
            closeOverlayAndRestoreFocus(binding.tabsHistoryOverlay)
            return
        }
        if (binding.designPickerOverlay.visibility == View.VISIBLE) {
            closeOverlayAndRestoreFocus(binding.designPickerOverlay)
            return
        }
        if (binding.webErrorOverlay.visibility == View.VISIBLE) {
            hideWebErrorScreen()
            if (activeInstalledApp != null) {
                exitAppModeIfActive()
            } else {
                showHomeInActiveTab()
            }
            return
        }
        if (binding.floatingToolbarWrap.visibility == View.VISIBLE) {
            hideFloatingToolbar()
            return
        }

        // b. Close active site pop-up (even over full-screen video)
        val curWv = currentVisibleWebView()
        if (curWv != null) {
            tryCloseActiveSitePopup(curWv) { closed ->
                if (closed) return@tryCloseActiveSitePopup
                runOnUiThread { handleBackAfterPopupCheck() }
            }
            return
        }
        handleBackAfterPopupCheck()
    }

    private var exitFullscreenPromptShowing = false

    private fun confirmExitFullscreen(onExit: () -> Unit) {
        if (exitFullscreenPromptShowing || isFinishing || isDestroyed) return
        exitFullscreenPromptShowing = true
        val dialog = themedDialogBuilder()
            .setTitle("Exit full screen?")
            .setMessage("You'll stay on this page and keep your video position.")
            .setPositiveButton("Exit") { _, _ -> onExit() }
            .setNegativeButton("Stay", null)
            .create()
        dialog.setOnDismissListener { exitFullscreenPromptShowing = false }
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            dialog.window?.decorView?.let { animateToolOpen(it) }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
        }
        dialog.show()
    }

    private fun handleBackAfterPopupCheck() {
        // c. Ask before exiting full screen, staying on same page & video position (never navigate back)
        if (customVideoView != null) {
            confirmExitFullscreen { activeCustomViewChromeClient?.onHideCustomView() }
            return
        }
        val activeWv = currentVisibleWebView()
        if (activeWv != null) {
            activeWv.evaluateJavascript("Boolean(window.__sdtvFsTarget || document.fullscreenElement || document.webkitFullscreenElement)") { res ->
                runOnUiThread {
                    if (res == "true") {
                        confirmExitFullscreen {
                            activeWv.evaluateJavascript(
                                "(function(){if(document.exitFullscreen){document.exitFullscreen();}if(window.__sdtvFsTarget){var e=window.__sdtvFsTarget,p=window.__sdtvFsPrev||{};e.style.position=p.position||'';e.style.top=p.top||'';e.style.left=p.left||'';e.style.width=p.width||'';e.style.height=p.height||'';e.style.zIndex=p.zIndex||'';e.style.background=p.background||'';e.style.objectFit=p.objectFit||'';window.__sdtvFsTarget=null;window.__sdtvFsPrev=null;}})();",
                                null
                            )
                        }
                    } else {
                        handleBackToPreviousPage()
                    }
                }
            }
            return
        }
        handleBackToPreviousPage()
    }

    private fun handleBackToPreviousPage() {
        // d. Go to previous page (skipping redirect loops)
        val app = activeInstalledApp
        if (app != null) {
            val popup = appPopupWebView
            if (popup != null) {
                if (!goBackSkippingRedirectLoop(popup)) {
                    dismissAppPopupWebView()
                }
                return
            }
            val wv = appWebViews[app.url]
            if (wv != null && goBackSkippingRedirectLoop(wv)) {
                return
            }
            confirmExitApp(app)
            return
        }

        val tab = activeTab()
        val wv = tab.webView
        if (!tab.isHome && wv != null && goBackSkippingRedirectLoop(wv)) {
            return
        }
        if (!tab.isHome) {
            showHomeInActiveTab()
            return
        }
        showExitConfirmDialog(
            title = "Do you want to leave?",
            message = "Exit StreamDeckTV?",
            onLeave = { finish() }
        )
    }

    @SuppressLint("MissingSuperCall")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBackPress()
    }

    override fun onPause() {
        super.onPause()
        okKeyController?.cancelPending()
        voiceSearchPanel?.cancel()
        hotstarMuteRestoreRunnable?.let { toolbarHandler.removeCallbacks(it) }
        toolbarHandler.removeCallbacks(videoPollRunnable)
        adBlocker.flushBlockedCount()
        stopClock()
        pauseActiveWebMedia()
        saveTabsState()
    }

    private fun touchTabLru(tabId: String) {
        tabWebViewLru.remove(tabId)
        tabWebViewLru.add(tabId)
    }

    private fun trimInactiveWebViews(maxInactive: Int) {
        val activeId = tabs.getOrNull(activeTabIndex)?.id
        val candidates = tabWebViewLru.filter { id ->
            id != activeId && tabs.firstOrNull { it.id == id }?.webView != null
        }
        val excess = candidates.size - maxInactive
        if (excess <= 0) return
        candidates.take(excess).forEach { id ->
            val tab = tabs.firstOrNull { it.id == id }
            if (tab != null) {
                tab.webView?.destroy()
                tab.webView = null
            }
            tabWebViewLru.remove(id)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            trimInactiveWebViews(maxInactive = 0)
        } else if (level >= TRIM_MEMORY_RUNNING_MODERATE) {
            trimInactiveWebViews(maxInactive = 1)
        }
    }

    override fun onResume() {
        super.onResume()
        openingInternalScreen = false
        remoteStopHandler.removeCallbacks(stopRemoteRunnable)
        toolbarHandler.removeCallbacks(videoPollRunnable)
        toolbarHandler.postDelayed(videoPollRunnable, 800L)
        startClockIfNeeded()
        val appWv = activeInstalledApp?.let { appWebViews[it.url] }
        if (appWv != null) {
            resumeWebView(appWv)
        } else {
            val tab = tabs.getOrNull(activeTabIndex)
            if (tab != null && !tab.isHome) {
                resumeWebView(tab.webView)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!openingInternalScreen && phoneRemoteServer?.isRunning() == true) {
            remoteStopHandler.removeCallbacks(stopRemoteRunnable)
            remoteStopHandler.postDelayed(stopRemoteRunnable, REMOTE_BACKGROUND_TIMEOUT_MS)
        }
    }

    override fun onDestroy() {
        okKeyController?.cancelPending()
        voiceSearchPanel?.cancel()
        hotstarMuteRestoreRunnable?.let { toolbarHandler.removeCallbacks(it) }
        toolbarHandler.removeCallbacks(videoPollRunnable)
        remoteStopHandler.removeCallbacks(stopRemoteRunnable)
        adBlocker.flushBlockedCount()
        stopClock()
        phoneRemoteServer?.stop()
        dismissAppPopupWebView()
        binding.wvOnboarding.destroy()
        appWebViews.values.forEach { it.destroy() }
        appWebViews.clear()
        tabs.forEach { it.webView?.destroy() }
        super.onDestroy()
    }

    companion object {
        private const val MAX_LIVE_INACTIVE_TABS = 2
        private const val REMOTE_BACKGROUND_TIMEOUT_MS = 120_000L
        private val NO_POPUP_HOSTS = setOf("reanime.cz")
    }
}
