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
 * Lightweight LAN HTTP server + QR code generator for Phone-to-TV keyboard and remote control.
 * Requires a per-session random token on every request.
 */
class PhoneRemoteServer(
    private val onUrlReceived: (String) -> Unit,
    private val onRemoteKeyReceived: (String) -> Unit
) {

    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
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

            executor.execute {
                while (running) {
                    try {
                        val client = socket.accept()
                        executor.execute { handleClient(client) }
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
            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            val pathWithQuery = parts.getOrNull(1) ?: "/"

            val providedToken = extractQueryParam(pathWithQuery, "token")
            if (sessionToken.isEmpty() || providedToken != sessionToken) {
                writeResponse(sock, "401 Unauthorized", "application/json", """{"error":"unauthorized"}""")
                return
            }

            when {
                pathWithQuery.startsWith("/api/url") -> {
                    val query = extractQueryParam(pathWithQuery, "q")
                    if (!query.isNullOrBlank()) {
                        onUrlReceived(query)
                    }
                    writeResponse(sock, "200 OK", "application/json", """{"ok":true}""")
                }
                pathWithQuery.startsWith("/api/key") -> {
                    val key = extractQueryParam(pathWithQuery, "k")
                    if (!key.isNullOrBlank()) {
                        onRemoteKeyReceived(key)
                    }
                    writeResponse(sock, "200 OK", "application/json", """{"ok":true}""")
                }
                else -> {
                    writeResponse(sock, "200 OK", "text/html; charset=utf-8", buildRemoteHtml(sessionToken))
                }
            }
        }
    }

    private fun writeResponse(sock: Socket, status: String, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        sock.getOutputStream().apply {
            write(header.toByteArray(Charsets.UTF_8))
            write(bytes)
            flush()
        }
    }

    private fun extractQueryParam(url: String, key: String): String? {
        val query = url.substringAfter("?", "")
        if (query.isEmpty()) return null
        return query.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0 && pair.substring(0, idx) == key) {
                URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            } else null
        }.firstOrNull()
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
        <html>
        <head>
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
          <title>StreamDeckTV Phone Remote</title>
          <style>
            body { font-family: system-ui, sans-serif; background: #0B0F17; color: #F8FAFC; margin: 0; padding: 20px; text-align: center; }
            h2 { color: #00D4FF; margin-bottom: 16px; }
            .row { display: flex; gap: 8px; margin-bottom: 18px; }
            input { flex: 1; padding: 14px; border-radius: 10px; border: 1px solid #2B374F; background: #141B29; color: #fff; font-size: 16px; }
            button { padding: 14px 18px; border-radius: 10px; border: 1px solid #2B374F; background: #1E293B; color: #fff; font-size: 16px; font-weight: 600; cursor: pointer; }
            button.primary { background: #00D4FF; color: #0B0F17; border: none; }
            .dpad { display: grid; grid-template-columns: repeat(3, 82px); gap: 10px; justify-content: center; margin: 22px auto; }
            .dpad button { height: 64px; font-size: 20px; }
          </style>
        </head>
        <body>
          <h2>StreamDeckTV Remote</h2>
          <div class="row">
            <input id="q" type="text" placeholder="Enter URL or search query..." />
            <button class="primary" onclick="sendUrl()">Go</button>
          </div>
          <div class="dpad">
            <div></div><button onclick="sendKey('UP')">▲</button><div></div>
            <button onclick="sendKey('LEFT')">◀</button>
            <button class="primary" onclick="sendKey('OK')">OK</button>
            <button onclick="sendKey('RIGHT')">▶</button>
            <div></div><button onclick="sendKey('DOWN')">▼</button><div></div>
          </div>
          <div class="row" style="justify-content:center;">
            <button onclick="sendKey('BACK')">Back</button>
            <button onclick="sendKey('PLAY_PAUSE')">Play/Pause</button>
            <button onclick="sendKey('MENU')">Menu</button>
          </div>
          <script>
            var TOKEN = "$token";
            function sendUrl(){
              var v = document.getElementById('q').value.trim();
              if(!v) return;
              fetch('/api/url?token=' + encodeURIComponent(TOKEN) + '&q=' + encodeURIComponent(v));
              document.getElementById('q').value = '';
            }
            function sendKey(k){
              fetch('/api/key?token=' + encodeURIComponent(TOKEN) + '&k=' + encodeURIComponent(k));
            }
            document.getElementById('q').addEventListener('keydown', function(e){ if(e.key==='Enter') sendUrl(); });
          </script>
        </body>
        </html>
    """.trimIndent()
}
