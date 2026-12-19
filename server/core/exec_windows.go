//go:build windows

package core

import (
	"os/exec"
	"syscall"
)

// adbCommand runs adb without flashing a console window.
func adbCommand(adb string, args ...string) *exec.Cmd {
	c := exec.Command(adb, args...)
	c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: 0x08000000} // CREATE_NO_WINDOW
	return c
}
