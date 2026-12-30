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
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Brave-style TV Shields ad, tracker, and annoyance blocker.
 * Uses brave/adblock-rust via JNI when libstreamdeck_adblock.so is bundled, and transparently
 * falls back to the pure-Kotlin Brave-precedence engine in AdBlockRules otherwise.
 */
class AdBlocker(private val context: Context) {

    data class BlockedLogEntry(
        val url: String,
        val rule: String,
        val timestampMs: Long = System.currentTimeMillis()
    )

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val engineFile = File(context.filesDir, "adblock_engine.dat")
    private val ioExecutor = Executors.newSingleThreadExecutor()

    val listsManager = ShieldsListsManager(context)
    val blockedCount = AtomicInteger(prefs.getInt(KEY_TOTAL_BLOCKED, 0))

    @Volatile
    private var nativeHandle: Long = 0L

    @Volatile
    private var compiledRules: AdBlockRules.ParsedEasyList = AdBlockRules.ParsedEasyList(emptySet(), emptySet(), emptySet())

    private val customDomains = Collections.synchronizedSet(mutableSetOf<String>())
    private val urlSubstrings = Collections.synchronizedSet(mutableSetOf<String>())
    private val cosmeticSelectors = Collections.synchronizedSet(mutableSetOf<String>())
    private val rawCustomRules = Collections.synchronizedList(mutableListOf<String>())
    private val siteDisabledHosts = Collections.synchronizedSet(mutableSetOf<String>())
    private val bypassOnceHosts = Collections.synchronizedSet(mutableSetOf<String>())
    private val pageBlockedLogs = ConcurrentHashMap<String, MutableList<BlockedLogEntry>>()
    private val userCosmeticHistory = Collections.synchronizedList(mutableListOf<Pair<String, String>>())

    /**
     * Optional callback invoked when Hotstar's ad impression signal is observed
     * while "Mute live ads" is enabled; receives the ad duration in milliseconds.
     */
    @Volatile
    var onHotstarAdImpressionDetected: ((durationMs: Long) -> Unit)? = null

    var isEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    var isAggressiveMode: Boolean
        get() = prefs.getBoolean(KEY_AGGRESSIVE, false)
        set(value) = prefs.edit().putBoolean(KEY_AGGRESSIVE, value).apply()

    var stripTrackingParamsEnabled: Boolean
        get() = prefs.getBoolean(KEY_STRIP_PARAMS, true)
        set(value) = prefs.edit().putBoolean(KEY_STRIP_PARAMS, value).apply()

    var bounceRedirectSkipEnabled: Boolean
        get() = prefs.getBoolean(KEY_BOUNCE_SKIP, true)
        set(value) = prefs.edit().putBoolean(KEY_BOUNCE_SKIP, value).apply()

    var blockPopupsEnabled: Boolean
        get() = prefs.getBoolean(KEY_BLOCK_POPUPS, true)
        set(value) = prefs.edit().putBoolean(KEY_BLOCK_POPUPS, value).apply()

    var fingerprintExperimentEnabled: Boolean
        get() = prefs.getBoolean(KEY_FINGERPRINT_EXP, false)
        set(value) = prefs.edit().putBoolean(KEY_FINGERPRINT_EXP, value).apply()

    /**
     * OFF by default (including for upgrading users via versioned key).
     * When OFF, block, hide, and inject NOTHING on *.hotstar.com.
     */
    var isHotstarAdBlockEnabled: Boolean
        get() = prefs.getBoolean(KEY_HOTSTAR_ADBLOCK_V2, false)
        set(value) = prefs.edit().putBoolean(KEY_HOTSTAR_ADBLOCK_V2, value).apply()

