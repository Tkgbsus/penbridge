package core

import (
	"encoding/json"
	"io"
	"log"
	"net"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"testing/synctest"
	"time"

	"penbridge/inject"
	"penbridge/protocol"
)

func freePort(t *testing.T) int {
	l, err := net.Listen("tcp", ":0")
	if err != nil {
		t.Fatal(err)
	}
	p := l.Addr().(*net.TCPAddr).Port
	l.Close()
	return p
}

func startTestServer(t *testing.T, requirePIN bool) (*Server, *inject.DryRun, *Store, int) {
	store, err := OpenStore(filepath.Join(t.TempDir(), "s.json"))
	if err != nil {
		t.Fatal(err)
	}
	dr := inject.NewDryRun(nil)
	port := freePort(t)
	srv := New(Config{Port: port, Name: "TEST", RequirePIN: requirePIN}, dr, store, log.New(io.Discard, "", 0))
	if err := srv.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(srv.Close)
	return srv, dr, store, port
}

func dialHello(t *testing.T, addr string, h protocol.Hello) (net.Conn, byte, []byte) {
	c, err := net.Dial("tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	b, _ := json.Marshal(h)
	if err := protocol.WriteFrame(c, protocol.MsgHello, b); err != nil {
		t.Fatal(err)
	}
	c.SetReadDeadline(time.Now().Add(3 * time.Second))
	typ, payload, err := protocol.ReadFrame(c)
	if err != nil {
		t.Fatal(err)
	}
	return c, typ, payload
}

func waitFor(t *testing.T, what string, cond func() bool) {
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatalf("timeout waiting for %s", what)
}

// nonLoopbackIP returns an address of this machine that is not 127.0.0.1, so
// the PIN logic (skipped for USB/loopback) can be exercised.
func nonLoopbackIP(t *testing.T) string {
	for _, a := range LocalAddresses() {
		return a
	}
	t.Skip("no non-loopback interface")
	return ""
}

func TestPairingAndPenOverUDP(t *testing.T) {
	_, dr, store, port := startTestServer(t, true)
	ip := nonLoopbackIP(t)
	addr := net.JoinHostPort(ip, itoa(port))

	// 1) No PIN -> rejected with reason "pin".
	c, typ, payload := dialHello(t, addr, protocol.Hello{V: 1, Device: "Tab", ID: "dev1"})
	c.Close()
	if typ != protocol.MsgReject || !strings.Contains(string(payload), `"pin"`) {
		t.Fatalf("expected pin reject, got %d %s", typ, payload)
	}
	// 2) Wrong PIN -> rejected.
	wrong := "0000"
	if store.CurrentPIN() == wrong {
		wrong = "1111"
	}
	c, typ, _ = dialHello(t, addr, protocol.Hello{V: 1, Device: "Tab", ID: "dev1", PIN: wrong})
	c.Close()
	if typ != protocol.MsgReject {
		t.Fatal("wrong PIN accepted")
	}
	// 3) Right PIN -> welcome with token.
	c, typ, payload = dialHello(t, addr, protocol.Hello{V: 1, Device: "Tab", ID: "dev1", PIN: store.CurrentPIN()})
	if typ != protocol.MsgWelcome {
		t.Fatalf("expected welcome, got %d %s", typ, payload)
	}
	var w protocol.Welcome
	json.Unmarshal(payload, &w)
	if w.Token == "" || w.Session == 0 || len(w.Monitors) != 2 || w.Backend != "dry-run" {
		t.Fatalf("bad welcome %+v", w)
	}
	c.Close()
	// 4) Reconnect with token only.
	c, typ, payload = dialHello(t, addr, protocol.Hello{V: 1, Device: "Tab", ID: "dev1", Token: w.Token})
	if typ != protocol.MsgWelcome {
		t.Fatalf("token not accepted: %s", payload)
	}
	json.Unmarshal(payload, &w)
	defer c.Close()

	// Map to the second monitor (1920,0 2560x1440).
	cfg, _ := json.Marshal(protocol.Config{Monitor: 1, Mode: "pen"})
	protocol.WriteFrame(c, protocol.MsgConfig, cfg)
	time.Sleep(50 * time.Millisecond)

	u, err := net.Dial("udp", net.JoinHostPort(ip, itoa(port)))
	if err != nil {
		t.Fatal(err)
	}
	defer u.Close()
	seq := uint32(0)
	sendPen := func(s ...protocol.PenSample) {
		seq++
		u.Write(protocol.MarshalPen(w.Session, seq, s))
	}
	hover := protocol.PenSample{Flags: protocol.PenInRange, X: 0, Y: 0}
	down := protocol.PenSample{Flags: protocol.PenInRange | protocol.PenContact, X: 32768, Y: 32768, Pressure: 32768}
	move := protocol.PenSample{Flags: protocol.PenInRange | protocol.PenContact | protocol.PenTiltValid, X: 65535, Y: 65535, Pressure: 65535, TiltX: 30, TiltY: -20}
	sendPen(hover)
	sendPen(down, move)
	// A stale packet (old seq) must be ignored.
	u.Write(protocol.MarshalPen(w.Session, 1, []protocol.PenSample{{Flags: 0}}))
	// A packet with the wrong session id must be ignored.
	u.Write(protocol.MarshalPen(w.Session+2, seq+1, []protocol.PenSample{{Flags: 0}}))

	waitFor(t, "3 pen states", func() bool { return len(dr.Snapshot()) >= 3 })
	time.Sleep(50 * time.Millisecond)
	p := dr.Snapshot()
	if len(p) != 3 {
		t.Fatalf("expected 3 pen states, got %d: %+v", len(p), p)
	}
	if !p[0].InRange || p[0].Contact || p[0].X != 1920 || p[0].Y != 0 {
		t.Errorf("hover state wrong: %+v", p[0])
	}
	if !p[1].Contact || p[1].Pressure < 0.49 || p[1].Pressure > 0.51 {
		t.Errorf("down state wrong: %+v", p[1])
	}
	if p[2].X != 1920+2559 || p[2].Y != 1439 || p[2].Pressure != 1 || !p[2].TiltValid || p[2].TiltX != 30 || p[2].TiltY != -20 {
		t.Errorf("move state wrong: %+v", p[2])
	}

	// Watchdog: silence while in contact must lift the pen.
	waitFor(t, "watchdog lift", func() bool {
		s := dr.Snapshot()
		return len(s) == 4 && !s[3].InRange
	})
}

func TestTCPStreamKeysWheelAndCleanup(t *testing.T) {
	// Loopback (adb reverse) connections need no PIN.
	_, dr, _, port := startTestServer(t, true)
	c, typ, payload := dialHello(t, "127.0.0.1:"+itoa(port), protocol.Hello{V: 1, Device: "Tab", ID: "usb"})
	if typ != protocol.MsgWelcome {
		t.Fatalf("loopback should not need PIN: %s", payload)
	}
	var w protocol.Welcome
	json.Unmarshal(payload, &w)

	// Ping/pong.
	protocol.WriteFrame(c, protocol.MsgPing, []byte{1, 2, 3, 4, 5, 6, 7, 8})
	c.SetReadDeadline(time.Now().Add(2 * time.Second))
	typ, payload, err := protocol.ReadFrame(c)
	if err != nil || typ != protocol.MsgPong || len(payload) != 16 || payload[7] != 8 {
		t.Fatalf("pong: %d %v %v", typ, payload, err)
	}

	// Pen over TCP (adb reverse cannot carry UDP).
	pkt := protocol.MarshalPen(w.Session, 1, []protocol.PenSample{{Flags: protocol.PenInRange | protocol.PenContact, X: 100, Y: 100, Pressure: 1000}})
	protocol.WriteFrame(c, protocol.MsgStream, pkt)

	k, _ := json.Marshal(protocol.Key{Keys: "ctrl+z", Action: "tap"})
	protocol.WriteFrame(c, protocol.MsgKey, k)
	k, _ = json.Marshal(protocol.Key{Keys: "space", Action: "down"})
	protocol.WriteFrame(c, protocol.MsgKey, k)
	protocol.WriteFrame(c, protocol.MsgWheel, protocol.Wheel{DY: 120, Mods: protocol.ModCtrl}.Marshal())

	touch := protocol.MarshalTouch(w.Session, 2, []protocol.TouchPoint{{ID: 0, X: 0, Y: 0}, {ID: 1, X: 65535, Y: 65535}})
	protocol.WriteFrame(c, protocol.MsgStream, touch)

	waitFor(t, "events", func() bool {
		return len(dr.Snapshot()) == 1 && keysLen(dr) >= 5 && wheelsLen(dr) == 1 && touchesLen(dr) == 1
	})
	// Disconnect while the pen is down and space is held: everything must be released.
	c.Close()
	waitFor(t, "release on disconnect", func() bool {
		s := dr.Snapshot()
		ks := keysCopy(dr)
		return len(s) == 2 && !s[1].InRange && ks[len(ks)-1] == "[space] down=false" && touchesLen(dr) == 2
	})
	ks := keysCopy(dr)
	want := []string{"[ctrl z] down=true", "[ctrl z] down=false", "[space] down=true", "[ctrl] down=true", "[ctrl] down=false", "[space] down=false"}
	if strings.Join(ks, "|") != strings.Join(want, "|") {
		t.Errorf("keys = %v\nwant %v", ks, want)
	}
}

func TestDiscovery(t *testing.T) {
	_, _, _, port := startTestServer(t, false)
	_ = port
	u, err := net.DialUDP("udp4", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: protocol.DiscoveryPort})
	if err != nil {
		t.Fatal(err)
	}
	defer u.Close()
	u.Write([]byte(protocol.DiscoveryQuery))
	u.SetReadDeadline(time.Now().Add(2 * time.Second))
	buf := make([]byte, 512)
	n, err := u.Read(buf)
	if err != nil {
		t.Fatal(err)
	}
	s := string(buf[:n])
	if !strings.HasPrefix(s, protocol.DiscoveryReplyPrefix) || !strings.Contains(s, `"name":"TEST"`) {
		t.Fatalf("bad reply %q", s)
	}
}

