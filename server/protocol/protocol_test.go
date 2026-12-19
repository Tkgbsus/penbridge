package protocol

import (
	"bytes"
	"encoding/hex"
	"testing"
)

// Golden vectors shared with the Android unit test ProtoTest.kt: both sides
// must produce/parse exactly these bytes.
const (
	goldenPen   = "5042010104030201050000000123003412cdab0080e22d0201"
	goldenWheel = "88fff00001"
	goldenFrame = "03000000056162"
	goldenTouch = "504201020403020106000000020134127856020100ffff"
)

func TestGoldenPen(t *testing.T) {
	s := PenSample{Flags: PenInRange | PenContact | PenTiltValid, X: 0x1234, Y: 0xABCD, Pressure: 0x8000, TiltX: -30, TiltY: 45, Time: 0x0102}
	b := MarshalPen(0x01020304, 5, []PenSample{s})
	if hex.EncodeToString(b) != goldenPen {
		t.Fatalf("marshal = %x", b)
	}
	raw, _ := hex.DecodeString(goldenPen)
	h, pens, _, err := ParseStream(raw)
	if err != nil || h.Session != 0x01020304 || h.Seq != 5 || len(pens) != 1 || pens[0] != s {
		t.Fatalf("parse: %+v %+v %v", h, pens, err)
	}
}

func TestGoldenTouch(t *testing.T) {
	pts := []TouchPoint{{ID: 1, X: 0x1234, Y: 0x5678}, {ID: 2, X: 0xFF00 >> 8, Y: 0xFFFF}}
	pts[1].X = 0x0001
	b := MarshalTouch(0x01020304, 6, pts)
	if hex.EncodeToString(b) != goldenTouch {
		t.Fatalf("marshal = %x", b)
	}
}

func TestGoldenWheelAndFrame(t *testing.T) {
	if got := hex.EncodeToString(Wheel{DX: -120, DY: 240, Mods: ModCtrl}.Marshal()); got != goldenWheel {
		t.Fatalf("wheel = %s", got)
	}
	var buf bytes.Buffer
	WriteFrame(&buf, MsgKey, []byte("ab"))
	if hex.EncodeToString(buf.Bytes()) != goldenFrame {
		t.Fatalf("frame = %x", buf.Bytes())
	}
	typ, p, err := ReadFrame(bytes.NewReader(buf.Bytes()))
	if err != nil || typ != MsgKey || string(p) != "ab" {
		t.Fatal("read frame")
	}
}

func TestParseRejectsGarbage(t *testing.T) {
	for _, b := range [][]byte{nil, []byte("PB"), []byte("XX\x01\x01000000000000\x00"), append([]byte(goldenPen[:0]), 'P', 'B', 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 200)} {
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
