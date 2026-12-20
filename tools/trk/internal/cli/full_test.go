package cli

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"trackky/tools/trk/internal/runner"
)

const oneDevice = "List of devices attached\n192.168.1.46:34069\tdevice\n"

// fullFixture sets up a fake adb, a home directory and a Pi, with a phone attached.
func fullFixture(t *testing.T, c *cliEnv) (home string) {
	t.Helper()
	adb := filepath.Join(c.root, "platform-tools", "adb")
	_ = os.MkdirAll(filepath.Dir(adb), 0o755)
	if err := os.WriteFile(adb, []byte("#!/bin/sh\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	home = t.TempDir()
	c.vars["ANDROID_HOME"] = c.root
	c.vars["HOME"] = home
	c.vars["PI_SSH"] = "u@pi"
	c.fake.On("adb devices", runner.Result{Stdout: oneDevice})
	c.fake.On("dumpsys package", runner.Result{Stdout: "    versionCode=7\n    versionName=1.2.3\n"})
	return home
}

func writeSigning(t *testing.T, home string, mode os.FileMode) {
	t.Helper()
	dir := filepath.Join(home, ".config", "trackky")
	_ = os.MkdirAll(dir, 0o700)
	if err := os.WriteFile(filepath.Join(dir, "release.properties"), []byte("x"), mode); err != nil {
		t.Fatal(err)
	}
}

func TestFullDeployRunsPiThenInstallInOrderAndSummarises(t *testing.T) {
	for _, tt := range []struct {
		variant, gradle, pkg string
	}{
		{"debug", "installDebug", "se.trackky.debug"},
		{"release", "installRelease", "se.trackky"},
	} {
		t.Run(tt.variant, func(t *testing.T) {
			c := newCLI(t)
			home := fullFixture(t, c)
			writeSigning(t, home, 0o600)
			if got := c.run("full", "deploy", "--variant", tt.variant, "--skip-tests"); got != ExitOK {
				t.Fatalf("exit %d, stderr %q\n%s", got, c.errb, c.out)
			}
			order := []string{"adb devices", "rev-parse", "up -d --remove-orphans", "./gradlew " + tt.gradle, "monkey -p " + tt.pkg, "dumpsys package " + tt.pkg}
			last := -1
			for _, want := range order {
				i := c.fake.Index(want)
				if i <= last {
					t.Errorf("%q at %d, want after %d\n%v", want, i, last, c.fake.Lines())
				}
				last = i
			}
			for _, want := range []string{"v1-abc1234", "healthy", tt.pkg + " versionName 1.2.3"} {
				if !strings.Contains(c.out.String(), want) {
					t.Errorf("summary lacks %q:\n%s", want, c.out)
				}
			}
		})
	}
}

func TestFullDeployPassesArgsThrough(t *testing.T) {
	c := newCLI(t)
	fullFixture(t, c)
	c.fake.On("status --porcelain", runner.Result{Stdout: " M x\n"})
	if got := c.run("full", "deploy", "--variant", "debug"); got != ExitFailure || !strings.Contains(c.errb.String(), "--dirty") {
		t.Fatalf("without --dirty: exit %d, stderr %q", got, c.errb)
	}
	c = newCLI(t)
	fullFixture(t, c)
	c.fake.On("status --porcelain", runner.Result{Stdout: " M x\n"})
	if got := c.run("full", "deploy", "--dirty", "--skip-tests", "--variant", "debug"); got != ExitOK {
		t.Fatalf("exit %d, stderr %q\n%s", got, c.errb, c.out)
	}
	if !c.fake.Has("-t trackky-server:abc1234-dirty") || c.fake.Has("mise run") {
		t.Errorf("flags did not reach pi deploy: %v", c.fake.Lines())
	}
}

func TestFullDeployMissingPhoneFailsBeforeSSH(t *testing.T) {
	c := newCLI(t)
	home := fullFixture(t, c)
	writeSigning(t, home, 0o600)
	c.fake.Rules = c.fake.Rules[:0]
	c.fake.On("adb devices", runner.Result{Stdout: "List of devices attached\n\n"})
	c.fake.On("mdns services", runner.Result{})
	if got := c.run("full", "deploy", "--variant", "release", "--skip-tests"); got != ExitFailure {
		t.Fatalf("exit %d", got)
	}
	if c.fake.Has("ssh") || c.fake.Has("docker") || c.fake.Has("gradlew") {
		t.Errorf("touched the Pi or built before the phone check: %v", c.fake.Lines())
	}
	if !strings.Contains(c.errb.String(), "phone not found") || !strings.Contains(c.errb.String(), `step "check the phone is reachable over adb" failed. To fix it, then run it all again:`+"\n"+
		"On the PC (in "+c.root+"):  mise run android:connect\n"+"On the PC (in "+c.root+"):  mise run full:deploy:release\n") {
		t.Errorf("stderr: %q", c.errb)
	}
}

func TestFullDeployReleaseSigningFailsBeforeSSH(t *testing.T) {
	tests := []struct {
		name  string
		setup func(t *testing.T, home string)
		want  string
	}{
		{"missing", func(*testing.T, string) {}, "android:keystore"},
		{"readable by others", func(t *testing.T, h string) { writeSigning(t, h, 0o644) }, "chmod 600"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			c := newCLI(t)
			home := fullFixture(t, c)
			tt.setup(t, home)
			if got := c.run("full", "deploy", "--variant", "release", "--skip-tests"); got != ExitFailure {
				t.Fatalf("exit %d", got)
			}
			if c.fake.Has("ssh") || c.fake.Has("docker") || c.fake.Has("gradlew") {
				t.Errorf("went on without signing: %v", c.fake.Lines())
			}
			if !strings.Contains(c.errb.String(), tt.want) || !strings.Contains(c.errb.String(), "signing config") {
				t.Errorf("stderr: %q", c.errb)
			}
		})
	}
	// The debug variant does not need signing.
	c := newCLI(t)
	fullFixture(t, c)
	if got := c.run("full", "deploy", "--variant", "debug", "--skip-tests"); got != ExitOK {
		t.Errorf("debug without signing: exit %d, stderr %q", got, c.errb)
	}
}

func TestFullDeployStopsAtFirstFailure(t *testing.T) {
	t.Run("pi deploy fails: no install", func(t *testing.T) {
		c := newCLI(t)
		fullFixture(t, c)
		c.vars["TRK_WAIT_SECONDS"] = "2"
		c.fake.Fail("up -d --remove-orphans", 1, "boom")
		if got := c.run("full", "deploy", "--variant", "debug", "--skip-tests"); got != ExitFailure {
			t.Fatalf("exit %d", got)
		}
		if c.fake.Has("gradlew") || c.fake.Has("monkey") {
			t.Errorf("installed after a failed deploy: %v", c.fake.Lines())
		}
		want := `trk: full deploy stopped: step "pi:deploy" failed. To see what state the Pi is in, then run it all again:` + "\n" +
			"On the PC (in " + c.root + "):  mise run pi:status\n" +
			"On the PC (in " + c.root + "):  mise run full:deploy:debug\n"
		if !strings.Contains(c.errb.String(), want) {
			t.Errorf("stderr %q\nwant %q", c.errb, want)
		}
	})
	t.Run("install fails: named, non-zero", func(t *testing.T) {
		c := newCLI(t)
		fullFixture(t, c)
		c.fake.Fail("./gradlew installDebug", 1, "compile error")
		if got := c.run("full", "deploy", "--variant", "debug", "--skip-tests"); got != ExitFailure {
			t.Fatalf("exit %d", got)
		}
		want := `step "android:install:debug" failed. To fix it, then run it all again:` + "\n" +
			"On the PC (in " + c.root + "):  mise run android:install:debug\n" +
			"On the PC (in " + c.root + "):  mise run full:deploy:debug\n"
		if !strings.Contains(c.errb.String(), want) || c.fake.Has("dumpsys") {
			t.Errorf("stderr %q, calls %v", c.errb, c.fake.Lines())
		}
	})
}

func TestFullDeployUsage(t *testing.T) {
	for _, args := range [][]string{
		{"full"},
		{"full", "build"},
		{"full", "deploy"},
		{"full", "deploy", "--variant", "staging"},
		{"full", "deploy", "--variant", "debug", "extra"},
	} {
		c := newCLI(t)
		if got := c.run(args...); got != ExitUsage {
			t.Errorf("%v: exit %d", args, got)
		}
	}
}
