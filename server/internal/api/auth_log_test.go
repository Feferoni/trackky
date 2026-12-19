package api

import (
	"bytes"
	"context"
	"strings"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/model"
)

func TestUnauthorizedWritesSyncLogRow(t *testing.T) {
	e := newEnv(t)
	w := e.do(call{token: "attacker-guess", body: []byte(`{"device_id":"` + devA + `"}`),
		hdr: map[string]string{"X-Request-ID": reqID, "X-Client-Version": "1.2.3"}})
	if w.Code != 401 {
		t.Fatalf("status %d", w.Code)
	}
	rows := e.syncLog()
	if len(rows) != 1 {
		t.Fatalf("rows = %+v", rows)
	}
	r := rows[0]
	if r.RequestID != reqID || r.ClientVersion != "1.2.3" || r.Result != "error" || r.ErrorCode.String != "unauthorized" {
		t.Errorf("row = %+v", r)
	}
	if r.DeviceID.Valid || r.TrackersIn != 0 || r.EventsIn != 0 {
		t.Errorf("body must not be read or trusted before auth: %+v", r)
	}
}

func TestRateLimitedWritesSyncLogRow(t *testing.T) {
	e := newEnv(t)
	bad := call{token: "wrong", body: []byte(`{}`), ip: "192.0.2.10"}
	for i := 0; i < 5; i++ {
		e.do(bad)
	}
	bad.hdr = map[string]string{"X-Request-ID": reqID, "X-Client-Version": "9.9"}
	w := e.do(bad)
	if w.Code != 429 {
		t.Fatalf("status %d", w.Code)
	}
	var found *logRow
	for _, r := range e.syncLog() {
		if r.ErrorCode.String == "rate_limited" {
			r := r
			found = &r
		}
	}
	if found == nil {
		t.Fatalf("no rate_limited row: %+v", e.syncLog())
	}
	if found.RequestID != reqID || found.ClientVersion != "9.9" || found.Result != "error" || found.DeviceID.Valid {
		t.Errorf("row = %+v", *found)
	}
}

func TestAuthFailureLogFloodGuard(t *testing.T) {
	count := func(e *env, code string) int {
		n := 0
		for _, r := range e.syncLog() {
			if r.ErrorCode.String == code {
				n++
			}
		}
		return n
	}
	t.Run("401 once per ip per 10s", func(t *testing.T) {
		e := newEnv(t, func(o *Options) { o.AuthFailureLimit = 1000 })
		for i := 0; i < 20; i++ {
			e.do(call{token: "x", body: []byte(`{}`), ip: "192.0.2.1"})
		}
		if n := count(e, "unauthorized"); n != 1 {
			t.Fatalf("got %d rows, want 1", n)
		}
		e.do(call{token: "x", body: []byte(`{}`), ip: "192.0.2.2"})
		if n := count(e, "unauthorized"); n != 2 {
			t.Fatalf("other IP: got %d rows, want 2", n)
		}
		e.clk.Advance(9 * time.Second)
		e.do(call{token: "x", body: []byte(`{}`), ip: "192.0.2.1"})
		if n := count(e, "unauthorized"); n != 2 {
			t.Fatalf("after 9s: got %d rows, want 2", n)
		}
		e.clk.Advance(time.Second)
		e.do(call{token: "x", body: []byte(`{}`), ip: "192.0.2.1"})
		if n := count(e, "unauthorized"); n != 3 {
			t.Fatalf("after 10s: got %d rows, want 3", n)
		}
	})
	t.Run("429 once per ip per 10s and independent of 401", func(t *testing.T) {
		e := newEnv(t)
		bad := call{token: "x", body: []byte(`{}`), ip: "192.0.2.1"}
		for i := 0; i < 5; i++ {
			e.do(bad)
		}
		for i := 0; i < 20; i++ {
			if w := e.do(bad); w.Code != 429 {
				t.Fatalf("status %d", w.Code)
			}
		}
		if n, m := count(e, "unauthorized"), count(e, "rate_limited"); n != 1 || m != 1 {
			t.Fatalf("unauthorized=%d rate_limited=%d, want 1 and 1", n, m)
		}
		e.clk.Advance(10 * time.Second)
		e.do(bad)
		if m := count(e, "rate_limited"); m != 2 {
			t.Fatalf("rate_limited=%d, want 2", m)
		}
	})
}

func TestTokenNeverInSyncLogOrLogs(t *testing.T) {
	e := newEnv(t)
	guess := "attacker-guess-0123456789"
	e.do(call{token: guess, body: []byte(`{}`), hdr: map[string]string{"X-Client-Version": "1.0"}})
	e.do(call{token: testToken[:20], body: []byte(`{}`), ip: "192.0.2.9"})
	rows := e.syncLog()
	if len(rows) != 2 {
		t.Fatalf("rows = %+v", rows)
	}
	dump := rows[0].RequestID + rows[0].ClientVersion + rows[1].RequestID + rows[1].ClientVersion
	raw, err := readFileBytes(e.dbPath)
	if err != nil {
		t.Fatal(err)
	}
	for _, secret := range []string{guess, testToken, testToken[:20]} {
		if strings.Contains(dump, secret) || strings.Contains(e.logs.String(), secret) {
			t.Fatalf("%q leaked into sync_log or logs", secret)
		}
		if bytes.Contains(raw, []byte(secret)) {
			t.Fatalf("%q found in database file", secret)
		}
	}
}

func TestMissingUTCOffsetRejected(t *testing.T) {
	body := func(offset string) []byte {
		return []byte(`{"device_id":"` + devA + `","trackers":[{"id":"` + trk1 + `","name":"Snus","icon":"snus","color":"#2E7D32",` +
			`"sort_order":0,"archived":false,"created_at":"2026-12-19T10:00:00.000Z","updated_at":"2026-12-19T10:00:00.000Z"}],` +
			`"events":[{"id":"00000000-0000-4000-8000-000000000001","tracker_id":"` + trk1 + `",` +
			`"timestamp_utc":"2026-12-19T10:00:00.000Z",` + offset + `"source":"app","deleted":false,` +
			`"created_at":"2026-12-19T10:00:00.000Z","updated_at":"2026-12-19T10:00:00.000Z"}]}`)
	}
	tests := []struct {
		name, offset string
		wantStatus   int
	}{
		{"missing", ``, 422},
		{"null", `"utc_offset_minutes":null,`, 422},
		{"explicit zero", `"utc_offset_minutes":0,`, 200},
		{"explicit value", `"utc_offset_minutes":-330,`, 200},
		{"out of range still rejected", `"utc_offset_minutes":900,`, 422},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			e := newEnv(t)
			w := e.do(call{token: testToken, body: body(tc.offset)})
			if w.Code != tc.wantStatus {
				t.Fatalf("status %d: %s", w.Code, w.Body)
			}
			if tc.wantStatus == 200 {
				return
			}
			eb := decode[model.ErrorBody](t, w)
			if eb.Code != "validation_failed" || len(eb.Details) != 1 || eb.Details[0].Field != "events[0].utc_offset_minutes" {
				t.Fatalf("body %+v", eb)
			}
			if h := e.st.Health(context.Background()); h.Events != 0 || h.Trackers != 0 {
				t.Fatalf("nothing may be stored: %+v", h)
			}
		})
	}
}
