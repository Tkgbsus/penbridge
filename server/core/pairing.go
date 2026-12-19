package core

import (
	"fmt"
	"net"
	"sync"
	"time"

	"penbridge/protocol"
)

// PIN attempts are independent of session handover and the input queue.
type pairingGuard struct {
	mu       sync.Mutex
	failures map[string]pinFailure
}

type pinFailure struct {
	count int
	until time.Time
}

// authorize returns the token to send in Welcome or a protocol rejection.
// Requests without a PIN prompt the user without consuming an attempt.
func (s *Server) authorize(h protocol.Hello, ip net.IP, now time.Time) (string, *protocol.Reject) {
	if h.V != protocol.Version {
		return "", &protocol.Reject{Reason: "version", Message: fmt.Sprintf("Versione non compatibile: tablet %d, PC %d. Aggiorna entrambe le app.", h.V, protocol.Version)}
	}
	if ip.IsLoopback() || !s.cfg.RequirePIN {
		return "", nil
	}
	g := &s.pairing
	g.mu.Lock()
	defer g.mu.Unlock()
	if s.store.IsTrusted(h.ID, h.Token) {
		return h.Token, nil
	}

	key := ip.String()
	failure := g.failures[key]
	if now.Before(failure.until) {
		return "", &protocol.Reject{Reason: "pin-locked", Message: "Troppi tentativi errati. Riprova tra un minuto."}
	}
	if h.PIN == "" || h.PIN != s.store.CurrentPIN() {
		if h.PIN != "" {
			if g.failures == nil {
				g.failures = make(map[string]pinFailure)
			}
			failure.count++
			if failure.count >= 5 {
				failure = pinFailure{until: now.Add(time.Minute)}
			}
			g.failures[key] = failure
			s.log.Printf("PIN errato da %q (%s)", h.Device, ip)
		}
		return "", &protocol.Reject{Reason: "pin", Message: "Inserisci il PIN mostrato sul PC."}
	}

	delete(g.failures, key)
	token, err := s.store.Trust(h.ID)
	if err != nil {
		s.log.Printf("Impossibile salvare l'associazione: %v", err)
		return "", &protocol.Reject{Reason: "storage", Message: "Impossibile salvare l'associazione sul PC. Verifica i permessi del file di configurazione."}
	}
	return token, nil
}
