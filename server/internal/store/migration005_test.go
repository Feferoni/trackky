package store

import (
	"context"
	"path/filepath"
	"reflect"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/clock"
)

func TestMigration005WithData(t *testing.T) {
	ctx := context.Background()
	clk := clock.NewFake(testNow)
	path := filepath.Join(t.TempDir(), "old.db")
	old, err := openAt(ctx, path, clk, 4)
	if err != nil {
		t.Fatal(err)
	}
	ts0 := ts(testNow.Add(-time.Hour))
	for _, q := range []string{
		`INSERT INTO trackers (id, name, icon, color, created_at, updated_at, device_id, server_seq) VALUES ('` + trk1 + `', 'Snus', 'snus', '#112233', '` + ts0 + `', '` + ts0 + `', '` + devA + `', 1)`,
		`INSERT INTO events (id, tracker_id, timestamp_utc, utc_offset_minutes, source, created_at, updated_at, device_id, server_seq) VALUES ('` + eid(1) + `', '` + trk1 + `', '` + ts0 + `', 60, 'app', '` + ts0 + `', '` + ts0 + `', '` + devA + `', 2)`,
		`INSERT INTO events (id, tracker_id, timestamp_utc, utc_offset_minutes, source, deleted, created_at, updated_at, device_id, server_seq) VALUES ('` + eid(2) + `', '` + trk1 + `', '` + ts0 + `', 120, 'tile', 1, '` + ts0 + `', '` + ts0 + `', '` + devA + `', 3)`,
		`UPDATE server_state SET seq = 3`,
	} {
		if _, err := old.db.Exec(q); err != nil {
			t.Fatal(err)
		}
	}
	type row struct {
		ID, Tracker, TS, Source, Created, Updated, Device string
		Offset, Deleted                                   int
		Seq                                               int64
	}
	readEvents := func(s *Store) []row {
		rows, err := s.db.Query(`SELECT id, tracker_id, timestamp_utc, utc_offset_minutes, source, deleted, created_at, updated_at, device_id, server_seq FROM events ORDER BY id`)
		if err != nil {
			t.Fatal(err)
		}
		defer func() { _ = rows.Close() }()
		var out []row
		for rows.Next() {
			var r row
			if err := rows.Scan(&r.ID, &r.Tracker, &r.TS, &r.Offset, &r.Source, &r.Deleted, &r.Created, &r.Updated, &r.Device, &r.Seq); err != nil {
				t.Fatal(err)
			}
			out = append(out, r)
		}
		return out
	}
	readView := func(s *Store) [][]any {
		var out [][]any
		for _, q := range []string{
			`SELECT id, tracker, date, hour, weekday, source FROM events_local ORDER BY id`,
			`SELECT tracker_id, tracker, date, count FROM daily_counts`,
			`SELECT tracker_id, tracker, date, local_time FROM last_event_per_day`,
		} {
			rows, err := s.db.Query(q)
			if err != nil {
				t.Fatal(err)
			}
			cols, _ := rows.Columns()
			for rows.Next() {
				vals := make([]any, len(cols))
				ptrs := make([]any, len(cols))
				for i := range vals {
					ptrs[i] = &vals[i]
				}
				if err := rows.Scan(ptrs...); err != nil {
					t.Fatal(err)
				}
				out = append(out, vals)
			}
			_ = rows.Close()
		}
		return out
	}
	beforeEvents := readEvents(old)
	beforeViews := readView(old)
	_ = old.Close()

	s, err := Open(ctx, path, clk)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = s.Close() }()
	if got := s.Applied(); len(got) != 2 || got[0] != 5 || got[1] != 6 {
		t.Fatalf("applied = %v", got)
	}
	if got := readEvents(s); len(beforeEvents) != 2 || !reflect.DeepEqual(got, beforeEvents) {
		t.Fatalf("events changed:\n got: %+v\nwant: %+v", got, beforeEvents)
	}
	if got := readView(s); len(beforeViews) == 0 || !reflect.DeepEqual(got, beforeViews) {
		t.Fatalf("views changed:\n got: %v\nwant: %v", got, beforeViews)
	}
	var idx int
	if err := s.db.QueryRow(`SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND tbl_name = 'events' AND name IN ('idx_events_server_seq', 'idx_events_tracker_time', 'idx_events_deleted_updated')`).Scan(&idx); err != nil || idx != 3 {
		t.Fatalf("indexes = %d err=%v", idx, err)
	}

	insert := `INSERT INTO events (id, tracker_id, timestamp_utc, utc_offset_minutes, source, created_at, updated_at, device_id, server_seq) VALUES (?, ?, ?, 60, ?, ?, ?, ?, 4)`
	if _, err := s.db.Exec(insert, eid(3), trk1, ts0, "notification", ts0, ts0, devA); err != nil {
		t.Fatalf("notification event rejected: %v", err)
	}
	if _, err := s.db.Exec(insert, eid(4), trk1, ts0, "watch", ts0, ts0, devA); err == nil {
		t.Fatal("unknown source accepted")
	}
	var n int
	if err := s.db.QueryRow(`SELECT count FROM daily_counts`).Scan(&n); err != nil || n != 2 {
		t.Fatalf("daily count = %d err=%v", n, err)
	}
}
