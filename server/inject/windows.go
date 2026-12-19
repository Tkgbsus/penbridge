//go:build windows

package inject

import (
	"fmt"
	"math"
	"unsafe"

	"golang.org/x/sys/windows"

	"penbridge/protocol"
)

var (
	user32                            = windows.NewLazySystemDLL("user32.dll")
	procCreateSyntheticPointerDevice  = user32.NewProc("CreateSyntheticPointerDevice")
	procDestroySyntheticPointerDevice = user32.NewProc("DestroySyntheticPointerDevice")
	procInjectSyntheticPointerInput   = user32.NewProc("InjectSyntheticPointerInput")
	procSendInput                     = user32.NewProc("SendInput")
	procEnumDisplayMonitors           = user32.NewProc("EnumDisplayMonitors")
	procGetMonitorInfoW               = user32.NewProc("GetMonitorInfoW")
	procGetSystemMetrics              = user32.NewProc("GetSystemMetrics")
	procSetProcessDpiAwarenessContext = user32.NewProc("SetProcessDpiAwarenessContext")
	procSetProcessDPIAware            = user32.NewProc("SetProcessDPIAware")
	procMapVirtualKeyW                = user32.NewProc("MapVirtualKeyW")
	procVkKeyScanW                    = user32.NewProc("VkKeyScanW")
)

// EnableDPIAwareness makes all coordinates physical pixels. Must be called
// before any window/monitor API is used.
func EnableDPIAwareness() {
	if procSetProcessDpiAwarenessContext.Find() == nil {
		r, _, _ := procSetProcessDpiAwarenessContext.Call(dpiAwarenessPerMonitorV2)
		if r != 0 {
			return
		}
	}
	if procSetProcessDPIAware.Find() == nil {
		procSetProcessDPIAware.Call()
	}
}

type windowsInjector struct {
	pen      uintptr // HSYNTHETICPOINTERDEVICE
	touch    uintptr
	penErr   error
	touchErr error
	mode     string
	prev     PenState
	mouseBtn uint32 // mouse button currently held in mouse mode (down flag), 0 if none
	touches  map[int]bool
	touchPos map[int]winPoint
	monitors []protocol.Monitor
	vx, vy   int // virtual screen origin
	vw, vh   int
}

func New(opts Options) (Injector, error) {
	EnableDPIAwareness()
	w := &windowsInjector{mode: "pen", touches: map[int]bool{}, touchPos: map[int]winPoint{}}
	w.refreshMonitors()

	// POINTER_FEEDBACK_DEFAULT is the mode known to work with pressure in
	// drawing apps (Weylus uses it too); "indirect" and "none" are options.
	feedback := uintptr(pointerFeedbackDefault)
	switch opts.Feedback {
	case "indirect":
		feedback = pointerFeedbackIndirect
	case "none":
		feedback = pointerFeedbackNone
	}
	if err := procCreateSyntheticPointerDevice.Find(); err != nil {
		w.penErr = fmt.Errorf("Windows Ink pen injection requires Windows 10 1809 or newer: %w", err)
		w.touchErr = w.penErr
	} else {
		h, _, e := procCreateSyntheticPointerDevice.Call(ptPen, 1, feedback)
		if h == 0 {
			w.penErr = fmt.Errorf("CreateSyntheticPointerDevice(pen): %v", e)
		}
		w.pen = h
		t, _, e := procCreateSyntheticPointerDevice.Call(ptTouch, protocol.MaxTouchPoints, pointerFeedbackDefault)
		if t == 0 {
			w.touchErr = fmt.Errorf("CreateSyntheticPointerDevice(touch): %v", e)
		}
		w.touch = t
	}
	if w.penErr != nil {
		// Fall back to mouse emulation rather than failing completely.
		w.mode = "mouse"
	}
	return w, nil
}

func (w *windowsInjector) Name() string {
	if w.penErr != nil {
		return "windows-mouse (Windows Ink unavailable: " + w.penErr.Error() + ")"
	}
	return "windows-ink"
}

