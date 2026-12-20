package api

import "testing"

func TestValidateEventSource(t *testing.T) {
	tests := []struct {
		source  string
		wantErr bool
	}{
		{"app", false},
		{"widget", false},
		{"tile", false},
		{"notification", false},
		{"watch", true},
		{"Notification", true},
		{"", true},
	}
	for _, tc := range tests {
		t.Run(tc.source, func(t *testing.T) {
			req := validRequest()
			req.Events[0].Source = tc.source
			errs := Validate(&req, testNow)
			if got := len(errs) > 0; got != tc.wantErr {
				t.Fatalf("source %q: errors = %v, wantErr %v", tc.source, errs, tc.wantErr)
			}
		})
	}
}
