package android

import (
	"bytes"
	"context"
	"io"
	"strings"
	"testing"
	"time"

	"trackky/tools/trk/internal/runner"
)

const (
	adbPath    = "/sdk/platform-tools/adb"
	devicesOne = "List of devices attached\n192.168.1.46:34069\tdevice\n\n"
	devicesNo  = "List of devices attached\n\n"
	mdnsOut    = "List of discovered mdns services\nadb-5A141JEBF00997-yGGC4j\t_adb-tls-connect._tcp\t192.168.1.46:34069\n"
)

type testbed struct {
	p      *Phone
	fake   *runner.Fake
	out    *bytes.Buffer
	sleeps int
}

type nopCloser struct{ io.Writer }

func (nopCloser) Close() error { return nil }

func newPhone() *testbed {
	f := &runner.Fake{}
	tb := &testbed{fake: f, out: &bytes.Buffer{}}
	tb.p = &Phone{
		R: f, Out: tb.out, Err: tb.out, AndroidHome: "/sdk", AndroidDir: "/repo/android",
		Timeout: 5 * time.Second, RetryPause: time.Second,
		Sleep:      func(time.Duration) { tb.sleeps++ },
		Executable: func(p string) bool { return p == adbPath },
		LookPath:   func(string) (string, error) { return "", io.ErrUnexpectedEOF },
		LogFile:    func() (io.WriteCloser, string, error) { return nopCloser{io.Discard}, "/tmp/adb.log", nil },
	}
	return tb
}

func TestMdnsAddress(t *testing.T) {
	tests := []struct{ name, in, want string }{
		{"found", mdnsOut, "192.168.1.46:34069"},
		{"none", "List of discovered mdns services\n", ""},
		{"pairing service only", "x\t_adb-tls-pairing._tcp\t192.168.1.46:40000\n", ""},
		{"hostname not address", "x\t_adb-tls-connect._tcp\tphone.local:5555\n", ""},
		{"empty", "", ""},
	}
	for _, tt := range tests {
		if got := MdnsAddress(tt.in); got != tt.want {
			t.Errorf("%s: %q, want %q", tt.name, got, tt.want)
		}
	}
}

func TestInstallStartsServerThenConnectsViaMdns(t *testing.T) {
	tb := newPhone()
	tb.fake.Rules = nil
	up, connected := false, false
	tb.fake.On("adb devices", runner.Result{}).Fn = func(runner.Cmd) runner.Result {
		switch {
		case !up:
			return runner.Result{ExitCode: 1}
		case connected:
			return runner.Result{Stdout: devicesOne}
		}
		return runner.Result{Stdout: devicesNo}
	}
	tb.fake.On("nodaemon server", runner.Result{}).Fn = func(runner.Cmd) runner.Result { up = true; return runner.Result{} }
	tb.fake.On("adb mdns services", runner.Result{Stdout: mdnsOut})
	tb.fake.On("adb connect", runner.Result{}).Fn = func(runner.Cmd) runner.Result { connected = true; return runner.Result{} }
	if err := tb.p.Install(context.Background()); err != nil {
		t.Fatalf("%v\n%s", err, tb.out)
	}
	order := []string{adbPath + " nodaemon server", adbPath + " mdns services", adbPath + " connect 192.168.1.46:34069", "./gradlew installDebug", "shell monkey -p se.trackky -c android.intent.category.LAUNCHER 1"}
	last := -1
	for _, want := range order {
		i := tb.fake.Index(want)
		if i <= last {
			t.Errorf("%q at %d, want after %d\n%v", want, i, last, tb.fake.Lines())
		}
		last = i
	}
	if tb.fake.Has("start-server") {
		t.Error("used adb start-server (hangs under WSL mirrored networking)")
	}
	if c, _ := tb.fake.Find("nodaemon server"); !c.Started {
		t.Error("nodaemon server must be started detached")
	}
	if c, _ := tb.fake.Find("./gradlew"); c.Cmd.Dir != "/repo/android" {
		t.Errorf("gradle dir = %q", c.Cmd.Dir)
	}
}

func TestEveryAdbCallHasATimeout(t *testing.T) {
	tb := newPhone()
	tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
	tb.fake.On("pidof", runner.Result{Stdout: "4242\n"})
	if err := tb.p.Install(context.Background()); err != nil {
		t.Fatal(err)
	}
	if err := tb.p.Logs(context.Background()); err != nil {
		t.Fatal(err)
	}
	for _, c := range tb.fake.Calls {
		isAdb := c.Cmd.Name == adbPath
		isLogcat := len(c.Cmd.Args) > 0 && c.Cmd.Args[0] == "logcat"
		if isAdb && !isLogcat && c.Cmd.Timeout != 5*time.Second {
			t.Errorf("no timeout on %s", c.Text)
		}
	}
}

func TestConnectWithAttachedDeviceDoesNothingElse(t *testing.T) {
	tb := newPhone()
	tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
	if err := tb.p.Connect(context.Background()); err != nil {
		t.Fatal(err)
	}
	for _, bad := range []string{"mdns", "connect", "nodaemon"} {
		if tb.fake.Has(bad) {
			t.Errorf("ran %s although a device is attached and the server is up", bad)
		}
	}
	if !strings.Contains(tb.out.String(), "already connected") {
		t.Error(tb.out.String())
	}
}

