// Package dashboardtest checks the provisioned Grafana dashboard against a real (seeded)
// database: every panel query must run and return rows, and the time-of-day panels must use
// the event's local time.
package dashboardtest

import (
	"context"
	"database/sql"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	_ "modernc.org/sqlite"

	"github.com/feferoni/trackky/server/cmd/seed/gen"
	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/model"
	"github.com/feferoni/trackky/server/internal/store"
)

const (
	dashboardPath  = "../../../deploy/grafana/dashboards/trackky.json"
	datasourcePath = "../../../deploy/grafana/provisioning/datasources/trackky.yml"
)

// now is the fixed "end of the dashboard range" (Grafana's $__to) used by every test.
var now = time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)

type target struct {
	RefID      string `json:"refId"`
	QueryType  string `json:"queryType"`
	QueryText  string `json:"queryText"`
	RawQuery   string `json:"rawQueryText"`
	TimeColumn []string
	Datasource struct{ UID string }
}

type panel struct {
	ID          int
	Type        string
	Title       string
	Description string
	Datasource  struct{ UID string }
	Targets     []target
}

type dashboard struct {
	UID        string
	Panels     []panel
	Templating struct {
		List []struct {
			Name       string
			Query      string
			Multi      bool
			IncludeAll bool
		}
	}
}

func load(t *testing.T) dashboard {
	t.Helper()
	b, err := os.ReadFile(dashboardPath)
	if err != nil {
		t.Fatal(err)
	}
	var d dashboard
	if err := json.Unmarshal(b, &d); err != nil {
		t.Fatalf("dashboard JSON: %v", err)
	}
	return d
}

func seededDB(t *testing.T) (*sql.DB, gen.Data) {
	t.Helper()
	path := filepath.Join(t.TempDir(), "dash.db")
	ctx := context.Background()
	st, err := store.Open(ctx, path, clock.NewFake(now))
	if err != nil {
		t.Fatal(err)
	}
	data := gen.Generate(1, now, 90)
	if err := gen.Load(ctx, st, data); err != nil {
		t.Fatal(err)
	}
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}
	return openRO(t, path), data
}

// openRO opens the database the way Grafana does: read-only.
func openRO(t *testing.T, path string) *sql.DB {
	t.Helper()
	db, err := sql.Open("sqlite", "file:"+path+"?mode=ro")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = db.Close() })
	return db
}

// substitute replaces what Grafana would: $__from/$__to (ms), the tracker variable and the
// currency variable (always SEK here).
func substitute(q string, from, to time.Time, trackerIDs []string) string {
	quoted := make([]string, len(trackerIDs))
	for i, id := range trackerIDs {
		quoted[i] = "'" + id + "'"
	}
	q = strings.ReplaceAll(q, "${tracker:singlequote}", strings.Join(quoted, ","))
	q = strings.ReplaceAll(q, "${currency}", "SEK")
	q = strings.ReplaceAll(q, "$__from", fmt.Sprint(from.UnixMilli()))
	q = strings.ReplaceAll(q, "$__to", fmt.Sprint(to.UnixMilli()))
	return q
}

type result struct {
	cols []string
	rows [][]any
}

func run(t *testing.T, db *sql.DB, q string) result {
	t.Helper()
	rows, err := db.Query(q)
	if err != nil {
		t.Fatalf("query failed: %v\n%s", err, q)
	}
	defer func() { _ = rows.Close() }()
	var r result
	r.cols, _ = rows.Columns()
	for rows.Next() {
		vals := make([]any, len(r.cols))
		ptrs := make([]any, len(vals))
		for i := range vals {
			ptrs[i] = &vals[i]
		}
		if err := rows.Scan(ptrs...); err != nil {
			t.Fatal(err)
		}
		r.rows = append(r.rows, vals)
	}
	if err := rows.Err(); err != nil {
		t.Fatalf("query failed while reading: %v\n%s", err, q)
	}
	return r
}

func trackerIDs(d gen.Data) []string {
	var ids []string
	for _, tr := range d.Trackers {
		ids = append(ids, tr.ID)
	}
	return ids
}

func findPanel(t *testing.T, d dashboard, title string) panel {
	t.Helper()
	for _, p := range d.Panels {
		if p.Title == title {
			return p
		}
	}
	t.Fatalf("no panel titled %q", title)
	return panel{}
}

// costPanels are the panels of the Cost row; they are empty on data without costs.
var costPanels = map[string]bool{"Cost per day": true, "Per tracker": true}

