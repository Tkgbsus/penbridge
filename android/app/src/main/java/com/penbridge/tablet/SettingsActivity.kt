package com.penbridge.tablet

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/** Settings screen, built in code. Values are saved immediately. */
class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var root: LinearLayout
    private var curveView: CurveView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        root = Ui.vertical(this, 20)
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Ui.BG)
            addView(root)
        })
        build()
    }

    private fun build() {
        root.removeAllViews()
        val c = this
        val header = Ui.horizontal(c)
        header.addView(Ui.text(c, "Impostazioni", 26f, Ui.TEXT, true), Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Ui.button(c, "Fatto") { finish() })
        root.addView(header)

        // ---------------- Pen ----------------
        root.addView(Ui.section(c, "Penna"))
        val cv = CurveView(c, prefs)
        curveView = cv
        root.addView(cv, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(c, 160)))
        slider("Sensibilità pressione", "Verso destra: tratto pieno con meno forza", -100, 100,
            { prefs.pressureSoftness }, { prefs.pressureSoftness = it; cv.invalidate() }) {
            when {
                it > 0 -> "morbida +$it"
                it < 0 -> "dura $it"
                else -> "lineare"
            }
        }
        slider("Zona morta iniziale", "Ignora la pressione più leggera (evita tratti involontari)", 0, 40,
            { (prefs.pressureInMin * 100).toInt() }, { prefs.pressureInMin = it / 100f; cv.invalidate() }) { "$it%" }
        slider("Pressione massima raggiunta a", "Più basso = pressione piena senza spingere forte", 30, 100,
            { (prefs.pressureInMax * 100).toInt() }, { prefs.pressureInMax = it / 100f; cv.invalidate() }) { "$it%" }
        slider("Pressione minima in uscita", "Spessore minimo del tratto quando la penna tocca", 0, 40,
            { (prefs.pressureOutMin * 100).toInt() }, { prefs.pressureOutMin = it / 100f; cv.invalidate() }) { "$it%" }
        slider("Stabilizzazione", "Riduce il tremolio. 0 = nessun ritardo aggiunto (consigliato)", 0, 100,
            { prefs.smoothing }, { prefs.smoothing = it }) { if (it == 0) "spenta" else "$it" }
        switch("Cursore in hover", "Muove il cursore del PC quando la penna è vicina ma non tocca",
            { prefs.hover }, { prefs.hover = it })
        choice("Tasto della S Pen", listOf(
            "barrel" to "Clic destro / tasto penna (Windows Ink)",
            "eraser" to "Gomma mentre è premuto",
            "key:space" to "Mano / sposta tela (Space)",
            "key:alt" to "Contagocce (Alt)",
            "key:ctrl" to "Ctrl",
            "key:shift" to "Shift",
            "key:ctrl+z" to "Annulla (Ctrl+Z)",
            "none" to "Nessuna azione",
        ), { prefs.sideButton }, { prefs.sideButton = it })
        root.addView(Ui.button(c, "Prova la penna") { startActivity(Intent(c, PenTestActivity::class.java)) })

        // ---------------- Area ----------------
        root.addView(Ui.section(c, "Area e schermo"))
        val mons = prefs.lastMonitors()
        val monOptions = ArrayList<Pair<String, String>>()
        mons.forEachIndexed { i, m ->
            monOptions.add("$i" to "Schermo ${i + 1} · ${m.w}×${m.h}" + if (m.primary) " (principale)" else "")
        }
        if (monOptions.isEmpty()) monOptions.add("0" to "Schermo principale")
        monOptions.add("-1" to "Tutti gli schermi")
        choice("Schermo del PC", monOptions, { prefs.monitor.toString() }, { prefs.monitor = it.toInt() })
        switch("Mantieni le proporzioni", "L'area attiva ha la stessa forma dello schermo: niente tratti deformati",
            { prefs.keepAspect }, { prefs.keepAspect = it })
        switch("Area personalizzata", "Usa solo una parte dello schermo del PC (più precisione)",
            { prefs.customArea }, { prefs.customArea = it })
        slider("Area: sinistra", null, 0, 90, { (prefs.areaX * 100).toInt() }, { prefs.areaX = it / 100f }) { "$it%" }
        slider("Area: alto", null, 0, 90, { (prefs.areaY * 100).toInt() }, { prefs.areaY = it / 100f }) { "$it%" }
        slider("Area: larghezza", null, 10, 100, { (prefs.areaW * 100).toInt() }, { prefs.areaW = it / 100f }) { "$it%" }
        slider("Area: altezza", null, 10, 100, { (prefs.areaH * 100).toInt() }, { prefs.areaH = it / 100f }) { "$it%" }
        choice("Orientamento", listOf(
            "landscape" to "Orizzontale",
            "reverseLandscape" to "Orizzontale capovolto",
            "portrait" to "Verticale",
            "reversePortrait" to "Verticale capovolto",
            "auto" to "Automatico",
        ), { prefs.orientation }, { prefs.orientation = it })

        // ---------------- Fingers ----------------
        root.addView(Ui.section(c, "Dita e palm rejection"))
        choice("Uso delle dita", listOf(
            "gestures" to "Gesti (scorri, zoom, annulla)",
            "off" to "Disattivate: solo penna",
            "touch" to "Tocco nativo sul PC (multi-touch)",
        ), { prefs.fingerMode }, { prefs.fingerMode = it })
        text("Tocco con 2 dita", "Scorciatoia inviata (vuoto = niente)", { prefs.twoFingerTap }, { prefs.twoFingerTap = it })
        text("Tocco con 3 dita", "Scorciatoia inviata (vuoto = niente)", { prefs.threeFingerTap }, { prefs.threeFingerTap = it })
        choice("Tasto per lo zoom col pizzico", listOf(
            "ctrl" to "Ctrl + rotella (Krita, CSP, browser)",
            "alt" to "Alt + rotella (Photoshop)",
            "none" to "Solo rotella",
        ), { prefs.zoomModifier }, { prefs.zoomModifier = it })
        slider("Velocità scorrimento", null, 25, 300, { prefs.scrollSpeed }, { prefs.scrollSpeed = it }) { "$it%" }

        // ---------------- Interface ----------------
        root.addView(Ui.section(c, "Interfaccia"))
        choice("Pannello scorciatoie", listOf(
            "left" to "A sinistra (per destrimani)",
            "right" to "A destra (per mancini)",
            "off" to "Nascosto",
        ), { prefs.panelSide }, { prefs.panelSide = it })
        choice("Preset scorciatoie", Presets.names.map { it to it }, { "" }, { name ->
            prefs.saveShortcuts(Presets.get(name))
            android.widget.Toast.makeText(this, "Pulsanti impostati per $name", android.widget.Toast.LENGTH_SHORT).show()
        }, valueText = "Tocca per scegliere (sostituisce i pulsanti)")
        switch("Inchiostro fantasma", "Mostra sul tablet una traccia che svanisce, per orientarti",
            { prefs.ghostInk }, { prefs.ghostInk = it })
        switch("Mostra il cursore", null, { prefs.showCursor }, { prefs.showCursor = it })
        switch("Mostra ping e frequenza", null, { prefs.showStats }, { prefs.showStats = it })

        // ---------------- Connection ----------------
        root.addView(Ui.section(c, "Connessione e uscita"))
        choice("Uscita sul PC", listOf(
            "pen" to "Penna con pressione (Windows Ink / tavoletta)",
            "mouse" to "Mouse (per programmi senza supporto penna)",
        ), { prefs.outputMode }, { prefs.outputMode = it })
        choice("Trasporto", listOf(
            "auto" to "Automatico (UDP su Wi-Fi, TCP su USB)",
            "udp" to "UDP (più fluido su Wi-Fi)",
            "tcp" to "TCP",
        ), { prefs.transport }, { prefs.transport = it })

        root.addView(Ui.spacer(c, 24))
        root.addView(Ui.button(c, "Ripristina impostazioni predefinite") {
            AlertDialog.Builder(this).setMessage("Ripristinare tutte le impostazioni? (le associazioni con i PC restano)")
                .setPositiveButton("Ripristina") { _, _ ->
                    val keep = listOf("deviceId", "lastHost", "lastName", "lastPort", "lastMonitors", "firstRunDone")
                    val sp = getSharedPreferences("penbridge", Context.MODE_PRIVATE)
                    val e = sp.edit()
                    sp.all.keys.filter { it !in keep && !it.startsWith("token_") }.forEach { e.remove(it) }
                    e.apply()
                    build()
                }
                .setNegativeButton("Annulla", null).show()
        })
        root.addView(Ui.spacer(c, 8))
        root.addView(Ui.button(c, "Licenze open source") { showLicenses() })
        root.addView(Ui.spacer(c, 12))
        root.addView(Ui.text(c, "PenBridge ${BuildConfigCompat.VERSION} · licenza BSD 3-Clause", 12f, Ui.SUB).apply { gravity = Gravity.CENTER })
    }

    /** Licenses of PenBridge and of the third-party code inside the APK (assets/licenses.txt). */
    private fun showLicenses() {
        val text = try {
            assets.open("licenses.txt").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            "Impossibile leggere le licenze: ${e.message}"
        }
        val tv = Ui.text(this, text, 12f, Ui.TEXT).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            val p = Ui.dp(this@SettingsActivity, 16)
            setPadding(p, p, p, p)
            setTextIsSelectable(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Licenze open source")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Chiudi", null)
            .show()
    }

    // ---------- Row builders ----------

    private fun row(title: String, desc: String?): Pair<LinearLayout, LinearLayout> {
        val c = this
        val r = Ui.horizontal(c).apply {
            background = Ui.ripple(c, Ui.CARD, 12, Ui.LINE)
            val p = Ui.dp(c, 14)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = Ui.dp(c, 8)
            }
        }
        val texts = Ui.vertical(c)
        texts.addView(Ui.text(c, title, 16f, Ui.TEXT))
        if (desc != null) texts.addView(Ui.text(c, desc, 13f, Ui.SUB))
        r.addView(texts, Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(r)
        return r to texts
    }

    private fun switch(title: String, desc: String?, get: () -> Boolean, set: (Boolean) -> Unit) {
        val (r, _) = row(title, desc)
        val sw = Switch(this).apply { isChecked = get() }
        sw.setOnCheckedChangeListener { _, v -> set(v) }
        r.addView(sw)
        r.setOnClickListener { sw.toggle() }
    }

    private fun slider(
        title: String, desc: String?, min: Int, max: Int,
        get: () -> Int, set: (Int) -> Unit, fmt: (Int) -> String,
    ) {
        val c = this
        val (r, texts) = row(title, desc)
        r.background = Ui.rounded(c, Ui.CARD, 12, Ui.LINE)
        val value = Ui.text(c, fmt(get()), 14f, Ui.ACCENT, true)
        r.addView(value)
        val sb = SeekBar(c).apply {
            this.max = max - min
            progress = get().coerceIn(min, max) - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    set(p + min)
                    value.text = fmt(p + min)
                }

                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        texts.addView(sb, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(c, 6)
        })
    }

    private fun choice(
        title: String, options: List<Pair<String, String>>, get: () -> String, set: (String) -> Unit,
        valueText: String? = null,
    ) {
        val c = this
        val (r, texts) = row(title, null)
        val label = Ui.text(c, valueText ?: (options.firstOrNull { it.first == get() }?.second ?: "—"), 14f, Ui.ACCENT)
        texts.addView(label)
        r.setOnClickListener {
            val cur = options.indexOfFirst { it.first == get() }
            AlertDialog.Builder(c)
                .setTitle(title)
                .setSingleChoiceItems(options.map { it.second }.toTypedArray(), cur) { d, which ->
                    set(options[which].first)
                    if (valueText == null) label.text = options[which].second
                    d.dismiss()
                }
                .setNegativeButton("Annulla", null)
                .show()
        }
    }

    private fun text(title: String, desc: String?, get: () -> String, set: (String) -> Unit) {
        val c = this
        val (r, texts) = row(title, desc)
        val label = Ui.text(c, get().ifEmpty { "—" }, 14f, Ui.ACCENT)
        texts.addView(label)
        r.setOnClickListener {
            val input = EditText(c).apply {
                setText(get())
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            val box = LinearLayout(c).apply {
                val p = Ui.dp(c, 20)
                setPadding(p, p / 2, p, 0)
                addView(input, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            AlertDialog.Builder(c).setTitle(title).setView(box)
                .setPositiveButton("OK") { _, _ ->
                    val v = input.text.toString().trim().lowercase()
                    set(v)
                    label.text = v.ifEmpty { "—" }
                }
                .setNegativeButton("Annulla", null).show()
        }
    }
}

/** Live preview of the pressure curve. */
class CurveView(context: Context, private val prefs: Prefs) : View(context) {
    private val d = resources.displayMetrics.density
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.LINE; strokeWidth = d }
    private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.ACCENT; strokeWidth = 3 * d; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.SUB; textSize = 11 * d }
    private val bg = Paint().apply { color = Ui.CARD }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val pad = 14 * d
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 12 * d, 12 * d, bg)
        val l = pad + 16 * d
        val t = pad
        val r = width - pad
        val b = height - pad - 12 * d
        for (i in 0..4) {
            val x = l + (r - l) * i / 4
            val y = t + (b - t) * i / 4
            c.drawLine(x, t, x, b, grid)
            c.drawLine(l, y, r, y, grid)
        }
        c.drawText("forza sulla penna →", l, height - pad + 2 * d, label)
        c.save()
        c.rotate(-90f, pad + 8 * d, b)
        c.drawText("pressione al PC →", pad + 8 * d, b, label)
        c.restore()
        val curve = prefs.pressureCurve()
        path.reset()
        val n = 64
        for (i in 0..n) {
            val inP = i / n.toFloat()
            val out = if (i == 0) 0f else curve.map(inP)
            val x = l + (r - l) * inP
            val y = b - (b - t) * out
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        c.drawPath(path, curvePaint)
    }
}
