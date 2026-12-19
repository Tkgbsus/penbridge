# PenBridge

*[English](README.md) · Italiano*

[Installazione](#2-installazione) · [Problemi comuni](#5-problemi-comuni) · [Compilazione](#6-compilare-da-sorgente) · [Architettura](docs/architecture.md) · [Protocollo](docs/protocol.md)

> **Su questo progetto.** PenBridge è un progetto senza nessuna pretesa. È stato scritto interamente da un'intelligenza artificiale: io lo uso semplicemente, come utente. È fornito così com'è, senza alcuna garanzia.

Usa il **Samsung Galaxy Tab S7 + S Pen** (o un altro tablet Android con penna attiva) come **tavoletta grafica per il PC**, con pressione, hover, inclinazione e tasto della penna.

**Prima prova.** Apri l’ultima [build riuscita su `main`](https://github.com/Tkgbsus/penbridge/actions/workflows/build.yml?query=branch%3Amain). Nella sezione *Artifacts*, scarica ed estrai `apk` e `server` dalla stessa esecuzione. GitHub richiede l’accesso per scaricarli. Installa l’APK sul tablet e apri **Prova penna** per controllare la pressione prima di collegare il PC. PenBridge controlla il puntatore sul PC e mostra un’anteprima del tratto sul tablet.

| Pezzo | Dove gira | File |
|---|---|---|
| App **PenBridge** | tablet Android 8+ | `PenBridge.apk` |
| **PenBridge Server** | PC | `PenBridge-Server-windows-amd64.exe` (Windows 10 1809+ / 11), `PenBridge-Server-linux-amd64` |

Il server è un unico eseguibile. Su Linux richiede accesso a `/dev/uinput`.

> **Usa solo dispositivi e reti fidate.** Il tablet può inviare anche comandi da tastiera. Il protocollo trasmette PIN, token ed eventi in chiaro. Verifica IP e porta sul PC prima di associarlo. Evita le reti pubbliche e non esporre il server a Internet.
>
> **Per usare solo il cavo con adb**, avvia il server con `-local-only`. Ascolta su `127.0.0.1` senza aprire porte sulla LAN. Le connessioni locali, comprese quelle inoltrate da adb, non richiedono il PIN. Autorizza solo dispositivi fidati. Il tethering USB usa la rete e richiede la modalità normale.

---

## 1. Funzionalità

<details>
<summary>Confronto con altre tavolette virtuali</summary>

| Soluzione | Tipo | Punti forti | Limiti |
|---|---|---|---|
| **SuperDisplay** (Play Store) | a pagamento, chiuso, Windows | penna con pressione su USB e Wi-Fi, il tablet fa da secondo schermo | serve il suo driver sul PC, solo Windows |
| **EasyCanvas** | a pagamento, chiuso | pen display via USB | serve il suo driver |
| **VirtualTablet** (Sunnyside Soft) | a pagamento, chiuso | Wi-Fi/USB e Bluetooth, pressione S Pen | alcuni utenti segnalano problemi di pressione in Krita |
| **Weylus** | open source (Rust) | via browser, pressione/inclinazione su Linux (uinput), su Windows iniezione penna sintetica | latenza del browser, niente pannello scorciatoie |
| **ZestPen** (ex *Drawing Tablet*) | open source (MIT) | Wacom virtuale via uinput, gesti, mirroring dello schermo | solo Linux con Wayland |
| **GfxTablet** | open source | semplice, UDP, pressione | solo Linux, non più mantenuto |
| **XorgTablet** | open source | UDP | solo X.org con driver dedicato, vecchio |

</details>

- **Penna Windows Ink nativa senza driver** (stessa API `InjectSyntheticPointerInput` usata da Weylus su Windows): pressione a 1024 livelli, inclinazione, tasto laterale, gomma, hover. Funziona in Photoshop, Krita, Clip Studio Paint, Blender, OneNote e negli altri programmi che usano Windows Ink.
- **Wacom virtuale su Linux** via uinput (come ZestPen/Weylus/GfxTablet), su X11 e Wayland.
- **Pannello di scorciatoie personalizzabile** (come le ExpressKeys Wacom e i pulsanti di SuperDisplay/VirtualTablet), con preset per Photoshop, Krita, Clip Studio, Medibang/FireAlpaca. I tasti possono essere *premi*, *tieni premuto* (es. Spazio per la mano mentre disegni) o *interruttore*.
- **Gesti con le dita** (come ZestPen/Procreate): 2 dita per scorrere, pizzico per lo zoom, tocco con 2 dita = annulla, 3 dita = ripeti. In alternativa: **tocco multi-touch nativo** sul PC, oppure dita disattivate.
- **Palm rejection**: le dita vengono ignorate mentre la penna è vicina allo schermo, e i contatti larghi (il palmo) sempre.
- **Curva di pressione** con anteprima, zona morta, saturazione e pressione minima (come i driver Wacom/OpenTabletDriver).
- **Mappatura con le proporzioni corrette** (niente cerchi che diventano ovali), scelta dello schermo, area personalizzata.
- **USB, Wi-Fi e tethering USB**, con ricerca automatica del PC e associazione con PIN.
- **Prova penna**: schermata che mostra pressione grezza e dopo la curva, inclinazione, tasto e campioni al secondo.

### Fluidità: cosa fa di diverso

1. **Eventi non bufferizzati** (`requestUnbufferedDispatch`): Android normalmente raggruppa gli eventi della penna e li consegna una volta per frame. PenBridge chiede di riceverli appena il digitalizzatore li produce, e li spedisce subito.
2. **Campioni storici**: anche i campioni "storici" raggruppati da Android vengono inviati.
3. **UDP su Wi-Fi**: ogni pacchetto contiene lo stato completo della penna. Se un pacchetto si perde, il successivo lo sostituisce, senza i blocchi del TCP. I pacchetti sono marcati DSCP EF, la coda "voce" a bassa latenza del Wi-Fi.
4. **Wi-Fi a bassa latenza** (`WIFI_MODE_FULL_LOW_LATENCY`): disattiva il risparmio energetico del Wi-Fi, che altrimenti causa picchi di 50-200 ms.
5. **USB via adb reverse**: latenza minima e stabile. Il server configura adb da solo appena colleghi il cavo.
6. **120 Hz** richiesti allo schermo del Tab S7, thread di invio ad alta priorità, nessun lavoro di rete sul thread grafico.
7. **Sul PC** tutte le iniezioni avvengono su un solo thread dedicato, in ordine.
8. **Sicurezza anti-penna-bloccata**: dopo circa mezzo secondo senza campioni il PC solleva la penna e le dita. I tasti vengono rilasciati quando il server rileva la disconnessione. Il timeout per il silenzio sul canale TCP è di 15 secondi.
9. **Stabilizzazione opzionale** (filtro One Euro): spenta di default, perché ogni filtro aggiunge ritardo.

---

## 2. Installazione

### Sul PC (Windows)

1. Scarica `PenBridge-Server-windows-amd64.exe` (`windows-arm64` per i PC con processore ARM).
2. Avvialo con doppio clic. L'eseguibile non è firmato. Verifica la provenienza del file prima di eseguirlo.
3. Per Wi-Fi e tethering consenti l'accesso nel firewall solo sulle **reti private fidate**.
4. Lascia aperta la finestra: mostra l'indirizzo IP e il **PIN**.

**Per usare il cavo USB** (consigliato, latenza minima):

1. Scarica gli *SDK Platform-Tools* di Android dal sito ufficiale per sviluppatori Android e estrai lo zip.
2. Copia `adb.exe`, `AdbWinApi.dll` e `AdbWinUsbApi.dll` nella stessa cartella di PenBridge, oppure in `C:\platform-tools\`.
3. Sul tablet attiva il debug USB:
   1. *Impostazioni › Info sul tablet › Informazioni software*: tocca 7 volte *Numero build*.
   2. *Impostazioni › Opzioni sviluppatore*: attiva *Debug USB*.
4. Collega il cavo e conferma sul tablet l'autorizzazione al debug.
5. Nella finestra di PenBridge comparirà "USB pronto". Sull'app tocca **Collega via USB**.

### Sul PC (Linux)

```bash
chmod +x PenBridge-Server-linux-amd64
```

Su Linux ARM64 sostituisci `amd64` con `arm64`. Per verificare la connessione USB senza dare accesso a `/dev/uinput`, avvia `./PenBridge-Server-linux-amd64 -local-only -dry-run` con adb installato. Tocca **Collega via USB** e appoggia la penna. Il terminale mostrerà `contact=true`. Premi Ctrl+C per terminare la prova.

Permesso permanente per creare la tavoletta virtuale:

```bash
echo 'KERNEL=="uinput", SUBSYSTEM=="misc", TAG+="uaccess", OPTIONS+="static_node=uinput"' | sudo tee /etc/udev/rules.d/60-penbridge.rules
```

```bash
echo uinput | sudo tee /etc/modules-load.d/uinput.conf
```

Poi riavvia, oppure esegui una volta:

```bash
sudo modprobe uinput && sudo udevadm control --reload && sudo udevadm trigger
```

```bash
./PenBridge-Server-linux-amd64
```

Per l'USB installa `adb` (pacchetto `android-tools-adb` o `android-tools`).

### Sul tablet

1. Copia `PenBridge.apk` sul tablet e aprilo. Consenti l'installazione da origini sconosciute se richiesto.
2. Apri PenBridge:
   - **Wi-Fi**: il PC compare nell'elenco. Confronta l’indirizzo IP con quello nella finestra del server e inserisci il PIN alla prima associazione.
   - **USB**: tocca *Collega via USB*.
   - **Tethering USB** (solo cavo, niente da installare): attiva *Impostazioni › Connessioni › Router Wi-Fi e tethering › Tethering USB* col cavo collegato. Il PC compare nell'elenco, senza bisogno di adb. Windows di solito considera questa connessione una **rete pubblica**: se il PC non compare, imposta come privata solo la rete di tethering del tuo tablet.

---

## 3. Impostazioni consigliate

### Programmi di disegno (Windows)

| Programma | Impostazione per la pressione |
|---|---|
| **Photoshop** | Usa Windows Ink di default. Se hai un file `PSUserConfig.txt` con `UseSystemStylus 0`, cancellalo. |
| **Krita** | *Impostazioni › Configura Krita › Impostazioni tavoletta › API input tavoletta*: **Windows 8+ Pointer Input (Windows Ink)** |
| **Clip Studio Paint** | *File › Preferenze › Tavoletta*: **Usa TabletPC (Windows Ink)** |
| **Blender** | *Preferenze › Input › Tablet API*: **Windows Ink** |
| **GIMP 3** | *Preferenze › Dispositivi di input › Pointer Input API*: **Windows Ink** |
| Programmi solo Wintab | niente pressione: usa *Uscita sul PC › Mouse* |

### Windows

- **Clic destro tenendo ferma la penna**: se quando tieni ferma la penna parte il clic destro, disattivalo in *Pannello di controllo › Penna e input tocco › Tieni premuto › Impostazioni*, togliendo la spunta da "Abilita tieni premuto per fare clic con il pulsante destro". Su Windows 11 cerca anche in *Impostazioni › Bluetooth e dispositivi › Penna e Windows Ink*.
- **Cursore della penna**: Windows mostra il cursore della penna, di solito un puntino. Se preferisci un altro comportamento, avvia il server con `-feedback indirect` (feedback da dispositivo indiretto, come un touchpad) oppure `-feedback none` (nessun effetto visivo). Puoi farlo creando un collegamento all'exe e aggiungendo l'opzione in *Destinazione*. In *Impostazioni › Bluetooth e dispositivi › Penna e Windows Ink* puoi anche scegliere se mostrare il cursore.
- **Programmi avviati come amministratore**: Windows non permette di controllarli da un programma normale. Avvia anche PenBridge come amministratore, se serve.

### Samsung Tab S7

- **120 Hz**: *Impostazioni › Schermo › Fluidità movimenti › Adattiva*.
- **Air command**: se premendo il tasto della S Pen vicino allo schermo si apre il menu Air command, disattivalo in *Impostazioni › Funzioni avanzate › S Pen › Air command*.
- **Hover**: il cursore in hover usa gli eventi di prossimità della S Pen. Se in *Prova penna* lo stato non diventa mai "hover", controlla che le opzioni di prossimità/Air view della S Pen siano attive.
- La pressione della S Pen arriva fino a 4096 livelli. Usa *Prova penna* per verificare che "Pressione" arrivi vicino a 1.000 premendo forte. Se non ci arriva, abbassa *Pressione massima raggiunta a*.

---

## 4. Uso

- **Area chiara** = lo schermo del PC, con le stesse proporzioni. Toccare fuori dall'area la blocca sul bordo.
- **Barra in alto**: stato, tipo di collegamento, *ping* e *Hz*, cioè i campioni della penna al secondo. Con il Tab S7 aspettati più di 100 Hz.
- **Pannello scorciatoie**: tocca ✎ per modificarlo. Tocca un pulsante per cambiarlo o eliminarlo, + per aggiungerne. I tasti si scrivono come `ctrl+z`, `ctrl+shift+z`, `space`, `alt`, `[`, `plus` (+), `f5`… Ci sono anche azioni speciali:
  - `@eraser`: la penna diventa gomma.
  - `@monitor`: cambia schermo.
  - `@mode`: alterna penna e mouse.
- **Tasto della S Pen**: di default fa il clic destro (tasto penna di Windows Ink). Nelle impostazioni può diventare gomma, Spazio (mano), Alt (contagocce), Ctrl, Shift, Annulla.

## 5. Problemi comuni

| Problema | Soluzione |
|---|---|
| Il PC non compare nell'elenco | Il server è avviato? Stessa rete? Firewall di Windows: consenti PenBridge sulle reti private. Prova l'IP manuale. Alcune reti (ospiti, aziendali) bloccano la comunicazione tra dispositivi. |
| "PIN" chiesto di nuovo | Ripeti l’associazione dopo l’aggiornamento dalle versioni che salvavano il token per nome, se cambia IP o porta, o dopo `-reset-pairing`. |
| Niente pressione | Controlla l'impostazione Windows Ink del programma (tabella sopra) e che *Uscita sul PC* sia *Penna*. |
| Il tratto scatta su Wi-Fi | Usa il 5 GHz o, meglio, USB. In alto il *ping* dovrebbe stare sotto i 10 ms. |
| "UDP non disponibile, passo a TCP" | Il firewall potrebbe bloccare l'UDP. Funziona lo stesso, ma è un po' meno fluido sul Wi-Fi. Consenti PenBridge nel firewall. |
| Linux: `cannot open /dev/uinput` | Vedi la regola udev nella sezione Installazione. |
| Linux: la tavoletta copre tutti gli schermi | Su GNOME/KDE puoi mappare "PenBridge Pen" a uno schermo nelle impostazioni della tavoletta, oppure scegli lo schermo dall'app. |

Opzioni del server (`PenBridge-Server -h`):

```
-port 47800          porta TCP/UDP
-name "Studio"       nome mostrato sul tablet
-local-only          solo TCP locale per adb reverse, senza UDP e ricerca in rete
-no-pin              consente il controllo senza PIN (sconsigliato)
-feedback default    cursore Windows: default | indirect | none
-adb off             non usare adb
-reset-pairing       dimentica i tablet associati e genera un nuovo PIN
-licenses            mostra le licenze di PenBridge e del codice di terze parti incluso
-dry-run             non muove nulla, stampa gli eventi (test)
-v                   log dettagliato
```

---

## 6. Compilare da sorgente

Dalla radice del progetto usa GNU Make, Go 1.26+, JDK 17 e Android SDK 35. Per rilevare accessi concorrenti ai dati servono anche un compilatore C e cgo.

```bash
make check
make build
```

`make check` esegue i controlli Go, i test Android con Robolectric, le prove di connessione con il server Go in modalità simulata e Android lint. `make build` salva l’APK e i quattro eseguibili in `dist/`.

Per lavorare su un solo componente puoi usare `make check-server`, `make check-android`, `make build-server` o `make build-android`. Senza Make, usa `go test ./...` da `server/` e `./gradlew assembleRelease` da `android/`.

**Firma Android.** Le build automatiche usano una chiave di debug che può cambiare. Se Android rifiuta l’aggiornamento, salva le tue impostazioni prima di disinstallare la vecchia app. La disinstallazione cancella anche le associazioni. La [guida tecnica](docs/architecture.md) descrive i test e le variabili per la firma.

## 7. Come funziona

```
Tablet (Kotlin)                                   PC (Go)
PenSurface  --campioni-->  coda  -->  thread invio  ==UDP/TCP==>  sessione --> thread iniezione --> Windows Ink / uinput
(eventi non bufferizzati)              (priorità alta)               (watchdog,   (un solo thread,
                                                                     sequenza)     ordinato)
```

- Canale di controllo TCP 47800: handshake, PIN/token, configurazione, tasti, rotella, ping.
- Flusso della penna su UDP 47800, oppure dentro il TCP su USB. Ogni campione occupa 12 byte: stato, x/y normalizzate a 16 bit, pressione a 16 bit, inclinazione X/Y, tempo.
- Ricerca automatica: broadcast UDP sulla porta 47801.
- Dettagli in `server/protocol/protocol.go` e `android/app/src/main/java/com/penbridge/tablet/protocol/Proto.kt`.

## Limiti attuali

- Non mostra lo schermo del PC sul tablet: è una tavoletta "alla Intuos", non un display.
- macOS non è ancora supportato.
- Funziona con i programmi che usano Windows Ink. I programmi che usano solo Wintab ricevono il mouse, senza pressione.

## Licenza, crediti e codice di terze parti

I [crediti del progetto](CONTRIBUTORS.md#crediti) descrivono i contributi di Claude e Codex.

PenBridge è distribuito con licenza BSD 3-Clause: vedi [LICENSE](LICENSE).

- **Non contiene codice copiato da altri progetti.** Weylus, ZestPen e GfxTablet sono stati solo studiati come riferimento, insieme alla documentazione di Microsoft, del kernel Linux e di Android.
- **Codice di terze parti incluso:**
  - nel server: la libreria standard di Go e `golang.org/x/sys`, entrambe BSD 3-Clause;
  - nell'app: la Kotlin Standard Library, Apache 2.0;
  - nel repository: il Gradle Wrapper, Apache 2.0.
- Tutte queste licenze sono compatibili con la BSD 3-Clause. I testi delle licenze sono inclusi:
  - nel server: `PenBridge-Server -licenses`;
  - nell'app: *Impostazioni › Licenze open source*.

L'elenco completo, con le fonti consultate e la verifica di compatibilità, è in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
