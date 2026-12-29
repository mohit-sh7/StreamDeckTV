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
                    img, video, iframe { max-width: 100% !important; }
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

        val sb = StringBuilder()
        sb.append("(function(){if(window.__streamTvOpt)return;window.__streamTvOpt=true;")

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
        focusStyle.textContent = '.streamtv-focus { outline: 3.5px solid __ACCENT__ !important; outline-offset: 3px !important; box-shadow: 0 0 0 6px __ACCENT__42, 0 8px 24px rgba(0,0,0,0.45) !important; transform: scale(1.03); transition: transform 0.12s ease; z-index: 9999 !important; } @media (prefers-reduced-motion: reduce) { .streamtv-focus { transform: none; transition: none; } }';
        (document.head || document.documentElement).appendChild(focusStyle);

        var currentEl = null;
        var lastNonModalEl = null;
        var wasInModal = false;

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
                    try {
                        var idoc = node.contentDocument;
                        if (idoc && idoc.body) collectDeep(idoc, out, seen);
                    } catch(e) {}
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
            var dialogs = Array.prototype.slice.call(document.querySelectorAll('[role="dialog"], [aria-modal="true"]'));
            for (var i = dialogs.length - 1; i >= 0; i--) {
                var d = dialogs[i];
                if (!isVisibleBox(d)) continue;
                var r = rectInTop(d);
                if (r.width > 180 && r.height > 180 && (d.querySelector(focusableSelector) || d.shadowRoot)) {
                    return { root: d, isModal: true };
                }
            }
            var fixedNodes = Array.prototype.slice.call(document.querySelectorAll('div, section, article, aside'));
            var bestModal = null;
            var bestZ = 9;
            for (var j = fixedNodes.length - 1; j >= 0; j--) {
                var n = fixedNodes[j];
                if (n.id === 'sdtv-video-loader') continue;
                var cs = window.getComputedStyle(n);
                if (cs.position !== 'fixed') continue;
                if (cs.display === 'none' || cs.visibility === 'hidden' || cs.opacity === '0') continue;
                var r2 = rectInTop(n);
                var z = parseInt(cs.zIndex, 10);
                if (isNaN(z)) z = 0;
                if (z > bestZ && r2.width > window.innerWidth * 0.35 && r2.height > window.innerHeight * 0.35 && n.querySelector(focusableSelector)) {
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
            var list = [];
            var seen = new Set();
            collectDeep(scope.root, list, seen);
            return list.filter(function(el) {
                if (el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
                if (el.closest && el.closest('[aria-hidden="true"]')) return false;
                var r = rectInTop(el);
                if (r.width < 16 || r.height < 16) return false;
                var cs = (el.ownerDocument.defaultView || window).getComputedStyle(el);
                if (cs.display === 'none' || cs.visibility === 'hidden' || cs.opacity === '0' || cs.pointerEvents === 'none') return false;
                if (r.bottom < -200 || r.top > window.innerHeight + 400 || r.right < 0) return false;
                return isNotCovered(el, r);
            });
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

        function setFocus(el) {
            if (currentEl) {
                currentEl.classList.remove('streamtv-focus');
                try { currentEl.dispatchEvent(new MouseEvent('mouseleave', { bubbles: false })); } catch(e) {}
            }
            currentEl = el;
            if (currentEl) {
                currentEl.classList.add('streamtv-focus');
                try {
                    currentEl.focus({ preventScroll: true });
                    currentEl.dispatchEvent(new MouseEvent('mouseenter', { bubbles: false }));
                    currentEl.dispatchEvent(new MouseEvent('mouseover', { bubbles: true }));
                } catch(e) {}
                try { currentEl.scrollIntoView({ behavior: 'smooth', block: 'nearest', inline: 'nearest' }); } catch(e) {}
            }
        }

        function syncFocusToActiveScreen() {
            var scope = getActiveScope();
            if (scope.isModal && !wasInModal && currentEl) {
                lastNonModalEl = currentEl;
            } else if (!scope.isModal && wasInModal) {
                wasInModal = false;
                if (lastNonModalEl && lastNonModalEl.ownerDocument.contains(lastNonModalEl)) {
                    setFocus(lastNonModalEl);
                    return;
                }
            }
            wasInModal = scope.isModal;
            var items = getFocusables();
            if (!items.length) return;
            if (!currentEl || !currentEl.ownerDocument.contains(currentEl) || (scope.isModal && !scope.root.contains(currentEl))) {
                setFocus(items[0]);
            }
        }

        var moTimer = null;
        try {
            var mo = new MutationObserver(function() {
                if (moTimer) clearTimeout(moTimer);
                moTimer = setTimeout(syncFocusToActiveScreen, 260);
            });
            mo.observe(document.documentElement, { childList: true, subtree: true });
        } catch(e) {}

        // WICG / js-spatial-navigation / lrud-spatial edge-to-edge + overlap scoring
        function scoreCandidate(cur, r, dir) {
            var primaryGap = -1;
            var overlap = 0;
            var crossGap = 0;
            if (dir === 'RIGHT') {
                if (r.left < cur.right - 6) return Infinity;
                primaryGap = Math.max(0, r.left - cur.right);
                overlap = Math.max(0, Math.min(cur.bottom, r.bottom) - Math.max(cur.top, r.top));
                crossGap = overlap > 0 ? 0 : Math.min(Math.abs(r.top - cur.bottom), Math.abs(cur.top - r.bottom));
            } else if (dir === 'LEFT') {
                if (r.right > cur.left + 6) return Infinity;
                primaryGap = Math.max(0, cur.left - r.right);
                overlap = Math.max(0, Math.min(cur.bottom, r.bottom) - Math.max(cur.top, r.top));
                crossGap = overlap > 0 ? 0 : Math.min(Math.abs(r.top - cur.bottom), Math.abs(cur.top - r.bottom));
            } else if (dir === 'DOWN') {
                if (r.top < cur.bottom - 6) return Infinity;
                primaryGap = Math.max(0, r.top - cur.bottom);
                overlap = Math.max(0, Math.min(cur.right, r.right) - Math.max(cur.left, r.left));
                crossGap = overlap > 0 ? 0 : Math.min(Math.abs(r.left - cur.right), Math.abs(cur.left - r.right));
            } else if (dir === 'UP') {
                if (r.bottom > cur.top + 6) return Infinity;
                primaryGap = Math.max(0, cur.top - r.bottom);
                overlap = Math.max(0, Math.min(cur.right, r.right) - Math.max(cur.left, r.left));
                crossGap = overlap > 0 ? 0 : Math.min(Math.abs(r.left - cur.right), Math.abs(cur.left - r.right));
            }
            var alignmentPenalty = overlap > 0 ? 0 : (crossGap * 2.8 + 40);
            var centerDelta = (dir === 'LEFT' || dir === 'RIGHT')
                ? Math.abs((r.top + r.height / 2) - (cur.top + cur.height / 2)) * 0.25
                : Math.abs((r.left + r.width / 2) - (cur.left + cur.width / 2)) * 0.25;
            return primaryGap + alignmentPenalty + centerDelta;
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
                var score = scoreCandidate(cur, r, dir);
                if (score < bestScore) {
                    bestScore = score;
                    best = el;
                }
            }

            if (best) {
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
                return 'MOVED';
            } else if (dir === 'UP') {
                if (scroller && scroller.scrollTop > 2) {
                    scroller.scrollBy({ top: -320, behavior: 'smooth' });
                    return 'MOVED';
                }
                if (window.scrollY > 2) {
                    window.scrollBy({ top: -320, behavior: 'smooth' });
                    return 'MOVED';
                }
                return scope.isModal ? 'MOVED' : 'AT_TOP';
            }
            return 'MOVED';
        };
    """.trimIndent()
}
