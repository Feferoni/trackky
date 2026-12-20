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
		R: f, Out: tb.out, Err: tb.out, AndroidHome: "/sdk", AndroidDir: "/repo/android", Repo: "/repo",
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
	order := []string{adbPath + " nodaemon server", adbPath + " mdns services", adbPath + " connect 192.168.1.46:34069", "./gradlew installDebug", "shell monkey -p se.trackky.debug -c android.intent.category.LAUNCHER 1"}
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
	want := "phone not found: turn on Wireless debugging (Developer options) on the phone, on the same Wi-Fi, then run:\n" +
		"On the PC (in /repo):  mise run android:connect"
	if err == nil || err.Error() != want {
		t.Fatalf("err = %v\nwant %s", err, want)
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
	want := "found the phone at 192.168.1.46:34069 but could not connect; re-pair it on the phone (Wireless debugging > Pair device with pairing code), then run:\n" +
		"On the PC (in /repo):  mise run android:connect"
	if err == nil || err.Error() != want {
		t.Fatalf("err = %v\nwant %s", err, want)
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

const setupToken = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"
const setupLink = "trackky://setup?v=1&url=https%3A%2F%2Fpi.lan&token=" + setupToken + "&ca=" + setupToken

func TestSendSetupLink(t *testing.T) {
	tb := newPhone()
	tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
	tb.fake.On("am start", runner.Result{Stdout: "Starting: Intent { act=android.intent.action.VIEW dat=" + setupLink + " }\n"})
	if err := tb.p.SendSetupLink(context.Background(), setupLink, setupToken); err != nil {
		// findAdb needs no connect: devices is not required
		t.Fatal(err)
	}
	var found bool
	for _, c := range tb.fake.Calls {
		if len(c.Cmd.Args) > 0 && c.Cmd.Args[0] == "shell" {
			found = true
			want := []string{"shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", "'" + setupLink + "'", "se.trackky.debug"}
			if strings.Join(c.Cmd.Args, "\x00") != strings.Join(want, "\x00") {
				t.Errorf("args = %q", c.Cmd.Args)
			}
		}
		if strings.Contains(c.Text, setupToken) {
			t.Errorf("token in the recorded command line: %s", c.Text)
		}
	}
	if !found {
		t.Fatal("no adb shell call")
	}
	if strings.Contains(tb.out.String(), setupToken) {
		t.Errorf("token in progress output: %s", tb.out)
	}
}

func TestSendSetupLinkFailures(t *testing.T) {
	for name, tc := range map[string]struct {
		res  runner.Result
		link string
		want string
	}{
		"am error":    {runner.Result{ExitCode: 1, Stderr: "boom " + setupLink}, setupLink, "could not open the setup link"},
		"no activity": {runner.Result{Stdout: "Error: Activity not started, unable to resolve Intent { dat=" + setupLink + " }"}, setupLink, "did not accept"},
		"wrong link":  {runner.Result{}, "https://example.com", "not a trackky setup link"},
		"quote":       {runner.Result{}, "trackky://setup?v=1'; rm -rf /", "not a trackky setup link"},
	} {
		t.Run(name, func(t *testing.T) {
			tb := newPhone()
			tb.fake.On("am start", tc.res)
			err := tb.p.SendSetupLink(context.Background(), tc.link, setupToken)
			if err == nil || !strings.Contains(err.Error(), tc.want) {
				t.Fatalf("err = %v, want %q", err, tc.want)
			}
			if strings.Contains(err.Error(), setupToken) || strings.Contains(tb.out.String(), setupToken) {
				t.Errorf("token leaked: %v / %s", err, tb.out)
			}
		})
	}
}

func TestReleaseInstallBuildsAndLaunchesTheReleaseApp(t *testing.T) {
	tb := newPhone()
	tb.p.Release = true
	tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
	if err := tb.p.Install(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !tb.fake.Has("./gradlew installRelease") || tb.fake.Has("installDebug") {
		t.Errorf("calls: %v", tb.fake.Lines())
	}
	if !tb.fake.Has("shell monkey -p se.trackky -c") || tb.fake.Has("se.trackky.debug") {
		t.Errorf("calls: %v", tb.fake.Lines())
	}
}

func TestReleaseBuildFailureIsReported(t *testing.T) {
	tb := newPhone()
	tb.p.Release = true
	tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
	tb.fake.Fail("./gradlew installRelease", 1, "Cannot build a signed release")
	err := tb.p.Install(context.Background())
	if err == nil || !strings.Contains(err.Error(), "installRelease failed") {
		t.Fatalf("err = %v", err)
	}
	if tb.fake.Has("monkey") {
		t.Error("launched after a failed build")
	}
}

func TestBuildRelease(t *testing.T) {
	tb := newPhone()
	if err := tb.p.BuildRelease(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !tb.fake.Has("./gradlew assembleRelease") || tb.fake.Has("adb") {
		t.Errorf("calls: %v", tb.fake.Lines())
	}
	if !strings.Contains(tb.out.String(), "app/build/outputs/apk/release/app-release.apk") {
		t.Errorf("no APK path in %q", tb.out)
	}
	tb = newPhone()
	tb.fake.Fail("assembleRelease", 1, "no signing config")
	if err := tb.p.BuildRelease(context.Background()); err == nil || !strings.Contains(err.Error(), "assembleRelease failed") {
		t.Errorf("err = %v", err)
	}
}

func TestLogsAndSetupTargetTheChosenVariant(t *testing.T) {
	tb := newPhone()
	tb.p.Release = true
	tb.fake.On("adb devices", runner.Result{Stdout: devicesOne})
	tb.fake.On("pidof", runner.Result{Stdout: "123\n"})
	if err := tb.p.Logs(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !tb.fake.Has("shell pidof se.trackky") || tb.fake.Has("pidof se.trackky.debug") {
		t.Errorf("calls: %v", tb.fake.Lines())
	}
}

func TestVersionName(t *testing.T) {
	for _, tt := range []struct {
		name, out, want, pkg string
		release, wantErr     bool
	}{
		{"debug", "  versionCode=7\n  versionName=1.2.3\n", "1.2.3", "se.trackky.debug", false, false},
		{"release", "  versionName=2.0\n", "2.0", "se.trackky", true, false},
		{"not installed", "Unable to find package\n", "", "", false, true},
	} {
		t.Run(tt.name, func(t *testing.T) {
			tb := newPhone()
			tb.p.Release = tt.release
			tb.fake.On("dumpsys package", runner.Result{Stdout: tt.out})
			got, err := tb.p.VersionName(context.Background())
			if (err != nil) != tt.wantErr || got != tt.want {
				t.Fatalf("got %q, %v", got, err)
			}
			if tt.pkg != "" && !tb.fake.Has("dumpsys package "+tt.pkg) {
				t.Errorf("calls %v", tb.fake.Lines())
			}
		})
	}
}
