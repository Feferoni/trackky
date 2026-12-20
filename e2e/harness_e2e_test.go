//go:build e2e

package e2e

import (
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
)

const (
	tokenWrong = "wrong-token-wrong-token-wrong-token-0000"
	deviceA    = "5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70"
)

// ---- processes

type cmdSpec struct {
	Name  string
	Args  []string
	Dir   string
	Env   []string // extra KEY=VALUE
	Stdin string
}

var (
	secretsMu sync.Mutex
	secrets   []string
)

func addSecrets(s ...string) {
	secretsMu.Lock()
	defer secretsMu.Unlock()
	for _, v := range s {
		if v != "" {
			secrets = append(secrets, v)
		}
	}
}

// redact removes every generated secret from text that may be shown.
func redact(s string) string {
	secretsMu.Lock()
	defer secretsMu.Unlock()
	for _, v := range secrets {
		s = strings.ReplaceAll(s, v, "***")
	}
	return s
}

// runCmd runs a command and returns its combined output (redacted). ctx must carry a deadline.
func runCmd(ctx context.Context, c cmdSpec) (string, error) {
	cmd := exec.CommandContext(ctx, c.Name, c.Args...)
	cmd.Dir = c.Dir
	cmd.Env = append(os.Environ(), c.Env...)
	if c.Stdin != "" {
		cmd.Stdin = strings.NewReader(c.Stdin)
	}
	cmd.WaitDelay = 10 * time.Second
	var buf bytes.Buffer
	cmd.Stdout, cmd.Stderr = &buf, &buf
	err := cmd.Run()
	out := redact(buf.String())
	if err != nil {
		if ctx.Err() != nil {
			err = fmt.Errorf("%w (%v)", err, ctx.Err())
		}
		return out, err
	}
	return out, nil
}

func tail(s string, n int) string {
	lines := strings.Split(strings.TrimRight(s, "\n"), "\n")
	if len(lines) > n {
		lines = lines[len(lines)-n:]
	}
	return strings.Join(lines, "\n")
}

func findRepo() (string, error) {
	dir, err := os.Getwd()
	if err != nil {
		return "", err
	}
	for {
		if _, err := os.Stat(filepath.Join(dir, "deploy", "docker-compose.yml")); err == nil {
			return dir, nil
		}
		parent := filepath.Dir(dir)
		if parent == dir {
			return "", errors.New("repository root (deploy/docker-compose.yml) not found")
		}
		dir = parent
	}
}

// ---- env files

// genEnv creates an env file with `trk env gen` (mode 0600), then applies overrides in place.
// It returns the generated secrets by name and registers them for redaction.
func genEnv(path string, overrides map[string]string) (map[string]string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	out, err := runCmd(ctx, cmdSpec{Name: trkBin, Args: []string{"env", "gen", "--out", path, "--host", "127.0.0.1"}})
	if err != nil {
		return nil, fmt.Errorf("trk env gen: %w\n%s", err, out)
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	vals := map[string]string{}
	var lines []string
	for _, l := range strings.Split(string(raw), "\n") {
		if k, v, ok := strings.Cut(l, "="); ok && !strings.HasPrefix(l, "#") {
			if o, has := overrides[k]; has {
				v = o
				l = k + "=" + o
			}
			vals[k] = v
		}
		lines = append(lines, l)
	}
	for k, v := range overrides {
		if _, ok := vals[k]; !ok {
			lines = append(lines, k+"="+v)
			vals[k] = v
		}
	}
	if err := os.WriteFile(path, []byte(strings.Join(lines, "\n")), 0o600); err != nil {
		return nil, err
	}
	addSecrets(vals["API_TOKEN"], vals["GRAFANA_ADMIN_PASSWORD"])
	return vals, nil
}

var (
	portMu    sync.Mutex
	portsUsed = map[int]bool{}
)

// freePort returns a free high port on 127.0.0.1 that no other test of this run has taken.
func freePort(t *testing.T) int {
	t.Helper()
	portMu.Lock()
	defer portMu.Unlock()
	for i := 0; i < 50; i++ {
		l, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatalf("finding a free port: %v", err)
		}
		p := l.Addr().(*net.TCPAddr).Port
		_ = l.Close()
		if p >= 20000 && !portsUsed[p] {
			portsUsed[p] = true
			return p
		}
	}
	t.Fatal("no free port found")
	return 0
}

