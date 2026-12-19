# How PenBridge handles a stroke

PenBridge sends stylus samples, touch contacts and shortcuts from an Android tablet to a PC. The PC runs the drawing program. The tablet draws a temporary preview locally.

```mermaid
flowchart LR
    A[PenSurface] --> B[InputSender]
    F[FingerInput] --> B
    K[ShortcutPanel] --> B
    B -->|TCP or UDP| S[Go session]
    S --> Q[Ordered input queue]
    Q --> W[Windows Ink]
    Q --> L[Linux uinput]
    Q --> D[Dry run]
```

## Where to make a change

Android paths below are relative to [the tablet package](../android/app/src/main/java/com/penbridge/tablet). The [tests](../android/app/src/test/java/com/penbridge/tablet) mirror its packages.

| Task | Start here | Check |
| --- | --- | --- |
| Change pressure, smoothing or tilt | `input/PenFilters.kt`, `input/PenSurface.kt` | `PenFiltersTest`, `PenSurfaceTest` |
| Change pinch, scroll, palm rejection or native touch | `input/FingerInput.kt`, `input/Coordinates.kt` | Simultaneous contacts, partial lift, cancellation and hover |
| Change pairing or settings reset | `Prefs.kt`, [pairing.go](../server/core/pairing.go), [store.go](../server/core/store.go) | `PrefsTest`, `pairing_test.go`, `store_test.go` |
| Change packet layout | [Protocol v1](protocol.md) | Shared packet fixtures and `ConnectionE2ETest` |
| Change USB or Wi-Fi transport | `network/Connection.kt`, `network/InputSender.kt`, [session.go](../server/core/session.go) | Reconnect with the same client, fall back to TCP, disconnect while holding Space |
| Change monitor mapping | `TabletActivity.updateTarget`, [mapping.go](../server/core/mapping.go) | Test a second screen with a negative origin and an area near the edge |
| Add desktop input support | [Injector](../server/inject/inject.go), [input.go](../server/core/input.go) | Test the event sequence in dry-run mode, then on the target OS |

## Connection ownership

1. The Android UI starts a worker. It opens TCP, sends one Hello and waits for Welcome or Reject. A retry uses a new socket. Restarting invalidates the previous worker's callbacks.
2. The worker starts one sender per accepted handshake. It owns the queue, sequence counter and last pen and touch states. The UI offers events without waiting for network writes. A full queue forces a disconnect so a missing release cannot leave a key held indefinitely.
3. The sender flushes pending pen samples before control and touch events. USB uses TCP. On Wi-Fi, UDP and TCP carry independent traffic, so their relative arrival order is not guaranteed. The server applies a single sequence check to stream packets from both transports.
4. The server tracks handshakes until activation. Only one tablet is active. When a new session takes over, the old one stops accepting input and queues its releases before the new one becomes visible.
5. The Go injection loop runs the queued commands on one OS thread. During shutdown the server closes listeners and pending connections, releases the active session and drains the queue before destroying the virtual devices.

The server lock protects session replacement and pending connections. The session lock covers input state and queue submission together. When both locks are needed, acquire the server lock first. Keep socket writes outside both locks. The injector must never call back into a producer while processing a command.

## Development loop

Use Go 1.26+, GNU Make, JDK 17 and Android SDK 35. The race detector also needs a C compiler and cgo. On Linux, run these commands from the repository root.

| Command | Result |
| --- | --- |
| `make check-server` | Formatting check, vet and Go tests with the race detector |
| `make check-android` | Native Go test server, JVM tests, Robolectric integration tests and Android lint |
| `make check` | Both sets of checks |
| `make build-server` | Binaries for Windows and Linux on amd64 and arm64 |
| `make build-android` | Release APK copied to `dist/PenBridge.apk` |
| `make build` | Both builds in `dist/` |

Running Gradle directly without `PENBRIDGE_SERVER_BIN` skips the tests that start the Go executable. The LAN pairing test also needs a non-loopback IPv4 address. The local-only test works offline. The integration tests use temporary settings, disable adb and run the server with `-dry-run`.

## Before distributing a build

- Test on a trusted tablet. In **Prova penna**, check pressure and tilt. Connect by USB and try a real brush in Krita. Lift the pen, switch to eraser mode, change monitors and unplug while holding a shortcut. Confirm the shortcut is released.
- Repeat over a trusted LAN. Check the PIN prompt and reconnect without entering the PIN. Test with UDP disabled using the TCP setting.
- Keep the signing key stable for Android upgrades. Configure `PENBRIDGE_KEYSTORE`, `PENBRIDGE_KEYSTORE_PASSWORD`, `PENBRIDGE_KEY_ALIAS` and `PENBRIDGE_KEY_PASSWORD` outside Git. The default CI build uses a debug key that can differ between runners.
- An APK update needs a compatible signature. Uninstalling clears settings and pairing data. Release signing credentials should never be part of a test run on untrusted changes.
