package tv.subtitleoverlay

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import android.widget.GridView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.EditText
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.SeekBar
import android.widget.TextView
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.charset.Charset
import java.io.IOException
import java.io.File
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.util.Collections
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("subtitle_overlay", MODE_PRIVATE) }
    private lateinit var status: TextView
    private lateinit var openSubtitlesStatus: TextView
    private lateinit var openSubtitlesButton: TextView
    private lateinit var autoSyncInfo: TextView
    private lateinit var autoSyncButton: TextView
    private lateinit var remoteInfo: TextView
    private lateinit var appearanceInfo: TextView
    private lateinit var previewButton: TextView
    private lateinit var fontSizeInput: EditText
    private lateinit var verticalPositionInfo: TextView
    private lateinit var verticalPositionSeek: SeekBar
    private lateinit var backgroundPaddingInfo: TextView
    private lateinit var backgroundPaddingSeek: SeekBar
    private val presetTiles = mutableListOf<Pair<Int, View>>()
    private val openSubtitlesClient by lazy { OpenSubtitlesClient() }
    private val pickSrt = 41
    private var remoteProbeGeneration = 0
    private val statusRefreshHandler = Handler(Looper.getMainLooper())
    private val statusRefresh = object : Runnable {
        override fun run() { refresh(); statusRefreshHandler.postDelayed(this, 1200L) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!prefs.getBoolean("opensubtitles_app_key_migrated", false)) {
            prefs.edit().remove("opensubtitles_api_key").remove("opensubtitles_token")
                .remove("opensubtitles_base_url").putBoolean("opensubtitles_app_key_migrated", true).apply()
        }
        window.decorView.setBackgroundColor(Color.rgb(16, 17, 20))
        buildUi()
        prefs.edit().putBoolean("phone_remote_enabled", false).putBoolean("phone_remote_running", false).remove("phone_remote_error").apply()
        refresh()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setPadding(dp(38), dp(22), dp(38), dp(28))
            setBackgroundColor(Color.rgb(16, 17, 20))
        }
        root.addView(TextView(this).apply {
            text = "SUBBEAM  ·  GOOGLE TV"
            textSize = 13f; setTextColor(Color.rgb(194, 242, 118)); gravity = Gravity.CENTER
        }, match())
        root.addView(TextView(this).apply {
            text = "Subtitles over any video"
            textSize = 29f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(0, 9, 0, 4)
        }, match())
        root.addView(TextView(this).apply {
            text = "Load subtitles from TV storage or OpenSubtitles, then control them from your phone while video plays."
            textSize = 15f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), dp(10))
        }, match())
        section(root, "SUBTITLE FILES", "Load a subtitle from TV storage or find one on OpenSubtitles. Downloads are kept in this app's private storage.") { card ->
            status = TextView(this).apply {
                textSize = 14f; setTextColor(Color.rgb(194, 242, 118)); gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(8))
            }
            card.addView(status, match())
            card.addView(simpleButton("Load SRT from TV storage") { chooseSrt() }, match())
            card.addView(simpleButton("Find subtitles on OpenSubtitles") { openSubtitleSearch() },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
            card.addView(simpleButton("Manage downloaded subtitles") { manageDownloadedSubtitles() },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        }
        section(root, "PERMISSIONS & CONNECTIONS", "Set the permissions SubBeam needs and connect your OpenSubtitles account.") { card ->
            openSubtitlesStatus = TextView(this).apply {
                textSize = 14f; setTypeface(null, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(8))
            }
            card.addView(openSubtitlesStatus, match())
            openSubtitlesButton = simpleButton("Connect OpenSubtitles account") { configureOpenSubtitles() }
            card.addView(openSubtitlesButton, match())
            card.addView(simpleButton("Allow display over other apps") { requestOverlayPermission() },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
            autoSyncInfo = TextView(this).apply {
                textSize = 14f; setTypeface(null, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(0, dp(14), 0, dp(7))
            }
            card.addView(autoSyncInfo, match())
            autoSyncButton = simpleButton("Set up automatic playback sync") { configureAutomaticSync() }
            card.addView(autoSyncButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        section(root, "PHONE REMOTE", "Control subtitle timing, sync, and visibility from your phone while another app plays video.") { card ->
        remoteInfo = TextView(this).apply {
            textSize = 16f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(Color.RED); gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(6)); isFocusable = true; isClickable = true
            setOnClickListener {
                val address = remoteAddress()
                if (address != null) {
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Subtitle remote", address))
                    text = "Address copied: $address"
                }
            }
        }
        card.addView(remoteInfo, match())
        listOf(
            "Start phone remote" to {
                if (!Settings.canDrawOverlays(this)) {
                    AlertDialog.Builder(this).setMessage("Allow Display over other apps first, then start the phone remote.")
                        .setPositiveButton("OK", null).show()
                } else {
                    remoteProbeGeneration++
                    prefs.edit().putBoolean("phone_remote_enabled", true).apply()
                    command(SubtitleOverlayService.START_REMOTE)
                    remoteInfo.postDelayed({ refresh() }, 500)
                }
            },
            "Stop phone remote" to {
                remoteProbeGeneration++
                prefs.edit().putBoolean("phone_remote_enabled", false).putBoolean("phone_remote_running", false)
                    .remove("phone_remote_error").remove("phone_remote_pairing_code").apply()
                command(SubtitleOverlayService.STOP_REMOTE)
            }
        ).forEach { (label, action) -> card.addView(simpleButton(label) { action(); refresh() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) }) }
        }
        section(root, "SUBTITLE APPEARANCE", "Choose a look, then fine tune the text and background. Turn preview on to see changes over the current screen.") { card ->
        appearanceInfo = TextView(this).apply {
            textSize = 13f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(9))
        }
        card.addView(appearanceInfo, match())
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        SubtitleOverlayService.APPEARANCE_PRESETS.forEachIndexed { index, preset ->
            val tile = makePresetTile(index, preset.name, preset.fontSize, preset.fontColor, preset.backgroundColor)
            presetTiles.add(index to tile)
            presetRow.addView(tile, LinearLayout.LayoutParams(dp(220), dp(105)).apply { rightMargin = dp(10) })
        }
        card.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(presetRow)
        }, LinearLayout.LayoutParams(-1, dp(117)))
        fontSizeInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            hint = "Font size · 18–56 sp"
            setSingleLine(true); isFocusable = true; isFocusableInTouchMode = true
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.rgb(37, 41, 48)); cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.rgb(77, 83, 92))
            }
            setText(prefs.getInt("font_size", 32).coerceIn(18, 56).toString())
            setOnEditorActionListener { _, _, _ ->
                applyFontSizeInput()
                clearFocus()
                true
            }
            setOnFocusChangeListener { _, focused -> if (!focused) applyFontSizeInput() }
        }
        card.addView(fontSizeInput, LinearLayout.LayoutParams(dp(230), dp(58)).apply { gravity = Gravity.CENTER })
        val sizeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        sizeRow.addView(simpleButton("−  Smaller") { changeFontSize(-2) },
            LinearLayout.LayoutParams(0, dp(58), 1f).apply { rightMargin = dp(5) })
        sizeRow.addView(simpleButton("+  Larger") { changeFontSize(2) },
            LinearLayout.LayoutParams(0, dp(58), 1f).apply { leftMargin = dp(5) })
        card.addView(sizeRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
        card.addView(TextView(this).apply {
            text = "Edit the number, then press Done or move focus to apply it (18–56 sp)."
            textSize = 12f; setTextColor(Color.GRAY); gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }, match())
        val colorRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        colorRow.addView(simpleButton("Font colour") { chooseAppearanceColor(true) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(5) })
        colorRow.addView(simpleButton("Background colour") { chooseAppearanceColor(false) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(5) })
        card.addView(colorRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        verticalPositionInfo = settingLabel()
        card.addView(verticalPositionInfo, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(9) })
        verticalPositionSeek = SeekBar(this).apply {
            max = 32
            keyProgressIncrement = 1
            progress = (prefs.getInt("subtitle_bottom_percent", 6).coerceIn(3, 35) - 3)
            isFocusable = true
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val value = progress + 3
                    prefs.edit().putInt("subtitle_bottom_percent", value).apply()
                    verticalPositionInfo.text = "Vertical position · $value% from bottom"
                    command(SubtitleOverlayService.SET_VERTICAL_POSITION, value.toLong())
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        card.addView(verticalPositionSeek, match())
        backgroundPaddingInfo = settingLabel()
        card.addView(backgroundPaddingInfo, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        backgroundPaddingSeek = SeekBar(this).apply {
            max = 36
            keyProgressIncrement = 1
            progress = prefs.getInt("background_padding_dp", 14).coerceIn(0, 36)
            isFocusable = true
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    prefs.edit().putInt("background_padding_dp", progress).apply()
                    backgroundPaddingInfo.text = "Background padding · $progress dp"
                    command(SubtitleOverlayService.SET_BACKGROUND_PADDING, progress.toLong())
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        card.addView(backgroundPaddingSeek, match())
        previewButton = simpleButton("Preview subtitle: Off") {
            command(SubtitleOverlayService.PREVIEW)
            appearanceInfo.postDelayed({ refreshAppearance() }, 250)
        }
        card.addView(previewButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        }
        root.addView(TextView(this).apply {
            text = "For Netflix, overlay support depends on Google TV and the Netflix playback surface. Try borderless playback in another player if the subtitles are hidden."
            textSize = 12f; setTextColor(Color.GRAY); gravity = Gravity.CENTER
            setPadding(dp(8), dp(10), dp(8), 0)
        }, match())
        setContentView(android.widget.ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        })
    }

    private fun match() = LinearLayout.LayoutParams(-1, -2)

    private fun settingLabel() = TextView(this).apply {
        textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.START
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()

    private fun section(root: LinearLayout, title: String, description: String, content: (LinearLayout) -> Unit) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(17), dp(20), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.rgb(29, 32, 38)); cornerRadius = dp(17).toFloat()
                setStroke(dp(1), Color.rgb(58, 63, 72))
            }
        }
        card.addView(TextView(this).apply {
            text = title; textSize = 13f; setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.rgb(194, 242, 118)); gravity = Gravity.START
            letterSpacing = 0.06f; setPadding(0, 0, 0, dp(4))
        }, match())
        card.addView(TextView(this).apply {
            text = description; textSize = 13f; setTextColor(Color.LTGRAY)
            gravity = Gravity.START; setPadding(0, 0, 0, dp(12))
        }, match())
        content(card)
        root.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }

    private fun makePresetTile(index: Int, name: String, size: Int, font: Int, backgroundColor: Int): View {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(8), dp(9), dp(8))
            isFocusable = true; isClickable = true
            setOnClickListener {
                val preset = SubtitleOverlayService.APPEARANCE_PRESETS[index]
                prefs.edit().putInt("appearance_preset_index", index).putInt("font_size", preset.fontSize)
                    .putInt("font_color_argb", preset.fontColor).putInt("background_color_argb", preset.backgroundColor).apply()
                command(SubtitleOverlayService.APPLY_PRESET, index.toLong())
                refreshAppearance()
            }
            setOnKeyListener { view, keyCode, event ->
                val select = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (select && event.action == KeyEvent.ACTION_UP) { view.performClick(); true } else select
            }
        }
        val sample = TextView(this).apply {
            text = "Aa 123\nSubtitle sample"
            textSize = (size * 0.55f).coerceIn(16f, 20f); gravity = Gravity.CENTER
            setTextColor(font); setPadding(dp(8), dp(5), dp(8), dp(5)); maxLines = 2
            background = GradientDrawable().apply { setColor(backgroundColor); cornerRadius = dp(5).toFloat() }
        }
        tile.addView(sample, LinearLayout.LayoutParams(-1, 0, 1f))
        tile.addView(TextView(this).apply {
            text = name; textSize = 11f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER
            maxLines = 1; setPadding(0, dp(5), 0, 0)
        }, match())
        tile.background = GradientDrawable().apply {
            setColor(Color.rgb(37, 41, 48)); cornerRadius = dp(11).toFloat()
            setStroke(dp(1), Color.rgb(77, 83, 92))
        }
        tile.setOnFocusChangeListener { view, focused ->
            val selected = prefs.getInt("appearance_preset_index", -1) == index
            view.background = GradientDrawable().apply {
                setColor(Color.rgb(37, 41, 48)); cornerRadius = dp(11).toFloat()
                setStroke(dp(if (focused || selected) 2 else 1), if (focused || selected) Color.rgb(194, 242, 118) else Color.rgb(77, 83, 92))
            }
        }
        return tile
    }

    private fun changeFontSize(delta: Int) {
        val next = (prefs.getInt("font_size", 32) + delta).coerceIn(18, 56)
        prefs.edit().putInt("font_size", next).putInt("appearance_preset_index", -1).apply()
        command(SubtitleOverlayService.SET_FONT_SIZE, next.toLong())
        refreshAppearance()
    }

    private fun simpleButton(label: String, action: () -> Unit) = TextView(this).apply {
        text = label; textSize = 16f; gravity = Gravity.CENTER; setPadding(18, 12, 18, 12)
        minHeight = 58; isFocusable = true; isClickable = true
        background = getDrawable(R.drawable.tv_button)
        setTextColor(getColorStateList(R.color.tv_button_text))
        setOnClickListener { action() }
        setOnKeyListener { view, keyCode, event ->
            val selectKey = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            if (selectKey && event.action == KeyEvent.ACTION_UP) { view.performClick(); true } else selectKey
        }
    }

    private fun chooseAppearanceColor(font: Boolean) {
        val key = if (font) "font_color_argb" else "background_color_argb"
        val fallbackIndexKey = if (font) "font_color_index" else "background_color_index"
        val fallbackColors = if (font) SubtitleOverlayService.FONT_COLORS else SubtitleOverlayService.BACKGROUND_COLORS
        val fallbackIndex = prefs.getInt(fallbackIndexKey, 0).coerceIn(fallbackColors.indices)
        val original = prefs.getInt(key, fallbackColors[fallbackIndex])
        val originalSampleColor = if (font) currentBackgroundColor() else currentFontColor()
        val components = intArrayOf(Color.alpha(original), Color.red(original), Color.green(original), Color.blue(original))
        var selectedColor = original
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 8)
        }
        val sample = TextView(this).apply {
            text = "Subtitle preview · Aa 123"
            textSize = 23f; gravity = Gravity.CENTER; setPadding(18, 12, 18, 12)
            background = GradientDrawable().apply { setColor(originalSampleColor); cornerRadius = 12f }
        }
        if (font) sample.setTextColor(original) else sample.setTextColor(originalSampleColor)
        content.addView(sample, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 })
        val names = listOf("Opacity", "Red", "Green", "Blue")
        val opacityLabel = TextView(this).apply { setTextColor(Color.LTGRAY); textSize = 14f }
        content.addView(opacityLabel)
        names.forEachIndexed { index, name ->
            if (index != 0) content.addView(TextView(this).apply {
                text = name; setTextColor(Color.LTGRAY); textSize = 14f
            })
            val bar = SeekBar(this).apply {
                max = 255; progress = components[index]; isFocusable = true
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        components[index] = progress
                        selectedColor = Color.argb(components[0], components[1], components[2], components[3])
                        opacityLabel.text = "Opacity · ${components[0] * 100 / 255}%"
                        if (font) sample.setTextColor(selectedColor) else {
                            sample.background = GradientDrawable().apply { setColor(selectedColor); cornerRadius = 12f }
                        }
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                })
            }
            content.addView(bar, LinearLayout.LayoutParams(-1, -2))
        }
        opacityLabel.text = "Opacity · ${components[0] * 100 / 255}%"
        AlertDialog.Builder(this)
            .setTitle(if (font) "Font colour · RGB + opacity" else "Background colour · RGB + opacity")
            .setView(android.widget.ScrollView(this).apply { addView(content) })
            .setPositiveButton("Apply") { _, _ ->
                prefs.edit().putInt(key, selectedColor).apply()
                command(if (font) SubtitleOverlayService.SET_FONT_COLOR_ARGB else SubtitleOverlayService.SET_BACKGROUND_COLOR_ARGB, selectedColor.toLong())
                refreshAppearance()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun applyFontSizeInput() {
        if (!::fontSizeInput.isInitialized) return
        val size = fontSizeInput.text.toString().toIntOrNull()
        if (size == null || size !in 18..56) {
            AlertDialog.Builder(this).setMessage("Enter a whole number from 18 to 56.")
                .setPositiveButton("OK", null).show()
            fontSizeInput.setText(prefs.getInt("font_size", 32).coerceIn(18, 56).toString())
            return
        }
        val oldSize = prefs.getInt("font_size", 32).coerceIn(18, 56)
        if (size != oldSize) {
            prefs.edit().putInt("font_size", size).putInt("appearance_preset_index", -1).apply()
            command(SubtitleOverlayService.SET_FONT_SIZE, size.toLong())
        }
        refreshAppearance()
    }

    private fun refreshAppearance() {
        if (!::appearanceInfo.isInitialized) return
        val font = currentFontColor()
        val background = currentBackgroundColor()
        val presetIndex = prefs.getInt("appearance_preset_index", -1)
        val styleName = SubtitleOverlayService.APPEARANCE_PRESETS.getOrNull(presetIndex)?.name ?: "Custom"
        appearanceInfo.text = "$styleName · ${prefs.getInt("font_size", 28).coerceIn(18, 56)} sp · font ${colorSummary(font)} · background ${colorSummary(background)}"
        val fontSize = prefs.getInt("font_size", 28).coerceIn(18, 56)
        if (::fontSizeInput.isInitialized && !fontSizeInput.hasFocus() && fontSizeInput.text.toString() != fontSize.toString()) {
            fontSizeInput.setText(fontSize.toString())
        }
        val verticalPosition = prefs.getInt("subtitle_bottom_percent", 6).coerceIn(3, 35)
        if (::verticalPositionInfo.isInitialized) verticalPositionInfo.text = "Vertical position · $verticalPosition% from bottom"
        if (::verticalPositionSeek.isInitialized && verticalPositionSeek.progress != verticalPosition - 3) verticalPositionSeek.progress = verticalPosition - 3
        val backgroundPadding = prefs.getInt("background_padding_dp", 14).coerceIn(0, 36)
        if (::backgroundPaddingInfo.isInitialized) backgroundPaddingInfo.text = "Background padding · $backgroundPadding dp"
        if (::backgroundPaddingSeek.isInitialized && backgroundPaddingSeek.progress != backgroundPadding) backgroundPaddingSeek.progress = backgroundPadding
        presetTiles.forEach { (index, tile) ->
            val selected = presetIndex == index
            tile.background = GradientDrawable().apply {
                setColor(Color.rgb(37, 41, 48)); cornerRadius = dp(11).toFloat()
                setStroke(dp(if (selected || tile.hasFocus()) 2 else 1), if (selected || tile.hasFocus()) Color.rgb(194, 242, 118) else Color.rgb(77, 83, 92))
            }
        }
        if (::previewButton.isInitialized) previewButton.text = "Preview subtitle: ${if (prefs.getBoolean("preview_enabled", false)) "On" else "Off"}"
    }

    private fun currentFontColor(): Int {
        val index = prefs.getInt("font_color_index", 0).coerceIn(SubtitleOverlayService.FONT_COLORS.indices)
        return prefs.getInt("font_color_argb", SubtitleOverlayService.FONT_COLORS[index])
    }

    private fun currentBackgroundColor(): Int {
        val index = prefs.getInt("background_color_index", 0).coerceIn(SubtitleOverlayService.BACKGROUND_COLORS.indices)
        return prefs.getInt("background_color_argb", SubtitleOverlayService.BACKGROUND_COLORS[index])
    }

    private fun colorSummary(color: Int) = String.format(
        java.util.Locale.ROOT, "#%06X %d%%", 0xFFFFFF and color, Color.alpha(color) * 100 / 255
    )

    private fun configureOpenSubtitles() {
        if (BuildConfig.OPENSUBTITLES_API_KEY.isBlank()) {
            showOpenSubtitlesError("OpenSubtitles needs an API key assigned to this app. This build has not been provisioned with one yet; users should not enter personal API keys here.")
            return
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        form.addView(TextView(this).apply {
            text = "Sign in with your OpenSubtitles.com account to authorize subtitle downloads. Your password is not saved."
            textSize = 14f; setTextColor(Color.LTGRAY); setPadding(0, 0, 0, dp(12))
        }, match())
        val username = EditText(this).apply {
            hint = "OpenSubtitles username"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val password = EditText(this).apply {
            hint = "OpenSubtitles password"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        form.addView(username, LinearLayout.LayoutParams(-1, dp(58)))
        form.addView(password, LinearLayout.LayoutParams(-1, dp(58)))
        val dialog = AlertDialog.Builder(this)
            .setTitle("Connect OpenSubtitles")
            .setView(form)
            .setPositiveButton("Connect", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val user = username.text.toString().trim()
                val pass = password.text.toString()
                if (user.isBlank() || pass.isBlank()) {
                    showOpenSubtitlesError("Enter your OpenSubtitles username and password to connect.")
                    return@setOnClickListener
                }
                dialog.dismiss()
                val progress = showOpenSubtitlesProgress("Connecting to OpenSubtitles…")
                Thread {
                    try {
                        val session = openSubtitlesClient.login(user, pass)
                        prefs.edit()
                            .putString("opensubtitles_token", session.token)
                            .putString("opensubtitles_base_url", session.baseUrl)
                            .apply()
                        runOnUiThread {
                            progress.dismiss()
                            refresh()
                            AlertDialog.Builder(this).setMessage("OpenSubtitles is connected. Search for a movie or show to find subtitles.")
                                .setPositiveButton("OK", null).show()
                        }
                    } catch (error: Exception) {
                        runOnUiThread {
                            progress.dismiss()
                            showOpenSubtitlesError(error.message ?: "Could not connect to OpenSubtitles.")
                        }
                    }
                }.start()
            }
        }
        dialog.show()
    }

    private fun openSubtitleSearch() {
        if (BuildConfig.OPENSUBTITLES_API_KEY.isBlank()) {
            showOpenSubtitlesError("OpenSubtitles search is unavailable until this app has its own API key.")
            return
        }
        val token = prefs.getString("opensubtitles_token", "").orEmpty()
        if (token.isBlank()) {
            AlertDialog.Builder(this)
                .setMessage("Connect your OpenSubtitles account before searching.")
                .setPositiveButton("Connect") { _, _ -> configureOpenSubtitles() }
                .setNegativeButton("Cancel", null).show()
            return
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        val title = EditText(this).apply {
            hint = "Movie or show title"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            isFocusable = true
        }
        val languages = listOf(
            "English" to "en", "Arabic" to "ar", "French" to "fr", "German" to "de",
            "Hindi" to "hi", "Italian" to "it", "Japanese" to "ja", "Korean" to "ko",
            "Persian" to "fa", "Portuguese" to "pt", "Russian" to "ru", "Spanish" to "es",
            "Turkish" to "tr", "Ukrainian" to "uk"
        )
        val contentTypes = listOf("Movie" to "movie", "TV show" to "episode")
        val contentType = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, contentTypes.map { it.first }).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(0)
        }
        val language = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, languages.map { it.first }).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(0)
        }
        form.addView(title, LinearLayout.LayoutParams(-1, dp(58)))
        form.addView(contentType, LinearLayout.LayoutParams(-1, dp(58)))
        form.addView(language, LinearLayout.LayoutParams(-1, dp(58)))
        val dialog = AlertDialog.Builder(this)
            .setTitle("Search OpenSubtitles")
            .setView(form)
            .setPositiveButton("Search", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val query = title.text.toString().trim()
                if (query.isBlank()) {
                    showOpenSubtitlesError("Enter a movie or show title to search.")
                    return@setOnClickListener
                }
                val lang = languages.getOrNull(language.selectedItemPosition)?.second ?: "en"
                val type = contentTypes.getOrNull(contentType.selectedItemPosition)?.second ?: "movie"
                dialog.dismiss()
                searchOpenSubtitles(query, lang, type)
            }
        }
        dialog.show()
    }

    private fun searchOpenSubtitles(query: String, language: String, type: String) {
        val base = prefs.getString("opensubtitles_base_url", "https://api.opensubtitles.com/api/v1").orEmpty()
        val progress = showOpenSubtitlesProgress("Searching OpenSubtitles…")
        Thread {
            try {
                val results = openSubtitlesClient.search(base, query, language, type)
                runOnUiThread {
                    progress.dismiss()
                    if (results.isEmpty()) {
                        showOpenSubtitlesError("No subtitles found. Try another title or language.")
                    } else {
                        showOpenSubtitleGroups(results)
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    progress.dismiss()
                    showOpenSubtitlesError(error.message ?: "OpenSubtitles search failed.")
                }
            }
        }.start()
    }

    private fun showOpenSubtitleGroups(groups: List<OpenSubtitleGroup>) {
        lateinit var dialog: AlertDialog
        lateinit var showFiles: (OpenSubtitleGroup) -> Unit
        val header = TextView(this).apply {
            text = "Choose a title · ${groups.size} found"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(18), dp(10), dp(18), dp(8))
        }
        val message = TextView(this).apply {
            text = "Select a title to view its subtitle files."
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(dp(18), 0, dp(18), dp(8))
        }
        val back = simpleButton("‹  Back to titles") { }
        back.visibility = View.GONE
        val filesList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), 0, dp(18), dp(10))
        }
        val filesScroll = android.widget.ScrollView(this).apply {
            visibility = View.GONE
            isFillViewport = true
            addView(filesList)
        }
        var highlightedTitlePosition = 0
        val grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(168)
            horizontalSpacing = dp(12)
            verticalSpacing = dp(12)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            setPadding(dp(16), dp(10), dp(16), dp(12))
            isFocusable = true
            isFocusableInTouchMode = true
            adapter = object : BaseAdapter() {
                override fun getCount() = groups.size
                override fun getItem(position: Int) = groups[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, recycled: View?, parent: android.view.ViewGroup): View {
                    val group = groups[position]
                    val card = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        isFocusable = true
                        isFocusableInTouchMode = true
                        isClickable = true
                        isSelected = position == highlightedTitlePosition
                        setPadding(dp(8), dp(8), dp(8), dp(9))
                        val normal = GradientDrawable().apply {
                            setColor(Color.rgb(34, 38, 45)); cornerRadius = dp(12).toFloat()
                            setStroke(dp(1), Color.rgb(75, 81, 90))
                        }
                        val focused = GradientDrawable().apply {
                            setColor(Color.rgb(39, 48, 35)); cornerRadius = dp(12).toFloat()
                            setStroke(dp(3), Color.rgb(194, 242, 118))
                        }
                        background = android.graphics.drawable.StateListDrawable().apply {
                            addState(intArrayOf(android.R.attr.state_focused), focused)
                            addState(intArrayOf(android.R.attr.state_selected), focused)
                            addState(intArrayOf(), normal)
                        }
                        setOnFocusChangeListener { view, hasFocus ->
                            if (hasFocus) {
                                highlightedTitlePosition = position
                                val siblings = view.parent as? android.view.ViewGroup
                                for (index in 0 until (siblings?.childCount ?: 0)) {
                                    siblings?.getChildAt(index)?.isSelected = false
                                }
                                view.isSelected = true
                            }
                        }
                    }
                    val poster = FrameLayout(this@MainActivity).apply {
                        background = GradientDrawable().apply { setColor(Color.rgb(25, 30, 35)); cornerRadius = dp(7).toFloat() }
                        clipToOutline = true
                    }
                    val placeholder = TextView(this@MainActivity).apply {
                        text = group.title.take(2).uppercase()
                        textSize = 26f; setTypeface(null, android.graphics.Typeface.BOLD)
                        setTextColor(Color.rgb(194, 242, 118)); gravity = Gravity.CENTER
                    }
                    val image = ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                    poster.addView(image, FrameLayout.LayoutParams(-1, -1))
                    poster.addView(placeholder, FrameLayout.LayoutParams(-1, -1))
                    card.addView(poster, LinearLayout.LayoutParams(-1, dp(158)))
                    card.addView(TextView(this@MainActivity).apply {
                        text = group.title + if (group.year.isNotBlank()) " (${group.year})" else ""
                        textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                        maxLines = 2; setPadding(0, dp(7), 0, dp(2))
                    }, LinearLayout.LayoutParams(-1, -2))
                    card.addView(TextView(this@MainActivity).apply {
                        text = "${group.files.size} subtitles · ${if (group.type == "movie") "Movie" else "TV show"}"
                        textSize = 12f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER
                    }, LinearLayout.LayoutParams(-1, -2))
                    card.setOnClickListener { showFiles(group) }
                    loadOpenSubtitleCover(group.coverUrl, image, placeholder)
                    return card
                }
            }
        }
        showFiles = { group ->
            header.text = group.displayName()
            message.text = "Choose a subtitle file to download and load on the TV."
            back.visibility = View.VISIBLE
            grid.visibility = View.GONE
            filesList.removeAllViews()
            group.files.forEach { choice ->
                val button = simpleButton(choice.displayName() + "\n" + choice.language.uppercase() +
                    " · ${choice.downloads} downloads${if (choice.hearingImpaired) " · SDH" else ""}") {
                    group.files.forEach { file -> filesList.findViewWithTag<View>("file-${file.fileId}")?.isEnabled = false }
                    message.text = "Downloading ${choice.fileName} to the TV…"
                    val title = group.title + if (group.year.isNotBlank()) " (${group.year})" else ""
                    downloadOpenSubtitle(choice, title, choice.language) { success, result ->
                        if (success) {
                            dialog.dismiss()
                            AlertDialog.Builder(this).setMessage("Downloaded and loaded $result on the TV.")
                                .setPositiveButton("OK", null).show()
                        } else {
                            message.text = "Download failed: $result"
                            group.files.forEach { file -> filesList.findViewWithTag<View>("file-${file.fileId}")?.isEnabled = true }
                        }
                    }
                }.apply {
                    tag = "file-${choice.fileId}"
                    textSize = 14f
                    isFocusable = true
                    isFocusableInTouchMode = true
                }
                filesList.addView(button, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
            }
            filesScroll.visibility = View.VISIBLE
            filesScroll.post { filesList.getChildAt(0)?.requestFocus() }
        }
        back.setOnClickListener {
            filesScroll.visibility = View.GONE
            back.visibility = View.GONE
            header.text = "Choose a title · ${groups.size} found"
            message.text = "Select a title to view its subtitle files."
            grid.visibility = View.VISIBLE
            grid.post { grid.getChildAt(0)?.requestFocus() }
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header, match())
            addView(message, match())
            addView(back, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(16), 0, dp(16), dp(6))
            })
            addView(grid, LinearLayout.LayoutParams(-1, dp(430)))
            addView(filesScroll, LinearLayout.LayoutParams(-1, dp(430)))
        }
        dialog = AlertDialog.Builder(this).setTitle("OpenSubtitles search results")
            .setView(content).setNegativeButton("Close", null).create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnKeyListener { _, keyCode, event ->
            if (grid.visibility == View.VISIBLE && event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                grid.setSelection(highlightedTitlePosition)
                grid.post {
                    val childIndex = highlightedTitlePosition - grid.firstVisiblePosition
                    grid.getChildAt(childIndex)?.requestFocus()
                }
                true
            } else false
        }
        grid.post { grid.getChildAt(0)?.requestFocus() }
    }

    private fun loadOpenSubtitleCover(url: String, image: ImageView, placeholder: TextView) {
        val uri = try { Uri.parse(url) } catch (_: Exception) { return }
        val host = uri.host.orEmpty()
        if (uri.scheme != "https" || !host.matches(Regex("s[0-9]+\\.opensubtitles\\.com"))) return
        image.tag = url
        Thread {
            var connection: HttpURLConnection? = null
            val bitmap = try {
                connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000; readTimeout = 6000; instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "SubBeam/${BuildConfig.VERSION_NAME}")
                }
                if (connection.responseCode !in 200..299 || connection.contentLengthLong > 4L * 1024 * 1024) null
                else {
                    val bytes = connection.inputStream.use { input ->
                        val output = ByteArrayOutputStream(); val buffer = ByteArray(8192); var total = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > 4 * 1024 * 1024) break
                            output.write(buffer, 0, count)
                        }
                        if (total > 4 * 1024 * 1024) ByteArray(0) else output.toByteArray()
                    }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            } catch (_: Exception) { null } finally { connection?.disconnect() }
            if (bitmap != null) runOnUiThread {
                if (image.tag == url) { image.setImageBitmap(bitmap); placeholder.visibility = View.GONE }
            }
        }.start()
    }

    private fun downloadOpenSubtitle(
        choice: OpenSubtitleChoice,
        subtitleTitle: String,
        subtitleLanguage: String,
        onComplete: (Boolean, String) -> Unit
    ) {
        val token = prefs.getString("opensubtitles_token", "").orEmpty()
        val base = prefs.getString("opensubtitles_base_url", "https://api.opensubtitles.com/api/v1").orEmpty()
        Thread {
            try {
                val downloaded = openSubtitlesClient.download(token, base, choice.fileId)
                val subtitleText = decodeSubtitle(downloaded.bytes)
                val cues = SrtParser.parse(subtitleText)
                if (cues.isEmpty()) throw IOException("The downloaded subtitle file contains no valid SRT entries.")
                val safeName = downloaded.fileName.substringAfterLast('/')
                    .replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "opensubtitles.srt" }
                val folder = File(filesDir, "subtitles").apply { mkdirs() }
                val localFile = File(folder, safeName)
                localFile.writeBytes(downloaded.bytes)
                val json = JSONArray()
                cues.forEach { cue -> json.put(JSONObject().put("start", cue.start).put("end", cue.end).put("text", cue.text)) }
                prefs.edit()
                    .putString("cues", json.toString())
                    .putString("filename", safeName)
                    .putString("subtitle_title", subtitleTitle)
                    .putString("subtitle_language", subtitleLanguage)
                    .putLong("subtitle_clock_ms", 0L)
                    .putLong("subtitle_sync_offset_ms", 0L)
                    .putString("downloaded_subtitle_path", localFile.absolutePath)
                    .apply()
                val oldRecent = try { JSONArray(prefs.getString("recent_subtitle_downloads", "[]")) } catch (_: Exception) { JSONArray() }
                val recentItems = (0 until oldRecent.length()).mapNotNull { oldRecent.optJSONObject(it) }
                    .filterNot { it.optString("fileName") == safeName }
                val newRecent = JSONArray().put(JSONObject().put("fileName", safeName).put("title", subtitleTitle).put("language", subtitleLanguage))
                recentItems.take(7).forEach { newRecent.put(it) }
                prefs.edit().putString("recent_subtitle_downloads", newRecent.toString()).apply()
                runOnUiThread {
                    refresh()
                    if (Settings.canDrawOverlays(this)) command(SubtitleOverlayService.LOAD)
                    onComplete(true, "$safeName (${cues.size} subtitle entries)")
                }
            } catch (error: Exception) {
                runOnUiThread {
                    onComplete(false, error.message ?: "Subtitle download failed.")
                }
            }
        }.start()
    }

    private fun manageDownloadedSubtitles() {
        val folder = File(filesDir, "subtitles")
        val downloads = folder.listFiles()
            ?.filter { it.isFile && it.extension.equals("srt", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        if (downloads.isEmpty()) {
            showOpenSubtitlesError("There are no downloaded subtitle files to delete.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Downloaded subtitles · ${downloads.size}")
            .setItems(downloads.map { downloadedSubtitleLabel(it) }.toTypedArray()) { _, index ->
                showDownloadedSubtitleActions(downloads[index])
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun downloadedSubtitleLabel(file: File): String {
        val records = try { JSONArray(prefs.getString("recent_subtitle_downloads", "[]")) } catch (_: Exception) { JSONArray() }
        val record = (0 until records.length()).mapNotNull { records.optJSONObject(it) }
            .firstOrNull { it.optString("fileName") == file.name }
        val title = record?.optString("title")?.takeIf { it.isNotBlank() } ?: file.name
        val language = record?.optString("language")?.takeIf { it.isNotBlank() } ?: "Subtitle"
        val date = SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(file.lastModified()))
        return "$title · $language · $date"
    }

    private fun showDownloadedSubtitleActions(file: File) {
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(arrayOf("Load this subtitle", "Delete from TV")) { _, choice ->
                if (choice == 0) loadManagedDownloadedSubtitle(file) else confirmDeleteDownloadedSubtitle(file)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun loadManagedDownloadedSubtitle(file: File) {
        try {
            val folder = File(filesDir, "subtitles").canonicalFile
            val safeFile = file.canonicalFile
            if (safeFile.parentFile != folder || !safeFile.isFile) throw IOException("That downloaded subtitle is no longer available.")
            val parsed = SrtParser.parse(decodeSubtitle(safeFile.readBytes()))
            if (parsed.isEmpty()) throw IOException("This subtitle file contains no valid SRT entries.")
            val data = JSONArray().also { array -> parsed.forEach { cue ->
                array.put(JSONObject().put("start", cue.start).put("end", cue.end).put("text", cue.text))
            } }
            val records = try { JSONArray(prefs.getString("recent_subtitle_downloads", "[]")) } catch (_: Exception) { JSONArray() }
            val record = (0 until records.length()).mapNotNull { records.optJSONObject(it) }
                .firstOrNull { it.optString("fileName") == safeFile.name }
            prefs.edit().putString("cues", data.toString()).putString("filename", safeFile.name)
                .putString("subtitle_title", record?.optString("title")?.takeIf { it.isNotBlank() } ?: safeFile.name.substringBeforeLast('.'))
                .putString("subtitle_language", record?.optString("language")?.takeIf { it.isNotBlank() } ?: "Unknown")
                .putLong("subtitle_clock_ms", 0L).putLong("subtitle_sync_offset_ms", 0L)
                .putString("downloaded_subtitle_path", safeFile.absolutePath).apply()
            if (Settings.canDrawOverlays(this)) command(SubtitleOverlayService.LOAD)
            refresh()
            AlertDialog.Builder(this).setMessage("Loaded ${safeFile.name}. Any saved sync for this subtitle will be restored.")
                .setPositiveButton("OK", null).show()
        } catch (error: Exception) {
            showOpenSubtitlesError(error.message ?: "Could not load that subtitle.")
        }
    }

    private fun confirmDeleteDownloadedSubtitle(file: File) {
        val folder = File(filesDir, "subtitles")
        val safeFile = try {
            file.canonicalPath.startsWith(folder.canonicalPath + File.separator)
        } catch (_: IOException) { false }
        if (!safeFile) {
            showOpenSubtitlesError("That file is outside the app's subtitle storage.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Delete downloaded subtitle?")
            .setMessage("${file.name} will be removed from this TV.")
            .setPositiveButton("Delete") { _, _ ->
                if (!file.delete()) {
                    showOpenSubtitlesError("The file could not be deleted.")
                    return@setPositiveButton
                }
                val activePath = prefs.getString("downloaded_subtitle_path", null)
                val deletedActive = try { activePath != null && File(activePath).canonicalPath == file.canonicalPath }
                    catch (_: IOException) { false }
                if (deletedActive) {
                    prefs.edit().putString("cues", "[]").remove("filename")
                        .remove("subtitle_title").remove("subtitle_language")
                        .putLong("subtitle_clock_ms", 0L).putLong("subtitle_sync_offset_ms", 0L)
                        .remove("downloaded_subtitle_path").apply()
                    if (Settings.canDrawOverlays(this)) command(SubtitleOverlayService.LOAD)
                    refresh()
                }
                val history = try { JSONArray(prefs.getString("recent_subtitle_downloads", "[]")) } catch (_: Exception) { JSONArray() }
                val updatedHistory = JSONArray()
                (0 until history.length()).mapNotNull { history.optJSONObject(it) }
                    .filterNot { it.optString("fileName") == file.name }
                    .forEach { updatedHistory.put(it) }
                prefs.edit().putString("recent_subtitle_downloads", updatedHistory.toString()).apply()
                AlertDialog.Builder(this)
                    .setMessage(if (deletedActive) "Deleted and unloaded ${file.name}." else "Deleted ${file.name}.")
                    .setPositiveButton("OK", null).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showOpenSubtitlesProgress(message: String): ProgressDialog = ProgressDialog(this).apply {
        setMessage(message)
        setCancelable(false)
        show()
    }

    private fun showOpenSubtitlesError(message: String) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("OK", null).show()
    }

    private fun chooseSrt() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/x-subrip", "text/plain", "application/octet-stream"))
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, pickSrt)
    }

    @Deprecated("Activity result API is sufficient for this small TV utility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != pickSrt || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        try {
            val stream = contentResolver.openInputStream(uri)
                ?: throw IOException("The selected file provider returned no data stream.")
            val bytes = stream.use { it.readBytes() }
            val cues = SrtParser.parse(decodeSubtitle(bytes))
            if (cues.isEmpty()) {
                AlertDialog.Builder(this).setMessage("The file opened, but it contains no valid SRT subtitle entries.")
                    .setPositiveButton("OK", null).show()
                return
            }
            val json = JSONArray()
            cues.forEach { cue -> json.put(JSONObject().put("start", cue.start).put("end", cue.end).put("text", cue.text)) }
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "Subtitles loaded"
            val title = name.substringBeforeLast('.', name).ifBlank { "Subtitles loaded" }
            prefs.edit().putString("cues", json.toString()).putString("filename", name)
                .putString("subtitle_title", title).putString("subtitle_language", "Not specified")
                .putLong("subtitle_clock_ms", 0L).putLong("subtitle_sync_offset_ms", 0L).apply()
            refresh()
            if (Settings.canDrawOverlays(this)) {
                try {
                    command(SubtitleOverlayService.LOAD)
                } catch (error: Exception) {
                    AlertDialog.Builder(this)
                        .setMessage("SRT loaded (${cues.size} entries), but the overlay could not start: ${error.message ?: error.javaClass.simpleName}")
                        .setPositiveButton("OK", null).show()
                }
            }
        } catch (error: Exception) {
            val detail = error.message?.take(180) ?: error.javaClass.simpleName
            AlertDialog.Builder(this).setMessage("Could not import this SRT: $detail")
                .setPositiveButton("OK", null).show()
        }
    }

    private fun decodeSubtitle(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        }
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252"))
        }
    }

    private fun requestOverlayPermission() {
        if (Settings.canDrawOverlays(this)) { refresh(); return }
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (error: Exception) {
                AlertDialog.Builder(this)
                    .setMessage("Open Android Settings > Apps > Special app access > Display over other apps, then allow SubBeam. (${error.message ?: "Settings screen unavailable"})")
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private fun command(action: String, amount: Long = 0L) {
        val intent = Intent(this, SubtitleOverlayService::class.java).setAction(action).putExtra("amount", amount)
        startService(intent)
    }

    private fun refresh() {
        val loaded = try { JSONArray(prefs.getString("cues", "[]")).length() > 0 } catch (_: Exception) { false }
        val baseStatus = when {
            !Settings.canDrawOverlays(this) -> "Permission needed: allow ‘Display over other apps’"
            !loaded -> "Choose an SRT file to begin"
            else -> "${prefs.getString("filename", "SRT loaded")} · overlay permission granted"
        }
        val subtitleInfo = if (loaded) {
            "Subtitle loaded · ${prefs.getString("subtitle_title", prefs.getString("filename", "SRT loaded"))} · ${prefs.getString("subtitle_language", "Not specified")}"
        } else "No subtitle loaded"
        val duration = subtitleDurationSeconds()
        status.text = buildList {
            add(baseStatus)
            add(subtitleInfo)
            if (loaded && duration > 0.0) add("Approx. SRT runtime · ${formatRuntime(duration)}")
        }.joinToString("\n")
        if (::openSubtitlesStatus.isInitialized) {
            val connected = prefs.getString("opensubtitles_token", "").orEmpty().isNotBlank()
            openSubtitlesStatus.text = if (connected) "OPENSUBTITLES · CONNECTED" else "OPENSUBTITLES · NOT CONNECTED"
            openSubtitlesStatus.setTextColor(if (connected) Color.rgb(194, 242, 118) else Color.rgb(255, 82, 82))
            openSubtitlesButton.text = if (connected) "Reconnect OpenSubtitles account" else "Connect OpenSubtitles account"
        }
        if (::autoSyncInfo.isInitialized) {
            val access = PlaybackSessionNotificationListener.hasAccess(this)
            val enabled = prefs.getBoolean("media_sync_enabled", false) && access
            autoSyncInfo.text = when {
                enabled && prefs.getString("media_session_app", "").orEmpty().isNotBlank() -> {
                    val title = prefs.getString("media_session_title", "").orEmpty()
                    "AUTO SYNC · ${prefs.getString("media_session_app", "")}" + if (title.isNotBlank()) " · $title" else ""
                }
                enabled -> "AUTO SYNC · ON · Open Netflix, Max, or Prime Video to follow playback"
                access -> "AUTO SYNC · READY TO TURN ON"
                else -> "AUTO SYNC · OFF · Notification access is needed"
            }
            autoSyncInfo.setTextColor(if (enabled) Color.rgb(194, 242, 118) else if (access) Color.LTGRAY else Color.rgb(255, 193, 7))
            autoSyncButton.text = if (enabled) "Turn automatic playback sync off" else if (access) "Turn automatic playback sync on" else "Set up automatic playback sync"
        }
        if (::remoteInfo.isInitialized) {
            val isRunning = prefs.getBoolean("phone_remote_running", false)
            remoteInfo.isFocusable = isRunning
            remoteInfo.isClickable = isRunning
            remoteInfo.text = when {
                isRunning -> {
                    val addresses = remoteAddresses()
                    if (addresses.isEmpty()) "PHONE REMOTE: RUNNING · TV network address unavailable"
                    else "PHONE REMOTE: RUNNING\nOpen on phone: ${addresses.joinToString("   or   ") { "http://$it:8765" }}\nPairing code: ${prefs.getString("phone_remote_pairing_code", "")}"
                }
                prefs.getBoolean("phone_remote_enabled", false) -> "PHONE REMOTE: STARTING…"
                prefs.getString("phone_remote_error", "").orEmpty().isNotBlank() -> "PHONE REMOTE: OFF · ${prefs.getString("phone_remote_error", "Could not start")}"
                else -> "PHONE REMOTE: OFF"
            }
            remoteInfo.setTextColor(when {
                isRunning -> Color.rgb(194, 242, 118)
                prefs.getBoolean("phone_remote_enabled", false) -> Color.rgb(255, 193, 7)
                else -> Color.rgb(255, 82, 82)
            })
        }
        refreshAppearance()
    }

    private fun verifyRemoteServer() {
        val generation = ++remoteProbeGeneration
        Thread {
            val running = try {
                Socket().use { socket -> socket.connect(InetSocketAddress("127.0.0.1", 8765), 350) }
                true
            } catch (_: Exception) { false }
            runOnUiThread {
                if (generation != remoteProbeGeneration) return@runOnUiThread
                prefs.edit().putBoolean("phone_remote_enabled", running)
                    .putBoolean("phone_remote_running", running).remove("phone_remote_error").apply()
                refresh()
            }
        }.start()
    }

    private fun remoteAddresses(): List<String> = try {
        Collections.list(NetworkInterface.getNetworkInterfaces()).asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { Collections.list(it.inetAddresses).asSequence() }
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && it.hostAddress?.startsWith("169.254.") != true }
            .mapNotNull { it.hostAddress }.distinct().toList()
    } catch (_: Exception) { emptyList() }

    private fun remoteAddress(): String? = remoteAddresses().firstOrNull()?.let { "http://$it:8765" }

    private fun subtitleDurationSeconds(): Double = try {
        val array = JSONArray(prefs.getString("cues", "[]"))
        (0 until array.length()).mapNotNull { array.optJSONObject(it)?.optDouble("end") }
            .maxOrNull() ?: 0.0
    } catch (_: Exception) { 0.0 }

    private fun formatRuntime(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0L)
        return String.format(java.util.Locale.ROOT, "%02d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60)
    }

    private fun configureAutomaticSync() {
        if (PlaybackSessionNotificationListener.hasAccess(this)) {
            val enabled = !prefs.getBoolean("media_sync_enabled", false)
            prefs.edit().putBoolean("media_sync_enabled", enabled).apply()
            command(SubtitleOverlayService.AUTO_SYNC, if (enabled) 1L else 0L)
            refresh()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Allow playback sync")
            .setMessage("Android requires Notification access so SubBeam can read playback positions reported by Netflix, Max, or Prime Video. Android describes this as broad notification access; SubBeam uses it to check media sessions and sync the subtitle clock.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open settings") { _, _ ->
                prefs.edit().putBoolean("media_sync_setup_pending", true).apply()
                try { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                catch (_: Exception) {
                    prefs.edit().putBoolean("media_sync_setup_pending", false).apply()
                    AlertDialog.Builder(this).setMessage("Open TV Settings → Apps → Special app access → Notification access, then enable SubBeam playback sync.")
                        .setPositiveButton("OK", null).show()
                }
            }.show()
    }

    override fun onResume() {
        super.onResume()
        if (prefs.getBoolean("media_sync_setup_pending", false)) {
            val granted = PlaybackSessionNotificationListener.hasAccess(this)
            prefs.edit().putBoolean("media_sync_setup_pending", false)
                .putBoolean("media_sync_enabled", granted).apply()
            if (granted) command(SubtitleOverlayService.AUTO_SYNC, 1L)
        }
        refresh(); verifyRemoteServer()
        statusRefreshHandler.removeCallbacks(statusRefresh)
        statusRefreshHandler.postDelayed(statusRefresh, 1200L)
    }

    override fun onPause() {
        statusRefreshHandler.removeCallbacks(statusRefresh)
        super.onPause()
    }

}
