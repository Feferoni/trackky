package store

import (
	"context"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/model"
)

func TestSyncInsertAndIdempotentResend(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	in := SyncInput{
		DeviceID: devA,
		Trackers: []model.Tracker{tracker(trk1, "Snus", t0)},
		Events:   []model.Event{event(eid(1), trk1, t0, 60, t0), event(eid(2), trk1, t0.Add(time.Minute), 60, t0)},
	}
	out := mustSync(t, s, in)
	if out.Inserted != 3 || out.Updated != 0 || len(out.AcceptedEventIDs) != 2 || len(out.AcceptedTrackerIDs) != 1 {
		t.Fatalf("first sync: %+v", out)
	}
	if len(out.Events) != 0 || len(out.Trackers) != 0 {
		t.Fatalf("own rows must not be echoed: %+v", out)
	}
	if out.Cursor != 3 {
		t.Fatalf("cursor = %d, want 3", out.Cursor)
	}
	in.Since = out.Cursor
	again := mustSync(t, s, in)
	if again.Inserted != 0 || again.Updated != 0 {
		t.Fatalf("resend changed rows: %+v", again)
	}
	if len(again.AcceptedEventIDs) != 2 {
		t.Fatalf("resend must still accept ids: %+v", again)
	}
	if again.Cursor != out.Cursor || len(again.Events) != 0 {
		t.Fatalf("resend moved cursor or echoed: %+v", again)
	}
	if h := s.Health(context.Background()); h.Events != 2 || h.Trackers != 1 {
		t.Fatalf("health %+v", h)
	}
}

func TestSyncLastWriteWins(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	first := mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0)}, Events: []model.Event{event(eid(1), trk1, t0, 0, t0)}})
	cursor := first.Cursor

	tests := []struct {
		name        string
		updatedAt   time.Time
		deleted     bool
		wantUpdated int
		wantEcho    bool // server version sent back because the client's lost
		wantDeleted bool
	}{
		{"newer wins (soft delete)", t0.Add(time.Minute), true, 1, false, true},
		{"older is ignored and winner echoed", t0.Add(-time.Minute), false, 0, true, true},
		{"tie keeps existing, no echo", t0.Add(time.Minute), false, 0, false, true},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			e := event(eid(1), trk1, t0, 0, tc.updatedAt)
			e.Deleted = tc.deleted
			out := mustSync(t, s, SyncInput{DeviceID: devB, Since: cursor, Events: []model.Event{e}})
			cursor = out.Cursor
			if out.Updated != tc.wantUpdated {
				t.Fatalf("updated = %d, want %d", out.Updated, tc.wantUpdated)
			}
			if got := len(out.Events) == 1; got != tc.wantEcho {
				t.Fatalf("echo = %v, want %v (%+v)", got, tc.wantEcho, out.Events)
			}
			if tc.wantEcho && !out.Events[0].Deleted {
				t.Fatalf("echoed row should be the winning (deleted) version: %+v", out.Events[0])
			}
			var deleted int
			if err := s.db.QueryRow(`SELECT deleted FROM events WHERE id = ?`, eid(1)).Scan(&deleted); err != nil {
				t.Fatal(err)
			}
			if (deleted == 1) != tc.wantDeleted {
				t.Fatalf("deleted = %d", deleted)
			}
		})
	}
}

func TestSyncCursorReturnsOtherDevicesRows(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	a1 := mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0)}, Events: []model.Event{event(eid(1), trk1, t0, 0, t0)}})

	// Device B syncs from scratch: sees A's tracker and event.
	b1 := mustSync(t, s, SyncInput{DeviceID: devB})
	if len(b1.Trackers) != 1 || len(b1.Events) != 1 || b1.Events[0].DeviceID != devA {
		t.Fatalf("B first sync: %+v", b1)
	}
	// B syncs again with its cursor and a new event; sees nothing new except nothing of its own.
	b2 := mustSync(t, s, SyncInput{DeviceID: devB, Since: b1.Cursor, Events: []model.Event{event(eid(2), trk1, t0.Add(time.Minute), 0, t0)}})
	if len(b2.Events) != 0 || len(b2.Trackers) != 0 {
		t.Fatalf("B second sync should have no foreign changes: %+v", b2)
	}
	// A syncs with its old cursor: only B's new event comes back.
	a2 := mustSync(t, s, SyncInput{DeviceID: devA, Since: a1.Cursor})
	if len(a2.Events) != 1 || a2.Events[0].ID != eid(2) || a2.Events[0].DeviceID != devB || len(a2.Trackers) != 0 {
		t.Fatalf("A second sync: %+v", a2)
	}
	// With the new cursor nothing is left.
	a3 := mustSync(t, s, SyncInput{DeviceID: devA, Since: a2.Cursor})
	if len(a3.Events) != 0 || a3.Cursor != a2.Cursor {
		t.Fatalf("A third sync: %+v", a3)
	}
}

