//go:build linux

package inject

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"math"
	"os"
	"os/exec"
	"regexp"
	"strconv"
	"strings"
	"unsafe"

	"golang.org/x/sys/unix"

	"penbridge/protocol"
)

// Linux backend: virtual devices created through /dev/uinput, like a real
// Wacom tablet. Works on X11 and Wayland (libinput sees a real tablet).

const (
	evSyn = 0x00
	evKey = 0x01
	evRel = 0x02
	evAbs = 0x03

	synReport = 0

	btnLeft          = 0x110
	btnRight         = 0x111
	btnMiddle        = 0x112
	btnToolPen       = 0x140
	btnToolRubber    = 0x141
	btnToolFinger    = 0x145
	btnTouch         = 0x14a
	btnStylus        = 0x14b
	btnStylus2       = 0x14c
	btnToolDoubletap = 0x14d
	btnToolTripletap = 0x14e
	btnToolQuadtap   = 0x14f

	absX           = 0x00
	absY           = 0x01
	absPressure    = 0x18
	absTiltX       = 0x1a
	absTiltY       = 0x1b
	absMtSlot      = 0x2f
	absMtPositionX = 0x35
	absMtPositionY = 0x36
	absMtTracking  = 0x39

	relHWheel      = 0x06
	relWheel       = 0x08
	relWheelHiRes  = 0x0b
	relHWheelHiRes = 0x0c

	inputPropPointer = 0x00
	inputPropDirect  = 0x01

	busVirtual = 0x06

	uiSetEvBit   = 0x40045564
	uiSetKeyBit  = 0x40045565
	uiSetRelBit  = 0x40045566
	uiSetAbsBit  = 0x40045567
	uiSetPropBit = 0x4004556e
	uiDevSetup   = 0x405c5503
	uiAbsSetup   = 0x401c5504
	uiDevCreate  = 0x5501
	uiDevDestroy = 0x5502

	absMax      = 65535
	pressureMax = 4095
)

type uinputSetup struct {
	Bustype, Vendor, Product, Version uint16
	Name                              [80]byte
	FFEffectsMax                      uint32
}

type uinputAbsSetup struct {
	Code    uint16
	_       uint16
	Value   int32
	Minimum int32
	Maximum int32
	Fuzz    int32
	Flat    int32
	Res     int32
}

type uinputDev struct {
	f   *os.File
	buf bytes.Buffer
}

func ioctl(fd uintptr, req uintptr, arg uintptr) error {
	_, _, e := unix.Syscall(unix.SYS_IOCTL, fd, req, arg)
	if e != 0 {
		return e
	}
	return nil
}

type devSpec struct {
	name    string
	product uint16
	props   []int
	keys    []int
	rels    []int
	abs     []uinputAbsSetup
}

func createDevice(spec devSpec) (*uinputDev, error) {
	f, err := os.OpenFile("/dev/uinput", os.O_WRONLY|unix.O_NONBLOCK, 0)
	if err != nil {
		return nil, fmt.Errorf("cannot open /dev/uinput (%w). Run: sudo modprobe uinput && sudo setfacl -m u:$USER:rw /dev/uinput  — or see README for a permanent udev rule", err)
	}
	fd := f.Fd()
	must := func(err error) error {
		if err != nil {
			f.Close()
		}
		return err
	}
	if err := must(ioctl(fd, uiSetEvBit, evSyn)); err != nil {
		return nil, err
	}
	for _, p := range spec.props {
		if err := must(ioctl(fd, uiSetPropBit, uintptr(p))); err != nil {
			return nil, err
		}
	}
	if len(spec.keys) > 0 {
		if err := must(ioctl(fd, uiSetEvBit, evKey)); err != nil {
			return nil, err
		}
		for _, k := range spec.keys {
			if err := must(ioctl(fd, uiSetKeyBit, uintptr(k))); err != nil {
				return nil, err
			}
		}
	}
	if len(spec.rels) > 0 {
		if err := must(ioctl(fd, uiSetEvBit, evRel)); err != nil {
			return nil, err
		}
		for _, r := range spec.rels {
			if err := must(ioctl(fd, uiSetRelBit, uintptr(r))); err != nil {
				return nil, err
			}
		}
	}
	if len(spec.abs) > 0 {
		if err := must(ioctl(fd, uiSetEvBit, evAbs)); err != nil {
			return nil, err
		}
		for i := range spec.abs {
			a := spec.abs[i]
			if err := must(ioctl(fd, uiSetAbsBit, uintptr(a.Code))); err != nil {
				return nil, err
			}
			if err := must(ioctl(fd, uiAbsSetup, uintptr(unsafe.Pointer(&a)))); err != nil {
				return nil, err
			}
		}
	}
	var setup uinputSetup
	setup.Bustype = busVirtual
	setup.Vendor = 0x1209 // pid.codes open-source vendor id
	setup.Product = spec.product
	setup.Version = 1
	copy(setup.Name[:79], spec.name)
	if err := must(ioctl(fd, uiDevSetup, uintptr(unsafe.Pointer(&setup)))); err != nil {
		return nil, err
	}
	if err := must(ioctl(fd, uiDevCreate, 0)); err != nil {
		return nil, err
	}
	return &uinputDev{f: f}, nil
}

