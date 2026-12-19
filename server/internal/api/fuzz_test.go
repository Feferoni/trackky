package api

import (
	"bytes"
	"encoding/json"
	"os"
	"path/filepath"
	"testing"

	"github.com/feferoni/trackky/server/internal/model"
)

// FuzzDecodeSync checks that arbitrary bytes never panic the decoder or validator, and that
// a request which passes validation stays valid after a JSON round trip.
func FuzzDecodeSync(f *testing.F) {
	for _, name := range []string{"sync_request.json", "sync_response.json"} {
		if b, err := os.ReadFile(filepath.Join(contractDir, name)); err == nil {
			f.Add(b)
		}
	}
	valid, _ := json.Marshal(validRequest())
	f.Add(valid)
	for _, s := range []string{``, `{}`, `[]`, `null`, `{"device_id":null}`, `{"events":[{}]}`, `{"events":[null]}`, `{"events":[{"utc_offset_minutes":null}]}`,
		`{"since":5}`, `{"trackers":[{"name":"\u0000"}]}`, "{\"since\":\"\xff\"}", `{"events":` + "[" + `{"utc_offset_minutes":1e400}` + "]}"} {
		f.Add([]byte(s))
	}
	f.Fuzz(func(t *testing.T, data []byte) {
		req, err := DecodeSync(bytes.NewReader(data))
		if err != nil {
			return
		}
		errs := Validate(&req, testNow)
		if len(errs) > maxFieldErrors {
			t.Fatalf("too many field errors: %d", len(errs))
		}
		if len(errs) != 0 {
			return
		}
		out, err := json.Marshal(req)
		if err != nil {
			t.Fatalf("marshal valid request: %v", err)
		}
		again, err := DecodeSync(bytes.NewReader(out))
		if err != nil {
			t.Fatalf("round trip decode: %v", err)
		}
		if errs := Validate(&again, testNow); len(errs) != 0 {
			t.Fatalf("round trip became invalid: %v", errs)
		}
		if req.Since != nil {
			if _, err := ParseCursor(*req.Since); err != nil {
				t.Fatalf("valid request has bad cursor: %v", err)
			}
		}
		_ = model.IsUUID(req.DeviceID)
	})
}
