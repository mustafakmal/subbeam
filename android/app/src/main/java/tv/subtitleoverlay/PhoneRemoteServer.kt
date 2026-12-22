package tv.subtitleoverlay

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Small web remote for the user's local network. */
internal class PhoneRemoteServer(
    private val service: SubtitleOverlayService,
    private val command: (String, Long) -> Unit,
    private val onStateChanged: (Boolean, String?) -> Unit
) {
    private val alive = AtomicBoolean(false)
    private val token = ByteArray(24).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(Locale.ROOT, it) }
    private val pairingCode = "%08d".format(Locale.ROOT, SecureRandom().nextInt(100_000_000))
    @Volatile private var server: ServerSocket? = null
    private var failedPairAttempts = 0
    private var pairingBlockedUntil = 0L

    fun pairingCode(): String = pairingCode

    fun start() {
        if (!alive.compareAndSet(false, true)) return
        Thread({
            try {
                ServerSocket(8765, 8, java.net.InetAddress.getByName("0.0.0.0")).use { socket ->
                    server = socket
                    onStateChanged(true, null)
                    while (alive.get()) {
                        val client = socket.accept()
                        Thread({ handle(client) }, "subtitle-phone-client").start()
                    }
                }
            } catch (error: Exception) {
                if (alive.getAndSet(false)) onStateChanged(false, error.message ?: error.javaClass.simpleName)
            } finally {
                server = null
            }
        }, "subtitle-phone-server").apply { isDaemon = true; start() }
    }

    fun stop() {
        alive.set(false)
        try { server?.close() } catch (_: Exception) { }
        server = null
        onStateChanged(false, null)
    }

    fun isRunning() = server?.let { it.isBound && !it.isClosed } == true

    fun addresses(): List<String> = try {
        Collections.list(NetworkInterface.getNetworkInterfaces()).asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { Collections.list(it.inetAddresses).asSequence() }
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && it.hostAddress?.startsWith("169.254.") != true }
            .mapNotNull { it.hostAddress }
            .distinct().toList()
    } catch (_: Exception) { emptyList() }

    private fun handle(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 120_000
            val input = client.getInputStream()
            val headerBytes = ByteArrayOutputStream()
            var marker = 0
            while (headerBytes.size() < 16_384) {
                val b = input.read()
                if (b < 0) return
                headerBytes.write(b)
                marker = when {
                    marker == 0 && b == 13 -> 1
                    marker == 1 && b == 10 -> 2
                    marker == 2 && b == 13 -> 3
                    marker == 3 && b == 10 -> 4
                    b == 13 -> 1
                    else -> 0
                }
                if (marker == 4) break
            }
            if (marker != 4) { respond(client, 400, "Bad Request", "bad headers"); return }
            val headerText = headerBytes.toString(Charsets.ISO_8859_1.name())
            val lines = headerText.split("\r\n")
            val request = lines.firstOrNull()?.split(' ') ?: emptyList()
            val method = request.getOrNull(0) ?: ""
            val path = request.getOrNull(1)?.substringBefore('?') ?: ""
            val headers = lines.drop(1).mapNotNull { line ->
                val index = line.indexOf(':')
                if (index <= 0) null else line.substring(0, index).trim().lowercase(Locale.ROOT) to line.substring(index + 1).trim()
            }.toMap()
            val length = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 4096) ?: 0
            val body = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(body, read, length - read)
                if (n < 0) break
                read += n
            }
            if (method == "GET" && path == "/") {
                val page = service.assets.open("phone_remote.html").bufferedReader().use { it.readText() }
                respond(client, 200, "OK", page, "text/html; charset=utf-8")
            } else if (method == "POST" && path == "/api/pair") {
                val code = try { JSONObject(String(body, 0, read, Charsets.UTF_8)).optString("code") }
                    catch (_: Exception) { "" }
                if (acceptPairingCode(code)) {
                    respond(client, 200, "OK", JSONObject().put("token", token).toString(), "application/json; charset=utf-8")
                } else {
                    respond(client, 403, "Forbidden", "{\"error\":\"Pairing code is incorrect or temporarily locked.\"}", "application/json; charset=utf-8")
                }
            } else if (method == "GET" && path == "/api/status") {
                if (!constantTimeEquals(token, headers["x-remote-token"] ?: "")) {
                    respond(client, 403, "Forbidden", "{\"error\":\"forbidden\"}", "application/json")
                    return
                }
                respond(client, 200, "OK", service.remoteStatus().toString(), "application/json; charset=utf-8")
            } else if (method == "GET" && path == "/api/opensubtitles/status") {
                if (!constantTimeEquals(token, headers["x-remote-token"] ?: "")) {
                    respond(client, 403, "Forbidden", "{\"error\":\"forbidden\"}", "application/json")
                    return
                }
                respond(client, 200, "OK", JSONObject().put("connected", service.openSubtitlesConnected()).toString(), "application/json; charset=utf-8")
            } else if (method == "POST" && path in setOf("/api/opensubtitles/search", "/api/opensubtitles/download")) {
                if (!constantTimeEquals(token, headers["x-remote-token"] ?: "")) {
                    respond(client, 403, "Forbidden", "{\"error\":\"forbidden\"}", "application/json")
                    return
                }
                try {
                    val data = JSONObject(String(body, 0, read, Charsets.UTF_8))
                    if (path.endsWith("/search")) {
                        val results = service.remoteSearchOpenSubtitles(
                            data.optString("query"), data.optString("language", "en"), data.optString("type", "movie")
                        )
                        respond(client, 200, "OK", JSONObject().put("results", results).toString(), "application/json; charset=utf-8")
                    } else {
                        val name = service.remoteDownloadOpenSubtitle(
                            data.optLong("fileId", 0L),
                            data.optString("title"),
                            data.optString("language")
                        )
                        respond(client, 200, "OK", JSONObject().put("ok", true).put("fileName", name).toString(), "application/json; charset=utf-8")
                    }
                } catch (error: Exception) {
                    respond(client, 400, "Bad Request", JSONObject().put("error", error.message ?: "OpenSubtitles request failed.").toString(), "application/json; charset=utf-8")
                }
            } else if (method == "POST" && path == "/api/control") {
                val supplied = headers["x-remote-token"] ?: ""
                if (!constantTimeEquals(token, supplied)) {
                    respond(client, 403, "Forbidden", "{\"error\":\"forbidden\"}", "application/json")
                    return
                }
                try {
                    val data = JSONObject(String(body, 0, read, Charsets.UTF_8))
                    val action = data.optString("action")
                    val allowed = setOf("back1", "back5", "back10", "forward1", "forward5", "forward10", "pause", "reset", "captions", "show", "hide", "offset", "offsetSet", "syncReset", "fontSize", "fontSizeSet", "fontColor", "backgroundColor", "fontColorArgb", "backgroundColorArgb", "preset", "preview", "test", "positionSet", "paddingSet", "clockSet", "autoSyncToggle", "recentSubtitleLoad", "calibrationMark", "calibrationCancel", "calibrationApply")
                    if (action !in allowed) throw IllegalArgumentException("unknown action")
                    command(action, data.optLong("amount", 0L))
                    respond(client, 200, "OK", "{\"ok\":true}", "application/json")
                } catch (_: Exception) {
                    respond(client, 400, "Bad Request", "{\"error\":\"invalid command\"}", "application/json")
                }
            } else respond(client, 404, "Not Found", "not found")
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    @Synchronized
    private fun acceptPairingCode(candidate: String): Boolean {
        val now = System.currentTimeMillis()
        if (now < pairingBlockedUntil) return false
        if (candidate.length == 8 && constantTimeEquals(pairingCode, candidate)) {
            failedPairAttempts = 0
            pairingBlockedUntil = 0L
            return true
        }
        failedPairAttempts++
        if (failedPairAttempts >= 5) {
            failedPairAttempts = 0
            pairingBlockedUntil = now + 60_000L
        }
        return false
    }

    private fun respond(socket: Socket, code: Int, reason: String, body: String, type: String = "text/plain; charset=utf-8") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n\r\n"
        socket.getOutputStream().apply { write(headers.toByteArray(Charsets.US_ASCII)); write(bytes); flush() }
    }
}
