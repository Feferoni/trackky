package agent

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"log/slog"
	"math/big"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"trackky/tools/trk/internal/envfile"
	"trackky/tools/trk/internal/runner"
	"trackky/tools/trk/internal/stack"
)

const (
	oldToken = "0000000000000000000000000000000000000000000000000000000000000001"
	goodPass = "correct-horse-battery-staple"
	baseEnv  = "# trackky\nTRACKKY_HOST=192.168.1.50\nAPI_TOKEN=" + oldToken + "\nGRAFANA_ADMIN_PASSWORD=oldgrafanapassword1\nHTTPS_PORT=443\nHTTP_PORT=80\nBIND_ADDR=0.0.0.0\n"
)

type clock struct{ t time.Time }

func (c *clock) Now() time.Time          { return c.t }
func (c *clock) advance(d time.Duration) { c.t = c.t.Add(d) }

// counterRand yields a fixed, distinguishable byte stream.
type counterRand struct{ n byte }

func (r *counterRand) Read(p []byte) (int, error) {
	for i := range p {
		r.n++
		p[i] = r.n
	}
	return len(p), nil
}

type failFS struct {
	osFS
	read  func(path string) error
	write func(path string) error
}

func (f failFS) ReadFile(p string) ([]byte, error) {
	if f.read != nil {
		if err := f.read(p); err != nil {
			return nil, err
		}
	}
	return f.osFS.ReadFile(p)
}

func (f failFS) WriteFileAtomic(p string, d []byte, m os.FileMode) error {
	if f.write != nil {
		if err := f.write(p); err != nil {
			return err
		}
	}
	return f.osFS.WriteFileAtomic(p, d, m)
}

type world struct {
	t     *testing.T
	dir   string
	a     *Agent
	fake  *runner.Fake
	clk   *clock
	logs  *bytes.Buffer
	seq   int
	caPEM string
}

func caPEM(t *testing.T) string {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tpl := &x509.Certificate{
		SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "test root"},
		NotBefore: time.Unix(0, 0), NotAfter: time.Unix(1<<32, 0), IsCA: true, BasicConstraintsValid: true,
		KeyUsage: x509.KeyUsageCertSign,
	}
	der, err := x509.CreateCertificate(rand.Reader, tpl, tpl, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	return string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}))
}

func newWorld(t *testing.T) *world {
	t.Helper()
	dir := t.TempDir()
	for name, content := range map[string]string{"docker-compose.yml": "name: trackky\n", ".env": baseEnv, "release.env": "TRACKKY_TAG=abc1234\nPREVIOUS_TAG=old0001\n"} {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(content), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	fake := &runner.Fake{}
	st, err := stack.Detect(fake, dir, "", "")
	if err != nil {
		t.Fatal(err)
	}
	w := &world{t: t, dir: dir, fake: fake, clk: &clock{t: time.Date(2026, 12, 20, 12, 0, 0, 0, time.UTC)}, logs: &bytes.Buffer{}, caPEM: caPEM(t)}
	fake.On("exec -T caddy cat", runner.Result{Stdout: w.caPEM})
	w.a = &Agent{Dir: dir, Stack: st, Clock: w.clk, Rand: &counterRand{}, Log: slog.New(slog.NewJSONHandler(w.logs, nil))}
	if err := w.a.Init(); err != nil {
		t.Fatal(err)
	}
	return w
}

func uuid(n int) string { return fmt.Sprintf("00000000-0000-4000-8000-%012d", n) }

// send writes a request file for action and processes the spool once.
func (w *world) send(action string, args any) Result {
	w.t.Helper()
	w.seq++
	id := uuid(w.seq)
	body := map[string]any{"id": id, "action": action}
	if args != nil {
		body["args"] = args
	}
	b, _ := json.Marshal(body)
	return w.sendRaw(id+".json", b)
}

func (w *world) sendRaw(name string, body []byte) Result {
	w.t.Helper()
	if err := os.WriteFile(filepath.Join(w.a.requests(), name), body, 0o600); err != nil {
		w.t.Fatal(err)
	}
	w.a.Tick(context.Background())
	if _, err := os.Lstat(filepath.Join(w.a.requests(), name)); err == nil {
		w.t.Errorf("request %s was not removed", name)
	}
	return w.result(strings.TrimSuffix(name, ".json"))
}

func (w *world) result(id string) Result {
	w.t.Helper()
	b, err := os.ReadFile(filepath.Join(w.a.results(), id+".json"))
	if err != nil {
		return Result{}
	}
	var r Result
	if err := json.Unmarshal(b, &r); err != nil {
		w.t.Fatalf("result is not JSON: %v", err)
	}
	return r
}

func (w *world) env() map[string]string {
	w.t.Helper()
	m, err := envfile.ParseFile(filepath.Join(w.dir, ".env"))
	if err != nil {
		w.t.Fatal(err)
	}
	return m
}

func (w *world) backups() []string {
	entries, _ := os.ReadDir(w.a.backupDir())
	var out []string
	for _, e := range entries {
		out = append(out, filepath.Join(w.a.backupDir(), e.Name()))
	}
	return out
}

func mode(t *testing.T, path string) os.FileMode {
	t.Helper()
	fi, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	return fi.Mode().Perm()
}

// noSecrets fails when any of secrets is in a result file, the logs or what docker was asked.
func (w *world) noSecrets(secrets ...string) {
	w.t.Helper()
	var all strings.Builder
	all.WriteString(w.logs.String())
	entries, _ := os.ReadDir(w.a.results())
	for _, e := range entries {
		b, _ := os.ReadFile(filepath.Join(w.a.results(), e.Name()))
		all.Write(b)
	}
	all.WriteString(strings.Join(w.fake.Lines(), "\n"))
	for _, s := range secrets {
		if strings.Contains(all.String(), s) {
			w.t.Errorf("a secret leaked into a result, a log or a command line")
		}
	}
}

func intp(n int) *int { return &n }
func strp(s string) *string {
	return &s
}

// ---- rejections

func TestRejectedRequests(t *testing.T) {
	long := `{"id":"` + uuid(1) + `","action":"status","args":{"x":"` + strings.Repeat("a", MaxRequestBytes) + `"}}`
	tests := []struct {
		name, file, body string
		wantCode         string
		wantResult       bool
	}{
		{"malformed json", uuid(1) + ".json", `{"id":`, "bad_request", true},
		{"not json at all", uuid(1) + ".json", `rm -rf /`, "bad_request", true},
		{"unknown field", uuid(1) + ".json", `{"id":"` + uuid(1) + `","action":"status","cmd":"id"}`, "bad_request", true},
		{"trailing data", uuid(1) + ".json", `{"id":"` + uuid(1) + `","action":"status"} {}`, "bad_request", true},
		{"id is not a uuid", uuid(1) + ".json", `{"id":"abc","action":"status"}`, "bad_request", true},
		{"id differs from the file name", uuid(1) + ".json", `{"id":"` + uuid(2) + `","action":"status"}`, "bad_request", true},
		{"unknown action", uuid(1) + ".json", `{"id":"` + uuid(1) + `","action":"shell"}`, "unknown_action", true},
		{"empty action", uuid(1) + ".json", `{"id":"` + uuid(1) + `","action":""}`, "unknown_action", true},
		{"oversized", uuid(1) + ".json", long, "too_large", true},
		{"upper case id", "AAAAAAAA-0000-4000-8000-000000000001.json", `{}`, "", false},
		{"odd file name", "odd name.json", `{}`, "", false},
		{"no extension", uuid(1), `{}`, "", false},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			w := newWorld(t)
			name := strings.ReplaceAll(tt.file, "/", "_")
			r := w.sendRaw(name, []byte(tt.body))
			if tt.wantResult {
				if r.Status != StatusRejected || r.Code != tt.wantCode {
					t.Errorf("result = %+v, want rejected %s", r, tt.wantCode)
				}
			} else if r.ID != "" {
				t.Errorf("unexpected result %+v", r)
			}
			if len(w.fake.Calls) != 0 {
				t.Errorf("docker was run: %v", w.fake.Lines())
			}
			if !strings.Contains(w.logs.String(), `"level":"WARN"`) {
				t.Errorf("no warning logged:\n%s", w.logs)
			}
			if string(w.env()["API_TOKEN"]) != oldToken || len(w.backups()) != 0 {
				t.Error(".env or backups changed")
			}
		})
	}
}

