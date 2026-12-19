package main

import (
	"bytes"
	"context"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/cmd/seed/gen"
	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/store"
)

var fixedNow = time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)

func TestGenerateIsDeterministicAndRealistic(t *testing.T) {
	a := gen.Generate(7, fixedNow, 90)
	b := gen.Generate(7, fixedNow, 90)
	c := gen.Generate(8, fixedNow, 90)
	if len(a.Events) != len(b.Events) || a.Events[0] != b.Events[0] || a.Events[len(a.Events)-1] != b.Events[len(b.Events)-1] {
		t.Error("same seed must give the same data")
	}
	if a.Events[10].ID == c.Events[10].ID {
		t.Error("different seeds should give different data")
	}
	if len(a.Trackers) != 2 {
		t.Errorf("trackers = %d, want 2", len(a.Trackers))
	}
	if len(a.Events) < 90*8 || len(a.Events) > 90*20 {
		t.Errorf("events = %d, outside the plausible range for 90 days", len(a.Events))
	}
	ids := map[string]bool{}
	for _, e := range a.Events {
		if ids[e.ID] {
			t.Fatalf("duplicate event id %s", e.ID)
		}
		ids[e.ID] = true
		if e.TimestampUTC > "2026-12-19T12:00:00.000Z" {
			t.Fatalf("event %s in the future: %s", e.ID, e.TimestampUTC)
		}
		if e.UTCOffsetMinutes != 60 && e.UTCOffsetMinutes != 120 {
			t.Fatalf("offset %d is not a Stockholm offset", e.UTCOffsetMinutes)
		}
	}
}

func TestRunSeedsDatabase(t *testing.T) {
	path := filepath.Join(t.TempDir(), "seed.db")
	var out, errb bytes.Buffer
	if rc := run([]string{"-db", path, "-seed", "3", "-days", "20"}, &out, &errb, clock.NewFake(fixedNow)); rc != 0 {
		t.Fatalf("rc=%d stderr=%s", rc, errb.String())
	}
	if !strings.Contains(out.String(), "2 trackers") {
		t.Errorf("unexpected output %q", out.String())
	}
	st, err := openStore(path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = st.Close() }()
	if h := st.Health(context.Background()); h.Trackers != 2 || h.Events < 100 || h.SyncLog == 0 {
		t.Errorf("health after seed = %+v", h)
	}
}

func TestRunRejectsBadArguments(t *testing.T) {
	for _, args := range [][]string{{}, {"-db", "x.db", "-days", "0"}, {"-nope"}} {
		var out, errb bytes.Buffer
		if rc := run(args, &out, &errb, clock.NewFake(fixedNow)); rc != 2 {
			t.Errorf("args %v: rc=%d, want 2", args, rc)
		}
	}
}

func openStore(path string) (*store.Store, error) {
	return store.Open(context.Background(), path, clock.NewFake(fixedNow))
}
