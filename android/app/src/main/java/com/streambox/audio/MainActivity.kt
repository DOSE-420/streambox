package com.streambox.audio

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/**
 * One scrolling screen: status, PCs on the network, sound (quality + sample rate), volume, latency.
 * Look: dark cards, teal accent, condensed italic headings, vector icons, selected item highlighted white.
 */
class MainActivity : Activity() {

    // palette
    private val cBg = Color.parseColor("#0B0F12")
    private val cCard = Color.parseColor("#12181C")
    private val cRow = Color.parseColor("#172026")
    private val cText = Color.parseColor("#F2F5F7")
    private val cMuted = Color.parseColor("#7E8C94")
    private val cAccent = Color.parseColor("#2DD4BF")
    private val cOnAccent = Color.parseColor("#06201C")
    private val cAmber = Color.parseColor("#FBBF24")
    private val cDanger = Color.parseColor("#F87171")

    private val matchParent = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

    private lateinit var statusDot: View
    private lateinit var statusChip: TextView
    private lateinit var eq: EqView
    private lateinit var heroTitle: TextView
    private lateinit var heroSub: TextView
    private lateinit var statsRow: LinearLayout
    private lateinit var statBuffer: TextView
    private lateinit var statLost: TextView
    private lateinit var statGlitches: TextView
    private lateinit var disconnectButton: Button
    private lateinit var deviceList: LinearLayout
    private lateinit var manualBox: LinearLayout
    private lateinit var hostInput: EditText
    private lateinit var volumeValue: TextView
    private lateinit var soundHint: TextView
    private lateinit var modeHint: TextView
    private val modeButtons = ArrayList<TextView>()
    private val qualityChips = ArrayList<TextView>()
    private val rateChips = ArrayList<TextView>()

    private lateinit var discovery: DeviceDiscovery
    private var devices: List<Device> = emptyList()