func TestSymlinkRequestIsRejected(t *testing.T) {
	w := newWorld(t)
	target := filepath.Join(w.dir, "elsewhere.json")
	if err := os.WriteFile(target, []byte(`{"id":"`+uuid(1)+`","action":"status"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(target, filepath.Join(w.a.requests(), uuid(1)+".json")); err != nil {
		t.Fatal(err)
	}
	w.a.Tick(context.Background())
	if r := w.result(uuid(1)); r.Status != StatusRejected || r.Code != "unreadable" {
		t.Errorf("result = %+v", r)
	}
	if len(w.fake.Calls) != 0 {
		t.Error("docker was run")
	}
}

func TestRequestsBeingWrittenAreLeftAlone(t *testing.T) {
	w := newWorld(t)
	for _, name := range []string{uuid(1) + ".json.tmp", ".partial"} {
		p := filepath.Join(w.a.requests(), name)
		if err := os.WriteFile(p, []byte(`{`), 0o600); err != nil {
			t.Fatal(err)
		}
		w.a.Tick(context.Background())
		if _, err := os.Stat(p); err != nil {
			t.Errorf("%s was touched: %v", name, err)
		}
	}
}

func TestReplayedRequestDoesNotRunAgainOrOverwrite(t *testing.T) {
	w := newWorld(t)
	first := w.send(ActRestart, RestartArgs{Service: "grafana"})
	if first.Status != StatusOK {
		t.Fatalf("first = %+v", first)
	}
	again := w.sendRaw(uuid(1)+".json", []byte(`{"id":"`+uuid(1)+`","action":"restart","args":{"service":"grafana"}}`))
	if again != first {
		t.Errorf("result changed on replay: %+v vs %+v", again, first)
	}
	if n := w.fake.Count("restart grafana"); n != 1 {
		t.Errorf("restart ran %d times", n)
	}
	if !strings.Contains(w.logs.String(), `"code":"replayed"`) {
		t.Error("replay not logged")
	}
}

func TestReplayIsRememberedAcrossRestartsAndLostResults(t *testing.T) {
	w := newWorld(t)
	w.send(ActRestart, RestartArgs{})
	if err := os.Remove(filepath.Join(w.a.results(), uuid(1)+".json")); err != nil {
		t.Fatal(err)
	}
	b := &Agent{Dir: w.dir, Stack: w.a.Stack, Clock: w.clk, Rand: &counterRand{}, Log: w.a.Log}
	if err := b.Init(); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(b.requests(), uuid(1)+".json"), []byte(`{"id":"`+uuid(1)+`","action":"restart"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	b.Tick(context.Background())
	if n := w.fake.Count(" restart"); n != 1 {
		t.Errorf("restart ran %d times", n)
	}
	if r := w.result(uuid(1)); r.Code != "replayed" || r.Status != StatusRejected {
		t.Errorf("result = %+v", r)
	}
}

func TestBadArgsAreRejectedPerAction(t *testing.T) {
	tests := []struct {
		name, action string
		args         any
	}{
		{"status with args", ActStatus, map[string]string{"x": "y"}},
		{"restart unknown field", ActRestart, map[string]string{"cmd": "id"}},
		{"restart unknown service", ActRestart, RestartArgs{Service: "caddy; id"}},
		{"restart service not in the list", ActRestart, RestartArgs{Service: "tools"}},
		{"token with args", ActRegenToken, map[string]string{"x": "y"}},
		{"grafana password too short", ActGrafanaPass, PasswordArgs{Password: "short"}},
		{"admin password too short", ActAdminPass, PasswordArgs{Password: "short"}},
		{"admin password with dollar", ActAdminPass, PasswordArgs{Password: "abcdefghijklmnop$"}},
		{"password with a space", ActGrafanaPass, PasswordArgs{Password: "abcdefgh ijklmnop"}},
		{"password with a newline", ActGrafanaPass, PasswordArgs{Password: "abcdefghijklmnop\nX=1"}},
		{"ports without fields", ActSetPorts, struct{}{}},
		{"port zero", ActSetPorts, PortsArgs{HTTPSPort: intp(0)}},
		{"port too big", ActSetPorts, PortsArgs{HTTPSPort: intp(65536)}},
		{"negative port", ActSetPorts, PortsArgs{HTTPPort: intp(-1)}},
		{"ports clash", ActSetPorts, PortsArgs{HTTPSPort: intp(80)}},
		{"ports clash both given", ActSetPorts, PortsArgs{HTTPSPort: intp(8443), HTTPPort: intp(8443)}},
		{"bind addr is a name", ActSetPorts, PortsArgs{BindAddr: strp("pi.local")}},
		{"host with a space", ActSetPorts, PortsArgs{Host: strp("a b")}},
		{"host with a newline", ActSetPorts, PortsArgs{Host: strp("a\nAPI_TOKEN=x")}},
		{"host with a port", ActSetPorts, PortsArgs{Host: strp("pi.local:8443")}},
		{"empty host", ActSetPorts, PortsArgs{Host: strp("")}},
		{"remote host with a slash", ActSetPorts, PortsArgs{RemoteHost: strp("a/b")}},
		{"confirm with args", ActConfirm, map[string]string{"x": "y"}},
		{"publish with args", ActPublishLink, map[string]string{"x": "y"}},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			w := newWorld(t)
			r := w.send(tt.action, tt.args)
			if r.Status != StatusError || (r.Code != "bad_args") {
				t.Errorf("result = %+v", r)
			}
			if len(w.fake.Calls) != 0 || len(w.backups()) != 0 {
				t.Errorf("something ran: %v, backups %v", w.fake.Lines(), w.backups())
			}
			if w.env()["API_TOKEN"] != oldToken {
				t.Error(".env changed")
			}
		})
	}
}

// ---- actions

func TestStatus(t *testing.T) {
	w := newWorld(t)
	w.fake.On("ps --all --format json", runner.Result{Stdout: `{"Service":"grafana","State":"running","Health":"","Status":"Up 2 hours","Image":"trackky-grafana:abc1234"}
{"Service":"caddy","State":"running","Health":"","Status":"Up 2 hours","Image":"caddy:2"}
{"Service":"trackky-server","State":"running","Health":"healthy","Status":"Up 2 hours (healthy)","Image":"trackky-server:abc1234"}
`})
	r := w.send(ActStatus, nil)
	if r.Status != StatusOK {
		t.Fatalf("result = %+v", r)
	}
	b, _ := json.Marshal(r.Data)
	var d statusData
	if err := json.Unmarshal(b, &d); err != nil {
		t.Fatal(err)
	}
	if len(d.Containers) != 3 || d.Containers[0].Service != "caddy" || d.Containers[1].Health != "" || d.Containers[2].Health != "healthy" {
		t.Errorf("containers = %+v", d.Containers)
	}
	if d.Release.Tag != "abc1234" || d.Release.Previous != "old0001" {
		t.Errorf("release = %+v", d.Release)
	}
	w.noSecrets(oldToken, "oldgrafanapassword1")
}

func TestStatusAcceptsAJSONArrayAndReportsFailures(t *testing.T) {
	w := newWorld(t)
	w.fake.On("ps --all", runner.Result{Stdout: `[{"Service":"caddy","State":"running"}]`}).Times = 1
	if r := w.send(ActStatus, nil); r.Status != StatusOK || r.Message != "1 containers" {
		t.Errorf("array: %+v", r)
	}
	w.fake.On("ps --all", runner.Result{Stdout: `not json`}).Times = 1
	if r := w.send(ActStatus, nil); r.Code != "docker_failed" {
		t.Errorf("garbage: %+v", r)
	}
	w.fake.Fail("ps --all", 1, "Cannot connect to the Docker daemon")
	r := w.send(ActStatus, nil)
	if r.Code != "docker_failed" || strings.Contains(r.Message, "Cannot connect") {
		t.Errorf("docker down: %+v", r)
	}
}

func TestRestart(t *testing.T) {
	tests := []struct {
		name, service, want string
	}{
		{"whole stack", "", "compose --env-file " + "%s/.env --env-file %s/release.env -f %s/docker-compose.yml restart"},
		{"one service", "caddy", "restart caddy"},
		{"admin page", "trackky-admin", "restart trackky-admin"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			w := newWorld(t)
			r := w.send(ActRestart, RestartArgs{Service: tt.service})
			if r.Status != StatusOK {
				t.Fatalf("result = %+v", r)
			}
			want := strings.ReplaceAll(tt.want, "%s", w.dir)
			if !w.fake.Has(want) {
				t.Errorf("no %q in %v", want, w.fake.Lines())
			}
			if w.env()["API_TOKEN"] != oldToken {
				t.Error("restart touched .env")
			}
		})
	}
}

func TestRestartFailure(t *testing.T) {
	w := newWorld(t)
	w.fake.Fail("restart", 1, "no such service")
	r := w.send(ActRestart, RestartArgs{Service: "grafana"})
	if r.Status != StatusError || r.Code != "docker_failed" {
		t.Errorf("result = %+v", r)
	}
}

func TestRegenerateTokenWritesBackupAppliesAndPublishes(t *testing.T) {
	w := newWorld(t)
	r := w.send(ActRegenToken, nil)
	if r.Status != StatusOK {
		t.Fatalf("result = %+v", r)
	}
	tok := w.env()["API_TOKEN"]
	if len(tok) != 64 || tok == oldToken {
		t.Fatalf("token = %q", tok)
	}
	bs := w.backups()
	if len(bs) != 1 || !strings.Contains(filepath.Base(bs[0]), "20261220T120000Z") || mode(t, bs[0]) != 0o600 {
		t.Fatalf("backups = %v", bs)
	}
	if b, _ := os.ReadFile(bs[0]); string(b) != baseEnv {
		t.Errorf("backup differs from the old .env:\n%s", b)
	}
	if mode(t, filepath.Join(w.dir, ".env")) != 0o600 {
		t.Error(".env is not mode 600")
	}
	if !w.fake.Has("up -d --remove-orphans") {
		t.Error("stack not recreated")
	}
	var lf LinkFile
	b, err := os.ReadFile(w.a.LinkPath())
	if err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(b, &lf); err != nil {
		t.Fatal(err)
	}
	if lf.Token != tok || lf.Host != "192.168.1.50" || lf.Port != 443 || !strings.HasPrefix(lf.Link, "trackky://setup?v=1&url=https%3A%2F%2F192.168.1.50&token="+tok) || len(strings.ReplaceAll(lf.CA, ":", "")) != 64 {
		t.Errorf("link file = %+v", lf)
	}
	if mode(t, w.a.LinkPath()) != 0o600 || mode(t, filepath.Dir(w.a.LinkPath())) != 0o700 {
		t.Error("link file or its directory is too open")
	}
	w.noSecrets(tok, oldToken)
}

func TestRegenerateTokenFailurePaths(t *testing.T) {
	t.Run("docker fails: old token restored", func(t *testing.T) {
		w := newWorld(t)
		w.fake.On("up -d", runner.Result{ExitCode: 1, Stderr: "boom"}).Times = 1
		r := w.send(ActRegenToken, nil)
		if r.Status != StatusError || r.Code != "docker_failed" {
			t.Fatalf("result = %+v", r)
		}
		if w.env()["API_TOKEN"] != oldToken {
			t.Error("token not restored")
		}
		if w.fake.Count("up -d") != 2 {
			t.Errorf("the stack was not brought back: %v", w.fake.Lines())
		}
		w.noSecrets(oldToken)
	})
	t.Run(".env missing", func(t *testing.T) {
		w := newWorld(t)
		_ = os.Remove(filepath.Join(w.dir, ".env"))
		r := w.send(ActRegenToken, nil)
		if r.Code != "env_missing" || len(w.fake.Calls) != 0 {
			t.Errorf("result = %+v, calls %v", r, w.fake.Lines())
		}
		if _, err := os.Stat(filepath.Join(w.dir, ".env")); err == nil {
			t.Error(".env was silently regenerated")
		}
	})
	t.Run(".env unreadable", func(t *testing.T) {
		w := newWorld(t)
		w.a.FS = failFS{read: func(p string) error {
			if strings.HasSuffix(p, ".env") {
				return os.ErrPermission
			}
			return nil
		}}
		r := w.send(ActRegenToken, nil)
		if r.Code != "env_unreadable" || len(w.fake.Calls) != 0 {
			t.Errorf("result = %+v", r)
		}
	})
	t.Run("disk full on the backup: nothing changes", func(t *testing.T) {
		w := newWorld(t)
		w.a.FS = failFS{write: func(p string) error {
			if strings.Contains(p, "env-backups") {
				return errors.New("no space left on device")
			}
			return nil
		}}
		r := w.send(ActRegenToken, nil)
		if r.Code != "backup_failed" || len(w.fake.Calls) != 0 || w.env()["API_TOKEN"] != oldToken {
			t.Errorf("result = %+v, calls %v", r, w.fake.Lines())
		}
	})
	t.Run("disk full on .env: unchanged", func(t *testing.T) {
		w := newWorld(t)
		w.a.FS = failFS{write: func(p string) error {
			if filepath.Base(p) == ".env" {
				return errors.New("no space left on device")
			}
			return nil
		}}
		r := w.send(ActRegenToken, nil)
		if r.Code != "env_write_failed" || len(w.fake.Calls) != 0 || w.env()["API_TOKEN"] != oldToken {
			t.Errorf("result = %+v", r)
		}
	})
	t.Run("link cannot be published: token still changed, said so", func(t *testing.T) {
		w := newWorld(t)
		w.fake.Rules = nil
		w.fake.Fail("exec -T caddy", 1, "not running")
		r := w.send(ActRegenToken, nil)
		if r.Status != StatusOK || !strings.Contains(r.Message, "could not be refreshed") || w.env()["API_TOKEN"] == oldToken {
			t.Errorf("result = %+v", r)
		}
	})
}

func TestSetGrafanaPassword(t *testing.T) {
	w := newWorld(t)
	r := w.send(ActGrafanaPass, PasswordArgs{Password: goodPass})
	if r.Status != StatusOK {
		t.Fatalf("result = %+v", r)
	}
	if w.env()["GRAFANA_ADMIN_PASSWORD"] != goodPass || len(w.backups()) != 1 || mode(t, filepath.Join(w.dir, ".env")) != 0o600 {
		t.Error(".env or backup wrong")
	}
	call, ok := w.fake.Find("exec -T grafana grafana cli admin reset-admin-password --password-from-stdin")
	if !ok {
		t.Fatalf("Grafana's database was not updated: %v", w.fake.Lines())
	}
	if call.Stdin != goodPass+"\n" {
		t.Error("the password did not go to Grafana on stdin")
	}
	w.noSecrets(goodPass, "oldgrafanapassword1")
}

func TestSetGrafanaPasswordFailureKeepsTheOldOne(t *testing.T) {
	w := newWorld(t)
	w.fake.Fail("reset-admin-password", 1, "grafana is not running")
	r := w.send(ActGrafanaPass, PasswordArgs{Password: goodPass})
	if r.Status != StatusError || r.Code != "grafana_failed" {
		t.Fatalf("result = %+v", r)
	}
	if w.env()["GRAFANA_ADMIN_PASSWORD"] != "oldgrafanapassword1" {
		t.Error(".env keeps the password Grafana never got")
	}
	w.noSecrets(goodPass)
}

func TestSetAdminPasswordStoresAHashNotThePassword(t *testing.T) {
	w := newWorld(t)
	r := w.send(ActAdminPass, PasswordArgs{Password: goodPass})
	if r.Status != StatusOK {
		t.Fatalf("result = %+v", r)
	}
	h := w.env()["ADMIN_PASSWORD_HASH"]
	if strings.ContainsAny(h, "$\"' #") || !strings.HasPrefix(h, "pbkdf2-sha256:") {
		t.Fatalf("hash = %q", h)
	}
	if okPw, err := VerifyPassword(h, goodPass); err != nil || !okPw {
		t.Errorf("hash does not verify: %v %v", okPw, err)
	}
	if okPw, _ := VerifyPassword(h, goodPass+"x"); okPw {
		t.Error("a wrong password verifies")
	}
	if b, _ := os.ReadFile(filepath.Join(w.dir, ".env")); strings.Contains(string(b), goodPass) {
		t.Error("plain password in .env")
	}
	if len(w.backups()) != 1 || !w.fake.Has("up -d --remove-orphans") {
		t.Error("no backup, or the services were not recreated")
	}
	w.noSecrets(goodPass)
}

func TestSetAdminPasswordDockerFailureRestores(t *testing.T) {
	w := newWorld(t)
	w.fake.On("up -d", runner.Result{ExitCode: 1}).Times = 1
	r := w.send(ActAdminPass, PasswordArgs{Password: goodPass})
	if r.Code != "docker_failed" {
		t.Fatalf("result = %+v", r)
	}
	if _, set := w.env()["ADMIN_PASSWORD_HASH"]; set {
		t.Error("hash kept")
	}
}

// ---- ports and hosts

func TestSetPortsAppliesAndWaitsForConfirmation(t *testing.T) {
	w := newWorld(t)
	r := w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443), HTTPPort: intp(8080), Host: strp("pi.example.net"), RemoteHost: strp("100.64.0.9"), BindAddr: strp("192.168.1.50")})
	if r.Status != StatusPendingChange {
		t.Fatalf("result = %+v", r)
	}
	m := w.env()
	want := map[string]string{"HTTPS_PORT": "8443", "HTTP_PORT": "8080", "TRACKKY_HOST": "pi.example.net", "TRACKKY_REMOTE_HOST": "100.64.0.9", "BIND_ADDR": "192.168.1.50", "TRACKKY_HTTPS_SUFFIX": ":8443"}
	for k, v := range want {
		if m[k] != v {
			t.Errorf("%s = %q, want %q", k, m[k], v)
		}
	}
	if m["API_TOKEN"] != oldToken {
		t.Error("token changed")
	}
	b, _ := json.Marshal(r.Data)
	if !strings.Contains(string(b), `"deadline":"2026-12-20T12:02:00Z"`) || !strings.Contains(string(b), `"seconds":120`) {
		t.Errorf("data = %s", b)
	}
	if len(w.backups()) != 1 || !w.fake.Has("up -d --remove-orphans") {
		t.Error("no backup or no restart")
	}
	var lf LinkFile
	lb, _ := os.ReadFile(w.a.LinkPath())
	_ = json.Unmarshal(lb, &lf)
	if lf.Port != 8443 || lf.Host != "pi.example.net" || lf.Remote != "100.64.0.9" {
		t.Errorf("link file not refreshed: %+v", lf)
	}
}