func TestPhoneNotFound(t *testing.T) {
	tb := newPhone()
	tb.fake.On("adb devices", runner.Result{Stdout: devicesNo})
	tb.fake.On("adb mdns services", runner.Result{Stdout: "List of discovered mdns services\n"})
	err := tb.p.Install(context.Background())
	if err == nil || !strings.Contains(err.Error(), "Wireless debugging") {
		t.Fatalf("err = %v", err)
	}
	if tb.fake.Count("mdns services") != 3 {
		t.Errorf("mdns lookups = %d, want 3 retries", tb.fake.Count("mdns services"))
	}
	if tb.fake.Has("gradlew") {
		t.Error("gradle ran without a phone")
	}
}

func TestConnectRefused(t *testing.T) {
	tb := newPhone()
	tb.fake.On("adb devices", runner.Result{Stdout: devicesNo})
	tb.fake.On("adb mdns services", runner.Result{Stdout: mdnsOut})
	tb.fake.On("adb connect", runner.Result{ExitCode: 1})
	err := tb.p.Install(context.Background())
	if err == nil || !strings.Contains(err.Error(), "adb pair") {
		t.Fatalf("err = %v", err)
	}
}

func TestGradleFailureStopsBeforeLaunch(t *testing.T) {
	tb := newPhone()
	tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
	tb.fake.Fail("./gradlew installDebug", 3, "BUILD FAILED")
	err := tb.p.Install(context.Background())
	if err == nil || !strings.Contains(err.Error(), "installDebug failed") {
		t.Fatalf("err = %v", err)
	}
	if tb.fake.Has("monkey") {
		t.Error("launched the app after a failed build")
	}
}

func TestLaunchFailure(t *testing.T) {
	tb := newPhone()
	tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
	tb.fake.Fail("monkey", 1, "")
	err := tb.p.Install(context.Background())
	if err == nil || !strings.Contains(err.Error(), "could not launch") {
		t.Fatalf("err = %v", err)
	}
}

func TestServerNeverComesUp(t *testing.T) {
	tb := newPhone()
	tb.fake.Fail("adb devices", 1, "cannot connect")
	err := tb.p.Connect(context.Background())
	if err == nil || !strings.Contains(err.Error(), "did not come up") || !strings.Contains(err.Error(), "/tmp/adb.log") {
		t.Fatalf("err = %v", err)
	}
	if tb.sleeps != 10 {
		t.Errorf("waited %d times, want 10", tb.sleeps)
	}
}

func TestServerStartFails(t *testing.T) {
	tb := newPhone()
	tb.fake.Fail("adb devices", 1, "")
	tb.fake.Fail("nodaemon server", 1, "")
	if err := tb.p.Connect(context.Background()); err == nil {
		t.Error("start failure not reported")
	}
}

func TestLogs(t *testing.T) {
	tb := newPhone()
	tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
	tb.fake.On("pidof", runner.Result{Stdout: "4242\r\n"})
	if err := tb.p.Logs(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !tb.fake.Has(adbPath + " logcat --pid=4242") {
		t.Errorf("calls: %v", tb.fake.Lines())
	}
}

func TestLogsAppNotRunning(t *testing.T) {
	tb := newPhone()
	tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
	tb.fake.Fail("pidof", 1, "")
	err := tb.p.Logs(context.Background())
	if err == nil || !strings.Contains(err.Error(), "not running") {
		t.Fatalf("err = %v", err)
	}
	if tb.fake.Has("logcat") {
		t.Error("ran logcat without a pid")
	}
}

func TestAdbLocation(t *testing.T) {
	t.Run("from ANDROID_HOME without PATH", func(t *testing.T) {
		tb := newPhone()
		tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
		if err := tb.p.Connect(context.Background()); err != nil {
			t.Fatal(err)
		}
		if tb.fake.Calls[0].Cmd.Name != adbPath {
			t.Errorf("used %s", tb.fake.Calls[0].Cmd.Name)
		}
	})
	t.Run("from PATH", func(t *testing.T) {
		tb := newPhone()
		tb.p.AndroidHome = ""
		tb.p.LookPath = func(string) (string, error) { return "/usr/bin/adb", nil }
		tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
		if err := tb.p.Connect(context.Background()); err != nil {
			t.Fatal(err)
		}
		if tb.fake.Calls[0].Cmd.Name != "/usr/bin/adb" {
			t.Errorf("used %s", tb.fake.Calls[0].Cmd.Name)
		}
	})
	t.Run("nothing anywhere", func(t *testing.T) {
		tb := newPhone()
		tb.p.AndroidHome = ""
		err := tb.p.Connect(context.Background())
		if err == nil || !strings.Contains(err.Error(), "ANDROID_HOME is not set") {
			t.Fatalf("err = %v", err)
		}
		if len(tb.fake.Calls) != 0 {
			t.Error("ran something")
		}
	})
	t.Run("ANDROID_HOME without adb", func(t *testing.T) {
		tb := newPhone()
		tb.p.AndroidHome = "/nosdk"
		err := tb.p.Connect(context.Background())
		if err == nil || !strings.Contains(err.Error(), "/nosdk/platform-tools") {
			t.Fatalf("err = %v", err)
		}
	})
}
