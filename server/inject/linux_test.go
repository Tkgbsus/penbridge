//go:build linux

package inject

import (
	"testing"
	"unsafe"
)

func TestParseXrandr(t *testing.T) {
	out := "Monitors: 2\n 0: +*eDP-1 1920/344x1080/194+0+0  eDP-1\n 1: +HDMI-1 2560/597x1440/336+1920+-200  HDMI-1\n"
	m := ParseXrandrMonitors(out)
	if len(m) != 2 || !m[0].Primary || m[1].X != 1920 || m[1].Y != -200 || m[1].W != 2560 || m[1].Name != "HDMI-1" {
		t.Fatalf("%+v", m)
	}
}

func TestUinputLayout(t *testing.T) {
	if unsafe.Sizeof(uinputSetup{}) != 92 || unsafe.Sizeof(uinputAbsSetup{}) != 28 {
		t.Fatalf("sizes %d %d", unsafe.Sizeof(uinputSetup{}), unsafe.Sizeof(uinputAbsSetup{}))
	}
}