func TestDashboardStructure(t *testing.T) {
	d := load(t)
	if d.UID != "trackky" {
		t.Errorf("dashboard uid = %q", d.UID)
	}
	ds, err := os.ReadFile(datasourcePath)
	if err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"uid: trackky-sqlite", "type: frser-sqlite-datasource", "path: /data/trackky.db", "mode=ro"} {
		if !strings.Contains(string(ds), want) {
			t.Errorf("datasource provisioning lacks %q", want)
		}
	}
	wantPanels := []string{"Today's count per tracker", "Per day", "By hour of day", "Weekday x hour",
		"7-day rolling average", "Time between events", "Last event of the day (local time)",
		"Last event per day", "Failed syncs in range", "Last sync per device",
		"Cost per day", "Total in range", "Per tracker", "This month vs last month"}
	have := map[string]bool{}
	ids := map[int]bool{}
	for _, p := range d.Panels {
		have[p.Title] = true
		if ids[p.ID] {
			t.Errorf("duplicate panel id %d", p.ID)
		}
		ids[p.ID] = true
		if p.Type == "row" {
			continue // a row is only a heading: no data source, no queries
		}
		if strings.TrimSpace(p.Description) == "" {
			t.Errorf("panel %q has no description", p.Title)
		}
		if p.Datasource.UID != "trackky-sqlite" {
			t.Errorf("panel %q datasource uid = %q", p.Title, p.Datasource.UID)
		}
		for _, tg := range p.Targets {
			if tg.QueryText == "" || tg.QueryText != tg.RawQuery {
				t.Errorf("panel %q: queryText must be set and equal rawQueryText (the plugin templates rawQueryText)", p.Title)
			}
		}
	}
	for _, w := range wantPanels {
		if !have[w] {
			t.Errorf("missing panel %q", w)
		}
	}
	if len(d.Templating.List) != 2 || d.Templating.List[0].Name != "tracker" || !d.Templating.List[0].Multi || !d.Templating.List[0].IncludeAll {
		t.Errorf("want a multi-select 'tracker' variable with All first, got %+v", d.Templating.List)
	} else if c := d.Templating.List[1]; c.Name != "currency" || c.Multi || c.IncludeAll {
		t.Errorf("want a single-select 'currency' variable without All second, got %+v", c)
	}
}

func TestEveryPanelQueryReturnsRows(t *testing.T) {
	db, data := seededDB(t)
	d := load(t)
	ids := trackerIDs(data)
	from := now.AddDate(0, 0, -30)

	n := 0
	for _, p := range d.Panels {
		for _, tg := range p.Targets {
			n++
			t.Run(p.Title, func(t *testing.T) {
				q := substitute(tg.QueryText, from, now, ids)
				if strings.Contains(q, "$") {
					t.Fatalf("unsubstituted Grafana macro/variable left in query:\n%s", q)
				}
				// The seeded data carries no costs (see TestCostPanels for those).
				if r := run(t, db, q); len(r.rows) == 0 && !costPanels[p.Title] {
					t.Errorf("no rows (columns %v)", r.cols)
				}
			})
		}
	}
	if n < 10 {
		t.Errorf("only %d panel queries found", n)
	}
	t.Run("tracker variable", func(t *testing.T) {
		q := d.Templating.List[0].Query
		r := run(t, db, q)
		if len(r.rows) != 2 || r.cols[0] != "__text" || r.cols[1] != "__value" {
			t.Errorf("variable query gave cols %v, %d rows; want __text,__value and 2 rows", r.cols, len(r.rows))
		}
	})
}

func TestQueriesRespectTrackerSelectionAndRange(t *testing.T) {
	db, data := seededDB(t)
	d := load(t)
	from := now.AddDate(0, 0, -30)

	// One tracker selected: only that tracker may appear.
	one := []string{gen.CoffeeID}
	r := run(t, db, substitute(findPanel(t, d, "Today's count per tracker").Targets[0].QueryText, from, now, one))
	if len(r.rows) != 1 || r.rows[0][0] != "Coffee" {
		t.Errorf("today with only Coffee selected = %v", r.rows)
	}
	r = run(t, db, substitute(findPanel(t, d, "Per day").Targets[0].QueryText, from, now, one))
	for _, row := range r.rows {
		if row[1] != "Coffee" {
			t.Fatalf("per-day row for other tracker: %v", row)
		}
	}
	// Per day covers every day of the range for each tracker, including empty ones.
	r = run(t, db, substitute(findPanel(t, d, "Per day").Targets[0].QueryText, from, now, trackerIDs(data)))
	if want := 31 * 2; len(r.rows) != want {
		t.Errorf("per-day rows = %d, want %d (31 days x 2 trackers)", len(r.rows), want)
	}
	// An empty range gives no events but must not fail.
	empty := now.AddDate(-5, 0, 0)
	for _, p := range d.Panels {
		for _, tg := range p.Targets {
			run(t, db, substitute(tg.QueryText, empty.Add(-time.Hour), empty, trackerIDs(data)))
		}
	}
}

