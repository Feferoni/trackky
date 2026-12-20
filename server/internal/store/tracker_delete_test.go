package store

import (
	"context"
	"path/filepath"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/model"
)

func tomb(id string, updated time.Time) model.Tracker {
	t := tracker(id, "Snus", updated)
	t.Deleted = true
	return t
}

func pull(t *testing.T, s *Store, dev string, since int64) SyncOutput {
	t.Helper()
	return mustSync(t, s, SyncInput{DeviceID: dev, Since: since})
}

func TestTrackerTombstoneMerge(t *testing.T) {
	t0 := testNow.Add(-48 * time.Hour)
	tests := []struct {
		name        string
		incoming    func() model.Tracker
		wantDeleted bool
		wantName    string
		wantEcho    bool // stored row returned in changes to the pusher
	}{
		{"newer tombstone deletes", func() model.Tracker { return tomb(trk1, t0.Add(time.Minute)) }, true, "Snus", false},
		{"older tombstone loses", func() model.Tracker { return tomb(trk1, t0.Add(-time.Minute)) }, false, "Snus", true},
		{"equal tombstone keeps existing", func() model.Tracker { return tomb(trk1, t0) }, false, "Snus", false},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			s, _ := newStore(t)
			first := mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0)}})
			out := mustSync(t, s, SyncInput{DeviceID: devB, Since: first.Cursor, Trackers: []model.Tracker{tc.incoming()}})
			if len(out.AcceptedTrackerIDs) != 1 {
				t.Fatalf("accepted = %v", out.AcceptedTrackerIDs)
			}
			if got := len(out.Trackers) == 1; got != tc.wantEcho {
				t.Fatalf("echo = %v, want %v (%+v)", got, tc.wantEcho, out.Trackers)
			}
			all := pull(t, s, devA, 0)
			if len(all.Trackers) != 1 || all.Trackers[0].Deleted != tc.wantDeleted {
				t.Fatalf("stored = %+v, want deleted=%v", all.Trackers, tc.wantDeleted)
			}
		})
	}
}

func TestTrackerTombstoneIsFinal(t *testing.T) {
	t0 := testNow.Add(-48 * time.Hour)
	tests := []struct {
		name     string
		incoming func() model.Tracker
	}{
		{"newer resurrect", func() model.Tracker { return tracker(trk1, "Back", t0.Add(time.Hour)) }},
		{"equal resurrect", func() model.Tracker { return tracker(trk1, "Back", t0.Add(time.Minute)) }},
		{"older resurrect", func() model.Tracker { return tracker(trk1, "Back", t0) }},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			s, _ := newStore(t)
			mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0)}})
			prev := mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tomb(trk1, t0.Add(time.Minute))}})
			out := mustSync(t, s, SyncInput{DeviceID: devB, Since: prev.Cursor, Trackers: []model.Tracker{tc.incoming()}})
			if out.Inserted != 0 || out.Updated != 0 {
				t.Fatalf("resurrect changed rows: %+v", out)
			}
			if len(out.AcceptedTrackerIDs) != 1 || len(out.Trackers) != 1 || !out.Trackers[0].Deleted || out.Trackers[0].Name != "Snus" {
				t.Fatalf("tombstone not returned: %+v", out)
			}
		})
	}
}

func TestTrackerTombstoneCascadesToEvents(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-48 * time.Hour)
	at := t0.Add(time.Hour)
	already := event(eid(2), trk1, at, 60, t0)
	already.Deleted = true
	first := mustSync(t, s, SyncInput{DeviceID: devA,
		Trackers: []model.Tracker{tracker(trk1, "Snus", t0), tracker(trk2, "Coffee", t0)},
		Events:   []model.Event{event(eid(1), trk1, at, 60, t0), already, event(eid(3), trk2, at, 60, t0)}})
	del := tomb(trk1, t0.Add(time.Hour))
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{del}})

	c := pull(t, s, devB, first.Cursor) // normal pull learns about the cascade
	if len(c.Trackers) != 1 || !c.Trackers[0].Deleted {
		t.Fatalf("trackers = %+v", c.Trackers)
	}
	if len(c.Events) != 1 || c.Events[0].ID != eid(1) || !c.Events[0].Deleted || c.Events[0].UpdatedAt != del.UpdatedAt {
		t.Fatalf("events = %+v", c.Events)
	}
	all := pull(t, s, devB, 0)
	for _, e := range all.Events {
		if e.TrackerID == trk1 && !e.Deleted {
			t.Fatalf("live event of deleted tracker: %+v", e)
		}
		if e.TrackerID == trk2 && e.Deleted {
			t.Fatalf("event of other tracker deleted: %+v", e)
		}
	}
	// A late event for the deleted tracker is stored as a tombstone.
	mustSync(t, s, SyncInput{DeviceID: devB, Events: []model.Event{event(eid(9), trk1, at, 60, t0.Add(2*time.Hour))}})
	var del9 int
	if err := s.db.QueryRow(`SELECT deleted FROM events WHERE id = ?`, eid(9)).Scan(&del9); err != nil || del9 != 1 {
		t.Fatalf("late event deleted=%d err=%v", del9, err)
	}
}

