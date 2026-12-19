package core

import (
	"io"
	"log"
	"net"
	"penbridge/inject"
	"penbridge/protocol"
	"strings"
	"testing"
	"testing/synctest"
)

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