func TestTargetRect(t *testing.T) {
	mons := []protocol.Monitor{{X: 0, Y: 0, W: 1920, H: 1080, Primary: true}, {X: -2560, Y: -360, W: 2560, H: 1440}}
	r := TargetRect(mons, protocol.Config{Monitor: -1})
	if r != [4]float64{-2560, -360, 4480, 1440} {
		t.Errorf("desktop %v", r)
	}
	r = TargetRect(mons, protocol.Config{Monitor: 0, Area: [4]float64{0.5, 0.5, 0.5, 0.5}})
	if r != [4]float64{960, 540, 960, 540} {
		t.Errorf("area %v", r)
	}
	r = TargetRect(mons, protocol.Config{Monitor: 7})
	if r != [4]float64{0, 0, 1920, 1080} {
		t.Errorf("out of range monitor %v", r)
	}
}

func TestParseADBDevices(t *testing.T) {
	out := "List of devices attached\nR52N1234ABC\tdevice\nemulator-5554\toffline\nXYZ\tunauthorized\n\n"
	s := ParseADBDevices(out)
	if len(s) != 1 || s[0] != "R52N1234ABC" {
		t.Fatalf("%v", s)
	}
}

func itoa(i int) string { return strconv.Itoa(i) }

func keysLen(d *inject.DryRun) int       { return len(d.KeysSnapshot()) }
func keysCopy(d *inject.DryRun) []string { return d.KeysSnapshot() }
func wheelsLen(d *inject.DryRun) int     { return d.Count().Wheels }
func touchesLen(d *inject.DryRun) int    { return d.Count().Touches }