func TestSetPortsBackToDefaultClearsTheSuffix(t *testing.T) {
	w := newWorld(t)
	if err := os.WriteFile(filepath.Join(w.dir, ".env"), []byte(baseEnv+"TRACKKY_HTTPS_SUFFIX=:1337\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if r := w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(443)}); r.Status != StatusPendingChange {
		t.Fatalf("result = %+v", r)
	}
	if v, set := w.env()["TRACKKY_HTTPS_SUFFIX"]; !set || v != "" {
		t.Errorf("suffix = %q (set %v)", v, set)
	}
}

func TestSetPortsClashIsCheckedAgainstTheCurrentOtherPort(t *testing.T) {
	w := newWorld(t) // HTTP_PORT=80
	r := w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(80)})
	if r.Code != "bad_args" || !strings.Contains(r.Message, "differ") {
		t.Errorf("result = %+v", r)
	}
}

func TestPendingChangeRevertsAfterTwoMinutes(t *testing.T) {
	w := newWorld(t)
	r := w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443)})
	if r.Status != StatusPendingChange {
		t.Fatalf("result = %+v", r)
	}
	ups := w.fake.Count("up -d")
	w.clk.advance(119 * time.Second)
	w.a.Tick(context.Background())
	if w.env()["HTTPS_PORT"] != "8443" || w.fake.Count("up -d") != ups {
		t.Fatal("reverted too early")
	}
	w.clk.advance(time.Second)
	w.a.Tick(context.Background())
	if w.env()["HTTPS_PORT"] != "443" {
		t.Errorf("HTTPS_PORT = %q after the revert", w.env()["HTTPS_PORT"])
	}
	if b, _ := os.ReadFile(filepath.Join(w.dir, ".env")); string(b) != baseEnv {
		t.Errorf(".env is not the backup:\n%s", b)
	}
	if w.fake.Count("up -d") != ups+1 {
		t.Error("the stack was not restarted by the revert")
	}
	if got := w.result(uuid(1)); got.Status != StatusReverted {
		t.Errorf("result = %+v", got)
	}
	if _, err := os.Stat(w.a.pendingPath()); err == nil {
		t.Error("pending state not cleared")
	}
	if mode(t, filepath.Join(w.dir, ".env")) != 0o600 {
		t.Error(".env is not mode 600")
	}
	var lf LinkFile
	lb, _ := os.ReadFile(w.a.LinkPath())
	_ = json.Unmarshal(lb, &lf)
	if lf.Port != 443 {
		t.Errorf("link not republished after the revert: %+v", lf)
	}
	// Nothing more happens afterwards.
	n := len(w.fake.Calls)
	w.clk.advance(time.Hour)
	w.a.Tick(context.Background())
	if len(w.fake.Calls) != n {
		t.Error("reverted twice")
	}
}

