package com.penbridge.tablet

import com.penbridge.tablet.input.PenSurface
import com.penbridge.tablet.network.Connection
import com.penbridge.tablet.protocol.PenSample
import com.penbridge.tablet.protocol.Proto
import com.penbridge.tablet.protocol.TouchPoint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

/** Full-screen drawing surface connected to the PC. */
class TabletActivity : Activity(), Connection.Listener, PenSurface.Sink {

    companion object {
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_NAME = "name"

        fun start(c: Context, host: String, port: Int, name: String) {
            c.startActivity(
                Intent(c, TabletActivity::class.java)
                    .putExtra(EXTRA_HOST, host).putExtra(EXTRA_PORT, port).putExtra(EXTRA_NAME, name)
            )
        }
    }

    private lateinit var prefs: Prefs
    private lateinit var surface: PenSurface
    private lateinit var status: TextView
    private lateinit var body: LinearLayout
    private var panel: ShortcutPanel? = null
    private var conn: Connection? = null
    private var welcome: Connection.Welcome? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var dialog: AlertDialog? = null

    private var host = ""
    private var port = Proto.PORT
    private var name = ""

    private var state = Connection.State.CONNECTING
    private var stateMsg = ""
    private var rttMs = -1f
    private var lastSamples = 0L
    private var lastStatsAt = 0L
    private var rateHz = 0
    private var shortcuts: MutableList<Shortcut> = mutableListOf()
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        host = intent.getStringExtra(EXTRA_HOST) ?: ""
        port = intent.getIntExtra(EXTRA_PORT, Proto.PORT)
        name = intent.getStringExtra(EXTRA_NAME) ?: ""

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        preferHighestRefreshRate()

        surface = PenSurface(this)
        surface.sink = this
        status = Ui.text(this, "", 13f, Ui.SUB).apply {
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            setPadding(Ui.dp(this@TabletActivity, 12), 0, 0, 0)
        }

