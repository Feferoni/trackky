package pi

import (
	"context"
	"strings"
	"testing"
	"time"

	"trackky/tools/trk/internal/runner"
)

func TestWaitHealthyCaddy(t *testing.T) {
	tests := []struct {
		name    string
		stdout  string
		exit    int
		wantErr string // empty: success
	}{
		{"success", "rc=0\nhttp=200\n{\"status\":\"ok\"}", 0, ""},
		{"empty body 200", "rc=0\nhttp=200\n", 0, "caddy is not serving /api/health on the Pi (last: HTTP 200, empty body)"},
		{"200 without status ok", "rc=0\nhttp=200\n<html>nope</html>", 0, "last: HTTP 200, body <html>nope</html>"},
		{"curl error", "rc=35\nhttp=000\n", 0, "last: curl exit 35"},
		{"ssh failure", "", 255, "caddy is not serving /api/health on the Pi (last: ssh error"},
		{"missing host", "nohost\n", 0, "TRACKKY_HOST is not set"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			e := newEnv(t)
			e.fake.Rules = append([]*runner.Rule{{Match: "port caddy 8443", Result: runner.Result{Stdout: tt.stdout, ExitCode: tt.exit}}}, e.fake.Rules...)
			got, err := e.cfg.waitHealthy(context.Background())
			if tt.wantErr == "" {
				if err != nil || !strings.Contains(got, `"status":"ok"`) {
					t.Fatalf("got %q, %v", got, err)
				}
				return
			}
			if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
				t.Fatalf("err = %v, want %q", err, tt.wantErr)
			}
		})
	}
}

func TestWaitHealthyCaddyBounded(t *testing.T) {
	e := newEnv(t)
	e.cfg.Now = func() time.Time { return time.Unix(1_700_000_000, 0) } // a clock that never moves
	e.fake.Rules = append([]*runner.Rule{{Match: "port caddy 8443", Result: runner.Result{Stdout: "rc=0\nhttp=200\n"}}}, e.fake.Rules...)
	if _, err := e.cfg.waitHealthy(context.Background()); err == nil {
		t.Fatal("want error")
	}
	if n := e.fake.Count("port caddy 8443"); n > 100 {
		t.Fatalf("%d polls", n)
	}
}

func TestCaddyScriptUsesSiteHost(t *testing.T) {
	e := newEnv(t)
	if _, err := e.cfg.waitHealthy(context.Background()); err != nil {
		t.Fatal(err)
	}
	call, ok := e.fake.Find("port caddy 8443")
	if !ok {
		t.Fatal("no caddy call")
	}
	script := call.Text
	for _, want := range []string{`--resolve "$host:$p:127.0.0.1"`, `https://$host:$p/api/health`, "TRACKKY_HOST", "~/git/trackky/deploy/.env"} {
		if !strings.Contains(script, want) {
			t.Errorf("script lacks %q:\n%s", want, script)
		}
	}
	if strings.Contains(script, "https://127.0.0.1") {
		t.Errorf("script still probes 127.0.0.1:\n%s", script)
	}
}
