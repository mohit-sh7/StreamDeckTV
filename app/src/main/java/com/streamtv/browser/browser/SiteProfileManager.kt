package com.streamtv.browser.browser

import android.net.Uri
import android.webkit.WebView

/**
 * Per-site optimization profiles for Android TV.
 * Configures the ideal User-Agent, input mode (Native D-Pad vs Spatial D-Pad vs Cursor),
 * and injects TV-friendly spatial navigation & media-key scripts for streaming sites.
 */
object SiteProfileManager {

    enum class InputMode {
        NATIVE_DPAD,   // Site natively handles arrow keys (e.g. youtube.com/tv, app.plex.tv)
        SPATIAL_DPAD,  // Injects spatial card-to-card D-pad navigation (e.g. hotstar.com, twitch.tv)
        CURSOR         // Virtual mouse cursor for general desktop websites
    }

    data class SiteProfile(
        val name: String,
        val userAgent: String,
        val inputMode: InputMode,
        val redirectUrl: String? = null,
        val extraCss: String = "",
        val extraJs: String = ""
    )

    const val SMART_TV_USER_AGENT =
        "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 TV Safari/537.36"

    const val DESKTOP_USER_AGENT = TvWebViewFactory.DESKTOP_USER_AGENT

    /** Accent of the active TV design, used for the in-page focus ring. */
    var focusAccentHex: String = "#2FD57A"

    fun resolveProfile(url: String?): SiteProfile {
        val host = url?.let { Uri.parse(it).host?.lowercase() } ?: ""
        val path = url?.let { Uri.parse(it).path?.lowercase() } ?: ""

        return when {
            host.contains("youtube.com") -> {
                val isTvPath = path.startsWith("/tv")
                SiteProfile(
                    name = "YouTube TV",
                    userAgent = SMART_TV_USER_AGENT,
                    inputMode = InputMode.NATIVE_DPAD,
                    redirectUrl = if (!isTvPath && (path.isEmpty() || path == "/")) {
                        "https://www.youtube.com/tv"
                    } else null,
                    extraCss = """
                        /* Thin red-and-white progress bar & subtle focus on YouTube TV */
                        .ytp-play-progress, .ytp-swatch-background-color {
                            background: linear-gradient(90deg, #FF2D2D 0%, #FFFFFF 100%) !important;
                        }
                        [role="slider"], .ytp-progress-bar {
                            outline: none !important;
                            box-shadow: none !important;
                        }
                        .ytp-progress-bar-container {
                            height: 4px !important;
                        }
                    """.trimIndent()
                )
            }

            host.contains("hotstar.com") -> SiteProfile(
                name = "Hotstar TV",
                userAgent = DESKTOP_USER_AGENT,
                inputMode = InputMode.SPATIAL_DPAD,
                extraCss = """
                    /* Hide mobile app download banners & clutter on TV */
                    [class*="app-download"], [class*="AppDownload"], [data-testid*="banner-app"] {
                        display: none !important;
                    }
                    body { overflow-x: hidden !important; }
                """.trimIndent(),
                extraJs = """
                    // Ensure video elements can autoplay and stay crisp on TV
                    document.querySelectorAll('video').forEach(function(v){
                        v.setAttribute('playsinline', 'true');
                    });
                """.trimIndent()
            )

            host.contains("jiocinema.com") || host.contains("sonyliv.com") || host.contains("zee5.com") -> SiteProfile(
                name = "Streaming TV",
                userAgent = DESKTOP_USER_AGENT,
                inputMode = InputMode.SPATIAL_DPAD
            )

            host.contains("twitch.tv") || host.contains("plex.tv") -> SiteProfile(
                name = "Media TV",
                userAgent = DESKTOP_USER_AGENT,
                inputMode = if (host.contains("plex.tv")) InputMode.NATIVE_DPAD else InputMode.SPATIAL_DPAD
            )

            else -> SiteProfile(
                name = "Desktop Web",
                userAgent = DESKTOP_USER_AGENT,
                inputMode = InputMode.SPATIAL_DPAD,
                extraCss = """
                    html, body { max-width: 100vw !important; overflow-x: hidden !important; }
                    img, iframe { max-width: 100% !important; }
                """.trimIndent()
            )
        }
    }

