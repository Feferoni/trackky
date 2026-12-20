package api

import (
	"encoding/json"
	"fmt"
	"net/http"
	"strings"
	"testing"

	"github.com/feferoni/trackky/server/internal/model"
)

const (
	fPrice  = "f0000001-0000-4000-8000-000000000001"
	fPouch  = "f0000001-0000-4000-8000-000000000002"
	fNote   = "f0000001-0000-4000-8000-000000000003"
	snusOK  = `[{"id":"` + fPrice + `","name":"Price","kind":"money","value":"46"},{"id":"` + fPouch + `","name":"Pouches","kind":"number","value":"20"},{"id":"` + fNote + `","name":"Note","kind":"text","value":"x"}]`
	formOK  = `{"items":[{"field":"` + fPrice + `"},{"op":"div"},{"field":"` + fPouch + `"}]}`
	trackFn = `{"id":"` + trk1 + `","name":"Snus","icon":"snus","color":"#2E7D32","sort_order":0,"archived":false,"created_at":"2026-12-19T11:00:00.000Z","updated_at":"2026-12-19T11:00:00.000Z"%s}`
)

func trackerJSON(extra string) string { return fmt.Sprintf(trackFn, extra) }

// decodeValidate decodes a request the way the server does (so key presence is recorded) and validates it.
func decodeValidate(t *testing.T, trackers, events string) []model.FieldError {
	t.Helper()
	body := `{"device_id":"` + devA + `","trackers":[` + trackers + `],"events":[` + events + `]}`
	req, err := DecodeSync(strings.NewReader(body))
	if err != nil {
		t.Fatalf("decode: %v", err)
	}
	return Validate(&req, testNow)
}

func repeatItems(n int) string {
	var parts []string
	for i := 0; i < n; i++ {
		parts = append(parts, `{"const":"1"}`)
	}
	return strings.Join(parts, `,{"op":"add"},`)
}

func TestValidateTrackerFieldsAndFormula(t *testing.T) {
	nested := func(depth int) string {
		g := `{"items":[{"const":"1"}]}`
		for i := 0; i < depth; i++ {
			g = `{"items":[{"group":` + g + `},{"op":"add"},{"const":"1"}]}`
		}
		return g
	}
	manyFields := func(n int) string {
		var fs []string
		for i := 0; i < n; i++ {
			fs = append(fs, fmt.Sprintf(`{"id":"f0000002-0000-4000-8000-%012d","name":"f%d","kind":"number","value":"1"}`, i, i))
		}
		return "[" + strings.Join(fs, ",") + "]"
	}
	tests := []struct {
		name  string
		extra string
		want  string // field path of the first error; "" = valid
	}{
		{"old client, no keys", ``, ""},
		{"fields and formula", `,"fields":` + snusOK + `,"cost_formula":` + formOK, ""},
		{"fields, no formula", `,"fields":` + snusOK + `,"cost_formula":null`, ""},
		{"empty fields", `,"fields":[],"cost_formula":null`, ""},
		{"fields without cost_formula key", `,"fields":` + snusOK, "trackers[0].fields"},
		{"cost_formula without fields key", `,"cost_formula":` + formOK, "trackers[0].fields"},
		{"fields null", `,"fields":null,"cost_formula":null`, "trackers[0].fields"},
		{"11 fields", `,"fields":` + manyFields(11) + `,"cost_formula":null`, "trackers[0].fields"},
		{"10 fields", `,"fields":` + manyFields(10) + `,"cost_formula":null`, ""},
		{"two money fields", `,"fields":[{"id":"` + fPrice + `","name":"A","kind":"money","value":"1"},{"id":"` + fPouch + `","name":"B","kind":"money","value":"1"}],"cost_formula":null`, "trackers[0].fields[1].kind"},
		{"unknown kind", `,"fields":[{"id":"` + fPrice + `","name":"A","kind":"bool","value":"1"}],"cost_formula":null`, "trackers[0].fields[0].kind"},
		{"duplicate names", `,"fields":[{"id":"` + fPrice + `","name":"A","kind":"number","value":"1"},{"id":"` + fPouch + `","name":" a","kind":"number","value":"1"}],"cost_formula":null`, "trackers[0].fields[1].name"},
		{"long text value", `,"fields":[{"id":"` + fPrice + `","name":"A","kind":"text","value":"` + strings.Repeat("x", 201) + `"}],"cost_formula":null`, "trackers[0].fields[0].value"},
		{"19 digit money", `,"fields":[{"id":"` + fPrice + `","name":"A","kind":"money","value":"1234567890123456789"}],"cost_formula":null`, "trackers[0].fields[0].value"},
		{"formula points at text field", `,"fields":` + snusOK + `,"cost_formula":{"items":[{"field":"` + fNote + `"}]}`, "trackers[0].cost_formula.items[0].field"},
		{"formula points at unknown field", `,"fields":` + snusOK + `,"cost_formula":{"items":[{"field":"f0000009-0000-4000-8000-000000000009"}]}`, "trackers[0].cost_formula.items[0].field"},
		{"unknown op", `,"fields":` + snusOK + `,"cost_formula":{"items":[{"const":"1"},{"op":"pow"},{"const":"2"}]}`, "trackers[0].cost_formula.items[1].op"},
		{"negative constant", `,"fields":` + snusOK + `,"cost_formula":{"items":[{"const":"-1"}]}`, "trackers[0].cost_formula.items[0].const"},
		{"empty items", `,"fields":` + snusOK + `,"cost_formula":{"items":[]}`, "trackers[0].cost_formula.items"},
		{"empty bracket", `,"fields":` + snusOK + `,"cost_formula":{"items":[{"group":{"items":[]}}]}`, "trackers[0].cost_formula.items[0].group.items"},
		{"two ops in a row", `,"fields":` + snusOK + `,"cost_formula":{"items":[{"const":"1"},{"op":"add"},{"op":"add"},{"op":"add"},{"const":"1"}]}`, "trackers[0].cost_formula.items[2]"},
		{"even length", `,"fields":` + snusOK + `,"cost_formula":{"items":[{"const":"1"},{"op":"add"}]}`, "trackers[0].cost_formula.items"},
		{"item with two members", `,"fields":` + snusOK + `,"cost_formula":{"items":[{"const":"1","field":"` + fPrice + `"}]}`, "trackers[0].cost_formula.items[0]"},
		{"depth 4", `,"fields":[],"cost_formula":` + nested(4), ""},
		{"depth 5", `,"fields":[],"cost_formula":` + nested(5), "trackers[0].cost_formula.items[0].group.items[0].group.items[0].group.items[0].group.items[0].group"},
		{"20 operands", `,"fields":[],"cost_formula":{"items":[` + repeatItems(20) + `]}`, ""},
		{"21 operands", `,"fields":[],"cost_formula":{"items":[` + repeatItems(21) + `]}`, "trackers[0].cost_formula.items"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			errs := decodeValidate(t, trackerJSON(tc.extra), ``)
			switch {
			case tc.want == "" && len(errs) != 0:
				t.Fatalf("unexpected errors: %v", errs)
			case tc.want != "" && (len(errs) == 0 || errs[0].Field != tc.want):
				t.Fatalf("errors = %v, want first at %q", errs, tc.want)
			}
		})
	}
}

