package main

import (
	"bytes"
	"context"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/store"
)

const token = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

func lookup(m map[string]string) func(string) (string, bool) {
	return func(k string) (string, bool) { v, ok := m[k]; return v, ok }
}

func TestRunRejectsBadConfig(t *testing.T) {
	tests := []struct {
		name string
		env  map[string]string
		want string
	}{
		{"missing token", map[string]string{}, "API_TOKEN is required"},
		{"short token", map[string]string{"API_TOKEN": "tooshort"}, "too short"},
		{"bad log level", map[string]string{"API_TOKEN": token, "LOG_LEVEL": "loud"}, "LOG_LEVEL"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			var out, errOut bytes.Buffer
			code := run(context.Background(), lookup(tc.env), &out, &errOut, nil)
			if code != 2 {
				t.Fatalf("exit code %d, want 2", code)
			}
			if !strings.Contains(errOut.String(), tc.want) {
				t.Fatalf("stderr = %q, want containing %q", errOut.String(), tc.want)
			}
			if strings.Contains(errOut.String()+out.String(), token) {
				t.Fatal("token leaked")
			}
		})
	}
}

func TestRunFailsOnUnopenableDB(t *testing.T) {
	var out, errOut bytes.Buffer
	env := map[string]string{"API_TOKEN": token, "DB_PATH": filepath.Join(t.TempDir(), "missing", "dir", "x.db")}
	if code := run(context.Background(), lookup(env), &out, &errOut, nil); code != 1 {
		t.Fatalf("exit code %d, want 1", code)
	}
	if !strings.Contains(errOut.String(), "cannot open database") {
		t.Fatalf("stderr = %q", errOut.String())
	}
}

func TestRunServesAndLogsStartup(t *testing.T) {
	var out, errOut bytes.Buffer
	env := map[string]string{"API_TOKEN": token, "LISTEN_ADDR": "127.0.0.1:0", "DB_PATH": filepath.Join(t.TempDir(), "t.db")}
	ctx, cancel := context.WithCancel(context.Background())
	ready := make(chan string, 1)
	done := make(chan int, 1)
	go func() { done <- run(ctx, lookup(env), &syncWriter{w: &out}, &errOut, ready) }()

	var addr string
	select {
	case addr = <-ready:
	case code := <-done:
		t.Fatalf("server exited early with %d: %s", code, errOut.String())
	case <-time.After(10 * time.Second):
		t.Fatal("server did not start")
	}
	resp, err := http.Get("http://" + addr + "/api/health")
	if err != nil {
		t.Fatal(err)
	}
	var h map[string]any
	if err := json.NewDecoder(resp.Body).Decode(&h); err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != 200 || h["status"] != "ok" || h["db_ok"] != true {
		t.Fatalf("health: %d %v", resp.StatusCode, h)
	}
	cancel()
	select {
	case code := <-done:
		if code != 0 {
			t.Fatalf("exit code %d: %s", code, errOut.String())
		}
	case <-time.After(15 * time.Second):
		t.Fatal("server did not stop")
	}

	logs := out.String()
	if strings.Contains(logs, token) {
		t.Fatal("token leaked in startup log")
	}
	var start map[string]any
	for _, line := range strings.Split(strings.TrimSpace(logs), "\n") {
		var m map[string]any
		if err := json.Unmarshal([]byte(line), &m); err != nil {
			t.Fatalf("non-JSON log line %q", line)
		}
		if m["msg"] == "starting" {
			start = m
		}
	}
	if start == nil {
		t.Fatalf("no starting line in %s", logs)
	}
	for _, k := range []string{"version", "commit", "config", "db_path", "migrations_applied", "schema_version"} {
		if _, ok := start[k]; !ok {
			t.Errorf("startup log lacks %q: %v", k, start)
		}
	}
	if cfg, _ := start["config"].(map[string]any); cfg["api_token"] != "****(64 chars)" {
		t.Errorf("config not masked: %v", start["config"])
	}
}

// syncWriter makes a bytes.Buffer safe for the server goroutine and the test to share.
type syncWriter struct {
	mu sync.Mutex
	w  *bytes.Buffer
}

func (s *syncWriter) Write(p []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.w.Write(p)
}

func TestHealthcheck(t *testing.T) {
	status := http.StatusOK
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/api/health" {
			w.WriteHeader(http.StatusNotFound)
			return
		}
		w.WriteHeader(status)
	}))
	defer srv.Close()
	_, port, _ := net.SplitHostPort(strings.TrimPrefix(srv.URL, "http://"))
	// A port nothing listens on: bind then close.
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	_, closedPort, _ := net.SplitHostPort(l.Addr().String())
	_ = l.Close()

	tests := []struct {
		name   string
		listen string
		status int
		want   int
		errSub string
	}{
		{"healthy", ":" + port, 200, 0, ""},
		{"healthy with host", "0.0.0.0:" + port, 200, 0, ""},
		{"degraded", ":" + port, 503, 1, "status 503"},
		{"nothing listening", ":" + closedPort, 200, 1, "healthcheck:"},
		{"malformed addr", "nonsense", 200, 2, "bad LISTEN_ADDR"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			status = tc.status
			var errOut bytes.Buffer
			env := lookup(map[string]string{"LISTEN_ADDR": tc.listen})
			if got := healthcheck(env, &errOut, &http.Client{Timeout: 2 * time.Second}); got != tc.want {
				t.Fatalf("exit %d, want %d (stderr %q)", got, tc.want, errOut.String())
			}
			if !strings.Contains(errOut.String(), tc.errSub) {
				t.Fatalf("stderr = %q, want containing %q", errOut.String(), tc.errSub)
			}
		})
	}
}

func TestBackup(t *testing.T) {
	dir := t.TempDir()
	db := filepath.Join(dir, "trackky.db")
	st, err := store.Open(context.Background(), db, clock.NewFake(time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = st.Close() }()
	env := lookup(map[string]string{"DB_PATH": db})
	dst := filepath.Join(dir, "out.db")

	var out, errb bytes.Buffer
	if rc := backup(context.Background(), env, dst, &out, &errb); rc != 0 {
		t.Fatalf("rc=%d stderr=%s", rc, errb.String())
	}
	if !strings.Contains(out.String(), "backup ok") {
		t.Errorf("stdout = %q", out.String())
	}
	errb.Reset()
	if rc := backup(context.Background(), env, dst, &out, &errb); rc == 0 || !strings.Contains(errb.String(), "already exists") {
		t.Errorf("existing target: rc=%d stderr=%q", rc, errb.String())
	}
	errb.Reset()
	missing := lookup(map[string]string{"DB_PATH": filepath.Join(dir, "none.db")})
	if rc := backup(context.Background(), missing, filepath.Join(dir, "o2.db"), &out, &errb); rc == 0 {
		t.Error("missing database should fail")
	}
	if _, err := os.Stat(filepath.Join(dir, "none.db")); err == nil {
		t.Error("backup must not create the database")
	}
}
