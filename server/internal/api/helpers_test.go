package api

import (
	"bytes"
	"context"
	"database/sql"
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/logging"
	"github.com/feferoni/trackky/server/internal/model"
	"github.com/feferoni/trackky/server/internal/store"
)

const (
	testToken = "test-token-0123456789abcdef0123456789abcdef-SECRET"
	devA      = "5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70"
	devB      = "9b2e4a71-3c58-4f1d-8a60-d7e5c3b19f24"
	trk1      = "a1f3c2d4-6b57-4e89-9c01-3d5e7f9a1b23"
	reqID     = "7d6c5b4a-3f2e-4d1c-8b0a-998877665544"
)

var testNow = time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)

type env struct {
	t      *testing.T
	h      http.Handler
	st     *store.Store
	clk    *clock.Fake
	logs   *bytes.Buffer
	dbPath string
}

func newEnv(t *testing.T, mod ...func(*Options)) *env {
	t.Helper()
	clk := clock.NewFake(testNow)
	path := filepath.Join(t.TempDir(), "api.db")
	st, err := store.Open(context.Background(), path, clk)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	logs := &bytes.Buffer{}
	log, err := logging.New(logs, "debug")
	if err != nil {
		t.Fatal(err)
	}
	opts := Options{Token: testToken, Version: "1.0.0", Commit: "abc1234"}
	for _, m := range mod {
		m(&opts)
	}
	return &env{t: t, h: New(opts, st, log, clk), st: st, clk: clk, logs: logs, dbPath: path}
}

type call struct {
	method string
	path   string
	token  string // sent as "Bearer <token>" when non-empty
	auth   string // raw Authorization header; overrides token
	body   []byte
	hdr    map[string]string
	ip     string
	chunk  bool // send with unknown Content-Length
}

func (e *env) do(c call) *httptest.ResponseRecorder {
	e.t.Helper()
	if c.method == "" {
		c.method = http.MethodPost
	}
	if c.path == "" {
		c.path = "/api/sync"
	}
	r := httptest.NewRequest(c.method, c.path, bytes.NewReader(c.body))
	if c.chunk {
		r.ContentLength = -1
	}
	if c.ip != "" {
		r.RemoteAddr = c.ip + ":4000"
	}
	switch {
	case c.auth != "":
		r.Header.Set("Authorization", c.auth)
	case c.token != "":
		r.Header.Set("Authorization", "Bearer "+c.token)
	}
	for k, v := range c.hdr {
		r.Header.Set(k, v)
	}
	w := httptest.NewRecorder()
	e.h.ServeHTTP(w, r)
	return w
}

// sync posts a sync request with the valid token.
func (e *env) sync(req any, hdr map[string]string) *httptest.ResponseRecorder {
	e.t.Helper()
	b, err := json.Marshal(req)
	if err != nil {
		e.t.Fatal(err)
	}
	return e.do(call{token: testToken, body: b, hdr: hdr})
}

func decode[T any](t *testing.T, w *httptest.ResponseRecorder) T {
	t.Helper()
	var v T
	if err := json.Unmarshal(w.Body.Bytes(), &v); err != nil {
		t.Fatalf("decode %q: %v", w.Body.String(), err)
	}
	return v
}

func ts(t time.Time) string { return model.FormatTime(t) }

func trackerOf(id, name string, updated time.Time) model.Tracker {
	return model.Tracker{ID: id, Name: name, Icon: "snus", Color: "#2E7D32", CreatedAt: ts(updated), UpdatedAt: ts(updated)}
}

func eventOf(n int, tracker string, at time.Time, updated time.Time) model.Event {
	id := []byte("00000000-0000-4000-8000-000000000000")
	for i, d := 35, n; d > 0; i, d = i-1, d/10 {
		id[i] = byte('0' + d%10)
	}
	return model.Event{ID: string(id), TrackerID: tracker, TimestampUTC: ts(at), UTCOffsetMinutes: 60, Source: "app", CreatedAt: ts(updated), UpdatedAt: ts(updated)}
}

func validRequest() model.SyncRequest {
	t0 := testNow.Add(-time.Hour)
	return model.SyncRequest{
		DeviceID: devA,
		Trackers: []model.Tracker{trackerOf(trk1, "Snus", t0)},
		Events:   []model.Event{eventOf(1, trk1, t0, t0), eventOf(2, trk1, t0.Add(time.Minute), t0)},
	}
}

type logRow struct {
	RequestID, ClientVersion, Result string
	DeviceID, ErrorCode              sql.NullString
	TrackersIn, EventsIn             int
	Inserted, Updated                int
}

func (e *env) syncLog() []logRow {
	e.t.Helper()
	db, err := sql.Open("sqlite", "file:"+e.dbPath+"?mode=ro")
	if err != nil {
		e.t.Fatal(err)
	}
	defer func() { _ = db.Close() }()
	rows, err := db.Query(`SELECT request_id, client_version, result, device_id, error_code, trackers_in, events_in, inserted, updated FROM sync_log ORDER BY id`)
	if err != nil {
		e.t.Fatal(err)
	}
	defer func() { _ = rows.Close() }()
	var out []logRow
	for rows.Next() {
		var r logRow
		if err := rows.Scan(&r.RequestID, &r.ClientVersion, &r.Result, &r.DeviceID, &r.ErrorCode, &r.TrackersIn, &r.EventsIn, &r.Inserted, &r.Updated); err != nil {
			e.t.Fatal(err)
		}
		out = append(out, r)
	}
	return out
}

// logRecords parses every JSON log line written so far.
func (e *env) logRecords() []map[string]any {
	e.t.Helper()
	var out []map[string]any
	for _, line := range bytes.Split(bytes.TrimSpace(e.logs.Bytes()), []byte("\n")) {
		if len(line) == 0 {
			continue
		}
		var m map[string]any
		if err := json.Unmarshal(line, &m); err != nil {
			e.t.Fatalf("log line is not JSON: %q", line)
		}
		out = append(out, m)
	}
	return out
}

func slogOf(e *env) *slog.Logger {
	l, _ := logging.New(e.logs, "debug")
	return l
}

func readFileBytes(path string) ([]byte, error) { return os.ReadFile(path) }

func decodeBytes[T any](t *testing.T, b []byte) T {
	t.Helper()
	var v T
	if err := json.Unmarshal(b, &v); err != nil {
		t.Fatalf("decode %q: %v", b, err)
	}
	return v
}
