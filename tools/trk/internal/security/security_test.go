package security

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/rsa"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/json"
	"errors"
	"math/big"
	"net"
	"regexp"
	"strings"
	"testing"
	"time"

	"trackky/tools/trk/internal/runner"
)

func TestHealthyWorldPassesEverything(t *testing.T) {
	w := newWorld(t)
	m, rs := w.run("")
	for _, r := range rs {
		if r.Level != Pass {
			t.Errorf("%s = %s: %s\n%s", r.ID, r.Level, r.Message, r.Hint)
		}
	}
	want := []string{"pc.git.secrets", "pc.git.tokens", "pc.gitignore", "pc.gradle.verification", "pc.keystore", "pc.ssh.key",
		"pi.env.exists", "pi.env.mode", "pi.env.keys", "pi.ssh.password", "pi.ca.root", "pi.ca.served", "pi.tls.chain", "pi.tls.version",
		"pi.http.redirect", "pi.api.auth", "pi.containers", "pi.backup", "pi.tailscale.funnel",
		"phone.release.signer", "phone.release.debuggable", "phone.debug.installed"}
	for _, id := range want {
		if _, ok := m[id]; !ok {
			t.Errorf("check %s did not run", id)
		}
	}
	if w.posts != 1 {
		t.Errorf("%d unauthenticated POSTs, want exactly 1", w.posts)
	}
}