func TestValidateEventCost(t *testing.T) {
	ev := func(extra string) string {
		return `{"id":"e0000001-0000-4000-8000-000000000001","tracker_id":"` + trk1 + `","timestamp_utc":"2026-12-19T10:00:00.000Z","utc_offset_minutes":60,"source":"app","deleted":false,"created_at":"2026-12-19T10:00:00.000Z","updated_at":"2026-12-19T10:00:00.000Z"` + extra + `}`
	}
	tests := []struct {
		name, extra, want string
	}{
		{"no cost keys", ``, ""},
		{"null cost", `,"cost_micros":null,"currency":null`, ""},
		{"cost", `,"cost_micros":2300000,"currency":"SEK"`, ""},
		{"zero cost", `,"cost_micros":0,"currency":"JPY"`, ""},
		{"max cost", `,"cost_micros":1000000000000,"currency":"SEK"`, ""},
		{"over max", `,"cost_micros":1000000000001,"currency":"SEK"`, "events[0].cost_micros"},
		{"negative", `,"cost_micros":-1,"currency":"SEK"`, "events[0].cost_micros"},
		{"cost without currency", `,"cost_micros":5`, "events[0].cost_micros"},
		{"currency without cost", `,"currency":"SEK"`, "events[0].cost_micros"},
		{"lower-case currency", `,"cost_micros":5,"currency":"sek"`, "events[0].currency"},
		{"two letters", `,"cost_micros":5,"currency":"SE"`, "events[0].currency"},
		{"digits", `,"cost_micros":5,"currency":"S3K"`, "events[0].currency"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			errs := decodeValidate(t, trackerJSON(``), ev(tc.extra))
			switch {
			case tc.want == "" && len(errs) != 0:
				t.Fatalf("unexpected errors: %v", errs)
			case tc.want != "" && (len(errs) == 0 || errs[0].Field != tc.want):
				t.Fatalf("errors = %v, want first at %q", errs, tc.want)
			}
		})
	}
	// A float or string where an integer is wanted is a 400 at decode time.
	for _, bad := range []string{`,"cost_micros":2.5,"currency":"SEK"`, `,"cost_micros":"5","currency":"SEK"`} {
		body := `{"device_id":"` + devA + `","trackers":[],"events":[` + ev(bad) + `]}`
		if _, err := DecodeSync(strings.NewReader(body)); err == nil {
			t.Fatalf("decoded %s", bad)
		}
	}
}

