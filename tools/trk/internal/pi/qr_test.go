package pi

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
	"time"

	"trackky/tools/trk/internal/runner"
)

const testToken = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"

func writeEnv(t *testing.T, body string) string {
	t.Helper()
	p := filepath.Join(t.TempDir(), "test.env")
	if err := os.WriteFile(p, []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
	return p
}

func healthyCA(t *testing.T, e *env) (fingerprintHex string) {
	t.Helper()
	pemText, der := testRootPEM(t, e.cfg.Now().Add(1000*24*time.Hour), true)
	e.fake.On("exec -T caddy cat /data/caddy/pki/authorities/local/root.crt", runner.Result{Stdout: pemText})
	sum := sha256.Sum256(der)
	return hex.EncodeToString(sum[:])
}

func TestSetupLinkContents(t *testing.T) {
	e := newEnv(t)
	fp := healthyCA(t, e)
	envPath := writeEnv(t, "TRACKKY_HOST=192.168.1.50\nAPI_TOKEN="+testToken+"\nHTTPS_PORT=8443\nGRAFANA_ADMIN_PASSWORD=hunter2\n")
	link, err := e.cfg.SetupLink(context.Background(), envPath)
	if err != nil {
		t.Fatal(err)
	}
	u, err := url.Parse(link)
	if err != nil {
		t.Fatal(err)
	}
	q := u.Query()
	if u.Scheme != "trackky" || u.Host != "setup" || q.Get("v") != "1" || q.Get("url") != "https://192.168.1.50:8443" ||
		q.Get("token") != testToken || q.Get("ca") != fp || len(q) != 4 {
		t.Errorf("link = %s", strings.ReplaceAll(link, testToken, "<token>"))
	}
	if strings.Contains(link, "hunter2") {
		t.Error("unrelated secret in the link")
	}
	// The fingerprint comes over ssh from the container, like `pi ca`.
	if !e.fake.Has("ssh ") || !e.fake.Has("exec -T caddy cat") {
		t.Errorf("calls: %v", e.fake.Lines())
	}
}

func TestSetupLinkDefaultPort(t *testing.T) {
	e := newEnv(t)
	healthyCA(t, e)
	link, err := e.cfg.SetupLink(context.Background(), writeEnv(t, "TRACKKY_HOST=pi.lan\nAPI_TOKEN="+testToken+"\n"))
	if err != nil || !strings.Contains(link, "url=https%3A%2F%2Fpi.lan&") {
		t.Errorf("%v %v", err, link)
	}
}

func TestSetupLinkErrorsNeverShowTheToken(t *testing.T) {
	for name, tc := range map[string]struct {
		env  string
		want string
	}{
		"no token":       {"TRACKKY_HOST=pi.lan\n", "API_TOKEN"},
		"no host":        {"API_TOKEN=" + testToken + "\n", "TRACKKY_HOST"},
		"bad port":       {"TRACKKY_HOST=pi.lan\nAPI_TOKEN=" + testToken + "\nHTTPS_PORT=abc\n", "HTTPS_PORT"},
		"token not hex":  {"TRACKKY_HOST=pi.lan\nAPI_TOKEN=not-hex-secret\n", "64 hex"},
		"missing file":   {"", "API_TOKEN"},
		"bad host chars": {"TRACKKY_HOST=a/b\nAPI_TOKEN=" + testToken + "\n", "TRACKKY_HOST"},
	} {
		t.Run(name, func(t *testing.T) {
			e := newEnv(t)
			healthyCA(t, e)
			path := writeEnv(t, tc.env)
			if name == "missing file" {
				path = filepath.Join(t.TempDir(), "nope.env")
			}
			_, err := e.cfg.SetupLink(context.Background(), path)
			if err == nil || !strings.Contains(err.Error(), tc.want) {
				t.Fatalf("err = %v, want %q", err, tc.want)
			}
			for _, s := range []string{testToken, "not-hex-secret"} {
				if strings.Contains(err.Error(), s) || strings.Contains(e.out.String(), s) {
					t.Errorf("leaked %q", s)
				}
			}
		})
	}
}

func TestSetupLinkSSHFailure(t *testing.T) {
	e := newEnv(t)
	e.fake.Fail("exec -T caddy cat", 1, "no such service: caddy")
	_, err := e.cfg.SetupLink(context.Background(), writeEnv(t, "TRACKKY_HOST=pi.lan\nAPI_TOKEN="+testToken+"\n"))
	if err == nil || !strings.Contains(err.Error(), "cannot read Caddy's root CA from the Pi: the stack is not running, or Caddy has never started. Deploy it, then try again:\nOn the PC (in "+e.repo+"):  mise run pi:deploy\n") {
		t.Fatalf("err = %v", err)
	}
}

func TestSetupLinkNeedsPiSSH(t *testing.T) {
	e := newEnv(t)
	e.cfg.SSH = ""
	if _, err := e.cfg.SetupLink(context.Background(), writeEnv(t, "TRACKKY_HOST=pi.lan\nAPI_TOKEN="+testToken+"\n")); err == nil {
		t.Fatal("no error without PI_SSH")
	}
	if len(e.fake.Calls) != 0 {
		t.Errorf("contacted something: %v", e.fake.Lines())
	}
}

var ansiRe = regexp.MustCompile("\x1b\\[[0-9;]*m")

func TestQRHidesTheLinkByDefault(t *testing.T) {
	for _, show := range []bool{false, true} {
		e := newEnv(t)
		healthyCA(t, e)
		path := writeEnv(t, "TRACKKY_HOST=pi.lan\nAPI_TOKEN="+testToken+"\n")
		if err := e.cfg.QR(context.Background(), path, show); err != nil {
			t.Fatal(err)
		}
		out := ansiRe.ReplaceAllString(e.out.String(), "")
		if !strings.ContainsAny(out, "█▀▄") {
			t.Errorf("no QR drawn:\n%s", out)
		}
		if has := strings.Contains(out, testToken); has != show {
			t.Errorf("show=%v but token printed=%v", show, has)
		}
		if has := strings.Contains(out, "trackky://setup"); has != show {
			t.Errorf("show=%v but link printed=%v", show, has)
		}
	}
}

func TestQRDoesNotWriteFiles(t *testing.T) {
	e := newEnv(t)
	healthyCA(t, e)
	dir := t.TempDir()
	t.Chdir(dir)
	path := writeEnv(t, "TRACKKY_HOST=pi.lan\nAPI_TOKEN="+testToken+"\n")
	if err := e.cfg.QR(context.Background(), path, false); err != nil {
		t.Fatal(err)
	}
	if ents, _ := os.ReadDir(dir); len(ents) != 0 {
		t.Errorf("files written to the working directory: %v", ents)
	}
	for _, l := range e.fake.Lines() {
		if strings.Contains(l, testToken) {
			t.Errorf("token in a command: %s", l)
		}
	}
}

const piGrep = "grep -E '^(TRACKKY_HOST|API_TOKEN|HTTPS_PORT|TRACKKY_REMOTE_HOST)=' ~/git/trackky/deploy/.env"

func TestSetupLinkFromThePi(t *testing.T) {
	e := newEnv(t)
	fp := healthyCA(t, e)
	e.fake.On(piGrep, runner.Result{Stdout: "TRACKKY_HOST=pi.lan\nAPI_TOKEN=\"" + testToken + "\"\nHTTPS_PORT=8443\n"})
	link, token, err := e.cfg.SetupLinkToken(context.Background(), "")
	if err != nil {
		t.Fatal(err)
	}
	u, _ := url.Parse(link)
	q := u.Query()
	if q.Get("url") != "https://pi.lan:8443" || q.Get("token") != testToken || q.Get("ca") != fp || token != testToken {
		t.Errorf("link = %s", strings.ReplaceAll(link, testToken, "<token>"))
	}
}

func TestSetupLinkFromThePiErrors(t *testing.T) {
	for name, tc := range map[string]struct {
		fail   bool
		stdout string
		want   []string
	}{
		"missing token": {stdout: "TRACKKY_HOST=pi.lan\n", want: []string{"API_TOKEN", "~/git/trackky/deploy/.env", "pi:setup"}},
		"no keys":       {fail: true, want: []string{"TRACKKY_HOST", "API_TOKEN", "pi:setup"}},
	} {
		t.Run(name, func(t *testing.T) {
			e := newEnv(t)
			healthyCA(t, e)
			if tc.fail {
				e.fake.Fail(piGrep, 1, "")
			} else {
				e.fake.On(piGrep, runner.Result{Stdout: tc.stdout})
			}
			_, err := e.cfg.SetupLink(context.Background(), "")
			if err == nil {
				t.Fatal("no error")
			}
			for _, w := range tc.want {
				if !strings.Contains(err.Error(), w) {
					t.Errorf("error %q lacks %q", err, w)
				}
			}
			if strings.Contains(err.Error(), "env:gen") {
				t.Error("error suggests env:gen")
			}
		})
	}
}

func TestSetupLinkPiSSHFailure(t *testing.T) {
	e := newEnv(t)
	healthyCA(t, e)
	e.fake.Fail(piGrep, 255, "ssh: connect to host failed")
	_, err := e.cfg.SetupLink(context.Background(), "")
	if err == nil || !strings.Contains(err.Error(), "over ssh") || strings.Contains(err.Error(), "env:gen") {
		t.Fatalf("err = %v", err)
	}
	if e.fake.Has("exec -T caddy") {
		t.Error("went on after the ssh failure")
	}
}

func TestSetupLinkFromThePiHidesTheToken(t *testing.T) {
	e := newEnv(t)
	healthyCA(t, e)
	e.fake.On(piGrep, runner.Result{Stdout: "TRACKKY_HOST=pi.lan\nAPI_TOKEN=" + testToken + "\n"})
	if err := e.cfg.QR(context.Background(), "", false); err != nil {
		t.Fatal(err)
	}
	if strings.Contains(e.out.String(), testToken) {
		t.Error("token printed")
	}
	for _, l := range e.fake.Lines() {
		if strings.Contains(l, testToken) {
			t.Errorf("token in a command line: %s", l)
		}
	}
}

func TestSetupLinkEnvFileOverridesThePi(t *testing.T) {
	e := newEnv(t)
	healthyCA(t, e)
	e.fake.On(piGrep, runner.Result{Stdout: "TRACKKY_HOST=pi.lan\nAPI_TOKEN=" + testToken + "\n"})
	link, err := e.cfg.SetupLink(context.Background(), writeEnv(t, "TRACKKY_HOST=other.lan\nAPI_TOKEN="+testToken+"\n"))
	if err != nil || !strings.Contains(link, "other.lan") {
		t.Fatalf("%v %v", err, link)
	}
	if e.fake.Has("grep -E") {
		t.Error("the Pi's .env was read")
	}
}

func TestSetupLinkRemote(t *testing.T) {
	tests := []struct {
		name, env, wantRemote string
		wantParams            int
	}{
		{"unset: no remote parameter", "", "", 4},
		{"empty value: no remote parameter", "TRACKKY_REMOTE_HOST=\n", "", 4},
		{"tailscale ip, same port as home", "TRACKKY_REMOTE_HOST=100.64.1.2\n", "100.64.1.2:8443", 5},
		{"magicdns name", "TRACKKY_REMOTE_HOST=pi.tail1234.ts.net\n", "pi.tail1234.ts.net:8443", 5},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			e := newEnv(t)
			healthyCA(t, e)
			e.fake.On(piGrep, runner.Result{Stdout: "TRACKKY_HOST=pi.lan\nAPI_TOKEN=" + testToken + "\nHTTPS_PORT=8443\n" + tt.env})
			link, err := e.cfg.SetupLink(context.Background(), "")
			if err != nil {
				t.Fatal(err)
			}
			u, _ := url.Parse(link)
			q := u.Query()
			if q.Get("remote") != tt.wantRemote || len(q) != tt.wantParams {
				t.Errorf("remote = %q, %d params; link %s", q.Get("remote"), len(q), strings.ReplaceAll(link, testToken, "<token>"))
			}
		})
	}
}

func TestSetupLinkRemoteFromEnvFileAndInvalid(t *testing.T) {
	e := newEnv(t)
	healthyCA(t, e)
	link, err := e.cfg.SetupLink(context.Background(), writeEnv(t, "TRACKKY_HOST=pi.lan\nAPI_TOKEN="+testToken+"\nTRACKKY_REMOTE_HOST=100.64.1.2\n"))
	if err != nil || !strings.Contains(link, "&remote=100.64.1.2") {
		t.Fatalf("%v %v", err, link)
	}
	_, err = e.cfg.SetupLink(context.Background(), writeEnv(t, "TRACKKY_HOST=pi.lan\nAPI_TOKEN="+testToken+"\nTRACKKY_REMOTE_HOST=a/b\n"))
	if err == nil || strings.Contains(err.Error(), testToken) {
		t.Fatalf("err = %v", err)
	}
}