func TestChecksByLevel(t *testing.T) {
	rsaSmall, _ := rsa.GenerateKey(rand.Reader, 2048)
	tests := []struct {
		name   string
		mutate func(*world)
		id     string
		want   Level
	}{
		{"tracked .env", func(w *world) { w.files["deploy/.env"] = "x" }, "pc.git.secrets", Fail},
		{"tracked keystore", func(w *world) { w.files["android/app/release.jks"] = "x" }, "pc.git.secrets", Fail},
		{".env.example is fine", func(w *world) { w.files["deploy/.env.example"] = "x" }, "pc.git.secrets", Pass},
		{"token in a file", func(w *world) { w.files["docs/x.md"] = "API_TOKEN=" + secretToken }, "pc.git.tokens", Fail},
		{"bearer in a file", func(w *world) { w.files["scripts/x.sh"] = "curl -H 'Authorization: Bearer " + secretToken + "'" }, "pc.git.tokens", Fail},
		{"token in a test file is allowed", func(w *world) { w.files["server/x_test.go"] = "token: " + secretToken }, "pc.git.tokens", Pass},
		{"token in contract is allowed", func(w *world) { w.files["contract/a.json"] = "TOKEN=" + secretToken }, "pc.git.tokens", Pass},
		{"gitignore misses jks", func(w *world) { w.ignored = []string{".env", "release.properties", "deploy/release.env", "deploy/trk"} }, "pc.gitignore", Fail},
		{"gitignore covers nothing", func(w *world) { w.ignored = []string{} }, "pc.gitignore", Fail},
		{"no verification file", func(w *world) {
			w.files["android/gradle/verification-metadata.xml"] = "<verify-metadata>false</verify-metadata>"
		}, "pc.gradle.verification", Fail},
		{"no keystore yet", func(w *world) { w.noKeystore = true }, "pc.keystore", Warn},
		{"properties mode", func(w *world) { w.propsMode = 0o644 }, "pc.keystore", Fail},
		{"folder mode", func(w *world) { w.dirMode = 0o755 }, "pc.keystore", Fail},
		{"jks mode", func(w *world) { w.jksMode = 0o640 }, "pc.keystore", Fail},
		{"weak rsa key", func(w *world) { w.keystoreKey = rsaSmall }, "pc.keystore", Fail},
		{"expires soon", func(w *world) { w.keystoreValidity = 3 * 365 * 24 * time.Hour }, "pc.keystore", Fail},
		{"ssh down", func(w *world) { w.sshOK = false }, "pc.ssh.key", Warn},
		{"ssh down fails pi checks", func(w *world) { w.sshOK = false }, "pi.env.mode", Fail},
		{"env missing", func(w *world) { w.stat = "" }, "pi.env.exists", Fail},
		{"env mode", func(w *world) { w.stat = "644 olle\nolle\n" }, "pi.env.mode", Fail},
		{"env owner", func(w *world) { w.stat = "600 root\nolle\n" }, "pi.env.mode", Fail},
		{"short token", func(w *world) { w.keys = strings.Replace(w.keys, "TOKEN 64 hex", "TOKEN 32 hex", 1) }, "pi.env.keys", Fail},
		{"non-hex token", func(w *world) { w.keys = strings.Replace(w.keys, "TOKEN 64 hex", "TOKEN 64 nothex", 1) }, "pi.env.keys", Fail},
		{"short grafana", func(w *world) { w.keys = strings.Replace(w.keys, "GRAFANA 24 ok", "GRAFANA 8 ok", 1) }, "pi.env.keys", Fail},
		{"grafana admin", func(w *world) { w.keys = strings.Replace(w.keys, "GRAFANA 24 ok", "GRAFANA 24 isadmin", 1) }, "pi.env.keys", Fail},
		{"missing token", func(w *world) { w.keys = strings.Replace(w.keys, "TOKEN 64 hex\n", "", 1) }, "pi.env.keys", Fail},
		{"probe: publickey only", func(w *world) { w.sshProbe = "Permission denied (publickey).\n" }, "pi.ssh.password", Pass},
		{"probe: password offered", func(w *world) { w.sshProbe = "u@pi: Permission denied (publickey,password).\n" }, "pi.ssh.password", Warn},
		{"probe: keyboard-interactive offered", func(w *world) { w.sshProbe = "Permission denied (publickey,keyboard-interactive).\n" }, "pi.ssh.password", Warn},
		{"probe unparsable, config says no", func(w *world) { w.sshProbe = "banner exchange timeout\n" }, "pi.ssh.password", Pass},
		{"probe unparsable, config says yes", func(w *world) { w.sshProbe, w.sshd = "x", "PasswordAuthentication yes\n" }, "pi.ssh.password", Warn},
		{"probe unparsable, config default", func(w *world) { w.sshProbe, w.sshd = "x", "Port 22\n" }, "pi.ssh.password", Warn},
		{"probe unparsable, config unreadable", func(w *world) { w.sshProbe, w.sshd = "x", "" }, "pi.ssh.password", Warn},
		{"root expires in 18 months", func(w *world) { w.rootNotAfter = 550 * 24 * time.Hour }, "pi.ca.root", Warn},
		{"root expires in 6 months", func(w *world) { w.rootNotAfter = 180 * 24 * time.Hour }, "pi.ca.root", Fail},
		{"served CA differs", func(w *world) { w.servedCA = "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n" }, "pi.ca.served", Fail},
		{"leaf with 11 h left", func(w *world) { w.leafNotAfter = 11 * time.Hour }, "pi.tls.chain", Pass},
		{"leaf with 30 min left", func(w *world) { w.leafNotAfter = 30 * time.Minute }, "pi.tls.chain", Fail},
		{"leaf expired", func(w *world) { w.leafNotAfter = -time.Minute }, "pi.tls.chain", Fail},
		{"remote name not on leaf", func(w *world) { w.leafNames = []string{"192.168.1.250"} }, "pi.tls.chain", Fail},
		{"legacy TLS", func(w *world) { w.legacyTLS = true }, "pi.tls.version", Fail},
		{"no redirect", func(w *world) { w.redirect = HTTPResponse{Status: 200} }, "pi.http.redirect", Warn},
		{"wrong redirect port", func(w *world) {
			w.keys += "VALUE HTTPS_PORT 1337\n"
			w.redirect = HTTPResponse{Status: 308, Location: "https://192.168.1.250/"}
		}, "pi.http.redirect", Warn},
		{"sync open", func(w *world) { w.syncStatus = 200 }, "pi.api.auth", Fail},
		{"health down", func(w *world) { w.healthStatus = 503 }, "pi.api.auth", Fail},
		{"root container", func(w *world) {
			w.inspect = strings.Replace(w.inspect, `"User":"472:472"`, `"User":"0"`, 1)
		}, "pi.containers", Fail},
		{"writable rootfs", func(w *world) {
			w.inspect = strings.Replace(w.inspect, `"ReadonlyRootfs":true`, `"ReadonlyRootfs":false`, 1)
		}, "pi.containers", Fail},
		{"no-new-privileges off", func(w *world) {
			w.inspect = strings.Replace(w.inspect, `"SecurityOpt":["no-new-privileges:true"]`, `"SecurityOpt":null`, 1)
		}, "pi.containers", Fail},
		{"caps kept", func(w *world) { w.inspect = strings.Replace(w.inspect, `"CapDrop":["ALL"]`, `"CapDrop":null`, 1) }, "pi.containers", Fail},
		{"grafana publishes", func(w *world) {
			w.inspect = strings.Replace(w.inspect, `"472:472","Image":"trackky-grafana:v1","Labels":{"com.docker.compose.service":"grafana"}},"HostConfig":{"ReadonlyRootfs":true,"SecurityOpt":["no-new-privileges:true"],"CapDrop":["ALL"],"CapAdd":null,"PortBindings":{}`,
				`"472:472","Image":"trackky-grafana:v1","Labels":{"com.docker.compose.service":"grafana"}},"HostConfig":{"ReadonlyRootfs":true,"SecurityOpt":["no-new-privileges:true"],"CapDrop":["ALL"],"CapAdd":null,"PortBindings":{"3000/tcp":[{}]}`, 1)
		}, "pi.containers", Fail},
		{"grafana db rw", func(w *world) {
			w.inspect = strings.Replace(w.inspect, `"Destination":"/data","RW":false`, `"Destination":"/data","RW":true`, 1)
		}, "pi.containers", Fail},
		{"caddy not pinned", func(w *world) {
			w.inspect = strings.Replace(w.inspect, "caddy:2-alpine@sha256:003a", "caddy:2-alpine", 1)
		}, "pi.containers", Fail},
		{"dockerfile not pinned", func(w *world) { w.files["server/Dockerfile"] = "FROM golang:1.27-alpine\n" }, "pi.containers", Fail},
		{"timer off", func(w *world) { w.backup = strings.Replace(w.backup, "enabled", "disabled", 1) }, "pi.backup", Warn},
		{"manager lacks docker group", func(w *world) {
			w.backup = strings.Replace(w.backup, "MGRGROUPS=Groups:\t1000 4 998", "MGRGROUPS=Groups:\t1000 4", 1)
		}, "pi.backup", Fail},
		{"user not in docker, manager neither", func(w *world) {
			w.backup = strings.Replace(strings.Replace(w.backup, "MYGROUPS=1000 4 998", "MYGROUPS=1000 4", 1), "MGRGROUPS=Groups:\t1000 4 998", "MGRGROUPS=Groups:\t1000 4", 1)
		}, "pi.backup", Pass},
		{"timer never ran", func(w *world) {
			w.backup = strings.Replace(w.backup, "ExecMainExitTimestamp=Sun 2026-12-20 03:15:00 UTC", "ExecMainExitTimestamp=", 1)
		}, "pi.backup", Warn},
		{"linger off", func(w *world) { w.backup = strings.Replace(w.backup, "Linger=yes", "Linger=no", 1) }, "pi.backup", Warn},
		{"backup old", func(w *world) { w.backup = strings.Replace(w.backup, "2026-12-20", "2026-12-10", 1) }, "pi.backup", Warn},
		{"backup failed", func(w *world) { w.backup = strings.Replace(w.backup, "Result=success", "Result=exit-code", 1) }, "pi.backup", Warn},
		{"funnel on", func(w *world) {
			w.funnel = "https://pi.tail1234.ts.net (Funnel on)\n|-- / proxy https://127.0.0.1:443\n"
		}, "pi.tailscale.funnel", Fail},
		{"no tailscale", func(w *world) { w.funnel = "NO_TAILSCALE\n" }, "pi.tailscale.funnel", Pass},
		{"wrong signer", func(w *world) { w.signerOverr = strings.Repeat("0", 64) }, "phone.release.signer", Fail},
		{"debuggable release", func(w *world) { w.debuggable = true }, "phone.release.debuggable", Fail},
		{"debug app present", func(w *world) { w.debugApp = true }, "phone.debug.installed", Warn},
		{"release not installed", func(w *world) { w.installedPath = "" }, "phone.release.signer", Warn},
		{"no phone", func(w *world) { w.phone = false }, "phone.connected", Warn},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			w := newWorld(t)
			tt.mutate(w)
			m, _ := w.run("")
			r, ok := m[tt.id]
			if !ok {
				t.Fatalf("no result for %s", tt.id)
			}
			if r.Level != tt.want {
				t.Fatalf("%s = %s (%s), want %s", tt.id, r.Level, r.Message, tt.want)
			}
			if r.Level != Pass && r.Hint == "" {
				t.Errorf("%s has no hint", tt.id)
			}
		})
	}
}