func (w *windowsInjector) Caps() protocol.Caps {
	return protocol.Caps{Pen: w.penErr == nil, Touch: w.touchErr == nil, Tilt: w.penErr == nil, Mouse: true}
}

func (w *windowsInjector) Monitors() []protocol.Monitor {
	w.refreshMonitors()
	return w.monitors
}

// Windows callback slots are never reclaimed by Go. Reuse one callback for
// all connections and pass the result slice through EnumDisplayMonitors' LPARAM.
var collectMonitor = windows.NewCallback(func(hmon, hdc, rect uintptr, mons *[]protocol.Monitor) uintptr {
	var mi winMonitorInfoEx
	mi.CbSize = uint32(unsafe.Sizeof(mi))
	r, _, _ := procGetMonitorInfoW.Call(hmon, uintptr(unsafe.Pointer(&mi)))
	if r != 0 {
		*mons = append(*mons, protocol.Monitor{
			Name:    windows.UTF16ToString(mi.SzDevice[:]),
			X:       int(mi.RcMonitor.Left),
			Y:       int(mi.RcMonitor.Top),
			W:       int(mi.RcMonitor.Right - mi.RcMonitor.Left),
			H:       int(mi.RcMonitor.Bottom - mi.RcMonitor.Top),
			Primary: mi.DwFlags&monitorinfofPrimary != 0,
		})
	}
	return 1
})

func (w *windowsInjector) refreshMonitors() {
	var mons []protocol.Monitor
	procEnumDisplayMonitors.Call(0, 0, collectMonitor, uintptr(unsafe.Pointer(&mons)))
	// Primary monitor first: it is the default target on the tablet.
	for i, m := range mons {
		if m.Primary && i != 0 {
			mons[0], mons[i] = mons[i], mons[0]
			break
		}
	}
	if len(mons) > 0 {
		w.monitors = mons
	}
	w.vx = int(int32(getSystemMetrics(smXVirtualScreen)))
	w.vy = int(int32(getSystemMetrics(smYVirtualScreen)))
	w.vw = int(getSystemMetrics(smCxVirtualScreen))
	w.vh = int(getSystemMetrics(smCyVirtualScreen))
	if w.vw <= 0 || w.vh <= 0 {
		w.vx, w.vy, w.vw, w.vh = DesktopBounds(w.monitors)
	}
}

func getSystemMetrics(i int) uintptr {
	r, _, _ := procGetSystemMetrics.Call(uintptr(i))
	return r
}

func (w *windowsInjector) SetMode(mode string) {
	if mode == "pen" && w.penErr != nil {
		mode = "mouse"
	}
	if mode != w.mode {
		// Release everything in the old mode before switching.
		w.Pen(PenState{})
		w.mode = mode
		w.prev = PenState{}
	}
}

func (w *windowsInjector) Close() {
	w.Pen(PenState{})
	w.Touch(nil)
	if w.pen != 0 {
		procDestroySyntheticPointerDevice.Call(w.pen)
	}
	if w.touch != 0 {
		procDestroySyntheticPointerDevice.Call(w.touch)
	}
}

// ---- Pen (Windows Ink) ----

func (w *windowsInjector) Pen(s PenState) error {
	if w.mode == "mouse" {
		return w.penAsMouse(s)
	}
	p := w.prev
	if !s.InRange {
		s.Contact = false
	}
	if !p.InRange && !s.InRange {
		return nil
	}
	var err error
	inject := func(st PenState, flags uint32, change int32) {
		if e := w.injectPen(st, flags, change); e != nil && err == nil {
			err = e
		}
	}
	switch {
	case !s.InRange: // leaving
		if p.Contact {
			inject(p, pointerFlagInRange|pointerFlagUp, upChange(p))
		}
		// UPDATE without INRANGE = the pen left detection range.
		inject(p, pointerFlagUpdate, pointerChangeNone)
	case !p.InRange: // entering
		inject(PenState{InRange: true, X: s.X, Y: s.Y, Eraser: s.Eraser, Barrel: s.Barrel,
			TiltX: s.TiltX, TiltY: s.TiltY, TiltValid: s.TiltValid}, pointerFlagInRange|pointerFlagUpdate, pointerChangeNone)
		if s.Contact {
			inject(s, pointerFlagInRange|pointerFlagInContact|pointerFlagDown, downChange(s))
		}
	case s.Contact && !p.Contact:
		inject(s, pointerFlagInRange|pointerFlagInContact|pointerFlagDown, downChange(s))
	case !s.Contact && p.Contact:
		inject(s, pointerFlagInRange|pointerFlagUp, upChange(p))
	case s.Contact:
		inject(s, pointerFlagInRange|pointerFlagInContact|pointerFlagUpdate, pointerChangeNone)
	default: // hover
		inject(s, pointerFlagInRange|pointerFlagUpdate, pointerChangeNone)
	}
	w.prev = s
	return err
}

