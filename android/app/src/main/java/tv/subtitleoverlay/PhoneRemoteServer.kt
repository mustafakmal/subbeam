package tv.subtitleoverlay

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Small web remote for the user's local network. */
internal class PhoneRemoteServer(
    private val service: SubtitleOverlayService,
    private val command: (String, Long) -> Unit,
    private val onStateChanged: (Boolean, String?) -> Unit
) {
    companion object {
        private const val IDLE_TIMEOUT_MS = 30 * 60 * 1000L
        private const val ACCEPT_POLL_TIMEOUT_MS = 60_000
        private const val MAX_SUBTITLE_UPLOAD_BYTES = 5 * 1024 * 1024
    }

    private val alive = AtomicBoolean(false)
    private val token = ByteArray(24).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(Locale.ROOT, it) }
    private val pairingCode = "%08d".format(Locale.ROOT, SecureRandom().nextInt(100_000_000))
    @Volatile private var server: ServerSocket? = null
    private var failedPairAttempts = 0
    private var pairingBlockedUntil = 0L
    private var pairingUsed = false
    @Volatile private var pairedClientAddress: String? = null
    @Volatile private var lastActivityAt = System.currentTimeMillis()
    private val requestHistory = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val clients = ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8))

    fun pairingCode(): String = pairingCode

    fun start() {
        if (!alive.compareAndSet(false, true)) return
        Thread({
            try {
                ServerSocket(8765, 8, java.net.InetAddress.getByName("0.0.0.0")).use { socket ->
                    server = socket
                    socket.soTimeout = ACCEPT_POLL_TIMEOUT_MS
                    lastActivityAt = System.currentTimeMillis()
                    onStateChanged(true, null)
                    while (alive.get()) {
                        val client = try {
                            socket.accept()
                        } catch (_: SocketTimeoutException) {
                            if (System.currentTimeMillis() - lastActivityAt >= IDLE_TIMEOUT_MS) stop()
                            continue
                        }
                        try {
                            clients.execute { handle(client) }
                        } catch (_: RejectedExecutionException) {
                            client.close()
                        }
                    }
                }
            } catch (error: Exception) {
                if (alive.getAndSet(false)) onStateChanged(false, error.message ?: error.javaClass.simpleName)
            } finally {
                server = null
                clients.shutdownNow()
            }
        }, "subtitle-phone-server").apply { isDaemon = true; start() }
    }

    fun stop() {
        alive.set(false)
        try { server?.close() } catch (_: Exception) { }
        server = null
        clients.shutdownNow()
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
            client.soTimeout = 5_000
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
            if (request.size != 3 || request[2] != "HTTP/1.1") {
                respond(client, 400, "Bad Request", "bad request line"); return
            }
            val method = request.getOrNull(0) ?: ""
            val path = request.getOrNull(1)?.substringBefore('?') ?: ""
            val headers = lines.drop(1).mapNotNull { line ->
                val index = line.indexOf(':')
                if (index <= 0) null else line.substring(0, index).trim().lowercase(Locale.ROOT) to line.substring(index + 1).trim()
            }.toMap()
            if (!validHost(headers["host"].orEmpty()) || !validOrigin(headers["origin"], headers["host"].orEmpty())) {
                respond(client, 403, "Forbidden", "invalid host or origin"); return
            }
            val isSubtitleUpload = method == "POST" && path == "/api/subtitle/upload"
            val maxBodyLength = if (isSubtitleUpload) MAX_SUBTITLE_UPLOAD_BYTES else 4096
            val lengthValue = headers["content-length"]?.toIntOrNull() ?: 0
            if (lengthValue < 0 || lengthValue > maxBodyLength || (isSubtitleUpload && lengthValue == 0)) {
                respond(client, 413, "Content Too Large", "request too large"); return
            }
            if (isSubtitleUpload) {
                if (!allowRequest(client.inetAddress.hostAddress.orEmpty(), 6)) {
                    respond(client, 429, "Too Many Requests", "subtitle upload limit reached"); return
                }
                if (!isAuthorized(client, headers["x-remote-token"] ?: "")) {
                    respond(client, 403, "Forbidden", "{\"error\":\"forbidden\"}", "application/json")
                    return
                }
                if (!headers["content-type"].orEmpty().startsWith("application/octet-stream", ignoreCase = true)) {
                    respond(client, 415, "Unsupported Media Type", "{\"error\":\"Choose an SRT file to upload.\"}", "application/json")
                    return
                }
            }
            val length = lengthValue
            val body = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(body, read, length - read)
                if (n < 0) break
                read += n
            }
            if (read != length) { respond(client, 400, "Bad Request", "incomplete request body"); return }
            if (method == "GET" && path == "/") {
                val page = service.assets.open("phone_remote.html").bufferedReader().use { it.readText() }
                respond(client, 200, "OK", page, "text/html; charset=utf-8")
            } else if (method == "POST" && path == "/api/pair") {
                if (!allowRequest(client.inetAddress.hostAddress.orEmpty(), 10)) {
                    respond(client, 429, "Too Many Requests", "too many pairing attempts"); return
                }
                val code = try { JSONObject(String(body, 0, read, Charsets.UTF_8)).optString("code") }
                    catch (_: Exception) { "" }
                if (acceptPairingCode(code)) {
                    lastActivityAt = System.currentTimeMillis()
                    pairedClientAddress = client.inetAddress.hostAddress
                    respond(client, 200, "OK", JSONObject().put("token", token).toString(), "application/json; charset=utf-8")
                } else {
                    respond(client, 403, "Forbidden", "{\"error\":\"Pairing code is incorrect or temporarily locked.\"}", "application/json; charset=utf-8")
                }
            } else if (method == "GET" && path == "/api/status") {
                if (!allowRequest(client.inetAddress.hostAddress.orEmpty(), 180)) {
                    respond(client, 429, "Too Many Requests", "too many requests"); return
                }
                if (!isAuthorized(client, headers["x-remote-token"] ?: "")) {
                    respond(client, 403, "Forbidden", "{\"error\":\"forbidden\"}", "application/json")
                    return
                }
                respond(client, 200, "OK", service.remoteStatus().toString(), "application/json; charset=utf-8")
            } else if (isSubtitleUpload) {
                try {
                    val encodedName = headers["x-subtitle-filename"].orEmpty()
                    val fileName = java.net.URLDecoder.decode(encodedName, Charsets.UTF_8.name())
                    val name = service.remoteImportSubtitle(fileName, body)
                    respond(client, 200, "OK", JSONObject().put("ok", true).put("fileName", name).toString(), "application/json; charset=utf-8")
                } catch (error: Exception) {
                    respond(client, 400, "Bad Request", JSONObject().put("error", error.message ?: "Could not load that SRT file.").toString(), "application/json; charset=utf-8")
                }
            } else if (method == "GET" && path == "/api/opensubtitles/status") {
                if (!allowRequest(client.inetAddress.hostAddress.orEmpty(), 180)) {
                    respond(client, 429, "Too Many Requests", "too many requests"); return
                }
                if (!isAuthorized(client, headers["x-remote-token"] ?: "")) {
                    respond(client, 403, "Forbidden", "{\"error\":\"forbidden\"}", "application/json")
                    return
                }
                respond(client, 200, "OK", JSONObject().put("connected", service.openSubtitlesConnected()).toString(), "application/json; charset=utf-8")
            } else if (method == "POST" && path in setOf("/api/opensubtitles/search", "/api/opensubtitles/download")) {
                if (!allowRequest(client.inetAddress.hostAddress.orEmpty(), 12)) {
                    respond(client, 429, "Too Many Requests", "OpenSubtitles request limit reached"); return
                }
                if (!isAuthorized(client, headers["x-remote-token"] ?: "")) {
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
                if (!allowRequest(client.inetAddress.hostAddress.orEmpty(), 180)) {
                    respond(client, 429, "Too Many Requests", "too many requests"); return
                }
                val supplied = headers["x-remote-token"] ?: ""
                if (!isAuthorized(client, supplied)) {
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

    private fun validHost(hostHeader: String): Boolean {
        val host = hostHeader.trim().lowercase(Locale.ROOT)
        if (host == "127.0.0.1:8765" || host == "localhost:8765") return true
        if (!host.endsWith(":8765")) return false
        val address = host.removeSuffix(":8765").removePrefix("[").removeSuffix("]")
        return address in addresses().map { it.lowercase(Locale.ROOT) }
    }

    private fun validOrigin(origin: String?, host: String): Boolean {
        if (origin.isNullOrBlank()) return true
        return origin.trim().trimEnd('/').equals("http://${host.trim()}", ignoreCase = true)
    }

    private fun isAuthorized(client: Socket, supplied: String): Boolean {
        val authorized = client.inetAddress.hostAddress == pairedClientAddress && constantTimeEquals(token, supplied)
        if (authorized) lastActivityAt = System.currentTimeMillis()
        return authorized
    }

    @Synchronized
    private fun allowRequest(client: String, limit: Int): Boolean {
        val now = System.currentTimeMillis()
        if (requestHistory.size > 64) requestHistory.entries.removeIf { (_, times) ->
            synchronized(times) { times.isEmpty() || now - times.last() > 60_000L }
        }
        val times = requestHistory.computeIfAbsent(client) { ArrayDeque() }
        synchronized(times) {
            while (times.isNotEmpty() && now - times.first() >= 60_000L) times.removeFirst()
            if (times.size >= limit) return false
            times.addLast(now)
            return true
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
        if (pairingUsed || now < pairingBlockedUntil) return false
        if (candidate.length == 8 && constantTimeEquals(pairingCode, candidate)) {
            failedPairAttempts = 0
            pairingBlockedUntil = 0L
            pairingUsed = true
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
        val headers = "HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'self'; connect-src 'self'; img-src 'self' https://*.opensubtitles.com; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'\r\n\r\n"
        socket.getOutputStream().apply { write(headers.toByteArray(Charsets.US_ASCII)); write(bytes); flush() }
    }
}
