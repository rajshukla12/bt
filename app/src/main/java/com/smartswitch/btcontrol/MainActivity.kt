package com.smartswitch.btcontrol

import android.Manifest
import androLEFT_RIGHTid.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.switchmaterial.SwitchMaterial

@SuppressLint("MissingPermission", "SetTextI18n")
class MainActivity : AppCompatActivity(), BtManager.Listener {

    private class Holder(
        val card: MaterialCardView, val icon: ImageView, val name: TextView, val stateTxt: TextView,
        val sw: SwitchMaterial, val speedBox: View, val slider: Slider, val speedLabel: TextView,
        val iconBg: View, val dimBox: View, val dimSlider: Slider, val dimLabel: TextView
    ) {
        var anim: ObjectAnimator? = null
        var binding = false
    }

    private lateinit var items: MutableList<SwitchItem>
    private lateinit var scenes: MutableList<Scene>
    private val holders = mutableListOf<Holder>()

    private lateinit var grid: GridLayout
    private lateinit var txtStatus: TextView
    private lateinit var txtDevice: TextView
    private lateinit var imgBt: ImageView
    private lateinit var btnConnect: MaterialButton
    private lateinit var txtLog: TextView
    private lateinit var scrollLog: ScrollView
    private lateinit var cardTerminal: View
    private lateinit var btIconBg: View
    private lateinit var txtSummary: TextView
    private lateinit var sceneRow: LinearLayout

    // sensors
    private lateinit var cardSensors: View
    private lateinit var txtBattery: TextView
    private lateinit var txtBatteryLbl: TextView
    private lateinit var txtTemp: TextView
    private lateinit var txtHum: TextView
    private lateinit var boxBattery: View
    private lateinit var boxTemp: View
    private lateinit var boxHum: View

    // RGB
    private lateinit var cardRgb: View
    private lateinit var swRgb: SwitchMaterial
    private lateinit var rgbPreview: View
    private lateinit var txtRgb: TextView
    private lateinit var sliderHue: Slider
    private lateinit var sliderRgbBr: Slider
    private lateinit var txtRgbBr: TextView
    private var rgbOn = false
    private var rgbColor = 0x00AAFF
    private var rgbBr = 100
    private var rgbBinding = false
    private var lastRgbSend = 0L

    // Music
    private lateinit var btnMusic: MaterialButton
    private lateinit var musicLevel: LinearProgressIndicator
    private lateinit var txtMusic: TextView
    private lateinit var txtMusicIcon: TextView
    private lateinit var sliderSens: Slider
    private val music = MusicMeter { level, beat -> onMusicLevel(level, beat) }
    private var lastMusicSend = 0L
    private var musicHue = 0f

    // Timers started from the app: item index -> end time (elapsedRealtime)
    private val timers = mutableMapOf<Int, Long>()
    private val ticker = object : Runnable {
        override fun run() {
            if (timers.isNotEmpty()) {
                val now = SystemClock.elapsedRealtime()
                timers.entries.removeAll { it.value <= now }
                items.indices.forEach { bindStateText(it) }
            }
            handler.postDelayed(this, 15000)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val logLines = ArrayDeque<String>()
    private var reconnectAttempts = 0
    private var pendingAction: (() -> Unit)? = null

    private val presetColors = intArrayOf(
        0xFFFFFF, 0xFF0000, 0xFF7A00, 0xFFD600, 0x00E676, 0x00B0FF, 0x2962FF, 0xD500F9, 0xFF4081
    )

    // ------------------------------------------------------------------ permissions
    private val requiredPerms: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasPerms() = requiredPerms.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) {
            val a = pendingAction; pendingAction = null
            if (a != null) withBluetooth(a)
        } else {
            pendingAction = null
            permissionSettingsDialog("Bluetooth permission is needed to find and control your device. Please allow it in App Settings → Permissions → Nearby devices.")
        }
    }

