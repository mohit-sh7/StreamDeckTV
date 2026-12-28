package com.streamtv.browser.browser

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * EasyList-compatible ad, tracker, and popup blocker with cosmetic CSS element hiding.
 */
class AdBlocker(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val customDomains = mutableSetOf<String>()
    private val urlSubstrings = mutableSetOf<String>()
    private val cosmeticSelectors = mutableSetOf<String>()
    val blockedCount = AtomicInteger(0)

    var isEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    init {
        val saved = prefs.getStringSet(KEY_CUSTOM_DOMAINS, emptySet()) ?: emptySet()
        customDomains.addAll(saved.map { it.lowercase().trim() }.filter { it.isNotEmpty() })
        val savedUrls = prefs.getStringSet(KEY_URL_RULES, emptySet()) ?: emptySet()
        urlSubstrings.addAll(savedUrls.filter { it.isNotBlank() })
        val savedCosmetic = prefs.getStringSet(KEY_COSMETIC_RULES, emptySet()) ?: emptySet()
        cosmeticSelectors.addAll(savedCosmetic.filter { it.isNotBlank() })
    }

    fun getCustomDomains(): List<String> = customDomains.sorted()

    fun addCustomDomain(domain: String) {
        val clean = domain.lowercase().trim().removePrefix("www.")
        if (clean.isNotEmpty()) {
            customDomains.add(clean)
            prefs.edit().putStringSet(KEY_CUSTOM_DOMAINS, customDomains.toSet()).apply()
        }
    }

    fun removeCustomDomain(domain: String) {
        customDomains.remove(domain.lowercase().trim())
        prefs.edit().putStringSet(KEY_CUSTOM_DOMAINS, customDomains.toSet()).apply()
    }

    /**
     * Parses EasyList-style filter rules (||domain^, ##css-selector, or URL substrings).
     */
    fun importEasyListRules(rawText: String): Int {
        val parsed = AdBlockRules.parseEasyList(rawText)
        var added = 0
        parsed.domains.forEach { if (customDomains.add(it)) added++ }
        parsed.urlSubstrings.forEach { if (urlSubstrings.add(it)) added++ }
        parsed.cosmeticSelectors.forEach { if (cosmeticSelectors.add(it)) added++ }
        prefs.edit()
            .putStringSet(KEY_CUSTOM_DOMAINS, customDomains.toSet())
            .putStringSet(KEY_URL_RULES, urlSubstrings.toSet())
            .putStringSet(KEY_COSMETIC_RULES, cosmeticSelectors.toSet())
            .apply()
        return added
    }

    fun shouldBlock(url: String?): Boolean {
        if (!isEnabled || url.isNullOrBlank()) return false
        val lowerUrl = url.lowercase()
        val isHotstarRelated = lowerUrl.contains("hotstar") || lowerUrl.contains("hses") ||
            lowerUrl.contains("bifrost") || lowerUrl.contains("ima3") || lowerUrl.contains("imasdk")
        if (AdBlockRules.isYouTubeAdRequest(lowerUrl) || AdBlockRules.isHotstarAdRequest(lowerUrl)) {
            if (isHotstarRelated) Log.d(TAG_HOTSTAR, "BLOCKED(rule): $url")
            return true
        }
        val host = Uri.parse(lowerUrl).host ?: return false
        if (AdBlockRules.isHostBlocked(host, DEFAULT_BLOCKED_HOSTS) ||
            AdBlockRules.isHostBlocked(host, customDomains)
        ) {
            if (isHotstarRelated) Log.d(TAG_HOTSTAR, "BLOCKED(host): $url")
            return true
        }
        val patternHit = DEFAULT_URL_PATTERNS.any { lowerUrl.contains(it) } ||
            urlSubstrings.any { lowerUrl.contains(it) }
        if (patternHit && isHotstarRelated) Log.d(TAG_HOTSTAR, "BLOCKED(pattern): $url")
        if (!patternHit && isHotstarRelated &&
            (lowerUrl.contains(".m3u8") || lowerUrl.contains(".mpd") ||
                lowerUrl.contains("ad") || lowerUrl.contains("beacon") || lowerUrl.contains("vast"))
        ) {
            Log.d(TAG_HOTSTAR, "ALLOWED: $url")
        }
        return patternHit
    }

    /**
     * Installs document-start adblock scriptlets via WebViewCompat when supported so they run
     * before any site JS initializes its player, fetch wrapper, or IMA loader.
     */
    fun attachDocumentStartScripts(webView: WebView) {
        if (!isEnabled) return
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    YOUTUBE_ADBLOCK_SCRIPTLET,
                    setOf("https://*.youtube.com", "https://youtube.com")
                )
                WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    HOTSTAR_ADBLOCK_SCRIPTLET,
                    setOf("https://*.hotstar.com", "https://hotstar.com")
                )
            }
        } catch (e: Exception) {
            Log.w(TAG_HOTSTAR, "addDocumentStartJavaScript unavailable: ${e.message}")
        }
    }

    /**
     * Intercepts network requests originated by Service Workers (e.g. Hotstar/YouTube SW caches).
     */
    fun installServiceWorkerFilter(onBlocked: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        try {
            ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest?): WebResourceResponse? {
                    val reqUrl = request?.url?.toString()
                    if (shouldBlock(reqUrl)) {
                        recordBlocked()
                        onBlocked()
                        return emptyResponse()
                    }
                    return null
                }
            })
        } catch (e: Exception) {
            Log.w(TAG_HOTSTAR, "ServiceWorkerClient setup failed: ${e.message}")
        }
    }

    /**
     * Injects Brave/uBlock-style scriptlets for YouTube and Hotstar (JSON pruning + IMA surrogate).
     */
    fun injectSiteAdBlockScriptlets(webView: WebView, url: String?) {
        if (!isEnabled || url.isNullOrBlank()) return
        val host = Uri.parse(url.lowercase()).host ?: return
        when {
            host.contains("youtube.com") -> webView.evaluateJavascript(YOUTUBE_ADBLOCK_SCRIPTLET, null)
            host.contains("hotstar.com") -> webView.evaluateJavascript(HOTSTAR_ADBLOCK_SCRIPTLET, null)
        }
    }

    /**
     * Hides common ad containers cosmetically inside the WebView.
     */
    fun injectCosmeticFilters(webView: WebView) {
        if (!isEnabled) return
        val allSelectors = DEFAULT_COSMETIC_SELECTORS + cosmeticSelectors
        if (allSelectors.isEmpty()) return
        val css = allSelectors.joinToString(",") + "{display:none!important;visibility:hidden!important;}"
        val quoted = JSONObject.quote(css)
        val js = "(function(){var s=document.getElementById('streamtv-adblock-css');" +
            "if(!s){s=document.createElement('style');s.id='streamtv-adblock-css';" +
            "s.textContent=$quoted;(document.head||document.documentElement).appendChild(s);}})();"
        webView.evaluateJavascript(js, null)
    }

    fun recordBlocked() {
        blockedCount.incrementAndGet()
    }

    fun resetCount() {
        blockedCount.set(0)
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    companion object {
        private const val TAG_HOTSTAR = "HotstarAdDebug"
        private const val PREFS_NAME = "streamtv_adblocker"
        private const val KEY_ENABLED = "adblock_enabled"
        private const val KEY_CUSTOM_DOMAINS = "custom_blocked_domains"
        private const val KEY_URL_RULES = "easylist_url_rules"
        private const val KEY_COSMETIC_RULES = "easylist_cosmetic_rules"

        private val DEFAULT_URL_PATTERNS = listOf(
            "/pagead/",
            "/ads/vast",
            "doubleclick.net/gampad",
            "googlesyndication.com/pagead"
        )

        private val DEFAULT_COSMETIC_SELECTORS = listOf(
            ".adsbygoogle",
            "ins.adsbygoogle",
            "[id^=\"google_ads_iframe\"]",
            "[id^=\"div-gpt-ad\"]",
            ".ad-banner",
            "[class^=\"ad-banner\"]",
            "[class*=\" ad-banner\"]",
            "[class*=\"sponsored-ad\"]",
            "ytd-ad-slot-renderer",
            "ytd-promoted-sparkles-web-renderer",
            "ytd-display-ad-renderer",
            ".ytp-ad-overlay-container",
            ".ytp-ad-message-container",
            "#player-ads",
            "ytlr-ad-overlay-renderer",
            "ytlr-companion-ad-renderer",
            "[data-testid*=\"ad-container\"]",
            "div[data-testid^=\"ad-media\"]",
            "[class*=\"AdContainer\"]",
            "[class*=\"ad-overlay\"]"
        )

        private val HOTSTAR_ADBLOCK_SCRIPTLET = """
            (function(){
              if (window.__streamDeckHotstarAdBlock) return;
              window.__streamDeckHotstarAdBlock = true;

              // 1. Brave/uBlock google-ima.js surrogate stub
              window.google = window.google || {};
              if (!window.google.ima) {
                var noop = function(){};
                var AdEvent = { Type: { ALL_ADS_COMPLETED: 'allAdsCompleted', CONTENT_RESUME_REQUESTED: 'contentResumeRequested', CONTENT_PAUSE_REQUESTED: 'contentPauseRequested' } };
                window.google.ima = {
                  AdEvent: AdEvent,
                  AdErrorEvent: { Type: { AD_ERROR: 'adError' } },
                  AdsManagerLoadedEvent: { Type: { ADS_MANAGER_LOADED: 'adsManagerLoaded' } },
                  AdDisplayContainer: function(){ this.initialize = noop; },
                  AdsRequest: function(){},
                  AdsRenderingSettings: function(){},
                  AdsLoader: function(){
                    this.addEventListener = noop;
                    this.requestAds = noop;
                    this.contentComplete = noop;
                  }
                };
              }

              // 2. Brave/uBlock json-prune for Hotstar SSAI / VAST / intervention_data
              function pruneHotstarAds(obj) {
                if (!obj || typeof obj !== 'object') return obj;
                try {
                  delete obj.ads;
                  delete obj.adBreaks;
                  delete obj.ad_breaks;
                  delete obj.adMetadata;
                  delete obj.vastUrl;
                  delete obj.adServerUrl;
                  delete obj.ssai;
                  var wrappers = obj.success && obj.success.page && obj.success.page.spaces &&
                    obj.success.page.spaces.player && obj.success.page.spaces.player.widget_wrappers;
                  if (Array.isArray(wrappers)) {
                    for (var i = 0; i < wrappers.length; i++) {
                      var data = wrappers[i] && wrappers[i].widget && wrappers[i].widget.data;
                      if (data && data.intervention_data) {
                        delete data.intervention_data;
                      }
                    }
                  }
                } catch(e) {}
                return obj;
              }
              var origParse = JSON.parse;
              JSON.parse = function() {
                return pruneHotstarAds(origParse.apply(this, arguments));
              };

              // 3. Intercept fetch & XHR for Hotstar ad / telemetry / VAST requests
              var adPathRe = /\/(vast|vmap|ssai|adbreak|ad-beacon|ads\/v1)\b|imasdk\.googleapis\.com|ima3\.js|bifrost\.hotstar\.com/i;
              var origFetch = window.fetch;
              if (origFetch) {
                window.fetch = function() {
                  var reqUrl = (arguments[0] && arguments[0].url) ? arguments[0].url : String(arguments[0] || '');
                  if (adPathRe.test(reqUrl)) {
                    return Promise.resolve(new Response('', { status: 204 }));
                  }
                  return origFetch.apply(this, arguments);
                };
              }
              var origOpen = XMLHttpRequest.prototype.open;
              XMLHttpRequest.prototype.open = function(method, url) {
                this.__sdtvBlocked = adPathRe.test(String(url || ''));
                return origOpen.apply(this, arguments);
              };
              var origSend = XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.send = function() {
                if (this.__sdtvBlocked) {
                  try { this.abort(); } catch(e) {}
                  return;
                }
                return origSend.apply(this, arguments);
              };
            })();
        """.trimIndent()

        private val YOUTUBE_ADBLOCK_SCRIPTLET = """
            (function(){
              if (window.__streamDeckYtAdBlock) return;
              window.__streamDeckYtAdBlock = true;

              function pruneAds(obj) {
                if (!obj || typeof obj !== 'object') return obj;
                try {
                  delete obj.adPlacements;
                  delete obj.playerAds;
                  delete obj.adSlots;
                  delete obj.adBreakHeartbeatParams;
                  if (obj.playerResponse && typeof obj.playerResponse === 'object') {
                    delete obj.playerResponse.adPlacements;
                    delete obj.playerResponse.playerAds;
                    delete obj.playerResponse.adSlots;
                  }
                } catch(e) {}
                return obj;
              }

              // 1. Prune global ytInitialPlayerResponse if already present
              if (window.ytInitialPlayerResponse) {
                pruneAds(window.ytInitialPlayerResponse);
              }

              // 2. Hook JSON.parse (uBlock/AdGuard prune-json technique)
              var origParse = JSON.parse;
              JSON.parse = function() {
                var res = origParse.apply(this, arguments);
                return pruneAds(res);
              };

              // 3. Hook fetch responses for /youtubei/v1/player
              var origFetch = window.fetch;
              if (origFetch) {
                window.fetch = function() {
                  return origFetch.apply(this, arguments).then(function(resp) {
                    try {
                      var url = resp.url || '';
                      if (url.indexOf('/youtubei/v1/player') !== -1 || url.indexOf('/youtubei/v1/next') !== -1) {
                        var origJson = resp.json.bind(resp);
                        resp.json = function() {
                          return origJson().then(function(data) { return pruneAds(data); });
                        };
                      }
                    } catch(e) {}
                    return resp;
                  });
                };
              }

              // 4. Fallback ad-state fast-forward & auto-skip observer
              setInterval(function() {
                try {
                  var player = document.querySelector('.html5-video-player');
                  var video = document.querySelector('video');
                  if (player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting'))) {
                    if (video && video.readyState >= 2) {
                      video.muted = true;
                      if (isFinite(video.duration) && video.duration > 0) {
                        video.currentTime = video.duration;
                      } else {
                        video.playbackRate = 16;
                      }
                    }
                  }
                  var skipBtn = document.querySelector(
                    '.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button, [class*="skip-button"]'
                  );
                  if (skipBtn) skipBtn.click();
                } catch(e) {}
              }, 350);
            })();
        """.trimIndent()

        private val DEFAULT_BLOCKED_HOSTS = hashSetOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "googletagservices.com",
            "google-analytics.com",
            "adservice.google.com",
            "pagead2.googlesyndication.com",
            "tpc.googlesyndication.com",
            "adnxs.com",
            "adsrvr.org",
            "advertising.com",
            "amazon-adsystem.com",
            "taboola.com",
            "outbrain.com",
            "criteo.com",
            "criteo.net",
            "pubmatic.com",
            "rubiconproject.com",
            "openx.net",
            "casalemedia.com",
            "indexexchange.com",
            "moatads.com",
            "scorecardresearch.com",
            "quantserve.com",
            "chartbeat.net",
            "popads.net",
            "popcash.net",
            "propellerads.com",
            "adsterra.com",
            "exoclick.com",
            "juicyads.com",
            "trafficjunky.net",
            "revcontent.com",
            "mgid.com",
            "zemanta.com",
            "sharethrough.com",
            "bidswitch.net",
            "smartadserver.com",
            "yieldmo.com",
            "33across.com",
            "triplelift.com",
            "media.net",
            "zedo.com",
            "adroll.com",
            "hotjar.com",
            "mixpanel.com",
            "segment.io",
            "conviva.com",
            "branch.io",
            "adjust.com",
            "appsflyer.com",
            "demdex.net",
            "imasdk.googleapis.com",
            "omtrdc.net"
        )
    }
}
