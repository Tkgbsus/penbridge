package core

import (
	"math"

	"penbridge/inject"
	"penbridge/protocol"
)

// TargetRect computes the desktop rectangle the tablet's active area maps to.
func TargetRect(mons []protocol.Monitor, cfg protocol.Config) [4]float64 {
	var bx, by, bw, bh int
	if cfg.Monitor < 0 || len(mons) == 0 {
		bx, by, bw, bh = inject.DesktopBounds(mons)
	} else {
		i := cfg.Monitor
		if i >= len(mons) {
			i = 0
		}
		m := mons[i]
		bx, by, bw, bh = m.X, m.Y, m.W, m.H
	}
	a := cfg.Area
	if a[2] <= 0 || a[3] <= 0 {
		a = [4]float64{0, 0, 1, 1}
	}
	a[0] = math.Max(0, math.Min(0.99, a[0]))
	a[1] = math.Max(0, math.Min(0.99, a[1]))
	a[2] = math.Max(0.01, math.Min(1-a[0], a[2]))
	a[3] = math.Max(0.01, math.Min(1-a[1], a[3]))
	return [4]float64{
		float64(bx) + a[0]*float64(bw),
		float64(by) + a[1]*float64(bh),
		a[2] * float64(bw),
		a[3] * float64(bh),
	}
}

func toDesktop(x, y uint16, t [4]float64) (float64, float64) {
	return t[0] + float64(x)/65535*math.Max(0, t[2]-1),
		t[1] + float64(y)/65535*math.Max(0, t[3]-1)
}
