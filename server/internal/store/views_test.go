package store

import (
	"testing"
	"time"

	_ "time/tzdata" // tests must not depend on the machine's zoneinfo

	"github.com/feferoni/trackky/server/internal/model"
)

func offsetAt(t *testing.T, zone string, at time.Time) int {
	t.Helper()
	loc, err := time.LoadLocation(zone)
	if err != nil {
		t.Fatal(err)
	}
	_, off := at.In(loc).Zone()
	return off / 60
}

func utc(y int, m time.Month, d, h, min int) time.Time {
	return time.Date(y, m, d, h, min, 0, 0, time.UTC)
}

type localRow struct {
	LocalDatetime string
	Date          string
	Hour          int
	Weekday       int
}

func localRows(t *testing.T, s *Store) map[string]localRow {
	t.Helper()
	rows, err := s.db.Query(`SELECT id, local_datetime, date, hour, weekday FROM events_local`)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = rows.Close() }()
	out := map[string]localRow{}
	for rows.Next() {
		var id string
		var r localRow
		if err := rows.Scan(&id, &r.LocalDatetime, &r.Date, &r.Hour, &r.Weekday); err != nil {
			t.Fatal(err)
		}
		out[id] = r
	}
	return out
}

func TestEventsLocal(t *testing.T) {
	tests := []struct {
		name   string
		at     time.Time
		offset func(*testing.T, time.Time) int
		want   localRow
	}{
		{"midnight UTC, UTC", utc(2026, 6, 1, 0, 0), func(*testing.T, time.Time) int { return 0 }, localRow{"2026-06-01 00:00:00", "2026-06-01", 0, 1}},
		{"23:59 UTC, UTC", utc(2026, 6, 1, 23, 59), func(*testing.T, time.Time) int { return 0 }, localRow{"2026-06-01 23:59:00", "2026-06-01", 23, 1}},
		{"23:30 UTC with +60 crosses midnight", utc(2026, 6, 1, 23, 30), func(*testing.T, time.Time) int { return 60 }, localRow{"2026-06-02 00:30:00", "2026-06-02", 0, 2}},
		{"00:30 UTC with -300 is previous day", utc(2026, 6, 7, 0, 30), func(*testing.T, time.Time) int { return -300 }, localRow{"2026-06-06 19:30:00", "2026-06-06", 19, 6}},
		{"half-hour offset +330", utc(2026, 6, 1, 20, 0), func(*testing.T, time.Time) int { return 330 }, localRow{"2026-06-02 01:30:00", "2026-06-02", 1, 2}},
		{"Sunday weekday is 0", utc(2026, 6, 7, 12, 0), func(*testing.T, time.Time) int { return 0 }, localRow{"2026-06-07 12:00:00", "2026-06-07", 12, 0}},
		// Europe/Stockholm spring forward: 2026-03-29 01:00 UTC (+60 -> +120).
		{"Stockholm before spring forward", utc(2026, 3, 29, 0, 30), func(t *testing.T, at time.Time) int { return offsetAt(t, "Europe/Stockholm", at) }, localRow{"2026-03-29 01:30:00", "2026-03-29", 1, 0}},
		{"Stockholm after spring forward", utc(2026, 3, 29, 1, 30), func(t *testing.T, at time.Time) int { return offsetAt(t, "Europe/Stockholm", at) }, localRow{"2026-03-29 03:30:00", "2026-03-29", 3, 0}},
		{"Stockholm night before spring forward", utc(2026, 3, 28, 23, 30), func(t *testing.T, at time.Time) int { return offsetAt(t, "Europe/Stockholm", at) }, localRow{"2026-03-29 00:30:00", "2026-03-29", 0, 0}},
		// Fall back: 2026-10-25 01:00 UTC (+120 -> +60); the local hour 02:xx happens twice.
		{"Stockholm first 02:30 (summer time)", utc(2026, 10, 25, 0, 30), func(t *testing.T, at time.Time) int { return offsetAt(t, "Europe/Stockholm", at) }, localRow{"2026-10-25 02:30:00", "2026-10-25", 2, 0}},
		{"Stockholm second 02:30 (winter time)", utc(2026, 10, 25, 1, 30), func(t *testing.T, at time.Time) int { return offsetAt(t, "Europe/Stockholm", at) }, localRow{"2026-10-25 02:30:00", "2026-10-25", 2, 0}},
		{"Stockholm 23:30 local on fall-back day", utc(2026, 10, 25, 22, 30), func(t *testing.T, at time.Time) int { return offsetAt(t, "Europe/Stockholm", at) }, localRow{"2026-10-25 23:30:00", "2026-10-25", 23, 0}},
	}
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	var evs []model.Event
	for i, tc := range tests {
		evs = append(evs, event(eid(i+1), trk1, tc.at, tc.offset(t, tc.at), t0))
	}
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0)}, Events: evs})
	got := localRows(t, s)
	for i, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			if g := got[eid(i+1)]; g != tc.want {
				t.Fatalf("got %+v, want %+v", g, tc.want)
			}
		})
	}
}

