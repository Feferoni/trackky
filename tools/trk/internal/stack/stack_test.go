package stack

import (
	"os"
	"path/filepath"
	"reflect"
	"testing"

	"trackky/tools/trk/internal/runner"
)

func touch(t *testing.T, parts ...string) string {
	t.Helper()
	p := filepath.Join(parts...)
	if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(p, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	return p
}

func TestDetect(t *testing.T) {
	t.Run("repo checkout", func(t *testing.T) {
		d := t.TempDir()
		touch(t, d, "deploy", "docker-compose.yml")
		touch(t, d, "deploy", "docker-compose.build.yml")
		s, err := Detect(&runner.Fake{}, d, "", "")
		if err != nil {
			t.Fatal(err)
		}
		want := []string{"compose", "--env-file", d + "/.env", "-f", d + "/deploy/docker-compose.yml", "-f", d + "/deploy/docker-compose.build.yml", "ps"}
		if got := s.Args("ps"); !reflect.DeepEqual(got, want) {
			t.Errorf("args = %v\nwant   %v", got, want)
		}
	})
	t.Run("pi install directory", func(t *testing.T) {
		d := t.TempDir()
		touch(t, d, "docker-compose.yml")
		touch(t, d, "release.env")
		s, err := Detect(&runner.Fake{}, d, "", "")
		if err != nil {
			t.Fatal(err)
		}
		want := []string{"compose", "--env-file", d + "/.env", "--env-file", d + "/release.env", "-f", d + "/docker-compose.yml", "up"}
		if got := s.Args("up"); !reflect.DeepEqual(got, want) {
			t.Errorf("args = %v\nwant   %v", got, want)
		}
	})
	t.Run("env file and project override", func(t *testing.T) {
		d := t.TempDir()
		touch(t, d, "deploy", "docker-compose.yml")
		s, err := Detect(&runner.Fake{}, d, "/x/test.env", "p1")
		if err != nil {
			t.Fatal(err)
		}
		want := []string{"compose", "-p", "p1", "--env-file", "/x/test.env", "-f", d + "/deploy/docker-compose.yml", "ps"}
		if got := s.Args("ps"); !reflect.DeepEqual(got, want) {
			t.Errorf("args = %v\nwant   %v", got, want)
		}
	})
	t.Run("nothing found", func(t *testing.T) {
		if _, err := Detect(&runner.Fake{}, t.TempDir(), "", ""); err == nil {
			t.Error("expected an error")
		}
	})
}

func TestEnvFileMissing(t *testing.T) {
	d := t.TempDir()
	touch(t, d, "deploy", "docker-compose.yml")
	s, _ := Detect(&runner.Fake{}, d, "", "")
	if err := s.EnvFileMissing(); err == nil {
		t.Error("missing .env not reported")
	}
	touch(t, d, ".env")
	if err := s.EnvFileMissing(); err != nil {
		t.Error(err)
	}
}
