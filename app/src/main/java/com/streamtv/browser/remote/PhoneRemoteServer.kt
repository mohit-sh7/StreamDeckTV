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
    private val pageTemplate: String,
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

    /**
     * Generates the pairing URL embedding the active session token.
     * Returns null when no non-loopback IPv4 address is available (e.g. offline).
     */
    fun getRemoteUrl(): String? {
        val ip = getLocalIpv4() ?: return null
        return "http://$ip:$port/?token=$sessionToken"
    }

    /**
     * Encodes the pairing URL into an RGB_565 QR bitmap with medium error correction
     * so phones can scan it cleanly from a TV screen across a living room.
     */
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

                // Reject malformed percent-encoding separately so clients receive 400 rather than 401
                val providedToken = extractQueryParam(pathWithQuery, "token")
                if (providedToken == null && pathWithQuery.contains("token=")) {
                    writeResponse(sock, "400 Bad Request", "application/json", """{"error":"invalid_token_encoding"}""")
                    return
                }
                // Enforce per-session token on every route to prevent unauthorized LAN control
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
                        writeResponse(sock, "200 OK", "text/html; charset=utf-8", pageTemplate.replace("__TOKEN__", sessionToken))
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
