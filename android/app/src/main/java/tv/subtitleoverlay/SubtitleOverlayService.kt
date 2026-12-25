package tv.subtitleoverlay

import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.abs

class SubtitleOverlayService : Service() {
    companion object {
        const val LOAD = "tv.subtitleoverlay.LOAD"
        const val PLAY = "tv.subtitleoverlay.PLAY"
        const val PAUSE = "tv.subtitleoverlay.PAUSE"
        const val RESET = "tv.subtitleoverlay.RESET"
        const val OFFSET = "tv.subtitleoverlay.OFFSET"
        const val VISIBILITY = "tv.subtitleoverlay.VISIBILITY"
        const val SEEK = "tv.subtitleoverlay.SEEK"
        const val TOGGLE_PLAY = "tv.subtitleoverlay.TOGGLE_PLAY"
        const val START_REMOTE = "tv.subtitleoverlay.START_REMOTE"
        const val STOP_REMOTE = "tv.subtitleoverlay.STOP_REMOTE"
        const val ADJUST_FONT_SIZE = "tv.subtitleoverlay.ADJUST_FONT_SIZE"
        const val SET_FONT_COLOR = "tv.subtitleoverlay.SET_FONT_COLOR"
        const val SET_BACKGROUND_COLOR = "tv.subtitleoverlay.SET_BACKGROUND_COLOR"
        const val SET_FONT_COLOR_ARGB = "tv.subtitleoverlay.SET_FONT_COLOR_ARGB"
        const val SET_BACKGROUND_COLOR_ARGB = "tv.subtitleoverlay.SET_BACKGROUND_COLOR_ARGB"
        const val SET_FONT_SIZE = "tv.subtitleoverlay.SET_FONT_SIZE"
        const val APPLY_PRESET = "tv.subtitleoverlay.APPLY_PRESET"
        const val PREVIEW = "tv.subtitleoverlay.PREVIEW"
        const val SET_VERTICAL_POSITION = "tv.subtitleoverlay.SET_VERTICAL_POSITION"
        const val SET_BACKGROUND_PADDING = "tv.subtitleoverlay.SET_BACKGROUND_PADDING"
        const val SET_CLOCK = "tv.subtitleoverlay.SET_CLOCK"
        const val AUTO_SYNC = "tv.subtitleoverlay.AUTO_SYNC"
        val FONT_COLOR_NAMES = arrayOf("White", "Yellow", "Cyan", "Lime", "Pink")
        val FONT_COLORS = intArrayOf(Color.WHITE, Color.rgb(255, 241, 118), Color.rgb(128, 222, 234), Color.rgb(194, 242, 118), Color.rgb(255, 128, 171))
        val BACKGROUND_COLOR_NAMES = arrayOf("Transparent", "Black", "Charcoal", "Navy", "Brown")
        val BACKGROUND_COLORS = intArrayOf(Color.TRANSPARENT, Color.argb(205, 0, 0, 0), Color.argb(220, 35, 38, 45), Color.argb(220, 20, 48, 68), Color.argb(220, 62, 38, 28))
        data class AppearancePreset(val name: String, val fontSize: Int, val fontColor: Int, val backgroundColor: Int)
        val APPEARANCE_PRESETS = listOf(
            AppearancePreset("Classic Streaming", 32, Color.WHITE, Color.argb(190, 0, 0, 0)),
            AppearancePreset("Netflix", 32, Color.WHITE, Color.argb(210, 0, 0, 0)),
            AppearancePreset("Amazon Prime", 32, Color.WHITE, Color.argb(210, 15, 38, 64)),
            AppearancePreset("High Contrast", 34, Color.YELLOW, Color.argb(235, 0, 0, 0)),
            AppearancePreset("Minimal", 32, Color.WHITE, Color.TRANSPARENT)
        )
    }

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("subtitle_overlay", MODE_PRIVATE) }
    private val openSubtitlesClient by lazy { OpenSubtitlesClient() }
    private var wm: WindowManager? = null
    private var label: TextView? = null
    private var overlayContainer: FrameLayout? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    @Volatile private var cues: List<Cue> = emptyList()
    @Volatile private var activeSyncProfileKey: String? = null
    @Volatile private var elapsedAtAnchor = 0.0
    @Volatile private var anchorTime = 0L
    @Volatile private var lastPlaybackPersistAt = 0L
    @Volatile private var playing = false
    @Volatile private var offset = 0.0
    @Volatile private var isVisible = true
    @Volatile private var mediaSyncApp: String? = null
    @Volatile private var mediaSyncTitle: String? = null
    private var lastMediaSessionPollAt = 0L
    private var remoteServer: PhoneRemoteServer? = null
    private var previewEnabled = false
    private var subtitleBackgroundVisible: Boolean? = null
    private var connectionMessage: String? = null
    private val clearConnectionMessage = Runnable { connectionMessage = null; applySubtitleAppearance(); render() }

    private val ticker = object : Runnable {
        override fun run() {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastMediaSessionPollAt >= 600L) {
                lastMediaSessionPollAt = now
                syncFromMediaSession()
            }
            if (playing) {
                render()
                persistPlaybackState()
            }
            handler.postDelayed(this, 120)
        }
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        loadCues()
        elapsedAtAnchor = prefs.getLong("subtitle_clock_ms", 0L).coerceIn(0L, 172_800_000L) / 1000.0
        offset = prefs.getLong("subtitle_sync_offset_ms", 0L).coerceIn(-60_000L, 60_000L) / 1000.0
        restoreSubtitleSyncProfile()
        anchorTime = android.os.SystemClock.elapsedRealtime()
        playing = false
        previewEnabled = prefs.getBoolean("preview_enabled", false)
        if (Settings.canDrawOverlays(this)) createOverlay()
        handler.post(ticker)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            LOAD -> {
                loadCues()
                elapsedAtAnchor = prefs.getLong("subtitle_clock_ms", 0L).coerceIn(0L, 172_800_000L) / 1000.0
                offset = prefs.getLong("subtitle_sync_offset_ms", 0L).coerceIn(-60_000L, 60_000L) / 1000.0
                restoreSubtitleSyncProfile()
                anchorTime = android.os.SystemClock.elapsedRealtime()
                playing = false
                ensureOverlay()
                render()
            }
            PLAY -> { anchorTime = android.os.SystemClock.elapsedRealtime(); playing = true; ensureOverlay(); persistPlaybackState(force = true) }
            PAUSE -> { elapsedAtAnchor = currentTime(); playing = false; persistPlaybackState(force = true); render() }
            RESET -> { elapsedAtAnchor = 0.0; anchorTime = android.os.SystemClock.elapsedRealtime(); persistPlaybackState(force = true); render() }
            OFFSET -> { offset = (offset + intent.getLongExtra("amount", 0L) / 1000.0).coerceIn(-60.0, 60.0); persistPlaybackState(force = true); render() }
            SEEK -> {
                elapsedAtAnchor = (currentTime() + intent.getLongExtra("amount", 0L) / 1000.0).coerceAtLeast(0.0)
                if (playing) anchorTime = android.os.SystemClock.elapsedRealtime()
                persistPlaybackState(force = true)
                render()
            }
            TOGGLE_PLAY -> togglePlayback()
            VISIBILITY -> toggleVisibility()
            START_REMOTE -> startRemoteServer()
            STOP_REMOTE -> {
                remoteServer?.stop(); remoteServer = null
                prefs.edit().putBoolean("phone_remote_enabled", false).putBoolean("phone_remote_running", false)
                    .remove("phone_remote_pairing_code").apply()
            }
            ADJUST_FONT_SIZE -> adjustFontSize(intent.getLongExtra("amount", 0L).toInt())
            SET_FONT_COLOR -> setFontColor(intent.getLongExtra("amount", 0L).toInt())
            SET_BACKGROUND_COLOR -> setBackgroundColor(intent.getLongExtra("amount", 0L).toInt())
            SET_FONT_COLOR_ARGB -> setFontColorArgb(intent.getLongExtra("amount", 0L).toInt())
            SET_BACKGROUND_COLOR_ARGB -> setBackgroundColorArgb(intent.getLongExtra("amount", 0L).toInt())
            SET_FONT_SIZE -> setFontSize(intent.getLongExtra("amount", 28L).toInt())
            APPLY_PRESET -> applyPreset(intent.getLongExtra("amount", -1L).toInt())
            PREVIEW -> togglePreview()
            SET_VERTICAL_POSITION -> setVerticalPosition(intent.getLongExtra("amount", 6L).toInt())
            SET_BACKGROUND_PADDING -> setBackgroundPadding(intent.getLongExtra("amount", 11L).toInt())
            SET_CLOCK -> setClock(intent.getLongExtra("amount", 0L))
            AUTO_SYNC -> {
                val enabled = intent.getLongExtra("amount", 0L) != 0L
                prefs.edit().putString("media_sync_error", "").putBoolean("media_sync_enabled", enabled).apply()
                if (!enabled) freezeMediaSync()
            }
        }
        return START_NOT_STICKY
    }

    private fun currentTime(): Double = if (playing) elapsedAtAnchor + (android.os.SystemClock.elapsedRealtime() - anchorTime) / 1000.0 else elapsedAtAnchor

    private fun freezeMediaSync() {
        elapsedAtAnchor = currentTime()
        playing = false
        mediaSyncApp = null
        mediaSyncTitle = null
        prefs.edit().putString("media_session_app", "").putString("media_session_title", "").apply()
        persistPlaybackState(force = true)
        render()
    }

    private fun syncFromMediaSession() {
        if (!prefs.getBoolean("media_sync_enabled", false) || !PlaybackSessionNotificationListener.hasAccess(this)) {
            if (mediaSyncApp != null) freezeMediaSync()
            return
        }
        try {
            val manager = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
            val listener = ComponentName(this, PlaybackSessionNotificationListener::class.java)
            val supportedPackages = setOf("com.netflix.ninja", "com.amazon.amazonvideo.livingroom", "com.wbd.stream")
            val controller = manager.getActiveSessions(listener).firstOrNull { session ->
                session.packageName in supportedPackages && session.playbackState?.state in
                    setOf(PlaybackState.STATE_PLAYING, PlaybackState.STATE_PAUSED)
            }
            if (controller == null) {
                if (mediaSyncApp != null) freezeMediaSync()
                return
            }
            val state = controller.playbackState ?: return
            val now = android.os.SystemClock.elapsedRealtime()
            val speed = if (state.state == PlaybackState.STATE_PLAYING) state.playbackSpeed.takeIf { it > 0f } ?: 1f else 0f
            val positionMs = (state.position + ((now - state.lastPositionUpdateTime).coerceAtLeast(0L) * speed).toLong())
                .coerceIn(0L, 172_800_000L)
            val title = controller.metadata?.let { metadata ->
                metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                    ?: metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
            }.orEmpty().takeUnless { it.isBlank() || it.equals("PrimeVideo", ignoreCase = true) }
            val app = when (controller.packageName) {
                "com.netflix.ninja" -> "Netflix"
                "com.amazon.amazonvideo.livingroom" -> "Prime Video"
                "com.wbd.stream" -> "Max"
                else -> controller.packageName
            }
            val changed = mediaSyncApp != app || mediaSyncTitle != title || playing != (state.state == PlaybackState.STATE_PLAYING)
            mediaSyncApp = app
            mediaSyncTitle = title
            if (changed) prefs.edit().putString("media_session_app", app).putString("media_session_title", title ?: "").apply()
            elapsedAtAnchor = positionMs / 1000.0
            anchorTime = now
            playing = state.state == PlaybackState.STATE_PLAYING
            if (changed || now - lastPlaybackPersistAt >= 5_000L) persistPlaybackState(force = changed)
            if (changed || playing) render()
        } catch (_: SecurityException) {
            // Permission may be revoked from system settings while SubBeam is running.
        } catch (_: IllegalStateException) {
            // Ignore brief system service interruptions when switching apps.
        }
    }

    private fun setClock(seconds: Long) {
        elapsedAtAnchor = seconds.coerceIn(0L, 172_800L).toDouble()
        if (playing) anchorTime = android.os.SystemClock.elapsedRealtime()
        persistPlaybackState(force = true)
        render()
    }

    private fun persistPlaybackState(force: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastPlaybackPersistAt < 5_000L) return
        lastPlaybackPersistAt = now
        prefs.edit()
            .putLong("subtitle_clock_ms", (currentTime() * 1000.0).toLong().coerceIn(0L, 172_800_000L))
            .putLong("subtitle_sync_offset_ms", (offset * 1000.0).toLong().coerceIn(-60_000L, 60_000L))
            .apply()
        saveSubtitleSyncProfile()
    }

    private fun loadCues() {
        val array = try { JSONArray(prefs.getString("cues", "[]")) } catch (_: Exception) { JSONArray() }
        cues = (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            Cue(item.optDouble("start", -1.0), item.optDouble("end", -1.0), item.optString("text"))
        }
        activeSyncProfileKey = fingerprintCues(cues)
    }

    private fun fingerprintCues(items: List<Cue>): String? {
        if (items.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256")
        items.forEach { cue ->
            digest.update(cue.start.toBits().toString().toByteArray(StandardCharsets.UTF_8))
            digest.update(0.toByte())
            digest.update(cue.end.toBits().toString().toByteArray(StandardCharsets.UTF_8))
            digest.update(0.toByte())
            digest.update(cue.text.toByteArray(StandardCharsets.UTF_8))
            digest.update(10.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    private fun syncProfileArray(): JSONArray = try {
        JSONArray(prefs.getString("subtitle_sync_profiles", "[]") ?: "[]")
    } catch (_: Exception) { JSONArray() }

    private fun restoreSubtitleSyncProfile() {
        val key = activeSyncProfileKey ?: return
        val profiles = syncProfileArray()
        val match = (0 until profiles.length()).mapNotNull { profiles.optJSONObject(it) }
            .firstOrNull { it.optString("key") == key }
        if (match != null) {
            offset = match.optLong("offsetMs", 0L).coerceIn(-60_000L, 60_000L) / 1000.0
            prefs.edit().putLong("subtitle_sync_offset_ms", (offset * 1000.0).toLong()).apply()
        }
    }

    private fun saveSubtitleSyncProfile() {
        val key = activeSyncProfileKey ?: return
        val offsetMs = (offset * 1000.0).toLong().coerceIn(-60_000L, 60_000L)
        val existing = syncProfileArray()
        val entries = (0 until existing.length()).mapNotNull { existing.optJSONObject(it) }
        if (entries.any { it.optString("key") == key && it.optLong("offsetMs") == offsetMs }) return
        val updated = JSONArray().put(JSONObject().put("key", key).put("offsetMs", offsetMs))
        entries.filterNot { it.optString("key") == key }.take(49).forEach { updated.put(it) }
        prefs.edit().putString("subtitle_sync_profiles", updated.toString()).apply()
    }

    private fun hasSavedSubtitleSyncProfile(): Boolean {
        val key = activeSyncProfileKey ?: return false
        val profiles = syncProfileArray()
        return (0 until profiles.length()).any { profiles.optJSONObject(it)?.optString("key") == key }
    }

    private fun ensureOverlay() {
        if (label == null && Settings.canDrawOverlays(this)) createOverlay()
        else if (label != null) {
            val visibility = if (isVisible) TextView.VISIBLE else TextView.GONE
            overlayContainer?.visibility = visibility
            label?.visibility = visibility
        }
    }

    private fun createOverlay() {
        if (label != null || !Settings.canDrawOverlays(this)) return
        val text = TextView(this).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER; setShadowLayer(5f, 2f, 2f, Color.BLACK)
            maxWidth = (resources.displayMetrics.widthPixels - dp(80)).coerceAtLeast(dp(240))
            background = ColorDrawable(Color.TRANSPARENT)
            visibility = if (isVisible) TextView.VISIBLE else TextView.GONE
        }
        val container = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(text, FrameLayout.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL
            ))
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (resources.displayMetrics.heightPixels * prefs.getInt("subtitle_bottom_percent", 6).coerceIn(3, 35) / 100)
            windowAnimations = 0
        }
        try {
            wm?.addView(container, params)
            label = text
            overlayContainer = container
            overlayParams = params
            applySubtitleAppearance()
        } catch (_: Exception) { label = null; overlayContainer = null; overlayParams = null }
        render()
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value).toInt()

    private fun applySubtitleAppearance() {
        val fontColor = currentFontColor()
        label?.apply {
            textSize = prefs.getInt("font_size", 28).coerceIn(18, 56).toFloat()
            setTextColor(fontColor)
            val padding = prefs.getInt("background_padding_dp", 14).coerceIn(0, 36)
            setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
        }
        setSubtitleBackground(hasSubtitleText(), force = true)
    }

    private fun hasSubtitleText(): Boolean {
        if (connectionMessage != null || previewEnabled) return true
        val time = currentTime() - offset
        return cues.firstOrNull { time >= it.start && time < it.end }?.text?.isNotBlank() == true
    }

    private fun setSubtitleBackground(visible: Boolean, force: Boolean = false) {
        if (!force && subtitleBackgroundVisible == visible) return
        val currentLabel = label ?: return
        currentLabel.background = if (visible) {
            GradientDrawable().apply {
                setColor(currentBackgroundColor())
                cornerRadius = dp(8).toFloat()
            }
        } else {
            ColorDrawable(Color.TRANSPARENT)
        }
        subtitleBackgroundVisible = visible
    }

    private fun setVerticalPosition(percentFromBottom: Int) {
        val percent = percentFromBottom.coerceIn(3, 35)
        prefs.edit().putInt("subtitle_bottom_percent", percent).apply()
        overlayParams?.let { params ->
            params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            params.y = resources.displayMetrics.heightPixels * percent / 100
            try { overlayContainer?.let { wm?.updateViewLayout(it, params) } } catch (_: Exception) { }
        }
    }

    private fun setBackgroundPadding(valueDp: Int) {
        prefs.edit().putInt("background_padding_dp", valueDp.coerceIn(0, 36)).apply()
        applySubtitleAppearance()
        render()
    }

    private fun adjustFontSize(delta: Int) {
        setFontSize(prefs.getInt("font_size", 28) + delta)
    }

    private fun setFontSize(size: Int) {
        prefs.edit().putInt("font_size", size.coerceIn(18, 56)).putInt("appearance_preset_index", -1).apply()
        applySubtitleAppearance()
        render()
    }

    private fun applyPreset(index: Int) {
        val preset = APPEARANCE_PRESETS.getOrNull(index) ?: return
        prefs.edit()
            .putInt("appearance_preset_index", index)
            .putInt("font_size", preset.fontSize)
            .putInt("font_color_argb", preset.fontColor)
            .putInt("background_color_argb", preset.backgroundColor)
            .apply()
        applySubtitleAppearance()
        render()
    }

    private fun setFontColor(index: Int) {
        val safeIndex = index.coerceIn(FONT_COLORS.indices)
        prefs.edit().putInt("appearance_preset_index", -1).putInt("font_color_index", safeIndex).putInt("font_color_argb", FONT_COLORS[safeIndex]).apply()
        applySubtitleAppearance()
        render()
    }

    private fun setBackgroundColor(index: Int) {
        val safeIndex = index.coerceIn(BACKGROUND_COLORS.indices)
        prefs.edit().putInt("appearance_preset_index", -1).putInt("background_color_index", safeIndex).putInt("background_color_argb", BACKGROUND_COLORS[safeIndex]).apply()
        applySubtitleAppearance()
        render()
    }

    private fun setFontColorArgb(argb: Int) {
        prefs.edit().putInt("appearance_preset_index", -1).putInt("font_color_argb", argb).apply()
        applySubtitleAppearance()
        render()
    }

    private fun setBackgroundColorArgb(argb: Int) {
        prefs.edit().putInt("appearance_preset_index", -1).putInt("background_color_argb", argb).apply()
        applySubtitleAppearance()
        render()
    }

    private fun currentFontColor(): Int {
        val legacyIndex = prefs.getInt("font_color_index", 0).coerceIn(FONT_COLORS.indices)
        return prefs.getInt("font_color_argb", FONT_COLORS[legacyIndex])
    }

    private fun currentBackgroundColor(): Int {
        val legacyIndex = prefs.getInt("background_color_index", 0).coerceIn(BACKGROUND_COLORS.indices)
        return prefs.getInt("background_color_argb", BACKGROUND_COLORS[legacyIndex])
    }

    private fun togglePreview() {
        if (!Settings.canDrawOverlays(this)) return
        previewEnabled = !previewEnabled
        prefs.edit().putBoolean("preview_enabled", previewEnabled).apply()
        ensureOverlay()
        render()
    }

    private fun showConnectionTest() {
        if (!Settings.canDrawOverlays(this)) return
        ensureOverlay()
        connectionMessage = "PHONE REMOTE CONNECTED"
        label?.setTextColor(Color.WHITE)
        label?.background = GradientDrawable().apply {
            setColor(Color.argb(220, 12, 15, 20)); cornerRadius = dp(8).toFloat()
        }
        handler.removeCallbacks(clearConnectionMessage)
        handler.postDelayed(clearConnectionMessage, 3_500L)
        render()
    }

    private fun dispatch(action: String, amount: Long = 0L) {
        onStartCommand(Intent(this, javaClass).setAction(action).putExtra("amount", amount), 0, 0)
    }

    private fun startRemoteServer() {
        if (remoteServer?.isRunning() == true) {
            prefs.edit().putBoolean("phone_remote_enabled", true).putBoolean("phone_remote_running", true).remove("phone_remote_error").apply()
            return
        }
        remoteServer?.stop()
        prefs.edit().putBoolean("phone_remote_enabled", true).putBoolean("phone_remote_running", false).remove("phone_remote_error").apply()
        val server = PhoneRemoteServer(this, { command, amount ->
            handler.post { handleRemoteCommand(command, amount) }
        }) { running, error ->
            prefs.edit().putBoolean("phone_remote_enabled", running).putBoolean("phone_remote_running", running)
                .putString("phone_remote_error", error.orEmpty()).apply {
                    if (!running) remove("phone_remote_pairing_code")
                }
        }
        remoteServer = server
        prefs.edit().putString("phone_remote_pairing_code", server.pairingCode()).apply()
        server.start()
    }

    private fun handleRemoteCommand(command: String, amount: Long) {
        when (command) {
            "back1" -> dispatch(SEEK, -1_000L)
            "back5" -> dispatch(SEEK, -5_000L)
            "back10" -> dispatch(SEEK, -10_000L)
            "forward1" -> dispatch(SEEK, 1_000L)
            "forward5" -> dispatch(SEEK, 5_000L)
            "forward10" -> dispatch(SEEK, 10_000L)
            "pause" -> togglePlayback()
            "reset" -> dispatch(RESET)
            "captions" -> toggleVisibility()
            "syncReset" -> { offset = 0.0; persistPlaybackState(force = true); render() }
            "show" -> setOverlayVisibility(true)
            "hide" -> setOverlayVisibility(false)
            "offset" -> { offset = (offset + amount.coerceIn(-60_000L, 60_000L) / 1000.0).coerceIn(-60.0, 60.0); persistPlaybackState(force = true); render() }
            "offsetSet" -> { offset = amount.coerceIn(-60_000L, 60_000L) / 1000.0; persistPlaybackState(force = true); render() }
            "fontSize" -> adjustFontSize(amount.toInt())
            "fontSizeSet" -> setFontSize(amount.toInt())
            "fontColor" -> setFontColor(amount.toInt())
            "backgroundColor" -> setBackgroundColor(amount.toInt())
            "preview" -> togglePreview()
            "test" -> showConnectionTest()
            "fontColorArgb" -> setFontColorArgb(amount.toInt())
            "backgroundColorArgb" -> setBackgroundColorArgb(amount.toInt())
            "preset" -> applyPreset(amount.toInt())
            "positionSet" -> setVerticalPosition(amount.toInt())
            "paddingSet" -> setBackgroundPadding(amount.toInt())
            "clockSet" -> dispatch(SET_CLOCK, amount.coerceIn(0L, 172_800L))
            "autoSyncToggle" -> {
                val enabled = !prefs.getBoolean("media_sync_enabled", false)
                if (enabled && !PlaybackSessionNotificationListener.hasAccess(this)) {
                    prefs.edit().putString("media_sync_error", "Enable SubBeam playback sync in Notification access settings on the TV.").apply()
                } else {
                    prefs.edit().putString("media_sync_error", "").putBoolean("media_sync_enabled", enabled).apply()
                    if (!enabled) freezeMediaSync()
                }
            }
            "recentSubtitleLoad" -> loadRecentSubtitle(amount.toInt())
            "calibrationMark" -> markCalibrationPoint()
            "calibrationCancel" -> clearCalibration("Calibration cleared.")
            "calibrationApply" -> applyCalibrationCandidate(amount.toInt())
        }
    }

    internal fun remoteStatus(): JSONObject {
        val now = currentTime()
        val subtitleTime = now - offset
        val currentIndex = cues.indexOfFirst { subtitleTime >= it.start && subtitleTime < it.end }
        val text = cues.getOrNull(currentIndex)?.text.orEmpty()
        val pastText = if (currentIndex >= 0) cues.getOrNull(currentIndex - 1)?.text.orEmpty()
            else cues.lastOrNull { it.end <= subtitleTime }?.text.orEmpty()
        val futureText = if (currentIndex >= 0) cues.getOrNull(currentIndex + 1)?.text.orEmpty()
            else cues.firstOrNull { it.start > subtitleTime }?.text.orEmpty()
        val fontColor = currentFontColor()
        val backgroundColor = currentBackgroundColor()
        return JSONObject()
            .put("time", now)
            .put("playing", playing)
            .put("visible", isVisible)
            .put("offset", offset)
            .put("caption", text)
            .put("pastCaption", pastText)
            .put("futureCaption", futureText)
            .put("filename", prefs.getString("filename", "") ?: "")
            .put("subtitleTitle", prefs.getString("subtitle_title", "") ?: "")
            .put("subtitleLanguage", prefs.getString("subtitle_language", "") ?: "")
            .put("duration", cues.maxOfOrNull { it.end } ?: 0.0)
            .put("loaded", cues.isNotEmpty())
            .put("fontSize", prefs.getInt("font_size", 28).coerceIn(18, 56))
            .put("fontColorIndex", prefs.getInt("font_color_index", 0).coerceIn(FONT_COLORS.indices))
            .put("fontColorName", colorName(fontColor, FONT_COLORS, FONT_COLOR_NAMES))
            .put("backgroundColorIndex", prefs.getInt("background_color_index", 0).coerceIn(BACKGROUND_COLORS.indices))
            .put("backgroundColorName", colorName(backgroundColor, BACKGROUND_COLORS, BACKGROUND_COLOR_NAMES))
            .put("previewEnabled", previewEnabled)
            .put("verticalPosition", prefs.getInt("subtitle_bottom_percent", 6).coerceIn(3, 35))
            .put("backgroundPadding", prefs.getInt("background_padding_dp", 14).coerceIn(0, 36))
            .put("presetIndex", prefs.getInt("appearance_preset_index", -1))
            .put("presetName", APPEARANCE_PRESETS.getOrNull(prefs.getInt("appearance_preset_index", -1))?.name ?: "Custom")
            .put("fontColorArgb", fontColor.toLong() and 0xffffffffL)
            .put("backgroundColorArgb", backgroundColor.toLong() and 0xffffffffL)
            .put("fontColor", String.format("#%06X", 0xFFFFFF and fontColor))
            .put("fontOpacity", Color.alpha(fontColor))
            .put("backgroundColor", String.format("#%06X", 0xFFFFFF and backgroundColor))
            .put("backgroundOpacity", Color.alpha(backgroundColor))
            .put("openSubtitlesConnected", openSubtitlesConnected())
            .put("autoSyncEnabled", prefs.getBoolean("media_sync_enabled", false))
            .put("mediaSyncAccess", PlaybackSessionNotificationListener.hasAccess(this))
            .put("mediaSessionActive", mediaSyncApp != null)
            .put("mediaSessionApp", mediaSyncApp ?: "")
            .put("mediaSessionTitle", mediaSyncTitle ?: "")
            .put("mediaSyncError", prefs.getString("media_sync_error", "") ?: "")
            .put("recentSearches", readJsonArray("recent_subtitle_searches"))
            .put("recentDownloads", readJsonArray("recent_subtitle_downloads"))
            .put("recentSubtitleMessage", prefs.getString("recent_subtitle_message", "") ?: "")
            .put("syncProfileSaved", hasSavedSubtitleSyncProfile())
            .put("calibrationMarked", prefs.getBoolean("calibration_marked", false))
            .put("calibrationPlaybackTime", prefs.getLong("calibration_playback_ms", 0L) / 1000.0)
            .put("calibrationCandidates", readJsonArray("calibration_candidates"))
            .put("calibrationMessage", prefs.getString("calibration_message", "") ?: "")
    }

    private fun readJsonArray(key: String): JSONArray = try {
        JSONArray(prefs.getString(key, "[]") ?: "[]")
    } catch (_: Exception) { JSONArray() }

    private fun rememberRecentSearch(query: String, type: String, language: String) {
        val previous = readJsonArray("recent_subtitle_searches")
        val entries = (0 until previous.length()).mapNotNull { previous.optJSONObject(it) }
            .filterNot { it.optString("query").equals(query, true) && it.optString("type") == type && it.optString("language") == language }
        val updated = JSONArray().put(JSONObject().put("query", query).put("type", type).put("language", language))
        entries.take(7).forEach { updated.put(it) }
        prefs.edit().putString("recent_subtitle_searches", updated.toString()).apply()
    }

    private fun rememberRecentDownload(fileName: String, title: String, language: String) {
        val previous = readJsonArray("recent_subtitle_downloads")
        val entries = (0 until previous.length()).mapNotNull { previous.optJSONObject(it) }
            .filterNot { it.optString("fileName") == fileName }
        val updated = JSONArray().put(JSONObject().put("fileName", fileName).put("title", title).put("language", language))
        entries.take(7).forEach { updated.put(it) }
        prefs.edit().putString("recent_subtitle_downloads", updated.toString()).apply()
    }

    private fun markCalibrationPoint() {
        if (cues.isEmpty()) {
            prefs.edit().putString("calibration_message", "Load a subtitle file before calibrating.").apply()
            return
        }
        val markedAt = currentTime()
        val nearest = cues.indices.sortedBy { abs(cues[it].start - markedAt) }.take(24).sortedBy { cues[it].start }
        val candidates = JSONArray().also { array -> nearest.forEach { index ->
            val cue = cues[index]
            array.put(JSONObject().put("index", index).put("start", cue.start).put("text", cue.text))
        } }
        prefs.edit().putBoolean("calibration_marked", true)
            .putLong("calibration_playback_ms", (markedAt * 1000.0).toLong())
            .putString("calibration_candidates", candidates.toString())
            .putString("calibration_message", "Playback position marked at ${formatClock(markedAt)}. Select the subtitle line you just heard.")
            .apply()
    }

    private fun applyCalibrationCandidate(candidateIndex: Int) {
        if (!prefs.getBoolean("calibration_marked", false)) {
            prefs.edit().putString("calibration_message", "Mark the spoken line first.").apply()
            return
        }
        val candidates = readJsonArray("calibration_candidates")
        val cueIndex = candidates.optJSONObject(candidateIndex)?.optInt("index", -1) ?: -1
        val cue = cues.getOrNull(cueIndex)
        if (cue == null) {
            prefs.edit().putString("calibration_message", "That subtitle line is no longer available. Mark the spoken line again.").apply()
            return
        }
        val markedAt = prefs.getLong("calibration_playback_ms", 0L) / 1000.0
        offset = (markedAt - cue.start).coerceIn(-60.0, 60.0)
        persistPlaybackState(force = true)
        val signedOffset = String.format(Locale.ROOT, "%+.1f sec", offset)
        prefs.edit().putBoolean("calibration_marked", false)
            .putString("calibration_candidates", "[]")
            .putString("calibration_message", "Calibration applied · $signedOffset")
            .apply()
        render()
    }

    private fun clearCalibration(message: String) {
        prefs.edit().putBoolean("calibration_marked", false).putString("calibration_candidates", "[]")
            .putString("calibration_message", message).apply()
    }

    private fun formatClock(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0L)
        return String.format(Locale.ROOT, "%02d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60)
    }

    internal fun openSubtitlesConnected(): Boolean = BuildConfig.OPENSUBTITLES_API_KEY.isNotBlank() &&
        prefs.getString("opensubtitles_token", "").orEmpty().isNotBlank()

    internal fun remoteConnectOpenSubtitles(username: String, password: String) {
        if (BuildConfig.OPENSUBTITLES_API_KEY.isBlank()) throw IOException("OpenSubtitles is not configured for this SubBeam build.")
        if (username.isBlank() || password.isBlank()) throw IOException("Enter your OpenSubtitles username and password.")
        val session = openSubtitlesClient.login(username, password)
        prefs.edit().putString("opensubtitles_token", session.token)
            .putString("opensubtitles_base_url", session.baseUrl).apply()
    }

    internal fun remoteSearchOpenSubtitles(query: String, language: String, type: String): JSONArray {
        if (!openSubtitlesConnected()) throw IOException("Connect an OpenSubtitles account in SubBeam on the TV first.")
        if (query.isBlank() || query.length > 180) throw IOException("Enter a title up to 180 characters.")
        if (!language.matches(Regex("^[a-z]{2}(?:-[a-z]{2})?$"))) throw IOException("Choose a valid subtitle language.")
        if (type != "movie" && type != "episode") throw IOException("Choose Movie or TV show.")
        rememberRecentSearch(query.trim(), type, language)
        val base = prefs.getString("opensubtitles_base_url", "https://api.opensubtitles.com/api/v1").orEmpty()
        val results = openSubtitlesClient.search(base, query, language, type)
        return JSONArray().also { array ->
            results.forEach { group ->
                val files = JSONArray().also { fileArray -> group.files.forEach { choice ->
                    fileArray.put(JSONObject()
                        .put("fileId", choice.fileId)
                        .put("fileName", choice.fileName)
                        .put("label", choice.displayName())
                        .put("language", choice.language)
                        .put("downloads", choice.downloads)
                        .put("hearingImpaired", choice.hearingImpaired))
                } }
                array.put(JSONObject().put("id", group.id).put("title", group.title).put("year", group.year)
                    .put("type", group.type).put("coverUrl", group.coverUrl).put("label", group.displayName()).put("files", files))
            }
        }
    }

    internal fun remoteDownloadOpenSubtitle(fileId: Long, subtitleTitle: String, subtitleLanguage: String): String {
        if (!openSubtitlesConnected()) throw IOException("Connect an OpenSubtitles account in SubBeam on the TV first.")
        if (fileId <= 0L) throw IOException("Invalid subtitle selection.")
        val token = prefs.getString("opensubtitles_token", "").orEmpty()
        val base = prefs.getString("opensubtitles_base_url", "https://api.opensubtitles.com/api/v1").orEmpty()
        val downloaded = openSubtitlesClient.download(token, base, fileId)
        val safeName = downloaded.fileName.substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "opensubtitles.srt" }
        return importSubtitleBytes(safeName, subtitleTitle, subtitleLanguage, downloaded.bytes)
    }

    internal fun remoteImportSubtitle(fileName: String, bytes: ByteArray): String {
        if (bytes.isEmpty()) throw IOException("The selected file is empty.")
        if (bytes.size > 5 * 1024 * 1024) throw IOException("SRT files must be 5 MB or smaller.")
        val leafName = fileName.substringAfterLast('/').substringAfterLast('\\')
        if (!leafName.endsWith(".srt", ignoreCase = true)) throw IOException("Choose an SRT file with a .srt extension.")
        val safeBase = leafName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_-]"), "_")
            .take(110).ifBlank { "subtitle" }
        val safeName = "$safeBase.srt"
        val title = safeBase.replace('_', ' ')
        return importSubtitleBytes(safeName, title, "Unknown", bytes)
    }

    private fun importSubtitleBytes(safeName: String, subtitleTitle: String, subtitleLanguage: String, bytes: ByteArray): String {
        val parsed = SrtParser.parse(decodeDownloadedSubtitle(bytes))
        if (parsed.isEmpty()) throw IOException("The file contains no valid SRT subtitle entries.")
        val folder = File(filesDir, "subtitles").apply { mkdirs() }
        val file = File(folder, safeName)
        file.writeBytes(bytes)
        val serialized = JSONArray().also { array ->
            parsed.forEach { cue -> array.put(JSONObject().put("start", cue.start).put("end", cue.end).put("text", cue.text)) }
        }
        prefs.edit().putString("cues", serialized.toString()).putString("filename", safeName)
            .putString("subtitle_title", subtitleTitle.ifBlank { safeName.substringBeforeLast('.', safeName) })
            .putString("subtitle_language", subtitleLanguage.ifBlank { "Unknown" })
            .putLong("subtitle_clock_ms", 0L).putLong("subtitle_sync_offset_ms", 0L)
            .putString("downloaded_subtitle_path", file.absolutePath).apply()
        rememberRecentDownload(safeName, subtitleTitle, subtitleLanguage)
        prefs.edit().putString("recent_subtitle_message", "Downloaded and loaded $safeName.").apply()
        clearCalibration("Subtitle loaded. You can calibrate again when needed.")
        cues = parsed
        activeSyncProfileKey = fingerprintCues(parsed)
        offset = 0.0
        restoreSubtitleSyncProfile()
        if (!prefs.getBoolean("media_sync_enabled", false)) {
            elapsedAtAnchor = 0.0
            anchorTime = android.os.SystemClock.elapsedRealtime()
            playing = false
        }
        handler.post { ensureOverlay(); render() }
        return safeName
    }

    private fun loadRecentSubtitle(index: Int) {
        val item = readJsonArray("recent_subtitle_downloads").optJSONObject(index)
        if (item == null) {
            prefs.edit().putString("recent_subtitle_message", "That recent subtitle is no longer available.").apply()
            return
        }
        try {
            val folder = File(filesDir, "subtitles").canonicalFile
            val fileName = item.optString("fileName")
            val file = File(folder, fileName).canonicalFile
            if (file.parentFile != folder || !file.isFile) throw IOException("This downloaded subtitle is no longer on the TV.")
            val parsed = SrtParser.parse(decodeDownloadedSubtitle(file.readBytes()))
            if (parsed.isEmpty()) throw IOException("This subtitle file contains no valid SRT entries.")
            cues = parsed
            activeSyncProfileKey = fingerprintCues(parsed)
            offset = 0.0
            val autoSync = prefs.getBoolean("media_sync_enabled", false)
            if (!autoSync) {
                elapsedAtAnchor = 0.0
                anchorTime = android.os.SystemClock.elapsedRealtime()
                playing = false
            }
            prefs.edit().putString("cues", JSONArray().also { array -> parsed.forEach { cue ->
                array.put(JSONObject().put("start", cue.start).put("end", cue.end).put("text", cue.text))
            } }.toString())
                .putString("filename", fileName)
                .putString("subtitle_title", item.optString("title", fileName.substringBeforeLast('.')))
                .putString("subtitle_language", item.optString("language", "Unknown"))
                .putString("downloaded_subtitle_path", file.absolutePath)
                .putLong("subtitle_sync_offset_ms", 0L).apply()
            restoreSubtitleSyncProfile()
            clearCalibration("Subtitle loaded. You can calibrate again when needed.")
            prefs.edit().putString("recent_subtitle_message", "Loaded ${item.optString("title", fileName)} from TV storage.").apply()
            handler.post { ensureOverlay(); render() }
        } catch (error: Exception) {
            prefs.edit().putString("recent_subtitle_message", error.message ?: "Could not load that subtitle.").apply()
        }
    }

    private fun decodeDownloadedSubtitle(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte())
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte())
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        return try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) { String(bytes, Charset.forName("windows-1252")) }
    }

    private fun togglePlayback() {
        if (playing) {
            elapsedAtAnchor = currentTime(); playing = false
        } else {
            anchorTime = android.os.SystemClock.elapsedRealtime(); playing = true
        }
        persistPlaybackState(force = true)
        render()
    }

    private fun toggleVisibility() {
        setOverlayVisibility(!isVisible)
    }

    private fun setOverlayVisibility(visible: Boolean) {
        isVisible = visible
        if (visible) ensureOverlay() else {
            overlayContainer?.visibility = TextView.GONE
            label?.visibility = TextView.GONE
        }
    }

    private fun colorName(color: Int, colors: IntArray, names: Array<String>): String {
        val index = colors.indexOf(color)
        return if (index >= 0) names[index] else "Custom"
    }

    private fun render() {
        val t = currentTime() - offset
        val line = cues.firstOrNull { t >= it.start && t < it.end }?.text.orEmpty()
        val displayedText = connectionMessage ?: if (previewEnabled) "Subtitle preview · Aa 123" else line
        label?.text = displayedText
        setSubtitleBackground(displayedText.isNotBlank())
        val visibility = if (isVisible) TextView.VISIBLE else TextView.GONE
        overlayContainer?.visibility = visibility
        label?.visibility = visibility
    }

    override fun onDestroy() {
        persistPlaybackState(force = true)
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(clearConnectionMessage)
        remoteServer?.stop()
        remoteServer = null
        prefs.edit().putBoolean("phone_remote_enabled", false).putBoolean("phone_remote_running", false)
            .remove("phone_remote_pairing_code").apply()
        try { overlayContainer?.let { wm?.removeView(it) } } catch (_: Exception) { }
        overlayContainer = null
        label = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