func downChange(s PenState) int32 {
	if s.Barrel {
		return pointerChangeSecondDown
	}
	return pointerChangeFirstDown
}

func upChange(p PenState) int32 {
	if p.Barrel {
		return pointerChangeSecondUp
	}
	return pointerChangeFirstUp
}

func (w *windowsInjector) injectPen(s PenState, flags uint32, change int32) error {
	flags |= pointerFlagPrimary
	if flags&pointerFlagInContact != 0 {
		if s.Barrel {
			flags |= pointerFlagSecondButton
		} else {
			flags |= pointerFlagFirstButton
		}
	}
	var info pointerTypeInfoPen
	info.Type = ptPen
	pi := &info.Pen.PointerInfo
	pi.PointerType = ptPen
	pi.PointerID = 0
	pi.PointerFlags = flags
	x, y := int32(math.Round(s.X)), int32(math.Round(s.Y))
	pi.PtPixelLocation = winPoint{x, y}
	pi.PtPixelLocationRaw = winPoint{x, y}
	pi.ButtonChangeType = change

	pen := &info.Pen
	if s.Barrel {
		pen.PenFlags |= penFlagBarrel
	}
	if s.Eraser {
		pen.PenFlags |= penFlagInverted
		if flags&pointerFlagInContact != 0 {
			pen.PenFlags |= penFlagEraser
		}
	}
	pen.PenMask = penMaskPressure
	if flags&pointerFlagInContact != 0 {
		pr := uint32(math.Round(clamp(s.Pressure, 0, 1) * 1024))
		if pr == 0 {
			pr = 1 // some apps ignore zero-pressure contact
		}
		pen.Pressure = pr
	}
	if s.TiltValid {
		pen.PenMask |= penMaskTiltX | penMaskTiltY
		pen.TiltX = int32(max(-90, min(90, s.TiltX)))
		pen.TiltY = int32(max(-90, min(90, s.TiltY)))
	}
	r, _, e := procInjectSyntheticPointerInput.Call(w.pen, uintptr(unsafe.Pointer(&info)), 1)
	if r == 0 {
		return fmt.Errorf("InjectSyntheticPointerInput: %v", e)
	}
	return nil
}

// ---- Pen as mouse ----

func (w *windowsInjector) penAsMouse(s PenState) error {
	if !s.InRange {
		s.Contact = false
	}
	var flags uint32
	var dx, dy int32
	if s.InRange {
		// Absolute coordinates are normalized 0..65535 over the virtual desktop.
		dx = int32(math.Round((s.X - float64(w.vx)) * 65535 / float64(max(1, w.vw-1))))
		dy = int32(math.Round((s.Y - float64(w.vy)) * 65535 / float64(max(1, w.vh-1))))
		flags |= mouseeventfMove | mouseeventfAbsolute | mouseeventfVirtualDesk
	}
	if s.Contact && w.mouseBtn == 0 {
		if s.Barrel {
			w.mouseBtn = mouseeventfRightDown
		} else {
			w.mouseBtn = mouseeventfLeftDown
		}
		flags |= w.mouseBtn
	} else if !s.Contact && w.mouseBtn != 0 {
		flags |= w.mouseBtn << 1 // *_UP is always DOWN<<1
		w.mouseBtn = 0
	}
	w.prev = s
	if flags == 0 {
		return nil
	}
	in := winMouseInput{Type: inputMouse, Dx: dx, Dy: dy, DwFlags: flags}
	return sendInput(unsafe.Pointer(&in), 1, unsafe.Sizeof(in))
}