// emit queues one event; flush writes all queued events in one syscall.
func (d *uinputDev) emit(typ, code uint16, value int32) {
	var ev [24]byte // struct input_event on 64-bit: timeval(16) type code value
	binary.LittleEndian.PutUint16(ev[16:], typ)
	binary.LittleEndian.PutUint16(ev[18:], code)
	binary.LittleEndian.PutUint32(ev[20:], uint32(value))
	d.buf.Write(ev[:])
}

func (d *uinputDev) sync() error {
	d.emit(evSyn, synReport, 0)
	_, err := d.f.Write(d.buf.Bytes())
	d.buf.Reset()
	return err
}

func (d *uinputDev) close() {
	ioctl(d.f.Fd(), uiDevDestroy, 0)
	d.f.Close()
}

type linuxInjector struct {
	pen      *uinputDev
	mouse    *uinputDev // absolute pointer + wheel (mouse mode)
	touch    *uinputDev
	keyboard *uinputDev
	mode     string
	prev     PenState
	mouseBtn int
	slots    map[int]int // contact id -> slot
	monitors []protocol.Monitor
	dx, dy   int // desktop origin and size
	dw, dh   int
}

func abs(code uint16, min, max, res int32) uinputAbsSetup {
	return uinputAbsSetup{Code: code, Minimum: min, Maximum: max, Res: res}
}

func New(opts Options) (Injector, error) {
	l := &linuxInjector{mode: "pen", slots: map[int]int{}}
	l.monitors = detectMonitors()
	l.dx, l.dy, l.dw, l.dh = DesktopBounds(l.monitors)
	var err error
	l.pen, err = createDevice(devSpec{
		name:    "PenBridge Pen",
		product: 0x0001,
		keys:    []int{btnToolPen, btnToolRubber, btnTouch, btnStylus, btnStylus2},
		abs: []uinputAbsSetup{
			abs(absX, 0, absMax, 100),
			abs(absY, 0, absMax, 100),
			abs(absPressure, 0, pressureMax, 0),
			abs(absTiltX, -90, 90, 57), // resolution in units/radian
			abs(absTiltY, -90, 90, 57),
		},
	})
	if err != nil {
		return nil, err
	}
	l.mouse, err = createDevice(devSpec{
		name:    "PenBridge Pointer",
		product: 0x0002,
		props:   []int{inputPropPointer},
		keys:    []int{btnLeft, btnRight, btnMiddle},
		rels:    []int{relWheel, relHWheel, relWheelHiRes, relHWheelHiRes},
		abs:     []uinputAbsSetup{abs(absX, 0, absMax, 0), abs(absY, 0, absMax, 0)},
	})
	if err != nil {
		l.Close()
		return nil, err
	}
	l.touch, err = createDevice(devSpec{
		name:    "PenBridge Touch",
		product: 0x0003,
		props:   []int{inputPropDirect},
		keys:    []int{btnTouch, btnToolFinger, btnToolDoubletap, btnToolTripletap, btnToolQuadtap},
		abs: []uinputAbsSetup{
			abs(absX, 0, absMax, 100), abs(absY, 0, absMax, 100),
			abs(absMtSlot, 0, protocol.MaxTouchPoints-1, 0),
			abs(absMtTracking, 0, 65535, 0),
			abs(absMtPositionX, 0, absMax, 100), abs(absMtPositionY, 0, absMax, 100),
		},
	})
	if err != nil {
		l.Close()
		return nil, err
	}
	keys := make([]int, 0, 256)
	for k := 1; k < 249; k++ {
		keys = append(keys, k)
	}
	l.keyboard, err = createDevice(devSpec{name: "PenBridge Keyboard", product: 0x0004, keys: keys})
	if err != nil {
		l.Close()
		return nil, err
	}
	return l, nil
}

