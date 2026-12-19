package core

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"time"
)

// FindADB looks for the adb tool: next to this program, in PATH, then in the
// usual Android SDK locations.
func FindADB() string {
	name := "adb"
	if runtime.GOOS == "windows" {
		name = "adb.exe"
	}
	var candidates []string
	if exe, err := os.Executable(); err == nil {
		dir := filepath.Dir(exe)
		candidates = append(candidates, filepath.Join(dir, name), filepath.Join(dir, "platform-tools", name))
	}
	if p, err := exec.LookPath(name); err == nil {
		candidates = append(candidates, p)
	}
	home, _ := os.UserHomeDir()
	switch runtime.GOOS {
	case "windows":
		if la := os.Getenv("LOCALAPPDATA"); la != "" {
			candidates = append(candidates, filepath.Join(la, "Android", "Sdk", "platform-tools", name))
		}
		candidates = append(candidates, `C:\platform-tools\`+name, `C:\adb\`+name)
	case "darwin":
		candidates = append(candidates, filepath.Join(home, "Library", "Android", "sdk", "platform-tools", name))
	default:
		candidates = append(candidates, filepath.Join(home, "Android", "Sdk", "platform-tools", name))
	}
	if sdk := os.Getenv("ANDROID_HOME"); sdk != "" {
		candidates = append(candidates, filepath.Join(sdk, "platform-tools", name))
	}
	for _, c := range candidates {
		if st, err := os.Stat(c); err == nil && !st.IsDir() {
			return c
		}
	}
	return ""
}

// ParseADBDevices returns the serials of devices in the "device" state.
func ParseADBDevices(out string) []string {
	var serials []string
	for _, line := range strings.Split(out, "\n") {
		f := strings.Fields(line)
		if len(f) >= 2 && f[1] == "device" && !strings.HasPrefix(line, "List of") {
			serials = append(serials, f[0])
		}
	}
	return serials
}

// RunADBReverse keeps "adb reverse tcp:PORT tcp:PORT" active for every
// connected device, so the tablet can reach the PC over the USB cable at
// 127.0.0.1 (lowest and most stable latency).
func (s *Server) RunADBReverse(adb string) {
	configured := map[string]bool{}
	unauthorizedWarned := map[string]bool{}
	for !s.closed.Load() {
		out, err := adbCommand(adb, "devices").Output()
		if err == nil {
			present := map[string]bool{}
			for _, line := range strings.Split(string(out), "\n") {
				f := strings.Fields(line)
				if len(f) >= 2 && f[1] == "unauthorized" && !unauthorizedWarned[f[0]] {
					unauthorizedWarned[f[0]] = true
					s.log.Printf("USB: il tablet %s chiede l'autorizzazione al debug USB: conferma sul tablet.", f[0])
				}
			}
			for _, serial := range ParseADBDevices(string(out)) {
				present[serial] = true
				if configured[serial] {
					continue
				}
				spec := fmt.Sprintf("tcp:%d", s.cfg.Port)
				if b, err := adbCommand(adb, "-s", serial, "reverse", spec, spec).CombinedOutput(); err != nil {
					s.log.Printf("USB: adb reverse non riuscito su %s: %v %s", serial, err, strings.TrimSpace(string(b)))
				} else {
					configured[serial] = true
					s.log.Printf("USB pronto: sul tablet scegli \"USB (cavo)\" — dispositivo %s", serial)
				}
			}
			for serial := range configured {
				if !present[serial] {
					delete(configured, serial)
				}
			}
		}
		time.Sleep(3 * time.Second)
	}
}
