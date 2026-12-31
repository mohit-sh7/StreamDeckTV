package com.streamtv.browser.browser

import android.os.Handler
import android.os.Looper
import android.webkit.WebView

/**
 * Part C: Double-press OK within 400 ms to toggle fullscreen on a playing video.
 * - Ignores key repeats from holding OK.
 * - Zero delay when no video is playing.
 * - Waits 400 ms before firing single OK while a video is playing so double-press doesn't also pause/click.
 * - Filters out small or muted autoplay ads when picking the main video.
 */
object DoublePressFullscreenHelper {

    const val DOUBLE_PRESS_WINDOW_MS = 400L
    const val MIN_MAIN_VIDEO_WIDTH = 240
    const val MIN_MAIN_VIDEO_HEIGHT = 135
    const val HINT_MESSAGE = "Press OK twice for full screen"
    const val MAX_HINT_SHOWS = 3

    /**
     * Pure-Kotlin video candidate check (unit-testable).
     */
    fun isLikelyMainVideo(width: Int, height: Int, muted: Boolean, paused: Boolean): Boolean {
        if (paused) return false
        if (width < MIN_MAIN_VIDEO_WIDTH || height < MIN_MAIN_VIDEO_HEIGHT) return false
        if (muted && width < 480) return false
        return true
    }

    /**
     * Pure-Kotlin timing/state machine (injectable clock for unit tests).
     */
    class Detector(private val windowMs: Long = DOUBLE_PRESS_WINDOW_MS) {
        enum class Outcome {
            IGNORE_REPEAT,
            IMMEDIATE_SINGLE,
            PENDING_SINGLE,
            DOUBLE_PRESS
        }

        private var lastTapMs: Long = -1L

        fun onOkDown(nowMs: Long, repeatCount: Int, isVideoPlaying: Boolean): Outcome {
            if (repeatCount > 0) return Outcome.IGNORE_REPEAT
            if (!isVideoPlaying) {
                lastTapMs = -1L
                return Outcome.IMMEDIATE_SINGLE
            }
            val prev = lastTapMs
            return if (prev >= 0L && (nowMs - prev) in 0L..windowMs) {
                lastTapMs = -1L
                Outcome.DOUBLE_PRESS
            } else {
                lastTapMs = nowMs
                Outcome.PENDING_SINGLE
            }
        }

        fun reset() {
            lastTapMs = -1L
        }
    }

    /**
     * Android Handler wrapper to defer single OK during the 400 ms double-press window.
     */
    class OkKeyController(
        private val handler: Handler = Handler(Looper.getMainLooper()),
        private val onSingleOk: () -> Unit,
        private val onDoubleOkFullscreen: () -> Unit
    ) {
        private val detector = Detector()
        private var pendingRunnable: Runnable? = null

        fun handleOkDown(
            repeatCount: Int,
            isVideoPlaying: Boolean,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            return when (detector.onOkDown(nowMs, repeatCount, isVideoPlaying)) {
                Detector.Outcome.IGNORE_REPEAT -> true
                Detector.Outcome.IMMEDIATE_SINGLE -> {
                    cancelPending()
                    onSingleOk()
                    true
                }
                Detector.Outcome.PENDING_SINGLE -> {
                    cancelPending()
                    val r = Runnable {
                        pendingRunnable = null
                        detector.reset()
                        onSingleOk()
                    }
                    pendingRunnable = r
                    handler.postDelayed(r, DOUBLE_PRESS_WINDOW_MS)
                    true
                }
                Detector.Outcome.DOUBLE_PRESS -> {
                    cancelPending()
                    onDoubleOkFullscreen()
                    true
                }
            }
        }

        fun cancelPending() {
            pendingRunnable?.let { handler.removeCallbacks(it) }
            pendingRunnable = null
        }
    }

    /**
     * Detects largest visible playing video (including same-origin iframes), ignoring small/muted ads.
     */
    val DETECT_PLAYING_VIDEO_JS = """
        (function(){
          function findBest(doc){
            var best=null, bestArea=0;
            try{
              doc.querySelectorAll('video').forEach(function(v){
                if(v.paused || v.ended) return;
                var r=v.getBoundingClientRect();
                if(r.width<$MIN_MAIN_VIDEO_WIDTH || r.height<$MIN_MAIN_VIDEO_HEIGHT) return;
                if(v.muted && r.width<480) return;
                var area=r.width*r.height;
                if(area>bestArea){ bestArea=area; best=v; }
              });
              doc.querySelectorAll('iframe').forEach(function(f){
                try{
                  if(f.contentDocument){
                    var sub=findBest(f.contentDocument);
                    if(sub && sub.area>bestArea){ bestArea=sub.area; best=sub.v; }
                  }
                }catch(e){}
              });
            }catch(e){}
            return best ? {v:best, area:bestArea} : null;
          }
          return !!findBest(document);
        })();
    """.trimIndent()