func TestPendingChangeRevertsAcrossAHelperRestart(t *testing.T) {
	w := newWorld(t)
	w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443)})
	w.clk.advance(3 * time.Minute) // the helper was down meanwhile
	b := &Agent{Dir: w.dir, Stack: w.a.Stack, Clock: w.clk, Rand: &counterRand{}, Log: w.a.Log}
	if err := b.Init(); err != nil {
		t.Fatal(err)
	}
	b.Tick(context.Background())
	if w.env()["HTTPS_PORT"] != "443" || w.result(uuid(1)).Status != StatusReverted {
		t.Error("not reverted by the new helper process")
	}
}

func TestPendingChangeSurvivesARestartBeforeTheDeadline(t *testing.T) {
	w := newWorld(t)
	w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443)})
	w.clk.advance(30 * time.Second)
	b := &Agent{Dir: w.dir, Stack: w.a.Stack, Clock: w.clk, Rand: &counterRand{}, Log: w.a.Log}
	_ = b.Init()
	b.Tick(context.Background())
	if w.env()["HTTPS_PORT"] != "8443" {
		t.Fatal("reverted early")
	}
	w.clk.advance(91 * time.Second)
	b.Tick(context.Background())
	if w.env()["HTTPS_PORT"] != "443" {
		t.Error("not reverted at the original deadline")
	}
}

