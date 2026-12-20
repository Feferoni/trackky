package cli

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"trackky/tools/trk/internal/runner"
)

func withAdb(t *testing.T, c *cliEnv) {
	t.Helper()
	adb := filepath.Join(c.root, "platform-tools", "adb")
	_ = os.MkdirAll(filepath.Dir(adb), 0o755)
	if err := os.WriteFile(adb, []byte("#!/bin/sh\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	c.vars["ANDROID_HOME"] = c.root
}

func TestAndroidCAPushesAfterCheckingThePhone(t *testing.T) {
	c := newCLI(t)
	setupFixture(t, c)
	withAdb(t, c)
	c.fake.On("adb devices", runner.Result{Stdout: oneDevice})
	if got := c.run("android", "ca"); got != ExitOK {
		t.Fatalf("exit %d: %s\n%s", got, c.errb, c.out)
	}
	if !c.fake.Has("push ") || !c.fake.Has("/sdcard/Download/trackky-ca.crt") || !c.fake.Has("am start -a android.settings.SECURITY_SETTINGS") {
		t.Errorf("calls: %v", c.fake.Lines())
	}
	if c.fake.Index("adb devices") > c.fake.Index("exec -T caddy cat") {
		t.Error("the phone must be checked before the Pi is contacted")
	}
	// The setup-link data (token) is not needed and never read.
	if c.fake.Has("API_TOKEN") || strings.Contains(c.out.String()+c.errb.String(), cliToken) {
		t.Errorf("the .env was read or the token shown: %v", c.fake.Lines())
	}
}

func TestAndroidCAFailurePaths(t *testing.T) {
	tests := []struct {
		name    string
		args    []string
		prep    func(c *cliEnv)
		code    int
		wantErr string
	}{
		{"no device", []string{"android", "ca"}, func(c *cliEnv) {
			c.fake.On("adb devices", runner.Result{Stdout: "List of devices attached\n\n"})
			c.fake.On("mdns services", runner.Result{})
		}, ExitFailure, "phone not found"},
		{"Pi unreachable", []string{"android", "ca"}, func(c *cliEnv) {
			c.fake.On("adb devices", runner.Result{Stdout: oneDevice})
			c.fake.Rules = append([]*runner.Rule{{Match: "exec -T caddy cat", Result: runner.Result{ExitCode: 255, Stderr: "ssh: connect to host: timed out"}}}, c.fake.Rules...)
		}, ExitFailure, "cannot read Caddy's root CA"},
		{"fingerprint mismatch", []string{"android", "ca", "--sha256", strings.Repeat("00", 32)}, func(c *cliEnv) {
			c.fake.On("adb devices", runner.Result{Stdout: oneDevice})
		}, ExitFailure, "fingerprint mismatch"},
		{"release flag", []string{"android", "ca", "--release"}, func(c *cliEnv) {}, ExitUsage, "--release"},
		{"sha flag elsewhere", []string{"android", "install", "--sha256", "AA"}, func(c *cliEnv) {}, ExitUsage, "--sha256"},
	}
	for _, tt := range tests {
		c := newCLI(t)
		setupFixture(t, c)
		withAdb(t, c)
		tt.prep(c)
		if got := c.run(tt.args...); got != tt.code || !strings.Contains(c.errb.String(), tt.wantErr) {
			t.Errorf("%s: exit %d stderr %q", tt.name, got, c.errb)
		}
		if c.fake.Has("push ") || c.fake.Has("am start") {
			t.Errorf("%s: pushed anyway: %v", tt.name, c.fake.Lines())
		}
	}
}

func wslEnv(c *cliEnv, wsl bool) {
	if wsl {
		c.vars["WSL_DISTRO_NAME"] = "Ubuntu"
	}
	c.env.ReadFile = func(string) ([]byte, error) { return []byte("Linux version 6.8.0-generic"), nil }
}

func TestCAWindowsInstalls(t *testing.T) {
	c := newCLI(t)
	setupFixture(t, c)
	wslEnv(c, true)
	tmp := t.TempDir()
	c.fake.On("cmd.exe /c echo %TEMP%", runner.Result{Stdout: "C:\\Users\\olle\\Temp\r\n"})
	c.fake.On("wslpath -u", runner.Result{Stdout: tmp + "\n"})
	c.fake.On("-user -store Root", runner.Result{ExitCode: 1})
	if got := c.run("ca", "windows"); got != ExitOK {
		t.Fatalf("exit %d: %s\n%s", got, c.errb, c.out)
	}
	if !c.fake.Has(`certutil.exe -user -addstore Root C:\Users\olle\Temp\trackky-ca-`) {
		t.Errorf("calls: %v", c.fake.Lines())
	}
	if left, _ := filepath.Glob(filepath.Join(tmp, "*")); len(left) != 0 {
		t.Errorf("temp file left behind: %v", left)
	}
	if c.fake.Has("API_TOKEN") {
		t.Error("the .env was read")
	}
}

func TestCAWindowsFailurePaths(t *testing.T) {
	tests := []struct {
		name    string
		args    []string
		wsl     bool
		code    int
		wantErr string
	}{
		{"not WSL", []string{"ca", "windows"}, false, ExitFailure, "not WSL"},
		{"mismatch", []string{"ca", "windows", "--sha256", "AA:BB"}, true, ExitFailure, "fingerprint mismatch"},
		{"no subcommand", []string{"ca"}, true, ExitUsage, "missing command"},
		{"unknown subcommand", []string{"ca", "linux"}, true, ExitUsage, "unknown command"},
		{"extra argument", []string{"ca", "windows", "x"}, true, ExitUsage, "takes no arguments"},
	}
	for _, tt := range tests {
		c := newCLI(t)
		setupFixture(t, c)
		wslEnv(c, tt.wsl)
		if got := c.run(tt.args...); got != tt.code || !strings.Contains(c.errb.String(), tt.wantErr) {
			t.Errorf("%s: exit %d stderr %q", tt.name, got, c.errb)
		}
		if c.fake.Has("certutil.exe") {
			t.Errorf("%s: ran certutil: %v", tt.name, c.fake.Lines())
		}
	}
}

func TestCAWindowsNeedsPISSH(t *testing.T) {
	c := newCLI(t)
	wslEnv(c, true)
	if got := c.run("ca", "windows"); got != ExitFailure || !strings.Contains(c.errb.String(), "PI_SSH") {
		t.Errorf("exit %d stderr %q", got, c.errb)
	}
}
