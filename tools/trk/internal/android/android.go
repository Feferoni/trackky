// Package android drives the phone over wireless adb: connect, install the debug app and tail
// its log. Port of the old scripts/phone.sh.
//
// Every adb call has a timeout. On WSL2 with mirrored networking `adb start-server` hangs
// (connecting to a closed localhost port never fails), so when no adb server answers the server
// is started with the foreground-mode `adb nodaemon server`, detached.
package android

import (
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"time"
	"trackky/tools/trk/internal/hint"

	"trackky/tools/trk/internal/runner"
)

// App ids: the release app, and the debug app (applicationIdSuffix ".debug") that installs beside it.
const (
	AppID      = "se.trackky"
	DebugAppID = AppID + ".debug"
)

// Phone holds what the adb and Gradle commands need.
type Phone struct {
	R           runner.Runner
	Out         io.Writer
	Err         io.Writer
	AndroidHome string // $ANDROID_HOME
	AndroidDir  string // the Gradle project (android/)
	Repo        string // the checkout on this PC, named in hints
	Release     bool   // act on the release app instead of the debug app
	Timeout     time.Duration
	RetryPause  time.Duration
	Sleep       func(time.Duration)

	// Overridable in tests.
	Executable func(path string) bool
	LookPath   func(name string) (string, error)
	LogFile    func() (io.WriteCloser, string, error)
	TempFile   func(data []byte) (path string, cleanup func(), err error) // PushCA's local copy of the certificate

	adb string
}

// appID is the package of the variant this Phone acts on.
func (p *Phone) appID() string {
	if p.Release {
		return AppID
	}
	return DebugAppID
}

func (p *Phone) variant() string {
	if p.Release {
		return "release"
	}
	return "debug"
}

func (p *Phone) gradleTask() string {
	if p.Release {
		return "installRelease"
	}
	return "installDebug"
}

func (p *Phone) timeout() time.Duration {
	if p.Timeout > 0 {
		return p.Timeout
	}
	return 10 * time.Second
}

func (p *Phone) sleep(d time.Duration) {
	if p.Sleep != nil {
		p.Sleep(d)
		return
	}
	time.Sleep(d)
}

func (p *Phone) logf(format string, a ...any) { fmt.Fprintf(p.Out, "phone: "+format+"\n", a...) }

func (p *Phone) executable(path string) bool {
	if p.Executable != nil {
		return p.Executable(path)
	}
	fi, err := os.Stat(path)
	return err == nil && !fi.IsDir() && fi.Mode()&0o111 != 0
}

// findAdb locates adb: $ANDROID_HOME/platform-tools first, then PATH.
func (p *Phone) findAdb() error {
	if p.adb != "" {
		return nil
	}
	if p.AndroidHome != "" {
		cand := filepath.Join(p.AndroidHome, "platform-tools", "adb")
		if p.executable(cand) {
			p.adb = cand
			return nil
		}
	}
	look := p.LookPath
	if look == nil {
		look = exec.LookPath
	}
	if path, err := look("adb"); err == nil {
		p.adb = path
		return nil
	}
	if p.AndroidHome == "" {
		return errors.New("ANDROID_HOME is not set and adb is not on PATH (run via mise, or export ANDROID_HOME=~/Android/Sdk)")
	}
	return fmt.Errorf("adb not found in %s/platform-tools (install Android platform-tools)", p.AndroidHome)
}

func (p *Phone) adbCmd(args ...string) runner.Cmd {
	return runner.Cmd{Name: p.adb, Args: args, Timeout: p.timeout()}
}

func (p *Phone) answers(ctx context.Context) bool {
	_, err := p.R.Run(ctx, p.adbCmd("devices"))
	return err == nil
}