func TestSyncCursorAheadOfServerResets(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0)}})
	out := mustSync(t, s, SyncInput{DeviceID: devB, Since: 9999})
	if !out.CursorReset || len(out.Trackers) != 1 {
		t.Fatalf("expected reset and full resend: %+v", out)
	}
}

func TestSyncPaging(t *testing.T) {
	s, _ := newStore(t)
	s.pageSize = 2
	t0 := testNow.Add(-time.Hour)
	var evs []model.Event
	for i := 1; i <= 5; i++ {
		evs = append(evs, event(eid(i), trk1, t0.Add(time.Duration(i)*time.Minute), 0, t0))
	}
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0)}, Events: evs})

	var got []string
	var cursor int64
	for pages := 0; pages < 10; pages++ {
		out := mustSync(t, s, SyncInput{DeviceID: devB, Since: cursor})
		for _, e := range out.Events {
			got = append(got, e.ID)
		}
		cursor = out.Cursor
		if !out.HasMore {
			break
		}
	}
	if len(got) != 5 {
		t.Fatalf("paged events = %v, want all 5 exactly once", got)
	}
	seen := map[string]bool{}
	for _, id := range got {
		if seen[id] {
			t.Fatalf("duplicate %s in %v", id, got)
		}
		seen[id] = true
	}
}

func TestSyncUnknownTrackerRollsBackEverything(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	_, err := s.Sync(context.Background(), SyncInput{
		DeviceID: devA,
		Trackers: []model.Tracker{tracker(trk1, "Snus", t0)},
		Events:   []model.Event{event(eid(1), trk1, t0, 0, t0), event(eid(2), trk2, t0, 0, t0)},
	})
	re, ok := IsRefError(err)
	if !ok || re.Field != "events[1].tracker_id" {
		t.Fatalf("err = %v, want RefError for events[1].tracker_id", err)
	}
	if h := s.Health(context.Background()); h.Trackers != 0 || h.Events != 0 {
		t.Fatalf("rollback failed: %+v", h)
	}
}

func TestSyncTrackerUpdate(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0)}})
	upd := tracker(trk1, "Snus 2", t0.Add(time.Minute))
	upd.Archived = true
	upd.CreatedAt = ts(t0.Add(time.Hour)) // created_at is immutable on the server
	out := mustSync(t, s, SyncInput{DeviceID: devB, Trackers: []model.Tracker{upd}})
	if out.Updated != 1 {
		t.Fatalf("updated = %d", out.Updated)
	}
	c := mustSync(t, s, SyncInput{DeviceID: devA})
	if len(c.Trackers) != 1 || c.Trackers[0].Name != "Snus 2" || !c.Trackers[0].Archived || c.Trackers[0].DeviceID != devB || c.Trackers[0].CreatedAt != ts(t0) {
		t.Fatalf("tracker after update: %+v", c.Trackers)
	}
}

func TestLogSyncAndHealth(t *testing.T) {
	s, _ := newStore(t)
	ctx := context.Background()
	if err := s.LogSync(ctx, SyncLogEntry{ReceivedAt: ts(testNow), RequestID: "r1", ClientVersion: "1.0", Result: "error", ErrorCode: "bad_request"}); err != nil {
		t.Fatal(err)
	}
	if err := s.LogSync(ctx, SyncLogEntry{ReceivedAt: ts(testNow), RequestID: "r2", DeviceID: devA, ClientVersion: "1.0", Result: "ok", EventsIn: 3, Inserted: 3}); err != nil {
		t.Fatal(err)
	}
	var dev, code *string
	if err := s.db.QueryRow(`SELECT device_id, error_code FROM sync_log WHERE request_id = 'r1'`).Scan(&dev, &code); err != nil {
		t.Fatal(err)
	}
	if dev != nil || code == nil || *code != "bad_request" {
		t.Fatalf("dev=%v code=%v", dev, code)
	}
	if h := s.Health(ctx); h.SyncLog != 2 || !h.DBOK {
		t.Fatalf("health %+v", h)
	}
	_ = s.Close()
	if h := s.Health(ctx); h.DBOK {
		t.Fatal("health should report db_ok=false after Close")
	}
}
