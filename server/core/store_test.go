package core

import (
	"os"
	"path/filepath"
	"testing"
)

func TestStorePersistsAndRevokes(t *testing.T) {
	path := filepath.Join(t.TempDir(), "settings", "server.json")
	open := func() *Store {
		t.Helper()
		s, err := OpenStore(path)
		if err != nil {
			t.Fatal(err)
		}
		return s
	}
	s := open()
	token, err := s.Trust("tablet")
	if err != nil {
		t.Fatal(err)
	}
	saved := open()
	if saved.CurrentPIN() != s.CurrentPIN() || !saved.IsTrusted("tablet", token) ||
		saved.IsTrusted("other", token) || saved.IsTrusted("tablet", "") {
		t.Fatal("invalid persisted pairing")
	}
	if err := saved.ResetPairings(); err != nil {
		t.Fatal(err)
	}
	if saved.IsTrusted("tablet", token) || open().IsTrusted("tablet", token) {
		t.Fatal("reset did not revoke the token")
	}
}

func TestStoreFailedWriteDoesNotChangeTrust(t *testing.T) {
	path := filepath.Join(t.TempDir(), "server.json")
	s, err := OpenStore(path)
	if err != nil {
		t.Fatal(err)
	}
	token, err := s.Trust("tablet")
	if err != nil {
		t.Fatal(err)
	}
	pin := s.CurrentPIN()
	// A directory at the destination makes rename fail even when running as root.
	if err := os.Rename(path, path+".bak"); err != nil {
		t.Fatal(err)
	}
	if err := os.Mkdir(path, 0700); err != nil {
		t.Fatal(err)
	}
	if replacement, err := s.Trust("tablet"); err == nil || replacement != "" {
		t.Error("issued a token that could not be saved")
	}
	if err := s.ResetPairings(); err == nil {
		t.Error("unexpected success resetting pairings")
	}
	if !s.IsTrusted("tablet", token) || s.CurrentPIN() != pin {
		t.Error("failed update changed in-memory credentials")
	}
}

func TestStoreRejectsCorruptData(t *testing.T) {
	path := filepath.Join(t.TempDir(), "server.json")
	if err := os.WriteFile(path, []byte("{"), 0600); err != nil {
		t.Fatal(err)
	}
	if _, err := OpenStore(path); err == nil {
		t.Fatal("accepted corrupt store")
	}
}
