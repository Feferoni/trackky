package api

import (
	"bytes"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"reflect"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/model"
)

const contractDir = "../../../contract"

func readFixture(t *testing.T, name string) []byte {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(contractDir, name))
	if err != nil {
		t.Fatal(err)
	}
	return b
}

// strictDecode decodes b into v rejecting unknown fields, so a fixture field the Go types
// do not know about fails the test.
func strictDecode(t *testing.T, b []byte, v any) {
	t.Helper()
	dec := json.NewDecoder(bytes.NewReader(b))
	dec.DisallowUnknownFields()
	if err := dec.Decode(v); err != nil {
		t.Fatalf("decode: %v", err)
	}
}

func sameJSON(t *testing.T, got, want []byte) {
	t.Helper()
	var g, w any
	if err := json.Unmarshal(got, &g); err != nil {
		t.Fatalf("got is not JSON: %v\n%s", err, got)
	}
	if err := json.Unmarshal(want, &w); err != nil {
		t.Fatalf("want is not JSON: %v", err)
	}
	if !reflect.DeepEqual(g, w) {
		t.Fatalf("JSON differs\n got: %s\nwant: %s", got, want)
	}
}

func TestContractFixturesRoundTrip(t *testing.T) {
	tests := []struct {
		file string
		new  func() any
	}{
		{"sync_request.json", func() any { return &model.SyncRequest{} }},
		{"sync_response.json", func() any { return &model.SyncResponse{} }},
		{"health_response.json", func() any { return &healthBody{} }},
		{"error_unauthorized.json", func() any { return &model.ErrorBody{} }},
		{"error_rate_limited.json", func() any { return &model.ErrorBody{} }},
		{"error_bad_request.json", func() any { return &model.ErrorBody{} }},
		{"error_validation_failed.json", func() any { return &model.ErrorBody{} }},
		{"error_payload_too_large.json", func() any { return &model.ErrorBody{} }},
		{"error_internal.json", func() any { return &model.ErrorBody{} }},
		{"error_not_found.json", func() any { return &model.ErrorBody{} }},
		{"error_method_not_allowed.json", func() any { return &model.ErrorBody{} }},
	}
	for _, tc := range tests {
		t.Run(tc.file, func(t *testing.T) {
			raw := readFixture(t, tc.file)
			v := tc.new()
			strictDecode(t, raw, v)
			out, err := json.Marshal(v)
			if err != nil {
				t.Fatal(err)
			}
			sameJSON(t, out, raw)
		})
	}
}

func TestContractRequestFixtureIsValid(t *testing.T) {
	var req model.SyncRequest
	strictDecode(t, readFixture(t, "sync_request.json"), &req)
	if errs := Validate(&req, testNow); len(errs) != 0 {
		t.Fatalf("fixture invalid: %v", errs)
	}
	if _, err := DecodeSync(bytes.NewReader(readFixture(t, "sync_request.json"))); err != nil {
		t.Fatal(err)
	}
}

// TestContractEndToEnd posts the request fixture to a server seeded with another device's
// data and expects exactly the response fixture.
func TestContractEndToEnd(t *testing.T) {
	e := newEnv(t)
	hdr := map[string]string{"X-Request-ID": reqID, "X-Client-Version": "1.0.0"}

	// seq 1: device A's own tracker, seq 2-3: device B's tracker and event.
	var a model.SyncRequest
	strictDecode(t, readFixture(t, "sync_request.json"), &a)
	var want model.SyncResponse
	strictDecode(t, readFixture(t, "sync_response.json"), &want)

	if w := e.sync(model.SyncRequest{DeviceID: devA, Trackers: a.Trackers[:1]}, nil); w.Code != http.StatusOK {
		t.Fatalf("seed A: %d %s", w.Code, w.Body)
	}
	seedB := model.SyncRequest{DeviceID: devB, Trackers: want.Changes.Trackers, Events: want.Changes.Events}
	for i := range seedB.Trackers {
		seedB.Trackers[i].DeviceID = ""
	}
	for i := range seedB.Events {
		seedB.Events[i].DeviceID = ""
	}
	if w := e.sync(seedB, nil); w.Code != http.StatusOK {
		t.Fatalf("seed B: %d %s", w.Code, w.Body)
	}

	w := e.do(call{token: testToken, body: readFixture(t, "sync_request.json"), hdr: hdr})
	if w.Code != http.StatusOK {
		t.Fatalf("status %d: %s", w.Code, w.Body)
	}
	sameJSON(t, w.Body.Bytes(), readFixture(t, "sync_response.json"))
	if got := w.Header().Get("X-Request-ID"); got != reqID {
		t.Fatalf("X-Request-ID = %q", got)
	}
}

// TestContractErrors triggers each documented error and compares with its fixture.
func TestContractErrors(t *testing.T) {
	hdr := map[string]string{"X-Request-ID": reqID}
	badOffsetAndSource := func() []byte {
		req := validRequest()
		req.Events = req.Events[:1]
		req.Events[0].UTCOffsetMinutes = 900
		req.Events[0].Source = "watch"
		b, _ := json.Marshal(req)
		return b
	}()
	tests := []struct {
		file   string
		status int
		setup  func(*env)
		call   call
	}{
		{"error_unauthorized.json", 401, nil, call{token: "wrong", body: []byte(`{}`)}},
		{"error_bad_request.json", 400, nil, call{token: testToken, body: []byte(`not json`)}},
		{"error_validation_failed.json", 422, nil, call{token: testToken, body: badOffsetAndSource}},
		{"error_payload_too_large.json", 413, nil, call{token: testToken, body: bytes.Repeat([]byte(" "), (1<<20)+1)}},
		{"error_not_found.json", 404, nil, call{method: "GET", path: "/nope"}},
		{"error_method_not_allowed.json", 405, nil, call{method: "GET", path: "/api/sync"}},
		{"error_internal.json", 500, func(e *env) { _ = e.st.Close() }, call{token: testToken, body: func() []byte { b, _ := json.Marshal(validRequest()); return b }()}},
		{"error_rate_limited.json", 429, func(e *env) {
			for i := 0; i < 5; i++ {
				e.do(call{token: "wrong", body: []byte(`{}`)})
			}
		}, call{token: "wrong", body: []byte(`{}`)}},
	}
	for _, tc := range tests {
		t.Run(tc.file, func(t *testing.T) {
			e := newEnv(t)
			if tc.setup != nil {
				tc.setup(e)
			}
			tc.call.hdr = hdr
			w := e.do(tc.call)
			if w.Code != tc.status {
				t.Fatalf("status %d, want %d: %s", w.Code, tc.status, w.Body)
			}
			sameJSON(t, w.Body.Bytes(), readFixture(t, tc.file))
		})
	}
}

func TestContractHealth(t *testing.T) {
	e := newEnv(t)
	req := validRequest()
	req.Trackers = append(req.Trackers, trackerOf("c4d6e8f0-1a2b-4c3d-8e4f-5a6b7c8d9e0f", "Coffee", testNow.Add(-time.Hour)))
	req.Events = append(req.Events, eventOf(3, trk1, testNow.Add(-time.Hour), testNow.Add(-time.Hour)))
	if w := e.sync(req, nil); w.Code != 200 {
		t.Fatalf("seed: %s", w.Body)
	}
	w := e.do(call{method: "GET", path: "/api/health"})
	if w.Code != 200 {
		t.Fatalf("status %d", w.Code)
	}
	sameJSON(t, w.Body.Bytes(), readFixture(t, "health_response.json"))
}