func sendInput(p unsafe.Pointer, n int, size uintptr) error {
	r, _, e := procSendInput.Call(uintptr(n), uintptr(p), size)
	if int(r) != n {
		return fmt.Errorf("SendInput: %v", e)
	}
	return nil
}

// ---- Touch ----

func (w *windowsInjector) Touch(contacts []TouchContact) error {
	if w.touch == 0 {
		return nil
	}
	infos := make([]pointerTypeInfoTouch, 0, len(contacts)+len(w.touches))
	seen := map[int]bool{}
	for _, c := range contacts {
		if c.ID < 0 || c.ID >= protocol.MaxTouchPoints || seen[c.ID] {
			continue
		}
		seen[c.ID] = true
		flags := uint32(pointerFlagInRange | pointerFlagInContact)
		if w.touches[c.ID] {
			flags |= pointerFlagUpdate
		} else {
			flags |= pointerFlagDown
		}
		pos := winPoint{int32(math.Round(c.X)), int32(math.Round(c.Y))}
		w.touchPos[c.ID] = pos
		infos = append(infos, touchInfo(c.ID, pos, flags))
	}
	for id := range w.touches {
		if !seen[id] {
			// A lifted finger is reported once more, at its last position.
			infos = append(infos, touchInfo(id, w.touchPos[id], pointerFlagUp))
		}
	}
	w.touches = seen
	if len(infos) == 0 {
		return nil
	}
	infos[0].Touch.PointerInfo.PointerFlags |= pointerFlagPrimary
	r, _, e := procInjectSyntheticPointerInput.Call(w.touch, uintptr(unsafe.Pointer(&infos[0])), uintptr(len(infos)))
	if r == 0 {
		return fmt.Errorf("InjectSyntheticPointerInput(touch): %v", e)
	}
	return nil
}

func touchInfo(id int, pos winPoint, flags uint32) pointerTypeInfoTouch {
	var t pointerTypeInfoTouch
	t.Type = ptTouch
	pi := &t.Touch.PointerInfo
	pi.PointerType = ptTouch
	pi.PointerID = uint32(id)
	pi.PointerFlags = flags
	pi.PtPixelLocation = pos
	pi.PtPixelLocationRaw = pos
	return t
}

// ---- Keyboard & wheel ----

var vkNamed = map[string]uint16{
	"ctrl": 0x11, "shift": 0x10, "alt": 0x12, "meta": 0x5B, "altgr": 0xA5,
	"space": 0x20, "enter": 0x0D, "esc": 0x1B, "tab": 0x09, "backspace": 0x08,
	"delete": 0x2E, "insert": 0x2D, "home": 0x24, "end": 0x23, "pageup": 0x21,
	"pagedown": 0x22, "left": 0x25, "up": 0x26, "right": 0x27, "down": 0x28,
	"capslock": 0x14, "printscreen": 0x2C, "menu": 0x5D,
	"kp0": 0x60, "kp1": 0x61, "kp2": 0x62, "kp3": 0x63, "kp4": 0x64, "kp5": 0x65,
	"kp6": 0x66, "kp7": 0x67, "kp8": 0x68, "kp9": 0x69, "kpmultiply": 0x6A,
	"kpplus": 0x6B, "kpminus": 0x6D, "kpdecimal": 0x6E, "kpdivide": 0x6F,
	"kpenter": 0x0D,
}

// US-layout fallbacks for punctuation when VkKeyScan cannot type the
// character on the active layout.
var vkPunctUS = map[string]uint16{
	"[": 0xDB, "]": 0xDD, "-": 0xBD, "=": 0xBB, ",": 0xBC, ".": 0xBE, "/": 0xBF,
	";": 0xBA, "'": 0xDE, "\\": 0xDC, "`": 0xC0,
}

var extendedVK = map[uint16]bool{
	0x2E: true, 0x2D: true, 0x24: true, 0x23: true, 0x21: true, 0x22: true,
	0x25: true, 0x26: true, 0x27: true, 0x28: true, 0x5B: true, 0x5D: true,
	0x6F: true, 0xA5: true, 0x2C: true,
}