// ---- stack

type stack struct {
	t         *testing.T
	project   string
	dir       string
	envFile   string
	token     string
	gpass     string
	httpsPort int
	httpPort  int
	base      string // https://127.0.0.1:<port>
	spool     string // the admin page's spool (requests, results, link); no helper runs in the tests
	started   bool
}

var composeFile = func() string { return filepath.Join(repoDir, "deploy", "docker-compose.yml") }

// newStack prepares an isolated project (own name, env file, ports) and registers its teardown.
// Nothing is started yet.
func newStack(t *testing.T, name string) *stack { return newStackEnv(t, name, nil) }

// newStackEnv is newStack with extra .env overrides (e.g. TRACKKY_REMOTE_HOST).
func newStackEnv(t *testing.T, name string, extra map[string]string) *stack {
	t.Helper()
	s := &stack{t: t, httpsPort: freePort(t), httpPort: freePort(t)}
	s.project = fmt.Sprintf("trackky-e2e-%s-%d", name, os.Getpid())
	s.dir = filepath.Join(tmpRoot, name)
	if err := os.MkdirAll(s.dir, 0o700); err != nil {
		t.Fatal(err)
	}
	s.envFile = filepath.Join(s.dir, "stack.env")
	// The admin page's spool is per stack, and the container runs as the test's own uid so it can
	// use the 0700 folders (as it does on the Pi, as the helper's uid).
	s.spool = filepath.Join(s.dir, "admin-spool")
	for _, d := range []string{"requests", "results", "link"} {
		if err := os.MkdirAll(filepath.Join(s.spool, d), 0o700); err != nil {
			t.Fatal(err)
		}
	}
	over := map[string]string{
		"ADMIN_SPOOL_DIR":      s.spool,
		"TRACKKY_ADMIN_UID":    strconv.Itoa(os.Getuid()),
		"TRACKKY_ADMIN_GID":    strconv.Itoa(os.Getgid()),
		"LOG_LEVEL":            "debug",
		"VERSION":              "e2e",
		"COMMIT":               "e2e",
		"HTTPS_PORT":           strconv.Itoa(s.httpsPort),
		"HTTP_PORT":            strconv.Itoa(s.httpPort),
		"BIND_ADDR":            "127.0.0.1",
		"TRACKKY_HTTPS_SUFFIX": ":" + strconv.Itoa(s.httpsPort),
		"TRACKKY_TAG":          imageTag,
	}
	for k, v := range extra {
		over[k] = v
	}
	vals, err := genEnv(s.envFile, over)
	if err != nil {
		t.Fatal(err)
	}
	s.token, s.gpass = vals["API_TOKEN"], vals["GRAFANA_ADMIN_PASSWORD"]
	s.base = "https://127.0.0.1:" + strconv.Itoa(s.httpsPort)
	registerProject(s.project, s.args("--profile", "tools", "down", "-v", "--remove-orphans"))
	t.Cleanup(func() {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
		defer cancel()
		if out, err := runCmd(ctx, cmdSpec{Name: "docker", Args: s.args("--profile", "tools", "down", "-v", "--remove-orphans")}); err != nil {
			t.Errorf("cleanup (down -v) of %s failed: %v\n%s", s.project, err, tail(out, 15))
		}
		unregisterProject(s.project)
	})
	return s
}

// args is the docker argument list for a compose command in this project.
func (s *stack) args(extra ...string) []string {
	a := []string{"compose", "-p", s.project, "--env-file", s.envFile, "-f", composeFile()}
	return append(a, extra...)
}

// dc runs a compose command with a deadline and returns its (redacted) output.
func (s *stack) dc(timeout time.Duration, extra ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	return runCmd(ctx, cmdSpec{Name: "docker", Args: s.args(extra...)})
}

