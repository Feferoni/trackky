package api

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/model"
)

func TestSyncHappyPathAndIdempotency(t *testing.T) {
	e := newEnv(t)
	req := validRequest()
	w := e.sync(req, nil)
	if w.Code != 200 {
		t.Fatalf("status %d: %s", w.Code, w.Body)
	}
	r1 := decode[model.SyncResponse](t, w)
	if len(r1.AcceptedEventIDs) != 2 || len(r1.AcceptedTrackerIDs) != 1 || r1.RequestID == "" || r1.Cursor == "" {
		t.Fatalf("response: %+v", r1)
	}
	if r1.Changes.Events == nil || r1.Changes.Trackers == nil || !strings.Contains(w.Body.String(), `"events":[]`) {
		t.Fatalf("changes arrays must be [] not null: %s", w.Body)
	}
	if r1.ServerTime != "2026-12-19T12:00:00.000Z" {
		t.Fatalf("server_time = %q", r1.ServerTime)
	}

	req.Since = &r1.Cursor
	r2 := decode[model.SyncResponse](t, e.sync(req, nil))
	if len(r2.AcceptedEventIDs) != 2 || r2.Cursor != r1.Cursor {
		t.Fatalf("resend: %+v", r2)
	}
	rows := e.syncLog()
	if len(rows) != 2 || rows[0].Inserted != 3 || rows[1].Inserted != 0 || rows[1].Updated != 0 {
		t.Fatalf("sync_log: %+v", rows)
	}
}

func TestSyncUpdatesSoftDeleteAndStaleWrites(t *testing.T) {
	e := newEnv(t)
	req := validRequest()
	r1 := decode[model.SyncResponse](t, e.sync(req, nil))
	t0 := testNow.Add(-time.Hour)

	tests := []struct {
		name       string
		updatedAt  time.Time
		deleted    bool
		wantUpd    int
		wantChange int // events echoed back
	}{
		{"soft delete applied", t0.Add(time.Minute), true, 1, 0},
		{"older update ignored, winner returned", t0.Add(-time.Minute), false, 0, 1},
		{"equal updated_at keeps existing", t0.Add(time.Minute), false, 0, 0},
		{"newer undelete applied", t0.Add(2 * time.Minute), false, 1, 0},
	}
	cursor := r1.Cursor
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			ev := req.Events[0]
			ev.Deleted, ev.UpdatedAt = tc.deleted, ts(tc.updatedAt)
			r := decode[model.SyncResponse](t, e.sync(model.SyncRequest{DeviceID: devB, Events: []model.Event{ev}, Since: &cursor}, nil))
			cursor = r.Cursor
			rows := e.syncLog()
			if got := rows[len(rows)-1].Updated; got != tc.wantUpd {
				t.Fatalf("updated = %d, want %d", got, tc.wantUpd)
			}
			if len(r.Changes.Events) != tc.wantChange {
				t.Fatalf("changes = %+v, want %d", r.Changes.Events, tc.wantChange)
			}
		})
	}
}

func TestSyncCursorIncludesOtherDevices(t *testing.T) {
	e := newEnv(t)
	ra := decode[model.SyncResponse](t, e.sync(validRequest(), nil))
	// B pulls everything, then pushes one event.
	rb := decode[model.SyncResponse](t, e.sync(model.SyncRequest{DeviceID: devB}, nil))
	if len(rb.Changes.Events) != 2 || len(rb.Changes.Trackers) != 1 {
		t.Fatalf("B initial pull: %+v", rb.Changes)
	}
	ev := eventOf(3, trk1, testNow.Add(-time.Minute), testNow.Add(-time.Minute))
	rb2 := decode[model.SyncResponse](t, e.sync(model.SyncRequest{DeviceID: devB, Events: []model.Event{ev}, Since: &rb.Cursor}, nil))
	if len(rb2.Changes.Events) != 0 {
		t.Fatalf("B must not get its own event back: %+v", rb2.Changes)
	}
	// A pulls with its old cursor: exactly B's event.
	ra2 := decode[model.SyncResponse](t, e.sync(model.SyncRequest{DeviceID: devA, Since: &ra.Cursor}, nil))
	if len(ra2.Changes.Events) != 1 || ra2.Changes.Events[0].ID != ev.ID || ra2.Changes.Events[0].DeviceID != devB {
		t.Fatalf("A pull: %+v", ra2.Changes)
	}
}

