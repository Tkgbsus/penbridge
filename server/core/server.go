// Package core implements the PenBridge PC server: discovery, pairing,
// the control/stream channels and the single-threaded injection loop.
package core

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math"
	"math/rand/v2"
	"net"
	"os"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"penbridge/inject"
	"penbridge/protocol"
)

type Config struct {
	Port       int
	Name       string
	RequirePIN bool
	LocalOnly  bool
	Verbose    bool
}

type Server struct {
	cfg   Config
	inj   inject.Injector
	store *Store
	log   *log.Logger

	cmds       chan func(inject.Injector)
	injectDone chan struct{}

	mu       sync.Mutex
	active   *session
	pinFails map[string]*pinFail

	tcpLn  net.Listener
	udp    *net.UDPConn
	disc   *net.UDPConn
	closed atomic.Bool

	// OnStatus, if set, is called when the connection state changes.
	OnStatus func(connected bool, device string)
}

type pinFail struct {
	count int
	until time.Time
}

const (
	penTimeout   = 500 * time.Millisecond
	touchTimeout = 500 * time.Millisecond
)

func New(cfg Config, inj inject.Injector, store *Store, logger *log.Logger) *Server {
	if cfg.Port == 0 {
		cfg.Port = protocol.DefaultPort
	}
	if cfg.Name == "" {
		cfg.Name, _ = os.Hostname()
	}
	if logger == nil {
		logger = log.New(os.Stdout, "", log.LstdFlags)
	}
	return &Server{
		cfg:        cfg,
		inj:        inj,
		store:      store,
		log:        logger,
		cmds:       make(chan func(inject.Injector), 4096),
		pinFails:   map[string]*pinFail{},
		injectDone: make(chan struct{}),
	}
}

// Start opens all sockets and starts serving in background goroutines.
func (s *Server) Start() error {
	host := ""
	if s.cfg.LocalOnly {
		host = "127.0.0.1"
	}
	var err error
	s.tcpLn, err = net.Listen("tcp", fmt.Sprintf("%s:%d", host, s.cfg.Port))
	if err != nil {
		return fmt.Errorf("porta TCP %d occupata? %w", s.cfg.Port, err)
	}
	if !s.cfg.LocalOnly {
		s.udp, err = net.ListenUDP("udp", &net.UDPAddr{Port: s.cfg.Port})
		if err != nil {
			s.tcpLn.Close()
			return fmt.Errorf("porta UDP %d occupata? %w", s.cfg.Port, err)
		}
		s.udp.SetReadBuffer(1 << 20)
		s.disc, err = net.ListenUDP("udp4", &net.UDPAddr{Port: protocol.DiscoveryPort})
		if err != nil {
			s.log.Printf("Avviso: ricerca automatica non disponibile (porta %d): %v", protocol.DiscoveryPort, err)
		} else {
			go s.discoveryLoop()
		}
		go s.udpLoop()
	}
	go s.injectLoop()
	go s.acceptLoop()
	return nil
}

func (s *Server) Close() {
	if s.closed.Swap(true) {
		return
	}
	if s.tcpLn != nil {
		s.tcpLn.Close()
	}
	if s.udp != nil {
		s.udp.Close()
	}
	if s.disc != nil {
		s.disc.Close()
	}
	s.mu.Lock()
	if s.active != nil {
		s.active.close()
	}
	// Handshakes enqueue under s.mu. All active session producers are
	// stopped by session.close before we close the queue.
	close(s.cmds)
	s.mu.Unlock()
	select {
	case <-s.injectDone:
	case <-time.After(2 * time.Second):
	}
}

// Drain releases before destroying the devices, on the same thread as input.
func (s *Server) injectLoop() {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	defer close(s.injectDone)
	for f := range s.cmds {
		f(s.inj)
	}
	s.inj.Close()
}

// Apply backpressure to the network readers. Dropping an "up" event can
// leave an OS key pressed even after the session is gone.
func (s *Server) enqueue(f func(inject.Injector)) {
	s.cmds <- f
}

// ---- Discovery ----

type discoveryReply struct {
	Name string `json:"name"`
	Port int    `json:"port"`
	OS   string `json:"os"`
	PIN  bool   `json:"pin"`
}