    /**
     * Separate opt-in mode: detect Hotstar ad impression request and mute temporarily.
     * Blocks nothing; no fake ad signals or detection bypasses.
     */
    var isHotstarMuteLiveAdsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HOTSTAR_MUTE_LIVE, false)
        set(value) = prefs.edit().putBoolean(KEY_HOTSTAR_MUTE_LIVE, value).apply()

    init {
        customDomains.addAll((prefs.getStringSet(KEY_CUSTOM_DOMAINS, emptySet()) ?: emptySet())
            .map { it.lowercase().trim() }.filter { it.isNotEmpty() })
        urlSubstrings.addAll((prefs.getStringSet(KEY_URL_RULES, emptySet()) ?: emptySet()).filter { it.isNotBlank() })
        cosmeticSelectors.addAll((prefs.getStringSet(KEY_COSMETIC_RULES, emptySet()) ?: emptySet()).filter { it.isNotBlank() })
        siteDisabledHosts.addAll((prefs.getStringSet(KEY_SITE_DISABLED, emptySet()) ?: emptySet())
            .map { it.lowercase().trim() }.filter { it.isNotEmpty() })
        loadRawCustomRules()
        loadUserCosmeticHistory()
        rebuildEngineAsync()
        if (listsManager.needsScheduledUpdate()) {
            listsManager.updateAllEnabledAsync { ok, _ ->
                if (ok > 0) rebuildEngineAsync()
            }
        }
    }

    private fun loadRawCustomRules() {
        val raw = prefs.getString(KEY_RAW_CUSTOM_RULES, "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) rawCustomRules.add(arr.getString(i))
        } catch (_: Exception) {
        }
    }

    private fun saveRawCustomRules() {
        val arr = JSONArray()
        synchronized(rawCustomRules) { rawCustomRules.forEach { arr.put(it) } }
        prefs.edit().putString(KEY_RAW_CUSTOM_RULES, arr.toString()).apply()
    }

    private fun loadUserCosmeticHistory() {
        val raw = prefs.getString(KEY_USER_COSMETIC_HISTORY, "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                userCosmeticHistory.add(o.optString("host") to o.optString("selector"))
            }
        } catch (_: Exception) {
        }
    }

    private fun saveUserCosmeticHistory() {
        val arr = JSONArray()
        synchronized(userCosmeticHistory) {
            userCosmeticHistory.forEach { (h, s) ->
                arr.put(JSONObject().apply {
                    put("host", h)
                    put("selector", s)
                })
            }
        }
        prefs.edit().putString(KEY_USER_COSMETIC_HISTORY, arr.toString()).apply()
    }

    fun rebuildEngineAsync() {
        ioExecutor.execute {
            val combined = buildString {
                append(listsManager.loadCombinedRulesText()).append('\n')
                synchronized(rawCustomRules) { rawCustomRules.forEach { append(it).append('\n') } }
                synchronized(customDomains) { customDomains.forEach { append("||").append(it).append("^\n") } }
                synchronized(cosmeticSelectors) { cosmeticSelectors.forEach { append("##").append(it).append('\n') } }
                synchronized(userCosmeticHistory) {
                    userCosmeticHistory.forEach { (h, s) ->
                        if (h.isNotBlank() && s.isNotBlank()) append(h).append("##").append(s).append('\n')
                    }
                }
            }
            compiledRules = AdBlockRules.parseEasyList(combined)

            if (AdBlockNativeBridge.isNativeLibraryLoaded) {
                val newHandle = if (combined.isBlank() && engineFile.exists()) {
                    try {
                        AdBlockNativeBridge.deserialize(engineFile.readBytes())
                    } catch (_: Exception) {
                        0L
                    }
                } else {
                    AdBlockNativeBridge.createFromRules(combined)
                }
                if (newHandle != 0L) {
                    val old = nativeHandle
                    nativeHandle = newHandle
                    if (old != 0L) AdBlockNativeBridge.destroy(old)
                    AdBlockNativeBridge.serialize(newHandle)?.let { bytes ->
                        try {
                            engineFile.writeBytes(bytes)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    fun isSiteDisabled(urlOrHost: String?): Boolean {
        val host = if (urlOrHost?.contains("://") == true) AdBlockRules.extractHost(urlOrHost) else urlOrHost?.lowercase()
        if (host.isNullOrBlank()) return false
        return siteDisabledHosts.any { host == it || host.endsWith(".$it") } ||
            bypassOnceHosts.any { host == it || host.endsWith(".$it") }
    }

    fun setSiteDisabled(urlOrHost: String?, disabled: Boolean) {
        val host = (if (urlOrHost?.contains("://") == true) AdBlockRules.extractHost(urlOrHost) else urlOrHost?.lowercase())
            ?.removePrefix("www.") ?: return
        if (disabled) siteDisabledHosts.add(host) else siteDisabledHosts.remove(host)
        prefs.edit().putStringSet(KEY_SITE_DISABLED, siteDisabledHosts.toSet()).apply()
    }

    fun setBypassOnce(urlOrHost: String?) {
        val host = (if (urlOrHost?.contains("://") == true) AdBlockRules.extractHost(urlOrHost) else urlOrHost?.lowercase())
            ?.removePrefix("www.") ?: return
        bypassOnceHosts.add(host)
    }

    fun clearBypassOnce(urlOrHost: String?) {
        val host = (if (urlOrHost?.contains("://") == true) AdBlockRules.extractHost(urlOrHost) else urlOrHost?.lowercase())
            ?.removePrefix("www.") ?: return
        bypassOnceHosts.remove(host)
    }

    fun clearPageLog(pageUrl: String?) {
        val host = AdBlockRules.extractHost(pageUrl) ?: return
        pageBlockedLogs.remove(host)
    }

    fun getBlockedLog(pageUrl: String?): List<BlockedLogEntry> {
        val host = AdBlockRules.extractHost(pageUrl) ?: return emptyList()
        return pageBlockedLogs[host]?.toList() ?: emptyList()
    }

    private fun recordPageLog(sourceUrl: String?, reqUrl: String, rule: String) {
        val host = AdBlockRules.extractHost(sourceUrl) ?: return
        val list = pageBlockedLogs.getOrPut(host) { Collections.synchronizedList(mutableListOf()) }
        if (list.size >= 80) list.removeAt(0)
        list.add(BlockedLogEntry(reqUrl, rule))
    }

    fun getCustomDomains(): List<String> = synchronized(customDomains) { customDomains.sorted() }

    fun addCustomDomain(domain: String) {
        val clean = domain.lowercase().trim().removePrefix("www.")
        if (clean.isNotEmpty()) {
            customDomains.add(clean)
            prefs.edit().putStringSet(KEY_CUSTOM_DOMAINS, customDomains.toSet()).apply()
            rebuildEngineAsync()
        }
    }

    fun removeCustomDomain(domain: String) {
        customDomains.remove(domain.lowercase().trim())
        prefs.edit().putStringSet(KEY_CUSTOM_DOMAINS, customDomains.toSet()).apply()
        rebuildEngineAsync()
    }

    fun addUserCosmeticRule(urlOrHost: String?, selector: String): Boolean {
        val host = (if (urlOrHost?.contains("://") == true) AdBlockRules.extractHost(urlOrHost) else urlOrHost?.lowercase())
            ?.removePrefix("www.") ?: return false
        val cleanSel = selector.trim()
        if (cleanSel.isEmpty()) return false
        userCosmeticHistory.add(host to cleanSel)
        saveUserCosmeticHistory()
        rebuildEngineAsync()
        return true
    }

    fun undoLastUserCosmeticRule(urlOrHost: String?): String? {
        val host = (if (urlOrHost?.contains("://") == true) AdBlockRules.extractHost(urlOrHost) else urlOrHost?.lowercase())
            ?.removePrefix("www.")
        synchronized(userCosmeticHistory) {
            val idx = if (host != null) {
                userCosmeticHistory.indexOfLast { it.first == host }
            } else {
                userCosmeticHistory.lastIndex
            }
            if (idx < 0) return null
            val removed = userCosmeticHistory.removeAt(idx)
            saveUserCosmeticHistory()
            rebuildEngineAsync()
            return "${removed.first}##${removed.second}"
        }
    }

    /**
     * Imports EasyList-style rules WITHOUT flattening optioned/exception rules into blunt domain blocks.
     */
    fun importEasyListRules(rawText: String): Int {
        val parsed = AdBlockRules.parseEasyList(rawText)
        var added = 0
        rawText.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isNotEmpty() && !trimmed.startsWith("!") && !trimmed.startsWith("[")) {
                synchronized(rawCustomRules) {
                    if (!rawCustomRules.contains(trimmed)) {
                        rawCustomRules.add(trimmed)
                        added++
                    }
                }
            }
        }
        parsed.domains.forEach { customDomains.add(it) }
        parsed.urlSubstrings.forEach { urlSubstrings.add(it) }
        parsed.cosmeticSelectors.forEach { cosmeticSelectors.add(it) }
        saveRawCustomRules()
        prefs.edit()
            .putStringSet(KEY_CUSTOM_DOMAINS, customDomains.toSet())
            .putStringSet(KEY_URL_RULES, urlSubstrings.toSet())
            .putStringSet(KEY_COSMETIC_RULES, cosmeticSelectors.toSet())
            .apply()
        rebuildEngineAsync()
        return added
    }

    /**
     * Strips tracking params (fbclid, gclid, msclkid, utm_*) and optionally unwraps bounce redirects.
     */
    fun sanitizeNavigationUrl(url: String): String {
        if (!isEnabled) return url
        var out = url
        if (bounceRedirectSkipEnabled) out = AdBlockRules.unwrapBounceRedirect(out)
        if (stripTrackingParamsEnabled) out = AdBlockRules.stripTrackingParams(out)
        return out
    }

    fun shouldBlock(url: String?): Boolean {
        return evaluate(url, sourceUrl = "", requestType = "other").blocked
    }

    fun evaluate(requestUrl: String?, sourceUrl: String?, requestType: String): AdBlockRules.MatchDecision {
        if (!isEnabled || requestUrl.isNullOrBlank()) return AdBlockRules.MatchDecision()
        val safeSource = sourceUrl ?: ""
        val lowerReq = requestUrl.lowercase()

        // Hotstar safety: when Mute live ads is ON, detect ad impression without blocking anything
        if (isHotstarMuteLiveAdsEnabled && AdBlockRules.isHotstarAdImpression(lowerReq)) {
            onHotstarAdImpressionDetected?.invoke(15_000L)
        }

        // Hotstar safety: when "Block Hotstar ads" is OFF, do NOTHING on *.hotstar.com
        val hotstarContext = AdBlockRules.isHotstarHost(safeSource) || AdBlockRules.isHotstarHost(requestUrl)
        if (hotstarContext && !isHotstarAdBlockEnabled) {
            return AdBlockRules.MatchDecision(blocked = false)
        }

        // Respect per-site disabled toggle & one-visit bypass
        if (isSiteDisabled(safeSource)) {
            return AdBlockRules.MatchDecision(blocked = false)
        }

        // Never block main-frame navigation
        if (requestType.equals("document", ignoreCase = true)) {
            val cleaned = if (stripTrackingParamsEnabled) AdBlockRules.stripTrackingParams(requestUrl) else requestUrl
            return AdBlockRules.MatchDecision(blocked = false, strippedUrl = if (cleaned != requestUrl) cleaned else null)
        }

        // 1. Check brave/adblock-rust native engine when loaded
        val handle = nativeHandle
        if (handle != 0L) {
            val nativeRes = AdBlockNativeBridge.checkUrl(handle, requestUrl, safeSource, requestType)
            if (nativeRes != null && nativeRes.matched) {
                recordPageLog(safeSource, requestUrl, if (nativeRes.important) "adblock-rust (\$important)" else "adblock-rust")
                return AdBlockRules.MatchDecision(
                    blocked = true,
                    important = nativeRes.important,
                    redirect = nativeRes.redirect.takeIf { it.isNotEmpty() },
                    matchedRule = "adblock-rust"
                )
            }
        }

        // 2. Pure-Kotlin Brave-precedence engine (covers compiled lists + custom rules + $important/@@/$redirect)
        val decision = AdBlockRules.evaluateRequest(requestUrl, safeSource, requestType, compiledRules, isAggressiveMode)
        if (decision.blocked || decision.isException) {
            if (decision.blocked) recordPageLog(safeSource, requestUrl, decision.matchedRule ?: "rule")
            return decision
        }

        // 3. Built-in YouTube / Hotstar (only if opted in) / default ad host fallbacks
        if (AdBlockRules.isYouTubeAdRequest(lowerReq)) {
            recordPageLog(safeSource, requestUrl, "youtube-ad")
            return AdBlockRules.MatchDecision(blocked = true, matchedRule = "youtube-ad")
        }
        if (hotstarContext && isHotstarAdBlockEnabled && AdBlockRules.isHotstarAdRequest(lowerReq)) {
            recordPageLog(safeSource, requestUrl, "hotstar-ad")
            return AdBlockRules.MatchDecision(blocked = true, matchedRule = "hotstar-ad")
        }

        val host = AdBlockRules.extractHost(lowerReq) ?: return AdBlockRules.MatchDecision()
        if (AdBlockRules.isHostBlocked(host, DEFAULT_BLOCKED_HOSTS) ||
            AdBlockRules.isHostBlocked(host, customDomains)
        ) {
            recordPageLog(safeSource, requestUrl, "host:$host")
            return AdBlockRules.MatchDecision(blocked = true, matchedRule = "host:$host")
        }
        val patternHit = DEFAULT_URL_PATTERNS.firstOrNull { lowerReq.contains(it) }
            ?: urlSubstrings.firstOrNull { lowerReq.contains(it) }
        if (patternHit != null) {
            recordPageLog(safeSource, requestUrl, "pattern:$patternHit")
            return AdBlockRules.MatchDecision(blocked = true, matchedRule = "pattern:$patternHit")
        }
        return AdBlockRules.MatchDecision(blocked = false)
    }

    fun buildResponseForDecision(decision: AdBlockRules.MatchDecision): WebResourceResponse {
        val redirectName = decision.redirect
        if (!redirectName.isNullOrBlank()) {
            val stub = AdBlockRules.stubForRedirect(redirectName)
            if (stub != null) {
                return WebResourceResponse(stub.first, "utf-8", ByteArrayInputStream(stub.second))
            }
        }
        return emptyResponse()
    }

    fun inferResourceType(request: WebResourceRequest?): String {
        if (request == null) return "other"
        if (request.isForMainFrame) return "document"
        val accept = request.requestHeaders?.entries
            ?.firstOrNull { it.key.equals("Accept", ignoreCase = true) }
            ?.value?.lowercase() ?: ""
        val path = request.url?.path?.lowercase() ?: ""
        return when {
            accept.contains("text/css") || path.endsWith(".css") -> "stylesheet"
            accept.contains("image/") || path.endsWith(".png") || path.endsWith(".jpg") ||
                path.endsWith(".webp") || path.endsWith(".gif") -> "image"
            path.endsWith(".js") || path.endsWith(".mjs") -> "script"
            path.endsWith(".m3u8") || path.endsWith(".mpd") || path.endsWith(".mp4") -> "media"
            accept.contains("application/json") -> "xmlhttprequest"
            else -> "other"
        }
    }

    fun attachDocumentStartScripts(webView: WebView) {
        if (!isEnabled) return
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    YOUTUBE_ADBLOCK_SCRIPTLET,
                    setOf("https://*.youtube.com", "https://youtube.com")
                )
                if (isHotstarAdBlockEnabled) {
                    WebViewCompat.addDocumentStartJavaScript(
                        webView,
                        HOTSTAR_ADBLOCK_SCRIPTLET,
                        setOf("https://*.hotstar.com", "https://hotstar.com")
                    )
                }
                if (fingerprintExperimentEnabled) {
                    WebViewCompat.addDocumentStartJavaScript(
                        webView,
                        FINGERPRINT_EXPERIMENT_SCRIPT,
                        setOf("*")
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG_HOTSTAR, "addDocumentStartJavaScript unavailable: ${e.message}")
        }
    }

    fun installServiceWorkerFilter(onBlocked: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        try {
            ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest?): WebResourceResponse? {
                    val reqUrl = request?.url?.toString()
                    val decision = evaluate(reqUrl, sourceUrl = reqUrl, requestType = inferResourceType(request))
                    if (decision.blocked) {
                        recordBlocked()
                        onBlocked()
                        return buildResponseForDecision(decision)
                    }
                    return null
                }
            })
        } catch (e: Exception) {
            Log.w(TAG_HOTSTAR, "ServiceWorkerClient setup failed: ${e.message}")
        }
    }

    fun injectSiteAdBlockScriptlets(webView: WebView, url: String?) {
        if (!isEnabled || url.isNullOrBlank()) return
        if (isSiteDisabled(url)) return
        val host = AdBlockRules.extractHost(url) ?: return
        when {
            host.contains("youtube.com") -> webView.evaluateJavascript(YOUTUBE_ADBLOCK_SCRIPTLET, null)
            AdBlockRules.isHotstarHost(host) -> {
                if (isHotstarAdBlockEnabled) {
                    webView.evaluateJavascript(HOTSTAR_ADBLOCK_SCRIPTLET, null)
                }
            }
        }
    }

    /**
     * Injects cosmetic CSS (one rule per selector), collapses empty ad boxes, and runs
     * procedural filters (:has-text(), :upward(), :remove()) via a throttled MutationObserver.
     * Skips generic hiding on search engines in Standard mode, and skips *.hotstar.com when OFF.
     */
    fun injectCosmeticFilters(webView: WebView, pageUrl: String? = null) {
        if (!isEnabled) return
        val host = AdBlockRules.extractHost(pageUrl ?: webView.url) ?: ""
        if (isSiteDisabled(host)) return
        if (AdBlockRules.isHotstarHost(host) && !isHotstarAdBlockEnabled) return

        val skipGeneric = !isAggressiveMode && AdBlockRules.isSearchEngineHost(host)
        val selectors = LinkedHashSet<String>()
        if (!skipGeneric) {
            selectors.addAll(DEFAULT_COSMETIC_SELECTORS)
            selectors.addAll(cosmeticSelectors)
        }
        // Host-specific cosmetic rules (including element picker rules)
        compiledRules.cosmeticRules.forEach { r ->
            if (r.isException) return@forEach
            val excluded = r.excludedDomains.any { host == it || host.endsWith(".$it") }
            if (excluded) return@forEach
            val applies = r.isGeneric && !skipGeneric ||
                r.domains.any { host == it || host.endsWith(".$it") }
            if (applies) selectors.add(r.selector)
        }
        synchronized(userCosmeticHistory) {
            userCosmeticHistory.forEach { (h, sel) ->
                if (host == h || host.endsWith(".$h")) selectors.add(sel)
            }
        }

        if (selectors.isNotEmpty()) {
            // One CSS rule per selector so a single invalid selector never breaks the whole sheet
            val css = selectors.joinToString("\n") {
                "$it{display:none!important;visibility:hidden!important;height:0!important;min-height:0!important;margin:0!important;padding:0!important;}"
            }
            val quoted = JSONObject.quote(css)
            val js = "(function(){var s=document.getElementById('streamtv-adblock-css');" +
                "if(!s){s=document.createElement('style');s.id='streamtv-adblock-css';" +
                "(document.head||document.documentElement).appendChild(s);}s.textContent=$quoted;})();"
            webView.evaluateJavascript(js, null)
        }

        // Procedural filters (:has-text, :upward, :remove) with throttled MutationObserver
        val applicableProc = compiledRules.proceduralRules.filter { r ->
            r.domains.isEmpty() && !skipGeneric || r.domains.any { host == it || host.endsWith(".$it") }
        }
        if (applicableProc.isNotEmpty()) {
            val procArr = JSONArray()
            applicableProc.forEach { p ->
                procArr.put(JSONObject().apply {
                    put("sel", p.selector)
                    put("kind", p.kind)
                    put("arg", p.arg)
                })
            }
            val procJs = """
                (function(rules){
                  function apply(){
                    rules.forEach(function(r){
                      try{
                        document.querySelectorAll(r.sel).forEach(function(el){
                          if(r.kind==='remove'){ el.remove(); }
                          else if(r.kind==='has-text'){ if((el.textContent||'').indexOf(r.arg)!==-1) el.style.setProperty('display','none','important'); }
                          else if(r.kind==='upward'){ var n=parseInt(r.arg,10); var p=el; if(!isNaN(n)){ while(n-->0&&p&&p.parentElement) p=p.parentElement; } else { p=el.closest(r.arg); } if(p) p.style.setProperty('display','none','important'); }
                        });
                      }catch(e){}
                    });
                  }
                  apply();
                  if(!window.__sdtvProcObs){
                    var t=null;
                    window.__sdtvProcObs=new MutationObserver(function(){
                      if(t) return; t=setTimeout(function(){ t=null; apply(); }, 400);
                    });
                    window.__sdtvProcObs.observe(document.documentElement,{childList:true,subtree:true});
                  }
                })($procArr);
            """.trimIndent()
            webView.evaluateJavascript(procJs, null)
        }
    }

    fun startElementPicker(webView: WebView, onPicked: (selector: String) -> Unit) {
        val js = """
            (function(){
              if(window.__sdtvPickerActive) return;
              window.__sdtvPickerActive=true;
              var last=null;
              function cssPath(el){
                if(el.id) return '#'+CSS.escape(el.id);
                var parts=[];
                while(el&&el.nodeType===1&&parts.length<4){
                  var s=el.nodeName.toLowerCase();
                  if(el.className&&typeof el.className==='string'){
                    var cls=el.className.trim().split(/\s+/).filter(Boolean).slice(0,2);
                    if(cls.length) s+='.'+cls.map(function(c){return CSS.escape(c);}).join('.');
                  }
                  parts.unshift(s);
                  el=el.parentElement;
                }
                return parts.join(' > ');
              }
              function over(e){
                if(last) last.style.outline='';
                last=e.target;
                last.style.outline='3px solid #FF3B30';
              }
              function click(e){
                e.preventDefault(); e.stopPropagation();
                document.removeEventListener('mouseover',over,true);
                document.removeEventListener('click',click,true);
                window.__sdtvPickerActive=false;
                if(last) last.style.outline='';
                var sel=cssPath(e.target);
                try{ e.target.style.setProperty('display','none','important'); }catch(_){}
                return sel;
              }
              document.addEventListener('mouseover',over,true);
              document.addEventListener('click',click,true);
            })();
        """.trimIndent()
        webView.evaluateJavascript(js) { _ ->
            onPicked("")
        }
    }

    fun recordBlocked() {
        val next = blockedCount.incrementAndGet()
        if (next % 5 == 0) {
            prefs.edit().putInt(KEY_TOTAL_BLOCKED, next).apply()
        }
    }

    fun flushBlockedCount() {
        prefs.edit().putInt(KEY_TOTAL_BLOCKED, blockedCount.get()).apply()
    }

    fun resetCount() {
        blockedCount.set(0)
        prefs.edit().putInt(KEY_TOTAL_BLOCKED, 0).apply()
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    companion object {
        private const val TAG_HOTSTAR = "HotstarAdDebug"
        private const val PREFS_NAME = "streamtv_adblocker"
        private const val KEY_ENABLED = "adblock_enabled"
        private const val KEY_AGGRESSIVE = "shields_aggressive"
        private const val KEY_STRIP_PARAMS = "shields_strip_params"
        private const val KEY_BOUNCE_SKIP = "shields_bounce_skip"
        private const val KEY_BLOCK_POPUPS = "shields_block_popups"
        private const val KEY_FINGERPRINT_EXP = "shields_fingerprint_exp"
        private const val KEY_HOTSTAR_ADBLOCK_V2 = "hotstar_adblock_enabled_v2"
        private const val KEY_HOTSTAR_MUTE_LIVE = "hotstar_mute_live_ads"
        private const val KEY_TOTAL_BLOCKED = "shields_total_blocked"
        private const val KEY_SITE_DISABLED = "shields_site_disabled_hosts"
        private const val KEY_CUSTOM_DOMAINS = "custom_blocked_domains"
        private const val KEY_URL_RULES = "easylist_url_rules"
        private const val KEY_COSMETIC_RULES = "easylist_cosmetic_rules"
        private const val KEY_RAW_CUSTOM_RULES = "shields_raw_custom_rules"
        private const val KEY_USER_COSMETIC_HISTORY = "shields_user_cosmetic_history"

        const val HOTSTAR_WARNING_MESSAGE =
            "Hotstar may detect this and lock your account for 24 hours, even if you pay for it. " +
                "Videos may stall or stay black. Live match ads may still play."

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

        private val FINGERPRINT_EXPERIMENT_SCRIPT = """
            (function(){
              if(window.__sdtvFp) return; window.__sdtvFp=true;
              try{ Object.defineProperty(navigator,'hardwareConcurrency',{get:function(){return 4;}}); }catch(e){}
              try{ Object.defineProperty(navigator,'deviceMemory',{get:function(){return 4;}}); }catch(e){}
            })();
        """.trimIndent()

        private val HOTSTAR_ADBLOCK_SCRIPTLET = """
            (function(){
              if (window.__streamDeckHotstarAdBlock) return;
              window.__streamDeckHotstarAdBlock = true;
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
              function pruneHotstarAds(obj) {
                if (!obj || typeof obj !== 'object') return obj;
                try {
                  delete obj.ads; delete obj.adBreaks; delete obj.ad_breaks;
                  delete obj.adMetadata; delete obj.vastUrl; delete obj.adServerUrl; delete obj.ssai;
                  var wrappers = obj.success && obj.success.page && obj.success.page.spaces &&
                    obj.success.page.spaces.player && obj.success.page.spaces.player.widget_wrappers;
                  if (Array.isArray(wrappers)) {
                    for (var i = 0; i < wrappers.length; i++) {
                      var data = wrappers[i] && wrappers[i].widget && wrappers[i].widget.data;
                      if (data && data.intervention_data) delete data.intervention_data;
                    }
                  }
                } catch(e) {}
                return obj;
              }
              var origParse = JSON.parse;
              JSON.parse = function() { return pruneHotstarAds(origParse.apply(this, arguments)); };
            })();
        """.trimIndent()

        private val YOUTUBE_ADBLOCK_SCRIPTLET = """
            (function(){
              if (window.__streamDeckYtAdBlock) return;
              window.__streamDeckYtAdBlock = true;
              function pruneAds(obj) {
                if (!obj || typeof obj !== 'object') return obj;
                try {
                  delete obj.adPlacements; delete obj.playerAds; delete obj.adSlots; delete obj.adBreakHeartbeatParams;
                  if (obj.playerResponse && typeof obj.playerResponse === 'object') {
                    delete obj.playerResponse.adPlacements; delete obj.playerResponse.playerAds; delete obj.playerResponse.adSlots;
                  }
                } catch(e) {}
                return obj;
              }
              if (window.ytInitialPlayerResponse) pruneAds(window.ytInitialPlayerResponse);
              var origParse = JSON.parse;
              JSON.parse = function() { return pruneAds(origParse.apply(this, arguments)); };
              var origFetch = window.fetch;
              if (origFetch) {
                window.fetch = function() {
                  return origFetch.apply(this, arguments).then(function(resp) {
                    try {
                      var url = resp.url || '';
                      if (url.indexOf('/youtubei/v1/player') !== -1 || url.indexOf('/youtubei/v1/next') !== -1) {
                        var origJson = resp.json.bind(resp);
                        resp.json = function() { return origJson().then(function(data) { return pruneAds(data); }); };
                      }
                    } catch(e) {}
                    return resp;
                  });
                };
              }
              setInterval(function() {
                try {
                  var player = document.querySelector('.html5-video-player');
                  var video = document.querySelector('video');
                  if (player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting'))) {
                    if (video && video.readyState >= 2) {
                      video.muted = true;
                      if (isFinite(video.duration) && video.duration > 0) video.currentTime = video.duration;
                      else video.playbackRate = 16;
                    }
                  }
                  var skipBtn = document.querySelector('.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button, [class*="skip-button"]');
                  if (skipBtn) skipBtn.click();
                } catch(e) {}
              }, 350);
            })();
        """.trimIndent()

        private val DEFAULT_BLOCKED_HOSTS = hashSetOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "googletagservices.com",
            "google-analytics.com", "adservice.google.com", "pagead2.googlesyndication.com",
            "tpc.googlesyndication.com", "adnxs.com", "adsrvr.org", "advertising.com",
            "amazon-adsystem.com", "taboola.com", "outbrain.com", "criteo.com", "criteo.net",
            "pubmatic.com", "rubiconproject.com", "openx.net", "scorecardresearch.com",
            "quantserve.com", "moatads.com", "branch.io", "app.link", "popads.net",
            "popcash.net", "propellerads.com", "exoclick.com", "juicyads.com", "adsterra.com",
            "hilltopads.net", "clickadu.com", "trafficjunky.net", "admaven.com", "mgid.com",
            "revcontent.com", "zedo.com", "smartadserver.com", "casalemedia.com", "indexww.com",
            "bidswitch.net", "yieldmo.com", "teads.tv", "spotxchange.com", "springserve.com",
            "innovid.com", "flashtalking.com", "serving-sys.com", "adform.net", "bluekai.com",
            "demdex.net", "krxd.net", "exelator.com", "rlcdn.com", "liveramp.com", "segment.io",
            "mixpanel.com", "hotjar.com", "clarity.ms", "fullstory.com", "mouseflow.com", "newrelic.com"
        )
    }
}