// resolveVK maps a key name to a virtual key plus the modifiers needed to type
// it on the active keyboard layout (e.g. "[" needs AltGr on an Italian layout).
func resolveVK(k string) (vk uint16, extraMods []uint16, extended bool, err error) {
	if v, ok := vkNamed[k]; ok {
		return v, nil, extendedVK[v] || k == "kpenter", nil
	}
	if len(k) == 1 && k[0] >= 'a' && k[0] <= 'z' {
		return uint16('A' + k[0] - 'a'), nil, false, nil
	}
	if len(k) == 1 && k[0] >= '0' && k[0] <= '9' {
		return uint16(k[0]), nil, false, nil
	}
	if k[0] == 'f' && len(k) > 1 {
		n := 0
		fmt.Sscanf(k[1:], "%d", &n)
		if n >= 1 && n <= 24 {
			return uint16(0x70 + n - 1), nil, false, nil
		}
	}
	ch := k
	if k == "plus" {
		ch = "+"
	}
	if len(ch) == 1 {
		r, _, _ := procVkKeyScanW.Call(uintptr(ch[0]))
		res := int16(r)
		if res != -1 {
			vk := uint16(res & 0xFF)
			state := (res >> 8) & 0xFF
			if state&1 != 0 {
				extraMods = append(extraMods, 0x10)
			}
			if state&2 != 0 {
				extraMods = append(extraMods, 0x11)
			}
			if state&4 != 0 {
				extraMods = append(extraMods, 0x12)
			}
			return vk, extraMods, false, nil
		}
		if v, ok := vkPunctUS[ch]; ok {
			return v, nil, false, nil
		}
	}
	return 0, nil, false, fmt.Errorf("cannot map key %q", k)
}

func keyInput(vk uint16, up, extended bool) winKeybdInput {
	scan, _, _ := procMapVirtualKeyW.Call(uintptr(vk), mapvkVkToVsc)
	in := winKeybdInput{Type: inputKeyboard, WVk: vk, WScan: uint16(scan)}
	if up {
		in.DwFlags |= keyeventfKeyUp
	}
	if extended {
		in.DwFlags |= keyeventfExtendedKey
	}
	return in
}

func (w *windowsInjector) Key(keys []string, down bool) error {
	type kk struct {
		vk       uint16
		extended bool
	}
	var seq []kk
	added := map[uint16]bool{}
	for _, k := range OrderForPress(keys) {
		vk, mods, ext, err := resolveVK(k)
		if err != nil {
			return err
		}
		for _, m := range mods {
			if !added[m] {
				added[m] = true
				seq = append(seq, kk{m, false})
			}
		}
		if !added[vk] {
			added[vk] = true
			seq = append(seq, kk{vk, ext})
		}
	}
	inputs := make([]winKeybdInput, 0, len(seq))
	if down {
		for _, k := range seq {
			inputs = append(inputs, keyInput(k.vk, false, k.extended))
		}
	} else {
		for i := len(seq) - 1; i >= 0; i-- {
			inputs = append(inputs, keyInput(seq[i].vk, true, seq[i].extended))
		}
	}
	if len(inputs) == 0 {
		return nil
	}
	return sendInput(unsafe.Pointer(&inputs[0]), len(inputs), unsafe.Sizeof(inputs[0]))
}

func (w *windowsInjector) Wheel(dx, dy int) error {
	var inputs []winMouseInput
	if dy != 0 {
		inputs = append(inputs, winMouseInput{Type: inputMouse, MouseData: uint32(int32(dy)), DwFlags: mouseeventfWheel})
	}
	if dx != 0 {
		inputs = append(inputs, winMouseInput{Type: inputMouse, MouseData: uint32(int32(dx)), DwFlags: mouseeventfHWheel})
	}
	if len(inputs) == 0 {
		return nil
	}
	return sendInput(unsafe.Pointer(&inputs[0]), len(inputs), unsafe.Sizeof(inputs[0]))
}
