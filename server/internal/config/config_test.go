package config

import (
	"bytes"
	"fmt"
	"strings"
	"testing"

	"github.com/feferoni/trackky/server/internal/logging"
)

const goodToken = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

func env(m map[string]string) func(string) (string, bool) {
	return func(k string) (string, bool) { v, ok := m[k]; return v, ok }
}

func TestLoad(t *testing.T) {
	tests := []struct {
		name    string
		env     map[string]string
		wantErr string
		check   func(*testing.T, Config)
	}{
		{name: "defaults", env: map[string]string{"API_TOKEN": goodToken}, check: func(t *testing.T, c Config) {
			if c.ListenAddr != ":8080" || c.DBPath != "trackky.db" || c.LogLevel != "info" || c.TrustProxy {
				t.Fatalf("unexpected defaults: %v", c)
			}
		}},
		{name: "overrides", env: map[string]string{
			"API_TOKEN": goodToken, "LISTEN_ADDR": "127.0.0.1:9", "DB_PATH": "/data/x.db", "LOG_LEVEL": "debug", "TRUST_PROXY": "true",
		}, check: func(t *testing.T, c Config) {
			if c.ListenAddr != "127.0.0.1:9" || c.DBPath != "/data/x.db" || c.LogLevel != "debug" || !c.TrustProxy {
				t.Fatalf("unexpected config: %v", c)
			}
		}},
		{name: "missing token", env: map[string]string{}, wantErr: "API_TOKEN is required"},
		{name: "blank token", env: map[string]string{"API_TOKEN": "   "}, wantErr: "API_TOKEN is required"},
		{name: "short token", env: map[string]string{"API_TOKEN": "short"}, wantErr: "too short"},
		{name: "bad level", env: map[string]string{"API_TOKEN": goodToken, "LOG_LEVEL": "loud"}, wantErr: "LOG_LEVEL"},
		{name: "bad bool", env: map[string]string{"API_TOKEN": goodToken, "TRUST_PROXY": "maybe"}, wantErr: "TRUST_PROXY"},
		{name: "retention default", env: map[string]string{"API_TOKEN": goodToken}, check: func(t *testing.T, c Config) {
			if c.TombstoneRetentionDays != 30 {
				t.Fatalf("retention = %d", c.TombstoneRetentionDays)
			}
		}},
		{name: "retention set", env: map[string]string{"API_TOKEN": goodToken, "TOMBSTONE_RETENTION_DAYS": "7"}, check: func(t *testing.T, c Config) {
			if c.TombstoneRetentionDays != 7 {
				t.Fatalf("retention = %d", c.TombstoneRetentionDays)
			}
		}},
		{name: "retention max", env: map[string]string{"API_TOKEN": goodToken, "TOMBSTONE_RETENTION_DAYS": "3650"}, check: func(t *testing.T, c Config) {
			if c.TombstoneRetentionDays != 3650 {
				t.Fatalf("retention = %d", c.TombstoneRetentionDays)
			}
		}},
		{name: "retention zero", env: map[string]string{"API_TOKEN": goodToken, "TOMBSTONE_RETENTION_DAYS": "0"}, wantErr: "TOMBSTONE_RETENTION_DAYS"},
		{name: "retention negative", env: map[string]string{"API_TOKEN": goodToken, "TOMBSTONE_RETENTION_DAYS": "-5"}, wantErr: "TOMBSTONE_RETENTION_DAYS"},
		{name: "retention too big", env: map[string]string{"API_TOKEN": goodToken, "TOMBSTONE_RETENTION_DAYS": "3651"}, wantErr: "TOMBSTONE_RETENTION_DAYS"},
		{name: "retention not a number", env: map[string]string{"API_TOKEN": goodToken, "TOMBSTONE_RETENTION_DAYS": "30d"}, wantErr: "TOMBSTONE_RETENTION_DAYS"},
		{name: "all problems reported", env: map[string]string{"API_TOKEN": "x", "LOG_LEVEL": "loud"}, wantErr: "LOG_LEVEL"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			c, err := Load(env(tc.env))
			if tc.wantErr != "" {
				if err == nil || !strings.Contains(err.Error(), tc.wantErr) {
					t.Fatalf("err = %v, want containing %q", err, tc.wantErr)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			tc.check(t, c)
		})
	}
}

func TestTokenIsMasked(t *testing.T) {
	c, err := Load(env(map[string]string{"API_TOKEN": goodToken}))
	if err != nil {
		t.Fatal(err)
	}
	var buf bytes.Buffer
	l, _ := logging.New(&buf, "info")
	l.Info("config", "config", c)
	outputs := []string{buf.String(), c.String(), fmt.Sprintf("%v", c), fmt.Sprintf("%+v", c), fmt.Sprintf("%#v", c), fmt.Sprint(&c)}
	for _, out := range outputs {
		if strings.Contains(out, goodToken) {
			t.Fatalf("token leaked in %q", out)
		}
	}
	if !strings.Contains(buf.String(), "****(64 chars)") {
		t.Fatalf("expected masked token in log, got %s", buf.String())
	}
}
