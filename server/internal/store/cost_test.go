package store

import (
	"context"
	"path/filepath"
	"reflect"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/model"
)

const (
	fidPrice = "f0000001-0000-4000-8000-000000000001"
	fidPouch = "f0000001-0000-4000-8000-000000000002"
	fidNote  = "f0000001-0000-4000-8000-000000000003"
)

func str(s string) *string { return &s }
func i64(n int64) *int64   { return &n }

func snusFields() []model.Field {
	return []model.Field{
		{ID: fidPrice, Name: "Price per box", Kind: model.KindMoney, Value: "46"},
		{ID: fidPouch, Name: "Pouches per box", Kind: model.KindNumber, Value: "20"},
		{ID: fidNote, Name: "Note", Kind: model.KindText, Value: "from the kiosk"},
	}
}

func snusFormula() *model.Group {
	return &model.Group{Items: []model.Item{{Field: str(fidPrice)}, {Op: str(model.OpDiv)}, {Field: str(fidPouch)}}}
}

func withCost(tr model.Tracker, fields []model.Field, f *model.Group) model.Tracker {
	tr.Fields, tr.CostFormula = fields, f
	tr.FieldsPresent, tr.FormulaPresent = true, true
	return tr
}

func TestTrackerFieldsAndFormulaRoundTrip(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{
		withCost(tracker(trk1, "Snus", t0), snusFields(), snusFormula()),
		tracker(trk2, "Plain", t0),
	}})
	out := pull(t, s, devB, 0)
	byID := map[string]model.Tracker{}
	for _, tr := range out.Trackers {
		byID[tr.ID] = tr
	}
	if got := byID[trk1]; !reflect.DeepEqual(got.Fields, snusFields()) || !reflect.DeepEqual(got.CostFormula, snusFormula()) {
		t.Fatalf("round trip: %+v", got)
	}
	if got := byID[trk2]; got.Fields == nil || len(got.Fields) != 0 || got.CostFormula != nil {
		t.Fatalf("tracker without cost: %+v", got)
	}
}

func TestAbsentKeysKeepStoredFieldsAndFormula(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{withCost(tracker(trk1, "Snus", t0), snusFields(), snusFormula())}})

	// An old client renames the tracker: no keys, so nothing changes.
	renamed := tracker(trk1, "Snus 2", t0.Add(time.Minute))
	mustSync(t, s, SyncInput{DeviceID: devB, Trackers: []model.Tracker{renamed}})
	got := pull(t, s, devA, 0).Trackers[0]
	if got.Name != "Snus 2" || !reflect.DeepEqual(got.Fields, snusFields()) || !reflect.DeepEqual(got.CostFormula, snusFormula()) {
		t.Fatalf("absent keys changed the stored values: %+v", got)
	}

	// Explicit keys replace: new fields and an explicit null formula.
	next := withCost(tracker(trk1, "Snus 2", t0.Add(2*time.Minute)), snusFields()[:1], nil)
	mustSync(t, s, SyncInput{DeviceID: devB, Trackers: []model.Tracker{next}})
	got = pull(t, s, devA, 0).Trackers[0]
	if len(got.Fields) != 1 || got.CostFormula != nil {
		t.Fatalf("explicit keys ignored: %+v", got)
	}

	// An older write loses, fields included.
	older := withCost(tracker(trk1, "Old", t0), snusFields(), snusFormula())
	mustSync(t, s, SyncInput{DeviceID: devB, Trackers: []model.Tracker{older}})
	got = pull(t, s, devA, 0).Trackers[0]
	if len(got.Fields) != 1 || got.CostFormula != nil || got.Name != "Snus 2" {
		t.Fatalf("older write won: %+v", got)
	}
}

func costEvent(n int, at time.Time, micros *int64, cur *string) model.Event {
	e := event(eid(n), trk1, at, 60, at)
	e.CostMicros, e.Currency, e.CostPresent = micros, cur, true
	return e
}