func TestOnlyPCStaysOffline(t *testing.T) {
	w := newWorld(t)
	c, f, n := w.build()
	rs, err := c.Run(context.Background(), PC)
	if err != nil {
		t.Fatal(err)
	}
	if len(rs) != 5 {
		t.Errorf("%d results, want the 5 PC checks", len(rs))
	}
	for _, r := range rs {
		if r.Section != PC {
			t.Errorf("%s is in section %s", r.ID, r.Section)
		}
	}
	if f.Has("ssh") || f.Has("adb") || len(n.calls) > 0 {
		t.Errorf("--only pc touched the Pi or the phone: %v %v", f.Lines(), n.calls)
	}
}

func TestOnlyUnknownSection(t *testing.T) {
	c, _, _ := newWorld(t).build()
	if _, err := c.Run(context.Background(), "moon"); err == nil {
		t.Error("want an error")
	}
}

func TestNoSecretsInAnyOutput(t *testing.T) {
	hostile := func(w *world) {
		// Every command that can fail makes the fake return all secrets, in stdout and stderr.
		w.stat = "600 olle\nolle\n"
	}
	for _, mode := range []string{"healthy", "all commands fail"} {
		t.Run(mode, func(t *testing.T) {
			w := newWorld(t)
			hostile(w)
			c, f, _ := w.build()
			leak := strings.Join(allSecrets(), " ")
			if mode != "healthy" {
				f = &runner.Fake{}
				f.On("ls-files", runner.Result{Stdout: leak, Stderr: leak})
				f.Rules = append(f.Rules, &runner.Rule{Match: "", Result: runner.Result{ExitCode: 1, Stdout: leak, Stderr: leak}})
			} else {
				f.Rules = append([]*runner.Rule{{Match: "u@pi true", Result: runner.Result{Stdout: leak, Stderr: leak}}}, f.Rules...)
			}
			var verbose bytes.Buffer
			c.R = runner.Logging{Inner: f, W: &verbose}
			c.Phone.R = c.R
			rs, err := c.Run(context.Background(), "")
			if err != nil {
				t.Fatal(err)
			}
			var text, js bytes.Buffer
			WriteText(&text, rs)
			if err := WriteJSON(&js, rs); err != nil {
				t.Fatal(err)
			}
			for _, s := range allSecrets() {
				for name, out := range map[string]string{"text": text.String(), "json": js.String(), "verbose": verbose.String()} {
					if strings.Contains(out, s) {
						t.Errorf("%s output contains a secret (%d chars)", name, len(s))
					}
				}
			}
		})
	}
}

