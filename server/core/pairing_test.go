package core

import (
	"io"
	"log"
	"net"
	"path/filepath"
	"testing"
	"time"

	"penbridge/protocol"
)

func TestPINLockout(t *testing.T) {
	store, err := OpenStore(filepath.Join(t.TempDir(), "server.json"))
	if err != nil {
		t.Fatal(err)
	}
	s := New(Config{RequirePIN: true}, nil, store, log.New(io.Discard, "", 0))
	ip := net.ParseIP("192.0.2.1")
	h := protocol.Hello{V: protocol.Version, ID: "tablet"}
	now := time.Now()
	expect := func(want string) {
		t.Helper()
		if token, r := s.authorize(h, ip, now); token != "" || r == nil || r.Reason != want {
			t.Fatalf("want rejection %q, got %+v", want, r)
		}
	}
	for range 6 {
		expect("pin")
	}
	h.PIN = "invalid"
	for range 5 {
		expect("pin")
	}
	h.PIN = store.CurrentPIN()
	expect("pin-locked")
	if _, r := s.authorize(h, net.ParseIP("192.0.2.2"), now); r != nil {
		t.Fatal(r)
	}
	now = now.Add(time.Minute)
	token, r := s.authorize(h, ip, now)
	if r != nil || !store.IsTrusted(h.ID, token) {
		t.Fatalf("expected pairing after cooldown: %+v", r)
	}
	h.V++
	h.Token = token
	expect("version")
}
