package com.streamtv.browser.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * Configures WebView instances for 10-foot Android TV browsing.
 */
object TvWebViewFactory {

    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    @SuppressLint("SetJavaScriptEnabled")
    fun create(context: Context, useDesktopUa: Boolean = true): WebView {
        return WebView(context).apply {
            val webView = this
            setBackgroundColor(Color.parseColor("#0E1117"))
            isFocusable = true
            isFocusableInTouchMode = true

            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(webView, true)
            }

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                mediaPlaybackRequiresUserGesture = false
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = WebSettings.LOAD_DEFAULT
                if (useDesktopUa) {
                    userAgentString = DESKTOP_USER_AGENT
                }
            }

            if (useDesktopUa) {
                try {
                    if (androidx.webkit.WebViewFeature.isFeatureSupported(
                            androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT
                        )
                    ) {
                        androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                            this,
                            DESKTOP_MODE_JS,
                            setOf("*")
                        )
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Consistent desktop/PC browser hints for all tabs, popups, redirects, and iframes:
     * matches our X11; Linux x86_64 User-Agent (never reports Win32/Linux mismatch),
     * forces desktop pointer/hover media queries, and sets a 1280px viewport.
     */
    const val DESKTOP_MODE_JS = """
        (function(){
          if (window.__sdtvDesktopApplied) return;
          window.__sdtvDesktopApplied = true;
          try {
            Object.defineProperty(navigator, 'maxTouchPoints', { get: function(){ return 0; }, configurable: true });
            Object.defineProperty(navigator, 'platform', { get: function(){ return 'Linux x86_64'; }, configurable: true });
            if (navigator.userAgentData) {
              Object.defineProperty(navigator.userAgentData, 'mobile', { get: function(){ return false; }, configurable: true });
              Object.defineProperty(navigator.userAgentData, 'platform', { get: function(){ return 'Linux'; }, configurable: true });
            }
            if (window.matchMedia) {
              var origMM = window.matchMedia.bind(window);
              window.matchMedia = function(q) {
                var s = String(q || '').toLowerCase();
                if (s.indexOf('pointer: coarse') !== -1 || s.indexOf('hover: none') !== -1 || s.indexOf('any-pointer: coarse') !== -1) {
                  return { matches: false, media: q, onchange: null, addListener: function(){}, removeListener: function(){}, addEventListener: function(){}, removeEventListener: function(){}, dispatchEvent: function(){ return false; } };
                }
                if (s.indexOf('pointer: fine') !== -1 || s.indexOf('hover: hover') !== -1 || s.indexOf('any-pointer: fine') !== -1) {
                  return { matches: true, media: q, onchange: null, addListener: function(){}, removeListener: function(){}, addEventListener: function(){}, removeEventListener: function(){}, dispatchEvent: function(){ return false; } };
                }
                return origMM(q);
              };
            }
          } catch(e) {}
          document.addEventListener('DOMContentLoaded', function() {
            try {
              var meta = document.querySelector('meta[name="viewport"]');
              if (!meta) {
                meta = document.createElement('meta');
                meta.name = 'viewport';
                (document.head || document.documentElement).appendChild(meta);
              }
              var content = meta.getAttribute('content') || '';
              if (content.indexOf('width=device-width') !== -1 || content.trim() === '') {
                meta.setAttribute('content', 'width=1280, initial-scale=0.75');
              }
            } catch(e) {}
          });
        })();
    """
}