var (
	allowedGit     = regexp.MustCompile(`^(ls-files|check-ignore)$`)
	forbiddenShell = regexp.MustCompile(`\b(rm|mv|cp|tee|sudo|restart|stop|start|enable|disable|kill|chmod|chown|mkdir|touch|up|down|exec -T \S+ (sh|rm))\b`)
	allowedSSH     = []string{"true", "stat -c", "awk ", "cat /etc/ssh", "docker inspect $(", "cd ~/git/trackky/deploy && docker compose --env-file .env --env-file release.env -f docker-compose.yml exec -T caddy cat /data/caddy/pki/authorities/local/root.crt",
		`export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}"; LC_ALL=C systemctl --user is-enabled`, "command -v tailscale"}
)

func TestEveryCommandIsReadOnly(t *testing.T) {
	w := newWorld(t)
	c, f, _ := w.build()
	if _, err := c.Run(context.Background(), ""); err != nil {
		t.Fatal(err)
	}
	if len(f.Calls) < 15 {
		t.Fatalf("only %d commands ran", len(f.Calls))
	}
	for _, call := range f.Calls {
		cmd := call.Cmd
		switch cmd.Name {
		case "git":
			if !allowedGit.MatchString(cmd.Args[2]) {
				t.Errorf("git %v is not allowed", cmd.Args)
			}
		case "ssh":
			script := cmd.Args[len(cmd.Args)-1]
			ok := false
			for _, p := range allowedSSH {
				ok = ok || strings.HasPrefix(script, p)
			}
			clean := strings.NewReplacer("2>/dev/null", "", "2>&1", "", ">/dev/null", "").Replace(script)
			clean = strings.ReplaceAll(strings.ReplaceAll(clean, "--env-file", ""), "ps -aq", "")
			if !ok || strings.ContainsAny(clean, ">") || forbiddenShell.MatchString(strings.ReplaceAll(clean, "is-enabled", "")) {
				t.Errorf("ssh script is not read-only: %s", script)
			}
		case "keytool":
			if cmd.Args[0] != "-exportcert" || strings.Contains(cmd.String(), secretKeystore) {
				t.Errorf("keytool call %v", cmd.Args)
			}
		default:
			if strings.HasSuffix(cmd.Name, "adb") {
				if !isAllowedAdb(cmd.Args) {
					t.Errorf("adb %v is not allowed", cmd.Args)
				}
			} else if !strings.HasSuffix(cmd.Name, "apksigner") || cmd.Args[0] != "verify" {
				t.Errorf("unexpected command %s %v", cmd.Name, cmd.Args)
			}
		}
	}
}