func (l *linuxInjector) Name() string { return "linux-uinput" }

func (l *linuxInjector) Caps() protocol.Caps {
	return protocol.Caps{Pen: true, Touch: true, Tilt: true, Mouse: true}
}

func (l *linuxInjector) Monitors() []protocol.Monitor {
	if m := detectMonitors(); len(m) > 0 {
		l.monitors = m
		l.dx, l.dy, l.dw, l.dh = DesktopBounds(m)
	}
	return l.monitors
}

func (l *linuxInjector) SetMode(mode string) {
	if mode != l.mode {
		l.Pen(PenState{})
		l.mode = mode
		l.prev = PenState{}
	}
}

func (l *linuxInjector) Close() {
	for _, d := range []*uinputDev{l.pen, l.mouse, l.touch, l.keyboard} {
		if d != nil {
			d.close()
		}
	}
}

func (l *linuxInjector) toAbs(x, y float64) (int32, int32) {
	ax := (x - float64(l.dx)) / float64(max(1, l.dw-1)) * absMax
	ay := (y - float64(l.dy)) / float64(max(1, l.dh-1)) * absMax
	return int32(math.Round(clamp(ax, 0, absMax))), int32(math.Round(clamp(ay, 0, absMax)))
}

func b2i(b bool) int32 {
	if b {
		return 1
	}
	return 0
}

func (l *linuxInjector) Pen(s PenState) error {
	if l.mode == "mouse" {
		return l.penAsMouse(s)
	}
	p := l.prev
	if !s.InRange {
		s.Contact = false
	}
	if !p.InRange && !s.InRange {
		return nil
	}
	d := l.pen
	tool := func(st PenState) uint16 {
		if st.Eraser {
			return btnToolRubber
		}
		return btnToolPen
	}
	if !s.InRange {
		if p.Contact {
			d.emit(evKey, btnTouch, 0)
		}
		d.emit(evAbs, absPressure, 0)
		d.emit(evKey, btnStylus, 0)
		d.emit(evKey, btnStylus2, 0)
		d.emit(evKey, tool(p), 0)
		l.prev = PenState{}
		return d.sync()
	}
	if p.InRange && tool(p) != tool(s) {
		// Tool switched (pen <-> eraser) while in range: leave with the old tool first.
		if p.Contact {
			d.emit(evKey, btnTouch, 0)
		}
		d.emit(evAbs, absPressure, 0)
		d.emit(evKey, tool(p), 0)
		if err := d.sync(); err != nil {
			return err
		}
		p = PenState{}
	}
	x, y := l.toAbs(s.X, s.Y)
	d.emit(evAbs, absX, x)
	d.emit(evAbs, absY, y)
	if s.TiltValid {
		d.emit(evAbs, absTiltX, int32(max(-90, min(90, s.TiltX))))
		d.emit(evAbs, absTiltY, int32(max(-90, min(90, s.TiltY))))
	}
	pr := int32(0)
	if s.Contact {
		pr = int32(math.Round(clamp(s.Pressure, 0, 1) * pressureMax))
		if pr == 0 {
			pr = 1
		}
	}
	d.emit(evAbs, absPressure, pr)
	if !p.InRange {
		d.emit(evKey, tool(s), 1)
	}
	if s.Barrel != p.Barrel {
		d.emit(evKey, btnStylus, b2i(s.Barrel))
	}
	if s.Secondary != p.Secondary {
		d.emit(evKey, btnStylus2, b2i(s.Secondary))
	}
	if s.Contact != p.Contact {
		d.emit(evKey, btnTouch, b2i(s.Contact))
	}
	l.prev = s
	return d.sync()
}