func (p *Phone) startServer(ctx context.Context) error {
	if p.answers(ctx) {
		return nil
	}
	p.logf("no adb server answering, starting 'adb nodaemon server'")
	open := p.LogFile
	if open == nil {
		open = func() (io.WriteCloser, string, error) {
			f, err := os.CreateTemp("", "trk-adb-server-*.log")
			if err != nil {
				return nil, "", err
			}
			return f, f.Name(), nil
		}
	}
	w, logPath, err := open()
	if err != nil {
		return err
	}
	defer w.Close()
	if err := p.R.Start(ctx, runner.Cmd{Name: p.adb, Args: []string{"nodaemon", "server"}, Stdout: w}); err != nil {
		return fmt.Errorf("could not start the adb server: %w", err)
	}
	for i := 0; i < 10; i++ {
		if p.answers(ctx) {
			return nil
		}
		p.sleep(time.Second)
	}
	return fmt.Errorf("adb server did not come up (log: %s)", logPath)
}

func (p *Phone) hasDevice(ctx context.Context) bool {
	res, err := p.R.Run(ctx, p.adbCmd("devices"))
	if err != nil {
		return false
	}
	lines := strings.Split(res.Stdout, "\n")
	for _, l := range lines[min(1, len(lines)):] {
		if f := strings.Fields(l); len(f) >= 2 && f[1] == "device" {
			return true
		}
	}
	return false
}

var addrRe = regexp.MustCompile(`^[0-9]{1,3}(\.[0-9]{1,3}){3}:[0-9]+$`)

// MdnsAddress extracts the phone's connect address from `adb mdns services` output.
func MdnsAddress(output string) string {
	for _, l := range strings.Split(output, "\n") {
		if !strings.Contains(l, "_adb-tls-connect._tcp") {
			continue
		}
		f := strings.Fields(l)
		if len(f) > 0 && addrRe.MatchString(f[len(f)-1]) {
			return f[len(f)-1]
		}
	}
	return ""
}

// Connect makes sure adb has a device: starts the adb server if needed and finds the phone via mDNS.
func (p *Phone) Connect(ctx context.Context) error {
	if err := p.findAdb(); err != nil {
		return err
	}
	if err := p.startServer(ctx); err != nil {
		return err
	}
	if p.hasDevice(ctx) {
		p.logf("device already connected")
		return nil
	}
	var addr string
	for i := 0; i < 3 && addr == ""; i++ {
		res, _ := p.R.Run(ctx, p.adbCmd("mdns", "services"))
		if addr = MdnsAddress(res.Stdout); addr == "" {
			p.sleep(p.retryPause())
		}
	}
	if addr == "" {
		return fmt.Errorf("phone not found: turn on Wireless debugging (Developer options) on the phone, on the same Wi-Fi, then run:\n%s", hint.Format(hint.PC(p.Repo, "mise run android:connect")))
	}
	p.logf("connecting to %s", addr)
	_, _ = p.R.Run(ctx, p.adbCmd("connect", addr))
	if !p.hasDevice(ctx) {
		return fmt.Errorf("found the phone at %s but could not connect; re-pair it on the phone (Wireless debugging > Pair device with pairing code), then run:\n%s", addr, hint.Format(hint.PC(p.Repo, "mise run android:connect")))
	}
	p.logf("connected")
	return nil
}

func (p *Phone) retryPause() time.Duration {
	if p.RetryPause > 0 {
		return p.RetryPause
	}
	return 2 * time.Second
}

// Install connects, builds and installs the app (debug, or release when p.Release) with Gradle, and launches it.
func (p *Phone) Install(ctx context.Context) error {
	if err := p.Connect(ctx); err != nil {
		return err
	}
	task := p.gradleTask()
	p.logf("./gradlew %s", task)
	if _, err := p.R.Run(ctx, runner.Cmd{Name: "./gradlew", Args: []string{task}, Dir: p.AndroidDir, Stdout: p.Out, Stderr: p.Err}); err != nil {
		return fmt.Errorf("gradle %s failed: %w", task, err)
	}
	if _, err := p.R.Run(ctx, p.adbCmd("shell", "monkey", "-p", p.appID(), "-c", "android.intent.category.LAUNCHER", "1")); err != nil {
		return fmt.Errorf("installed, but could not launch %s: %w", p.appID(), err)
	}
	p.logf("launched %s", p.appID())
	return nil
}