func isAllowedAdb(a []string) bool {
	j := strings.Join(a, " ")
	for _, p := range []string{"devices", "shell pm path", "shell dumpsys package", "shell pm list packages", "pull "} {
		if strings.HasPrefix(j, p) {
			return true
		}
	}
	return false
}

func TestDownPiGivesFailsNotAHang(t *testing.T) {
	w := newWorld(t)
	w.sshOK = false
	c, _, n := w.build()
	rs, _ := c.Run(context.Background(), Pi)
	for _, r := range rs[1:] {
		if r.Level != Fail {
			t.Errorf("%s = %s, want FAIL", r.ID, r.Level)
		}
	}
	if len(n.calls) > 0 {
		t.Errorf("the network was used although ssh failed: %v", n.calls)
	}
	// every command carries a timeout
	for _, call := range c.R.(*runner.Fake).Calls {
		if call.Cmd.Timeout <= 0 {
			t.Errorf("%s has no timeout", call.Text)
		}
	}
}

func TestEveryCommandHasATimeout(t *testing.T) {
	w := newWorld(t)
	c, f, _ := w.build()
	_, _ = c.Run(context.Background(), "")
	for _, call := range f.Calls {
		if call.Cmd.Timeout <= 0 {
			t.Errorf("%s has no timeout", call.Text)
		}
	}
}

func TestPiNotConfigured(t *testing.T) {
	w := newWorld(t)
	c, _, _ := w.build()
	c.SSH = ""
	rs, _ := c.Run(context.Background(), Pi)
	if !Failed(rs) {
		t.Error("an unset PI_SSH must fail the Pi checks")
	}
}

func TestSummaryTextAndJSON(t *testing.T) {
	w := newWorld(t)
	w.sshProbe = "Permission denied (publickey,password).\n"
	w.syncStatus = 200
	_, rs := w.run("")
	var text bytes.Buffer
	WriteText(&text, rs)
	out := text.String()
	for _, want := range []string{"PASS  pc.git.secrets", "WARN  pi.ssh.password", "FAIL  pi.api.auth", "On the PC (in ", "PC\n", "\nPi\n", "\nPhone\n"} {
		if !strings.Contains(out, want) {
			t.Errorf("text lacks %q:\n%s", want, out)
		}
	}
	if !regexp.MustCompile(`\n\d+ passed, 1 warnings, 1 failed\n$`).MatchString(out) {
		t.Errorf("summary line wrong:\n%s", out)
	}
	var js bytes.Buffer
	if err := WriteJSON(&js, rs); err != nil {
		t.Fatal(err)
	}
	var decoded struct {
		Results []struct{ ID, Section, Level, Message string }
		Failed  int
	}
	if err := json.Unmarshal(js.Bytes(), &decoded); err != nil {
		t.Fatal(err)
	}
	if decoded.Failed != 1 || len(decoded.Results) != len(rs) {
		t.Errorf("json: %+v", decoded)
	}
	for _, r := range decoded.Results {
		if r.ID == "pi.api.auth" && r.Level != "FAIL" {
			t.Errorf("level %q", r.Level)
		}
	}
}