func (s *Server) discoveryLoop() {
	buf := make([]byte, 512)
	for {
		n, addr, err := s.disc.ReadFromUDP(buf)
		if err != nil {
			if s.closed.Load() {
				return
			}
			continue
		}
		if strings.TrimSpace(string(buf[:n])) != protocol.DiscoveryQuery {
			continue
		}
		b, _ := json.Marshal(discoveryReply{Name: s.cfg.Name, Port: s.cfg.Port, OS: runtime.GOOS, PIN: s.cfg.RequirePIN})
		s.disc.WriteToUDP(append([]byte(protocol.DiscoveryReplyPrefix), b...), addr)
	}
}

// ---- Sessions ----

type session struct {
	srv      *Server
	id       uint32
	conn     net.Conn
	ip       net.IP
	loopback bool
	device   string

	writeMu sync.Mutex

	mu          sync.Mutex // guards everything below
	monitors    []protocol.Monitor
	target      [4]float64 // x, y, w, h in desktop pixels
	lastSeq     uint32
	haveSeq     bool
	lastPen     time.Time
	penInRange  bool
	lastTouch   time.Time
	touchActive bool
	heldKeys    map[string][]string
	closed      bool

	samples, packets, dropped, reordered, udpPackets atomic.Uint64
}

func (s *Server) acceptLoop() {
	for {
		c, err := s.tcpLn.Accept()
		if err != nil {
			if s.closed.Load() {
				return
			}
			time.Sleep(50 * time.Millisecond)
			continue
		}
		go s.handleConn(c)
	}
}

func (ss *session) send(typ byte, v any) error {
	var payload []byte
	switch p := v.(type) {
	case []byte:
		payload = p
	case nil:
	default:
		payload, _ = json.Marshal(v)
	}
	ss.writeMu.Lock()
	defer ss.writeMu.Unlock()
	ss.conn.SetWriteDeadline(time.Now().Add(3 * time.Second))
	return protocol.WriteFrame(ss.conn, typ, payload)
}

func (ss *session) close() {
	ss.releaseInputs()
	ss.conn.Close()
}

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

func isLoopback(addr net.Addr) (net.IP, bool) {
	if ta, ok := addr.(*net.TCPAddr); ok {
		return ta.IP, ta.IP.IsLoopback()
	}
	return nil, false
}

