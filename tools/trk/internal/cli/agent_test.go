package cli

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func agentDir(t *testing.T) string {
	t.Helper()
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "docker-compose.yml"), []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, ".env"), []byte("TRACKKY_HOST=h\nAPI_TOKEN=a\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	return dir
}

func TestAgentUsageErrors(t *testing.T) {
	for _, args := range [][]string{{"pi", "agent", "bogus"}, {"pi", "agent", "admin-password", "x"}, {"pi", "agent", "--nope"}} {
		c := newCLI(t)
		if got := c.run(args...); got != ExitUsage {
			t.Errorf("trk %v = exit %d, want 2", args, got)
		}
	}
}

func TestAgentNeedsAComposeDirectory(t *testing.T) {
	c := newCLI(t)
	if got := c.run("pi", "agent", "admin-password", "--dir", t.TempDir()); got != ExitFailure || !strings.Contains(c.errb.String(), "no docker-compose.yml") {
		t.Errorf("exit %d, stderr %s", got, c.errb)
	}
}

func TestAgentAdminPasswordReadsStdinAndStoresAHash(t *testing.T) {
	dir := agentDir(t)
	c := newCLI(t)
	c.env.Stdin = strings.NewReader("a-good-long-password\n")
	if got := c.run("pi", "agent", "admin-password", "--dir", dir); got != ExitOK {
		t.Fatalf("exit %d, stderr %s", got, c.errb)
	}
	b, _ := os.ReadFile(filepath.Join(dir, ".env"))
	if !strings.Contains(string(b), "ADMIN_PASSWORD_HASH=pbkdf2-sha256:") || strings.Contains(string(b), "a-good-long-password") {
		t.Errorf(".env:\n%s", b)
	}
	if strings.Contains(c.out.String()+c.errb.String(), "a-good-long-password") {
		t.Error("the password was printed")
	}
	if !c.fake.Has("up -d --remove-orphans") {
		t.Errorf("services not recreated: %v", c.fake.Lines())
	}
	entries, _ := os.ReadDir(filepath.Join(dir, "env-backups"))
	if len(entries) != 1 {
		t.Errorf("backups: %v", entries)
	}
}

func TestAgentAdminPasswordRejectsAShortPassword(t *testing.T) {
	dir := agentDir(t)
	c := newCLI(t)
	c.env.Stdin = strings.NewReader("short\n")
	if got := c.run("pi", "agent", "admin-password", "--dir", dir); got != ExitFailure || !strings.Contains(c.errb.String(), "at least 16") {
		t.Errorf("exit %d, stderr %s", got, c.errb)
	}
	if len(c.fake.Calls) != 0 {
		t.Error("docker ran")
	}
}