// Through the HTTP API: a 422 stores nothing, with the stable code and without echoing the input.
func TestSyncRejectsBadFieldsOverHTTP(t *testing.T) {
	e := newEnv(t)
	body := `{"device_id":"` + devA + `","trackers":[` + trackerJSON(`,"fields":[{"id":"nope","name":"SECRETNAME","kind":"money","value":"1"}],"cost_formula":null`) + `],"events":[]}`
	w := e.do(call{token: testToken, body: []byte(body)})
	if w.Code != http.StatusUnprocessableEntity {
		t.Fatalf("status %d: %s", w.Code, w.Body)
	}
	eb := decode[model.ErrorBody](t, w)
	if eb.Code != model.CodeValidationFailed || len(eb.Details) == 0 || eb.Details[0].Field != "trackers[0].fields[0].id" {
		t.Fatalf("body = %+v", eb)
	}
	if strings.Contains(w.Body.String(), "SECRETNAME") || strings.Contains(e.logs.String(), "SECRETNAME") {
		t.Fatal("request content echoed or logged")
	}
}

// Old clients: a tracker push without the keys keeps the stored fields and formula; an event update
// without the cost keys keeps the stored cost.
func TestOldClientKeepsFieldsAndCostOverHTTP(t *testing.T) {
	e := newEnv(t)
	evJSON := func(updated, extra string, deleted bool) string {
		return fmt.Sprintf(`{"id":"e0000001-0000-4000-8000-000000000001","tracker_id":"%s","timestamp_utc":"2026-12-19T10:00:00.000Z","utc_offset_minutes":60,"source":"app","deleted":%v,"created_at":"2026-12-19T10:00:00.000Z","updated_at":"%s"%s}`, trk1, deleted, updated, extra)
	}
	post := func(dev, trackers, events string) model.SyncResponse {
		w := e.do(call{token: testToken, body: []byte(`{"device_id":"` + dev + `","trackers":[` + trackers + `],"events":[` + events + `],"since":null}`)})
		if w.Code != http.StatusOK {
			t.Fatalf("status %d: %s", w.Code, w.Body)
		}
		return decode[model.SyncResponse](t, w)
	}
	post(devA, trackerJSON(`,"fields":`+snusOK+`,"cost_formula":`+formOK), evJSON("2026-12-19T10:00:00.000Z", `,"cost_micros":2300000,"currency":"SEK"`, false))
	// Old client (device B) renames the tracker and soft-deletes the event, sending no new keys.
	oldTracker := strings.Replace(trackerJSON(``), `"name":"Snus"`, `"name":"Snus renamed"`, 1)
	oldTracker = strings.Replace(oldTracker, `"updated_at":"2026-12-19T11:00:00.000Z"`, `"updated_at":"2026-12-19T11:30:00.000Z"`, 1)
	post(devB, oldTracker, evJSON("2026-12-19T11:30:00.000Z", ``, true))
	got := post(devA, ``, ``)
	if len(got.Changes.Trackers) != 1 || got.Changes.Trackers[0].Name != "Snus renamed" {
		t.Fatalf("trackers = %+v", got.Changes.Trackers)
	}
	tr := got.Changes.Trackers[0]
	if len(tr.Fields) != 3 || tr.CostFormula == nil || len(tr.CostFormula.Items) != 3 {
		t.Fatalf("fields/formula lost: %+v", tr)
	}
	ev := got.Changes.Events[0]
	if !ev.Deleted || ev.CostMicros == nil || *ev.CostMicros != 2300000 || *ev.Currency != "SEK" {
		t.Fatalf("cost lost: %+v", ev)
	}
	// A new client's explicit null formula and empty fields do replace.
	clear := strings.Replace(trackerJSON(`,"fields":[],"cost_formula":null`), `"updated_at":"2026-12-19T11:00:00.000Z"`, `"updated_at":"2026-12-19T11:45:00.000Z"`, 1)
	post(devB, clear, ``)
	got = post(devA, ``, ``)
	if tr := got.Changes.Trackers[0]; len(tr.Fields) != 0 || tr.CostFormula != nil {
		t.Fatalf("explicit clear ignored: %+v", tr)
	}
	b, _ := json.Marshal(got.Changes.Trackers[0])
	if !strings.Contains(string(b), `"fields":[]`) || !strings.Contains(string(b), `"cost_formula":null`) {
		t.Fatalf("response keys: %s", b)
	}
}