func TestTodayCountMatchesSeededEvents(t *testing.T) {
	db, data := seededDB(t)
	d := load(t)
	loc, _ := time.LoadLocation(gen.Zone)
	today := now.In(loc).Format("2006-01-02")
	want := map[string]int{}
	trackerName := map[string]string{}
	for _, tr := range data.Trackers {
		trackerName[tr.ID] = tr.Name
	}
	for _, e := range data.Events {
		ts, _ := model.ParseTime(e.TimestampUTC)
		if !e.Deleted && ts.In(loc).Format("2006-01-02") == today {
			want[trackerName[e.TrackerID]]++
		}
	}
	r := run(t, db, substitute(findPanel(t, d, "Today's count per tracker").Targets[0].QueryText, now.AddDate(0, 0, -30), now, trackerIDs(data)))
	got := map[string]int{}
	for _, row := range r.rows {
		got[row[0].(string)] = int(row[1].(int64))
	}
	for name, n := range want {
		if got[name] != n {
			t.Errorf("today's count for %s = %d, want %d", name, got[name], n)
		}
	}
	if len(want) == 0 {
		t.Fatal("seed produced no events today; test is vacuous")
	}
}

// A single event at 23:30 UTC in a UTC+2 zone happens at 01:30 the NEXT local day. Every
// time-of-day panel must show it that way, never in UTC.
func TestTimeOfDayPanelsUseLocalTime(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "local.db")
	st, err := store.Open(ctx, path, clock.NewFake(now))
	if err != nil {
		t.Fatal(err)
	}
	at := time.Date(2026, 12, 18, 23, 30, 0, 0, time.UTC)
	ts := model.FormatTime(at)
	tr := model.Tracker{ID: gen.SnusID, Name: "Snus", Icon: "snus", Color: "#112233", CreatedAt: ts, UpdatedAt: ts}
	ev := model.Event{ID: "e0000000-0000-4000-8000-000000000001", TrackerID: gen.SnusID, TimestampUTC: ts,
		UTCOffsetMinutes: 120, Source: "app", CreatedAt: ts, UpdatedAt: ts}
	if _, err := st.Sync(ctx, store.SyncInput{DeviceID: gen.PhoneID, Trackers: []model.Tracker{tr}, Events: []model.Event{ev}}); err != nil {
		t.Fatal(err)
	}
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}
	db := openRO(t, path)
	d := load(t)
	ids := []string{gen.SnusID}
	from := now.AddDate(0, 0, -30)

	r := run(t, db, substitute(findPanel(t, d, "By hour of day").Targets[0].QueryText, from, now, ids))
	for _, row := range r.rows {
		hour, count := row[0].(string), row[2].(int64)
		if (hour == "01") != (count == 1) || (hour != "01" && count != 0) {
			t.Errorf("by hour: hour %s has %d events; want the event only at 01", hour, count)
		}
	}
	r = run(t, db, substitute(findPanel(t, d, "Weekday x hour").Targets[0].QueryText, from, now, ids))
	for _, row := range r.rows {
		hour := row[0].(int64)
		// 2026-12-19 is a Saturday: column order is hour, Mon..Sun, so Sat is index 6.
		for i, v := range row[1:] {
			want := int64(0)
			if hour == 1 && i == 5 {
				want = 1
			}
			if v.(int64) != want {
				t.Errorf("heatmap hour %d column %s = %v, want %d", hour, r.cols[i+1], v, want)
			}
		}
	}
	r = run(t, db, substitute(findPanel(t, d, "Last event of the day (local time)").Targets[0].QueryText, from, now, ids))
	if len(r.rows) != 1 || r.rows[0][0] != "2026-12-19T00:00:00Z" || r.rows[0][2].(float64) != 1.5 {
		t.Errorf("last event series = %v, want local day 2026-12-19 at 01:30 (1.5 h)", r.rows)
	}
	r = run(t, db, substitute(findPanel(t, d, "Last event per day").Targets[0].QueryText, from, now, ids))
	if len(r.rows) != 1 || r.rows[0][0] != "2026-12-19" || r.rows[0][2] != "01:30:00" {
		t.Errorf("last event table = %v, want 2026-12-19 01:30:00", r.rows)
	}
}