        val top = Ui.horizontal(this).apply { setBackgroundColor(Color.rgb(16, 18, 22)) }
        top.addView(status, Ui.lp(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        top.addView(topButton("Prova penna") { startActivity(Intent(this, PenTestActivity::class.java)) })
        top.addView(topButton("Impostazioni") { startActivity(Intent(this, SettingsActivity::class.java)) })
        top.addView(topButton("Esci") { finish() })

        body = Ui.horizontal(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(11, 12, 14))
        }
        root.addView(top, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 36)))
        root.addView(body, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        // Allow a finger on the shortcut panel and the pen on the canvas at the same time.
        body.isMotionEventSplittingEnabled = true
        root.isMotionEventSplittingEnabled = true
    }

    private fun topButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(Ui.TEXT)
        gravity = Gravity.CENTER
        val p = Ui.dp(this@TabletActivity, 14)
        setPadding(p, 0, p, 0)
        background = Ui.ripple(this@TabletActivity, Color.rgb(16, 18, 22), 0)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT)
    }

    override fun onStart() {
        super.onStart()
        applyPrefs()
        acquireWifiLock()
        connect(null)
        main.post(statsTick)
    }

    override fun onResume() {
        super.onResume()
        goImmersive()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    override fun onStop() {
        super.onStop()
        main.removeCallbacks(statsTick)
        surface.releaseAll()
        panel?.releaseAll()
        conn?.stop()
        conn = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
    }

    override fun onDestroy() {
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun connect(pin: String?) {
        conn?.stop()
        val c = Connection(host, port, name, prefs, this)
        conn = c
        c.start(pin)
    }

    // ---------- Settings ----------

    private fun applyPrefs() {
        requestedOrientation = when (prefs.orientation) {
            "reverseLandscape" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "reversePortrait" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            "auto" -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            else -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        surface.curve = prefs.pressureCurve()
        surface.hoverEnabled = prefs.hover
        surface.sideButton = prefs.sideButton
        surface.fingers.fingerMode = prefs.fingerMode
        surface.ghostInk = prefs.ghostInk
        surface.showCursor = prefs.showCursor
        surface.smoothing = prefs.smoothing
        surface.fingers.twoFingerTap = prefs.twoFingerTap
        surface.fingers.threeFingerTap = prefs.threeFingerTap
        surface.fingers.zoomMods = when (prefs.zoomModifier) {
            "alt" -> Proto.MOD_ALT
            "none" -> 0
            else -> Proto.MOD_CTRL
        }
        surface.fingers.scrollSpeed = prefs.scrollSpeed / 100f

        // Layout: [panel] [surface] [panel]
        body.removeAllViews()
        shortcuts = prefs.shortcuts()
        val side = prefs.panelSide
        panel = if (side == "off") null else ShortcutPanel(this, ::onShortcut, ::editShortcut, { editShortcut(-1) }).also {
            it.setShortcuts(shortcuts)
            it.setToggled("@eraser", surface.eraserToggle)
        }
        val pw = Ui.dp(this, 84)
        if (side == "left") body.addView(panel, Ui.lp(pw, LinearLayout.LayoutParams.MATCH_PARENT))
        body.addView(surface, Ui.lp(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        if (side == "right") body.addView(panel, Ui.lp(pw, LinearLayout.LayoutParams.MATCH_PARENT))
        updateTarget()
    }

    /** Computes the PC area the tablet maps to and tells the surface and the PC. */
    private fun updateTarget() {
        val mons = welcome?.monitors ?: prefs.lastMonitors()
        var idx = prefs.monitor
        if (idx >= mons.size) idx = 0
        val area = prefs.area()
        var w = 16f
        var h = 9f
        var label = ""
        if (mons.isNotEmpty()) {
            if (idx < 0) {
                val x0 = mons.minOf { it.x }
                val y0 = mons.minOf { it.y }
                val x1 = mons.maxOf { it.x + it.w }
                val y1 = mons.maxOf { it.y + it.h }
                w = (x1 - x0).toFloat(); h = (y1 - y0).toFloat()
                label = "Tutti gli schermi · ${x1 - x0}×${y1 - y0}"
            } else {
                val m = mons[idx]
                w = m.w.toFloat(); h = m.h.toFloat()
                label = "Schermo ${idx + 1} · ${m.w}×${m.h}"
            }
            if (prefs.customArea) label += " · area personalizzata"
        }
        val aspect = (w * area[2]) / (h * area[3]).coerceAtLeast(1f)
        surface.setTarget(aspect, prefs.keepAspect, label)
        conn?.sendConfig(idx, area, prefs.outputMode, if (prefs.fingerMode == "touch") "native" else "off")
    }

    // ---------- Shortcuts ----------

    private fun onShortcut(s: Shortcut, action: String) {
        when (s.keys) {
            "@eraser" -> {
                if (action == "tap") surface.eraserToggle = !surface.eraserToggle
                else surface.eraserToggle = action == "down"
                panel?.setToggled("@eraser", surface.eraserToggle)
                toast(if (surface.eraserToggle) "Penna = gomma" else "Penna = pennello")
            }
            "@monitor" -> if (action != "up") {
                val n = (welcome?.monitors ?: prefs.lastMonitors()).size
                // Cycle: 0, 1, …, n-1, all (-1), 0…
                prefs.monitor = when {
                    n <= 1 -> 0
                    prefs.monitor == -1 -> 0
                    prefs.monitor + 1 >= n -> -1
                    else -> prefs.monitor + 1
                }
                updateTarget()
                toast(if (prefs.monitor < 0) "Tutti gli schermi" else "Schermo ${prefs.monitor + 1}")
            }
            "@mode" -> if (action != "up") {
                prefs.outputMode = if (prefs.outputMode == "pen") "mouse" else "pen"
                updateTarget()
                toast(if (prefs.outputMode == "pen") "Uscita: penna con pressione" else "Uscita: mouse")
            }
            else -> conn?.sendKey(s.keys, action)
        }
    }

    private fun editShortcut(index: Int) {
        val existing = shortcuts.getOrNull(index)
        val pad = Ui.dp(this, 20)
        val box = Ui.vertical(this).apply { setPadding(pad, pad / 2, pad, 0) }
        val label = EditText(this).apply { hint = "Etichetta (es. Annulla)"; setText(existing?.label?.replace("\n", " ") ?: "") }
        val keys = EditText(this).apply {
            hint = "Tasti (es. ctrl+z, space, alt, [ )"
            setText(existing?.keys ?: "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val modes = listOf("tap" to "Premi (un colpo)", "hold" to "Tieni premuto", "toggle" to "Interruttore")
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@TabletActivity, android.R.layout.simple_spinner_dropdown_item, modes.map { it.second })
            setSelection(modes.indexOfFirst { it.first == (existing?.mode ?: "tap") }.coerceAtLeast(0))
        }
        val help = Ui.text(
            this,
            "Nomi tasti: ctrl, shift, alt, meta (Win), space, enter, esc, tab, delete, " +
                "lettere a-z, cifre, f1-f24, [ ] - = , . / ; ' \\, plus (+), left/right/up/down.\n" +
                "Azioni speciali: @eraser (penna/gomma), @monitor (cambia schermo), @mode (penna/mouse).",
            12f, Ui.SUB,
        )
        box.addView(label); box.addView(keys); box.addView(spinner); box.addView(help)
        val b = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Nuovo pulsante" else "Modifica pulsante")
            .setView(box)
            .setPositiveButton("Salva") { _, _ ->
                val k = keys.text.toString().trim().lowercase()
                if (k.isEmpty()) return@setPositiveButton
                val s = Shortcut(label.text.toString().trim().ifEmpty { k }, k, modes[spinner.selectedItemPosition].first)
                if (existing == null) shortcuts.add(s) else shortcuts[index] = s
                prefs.saveShortcuts(shortcuts)
                panel?.setShortcuts(shortcuts)
            }
            .setNegativeButton("Annulla", null)
        if (existing != null) b.setNeutralButton("Elimina") { _, _ ->
            shortcuts.removeAt(index)
            prefs.saveShortcuts(shortcuts)
            panel?.setShortcuts(shortcuts)
        }
        b.show()
    }

    // ---------- PenSurface.Sink ----------

    override fun onPen(s: PenSample) {
        conn?.sendPen(s)
    }

    override fun onTouch(points: List<TouchPoint>) {
        conn?.sendTouch(points)
    }

    override fun onKey(keys: String, action: String) {
        conn?.sendKey(keys, action)
    }

    override fun onWheel(dx: Int, dy: Int, mods: Int) {
        conn?.sendWheel(dx, dy, mods)
    }

    // ---------- Connection.Listener ----------

    override fun onState(state: Connection.State, message: String) {
        this.state = state
        this.stateMsg = message
        when (state) {
            Connection.State.DISCONNECTED -> {
                surface.releaseAll()
                panel?.releaseAll()
            }
            Connection.State.NEED_PIN -> askPin(message)
            Connection.State.FAILED -> showFailure(message)
            Connection.State.CONNECTED -> {
                dialog?.dismiss()
                prefs.lastHost = host
                prefs.lastPort = port
                prefs.lastName = welcome?.name ?: name
            }
            else -> {}
        }
        renderStatus()
    }

    override fun onWelcome(w: Connection.Welcome) {
        welcome = w
        if (prefs.monitor >= w.monitors.size) prefs.monitor = 0
        updateTarget()
        if (!w.capsPen && prefs.outputMode == "pen") {
            toast("Sul PC la penna con pressione non è disponibile: uso il mouse")
        }
        if (prefs.fingerMode == "touch" && !w.capsTouch) toast("Il PC non supporta il tocco nativo")
    }

    override fun onInfo(level: String, text: String) {
        toast(text)
    }

    override fun onLatency(rttMs: Float) {
        this.rttMs = rttMs
    }

    private val statsTick = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            if (lastStatsAt > 0) {
                val dt = (now - lastStatsAt).coerceAtLeast(1)
                rateHz = ((surface.samplesTotal - lastSamples) * 1000 / dt).toInt()
            }
            lastSamples = surface.samplesTotal
            lastStatsAt = now
            renderStatus()
            main.postDelayed(this, 1000)
        }
    }

    private fun renderStatus() {
        val (dot, color) = when (state) {
            Connection.State.CONNECTED -> "●" to Ui.OK
            Connection.State.CONNECTING, Connection.State.DISCONNECTED -> "●" to Ui.WARN
            else -> "●" to Ui.ERR
        }
        val c = conn
        val txt = StringBuilder()
        if (state == Connection.State.CONNECTED) {
            txt.append(welcome?.name ?: name)
            if (prefs.showStats) {
                val via = when {
                    c?.isUsb == true -> "USB"
                    c?.usingUdp == true -> "Wi-Fi UDP"
                    else -> "Wi-Fi TCP"
                }
                txt.append("  ·  ").append(via)
                if (rttMs >= 0) txt.append("  ·  ping ").append(String.format(java.util.Locale.ROOT, "%.0f", rttMs)).append(" ms")
                if (rateHz > 0) txt.append("  ·  penna ").append(rateHz).append(" Hz")
                if (prefs.outputMode == "mouse") txt.append("  ·  modalità mouse")
            }
        } else {
            txt.append(stateMsg)
        }
        status.text = "$dot  $txt"
        status.setTextColor(if (state == Connection.State.CONNECTED) Ui.TEXT else color)
    }

    private fun askPin(message: String) {
        dialog?.dismiss()
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "PIN a 4 cifre"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
        }
        val box = FrameLayout(this).apply {
            val p = Ui.dp(this@TabletActivity, 24)
            setPadding(p, p / 2, p, 0)
            addView(input)
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("Associa questo tablet")
            .setMessage("$message\nIl PIN è scritto nella finestra di PenBridge sul PC. Verifica che IP e porta corrispondano a $host:$port.")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("Collega") { _, _ -> connect(input.text.toString().trim()) }
            .setNegativeButton("Indietro") { _, _ -> finish() }
            .show()
        input.requestFocus()
    }

    private fun showFailure(message: String) {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this)
            .setTitle("Connessione non riuscita")
            .setMessage(message)
            .setPositiveButton("Riprova") { _, _ -> connect(null) }
            .setNegativeButton("Indietro") { _, _ -> finish() }
            .show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------- Window / system tuning ----------

    @Suppress("DEPRECATION")
    private fun goImmersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
        }
    }

    /** Ask for the highest refresh rate (120 Hz on the Tab S7). */
    @Suppress("DEPRECATION")
    private fun preferHighestRefreshRate() {
        try {
            val d = if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay
            d ?: return
            val cur = d.mode
            val best = d.supportedModes
                .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
                .maxByOrNull { it.refreshRate } ?: return
            val lp = window.attributes
            lp.preferredDisplayModeId = best.modeId
            lp.preferredRefreshRate = best.refreshRate
            window.attributes = lp
        } catch (_: Exception) {
        }
    }

    /**
     * Wi-Fi power saving can add 50-200 ms of latency spikes. A low-latency
     * Wi-Fi lock (Android 10+) disables it while this screen is visible.
     */
    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = wm.createWifiLock(mode, "PenBridge:lowlatency").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }
}