func TestEventCostRoundTripAndOldClientUpdate(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	noKeys := event(eid(2), trk1, t0, 60, t0) // an old client's event: CostPresent false
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{tracker(trk1, "Snus", t0)},
		Events: []model.Event{costEvent(1, t0, i64(2300000), str("SEK")), noKeys}})
	out := pull(t, s, devB, 0)
	byID := map[string]model.Event{}
	for _, e := range out.Events {
		byID[e.ID] = e
	}
	if e := byID[eid(1)]; e.CostMicros == nil || *e.CostMicros != 2300000 || *e.Currency != "SEK" {
		t.Fatalf("cost lost: %+v", e)
	}
	if e := byID[eid(2)]; e.CostMicros != nil || e.Currency != nil {
		t.Fatalf("event without keys got a cost: %+v", e)
	}
	// An old client deletes event 1 (no cost keys): the cost stays.
	del := event(eid(1), trk1, t0, 60, t0.Add(time.Minute))
	del.Deleted = true
	mustSync(t, s, SyncInput{DeviceID: devB, Events: []model.Event{del}})
	e := pull(t, s, devA, 0).Events
	for _, ev := range e {
		if ev.ID == eid(1) && (!ev.Deleted || ev.CostMicros == nil || *ev.CostMicros != 2300000) {
			t.Fatalf("old-client update lost the cost: %+v", ev)
		}
	}
	// A client that sends the keys replaces them.
	upd := costEvent(1, t0, nil, nil)
	upd.UpdatedAt = ts(t0.Add(2 * time.Minute))
	mustSync(t, s, SyncInput{DeviceID: devB, Events: []model.Event{upd}})
	for _, ev := range pull(t, s, devA, 0).Events {
		if ev.ID == eid(1) && ev.CostMicros != nil {
			t.Fatalf("explicit null ignored: %+v", ev)
		}
	}
}

func TestDailyCostView(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	day1 := utc(2026, 6, 1, 10, 0)
	day1late := utc(2026, 6, 1, 23, 30) // +60 offset: local date 2026-06-02
	day2 := utc(2026, 6, 2, 10, 0)
	trs := []model.Tracker{tracker(trk1, "Snus", t0), tracker(trk2, "Gone", t0)}
	evs := []model.Event{
		costEvent(1, day1, i64(2300000), str("SEK")),
		costEvent(2, day1.Add(time.Hour), i64(2300000), str("SEK")),
		costEvent(3, day1.Add(2*time.Hour), i64(1000000), str("EUR")),
		costEvent(4, day1late, i64(5000000), str("SEK")),
		costEvent(5, day2, i64(7000000), str("SEK")),
		costEvent(6, day2.Add(time.Hour), nil, nil), // no cost: not in daily_cost
		costEvent(7, day2.Add(2*time.Hour), i64(9000000), str("SEK")),
	}
	evs[6].Deleted = true // deleted: excluded
	other := costEvent(8, day1, i64(4000000), str("SEK"))
	other.TrackerID = trk2
	evs = append(evs, other)
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: trs, Events: evs})
	gone := tracker(trk2, "Gone", t0.Add(time.Minute))
	gone.Deleted = true
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{gone}})

	rows, err := s.db.Query(`SELECT tracker_id, tracker, date, currency, cost_micros, count FROM daily_cost ORDER BY date, currency`)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = rows.Close() }()
	type row struct {
		Tracker, Name, Date, Cur string
		Micros, Count            int64
	}
	var got []row
	for rows.Next() {
		var r row
		if err := rows.Scan(&r.Tracker, &r.Name, &r.Date, &r.Cur, &r.Micros, &r.Count); err != nil {
			t.Fatal(err)
		}
		got = append(got, r)
	}
	want := []row{
		{trk1, "Snus", "2026-06-01", "EUR", 1000000, 1},
		{trk1, "Snus", "2026-06-01", "SEK", 4600000, 2},
		{trk1, "Snus", "2026-06-02", "SEK", 12000000, 2}, // day1late (local 06-02) + day2
	}
	// events_local uses each event's own offset (60 for all test events).
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("daily_cost:\n got: %+v\nwant: %+v", got, want)
	}
	var n int
	if err := s.db.QueryRow(`SELECT COUNT(*) FROM events_local WHERE currency IS NULL`).Scan(&n); err != nil || n != 1 {
		t.Fatalf("events_local null-currency rows = %d err=%v", n, err)
	}
}