func TestSyncHealthPanels(t *testing.T) {
	db, data := seededDB(t)
	d := load(t)
	from := now.AddDate(0, 0, -30)
	ids := trackerIDs(data)

	wantFailures := 0
	for _, e := range data.SyncLog {
		if e.Result == "error" && e.ReceivedAt >= model.FormatTime(from) && e.ReceivedAt <= model.FormatTime(now) {
			wantFailures++
		}
	}
	r := run(t, db, substitute(findPanel(t, d, "Failed syncs in range").Targets[0].QueryText, from, now, ids))
	if len(r.rows) != 1 || int(r.rows[0][0].(int64)) != wantFailures {
		t.Errorf("failed syncs = %v, want %d", r.rows, wantFailures)
	}
	r = run(t, db, substitute(findPanel(t, d, "Last sync per device").Targets[0].QueryText, from, now, ids))
	if len(r.rows) != 2 {
		t.Fatalf("devices = %d, want 2 (phone, tablet)", len(r.rows))
	}
	hours := map[string]float64{}
	for _, row := range r.rows {
		hours[row[0].(string)] = row[3].(float64)
	}
	if hours[gen.PhoneID] > 4 || hours[gen.TabletID] < 24*5 {
		t.Errorf("hours since last sync = %v; phone should be fresh and tablet stale (6+ days)", hours)
	}
}

func TestCostPanels(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "cost.db")
	st, err := store.Open(ctx, path, clock.NewFake(now))
	if err != nil {
		t.Fatal(err)
	}
	created := model.FormatTime(now.AddDate(0, 0, -30))
	tr := func(id, name string) model.Tracker {
		return model.Tracker{ID: id, Name: name, Icon: "snus", Color: "#112233", CreatedAt: created, UpdatedAt: created}
	}
	ev := func(n int, tracker string, at time.Time, micros int64, cur string) model.Event {
		ts := model.FormatTime(at)
		e := model.Event{ID: fmt.Sprintf("e0000000-0000-4000-8000-%012d", n), TrackerID: tracker, TimestampUTC: ts,
			UTCOffsetMinutes: 120, Source: "app", CreatedAt: ts, UpdatedAt: ts}
		if cur != "" {
			e.CostMicros, e.Currency = &micros, &cur
		}
		return e
	}
	day := func(m time.Month, d, h int) time.Time { return time.Date(2026, m, d, h, 0, 0, 0, time.UTC) }
	in := store.SyncInput{DeviceID: gen.PhoneID,
		Trackers: []model.Tracker{tr(gen.CoffeeID, "Coffee"), tr(gen.SnusID, "Snus")},
		Events: []model.Event{
			ev(1, gen.CoffeeID, day(11, 10, 8), 3500000, "SEK"),
			ev(2, gen.CoffeeID, day(11, 25, 8), 10000000, "SEK"), // after day 19 of last month
			ev(3, gen.SnusID, day(12, 17, 23), 2300000, "SEK"),   // 01:30 local on Dec 18
			ev(4, gen.SnusID, day(12, 18, 10), 2300000, "SEK"),
			ev(5, gen.CoffeeID, day(12, 19, 9), 3500000, "SEK"),
			ev(6, gen.CoffeeID, day(12, 19, 10), 0, ""),
			ev(7, gen.CoffeeID, day(12, 19, 11), 1250000, "USD"),
		}}
	if _, err := st.Sync(ctx, in); err != nil {
		t.Fatal(err)
	}
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}
	db := openRO(t, path)
	d := load(t)
	ids := []string{gen.CoffeeID, gen.SnusID}
	from := time.Date(2026, 12, 18, 0, 0, 0, 0, time.UTC)

	r := run(t, db, substitute(findPanel(t, d, "Total in range").Targets[0].QueryText, from, now, ids))
	if len(r.rows) != 1 || r.rows[0][0] != "8.10 SEK" {
		t.Errorf("total = %v, want 8.10 SEK (USD and the Nov taps left out)", r.rows)
	}
	r = run(t, db, substitute(findPanel(t, d, "This month vs last month").Targets[0].QueryText, from, now, ids))
	if len(r.rows) != 1 || r.rows[0][0] != "+4.60 SEK (+131%)" {
		t.Errorf("month change = %v, want +4.60 SEK (+131%%)", r.rows)
	}
	r = run(t, db, substitute(findPanel(t, d, "Per tracker").Targets[0].QueryText, from, now, ids))
	if len(r.rows) != 2 || r.rows[0][0] != "Snus" || r.rows[0][1].(int64) != 2 || r.rows[1][0] != "Coffee" || r.rows[1][1].(int64) != 1 {
		t.Errorf("per tracker = %v, want Snus (2 taps) before Coffee (1 tap)", r.rows)
	}
	r = run(t, db, substitute(findPanel(t, d, "Cost per day").Targets[0].QueryText, from, now, ids))
	if len(r.rows) != 4 || r.rows[1][0] != "2026-12-18" || r.rows[1][1] != "Snus" || r.rows[1][2].(float64) != 4.6 {
		t.Errorf("cost per day = %v, want 2 days x 2 trackers with Snus 4.6 on Dec 18 (local date)", r.rows)
	}
}
