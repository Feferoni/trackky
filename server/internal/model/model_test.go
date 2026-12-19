package model

import (
	"encoding/json"
	"testing"
	"time"
)

func TestIsUUID(t *testing.T) {
	tests := []struct {
		in   string
		want bool
	}{
		{"3f2b8c1e-5d4a-4b7e-9c1a-0e2f4a6b8c10", true},
		{"00000000-0000-0000-0000-000000000000", true},
		{"3F2B8C1E-5D4A-4B7E-9C1A-0E2F4A6B8C10", false}, // uppercase rejected
		{"3f2b8c1e-5d4a-4b7e-9c1a-0e2f4a6b8c1", false},  // short
		{"3f2b8c1e-5d4a-4b7e-9c1a-0e2f4a6b8c1g", false}, // non-hex
		{"3f2b8c1e05d4a-4b7e-9c1a-0e2f4a6b8c10", false}, // misplaced dash
		{"", false},
	}
	for _, tc := range tests {
		if got := IsUUID(tc.in); got != tc.want {
			t.Errorf("IsUUID(%q) = %v, want %v", tc.in, got, tc.want)
		}
	}
}

func TestNewUUID(t *testing.T) {
	a, b := NewUUID(), NewUUID()
	if !IsUUID(a) || !IsUUID(b) || a == b {
		t.Fatalf("bad uuids %q %q", a, b)
	}
	if a[14] != '4' {
		t.Fatalf("not version 4: %q", a)
	}
	if c := a[19]; c != '8' && c != '9' && c != 'a' && c != 'b' {
		t.Fatalf("bad variant: %q", a)
	}
}

func TestTimeRoundTrip(t *testing.T) {
	ts := time.Date(2026, 5, 6, 7, 8, 9, 123_000_000, time.FixedZone("x", 3600))
	s := FormatTime(ts)
	if s != "2026-05-06T06:08:09.123Z" {
		t.Fatalf("FormatTime = %q", s)
	}
	back, err := ParseTime(s)
	if err != nil || !back.Equal(ts) {
		t.Fatalf("ParseTime = %v, %v", back, err)
	}
	for _, bad := range []string{"2026-05-06T06:08:09Z", "2026-05-06T06:08:09.1Z", "2026-05-06T06:08:09.123+00:00", "2026-05-06 06:08:09.123Z", ""} {
		if _, err := ParseTime(bad); err == nil {
			t.Errorf("ParseTime(%q) should fail", bad)
		}
	}
}

func TestEventUnmarshalTracksMissingOffset(t *testing.T) {
	tests := []struct {
		name, in    string
		wantMissing bool
		wantOffset  int
	}{
		{"missing", `{"id":"x"}`, true, 0},
		{"null", `{"utc_offset_minutes":null}`, true, 0},
		{"zero", `{"utc_offset_minutes":0}`, false, 0},
		{"value", `{"utc_offset_minutes":-90}`, false, -90},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			var e Event
			if err := json.Unmarshal([]byte(tc.in), &e); err != nil {
				t.Fatal(err)
			}
			if e.MissingOffset != tc.wantMissing || e.UTCOffsetMinutes != tc.wantOffset {
				t.Fatalf("got %+v", e)
			}
		})
	}
	var e Event
	if err := json.Unmarshal([]byte(`{"utc_offset_minutes":"x"}`), &e); err == nil {
		t.Fatal("wrong type must fail")
	}
}
