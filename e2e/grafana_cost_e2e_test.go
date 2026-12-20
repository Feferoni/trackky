//go:build e2e

package e2e

import (
	"encoding/json"
	"fmt"
	"math"
	"regexp"
	"strings"
	"testing"
	"time"
)

const (
	costCoffee = "c0ffee00-0000-4000-8000-000000000001"
	costSnus   = "5a05a500-0000-4000-8000-000000000002"
)

type costEvent struct {
	ID       string  `json:"id"`
	Tracker  string  `json:"tracker_id"`
	TS       string  `json:"timestamp_utc"`
	Offset   int     `json:"utc_offset_minutes"`
	Source   string  `json:"source"`
	Created  string  `json:"created_at"`
	Updated  string  `json:"updated_at"`
	Micros   *int64  `json:"cost_micros"`
	Currency *string `json:"currency"`
}

func costEv(n int, tracker, ts string, offset int, micros int64, cur string) costEvent {
	e := costEvent{ID: fmt.Sprintf("e0000046-0000-4000-8000-%012d", n), Tracker: tracker, TS: ts, Offset: offset,
		Source: "app", Created: ts, Updated: ts}
	if cur != "" {
		e.Micros, e.Currency = &micros, &cur
	}
	return e
}

// panelQuery returns the query of the panel with the given title, filled in the way Grafana would
// for the given currency and a fixed range (ms since epoch). Every tracker is selected.
func (s *stack) panelQuery(t *testing.T, title, currency string, fromMs, toMs int64) string {
	t.Helper()
	r, err := s.gGet("/api/dashboards/uid/trackky")
	if err != nil || r.Code != 200 {
		t.Fatalf("dashboard: %v %s", err, r)
	}
	var d struct {
		Dashboard struct {
			Panels []panel `json:"panels"`
		} `json:"dashboard"`
	}
	if err := json.Unmarshal(r.Body, &d); err != nil {
		t.Fatal(err)
	}
	var found *panel
	for i := range d.Dashboard.Panels {
		if d.Dashboard.Panels[i].Title == title {
			found = &d.Dashboard.Panels[i]
		}
	}
	if found == nil || len(found.Targets) != 1 {
		t.Fatalf("panel %q not found with exactly one query", title)
	}
	q, _ := found.Targets[0]["queryText"].(string)
	if raw, _ := found.Targets[0]["rawQueryText"].(string); raw != q {
		t.Fatalf("panel %q: queryText and rawQueryText differ", title)
	}
	ids, err := s.trackerIDs()
	if err != nil {
		t.Fatal(err)
	}
	q = strings.ReplaceAll(q, "${tracker:singlequote}", "'"+strings.Join(ids, "','")+"'")
	q = strings.ReplaceAll(q, "${currency}", currency)
	q = strings.ReplaceAll(q, "$__from", fmt.Sprint(fromMs))
	q = strings.ReplaceAll(q, "$__to", fmt.Sprint(toMs))
	if strings.Contains(q, "$") {
		t.Fatalf("panel %q: unsubstituted variable left in the query:\n%s", title, q)
	}
	return q
}

// rows runs SQL through Grafana and returns the result row by row.
func (s *stack) rows(t *testing.T, sql string) [][]any {
	t.Helper()
	res, raw, err := s.gSQL(sql)
	if err != nil {
		t.Fatal(err)
	}
	a, ok := res.Results["A"]
	if !ok || a.Error != "" || len(a.Frames) == 0 {
		t.Fatalf("query failed: %s\n%s", raw, sql)
	}
	cols := a.Frames[0].Data.Values
	if len(cols) == 0 {
		return nil
	}
	out := make([][]any, len(cols[0]))
	for i := range out {
		for _, c := range cols {
			out[i] = append(out[i], c[i])
		}
	}
	return out
}

func near(v any, want float64) bool {
	f, ok := v.(float64)
	return ok && math.Abs(f-want) < 1e-9
}

