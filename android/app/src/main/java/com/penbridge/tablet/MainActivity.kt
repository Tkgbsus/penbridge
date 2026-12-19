package com.penbridge.tablet

import com.penbridge.tablet.network.Discovery
import com.penbridge.tablet.protocol.Proto
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Start screen: find the PC (Wi-Fi discovery, USB, manual IP). */
class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout
    private lateinit var scanStatus: TextView
    private lateinit var lastBox: LinearLayout
    private var scanning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val c = this
        val root = Ui.vertical(this, 24)

        root.addView(Ui.text(c, "PenBridge", 30f, Ui.TEXT, true))
        root.addView(Ui.text(c, "Il tablet diventa una tavoletta grafica per il PC, con pressione della S Pen.", 15f, Ui.SUB))

        lastBox = Ui.vertical(c)
        root.addView(lastBox)

        root.addView(Ui.section(c, "PC trovati in rete"))
        scanStatus = Ui.text(c, "", 14f, Ui.SUB)
        root.addView(scanStatus)
        list = Ui.vertical(c)
        root.addView(list)
        root.addView(Ui.spacer(c, 8))
        root.addView(Ui.button(c, "Cerca di nuovo") { scan() })

        root.addView(Ui.section(c, "Cavo USB (latenza minima)"))
        root.addView(Ui.text(c, "Richiede il debug USB attivo sul tablet e adb sul PC: PenBridge sul PC lo configura da solo.", 14f, Ui.SUB))
        root.addView(Ui.spacer(c, 8))
        root.addView(Ui.button(c, "Collega via USB", primary = true) {
            TabletActivity.start(this, "127.0.0.1", Proto.PORT, "PC (USB)")
        })

        root.addView(Ui.section(c, "Indirizzo manuale"))
        val row = Ui.horizontal(c)
        val ip = EditText(c).apply {
            hint = "es. 192.168.1.20"
            setText(prefs.lastHost.takeIf { it != "127.0.0.1" } ?: "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.SUB)
        }
        val go = Ui.button(c, "Connetti") { connectManual(ip.text.toString()) }
        ip.setOnEditorActionListener { _, _, _ -> connectManual(ip.text.toString()); true }
        row.addView(ip, Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(go, Ui.lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dp(c, 12)
        })
        root.addView(row)

        root.addView(Ui.section(c, "Altro"))
        val tools = Ui.horizontal(c)
        fun add(label: String, f: () -> Unit) {
            tools.addView(Ui.button(c, label, onClick = f), Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = Ui.dp(c, 8)
            })
        }
        add("Impostazioni") { startActivity(Intent(this, SettingsActivity::class.java)) }
        add("Prova penna") { startActivity(Intent(this, PenTestActivity::class.java)) }
        add("Guida") { showGuide() }
        root.addView(tools)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Ui.BG)
            isFillViewport = true
            addView(root)
        })
        if (!prefs.firstRunDone) {
            prefs.firstRunDone = true
            showGuide()
        }
    }

    override fun onResume() {
        super.onResume()
        renderLast()
        scan()
    }

    private fun renderLast() {
        lastBox.removeAllViews()
        val h = prefs.lastHost
        if (h.isEmpty()) return
        lastBox.addView(Ui.section(this, "Ultimo usato"))
        val label = if (h == "127.0.0.1") "USB (cavo)" else "${prefs.lastName.ifEmpty { h }}  ·  $h"
        lastBox.addView(serverCard(label, "Tocca per collegarti") {
            TabletActivity.start(this, h, prefs.lastPort, prefs.lastName)
        })
    }

    private fun serverCard(title: String, subtitle: String, onClick: () -> Unit): LinearLayout {
        val c = this
        return Ui.vertical(c, 16).apply {
            background = Ui.ripple(c, Ui.CARD, 14, Ui.LINE)
            isClickable = true
            setOnClickListener { onClick() }
            addView(Ui.text(c, title, 17f, Ui.TEXT, true))
            addView(Ui.text(c, subtitle, 13f, Ui.SUB))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = Ui.dp(c, 10)
            }
        }
    }

    private fun scan() {
        if (scanning) return
        scanning = true
        list.removeAllViews()
        scanStatus.text = "Ricerca in corso…"
        var found = 0
        Discovery.scan(1800, onFound = { s ->
            found++
            val os = when (s.os) {
                "windows" -> "Windows"
                "linux" -> "Linux"
                "darwin" -> "macOS"
                else -> s.os
            }
            list.addView(serverCard(s.name, "${s.host}  ·  $os") {
                TabletActivity.start(this, s.host, s.port, s.name)
            })
        }, onDone = {
            scanning = false
            scanStatus.text = if (found == 0)
                "Nessun PC trovato. Avvia PenBridge sul PC, stessa rete Wi-Fi (o tethering USB), e consenti l'accesso nel firewall di Windows."
            else ""
        })
    }

    private fun connectManual(raw: String) {
        val s = raw.trim()
        if (s.isEmpty()) return
        val parts = s.split(":")
        val host = parts[0]
        val port = parts.getOrNull(1)?.toIntOrNull() ?: Proto.PORT
        TabletActivity.start(this, host, port, "")
    }

    private fun showGuide() {
        val msg = """
            1. Sul PC avvia PenBridge-Server (Windows: doppio clic sul file .exe). Per il Wi-Fi consenti l'accesso solo su reti private fidate. PIN, token ed eventi viaggiano in chiaro.

            2. Collega il tablet:
               • Wi-Fi: verifica l'indirizzo IP del PC prima di inserire il PIN. Se cambia indirizzo o porta, ripeti l'associazione.
               • USB (consigliato, latenza minima): attiva il debug USB sul tablet, collega il cavo e tocca "Collega via USB". Sul PC serve adb. Con -local-only il server resta accessibile solo in locale.
               • Solo cavo, senza installare nulla: attiva "Tethering USB" sul tablet; il PC comparirà nell'elenco. Se necessario, imposta come privata solo la rete del tuo tablet.

            3. Disegna! L'area chiara corrisponde allo schermo del PC, con le stesse proporzioni.

            Consigli per la penna:
            • Usa "Prova penna" per vedere pressione, inclinazione e frequenza dei campioni.
            • Tasto della S Pen = clic destro (modificabile nelle impostazioni).
            • Su Windows, in Photoshop/Krita usa la modalità "Windows Ink".
            • Se tenendo ferma la penna parte il clic destro: disattiva "tieni premuto per clic destro" nelle impostazioni Penna di Windows (vedi README).
            • Dita: 2 dita = scorri, pizzica = zoom, tocco con 2 dita = annulla, 3 dita = ripeti.
        """.trimIndent()
        AlertDialog.Builder(this)
            .setTitle("Come si usa")
            .setMessage(msg)
            .setPositiveButton("OK", null)
            .show()
    }
}
