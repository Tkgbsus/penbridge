package core

import (
	"penbridge/protocol"
	"testing"
)

func TestTargetRect(t *testing.T) {
	mons := []protocol.Monitor{{X: 0, Y: 0, W: 1920, H: 1080, Primary: true}, {X: -2560, Y: -360, W: 2560, H: 1440}}
	r := TargetRect(mons, protocol.Config{Monitor: -1})
	if r != [4]float64{-2560, -360, 4480, 1440} {
		t.Errorf("desktop %v", r)
	}
	r = TargetRect(mons, protocol.Config{Monitor: 0, Area: [4]float64{0.5, 0.5, 0.5, 0.5}})
	if r != [4]float64{960, 540, 960, 540} {
		t.Errorf("area %v", r)
	}
	r = TargetRect(mons, protocol.Config{Monitor: 7})
	if r != [4]float64{0, 0, 1920, 1080} {
		t.Errorf("out of range monitor %v", r)
	}
}

func TestAreaStaysInsideMonitor(t *testing.T) {
	mons := []protocol.Monitor{{X: -1000, Y: 0, W: 1000, H: 500}}
	got := TargetRect(mons, protocol.Config{Area: [4]float64{1, 1, 1, 1}})
	x, y := toDesktop(65535, 65535, got)
	if got[0] != -10 || got[1] != 495 || x >= 0 || y >= 500 {
		t.Fatalf("area outside monitor: %v", got)
	}
}
