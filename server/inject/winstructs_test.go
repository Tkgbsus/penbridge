package inject

import (
	"testing"
	"unsafe"
)

// The Win32 structs must match the C layout exactly (64-bit).
func TestWin32StructLayout(t *testing.T) {
	if unsafe.Sizeof(uintptr(0)) != 8 {
		t.Skip("64-bit only")
	}
	checks := []struct {
		name string
		got  uintptr
		want uintptr
	}{
		{"POINTER_INFO", unsafe.Sizeof(pointerInfo{}), 96},
		{"POINTER_INFO.sourceDevice", unsafe.Offsetof(pointerInfo{}.SourceDevice), 16},
		{"POINTER_INFO.ptPixelLocation", unsafe.Offsetof(pointerInfo{}.PtPixelLocation), 32},
		{"POINTER_INFO.dwTime", unsafe.Offsetof(pointerInfo{}.DwTime), 64},
		{"POINTER_INFO.PerformanceCount", unsafe.Offsetof(pointerInfo{}.PerformanceCount), 80},
		{"POINTER_INFO.ButtonChangeType", unsafe.Offsetof(pointerInfo{}.ButtonChangeType), 88},
		{"POINTER_PEN_INFO", unsafe.Sizeof(pointerPenInfo{}), 120},
		{"POINTER_PEN_INFO.pressure", unsafe.Offsetof(pointerPenInfo{}.Pressure), 104},
		{"POINTER_PEN_INFO.tiltY", unsafe.Offsetof(pointerPenInfo{}.TiltY), 116},
		{"POINTER_TOUCH_INFO", unsafe.Sizeof(pointerTouchInfo{}), 144},
		{"POINTER_TOUCH_INFO.pressure", unsafe.Offsetof(pointerTouchInfo{}.Pressure), 140},
		{"POINTER_TYPE_INFO(pen)", unsafe.Sizeof(pointerTypeInfoPen{}), 152},
		{"POINTER_TYPE_INFO(pen).union", unsafe.Offsetof(pointerTypeInfoPen{}.Pen), 8},
		{"POINTER_TYPE_INFO(touch)", unsafe.Sizeof(pointerTypeInfoTouch{}), 152},
		{"POINTER_TYPE_INFO(touch).union", unsafe.Offsetof(pointerTypeInfoTouch{}.Touch), 8},
		{"INPUT(mouse)", unsafe.Sizeof(winMouseInput{}), 40},
		{"INPUT(mouse).dwExtraInfo", unsafe.Offsetof(winMouseInput{}.ExtraInfo), 32},
		{"INPUT(keyboard)", unsafe.Sizeof(winKeybdInput{}), 40},
		{"INPUT(keyboard).dwFlags", unsafe.Offsetof(winKeybdInput{}.DwFlags), 12},
		{"INPUT(keyboard).dwExtraInfo", unsafe.Offsetof(winKeybdInput{}.ExtraInfo), 24},
		{"MONITORINFOEXW", unsafe.Sizeof(winMonitorInfoEx{}), 104},
	}
	for _, c := range checks {
		if c.got != c.want {
			t.Errorf("%s = %d, want %d", c.name, c.got, c.want)
		}
	}
}

func TestParseKeys(t *testing.T) {
	k, err := ParseKeys("Ctrl+Shift+Z")
	if err != nil || len(k) != 3 || k[0] != "ctrl" || k[2] != "z" {
		t.Fatalf("got %v %v", k, err)
	}
	if k, err := ParseKeys("cmd+plus"); err != nil || k[0] != "meta" || k[1] != "plus" {
		t.Fatalf("got %v %v", k, err)
	}
	if _, err := ParseKeys("ctrl++"); err == nil {
		t.Fatal("expected error for ctrl++")
	}
	if _, err := ParseKeys("ctrl+banana"); err == nil {
		t.Fatal("expected error")
	}
	if k, _ := ParseKeys("f12"); k[0] != "f12" {
		t.Fatal("f12")
	}
	if o := OrderForPress([]string{"z", "shift", "ctrl"}); o[0] != "shift" || o[1] != "ctrl" || o[2] != "z" {
		t.Fatalf("order %v", o)
	}
}
