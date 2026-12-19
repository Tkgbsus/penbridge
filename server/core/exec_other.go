//go:build !windows

package core

import "os/exec"

func adbCommand(adb string, args ...string) *exec.Cmd { return exec.Command(adb, args...) }
