package core

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"math/rand/v2"
	"net"
	"runtime"
	"sync"
	"sync/atomic"
	"time"

	"penbridge/inject"
	"penbridge/protocol"
)

type session struct {
	srv      *Server
	id       uint32
	conn     net.Conn
	ip       net.IP
	loopback bool

	writeMu sync.Mutex

	mu          sync.Mutex // guards input state through closed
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

	samples, dropped, udpPackets atomic.Uint64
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

// handleConn owns the TCP connection until the handshake completes. Session
// cleanup runs even when sending the welcome frame fails.
func (s *Server) handleConn(c net.Conn) {
	defer func() {
		s.mu.Lock()
		delete(s.pending, c)
		s.mu.Unlock()
		c.Close()
	}()
	if tc, ok := c.(*net.TCPConn); ok {
		tc.SetNoDelay(true)
		tc.SetKeepAlive(true)
		tc.SetKeepAlivePeriod(5 * time.Second)
	}
	peer, ok := c.RemoteAddr().(*net.TCPAddr)
	if !ok {
		return
	}
	ip := peer.IP
	c.SetReadDeadline(time.Now().Add(10 * time.Second))
	typ, payload, err := protocol.ReadFrame(c)
	var hello protocol.Hello
	if err != nil || typ != protocol.MsgHello || json.Unmarshal(payload, &hello) != nil {
		return
	}
	token, rejection := s.authorize(hello, ip, time.Now())
	if rejection != nil {
		reject(c, *rejection)
		return
	}
	monitors, ok := s.monitorLayout()
	if !ok {
		reject(c, protocol.Reject{Reason: "busy", Message: "Il PC non risponde. Riprova tra poco."})
		return
	}
	ss := &session{
		srv: s, id: rand.Uint32() | 1, conn: c, ip: ip, loopback: ip.IsLoopback(),
		monitors: monitors, target: TargetRect(monitors, protocol.Config{}),
		heldKeys: make(map[string][]string),
	}
	if !s.activate(ss) {
		return
	}
	defer s.detach(ss)
	ss.serve(hello.Device, token)
}

func reject(c net.Conn, rejection protocol.Reject) {
	b, _ := json.Marshal(rejection)
	c.SetWriteDeadline(time.Now().Add(3 * time.Second))
	protocol.WriteFrame(c, protocol.MsgReject, b)
}

func (s *Server) monitorLayout() ([]protocol.Monitor, bool) {
	monCh := make(chan []protocol.Monitor, 1)
	s.mu.Lock()
	if s.closed.Load() {
		s.mu.Unlock()
		return nil, false
	}
	s.enqueue(func(inj inject.Injector) { monCh <- inj.Monitors() })
	s.mu.Unlock()
	select {
	case monitors := <-monCh:
		return monitors, true
	case <-time.After(2 * time.Second):
		return nil, false
	}
}

// Release the old inputs before publishing the replacement to the UDP loop.
// Network writes never run while holding the server lock.
func (s *Server) activate(ss *session) bool {
	s.mu.Lock()
	if s.closed.Load() {
		s.mu.Unlock()
		return false
	}
	delete(s.pending, ss.conn)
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
	return true
}

func (s *Server) detach(ss *session) {
	ss.close()
	s.mu.Lock()
	if s.active == ss {
		s.active = nil
	}
	s.mu.Unlock()
}

func (ss *session) serve(device, token string) {
	s := ss.srv
	w := protocol.Welcome{
		V: protocol.Version, Session: ss.id, Name: s.cfg.Name, OS: runtime.GOOS,
		Backend: s.inj.Name(), Token: token,
		Monitors: ss.monitors, Caps: s.inj.Caps(),
	}
	if !ss.loopback {
		w.UDPPort = s.cfg.Port
	}
	if err := ss.send(protocol.MsgWelcome, w); err != nil {
		return
	}
	via := "Wi-Fi/rete"
	if ss.loopback {
		via = "USB (adb)"
	}
	s.log.Printf("Tablet collegato: %s via %s (%s)", device, via, ss.ip)
	if caps := s.inj.Caps(); !caps.Pen {
		ss.send(protocol.MsgInfo, protocol.Info{Level: "warn", Text: "Pressione non disponibile su questo PC: " + s.inj.Name()})
	}
	if s.OnStatus != nil {
		s.OnStatus(true, device)
	}
	done := make(chan struct{})
	go ss.watchdog(done)
	go ss.statsLoop(done)
	ss.readLoop()
	close(done)

	s.log.Printf("Tablet scollegato: %s", device)
	if s.OnStatus != nil {
		s.OnStatus(false, device)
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
			if err := ss.send(protocol.MsgPong, pong); err != nil {
				return
			}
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