    /**
     * Toggles fullscreen on the largest playing video:
     * 1. Exits if already in native fullscreen or CSS-stretched mode.
     * 2. Tries the player's own fullscreen button first.
     * 3. Falls back to CSS stretching the video (or its iframe) to fill the viewport.
     */
    val TOGGLE_FULLSCREEN_JS = """
        (function(){
          if(document.fullscreenElement || document.webkitFullscreenElement){
            try{ (document.exitFullscreen || document.webkitExitFullscreen).call(document); }catch(e){}
            return 'exited_native';
          }
          if(window.__sdtvFsTarget){
            var t=window.__sdtvFsTarget, p=window.__sdtvFsPrev || {};
            t.style.position=p.position||''; t.style.top=p.top||''; t.style.left=p.left||'';
            t.style.width=p.width||''; t.style.height=p.height||''; t.style.zIndex=p.zIndex||'';
            t.style.background=p.background||''; t.style.objectFit=p.objectFit||'';
            window.__sdtvFsTarget=null; window.__sdtvFsPrev=null;
            return 'exited_css';
          }
          function findBestVideo(doc){
            var best=null, bestArea=0;
            try{
              doc.querySelectorAll('video').forEach(function(v){
                if(v.paused || v.ended) return;
                var r=v.getBoundingClientRect();
                if(r.width<$MIN_MAIN_VIDEO_WIDTH || r.height<$MIN_MAIN_VIDEO_HEIGHT) return;
                if(v.muted && r.width<480) return;
                var area=r.width*r.height;
                if(area>bestArea){ bestArea=area; best=v; }
              });
              doc.querySelectorAll('iframe').forEach(function(f){
                try{
                  if(f.contentDocument){
                    var sub=findBestVideo(f.contentDocument);
                    if(sub && sub.area>bestArea){ bestArea=sub.area; best=sub.v; }
                  }
                }catch(e){}
              });
            }catch(e){}
            return best ? {v:best, area:bestArea} : null;
          }
          function findFsButton(doc){
            var sel='.ytp-fullscreen-button, button[aria-label*="Full screen" i], button[aria-label*="Fullscreen" i], [data-testid*="fullscreen" i], .vjs-fullscreen-control';
            var b=doc.querySelector(sel);
            if(b) return b;
            var iframes=doc.querySelectorAll('iframe');
            for(var i=0;i<iframes.length;i++){
              try{
                if(iframes[i].contentDocument){
                  var sub=findFsButton(iframes[i].contentDocument);
                  if(sub) return sub;
                }
              }catch(e){}
            }
            return null;
          }
          var fsBtn=findFsButton(document);
          if(fsBtn){
            try{ fsBtn.click(); return 'clicked_button'; }catch(e){}
          }
          var bestEntry=findBestVideo(document);
          var best=bestEntry ? bestEntry.v : null;
          var bestArea=bestEntry ? bestEntry.area : 0;
          if(!best){
            document.querySelectorAll('iframe').forEach(function(f){
              var r=f.getBoundingClientRect();
              var area=r.width*r.height;
              if(r.width>=320 && r.height>=180 && area>bestArea){ bestArea=area; best=f; }
            });
          }
          if(!best) return 'none';
          window.__sdtvFsTarget=best;
          window.__sdtvFsPrev={
            position:best.style.position, top:best.style.top, left:best.style.left,
            width:best.style.width, height:best.style.height, zIndex:best.style.zIndex,
            background:best.style.background, objectFit:best.style.objectFit
          };
          best.style.position='fixed'; best.style.top='0'; best.style.left='0';
          best.style.width='100vw'; best.style.height='100vh'; best.style.zIndex='2147483647';
          best.style.background='#000'; best.style.objectFit='contain';
          return 'entered_css';
        })();
    """.trimIndent()

    val PROMPTABLE_VIDEO_JS = """
        (function(){
          if (document.fullscreenElement || document.webkitFullscreenElement || window.__sdtvFsTarget) return '';
          function onScreen(el){
            var w=el.ownerDocument.defaultView, r=el.getBoundingClientRect();
            for(var n=el;n&&n.nodeType===1;n=n.parentElement){
              var s=w.getComputedStyle(n);
              if(s.display==='none'||s.visibility==='hidden'||+s.opacity<0.1) return false;
            }
            var x=Math.max(0,Math.min(r.right,w.innerWidth)-Math.max(r.left,0));
            var y=Math.max(0,Math.min(r.bottom,w.innerHeight)-Math.max(r.top,0));
            if(!r.width||!r.height||x*y<r.width*r.height*0.6) return false;
            var hit=el.ownerDocument.elementFromPoint(
              (Math.max(r.left,0)+Math.min(r.right,w.innerWidth))/2,
              (Math.max(r.top,0)+Math.min(r.bottom,w.innerHeight))/2);
            var box=el;
            while(box.parentElement){
              var p=box.parentElement.getBoundingClientRect();
              if(p.width>r.width*1.2||p.height>r.height*1.3) break;
              box=box.parentElement;
            }
            return !!hit&&box.contains(hit);
          }
          function find(doc){
            var list=doc.querySelectorAll('video');
            for(var i=0;i<list.length;i++){
              var v=list[i], r=v.getBoundingClientRect();
              if(v.paused||v.ended||v.readyState<2) continue;
              if(v.muted||v.volume===0||v.loop) continue;
              if(v.duration<30) continue;
              if(r.width<480||r.height<270) continue;
              // Skip if video already fills the viewport (already in fullscreen)
              var win=doc.defaultView||window;
              if(r.width>=win.innerWidth*0.88&&r.height>=win.innerHeight*0.85) return '';
              if(onScreen(v)) return v.currentSrc||'video';
            }
            var f=doc.querySelectorAll('iframe');
            for(var j=0;j<f.length;j++){
              try{ if(f[j].contentDocument&&onScreen(f[j])){ var k=find(f[j].contentDocument); if(k) return k; } }catch(e){}
            }
            return '';
          }
          return find(document);
        })()
    """.trimIndent()

    fun detectPlayingVideo(webView: WebView, callback: (Boolean) -> Unit) {
        webView.evaluateJavascript(DETECT_PLAYING_VIDEO_JS) { res ->
            callback(res == "true")
        }
    }

    fun toggleFullscreen(webView: WebView, callback: ((String) -> Unit)? = null) {
        webView.evaluateJavascript(TOGGLE_FULLSCREEN_JS) { res ->
            callback?.invoke(res?.trim('"') ?: "none")
        }
    }
}
