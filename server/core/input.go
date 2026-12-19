package core

import (
	"strings"
	"time"

	"penbridge/inject"
	"penbridge/protocol"
)

const (
	penTimeout   = 500 * time.Millisecond
	touchTimeout = 500 * time.Millisecond
)

// All input producers hold ss.mu until their commands are queued. This makes
// the releases the last commands of this session, even during a handover.
func (ss *session) releaseInputs() {
	ss.mu.Lock()
	defer ss.mu.Unlock()
	if ss.closed {
		return
	}
	ss.closed = true
	held := ss.heldKeys
	ss.heldKeys = map[string][]string{}
	penWas, touchWas := ss.penInRange, ss.touchActive
	ss.penInRange, ss.touchActive = false, false
	// Never leave a button or key stuck down on the PC.
	ss.srv.enqueue(func(inj inject.Injector) {
		if penWas {
			inj.Pen(inject.PenState{})
		}
		if touchWas {
			inj.Touch(nil)
		}
		for _, k := range held {
			inj.Key(k, false)
		}
	})
}

func (ss *session) applyConfig(cfg protocol.Config) {
	ss.mu.Lock()
	defer ss.mu.Unlock()
	if ss.closed {
		return
	}
	ss.target = TargetRect(ss.monitors, cfg)
	if cfg.Mode == "pen" || cfg.Mode == "mouse" {
		mode := cfg.Mode
		ss.srv.enqueue(func(inj inject.Injector) { inj.SetMode(mode) })
	}
	if ss.srv.cfg.Verbose {
		ss.srv.log.Printf("config: monitor=%d area=%v mode=%s touch=%s -> %v", cfg.Monitor, cfg.Area, cfg.Mode, cfg.Touch, ss.target)
	}
}

// handleStream processes a pen/touch packet arriving over UDP or TCP.
func (ss *session) handleStream(pkt []byte, viaUDP bool) {
	h, pens, touches, err := protocol.ParseStream(pkt)
	if err != nil || h.Session != ss.id {
		return
	}
	now := time.Now()
	ss.mu.Lock()
	defer ss.mu.Unlock()
	if ss.closed {
		return
	}
	if ss.haveSeq && !protocol.SeqNewer(h.Seq, ss.lastSeq) {
		return // late duplicate / reordered UDP packet: a newer state was already applied
	}
	if ss.haveSeq {
		if gap := h.Seq - ss.lastSeq - 1; gap > 0 && gap < 1000 {
			ss.dropped.Add(uint64(gap))
		}
	}
	ss.lastSeq, ss.haveSeq = h.Seq, true
	if viaUDP {
		ss.udpPackets.Add(1)
	}
	t := ss.target
	switch h.Kind {
	case protocol.KindPen:
		if len(pens) == 0 {
			return
		}
		states := make([]inject.PenState, len(pens))
		for i, p := range pens {
			x, y := toDesktop(p.X, p.Y, t)
			states[i] = inject.PenState{
				InRange:   p.Flags&protocol.PenInRange != 0,
				Contact:   p.Flags&protocol.PenContact != 0,
				Barrel:    p.Flags&protocol.PenBarrel != 0,
				Secondary: p.Flags&protocol.PenSecondary != 0,
				Eraser:    p.Flags&protocol.PenEraser != 0,
				X:         x, Y: y,
				Pressure: float64(p.Pressure) / 65535,
				TiltX:    int(p.TiltX), TiltY: int(p.TiltY),
				TiltValid: p.Flags&protocol.PenTiltValid != 0,
			}
		}
		ss.lastPen = now
		ss.penInRange = states[len(states)-1].InRange
		ss.samples.Add(uint64(len(states)))
		ss.srv.enqueue(func(inj inject.Injector) {
			for _, st := range states {
				if err := inj.Pen(st); err != nil && ss.srv.cfg.Verbose {
					ss.srv.log.Printf("pen: %v", err)
				}
			}
		})
	case protocol.KindTouch:
		contacts := make([]inject.TouchContact, len(touches))
		for i, p := range touches {
			x, y := toDesktop(p.X, p.Y, t)
			contacts[i] = inject.TouchContact{ID: int(p.ID), X: x, Y: y}
		}
		ss.lastTouch = now
		ss.touchActive = len(contacts) > 0
		ss.srv.enqueue(func(inj inject.Injector) {
			if err := inj.Touch(contacts); err != nil && ss.srv.cfg.Verbose {
				ss.srv.log.Printf("touch: %v", err)
			}
		})
	}
}

// watchdog lifts the pen / fingers if the tablet stops sending (Wi-Fi drop,
// app killed...). While the pen is in range the tablet repeats its state
// every ~40 ms, so silence really means the link is gone.
func (ss *session) watchdog(done chan struct{}) {
	tk := time.NewTicker(50 * time.Millisecond)
	defer tk.Stop()
	for {
		select {
		case <-done:
			return
		case now := <-tk.C:
			ss.mu.Lock()
			liftPen := ss.penInRange && now.Sub(ss.lastPen) > penTimeout
			liftTouch := ss.touchActive && now.Sub(ss.lastTouch) > touchTimeout
			if liftPen {
				ss.penInRange = false
			}
			if liftTouch {
				ss.touchActive = false
			}
			if liftPen {
				ss.srv.enqueue(func(inj inject.Injector) { inj.Pen(inject.PenState{}) })
			}
			if liftTouch {
				ss.srv.enqueue(func(inj inject.Injector) { inj.Touch(nil) })
			}
			ss.mu.Unlock()
		}
	}
}

func (ss *session) handleKey(k protocol.Key) {
	keys, err := inject.ParseKeys(k.Keys)
	if err != nil {
		ss.send(protocol.MsgInfo, protocol.Info{Level: "warn", Text: err.Error()})
		return
	}
	norm := strings.Join(keys, "+")
	ss.mu.Lock()
	defer ss.mu.Unlock()
	if ss.closed {
		return
	}
	switch k.Action {
	case "down":
		ss.heldKeys[norm] = keys
	case "up":
		delete(ss.heldKeys, norm)
	}
	ss.srv.enqueue(func(inj inject.Injector) {
		var err error
		switch k.Action {
		case "down":
			err = inj.Key(keys, true)
		case "up":
			err = inj.Key(keys, false)
		default:
			if err = inj.Key(keys, true); err == nil {
				err = inj.Key(keys, false)
			}
		}
		if err != nil {
			ss.srv.log.Printf("tasti %q: %v", k.Keys, err)
		}
	})
}

func (ss *session) handleWheel(w protocol.Wheel) {
	ss.mu.Lock()
	defer ss.mu.Unlock()
	if ss.closed {
		return
	}
	var mods []string
	if w.Mods&protocol.ModCtrl != 0 {
		mods = append(mods, "ctrl")
	}
	if w.Mods&protocol.ModShift != 0 {
		mods = append(mods, "shift")
	}
	if w.Mods&protocol.ModAlt != 0 {
		mods = append(mods, "alt")
	}
	if w.Mods&protocol.ModMeta != 0 {
		mods = append(mods, "meta")
	}
	ss.srv.enqueue(func(inj inject.Injector) {
		if len(mods) > 0 {
			inj.Key(mods, true)
		}
		inj.Wheel(int(w.DX), int(w.DY))
		if len(mods) > 0 {
			inj.Key(mods, false)
		}
	})
}
