package security

import (
	"context"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"

	"trackky/tools/trk/internal/android"
	"trackky/tools/trk/internal/hint"
	"trackky/tools/trk/internal/runner"
)

var (
	signerRe    = regexp.MustCompile(`(?i)certificate SHA-256 digest:\s*([0-9a-f]{64})`)
	debuggableR = regexp.MustCompile(`\bDEBUGGABLE\b`)
)

const adbTimeout = 30 * time.Second

func (c *Checker) adb(ctx context.Context, args ...string) (string, error) {
	cmd, err := c.Phone.AdbCmd(args...)
	if err != nil {
		return "", err
	}
	cmd.Timeout = adbTimeout
	r, err := c.R.Run(ctx, cmd)
	return r.Stdout, err
}

func (c *Checker) phoneChecks(ctx context.Context) []Result {
	connect := c.pcLine("mise run android:connect")
	if c.Phone == nil {
		return []Result{res(Phone, "phone.connected", Warn, "phone checks skipped: no adb configured", connect)}
	}
	ok, err := c.Phone.Attached(ctx)
	if err != nil {
		return []Result{res(Phone, "phone.connected", Warn, "phone checks skipped: adb is not available", c.pcLine("mise run dev:doctor"))}
	}
	if !ok {
		return []Result{res(Phone, "phone.connected", Warn, "phone checks skipped: no phone is connected", connect)}
	}
	signer, debuggable := c.releaseApp(ctx)
	return []Result{signer, debuggable, c.debugInstalled(ctx)}
}

func (c *Checker) installedPath(ctx context.Context) string {
	out, err := c.adb(ctx, "shell", "pm", "path", android.AppID)
	if err != nil {
		return ""
	}
	for _, l := range strings.Split(out, "\n") {
		if p, ok := strings.CutPrefix(strings.TrimSpace(l), "package:"); ok && strings.HasSuffix(p, "base.apk") {
			return p
		}
	}
	return ""
}

func (c *Checker) releaseApp(ctx context.Context) (Result, Result) {
	const sid, did = "phone.release.signer", "phone.release.debuggable"
	install := c.pcLine("mise run android:install:release")
	apk := c.installedPath(ctx)
	if apk == "" {
		msg := android.AppID + " (release) is not installed on the phone, nothing to check"
		return res(Phone, sid, Warn, msg, install), res(Phone, did, Warn, msg, install)
	}
	return c.signer(ctx, apk, install), c.debuggable(ctx, install)
}

func (c *Checker) apksigner() string {
	m, _ := filepath.Glob(filepath.Join(c.AndroidHome, "build-tools", "*", "apksigner"))
	sort.Strings(m)
	if len(m) == 0 {
		return ""
	}
	return m[len(m)-1]
}

// signer compares the certificate of the installed APK with the PC's release certificate.
func (c *Checker) signer(ctx context.Context, apkOnPhone string, install hint.Line) Result {
	const id = "phone.release.signer"
	cert, _, exists := c.releaseOnce(ctx)
	if !exists || cert == nil {
		return res(Phone, id, Warn, "no usable release keystore on the PC to compare with", c.pcLine("mise run android:keystore"))
	}
	tool := c.apksigner()
	if tool == "" {
		return res(Phone, id, Warn, "apksigner not found in ANDROID_HOME/build-tools, signer not compared", c.pcLine("mise run dev:doctor"))
	}
	dir, err := os.MkdirTemp("", "trk-security-")
	if err != nil {
		return res(Phone, id, Warn, "no temporary directory for the pulled APK", c.pcLine("mise run dev:doctor"))
	}
	defer os.RemoveAll(dir)
	local := filepath.Join(dir, "base.apk")
	if _, err := c.adb(ctx, "pull", apkOnPhone, local); err != nil {
		return res(Phone, id, Warn, "could not pull the installed APK ("+why(err)+")", c.pcLine("mise run android:connect"))
	}
	r, err := c.R.Run(ctx, runner.Cmd{Name: tool, Args: []string{"verify", "--print-certs", local}, Timeout: adbTimeout})
	if err != nil {
		return res(Phone, id, Fail, "apksigner could not verify the installed APK ("+why(err)+")", install)
	}
	m := signerRe.FindStringSubmatch(r.Stdout)
	if m == nil {
		return res(Phone, id, Fail, "apksigner printed no signer certificate", install)
	}
	if !strings.EqualFold(m[1], certSHA256(cert)) {
		return res(Phone, id, Fail, "the installed release app is signed with a different key than the PC's release keystore",
			c.pcLine("mise run android:install:release   # uninstall the app first if Android refuses the update"))
	}
	return pass(Phone, id, "the installed release app is signed with the PC's release certificate")
}

func (c *Checker) debuggable(ctx context.Context, install hint.Line) Result {
	const id = "phone.release.debuggable"
	out, err := c.adb(ctx, "shell", "dumpsys", "package", android.AppID)
	if err != nil {
		return res(Phone, id, Warn, "could not read the package info ("+why(err)+")", c.pcLine("mise run android:connect"))
	}
	if debuggableR.MatchString(out) {
		return res(Phone, id, Fail, "the installed "+android.AppID+" is debuggable: it is not a release build", install)
	}
	return pass(Phone, id, "the installed release app is not debuggable")
}

func (c *Checker) debugInstalled(ctx context.Context) Result {
	const id = "phone.debug.installed"
	out, err := c.adb(ctx, "shell", "pm", "list", "packages", android.DebugAppID)
	if err != nil {
		return res(Phone, id, Warn, "could not list the packages ("+why(err)+")", c.pcLine("mise run android:connect"))
	}
	if strings.Contains(out, "package:"+android.DebugAppID) {
		return res(Phone, id, Warn, "the debug app "+android.DebugAppID+" is installed next to the release app",
			c.pcLine("adb uninstall "+android.DebugAppID))
	}
	return pass(Phone, id, "no debug app on the phone")
}
