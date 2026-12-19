package store

import (
	"context"
	"database/sql"
	"errors"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/model"
)

func openCopy(t *testing.T, path string) *sql.DB {
	t.Helper()
	db, err := sql.Open("sqlite", "file:"+path+"?mode=ro")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = db.Close() })
	return db
}

func integrity(t *testing.T, db *sql.DB) string {
	t.Helper()
	var res string
	if err := db.QueryRow("PRAGMA integrity_check").Scan(&res); err != nil {
		t.Fatal(err)
	}
	return res
}

func TestBackupCopiesData(t *testing.T) {
	s, _ := newStore(t)
	mustSync(t, s, SyncInput{DeviceID: devA,
		Trackers: []model.Tracker{tracker(trk1, "a", testNow), tracker(trk2, "b", testNow)},
		Events:   []model.Event{event(eid(1), trk1, testNow, 60, testNow), event(eid(2), trk2, testNow, 60, testNow)},
	})
	dst := filepath.Join(t.TempDir(), "copy.db")
	if err := s.Backup(context.Background(), dst); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(dst + ".partial"); !errors.Is(err, os.ErrNotExist) {
		t.Errorf("partial file left behind: %v", err)
	}
	cp, err := Open(context.Background(), dst, clock.NewFake(testNow))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = cp.Close() }()
	if got, want := cp.Health(context.Background()), s.Health(context.Background()); got != want {
		t.Errorf("copy health %+v, want %+v", got, want)
	}
	if got := integrity(t, openCopy(t, dst)); got != "ok" {
		t.Errorf("integrity_check = %q", got)
	}
}

func TestBackupErrors(t *testing.T) {
	s, _ := newStore(t)
	dir := t.TempDir()
	existing := filepath.Join(dir, "exists.db")
	if err := os.WriteFile(existing, []byte("keep me"), 0o600); err != nil {
		t.Fatal(err)
	}
	tests := []struct {
		name string
		path string
		is   error
	}{
		{"target exists", existing, ErrBackupExists},
		{"empty path", "", nil},
		{"missing directory", filepath.Join(dir, "nope", "x.db"), nil},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			err := s.Backup(context.Background(), tc.path)
			if err == nil {
				t.Fatal("want error")
			}
			if tc.is != nil && !errors.Is(err, tc.is) {
				t.Errorf("err = %v, want %v", err, tc.is)
			}
		})
	}
	if b, _ := os.ReadFile(existing); string(b) != "keep me" {
		t.Error("existing target was modified")
	}
	if _, err := os.Stat(existing + ".partial"); err == nil {
		t.Error("partial file left behind")
	}
}

// Writers commit batches of 10 events atomically while backups are taken; every copy must be
// internally consistent: integrity ok and an event count that is a whole number of batches.
func TestBackupDuringConcurrentWrites(t *testing.T) {
	s, _ := newStore(t)
	ctx := context.Background()
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "a", testNow)}})

	const batch, batches = 10, 60
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		n := 0
		for b := 0; b < batches; b++ {
			evs := make([]model.Event, 0, batch)
			for i := 0; i < batch; i++ {
				n++
				at := testNow.Add(time.Duration(n) * time.Second)
				evs = append(evs, event(eid(n), trk1, at, 60, at))
			}
			if _, err := s.Sync(ctx, SyncInput{DeviceID: devA, Events: evs}); err != nil {
				t.Errorf("Sync: %v", err)
				return
			}
		}
	}()

	dir := t.TempDir()
	for i := 0; i < 8; i++ {
		dst := filepath.Join(dir, "b"+string(rune('a'+i))+".db")
		if err := s.Backup(ctx, dst); err != nil {
			t.Fatalf("Backup %d: %v", i, err)
		}
		db := openCopy(t, dst)
		if got := integrity(t, db); got != "ok" {
			t.Errorf("backup %d integrity_check = %q", i, got)
		}
		var events int
		if err := db.QueryRow("SELECT COUNT(*) FROM events").Scan(&events); err != nil {
			t.Fatal(err)
		}
		if events%batch != 0 {
			t.Errorf("backup %d has %d events: a batch is torn", i, events)
		}
	}
	wg.Wait()
}