// mustDC is dc that fails the test on error.
func (s *stack) mustDC(timeout time.Duration, extra ...string) string {
	s.t.Helper()
	out, err := s.dc(timeout, extra...)
	if err != nil {
		s.t.Fatalf("docker compose %s: %v\n%s", strings.Join(extra, " "), err, tail(out, 25))
	}
	return out
}

// up starts the stack (images are built once by TestMain).
func (s *stack) up() {
	s.t.Helper()
	s.started = true
	s.mustDC(5*time.Minute, "up", "-d")
}

// logs returns the last lines of the given services' logs (secrets redacted).
func (s *stack) logs(services ...string) string {
	out, _ := s.dc(30*time.Second, append([]string{"logs", "--no-color", "--tail", "25"}, services...)...)
	return out
}

// dumpLogs prints service logs into the test log; call it when a check fails.
func (s *stack) dumpLogs(services ...string) {
	s.t.Helper()
	s.t.Logf("logs of %s:\n%s", strings.Join(services, ", "), s.logs(services...))
}

// cid returns the container ID of a service.
func (s *stack) cid(service string) string {
	s.t.Helper()
	out := s.mustDC(30*time.Second, "ps", "-q", service)
	id := strings.TrimSpace(out)
	if id == "" {
		s.t.Fatalf("%s has no container", service)
	}
	return id
}

// tools runs a shell snippet in the one-shot tools service (data at /data, backups at /backups).
func (s *stack) tools(script string) string {
	s.t.Helper()
	return s.mustDC(time.Minute, "run", "--rm", "--no-deps", "-T", "tools", script)
}

// trk runs the trk binary against this project with the given extra environment.
func (s *stack) trk(stdin string, env []string, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Minute)
	defer cancel()
	full := append([]string{args[0], "--dir", repoDir, "--env-file", s.envFile, "--project", s.project}, args[1:]...)
	return runCmd(ctx, cmdSpec{Name: trkBin, Args: full, Env: env, Stdin: stdin})
}

// ---- polling with a deadline

// eventually calls fn until it returns nil or the deadline passes; it returns the last error.
func eventually(timeout time.Duration, fn func() error) error {
	deadline := time.Now().Add(timeout)
	var err error
	for {
		if err = fn(); err == nil {
			return nil
		}
		if time.Now().After(deadline) {
			return err
		}
		time.Sleep(time.Second)
	}
}

// ---- HTTP

var httpClient = &http.Client{
	Timeout: 10 * time.Second,
	Transport: &http.Transport{
		// Caddy's internal CA is not trusted here; the tests talk to their own throwaway stack.
		TLSClientConfig:   &tls.Config{InsecureSkipVerify: true}, //nolint:gosec
		DisableKeepAlives: true,
	},
	CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
}

type httpResp struct {
	Code   int
	Header http.Header
	Body   []byte
}

func (r httpResp) String() string {
	return fmt.Sprintf("HTTP %d %s", r.Code, redact(truncate(string(r.Body), 400)))
}

func truncate(s string, n int) string {
	if len(s) > n {
		return s[:n] + "..."
	}
	return s
}

