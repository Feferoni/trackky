//go:build e2e

package e2e

import (
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
	"time"
)

// `trk env gen` is what produces every real .env, so the stack tests use it too. Here: mode,
// refusing to overwrite, --force, and that secrets are never printed.
func TestEnvGen(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, ".env")
	gen := func(args ...string) (string, error) {
		return runCmdTimeout(30*time.Second, cmdSpec{Name: trkBin, Args: append([]string{"env", "gen", "--out", path, "--host", "10.0.0.5"}, args...)})
	}

	out, err := gen()
	if err != nil {
		t.Fatalf("env gen: %v\n%s", err, out)
	}
	fi, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if fi.Mode().Perm() != 0o600 {
		t.Errorf("mode = %v, want 0600", fi.Mode().Perm())
	}
	first, _ := os.ReadFile(path)
	text := string(first)
	addSecrets(lineValue(text, "API_TOKEN"), lineValue(text, "GRAFANA_ADMIN_PASSWORD"))
	if !regexp.MustCompile(`(?m)^API_TOKEN=[0-9a-f]{64}$`).MatchString(text) {
		t.Error("API_TOKEN is not 32 random bytes in hex")
	}
	if lineValue(text, "GRAFANA_ADMIN_PASSWORD") == "" || lineValue(text, "TRACKKY_HOST") != "10.0.0.5" {
		t.Error("GRAFANA_ADMIN_PASSWORD or TRACKKY_HOST missing")
	}
	for _, secret := range []string{lineValue(text, "API_TOKEN"), lineValue(text, "GRAFANA_ADMIN_PASSWORD")} {
		if strings.Contains(out, secret) {
			t.Error("env gen printed a secret")
		}
	}

	// A second run refuses and leaves the file alone.
	out, err = gen()
	if err == nil || !strings.Contains(out, "not overwriting") {
		t.Errorf("second env gen should refuse to overwrite; err=%v out=%s", err, out)
	}
	if again, _ := os.ReadFile(path); string(again) != text {
		t.Error("a refused env gen changed the file")
	}

	// --force replaces it with new secrets, still mode 0600.
	if out, err = gen("--force"); err != nil {
		t.Fatalf("env gen --force: %v\n%s", err, out)
	}
	forced, _ := os.ReadFile(path)
	addSecrets(lineValue(string(forced), "API_TOKEN"), lineValue(string(forced), "GRAFANA_ADMIN_PASSWORD"))
	if lineValue(string(forced), "API_TOKEN") == lineValue(text, "API_TOKEN") {
		t.Error("--force kept the old token")
	}
	if fi, _ = os.Stat(path); fi.Mode().Perm() != 0o600 {
		t.Errorf("mode after --force = %v, want 0600", fi.Mode().Perm())
	}

	// It never writes through a symlink.
	link := filepath.Join(dir, "link.env")
	if err := os.Symlink(path, link); err != nil {
		t.Fatal(err)
	}
	out, err = runCmdTimeout(30*time.Second, cmdSpec{Name: trkBin, Args: []string{"env", "gen", "--out", link, "--host", "10.0.0.5", "--force"}})
	if err == nil || !strings.Contains(out, "symlink") {
		t.Errorf("env gen through a symlink should fail; err=%v out=%s", err, out)
	}
}

func lineValue(text, key string) string {
	for _, l := range strings.Split(text, "\n") {
		if v, ok := strings.CutPrefix(l, key+"="); ok {
			return v
		}
	}
	return ""
}
