# PenBridge

*English · [Italiano](README.it.md)*

[Installation](#2-installation) · [Troubleshooting](#5-troubleshooting) · [Build](#6-building-from-source) · [Architecture](docs/architecture.md) · [Protocol](docs/protocol.md)

> **About this project.** PenBridge is a hobby project with no ambitions. It was written entirely by an AI: I simply use it, as a user. It is provided as is, without any warranty.

Use a **Samsung Galaxy Tab S7 + S Pen** (or any other Android tablet with an active stylus) as a **graphics tablet for your PC**, with pressure, hover, tilt and the pen button.

**First run.** Open the latest [successful build on `main`](https://github.com/Tkgbsus/penbridge/actions/workflows/build.yml?query=branch%3Amain). Sign in to GitHub and download the `apk` and `server` archives from the same run under *Artifacts*. Extract both, install the APK and open **Prova penna** to test pressure before connecting the PC. PenBridge controls the pointer on the PC and shows a local stroke preview on the tablet.

| Part | Runs on | File |
|---|---|---|
| **PenBridge** app | Android 8+ tablet | `PenBridge.apk` |
| **PenBridge Server** | PC | `PenBridge-Server-windows-amd64.exe` (Windows 10 1809+ / 11), `PenBridge-Server-linux-amd64` |

The server is a single executable. On Linux it needs access to `/dev/uinput`.

> **Use trusted devices and networks only.** The tablet can send keystrokes to your PC. The protocol sends the PIN, pairing token and input events in clear text. Check the IP address and port on your PC before pairing. Avoid public networks and keep the server off the public internet.
>
> **For USB with adb**, start the server with `-local-only`. It listens on `127.0.0.1` without opening ports on the LAN. Local connections, including those forwarded by adb, skip the PIN. Authorize only trusted devices. USB tethering uses the network and requires the default mode.

> The app's interface and the server's messages are currently in Italian. App menu names below are given in Italian with an English translation.

---

## 1. Features

<details>
<summary>Comparison with other virtual tablets</summary>

| Solution | Type | Strengths | Limitations |
|---|---|---|---|
| **SuperDisplay** (Play Store) | paid, closed source, Windows | pen with pressure over USB and Wi-Fi, the tablet works as a second screen | needs its own driver on the PC, Windows only |
| **EasyCanvas** | paid, closed source | pen display over USB | needs its own driver |
| **VirtualTablet** (Sunnyside Soft) | paid, closed source | Wi-Fi/USB and Bluetooth, S Pen pressure | some users report pressure problems in Krita |
| **Weylus** | open source (Rust) | runs in the browser, pressure/tilt on Linux (uinput), synthetic pen injection on Windows | browser latency, no shortcut panel |
| **ZestPen** (formerly *Drawing Tablet*) | open source (MIT) | virtual Wacom via uinput, gestures, screen mirroring | Linux with Wayland only |
| **GfxTablet** | open source | simple, UDP, pressure | Linux only, no longer maintained |
| **XorgTablet** | open source | UDP | X.org only, needs a dedicated driver, old |

</details>

- **Native Windows Ink pen, no driver needed** (the same `InjectSyntheticPointerInput` API Weylus uses on Windows): 1024 pressure levels, tilt, side button, eraser, hover. Works in Photoshop, Krita, Clip Studio Paint, Blender, OneNote and other apps that use Windows Ink.
- **Virtual Wacom tablet on Linux** via uinput (like ZestPen/Weylus/GfxTablet), on X11 and Wayland.
- **Customizable shortcut panel** (like Wacom ExpressKeys and the SuperDisplay/VirtualTablet buttons), with presets for Photoshop, Krita, Clip Studio and Medibang/FireAlpaca. Each key can be *tap*, *hold* (e.g. Space to pan while drawing) or *toggle*.
- **Finger gestures** (like ZestPen/Procreate):
  - two fingers to scroll and pinch to zoom;
  - two-finger tap = undo, three-finger tap = redo.

  Alternatively, fingers can be sent as **native multi-touch** to the PC, or turned off.
- **Palm rejection**: fingers are ignored while the pen is near the screen, and large contacts (the palm) are always ignored.
- **Pressure curve** with live preview, dead zone, saturation and minimum pressure (like the Wacom and OpenTabletDriver drivers).
- **Correct aspect-ratio mapping** (circles stay circles), monitor selection, custom area.
- **USB, Wi-Fi and USB tethering**, with automatic PC discovery and PIN pairing.
- **Pen test screen**: shows raw pressure, pressure after the curve, tilt, button and samples per second.

### Smoothness: what it does differently

1. **Unbuffered input events** (`requestUnbufferedDispatch`): Android normally batches pen events and delivers them once per frame. PenBridge asks to receive them as soon as the digitizer produces them, and sends them immediately.
2. **Historical samples** are included whenever Android batches pen events.
3. **UDP over Wi-Fi**: every packet carries the complete pen state. If a packet is lost, the next one replaces it, without TCP stalls. Packets are marked DSCP EF, the low-latency "voice" queue of Wi-Fi.
4. **Low-latency Wi-Fi** (`WIFI_MODE_FULL_LOW_LATENCY`): turns off Wi-Fi power saving, which otherwise causes 50-200 ms spikes.
5. **USB via adb reverse**: lowest and steadiest latency. The server sets adb up by itself as soon as you plug in the cable.
6. **120 Hz** requested from the Tab S7 display, a high-priority sending thread, and no network work on the UI thread.
7. **On the PC**, all injections happen on a single dedicated thread, in order.
8. **Automatic release** lifts the pen and fingers after about half a second without samples. The server releases held keys when it detects a disconnect. The TCP read timeout is 15 seconds.
9. **Optional smoothing** (One Euro filter): off by default, because every filter adds delay.

---

## 2. Installation

### On the PC (Windows)

1. Download `PenBridge-Server-windows-amd64.exe` (`windows-arm64` for PCs with an ARM processor).
2. The executable is unsigned. Verify its source before double-clicking it.
3. For Wi-Fi and tethering, allow access on **trusted private networks** only.
4. Keep the window open: it shows the IP address and the **PIN**.

**To use the USB cable** (recommended, lowest latency):

1. Download Android *SDK Platform-Tools* from the official Android developer website and unzip it.
2. Copy `adb.exe`, `AdbWinApi.dll` and `AdbWinUsbApi.dll` into the same folder as PenBridge, or into `C:\platform-tools\`.
3. Enable USB debugging on the tablet:
   1. *Settings › About tablet › Software information*: tap *Build number* 7 times.
   2. *Settings › Developer options*: turn on *USB debugging*.
4. Plug in the cable and confirm the debugging authorization on the tablet.
5. The PenBridge window will show "USB pronto" (USB ready). In the app, tap **Collega via USB** (Connect via USB).

### On the PC (Linux)

```bash
chmod +x PenBridge-Server-linux-amd64
```

On ARM64 Linux, substitute `arm64` for `amd64`. To test USB before granting access to `/dev/uinput`, install adb and run `./PenBridge-Server-linux-amd64 -local-only -dry-run`. Tap **Collega via USB** and touch the pen to the screen. The terminal should show `contact=true`. Press Ctrl+C to stop the test.

Permanent permission to create the virtual tablet:

```bash
echo 'KERNEL=="uinput", SUBSYSTEM=="misc", TAG+="uaccess", OPTIONS+="static_node=uinput"' | sudo tee /etc/udev/rules.d/60-penbridge.rules
```

```bash
echo uinput | sudo tee /etc/modules-load.d/uinput.conf
```

Then reboot, or run once:

```bash
sudo modprobe uinput && sudo udevadm control --reload && sudo udevadm trigger
```

```bash
./PenBridge-Server-linux-amd64
```

For USB, install `adb` (package `android-tools-adb` or `android-tools`).

### On the tablet

1. Copy `PenBridge.apk` to the tablet and open it. Allow installing from unknown sources if asked.
2. Open PenBridge:
   - **Wi-Fi**: the PC appears in the list. Check the IP address against the server window, then tap the PC and enter the PIN to pair.
   - **USB**: tap *Collega via USB* (Connect via USB).
   - **USB tethering** (cable only, nothing to install): with the cable plugged in, turn on *Settings › Connections › Mobile Hotspot and Tethering › USB tethering*. The PC appears in the list, no adb needed. Windows usually treats this connection as a **public network**: if the PC does not appear, mark only your own tablet’s tethering network as private.

---

## 3. Recommended settings

### Drawing apps (Windows)

| App | Setting for pressure |
|---|---|
| **Photoshop** | Uses Windows Ink by default. If you have a `PSUserConfig.txt` file containing `UseSystemStylus 0`, delete it. |
| **Krita** | *Settings › Configure Krita › Tablet settings › Tablet Input API*: **Windows 8+ Pointer Input (Windows Ink)** |
| **Clip Studio Paint** | *File › Preferences › Tablet*: **Use TabletPC (Windows Ink)** |
| **Blender** | *Preferences › Input › Tablet API*: **Windows Ink** |
| **GIMP 3** | *Preferences › Input Devices › Pointer Input API*: **Windows Ink** |
| Wintab-only apps | no pressure: set *Uscita sul PC* (PC output) to *Mouse* |

### Windows

- **Right-click when holding the pen still**: if holding the pen still triggers a right-click, turn it off in *Control Panel › Pen and Touch › Press and hold › Settings* by unchecking "Enable press and hold for right-clicking". On Windows 11, also look in *Settings › Bluetooth & devices › Pen & Windows Ink*.
- **Pen cursor**: Windows shows the pen cursor, usually a small dot. If you prefer a different behavior, start the server with `-feedback indirect` (feedback like an indirect device, such as a touchpad) or `-feedback none` (no visual effects). You can do this by creating a shortcut to the exe and adding the option to *Target*. In *Settings › Bluetooth & devices › Pen & Windows Ink* you can also choose whether to show the cursor.
- **Apps running as administrator**: Windows does not let a normal program control them. If needed, run PenBridge as administrator too.

### Samsung Tab S7

- **120 Hz**: *Settings › Display › Motion smoothness › Adaptive*.
- **Air command**: if pressing the S Pen button near the screen opens the Air command menu, turn it off in *Settings › Advanced features › S Pen › Air command*.
- **Hover**: the hover cursor uses the S Pen proximity events. If the status in *Prova penna* (Pen test) never becomes "hover", check that the S Pen proximity/Air view options are on.
- The S Pen reports up to 4096 pressure levels. Use *Prova penna* (Pen test) to check that "Pressione" (pressure) gets close to 1.000 when pressing hard. If it doesn't, lower *Pressione massima raggiunta a* (full pressure reached at).

---

## 4. Usage

- **Light area** = the PC screen, with the same proportions. Touching outside the area pins the pen to its edge.
- **Top bar**: status, connection type, *ping* and *Hz*, i.e. pen samples per second. With the Tab S7, expect more than 100 Hz.
- **Shortcut panel**: tap ✎ to edit it. Tap a button to change or delete it, or + to add one. Keys are written like `ctrl+z`, `ctrl+shift+z`, `space`, `alt`, `[`, `plus` (+), `f5`… There are also special actions:
  - `@eraser`: the pen becomes an eraser.
  - `@monitor`: switches monitor.
  - `@mode`: toggles pen and mouse.
- **S Pen button**: right-click by default (Windows Ink pen button). In the settings it can become eraser, Space (pan), Alt (color picker), Ctrl, Shift or Undo.

## 5. Troubleshooting

| Problem | Solution |
|---|---|
| The PC does not appear in the list | Is the server running? Same network? Windows Firewall: allow PenBridge on private networks. Try the manual IP. Some networks (guest, corporate) block device-to-device traffic. |
| The PIN is asked again | Pair again after upgrading from versions that stored tokens by name, if the IP address or port changes, or after using `-reset-pairing`. |
| No pressure | Check the app's Windows Ink setting (table above) and that *Uscita sul PC* (PC output) is set to *Penna* (pen). |
| Strokes stutter on Wi-Fi | Use 5 GHz or, better, USB. The *ping* in the top bar should stay below 10 ms. |
| "UDP non disponibile, passo a TCP" (UDP blocked: switching to TCP) | The firewall may be blocking UDP. It still works, but is a bit less smooth on Wi-Fi. Allow PenBridge in the firewall. |
| Linux: `cannot open /dev/uinput` | See the udev rule in the Installation section. |
| Linux: the tablet covers all monitors | On GNOME/KDE you can map "PenBridge Pen" to one monitor in the tablet settings, or pick the monitor in the app. |

Server options (`PenBridge-Server -h`):

```
-port 47800          TCP/UDP port
-name "Studio"       name shown on the tablet
-local-only          local TCP for adb reverse, with UDP and discovery disabled
-no-pin              allow control without a PIN (discouraged)
-feedback default    Windows cursor: default | indirect | none
-adb off             do not use adb
-reset-pairing       forget paired tablets and generate a new PIN
-licenses            show the licenses of PenBridge and bundled third-party code
-dry-run             move nothing, just print received events (testing)
-v                   verbose log
```

---

## 6. Building from source

From the repository root, use GNU Make, Go 1.26+, JDK 17 and Android SDK 35. Go race checks also require a C compiler and cgo.

```bash
make check
make build
```

`make check` runs Go checks, Robolectric tests, connection tests with the Go server in dry-run mode and Android lint. `make build` writes the APK and all four server binaries to `dist/`.

To work on one component, run `make check-server`, `make check-android`, `make build-server` or `make build-android`. Without Make, run `go test ./...` from `server/` and `./gradlew assembleRelease` from `android/`.

**Android signing.** Automated builds use a debug key that can change. If Android refuses an update, record your settings before uninstalling the previous app. Uninstalling clears saved pairings too. The [developer guide](docs/architecture.md) covers testing and release signing.

## 7. How it works

```
Tablet (Kotlin)                                   PC (Go)
PenSurface  --samples-->  queue  -->  sender thread  ==UDP/TCP==>  session --> injection thread --> Windows Ink / uinput
(unbuffered events)                    (high priority)               (watchdog,   (single thread,
                                                                     sequencing)   in order)
```

- TCP control channel on port 47800: handshake, PIN/token, configuration, keys, wheel, ping.
- Pen stream on UDP port 47800, or inside the TCP connection over USB. Each sample takes 12 bytes: state, 16-bit normalized x/y, 16-bit pressure, X/Y tilt, time.
- Automatic discovery: UDP broadcast on port 47801.
- Details in `server/protocol/protocol.go` and `android/app/src/main/java/com/penbridge/tablet/protocol/Proto.kt`.

## Current limitations

- It does not show the PC screen on the tablet: it is an Intuos-style tablet, not a pen display.
- macOS is not supported yet.
- It works with apps that use Windows Ink. Apps that only use Wintab get mouse input, without pressure.

## License, credits and third-party code

See the [project credits](CONTRIBUTORS.md) for the contributions of Claude and Codex.

PenBridge is released under the BSD 3-Clause license: see [LICENSE](LICENSE).

- **It contains no code copied from other projects.** Weylus, ZestPen and GfxTablet were only studied as references, together with the Microsoft, Linux kernel and Android documentation.
- **Bundled third-party code:**
  - in the server: the Go standard library and `golang.org/x/sys`, both BSD 3-Clause;
  - in the app: the Kotlin Standard Library, Apache 2.0;
  - in the repository: the Gradle Wrapper, Apache 2.0.
- All of these licenses are compatible with BSD 3-Clause. The license texts are included:
  - in the server: `PenBridge-Server -licenses`;
  - in the app: *Impostazioni › Licenze open source* (Settings › Open source licenses).

The full list, with the sources consulted and the compatibility check, is in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