func (s *Server) handleConn(c net.Conn) {
	if tc, ok := c.(*net.TCPConn); ok {
		tc.SetNoDelay(true)
		tc.SetKeepAlive(true)
		tc.SetKeepAlivePeriod(5 * time.Second)
	}
	ip, loop := isLoopback(c.RemoteAddr())
	c.SetReadDeadline(time.Now().Add(10 * time.Second))
	typ, payload, err := protocol.ReadFrame(c)
	if err != nil || typ != protocol.MsgHello {
		c.Close()
		return
	}
	var hello protocol.Hello
	if err := json.Unmarshal(payload, &hello); err != nil {
		c.Close()
		return
	}
	reject := func(reason, msg string) {
		b, _ := json.Marshal(protocol.Reject{Reason: reason, Message: msg})
		protocol.WriteFrame(c, protocol.MsgReject, b)
		time.Sleep(100 * time.Millisecond)
		c.Close()
	}
	if hello.V != protocol.Version {
		reject("version", fmt.Sprintf("Versione non compatibile: tablet %d, PC %d. Aggiorna entrambe le app.", hello.V, protocol.Version))
		return
	}
	ipKey := ip.String()
	token := ""
	if s.cfg.RequirePIN && !loop && !s.store.IsTrusted(hello.ID, hello.Token) {
		s.mu.Lock()
		pf := s.pinFails[ipKey]
		if pf != nil && time.Now().Before(pf.until) {
			s.mu.Unlock()
			reject("pin-locked", "Troppi tentativi errati. Riprova tra un minuto.")
			return
		}
		ok := hello.PIN != "" && hello.PIN == s.store.CurrentPIN()
		if !ok {
			if pf == nil {
				pf = &pinFail{}
				s.pinFails[ipKey] = pf
			}
			if hello.PIN != "" {
				pf.count++
				if pf.count >= 5 {
					pf.count = 0
					pf.until = time.Now().Add(time.Minute)
				}
			}
			s.mu.Unlock()
			if hello.PIN == "" {
				s.log.Printf("Richiesta di associazione da %s (%s): inserisci sul tablet il PIN %s", hello.Device, ipKey, s.store.CurrentPIN())
			} else {
				s.log.Printf("PIN errato da %s (%s)", hello.Device, ipKey)
			}
			reject("pin", "Inserisci il PIN mostrato sul PC.")
			return
		}
		delete(s.pinFails, ipKey)
		s.mu.Unlock()
		token, err = s.store.Trust(hello.ID)
		if err != nil {
			s.log.Printf("Avviso: impossibile salvare l'associazione: %v", err)
		}
	} else if s.store.IsTrusted(hello.ID, hello.Token) {
		token = hello.Token
	}

	ss := &session{
		srv:      s,
		id:       rand.Uint32() | 1,
		conn:     c,
		ip:       ip,
		loopback: loop,
		device:   hello.Device,
		heldKeys: map[string][]string{},
	}
	// Ask the injection thread for the current monitor layout.
	monCh := make(chan []protocol.Monitor, 1)
	s.mu.Lock()
	if s.closed.Load() {
		s.mu.Unlock()
		c.Close()
		return
	}
	s.enqueue(func(inj inject.Injector) { monCh <- inj.Monitors() })
	s.mu.Unlock()
	select {
	case ss.monitors = <-monCh:
	case <-time.After(2 * time.Second):
		reject("busy", "Il PC non risponde. Riprova tra poco.")
		return
	}
	ss.applyConfig(protocol.Config{Monitor: 0})

	s.mu.Lock()
	if s.closed.Load() {
		s.mu.Unlock()
		c.Close()
		return
	}
	old := s.active
	if old != nil {
		old.releaseInputs()
	}
	s.active = ss
	s.mu.Unlock()
	if old != nil {
		old.send(protocol.MsgBye, protocol.Info{Level: "info", Text: "Un altro tablet si è collegato."})
		old.close()
	}

	c.SetReadDeadline(time.Time{})
	w := protocol.Welcome{
		V: protocol.Version, Session: ss.id, Name: s.cfg.Name, OS: runtime.GOOS,
		Backend: s.inj.Name(), Token: token,
		Monitors: ss.monitors, Caps: s.inj.Caps(),
	}
	if !loop {
		w.UDPPort = s.cfg.Port
	}
	if err := ss.send(protocol.MsgWelcome, w); err != nil {
		ss.close()
		return
	}
	via := "Wi-Fi/rete"
	if loop {
		via = "USB (adb)"
	}
	s.log.Printf("Tablet collegato: %s via %s (%s)", hello.Device, via, ipKey)
	if caps := s.inj.Caps(); !caps.Pen {
		ss.send(protocol.MsgInfo, protocol.Info{Level: "warn", Text: "Pressione non disponibile su questo PC: " + s.inj.Name()})
	}
	if s.OnStatus != nil {
		s.OnStatus(true, hello.Device)
	}
	done := make(chan struct{})
	go ss.watchdog(done)
	go ss.statsLoop(done)
	ss.readLoop()
	close(done)
	ss.close()
	s.mu.Lock()
	if s.active == ss {
		s.active = nil
	}
	s.mu.Unlock()
	s.log.Printf("Tablet scollegato: %s", hello.Device)
	if s.OnStatus != nil {
		s.OnStatus(false, hello.Device)
	}
}