func TestConfirmKeepsTheChange(t *testing.T) {
	w := newWorld(t)
	w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443)})
	w.clk.advance(100 * time.Second)
	r := w.send(ActConfirm, nil)
	if r.Status != StatusOK {
		t.Fatalf("confirm = %+v", r)
	}
	if got := w.result(uuid(1)); got.Status != StatusConfirmed {
		t.Errorf("change result = %+v", got)
	}
	w.clk.advance(10 * time.Minute)
	w.a.Tick(context.Background())
	if w.env()["HTTPS_PORT"] != "8443" {
		t.Error("a confirmed change was reverted")
	}
}

func TestConfirmFailurePaths(t *testing.T) {
	t.Run("nothing pending", func(t *testing.T) {
		w := newWorld(t)
		if r := w.send(ActConfirm, nil); r.Code != "nothing_pending" {
			t.Errorf("result = %+v", r)
		}
	})
	t.Run("too late while the revert keeps failing", func(t *testing.T) {
		w := newWorld(t)
		w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443)})
		w.fake.Fail("up -d", 1, "boom")
		w.clk.advance(3 * time.Minute)
		w.a.Tick(context.Background())
		if r := w.send(ActConfirm, nil); r.Code != "expired" {
			t.Errorf("result = %+v", r)
		}
	})
}

