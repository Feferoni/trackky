package store

import (
	"bytes"
	"context"
	"log/slog"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/model"
)

const (
	devA = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
	devB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
	trk1 = "11111111-1111-4111-8111-111111111111"
	trk2 = "22222222-2222-4222-8222-222222222222"
)

var testNow = time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)

func newStore(t *testing.T) (*Store, string) {
	t.Helper()
	path := filepath.Join(t.TempDir(), "test.db")
	s, err := Open(context.Background(), path, clock.NewFake(testNow))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = s.Close() })
	return s, path
}

func ts(t time.Time) string { return model.FormatTime(t) }

func tracker(id, name string, updated time.Time) model.Tracker {
	return model.Tracker{ID: id, Name: name, Icon: "snus", Color: "#112233", CreatedAt: ts(updated), UpdatedAt: ts(updated)}
}

// n builds a deterministic event id.
func eid(n int) string {
	const hex = "0123456789abcdef"
	b := []byte("00000000-0000-4000-8000-000000000000")
	for i := len(b) - 1; n > 0 && i >= 24; i-- {
		if b[i] == '-' {
			continue
		}
		b[i] = hex[n%16]
		n /= 16
	}
	return string(b)
}

func event(id, tracker string, at time.Time, offset int, updated time.Time) model.Event {
	return model.Event{ID: id, TrackerID: tracker, TimestampUTC: ts(at), UTCOffsetMinutes: offset, Source: "app", CreatedAt: ts(updated), UpdatedAt: ts(updated)}
}

func mustSync(t *testing.T, s *Store, in SyncInput) SyncOutput {
	t.Helper()
	out, err := s.Sync(context.Background(), in)
	if err != nil {
		t.Fatalf("Sync: %v", err)
	}
	return out
}

func testLogger() (*slog.Logger, *bytes.Buffer) {
	var buf bytes.Buffer
	return slog.New(slog.NewJSONHandler(&buf, nil)), &buf
}

func containsAll(s string, parts ...string) bool {
	for _, p := range parts {
		if !strings.Contains(s, p) {
			return false
		}
	}
	return true
}
