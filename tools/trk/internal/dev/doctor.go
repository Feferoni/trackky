// Package dev holds the developer-machine checks: doctor (can this machine build, test and
// deploy trackky?) and deps (report-only dependency freshness).
package dev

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

	"trackky/tools/trk/internal/runner"
)

// Doctor checks tools, the Android SDK, docker, the phone and Pi access.
type Doctor struct {
	R           runner.Runner
	Out         io.Writer
	Root        string // repo root (mise.toml lives here)
	AndroidHome string
	PiSSH       string
	Offline     bool
	SSHTimeout  time.Duration

	// PhoneConnect connects adb to the phone (android.Phone.Connect).
	PhoneConnect func(ctx context.Context) error
	LookPath     func(string) (string, error)
	IsDir        func(string) bool
	Executable   func(string) bool
}

// ErrChecksFailed is returned when a required check failed (they were all printed).
var ErrChecksFailed = errors.New("required checks failed")

type report struct {
	out    io.Writer
	failed int
}

func (r *report) ok(format string, a ...any) { fmt.Fprintf(r.out, "✓ "+format+"\n", a...) }
func (r *report) bad(msg, fix string) {
	fmt.Fprintf(r.out, "✗ %s\n    fix: %s\n", msg, fix)
	r.failed++
}
func (r *report) warn(msg, hint string) { fmt.Fprintf(r.out, "! %s\n    hint: %s\n", msg, hint) }

func (d *Doctor) have(name string) bool {
	look := d.LookPath
	if look == nil {
		look = exec.LookPath
	}
	_, err := look(name)
	return err == nil
}

func (d *Doctor) isDir(p string) bool {
	if d.IsDir != nil {
		return d.IsDir(p)
	}
	fi, err := os.Stat(p)
	return err == nil && fi.IsDir()
}

func (d *Doctor) executable(p string) bool {
	if d.Executable != nil {
		return d.Executable(p)
	}
	fi, err := os.Stat(p)
	return err == nil && !fi.IsDir() && fi.Mode()&0o111 != 0
}

// PinnedTools returns the tool names of the [tools] table in mise.toml content.
func PinnedTools(toml string) []string {
	var out []string
	in := false
	for _, line := range strings.Split(toml, "\n") {
		t := strings.TrimSpace(line)
		if strings.HasPrefix(t, "[") {
			in = t == "[tools]"
			continue
		}
		if !in || t == "" || strings.HasPrefix(t, "#") {
			continue
		}
		if name, _, ok := strings.Cut(t, "="); ok {
			out = append(out, strings.Trim(strings.TrimSpace(name), `"`))
		}
	}
	return out
}

// Run prints one line per check and returns ErrChecksFailed if a required one failed.
func (d *Doctor) Run(ctx context.Context) error {
	r := &report{out: d.Out}
	d.checkMise(ctx, r)
	d.checkAndroidSDK(r)
	d.checkJDK(ctx, r)
	d.checkDocker(ctx, r)
	d.checkDeployTools(ctx, r)
	if d.Offline {
		fmt.Fprintln(d.Out, "- phone and Pi checks skipped (--offline)")
	} else {
		d.checkPhone(ctx, r)
		d.checkPi(ctx, r)
	}
	if r.failed > 0 {
		fmt.Fprintf(d.Out, "doctor: %d required check(s) failed\n", r.failed)
		return ErrChecksFailed
	}
	fmt.Fprintln(d.Out, "doctor: all required checks passed")
	return nil
}

func (d *Doctor) checkMise(ctx context.Context, r *report) {
	if !d.have("mise") {
		r.bad("mise is not on PATH", "install it from https://mise.jdx.dev, then run: mise install")
		return
	}
	res, _ := d.R.Run(ctx, runner.Cmd{Name: "mise", Args: []string{"ls", "--current"}, Dir: d.Root})
	b, err := os.ReadFile(filepath.Join(d.Root, "mise.toml"))
	if err != nil {
		r.bad("cannot read mise.toml: "+err.Error(), "run from inside the repo")
		return
	}
	for _, tool := range PinnedTools(string(b)) {
		var line string
		for _, l := range strings.Split(res.Stdout, "\n") {
			if f := strings.Fields(l); len(f) > 0 && f[0] == tool {
				line = l
				break
			}
		}
		if line == "" {
			r.bad(fmt.Sprintf("mise tool %s is not active in this repo", tool), "run: mise trust && mise install")
			continue
		}
		if strings.Contains(line, "missing") {
			r.bad(fmt.Sprintf("mise tool %s is pinned but not installed", tool), "run: mise install")
			continue
		}
		f := strings.Fields(line)
		have, want := f[1], f[len(f)-1]
		if have != want {
			r.bad(fmt.Sprintf("mise tool %s is %s, pinned %s", tool, have, want), "run: mise install")
		} else {
			r.ok("mise tool %s %s", tool, have)
		}
	}
}