func TestAuth(t *testing.T) {
	body := []byte(`{}`)
	tests := []struct {
		name string
		call call
	}{
		{"no header", call{body: body}},
		{"wrong token", call{token: "wrong", body: body}},
		{"token prefix", call{token: testToken[:len(testToken)-1], body: body}},
		{"token with suffix", call{token: testToken + "x", body: body}},
		{"empty bearer", call{auth: "Bearer ", body: body}},
		{"basic scheme", call{auth: "Basic " + testToken, body: body}},
		{"bare token", call{auth: testToken, body: body}},
		{"lowercase scheme", call{auth: "bearer " + testToken, body: body}},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			e := newEnv(t)
			w := e.do(tc.call)
			if w.Code != 401 {
				t.Fatalf("status %d: %s", w.Code, w.Body)
			}
			eb := decode[model.ErrorBody](t, w)
			if eb.Code != "unauthorized" || eb.RequestID == "" || w.Header().Get("WWW-Authenticate") == "" {
				t.Fatalf("body %+v headers %v", eb, w.Header())
			}
			rows := e.syncLog()
			if len(rows) != 1 || rows[0].RequestID != eb.RequestID || rows[0].ErrorCode.String != "unauthorized" || rows[0].DeviceID.Valid {
				t.Fatalf("want one unauthorized sync_log row without device, got %+v", rows)
			}
		})
	}
}

func TestRateLimitAfterRepeatedFailures(t *testing.T) {
	e := newEnv(t)
	bad := call{token: "wrong", body: []byte(`{}`), ip: "192.0.2.10"}
	for i := 0; i < 5; i++ {
		if w := e.do(bad); w.Code != 401 {
			t.Fatalf("attempt %d: status %d", i, w.Code)
		}
	}
	w := e.do(bad)
	if w.Code != 429 || w.Header().Get("Retry-After") != "60" {
		t.Fatalf("status %d, Retry-After %q", w.Code, w.Header().Get("Retry-After"))
	}
	if eb := decode[model.ErrorBody](t, w); eb.Code != "rate_limited" {
		t.Fatalf("body %+v", eb)
	}
	// Even the right token is refused while blocked.
	good := call{token: testToken, body: []byte(`{}`), ip: "192.0.2.10"}
	if w := e.do(good); w.Code != 429 {
		t.Fatalf("correct token while blocked: status %d", w.Code)
	}
	// Another IP is unaffected.
	good.ip = "192.0.2.11"
	if w := e.do(good); w.Code == 429 {
		t.Fatal("other IP must not be blocked")
	}
	// After the window the block lifts (fake clock, no sleeping).
	e.clk.Advance(time.Minute)
	good.ip = "192.0.2.10"
	if w := e.do(good); w.Code == 429 || w.Code == 401 {
		t.Fatalf("after window: status %d", w.Code)
	}
}

func TestRateLimitUsesForwardedForOnlyWhenTrusted(t *testing.T) {
	for _, trust := range []bool{false, true} {
		e := newEnv(t, func(o *Options) { o.TrustProxy = trust })
		var last int
		for i := 0; i < 6; i++ {
			w := e.do(call{token: "wrong", body: []byte(`{}`), ip: "10.0.0.1", hdr: map[string]string{"X-Forwarded-For": "198.51.100.7, 203.0.113." + string(rune('1'+i))}})
			last = w.Code
		}
		// Trusted: the last XFF entry differs every time, so no single IP reaches the limit.
		// Untrusted: all attempts come from 10.0.0.1 and get blocked.
		if want := map[bool]int{false: 429, true: 401}[trust]; last != want {
			t.Errorf("trust=%v: last status %d, want %d", trust, last, want)
		}
	}
}

func TestBodyTooLarge(t *testing.T) {
	pad := bytes.Repeat([]byte("a"), 2000)
	big := append(append([]byte(`{"device_id":"`), pad...), []byte(`"}`)...)
	tests := []struct {
		name  string
		limit int64
		call  call
	}{
		{"declared length", 1000, call{token: testToken, body: big}},
		{"unknown length", 1000, call{token: testToken, body: big, chunk: true}},
		{"default 1 MiB cap", 0, call{token: testToken, body: bytes.Repeat([]byte(" "), (1<<20)+1)}},
		{"default cap, unknown length", 0, call{token: testToken, body: bytes.Repeat([]byte(" "), (1<<20)+1), chunk: true}},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			e := newEnv(t, func(o *Options) { o.MaxBodyBytes = tc.limit })
			w := e.do(tc.call)
			if w.Code != 413 {
				t.Fatalf("status %d: %.200s", w.Code, w.Body)
			}
			if eb := decode[model.ErrorBody](t, w); eb.Code != "payload_too_large" {
				t.Fatalf("body %+v", eb)
			}
			rows := e.syncLog()
			if len(rows) != 1 || rows[0].Result != "error" || rows[0].ErrorCode.String != "payload_too_large" {
				t.Fatalf("sync_log: %+v", rows)
			}
		})
	}
}

