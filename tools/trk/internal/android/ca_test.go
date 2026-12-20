package android

import (
	"context"
	"errors"
	"strings"
	"testing"

	"trackky/tools/trk/internal/runner"
)

func caBed(t *testing.T) (*testbed, *[]string) {
	t.Helper()
	tb := newPhone()
	var cleaned []string
	tb.p.TempFile = func(data []byte) (string, func(), error) {
		return "/tmp/ca-test.crt", func() { cleaned = append(cleaned, "/tmp/ca-test.crt") }, nil
	}
	return tb, &cleaned
}

func TestPushCA(t *testing.T) {
	tb, cleaned := caBed(t)
	if err := tb.p.PushCA(context.Background(), []byte("-----BEGIN CERTIFICATE-----\n"), "AA:BB"); err != nil {
		t.Fatalf("%v\n%s", err, tb.out)
	}
	lines := tb.fake.Lines()
	want := []string{adbPath + " push /tmp/ca-test.crt /sdcard/Download/trackky-ca.crt", adbPath + " shell am start -a android.settings.SECURITY_SETTINGS"}
	if len(lines) != 2 || lines[0] != want[0] || lines[1] != want[1] {
		t.Errorf("calls %v, want %v", lines, want)
	}
	for _, s := range []string{"AA:BB", "Install a certificate > CA certificate", "trackky-ca.crt"} {
		if !strings.Contains(tb.out.String(), s) {
			t.Errorf("output lacks %q:\n%s", s, tb.out)
		}
	}
	if len(*cleaned) != 1 {
		t.Error("temp file not removed")
	}
}

func TestPushCAFailurePaths(t *testing.T) {
	tests := []struct {
		name    string
		prep    func(tb *testbed)
		pem     string
		wantErr string
		noAm    bool
	}{
		{"adb missing", func(tb *testbed) {
			tb.p.AndroidHome = ""
			tb.p.Executable = func(string) bool { return false }
		}, "x", "ANDROID_HOME is not set and adb is not on PATH", true},
		{"push fails (no device)", func(tb *testbed) {
			tb.fake.Fail("adb push", 1, "error: no devices/emulators found")
		}, "x", "could not copy the certificate", true},
		{"nothing to push", func(*testbed) {}, "", "no certificate", true},
	}
	for _, tt := range tests {
		tb, _ := caBed(t)
		tt.prep(tb)
		err := tb.p.PushCA(context.Background(), []byte(tt.pem), "AA")
		if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
			t.Errorf("%s: err = %v, want %q", tt.name, err, tt.wantErr)
		}
		if tt.noAm && tb.fake.Has("am start") {
			t.Errorf("%s: opened settings anyway", tt.name)
		}
	}
}

func TestPushCASettingsFailureIsSoft(t *testing.T) {
	tests := []struct {
		name string
		rule func(tb *testbed)
	}{
		{"am exits non-zero", func(tb *testbed) { tb.fake.Fail("am start", 1, "boom") }},
		{"am reports Error", func(tb *testbed) { tb.fake.On("am start", runner.Result{Stdout: "Error: Activity not started"}) }},
	}
	for _, tt := range tests {
		tb, _ := caBed(t)
		tt.rule(tb)
		if err := tb.p.PushCA(context.Background(), []byte("x"), "AA"); err != nil {
			t.Errorf("%s: %v", tt.name, err)
		}
		if !strings.Contains(tb.out.String(), "open Settings, Security yourself") || !strings.Contains(tb.out.String(), "CA certificate") {
			t.Errorf("%s: no fallback instructions:\n%s", tt.name, tb.out)
		}
	}
}

func TestPushCATempFileError(t *testing.T) {
	tb, _ := caBed(t)
	tb.p.TempFile = func([]byte) (string, func(), error) { return "", nil, errors.New("disk full") }
	if err := tb.p.PushCA(context.Background(), []byte("x"), "AA"); err == nil || !strings.Contains(err.Error(), "disk full") || tb.fake.Has("adb push") {
		t.Errorf("err %v calls %v", err, tb.fake.Lines())
	}
}
