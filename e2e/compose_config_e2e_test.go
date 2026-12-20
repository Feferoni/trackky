//go:build e2e

package e2e

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// The required variables must fail `docker compose config` with a clear message when they are
// missing or empty; with everything set it passes. Nothing is started.
func TestComposeConfigRequiredVariables(t *testing.T) {
	dir := t.TempDir()
	good := filepath.Join(dir, "good.env")
	vals, err := genEnv(good, map[string]string{"TRACKKY_TAG": imageTag})
	if err != nil {
		t.Fatal(err)
	}
	raw, _ := os.ReadFile(good)
	config := func(envFile string) (string, error) {
		return runCmdTimeout(time.Minute, cmdSpec{Name: "docker", Args: []string{
			"compose", "-p", "trackky-e2e-config-" + imageTag, "--env-file", envFile, "-f", composeFile(), "config", "-q"}})
	}

	if out, err := config(good); err != nil {
		t.Fatalf("config with all variables set failed: %v\n%s", err, out)
	}
	for _, name := range []string{"GRAFANA_ADMIN_PASSWORD", "API_TOKEN", "TRACKKY_HOST"} {
		if vals[name] == "" {
			t.Fatalf("generated env has no %s", name)
		}
		var missing, empty []string
		for _, l := range strings.Split(string(raw), "\n") {
			if !strings.HasPrefix(l, name+"=") {
				missing = append(missing, l)
				empty = append(empty, l)
			} else {
				empty = append(empty, name+"=")
			}
		}
		for label, content := range map[string][]string{"without": missing, "with empty": empty} {
			p := filepath.Join(dir, strings.ReplaceAll(label, " ", "_")+"-"+name+".env")
			if err := os.WriteFile(p, []byte(strings.Join(content, "\n")), 0o600); err != nil {
				t.Fatal(err)
			}
			out, err := config(p)
			if err == nil || !strings.Contains(out, "set "+name+" in .env") {
				t.Errorf("config %s %s should fail with %q; err=%v out=%s", label, name, "set "+name+" in .env", err, truncate(out, 300))
			}
		}
	}
}