func TestBadRequest(t *testing.T) {
	tests := []struct{ name, body string }{
		{"empty", ``},
		{"not json", `hello`},
		{"truncated", `{"device_id":`},
		{"array", `[]`},
		{"wrong field type", `{"device_id":5}`},
		{"events wrong type", `{"device_id":"` + devA + `","events":"x"}`},
		{"trailing data", `{"device_id":"` + devA + `"} {}`},
		{"trailing garbage", `{"device_id":"` + devA + `"}xyz`},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			e := newEnv(t)
			w := e.do(call{token: testToken, body: []byte(tc.body)})
			if w.Code != 400 {
				t.Fatalf("status %d: %s", w.Code, w.Body)
			}
			if eb := decode[model.ErrorBody](t, w); eb.Code != "bad_request" || eb.RequestID == "" {
				t.Fatalf("body %+v", eb)
			}
			if strings.Contains(w.Body.String(), "hello") {
				t.Fatal("error body must not echo request content")
			}
			rows := e.syncLog()
			if len(rows) != 1 || rows[0].ErrorCode.String != "bad_request" {
				t.Fatalf("sync_log: %+v", rows)
			}
		})
	}
}

func TestValidationFailures(t *testing.T) {
	long := strings.Repeat("x", 65)
	tests := []struct {
		name      string
		mutate    func(*model.SyncRequest)
		wantField string
	}{
		{"device id", func(r *model.SyncRequest) { r.DeviceID = "nope" }, "device_id"},
		{"device id uppercase", func(r *model.SyncRequest) { r.DeviceID = strings.ToUpper(devA) }, "device_id"},
		{"bad cursor", func(r *model.SyncRequest) { s := "!!!"; r.Since = &s }, "since"},
		{"cursor wrong version", func(r *model.SyncRequest) { s := "eDE6MQ"; r.Since = &s }, "since"},
		{"tracker id", func(r *model.SyncRequest) { r.Trackers[0].ID = "1" }, "trackers[0].id"},
		{"empty name", func(r *model.SyncRequest) { r.Trackers[0].Name = "" }, "trackers[0].name"},
		{"blank name", func(r *model.SyncRequest) { r.Trackers[0].Name = "   " }, "trackers[0].name"},
		{"long name", func(r *model.SyncRequest) { r.Trackers[0].Name = long }, "trackers[0].name"},
		{"control char name", func(r *model.SyncRequest) { r.Trackers[0].Name = "a\nb" }, "trackers[0].name"},
		{"icon uppercase", func(r *model.SyncRequest) { r.Trackers[0].Icon = "Snus" }, "trackers[0].icon"},
		{"icon empty", func(r *model.SyncRequest) { r.Trackers[0].Icon = "" }, "trackers[0].icon"},
		{"icon too long", func(r *model.SyncRequest) { r.Trackers[0].Icon = long }, "trackers[0].icon"},
		{"icon path", func(r *model.SyncRequest) { r.Trackers[0].Icon = "../x" }, "trackers[0].icon"},
		{"color short", func(r *model.SyncRequest) { r.Trackers[0].Color = "#FFF" }, "trackers[0].color"},
		{"color no hash", func(r *model.SyncRequest) { r.Trackers[0].Color = "2E7D32" }, "trackers[0].color"},
		{"color non-hex", func(r *model.SyncRequest) { r.Trackers[0].Color = "#GGGGGG" }, "trackers[0].color"},
		{"sort order negative", func(r *model.SyncRequest) { r.Trackers[0].SortOrder = -1 }, "trackers[0].sort_order"},
		{"event id", func(r *model.SyncRequest) { r.Events[1].ID = "x" }, "events[1].id"},
		{"event tracker id", func(r *model.SyncRequest) { r.Events[0].TrackerID = "x" }, "events[0].tracker_id"},
		{"timestamp without ms", func(r *model.SyncRequest) { r.Events[0].TimestampUTC = "2026-12-18T07:15:30Z" }, "events[0].timestamp_utc"},
		{"timestamp with offset", func(r *model.SyncRequest) { r.Events[0].TimestampUTC = "2026-12-18T07:15:30.000+01:00" }, "events[0].timestamp_utc"},
		{"timestamp before 2020", func(r *model.SyncRequest) { r.Events[0].TimestampUTC = "2019-12-31T23:59:59.999Z" }, "events[0].timestamp_utc"},
		{"timestamp too far ahead", func(r *model.SyncRequest) { r.Events[0].TimestampUTC = "2026-12-20T12:00:00.001Z" }, "events[0].timestamp_utc"},
		{"offset too big", func(r *model.SyncRequest) { r.Events[0].UTCOffsetMinutes = 841 }, "events[0].utc_offset_minutes"},
		{"offset too small", func(r *model.SyncRequest) { r.Events[0].UTCOffsetMinutes = -841 }, "events[0].utc_offset_minutes"},
		{"source", func(r *model.SyncRequest) { r.Events[0].Source = "watch" }, "events[0].source"},
		{"created_at", func(r *model.SyncRequest) { r.Events[0].CreatedAt = "yesterday" }, "events[0].created_at"},
		{"updated_at", func(r *model.SyncRequest) { r.Trackers[0].UpdatedAt = "" }, "trackers[0].updated_at"},
		{"unknown tracker", func(r *model.SyncRequest) { r.Events[1].TrackerID = "99999999-9999-4999-8999-999999999999" }, "events[1].tracker_id"},
		{"too many events", func(r *model.SyncRequest) {
			r.Events = make([]model.Event, MaxEventsPerRequest+1)
			for i := range r.Events {
				r.Events[i] = r.Events[0]
			}
			r.Events[0] = validRequest().Events[0]
		}, "events"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			e := newEnv(t)
			req := validRequest()
			tc.mutate(&req)
			w := e.sync(req, nil)
			if w.Code != 422 {
				t.Fatalf("status %d: %.300s", w.Code, w.Body)
			}
			eb := decode[model.ErrorBody](t, w)
			if eb.Code != "validation_failed" || eb.RequestID == "" {
				t.Fatalf("body %+v", eb)
			}
			found := false
			for _, d := range eb.Details {
				found = found || d.Field == tc.wantField
				if d.Message == "" {
					t.Fatalf("empty message: %+v", d)
				}
			}
			if !found {
				t.Fatalf("details %+v do not mention %q", eb.Details, tc.wantField)
			}
			if h := e.st.Health(context.Background()); h.Events != 0 || h.Trackers != 0 {
				t.Fatalf("nothing may be stored on a rejected request: %+v", h)
			}
			rows := e.syncLog()
			if len(rows) != 1 || rows[0].ErrorCode.String != "validation_failed" || rows[0].Result != "error" {
				t.Fatalf("sync_log: %+v", rows)
			}
		})
	}
}

