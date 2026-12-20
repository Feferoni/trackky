package dev

import (
	"bytes"
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"trackky/tools/trk/internal/runner"
)

const miseOK = "go  1.27.5  ~/x/mise.toml  1.27.5\njava  temurin-21.0.13+9.0.LTS  ~/x/mise.toml  temurin-21.0.13+9.0.LTS\nshellcheck  0.12.0  ~/x/mise.toml  0.12.0\ngo:honnef.co/go/tools/cmd/staticcheck  0.8.2  ~/x/mise.toml  0.8.2\ngo:golang.org/x/vuln/cmd/govulncheck  1.11.0  ~/x/mise.toml  1.11.0\n"

const miseToml = `# comment
[tools]
go = "1.27.5"
java = "temurin-21.0.13+9.0.LTS"
shellcheck = "0.12.0"
"go:honnef.co/go/tools/cmd/staticcheck" = "0.8.2"
"go:golang.org/x/vuln/cmd/govulncheck" = "1.11.0"

[env]
ANDROID_HOME = "x"
`

type docEnv struct {
	d    *Doctor
	fake *runner.Fake
	out  *bytes.Buffer
	have map[string]bool
}

func newDoc(t *testing.T) *docEnv {
	t.Helper()
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "mise.toml"), []byte(miseToml), 0o644); err != nil {
		t.Fatal(err)
	}
	f := &runner.Fake{}
	f.On("mise ls --current", runner.Result{Stdout: miseOK})
	f.On("javac -version", runner.Result{Stdout: "javac 21.0.13\n"})
	f.On("docker compose version --short", runner.Result{Stdout: "2.40.3\n"})
	f.On("compose version", runner.Result{Stdout: "Docker Compose version v2.24.0\n"})
	e := &docEnv{fake: f, out: &bytes.Buffer{}, have: map[string]bool{"mise": true, "javac": true, "docker": true, "zstd": true, "rsync": true, "ssh": true}}
	e.d = &Doctor{
		R: f, Out: e.out, Root: root, AndroidHome: "/sdk", PiSSH: "user@pi", Offline: true,
		LookPath: func(n string) (string, error) {
			return "/bin/" + n, map[bool]error{true: nil, false: errors.New("not found")}[e.have[n]]
		},
		IsDir:        func(p string) bool { return p == "/sdk" },
		Executable:   func(p string) bool { return p == "/sdk/platform-tools/adb" },
		PhoneConnect: func(context.Context) error { return nil },
	}
	return e
}

func (e *docEnv) run() error { return e.d.Run(context.Background()) }

func TestPinnedTools(t *testing.T) {
	got := strings.Join(PinnedTools(miseToml), ",")
	want := "go,java,shellcheck,go:honnef.co/go/tools/cmd/staticcheck,go:golang.org/x/vuln/cmd/govulncheck"
	if got != want {
		t.Errorf("got %s", got)
	}
	if len(PinnedTools("[env]\nA=\"b\"\n")) != 0 {
		t.Error("tools found outside [tools]")
	}
}

func TestDoctorAllGood(t *testing.T) {
	e := newDoc(t)
	if err := e.run(); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	text := e.out.String()
	for _, want := range []string{"✓ mise tool go 1.27.5", "✓ javac 21.0.13", "✓ docker works without sudo", "✓ docker compose 2.40.3", "✓ zstd found", "✓ docker buildx found", "skipped (--offline)", "all required checks passed"} {
		if !strings.Contains(text, want) {
			t.Errorf("output lacks %q:\n%s", want, text)
		}
	}
	if strings.Contains(text, "✗") {
		t.Errorf("unexpected failure:\n%s", text)
	}
	if e.fake.Has("ssh") {
		t.Error("offline run contacted the Pi")
	}
}

