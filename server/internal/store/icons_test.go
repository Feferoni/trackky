package store

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/model"
)

const (
	iconA = "custom_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
	iconB = "custom_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
)

func TestIconPutGetIdempotent(t *testing.T) {
	s, _ := newStore(t)
	ctx := context.Background()
	if _, err := s.GetIcon(ctx, iconA); !errors.Is(err, ErrIconNotFound) {
		t.Fatalf("missing icon: %v", err)
	}
	created, err := s.PutIcon(ctx, iconA, []byte("one"))
	if err != nil || !created {
		t.Fatalf("first put: %v %v", created, err)
	}
	created, err = s.PutIcon(ctx, iconA, []byte("two"))
	if err != nil || created {
		t.Fatalf("second put: %v %v", created, err)
	}
	got, err := s.GetIcon(ctx, iconA)
	if err != nil || string(got) != "one" {
		t.Fatalf("get = %q %v", got, err)
	}
}

func TestIconTableRejectsBadRows(t *testing.T) {
	s, _ := newStore(t)
	ctx := context.Background()
	for name, tc := range map[string]struct {
		key string
		png []byte
	}{
		"short key":    {"custom_abc", []byte("x")},
		"upper key":    {"custom_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", []byte("x")},
		"path key":     {"custom_../../aaaaaaaaaaaaaaaaaaaaaaaaaaa", []byte("x")},
		"empty blob":   {iconA, []byte{}},
		"oversize":     {iconA, make([]byte, 65537)},
		"wrong prefix": {"xxxxxx__aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", []byte("x")},
	} {
		if _, err := s.PutIcon(ctx, tc.key, tc.png); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
}

func TestPurgeIconsKeepsReferencedAndYoung(t *testing.T) {
	ctx := context.Background()
	clk := clock.NewFake(testNow)
	s, err := Open(ctx, t.TempDir()+"/i.db", clk)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = s.Close() })

	const (
		iconLive    = "custom_11111111111111111111111111111111"
		iconDead    = "custom_22222222222222222222222222222222"
		iconOldTomb = "custom_33333333333333333333333333333333"
		iconYoung   = "custom_44444444444444444444444444444444"
	)
	for _, k := range []string{iconLive, iconDead, iconOldTomb} {
		if _, err := s.PutIcon(ctx, k, []byte("x")); err != nil {
			t.Fatal(err)
		}
	}
	clk.Advance(48 * time.Hour)
	if _, err := s.PutIcon(ctx, iconYoung, []byte("x")); err != nil {
		t.Fatal(err)
	}

	t0 := testNow.Add(-time.Hour)
	live := tracker(trk1, "Live", t0)
	live.Icon = iconLive
	tomb := tracker(trk2, "Gone", t0)
	tomb.Icon = iconOldTomb
	tomb.Deleted = true
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{live, tomb}})

	n, err := s.PurgeIcons(ctx, IconGrace)
	if err != nil || n != 2 {
		t.Fatalf("purged %d, %v; want 2", n, err)
	}
	for k, want := range map[string]bool{iconLive: true, iconDead: false, iconOldTomb: false, iconYoung: true} {
		_, err := s.GetIcon(ctx, k)
		if (err == nil) != want {
			t.Errorf("%s present=%v, want %v", k, err == nil, want)
		}
	}
	if n, _ := s.PurgeIcons(ctx, IconGrace); n != 0 {
		t.Fatalf("second purge removed %d", n)
	}
}

func TestRunCleanupAlsoPurgesIcons(t *testing.T) {
	s, _ := newStore(t)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if _, err := s.PutIcon(ctx, iconB, []byte("x")); err != nil {
		t.Fatal(err)
	}
	s.clock.(*clock.Fake).Advance(48 * time.Hour)
	log, _ := testLogger()
	ticks := make(chan time.Time)
	done := make(chan struct{})
	runCtx, stop := context.WithCancel(ctx)
	go func() {
		defer close(done)
		s.RunCleanup(runCtx, log, time.Hour, ticks)
	}()
	ticks <- time.Time{} // the second run starts only after the first finished
	stop()
	select {
	case <-done:
	case <-ctx.Done():
		t.Fatal("cleanup did not stop")
	}
	if _, err := s.GetIcon(context.Background(), iconB); !errors.Is(err, ErrIconNotFound) {
		t.Fatalf("icon survived cleanup: %v", err)
	}
}

// TestMigration004WithData upgrades a v3 database that holds trackers and events: nothing is
// lost, the icons table exists and is empty.
func TestMigration004WithData(t *testing.T) {
	ctx := context.Background()
	clk := clock.NewFake(testNow)
	path := t.TempDir() + "/v3.db"
	old, err := openAt(ctx, path, clk, 3)
	if err != nil {
		t.Fatal(err)
	}
	ts0 := ts(testNow.Add(-time.Hour))
	for _, q := range []string{
		`INSERT INTO trackers (id, name, icon, color, created_at, updated_at, device_id, server_seq) VALUES ('` + trk1 + `', 'Snus', 'snus', '#112233', '` + ts0 + `', '` + ts0 + `', '` + devA + `', 1)`,
		`UPDATE server_state SET seq = 1`,
	} {
		if _, err := old.db.Exec(q); err != nil {
			t.Fatal(err)
		}
	}
	_ = old.Close()

	s, err := Open(ctx, path, clk)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = s.Close() }()
	if got := s.Applied(); len(got) != 3 || got[0] != 4 || got[1] != 5 || got[2] != 6 {
		t.Fatalf("applied = %v", got)
	}
	var n int
	if err := s.db.QueryRow(`SELECT COUNT(*) FROM icons`).Scan(&n); err != nil || n != 0 {
		t.Fatalf("icons = %d err=%v", n, err)
	}
	if out := pull(t, s, devB, 0); len(out.Trackers) != 1 {
		t.Fatalf("trackers lost: %+v", out)
	}
	if LatestVersion() != 6 {
		t.Fatalf("LatestVersion = %d", LatestVersion())
	}
}