func doReq(method, url string, body []byte, header map[string]string, user, pass string) (httpResp, error) {
	var rd io.Reader
	if body != nil {
		rd = bytes.NewReader(body)
	}
	req, err := http.NewRequest(method, url, rd)
	if err != nil {
		return httpResp{}, err
	}
	for k, v := range header {
		req.Header.Set(k, v)
	}
	if user != "" {
		req.SetBasicAuth(user, pass)
	}
	resp, err := httpClient.Do(req)
	if err != nil {
		return httpResp{}, err
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	return httpResp{Code: resp.StatusCode, Header: resp.Header, Body: b}, err
}

func (s *stack) get(path string) (httpResp, error) {
	return doReq("GET", s.base+path, nil, nil, "", "")
}

// waitStatus polls a path until it answers with want.
func (s *stack) waitStatus(path string, want int, timeout time.Duration) error {
	return eventually(timeout, func() error {
		r, err := s.get(path)
		if err != nil {
			return err
		}
		if r.Code != want {
			return fmt.Errorf("%s: %s", path, r)
		}
		return nil
	})
}

// sync posts a sync request. An empty token means the stack's real one.
func (s *stack) sync(body []byte, token string, requestID string) (httpResp, error) {
	if token == "" {
		token = s.token
	}
	h := map[string]string{"Content-Type": "application/json", "Authorization": "Bearer " + token, "X-Client-Version": "e2e"}
	if requestID != "" {
		h["X-Request-ID"] = requestID
	}
	return doReq("POST", s.base+"/api/sync", body, h, "", "")
}

type counts struct {
	Trackers int `json:"trackers"`
	Events   int `json:"events"`
	SyncLog  int `json:"sync_log"`
}

type health struct {
	Status string `json:"status"`
	DBOK   bool   `json:"db_ok"`
	Counts counts `json:"counts"`
}

func (s *stack) health() (health, error) {
	r, err := s.get("/api/health")
	if err != nil {
		return health{}, err
	}
	if r.Code != 200 {
		return health{}, fmt.Errorf("%s", r)
	}
	var h health
	if err := json.Unmarshal(r.Body, &h); err != nil {
		return health{}, fmt.Errorf("health body: %w", err)
	}
	return h, nil
}

func (s *stack) waitHealth(timeout time.Duration) error {
	return eventually(timeout, func() error { _, err := s.health(); return err })
}

func readContract(t *testing.T, name string) []byte {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(repoDir, "contract", name))
	if err != nil {
		t.Fatal(err)
	}
	return b
}

// ---- docker inspect

type inspected struct {
	State struct {
		Health struct{ Status string }
	}
	HostConfig struct {
		ReadonlyRootfs bool
		SecurityOpt    []string
		CapDrop        []string
		CapAdd         []string
		PortBindings   map[string]any
	}
	Mounts []struct {
		Source      string
		Destination string
		RW          bool
	}
}

func (s *stack) inspect(service string) (inspected, error) {
	out, err := runCmdTimeout(time.Minute, cmdSpec{Name: "docker", Args: []string{"inspect", s.cid(service)}})
	if err != nil {
		return inspected{}, fmt.Errorf("docker inspect: %w\n%s", err, out)
	}
	var v []inspected
	if err := json.Unmarshal([]byte(out), &v); err != nil || len(v) != 1 {
		return inspected{}, fmt.Errorf("docker inspect output: %v", err)
	}
	return v[0], nil
}

func runCmdTimeout(d time.Duration, c cmdSpec) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), d)
	defer cancel()
	return runCmd(ctx, c)
}

// certFingerprint returns the SHA-256 fingerprint ("AB:CD:...") of the first certificate in pemData.
func certFingerprint(pemData string) (string, error) {
	block, _ := pem.Decode([]byte(pemData))
	if block == nil {
		return "", errors.New("no PEM certificate in the output")
	}
	cert, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		return "", err
	}
	sum := sha256.Sum256(cert.Raw)
	parts := make([]string, len(sum))
	for i, b := range sum {
		parts[i] = fmt.Sprintf("%02X", b)
	}
	return strings.Join(parts, ":"), nil
}

// rawGet sends GET with the path exactly as given (no cleaning of "..", no re-encoding), so the
// traversal checks reach Caddy as written.
func rawGet(httpsPort int, path string) (httpResp, error) {
	conn, err := tls.DialWithDialer(&net.Dialer{Timeout: 10 * time.Second}, "tcp", "127.0.0.1:"+strconv.Itoa(httpsPort),
		&tls.Config{InsecureSkipVerify: true}) //nolint:gosec // own throwaway stack
	if err != nil {
		return httpResp{}, err
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(10 * time.Second))
	if _, err := fmt.Fprintf(conn, "GET %s HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n", path); err != nil {
		return httpResp{}, err
	}
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil {
		return httpResp{}, err
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	return httpResp{Code: resp.StatusCode, Header: resp.Header, Body: b}, err
}

// runCmdRaw runs docker with the given arguments and returns the output without redaction, for
// tests that check that a secret is NOT in it.
func runCmdRaw(d time.Duration, args []string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), d)
	defer cancel()
	cmd := exec.CommandContext(ctx, "docker", args...)
	var buf bytes.Buffer
	cmd.Stdout, cmd.Stderr = &buf, &buf
	err := cmd.Run()
	return buf.String(), err
}