func TestFullQueuePreservesKeyRelease(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		dr := inject.NewDryRun(nil)
		srv := New(Config{}, dr, nil, log.New(io.Discard, "", 0))
		srv.cmds = make(chan func(inject.Injector), 1)
		ss := &session{srv: srv, heldKeys: map[string][]string{}}
		ss.handleKey(protocol.Key{Keys: "space", Action: "down"})
		go ss.handleKey(protocol.Key{Keys: "space", Action: "up"})
		synctest.Wait()
		(<-srv.cmds)(dr)
		synctest.Wait()
		select {
		case release := <-srv.cmds:
			release(dr)
		default:
			t.Fatal("key release lost when the input queue filled")
		}
		if got := strings.Join(dr.KeysSnapshot(), ","); got != "[space] down=true,[space] down=false" {
			t.Fatalf("wrong key order: %s", got)
		}
	})
}

func TestClosedSessionCannotInject(t *testing.T) {
	dr := inject.NewDryRun(nil)
	srv := New(Config{}, dr, nil, nil)
	c, peer := net.Pipe()
	defer peer.Close()
	ss := &session{srv: srv, conn: c, heldKeys: map[string][]string{}}
	ss.handleKey(protocol.Key{Keys: "space", Action: "down"})
	ss.close()
	// A frame already read before another tablet took over must have no effect.
	ss.handleKey(protocol.Key{Keys: "ctrl", Action: "down"})
	ss.handleWheel(protocol.Wheel{DY: 120})
	ss.applyConfig(protocol.Config{Mode: "mouse"})
	for len(srv.cmds) > 0 {
		(<-srv.cmds)(dr)
	}
	if got := strings.Join(dr.KeysSnapshot(), ","); got != "[space] down=true,[space] down=false" || dr.Count().Wheels != 0 || dr.Mode != "pen" {
		t.Fatalf("input after disconnect: keys=%s wheels=%d mode=%s", got, dr.Count().Wheels, dr.Mode)
	}
}

