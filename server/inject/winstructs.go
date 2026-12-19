package inject

// Win32 pointer-injection structures. They are declared without a build tag so
// that their memory layout can be unit-tested on any 64-bit platform (see
// winstructs_test.go); only windows.go actually uses them.

type winPoint struct{ X, Y int32 }

type winRect struct{ Left, Top, Right, Bottom int32 }

// POINTER_INFO (winuser.h), 96 bytes on 64-bit Windows.
type pointerInfo struct {
	PointerType           uint32
	PointerID             uint32
	FrameID               uint32
	PointerFlags          uint32
	SourceDevice          uintptr
	HwndTarget            uintptr
	PtPixelLocation       winPoint
	PtHimetricLocation    winPoint
	PtPixelLocationRaw    winPoint
	PtHimetricLocationRaw winPoint
	DwTime                uint32
	HistoryCount          uint32
	InputData             int32
	DwKeyStates           uint32
	PerformanceCount      uint64
	ButtonChangeType      int32
	_                     uint32
}

// POINTER_PEN_INFO, 120 bytes.
type pointerPenInfo struct {
	PointerInfo pointerInfo
	PenFlags    uint32
	PenMask     uint32
	Pressure    uint32
	Rotation    uint32
	TiltX       int32
	TiltY       int32
}

// POINTER_TOUCH_INFO, 144 bytes.
type pointerTouchInfo struct {
	PointerInfo  pointerInfo
	TouchFlags   uint32
	TouchMask    uint32
	RcContact    winRect
	RcContactRaw winRect
	Orientation  uint32
	Pressure     uint32
}

// POINTER_TYPE_INFO holding a pen: type + union(144 bytes) = 152 bytes.
type pointerTypeInfoPen struct {
	Type uint32
	_    uint32
	Pen  pointerPenInfo
	_    [24]byte
}

// POINTER_TYPE_INFO holding a touch contact.
type pointerTypeInfoTouch struct {
	Type  uint32
	_     uint32
	Touch pointerTouchInfo
}

// MOUSEINPUT / KEYBDINPUT wrapped in INPUT (40 bytes on 64-bit).
type winMouseInput struct {
	Type      uint32
	_         uint32
	Dx        int32
	Dy        int32
	MouseData uint32
	DwFlags   uint32
	Time      uint32
	_         uint32
	ExtraInfo uintptr
}

type winKeybdInput struct {
	Type      uint32
	_         uint32
	WVk       uint16
	WScan     uint16
	DwFlags   uint32
	Time      uint32
	_         uint32
	ExtraInfo uintptr
	_         [8]byte
}

type winMonitorInfoEx struct {
	CbSize    uint32
	RcMonitor winRect
	RcWork    winRect
	DwFlags   uint32
	SzDevice  [32]uint16
}

const (
	ptPointer = 1
	ptTouch   = 2
	ptPen     = 3
	ptMouse   = 4

	pointerFlagNone          = 0x00000000
	pointerFlagNew           = 0x00000001
	pointerFlagInRange       = 0x00000002
	pointerFlagInContact     = 0x00000004
	pointerFlagFirstButton   = 0x00000010
	pointerFlagSecondButton  = 0x00000020
	pointerFlagThirdButton   = 0x00000040
	pointerFlagPrimary       = 0x00002000
	pointerFlagConfidence    = 0x00004000
	pointerFlagCanceled      = 0x00008000
	pointerFlagDown          = 0x00010000
	pointerFlagUpdate        = 0x00020000
	pointerFlagUp            = 0x00040000
	pointerChangeNone        = 0
	pointerChangeFirstDown   = 1
	pointerChangeFirstUp     = 2
	pointerChangeSecondDown  = 3
	pointerChangeSecondUp    = 4
	penFlagNone              = 0x0
	penFlagBarrel            = 0x1
	penFlagInverted          = 0x2
	penFlagEraser            = 0x4
	penMaskNone              = 0x0
	penMaskPressure          = 0x1
	penMaskRotation          = 0x2
	penMaskTiltX             = 0x4
	penMaskTiltY             = 0x8
	pointerFeedbackDefault   = 1
	pointerFeedbackIndirect  = 2
	pointerFeedbackNone      = 3
	inputMouse               = 0
	inputKeyboard            = 1
	mouseeventfMove          = 0x0001
	mouseeventfLeftDown      = 0x0002
	mouseeventfLeftUp        = 0x0004
	mouseeventfRightDown     = 0x0008
	mouseeventfRightUp       = 0x0010
	mouseeventfMiddleDown    = 0x0020
	mouseeventfMiddleUp      = 0x0040
	mouseeventfWheel         = 0x0800
	mouseeventfHWheel        = 0x1000
	mouseeventfVirtualDesk   = 0x4000
	mouseeventfAbsolute      = 0x8000
	keyeventfExtendedKey     = 0x0001
	keyeventfKeyUp           = 0x0002
	keyeventfScancode        = 0x0008
	smXVirtualScreen         = 76
	smYVirtualScreen         = 77
	smCxVirtualScreen        = 78
	smCyVirtualScreen        = 79
	monitorinfofPrimary      = 1
	mapvkVkToVsc             = 0
	dpiAwarenessPerMonitorV2 = ^uintptr(3) // (DPI_AWARENESS_CONTEXT)-4
)