func TestValidationCapsErrorList(t *testing.T) {
	req := validRequest()
	req.Events = make([]model.Event, 100)
	if errs := Validate(&req, testNow); len(errs) != maxFieldErrors {
		t.Fatalf("got %d errors, want cap %d", len(errs), maxFieldErrors)
	}
}

func TestRequestIDEchoedAndLogged(t *testing.T) {
	tests := []struct {
		name     string
		incoming string
		keep     bool
	}{
		{"valid is kept", reqID, true},
		{"missing is generated", "", false},
		{"invalid is replaced", "not-a-uuid\nINJECT", false},
		{"uppercase is replaced", strings.ToUpper(reqID), false},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			e := newEnv(t)
			hdr := map[string]string{"X-Client-Version": "1.2.3"}
			if tc.incoming != "" {
				hdr["X-Request-ID"] = tc.incoming
			}
			w := e.sync(validRequest(), hdr)
			got := w.Header().Get("X-Request-ID")
			if !model.IsUUID(got) || (tc.keep && got != tc.incoming) || (!tc.keep && tc.incoming != "" && got == tc.incoming) {
				t.Fatalf("X-Request-ID = %q", got)
			}
			if body := decode[model.SyncResponse](t, w); body.RequestID != got {
				t.Fatalf("body request_id %q != header %q", body.RequestID, got)
			}
			var logged map[string]any
			for _, rec := range e.logRecords() {
				if rec["msg"] == "request" && rec["path"] == "/api/sync" {
					logged = rec
				}
			}
			if logged == nil {
				t.Fatalf("no access log line in %s", e.logs)
			}
			for k, want := range map[string]any{"request_id": got, "device": devA, "method": "POST", "status": float64(200),
				"trackers_in": float64(1), "events_in": float64(2), "inserted": float64(3), "updated": float64(0)} {
				if logged[k] != want {
					t.Errorf("log %s = %v, want %v", k, logged[k], want)
				}
			}
			if _, ok := logged["duration_ms"]; !ok {
				t.Error("log has no duration_ms")
			}
			if rows := e.syncLog(); rows[0].RequestID != got || rows[0].ClientVersion != "1.2.3" || rows[0].DeviceID.String != devA {
				t.Fatalf("sync_log row %+v", rows[0])
			}
		})
	}
}