func TestWhy(t *testing.T) {
	for err, want := range map[error]string{
		nil: "ok", &runner.ExitError{Code: 3}: "exit status 3", &runner.ExitError{Code: -1, TimedOut: true}: "timed out", errors.New("boom " + secretToken): "could not run",
	} {
		if got := why(err); got != want {
			t.Errorf("why(%v) = %q, want %q", err, got, want)
		}
	}
}

func TestKeystoreFromEnvironment(t *testing.T) {
	w := newWorld(t)
	c, f, _ := w.build()
	c.Getenv = func(k string) string {
		return map[string]string{"TRACKKY_KEYSTORE": w.home + "/.config/trackky/trackky-release.jks", "TRACKKY_KEYSTORE_PASSWORD": secretKeystore}[k]
	}
	rs, _ := c.Run(context.Background(), PC)
	for _, r := range rs {
		if r.ID == "pc.keystore" && r.Level != Pass {
			t.Errorf("%s: %s", r.Level, r.Message)
		}
	}
	call, _ := f.Find("keytool")
	if strings.Contains(call.Cmd.String(), secretKeystore) {
		t.Error("the keystore password is on keytool's command line")
	}
}

func TestTLSChainMessages(t *testing.T) {
	tests := []struct {
		name     string
		mutate   func(*world)
		level    Level
		contains string
	}{
		{"12 hour leaf, 11 h left", func(w *world) {}, Pass, "valid for 11 h more, renewed by Caddy"},
		{"30 minutes left", func(w *world) { w.leafNotAfter = 30 * time.Minute }, Fail, "less than 1 hour left"},
		{"expired", func(w *world) { w.leafNotAfter = -2 * time.Hour }, Fail, "does not verify"},
		{"wrong root", func(w *world) { w.servedCA = "" }, Fail, "does not verify"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			w := newWorld(t)
			tt.mutate(w)
			c, _, n := w.build()
			if tt.name == "wrong root" {
				// the Pi serves a leaf that another CA signed
				other, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
				otherTmpl := &x509.Certificate{SerialNumber: big.NewInt(9), Subject: pkix.Name{CommonName: "Other CA"}, NotBefore: testNow.Add(-time.Hour),
					NotAfter: testNow.Add(24 * time.Hour), IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
				otherRoot := mkCert(t, otherTmpl, otherTmpl, &other.PublicKey, other)
				leafKey, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
				w.leaf = mkCert(t, &x509.Certificate{SerialNumber: big.NewInt(10), Subject: pkix.Name{CommonName: "leaf"}, NotBefore: testNow.Add(-time.Hour),
					NotAfter: testNow.Add(10 * time.Hour), IPAddresses: []net.IP{net.ParseIP("192.168.1.250")}, DNSNames: []string{w.remoteName},
					ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}, otherRoot, &leafKey.PublicKey, other)
			}
			rs, err := c.Run(context.Background(), Pi)
			if err != nil {
				t.Fatal(err)
			}
			_ = n
			for _, r := range rs {
				if r.ID == "pi.tls.chain" {
					if r.Level != tt.level || !strings.Contains(r.Message, tt.contains) {
						t.Errorf("%s: %s, want %s containing %q", r.Level, r.Message, tt.level, tt.contains)
					}
					return
				}
			}
			t.Fatal("no pi.tls.chain result")
		})
	}
}