// Build runs `gradlew assembleRelease` and says where the signed APK is. Gradle itself refuses, with a
// message that names the fix, when there is no signing configuration.
func (p *Phone) BuildRelease(ctx context.Context) error {
	p.logf("./gradlew assembleRelease")
	if _, err := p.R.Run(ctx, runner.Cmd{Name: "./gradlew", Args: []string{"assembleRelease"}, Dir: p.AndroidDir, Stdout: p.Out, Stderr: p.Err}); err != nil {
		return fmt.Errorf("gradle assembleRelease failed: %w", err)
	}
	p.logf("signed APK: %s", filepath.Join(p.AndroidDir, "app", "build", "outputs", "apk", "release", "app-release.apk"))
	return nil
}

// Logs streams logcat for the running app's pid.
func (p *Phone) Logs(ctx context.Context) error {
	if err := p.Connect(ctx); err != nil {
		return err
	}
	res, err := p.R.Run(ctx, p.adbCmd("shell", "pidof", p.appID()))
	pid := ""
	if f := strings.Fields(res.Stdout); err == nil && len(f) > 0 {
		pid = f[0]
	}
	if pid == "" {
		return fmt.Errorf("%s is not running; start it on the phone first", p.appID())
	}
	_, err = p.R.Run(ctx, runner.Cmd{Name: p.adb, Args: []string{"logcat", "--pid=" + pid}, Stdout: p.Out, Stderr: p.Err})
	return err
}

// SendSetupLink (after Connect) opens a trackky://setup link in the app on the connected phone. The app shows a
// confirm screen; nothing is saved until the user taps Confirm. The link holds the API token, so
// it is masked in command lines and errors and the adb output is not shown.
func (p *Phone) SendSetupLink(ctx context.Context, link, token string) error {
	if !strings.HasPrefix(link, "trackky://setup?") || strings.ContainsAny(link, "'\n") {
		return errors.New("not a trackky setup link")
	}
	if err := p.findAdb(); err != nil {
		return err
	}
	cmd := p.adbCmd("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", "'"+link+"'", p.appID())
	cmd.Secrets = []string{token, link}
	res, err := p.R.Run(ctx, cmd)
	if err != nil {
		return fmt.Errorf("could not open the setup link on the phone (is %s installed?). Install it first:\n%s\n%w", p.appID(), hint.Format(hint.PC(p.Repo, "mise run android:install:"+p.variant())), err)
	}
	if strings.Contains(res.Stdout, "Error") {
		return fmt.Errorf("the phone did not accept the setup link (is %s installed and up to date?). Install it again:\n%s", p.appID(), hint.Format(hint.PC(p.Repo, "mise run android:install:"+p.variant())))
	}
	p.logf("sent the setup link; confirm it on the phone")
	return nil
}

var versionNameRe = regexp.MustCompile(`versionName=(\S+)`)

// VersionName (after Connect) is the versionName of the installed app of this Phone's variant.
func (p *Phone) VersionName(ctx context.Context) (string, error) {
	if err := p.findAdb(); err != nil {
		return "", err
	}
	res, err := p.R.Run(ctx, p.adbCmd("shell", "dumpsys", "package", p.appID()))
	if err != nil {
		return "", fmt.Errorf("could not read the installed version of %s: %w", p.appID(), err)
	}
	m := versionNameRe.FindStringSubmatch(res.Stdout)
	if m == nil {
		return "", fmt.Errorf("%s is not installed on the phone (no versionName in dumpsys)", p.appID())
	}
	return m[1], nil
}

// PackageID is the package of the variant this Phone acts on.
func (p *Phone) PackageID() string { return p.appID() }