func TestErrorBodiesCarryRequestID(t *testing.T) {
	e := newEnv(t)
	w := e.do(call{token: testToken, body: []byte(`oops`), hdr: map[string]string{"X-Request-ID": reqID}})
	if eb := decode[model.ErrorBody](t, w); eb.RequestID != reqID || w.Header().Get("X-Request-ID") != reqID {
		t.Fatalf("body %+v header %q", eb, w.Header().Get("X-Request-ID"))
	}
}

func TestSecretsNeverLogged(t *testing.T) {
	e := newEnv(t)
	const marker = "TRACKER-NAME-MARKER-123"
	req := validRequest()
	req.Trackers[0].Name = marker
	e.sync(req, nil)                                                       // success
	e.do(call{token: testToken, body: []byte(`{"device_id": "` + marker)}) // bad request containing the marker
	e.do(call{token: "attacker-guess-" + testToken, body: []byte(`{}`)})   // wrong token
	e.do(call{auth: "Bearer " + testToken + "\n" + testToken, body: nil})  // weird header
	e.do(call{method: "GET", path: "/api/health"})
	out := e.logs.String()
	if out == "" {
		t.Fatal("expected log output")
	}
	for _, secret := range []string{testToken, "attacker-guess", marker} {
		if strings.Contains(out, secret) {
			t.Fatalf("log contains %q:\n%s", secret, out)
		}
	}
}

func TestSyncLogRecordsFailuresAfterAuth(t *testing.T) {
	e := newEnv(t)
	e.sync(validRequest(), nil)                     // ok
	e.do(call{token: testToken, body: []byte(`x`)}) // 400
	bad := validRequest()
	bad.Events[0].Source = "zzz"
	e.sync(bad, nil)                               // 422 (device known)
	e.do(call{token: "wrong", body: []byte(`{}`)}) // 401: logged without device
	rows := e.syncLog()
	if len(rows) != 4 {
		t.Fatalf("rows = %+v, want 4", rows)
	}
	want := []struct{ result, code string }{{"ok", ""}, {"error", "bad_request"}, {"error", "validation_failed"}, {"error", "unauthorized"}}
	for i, w := range want {
		if rows[i].Result != w.result || rows[i].ErrorCode.String != w.code {
			t.Errorf("row %d = %+v, want %+v", i, rows[i], w)
		}
	}
	if rows[1].DeviceID.Valid {
		t.Error("device_id must be NULL when the body could not be parsed")
	}
	if rows[2].DeviceID.String != devA || rows[2].EventsIn != 2 {
		t.Errorf("422 row should carry device and counts: %+v", rows[2])
	}
	if rows[0].ClientVersion != "unknown" {
		t.Errorf("client_version = %q, want unknown", rows[0].ClientVersion)
	}
}

func TestClientVersionSanitised(t *testing.T) {
	e := newEnv(t)
	e.sync(validRequest(), map[string]string{"X-Client-Version": "<script>"})
	if got := e.syncLog()[0].ClientVersion; got != "invalid" {
		t.Fatalf("client_version = %q", got)
	}
}

func TestInternalErrorWhenStoreDown(t *testing.T) {
	e := newEnv(t)
	_ = e.st.Close()
	w := e.sync(validRequest(), nil)
	if w.Code != 500 {
		t.Fatalf("status %d", w.Code)
	}
	if eb := decode[model.ErrorBody](t, w); eb.Code != "internal" || strings.Contains(w.Body.String(), "sql") {
		t.Fatalf("body %s", w.Body)
	}
	var sawSyncErr, sawLogErr bool
	for _, rec := range e.logRecords() {
		sawSyncErr = sawSyncErr || rec["msg"] == "sync failed"
		sawLogErr = sawLogErr || rec["msg"] == "write sync_log failed"
	}
	if !sawSyncErr || !sawLogErr {
		t.Fatalf("expected error logs for the failed sync and the failed sync_log write: %s", e.logs)
	}
}