func TestOtherChangesWaitWhileAChangeIsPending(t *testing.T) {
	w := newWorld(t)
	w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443)})
	calls := len(w.fake.Calls)
	for _, tc := range []struct {
		action string
		args   any
	}{
		{ActSetPorts, PortsArgs{HTTPPort: intp(8081)}},
		{ActRegenToken, nil},
		{ActGrafanaPass, PasswordArgs{Password: goodPass}},
		{ActAdminPass, PasswordArgs{Password: goodPass}},
	} {
		if r := w.send(tc.action, tc.args); r.Code != "change_pending" {
			t.Errorf("%s: result = %+v", tc.action, r)
		}
	}
	if len(w.fake.Calls) != calls || w.env()["API_TOKEN"] != oldToken {
		t.Error("something changed while a change was pending")
	}
	if r := w.send(ActStatus, nil); r.Status != StatusOK {
		t.Errorf("status = %+v", r)
	}
}

func TestSetPortsFailurePaths(t *testing.T) {
	t.Run("docker fails: restored, nothing pending", func(t *testing.T) {
		w := newWorld(t)
		w.fake.On("up -d", runner.Result{ExitCode: 1}).Times = 1
		r := w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443)})
		if r.Code != "docker_failed" || w.env()["HTTPS_PORT"] != "443" {
			t.Errorf("result = %+v", r)
		}
		if _, err := os.Stat(w.a.pendingPath()); err == nil {
			t.Error("pending state left behind")
		}
	})
	t.Run("pending state cannot be saved: restored", func(t *testing.T) {
		w := newWorld(t)
		w.a.FS = failFS{write: func(p string) error {
			if strings.HasSuffix(p, "pending.json") {
				return errors.New("no space left on device")
			}
			return nil
		}}
		r := w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443)})
		if r.Code != "state_failed" || w.env()["HTTPS_PORT"] != "443" {
			t.Errorf("result = %+v", r)
		}
	})
	t.Run(".env missing", func(t *testing.T) {
		w := newWorld(t)
		_ = os.Remove(filepath.Join(w.dir, ".env"))
		if r := w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443)}); r.Code != "env_missing" {
			t.Errorf("result = %+v", r)
		}
	})
}

