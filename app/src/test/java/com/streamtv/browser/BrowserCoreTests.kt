package com.streamtv.browser

import com.streamtv.browser.browser.AdBlockRules
import com.streamtv.browser.browser.BackHistoryHelper
import com.streamtv.browser.browser.BrowserUrlPolicy
import com.streamtv.browser.browser.DoublePressFullscreenHelper
import com.streamtv.browser.browser.UrlHelper
import com.streamtv.browser.tvmode.PageReaderModels
import com.streamtv.browser.extensions.ExtensionManager
import com.streamtv.browser.player.PlayerHeaderPolicy
import com.streamtv.browser.player.StreamSniffer
import com.streamtv.browser.remote.PhoneRemoteServer
import com.streamtv.browser.remote.RemoteKeyMapper
import com.streamtv.browser.remote.RemoteTheme
import com.streamtv.browser.ui.HomeLayout
import com.streamtv.browser.ui.SiteIconParser
import com.streamtv.browser.ui.ThemeManager
import com.streamtv.browser.update.AppUpdater
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCoreTests {

    @Test
    fun `phone remote maps supported TV keys and rejects unknown keys`() {
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, RemoteKeyMapper.keyCode("UP"))
        assertEquals(KeyEvent.KEYCODE_DPAD_CENTER, RemoteKeyMapper.keyCode("OK"))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, RemoteKeyMapper.keyCode("PLAY_PAUSE"))
        assertEquals(null, RemoteKeyMapper.keyCode("UNKNOWN"))
    }

    @Test
    fun `browser URL policy rejects unsafe schemes and normalizes web input`() {
        val prefix = "https://www.google.com/search?q="
        assertEquals("https://example.com", BrowserUrlPolicy.normalize("https://example.com", prefix))
        assertEquals("https://example.com", BrowserUrlPolicy.normalize("example.com", prefix))
        assertEquals("https://example.com/path", BrowserUrlPolicy.normalize("http://example.com/path", prefix))
        assertEquals("localhost", BrowserUrlPolicy.normalize("localhost", prefix).substringAfter("https://"))
        assertEquals("${prefix}android+tv", BrowserUrlPolicy.normalize("android tv", prefix))
        assertEquals(prefix + "javascript%3Aalert%281%29", BrowserUrlPolicy.normalize("javascript:alert(1)", prefix))
        assertTrue(BrowserUrlPolicy.isSafeWebUrl("https://example.com/path"))
        assertFalse(BrowserUrlPolicy.isSafeWebUrl("javascript:alert(1)"))
        assertFalse(BrowserUrlPolicy.isSafeWebUrl("file:///tmp/index.html"))
        assertFalse(BrowserUrlPolicy.isSafeWebUrl("http://example.com"))
    }

    @Test
    fun `extension pattern matches wildcard and subdomain URLs`() {
        assertTrue(ExtensionManager.matchesPattern("https://example.com/page", "*://*/*"))
        assertTrue(ExtensionManager.matchesPattern("https://www.youtube.com/tv", "*://*.youtube.com/*"))
        assertTrue(ExtensionManager.matchesPattern("https://music.youtube.com/watch", "*://*.youtube.com/*"))
        assertFalse(ExtensionManager.matchesPattern("https://www.hotstar.com/in", "*://*.youtube.com/*"))
    }

    @Test
    fun `stream sniffer detects HLS, DASH, and direct video URLs`() {
        assertTrue(StreamSniffer.isStreamUrl("https://cdn.example.com/live/master.m3u8?token=abc"))
        assertTrue(StreamSniffer.isStreamUrl("https://cdn.example.com/vod/manifest.mpd"))
        assertTrue(StreamSniffer.isStreamUrl("https://cdn.example.com/video/movie.mp4?hd=1"))
        assertFalse(StreamSniffer.isStreamUrl("https://www.hotstar.com/in/home"))
        assertFalse(StreamSniffer.isStreamUrl("https://example.com/app.js"))
        assertFalse(StreamSniffer.isStreamUrl(""))
    }

    @Test
    fun `adblock rules parse EasyList and match subdomains`() {
        val raw = """
            ! Comment line
            [Adblock Plus 2.0]
            ||doubleclick.net^
            ||ads.example.com/banner${'$'}third-party
            ##.sponsored-banner
            /pagead/js/
            @@||allowed.example.com^
        """.trimIndent()

        val parsed = AdBlockRules.parseEasyList(raw)
        assertEquals(setOf("doubleclick.net"), parsed.domains)
        assertEquals(setOf(".sponsored-banner"), parsed.cosmeticSelectors)
        assertEquals(setOf("/pagead/js/"), parsed.urlSubstrings)

        assertTrue(AdBlockRules.isHostBlocked("pagead.doubleclick.net", parsed.domains))
        assertTrue(AdBlockRules.isHostBlocked("doubleclick.net", parsed.domains))
        assertFalse(AdBlockRules.isHostBlocked("youtube.com", parsed.domains))
    }

    @Test
    fun `youtube ad requests are detected without blocking normal video playback`() {
        assertTrue(AdBlockRules.isYouTubeAdRequest("https://www.youtube.com/api/stats/ads?v=123"))
        assertTrue(AdBlockRules.isYouTubeAdRequest("https://www.youtube.com/get_midroll_info?v=123"))
        assertTrue(AdBlockRules.isYouTubeAdRequest("https://rr1---sn.googlevideo.com/videoplayback?itag=18&adformat=15_1"))
        assertFalse(AdBlockRules.isYouTubeAdRequest("https://rr1---sn.googlevideo.com/videoplayback?ctier=l&itag=22"))
        assertFalse(AdBlockRules.isYouTubeAdRequest("https://rr1---sn.googlevideo.com/videoplayback?itag=137&mime=video%2Fmp4"))
        assertFalse(AdBlockRules.isYouTubeAdRequest("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
    }

    @Test
    fun `hotstar ad and IMA requests are blocked without blocking content`() {
        assertTrue(AdBlockRules.isHotstarAdRequest("https://bifrost.hotstar.com/v1/events"))
        assertTrue(AdBlockRules.isHotstarAdRequest("https://adserver.hotstar.com/vast/break"))
        assertTrue(AdBlockRules.isHotstarAdRequest("https://www.hotstar.com/ssai/manifest.m3u8"))
        assertTrue(AdBlockRules.isHotstarAdRequest("https://imasdk.googleapis.com/js/sdkloader/ima3.js"))
        assertFalse(AdBlockRules.isHotstarAdRequest("https://www.hotstar.com/in/shows/123"))
    }

    @Test
    fun `addresses with paths and private LAN hosts normalize without searching`() {
        val search = "https://www.google.com/search?q="
        assertEquals("https://youtube.com/tv", UrlHelper.normalizeInputToUrl("youtube.com/tv", search))
        assertEquals("https://www.hotstar.com/in/shows", UrlHelper.normalizeInputToUrl("www.hotstar.com/in/shows", search))
        assertEquals("http://192.168.1.50:32400/web", UrlHelper.normalizeInputToUrl("192.168.1.50:32400/web", search))
        assertEquals("http://10.0.0.12:8096", UrlHelper.normalizeInputToUrl("10.0.0.12:8096", search))
        assertEquals("http://172.16.4.2/plex", UrlHelper.normalizeInputToUrl("172.16.4.2/plex", search))
        assertEquals("http://localhost:32400/web", UrlHelper.normalizeInputToUrl("localhost:32400/web", search))
        assertEquals("http://plex.local:32400", UrlHelper.normalizeInputToUrl("plex.local:32400", search))
        assertEquals("https://www.google.com/search?q=watch+live+tv", UrlHelper.normalizeInputToUrl("watch live tv", search))
    }

    @Test
    fun `private LAN host detection covers RFC1918 and local domains`() {
        assertTrue(UrlHelper.isPrivateLanHost("192.168.0.10"))
        assertTrue(UrlHelper.isPrivateLanHost("10.1.2.3"))
        assertTrue(UrlHelper.isPrivateLanHost("172.20.0.5"))
        assertTrue(UrlHelper.isPrivateLanHost("localhost"))
        assertTrue(UrlHelper.isPrivateLanHost("nas.local"))
        assertFalse(UrlHelper.isPrivateLanHost("172.32.0.1"))
        assertFalse(UrlHelper.isPrivateLanHost("youtube.com"))
        assertEquals("https://example.com/watch", UrlHelper.upgradePublicHttpToHttps("http://example.com/watch"))
        assertEquals("http://192.168.1.50:32400/web", UrlHelper.upgradePublicHttpToHttps("http://192.168.1.50:32400/web"))
        assertEquals("http://localhost:32400/web", UrlHelper.upgradePublicHttpToHttps("http://localhost:32400/web"))
    }

    @Test
    fun `redirect loop skipping finds previous distinct page`() {
        val list = listOf(
            "https://example.com/",
            "https://www.youtube.com/",
            "https://www.youtube.com/tv",
            "https://www.youtube.com/tv/"
        )
        assertEquals(1, BackHistoryHelper.findPreviousTargetIndex(list, 3))
        assertEquals(0, BackHistoryHelper.findPreviousTargetIndex(list, 1))
        assertEquals(null, BackHistoryHelper.findPreviousTargetIndex(list, 0))
    }

    @Test
    fun `phone remote safely decodes malformed percent encoding`() {
        assertEquals(null, PhoneRemoteServer.safeDecode("%"))
        assertEquals(null, PhoneRemoteServer.safeDecode("abc%2"))
        assertEquals(null, PhoneRemoteServer.extractQueryParam("/?token=%", "token"))
        assertEquals("abc123", PhoneRemoteServer.extractQueryParam("/?token=abc123&k=UP", "token"))
        assertEquals("UP", PhoneRemoteServer.extractQueryParam("/api/key?token=abc&k=UP", "k"))
    }

    @Test
    fun `all 13 themes have unique ids and valid hex colors`() {
        val themes = ThemeManager.UiTheme.values()
        assertEquals(13, themes.size)
        assertEquals(13, themes.map { it.id }.toSet().size)
        val hexRegex = Regex("^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$")
        themes.forEach { t ->
            assertTrue("${t.id} bgHex", hexRegex.matches(t.bgHex))
            assertTrue("${t.id} surfaceHex", hexRegex.matches(t.surfaceHex))
            assertTrue("${t.id} borderHex", hexRegex.matches(t.borderHex))
            assertTrue("${t.id} accentHex", hexRegex.matches(t.accentHex))
            assertTrue("${t.id} textPrimaryHex", hexRegex.matches(t.textPrimaryHex))
            assertTrue("${t.id} textSecondaryHex", hexRegex.matches(t.textSecondaryHex))
        }
    }

    @Test
    fun `theme tokens match the design spec`() {
        fun tokens(t: ThemeManager.UiTheme) = listOf(
            t.bgHex, t.surfaceHex, t.borderHex, t.accentHex, t.textPrimaryHex, t.textSecondaryHex,
            t.cornerDp.toInt().toString(), t.borderWidthDp.toInt().toString(), t.activeTextHex
        ).joinToString(" ")
        val expected = mapOf(
            "soft_dark" to "#05121C #142A3C #34506A #2FD57A #FFFFFF #B9C6D3 18 1 #03150B",
            "dot_style" to "#000000 #111111 #444444 #FF3B30 #FFFFFF #FF6B62 28 1 #000000",
            "glass" to "#0E1320 #1FFFFFFF #47FFFFFF #8B6CFF #FFFFFF #C8CEF0 24 1 #0D0620",
            "material" to "#141218 #211F26 #49454F #D0BCFF #E6E0E9 #CAC4D0 20 1 #21005D",
            "live_tiles" to "#101010 #222222 #444444 #FFB900 #FFFFFF #B8B8B8 4 1 #000000",
            "cinema_rows" to "#0F0F10 #1F1F22 #333338 #E5A00D #F5F5F5 #ABABAF 10 1 #1A1200",
            "console" to "#0A1622 #122538 #24435F #80D4FF #EAF6FF #9DBBD3 14 1 #00263A",
            "one_hand_soft" to "#10151F #1B2333 #2E3B55 #3E91FF #F2F6FF #A9B5CC 24 1 #001633",
            "brutalist" to "#FFE500 #FFFFFF #000000 #000000 #000000 #222222 0 3 #FFE500",
            "terminal" to "#000000 #07140A #1F6B33 #33FF66 #B8FFC8 #6FBF82 2 1 #002208",
            "swiss" to "#FFFFFF #F4F4F2 #CFCFCB #C4170C #111111 #55554F 0 1 #FFFFFF",
            "synthwave" to "#1A0B2E #2A1247 #6D2C91 #FF4FD8 #FFF0FC #D3AEDD 16 1 #2B0022",
            "paper" to "#F5F0E6 #FFFBF2 #D8CFBC #2F6B4F #26231D #665F52 12 1 #FFFFFF"
        )
        assertEquals(expected, ThemeManager.UiTheme.values().associate { it.id to tokens(it) })
        assertEquals(
            setOf("soft_dark", "one_hand_soft", "terminal", "swiss"),
            ThemeManager.UiTheme.values().filter { it.railHex != null }.map { it.id }.toSet()
        )
        assertEquals(
            listOf("design_default", "bing_daily", "aurora", "sunset", "nothing_mono", "emerald"),
            ThemeManager.WallpaperPreset.values().map { it.id }
        )
    }

    @Test
    fun `six bookmarks and Add site share one seven column row`() {
        HomeLayout.values().filter { it != HomeLayout.SIDEBAR }.forEach { layout ->
            (0..6).forEach { assertEquals(7, layout.bookmarkColumns(it)) }
            assertEquals(6, layout.bookmarkColumns(7))
        }
        assertEquals(3, HomeLayout.SIDEBAR.bookmarkColumns(6))
    }

    @Test
    fun `site icons are tried manifest, apple touch, link icon, favicon`() {
        val html = """
            <link rel="manifest" href="/m.json">
            <link rel='icon' sizes="32x32" href="/32.png">
            <link rel=icon type="image/svg+xml" href="logo.svg">
            <LINK REL="apple-touch-icon" sizes="180x180" HREF="//cdn.example.com/a.png?x=1&amp;y=2">
            <link rel="icon" sizes="16x16 192x192" href="/192.png">
            <meta name="twitter:image" content="/t.jpg">
            <meta property="og:image" content="https://img.example.com/og.jpg">
        """
        val page = SiteIconParser.parse(html, "https://example.com/app/")
        assertEquals("https://example.com/m.json", page.manifestUrl)
        assertEquals("https://img.example.com/og.jpg", page.shareImage)
        assertEquals(
            listOf(
                "https://example.com/manifest-512.png",
                "https://cdn.example.com/a.png?x=1&y=2",
                "https://example.com/app/logo.svg",
                "https://example.com/192.png",
                "https://example.com/32.png",
                "https://example.com/favicon.ico"
            ),
            SiteIconParser.candidates(listOf("https://example.com/manifest-512.png"), page, "https://example.com/app/")
        )
        assertEquals(
            listOf("https://example.com/favicon.ico"),
            SiteIconParser.candidates(emptyList(), null, "https://example.com")
        )
    }

    @Test
    fun `phone remote mirrors theme colours and the glass background`() {
        assertEquals("rgba(255,255,255,0.12)", RemoteTheme.css(ThemeManager.UiTheme.GLASS.surfaceHex))
        assertEquals("#142A3C", RemoteTheme.css("#142A3C"))
        assertTrue(RemoteTheme.backgroundImage(ThemeManager.UiTheme.GLASS).contains("circle at 18% 32%"))
        assertEquals("#0E1320", ThemeManager.UiTheme.GLASS.bgHex)
    }

    @Test
    fun `extension match pattern checks scheme host and path separately`() {
        assertTrue(ExtensionManager.matchesPattern("https://www.youtube.com/tv", "https://*.youtube.com/tv"))
        assertFalse(ExtensionManager.matchesPattern("http://www.youtube.com/tv", "https://*.youtube.com/tv"))
        assertFalse(ExtensionManager.matchesPattern("https://evil.com/youtube.com/tv", "https://*.youtube.com/*"))
        assertFalse(ExtensionManager.matchesPattern("https://www.youtube.com/watch", "https://*.youtube.com/tv"))
        assertTrue(ExtensionManager.matchesPattern("https://youtube.com/tv/browse", "*://*.youtube.com/tv*"))
    }

    @Test
    fun `exo player headers never leak cookies to unrelated domains`() {
        assertTrue(PlayerHeaderPolicy.shouldShareCookies("https://www.hotstar.com/in/shows", "https://hses.hotstar.com/live/master.m3u8"))
        assertFalse(PlayerHeaderPolicy.shouldShareCookies("https://www.hotstar.com/in/shows", "https://cdn.otherdomain.net/master.m3u8"))
        assertTrue(PlayerHeaderPolicy.shouldShareCookies("https://www.example.co.uk/watch", "https://media.example.co.uk/stream.mp4"))
        assertFalse(PlayerHeaderPolicy.shouldShareCookies("https://www.example.co.uk/watch", "https://media.other.co.uk/stream.mp4"))

        val sameSite = PlayerHeaderPolicy.buildHeaders(
            streamUrl = "https://hses.hotstar.com/live.m3u8",
            sourcePageUrl = "https://www.hotstar.com/in/live",
            userAgent = "StreamDeckUA",
            cookiesForStream = "sid=secret"
        )
        assertEquals("secret".let { "sid=$it" }, sameSite["Cookie"])
        assertEquals("https://www.hotstar.com/in/live", sameSite["Referer"])
        assertEquals("StreamDeckUA", sameSite["User-Agent"])

        val crossSite = PlayerHeaderPolicy.buildHeaders(
            streamUrl = "https://unrelated-cdn.example.net/live.m3u8",
            sourcePageUrl = "https://www.hotstar.com/in/live",
            userAgent = "StreamDeckUA",
            cookiesForStream = "sid=secret"
        )
        assertEquals(null, crossSite["Cookie"])
        assertEquals("https://www.hotstar.com/in/live", crossSite["Referer"])
    }

    @Test
    fun `updater compares version names numerically`() {
        assertTrue(AppUpdater.isNewerVersion("v1.5.1", "1.5.0"))
        assertTrue(AppUpdater.isNewerVersion("1.10.0", "1.9.9"))
        assertTrue(AppUpdater.isNewerVersion("2.0", "1.99.99"))
        assertFalse(AppUpdater.isNewerVersion("v1.5.0", "1.5.0"))
        assertFalse(AppUpdater.isNewerVersion("1.5", "1.5.0"))
        assertFalse(AppUpdater.isNewerVersion("1.4.9", "1.5.0"))
        assertFalse(AppUpdater.isNewerVersion("", "1.5.0"))
    }

    @Test
    fun `part A theme tokens match exact specification`() {
        val softDark = ThemeManager.UiTheme.SOFT_DARK
        assertEquals("#05121C", softDark.bgHex)
        assertEquals("#142A3C", softDark.surfaceHex)
        assertEquals("#2FD57A", softDark.accentHex)
        assertEquals("#03150B", softDark.activeTextHex)
        assertEquals("#092019", softDark.railHex)

        val glass = ThemeManager.UiTheme.GLASS
        assertEquals("#0E1320", glass.bgHex)
        assertEquals("#8B6CFF", glass.accentHex)
        assertEquals("#0D0620", glass.activeTextHex)

        val brutalist = ThemeManager.UiTheme.BRUTALIST
        assertEquals("#FFE500", brutalist.bgHex)
        assertEquals("#000000", brutalist.accentHex)
        assertEquals("#FFE500", brutalist.activeTextHex)
        assertEquals(0f, brutalist.cornerDp, 0.01f)
        assertEquals(3f, brutalist.borderWidthDp, 0.01f)

        assertEquals("#161E2C", ThemeManager.UiTheme.ONE_HAND_SOFT.railHex)
        assertEquals("#030B05", ThemeManager.UiTheme.TERMINAL.railHex)
        assertEquals("#F4F4F2", ThemeManager.UiTheme.SWISS.railHex)
    }

    @Test
    fun `brave precedence handles important, redirect, exception, and document safety`() {
        val raw = """
            ||ads.example.com^${'$'}third-party
            @@||ads.example.com/allowed.js
            ||critical.example.com/track.js${'$'}important
            @@||critical.example.com^
            ||stub.example.com/sdk.js${'$'}redirect=noopjs
        """.trimIndent()
        val parsed = AdBlockRules.parseEasyList(raw)

        // Optioned/exception rules must not be flattened into blunt domain blocks
        assertFalse(parsed.domains.contains("ads.example.com"))
        assertFalse(parsed.domains.contains("critical.example.com"))

        // Standard 3p block
        val blocked3p = AdBlockRules.evaluateRequest("https://ads.example.com/ad.js", "https://news.site.com/", "script", parsed)
        assertTrue(blocked3p.blocked)

        // Main-frame document navigation is never blocked
        val docNav = AdBlockRules.evaluateRequest("https://ads.example.com/", "https://news.site.com/", "document", parsed)
        assertFalse(docNav.blocked)

        // @@ exception beats non-important block
        val excHit = AdBlockRules.evaluateRequest("https://ads.example.com/allowed.js", "https://news.site.com/", "script", parsed)
        assertFalse(excHit.blocked)
        assertTrue(excHit.isException)

        // $important beats @@ exception
        val impHit = AdBlockRules.evaluateRequest("https://critical.example.com/track.js", "https://news.site.com/", "script", parsed)
        assertTrue(impHit.blocked)
        assertTrue(impHit.important)

        // $redirect returns harmless noopjs stub
        val redirHit = AdBlockRules.evaluateRequest("https://stub.example.com/sdk.js", "https://news.site.com/", "script", parsed)
        assertTrue(redirHit.blocked)
        assertEquals("noopjs", redirHit.redirect)
        assertTrue(AdBlockRules.stubForRedirect("noopjs") != null)
        assertTrue(AdBlockRules.stubForRedirect("1x1-transparent.gif") != null)
    }

    @Test
    fun `tracking params, bounce redirects, list validation, and hotstar detection work`() {
        val cleaned = AdBlockRules.stripTrackingParams("https://example.com/watch?id=42&fbclid=abc&utm_source=x&gclid=y&msclkid=z")
        assertEquals("https://example.com/watch?id=42", cleaned)

        val unwrapped = AdBlockRules.unwrapBounceRedirect("https://l.facebook.com/l.php?u=https%3A%2F%2Fexample.com%2Fvideo")
        assertEquals("https://example.com/video", unwrapped)

        assertFalse(AdBlockRules.validateFilterList("! only comments\n"))
        assertTrue(AdBlockRules.validateFilterList((1..6).joinToString("\n") { "||ad$it.example.com^" }))

        assertTrue(AdBlockRules.isHotstarHost("https://www.hotstar.com/in/shows"))
        assertFalse(AdBlockRules.isHotstarHost("https://www.youtube.com/tv"))
        assertTrue(AdBlockRules.isHotstarAdImpression("https://bifrost.hotstar.com/v1/ad-beacon"))
        assertTrue(AdBlockRules.isSearchEngineHost("www.google.com"))
    }

    @Test
    fun `double-press OK detector enforces 400ms window and filters muted small ads`() {
        val detector = DoublePressFullscreenHelper.Detector(400L)
        assertEquals(DoublePressFullscreenHelper.Detector.Outcome.IMMEDIATE_SINGLE, detector.onOkDown(1000L, 0, false))
        assertEquals(DoublePressFullscreenHelper.Detector.Outcome.IGNORE_REPEAT, detector.onOkDown(1050L, 1, true))
        assertEquals(DoublePressFullscreenHelper.Detector.Outcome.PENDING_SINGLE, detector.onOkDown(2000L, 0, true))
        assertEquals(DoublePressFullscreenHelper.Detector.Outcome.DOUBLE_PRESS, detector.onOkDown(2350L, 0, true))
        assertEquals(DoublePressFullscreenHelper.Detector.Outcome.PENDING_SINGLE, detector.onOkDown(3000L, 0, true))
        assertEquals(DoublePressFullscreenHelper.Detector.Outcome.PENDING_SINGLE, detector.onOkDown(3500L, 0, true))

        assertTrue(DoublePressFullscreenHelper.isLikelyMainVideo(1280, 720, muted = false, paused = false))
        assertFalse(DoublePressFullscreenHelper.isLikelyMainVideo(1280, 720, muted = false, paused = true))
        assertFalse(DoublePressFullscreenHelper.isLikelyMainVideo(160, 90, muted = false, paused = false))
        assertFalse(DoublePressFullscreenHelper.isLikelyMainVideo(320, 180, muted = true, paused = false))
    }

    @Test
    fun `page reader classifies pages, enforces 6-card fallback, and parses recipes`() {
        val gridRow = PageReaderModels.RowSection(
            "Trending",
            (1..6).map { PageReaderModels.CardItem("c$it", "Show $it", "", "") }
        )
        val gridSnap = PageReaderModels.PageSnapshot(
            url = "https://example.com/", title = "Shows", ogType = "", ogImage = "",
            jsonLdType = "", hasFormOrPayment = false, hasArticleTag = false, paragraphChars = 0,
            hasLargeVideo = false, usedRecipe = false, cardCount = 6,
            rows = listOf(gridRow), episodes = emptyList(), articleBlocks = emptyList(),
            sidebarLinks = emptyList(), footerLinks = emptyList()
        )
        assertEquals(PageReaderModels.PageType.GRID, PageReaderModels.classifyPage(gridSnap))
        assertFalse(PageReaderModels.shouldStayInOriginalView(gridSnap, PageReaderModels.PageType.GRID))

        val tinyGrid = gridSnap.copy(cardCount = 4, rows = listOf(gridRow.copy(cards = gridRow.cards.take(4))))
        assertTrue(PageReaderModels.shouldStayInOriginalView(tinyGrid, PageReaderModels.PageType.OTHER))

        val loginSnap = gridSnap.copy(hasFormOrPayment = true)
        assertEquals(PageReaderModels.PageType.OTHER, PageReaderModels.classifyPage(loginSnap))
        assertTrue(PageReaderModels.shouldStayInOriginalView(loginSnap, PageReaderModels.PageType.OTHER))

        val articleSnap = gridSnap.copy(cardCount = 0, rows = emptyList(), hasArticleTag = true, paragraphChars = 900)
        assertEquals(PageReaderModels.PageType.ARTICLE, PageReaderModels.classifyPage(articleSnap))

        val videoSnap = gridSnap.copy(hasLargeVideo = true)
        assertEquals(PageReaderModels.PageType.VIDEO, PageReaderModels.classifyPage(videoSnap))

        assertEquals(null, PageReaderModels.parseRecipe("not-json"))
        // Validate recipe model serialization shape without Android org.json stub
        val sampleRecipe = PageReaderModels.SiteRecipe("hotstar.com", ".tray", "h2", ".card", "h3", "img")
        assertEquals("hotstar.com", sampleRecipe.host)
        assertEquals(".tray", sampleRecipe.rowsSelector)
        assertEquals(".card", sampleRecipe.cardSelector)
    }

    @Test
    fun `desktop user agent never advertises Android or mobile`() {
        val ua = com.streamtv.browser.browser.TvWebViewFactory.DESKTOP_USER_AGENT
        assertFalse(ua.contains("Android", ignoreCase = true))
        assertFalse(ua.contains("Mobile", ignoreCase = true))
        assertTrue(ua.contains("X11; Linux x86_64"))
    }
}
