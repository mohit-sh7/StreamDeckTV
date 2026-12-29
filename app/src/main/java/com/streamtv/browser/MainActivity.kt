package com.streamtv.browser

import android.Manifest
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
import androidx.recyclerview.widget.LinearLayoutManager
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
import com.streamtv.browser.tv.TvChannelHelper
import com.streamtv.browser.ui.CircleSiteAdapter
import com.streamtv.browser.ui.DesignPreviewAdapter
import com.streamtv.browser.ui.HeroCardAdapter
import com.streamtv.browser.ui.HistoryAdapter
import com.streamtv.browser.ui.InstalledAppAdapter
import com.streamtv.browser.ui.SiteLogoHelper
import com.streamtv.browser.ui.TabsAdapter
import com.streamtv.browser.ui.ThemeManager
import com.streamtv.browser.update.AppUpdater
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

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
    private lateinit var heroCardAdapter: HeroCardAdapter
    private lateinit var circleSiteAdapter: CircleSiteAdapter
    private lateinit var installedAppAdapter: InstalledAppAdapter

    private var featuredBookmark: Bookmark? = null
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
            if (themeManager.currentTheme == ThemeManager.UiTheme.DOT_STYLE &&
                binding.homeContainer.visibility == View.VISIBLE
            ) {
                updateDotClockNow()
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
    private var currentInputMode = SiteProfileManager.InputMode.CURSOR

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
                val updated = storage.addBookmark(title, url)
                circleSiteAdapter.update(updated)
                syncTvChannel()
                Toast.makeText(this, "Bookmarked: $title", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnInstallApp.setOnClickListener {
            installCurrentPageAsApp()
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
            binding.btnInstallApp,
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
            binding.floatingToolbarWrap.translationY = -48f
            binding.floatingToolbarWrap.alpha = 0f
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
        val bookmarks = storage.getBookmarks()
        featuredBookmark = bookmarks.firstOrNull()
        updateHeroSection(featuredBookmark)

        val onBookmarkLongClick: (Bookmark) -> Unit = { bookmark ->
            val options = arrayOf("Open", "Install as app", "Remove")
            AlertDialog.Builder(this, themeManager.dialogThemeRes(themeManager.currentTheme))
                .setTitle(bookmark.title)
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> loadUrlInActiveTab(bookmark.url)
                        1 -> {
                            val updated = storage.addInstalledApp(bookmark.title, bookmark.url, null)
                            refreshInstalledAppsUi(updated)
                            syncTvChannel()
                            Toast.makeText(this, "Installed ${bookmark.title} as app", Toast.LENGTH_SHORT).show()
                        }
                        2 -> {
                            val updated = storage.removeBookmark(bookmark.id)
                            circleSiteAdapter.update(updated)
                            syncTvChannel()
                        }
                    }
                }
                .show()
        }

        installedAppAdapter = InstalledAppAdapter(
            items = storage.getInstalledApps(),
            themeManager = themeManager,
            onClick = { app -> openInstalledApp(app) },
            onLongClick = { app -> showAppModeMenu(app) }
        )
        binding.rvYourApps.apply {
            layoutManager = LinearLayoutManager(this@MainActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = installedAppAdapter
        }
        refreshInstalledAppsUi(storage.getInstalledApps())

        heroCardAdapter = HeroCardAdapter(
            items = curatedTopPicks,
            themeManager = themeManager,
            onClick = { bookmark -> loadUrlInActiveTab(bookmark.url) },
            onFocusChanged = { bookmark ->
                featuredBookmark = bookmark
                updateHeroSection(bookmark)
            },
            onLongClick = { bookmark ->
                loadUrlInActiveTab(bookmark.url)
            }
        )
        circleSiteAdapter = CircleSiteAdapter(
            items = bookmarks,
            themeManager = themeManager,
            onClick = { bookmark -> loadUrlInActiveTab(bookmark.url) },
            onLongClick = onBookmarkLongClick,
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
        binding.rvSidebarSites.apply {
            layoutManager = LinearLayoutManager(this@MainActivity, LinearLayoutManager.VERTICAL, false)
            adapter = circleSiteAdapter
        }

        binding.navForYou.setOnClickListener {
            homeFilterStreaming = false
            heroCardAdapter.update(curatedTopPicks)
            binding.tvSectionTopPicks.text = "Top picks for you"
            updateHomeFilterUi()
        }
        binding.navStreaming.setOnClickListener {
            homeFilterStreaming = true
            val streaming = curatedTopPicks.filter {
                !it.url.contains("spotify")
            }
            heroCardAdapter.update(streaming)
            binding.tvSectionTopPicks.text = "Streaming apps"
            updateHomeFilterUi()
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
        binding.btnHomeQr.setOnClickListener {
            showPhoneRemoteDialog()
        }
        binding.btnHomeTabs.setOnClickListener {
            showTabsDialog()
        }
        binding.btnHomeExt.setOnClickListener {
            showExtensionsDialog()
        }
        binding.btnHomeHistory.setOnClickListener {
            showHistoryDialog()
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
        binding.pillEngineDuckDuckGo.setOnClickListener { selectSearchEngine(ThemeManager.SearchEngine.DUCKDUCKGO) }
        SiteLogoHelper.bindLogo(binding.ivEngineGoogle, ThemeManager.SearchEngine.GOOGLE.homepageUrl)
        SiteLogoHelper.bindLogo(binding.ivEngineYahoo, ThemeManager.SearchEngine.YAHOO.homepageUrl)
        SiteLogoHelper.bindLogo(binding.ivEngineBing, ThemeManager.SearchEngine.BING.homepageUrl)
        SiteLogoHelper.bindLogo(binding.ivEngineDuckDuckGo, ThemeManager.SearchEngine.DUCKDUCKGO.homepageUrl)
        updateSearchEngineUi()
    }

    private fun selectSearchEngine(engine: ThemeManager.SearchEngine) {
        themeManager.currentSearchEngine = engine
        updateSearchEngineUi()
    }

    private fun updateSearchEngineUi() {
        val active = themeManager.currentSearchEngine
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val activeTextColor = when {
            theme == ThemeManager.UiTheme.LIVE_TILES ||
                theme == ThemeManager.UiTheme.SWISS ||
                theme == ThemeManager.UiTheme.PAPER ||
                theme == ThemeManager.UiTheme.GLASS -> Color.WHITE
            theme == ThemeManager.UiTheme.BRUTALIST -> Color.parseColor("#FFE600")
            else -> Color.BLACK
        }

        SiteLogoHelper.bindLogo(binding.ivActiveSearchLogo, active.homepageUrl)
        binding.tvHomeSearchPrompt.text = "Search ${active.label} or type a URL"
        binding.etUrl.hint = "Search ${active.label} or enter URL"

        val pills = listOf(
            ThemeManager.SearchEngine.GOOGLE to Pair(binding.pillEngineGoogle, binding.tvEngineGoogle),
            ThemeManager.SearchEngine.YAHOO to Pair(binding.pillEngineYahoo, binding.tvEngineYahoo),
            ThemeManager.SearchEngine.BING to Pair(binding.pillEngineBing, binding.tvEngineBing),
            ThemeManager.SearchEngine.DUCKDUCKGO to Pair(binding.pillEngineDuckDuckGo, binding.tvEngineDuckDuckGo)
        )
        pills.forEach { (engine, views) ->
            val (pill, label) = views
            val isSelected = engine == active
            pill.background = themeManager.createInteractiveSurfaceDrawable(theme, density, isActive = isSelected)
            pill.alpha = if (isSelected) 1f else 0.85f
            label.setTextColor(if (isSelected) activeTextColor else textPrimary)
            label.typeface = themeManager.typefaceFor(theme)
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
                val updated = storage.addBookmark(title, url)
                circleSiteAdapter.update(updated)
                syncTvChannel()
                Toast.makeText(this, "Added $title", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateHeroSection(bookmark: Bookmark?) {
        // Headline remains "What do you want to watch?" to keep the glass home clean.
    }

    private fun updateHomeFilterUi() {
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val activeTextColor = when {
            theme == ThemeManager.UiTheme.LIVE_TILES ||
                theme == ThemeManager.UiTheme.SWISS ||
                theme == ThemeManager.UiTheme.PAPER ||
                theme == ThemeManager.UiTheme.GLASS -> Color.WHITE
            theme == ThemeManager.UiTheme.BRUTALIST -> Color.parseColor("#FFE600")
            else -> Color.BLACK
        }
        binding.navForYou.background = themeManager.createInteractiveSurfaceDrawable(theme, density, isActive = !homeFilterStreaming)
        binding.navForYou.setTextColor(if (!homeFilterStreaming) activeTextColor else textPrimary)
        binding.navStreaming.background = themeManager.createInteractiveSurfaceDrawable(theme, density, isActive = homeFilterStreaming)
        binding.navStreaming.setTextColor(if (homeFilterStreaming) activeTextColor else textPrimary)
    }

    private fun applyThemeAndWallpaper() {
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val textSecondary = Color.parseColor(theme.textSecondaryHex)
        val typeface = themeManager.typefaceFor(theme)

        binding.homeContainer.background = themeManager.createBackgroundDrawable(theme, density)
        binding.tvBrandWordmark.setTextColor(textPrimary)
        binding.tvBrandWordmark.typeface = typeface
        binding.tvHeroTitle.setTextColor(textPrimary)
        binding.tvHeroTitle.typeface = typeface
        binding.tvHomeSearchPrompt.setTextColor(textSecondary)
        binding.tvHomeSearchPrompt.typeface = typeface
        binding.tvSectionSites.setTextColor(textPrimary)
        binding.tvSectionSites.typeface = typeface
        binding.tvSectionTopPicks.setTextColor(textPrimary)
        binding.tvSectionTopPicks.typeface = typeface
        binding.tvSectionApps.setTextColor(textPrimary)
        binding.tvSectionApps.typeface = typeface
        binding.tvRemoteLegend.setTextColor(textSecondary)
        binding.tvRemoteLegend.typeface = typeface

        listOf(
            binding.navForYou,
            binding.navStreaming,
            binding.navGoogle,
            binding.btnHomeQr,
            binding.btnHomeTabs,
            binding.btnHomeExt,
            binding.btnHomeHistory,
            binding.btnHomeTheme,
            binding.btnHomeTour
        ).forEach { pill ->
            pill.background = themeManager.createInteractiveSurfaceDrawable(theme, density)
            pill.setTextColor(textPrimary)
            pill.typeface = typeface
        }
        updateHomeFilterUi()
        updatePhoneRemoteIndicator()
        binding.searchProviderGroup.background = themeManager.createSurfaceDrawable(theme, density)
        updateSearchEngineUi()

        val isSidebarLayout = themeManager.isSidebarTheme(theme)
        val isDotStyle = theme == ThemeManager.UiTheme.DOT_STYLE
        val isGlass = theme == ThemeManager.UiTheme.GLASS
        val isLiveTiles = theme == ThemeManager.UiTheme.LIVE_TILES
        val isBrutalist = theme == ThemeManager.UiTheme.BRUTALIST
        val isCinemaOrConsole = theme == ThemeManager.UiTheme.CINEMA_ROWS ||
            theme == ThemeManager.UiTheme.CONSOLE
        val useGrid = isLiveTiles || isBrutalist

        // Glass purple aurora hero card
        if (isGlass) {
            binding.homeHeroBlock.background = themeManager.createGlassHeroDrawable(density)
            val padH = (28 * density).toInt()
            val padV = (22 * density).toInt()
            binding.homeHeroBlock.setPadding(padH, padV, padH, padV)
        } else {
            binding.homeHeroBlock.background = null
            binding.homeHeroBlock.setPadding(0, 0, 0, 0)
        }

        // Left sidebar (Soft dark / One-hand soft / Terminal / Swiss) or Clock widget (Dot style)
        if (isSidebarLayout) {
            binding.homeLeftSidebar.visibility = View.VISIBLE
            binding.homeLeftSidebar.background = theme.railHex?.let { railHex ->
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = theme.cornerDp * density
                    setColor(Color.parseColor(railHex))
                }
            }
            val sidePad = (12 * density).toInt()
            binding.homeLeftSidebar.setPadding(sidePad, sidePad, sidePad, sidePad)
            binding.homeClockCard.visibility = View.GONE
            binding.tvSidebarTitle.visibility = View.VISIBLE
            binding.tvSidebarTitle.setTextColor(textPrimary)
            binding.tvSidebarTitle.typeface = typeface
            binding.rvSidebarSites.visibility = View.VISIBLE
            binding.tvSectionSites.visibility = View.GONE
            binding.rvCircleSites.visibility = View.GONE
        } else if (isDotStyle) {
            binding.homeLeftSidebar.visibility = View.VISIBLE
            binding.homeLeftSidebar.background = null
            binding.homeLeftSidebar.setPadding(0, 0, 0, 0)
            binding.homeClockCard.visibility = View.VISIBLE
            binding.homeClockCard.background = themeManager.createSurfaceDrawable(theme, density)
            updateDotClockNow()
            binding.tvClockDate.setTextColor(textSecondary)
            binding.tvClockTime.setTextColor(textPrimary)
            binding.tvClockTime.typeface = android.graphics.Typeface.MONOSPACE
            binding.tvClockStatus.text = if (adBlocker.isEnabled) "● Ad blocking on" else "○ Ad blocking off"
            binding.tvClockStatus.setTextColor(Color.parseColor(theme.accentHex))
            binding.tvSidebarTitle.visibility = View.GONE
            binding.rvSidebarSites.visibility = View.GONE
            binding.tvSectionSites.visibility = View.VISIBLE
            binding.rvCircleSites.visibility = View.VISIBLE
        } else {
            binding.homeLeftSidebar.visibility = View.GONE
            binding.homeLeftSidebar.background = null
            binding.homeLeftSidebar.setPadding(0, 0, 0, 0)
            binding.tvSectionSites.visibility = View.VISIBLE
            binding.rvCircleSites.visibility = View.VISIBLE
        }
        if (isDotStyle && binding.homeContainer.visibility == View.VISIBLE) {
            startDotClockIfNeeded()
        } else {
            stopDotClock()
        }

        // Hero & Search alignment + sizing
        val leftAlignHero = isSidebarLayout || isCinemaOrConsole
        binding.homeHeroBlock.gravity = if (leftAlignHero) Gravity.START else Gravity.CENTER_HORIZONTAL
        binding.tvHeroTitle.gravity = if (leftAlignHero) Gravity.START else Gravity.CENTER
        binding.tvHeroTitle.text = if (isDotStyle) "WHAT DO YOU WANT TO WATCH?" else "What do you want to watch?"

        val searchLp = binding.btnHomeSearch.layoutParams as LinearLayout.LayoutParams
        searchLp.width = if (isSidebarLayout || isDotStyle || isCinemaOrConsole || useGrid) {
            LinearLayout.LayoutParams.MATCH_PARENT
        } else {
            (640 * density).toInt()
        }
        binding.btnHomeSearch.layoutParams = searchLp

        if (isDotStyle) {
            binding.btnHomeSearch.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 30f * density
                setColor(Color.WHITE)
                setStroke((2.5f * density).toInt(), Color.parseColor(theme.accentHex))
            }
            binding.tvHomeSearchPrompt.setTextColor(Color.BLACK)
        } else {
            binding.btnHomeSearch.background = themeManager.createInteractiveSurfaceDrawable(theme, density)
            binding.tvHomeSearchPrompt.setTextColor(textSecondary)
        }

        // Single 7-col row for 6 default bookmarks + Add site (6-col fallback if >6); 4-col Top picks on Live tiles
        val bookmarkSpan = if (storage.getBookmarks().size <= 6) 7 else 6
        binding.rvCircleSites.layoutManager = GridLayoutManager(this, bookmarkSpan)
        binding.rvTopPicks.layoutManager = when {
            isLiveTiles -> GridLayoutManager(this, 4)
            isBrutalist -> GridLayoutManager(this, 3)
            else -> LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        }
        heroCardAdapter.notifyDataSetChanged()
        circleSiteAdapter.notifyDataSetChanged()
        installedAppAdapter.notifyDataSetChanged()

        // Style floating toolbar to match exact per-theme tokens
        binding.topToolbar.background = themeManager.toolbarBackgroundDrawable(theme, density)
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

    private fun themedDialogBuilder(): AlertDialog.Builder {
        return AlertDialog.Builder(this, themeManager.dialogThemeRes(themeManager.currentTheme))
    }

    private fun updateDotClockNow() {
        val now = Date()
        binding.tvClockDate.text = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(now)
        val pattern = if (themeManager.currentTheme == ThemeManager.UiTheme.DOT_STYLE) "HH\nmm" else "HH:mm"
        binding.tvClockTime.text = SimpleDateFormat(pattern, Locale.getDefault()).format(now)
    }

    private fun focusFirstHomeItemIfIdle() {
        if (binding.homeContainer.visibility == View.VISIBLE &&
            binding.designPickerOverlay.visibility != View.VISIBLE &&
            binding.tabsHistoryOverlay.visibility != View.VISIBLE &&
            binding.onboardingOverlay.visibility != View.VISIBLE &&
            binding.readerOverlay.visibility != View.VISIBLE &&
            binding.webErrorOverlay.visibility != View.VISIBLE
        ) {
            binding.btnHomeSearch.post {
                if (binding.homeContainer.visibility == View.VISIBLE && currentFocus == null) {
                    binding.btnHomeSearch.requestFocus()
                }
            }
        }
    }

    private var okHintShows = 0
    private var okKeyController: DoublePressFullscreenHelper.OkKeyController? = null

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
            closeOverlayAndRestoreFocus(binding.readerOverlay)
        }
    }

    private fun startDotClockIfNeeded() {
        clockHandler.removeCallbacks(clockRunnable)
        if (themeManager.currentTheme == ThemeManager.UiTheme.DOT_STYLE &&
            binding.homeContainer.visibility == View.VISIBLE
        ) {
            updateDotClockNow()
            val delayMs = 60_000L - (System.currentTimeMillis() % 60_000L)
            clockHandler.postDelayed(clockRunnable, delayMs.coerceAtLeast(1_000L))
        }
    }

    private fun stopDotClock() {
        clockHandler.removeCallbacks(clockRunnable)
    }

    private fun captureFocusBeforeOverlay() {
        if (binding.designPickerOverlay.visibility != View.VISIBLE &&
            binding.tabsHistoryOverlay.visibility != View.VISIBLE &&
            binding.onboardingOverlay.visibility != View.VISIBLE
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
        } else {
            binding.btnHomeSearch.requestFocus()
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
        val presets = ThemeManager.WallpaperPreset.values()
        val labels = presets.map {
            val mark = if (it == themeManager.currentWallpaper) "● " else ""
            "$mark${it.label}"
        }.toTypedArray()

        AlertDialog.Builder(this, themeManager.dialogThemeRes(themeManager.currentTheme))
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
        val updated = storage.addInstalledApp(title, url, iconUrl)
        refreshInstalledAppsUi(updated)
        syncTvChannel()
        Toast.makeText(this, "Installed \"$title\" as an app", Toast.LENGTH_SHORT).show()
    }

    private fun refreshInstalledAppsUi(apps: List<InstalledApp>) {
        installedAppAdapter.update(apps)
        val vis = if (apps.isEmpty()) View.GONE else View.VISIBLE
        binding.tvSectionApps.visibility = vis
        binding.rvYourApps.visibility = vis
    }

    private fun openInstalledApp(app: InstalledApp) {
        pauseActiveWebMedia()
        hideWebErrorScreen()
        stopDotClock()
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
            binding.homeContainer.visibility = View.VISIBLE
            startDotClockIfNeeded()
            binding.cursorLayout.invalidate()
            binding.btnHomeSearch.requestFocus()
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
                        val updated = storage.removeInstalledApp(app.id)
                        refreshInstalledAppsUi(updated)
                        syncTvChannel()
                        Toast.makeText(this, "Uninstalled ${app.title}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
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
            binding.homeContainer.visibility = View.VISIBLE
            startDotClockIfNeeded()
            binding.etUrl.setText("")
            binding.progressBar.visibility = View.GONE
            toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
            binding.floatingToolbarWrap.visibility = View.GONE
        } else {
            stopDotClock()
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
        hideWebErrorScreen()
        val tab = activeTab()
        pauseWebView(tab.webView)
        tab.isHome = true
        tab.title = "Home"
        binding.homeContainer.visibility = View.VISIBLE
        startDotClockIfNeeded()
        binding.webViewContainer.removeAllViews()
        binding.etUrl.setText("")
        binding.progressBar.visibility = View.GONE
        toolbarHandler.removeCallbacks(autoHideToolbarRunnable)
        binding.floatingToolbarWrap.visibility = View.GONE
        binding.cursorLayout.invalidate()
        saveTabsState()
        focusFirstHomeItemIfIdle()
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
        hideWebErrorScreen()
        stopDotClock()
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
                    if (tab == activeTab()) {
                        runOnUiThread { refreshNativeStreamButton() }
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
                                .show()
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
                if (adBlocker.isEnabled && !isUserGesture) {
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
        val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
        val host = try { Uri.parse(url).host ?: url } catch (_: Exception) { url }
        themedDialogBuilder()
            .setTitle("Download file?")
            .setMessage("$fileName\nFrom: $host")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Download") { _, _ ->
                startDownloadNow(url, userAgent, contentDisposition, mimeType, fileName)
            }
            .show()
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
                stateProvider = { buildPhoneRemoteStateJson() }
            )
        }
        val remoteUrl = phoneRemoteServer?.start()
        if (remoteUrl == null) {
            updatePhoneRemoteIndicator()
            Toast.makeText(this, "Connect TV to Wi-Fi/LAN to use Phone Remote", Toast.LENGTH_LONG).show()
            return
        }
        updatePhoneRemoteIndicator()

        val qrBitmap = phoneRemoteServer!!.generateQrBitmap(remoteUrl)
        val density = resources.displayMetrics.density
        val qrSizePx = (240 * density).toInt()
        val qrPadPx = (18 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * density).toInt(), (20 * density).toInt(), (24 * density).toInt(), (14 * density).toInt())
        }
        val qrFrame = LinearLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            setPadding(qrPadPx, qrPadPx, qrPadPx, qrPadPx)
        }
        val iv = ImageView(this).apply {
            setImageBitmap(qrBitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(qrSizePx, qrSizePx)
        }
        qrFrame.addView(iv)
        val tv = TextView(this).apply {
            text = "Scan QR or open on your phone:\n$remoteUrl"
            gravity = Gravity.CENTER
            textSize = 15f
            setPadding(0, (16 * density).toInt(), 0, 0)
        }
        container.addView(qrFrame)
        container.addView(tv)

        AlertDialog.Builder(this, themeManager.dialogThemeRes(themeManager.currentTheme))
            .setTitle("Phone-to-TV Remote Keyboard")
            .setView(container)
            .setPositiveButton("Keep Running") { _, _ ->
                updatePhoneRemoteIndicator()
            }
            .setNegativeButton("Stop Server") { _, _ ->
                phoneRemoteServer?.stop()
                updatePhoneRemoteIndicator()
            }
            .show()
    }

    private fun updatePhoneRemoteIndicator() {
        val running = phoneRemoteServer?.isRunning() == true
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val activeTextColor = when {
            theme == ThemeManager.UiTheme.LIVE_TILES ||
                theme == ThemeManager.UiTheme.SWISS ||
                theme == ThemeManager.UiTheme.PAPER ||
                theme == ThemeManager.UiTheme.GLASS -> Color.WHITE
            theme == ThemeManager.UiTheme.BRUTALIST -> Color.parseColor("#FFE600")
            else -> Color.BLACK
        }
        binding.btnHomeQr.text = if (running) "QR • ON" else "QR"
        binding.btnHomeQr.background = themeManager.createInteractiveSurfaceDrawable(theme, density, isActive = running)
        binding.btnHomeQr.setTextColor(if (running) activeTextColor else textPrimary)
        binding.btnPhoneRemote.alpha = if (running) 1f else 0.85f
        binding.btnPhoneRemote.contentDescription = if (running) "Phone Remote (Running)" else "Phone Remote"
    }

    private fun handlePhoneRemoteKey(keyName: String) {
        val code = RemoteKeyMapper.keyCode(keyName) ?: return
        if (code == KeyEvent.KEYCODE_BACK) {
            handleBackPress()
            return
        }
        if (binding.tabsHistoryOverlay.visibility != View.VISIBLE &&
            binding.designPickerOverlay.visibility != View.VISIBLE &&
            binding.onboardingOverlay.visibility != View.VISIBLE &&
            binding.webErrorOverlay.visibility != View.VISIBLE &&
            binding.floatingToolbarWrap.visibility != View.VISIBLE &&
            binding.cursorLayout.nudgeFromRemote(code)
        ) {
            return
        }
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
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
            }
            "zoom" -> adjustCurrentSiteZoom(value)
            "cycle_input" -> {
                currentInputMode = when (currentInputMode) {
                    SiteProfileManager.InputMode.CURSOR -> SiteProfileManager.InputMode.SPATIAL_DPAD
                    SiteProfileManager.InputMode.SPATIAL_DPAD -> SiteProfileManager.InputMode.NATIVE_DPAD
                    SiteProfileManager.InputMode.NATIVE_DPAD -> SiteProfileManager.InputMode.CURSOR
                }
                applyInputMode(currentInputMode)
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
            put("zoom", storage.getSiteZoom(host))
            put("theme", org.json.JSONObject().apply {
                put("id", theme.id)
                put("bg", theme.bgHex)
                put("surface", if (theme.surfaceHex.length == 9) "#2A" + theme.surfaceHex.substring(3) else theme.surfaceHex)
                put("border", theme.borderHex)
                put("accent", theme.accentHex)
                put("text", theme.textPrimaryHex)
                put("text2", theme.textSecondaryHex)
                put("corner", theme.cornerDp.toInt())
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
                    .show()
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
                .show()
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
            onBadgeChanged = { refreshAdBlockBadge() }
        ).show()
    }

    private fun showExtensionsDialog() {
        val theme = themeManager.currentTheme
        val density = resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val typeface = themeManager.typefaceFor(theme)

        val dialogView = layoutInflater.inflate(R.layout.dialog_extensions, null)
        dialogView.background = themeManager.createBackgroundDrawable(theme, density)
        val container = dialogView.findViewById<LinearLayout>(R.id.extensionsListContainer)
        val btnAdd = dialogView.findViewById<TextView>(R.id.btnAddExtension)
        btnAdd.background = themeManager.createInteractiveSurfaceDrawable(theme, density)
        btnAdd.setTextColor(textPrimary)
        btnAdd.typeface = typeface

        val dialog = themedDialogBuilder()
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
                    setTextColor(textPrimary)
                    this.typeface = typeface
                    textSize = 14f
                    setPadding(24, 18, 24, 18)
                    background = themeManager.createInteractiveSurfaceDrawable(theme, density, isActive = ext.enabled)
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
            .show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (binding.floatingToolbarWrap.visibility == View.VISIBLE && !activeTab().isHome) {
            scheduleToolbarAutoHide()
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && backLongPressConsumed) {
            backLongPressConsumed = false
            return true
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
            if ((event.keyCode == KeyEvent.KEYCODE_SLASH && !isEditingText) ||
                (isCtrl && event.keyCode == KeyEvent.KEYCODE_L)
            ) {
                showFloatingToolbar(focusSearch = true)
                binding.etUrl.selectAll()
                return true
            }
            if (!isEditingText && !isCtrl && event.keyCode == KeyEvent.KEYCODE_R) {
                openTvReaderMode()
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

        // Only route D-pad to active web mode when WebView itself has focus
        val currentFocusView = currentFocus
        val appWv = activeInstalledApp?.let { appWebViews[it.url] }
        val tab = tabs.getOrNull(activeTabIndex)
        val activeWv = appWv ?: if (tab != null && !tab.isHome) tab.webView else null
        if (activeWv != null && currentFocusView == activeWv) {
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
                        (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) &&
                        event.repeatCount == 0
                    ) {
                        DoublePressFullscreenHelper.detectPlayingVideo(wv) { playing ->
                            if (playing) {
                                if (okHintShows < DoublePressFullscreenHelper.MAX_HINT_SHOWS) {
                                    okHintShows++
                                    Toast.makeText(this, DoublePressFullscreenHelper.HINT_MESSAGE, Toast.LENGTH_SHORT).show()
                                }
                                val keyCode = event.keyCode
                                val ctrl = okKeyController ?: DoublePressFullscreenHelper.OkKeyController(
                                    onSingleOk = {
                                        binding.cursorLayout.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                                    },
                                    onDoubleOkFullscreen = {
                                        currentVisibleWebView()?.let { DoublePressFullscreenHelper.toggleFullscreen(it) }
                                    }
                                ).also { okKeyController = it }
                                ctrl.handleOkDown(event.repeatCount, isVideoPlaying = true)
                            } else {
                                binding.cursorLayout.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, event.keyCode))
                            }
                        }
                        return true
                    }
                    if (binding.cursorLayout.handleKeyEvent(event)) return true
                }
                SiteProfileManager.InputMode.SPATIAL_DPAD -> {
                    if (wv != null && event.action == KeyEvent.ACTION_DOWN) {
                        if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) {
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
                            return true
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
        val dialog = themedDialogBuilder()
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Stay", null)
            .setPositiveButton("Leave") { _, _ -> onLeave() }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
        }
        dialog.show()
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

    private fun handleBackPress() {
        // 1. Close open dialog/overlay/toolbar or fullscreen video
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
        if (customVideoView != null) {
            activeCustomViewChromeClient?.onHideCustomView()
            return
        }
        if (binding.floatingToolbarWrap.visibility == View.VISIBLE) {
            hideFloatingToolbar()
            return
        }

        // 2. Close page popup
        val app = activeInstalledApp
        if (app != null) {
            val popup = appPopupWebView
            if (popup != null) {
                if (!goBackSkippingRedirectLoop(popup)) {
                    dismissAppPopupWebView()
                }
                return
            }
            // 3. Go back one page (skipping redirect loops)
            val wv = appWebViews[app.url]
            if (wv != null && goBackSkippingRedirectLoop(wv)) {
                return
            }
            // 4. Ask to leave installed app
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
        // 4. Ask to leave StreamDeckTV
        showExitConfirmDialog(
            title = "Do you want to leave?",
            message = "Exit StreamDeckTV?",
            onLeave = { finish() }
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBackPress()
    }

    override fun onPause() {
        super.onPause()
        stopDotClock()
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
        startDotClockIfNeeded()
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
        remoteStopHandler.removeCallbacks(stopRemoteRunnable)
        stopDotClock()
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
    }
}
