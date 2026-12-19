package inject

import (
	"fmt"
	"io"
	"sync"

	"penbridge/protocol"
)

// DryRun is an Injector that only records/prints events. It is used by tests
// and by the --dry-run flag to verify the connection without touching the OS.
type DryRun struct {
	mu       sync.Mutex
	Out      io.Writer
	Mons     []protocol.Monitor
	Mode     string
	Pens     []PenState
	Touches  [][]TouchContact
	Keys     []string
	Wheels   [][2]int
	lastPrnt PenState
}

func NewDryRun(out io.Writer) *DryRun {
	return &DryRun{Out: out, Mode: "pen", Mons: []protocol.Monitor{
		{Name: "MAIN", X: 0, Y: 0, W: 1920, H: 1080, Primary: true},
		{Name: "SIDE", X: 1920, Y: 0, W: 2560, H: 1440},
	}}
}

func (d *DryRun) Name() string                 { return "dry-run" }
func (d *DryRun) Monitors() []protocol.Monitor { return d.Mons }
func (d *DryRun) Caps() protocol.Caps {
	return protocol.Caps{Pen: true, Touch: true, Tilt: true, Mouse: true}
}
func (d *DryRun) SetMode(m string) { d.mu.Lock(); d.Mode = m; d.mu.Unlock() }

func (d *DryRun) Pen(s PenState) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.Pens = append(d.Pens, s)
	if d.Out != nil && (s.InRange != d.lastPrnt.InRange || s.Contact != d.lastPrnt.Contact ||
		s.Barrel != d.lastPrnt.Barrel || s.Eraser != d.lastPrnt.Eraser) {
		fmt.Fprintf(d.Out, "[dry-run] pen inRange=%v contact=%v barrel=%v eraser=%v at (%.0f,%.0f) p=%.3f tilt=(%d,%d)\n",
			s.InRange, s.Contact, s.Barrel, s.Eraser, s.X, s.Y, s.Pressure, s.TiltX, s.TiltY)
	}
	d.lastPrnt = s
	return nil
}

func (d *DryRun) Touch(c []TouchContact) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.Touches = append(d.Touches, append([]TouchContact(nil), c...))
	return nil
}

func (d *DryRun) Key(keys []string, down bool) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	s := fmt.Sprintf("%v down=%v", keys, down)
	d.Keys = append(d.Keys, s)
	if d.Out != nil {
		fmt.Fprintf(d.Out, "[dry-run] key %s\n", s)
	}
	return nil
}

func (d *DryRun) Wheel(dx, dy int) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.Wheels = append(d.Wheels, [2]int{dx, dy})
	return nil
}

func (d *DryRun) Close() {}

// Snapshot returns copies of the recorded pen states.
func (d *DryRun) Snapshot() []PenState {
	d.mu.Lock()
	defer d.mu.Unlock()
	return append([]PenState(nil), d.Pens...)
}

func (d *DryRun) KeysSnapshot() []string {
	d.mu.Lock()
	defer d.mu.Unlock()
	return append([]string(nil), d.Keys...)
}

type DryRunCounts struct{ Pens, Touches, Keys, Wheels int }

func (d *DryRun) Count() DryRunCounts {
	d.mu.Lock()
	defer d.mu.Unlock()
	return DryRunCounts{len(d.Pens), len(d.Touches), len(d.Keys), len(d.Wheels)}
}
