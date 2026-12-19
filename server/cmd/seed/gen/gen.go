// Package gen builds deterministic, realistic sample data (two trackers, ~90 days of events
// in the Europe/Stockholm zone, and a sync_log) for the Grafana dashboard and its tests.
package gen

import (
	"context"
	"fmt"
	"math/rand/v2"
	"sort"
	"time"
	_ "time/tzdata" // never depend on the machine's zoneinfo

	"github.com/feferoni/trackky/server/internal/model"
	"github.com/feferoni/trackky/server/internal/store"
)

// Fixed ids so tests and dashboards can refer to the sample trackers.
const (
	SnusID   = "a1f3c2d4-6b57-4e89-9c01-3d5e7f9a1b23"
	CoffeeID = "b2e4d3c5-7c68-4f9a-8d12-4e6f8a0b2c34"
	PhoneID  = "5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70"
	TabletID = "6d2e0a1f-8b54-4c1f-8e47-3a9c7b2d5f81"
)

// Zone is the time zone the sample user lives in.
const Zone = "Europe/Stockholm"

// Data is a generated data set.
type Data struct {
	Trackers []model.Tracker
	Events   []model.Event
	SyncLog  []store.SyncLogEntry
}

type profile struct {
	id, name, icon, color string
	order                 int
	hours                 map[int]int // local hour -> weight
	perDay                [7]int      // mean events per weekday (0 = Sunday)
}

var profiles = []profile{
	{SnusID, "Snus", "snus", "#2E7D32", 0,
		map[int]int{7: 5, 8: 9, 9: 8, 10: 6, 11: 6, 12: 9, 13: 7, 14: 6, 15: 6, 16: 6, 17: 7, 18: 7, 19: 6, 20: 7, 21: 8, 22: 6, 23: 2},
		[7]int{9, 8, 8, 8, 8, 9, 10}},
	{CoffeeID, "Coffee", "coffee", "#8D6E63", 1,
		map[int]int{6: 4, 7: 10, 8: 10, 9: 6, 10: 5, 12: 3, 13: 6, 14: 4, 15: 3},
		[7]int{2, 3, 4, 4, 4, 4, 3}},
}

func newID(r *rand.Rand) string {
	var b [16]byte
	for i := range b {
		b[i] = byte(r.UintN(256))
	}
	b[6] = b[6]&0x0f | 0x40
	b[8] = b[8]&0x3f | 0x80
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:16])
}

func pickHour(r *rand.Rand, w map[int]int) int {
	total := 0
	for h := 0; h < 24; h++ {
		total += w[h]
	}
	n := r.IntN(total)
	for h := 0; h < 24; h++ {
		if n < w[h] {
			return h
		}
		n -= w[h]
	}
	return 12
}

// Generate returns events for the `days` local days ending with the day of now (events after
// now are dropped), the same seed always gives the same data.
func Generate(seed uint64, now time.Time, days int) Data {
	r := rand.New(rand.NewPCG(seed, seed^0x9e3779b97f4a7c15))
	loc, err := time.LoadLocation(Zone)
	if err != nil {
		panic(err) // time/tzdata is embedded
	}
	now = now.UTC()
	start := time.Date(now.In(loc).Year(), now.In(loc).Month(), now.In(loc).Day()-(days-1), 0, 0, 0, 0, loc)
	created := model.FormatTime(start.AddDate(0, 0, -1))

	var d Data
	for _, p := range profiles {
		d.Trackers = append(d.Trackers, model.Tracker{ID: p.id, Name: p.name, Icon: p.icon, Color: p.color,
			SortOrder: p.order, CreatedAt: created, UpdatedAt: created})
	}
	for day := 0; day < days; day++ {
		date := time.Date(start.Year(), start.Month(), start.Day()+day, 0, 0, 0, 0, loc)
		for _, p := range profiles {
			n := p.perDay[date.Weekday()] + r.IntN(5) - 2
			if n < 1 {
				n = 1
			}
			for i := 0; i < n; i++ {
				at := time.Date(date.Year(), date.Month(), date.Day(), pickHour(r, p.hours), r.IntN(60), r.IntN(60), r.IntN(1000)*1e6, loc)
				if at.After(now) {
					continue
				}
				_, off := at.Zone()
				ts := model.FormatTime(at)
				ev := model.Event{ID: newID(r), TrackerID: p.id, TimestampUTC: ts, UTCOffsetMinutes: off / 60,
					Source: "app", CreatedAt: ts, UpdatedAt: ts}
				switch x := r.IntN(100); {
				case x < 5:
					ev.Source = "tile"
				case x < 30:
					ev.Source = "widget"
				}
				if r.IntN(100) < 2 { // soft-deleted: must never show up in the dashboard
					ev.Deleted = true
					ev.UpdatedAt = model.FormatTime(at.Add(time.Minute))
				}
				d.Events = append(d.Events, ev)
			}
		}
	}
	sort.Slice(d.Events, func(i, j int) bool { return d.Events[i].TimestampUTC < d.Events[j].TimestampUTC })
	d.SyncLog = syncLog(r, now, days)
	return d
}

// syncLog: the phone syncs every ~3 h (a few failures), the tablet daily until 6 days ago.
func syncLog(r *rand.Rand, now time.Time, days int) []store.SyncLogEntry {
	var out []store.SyncLogEntry
	add := func(at time.Time, dev string, fail bool) {
		e := store.SyncLogEntry{ReceivedAt: model.FormatTime(at), RequestID: newID(r), DeviceID: dev,
			ClientVersion: "1.0.0", TrackersIn: 0, EventsIn: r.IntN(6), Result: "ok", DurationMS: int64(8 + r.IntN(40))}
		e.Inserted = e.EventsIn
		if fail {
			e.Result, e.ErrorCode, e.Inserted, e.Updated = "error", "validation_failed", 0, 0
			if r.IntN(2) == 0 {
				e.ErrorCode = "unauthorized"
			}
		}
		out = append(out, e)
	}
	begin := now.AddDate(0, 0, -days)
	for t := begin; t.Before(now); t = t.Add(3*time.Hour + time.Duration(r.IntN(40))*time.Minute) {
		add(t, PhoneID, r.IntN(100) < 3)
	}
	for t := begin; t.Before(now.AddDate(0, 0, -6)); t = t.Add(24 * time.Hour) {
		add(t.Add(time.Duration(r.IntN(600))*time.Minute), TabletID, r.IntN(100) < 5)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ReceivedAt < out[j].ReceivedAt })
	return out
}

// Load writes d into st with the normal sync path plus LogSync.
func Load(ctx context.Context, st *store.Store, d Data) error {
	if _, err := st.Sync(ctx, store.SyncInput{DeviceID: PhoneID, Trackers: d.Trackers, Events: d.Events}); err != nil {
		return fmt.Errorf("sync sample data: %w", err)
	}
	for _, e := range d.SyncLog {
		if err := st.LogSync(ctx, e); err != nil {
			return fmt.Errorf("log sync: %w", err)
		}
	}
	return nil
}