func TestRevertFailurePathsAreRetried(t *testing.T) {
	t.Run("restart fails during the revert, then works", func(t *testing.T) {
		w := newWorld(t)
		w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443)})
		w.clk.advance(2 * time.Minute)
		w.fake.On("up -d", runner.Result{ExitCode: 1, Stderr: "boom"}).Times = 2
		w.a.Tick(context.Background())
		if got := w.result(uuid(1)); got.Status != StatusRevertFailed {
			t.Fatalf("result = %+v", got)
		}
		if w.env()["HTTPS_PORT"] != "443" {
			t.Error(".env must already be restored")
		}
		calls := len(w.fake.Calls)
		w.clk.advance(10 * time.Second) // retry waits 30 s
		w.a.Tick(context.Background())
		if len(w.fake.Calls) != calls {
			t.Error("retried too soon")
		}
		w.clk.advance(21 * time.Second)
		w.a.Tick(context.Background()) // fails again (second of two)
		w.clk.advance(31 * time.Second)
		w.a.Tick(context.Background()) // works
		if got := w.result(uuid(1)); got.Status != StatusReverted {
			t.Errorf("result = %+v", got)
		}
		if _, err := os.Stat(w.a.pendingPath()); err == nil {
			t.Error("pending state not cleared")
		}
	})
	t.Run("backup unreadable during the revert", func(t *testing.T) {
		w := newWorld(t)
		w.send(ActSetPorts, PortsArgs{HTTPSPort: intp(8443)})
		w.clk.advance(2 * time.Minute)
		w.a.FS = failFS{read: func(p string) error {
			if strings.Contains(p, "env-backups") {
				return os.ErrPermission
			}
			return nil
		}}
		ups := w.fake.Count("up -d")
		w.a.Tick(context.Background())
		if got := w.result(uuid(1)); got.Status != StatusRevertFailed {
			t.Errorf("result = %+v", got)
		}
		if w.fake.Count("up -d") != ups || w.env()["HTTPS_PORT"] != "8443" {
			t.Error("the stack was restarted on a half-restored .env")
		}
		w.a.FS = nil
		w.clk.advance(time.Minute)
		w.a.Tick(context.Background())
		if w.result(uuid(1)).Status != StatusReverted || w.env()["HTTPS_PORT"] != "443" {
			t.Error("not reverted once the backup is readable again")
		}
	})
}

// ---- setup link

func TestPublishSetupLink(t *testing.T) {
	w := newWorld(t)
	if r := w.send(ActPublishLink, nil); r.Status != StatusOK {
		t.Fatalf("result = %+v", r)
	}
	var lf LinkFile
	b, _ := os.ReadFile(w.a.LinkPath())
	if err := json.Unmarshal(b, &lf); err != nil {
		t.Fatal(err)
	}
	if lf.Token != oldToken || lf.Version != 1 || lf.GeneratedAt != "2026-12-20T12:00:00Z" || !strings.Contains(lf.Link, "&ca=") {
		t.Errorf("link file = %+v", lf)
	}
	w.noSecrets(oldToken)
}