func TestTrackerFieldsView(t *testing.T) {
	s, _ := newStore(t)
	t0 := testNow.Add(-time.Hour)
	fields := append(snusFields(), model.Field{ID: "f0000001-0000-4000-8000-000000000004", Name: "Unset", Kind: model.KindNumber, Value: ""})
	gone := withCost(tracker(trk2, "Gone", t0), snusFields(), nil)
	gone.Deleted = true
	mustSync(t, s, SyncInput{DeviceID: devA, Trackers: []model.Tracker{withCost(tracker(trk1, "Snus", t0), fields, snusFormula()), gone}})
	rows, err := s.db.Query(`SELECT tracker_id, tracker, field_id, field, kind, value_text, value_num, position FROM tracker_fields ORDER BY tracker_id, position`)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = rows.Close() }()
	type row struct {
		Tracker, Name, ID, Field, Kind, Text string
		Num                                  *float64
		Pos                                  int
	}
	var got []row
	for rows.Next() {
		var r row
		if err := rows.Scan(&r.Tracker, &r.Name, &r.ID, &r.Field, &r.Kind, &r.Text, &r.Num, &r.Pos); err != nil {
			t.Fatal(err)
		}
		got = append(got, r)
	}
	f := func(v float64) *float64 { return &v }
	want := []row{
		{trk1, "Snus", fidPrice, "Price per box", "money", "46", f(46), 0},
		{trk1, "Snus", fidPouch, "Pouches per box", "number", "20", f(20), 1},
		{trk1, "Snus", fidNote, "Note", "text", "from the kiosk", nil, 2},
		{trk1, "Snus", "f0000001-0000-4000-8000-000000000004", "Unset", "number", "", nil, 3},
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("tracker_fields:\n got: %+v\nwant: %+v", got, want)
	}
}

// TestMigration006WithData upgrades a v5 database that holds data: old rows survive with null cost,
// empty fields and no formula, and the views work.
func TestMigration006WithData(t *testing.T) {
	ctx := context.Background()
	clk := clock.NewFake(testNow)
	path := filepath.Join(t.TempDir(), "v5.db")
	old, err := openAt(ctx, path, clk, 5)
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
	if got := s.Applied(); len(got) != 1 || got[0] != 6 {
		t.Fatalf("applied = %v", got)
	}
	var fields string
	var formula, currency any
	var micros any
	if err := s.db.QueryRow(`SELECT fields, cost_formula FROM trackers`).Scan(&fields, &formula); err != nil || fields != "[]" || formula != nil {
		t.Fatalf("tracker = %q %v err=%v", fields, formula, err)
	}
	if err := s.db.QueryRow(`SELECT cost_micros, currency FROM events`).Scan(&micros, &currency); err != nil || micros != nil || currency != nil {
		t.Fatalf("event = %v %v err=%v", micros, currency, err)
	}
	var n int
	if err := s.db.QueryRow(`SELECT count FROM daily_counts`).Scan(&n); err != nil || n != 1 {
		t.Fatalf("daily_counts = %d err=%v", n, err)
	}
	if err := s.db.QueryRow(`SELECT COUNT(*) FROM daily_cost`).Scan(&n); err != nil || n != 0 {
		t.Fatalf("daily_cost = %d err=%v", n, err)
	}
	if err := s.db.QueryRow(`SELECT COUNT(*) FROM tracker_fields`).Scan(&n); err != nil || n != 0 {
		t.Fatalf("tracker_fields = %d err=%v", n, err)
	}
	out := pull(t, s, devB, 0)
	if len(out.Trackers) != 1 || out.Trackers[0].Fields == nil || len(out.Events) != 1 || out.Events[0].CostMicros != nil {
		t.Fatalf("pull after migration: %+v", out)
	}
	// The database refuses a malformed cost.
	bad := `UPDATE events SET cost_micros = ?, currency = ?`
	if _, err := s.db.Exec(bad, 5, "sek"); err == nil {
		t.Fatal("lower-case currency accepted by the CHECK")
	}
	if _, err := s.db.Exec(bad, int64(model.MaxCostMicros)+1, "SEK"); err == nil {
		t.Fatal("cost over the cap accepted by the CHECK")
	}
	if _, err := s.db.Exec(bad, 5, "SEK"); err != nil {
		t.Fatalf("valid cost rejected: %v", err)
	}
}