    private val engineListener: (EngineState) -> Unit = { s -> runOnUiThread { render(s) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StreamEngine.init(this)
        volumeControlStream = AudioManager.STREAM_MUSIC // hardware volume keys control playback here
        window.statusBarColor = cBg
        window.navigationBarColor = cBg

        buildUi()

        discovery = DeviceDiscovery { list ->
            runOnUiThread {
                devices = list
                refreshList()
            }
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onStart() {
        super.onStart()
        discovery.start()
        StreamEngine.addListener(engineListener)
        render(StreamEngine.state)
    }

    override fun onStop() {
        discovery.stop()
        StreamEngine.removeListener(engineListener)
        super.onStop()
    }

    // ---- actions ----

    private fun connectTo(device: Device) {
        StreamService.connect(this, device)
    }

    private fun connectManual() {
        val text = hostInput.text.toString().trim()
        if (text.isEmpty()) return
        val host = if (text.contains(":")) text.substringBeforeLast(":") else text
        val port = if (text.contains(":"))
            text.substringAfterLast(":").toIntOrNull() ?: Protocol.DEFAULT_CONTROL_PORT
        else Protocol.DEFAULT_CONTROL_PORT
        Prefs.setManualHost(this, text)
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(hostInput.windowToken, 0)
        connectTo(Device("PC ($host)", host, port))
    }

    private fun pickQuality(index: Int) {
        Prefs.setQuality(this, Options.qualities[index])
        paintChips(qualityChips, index)
        updateSoundHint()
        reconnectIfStreaming()
    }

    private fun pickRate(index: Int) {
        Prefs.setSampleRate(this, Options.rates[index])
        paintChips(rateChips, index)
        updateSoundHint()
        reconnectIfStreaming()
    }

    /** Quality and sample rate are negotiated when connecting, so apply a change by reconnecting. */
    private fun reconnectIfStreaming() {
        val st = StreamEngine.state
        val d = st.device
        if (st.phase != Phase.IDLE && d != null) connectTo(d)
    }

    private fun updateSoundHint() {
        val rate = Prefs.sampleRate(this)
        val kbps = Prefs.quality(this)
        soundHint.text = when {
            rate == 44100 -> "44.1 kHz (CD) is always sent lossless, about 1.4 Mbps. Some phones convert the rate, which can add a little delay."
            rate == 96000 -> "96 kHz (hi-res) is always sent lossless, about 3 Mbps. Needs strong 5 GHz Wi-Fi, and phones that convert the rate add delay."
            rate == 24000 -> "Half the bandwidth of 48 kHz, with softer treble."
            rate == 16000 -> "Voice quality: smallest bandwidth, no high frequencies."
            kbps == 0 -> "Lossless: no compression at all. Best on strong 5 GHz Wi-Fi."
            rate == 48000 -> "48 kHz matches most phones, which gives the lowest delay."
            else -> "Auto follows the settings chosen in the Windows app."
        }
    }

    // ---- rendering ----

    private fun render(s: EngineState) {
        val name = s.device?.name ?: "your PC"
        val streaming = s.phase == Phase.STREAMING

        val chipText: String
        val chipColor: Int
        when (s.phase) {
            Phase.IDLE -> {
                heroTitle.text = "READY"
                heroTitle.setTextColor(cText)
                heroSub.text = "Pick a PC below to start streaming its audio."
                chipText = "Idle"; chipColor = cMuted
            }
            Phase.CONNECTING -> {
                heroTitle.text = "CONNECTING"
                heroTitle.setTextColor(cAmber)
                heroSub.text = "Reaching $name…"
                chipText = "Connecting"; chipColor = cAmber
            }
            Phase.BUFFERING -> {
                heroTitle.text = "BUFFERING"
                heroTitle.setTextColor(cAmber)
                heroSub.text = "Preparing audio from $name…"
                chipText = "Buffering"; chipColor = cAmber
            }
            Phase.STREAMING -> {
                heroTitle.text = "STREAMING"
                heroTitle.setTextColor(cAccent)
                heroSub.text = "$name  ·  ${s.quality}"
                chipText = "Live"; chipColor = cAccent
            }
            Phase.RECONNECTING -> {
                heroTitle.text = "RECONNECTING"
                heroTitle.setTextColor(cAmber)
                heroSub.text = "Lost the connection to $name. Trying again…"
                chipText = "Reconnecting"; chipColor = cAmber
            }
        }
        statusChip.text = chipText
        (statusDot.background as GradientDrawable).setColor(chipColor)
        eq.setActive(streaming)

        statsRow.visibility = if (streaming) View.VISIBLE else View.GONE
        if (streaming) {
            statBuffer.text = "${s.bufferMs} ms"
            statLost.text = "${s.lost}"
            statGlitches.text = "${s.glitches}"
        }
        disconnectButton.visibility = if (s.phase == Phase.IDLE) View.GONE else View.VISIBLE
        refreshList()
    }

    private fun refreshList() {
        val st = StreamEngine.state
        val shown = ArrayList(devices)
        st.device?.let { d ->
            if (st.phase != Phase.IDLE && shown.none { it.host == d.host }) shown.add(0, d)
        }

        deviceList.removeAllViews()
        if (shown.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(26), dp(16), dp(26))
                background = shape(cCard, 20)
            }
            empty.addView(IconView(this, IconKind.WIFI, cMuted, 30))
            empty.addView(
                label("Searching your Wi-Fi…", 15f, cText, bold = true).apply { gravity = Gravity.CENTER },
                lp(wrap, wrap, top = 10)
            )
            empty.addView(
                label("Make sure StreamBox Audio is running on your PC and both are on the same Wi-Fi.", 13f, cMuted)
                    .apply { gravity = Gravity.CENTER },
                lp(wrap, wrap, top = 4)
            )
            deviceList.addView(empty, lp(matchParent, wrap))
            return
        }

        for (d in shown) {
            val connected = st.phase != Phase.IDLE && st.device?.host == d.host
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(16), dp(12))
                background = ripple(shape(if (connected) Color.WHITE else cCard, 18))
                isClickable = true
                setOnClickListener { connectTo(d) }
            }
            val tile = LinearLayout(this).apply {
                gravity = Gravity.CENTER
                background = shape(if (connected) Color.parseColor("#D5F5F0") else cRow, 12)
            }
            tile.addView(IconView(this, IconKind.MONITOR, if (connected) cOnAccent else cAccent, 22))
            row.addView(tile, lp(dp(42), dp(42), end = 14))

            val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            names.addView(label(d.name, 16f, if (connected) cOnAccent else cText, bold = true))
            names.addView(label(d.host, 12f, if (connected) Color.parseColor("#4B5A62") else cMuted))
            row.addView(names, lp(0, wrap, weight = 1f))

            if (connected) {
                row.addView(
                    label("CONNECTED", 11f, cOnAccent, bold = true).apply {
                        setPadding(dp(10), dp(4), dp(10), dp(4))
                        background = shape(cAccent, 20)
                    },
                    lp(wrap, wrap)
                )
            } else {
                row.addView(IconView(this, IconKind.CHEVRON, cMuted, 20), lp(wrap, wrap))
            }
            deviceList.addView(row, lp(matchParent, wrap, bottom = 8))
        }
    }

    private fun selectMode(mode: LatencyMode) {
        StreamEngine.setLatencyMode(mode)
        val modes = LatencyMode.values()
        modeButtons.forEachIndexed { i, tv ->
            val on = modes[i] == mode
            tv.setTextColor(if (on) cOnAccent else cMuted)
            tv.background = if (on) shape(Color.WHITE, 12) else null
        }
        modeHint.text = when (mode) {
            LatencyMode.LOWEST -> "Smallest possible delay. Adapts to your Wi-Fi in real time."
            LatencyMode.LOW -> "Very low delay with a little extra safety margin."
            LatencyMode.BALANCED -> "A good middle ground for busy Wi-Fi."
            LatencyMode.STABLE -> "Largest buffer. Best for weak or crowded Wi-Fi."
        }
    }

    private fun paintChips(views: List<TextView>, selected: Int) {
        views.forEachIndexed { i, tv ->
            val on = i == selected
            tv.setTextColor(if (on) cOnAccent else cMuted)
            tv.background = shape(if (on) Color.WHITE else cRow, 20)
        }
    }

    // ---- UI helpers ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun lp(
        width: Int, height: Int, weight: Float = 0f,
        top: Int = 0, bottom: Int = 0, start: Int = 0, end: Int = 0
    ) = LinearLayout.LayoutParams(width, height, weight).apply {
        topMargin = dp(top)
        bottomMargin = dp(bottom)
        marginStart = dp(start)
        marginEnd = dp(end)
    }

    private fun shape(fill: Int, radiusDp: Int, stroke: Int = 0, strokeDp: Int = 0) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeDp > 0) setStroke(dp(strokeDp), stroke)
        }

    private fun ripple(content: Drawable): Drawable =
        RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), content, null)

    private fun label(text: String, sp: Float, color: Int, bold: Boolean = false, display: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = sp
            setTextColor(color)
            typeface = when {
                display -> Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC)
                bold -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                else -> Typeface.DEFAULT
            }
        }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(18), dp(20), dp(20))
        background = shape(cCard, 24)
    }

    /** Icon + title row used at the top of each card. */
    private fun cardHeader(icon: IconKind, title: String, trailing: View? = null): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(IconView(this, icon, cAccent, 20), lp(wrap, wrap, end = 10))
        row.addView(label(title, 16f, cText, bold = true), lp(0, wrap, weight = 1f))
        if (trailing != null) row.addView(trailing, lp(wrap, wrap))
        return row
    }

    private fun caption(text: String) = label(text, 12f, cMuted, bold = true).apply { letterSpacing = 0.08f }

    private fun primaryButton(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        stateListAnimator = null
        textSize = 15f
        setTextColor(cOnAccent)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = ripple(shape(cAccent, 12))
        setOnClickListener { onClick() }
    }

    private fun chips(labels: List<String>, views: MutableList<TextView>, onPick: (Int) -> Unit): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        labels.forEachIndexed { i, text ->
            val tv = label(text, 13f, cMuted, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(10), dp(16), dp(10))
                setOnClickListener { onPick(i) }
            }
            views.add(tv)
            row.addView(tv, lp(wrap, wrap, end = 8))
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(row)
        }
    }

    private fun stat(icon: IconKind, caption: String): Pair<View, TextView> {
        val value = label("–", 18f, cText, display = true)
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(value)
            addView(label(caption, 11f, cMuted))
        }
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(10), dp(10))
            background = shape(cRow, 14)
            addView(IconView(this@MainActivity, icon, cAccent, 18), lp(wrap, wrap, end = 8))
            addView(text)
        }
        return tile to value
    }

    // ---- UI construction ----

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(cBg)
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(32))
        }
        scroll.addView(col, FrameLayout.LayoutParams(matchParent, wrap))

        // ---- app bar: logo, name, status chip ----
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logo = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = shape(cAccent, 12)
            addView(IconView(this@MainActivity, IconKind.WAVE, cOnAccent, 22))
        }
        bar.addView(logo, lp(dp(38), dp(38), end = 12))
        val brand = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        brand.addView(label("STREAMBOX", 18f, cText, display = true))
        brand.addView(label(" AUDIO", 18f, cAccent, display = true))
        bar.addView(brand, lp(0, wrap, weight = 1f))

        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(7), dp(14), dp(7))
            background = shape(cCard, 20)
        }
        statusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(cMuted)
            }
        }
        chip.addView(statusDot, lp(dp(8), dp(8), end = 8))
        statusChip = label("Idle", 12f, cText, bold = true)
        chip.addView(statusChip)
        bar.addView(chip, lp(wrap, wrap))
        col.addView(bar, lp(matchParent, wrap))

        // ---- hero ----
        val hero = card()
        eq = EqView(this, cAccent, Color.parseColor("#26323A"))
        hero.addView(eq, lp(matchParent, dp(54)))
        heroTitle = label("READY", 36f, cText, display = true)
        hero.addView(heroTitle, lp(matchParent, wrap, top = 10))
        heroSub = label("", 14f, cMuted)
        hero.addView(heroSub, lp(matchParent, wrap, top = 2))

        statsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        val (t1, v1) = stat(IconKind.CLOCK, "Buffer"); statBuffer = v1
        val (t2, v2) = stat(IconKind.WIFI, "Lost"); statLost = v2
        val (t3, v3) = stat(IconKind.ALERT, "Glitches"); statGlitches = v3
        statsRow.addView(t1, lp(0, wrap, weight = 1f, end = 8))
        statsRow.addView(t2, lp(0, wrap, weight = 1f, end = 8))
        statsRow.addView(t3, lp(0, wrap, weight = 1f))
        hero.addView(statsRow, lp(matchParent, wrap, top = 16))

        disconnectButton = Button(this).apply {
            text = "Disconnect"
            isAllCaps = false
            stateListAnimator = null
            textSize = 15f
            setTextColor(cDanger)
            background = ripple(shape(Color.TRANSPARENT, 14, cDanger, 1))
            visibility = View.GONE
            setOnClickListener { StreamService.stop(this@MainActivity) }
        }
        hero.addView(disconnectButton, lp(matchParent, dp(46), top = 16))
        col.addView(hero, lp(matchParent, wrap, top = 18))

        // ---- PCs ----
        val pcHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        pcHeader.addView(IconView(this, IconKind.MONITOR, cMuted, 16), lp(wrap, wrap, end = 8))
        pcHeader.addView(caption("YOUR PCS"))
        col.addView(pcHeader, lp(wrap, wrap, top = 26, bottom = 10))
        deviceList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(deviceList, lp(matchParent, wrap))

        val manualToggle = label("Can't see your PC? Enter its IP address", 13f, cAccent, bold = true)
        manualToggle.setPadding(0, dp(8), 0, dp(10))
        manualBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        hostInput = EditText(this).apply {
            hint = "192.168.1.10"
            setHintTextColor(cMuted)
            setTextColor(cText)
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = shape(cRow, 14)
            setText(Prefs.manualHost(this@MainActivity))
        }
        manualBox.addView(hostInput, lp(0, dp(48), weight = 1f, end = 8))
        manualBox.addView(primaryButton("Connect") { connectManual() }, lp(wrap, dp(48)))
        manualToggle.setOnClickListener {
            manualBox.visibility = if (manualBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        col.addView(manualToggle, lp(wrap, wrap))
        col.addView(manualBox, lp(matchParent, wrap))

        // ---- sound: quality + sample rate ----
        val sound = card()
        sound.addView(cardHeader(IconKind.TUNE, "Sound"))
        sound.addView(caption("QUALITY"), lp(wrap, wrap, top = 16, bottom = 8))
        sound.addView(chips(Options.qualityLabels, qualityChips) { pickQuality(it) }, lp(matchParent, wrap))
        sound.addView(caption("SAMPLE RATE (HZ)"), lp(wrap, wrap, top = 16, bottom = 8))
        sound.addView(chips(Options.rateLabels, rateChips) { pickRate(it) }, lp(matchParent, wrap))
        soundHint = label("", 12f, cMuted)
        sound.addView(soundHint, lp(matchParent, wrap, top = 12))
        col.addView(sound, lp(matchParent, wrap, top = 18))
        paintChips(qualityChips, Options.qualities.indexOf(Prefs.quality(this)).coerceAtLeast(0))
        paintChips(rateChips, Options.rates.indexOf(Prefs.sampleRate(this)).coerceAtLeast(0))
        updateSoundHint()

        // ---- volume ----
        val initialVolume = Prefs.volume(this)
        volumeValue = label("$initialVolume%", 14f, cText, bold = true)
        val volume = card()
        volume.addView(cardHeader(IconKind.SPEAKER, "Volume", volumeValue))
        volume.addView(SeekBar(this).apply {
            max = 100
            progress = initialVolume
            progressTintList = ColorStateList.valueOf(cAccent)
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#26323A"))
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    StreamEngine.setVolume(progress)
                    volumeValue.text = "$progress%"
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    Prefs.setVolume(this@MainActivity, sb.progress)
                }
            })
        }, lp(matchParent, wrap, top = 8))
        col.addView(volume, lp(matchParent, wrap, top = 14))

        // ---- latency ----
        val latency = card()
        latency.addView(cardHeader(IconKind.CLOCK, "Latency"))
        val segments = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = shape(cRow, 16)
        }
        val modes = LatencyMode.values()
        val shortNames = listOf("Lowest", "Low", "Balanced", "Stable")
        modes.forEachIndexed { i, mode ->
            val tv = label(shortNames[i], 13f, cMuted, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(11), 0, dp(11))
                setOnClickListener { selectMode(mode) }
            }
            modeButtons.add(tv)
            segments.addView(tv, lp(0, wrap, weight = 1f))
        }
        latency.addView(segments, lp(matchParent, wrap, top = 14))
        modeHint = label("", 12f, cMuted)
        latency.addView(modeHint, lp(matchParent, wrap, top = 10))
        col.addView(latency, lp(matchParent, wrap, top = 14))
        selectMode(StreamEngine.latencyMode)

        setContentView(scroll)
    }
}
