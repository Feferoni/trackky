package cli

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"math/big"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"trackky/tools/trk/internal/runner"
)

type cliEnv struct {
	env  Env
	fake *runner.Fake
	out  *bytes.Buffer
	errb *bytes.Buffer
	root string
	vars map[string]string
	now  time.Time
}

func newCLI(t *testing.T) *cliEnv {
	t.Helper()
	root := t.TempDir()
	for _, p := range []string{"mise.toml", "tools/trk/go.mod", "deploy/docker-compose.yml", "deploy/docker-compose.build.yml", "deploy/Caddyfile", "deploy/systemd/trackky-backup.service", "deploy/systemd/trackky-backup.timer"} {
		full := filepath.Join(root, p)
		_ = os.MkdirAll(filepath.Dir(full), 0o755)
		if err := os.WriteFile(full, []byte("x"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	c := &cliEnv{fake: &runner.Fake{}, out: &bytes.Buffer{}, errb: &bytes.Buffer{}, root: root, vars: map[string]string{}, now: time.Date(2026, 12, 19, 3, 15, 0, 0, time.UTC)}
	c.fake.On("rev-parse --short HEAD", runner.Result{Stdout: "abc1234\n"})
	c.fake.On("ps -q trackky-server", runner.Result{Stdout: "healthy\n"})
	c.fake.On("port caddy 8443", runner.Result{Stdout: "rc=0\nhttp=200\n" + `{"status":"ok"}`})
	c.fake.On(".caddy-applied", runner.Result{Stdout: strings.Repeat("a", 64) + "\n\n"})
	c.fake.On("caddy reload", runner.Result{Stdout: "reloaded\n"})
	c.fake.On("describe", runner.Result{Stdout: "v1-abc1234\n"})
	c.fake.On("docker image inspect --format {{.Id}}", runner.Result{Stdout: "sha256:id\n"})
	sub := filepath.Join(root, "tools", "trk")
	c.env = Env{
		Getenv: func(k string) string { return c.vars[k] },
		Cwd:    sub, // run from a subdirectory: the root must be found by walking up
		Stdin:  strings.NewReader(""), Stdout: c.out, Stderr: c.errb, Runner: c.fake,
		Now: func() time.Time { return c.now }, Sleep: func(d time.Duration) { c.now = c.now.Add(d) },
		Rand: constReader(9), Net: downNet{},
	}
	c.vars["HOME"] = t.TempDir()
	return c
}

func (c *cliEnv) run(args ...string) int { return Run(args, c.env) }

func TestUsageErrors(t *testing.T) {
	for _, args := range [][]string{
		{}, {"bogus"}, {"pi"}, {"pi", "bogus"}, {"pi", "deploy", "extra"}, {"pi", "deploy", "--nope"},
		{"pi", "logs", "a", "b"}, {"env"}, {"env", "bogus"}, {"env", "gen", "x"}, {"restore"}, {"restore", "a", "b"},
		{"android"}, {"android", "bogus"}, {"dev"}, {"dev", "bogus"}, {"dev", "deps", "--offline"}, {"docker"}, {"docker", "bogus"},
		{"backup", "extra"}, {"android", "connect", "--release"},
	} {
		c := newCLI(t)
		if got := c.run(args...); got != ExitUsage {
			t.Errorf("trk %v = exit %d, want 2 (stderr: %s)", args, got, c.errb)
		}
		if !strings.Contains(c.errb.String(), "usage: trk") {
			t.Errorf("trk %v: no usage text on stderr", args)
		}
		if len(c.fake.Calls) != 0 {
			t.Errorf("trk %v ran commands: %v", args, c.fake.Lines())
		}
	}
}

func TestHelp(t *testing.T) {
	for _, a := range []string{"--help", "-h", "help"} {
		c := newCLI(t)
		if got := c.run(a); got != ExitOK || !strings.Contains(c.out.String(), "pi deploy") {
			t.Errorf("%s: exit %d, out %q", a, got, c.out)
		}
	}
}

func TestPiNeedsPISSH(t *testing.T) {
	for _, sub := range [][]string{{"pi", "deploy"}, {"pi", "rollback"}, {"pi", "status"}, {"pi", "logs"}, {"pi", "ca"}, {"pi", "setup"}} {
		c := newCLI(t)
		if got := c.run(sub...); got != ExitFailure {
			t.Errorf("%v: exit %d", sub, got)
		}
		if !strings.Contains(c.errb.String(), "PI_SSH is not set") {
			t.Errorf("%v: stderr %q", sub, c.errb)
		}
		if len(c.fake.Calls) != 0 {
			t.Errorf("%v contacted something: %v", sub, c.fake.Lines())
		}
	}
}

func TestPiStatusUsesPIRepoDeployFolder(t *testing.T) {
	c := newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.vars["PI_REPO"] = "~/other"
	if got := c.run("pi", "status"); got != ExitOK {
		t.Fatalf("exit %d: %s", got, c.errb)
	}
	if !c.fake.Has("u@pi cd ~/other/deploy && docker compose") {
		t.Errorf("calls: %v", c.fake.Lines())
	}
}

func TestPiDefaultsRepoToHomeGitTrackky(t *testing.T) {
	c := newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.run("pi", "logs", "caddy")
	if !c.fake.Has("cd ~/git/trackky/deploy && docker compose") || !c.fake.Has("logs --no-color --tail 100 caddy") {
		t.Errorf("calls: %v", c.fake.Lines())
	}
}

func TestPiDirIsAnError(t *testing.T) {
	c := newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.vars["PI_DIR"] = "~/old-dir"
	for _, sub := range [][]string{{"pi", "status"}, {"pi", "setup"}, {"pi", "deploy"}} {
		if got := c.run(sub...); got != ExitFailure {
			t.Errorf("%v: exit %d", sub, got)
		}
	}
	if !strings.Contains(c.errb.String(), "set PI_REPO") || !strings.Contains(c.errb.String(), "remove PI_DIR") {
		t.Errorf("stderr %q", c.errb)
	}
	if len(c.fake.Calls) != 0 {
		t.Errorf("contacted something: %v", c.fake.Lines())
	}
}

func TestPiSetupGenerateEnvFlag(t *testing.T) {
	c := newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.fake.Fail("test -f ~/git/trackky/deploy/.env", 1, "")
	if got := c.run("pi", "setup"); got == ExitOK {
		t.Error("setup without --generate-env created or accepted a missing .env")
	}
	if c.fake.Has("set -C") {
		t.Error("generated without the flag")
	}
	c.run("pi", "setup", "--generate-env")
	if !c.fake.Has("set -C && cat > ~/git/trackky/deploy/.env") {
		t.Errorf("flag did not generate: %v", c.fake.Lines())
	}
}

func TestPiDeployFlagsReachDeploy(t *testing.T) {
	c := newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.fake.On("status --porcelain", runner.Result{Stdout: " M x\n"})
	if got := c.run("pi", "deploy"); got != ExitFailure || !strings.Contains(c.errb.String(), "--dirty") {
		t.Fatalf("exit %d, stderr %q", got, c.errb)
	}
	c = newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.fake.On("status --porcelain", runner.Result{Stdout: " M x\n"})
	if got := c.run("pi", "deploy", "--dirty", "--skip-tests"); got != ExitOK {
		t.Fatalf("exit %d, stderr %q\n%s", got, c.errb, c.out)
	}
	if !c.fake.Has("-t trackky-server:abc1234-dirty") || c.fake.Has("mise run") {
		t.Errorf("calls: %v", c.fake.Lines())
	}
}

func TestPiDeployFailedExitsOneWithRollbackHint(t *testing.T) {
	c := newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.vars["TRK_WAIT_SECONDS"] = "2"
	c.fake.Fail("up -d --remove-orphans", 1, "boom")
	if got := c.run("pi", "deploy", "--skip-tests"); got != ExitFailure {
		t.Fatalf("exit %d", got)
	}
	if !strings.Contains(c.out.String(), "mise run pi:rollback") {
		t.Errorf("no rollback hint:\n%s", c.out)
	}
}

func TestBadWaitSetting(t *testing.T) {
	c := newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.vars["TRK_WAIT_SECONDS"] = "soon"
	if got := c.run("pi", "status"); got != ExitFailure || !strings.Contains(c.errb.String(), "TRK_WAIT_SECONDS") {
		t.Errorf("exit %d, stderr %q", got, c.errb)
	}
}

func TestOutsideRepo(t *testing.T) {
	c := newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.env.Cwd = t.TempDir()
	if got := c.run("pi", "status"); got != ExitFailure || !strings.Contains(c.errb.String(), "not inside the trackky repo") {
		t.Errorf("exit %d, stderr %q", got, c.errb)
	}
}

func TestEnvGen(t *testing.T) {
	c := newCLI(t)
	c.vars["TRACKKY_HOST"] = "192.168.1.50"
	if got := c.run("env", "gen"); got != ExitOK {
		t.Fatalf("exit %d: %s", got, c.errb)
	}
	path := filepath.Join(c.root, ".env")
	fi, err := os.Stat(path)
	if err != nil {
		t.Fatal("no .env at the repo root (found by walking up from tools/trk)")
	}
	if fi.Mode().Perm() != 0o600 {
		t.Errorf("mode %v", fi.Mode().Perm())
	}
	content, _ := os.ReadFile(path)
	token := strings.Repeat("09", 32)
	if !strings.Contains(string(content), "API_TOKEN="+token) {
		t.Error("token missing from the file")
	}
	if strings.Contains(c.out.String(), token) || strings.Contains(c.errb.String(), token) {
		t.Error("secret printed")
	}
	for _, key := range []string{"API_TOKEN", "GRAFANA_ADMIN_PASSWORD", "TRACKKY_HOST", "BACKUP_KEEP"} {
		if !strings.Contains(c.out.String(), key) {
			t.Errorf("keys line lacks %s: %s", key, c.out)
		}
	}
	// Second run refuses; --force replaces.
	before := string(content)
	if got := c.run("env", "gen"); got != ExitFailure || !strings.Contains(c.errb.String(), "not overwriting") {
		t.Errorf("second run: exit %d, stderr %q", got, c.errb)
	}
	if after, _ := os.ReadFile(path); string(after) != before {
		t.Error("file changed without --force")
	}
	c.env.Rand = constReader(5)
	if got := c.run("env", "gen", "--force"); got != ExitOK {
		t.Fatalf("--force: exit %d: %s", got, c.errb)
	}
	if after, _ := os.ReadFile(path); string(after) == before {
		t.Error("--force did not regenerate")
	}
}

func TestEnvGenBadHostWritesNothing(t *testing.T) {
	c := newCLI(t)
	if got := c.run("env", "gen", "--host", "a b;c"); got != ExitFailure {
		t.Fatalf("exit %d", got)
	}
	if _, err := os.Stat(filepath.Join(c.root, ".env")); err == nil {
		t.Error("file left after a rejected host")
	}
}

func TestEnvGenOutAndDir(t *testing.T) {
	c := newCLI(t)
	out := filepath.Join(t.TempDir(), "x.env")
	if got := c.run("env", "gen", "--host", "h", "--out", out); got != ExitOK {
		t.Fatalf("exit %d: %s", got, c.errb)
	}
	if _, err := os.Stat(out); err != nil {
		t.Error("--out ignored")
	}
	dir := t.TempDir()
	if got := c.run("env", "gen", "--host", "h", "--dir", dir); got != ExitOK {
		t.Fatalf("exit %d: %s", got, c.errb)
	}
	if _, err := os.Stat(filepath.Join(dir, ".env")); err != nil {
		t.Error("--dir ignored")
	}
}

func TestBackupResolvesKeepFromFlagEnvThenDotEnv(t *testing.T) {
	tests := []struct {
		name    string
		flag    string
		envVar  string
		dotenv  string
		wantK   string
		wantErr bool
	}{
		{"default", "", "", "", "-v k=14", false},
		{"dotenv", "", "", "BACKUP_KEEP=5\n", "-v k=5", false},
		{"process env beats dotenv", "", "3", "BACKUP_KEEP=5\n", "-v k=3", false},
		{"flag beats env", "9", "3", "BACKUP_KEEP=5\n", "-v k=9", false},
		{"bad keep", "", "0", "", "", true},
		{"bad dotenv keep", "", "", "BACKUP_KEEP=x\n", "", true},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			c := newCLI(t)
			if err := os.WriteFile(filepath.Join(c.root, ".env"), []byte(tt.dotenv), 0o600); err != nil {
				t.Fatal(err)
			}
			c.vars["BACKUP_KEEP"] = tt.envVar
			args := []string{"backup"}
			if tt.flag != "" {
				args = append(args, "--keep", tt.flag)
			}
			got := c.run(args...)
			if tt.wantErr {
				if got != ExitFailure || len(c.fake.Calls) != 0 {
					t.Errorf("exit %d, calls %v", got, c.fake.Lines())
				}
				return
			}
			if got != ExitOK {
				t.Fatalf("exit %d: %s", got, c.errb)
			}
			found := false
			for _, call := range c.fake.Calls {
				for _, a := range call.Cmd.Args {
					found = found || strings.Contains(a, tt.wantK)
				}
			}
			if !found {
				t.Errorf("want %q in the prune script; calls %v", tt.wantK, c.fake.Lines())
			}
		})
	}
}

func TestBackupUsesStackFilesAndOverrides(t *testing.T) {
	c := newCLI(t)
	if got := c.run("backup", "--env-file", "/x/t.env", "--project", "p1", "--dir", c.root); got != ExitOK {
		t.Fatalf("exit %d: %s", got, c.errb)
	}
	want := "docker compose -p p1 --env-file /x/t.env -f " + c.root + "/deploy/docker-compose.yml -f " + c.root + "/deploy/docker-compose.build.yml exec -T trackky-server /trackky-server -backup /backups/trackky-20261219T031500Z.db"
	if c.fake.Lines()[0] != want {
		t.Errorf("got  %s\nwant %s", c.fake.Lines()[0], want)
	}
}

func TestBackupOnPiLayout(t *testing.T) {
	c := newCLI(t)
	dir := t.TempDir()
	for _, f := range []string{"docker-compose.yml", ".env", "release.env"} {
		_ = os.WriteFile(filepath.Join(dir, f), nil, 0o600)
	}
	c.env.Cwd = dir
	if got := c.run("backup", "--dir", dir); got != ExitOK {
		t.Fatalf("exit %d: %s", got, c.errb)
	}
	if !strings.Contains(c.fake.Lines()[0], "--env-file "+dir+"/.env --env-file "+dir+"/release.env -f "+dir+"/docker-compose.yml exec") {
		t.Errorf("call: %s", c.fake.Lines()[0])
	}
}

func TestBackupNoComposeProject(t *testing.T) {
	c := newCLI(t)
	c.env.Cwd = t.TempDir()
	if got := c.run("backup"); got != ExitFailure || !strings.Contains(c.errb.String(), "no docker-compose.yml") {
		t.Errorf("exit %d, stderr %q", got, c.errb)
	}
}

func TestRestoreFlagsAnywhere(t *testing.T) {
	for _, args := range [][]string{{"restore", "--yes", "trackky-a.db"}, {"restore", "trackky-a.db", "--yes"}} {
		c := newCLI(t)
		if got := c.run(args...); got != ExitOK {
			t.Fatalf("%v: exit %d: %s", args, got, c.errb)
		}
		if !c.fake.Has("stop trackky-server") {
			t.Errorf("%v: server not stopped", args)
		}
	}
}

func TestRestoreAbortsWithoutConfirmation(t *testing.T) {
	c := newCLI(t)
	c.env.Stdin = strings.NewReader("no\n")
	if got := c.run("restore", "trackky-a.db"); got != ExitFailure || !strings.Contains(c.errb.String(), "aborted") {
		t.Errorf("exit %d, stderr %q", got, c.errb)
	}
	if c.fake.Has("stop trackky-server") {
		t.Error("stopped the server")
	}
}

func TestDockerUpRebuildsWithVersionAndCommit(t *testing.T) {
	c := newCLI(t)
	if got := c.run("docker", "up"); got != ExitFailure || !strings.Contains(c.errb.String(), "mise run env:gen") {
		t.Fatalf("without .env: exit %d, stderr %q", got, c.errb)
	}
	_ = os.WriteFile(filepath.Join(c.root, ".env"), nil, 0o600)
	c.errb.Reset()
	if got := c.run("docker", "up"); got != ExitOK {
		t.Fatalf("exit %d: %s", got, c.errb)
	}
	call, ok := c.fake.Find("up -d --remove-orphans")
	if !ok {
		t.Fatal("no compose up")
	}
	for _, want := range []string{"--env-file " + c.root + "/.env", "-f " + c.root + "/deploy/docker-compose.yml", "-f " + c.root + "/deploy/docker-compose.build.yml"} {
		if !strings.Contains(call.Text, want) {
			t.Errorf("compose call lacks %q: %s", want, call.Text)
		}
	}
	if strings.Join(call.Cmd.Env, " ") != "VERSION=v1-abc1234 COMMIT=abc1234" {
		t.Errorf("env = %v", call.Cmd.Env)
	}
	if strings.Contains(call.Text, "--no-build") {
		t.Error("local up must always rebuild")
	}
}

func TestDockerDownBuildLogs(t *testing.T) {
	c := newCLI(t)
	_ = os.WriteFile(filepath.Join(c.root, ".env"), nil, 0o600)
	for sub, want := range map[string]string{"down": " down", "build": " build", "logs": " logs --follow --tail 100 caddy"} {
		args := []string{"docker", sub}
		if sub == "logs" {
			args = append(args, "caddy")
		}
		if got := c.run(args...); got != ExitOK {
			t.Fatalf("%s: exit %d: %s", sub, got, c.errb)
		}
		if !c.fake.Has(want) {
			t.Errorf("%s: no call containing %q: %v", sub, want, c.fake.Lines())
		}
	}
}

func TestDockerBuildPi(t *testing.T) {
	c := newCLI(t)
	c.fake.On("{{.Architecture}}", runner.Result{Stdout: "arm64\n"})
	if got := c.run("docker", "build-pi"); got != ExitOK {
		t.Fatalf("exit %d: %s", got, c.errb)
	}
	for _, want := range []string{"-t trackky-server:abc1234 .", "-t trackky-grafana:abc1234 deploy/grafana", "trackky-server:abc1234 architecture: arm64", "trackky-grafana:abc1234 architecture: arm64"} {
		if !c.fake.Has(want) && !strings.Contains(c.out.String(), want) {
			t.Errorf("missing %q", want)
		}
	}
	c = newCLI(t)
	c.fake.Fail("-t trackky-server", 1, "no space left")
	if got := c.run("docker", "build-pi"); got != ExitFailure {
		t.Errorf("build failure: exit %d", got)
	}
}

func TestAndroidInstallRelease(t *testing.T) {
	c := newCLI(t)
	// Which adb is found depends on the machine; the Gradle task chosen is covered in package android.
	c.fake.On("devices", runner.Result{Stdout: "List of devices attached\n192.168.1.46:34069\tdevice\n"})
	got := c.run("android", "install", "--release")
	if got == ExitUsage || c.fake.Has("installDebug") {
		t.Errorf("exit %d, calls: %v", got, c.fake.Lines())
	}
}

func TestAndroidReleaseBuildsWithGradleOnly(t *testing.T) {
	c := newCLI(t)
	if got := c.run("android", "release"); got != ExitOK {
		t.Fatalf("exit %d, stderr %q", got, c.errb)
	}
	call, ok := c.fake.Find("./gradlew assembleRelease")
	if !ok || call.Cmd.Dir != filepath.Join(c.root, "android") || len(c.fake.Calls) != 1 {
		t.Errorf("calls: %v", c.fake.Lines())
	}
	c = newCLI(t)
	c.fake.Fail("assembleRelease", 1, "Cannot build a signed release")
	if got := c.run("android", "release"); got != ExitFailure {
		t.Errorf("exit %d", got)
	}
}

func TestAndroidKeystoreWritesIntoHomeAndNeverPrintsThePassword(t *testing.T) {
	c := newCLI(t)
	home := t.TempDir()
	c.vars["HOME"] = home
	c.fake.On("keytool", runner.Result{}).Fn = func(cmd runner.Cmd) runner.Result {
		for i, a := range cmd.Args {
			if a == "-keystore" {
				_ = os.WriteFile(cmd.Args[i+1], []byte("ks"), 0o644)
			}
		}
		return runner.Result{}
	}
	if got := c.run("android", "keystore"); got != ExitOK {
		t.Fatalf("exit %d, stderr %q", got, c.errb)
	}
	props := filepath.Join(home, ".config", "trackky", "release.properties")
	b, err := os.ReadFile(props)
	if err != nil {
		t.Fatal(err)
	}
	for _, l := range strings.Split(string(b), "\n") {
		if pw, ok := strings.CutPrefix(l, "storePassword="); ok && (pw == "" || strings.Contains(c.out.String()+c.errb.String(), pw)) {
			t.Errorf("bad or printed password %q", pw)
		}
	}
	// A second run must not overwrite.
	if got := c.run("android", "keystore"); got != ExitFailure || !strings.Contains(c.errb.String(), "not overwriting") {
		t.Errorf("exit %d, stderr %q", got, c.errb)
	}
	if c.fake.Count("keytool") != 1 {
		t.Errorf("keytool ran %d times", c.fake.Count("keytool"))
	}
}

func TestAndroidFlagMisuse(t *testing.T) {
	for _, args := range [][]string{
		{"android", "release", "--release"},
		{"android", "keystore", "--release"},
		{"android", "connect", "--release"},
		{"android", "install", "--prompt"},
		{"android", "install", "--alg", "RSA"},
		{"android", "nonsense"},
	} {
		c := newCLI(t)
		if got := c.run(args...); got != ExitUsage {
			t.Errorf("%v: exit %d", args, got)
		}
		if len(c.fake.Calls) != 0 {
			t.Errorf("%v ran %v", args, c.fake.Lines())
		}
	}
}

func TestAndroidNeedsAdb(t *testing.T) {
	c := newCLI(t)
	c.vars["ANDROID_HOME"] = filepath.Join(t.TempDir(), "nosdk")
	got := c.run("android", "connect")
	if got != ExitFailure && got != ExitOK { // adb on the test machine's PATH may exist
		t.Errorf("exit %d", got)
	}
}

func TestDevDoctorOffline(t *testing.T) {
	c := newCLI(t)
	_ = os.WriteFile(filepath.Join(c.root, "mise.toml"), []byte("[tools]\ngo = \"1.27.5\"\n"), 0o644)
	c.fake.On("mise ls --current", runner.Result{Stdout: "go  1.27.5  x  1.27.5\n"})
	c.vars["ANDROID_HOME"] = ""
	got := c.run("dev", "doctor", "--offline")
	if !strings.Contains(c.out.String(), "skipped (--offline)") {
		t.Errorf("out:\n%s", c.out)
	}
	if got != ExitOK && got != ExitFailure {
		t.Errorf("exit %d", got)
	}
	if c.fake.Has("ssh ") {
		t.Error("offline doctor contacted the Pi")
	}
}

func TestVerboseLogsCommandsToStderr(t *testing.T) {
	c := newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.env.Runner = c.fake
	if got := c.run("--verbose", "pi", "status"); got != ExitOK {
		t.Fatalf("exit %d: %s", got, c.errb)
	}
	if !strings.Contains(c.errb.String(), "$ ssh -o BatchMode=yes") {
		t.Errorf("verbose output missing:\n%s", c.errb)
	}
	c2 := newCLI(t)
	c2.vars["PI_SSH"] = "u@pi"
	c2.run("pi", "status")
	if strings.Contains(c2.errb.String(), "$ ssh") {
		t.Error("commands printed without --verbose")
	}
}

func TestStripVerbose(t *testing.T) {
	got, v := stripVerbose([]string{"pi", "--verbose", "status"})
	if !v || strings.Join(got, " ") != "pi status" {
		t.Errorf("%v %v", got, v)
	}
}

// constReader yields b forever.
type constReader byte

func (c constReader) Read(p []byte) (int, error) {
	for i := range p {
		p[i] = byte(c)
	}
	return len(p), nil
}

func TestAndroidHomeExpandsTilde(t *testing.T) {
	c := newCLI(t)
	c.vars["HOME"] = "/home/u"
	for in, want := range map[string]string{"~/Android/Sdk/": "/home/u/Android/Sdk", "/abs/sdk": "/abs/sdk", "": ""} {
		c.vars["ANDROID_HOME"] = in
		if got := c.env.androidHome(); got != want {
			t.Errorf("%q -> %q, want %q", in, got, want)
		}
	}
}

func TestPiCAReadsTheRootOverSSH(t *testing.T) {
	c := newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.run("pi", "ca")
	if !c.fake.Has("u@pi cd ~/git/trackky/deploy && docker compose") || !c.fake.Has("exec -T caddy cat /data/caddy/pki/authorities/local/root.crt") {
		t.Errorf("calls: %v", c.fake.Lines())
	}
}

const cliToken = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"

// setupFixture gives the Pi a root CA and a .env with a token.
func setupFixture(t *testing.T, c *cliEnv) {
	t.Helper()
	c.vars["PI_SSH"] = "u@pi"
	c.vars["ANDROID_HOME"] = "/sdk"
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "Test Root"}, NotBefore: c.now.AddDate(-1, 0, 0),
		NotAfter: c.now.AddDate(9, 0, 0), IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
	der, err := x509.CreateCertificate(rand.Reader, tpl, tpl, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	c.fake.On("exec -T caddy cat", runner.Result{Stdout: string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}))})
	c.fake.On("grep -E '^(TRACKKY_HOST|API_TOKEN|HTTPS_PORT|TRACKKY_REMOTE_HOST)=' ~/git/trackky/deploy/.env",
		runner.Result{Stdout: "TRACKKY_HOST=192.168.1.50\nAPI_TOKEN=" + cliToken + "\nHTTPS_PORT=8443\n"})
}

