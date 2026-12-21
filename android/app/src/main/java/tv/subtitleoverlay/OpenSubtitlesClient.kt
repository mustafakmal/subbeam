package tv.subtitleoverlay

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

internal data class OpenSubtitlesSession(val token: String, val baseUrl: String)
internal data class OpenSubtitleChoice(
    val fileId: Long,
    val fileName: String,
    val language: String,
    val release: String,
    val downloads: Int,
    val hearingImpaired: Boolean
) {
    fun displayName(): String = buildString {
        append(release.ifBlank { fileName })
        append(" · ").append(language.uppercase())
        append(" · ").append(downloads).append(" downloads")
        if (hearingImpaired) append(" · SDH")
    }
}
internal data class OpenSubtitleGroup(
    val id: String,
    val title: String,
    val year: String,
    val type: String,
    val coverUrl: String,
    val files: List<OpenSubtitleChoice>
) {
    fun displayName(): String = buildString {
        append(title.ifBlank { "Unknown title" })
        if (year.isNotBlank()) append(" (").append(year).append(")")
        append(" · ").append(files.size).append(" subtitles")
    }
}
internal data class DownloadedOpenSubtitle(val fileName: String, val bytes: ByteArray)

/** Small client for OpenSubtitles.com's REST API. */
internal class OpenSubtitlesClient {
    private val userAgent = "SubtitleOverlayTV v${BuildConfig.VERSION_NAME}"
    private val defaultBase = "https://api.opensubtitles.com/api/v1"

    fun login(username: String, password: String): OpenSubtitlesSession {
        val response = request(
            URL("$defaultBase/login"), "POST",
            JSONObject().put("username", username).put("password", password).toString()
        )
        val json = JSONObject(response.toString(Charsets.UTF_8))
        val token = json.optString("token")
        if (token.isBlank()) throw IOException("OpenSubtitles did not return a login token.")
        val host = json.optString("base_url", "api.opensubtitles.com")
            .removePrefix("https://").removePrefix("http://").trimEnd('/')
        if (host != "api.opensubtitles.com" && host != "vip-api.opensubtitles.com") throw IOException("OpenSubtitles returned an unexpected API address.")
        return OpenSubtitlesSession(token, "https://$host/api/v1")
    }

    fun search(baseUrl: String, query: String, language: String, type: String): List<OpenSubtitleGroup> {
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val encodedLanguage = URLEncoder.encode(language, "UTF-8")
        val url = URL("${normalizeBase(baseUrl)}/subtitles?query=$encodedQuery&languages=$encodedLanguage&type=${URLEncoder.encode(type, "UTF-8")}&order_by=download_count&order_direction=desc&limit=30")
        val json = JSONObject(request(url, "GET").toString(Charsets.UTF_8))
        val data = json.optJSONArray("data") ?: JSONArray()
        data class GroupBuilder(
            val id: String, val title: String, val year: String, val type: String,
            var coverUrl: String, val files: LinkedHashMap<Long, OpenSubtitleChoice>
        )
        val groups = linkedMapOf<String, GroupBuilder>()
        for (i in 0 until data.length()) {
            val attributes = data.optJSONObject(i)?.optJSONObject("attributes") ?: continue
            val files = attributes.optJSONArray("files") ?: continue
            val feature = attributes.optJSONObject("feature_details")
            val languageName = attributes.optString("language", language)
            val downloads = attributes.optInt("download_count", 0)
            val sdh = attributes.optBoolean("hearing_impaired", false)
            val featureType = feature?.optString("feature_type", "").orEmpty()
            val wantedType = if (type == "movie") "movie" else "episode"
            if (featureType.isNotBlank() && when (wantedType) {
                "movie" -> !featureType.equals("Movie", true)
                else -> !(featureType.equals("Episode", true) || featureType.equals("Tvshow", true))
            }) continue
            val isEpisode = wantedType == "episode"
            val title = if (isEpisode) feature?.optString("parent_title", "").orEmpty()
                .ifBlank { feature?.optString("title", "").orEmpty() }
            else feature?.optString("title", "").orEmpty()
                .ifBlank { feature?.optString("movie_name", "").orEmpty() }
            val year = feature?.optString("year", "").orEmpty().takeUnless { it == "null" }.orEmpty()
            val groupId = if (isEpisode) feature?.optString("parent_feature_id", "").orEmpty()
                .ifBlank { "show:${title.lowercase()}:$year" }
            else feature?.optString("feature_id", "").orEmpty()
                .ifBlank { "movie:${title.lowercase()}:$year" }
            val related = attributes.optJSONArray("related_links") ?: JSONArray()
            val coverUrl = (0 until related.length()).asSequence()
                .mapNotNull { related.optJSONObject(it)?.optString("img_url") }
                .firstOrNull { it.startsWith("https://") }.orEmpty()
            val group = groups.getOrPut(groupId) {
                GroupBuilder(groupId, title.ifBlank { query }, year, if (isEpisode) "episode" else "movie", coverUrl, linkedMapOf())
            }
            if (group.coverUrl.isBlank()) group.coverUrl = coverUrl
            for (j in 0 until files.length()) {
                val file = files.optJSONObject(j) ?: continue
                val id = file.optString("file_id").toLongOrNull() ?: continue
                val name = file.optString("file_name", "subtitle.srt")
                val label = attributes.optString("release", "").ifBlank { name.substringBeforeLast('.', name) }
                group.files.putIfAbsent(id, OpenSubtitleChoice(id, name, languageName, label, downloads, sdh))
            }
        }
        return groups.values.mapNotNull { group ->
            val files = group.files.values.toList()
            if (files.isEmpty()) null else OpenSubtitleGroup(group.id, group.title, group.year, group.type, group.coverUrl, files)
        }
    }

    fun download(token: String, baseUrl: String, fileId: Long): DownloadedOpenSubtitle {
        val body = JSONObject().put("file_id", fileId).put("sub_format", "srt").toString()
        val json = JSONObject(request(URL("${normalizeBase(baseUrl)}/download"), "POST", body, token).toString(Charsets.UTF_8))
        val link = json.optString("link")
        if (link.isBlank()) throw IOException(json.optString("message", "OpenSubtitles returned no download link."))
        val name = json.optString("file_name", "opensubtitles-$fileId.srt")
        val connection = (URL(link).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", userAgent)
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("Subtitle file download failed (HTTP $code).")
            val bytes = connection.inputStream.use { it.readBytes() }
            return DownloadedOpenSubtitle(name, unpack(bytes))
        } finally { connection.disconnect() }
    }

    private fun request(url: URL, method: String, body: String? = null, token: String? = null): ByteArray {
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Api-Key", BuildConfig.OPENSUBTITLES_API_KEY)
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            if (!token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) {
                val message = try { JSONObject(bytes.toString(Charsets.UTF_8)).optString("message") } catch (_: Exception) { "" }
                throw IOException(message.ifBlank { "OpenSubtitles request failed (HTTP $code)." })
            }
            return bytes
        } finally { connection.disconnect() }
    }

    private fun normalizeBase(baseUrl: String): String {
        val clean = baseUrl.trim().trimEnd('/')
        return if (clean.endsWith("/api/v1")) clean else "$clean/api/v1"
    }

    private fun unpack(bytes: ByteArray): ByteArray {
        if (bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.endsWith(".srt", true)) {
                        val output = ByteArrayOutputStream()
                        zip.copyTo(output)
                        return output.toByteArray()
                    }
                }
            }
            throw IOException("The downloaded archive did not contain an SRT file.")
        }
        if (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
            return GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
        }
        return bytes
    }
}
