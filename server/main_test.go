package main

import (
	"strings"
	"testing"
)

// The embedded notices must keep the licenses required for binary
// distribution (BSD 3-Clause of Go and golang.org/x/sys, and PenBridge's own).
func TestNoticesEmbedded(t *testing.T) {
	for _, want := range []string{"BSD 3-Clause License", "golang.org/x/sys", "Copyright 2009 The Go Authors", "DISCLAIMED"} {
		if !strings.Contains(notices, want) {
			t.Errorf("NOTICES.txt is missing %q", want)
		}
	}
}