func TestTombstonedTrackerHiddenFromHealthAndViews(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-48 * time.Hour)
	at := t0.Add(time.Hour)
	mustSync(t, s, SyncInput{DeviceID: devA,
		Trackers: []model.Tracker{tracker(trk1, "Snus", t0), tracker(trk2, "Coffee", t0)},
		Events:   []model.Event{event(eid(1), trk1, at, 60, t0), event(eid(2), trk2, at, 60, t0)}})
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tomb(trk1, t0.Add(time.Hour))}})
	h := s.Health(context.Background())
	if h.Trackers != 1 || h.Events != 1 {
		t.Fatalf("health = %+v", h)
	}
	for _, view := range []string{"events_local", "daily_counts", "last_event_per_day"} {
		var n int
		if err := s.db.QueryRow(`SELECT COUNT(*) FROM `+view+` WHERE tracker_id = ?`, trk1).Scan(&n); err != nil || n != 0 {
			t.Errorf("%s shows deleted tracker: n=%d err=%v", view, n, err)
		}
		if err := s.db.QueryRow(`SELECT COUNT(*) FROM `+view+` WHERE tracker_id = ?`, trk2).Scan(&n); err != nil || n != 1 {
			t.Errorf("%s lost live tracker: n=%d err=%v", view, n, err)
		}
	}
	// Even if an event row were not tombstoned, the view must hide it (defence in depth).
	if _, err := s.db.Exec(`UPDATE events SET deleted = 0 WHERE id = ?`, eid(1)); err != nil {
		t.Fatal(err)
	}
	var n int
	if err := s.db.QueryRow(`SELECT COUNT(*) FROM events_local WHERE tracker_id = ?`, trk1).Scan(&n); err != nil || n != 0 {
		t.Fatalf("view leaked event of deleted tracker: n=%d err=%v", n, err)
	}
}

func TestPurgeTombstonesBoundary(t *testing.T) {
	const day = 24 * time.Hour
	retention := 30 * day
	tests := []struct {
		name      string
		age       time.Duration
		wantGone  bool
		wantCount int64
	}{
		{"29 days kept", 29 * day, false, 0},
		{"exactly 30 days kept", 30 * day, false, 0},
		{"30 days and 1 ms purged", 30*day + time.Millisecond, true, 1},
		{"31 days purged", 31 * day, true, 1},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			s, _ := newStore(t)
			at := testNow.Add(-100 * day)
			tombAt := testNow.Add(-tc.age)
			mustSync(t, s, SyncInput{DeviceID: devA,
				Trackers: []model.Tracker{tracker(trk1, "Snus", at), tracker(trk2, "Coffee", at)},
				Events:   []model.Event{event(eid(1), trk1, at, 60, at), event(eid(2), trk2, at, 60, at)}})
			mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tomb(trk1, tombAt)}})
			res, err := s.PurgeTombstones(context.Background(), retention)
			if err != nil {
				t.Fatal(err)
			}
			if res.Trackers != tc.wantCount || res.Events != tc.wantCount {
				t.Fatalf("res = %+v, want %d each", res, tc.wantCount)
			}
			var trackers, events int
			_ = s.db.QueryRow(`SELECT COUNT(*) FROM trackers WHERE id = ?`, trk1).Scan(&trackers)
			_ = s.db.QueryRow(`SELECT COUNT(*) FROM events WHERE tracker_id = ?`, trk1).Scan(&events)
			if (trackers == 0) != tc.wantGone || (events == 0) != tc.wantGone {
				t.Fatalf("trackers=%d events=%d, wantGone=%v", trackers, events, tc.wantGone)
			}
			_ = s.db.QueryRow(`SELECT COUNT(*) FROM events WHERE tracker_id = ?`, trk2).Scan(&events)
			if events != 1 {
				t.Fatalf("live tracker's event was purged")
			}
		})
	}
}