// TestGrafanaCost seeds taps with and without a cost, in two currencies over three local days,
// and checks the SQL of every panel of the dashboard's Cost row through the Grafana API.
func TestGrafanaCost(t *testing.T) {
	s := newStack(t, "cost")
	s.up()
	if err := s.waitHealth(90 * time.Second); err != nil {
		t.Fatal(err)
	}
	if err := s.waitStatus("/login", 200, 90*time.Second); err != nil {
		t.Fatal(err)
	}
	if err := eventually(60*time.Second, func() error {
		r, err := s.gGet("/api/dashboards/uid/trackky")
		if err != nil || r.Code != 200 {
			return fmt.Errorf("dashboard: %v %s", err, r)
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}

	const created = "2026-11-01T08:00:00.000Z"
	trackers := []map[string]any{
		{"id": costCoffee, "name": "Coffee", "icon": "snus", "color": "#6D4C41", "sort_order": 0, "archived": false, "created_at": created, "updated_at": created},
		{"id": costSnus, "name": "Snus", "icon": "snus", "color": "#2E7D32", "sort_order": 1, "archived": false, "created_at": created, "updated_at": created},
	}
	events := []costEvent{
		costEv(1, costCoffee, "2026-11-10T08:00:00.000Z", 60, 3500000, "SEK"),  // last month, inside the same days
		costEv(2, costCoffee, "2026-11-25T09:00:00.000Z", 60, 10000000, "SEK"), // last month, after day 20
		// 23:30 UTC at +02:00 is 01:30 on the NEXT local day: Dec 18.
		costEv(3, costSnus, "2026-12-17T23:30:00.000Z", 120, 2300000, "SEK"),
		costEv(4, costSnus, "2026-12-18T10:00:00.000Z", 120, 2300000, "SEK"),
		costEv(5, costCoffee, "2026-12-19T09:00:00.000Z", 120, 3500000, "SEK"),
		costEv(6, costCoffee, "2026-12-19T10:00:00.000Z", 120, 0, ""), // no cost: counted, not costed
		costEv(7, costSnus, "2026-12-20T10:00:00.000Z", 120, 2300000, "SEK"),
		costEv(8, costCoffee, "2026-12-20T11:00:00.000Z", 120, 1250000, "USD"), // newest event: USD is the default
	}
	body, err := json.Marshal(map[string]any{"device_id": deviceA, "trackers": trackers, "events": events})
	if err != nil {
		t.Fatal(err)
	}
	if r, err := s.sync(body, "", ""); err != nil || r.Code != 200 {
		t.Fatalf("sync: %v %s", err, r)
	}

	// Dashboard range: Dec 18 00:00 UTC to Dec 20 12:00 UTC (3 local days).
	from := time.Date(2026, 12, 18, 0, 0, 0, 0, time.UTC).UnixMilli()
	to := time.Date(2026, 12, 20, 12, 0, 0, 0, time.UTC).UnixMilli()
	q := func(title, cur string) string { return s.panelQuery(t, title, cur, from, to) }

	t.Run("currency variable lists the currencies, most recent first", func(t *testing.T) {
		r, err := s.gGet("/api/dashboards/uid/trackky")
		if err != nil {
			t.Fatal(err)
		}
		var d struct {
			Dashboard struct {
				Templating struct {
					List []struct {
						Name, Query string
						Multi       bool
						IncludeAll  bool
					} `json:"list"`
				} `json:"templating"`
			} `json:"dashboard"`
		}
		if err := json.Unmarshal(r.Body, &d); err != nil {
			t.Fatal(err)
		}
		query := ""
		for _, v := range d.Dashboard.Templating.List {
			if v.Name == "currency" {
				if v.Multi || v.IncludeAll {
					t.Errorf("currency must be a single-select variable without All: %+v", v)
				}
				query = v.Query
			}
		}
		if query == "" {
			t.Fatal("no currency variable")
		}
		rows := s.rows(t, query)
		var got []string
		for _, r := range rows {
			if r[0] != r[1] {
				t.Errorf("__text %v and __value %v differ", r[0], r[1])
			}
			got = append(got, fmt.Sprint(r[0]))
		}
		if strings.Join(got, ",") != "USD,SEK" {
			t.Errorf("currencies = %v, want [USD SEK] (most recent first)", got)
		}
	})

	t.Run("cost per day uses local dates and one series per tracker", func(t *testing.T) {
		rows := s.rows(t, q("Cost per day", "SEK"))
		want := []struct {
			day, tracker string
			cost         float64
		}{
			{"2026-12-18", "Coffee", 0}, {"2026-12-18", "Snus", 4.6},
			{"2026-12-19", "Coffee", 3.5}, {"2026-12-19", "Snus", 0},
			{"2026-12-20", "Coffee", 0}, {"2026-12-20", "Snus", 2.3},
		}
		if len(rows) != len(want) {
			t.Fatalf("rows = %v, want %d rows", rows, len(want))
		}
		for i, w := range want {
			if rows[i][0] != w.day || rows[i][1] != w.tracker || !near(rows[i][2], w.cost) {
				t.Errorf("row %d = %v, want %+v", i, rows[i], w)
			}
		}
		// The other currency never mixes in.
		for _, r := range s.rows(t, q("Cost per day", "USD")) {
			if r[1] != "Coffee" || (r[0] == "2026-12-20") != near(r[2], 1.25) {
				t.Errorf("USD per-day row %v, want only Coffee, 1.25 on 2026-12-20", r)
			}
		}
	})

	t.Run("total in range", func(t *testing.T) {
		for cur, want := range map[string]string{"SEK": "10.40 SEK", "USD": "1.25 USD", "EUR": "0.00 EUR"} {
			rows := s.rows(t, q("Total in range", cur))
			if len(rows) != 1 || rows[0][0] != want {
				t.Errorf("total %s = %v, want %q", cur, rows, want)
			}
		}
	})

	t.Run("per tracker table is sorted by cost", func(t *testing.T) {
		rows := s.rows(t, q("Per tracker", "SEK"))
		if len(rows) != 2 {
			t.Fatalf("rows = %v", rows)
		}
		// Snus: 3 taps, 6.90; Coffee: 1 tap, 3.50.
		if rows[0][0] != "Snus" || !near(rows[0][1], 3) || !near(rows[0][2], 6.9) || !near(rows[0][3], 2.3) {
			t.Errorf("first row = %v, want Snus 3 6.9 2.3", rows[0])
		}
		if rows[1][0] != "Coffee" || !near(rows[1][1], 1) || !near(rows[1][2], 3.5) || !near(rows[1][3], 3.5) {
			t.Errorf("second row = %v, want Coffee 1 3.5 3.5", rows[1])
		}
	})

	t.Run("this month vs last month", func(t *testing.T) {
		// Dec 1-20: 10.40; Nov 1-20: 3.50 (the Nov 25 tap is outside the same days).
		rows := s.rows(t, q("This month vs last month", "SEK"))
		if len(rows) != 1 || rows[0][0] != "+6.90 SEK (+197%)" {
			t.Errorf("change = %v, want +6.90 SEK (+197%%)", rows)
		}
		// USD has no spend last month: no percentage.
		rows = s.rows(t, q("This month vs last month", "USD"))
		if len(rows) != 1 || rows[0][0] != "+1.25 USD" {
			t.Errorf("USD change = %v, want +1.25 USD", rows)
		}
	})

	t.Run("taps without a cost still count in the count panels", func(t *testing.T) {
		rows := s.rows(t, q("Per day", "SEK"))
		got := map[string]float64{}
		for _, r := range rows {
			got[fmt.Sprint(r[0], "/", r[1])] = r[2].(float64)
		}
		if got["2026-12-19/Coffee"] != 2 {
			t.Errorf("count panel for Coffee on Dec 19 = %v, want 2 (one costed, one without a cost)", got["2026-12-19/Coffee"])
		}
	})

	t.Run("cost panels read the views only", func(t *testing.T) {
		raw := regexp.MustCompile(`(?i)\b(from|join)\s+(events|trackers|sync_log|devices)\b`)
		for _, title := range []string{"Cost per day", "Total in range", "Per tracker", "This month vs last month"} {
			if q := q(title, "SEK"); raw.MatchString(q) {
				t.Errorf("%s reads a raw table:\n%s", title, q)
			}
		}
	})
}
