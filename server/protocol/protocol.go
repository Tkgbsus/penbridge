// Package protocol defines the wire format shared by the PenBridge tablet app
// and the PC server.
//
// Two channels are used:
//
//   - a TCP control channel carrying length-prefixed frames (handshake,
//     configuration, keyboard shortcuts, wheel, ping, and optionally the pen
//     stream when UDP is not available, e.g. over "adb reverse");
//   - a UDP channel carrying the pen/touch stream. Every UDP packet holds the
//     complete pen state, so a lost packet is simply superseded by the next one.
//
// All integers are little-endian.
package protocol

import (
	"encoding/binary"
	"errors"
	"fmt"
	"io"
)

const (
	Version       = 1
	DefaultPort   = 47800 // TCP control + UDP stream
	DiscoveryPort = 47801 // UDP broadcast discovery

	DiscoveryQuery       = "PENBRIDGE?1"
	DiscoveryReplyPrefix = "PENBRIDGE!1"

	MaxFrame = 1 << 20
)

// Control frame types.
const (
	MsgHello   byte = 0x01 // tablet -> PC, JSON Hello
	MsgWelcome byte = 0x02 // PC -> tablet, JSON Welcome
	MsgReject  byte = 0x03 // PC -> tablet, JSON Reject
	MsgConfig  byte = 0x04 // tablet -> PC, JSON Config
	MsgKey     byte = 0x05 // tablet -> PC, JSON Key
	MsgPing    byte = 0x06 // tablet -> PC, opaque payload echoed back
	MsgPong    byte = 0x07 // PC -> tablet
	MsgStream  byte = 0x08 // tablet -> PC, binary stream packet (TCP transport)
	MsgInfo    byte = 0x09 // PC -> tablet, JSON Info
	MsgWheel   byte = 0x0A // tablet -> PC, binary Wheel
	MsgBye     byte = 0x0B // either direction
)

// Stream packet kinds.
const (
	KindPen   byte = 1
	KindTouch byte = 2
)

// Pen sample flags.
const (
	PenInRange   = 1 << 0
	PenContact   = 1 << 1
	PenBarrel    = 1 << 2 // primary side button (S Pen button)
	PenEraser    = 1 << 3 // eraser tool / inverted pen
	PenSecondary = 1 << 4 // secondary side button
	PenTiltValid = 1 << 5
)

// Wheel modifiers.
const (
	ModCtrl  = 1 << 0
	ModShift = 1 << 1
	ModAlt   = 1 << 2
	ModMeta  = 1 << 3
)

const (
	StreamHeaderSize = 12
	PenSampleSize    = 12
	TouchPointSize   = 5
	MaxPenSamples    = 64
	MaxTouchPoints   = 10
)

type Hello struct {
	V      int    `json:"v"`
	Device string `json:"device"`
	ID     string `json:"id"`
	Token  string `json:"token,omitempty"`
	PIN    string `json:"pin,omitempty"`
	App    string `json:"app,omitempty"`
}

type Monitor struct {
	Name    string `json:"name"`
	X       int    `json:"x"`
	Y       int    `json:"y"`
	W       int    `json:"w"`
	H       int    `json:"h"`
	Primary bool   `json:"primary"`
}

type Caps struct {
	Pen   bool `json:"pen"`
	Touch bool `json:"touch"`
	Tilt  bool `json:"tilt"`
	Mouse bool `json:"mouse"`
}

type Welcome struct {
	V        int       `json:"v"`
	Session  uint32    `json:"session"`
	Name     string    `json:"name"`
	OS       string    `json:"os"`
	Backend  string    `json:"backend"`
	UDPPort  int       `json:"udpPort"`
	Token    string    `json:"token,omitempty"`
	Monitors []Monitor `json:"monitors"`
	Caps     Caps      `json:"caps"`
}

type Reject struct {
	Reason  string `json:"reason"` // "pin", "pin-locked", "version", "busy", "storage"
	Message string `json:"message"`
}