func (d *Doctor) checkAndroidSDK(r *report) {
	switch {
	case d.AndroidHome == "":
		r.bad("ANDROID_HOME is not set", "run through mise (mise run dev:doctor) or export ANDROID_HOME=~/Android/Sdk")
	case !d.isDir(d.AndroidHome):
		r.bad(fmt.Sprintf("ANDROID_HOME=%s is not a directory", d.AndroidHome), "install the Android SDK there, or override ANDROID_HOME in mise.local.toml")
	case !d.executable(filepath.Join(d.AndroidHome, "platform-tools", "adb")):
		r.bad(fmt.Sprintf("no adb in %s/platform-tools", d.AndroidHome), "install platform-tools: sdkmanager 'platform-tools'")
	default:
		r.ok("ANDROID_HOME=%s with platform-tools/adb", d.AndroidHome)
	}
}

func (d *Doctor) checkJDK(ctx context.Context, r *report) {
	if !d.have("javac") {
		r.bad("javac not found (JDK 21 needed)", "run: mise install (and use mise run / mise exec, which put the JDK on PATH)")
		return
	}
	res, _ := d.R.Run(ctx, runner.Cmd{Name: "javac", Args: []string{"-version"}})
	v := strings.TrimSpace(firstLine(res.Stdout + res.Stderr))
	if strings.HasPrefix(v, "javac 21") {
		r.ok("%s", v)
	} else {
		r.bad(v+", JDK 21 needed", "run: mise install (and use mise run / mise exec)")
	}
}

var composeV2 = regexp.MustCompile(`^v?2\.`)

func (d *Doctor) checkDocker(ctx context.Context, r *report) {
	if !d.have("docker") {
		r.bad("docker not found", "install Docker Engine with the compose plugin")
		return
	}
	if _, err := d.R.Run(ctx, runner.Cmd{Name: "docker", Args: []string{"info"}}); err != nil {
		r.bad("docker needs sudo or the daemon is not running", "start the daemon and add yourself to the docker group: sudo usermod -aG docker $USER, then log in again")
		return
	}
	r.ok("docker works without sudo")
	res, _ := d.R.Run(ctx, runner.Cmd{Name: "docker", Args: []string{"compose", "version", "--short"}})
	cv := strings.TrimSpace(res.Stdout)
	if composeV2.MatchString(cv) {
		r.ok("docker compose %s", cv)
	} else {
		if cv == "" {
			cv = "nothing"
		}
		r.bad(fmt.Sprintf("docker compose v2 not found (got: %s)", cv), "install the docker-compose-plugin package")
	}
}

// checkDeployTools warns (never fails) about what `pi deploy` needs on this machine.
func (d *Doctor) checkDeployTools(ctx context.Context, r *report) {
	for _, t := range []struct{ name, pkg string }{{"zstd", "zstd"}, {"rsync", "rsync"}, {"ssh", "openssh-client"}} {
		if d.have(t.name) {
			r.ok("%s found (pi:deploy)", t.name)
		} else {
			r.warn(t.name+" not found, pi:deploy needs it", "sudo apt install -y "+t.pkg)
		}
	}
	if d.have("docker") {
		if _, err := d.R.Run(ctx, runner.Cmd{Name: "docker", Args: []string{"buildx", "version"}}); err != nil {
			r.warn("docker buildx not found, pi:deploy and docker:build:pi need it", "install the docker-buildx-plugin package")
		} else {
			r.ok("docker buildx found (arm64 builds)")
		}
	}
}

func (d *Doctor) checkPhone(ctx context.Context, r *report) {
	if d.PhoneConnect == nil {
		return
	}
	if err := d.PhoneConnect(ctx); err != nil {
		r.warn("phone not connected: "+lastLine(err.Error()), "turn on Wireless debugging on the phone, or run: mise run android:connect")
		return
	}
	r.ok("phone connected over adb")
}

func (d *Doctor) checkPi(ctx context.Context, r *report) {
	if d.PiSSH == "" {
		r.warn("PI_SSH is not set, Pi check skipped", "copy mise.local.toml.example to mise.local.toml and set PI_SSH")
		return
	}
	if !d.have("ssh") {
		r.warn("ssh not found, Pi check skipped", "install an ssh client")
		return
	}
	t := d.SSHTimeout
	if t <= 0 {
		t = 5 * time.Second
	}
	res, err := d.R.Run(ctx, runner.Cmd{Name: "ssh", Args: []string{
		"-o", "BatchMode=yes", "-o", fmt.Sprintf("ConnectTimeout=%d", int(t.Seconds())), d.PiSSH, "docker", "compose", "version",
	}})
	if err != nil {
		r.warn(fmt.Sprintf("ssh key login to %s or docker compose on the Pi failed", d.PiSSH), "check the Pi is on, then: ssh-copy-id "+d.PiSSH+"; first time: mise run pi:setup")
		return
	}
	r.ok("ssh key login to %s, %s", d.PiSSH, strings.TrimSpace(firstLine(res.Stdout)))
}

func firstLine(s string) string {
	l, _, _ := strings.Cut(s, "\n")
	return l
}

func lastLine(s string) string {
	s = strings.TrimSpace(s)
	if i := strings.LastIndex(s, "\n"); i >= 0 {
		return s[i+1:]
	}
	return s
}