func TestHealth(t *testing.T) {
	e := newEnv(t)
	w := e.do(call{method: "GET", path: "/api/health"}) // no auth
	if w.Code != 200 {
		t.Fatalf("status %d", w.Code)
	}
	h := decode[healthBody](t, w)
	if h.Status != "ok" || h.Version != "1.0.0" || h.Commit != "abc1234" || !h.DBOK || h.SchemaVersion < 2 {
		t.Fatalf("health %+v", h)
	}
	_ = e.st.Close()
	w = e.do(call{method: "GET", path: "/api/health"})
	h = decode[healthBody](t, w)
	if w.Code != 503 || h.DBOK || h.Status != "degraded" {
		t.Fatalf("after close: %d %+v", w.Code, h)
	}
	if w := e.do(call{method: "POST", path: "/api/health"}); w.Code != 405 || w.Header().Get("Allow") == "" {
		t.Fatalf("POST health: %d", w.Code)
	}
}

func TestRoutingErrors(t *testing.T) {
	e := newEnv(t)
	tests := []struct {
		method, path string
		status       int
		code         string
	}{
		{"GET", "/", 404, "not_found"},
		{"GET", "/api/other", 404, "not_found"},
		{"GET", "/api/sync", 405, "method_not_allowed"},
		{"PUT", "/api/sync", 405, "method_not_allowed"},
		{"DELETE", "/api/health", 405, "method_not_allowed"},
	}
	for _, tc := range tests {
		w := e.do(call{method: tc.method, path: tc.path})
		if w.Code != tc.status || decode[model.ErrorBody](t, w).Code != tc.code {
			t.Errorf("%s %s: %d %s", tc.method, tc.path, w.Code, w.Body)
		}
	}
}

func TestPanicRecovery(t *testing.T) {
	e := newEnv(t)
	s := &Server{log: slogOf(e), clock: e.clk}
	h := s.requestID(s.accessLog(s.recoverPanic(http.HandlerFunc(func(http.ResponseWriter, *http.Request) {
		panic("boom with secret")
	}))))
	w := httptest.NewRecorder()
	h.ServeHTTP(w, httptest.NewRequest("GET", "/x", nil))
	if w.Code != 500 {
		t.Fatalf("status %d", w.Code)
	}
	eb := decode[model.ErrorBody](t, w)
	if eb.Code != "internal" || strings.Contains(w.Body.String(), "boom") || eb.RequestID == "" {
		t.Fatalf("body %s", w.Body)
	}
	var sawPanic, saw500 bool
	for _, rec := range e.logRecords() {
		sawPanic = sawPanic || (rec["msg"] == "panic in handler" && rec["request_id"] == eb.RequestID)
		saw500 = saw500 || (rec["msg"] == "request" && rec["status"] == float64(500))
	}
	if !sawPanic || !saw500 {
		t.Fatalf("logs: %s", e.logs)
	}
}

func TestCursorRoundTrip(t *testing.T) {
	for _, n := range []int64{0, 1, 42, 1 << 40} {
		got, err := ParseCursor(EncodeCursor(n))
		if err != nil || got != n {
			t.Errorf("round trip %d: %d, %v", n, got, err)
		}
	}
	if n, err := ParseCursor(""); err != nil || n != 0 {
		t.Errorf("empty cursor: %d %v", n, err)
	}
	for _, bad := range []string{"!", "djE6", "djE6LTE", "djE6MDE", "djE6MQ=="} {
		if _, err := ParseCursor(bad); err == nil {
			t.Errorf("ParseCursor(%q) should fail", bad)
		}
	}
}

func TestResponseJSONHasNoNullArrays(t *testing.T) {
	e := newEnv(t)
	w := e.sync(model.SyncRequest{DeviceID: devA}, nil)
	var raw map[string]json.RawMessage
	if err := json.Unmarshal(w.Body.Bytes(), &raw); err != nil {
		t.Fatal(err)
	}
	for _, k := range []string{"accepted_event_ids", "accepted_tracker_ids"} {
		if string(raw[k]) != "[]" {
			t.Errorf("%s = %s, want []", k, raw[k])
		}
	}
}