    private val micPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startMusic()
        else permissionSettingsDialog("Microphone permission is needed for Music Party Mode. Please allow it in App Settings → Permissions → Microphone.")
    }

    private val enableBtLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val a = pendingAction; pendingAction = null
        if (BtManager.adapter?.isEnabled == true) a?.invoke()
        else toast("Please turn on Bluetooth")
    }

    private val voiceLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!text.isNullOrBlank()) handleVoice(text)
    }

    private fun permissionSettingsDialog(msg: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Permission required")
            .setMessage(msg)
            .setPositiveButton("Open Settings") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Makes sure permissions are granted and Bluetooth is ON, then runs [action]. */
    private fun withBluetooth(action: () -> Unit) {
        val ad = BtManager.adapter
        if (ad == null) { toast("This phone has no Bluetooth"); return }
        if (!hasPerms()) {
            pendingAction = action
            if (requiredPerms.any { shouldShowRequestPermissionRationale(it) }) {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Allow Bluetooth access")
                    .setMessage("The app needs Bluetooth (Nearby devices) permission to connect to your ESP32 / Bluetooth module.")
                    .setPositiveButton("Allow") { _, _ -> permLauncher.launch(requiredPerms) }
                    .setNegativeButton("Cancel") { _, _ -> pendingAction = null }
                    .show()
            } else permLauncher.launch(requiredPerms)
            return
        }
        if (!ad.isEnabled) {
            pendingAction = action
            enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }
        action()
    }

    // ------------------------------------------------------------------ lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.inflateMenu(R.menu.main_menu)
        toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.action_voice -> startVoice()
                R.id.action_devices -> showDevicePicker()
                R.id.action_disconnect -> { reconnectAttempts = 99; BtManager.disconnect() }
                R.id.action_settings -> startActivity(Intent(this, SettingsActivity::class.java))
            }
            true
        }

        grid = findViewById(R.id.grid)
        txtStatus = findViewById(R.id.txtStatus)
        txtDevice = findViewById(R.id.txtDevice)
        imgBt = findViewById(R.id.imgBt)
        btnConnect = findViewById(R.id.btnConnect)
        txtLog = findViewById(R.id.txtLog)
        scrollLog = findViewById(R.id.scrollLog)
        cardTerminal = findViewById(R.id.cardTerminal)
        btIconBg = findViewById(R.id.btIconBg)
        txtSummary = findViewById(R.id.txtSummary)
        sceneRow = findViewById(R.id.sceneRow)

        cardSensors = findViewById(R.id.cardSensors)
        txtBattery = findViewById(R.id.txtBattery)
        txtBatteryLbl = findViewById(R.id.txtBatteryLbl)
        txtTemp = findViewById(R.id.txtTemp)
        txtHum = findViewById(R.id.txtHum)
        boxBattery = findViewById(R.id.boxBattery)
        boxTemp = findViewById(R.id.boxTemp)
        boxHum = findViewById(R.id.boxHum)

        btnConnect.setOnClickListener {
            if (BtManager.state == BtManager.State.CONNECTED) { reconnectAttempts = 99; BtManager.disconnect() }
            else showDevicePicker()
        }
        findViewById<TextView>(R.id.btnClearLog).setOnClickListener { logLines.clear(); txtLog.text = "" }

        val edt = findViewById<EditText>(R.id.edtCmd)
        val sendTyped = {
            val c = edt.text.toString()
            if (c.isNotEmpty()) { sendCmd(c); edt.setText("") }
        }
        findViewById<MaterialButton>(R.id.btnSend).setOnClickListener { sendTyped() }
        edt.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEND) { sendTyped(); true } else false
        }

        findViewById<MaterialButton>(R.id.btnTimer).setOnClickListener { showTimerDialog(-1) }
        findViewById<MaterialButton>(R.id.btnSchedule).setOnClickListener {
            startActivity(Intent(this, ScheduleActivity::class.java))
        }
        findViewById<MaterialButton>(R.id.btnStats).setOnClickListener {
            startActivity(Intent(this, StatsActivity::class.java))
        }

        setupRgb()
        setupMusic()

        // First launch / auto connect
        BtManager.listener = this
        if (BtManager.state == BtManager.State.DISCONNECTED) {
            val last = Config.lastAddress(this)
            if (last == null) withBluetooth { showDevicePicker() }
            else if (Config.autoReconnect(this)) withBluetooth { connectToAddress(last) }
        }
    }

    override fun onResume() {
        super.onResume()
        // PIN lock
        if (Config.pinEnabled(this) && Config.pin(this).isNotEmpty()) {
            val away = Session.backgroundAt > 0 && SystemClock.elapsedRealtime() - Session.backgroundAt > 60_000
            if (!Session.unlocked || away) {
                Session.unlocked = false
                startActivity(Intent(this, LockActivity::class.java))
            }
        }
        Session.backgroundAt = 0

        BtManager.listener = this
        items = Config.loadItems(this)
        scenes = Config.loadScenes(this, items)
        buildGrid()
        buildScenes()
        cardTerminal.visibility = if (Config.showTerminal(this)) View.VISIBLE else View.GONE
        cardRgb.visibility = if (Config.rgbEnabled(this)) View.VISIBLE else View.GONE
        renderStatus(BtManager.state, BtManager.deviceName, null)
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    override fun onStop() {
        super.onStop()
        Session.backgroundAt = SystemClock.elapsedRealtime()
        if (music.isRunning) stopMusic()
    }

    override fun onDestroy() {
        super.onDestroy()
        holders.forEach { it.anim?.cancel() }
        music.stop()
        if (isFinishing) BtManager.disconnect()
    }

    // ------------------------------------------------------------------ switch cards
    private fun buildGrid() {
        holders.forEach { it.anim?.cancel() }
        holders.clear()
        grid.removeAllViews()
        val inf = LayoutInflater.from(this)

        items.forEachIndexed { i, item ->
            val v = inf.inflate(R.layout.item_switch, grid, false) as MaterialCardView
            val h = Holder(
                v, v.findViewById(R.id.icon), v.findViewById(R.id.name), v.findViewById(R.id.stateTxt),
                v.findViewById(R.id.sw), v.findViewById(R.id.speedBox), v.findViewById(R.id.slider),
                v.findViewById(R.id.speedLabel), v.findViewById(R.id.iconBg),
                v.findViewById(R.id.dimBox), v.findViewById(R.id.dimSlider), v.findViewById(R.id.dimLabel)
            )
            holders.add(h)

            val span = if (item.type == "fan" && item.speedList().isNotEmpty()) 2 else 1
            val lp = GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED),
                GridLayout.spec(GridLayout.UNDEFINED, span, 1f)
            )
            lp.width = 0
            val m = dp(6)
            lp.setMargins(m, m, m, m)
            v.layoutParams = lp

            h.name.text = item.name
            h.icon.setImageResource(
                when (item.type) { "fan" -> R.drawable.ic_fan; "socket" -> R.drawable.ic_socket; else -> R.drawable.ic_bulb }
            )

            val speeds = item.speedList()
            if (item.type == "fan" && speeds.isNotEmpty()) {
                h.speedBox.visibility = View.VISIBLE
                h.slider.valueFrom = 0f
                h.slider.valueTo = speeds.size.toFloat()
                h.slider.addOnChangeListener { _, value, fromUser ->
                    if (fromUser && !h.binding) setSpeed(i, value.toInt())
                }
            }
            if (item.dimPrefix.isNotEmpty() && item.type != "fan") {
                h.dimBox.visibility = View.VISIBLE
                h.dimSlider.addOnChangeListener { _, value, fromUser ->
                    if (fromUser && !h.binding) setBrightness(i, value.toInt())
                }
            }

            v.setOnClickListener { setItemState(i, !items[i].state, true, it) }
            v.setOnLongClickListener { showTimerDialog(i); true }
            h.sw.setOnCheckedChangeListener { btn, checked ->
                if (!h.binding) setItemState(i, checked, true, btn)
            }
            grid.addView(v)
            bind(i)
        }
    }

    private fun bind(i: Int) {
        val item = items[i]; val h = holders.getOrNull(i) ?: return
        h.binding = true
        h.sw.isChecked = item.state
        val speeds = item.speedList()
        if (item.type == "fan" && speeds.isNotEmpty()) {
            val sp = item.speed.coerceIn(0, speeds.size)
            h.slider.value = if (item.state) sp.toFloat() else 0f
            h.speedLabel.text = if (item.state && sp > 0) "Speed $sp / ${speeds.size}" else "Speed: off"
        }
        if (h.dimBox.visibility == View.VISIBLE) {
            val br = (item.brightness / 10 * 10).coerceIn(10, 100)
            h.dimSlider.value = br.toFloat()
            h.dimLabel.text = "Brightness $br%"
        }
        h.binding = false

        val (onIcon, onCard) = when (item.type) {
            "fan" -> R.color.fan_on to R.color.card_fan_on
            "socket" -> R.color.socket_on to R.color.card_socket_on
            else -> R.color.light_on to R.color.card_light_on
        }
        val accent = ContextCompat.getColor(this, onIcon)
        h.icon.imageTintList = ColorStateList.valueOf(
            if (item.state) Color.WHITE else ContextCompat.getColor(this, R.color.off_icon)
        )
        h.iconBg.backgroundTintList = ColorStateList.valueOf(
            if (item.state) accent else ContextCompat.getColor(this, R.color.icon_bg_off)
        )
        h.card.setCardBackgroundColor(ContextCompat.getColor(this, if (item.state) onCard else R.color.card_off))
        h.card.cardElevation = (if (item.state) 6 else 2) * resources.displayMetrics.density
        h.icon.alpha = if (item.state && h.dimBox.visibility == View.VISIBLE) 0.45f + item.brightness / 180f else 1f
        bindStateText(i)
        updateSummary()

        // Spinning fan
        if (item.type == "fan") {
            if (item.state) {
                val levels = maxOf(1, speeds.size)
                val sp = if (item.speed in 1..levels) item.speed else levels
                val dur = (1600L - (sp - 1) * (1200L / levels)).coerceAtLeast(250L)
                if (h.anim == null) {
                    h.anim = ObjectAnimator.ofFloat(h.icon, View.ROTATION, 0f, 360f).apply {
                        repeatCount = ValueAnimator.INFINITE
                        interpolator = LinearInterpolator()
                    }
                }
                h.anim!!.duration = dur
                if (!h.anim!!.isRunning) h.anim!!.start()
            } else {
                h.anim?.cancel(); h.icon.rotation = 0f
            }
        }
    }

    private fun bindStateText(i: Int) {
        val item = items.getOrNull(i) ?: return
        val h = holders.getOrNull(i) ?: return
        val accent = ContextCompat.getColor(this, when (item.type) {
            "fan" -> R.color.fan_on; "socket" -> R.color.socket_on; else -> R.color.light_on
        })
        var t = if (item.state) "● ON" else "○ OFF"
        timers[i]?.let { end ->
            val mins = ((end - SystemClock.elapsedRealtime()) / 60000L).coerceAtLeast(0) + 1
            t += "  ⏱ $mins min"
        }
        h.stateTxt.text = t
        h.stateTxt.setTextColor(if (item.state) accent else ContextCompat.getColor(this, R.color.text_sub))
    }

    private fun updateSummary() {
        if (!::txtSummary.isInitialized || !::items.isInitialized) return
        val on = items.count { it.state }
        txtSummary.text = "$on of ${items.size} devices ON"
    }

    private fun setItemState(i: Int, on: Boolean, send: Boolean, v: View? = null) {
        val item = items[i]
        if (send) {
            if (!ensureConnected()) { bind(i); return }
            sendCmd(if (on) item.onCmd else item.offCmd)
            haptic(v)
        }
        item.state = on
        if (on && item.type == "fan" && item.speed == 0) item.speed = item.speedList().size
        bind(i)
        Config.saveItems(this, items)
    }

    private fun setSpeed(i: Int, level: Int) {
        val item = items[i]; val speeds = item.speedList()
        if (!ensureConnected()) { bind(i); return }
        haptic(holders.getOrNull(i)?.slider)
        if (level <= 0) {
            sendCmd(item.offCmd)
            item.state = false
        } else {
            if (!item.state) sendCmd(item.onCmd)
            sendCmd(speeds[level - 1])
            item.state = true
            item.speed = level
        }
        bind(i)
        Config.saveItems(this, items)
    }

    private fun setBrightness(i: Int, value: Int) {
        val item = items[i]
        if (!ensureConnected()) { bind(i); return }
        if (!item.state) { sendCmd(item.onCmd); item.state = true }
        item.brightness = value.coerceIn(0, 100)
        sendCmd(item.dimPrefix + item.brightness)
        bind(i)
        Config.saveItems(this, items)
    }

    private fun setAll(on: Boolean) {
        if (!ensureConnected()) return
        val group = if (on) Config.allOnCmd(this) else Config.allOffCmd(this)
        if (group.isNotEmpty()) sendCmd(group)
        else items.forEach { sendCmd(if (on) it.onCmd else it.offCmd) }
        items.forEachIndexed { i, it ->
            it.state = on
            if (on && it.type == "fan" && it.speed == 0) it.speed = it.speedList().size
            bind(i)
        }
        Config.saveItems(this, items)
        haptic(grid)
    }

    private fun ensureConnected(): Boolean {
        if (BtManager.state == BtManager.State.CONNECTED) return true
        toast("Not connected – tap Connect")
        return false
    }

    private fun sendCmd(cmd: String, logIt: Boolean = true) {
        if (cmd.isEmpty()) return
        BtManager.send(cmd + Config.terminatorChars(this)) { err -> toast(err) }
        if (logIt) log("→ $cmd")
    }

    private fun haptic(v: View?) {
        if (Config.vibrate(this)) (v ?: grid).performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    // ------------------------------------------------------------------ scenes
    private fun buildScenes() {
        sceneRow.removeAllViews()
        scenes.forEachIndexed { idx, sc ->
            sceneRow.addView(sceneButton(sc.name).apply {
                setOnClickListener { applyScene(sc) }
                setOnLongClickListener { confirmDeleteScene(idx); true }
            })
        }
        sceneRow.addView(sceneButton("＋ Save current").apply {
            setOnClickListener { saveCurrentAsScene() }
        })
    }

    private fun sceneButton(text: String): MaterialButton {
        val b = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        b.text = text
        b.isAllCaps = false
        b.cornerRadius = dp(20)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
        lp.marginEnd = dp(8)
        b.layoutParams = lp
        return b
    }

    private fun applyScene(sc: Scene) {
        if (!ensureConnected()) return
        haptic(sceneRow)
        sc.states.forEach { st ->
            val item = items.getOrNull(st.index) ?: return@forEach
            if (item.type == "fan" && st.on && st.speed > 0 && st.speed <= item.speedList().size) {
                sendCmd(item.onCmd)
                sendCmd(item.speedList()[st.speed - 1])
                item.speed = st.speed
            } else {
                sendCmd(if (st.on) item.onCmd else item.offCmd)
            }
            if (st.on && item.dimPrefix.isNotEmpty() && item.type != "fan" && st.brightness != item.brightness) {
                item.brightness = st.brightness
                sendCmd(item.dimPrefix + st.brightness)
            }
            item.state = st.on
            bind(st.index)
        }
        sc.rgb?.let { c ->
            if (Config.rgbEnabled(this)) {
                if (c == 0) setRgb(false, rgbColor, rgbBr, true)
                else setRgb(true, c, 100, true)
            }
        }
        Config.saveItems(this, items)
        toast("${sc.name} applied")
    }

    private fun saveCurrentAsScene() {
        val input = EditText(this).apply {
            hint = "Scene name (e.g. Reading)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val box = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
        MaterialAlertDialogBuilder(this)
            .setTitle("Save current state as scene")
            .setMessage("Saves ON/OFF, fan speed, brightness" + (if (Config.rgbEnabled(this)) " and RGB colour." else "."))
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "Scene ${scenes.size + 1}" }
                val states = items.mapIndexed { i, it -> SceneState(i, it.state, it.speed, it.brightness) }
                val rgb = if (Config.rgbEnabled(this)) (if (rgbOn) rgbColor else 0) else null
                scenes.add(Scene("⭐ $name", states, rgb))
                Config.saveScenes(this, scenes)
                buildScenes()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDeleteScene(idx: Int) {
        val sc = scenes.getOrNull(idx) ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete \"${sc.name}\"?")
            .setPositiveButton("Delete") { _, _ ->
                scenes.removeAt(idx)
                Config.saveScenes(this, scenes)
                buildScenes()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------------ RGB
    private fun setupRgb() {
        cardRgb = findViewById(R.id.cardRgb)
        swRgb = findViewById(R.id.swRgb)
        rgbPreview = findViewById(R.id.rgbPreview)
        txtRgb = findViewById(R.id.txtRgb)
        sliderHue = findViewById(R.id.sliderHue)
        sliderRgbBr = findViewById(R.id.sliderRgbBr)
        txtRgbBr = findViewById(R.id.txtRgbBr)

        val hueColors = IntArray(7) { Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f)) }
        findViewById<View>(R.id.hueBar).background =
            GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, hueColors).apply { cornerRadius = dp(5).toFloat() }

        val row = findViewById<LinearLayout>(R.id.presetRow)
        presetColors.forEach { c ->
            val v = View(this)
            val lp = LinearLayout.LayoutParams(dp(30), dp(30))
            lp.setMargins(dp(4), dp(4), dp(4), dp(4))
            v.layoutParams = lp
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF))
                setStroke(dp(1), 0x33000000)
            }
            v.setOnClickListener { setRgb(true, c, rgbBr, true) }
            row.addView(v)
        }

        rgbOn = Config.rgbOn(this); rgbColor = Config.rgbColor(this); rgbBr = Config.rgbBrightness(this)
        swRgb.setOnCheckedChangeListener { _, checked -> if (!rgbBinding) setRgb(checked, rgbColor, rgbBr, true) }
        sliderHue.addOnChangeListener { _, value, fromUser ->
            if (fromUser && !rgbBinding) {
                val c = Color.HSVToColor(floatArrayOf(value, 1f, 1f)) and 0xFFFFFF
                setRgb(true, c, rgbBr, false)
            }
        }
        sliderHue.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) { setRgb(true, rgbColor, rgbBr, true) }
        })
        sliderRgbBr.addOnChangeListener { _, value, fromUser ->
            if (fromUser && !rgbBinding) setRgb(true, rgbColor, value.toInt(), false)
        }
        sliderRgbBr.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) { setRgb(true, rgbColor, rgbBr, true) }
        })
        bindRgb()
    }

    /** force = always send; otherwise throttled while dragging */
    private fun setRgb(on: Boolean, color: Int, br: Int, force: Boolean) {
        if (!ensureConnected()) { bindRgb(); return }
        rgbOn = on; rgbColor = color and 0xFFFFFF; rgbBr = br.coerceIn(5, 100)
        val now = SystemClock.elapsedRealtime()
        if (force || now - lastRgbSend > 80) {
            lastRgbSend = now
            sendCmd(if (on) Proto.rgb(rgbColor, rgbBr) else Proto.rgbOff(), force)
        }
        Config.saveRgb(this, rgbOn, rgbColor, rgbBr)
        bindRgb()
    }

    private fun bindRgb() {
        if (!::swRgb.isInitialized) return
        rgbBinding = true
        swRgb.isChecked = rgbOn
        val hsv = FloatArray(3)
        Color.colorToHSV(Color.rgb((rgbColor shr 16) and 0xFF, (rgbColor shr 8) and 0xFF, rgbColor and 0xFF), hsv)
        sliderHue.value = hsv[0].coerceIn(0f, 360f).let { Math.round(it).toFloat() }
        sliderRgbBr.value = ((rgbBr / 5) * 5).coerceIn(5, 100).toFloat()
        rgbBinding = false
        val shown = if (rgbOn) Color.rgb((rgbColor shr 16) and 0xFF, (rgbColor shr 8) and 0xFF, rgbColor and 0xFF)
                    else ContextCompat.getColor(this, R.color.icon_bg_off)
        rgbPreview.backgroundTintList = ColorStateList.valueOf(shown)
        rgbPreview.alpha = if (rgbOn) 0.4f + rgbBr / 166f else 1f
        txtRgb.text = if (rgbOn) "ON • #%06X".format(rgbColor) else "OFF"
        txtRgbBr.text = "Brightness $rgbBr%"
    }

    // ------------------------------------------------------------------ music party
    private fun setupMusic() {
        btnMusic = findViewById(R.id.btnMusic)
        musicLevel = findViewById(R.id.musicLevel)
        txtMusic = findViewById(R.id.txtMusic)
        txtMusicIcon = findViewById(R.id.txtMusicIcon)
        sliderSens = findViewById(R.id.sliderSens)
        val sens = Config.musicSensitivity(this)
        sliderSens.value = ((sens / 5) * 5).coerceIn(0, 100).toFloat()
        music.sensitivity = sens
        findViewById<TextView>(R.id.txtSens).text = "Sensitivity $sens%"
        sliderSens.addOnChangeListener { _, value, _ ->
            music.sensitivity = value.toInt()
            findViewById<TextView>(R.id.txtSens).text = "Sensitivity ${value.toInt()}%"
            Config.saveMusicSensitivity(this, value.toInt())
        }
        btnMusic.setOnClickListener {
            if (music.isRunning) stopMusic()
            else if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startMusic()
            else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startMusic() {
        if (!ensureConnected()) return
        if (!music.start()) { toast("Could not open microphone"); return }
        btnMusic.text = "Stop"
        txtMusic.text = "Listening… play music near the phone"
        txtMusicIcon.backgroundTintList = ColorStateList.valueOf(0xFFEC4899.toInt())
        log("🎵 Music mode ON")
    }

    private fun stopMusic() {
        music.stop()
        btnMusic.text = "Start"
        txtMusic.text = "Lights dance to music near the phone"
        txtMusicIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.icon_bg_off))
        musicLevel.setProgressCompat(0, true)
        if (BtManager.state == BtManager.State.CONNECTED) {
            sendCmd(Proto.musicOff())
            // restore RGB + dimmers
            if (Config.rgbEnabled(this)) sendCmd(if (rgbOn) Proto.rgb(rgbColor, rgbBr) else Proto.rgbOff())
        }
        log("🎵 Music mode OFF")
    }

    private fun onMusicLevel(level: Float, beat: Boolean) {
        musicLevel.setProgressCompat((level * 100).toInt(), false)
        if (BtManager.state != BtManager.State.CONNECTED) { stopMusic(); return }
        val now = SystemClock.elapsedRealtime()
        if (beat || now - lastMusicSend > 70) {
            lastMusicSend = now
            sendCmd(Proto.music((level * 255).toInt()), false)
        }
        if (beat) {
            musicHue = (musicHue + 47f) % 360f
            txtMusicIcon.backgroundTintList = ColorStateList.valueOf(Color.HSVToColor(floatArrayOf(musicHue, 0.8f, 1f)))
        }
    }

    // ------------------------------------------------------------------ timer
    /** itemIndex = -1 -> ask which device */
    private fun showTimerDialog(itemIndex: Int) {
        if (itemIndex < 0) {
            val names = items.map { it.name }.toMutableList()
            names.add("❌ Cancel all timers")
            MaterialAlertDialogBuilder(this)
                .setTitle("Timer for…")
                .setItems(names.toTypedArray()) { _, which ->
                    if (which == items.size) {
                        if (ensureConnected()) { sendCmd(Proto.timerClear()); timers.clear(); items.indices.forEach { bindStateText(it) }; toast("All timers cancelled") }
                    } else showTimerDialog(which)
                }
                .show()
            return
        }
        val item = items[itemIndex]
        val actions = arrayOf("Turn OFF after…", "Turn ON after…")
        MaterialAlertDialogBuilder(this)
            .setTitle("⏱ ${item.name}")
            .setItems(actions) { _, a ->
                val turnOn = a == 1
                val opts = intArrayOf(1, 5, 10, 15, 30, 45, 60, 90, 120, 180)
                val labels = opts.map { if (it < 60) "$it minutes" else "${it / 60}h ${if (it % 60 > 0) "${it % 60}m" else ""}".trim() }
                MaterialAlertDialogBuilder(this)
                    .setTitle(if (turnOn) "Turn ON after" else "Turn OFF after")
                    .setItems(labels.toTypedArray()) { _, w ->
                        val mins = opts[w]
                        if (!ensureConnected()) return@setItems
                        val cmd = if (turnOn) item.onCmd else item.offCmd
                        sendCmd(Proto.timer(mins * 60, cmd))
                        timers[itemIndex] = SystemClock.elapsedRealtime() + mins * 60_000L
                        bindStateText(itemIndex)
                        toast("${item.name} will turn ${if (turnOn) "ON" else "OFF"} in $mins min")
                    }
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ------------------------------------------------------------------ incoming data
    override fun onLineReceived(line: String) {
        val t = line.trim()
        if (t.isEmpty()) return

        Proto.parseSensors(t)?.let { showSensors(it); return }   // don't flood the log
        log("← $t")

        Proto.parseRgb(t)?.let { c ->
            // ignore echoes while the user is dragging the colour sliders
            if (!music.isRunning && SystemClock.elapsedRealtime() - lastRgbSend > 600) {
                rgbOn = c != 0
                if (c != 0) rgbColor = c
                bindRgb()
            }
            return
        }
        if (t.startsWith("TMR:DONE:")) {
            // ESP32 finished a timer -> clear the badge for that command
            val cmd = t.removePrefix("TMR:DONE:")
            items.forEachIndexed { i, it -> if (it.onCmd == cmd || it.offCmd == cmd) timers.remove(i) }
        }

        var changed = false
        items.forEachIndexed { i, it ->
            val idx = it.speedList().indexOf(t)
            when {
                t == it.onCmd && it.onCmd.isNotEmpty() -> { it.state = true; changed = true; bind(i) }
                t == it.offCmd && it.offCmd.isNotEmpty() -> { it.state = false; changed = true; bind(i) }
                idx >= 0 -> { it.speed = idx + 1; changed = true; bind(i) }
                it.dimPrefix.isNotEmpty() && t.startsWith(it.dimPrefix) -> {
                    t.removePrefix(it.dimPrefix).toIntOrNull()?.let { v -> it.brightness = v.coerceIn(0, 100); changed = true; bind(i) }
                }
            }
        }
        if (changed) Config.saveItems(this, items)
    }

    private fun showSensors(s: Map<String, String>) {
        cardSensors.visibility = View.VISIBLE
        val bat = s["bat"]
        boxBattery.visibility = if (bat != null) View.VISIBLE else View.GONE
        if (bat != null) {
            val pct = bat.toIntOrNull() ?: 0
            txtBattery.text = "$pct%"
            txtBattery.setTextColor(ContextCompat.getColor(this, when {
                pct <= 15 -> R.color.bad; pct <= 40 -> R.color.wait; else -> R.color.ok
            }))
            txtBatteryLbl.text = (if (s["chg"] == "1") "⚡ Charging" else "🔋 Battery") + (s["v"]?.let { " • ${it}V" } ?: "")
        }
        val temp = s["t"]
        boxTemp.visibility = if (temp != null) View.VISIBLE else View.GONE
        if (temp != null) txtTemp.text = "$temp°C"
        val hum = s["h"]
        boxHum.visibility = if (hum != null) View.VISIBLE else View.GONE
        if (hum != null) txtHum.text = "$hum%"
    }

    // ------------------------------------------------------------------ connection
    override fun onStateChanged(state: BtManager.State, deviceName: String?, error: String?) {
        renderStatus(state, deviceName, error)
        when (state) {
            BtManager.State.CONNECTED -> {
                reconnectAttempts = 0
                toast("Connected to $deviceName")
                log("✓ Connected to $deviceName")
                handler.postDelayed({ syncOnConnect() }, 400)
            }
            BtManager.State.DISCONNECTED -> {
                if (error != null) { log("✗ $error"); toast(error) }
                if (music.isRunning) stopMusic()
                val last = Config.lastAddress(this)
                if (error == "Connection lost" && last != null && Config.autoReconnect(this) && reconnectAttempts < 5) {
                    reconnectAttempts++
                    log("… Reconnecting ($reconnectAttempts/5)")
                    handler.postDelayed({
                        if (BtManager.state == BtManager.State.DISCONNECTED && hasPerms()) connectToAddress(last)
                    }, 3000)
                }
            }
            else -> {}
        }
    }

    /** Clock + schedules to ESP32, then ask for current states. */
    private fun syncOnConnect() {
        if (BtManager.state != BtManager.State.CONNECTED) return
        sendCmd(Proto.time())
        val list = Config.loadSchedules(this)
        sendCmd(Proto.scheduleClear())
        list.forEachIndexed { i, s -> sendCmd(Proto.schedule(i, s)) }
        val sc = Config.statusCmd(this)
        if (sc.isNotEmpty()) sendCmd(sc)
    }

    private fun renderStatus(state: BtManager.State, name: String?, error: String?) {
        val (text, color) = when (state) {
            BtManager.State.CONNECTED -> "Connected" to R.color.ok
            BtManager.State.CONNECTING -> "Connecting…" to R.color.wait
            BtManager.State.DISCONNECTED -> "Disconnected" to R.color.bad
        }
        txtStatus.text = text
        val c = ContextCompat.getColor(this, color)
        txtStatus.setTextColor(c)
        imgBt.imageTintList = ColorStateList.valueOf(c)
        btIconBg.backgroundTintList = ColorStateList.valueOf((c and 0x00FFFFFF) or 0x22000000)
        txtDevice.text = when {
            state != BtManager.State.DISCONNECTED -> name ?: ""
            error != null -> error
            Config.lastName(this) != null -> "Last: ${Config.lastName(this)}"
            else -> "Tap Connect to choose your device"
        }
        btnConnect.text = if (state == BtManager.State.CONNECTED) "Disconnect" else "Connect"
        btnConnect.isEnabled = state != BtManager.State.CONNECTING
    }

    private fun connectToAddress(address: String) {
        try {
            val dev = BtManager.adapter?.getRemoteDevice(address) ?: return
            BtManager.connect(dev)
        } catch (e: Exception) {
            log("✗ ${e.message}")
        }
    }

    private fun connectTo(device: BluetoothDevice) {
        Config.saveLastDevice(this, device.address, device.name ?: device.address)
        reconnectAttempts = 0
        BtManager.connect(device)
    }

    private fun showDevicePicker() = withBluetooth {
        val ad = BtManager.adapter ?: return@withBluetooth
        val devices = mutableListOf<BluetoothDevice>()
        val labels = mutableListOf<String>()
        ad.bondedDevices?.sortedBy { it.name ?: "" }?.forEach {
            devices.add(it); labels.add("${it.name ?: "Unknown"}\n${it.address} • Paired")
        }
        val listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action == BluetoothDevice.ACTION_FOUND) {
                    val d = deviceFrom(intent)
                    if (d != null && devices.none { it.address == d.address }) {
                        devices.add(d)
                        labels.add("${d.name ?: "Unknown device"}\n${d.address} • New")
                        listAdapter.notifyDataSetChanged()
                    }
                }
            }
        }

        val dialog: AlertDialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (labels.isEmpty()) "No paired devices – tap Scan" else "Select your device")
            .setAdapter(listAdapter) { _, which -> connectTo(devices[which]) }
            .setPositiveButton("Scan", null)
            .setNegativeButton("Close", null)
            .create()

        dialog.setOnShowListener {
            val scanBtn = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            scanBtn.setOnClickListener {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
                    if (!LocationManagerCompat.isLocationEnabled(lm)) {
                        toast("Turn ON Location to scan for new devices")
                        startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                        return@setOnClickListener
                    }
                }
                if (ad.isDiscovering) ad.cancelDiscovery()
                ad.startDiscovery()
                scanBtn.text = "Scanning…"
                handler.postDelayed({ if (dialog.isShowing) scanBtn.text = "Scan again" }, 12000)
            }
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_FOUND)
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        dialog.setOnDismissListener {
            try { ad.cancelDiscovery() } catch (_: Exception) {}
            try { unregisterReceiver(receiver) } catch (_: Exception) {}
        }
        dialog.show()
    }

    @Suppress("DEPRECATION")
    private fun deviceFrom(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)

    // ------------------------------------------------------------------ voice
    private fun startVoice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say e.g. \"light 1 on\", \"fan speed 3\", \"study mode\", \"sab band\"")
        try { voiceLauncher.launch(i) } catch (e: Exception) { toast("Voice input not available on this phone") }
    }

    private fun handleVoice(raw: String) {
        log("🎤 $raw")
        var t = " " + raw.lowercase() + " "
        mapOf("one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
              "ek" to "1", "do" to "2", "teen" to "3", "char" to "4", "paanch" to "5",
              "first" to "1", "second" to "2", "third" to "3").forEach { (w, n) ->
            t = t.replace(Regex("\\b$w\\b"), n)
        }

        // Scenes by name ("study mode", "party")
        scenes.firstOrNull { sc ->
            val plain = sc.name.lowercase().replace(Regex("[^a-z0-9 ]"), "").trim()
            plain.isNotEmpty() && t.contains(plain)
        }?.let { applyScene(it); return }

        // Music
        if (t.contains("music") || t.contains("gaana") || t.contains("party mode")) {
            if (t.contains("stop") || t.contains("band") || t.contains("off")) { if (music.isRunning) stopMusic() }
            else if (!music.isRunning) btnMusic.performClick()
            return
        }

        val offWords = listOf("off", "band", "bandh", "bujha", "stop", "बंद", "ऑफ")
        val onWords = listOf(" on ", "on karo", "chalu", "chala", "jala", "start", "शुरू", "चालू", "जला", "ऑन")
        val isOff = offWords.any { t.contains(it) }
        val isOn = !isOff && onWords.any { t.contains(it) }

        // Fan speed
        Regex("(speed|spid|स्पीड)\\D*(\\d)").find(t)?.let { m ->
            val fi = items.indexOfFirst { it.type == "fan" }
            if (fi >= 0) {
                val lvl = m.groupValues[2].toInt().coerceIn(0, items[fi].speedList().size)
                setSpeed(fi, lvl); return
            }
        }
        // RGB colours
        val colourWords = mapOf("red" to 0xFF0000, "laal" to 0xFF0000, "green" to 0x00E676, "hara" to 0x00E676,
            "blue" to 0x2962FF, "neela" to 0x2962FF, "yellow" to 0xFFD600, "pila" to 0xFFD600,
            "purple" to 0xD500F9, "pink" to 0xFF4081, "white" to 0xFFFFFF, "orange" to 0xFF7A00)
        if (Config.rgbEnabled(this) && (t.contains("rgb") || t.contains("strip") || t.contains("colour") || t.contains("color") || colourWords.keys.any { t.contains(" $it ") })) {
            val c = colourWords.entries.firstOrNull { t.contains(it.key) }?.value
            when {
                isOff -> setRgb(false, rgbColor, rgbBr, true)
                c != null -> setRgb(true, c, rgbBr, true)
                else -> setRgb(true, rgbColor, rgbBr, true)
            }
            return
        }
        // All
        if (listOf(" all ", "sab", "saare", "sabhi", "सब").any { t.contains(it) } && (isOn || isOff)) {
            setAll(isOn); return
        }
        // Specific item: by name, else "light N"
        var idx = items.indexOfFirst { t.contains(it.name.lowercase()) }
        if (idx < 0) {
            Regex("(light|lite|bulb|लाइट)\\s*(\\d)").find(t)?.let { m ->
                val n = m.groupValues[2].toInt()
                val lights = items.withIndex().filter { it.value.type == "light" }
                if (n in 1..lights.size) idx = lights[n - 1].index
            }
        }
        if (idx < 0 && (t.contains("fan") || t.contains("pankha") || t.contains("पंखा"))) idx = items.indexOfFirst { it.type == "fan" }
        if (idx < 0 && t.contains("light")) idx = items.indexOfFirst { it.type == "light" }

        if (idx >= 0 && (isOn || isOff)) setItemState(idx, isOn, true)
        else toast("Didn't understand: \"$raw\"")
    }

    // ------------------------------------------------------------------ utils
    private fun log(s: String) {
        logLines.addLast(s)
        while (logLines.size > 200) logLines.removeFirst()
        txtLog.text = logLines.joinToString("\n")
        scrollLog.post { scrollLog.fullScroll(View.FOCUS_DOWN) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