func (l *linuxInjector) penAsMouse(s PenState) error {
	if !s.InRange {
		s.Contact = false
	}
	d := l.mouse
	if s.InRange {
		x, y := l.toAbs(s.X, s.Y)
		d.emit(evAbs, absX, x)
		d.emit(evAbs, absY, y)
	}
	if s.Contact && l.mouseBtn == 0 {
		l.mouseBtn = btnLeft
		if s.Barrel {
			l.mouseBtn = btnRight
		}
		d.emit(evKey, uint16(l.mouseBtn), 1)
	} else if !s.Contact && l.mouseBtn != 0 {
		d.emit(evKey, uint16(l.mouseBtn), 0)
		l.mouseBtn = 0
	}
	l.prev = s
	return d.sync()
}

func (l *linuxInjector) Touch(contacts []TouchContact) error {
	d := l.touch
	seen := map[int]bool{}
	for _, c := range contacts {
		if c.ID < 0 || c.ID >= protocol.MaxTouchPoints || seen[c.ID] {
			continue
		}
		seen[c.ID] = true
		d.emit(evAbs, absMtSlot, int32(c.ID))
		if _, ok := l.slots[c.ID]; !ok {
			l.slots[c.ID] = c.ID
			d.emit(evAbs, absMtTracking, int32(nextTrackingID()))
		}
		x, y := l.toAbs(c.X, c.Y)
		d.emit(evAbs, absMtPositionX, x)
		d.emit(evAbs, absMtPositionY, y)
	}
	for id := range l.slots {
		if !seen[id] {
			d.emit(evAbs, absMtSlot, int32(id))
			d.emit(evAbs, absMtTracking, -1)
			delete(l.slots, id)
		}
	}
	n := len(l.slots)
	d.emit(evKey, btnTouch, b2i(n > 0))
	d.emit(evKey, btnToolFinger, b2i(n == 1))
	d.emit(evKey, btnToolDoubletap, b2i(n == 2))
	d.emit(evKey, btnToolTripletap, b2i(n == 3))
	d.emit(evKey, btnToolQuadtap, b2i(n >= 4))
	if len(contacts) > 0 {
		x, y := l.toAbs(contacts[0].X, contacts[0].Y)
		d.emit(evAbs, absX, x)
		d.emit(evAbs, absY, y)
	}
	return d.sync()
}

var trackingID int

func nextTrackingID() int {
	trackingID = (trackingID + 1) % 65535
	return trackingID
}

var linuxKeys = map[string]uint16{
	"esc": 1, "1": 2, "2": 3, "3": 4, "4": 5, "5": 6, "6": 7, "7": 8, "8": 9, "9": 10, "0": 11,
	"-": 12, "=": 13, "backspace": 14, "tab": 15, "q": 16, "w": 17, "e": 18, "r": 19, "t": 20,
	"y": 21, "u": 22, "i": 23, "o": 24, "p": 25, "[": 26, "]": 27, "enter": 28, "ctrl": 29,
	"a": 30, "s": 31, "d": 32, "f": 33, "g": 34, "h": 35, "j": 36, "k": 37, "l": 38, ";": 39,
	"'": 40, "`": 41, "shift": 42, "\\": 43, "z": 44, "x": 45, "c": 46, "v": 47, "b": 48,
	"n": 49, "m": 50, ",": 51, ".": 52, "/": 53, "kpmultiply": 55, "alt": 56, "space": 57,
	"capslock": 58, "kp7": 71, "kp8": 72, "kp9": 73, "kpminus": 74, "kp4": 75, "kp5": 76,
	"kp6": 77, "kpplus": 78, "kp1": 79, "kp2": 80, "kp3": 81, "kp0": 82, "kpdecimal": 83,
	"kpenter": 96, "kpdivide": 98, "printscreen": 99, "altgr": 100, "home": 102, "up": 103,
	"pageup": 104, "left": 105, "right": 106, "end": 107, "down": 108, "pagedown": 109,
	"insert": 110, "delete": 111, "meta": 125, "menu": 127,
}