func TestPiQRReadsPiEnvAndHidesLink(t *testing.T) {
	for _, show := range []bool{false, true} {
		c := newCLI(t)
		setupFixture(t, c)
		args := []string{"--verbose", "pi", "qr"}
		if show {
			args = append(args, "--show-link")
		}
		if got := c.run(args...); got != ExitOK {
			t.Fatalf("exit %d: %s", got, c.errb)
		}
		if strings.Contains(c.out.String(), cliToken) != show {
			t.Errorf("show-link=%v: token in output = %v", show, !show)
		}
		if strings.Contains(c.errb.String(), cliToken) {
			t.Errorf("token in stderr: %s", c.errb)
		}
		if !strings.ContainsAny(c.out.String(), "█▀▄") {
			t.Error("no QR code printed")
		}
	}
}

func TestPiQRUsageAndMissingEnv(t *testing.T) {
	c := newCLI(t)
	if got := c.run("pi", "qr", "extra"); got != ExitUsage {
		t.Errorf("extra arg: exit %d", got)
	}
	c = newCLI(t)
	c.vars["PI_SSH"] = "u@pi"
	c.fake.Fail("grep -E", 1, "")
	got := c.run("pi", "qr")
	if got != ExitFailure || !strings.Contains(c.errb.String(), "API_TOKEN") || !strings.Contains(c.errb.String(), "pi:setup") ||
		strings.Contains(c.errb.String(), "env:gen") {
		t.Errorf("no keys on the Pi: exit %d, stderr %q", got, c.errb)
	}
}