// Config is sent by the tablet whenever the user changes a setting that the
// PC needs to know about.
type Config struct {
	// Monitor index into Welcome.Monitors, or -1 for the whole desktop.
	Monitor int `json:"monitor"`
	// Area is a sub-rectangle of the monitor in normalized coordinates
	// [x, y, w, h]. Zero value means the whole monitor.
	Area [4]float64 `json:"area"`
	// Mode: "pen" (Windows Ink / tablet device) or "mouse".
	Mode string `json:"mode"`
	// Touch: "off" or "native" (forward fingers as OS touch input).
	Touch string `json:"touch"`
}

type Key struct {
	Keys   string `json:"keys"`   // e.g. "ctrl+shift+z"
	Action string `json:"action"` // "tap", "down", "up"
}

type Info struct {
	Level string `json:"level"` // "info", "warn", "error"
	Text  string `json:"text"`
}

type Wheel struct {
	DX, DY int16 // 120 = one notch; DY > 0 scrolls up/away
	Mods   uint8
}

func (w Wheel) Marshal() []byte {
	b := make([]byte, 5)
	binary.LittleEndian.PutUint16(b[0:], uint16(w.DX))
	binary.LittleEndian.PutUint16(b[2:], uint16(w.DY))
	b[4] = w.Mods
	return b
}

func ParseWheel(b []byte) (Wheel, error) {
	if len(b) != 5 {
		return Wheel{}, errors.New("invalid wheel payload size")
	}
	return Wheel{
		DX:   int16(binary.LittleEndian.Uint16(b[0:])),
		DY:   int16(binary.LittleEndian.Uint16(b[2:])),
		Mods: b[4],
	}, nil
}

// ---- Framing ----

// WriteFrame writes one control frame. It performs a single Write call so
// concurrent writers only need to serialize whole frames.
func WriteFrame(w io.Writer, typ byte, payload []byte) error {
	if len(payload) >= MaxFrame {
		return fmt.Errorf("payload too large: %d bytes", len(payload))
	}
	buf := make([]byte, 5+len(payload))
	binary.LittleEndian.PutUint32(buf[0:], uint32(1+len(payload)))
	buf[4] = typ
	copy(buf[5:], payload)
	n, err := w.Write(buf)
	if err == nil && n != len(buf) {
		return io.ErrShortWrite
	}
	return err
}

// ReadFrame reads one control frame.
func ReadFrame(r io.Reader) (byte, []byte, error) {
	var hdr [4]byte
	if _, err := io.ReadFull(r, hdr[:]); err != nil {
		return 0, nil, err
	}
	n := binary.LittleEndian.Uint32(hdr[0:])
	if n < 1 || n > MaxFrame {
		return 0, nil, fmt.Errorf("invalid frame length %d", n)
	}
	frame := make([]byte, n)
	if _, err := io.ReadFull(r, frame); err != nil {
		return 0, nil, err
	}
	return frame[0], frame[1:], nil
}

// ---- Stream packets ----

type StreamHeader struct {
	Kind    byte
	Session uint32
	Seq     uint32
}

// PenSample is one stylus sample in normalized coordinates.
type PenSample struct {
	Flags    uint8
	X, Y     uint16 // 0..65535 across the active area
	Pressure uint16 // 0..65535, pressure curve already applied
	TiltX    int8   // degrees, -90..90, positive = top of pen towards the right
	TiltY    int8   // degrees, -90..90, positive = top of pen towards the user
	Time     uint16 // sample time in 100 us units, wrapping
}

func (s PenSample) InRange() bool { return s.Flags&PenInRange != 0 }
func (s PenSample) Contact() bool { return s.Flags&PenContact != 0 }

type TouchPoint struct {
	ID   uint8
	X, Y uint16
}

func parseHeader(b []byte) (StreamHeader, error) {
	if len(b) < StreamHeaderSize {
		return StreamHeader{}, errors.New("short packet")
	}
	if b[0] != 'P' || b[1] != 'B' {
		return StreamHeader{}, errors.New("bad magic")
	}
	if b[2] != Version {
		return StreamHeader{}, fmt.Errorf("unsupported stream version %d", b[2])
	}
	return StreamHeader{
		Kind:    b[3],
		Session: binary.LittleEndian.Uint32(b[4:]),
		Seq:     binary.LittleEndian.Uint32(b[8:]),
	}, nil
}

