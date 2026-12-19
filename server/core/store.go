package core

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"maps"
	"math/big"
	"os"
	"path/filepath"
	"sync"
)

// Store publishes a new pairing state only after the file has been replaced.
type Store struct {
	mu   sync.Mutex
	path string
	data pairingData
}

// Keep the original server.json schema independent of runtime state.
type pairingData struct {
	PIN     string            `json:"pin"`
	Trusted map[string]string `json:"trusted"`
}

func OpenStore(path string) (*Store, error) {
	if path == "" {
		dir, err := os.UserConfigDir()
		if err != nil {
			return nil, err
		}
		path = filepath.Join(dir, "PenBridge", "server.json")
	}
	s := &Store{path: path}
	b, err := os.ReadFile(path)
	switch {
	case errors.Is(err, os.ErrNotExist):
		if err := s.ResetPairings(); err != nil {
			return nil, err
		}
	case err != nil:
		return nil, err
	default:
		if err := json.Unmarshal(b, &s.data); err != nil {
			return nil, fmt.Errorf("corrupt %s: %w", path, err)
		}
		if len(s.data.PIN) != 4 {
			return nil, fmt.Errorf("corrupt %s: invalid PIN", path)
		}
		if s.data.Trusted == nil {
			s.data.Trusted = make(map[string]string)
		}
	}
	return s, nil
}

func (s *Store) Path() string { return s.path }

// commit requires s.mu. A unique temporary file in the same directory keeps
// the previous credentials intact if writing or renaming fails.
func (s *Store) commit(next pairingData) error {
	dir := filepath.Dir(s.path)
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	f, err := os.CreateTemp(dir, ".penbridge-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	enc := json.NewEncoder(f)
	enc.SetIndent("", "  ")
	if err := enc.Encode(next); err != nil {
		f.Close()
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	if err := os.Rename(f.Name(), s.path); err != nil {
		return err
	}
	s.data = next
	return nil
}

func (s *Store) IsTrusted(id, token string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return token != "" && s.data.Trusted[id] == token
}

func (s *Store) Trust(id string) (string, error) {
	b := make([]byte, 16)
	rand.Read(b)
	token := hex.EncodeToString(b)
	s.mu.Lock()
	defer s.mu.Unlock()
	next := pairingData{PIN: s.data.PIN, Trusted: maps.Clone(s.data.Trusted)}
	next.Trusted[id] = token
	if err := s.commit(next); err != nil {
		return "", err
	}
	return token, nil
}

func (s *Store) CurrentPIN() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.data.PIN
}

func (s *Store) ResetPairings() error {
	n, err := rand.Int(rand.Reader, big.NewInt(10000))
	if err != nil {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.commit(pairingData{PIN: fmt.Sprintf("%04d", n.Int64()), Trusted: make(map[string]string)})
}
