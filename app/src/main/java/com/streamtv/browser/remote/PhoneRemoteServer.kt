package com.streamtv.browser.remote

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Hardened LAN HTTP server + QR code generator for Phone-to-TV keyboard, remote control,
 * and full browser tool control (tabs, history, extensions, design, search engine, settings).
 * Uses a per-session random token, socket timeouts, request size caps, and a FIFO command queue.
 */
class PhoneRemoteServer(
    private val onUrlReceived: (String) -> Unit,
    private val onRemoteKeyReceived: (String) -> Unit,
    private val onCommandReceived: (action: String, value: String) -> Unit = { _, _ -> },
    private val stateProvider: () -> String = { "{}" }
) {

    private var serverSocket: ServerSocket? = null
    private val ioExecutor = Executors.newCachedThreadPool()
    private val commandQueue = Executors.newSingleThreadExecutor()
    @Volatile
    private var running = false

    private var sessionToken: String = ""

    var port: Int = 8787
        private set

    fun isRunning(): Boolean = running

    fun start(): String? {
        if (running) return getRemoteUrl()
        return try {
            sessionToken = generateToken()
            val socket = try {
                ServerSocket(8787)
            } catch (_: Exception) {
                ServerSocket(0)
            }
            serverSocket = socket
            port = socket.localPort
            running = true

            ioExecutor.execute {
                while (running) {
                    try {
                        val client = socket.accept()
                        client.soTimeout = SOCKET_TIMEOUT_MS
                        ioExecutor.execute { handleClient(client) }
                    } catch (_: Exception) {
                        if (!running) break
                    }
                }
            }
            getRemoteUrl()
        } catch (_: Exception) {
            null
        }
    }

    fun stop() {
        running = false
        sessionToken = ""
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    fun getRemoteUrl(): String? {
        val ip = getLocalIpv4() ?: return null
        return "http://$ip:$port/?token=$sessionToken"
    }

    fun generateQrBitmap(content: String, sizePx: Int = 512): Bitmap {
        val hints = mapOf(
            EncodeHintType.MARGIN to 2,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
        }
        return bitmap
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            try {
                sock.soTimeout = SOCKET_TIMEOUT_MS
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                val requestLine = readBoundedLine(reader, MAX_REQUEST_LINE_CHARS) ?: return
                if (requestLine.length >= MAX_REQUEST_LINE_CHARS) {
                    writeResponse(sock, "414 URI Too Long", "application/json", """{"error":"uri_too_long"}""")
                    return
                }

                // Drain and bound headers
                var headerBytes = 0
                while (true) {
                    val line = readBoundedLine(reader, MAX_HEADER_LINE_CHARS) ?: break
                    if (line.isEmpty()) break
                    headerBytes += line.length
                    if (headerBytes > MAX_HEADER_TOTAL_CHARS) {
                        writeResponse(sock, "431 Request Header Fields Too Large", "application/json", """{"error":"headers_too_large"}""")
                        return
                    }
                }

                val parts = requestLine.split(" ")
                val pathWithQuery = parts.getOrNull(1) ?: "/"
                val path = pathWithQuery.substringBefore("?")

                val providedToken = extractQueryParam(pathWithQuery, "token")
                if (providedToken == null && pathWithQuery.contains("token=")) {
                    writeResponse(sock, "400 Bad Request", "application/json", """{"error":"invalid_token_encoding"}""")
                    return
                }
                if (sessionToken.isEmpty() || providedToken != sessionToken) {
                    writeResponse(sock, "401 Unauthorized", "application/json", """{"error":"unauthorized"}""")
                    return
                }

                when (path) {
                    "/api/state" -> {
                        val stateJson = try {
                            stateProvider()
                        } catch (_: Exception) {
                            "{}"
                        }
                        writeResponse(sock, "200 OK", "application/json; charset=utf-8", stateJson)
                    }
                    "/api/url" -> {
                        val query = extractQueryParam(pathWithQuery, "q")
                        if (!query.isNullOrBlank() && query.length <= MAX_PARAM_CHARS) {
                            commandQueue.execute { onUrlReceived(query) }
                        }
                        writeResponse(sock, "200 OK", "application/json", """{"ok":true}""")
                    }
                    "/api/key" -> {
                        val key = extractQueryParam(pathWithQuery, "k")
                        if (!key.isNullOrBlank() && key.length <= 32) {
                            commandQueue.execute { onRemoteKeyReceived(key) }
                        }
                        writeResponse(sock, "200 OK", "application/json", """{"ok":true}""")
                    }
                    "/api/cmd" -> {
                        val action = extractQueryParam(pathWithQuery, "a")
                        val value = extractQueryParam(pathWithQuery, "v") ?: ""
                        if (!action.isNullOrBlank() && action.length <= 48 && value.length <= MAX_PARAM_CHARS) {
                            commandQueue.execute { onCommandReceived(action, value) }
                            writeResponse(sock, "200 OK", "application/json", """{"ok":true}""")
                        } else {
                            writeResponse(sock, "400 Bad Request", "application/json", """{"error":"bad_command"}""")
                        }
                    }
                    else -> {
                        writeResponse(sock, "200 OK", "text/html; charset=utf-8", buildRemoteHtml(sessionToken))
                    }
                }
            } catch (_: Exception) {
                try {
                    writeResponse(sock, "400 Bad Request", "application/json", """{"error":"bad_request"}""")
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun readBoundedLine(reader: BufferedReader, maxChars: Int): String? {
        val sb = StringBuilder()
        while (sb.length < maxChars) {
            val ch = reader.read()
            if (ch == -1) return if (sb.isEmpty()) null else sb.toString()
            if (ch == '\n'.code) break
            if (ch != '\r'.code) sb.append(ch.toChar())
        }
        return sb.toString()
    }

    private fun writeResponse(sock: Socket, status: String, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        sock.getOutputStream().apply {
            write(header.toByteArray(Charsets.UTF_8))
            write(bytes)
            flush()
        }
    }

    private fun generateToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun getLocalIpv4(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return null
            val candidates = mutableListOf<Pair<Int, String>>()
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                val name = intf.name.lowercase()
                if (name.startsWith("tun") || name.startsWith("tap") ||
                    name.startsWith("rmnet") || name.startsWith("ppp") ||
                    name.startsWith("dummy")
                ) continue
                for (addr in intf.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        val priority = when {
                            name.startsWith("wlan") -> 0
                            name.startsWith("eth") -> 1
                            ip.startsWith("192.168.") -> 2
                            ip.startsWith("10.") -> 3
                            else -> 4
                        }
                        candidates.add(priority to ip)
                    }
                }
            }
            candidates.minByOrNull { it.first }?.second
        } catch (_: Exception) {
            null
        }
    }

    private fun buildRemoteHtml(token: String): String = """
        <!DOCTYPE html>
        <html lang="en">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
          <title>StreamDeckTV Remote</title>
          <style>
            :root { --bg:#080B12; --surface:#151A26; --border:rgba(255,255,255,0.16); --accent:#30D178; --text:#F5F5F7; --text2:#A9B0BE; --radius:16px; }
            * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
            body { margin:0; padding:14px 14px 86px; background:var(--bg); color:var(--text); font-family:-apple-system,BlinkMacSystemFont,'Inter',system-ui,sans-serif; min-height:100vh; transition:background .25s,color .25s; }
            .top { display:flex; align-items:center; justify-content:space-between; gap:10px; margin-bottom:12px; }
            .brand { font-weight:800; font-size:18px; letter-spacing:-.02em; display:flex; align-items:center; gap:8px; }
            .dot { width:10px; height:10px; border-radius:50%; background:var(--accent); box-shadow:0 0 10px var(--accent); }
            .badge { font-size:11px; font-weight:700; padding:4px 10px; border-radius:999px; background:var(--surface); border:1px solid var(--border); color:var(--text2); }
            .urlbar { display:flex; gap:8px; margin-bottom:12px; }
            .urlbar input { flex:1; min-width:0; padding:12px 14px; border-radius:var(--radius); border:1px solid var(--border); background:var(--surface); color:var(--text); font-size:15px; outline:none; }
            .urlbar input:focus { border-color:var(--accent); }
            .btn { padding:12px 14px; border-radius:var(--radius); border:1px solid var(--border); background:var(--surface); color:var(--text); font-size:14px; font-weight:700; cursor:pointer; transition:transform .08s; }
            .btn:active { transform:scale(0.95); }
            .btn.accent { background:var(--accent); color:#000; border-color:transparent; }
            .now { font-size:12px; color:var(--text2); background:var(--surface); border:1px solid var(--border); border-radius:12px; padding:8px 12px; margin-bottom:12px; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
            .pane { display:none; }
            .pane.active { display:block; }
            .dpad { display:grid; grid-template-columns:repeat(3,1fr); gap:10px; max-width:300px; margin:16px auto; }
            .dpad button { height:68px; font-size:22px; border-radius:20px; }
            .dpad .ok { height:68px; font-size:16px; letter-spacing:.03em; }
            .quick { display:grid; grid-template-columns:repeat(4,1fr); gap:8px; margin-top:12px; }
            .card { background:var(--surface); border:1px solid var(--border); border-radius:14px; padding:12px; margin-bottom:10px; display:flex; align-items:center; justify-content:space-between; gap:10px; }
            .card-main { min-width:0; flex:1; }
            .card-title { font-size:14px; font-weight:700; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
            .card-sub { font-size:12px; color:var(--text2); white-space:nowrap; overflow:hidden; text-overflow:ellipsis; margin-top:2px; }
            .grid2 { display:grid; grid-template-columns:repeat(2,1fr); gap:10px; }
            .theme-btn { text-align:left; padding:12px; border-radius:14px; border:2px solid var(--border); background:var(--surface); color:var(--text); cursor:pointer; }
            .theme-btn.active { border-color:var(--accent); }
            .swatch { display:inline-block; width:12px; height:12px; border-radius:50%; margin-right:6px; vertical-align:middle; }
            .nav { position:fixed; left:0; right:0; bottom:0; display:grid; grid-template-columns:repeat(5,1fr); background:var(--surface); border-top:1px solid var(--border); padding:6px 4px 10px; backdrop-filter:blur(12px); }
            .nav button { background:none; border:0; color:var(--text2); font-size:11px; font-weight:700; padding:6px 2px; cursor:pointer; }
            .nav button.active { color:var(--accent); }
            .row { display:flex; gap:8px; flex-wrap:wrap; align-items:center; }
            .sec { font-size:12px; font-weight:700; color:var(--text2); text-transform:uppercase; letter-spacing:.06em; margin:14px 2px 8px; }
            .toast { position:fixed; top:12px; left:50%; transform:translateX(-50%); background:var(--accent); color:#000; padding:7px 14px; border-radius:999px; font-size:12px; font-weight:700; opacity:0; pointer-events:none; transition:opacity .2s; z-index:99; }
            .toast.show { opacity:1; }
          </style>
        </head>
        <body>
          <div class="toast" id="toast"></div>
          <div class="top">
            <div class="brand"><span class="dot"></span>StreamDeckTV</div>
            <div class="badge" id="modeBadge">Connected</div>
          </div>
          <div class="urlbar">
            <input id="q" type="text" placeholder="Search or enter URL..." />
            <button class="btn accent" onclick="sendUrl()">Go</button>
          </div>
          <div class="now" id="nowPlaying">Loading TV state…</div>

          <div class="pane active" id="pane-remote">
            <div class="dpad">
              <div></div><button class="btn" onclick="sendKey('UP')">▲</button><div></div>
              <button class="btn" onclick="sendKey('LEFT')">◀</button>
              <button class="btn accent ok" onclick="sendKey('OK')">OK</button>
              <button class="btn" onclick="sendKey('RIGHT')">▶</button>
              <div></div><button class="btn" onclick="sendKey('DOWN')">▼</button><div></div>
            </div>
            <div class="quick">
              <button class="btn" onclick="sendKey('BACK')">Back</button>
              <button class="btn" onclick="cmd('home','')">Home</button>
              <button class="btn" onclick="cmd('reload','')">Reload</button>
              <button class="btn" onclick="sendKey('PLAY_PAUSE')">Play</button>
            </div>
            <div class="quick">
              <button class="btn" onclick="sendKey('MENU')">Menu</button>
              <button class="btn" onclick="cmd('forward','')">Fwd</button>
              <button class="btn" onclick="cmd('cycle_input','')">Mode</button>
              <button class="btn" onclick="cmd('new_tab','')">+ Tab</button>
            </div>
          </div>

          <div class="pane" id="pane-tabs">
            <div class="row" style="justify-content:space-between;margin-bottom:10px;">
              <div class="sec" style="margin:0;">Open Tabs</div>
              <button class="btn accent" onclick="cmd('new_tab','')">+ New Tab</button>
            </div>
            <div id="tabsList"></div>
          </div>

          <div class="pane" id="pane-history">
            <div class="row" style="justify-content:space-between;margin-bottom:10px;">
              <div class="sec" style="margin:0;">History</div>
              <button class="btn" onclick="if(confirm('Clear browsing history?')) cmd('clear_history','')">Clear All</button>
            </div>
            <div id="historyList"></div>
          </div>

          <div class="pane" id="pane-design">
            <div class="sec">Designs (13)</div>
            <div class="grid2" id="themesList"></div>
            <div class="sec">Search Engine</div>
            <div class="grid2" id="enginesList"></div>
          </div>

          <div class="pane" id="pane-settings">
            <div class="card">
              <div class="card-main"><div class="card-title">Ad & Popup Blocker</div><div class="card-sub" id="adblockSub">—</div></div>
              <button class="btn accent" id="adblockBtn" onclick="cmd('toggle_adblock','')">Toggle</button>
            </div>
            <div class="card">
              <div class="card-main"><div class="card-title">Per-Site Zoom</div><div class="card-sub" id="zoomSub">100%</div></div>
              <div class="row">
                <button class="btn" onclick="cmd('zoom','-10')">−</button>
                <button class="btn" onclick="cmd('zoom','reset')">100%</button>
                <button class="btn" onclick="cmd('zoom','+10')">+</button>
              </div>
            </div>
            <div class="card">
              <div class="card-main"><div class="card-title">Navigation Mode</div><div class="card-sub" id="inputSub">Spatial D-pad</div></div>
              <button class="btn" onclick="cmd('cycle_input','')">Switch</button>
            </div>
            <div class="sec">Extensions</div>
            <div id="extList"></div>
          </div>

          <nav class="nav">
            <button class="active" data-p="remote" onclick="showPane('remote')">Remote</button>
            <button data-p="tabs" onclick="showPane('tabs')">Tabs</button>
            <button data-p="history" onclick="showPane('history')">History</button>
            <button data-p="design" onclick="showPane('design')">Design</button>
            <button data-p="settings" onclick="showPane('settings')">Tools</button>
          </nav>

          <script>
            var TOKEN = "$token";
            var lastState = null;
            function toast(msg){ var t=document.getElementById('toast'); t.textContent=msg; t.classList.add('show'); setTimeout(function(){ t.classList.remove('show'); }, 1200); }
            function showPane(name){
              document.querySelectorAll('.pane').forEach(function(p){ p.classList.remove('active'); });
              document.querySelectorAll('nav button').forEach(function(b){ b.classList.toggle('active', b.getAttribute('data-p')===name); });
              var el=document.getElementById('pane-'+name); if(el) el.classList.add('active');
              refreshState();
            }
            function api(path){
              return fetch(path + (path.indexOf('?')>=0?'&':'?') + 'token=' + encodeURIComponent(TOKEN)).then(function(r){ return r.ok ? r.json() : null; }).catch(function(){ return null; });
            }
            function sendUrl(){
              var inp=document.getElementById('q'); var v=inp.value.trim(); if(!v) return;
              api('/api/url?q=' + encodeURIComponent(v)).then(function(){ inp.value=''; toast('Opened on TV'); setTimeout(refreshState, 500); });
            }
            function sendKey(k){
              api('/api/key?k=' + encodeURIComponent(k)).then(function(){ if(k==='BACK') setTimeout(refreshState, 350); });
            }
            function cmd(a, v){
              api('/api/cmd?a=' + encodeURIComponent(a) + '&v=' + encodeURIComponent(v||'')).then(function(){ toast('Done'); setTimeout(refreshState, 300); });
            }
            function esc(s){ return String(s||'').replace(/[&<>"']/g, function(c){ return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]; }); }
            function applyTheme(t){
              if(!t) return;
              var r=document.documentElement.style;
              r.setProperty('--bg', t.bg); r.setProperty('--surface', t.surface); r.setProperty('--border', t.border);
              r.setProperty('--accent', t.accent); r.setProperty('--text', t.text); r.setProperty('--text2', t.text2);
              r.setProperty('--radius', Math.min(24, t.corner||14) + 'px');
              if (t.id === 'glass') {
                document.body.style.backgroundColor = '#0e1320';
                document.body.style.backgroundImage =
                  'radial-gradient(circle at 18% 32%, rgba(235, 65, 130, 0.78) 0%, transparent 45%),' +
                  'radial-gradient(circle at 82% 28%, rgba(115, 70, 245, 0.75) 0%, transparent 45%),' +
                  'radial-gradient(circle at 50% 98%, rgba(0, 195, 220, 0.65) 0%, transparent 42%)';
                document.body.style.backgroundSize = 'cover';
                document.body.style.backgroundRepeat = 'no-repeat';
              } else {
                document.body.style.backgroundImage = 'none';
                document.body.style.backgroundColor = t.bg;
              }
            }
            function refreshState(){
              api('/api/state').then(function(s){
                if(!s) return;
                lastState = s;
                applyTheme(s.theme);
                document.getElementById('modeBadge').textContent = (s.inputMode||'D-PAD');
                document.getElementById('nowPlaying').textContent = s.title ? (s.title + (s.url ? ' • ' + s.url : '')) : 'StreamDeckTV Home';
                document.getElementById('adblockSub').textContent = (s.adBlockEnabled ? 'ON' : 'OFF') + ' • ' + (s.blockedCount||0) + ' blocked';
                document.getElementById('adblockBtn').textContent = s.adBlockEnabled ? 'Disable' : 'Enable';
                document.getElementById('zoomSub').textContent = (s.zoom||100) + '%';
                document.getElementById('inputSub').textContent = s.inputMode || 'Spatial D-pad';

                var tl=document.getElementById('tabsList');
                tl.innerHTML = (s.tabs||[]).map(function(t,i){
                  return '<div class="card" onclick="cmd(\'switch_tab\',\''+i+'\')"><div class="card-main"><div class="card-title">'+(t.active?'● ':'')+esc(t.title)+'</div><div class="card-sub">'+esc(t.url||'Home')+'</div></div>'+(s.tabs.length>1?'<button class="btn" onclick="event.stopPropagation();cmd(\'close_tab\',\''+i+'\')">✕</button>':'')+'</div>';
                }).join('') || '<div class="card-sub">No open tabs</div>';

                var hl=document.getElementById('historyList');
                hl.innerHTML = (s.history||[]).map(function(h){
                  return '<div class="card" onclick="api(\'/api/url?q='+encodeURIComponent(h.url)+'\').then(function(){toast(\'Opened\')})"><div class="card-main"><div class="card-title">'+esc(h.title)+'</div><div class="card-sub">'+esc(h.url)+'</div></div></div>';
                }).join('') || '<div class="card-sub">No browsing history</div>';

                var th=document.getElementById('themesList');
                th.innerHTML = (s.themes||[]).map(function(x){
                  return '<button class="theme-btn'+(x.active?' active':'')+'" onclick="cmd(\'theme\',\''+esc(x.id)+'\')"><span class="swatch" style="background:'+esc(x.accent)+'"></span><strong>'+esc(x.label)+'</strong></button>';
                }).join('');

                var en=document.getElementById('enginesList');
                en.innerHTML = (s.engines||[]).map(function(e){
                  return '<button class="theme-btn'+(e.active?' active':'')+'" onclick="cmd(\'engine\',\''+esc(e.id)+'\')"><strong>'+esc(e.label)+'</strong></button>';
                }).join('');

                var ex=document.getElementById('extList');
                ex.innerHTML = (s.extensions||[]).map(function(e){
                  return '<div class="card"><div class="card-main"><div class="card-title">'+esc(e.name)+'</div><div class="card-sub">'+esc(e.match)+'</div></div><button class="btn'+(e.enabled?' accent':'')+'" onclick="cmd(\'toggle_ext\',\''+esc(e.id)+'\')">'+(e.enabled?'ON':'OFF')+'</button></div>';
                }).join('') || '<div class="card-sub">No extensions</div>';
              });
            }
            document.getElementById('q').addEventListener('keydown', function(e){ if(e.key==='Enter') sendUrl(); });
            refreshState();
            setInterval(refreshState, 5000);
          </script>
        </body>
        </html>
    """.trimIndent()

    companion object {
        private const val SOCKET_TIMEOUT_MS = 5_000
        private const val MAX_REQUEST_LINE_CHARS = 4_096
        private const val MAX_HEADER_LINE_CHARS = 4_096
        private const val MAX_HEADER_TOTAL_CHARS = 16_384
        private const val MAX_PARAM_CHARS = 2_048

        internal fun safeDecode(raw: String): String? {
            return try {
                URLDecoder.decode(raw, "UTF-8")
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: Exception) {
                null
            }
        }

        internal fun extractQueryParam(url: String, key: String): String? {
            val query = url.substringAfter("?", "")
            if (query.isEmpty()) return null
            return query.split("&").mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0 && pair.substring(0, idx) == key) {
                    safeDecode(pair.substring(idx + 1))
                } else null
            }.firstOrNull()
        }
    }
}