func linuxKeyCodes(k string) ([]uint16, error) {
	if k == "plus" {
		return []uint16{42, 13}, nil // shift + =
	}
	if c, ok := linuxKeys[k]; ok {
		return []uint16{c}, nil
	}
	if k[0] == 'f' && len(k) > 1 {
		n, err := strconv.Atoi(k[1:])
		if err == nil {
			switch {
			case n >= 1 && n <= 10:
				return []uint16{uint16(58 + n)}, nil
			case n == 11:
				return []uint16{87}, nil
			case n == 12:
				return []uint16{88}, nil
			case n >= 13 && n <= 24:
				return []uint16{uint16(183 + n - 13)}, nil
			}
		}
	}
	return nil, fmt.Errorf("cannot map key %q", k)
}

func (l *linuxInjector) Key(keys []string, down bool) error {
	var seq []uint16
	added := map[uint16]bool{}
	for _, k := range OrderForPress(keys) {
		codes, err := linuxKeyCodes(k)
		if err != nil {
			return err
		}
		for _, c := range codes {
			if !added[c] {
				added[c] = true
				seq = append(seq, c)
			}
		}
	}
	d := l.keyboard
	if down {
		for _, c := range seq {
			d.emit(evKey, c, 1)
			if err := d.sync(); err != nil {
				return err
			}
		}
	} else {
		for i := len(seq) - 1; i >= 0; i-- {
			d.emit(evKey, seq[i], 0)
			if err := d.sync(); err != nil {
				return err
			}
		}
	}
	return nil
}

func (l *linuxInjector) Wheel(dx, dy int) error {
	d := l.mouse
	if dy != 0 {
		d.emit(evRel, relWheelHiRes, int32(dy))
		if n := dy / 120; n != 0 {
			d.emit(evRel, relWheel, int32(n))
		}
	}
	if dx != 0 {
		d.emit(evRel, relHWheelHiRes, int32(dx))
		if n := dx / 120; n != 0 {
			d.emit(evRel, relHWheel, int32(n))
		}
	}
	return d.sync()
}

var xrandrMonitorRe = regexp.MustCompile(`^\s*\d+:\s+\+?(\*?)\S*\s+(\d+)/\d+x(\d+)/\d+\+(-?\d+)\+(-?\d+)\s+(\S+)`)

// ParseXrandrMonitors parses `xrandr --listmonitors` output.
func ParseXrandrMonitors(out string) []protocol.Monitor {
	var mons []protocol.Monitor
	for _, line := range strings.Split(out, "\n") {
		m := xrandrMonitorRe.FindStringSubmatch(line)
		if m == nil {
			continue
		}
		w, _ := strconv.Atoi(m[2])
		h, _ := strconv.Atoi(m[3])
		x, _ := strconv.Atoi(m[4])
		y, _ := strconv.Atoi(m[5])
		mons = append(mons, protocol.Monitor{Name: m[6], X: x, Y: y, W: w, H: h, Primary: m[1] == "*"})
	}
	for i, m := range mons {
		if m.Primary && i != 0 {
			mons[0], mons[i] = mons[i], mons[0]
		}
	}
	return mons
}

func detectMonitors() []protocol.Monitor {
	if out, err := exec.Command("xrandr", "--listmonitors").Output(); err == nil {
		if m := ParseXrandrMonitors(string(out)); len(m) > 0 {
			return m
		}
	}
	return []protocol.Monitor{{Name: "Desktop", X: 0, Y: 0, W: 1920, H: 1080, Primary: true}}
}
