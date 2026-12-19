package core

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"math/big"
	"os"
	"path/filepath"
	"sync"
)

// Store persists the pairing PIN and the tokens of trusted tablets.
type Store struct {
	mu      sync.Mutex
	path    string
	PIN     string            `json:"pin"`
	Trusted map[string]string `json:"trusted"` // device id -> token
}

func OpenStore(path string) (*Store, error) {
	if path == "" {
		dir, err := os.UserConfigDir()
		if err != nil {
			dir = "."
		}
		path = filepath.Join(dir, "PenBridge", "server.json")
	}
	s := &Store{path: path, Trusted: map[string]string{}}
	if b, err := os.ReadFile(path); err == nil {
		if err := json.Unmarshal(b, s); err != nil {
			return nil, fmt.Errorf("corrupt %s: %w", path, err)
		}
		if s.Trusted == nil {
			s.Trusted = map[string]string{}
		}
	}
	if len(s.PIN) != 4 {
		n, _ := rand.Int(rand.Reader, big.NewInt(10000))
		s.PIN = fmt.Sprintf("%04d", n.Int64())
		if err := s.save(); err != nil {
			return nil, err
		}
	}
	return s, nil
}

func (s *Store) Path() string { return s.path }

func (s *Store) save() error {
	if err := os.MkdirAll(filepath.Dir(s.path), 0o700); err != nil {
		return err
	}
	b, _ := json.MarshalIndent(s, "", "  ")
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, s.path)
}

func (s *Store) IsTrusted(id, token string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	t, ok := s.Trusted[id]
	return ok && token != "" && t == token
}

// Trust issues a new token for a device and persists it.
func (s *Store) Trust(id string) (string, error) {
	b := make([]byte, 16)
	rand.Read(b)
	tok := hex.EncodeToString(b)
	s.mu.Lock()
	defer s.mu.Unlock()
	s.Trusted[id] = tok
	return tok, s.save()
}

func (s *Store) CurrentPIN() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.PIN
}

// ResetPairings forgets every tablet and picks a new PIN.
func (s *Store) ResetPairings() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.Trusted = map[string]string{}
	n, _ := rand.Int(rand.Reader, big.NewInt(10000))
	s.PIN = fmt.Sprintf("%04d", n.Int64())
	return s.save()
}