    /**
     * Injects universal TV Spatial D-Pad navigation and HTML5 video remote shortcuts
     * for sites in [InputMode.SPATIAL_DPAD] (such as Hotstar, JioCinema, Twitch).
     */
    fun injectSiteOptimizations(webView: WebView, url: String?) {
        val profile = resolveProfile(url)
        if (profile.inputMode == InputMode.CURSOR) return

        if (profile.inputMode == InputMode.NATIVE_DPAD) {
            // Phase 2: Run NO spatial scripts or MutationObservers on NATIVE_DPAD sites
            if (profile.extraCss.isNotBlank()) {
                val cssQuoted = org.json.JSONObject.quote(profile.extraCss)
                webView.evaluateJavascript(
                    "(function(){if(document.getElementById('sdtv-native-css'))return;var s=document.createElement('style');s.id='sdtv-native-css';s.textContent=$cssQuoted;(document.head||document.documentElement).appendChild(s);})();",
                    null
                )
            }
            return
        }
        val sb = StringBuilder()
        sb.append("(function(){")
        sb.append("try{document.documentElement.style.setProperty('--sdtv-accent',")
        sb.append(org.json.JSONObject.quote(focusAccentHex))
        sb.append(");}catch(e){}")
        sb.append("if(window.__streamTvOpt)return;window.__streamTvOpt=true;")

        if (profile.extraCss.isNotBlank()) {
            val safeCss = org.json.JSONObject.quote(profile.extraCss)
            sb.append(
                "var st=document.createElement('style');st.textContent=$safeCss;" +
                    "(document.head||document.documentElement).appendChild(st);"
            )
        }

        if (profile.inputMode == InputMode.SPATIAL_DPAD) {
            val accent = focusAccentHex.takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) } ?: "#2FD57A"
            sb.append(SPATIAL_NAV_JS.replace("__ACCENT__", accent))
        }

        if (profile.extraJs.isNotBlank()) {
            sb.append("try{${profile.extraJs}}catch(e){}")
        }

        sb.append("})();")
        webView.evaluateJavascript(sb.toString(), null)
    }

    /**
     * Dispatches a directional/action command into the page's spatial nav or video player.
     */
    fun dispatchSpatialKey(webView: WebView, direction: String, onAtTop: (() -> Unit)? = null) {
        webView.evaluateJavascript(
            "(function(){return window.__streamTvMove?window.__streamTvMove('$direction'):'NONE';})();"
        ) { result ->
            if (direction == "UP" && onAtTop != null && result?.contains("AT_TOP") == true) {
                onAtTop()
            }
        }
    }

    /**
     * Gets the viewport-relative center coordinates (in CSS px) of the currently focused
     * spatial element so the host can dispatch a real Android MotionEvent tap.
     */
    fun dispatchSpatialTap(webView: WebView, onTap: (cssX: Float, cssY: Float, viewportW: Float, viewportH: Float) -> Unit, onFallbackClick: () -> Unit) {
        webView.evaluateJavascript(
            "(function(){return window.__streamTvGetTapPoint?window.__streamTvGetTapPoint():'';})();"
        ) { raw ->
            val cleaned = raw?.trim()?.removeSurrounding("\"") ?: ""
            val parts = cleaned.split(",")
            if (parts.size == 4) {
                val x = parts[0].toFloatOrNull()
                val y = parts[1].toFloatOrNull()
                val vw = parts[2].toFloatOrNull()
                val vh = parts[3].toFloatOrNull()
                if (x != null && y != null && vw != null && vh != null && vw > 0f && vh > 0f) {
                    onTap(x, y, vw, vh)
                    return@evaluateJavascript
                }
            }
            onFallbackClick()
        }
    }

    fun triggerSpatialClickFallback(webView: WebView) {
        webView.evaluateJavascript(
            "if(window.__streamTvMove){window.__streamTvMove('ENTER');}",
            null
        )
    }

    fun dispatchMediaSeek(webView: WebView, secondsDelta: Int) {
        webView.evaluateJavascript(
            "(function(){var v=document.querySelector('video');if(v){v.currentTime=Math.max(0,v.currentTime+$secondsDelta);}})();",
            null
        )
    }

    fun dispatchPlayPause(webView: WebView) {
        webView.evaluateJavascript(
            "(function(){var v=document.querySelector('video');if(v){if(v.paused)v.play();else v.pause();}})();",
            null
        )
    }

    private val SPATIAL_NAV_JS = """
        var focusStyle = document.createElement('style');
        focusStyle.textContent = ':root { --sdtv-accent: __ACCENT__; } html.sdtv-ring-active .streamtv-focus { outline: none !important; } .streamtv-focus { z-index: 9999 !important; } #sdtv-focus-ring { position: fixed; top: 0; left: 0; pointer-events: none; z-index: 2147483647; border: 3.5px solid var(--sdtv-accent); box-shadow: 0 0 0 5px color-mix(in srgb, var(--sdtv-accent) 26%, transparent), 0 8px 24px rgba(0,0,0,0.42); border-radius: 12px; transition: transform 0.1s ease, width 0.1s ease, height 0.1s ease, opacity 0.12s ease; will-change: transform; opacity: 0; } @media (prefers-reduced-motion: reduce) { #sdtv-focus-ring { transition: none; } }';
        (document.head || document.documentElement).appendChild(focusStyle);

        var ringEl = document.getElementById('sdtv-focus-ring');
        if (!ringEl) {
            ringEl = document.createElement('div');
            ringEl.id = 'sdtv-focus-ring';
            (document.body || document.documentElement).appendChild(ringEl);
        }

        function updateRing(el) {
            if (!ringEl) return;
            if (!el || !el.ownerDocument || !el.ownerDocument.contains(el)) {
                ringEl.style.opacity = '0';
                document.documentElement.classList.remove('sdtv-ring-active');
                return;
            }
            var r = rectInTop(el);
            if (r.width < 8 || r.height < 8) {
                ringEl.style.opacity = '0';
                document.documentElement.classList.remove('sdtv-ring-active');
                return;
            }
            ringEl.style.transform = 'translate3d(' + Math.round(r.left - 3) + 'px,' + Math.round(r.top - 3) + 'px,0)';
            ringEl.style.width = Math.round(r.width + 6) + 'px';
            ringEl.style.height = Math.round(r.height + 6) + 'px';
            ringEl.style.opacity = '1';
            document.documentElement.classList.add('sdtv-ring-active');
        }

        var currentEl = null;
        var lastNonModalEl = null;
        var wasInModal = false;
        var modalOpenedAt = 0;
        var lastHorizontalX = null;
        var focusByUrl = {};
        var cachedFocusables = null;
        var cachedScopeRoot = null;
        function invalidateCache() { cachedFocusables = null; }

        var focusableSelector = 'a[href], button, [role="button"], [role="link"], [role="menuitem"], [role="tab"], [role="option"], [role="checkbox"], [role="radio"], [role="switch"], [data-testid*="card"], [data-testid*="season"], [data-testid*="episode"], [data-testid*="button"], [onclick], [tabindex]:not([tabindex="-1"]), input, select, textarea, video';

        function rectInTop(el) {
            var r = el.getBoundingClientRect();
            var doc = el.ownerDocument;
            if (!doc || doc === document) return r;
            try {
                var fe = doc.defaultView && doc.defaultView.frameElement;
                if (fe) {
                    var fr = fe.getBoundingClientRect();
                    return { left: r.left + fr.left, top: r.top + fr.top, right: r.right + fr.left, bottom: r.bottom + fr.top, width: r.width, height: r.height };
                }
            } catch(e) {}
            return r;
        }

        function collectDeep(root, out, seen) {
            if (!root || !root.querySelectorAll) return;
            var matched = root.querySelectorAll(focusableSelector);
            for (var i = 0; i < matched.length; i++) {
                var el = matched[i];
                if (!seen.has(el)) { seen.add(el); out.push(el); }
            }
            var all = root.querySelectorAll('*');
            for (var j = 0; j < all.length; j++) {
                var node = all[j];
                if (node.shadowRoot) {
                    collectDeep(node.shadowRoot, out, seen);
                }
                if (node.tagName === 'IFRAME') {
                    var pierced = false;
                    try {
                        var idoc = node.contentDocument;
                        if (idoc && idoc.body) { collectDeep(idoc, out, seen); pierced = true; }
                    } catch(e) {}
                    // Cross-origin video embeds (e.g. reanime.cz -> flixcloud.cc) cannot be pierced; make the frame itself focusable
                    if (!pierced && !seen.has(node)) {
                        var ir = rectInTop(node);
                        if (ir.width >= 240 && ir.height >= 150) {
                            seen.add(node);
                            out.push(node);
                        }
                    }
                }
                if (!seen.has(node) && node.children.length <= 6) {
                    var r = rectInTop(node);
                    if (r.width >= 20 && r.height >= 20 && r.width <= window.innerWidth * 0.9 && r.height <= window.innerHeight * 0.65) {
                        var cs = (node.ownerDocument.defaultView || window).getComputedStyle(node);
                        if (cs.cursor === 'pointer' && cs.display !== 'none' && cs.visibility !== 'hidden' && cs.opacity !== '0' && cs.pointerEvents !== 'none') {
                            if (!node.querySelector || !node.querySelector('a[href], button, [role="button"], [role="link"]')) {
                                seen.add(node);
                                out.push(node);
                            }
                        }
                    }
                }
            }
        }

        function isVisibleBox(el) {
            if (!el) return false;
            var r = rectInTop(el);
            if (r.width < 16 || r.height < 16) return false;
            var cs = (el.ownerDocument.defaultView || window).getComputedStyle(el);
            return cs.display !== 'none' && cs.visibility !== 'hidden' && cs.opacity !== '0';
        }

        function getActiveScope() {
            var dialogs = Array.prototype.slice.call(document.querySelectorAll('[data-testid="modalContent"], [role="dialog"], [aria-modal="true"]'));
            for (var i = dialogs.length - 1; i >= 0; i--) {
                var d = dialogs[i];
                if (!isVisibleBox(d)) continue;
                var r = rectInTop(d);
                // Treat visible dialogs immediately as active modal even during skeleton load
                if (r.width > 180 && r.height > 180) {
                    return { root: d, isModal: true };
                }
            }
            var fixedNodes = Array.prototype.slice.call(document.querySelectorAll('div, section, article, aside'));
            var bestModal = null;
            var bestZ = 9;
            for (var j = fixedNodes.length - 1; j >= 0; j--) {
                var n = fixedNodes[j];
                if (n.id === 'sdtv-video-loader' || n.id === 'sdtv-focus-ring') continue;
                var cs = window.getComputedStyle(n);
                if (cs.position !== 'fixed') continue;
                if (cs.display === 'none' || cs.visibility === 'hidden' || cs.opacity === '0') continue;
                var r2 = rectInTop(n);
                var z = parseInt(cs.zIndex, 10);
                if (isNaN(z)) z = 0;
                if (z > bestZ && r2.width > window.innerWidth * 0.35 && r2.height > window.innerHeight * 0.35) {
                    bestZ = z;
                    bestModal = n;
                }
            }
            if (bestModal) {
                return { root: bestModal, isModal: true };
            }
            return { root: document, isModal: false };
        }

        function isNotCovered(el, r) {
            if (el.ownerDocument !== document) return true;
            var cx = r.left + r.width / 2;
            var cy = r.top + r.height / 2;
            if (cx < 0 || cy < 0 || cx >= window.innerWidth || cy >= window.innerHeight) return true;
            var topEl = document.elementFromPoint(cx, cy);
            if (!topEl) return true;
            return topEl === el || el.contains(topEl) || topEl.contains(el);
        }

        function getFocusables() {
            var scope = getActiveScope();
            if (cachedFocusables && cachedScopeRoot === scope.root) {
                return cachedFocusables;
            }
            var list = [];
            var seen = new Set();
            collectDeep(scope.root, list, seen);
            var filtered = list.filter(function(el) {
                if (el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
                var ariaHiddenAncestor = el.closest ? el.closest('[aria-hidden="true"]') : null;
                // Hotstar sets aria-hidden="true" on modalOverlay wrapping modalContent; ignore ancestors of the active modal
                if (ariaHiddenAncestor && (!scope.isModal || (scope.root.contains(ariaHiddenAncestor) && ariaHiddenAncestor !== scope.root))) return false;
                var r = rectInTop(el);
                if (r.width < 16 || r.height < 16) return false;
                var cs = (el.ownerDocument.defaultView || window).getComputedStyle(el);
                if (cs.display === 'none' || cs.visibility === 'hidden' || cs.opacity === '0' || cs.pointerEvents === 'none') return false;
                if (r.bottom < -200 || r.top > window.innerHeight + 400 || r.right < 0) return false;
                // Inside an active modal, ignore transparent scrims covering CTAs
                return scope.isModal ? true : isNotCovered(el, r);
            });
            cachedScopeRoot = scope.root;
            cachedFocusables = filtered;
            return filtered;
        }

        function findScrollParent(el) {
            var p = el ? el.parentElement : null;
            while (p && p !== document.body && p !== document.documentElement) {
                var cs = (p.ownerDocument.defaultView || window).getComputedStyle(p);
                if ((cs.overflowY === 'auto' || cs.overflowY === 'scroll') && p.scrollHeight > p.clientHeight + 4) {
                    return p;
                }
                p = p.parentElement;
            }
            return null;
        }

        var hoverTimer = null;
        var activeRail = null;

        function findLeftRail(el) {
            if (!el || !el.closest) return null;
            var rail = el.closest('nav, aside');
            if (rail) {
                var rr = rail.getBoundingClientRect();
                if (rr.left < 120 && rr.width < 280) return rail;
            }
            var r = rectInTop(el);
            if (r.left < 100 && r.width < 120) {
                return el.parentElement;
            }
            return null;
        }

        function setFocus(el) {
            if (hoverTimer) { clearTimeout(hoverTimer); hoverTimer = null; }
            if (currentEl) {
                currentEl.classList.remove('streamtv-focus');
                try { currentEl.dispatchEvent(new MouseEvent('mouseleave', { bubbles: false })); } catch(e) {}
            }
            var nextRail = findLeftRail(el);
            if (activeRail && activeRail !== nextRail) {
                try {
                    activeRail.dispatchEvent(new PointerEvent('pointerleave', { bubbles: true }));
                    activeRail.dispatchEvent(new MouseEvent('mouseleave', { bubbles: true }));
                } catch(e) {}
                activeRail = null;
            }
            currentEl = el;
            if (currentEl) {
                currentEl.classList.add('streamtv-focus');
                try { currentEl.focus({ preventScroll: true }); } catch(e) {}
                // Center horizontal carousels so hover-expanded preview cards don't clip off-edge
                try { currentEl.scrollIntoView({ behavior: 'smooth', block: 'nearest', inline: 'center' }); } catch(e) {}
                try {
                    var key = currentEl.getAttribute('href') || currentEl.getAttribute('aria-label') || (currentEl.textContent || '').trim().slice(0, 40);
                    if (key) focusByUrl[location.href] = key;
                } catch(e) {}
                if (nextRail && nextRail !== activeRail) {
                    activeRail = nextRail;
                    try {
                        activeRail.dispatchEvent(new PointerEvent('pointerenter', { bubbles: true }));
                        activeRail.dispatchEvent(new MouseEvent('mouseenter', { bubbles: true }));
                    } catch(e) {}
                }
                // Move visual focus ring instantly (0ms)
                updateRing(currentEl);
                setTimeout(function() { if (currentEl === el) updateRing(el); }, 250);
                // Debounce mouseenter/mouseover by 350ms to prevent trailer/portal storms during rapid scrolling
                hoverTimer = setTimeout(function() {
                    if (currentEl === el && el.ownerDocument && el.ownerDocument.contains(el)) {
                        try {
                            el.dispatchEvent(new MouseEvent('mouseenter', { bubbles: false }));
                            el.dispatchEvent(new MouseEvent('mouseover', { bubbles: true }));
                        } catch(e) {}
                    }
                }, 350);
            } else {
                updateRing(null);
            }
        }

        function syncFocusToActiveScreen() {
            var scope = getActiveScope();
            if (scope.isModal && !wasInModal) {
                // Modal just opened: clear background focus and wait up to 3s for buttons
                if (currentEl) {
                    lastNonModalEl = currentEl;
                    try { currentEl.blur(); } catch(e) {}
                    currentEl.classList.remove('streamtv-focus');
                    currentEl = null;
                    updateRing(null);
                }
                modalOpenedAt = Date.now();
                invalidateCache();
            } else if (!scope.isModal && wasInModal) {
                wasInModal = false;
                modalOpenedAt = 0;
                invalidateCache();
                if (lastNonModalEl && lastNonModalEl.ownerDocument.contains(lastNonModalEl)) {
                    setFocus(lastNonModalEl);
                    return;
                }
            }
            wasInModal = scope.isModal;
            var items = getFocusables();
            if (!items.length) {
                if (scope.isModal && Date.now() - modalOpenedAt < 3000) {
                    setTimeout(function() { invalidateCache(); syncFocusToActiveScreen(); }, 250);
                }
                return;
            }
            if (!currentEl || !currentEl.ownerDocument.contains(currentEl) || (scope.isModal && !scope.root.contains(currentEl))) {
                var saved = focusByUrl[location.href];
                var restored = null;
                if (scope.isModal) {
                    // Focus safe primary CTA (Watch / Play / Resume / Log in), never Buy / Subscribe / Delete
                    var unsafeRe = /\b(buy|subscribe|purchase|pay|delete|remove|cancel plan)\b/i;
                    var safeCtaRe = /\b(watch|play|resume|log ?in|sign ?in)\b/i;
                    for (var m = 0; m < items.length; m++) {
                        var lbl = ((items[m].getAttribute('aria-label') || '') + ' ' + (items[m].textContent || '')).trim();
                        if (!unsafeRe.test(lbl) && safeCtaRe.test(lbl)) { restored = items[m]; break; }
                    }
                    if (!restored) {
                        for (var s = 0; s < items.length; s++) {
                            var slbl = ((items[s].getAttribute('aria-label') || '') + ' ' + (items[s].textContent || '')).trim();
                            if (!unsafeRe.test(slbl)) { restored = items[s]; break; }
                        }
                    }
                } else if (saved) {
                    for (var i = 0; i < items.length; i++) {
                        var k = items[i].getAttribute('href') || items[i].getAttribute('aria-label') || (items[i].textContent || '').trim().slice(0, 40);
                        if (k === saved) { restored = items[i]; break; }
                    }
                }
                setFocus(restored || items[0]);
            } else {
                updateRing(currentEl);
            }
        }

        ['popstate', 'hashchange', 'pageshow', 'resize'].forEach(function(ev) {
            window.addEventListener(ev, function() { invalidateCache(); setTimeout(syncFocusToActiveScreen, 120); });
        });
        window.addEventListener('scroll', function() { invalidateCache(); if (currentEl) updateRing(currentEl); }, { passive: true });

        var moTimer = null;
        try {
            var mo = new MutationObserver(function() {
                invalidateCache();
                if (moTimer) clearTimeout(moTimer);
                moTimer = setTimeout(syncFocusToActiveScreen, 260);
            });
            mo.observe(document.documentElement, { childList: true, subtree: true });
        } catch(e) {}

        // Center-based half-plane scoring with tiny-button penalty, semantic bonus, and column memory
        function scoreCandidate(cur, r, el, dir) {
            var curCx = cur.left + cur.width / 2, curCy = cur.top + cur.height / 2;
            var rCx = r.left + r.width / 2, rCy = r.top + r.height / 2;
            var primaryGap = 0;
            var overlap = 0;
            var crossGap = 0;

            if (dir === 'RIGHT') {
                if (rCx <= curCx + 4) return Infinity;
                primaryGap = (r.left >= cur.right) ? (r.left - cur.right) : (rCx - curCx) * 0.35;
                overlap = Math.max(0, Math.min(cur.bottom, r.bottom) - Math.max(cur.top, r.top));
                crossGap = overlap > 0 ? 0 : Math.min(Math.abs(r.top - cur.bottom), Math.abs(cur.top - r.bottom));
            } else if (dir === 'LEFT') {
                if (rCx >= curCx - 4) return Infinity;
                primaryGap = (cur.left >= r.right) ? (cur.left - r.right) : (curCx - rCx) * 0.35;
                overlap = Math.max(0, Math.min(cur.bottom, r.bottom) - Math.max(cur.top, r.top));
                crossGap = overlap > 0 ? 0 : Math.min(Math.abs(r.top - cur.bottom), Math.abs(cur.top - r.bottom));
            } else if (dir === 'DOWN') {
                if (rCy <= curCy + 4) return Infinity;
                primaryGap = (r.top >= cur.bottom) ? (r.top - cur.bottom) : (rCy - curCy) * 0.35;
                overlap = Math.max(0, Math.min(cur.right, r.right) - Math.max(cur.left, r.left));
                crossGap = overlap > 0 ? 0 : Math.min(Math.abs(r.left - cur.right), Math.abs(cur.left - r.right));
            } else if (dir === 'UP') {
                if (rCy >= curCy - 4) return Infinity;
                primaryGap = (cur.top >= r.bottom) ? (cur.top - r.bottom) : (curCy - rCy) * 0.35;
                overlap = Math.max(0, Math.min(cur.right, r.right) - Math.max(cur.left, r.left));
                crossGap = overlap > 0 ? 0 : Math.min(Math.abs(r.left - cur.right), Math.abs(cur.left - r.right));
            }

            var targetX = (lastHorizontalX !== null && (dir === 'UP' || dir === 'DOWN')) ? lastHorizontalX : curCx;
            var alignmentPenalty = overlap > 0 ? 0 : (crossGap * 2.4 + 36);
            var centerDelta = (dir === 'LEFT' || dir === 'RIGHT')
                ? Math.abs(rCy - curCy) * 0.35
                : Math.abs(rCx - targetX) * 0.30;

            var tinyPenalty = (r.width < 32 && r.height < 32) ? 120 : 0;
            var semanticBonus = 0;
            try {
                if (el.tagName === 'VIDEO' || (r.width >= 140 && r.height >= 80)) semanticBonus -= 35;
                if (el.tagName === 'A' && el.querySelector && el.querySelector('h1,h2,h3')) semanticBonus -= 45;
                if (el.getAttribute('type') === 'submit') semanticBonus -= 25;
            } catch(e) {}

            return primaryGap + alignmentPenalty + centerDelta + tinyPenalty + semanticBonus;
        }

        window.__streamTvGetTapPoint = function() {
            if (!currentEl || !currentEl.ownerDocument.contains(currentEl)) return '';
            var target = currentEl;
            if (target.tagName === 'DIV') {
                var inner = target.querySelector('a[href], button, [role="button"]');
                if (inner) target = inner;
            }
            var r = rectInTop(target);
            if (r.width <= 0 || r.height <= 0) return '';
            var x = r.left + r.width / 2;
            var y = r.top + r.height / 2;
            if (x < 0 || y < 0 || x > window.innerWidth || y > window.innerHeight) {
                try { target.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'center' }); } catch(e) {}
                r = rectInTop(target);
                x = r.left + r.width / 2;
                y = r.top + r.height / 2;
            }
            setTimeout(syncFocusToActiveScreen, 250);
            setTimeout(syncFocusToActiveScreen, 700);
            return x.toFixed(1) + ',' + y.toFixed(1) + ',' + window.innerWidth + ',' + window.innerHeight;
        };

        setTimeout(function() {
            if (!currentEl) {
                var first = getFocusables();
                if (first.length) setFocus(first[0]);
            }
        }, 900);

        window.__streamTvMove = function(dir) {
            if (dir === 'ENTER') {
                if (currentEl && currentEl.ownerDocument.contains(currentEl)) {
                    var target = currentEl;
                    if (target.tagName === 'DIV') {
                        var inner = target.querySelector('a[href], button, [role="button"]');
                        if (inner) target = inner;
                    }
                    try { target.focus({ preventScroll: true }); } catch(e) {}
                    target.click();
                    setTimeout(syncFocusToActiveScreen, 200);
                    setTimeout(syncFocusToActiveScreen, 600);
                } else {
                    var v = document.querySelector('video');
                    if (v) { if (v.paused) v.play(); else v.pause(); }
                }
                return 'MOVED';
            }
            var scope = getActiveScope();
            var items = getFocusables();
            if (!items.length) return scope.isModal ? 'MOVED' : 'AT_TOP';
            if (!currentEl || !currentEl.ownerDocument.contains(currentEl) || (scope.isModal && !scope.root.contains(currentEl))) {
                setFocus(items[0]);
                return 'MOVED';
            }
            var cur = rectInTop(currentEl);
            var best = null;
            var bestScore = Infinity;

            for (var i = 0; i < items.length; i++) {
                var el = items[i];
                if (el === currentEl) continue;
                var r = rectInTop(el);
                // RIGHT from the side rail always exits to content
                if (activeRail && dir === 'RIGHT' && activeRail.contains(el)) continue;
                var score = scoreCandidate(cur, r, el, dir);
                if (score < bestScore) {
                    bestScore = score;
                    best = el;
                }
            }

            if (best) {
                if (dir === 'LEFT' || dir === 'RIGHT') {
                    var br = rectInTop(best);
                    lastHorizontalX = br.left + br.width / 2;
                }
                setFocus(best);
                return 'MOVED';
            }
            var scroller = findScrollParent(currentEl);
            if (dir === 'DOWN') {
                if (scroller) {
                    scroller.scrollBy({ top: 320, behavior: 'smooth' });
                } else {
                    window.scrollBy({ top: 320, behavior: 'smooth' });
                }
                setTimeout(syncFocusToActiveScreen, 350);
                return 'MOVED';
            } else if (dir === 'UP') {
                if (scroller && scroller.scrollTop > 2) {
                    scroller.scrollBy({ top: -320, behavior: 'smooth' });
                    setTimeout(syncFocusToActiveScreen, 350);
                    return 'MOVED';
                }
                if (window.scrollY > 2) {
                    window.scrollBy({ top: -320, behavior: 'smooth' });
                    setTimeout(syncFocusToActiveScreen, 350);
                    return 'MOVED';
                }
                return scope.isModal ? 'MOVED' : 'AT_TOP';
            }
            return 'MOVED';
        };
    """.trimIndent()
}