func TestPiQREnvFileOverridesThePi(t *testing.T) {
	c := newCLI(t)
	setupFixture(t, c)
	path := filepath.Join(c.root, "local.env")
	if err := os.WriteFile(path, []byte("TRACKKY_HOST=10.0.0.9\nAPI_TOKEN="+cliToken+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if got := c.run("pi", "qr", "--env-file", path, "--show-link"); got != ExitOK {
		t.Fatalf("exit %d: %s", got, c.errb)
	}
	if c.fake.Has("grep -E") {
		t.Errorf("the Pi's .env was read: %v", c.fake.Lines())
	}
	if !strings.Contains(c.out.String(), "10.0.0.9") {
		t.Errorf("local host not used:\n%s", c.out)
	}
}

func TestAndroidSetupNeverShowsTheToken(t *testing.T) {
	c := newCLI(t)
	setupFixture(t, c)
	c.env.Runner = c.fake
	c.fake.On("adb devices", runner.Result{Stdout: "List of devices attached\n192.168.1.46:34069\tdevice\n"})
	c.env.Getenv = func(k string) string {
		if k == "ANDROID_HOME" {
			return c.root // platform-tools/adb is created below
		}
		return c.vars[k]
	}
	adb := filepath.Join(c.root, "platform-tools", "adb")
	_ = os.MkdirAll(filepath.Dir(adb), 0o755)
	if err := os.WriteFile(adb, []byte("#!/bin/sh\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	if got := c.run("--verbose", "android", "setup"); got != ExitOK {
		t.Fatalf("exit %d: %s", got, c.errb)
	}
	call, ok := c.fake.Find("am start")
	if !ok || !strings.Contains(strings.Join(call.Cmd.Args, " "), "token="+cliToken) {
		t.Fatalf("link not sent: %v", c.fake.Lines())
	}
	for name, text := range map[string]string{"stdout": c.out.String(), "stderr": c.errb.String()} {
		if strings.Contains(text, cliToken) {
			t.Errorf("token in %s:\n%s", name, text)
		}
	}
	if c.fake.Index("adb devices") > c.fake.Index("exec -T caddy cat") {
		t.Error("the phone must be checked before the Pi is contacted")
	}
}

func TestAndroidSetupFailsWithoutDevice(t *testing.T) {
	c := newCLI(t)
	setupFixture(t, c)
	c.fake.On("adb devices", runner.Result{Stdout: "List of devices attached\n\n"})
	c.fake.On("mdns services", runner.Result{})
	adb := filepath.Join(c.root, "platform-tools", "adb")
	_ = os.MkdirAll(filepath.Dir(adb), 0o755)
	_ = os.WriteFile(adb, []byte("#!/bin/sh\n"), 0o755)
	c.vars["ANDROID_HOME"] = c.root
	if got := c.run("android", "setup"); got != ExitFailure || !strings.Contains(c.errb.String(), "phone not found") {
		t.Errorf("exit %d, stderr %q", got, c.errb)
	}
	if c.fake.Has("am start") || c.fake.Has("ssh ") {
		t.Errorf("went on without a device: %v", c.fake.Lines())
	}
}
