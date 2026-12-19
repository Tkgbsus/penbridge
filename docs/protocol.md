# PenBridge protocol v1

The [Go codec](../server/protocol/protocol.go) and [Android codec](../android/app/src/main/java/com/penbridge/tablet/protocol/Proto.kt) share [byte fixtures](../server/protocol/testdata). Run `make check` after changing either side. An incompatible layout requires a new protocol version on both sides.

## Discovery and pairing

The tablet broadcasts ASCII `PENBRIDGE?1` on UDP 47801. The server responds with `PENBRIDGE!1` followed by UTF-8 JSON with `name`, `port`, `os` and `pin` (a Boolean). Discovery names are for display. Android stores pairing tokens by the connected IP address and TCP port.

The TCP listener defaults to port 47800. A client starts with Hello. A new LAN client gets Reject with reason `pin` and opens a new connection with the entered PIN. Five incorrect PINs lock out further PIN attempts from that IP for one minute. After successful pairing, Welcome includes a token for the next connection. The server persists the PIN and tokens in the user's configuration directory under `PenBridge/server.json`.

**Use trusted networks only.** Traffic is in clear text. IP and port do not authenticate the server. With `-local-only`, only TCP on `127.0.0.1` is available. Loopback clients, including apps reaching the server via adb reverse, bypass PIN checks.

## TCP frames

All integers are little-endian. Each frame has a four-byte unsigned length, one byte of type and the payload. Length includes the type and excludes the length field. Valid lengths are 1 to 1,048,576 bytes. JSON payloads use UTF-8.

| Type | Direction | Payload |
| --- | --- | --- |
| `01` Hello | Tablet → PC | JSON with `v`, `device`, `id`, `app` and optional `pin` or `token` |
| `02` Welcome | PC → tablet | JSON with `v`, `session`, `name`, `os`, `backend`, `udpPort`, `monitors`, `caps` and optional `token` |
| `03` Reject | PC → tablet | JSON with `reason` and `message` |
| `04` Config | Tablet → PC | JSON with `monitor` (−1 spans all), normalized `area` [x, y, width, height], `mode` and `touch` |
| `05` Key | Tablet → PC | JSON with `keys` such as `ctrl+z` and `action` of `tap`, `down` or `up` |
| `06` Ping | Tablet → PC | Android sends an eight-byte monotonic timestamp in nanoseconds |
| `07` Pong | PC → tablet | Echoed timestamp followed by a uint64 count of accepted UDP packets |
| `08` Stream | Tablet → PC | One complete stream packet |
| `09` Info | PC → tablet | JSON with `level` and `text` |
| `0a` Wheel | Tablet → PC | Signed int16 dx and dy, then one byte for Ctrl, Shift, Alt and Meta in bits 0 through 3 |
| `0b` Bye | Either | Ends the session. The PC can include an Info payload when another tablet takes over |

## Stream packets

Send the same bytes as a UDP datagram or as the payload of a TCP Stream frame.

| Offset | Size | Field |
| --- | --- | --- |
| 0 | 2 | ASCII `PB` |
| 2 | 1 | Protocol version |
| 3 | 1 | Kind 1 for pen or 2 for touch |
| 4 | 4 | Session ID from Welcome |
| 8 | 4 | Sequence number, shared by pen and touch, wrapping at 2³² |
| 12 | 1 | Sample or contact count |
| 13 | variable | Exactly the specified number of entries |

A pen packet has 1–64 samples of 12 bytes each. A sample contains one byte of flags, one reserved byte, uint16 x, y and pressure, signed int8 X and Y tilt in degrees and uint16 time in 100 µs units. Flag bits 0 through 5 mean in range, contact, barrel button, eraser, secondary button and valid tilt. Coordinates and pressure span 0–65535.

A touch packet has 0–10 contacts of five bytes each. Each contains a distinct slot byte (0–9) and uint16 x and y. The packet replaces all previous contacts. An empty set releases every finger.

The sender repeats an in-range pen after about 40 ms and active fingers after about 100 ms. The server lifts silent inputs after about 500 ms. Keys are released when the session closes, with a 15-second TCP read timeout. The client falls back to TCP on UDP send failure or when at least 30 sends pass without an increase in the UDP counter reported by Pong.