func (ss *session) readLoop() {
	for {
		// The tablet pings every second; 15 s of silence means it is gone.
		ss.conn.SetReadDeadline(time.Now().Add(15 * time.Second))
		typ, payload, err := protocol.ReadFrame(ss.conn)
		if err != nil {
			if !errors.Is(err, io.EOF) && ss.srv.cfg.Verbose {
				ss.srv.log.Printf("connessione: %v", err)
			}
			return
		}
		switch typ {
		case protocol.MsgPing:
			// Echo the tablet's timestamp and append how many UDP packets we
			// accepted, so the tablet can detect a firewall blocking UDP.
			pong := make([]byte, 0, len(payload)+8)
			pong = append(pong, payload...)
			pong = binary.LittleEndian.AppendUint64(pong, ss.udpPackets.Load())
			ss.send(protocol.MsgPong, pong)
		case protocol.MsgStream:
			ss.handleStream(payload, false)
		case protocol.MsgConfig:
			var cfg protocol.Config
			if json.Unmarshal(payload, &cfg) == nil {
				ss.applyConfig(cfg)
			}
		case protocol.MsgKey:
			var k protocol.Key
			if json.Unmarshal(payload, &k) == nil {
				ss.handleKey(k)
			}
		case protocol.MsgWheel:
			if w, err := protocol.ParseWheel(payload); err == nil {
				ss.handleWheel(w)
			}
		case protocol.MsgBye:
			return
		}
	}
}

// TargetRect computes the desktop rectangle the tablet's active area maps to.
func TargetRect(mons []protocol.Monitor, cfg protocol.Config) [4]float64 {
	var bx, by, bw, bh int
	if cfg.Monitor < 0 || len(mons) == 0 {
		bx, by, bw, bh = inject.DesktopBounds(mons)
	} else {
		i := cfg.Monitor
		if i >= len(mons) {
			i = 0
		}
		m := mons[i]
		bx, by, bw, bh = m.X, m.Y, m.W, m.H
	}
	a := cfg.Area
	if a[2] <= 0 || a[3] <= 0 {
		a = [4]float64{0, 0, 1, 1}
	}
	a[0] = math.Max(0, math.Min(1, a[0]))
	a[1] = math.Max(0, math.Min(1, a[1]))
	a[2] = math.Max(0.01, math.Min(1-a[0], a[2]))
	a[3] = math.Max(0.01, math.Min(1-a[1], a[3]))
	return [4]float64{
		float64(bx) + a[0]*float64(bw),
		float64(by) + a[1]*float64(bh),
		a[2] * float64(bw),
		a[3] * float64(bh),
	}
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

func (ss *session) toDesktop(x, y uint16, t [4]float64) (float64, float64) {
	return t[0] + float64(x)/65535*math.Max(0, t[2]-1),
		t[1] + float64(y)/65535*math.Max(0, t[3]-1)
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
		ss.reordered.Add(1)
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
			x, y := ss.toDesktop(p.X, p.Y, t)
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
		ss.packets.Add(1)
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
			x, y := ss.toDesktop(p.X, p.Y, t)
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

func (ss *session) statsLoop(done chan struct{}) {
	tk := time.NewTicker(10 * time.Second)
	defer tk.Stop()
	var lastS, lastD uint64
	for {
		select {
		case <-done:
			return
		case <-tk.C:
			sm, dr := ss.samples.Load(), ss.dropped.Load()
			ds, dd := sm-lastS, dr-lastD
			lastS, lastD = sm, dr
			if ds == 0 {
				continue
			}
			ss.srv.log.Printf("Penna: %d campioni/s · pacchetti persi: %d", ds/10, dd)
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

// ---- UDP stream ----

func (s *Server) udpLoop() {
	buf := make([]byte, 2048)
	for {
		n, addr, err := s.udp.ReadFromUDP(buf)
		if err != nil {
			if s.closed.Load() {
				return
			}
			continue
		}
		s.mu.Lock()
		ss := s.active
		s.mu.Unlock()
		if ss == nil {
			continue
		}
		// Only accept the stream from the address of the authenticated tablet.
		if ss.loopback || !addr.IP.Equal(ss.ip) {
			continue
		}
		pkt := make([]byte, n)
		copy(pkt, buf[:n])
		ss.handleStream(pkt, true)
	}
}

// LocalAddresses lists the IPv4 addresses the tablet can use to connect.
func LocalAddresses() []string {
	var out []string
	ifaces, _ := net.Interfaces()
	for _, ifc := range ifaces {
		if ifc.Flags&net.FlagUp == 0 || ifc.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := ifc.Addrs()
		for _, a := range addrs {
			if ipn, ok := a.(*net.IPNet); ok && ipn.IP.To4() != nil && !ipn.IP.IsLinkLocalUnicast() {
				out = append(out, ipn.IP.String())
			}
		}
	}
	return out
}
