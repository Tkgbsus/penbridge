// Package inject turns pen, touch and keyboard events into real OS input.
package inject

import (
	"fmt"
	"strings"

	"penbridge/protocol"
)

// PenState is the complete state of the stylus at one instant, in virtual
// desktop pixel coordinates. Backends compare it with the previous state to
// derive enter / down / move / up / leave transitions.
type PenState struct {
	InRange   bool
	Contact   bool
	Barrel    bool
	Secondary bool
	Eraser    bool
	X, Y      float64
	Pressure  float64 // 0..1
	TiltX     int     // degrees
	TiltY     int     // degrees
	TiltValid bool
}

type TouchContact struct {
	ID   int
	X, Y float64
}

type Options struct {
	// Windows: "default", "indirect" or "none" (pointer feedback).
	Feedback string
}

// Injector is implemented by each OS backend. Calls are always made from a
// single goroutine (see core.injectLoop), so implementations need no locking.
type Injector interface {
	Name() string
	Monitors() []protocol.Monitor
	Caps() protocol.Caps
	// SetMode selects "pen" (pressure-sensitive tablet/Windows Ink) or
	// "mouse" (plain cursor + left/right button) emulation.
	SetMode(mode string)
	Pen(s PenState) error
	// Touch receives the full set of fingers currently down; an empty slice
	// lifts every finger.
	Touch(contacts []TouchContact) error
	Key(keys []string, down bool) error
	// Wheel scrolls; 120 units = one notch. dy > 0 scrolls up.
	Wheel(dx, dy int) error
	Close()
}

// ParseKeys splits a combo such as "ctrl+shift+z" into normalized key names.
// A literal plus key must be written as "plus".
func ParseKeys(combo string) ([]string, error) {
	combo = strings.TrimSpace(strings.ToLower(combo))
	if combo == "" {
		return nil, fmt.Errorf("empty key combo")
	}
	var out []string
	for _, tok := range strings.Split(combo, "+") {
		tok = strings.TrimSpace(tok)
		if tok == "" {
			return nil, fmt.Errorf("invalid key combo %q (write \"plus\" for the + key)", combo)
		}
		if a, ok := keyAliases[tok]; ok {
			tok = a
		}
		if !IsKnownKey(tok) {
			return nil, fmt.Errorf("unknown key %q", tok)
		}
		out = append(out, tok)
	}
	return out, nil
}

var keyAliases = map[string]string{
	"control": "ctrl", "ctl": "ctrl",
	"cmd": "meta", "command": "meta", "win": "meta", "super": "meta", "windows": "meta",
	"option": "alt", "opt": "alt",
	"escape": "esc", "return": "enter", "del": "delete", "ins": "insert",
	"bksp": "backspace", "back": "backspace",
	"pgup": "pageup", "pgdn": "pagedown", "pagedn": "pagedown",
	"spacebar": "space", "minus": "-", "equal": "=", "equals": "=",
	"comma": ",", "period": ".", "dot": ".", "slash": "/", "backslash": "\\",
	"semicolon": ";", "quote": "'", "apostrophe": "'", "grave": "`", "backtick": "`",
	"lbracket": "[", "rbracket": "]", "leftbracket": "[", "rightbracket": "]",
	"arrowleft": "left", "arrowright": "right", "arrowup": "up", "arrowdown": "down",
}

// Modifier keys are pressed first and released last.
var modifierKeys = map[string]bool{"ctrl": true, "shift": true, "alt": true, "meta": true, "altgr": true}

func IsModifier(k string) bool { return modifierKeys[k] }

var namedKeys = map[string]bool{
	"ctrl": true, "shift": true, "alt": true, "meta": true, "altgr": true,
	"space": true, "enter": true, "esc": true, "tab": true, "backspace": true,
	"delete": true, "insert": true, "home": true, "end": true, "pageup": true,
	"pagedown": true, "left": true, "right": true, "up": true, "down": true,
	"capslock": true, "printscreen": true, "menu": true, "plus": true,
	"kp0": true, "kp1": true, "kp2": true, "kp3": true, "kp4": true, "kp5": true,
	"kp6": true, "kp7": true, "kp8": true, "kp9": true, "kpplus": true,
	"kpminus": true, "kpmultiply": true, "kpdivide": true, "kpenter": true,
	"kpdecimal": true,
	"[":         true, "]": true, "-": true, "=": true, ",": true, ".": true, "/": true,
	";": true, "'": true, "\\": true, "`": true,
}

func IsKnownKey(k string) bool {
	if namedKeys[k] {
		return true
	}
	if len(k) == 1 && ((k[0] >= 'a' && k[0] <= 'z') || (k[0] >= '0' && k[0] <= '9')) {
		return true
	}
	if len(k) >= 2 && len(k) <= 3 && k[0] == 'f' {
		n := 0
		for _, c := range k[1:] {
			if c < '0' || c > '9' {
				return false
			}
			n = n*10 + int(c-'0')
		}
		return n >= 1 && n <= 24
	}
	return false
}

// OrderForPress returns modifiers first, then the other keys.
func OrderForPress(keys []string) []string {
	out := make([]string, 0, len(keys))
	for _, k := range keys {
		if IsModifier(k) {
			out = append(out, k)
		}
	}
	for _, k := range keys {
		if !IsModifier(k) {
			out = append(out, k)
		}
	}
	return out
}

// DesktopBounds returns the union of all monitors.
func DesktopBounds(mons []protocol.Monitor) (x, y, w, h int) {
	if len(mons) == 0 {
		return 0, 0, 1920, 1080
	}
	x0, y0 := mons[0].X, mons[0].Y
	x1, y1 := mons[0].X+mons[0].W, mons[0].Y+mons[0].H
	for _, m := range mons[1:] {
		x0 = min(x0, m.X)
		y0 = min(y0, m.Y)
		x1 = max(x1, m.X+m.W)
		y1 = max(y1, m.Y+m.H)
	}
	return x0, y0, x1 - x0, y1 - y0
}

func clamp(v, lo, hi float64) float64 {
	if v < lo {
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}