func TestPublishSetupLinkFailures(t *testing.T) {
	t.Run("caddy not running", func(t *testing.T) {
		w := newWorld(t)
		w.fake.Rules = nil
		w.fake.Fail("exec -T caddy", 1, "service is not running")
		if r := w.send(ActPublishLink, nil); r.Code != "publish_failed" {
			t.Errorf("result = %+v", r)
		}
	})
	t.Run("not a certificate", func(t *testing.T) {
		w := newWorld(t)
		w.fake.Rules = nil
		w.fake.On("exec -T caddy", runner.Result{Stdout: "hello"})
		if r := w.send(ActPublishLink, nil); r.Code != "publish_failed" {
			t.Errorf("result = %+v", r)
		}
	})
	t.Run("token is not hex", func(t *testing.T) {
		w := newWorld(t)
		_ = os.WriteFile(filepath.Join(w.dir, ".env"), []byte(strings.Replace(baseEnv, oldToken, "short", 1)), 0o600)
		if r := w.send(ActPublishLink, nil); r.Code != "publish_failed" {
			t.Errorf("result = %+v", r)
		}
		if _, err := os.Stat(w.a.LinkPath()); err == nil {
			t.Error("link file written")
		}
	})
	t.Run("cannot write", func(t *testing.T) {
		w := newWorld(t)
		w.a.FS = failFS{write: func(p string) error {
			if strings.HasSuffix(p, "setup-link.json") {
				return errors.New("no space left on device")
			}
			return nil
		}}
		if r := w.send(ActPublishLink, nil); r.Code != "publish_failed" {
			t.Errorf("result = %+v", r)
		}
	})
}

// ---- files, loop, bookkeeping

func TestSpoolPermissions(t *testing.T) {
	w := newWorld(t)
	w.send(ActRegenToken, nil)
	for _, d := range []string{w.a.spool(), w.a.requests(), w.a.results(), w.a.linkDir(), w.a.stateDir(), w.a.backupDir()} {
		if m := mode(t, d); m != 0o700 {
			t.Errorf("%s is %o, want 700", d, m)
		}
	}
	for _, f := range []string{filepath.Join(w.a.results(), uuid(1)+".json"), filepath.Join(w.a.stateDir(), "seen.log"), w.a.LinkPath()} {
		if m := mode(t, f); m != 0o600 {
			t.Errorf("%s is %o, want 600", f, m)
		}
	}
}

func TestOldBackupsArePruned(t *testing.T) {
	w := newWorld(t)
	for i := 0; i < keepBackups+5; i++ {
		w.clk.advance(time.Second)
		if r := w.send(ActGrafanaPass, PasswordArgs{Password: fmt.Sprintf("%s-%02d", goodPass, i)}); r.Status != StatusOK {
			t.Fatalf("%d: %+v", i, r)
		}
	}
	if n := len(w.backups()); n != keepBackups {
		t.Errorf("%d backups kept, want %d", n, keepBackups)
	}
}

func TestBackupsInTheSameSecondDoNotClash(t *testing.T) {
	w := newWorld(t)
	w.send(ActGrafanaPass, PasswordArgs{Password: goodPass + "1"})
	w.send(ActGrafanaPass, PasswordArgs{Password: goodPass + "2"})
	if len(w.backups()) != 2 {
		t.Errorf("backups = %v", w.backups())
	}
}

func TestRunPollsUntilCancelled(t *testing.T) {
	w := newWorld(t)
	ctx, cancel := context.WithCancel(context.Background())
	ticks := 0
	sleep := func(_ context.Context, d time.Duration) {
		if d != PollInterval {
			t.Errorf("sleep %v", d)
		}
		ticks++
		if ticks == 1 {
			id := uuid(7)
			_ = os.WriteFile(filepath.Join(w.a.requests(), id+".json"), []byte(`{"id":"`+id+`","action":"restart"}`), 0o600)
		}
		if ticks == 3 {
			cancel()
		}
	}
	if err := w.a.Run(ctx, sleep); err != nil {
		t.Fatal(err)
	}
	if r := w.result(uuid(7)); r.Status != StatusOK {
		t.Errorf("result = %+v", r)
	}
}

func TestRunStopsWhenTheSpoolCannotBePrepared(t *testing.T) {
	w := newWorld(t)
	if err := os.RemoveAll(w.a.spool()); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(w.a.spool(), []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := w.a.Run(context.Background(), func(context.Context, time.Duration) {}); err == nil {
		t.Error("Run succeeded without a spool")
	}
}

func TestSeenLedgerIsTrimmed(t *testing.T) {
	w := newWorld(t)
	for i := 1; i <= maxSeen+2; i++ {
		w.a.markSeen(uuid(i))
	}
	if len(w.a.seen) > maxSeen/2+3 || !w.a.seen[uuid(maxSeen+2)] {
		t.Errorf("seen has %d entries", len(w.a.seen))
	}
	b := &Agent{Dir: w.dir}
	if err := b.Init(); err != nil || !b.seen[uuid(maxSeen+2)] {
		t.Errorf("trimmed ledger not reloaded: %v", err)
	}
}

func TestOnlyFixedActionsExist(t *testing.T) {
	want := []string{ActStatus, ActRestart, ActRegenToken, ActGrafanaPass, ActAdminPass, ActSetPorts, ActConfirm, ActPublishLink}
	for _, a := range want {
		if knownAction(a) != a {
			t.Errorf("%s unknown", a)
		}
	}
	for _, a := range []string{"", "exec", "shell", "Status", "restart ", "docker"} {
		if knownAction(a) != "" {
			t.Errorf("%q is an action", a)
		}
	}
}