func TestDoctorRequiredFailures(t *testing.T) {
	tests := []struct {
		name   string
		mutate func(e *docEnv)
		want   []string
	}{
		{"tool missing", func(e *docEnv) {
			e.fake.Rules = append([]*runner.Rule{{Match: "mise ls", Result: runner.Result{Stdout: strings.Replace(miseOK, "shellcheck  0.12.0 ", "shellcheck  0.12.0 (missing) ", 1)}}}, e.fake.Rules...)
		}, []string{"shellcheck is pinned but not installed", "mise install"}},
		{"tool not active", func(e *docEnv) {
			e.fake.Rules = append([]*runner.Rule{{Match: "mise ls", Result: runner.Result{Stdout: "go  1.27.5  x  1.27.5\n"}}}, e.fake.Rules...)
		}, []string{"mise tool java is not active"}},
		{"wrong version", func(e *docEnv) {
			e.fake.Rules = append([]*runner.Rule{{Match: "mise ls", Result: runner.Result{Stdout: strings.Replace(miseOK, "go  1.27.5  ~/x/mise.toml  1.27.5", "go  1.26.1  ~/x/mise.toml  1.27.5", 1)}}}, e.fake.Rules...)
		}, []string{"go is 1.26.1, pinned 1.27.5"}},
		{"no mise", func(e *docEnv) { e.have["mise"] = false }, []string{"mise is not on PATH"}},
		{"android home unset", func(e *docEnv) { e.d.AndroidHome = "" }, []string{"ANDROID_HOME is not set"}},
		{"android home not a dir", func(e *docEnv) { e.d.AndroidHome = "/nosdk" }, []string{"ANDROID_HOME=/nosdk is not a directory"}},
		{"no adb", func(e *docEnv) { e.d.IsDir = func(string) bool { return true }; e.d.AndroidHome = "/sdk2" }, []string{"no adb in /sdk2/platform-tools"}},
		{"wrong jdk", func(e *docEnv) {
			e.fake.Rules = append([]*runner.Rule{{Match: "javac -version", Result: runner.Result{Stdout: "javac 25.0.1\n"}}}, e.fake.Rules...)
		}, []string{"javac 25.0.1, JDK 21 needed"}},
		{"no javac", func(e *docEnv) { e.have["javac"] = false }, []string{"javac not found"}},
		{"docker needs sudo", func(e *docEnv) { e.fake.Fail("docker info", 1, "permission denied") }, []string{"docker needs sudo", "usermod -aG docker"}},
		{"no docker", func(e *docEnv) { e.have["docker"] = false }, []string{"docker not found"}},
		{"compose v1", func(e *docEnv) {
			e.fake.Rules = append([]*runner.Rule{{Match: "docker compose version --short", Result: runner.Result{Stdout: "1.29.2\n"}}}, e.fake.Rules...)
		}, []string{"docker compose v2 not found (got: 1.29.2)"}},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			e := newDoc(t)
			tt.mutate(e)
			if err := e.run(); !errors.Is(err, ErrChecksFailed) {
				t.Fatalf("err = %v\n%s", err, e.out)
			}
			for _, want := range tt.want {
				if !strings.Contains(e.out.String(), want) {
					t.Errorf("output lacks %q:\n%s", want, e.out)
				}
			}
			if !strings.Contains(e.out.String(), "required check(s) failed") {
				t.Error("no summary")
			}
		})
	}
}

func TestDoctorMissingDeployToolsAreWarnings(t *testing.T) {
	e := newDoc(t)
	e.have["zstd"] = false
	e.have["rsync"] = false
	e.fake.Fail("docker buildx version", 1, "")
	if err := e.run(); err != nil {
		t.Fatalf("a warning failed doctor: %v", err)
	}
	for _, want := range []string{"! zstd not found", "sudo apt install -y zstd", "! rsync not found", "! docker buildx not found"} {
		if !strings.Contains(e.out.String(), want) {
			t.Errorf("output lacks %q:\n%s", want, e.out)
		}
	}
}

func TestDoctorOnline(t *testing.T) {
	e := newDoc(t)
	e.d.Offline = false
	e.d.SSHTimeout = 5e9
	if err := e.run(); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	text := e.out.String()
	for _, want := range []string{"✓ phone connected over adb", "✓ ssh key login to user@pi, Docker Compose version v2.24.0"} {
		if !strings.Contains(text, want) {
			t.Errorf("output lacks %q:\n%s", want, text)
		}
	}
	c, ok := e.fake.Find("ssh ")
	if !ok || !strings.Contains(c.Text, "ssh -o BatchMode=yes -o ConnectTimeout=5 user@pi docker compose version") {
		t.Errorf("ssh call: %q", c.Text)
	}
}

func TestDoctorOnlineFailuresAreWarnings(t *testing.T) {
	e := newDoc(t)
	e.d.Offline = false
	e.fake.Rules = append([]*runner.Rule{{Match: "BatchMode=yes", Result: runner.Result{ExitCode: 255, Stderr: "Permission denied"}}}, e.fake.Rules...)
	e.d.PhoneConnect = func(context.Context) error { return errors.New("x\nphone not found: turn on Wireless debugging") }
	if err := e.run(); err != nil {
		t.Fatalf("network checks must not fail doctor: %v", err)
	}
	for _, want := range []string{"! ssh key login to user@pi or docker compose on the Pi failed", "ssh-copy-id user@pi", "! phone not connected: phone not found: turn on Wireless debugging"} {
		if !strings.Contains(e.out.String(), want) {
			t.Errorf("output lacks %q:\n%s", want, e.out)
		}
	}
}

func TestDoctorPiSSHUnset(t *testing.T) {
	e := newDoc(t)
	e.d.Offline = false
	e.d.PiSSH = ""
	if err := e.run(); err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(e.out.String(), "PI_SSH is not set") || e.fake.Has("ssh ") {
		t.Errorf("output:\n%s", e.out)
	}
}

func TestDoctorNoSSHClient(t *testing.T) {
	e := newDoc(t)
	e.d.Offline = false
	e.have["ssh"] = false
	if err := e.run(); err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(e.out.String(), "ssh not found, Pi check skipped") {
		t.Errorf("output:\n%s", e.out)
	}
}
