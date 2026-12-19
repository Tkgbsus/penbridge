package protocol

import (
	"bytes"
	"encoding/binary"
	"encoding/hex"
	"io"
	"os"
	"strings"
	"testing"
)

// The Android tests load these same fixtures as JVM resources.
func golden(t *testing.T, name string) string {
	t.Helper()
	data, err := os.ReadFile("testdata/" + name + ".hex")
	if err != nil {
		t.Fatal(err)
	}
	return strings.TrimSpace(string(data))
}

func TestGoldenPen(t *testing.T) {
	s := PenSample{Flags: PenInRange | PenContact | PenTiltValid, X: 0x1234, Y: 0xABCD, Pressure: 0x8000, TiltX: -30, TiltY: 45, Time: 0x0102}
	b := MarshalPen(0x01020304, 5, []PenSample{s})
	if hex.EncodeToString(b) != golden(t, "pen") {
		t.Fatalf("marshal = %x", b)
	}
	raw, _ := hex.DecodeString(golden(t, "pen"))
	h, pens, _, err := ParseStream(raw)
	if err != nil || h.Session != 0x01020304 || h.Seq != 5 || len(pens) != 1 || pens[0] != s {
		t.Fatalf("parse: %+v %+v %v", h, pens, err)
	}
}

func TestGoldenTouch(t *testing.T) {
	pts := []TouchPoint{{ID: 1, X: 0x1234, Y: 0x5678}, {ID: 2, X: 0x0001, Y: 0xFFFF}}
	b := MarshalTouch(0x01020304, 6, pts)
	if hex.EncodeToString(b) != golden(t, "touch") {
		t.Fatalf("marshal = %x", b)
	}
}

func TestGoldenWheelAndFrame(t *testing.T) {
	if got := hex.EncodeToString(Wheel{DX: -120, DY: 240, Mods: ModCtrl}.Marshal()); got != golden(t, "wheel") {
		t.Fatalf("wheel = %s", got)
	}
	var buf bytes.Buffer
	WriteFrame(&buf, MsgKey, []byte("ab"))
	if hex.EncodeToString(buf.Bytes()) != golden(t, "frame") {
		t.Fatalf("frame = %x", buf.Bytes())
	}
	typ, p, err := ReadFrame(bytes.NewReader(buf.Bytes()))
	if err != nil || typ != MsgKey || string(p) != "ab" {
		t.Fatal("read frame")
	}
}

func TestParseRejectsGarbage(t *testing.T) {
	for _, b := range [][]byte{
		nil, []byte("PB"), []byte("XX\x01\x01000000000000\x00"),
		MarshalPen(1, 1, nil),
		append(MarshalTouch(1, 1, nil), 0),
		MarshalTouch(1, 1, make([]TouchPoint, MaxTouchPoints+1)),
		MarshalTouch(1, 1, []TouchPoint{{ID: 2}, {ID: 2}}),
		MarshalTouch(1, 1, []TouchPoint{{ID: MaxTouchPoints}}),
		MarshalPen(1, 1, make([]PenSample, MaxPenSamples+1)),
	} {
		if _, _, _, err := ParseStream(b); err == nil {
			t.Errorf("accepted %x", b)
		}
	}
}

func TestSeqNewer(t *testing.T) {
	if !SeqNewer(5, 4) || SeqNewer(4, 5) || !SeqNewer(1, 0xFFFFFFFF) || SeqNewer(3, 3) {
		t.Fatal("seq")
	}
}

func TestFrameBoundaries(t *testing.T) {
	for _, size := range []uint32{0, MaxFrame + 1} {
		hdr := binary.LittleEndian.AppendUint32(nil, size)
		r := bytes.NewReader(append(hdr, MsgKey))
		if _, _, err := ReadFrame(r); err == nil || r.Len() != 1 {
			t.Fatalf("expected rejection before reading type for length %d", size)
		}
	}
	if err := WriteFrame(io.Discard, MsgKey, make([]byte, MaxFrame)); err == nil {
		t.Fatal("accepted oversized payload")
	}
	raw, _ := hex.DecodeString(golden(t, "frame"))
	for n := 0; n < len(raw); n++ {
		if _, _, err := ReadFrame(bytes.NewReader(raw[:n])); err == nil {
			t.Fatalf("accepted %d-byte partial frame", n)
		}
	}
}
