//go:build windows

package main

import (
	"golang.org/x/sys/windows"
)

var (
	kernel32                  = windows.NewLazySystemDLL("kernel32.dll")
	procSetConsoleOutputCP    = kernel32.NewProc("SetConsoleOutputCP")
	procGetConsoleProcessList = kernel32.NewProc("GetConsoleProcessList")
	procSetConsoleTitleW      = kernel32.NewProc("SetConsoleTitleW")
	procSetPriorityClass      = kernel32.NewProc("SetPriorityClass")
	procGetCurrentProcess     = kernel32.NewProc("GetCurrentProcess")
)

func setupConsole() {
	procSetConsoleOutputCP.Call(65001) // UTF-8 for accented messages
	if t, err := windows.UTF16PtrFromString("PenBridge"); err == nil {
		procSetConsoleTitleW.Call(uintptr(unsafePointer(t)))
	}
	// Above-normal priority keeps pen injection smooth while the drawing
	// app is busy rendering.
	h, _, _ := procGetCurrentProcess.Call()
	procSetPriorityClass.Call(h, 0x00008000) // ABOVE_NORMAL_PRIORITY_CLASS
}

// startedFromExplorer: when double-clicked, the console belongs only to us.
func startedFromExplorer() bool {
	var pids [4]uint32
	n, _, _ := procGetConsoleProcessList.Call(uintptr(unsafePointer(&pids[0])), 4)
	return n == 1
}
