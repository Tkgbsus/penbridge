// Package core implements the PenBridge PC server: discovery, pairing,
// the control/stream channels and the single-threaded injection loop.
package core

import (
	"encoding/json"
	"fmt"
	"log"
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

	mu      sync.Mutex
	active  *session
	pending map[net.Conn]struct{} // handshakes not yet attached to a session
	pairing pairingGuard

	tcpLn  net.Listener
	udp    *net.UDPConn
	disc   *net.UDPConn
	closed atomic.Bool

	// OnStatus, if set, is called when the connection state changes.
	OnStatus func(connected bool, device string)
}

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
		pending:    make(map[net.Conn]struct{}),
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
	for c := range s.pending {
		c.Close()
	}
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
		s.mu.Lock()
		if s.closed.Load() {
			s.mu.Unlock()
			c.Close()
			return
		}
		s.pending[c] = struct{}{}
		s.mu.Unlock()
		go s.handleConn(c)
	}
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
		// The decoder owns the resulting samples before this buffer is reused.
		ss.handleStream(buf[:n], true)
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