func TestLocalOnly(t *testing.T) {
	dr := inject.NewDryRun(nil)
	store, err := OpenStore(filepath.Join(t.TempDir(), "local.json"))
	if err != nil {
		t.Fatal(err)
	}
	srv := New(Config{Port: freePort(t), LocalOnly: true, RequirePIN: true}, dr, store, nil)
	if err := srv.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(srv.Close)
	addr := srv.tcpLn.Addr().(*net.TCPAddr)
	if !addr.IP.IsLoopback() || srv.udp != nil || srv.disc != nil {
		t.Fatalf("local-only server opened network listeners: %s, %v, %v", addr, srv.udp, srv.disc)
	}

	c, typ, payload := dialHello(t, addr.String(), protocol.Hello{V: protocol.Version, ID: "usb"})
	defer c.Close()
	var w protocol.Welcome
	if typ != protocol.MsgWelcome || json.Unmarshal(payload, &w) != nil || w.UDPPort != 0 {
		t.Fatalf("expected TCP-only welcome, got %d %s", typ, payload)
	}
	pkt := protocol.MarshalPen(w.Session, 1, []protocol.PenSample{{Flags: protocol.PenInRange}})
	if err := protocol.WriteFrame(c, protocol.MsgStream, pkt); err != nil {
		t.Fatal(err)
	}
	waitFor(t, "USB pen input", func() bool { return dr.Count().Pens >= 1 })
	srv.Close()
	if pens := dr.Snapshot(); len(pens) != 2 || !pens[0].InRange || pens[1].InRange {
		t.Fatalf("expected pen release on shutdown: %+v", pens)
	}
}