func TestSSHPasswordProbeNeverSendsAPassword(t *testing.T) {
	w := newWorld(t)
	c, f, _ := w.build()
	c.SSH = "olle@pi.lan"
	if _, err := c.Run(context.Background(), Pi); err != nil {
		t.Fatal(err)
	}
	call, ok := f.Find("PreferredAuthentications=none")
	if !ok {
		t.Fatal("the probe did not run")
	}
	args := strings.Join(call.Cmd.Args, " ")
	for _, want := range []string{"BatchMode=yes", "PreferredAuthentications=none", "ConnectTimeout=5", "olle@pi.lan true"} {
		if !strings.Contains(args, want) {
			t.Errorf("probe args %q lack %q", args, want)
		}
	}
	if call.Cmd.Timeout <= 0 {
		t.Error("the probe has no timeout")
	}
}

func TestBackupReason(t *testing.T) {
	failed := func(w *world, line string) {
		w.backup = strings.Replace(w.backup, "Result=success", "Result=exit-code", 1)
		w.backup = strings.Replace(w.backup, "REASON=", "REASON="+line, 1)
	}
	t.Run("docker.sock reason is shown", func(t *testing.T) {
		w := newWorld(t)
		failed(w, "Dec 20 03:15:01 pi trackky-backup[12]: trk: error: permission denied while trying to connect to the docker API at unix:///var/run/docker.sock")
		m, _ := w.run(Pi)
		r := m["pi.backup"]
		if r.Level != Warn || !strings.Contains(r.Message, "the last backup run failed: trk: error: permission denied while trying to connect to the docker API at unix:///var/run/docker.sock") {
			t.Errorf("%s: %s", r.Level, r.Message)
		}
		if strings.Contains(r.Message, "older than 48") {
			t.Errorf("failure and age must be separate messages: %s", r.Message)
		}
	})
	t.Run("long reason is cut", func(t *testing.T) {
		w := newWorld(t)
		failed(w, "trk: "+strings.Repeat("boom ", 100))
		m, _ := w.run(Pi)
		msg := m["pi.backup"].Message
		reason := msg[strings.Index(msg, "trk:"):]
		if n := len([]rune(reason)); n > 200 || strings.Contains(reason, "\n") {
			t.Errorf("reason has %d chars: %q", n, reason)
		}
	})
	t.Run("secrets in the reason are masked", func(t *testing.T) {
		w := newWorld(t)
		failed(w, "trk: login with "+strings.Join(allSecrets(), " ")+" password=hunter2 failed")
		m, rs := w.run(Pi)
		var text bytes.Buffer
		WriteText(&text, rs)
		for _, s := range append(allSecrets(), "hunter2") {
			if strings.Contains(text.String(), s) {
				t.Errorf("the report contains a secret (%d chars): %s", len(s), m["pi.backup"].Message)
			}
		}
	})
	t.Run("failed and old are separate", func(t *testing.T) {
		w := newWorld(t)
		failed(w, "trk: boom")
		w.backup = strings.Replace(w.backup, "2026-12-20", "2026-12-17", 1)
		m, _ := w.run(Pi)
		msg := m["pi.backup"].Message
		if !strings.Contains(msg, "the last backup run failed: trk: boom") || !strings.Contains(msg, "older than 48 hours") {
			t.Errorf("%s", msg)
		}
	})
	t.Run("never ran", func(t *testing.T) {
		w := newWorld(t)
		w.backup = strings.Replace(w.backup, "ExecMainExitTimestamp=Sun 2026-12-20 03:15:00 UTC", "ExecMainExitTimestamp=", 1)
		m, _ := w.run(Pi)
		if r := m["pi.backup"]; r.Level != Warn || !strings.Contains(r.Message, "never run") {
			t.Errorf("%s: %s", r.Level, r.Message)
		}
	})
	t.Run("manager without the docker group", func(t *testing.T) {
		w := newWorld(t)
		w.backup = strings.Replace(w.backup, "MGRGROUPS=Groups:\t1000 4 998", "MGRGROUPS=Groups:\t1000 4", 1)
		m, _ := w.run(Pi)
		r := m["pi.backup"]
		if r.Level != Fail || !strings.Contains(r.Message, "the systemd user manager started before you joined the docker group, so timer backups can't reach Docker") ||
			!strings.Contains(r.Hint, "sudo systemctl restart user@$(id -u).service   # or reboot") {
			t.Errorf("%s: %s\n%s", r.Level, r.Message, r.Hint)
		}
	})
}