func TestEventsLocalExcludesDeleted(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	del := event(eid(2), trk1, utc(2026, 6, 1, 9, 0), 0, t0)
	del.Deleted = true
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0)},
		Events: []model.Event{event(eid(1), trk1, utc(2026, 6, 1, 8, 0), 0, t0), del}})
	if got := localRows(t, s); len(got) != 1 {
		t.Fatalf("rows = %v, want only the non-deleted event", got)
	}
}

func TestDailyCountsAndLastEventPerDay(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	stockholm := func(at time.Time) int { return offsetAt(t, "Europe/Stockholm", at) }
	at := []time.Time{
		utc(2026, 6, 1, 6, 0),   // 08:00 local on 06-01 (+120)
		utc(2026, 6, 1, 21, 59), // 23:59 local on 06-01
		utc(2026, 6, 1, 22, 1),  // 00:01 local on 06-02
		utc(2026, 6, 2, 10, 0),  // 12:00 local on 06-02
	}
	var evs []model.Event
	for i, a := range at {
		evs = append(evs, event(eid(i+1), trk1, a, stockholm(a), t0))
	}
	// A second tracker, same day, must be grouped separately.
	evs = append(evs, event(eid(10), trk2, utc(2026, 6, 1, 7, 0), 120, t0))
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0), tracker(trk2, "Coffee", t0)}, Events: evs})

	type key struct{ tracker, date string }
	counts := map[key]int{}
	rows, err := s.db.Query(`SELECT tracker, date, count FROM daily_counts`)
	if err != nil {
		t.Fatal(err)
	}
	for rows.Next() {
		var k key
		var c int
		if err := rows.Scan(&k.tracker, &k.date, &c); err != nil {
			t.Fatal(err)
		}
		counts[k] = c
	}
	_ = rows.Close()
	wantCounts := map[key]int{{"Snus", "2026-06-01"}: 2, {"Snus", "2026-06-02"}: 2, {"Coffee", "2026-06-01"}: 1}
	if len(counts) != len(wantCounts) {
		t.Fatalf("counts = %v, want %v", counts, wantCounts)
	}
	for k, v := range wantCounts {
		if counts[k] != v {
			t.Errorf("count %v = %d, want %d", k, counts[k], v)
		}
	}

	last := map[key]string{}
	rows, err = s.db.Query(`SELECT tracker, date, local_time FROM last_event_per_day`)
	if err != nil {
		t.Fatal(err)
	}
	for rows.Next() {
		var k key
		var lt string
		if err := rows.Scan(&k.tracker, &k.date, &lt); err != nil {
			t.Fatal(err)
		}
		last[k] = lt
	}
	_ = rows.Close()
	wantLast := map[key]string{
		{"Snus", "2026-06-01"}:   "23:59:00", // 23:59 is the last of the day...
		{"Snus", "2026-06-02"}:   "12:00:00", // ...and 00:01 belongs to the next day
		{"Coffee", "2026-06-01"}: "09:00:00",
	}
	for k, v := range wantLast {
		if last[k] != v {
			t.Errorf("last %v = %q, want %q", k, last[k], v)
		}
	}
	if len(last) != len(wantLast) {
		t.Fatalf("last = %v", last)
	}
}

func TestMixedOffsetsSameInstantDifferentDays(t *testing.T) {
	// Same UTC instant logged at home (+120) and while travelling (-420): each event uses its own offset.
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	at := utc(2026, 6, 1, 5, 0)
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0)},
		Events: []model.Event{event(eid(1), trk1, at, 120, t0), event(eid(2), trk1, at, -420, t0)}})
	got := localRows(t, s)
	if got[eid(1)].Date != "2026-06-01" || got[eid(1)].Hour != 7 {
		t.Fatalf("home: %+v", got[eid(1)])
	}
	if got[eid(2)].Date != "2026-05-31" || got[eid(2)].Hour != 22 {
		t.Fatalf("travel: %+v", got[eid(2)])
	}
}