func TestPurgeRemovesOldEventTombstonesOfLiveTracker(t *testing.T) {
	s, _ := newStore(t)
	old := testNow.Add(-40 * 24 * time.Hour)
	del := event(eid(1), trk1, old, 60, old)
	del.Deleted = true
	fresh := event(eid(2), trk1, old, 60, testNow.Add(-time.Hour))
	fresh.Deleted = true
	live := event(eid(3), trk1, old, 60, old)
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", old)}, Events: []model.Event{del, fresh, live}})
	res, err := s.PurgeTombstones(context.Background(), 30*24*time.Hour)
	if err != nil || res.Events != 1 || res.Trackers != 0 {
		t.Fatalf("res=%+v err=%v", res, err)
	}
}

func TestPurgedIDIsTreatedAsNew(t *testing.T) {
	s, _ := newStore(t)
	old := testNow.Add(-60 * 24 * time.Hour)
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tomb(trk1, old)}})
	if _, err := s.PurgeTombstones(context.Background(), 30*24*time.Hour); err != nil {
		t.Fatal(err)
	}
	out := mustSync(t, s, SyncInput{DeviceID: devB, Trackers: []model.Tracker{tracker(trk1, "Snus", old)}})
	if out.Inserted != 1 {
		t.Fatalf("inserted = %d, want 1", out.Inserted)
	}
}

func TestRunCleanup(t *testing.T) {
	s, _ := newStore(t)
	old := testNow.Add(-60 * 24 * time.Hour)
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tomb(trk1, old)}})
	ctx, cancel := context.WithCancel(context.Background())
	ticks := make(chan time.Time)
	done := make(chan struct{})
	logger, buf := testLogger()
	go func() { defer close(done); s.RunCleanup(ctx, logger, 30*24*time.Hour, ticks) }()
	// A second tick can only be received after the startup purge finished.
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tomb(trk2, old)}})
	ticks <- testNow
	ticks <- testNow // received once the tick-triggered purge loop is back at select
	cancel()
	<-done
	var n int
	if err := s.db.QueryRow(`SELECT COUNT(*) FROM trackers`).Scan(&n); err != nil || n != 0 {
		t.Fatalf("trackers left: %d err=%v", n, err)
	}
	if got := buf.String(); !containsAll(got, "tombstone cleanup", "trackers_removed") {
		t.Fatalf("log = %s", got)
	}
}

func TestMigration003WithData(t *testing.T) {
	ctx := context.Background()
	clk := clock.NewFake(testNow)
	path := filepath.Join(t.TempDir(), "old.db")
	old, err := openAt(ctx, path, clk, 2)
	if err != nil {
		t.Fatal(err)
	}
	ts0 := ts(testNow.Add(-time.Hour))
	for _, q := range []string{
		`INSERT INTO trackers (id, name, icon, color, created_at, updated_at, device_id, server_seq) VALUES ('` + trk1 + `', 'Snus', 'snus', '#112233', '` + ts0 + `', '` + ts0 + `', '` + devA + `', 1)`,
		`INSERT INTO events (id, tracker_id, timestamp_utc, utc_offset_minutes, source, created_at, updated_at, device_id, server_seq) VALUES ('` + eid(1) + `', '` + trk1 + `', '` + ts0 + `', 60, 'app', '` + ts0 + `', '` + ts0 + `', '` + devA + `', 2)`,
		`UPDATE server_state SET seq = 2`,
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
	if got := s.Applied(); len(got) != 4 || got[0] != 3 || got[1] != 4 || got[2] != 5 || got[3] != 6 {
		t.Fatalf("applied = %v", got)
	}
	var deleted int
	if err := s.db.QueryRow(`SELECT deleted FROM trackers WHERE id = ?`, trk1).Scan(&deleted); err != nil || deleted != 0 {
		t.Fatalf("deleted = %d err=%v", deleted, err)
	}
	var n int
	if err := s.db.QueryRow(`SELECT COUNT(*) FROM events_local`).Scan(&n); err != nil || n != 1 {
		t.Fatalf("events_local = %d err=%v", n, err)
	}
	out := pull(t, s, devB, 0)
	if len(out.Trackers) != 1 || out.Trackers[0].Deleted || len(out.Events) != 1 {
		t.Fatalf("pull after migration: %+v", out)
	}
}