// ParseStream decodes a stream packet. Exactly one of pens/touches is
// meaningful depending on the header kind. For touch packets an empty slice
// means "no finger is down".
func ParseStream(b []byte) (StreamHeader, []PenSample, []TouchPoint, error) {
	h, err := parseHeader(b)
	if err != nil {
		return h, nil, nil, err
	}
	body := b[StreamHeaderSize:]
	if len(body) < 1 {
		return h, nil, nil, errors.New("missing count")
	}
	n := int(body[0])
	body = body[1:]
	switch h.Kind {
	case KindPen:
		if n == 0 || n > MaxPenSamples || len(body) != n*PenSampleSize {
			return h, nil, nil, errors.New("bad pen sample count")
		}
		out := make([]PenSample, n)
		for i := range out {
			s := body[i*PenSampleSize:]
			out[i] = PenSample{
				Flags:    s[0],
				X:        binary.LittleEndian.Uint16(s[2:]),
				Y:        binary.LittleEndian.Uint16(s[4:]),
				Pressure: binary.LittleEndian.Uint16(s[6:]),
				TiltX:    int8(s[8]),
				TiltY:    int8(s[9]),
				Time:     binary.LittleEndian.Uint16(s[10:]),
			}
		}
		return h, out, nil, nil
	case KindTouch:
		if n > MaxTouchPoints || len(body) != n*TouchPointSize {
			return h, nil, nil, errors.New("bad touch count")
		}
		out := make([]TouchPoint, n)
		var seen [MaxTouchPoints]bool
		for i := range out {
			s := body[i*TouchPointSize:]
			if s[0] >= MaxTouchPoints || seen[s[0]] {
				return h, nil, nil, errors.New("invalid or duplicate touch slot")
			}
			seen[s[0]] = true
			out[i] = TouchPoint{
				ID: s[0],
				X:  binary.LittleEndian.Uint16(s[1:]),
				Y:  binary.LittleEndian.Uint16(s[3:]),
			}
		}
		return h, nil, out, nil
	default:
		return h, nil, nil, fmt.Errorf("unknown stream kind %d", h.Kind)
	}
}

func putHeader(b []byte, kind byte, session, seq uint32) {
	b[0], b[1], b[2], b[3] = 'P', 'B', Version, kind
	binary.LittleEndian.PutUint32(b[4:], session)
	binary.LittleEndian.PutUint32(b[8:], seq)
}

// MarshalPen encodes a pen packet (used by tests and the fake client; the
// Android app has its own encoder implementing the same layout).
func MarshalPen(session, seq uint32, samples []PenSample) []byte {
	b := make([]byte, StreamHeaderSize+1+len(samples)*PenSampleSize)
	putHeader(b, KindPen, session, seq)
	b[StreamHeaderSize] = byte(len(samples))
	for i, s := range samples {
		o := b[StreamHeaderSize+1+i*PenSampleSize:]
		o[0] = s.Flags
		binary.LittleEndian.PutUint16(o[2:], s.X)
		binary.LittleEndian.PutUint16(o[4:], s.Y)
		binary.LittleEndian.PutUint16(o[6:], s.Pressure)
		o[8] = byte(s.TiltX)
		o[9] = byte(s.TiltY)
		binary.LittleEndian.PutUint16(o[10:], s.Time)
	}
	return b
}

func MarshalTouch(session, seq uint32, pts []TouchPoint) []byte {
	b := make([]byte, StreamHeaderSize+1+len(pts)*TouchPointSize)
	putHeader(b, KindTouch, session, seq)
	b[StreamHeaderSize] = byte(len(pts))
	for i, p := range pts {
		o := b[StreamHeaderSize+1+i*TouchPointSize:]
		o[0] = p.ID
		binary.LittleEndian.PutUint16(o[1:], p.X)
		binary.LittleEndian.PutUint16(o[3:], p.Y)
	}
	return b
}

// SeqNewer reports whether a is newer than b, with wraparound.
func SeqNewer(a, b uint32) bool { return int32(a-b) > 0 }
