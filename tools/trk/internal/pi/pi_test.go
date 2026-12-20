package pi

import (
	"bytes"
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"trackky/tools/trk/internal/hint"
	"trackky/tools/trk/internal/runner"
	"trackky/tools/trk/internal/ui"
)

// clock is a fake clock: Sleep advances Now, so waits finish instantly.
type clock struct{ t time.Time }

func (c *clock) Now() time.Time        { return c.t }
func (c *clock) Sleep(d time.Duration) { c.t = c.t.Add(d) }

type env struct {
	cfg  *Config
	fake *runner.Fake
	out  *bytes.Buffer
	repo string
}

func newEnv(t *testing.T) *env {
	t.Helper()
	repo := t.TempDir()
	for _, p := range []string{"deploy/docker-compose.yml", "deploy/Caddyfile", "deploy/systemd/trackky-backup.service", "deploy/systemd/trackky-backup.timer", "deploy/systemd/trackky-admin-agent.service"} {
		full := filepath.Join(repo, p)
		_ = os.MkdirAll(filepath.Dir(full), 0o755)
		content := "x"
		if strings.HasSuffix(p, "trackky-admin-agent.service") {
			content = "[Service]\nExecStart=@STACK_DIR@/trk pi agent --dir @STACK_DIR@\n"
		} else if strings.HasSuffix(p, ".service") {
			content = "[Service]\nExecStart=@STACK_DIR@/trk backup --dir @STACK_DIR@\n"
		}
		if err := os.WriteFile(full, []byte(content), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	fake := &runner.Fake{}
	// Defaults for a healthy Pi.
	fake.On("echo $HOME", runner.Result{Stdout: "/home/feferoni\n"})
	fake.On("remote get-url origin", runner.Result{Stdout: "git@example.com:me/trackky.git\n"})
	fake.On("git -C "+repo+" rev-parse --short HEAD", runner.Result{Stdout: "abc1234\n"})
	fake.On("git -C "+repo+" describe", runner.Result{Stdout: "v1-abc1234\n"})
	fake.On("docker image inspect --format {{.Id}}", runner.Result{Stdout: "sha256:localid\n"})
	fake.On("ps -q trackky-server", runner.Result{Stdout: "healthy\n"})
	fake.On("port caddy 8443", runner.Result{Stdout: "rc=0\nhttp=200\n" + `{"status":"ok","counts":{"events":3}}`})
	fake.On((&Config{PiRepo: "~/git/trackky"}).compose("ps"), runner.Result{Stdout: "NAME STATUS\ntrackky-server healthy\n"})
	// Caddy: the shipped config differs from the applied one, and a reload works.
	fake.On(".caddy-applied", runner.Result{Stdout: fpNew + "\n\n"})
	fake.On("caddy reload", runner.Result{Stdout: "reloaded\n"})
	out := &bytes.Buffer{}
	clk := &clock{t: time.Unix(1_700_000_000, 0)}
	cfg := &Config{
		Repo: repo, SSH: "feferoni@192.168.1.250", PiRepo: "~/git/trackky",
		R: fake, UI: &ui.UI{Out: out, Now: clk.Now}, Out: out,
		Sleep: clk.Sleep, Now: clk.Now, Wait: 20 * time.Second, Rand: bytes.NewReader(bytes.Repeat([]byte{7}, 200)),
	}
	return &env{cfg: cfg, fake: fake, out: out, repo: repo}
}

const (
	fpOld = "1111111111111111111111111111111111111111111111111111111111111111"
	fpNew = "2222222222222222222222222222222222222222222222222222222222222222"
)

func (e *env) sshCalls() []string {
	var out []string
	for _, l := range e.fake.Lines() {
		if strings.HasPrefix(l, "ssh ") {
			out = append(out, l)
		}
	}
	return out
}

func TestDeployHappyPath(t *testing.T) {
	e := newEnv(t)
	e.fake.On("ssh -o BatchMode=yes -o ConnectTimeout=10 feferoni@192.168.1.250 cat ~/git/trackky/deploy/release.env", runner.Result{Stdout: "TRACKKY_TAG=old1111\n"})
	if err := e.cfg.Deploy(context.Background(), DeployOpts{}); err != nil {
		t.Fatalf("deploy: %v\n%s", err, e.out)
	}
	order := []string{
		"git -C " + e.repo + " status --porcelain",
		"mise run server:test",
		"mise run tools:test",
		"test -f ~/git/trackky/deploy/.env",
		"-t trackky-server:abc1234",
		"-t trackky-grafana:abc1234",
		"-f deploy/admin/Dockerfile -t trackky-admin:abc1234",
		"docker save trackky-server:abc1234 | zstd -T0 -q | ssh",
		"docker save trackky-grafana:abc1234 | zstd -T0 -q | ssh",
		"docker save trackky-admin:abc1234 | zstd -T0 -q | ssh",
		"go build",
		"rsync -a --exclude=.env --exclude=release.env",
		"cat > ~/git/trackky/deploy/release.env.tmp",
		"up -d --remove-orphans",
		"ps -q trackky-server",
		"port caddy 8443",
		"systemctl --user restart trackky-admin-agent.service",
	}
	last := -1
	for _, want := range order {
		i := e.fake.Index(want)
		if i < 0 {
			t.Fatalf("no call containing %q\n%s", want, strings.Join(e.fake.Lines(), "\n"))
		}
		if i < last {
			t.Errorf("%q ran before an earlier step (index %d < %d)", want, i, last)
		}
		last = i
	}
	rel, _ := e.fake.Find("cat > ~/git/trackky/deploy/release.env.tmp")
	if rel.Stdin != "TRACKKY_TAG=abc1234\nPREVIOUS_TAG=old1111\n" {
		t.Errorf("release.env = %q", rel.Stdin)
	}
	for _, line := range e.fake.Lines() {
		if strings.Contains(line, "pull") || strings.Contains(line, "compose build") {
			t.Errorf("the Pi must not pull or build: %s", line)
		}
	}
	rs, _ := e.fake.Find("rsync")
	if !strings.Contains(rs.Text, "feferoni@192.168.1.250:~/git/trackky/deploy/") {
		t.Errorf("rsync target: %s", rs.Text)
	}
	text := e.out.String()
	for _, want := range []string{"✓ check the working tree", "NAME STATUS", `"status":"ok"`, "deployed abc1234"} {
		if !strings.Contains(text, want) {
			t.Errorf("output lacks %q:\n%s", want, text)
		}
	}
}

func TestDeployRefusesDirtyTree(t *testing.T) {
	e := newEnv(t)
	e.fake.On("status --porcelain", runner.Result{Stdout: " M server/x.go\n"})
	err := e.cfg.Deploy(context.Background(), DeployOpts{})
	if err == nil || !strings.Contains(err.Error(), "--dirty") {
		t.Fatalf("err = %v", err)
	}
	if e.fake.Has("buildx") || e.fake.Has("ssh") {
		t.Error("built or contacted the Pi despite a dirty tree")
	}
}

func TestDeployDirtyFlagTagsDirty(t *testing.T) {
	e := newEnv(t)
	e.fake.On("status --porcelain", runner.Result{Stdout: " M server/x.go\n"})
	if err := e.cfg.Deploy(context.Background(), DeployOpts{Dirty: true, SkipTests: true}); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	if !e.fake.Has("-t trackky-server:abc1234-dirty") {
		t.Error("image tag lacks -dirty")
	}
	rel, _ := e.fake.Find("cat > ~/git/trackky/deploy/release.env.tmp")
	if !strings.HasPrefix(rel.Stdin, "TRACKKY_TAG=abc1234-dirty") {
		t.Errorf("release.env = %q", rel.Stdin)
	}
}

func TestDeploySkipTests(t *testing.T) {
	e := newEnv(t)
	if err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true}); err != nil {
		t.Fatal(err)
	}
	if e.fake.Has("mise run") {
		t.Error("tests ran with --skip-tests")
	}
}

func TestDeployStopsWhenTestsFail(t *testing.T) {
	e := newEnv(t)
	e.fake.Fail("mise run server:test", 1, "FAIL")
	err := e.cfg.Deploy(context.Background(), DeployOpts{})
	if err == nil || !strings.Contains(err.Error(), "server:test") {
		t.Fatalf("err = %v", err)
	}
	if e.fake.Has("buildx") || e.fake.Has("ssh") {
		t.Error("continued after failing tests")
	}
}

func TestDeploySkipsTransferWhenPiHasImage(t *testing.T) {
	e := newEnv(t)
	// Remote answers with the same ID as local for the server image only.
	e.fake.On("ssh -o BatchMode=yes -o ConnectTimeout=10 feferoni@192.168.1.250 docker image inspect --format '{{.Id}}' trackky-server:abc1234", runner.Result{Stdout: "sha256:localid\n"})
	e.fake.On("docker image inspect --format '{{.Id}}' trackky-grafana", runner.Result{ExitCode: 1}).Times = 1 // not there yet
	if err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true}); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	if e.fake.Has("docker save trackky-server") {
		t.Error("server image was transferred although the Pi has it")
	}
	if !e.fake.Has("docker save trackky-grafana") {
		t.Error("grafana image was not transferred")
	}
	if !strings.Contains(e.out.String(), "already has trackky-server:abc1234") {
		t.Errorf("no skip message:\n%s", e.out)
	}
}

func TestDeployDifferentRemoteIDTransfers(t *testing.T) {
	e := newEnv(t)
	e.fake.On("ssh -o BatchMode=yes -o ConnectTimeout=10 feferoni@192.168.1.250 docker image inspect", runner.Result{Stdout: "sha256:other\n"})
	if err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true}); err != nil {
		t.Fatal(err)
	}
	if !e.fake.Has("docker save trackky-server") {
		t.Error("image with a different ID was not transferred")
	}
}

func TestDeployTransferFailure(t *testing.T) {
	e := newEnv(t)
	e.fake.Fail("docker save trackky-server:abc1234 | zstd", 1, "ssh: connection reset")
	err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true})
	if err == nil || !strings.Contains(err.Error(), "ssh") {
		t.Fatalf("err = %v", err)
	}
	if e.fake.Has("up -d") {
		t.Error("started the stack after a failed transfer")
	}
}

func TestDeployBuildFailure(t *testing.T) {
	e := newEnv(t)
	e.fake.Fail("-t trackky-grafana", 1, "grafana build broke")
	err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true})
	if err == nil || !strings.Contains(err.Error(), "grafana build broke") {
		t.Fatalf("err = %v", err)
	}
	if e.fake.Has("docker save") {
		t.Error("shipped after a build failure")
	}
}

func TestDeployNotSetUp(t *testing.T) {
	e := newEnv(t)
	e.fake.Fail("test -f ~/git/trackky/deploy/.env", 1, "")
	err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true})
	if err == nil || !strings.Contains(err.Error(), "pi:setup") {
		t.Fatalf("err = %v", err)
	}
	if e.fake.Has("buildx") {
		t.Error("built before checking the Pi")
	}
}

func TestDeploySSHUnreachable(t *testing.T) {
	e := newEnv(t)
	e.fake.Fail("test -f ~/git/trackky/deploy/.env", 255, "ssh: Connection timed out")
	err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true})
	if err == nil || !strings.Contains(err.Error(), "cannot reach the Pi") {
		t.Fatalf("err = %v", err)
	}
}

func TestDeployUnhealthyShowsLogsAndRollback(t *testing.T) {
	e := newEnv(t)
	e.fake.Rules = append([]*runner.Rule{{Match: "ps -q trackky-server", Result: runner.Result{Stdout: "starting\n"}}}, e.fake.Rules...)
	e.fake.On("logs --no-color --tail 50 trackky-server", runner.Result{Stdout: "migration failed: boom\n"})
	err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true})
	if !errors.Is(err, ErrDeployFailed) {
		t.Fatalf("err = %v", err)
	}
	text := e.out.String()
	for _, want := range []string{"migration failed: boom", "last 50 log lines: caddy", "last 50 log lines: grafana", RollbackCommand, "did not become healthy within 20s"} {
		if !strings.Contains(text, want) {
			t.Errorf("output lacks %q:\n%s", want, text)
		}
	}
}

func TestDeployCaddyNotServing(t *testing.T) {
	e := newEnv(t)
	e.fake.Rules = append([]*runner.Rule{{Match: "port caddy 8443", Result: runner.Result{ExitCode: 22}}}, e.fake.Rules...)
	err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true})
	if !errors.Is(err, ErrDeployFailed) || !strings.Contains(err.Error(), "caddy is not") {
		t.Fatalf("err = %v", err)
	}
}

// The Caddyfile is a bind-mounted file, so `compose up -d` does not recreate caddy when only it
// changed: deploy must reload it itself, after the stack is up and before it reports healthy.
func TestDeployReloadsCaddyWhenItsConfigChanged(t *testing.T) {
	e := newEnv(t)
	if err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true}); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	up, reload, probe, record := e.fake.Index("up -d --remove-orphans"), e.fake.Index("caddy reload --config /etc/caddy/Caddyfile"), e.fake.Index("port caddy 8443"), e.fake.Index("printf %s "+fpNew)
	if reload < 0 || reload < up || reload > probe {
		t.Fatalf("reload must run after up and before the health probe (up %d, reload %d, probe %d):\n%s", up, reload, probe, strings.Join(e.fake.Lines(), "\n"))
	}
	if record < reload {
		t.Errorf("the applied fingerprint must be recorded after the reload (reload %d, record %d)", reload, record)
	}
	if !strings.Contains(e.out.String(), "caddy config changed: reloaded") {
		t.Errorf("output does not say caddy was reloaded:\n%s", e.out)
	}
}

func TestDeployLeavesCaddyAloneWhenItsConfigIsUnchanged(t *testing.T) {
	e := newEnv(t)
	e.fake.Rules = append([]*runner.Rule{{Match: ".caddy-applied", Result: runner.Result{Stdout: fpNew + "\n" + fpNew + "\n"}}}, e.fake.Rules...)
	if err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true}); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	if e.fake.Has("caddy reload") || e.fake.Has("restart caddy") || e.fake.Has("printf %s") {
		t.Errorf("caddy was touched although its config is unchanged:\n%s", strings.Join(e.fake.Lines(), "\n"))
	}
	if !strings.Contains(e.out.String(), "caddy config unchanged") {
		t.Errorf("output lacks the unchanged note:\n%s", e.out)
	}
}

func TestDeployCaddyReload(t *testing.T) {
	cases := []struct {
		name    string
		rule    runner.Result
		wantErr string // "" means the deploy succeeds
		wantOut string
	}{
		{"restarted when the container sees an old file", runner.Result{Stdout: "restarted\n"}, "", "caddy config changed: restarted"},
		{"reload fails", runner.Result{ExitCode: 1, Stderr: "adapting config: unexpected token"}, "caddy did not accept its new config", "last 50 log lines: caddy"},
		{"unexpected output", runner.Result{Stdout: "???\n"}, "caddy did not accept its new config", ""},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			e := newEnv(t)
			e.fake.Rules = append([]*runner.Rule{{Match: "caddy reload", Result: tc.rule}}, e.fake.Rules...)
			err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true})
			if tc.wantErr == "" {
				if err != nil {
					t.Fatalf("%v\n%s", err, e.out)
				}
			} else {
				if !errors.Is(err, ErrDeployFailed) || !strings.Contains(err.Error(), tc.wantErr) {
					t.Fatalf("err = %v", err)
				}
				if e.fake.Has("printf %s "+fpNew) || e.fake.Has("port caddy 8443") {
					t.Error("recorded the config as applied, or probed health, after a failed reload")
				}
			}
			if !strings.Contains(e.out.String(), tc.wantOut) {
				t.Errorf("output lacks %q:\n%s", tc.wantOut, e.out)
			}
		})
	}
}

func TestDeployComposeUpFailure(t *testing.T) {
	e := newEnv(t)
	e.fake.Fail("up -d --remove-orphans", 1, "port is already allocated")
	err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true})
	if !errors.Is(err, ErrDeployFailed) || !strings.Contains(e.out.String(), RollbackCommand) {
		t.Fatalf("err = %v\n%s", err, e.out)
	}
}

func TestValidateConfig(t *testing.T) {
	tests := []struct {
		name    string
		mutate  func(c *Config)
		wantErr string
	}{
		{"no ssh", func(c *Config) { c.SSH = "" }, "PI_SSH is not set"},
		{"no repo", func(c *Config) { c.PiRepo = "" }, "PI_REPO"},
		{"odd ssh", func(c *Config) { c.SSH = "user@host;rm -rf" }, "unexpected characters"},
		{"odd repo", func(c *Config) { c.PiRepo = "~/x y" }, "unexpected characters"},
		{"option injection", func(c *Config) { c.SSH = "-oProxyCommand=x" }, "must not start"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			e := newEnv(t)
			tt.mutate(e.cfg)
			for name, fn := range map[string]func() error{
				"deploy":   func() error { return e.cfg.Deploy(context.Background(), DeployOpts{}) },
				"rollback": func() error { return e.cfg.Rollback(context.Background()) },
				"status":   func() error { return e.cfg.Status(context.Background()) },
				"logs":     func() error { return e.cfg.Logs(context.Background(), "") },
				"setup":    func() error { return e.cfg.Setup(context.Background()) },
			} {
				err := fn()
				if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
					t.Errorf("%s: err = %v, want %q", name, err, tt.wantErr)
				}
			}
			if len(e.fake.Calls) != 0 {
				t.Errorf("ran commands with a bad config: %v", e.fake.Lines())
			}
		})
	}
}

func TestNextRelease(t *testing.T) {
	tests := []struct{ name, cur, tag, want string }{
		{"first release", "", "a1", "TRACKKY_TAG=a1\n"},
		{"second release", "TRACKKY_TAG=a1\n", "b2", "TRACKKY_TAG=b2\nPREVIOUS_TAG=a1\n"},
		{"third release", "TRACKKY_TAG=b2\nPREVIOUS_TAG=a1\n", "c3", "TRACKKY_TAG=c3\nPREVIOUS_TAG=b2\n"},
		{"redeploy same tag keeps previous", "TRACKKY_TAG=b2\nPREVIOUS_TAG=a1\n", "b2", "TRACKKY_TAG=b2\nPREVIOUS_TAG=a1\n"},
		{"garbage", "###\nfoo\n", "a1", "TRACKKY_TAG=a1\n"},
	}
	for _, tt := range tests {
		if got := NextRelease(tt.cur, tt.tag); got != tt.want {
			t.Errorf("%s: got %q, want %q", tt.name, got, tt.want)
		}
	}
}

func TestRollback(t *testing.T) {
	e := newEnv(t)
	e.fake.On("cat ~/git/trackky/deploy/release.env", runner.Result{Stdout: "TRACKKY_TAG=bad2222\nPREVIOUS_TAG=good111\n"})
	if err := e.cfg.Rollback(context.Background()); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	rel, ok := e.fake.Find("cat > ~/git/trackky/deploy/release.env.tmp")
	if !ok || rel.Stdin != "TRACKKY_TAG=good111\nPREVIOUS_TAG=bad2222\n" {
		t.Errorf("release.env write: %+v", rel)
	}
	if !e.fake.Has("up -d --remove-orphans") || !e.fake.Has("port caddy 8443") {
		t.Error("rollback did not restart and verify")
	}
	if e.fake.Has("buildx") || e.fake.Has("docker save") {
		t.Error("rollback must not build or ship")
	}
}

func TestRollbackWithoutPrevious(t *testing.T) {
	e := newEnv(t)
	e.fake.On("cat ~/git/trackky/deploy/release.env", runner.Result{Stdout: "TRACKKY_TAG=a1\n"})
	err := e.cfg.Rollback(context.Background())
	if err == nil || !strings.Contains(err.Error(), "no previous release") {
		t.Fatalf("err = %v", err)
	}
	if e.fake.Has("up -d") {
		t.Error("restarted without a target")
	}
}

func TestRollbackImageGoneAdmin(t *testing.T) {
	e := newEnv(t)
	e.fake.On("cat ~/git/trackky/deploy/release.env", runner.Result{Stdout: "TRACKKY_TAG=b\nPREVIOUS_TAG=a\n"})
	e.fake.Fail("docker image inspect --format '{{.Id}}' trackky-admin:a", 1, "no such image")
	err := e.cfg.Rollback(context.Background())
	if err == nil || !strings.Contains(err.Error(), "trackky-admin:a is not on the Pi") {
		t.Fatalf("err = %v", err)
	}
}

func TestDeployAdminBuildFailure(t *testing.T) {
	e := newEnv(t)
	e.fake.Fail("-t trackky-admin", 1, "admin build broke")
	if err := e.cfg.Deploy(context.Background(), DeployOpts{}); err == nil {
		t.Fatal("deploy succeeded although the admin image did not build")
	}
	if e.fake.Has("up -d") || e.fake.Has("docker save") {
		t.Error("shipped or started after a failed build")
	}
}

func TestRollbackImageGone(t *testing.T) {
	e := newEnv(t)
	e.fake.On("cat ~/git/trackky/deploy/release.env", runner.Result{Stdout: "TRACKKY_TAG=b\nPREVIOUS_TAG=a\n"})
	e.fake.Fail("docker image inspect --format '{{.Id}}' trackky-server:a", 1, "no such image")
	err := e.cfg.Rollback(context.Background())
	if err == nil || !strings.Contains(err.Error(), "not on the Pi") {
		t.Fatalf("err = %v", err)
	}
	if e.fake.Has("release.env.tmp") {
		t.Error("switched release.env although the image is gone")
	}
}

func TestRollbackRejectsOddTag(t *testing.T) {
	e := newEnv(t)
	e.fake.On("cat ~/git/trackky/deploy/release.env", runner.Result{Stdout: "TRACKKY_TAG=b\nPREVIOUS_TAG=a;rm -rf x\n"})
	if err := e.cfg.Rollback(context.Background()); err == nil {
		t.Fatal("odd tag accepted")
	}
	if e.fake.Has("up -d") {
		t.Error("started with an unusable tag")
	}
}

func TestStatus(t *testing.T) {
	e := newEnv(t)
	e.fake.On("cat ~/git/trackky/deploy/release.env", runner.Result{Stdout: "TRACKKY_TAG=b\nPREVIOUS_TAG=a\n"})
	if err := e.cfg.Status(context.Background()); err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"release: b (previous: a)", "trackky-server healthy"} {
		if !strings.Contains(e.out.String(), want) {
			t.Errorf("output lacks %q:\n%s", want, e.out)
		}
	}
	if !e.fake.Has(e.cfg.compose("ps")) {
		t.Error("status did not run compose ps in the install dir")
	}
}

func TestStatusReportsHealthForBothHosts(t *testing.T) {
	ok := "rc=0\nhttp=200\n" + `{"status":"ok"}`
	tests := []struct {
		name         string
		remote       string // probe output for TRACKKY_REMOTE_HOST
		wantRemote   string
		wantHome     string
		homeOverride string
	}{
		{"remote unset", "nohost\n", "health (remote): not configured", "health (home): ok", ""},
		{"remote healthy", ok, "health (remote): ok", "health (home): ok", ""},
		{"remote unreachable", "rc=7\nhttp=000\n", "health (remote): FAILED (curl exit 7)", "health (home): ok", ""},
		{"home down, remote up", ok, "health (remote): ok", "health (home): FAILED (curl exit 28)", "rc=28\nhttp=000\n"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			e := newEnv(t)
			e.fake.On("cat ~/git/trackky/deploy/release.env", runner.Result{Stdout: "TRACKKY_TAG=b\n"})
			// Rules are matched first-to-last: the remote probe is the only script naming TRACKKY_REMOTE_HOST.
			rules := []*runner.Rule{{Match: "s/^TRACKKY_REMOTE_HOST=//p", Result: runner.Result{Stdout: tt.remote}}}
			if tt.homeOverride != "" {
				rules = append(rules, &runner.Rule{Match: "s/^TRACKKY_HOST=//p", Result: runner.Result{Stdout: tt.homeOverride}})
			}
			e.fake.Rules = append(rules, e.fake.Rules...)
			if err := e.cfg.Status(context.Background()); err != nil {
				t.Fatal(err)
			}
			for _, want := range []string{tt.wantHome, tt.wantRemote} {
				if !strings.Contains(e.out.String(), want) {
					t.Errorf("output lacks %q:\n%s", want, e.out)
				}
			}
		})
	}
}

func TestStatusProbeSSHFailureIsReported(t *testing.T) {
	e := newEnv(t)
	e.fake.On("cat ~/git/trackky/deploy/release.env", runner.Result{Stdout: "TRACKKY_TAG=b\n"})
	e.fake.Rules = append([]*runner.Rule{{Match: "port caddy 8443", Result: runner.Result{ExitCode: 255}}}, e.fake.Rules...)
	if err := e.cfg.Status(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(e.out.String(), "health (home): ssh error") {
		t.Errorf("output:\n%s", e.out)
	}
}

func TestLogs(t *testing.T) {
	e := newEnv(t)
	if err := e.cfg.Logs(context.Background(), "caddy"); err != nil {
		t.Fatal(err)
	}
	if !e.fake.Has("logs --no-color --tail 100 caddy") {
		t.Errorf("calls: %v", e.fake.Lines())
	}
	if err := e.cfg.Logs(context.Background(), ""); err != nil {
		t.Fatal(err)
	}
	if !e.fake.Has("logs --no-color --tail 100") {
		t.Error("no all-services call")
	}
	if err := e.cfg.Logs(context.Background(), "caddy;rm"); err == nil {
		t.Error("bad service name accepted")
	}
	if err := e.cfg.Logs(context.Background(), "../x"); err == nil {
		t.Error("bad service name accepted")
	}
}

// ---- setup

func setupFake(e *env) {
	e.fake.On("ssh -o BatchMode=yes -o ConnectTimeout=10 feferoni@192.168.1.250 cd ~/git/trackky/deploy && pwd", runner.Result{Stdout: "/home/feferoni/git/trackky/deploy\n"})
	e.fake.On("awk", runner.Result{Stdout: "TRACKKY_HOST\nAPI_TOKEN\nGRAFANA_ADMIN_PASSWORD\nHTTPS_PORT\nVERSION\n"})
	e.fake.Fail("systemctl is-enabled", 1, "")
}

const stack = "~/git/trackky/deploy"

func TestSetupKeepsExistingEnvUntouched(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	if err := e.cfg.Setup(context.Background()); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	for _, bad := range []string{"mv ", "cp ", "set -C", "cat > " + stack + "/.env", "rm "} {
		if e.fake.Has(bad) {
			t.Errorf("setup ran %q: %v", bad, e.sshCalls())
		}
	}
	text := e.out.String()
	if !strings.Contains(text, "keys set: TRACKKY_HOST, API_TOKEN, GRAFANA_ADMIN_PASSWORD, HTTPS_PORT") {
		t.Errorf("keys not listed:\n%s", text)
	}
	if !strings.Contains(text, "VERSION") {
		t.Errorf("unused key VERSION not flagged:\n%s", text)
	}
	if !strings.Contains(text, "Next: mise run pi:deploy") {
		t.Errorf("no next step:\n%s", text)
	}
	if e.fake.Has("sudo ") && !e.fake.Has("sudo apt") {
		t.Error("setup ran sudo")
	}
}

func TestSetupNeverPrintsOrSendsSecretsInArgs(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	e.cfg.GenerateEnv = true
	e.fake.Fail("test -f ~/git/trackky/deploy/.env", 1, "")
	if err := e.cfg.Setup(context.Background()); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	gen, ok := e.fake.Find("set -C && cat > ~/git/trackky/deploy/.env")
	if !ok {
		t.Fatalf("no generated .env write: %v", e.sshCalls())
	}
	if !strings.Contains(gen.Stdin, "TRACKKY_HOST=192.168.1.250\n") || !strings.Contains(gen.Stdin, "API_TOKEN="+strings.Repeat("07", 32)+"\n") {
		t.Errorf("generated content wrong (host from PI_SSH, 32-byte token):\n%s", strings.ReplaceAll(gen.Stdin, strings.Repeat("07", 32), "<token>"))
	}
	secret := strings.Repeat("07", 24)
	for _, l := range e.fake.Lines() {
		if strings.Contains(l, secret) {
			t.Fatalf("a secret is in a command line: %s", l)
		}
	}
	if strings.Contains(e.out.String(), secret) || strings.Contains(e.out.String(), strings.Repeat("07", 32)) {
		t.Error("a secret was printed")
	}
}

func TestSetupKeepsExistingEnv(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	if err := e.cfg.Setup(context.Background()); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	if e.fake.Has("mv -n") || e.fake.Has("set -C") {
		t.Errorf("touched an existing .env: %v", e.sshCalls())
	}
	if !strings.Contains(e.out.String(), "exists, keeping it") {
		t.Error("no keep message")
	}
}

func TestSetupIsIdempotent(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	for i := 0; i < 2; i++ {
		if err := e.cfg.Setup(context.Background()); err != nil {
			t.Fatalf("run %d: %v", i, err)
		}
	}
	for _, l := range e.fake.Lines() {
		if strings.Contains(l, "rm ") || strings.Contains(l, "--force") {
			t.Errorf("destructive command: %s", l)
		}
	}
}

func TestSetupMissingRequiredKeys(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	e.fake.Rules = append([]*runner.Rule{{Match: "awk", Result: runner.Result{Stdout: "TRACKKY_HOST\nAPI_TOKEN=\n"}}}, e.fake.Rules...)
	err := e.cfg.Setup(context.Background())
	if err == nil || !strings.Contains(err.Error(), "API_TOKEN") || !strings.Contains(err.Error(), "GRAFANA_ADMIN_PASSWORD") {
		t.Fatalf("err = %v", err)
	}
}

func TestSetupMissingTools(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	e.fake.Fail("zstd --version", 127, "zstd: command not found")
	e.fake.Fail("rsync --version", 127, "")
	err := e.cfg.Setup(context.Background())
	if err == nil {
		t.Fatal("missing tools not reported")
	}
	for _, want := range []string{"zstd, rsync", "sudo apt install -y zstd rsync", "never runs sudo"} {
		if !strings.Contains(err.Error(), want) {
			t.Errorf("error lacks %q: %v", want, err)
		}
	}
	if e.fake.Has("mkdir") {
		t.Error("continued after missing tools")
	}
}

func TestSetupMissingDocker(t *testing.T) {
	e := newEnv(t)
	e.fake.Fail("docker --version", 127, "")
	e.fake.Fail("docker compose version", 127, "")
	err := e.cfg.Setup(context.Background())
	if err == nil || !strings.Contains(err.Error(), "get.docker.com") {
		t.Fatalf("err = %v", err)
	}
}

func TestSetupSSHUnreachable(t *testing.T) {
	e := newEnv(t)
	e.fake.Fail("feferoni@192.168.1.250 true", 255, "Permission denied (publickey)")
	err := e.cfg.Setup(context.Background())
	if err == nil || !strings.Contains(err.Error(), "cannot ssh") {
		t.Fatalf("err = %v", err)
	}
}

func TestSetupCreatesReleaseEnvButNoDirectory(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	if err := e.cfg.Setup(context.Background()); err != nil {
		t.Fatal(err)
	}
	if e.fake.Has("mkdir -p ~/git") || e.fake.Has("chmod 700") {
		t.Errorf("setup created or chmod-ed the checkout: %v", e.sshCalls())
	}
	if !e.fake.Has("test -f ~/git/trackky/deploy/release.env || : > ~/git/trackky/deploy/release.env") {
		t.Error("release.env not created")
	}
}

func TestSetupStopsWhenCheckoutIsMissing(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	e.fake.Fail("test -d "+stack, 1, "")
	err := e.cfg.Setup(context.Background())
	want := "/home/feferoni/git/trackky/deploy does not exist on the Pi. Clone the repo there first, then run setup again:\n" +
		hint.Format(hint.Pi("feferoni@192.168.1.250", "git clone git@example.com:me/trackky.git /home/feferoni/git/trackky"), hint.PC(e.repo, "mise run pi:setup"))
	if err == nil || err.Error() != want {
		t.Fatalf("err = %v\nwant %s", err, want)
	}
	if e.fake.Has("set -C") {
		t.Error("generated an .env")
	}
}

func TestSetupMissingEnvIsAnErrorWithTheTwoChoices(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	e.fake.Fail("test -f "+stack+"/.env", 1, "")
	err := e.cfg.Setup(context.Background())
	if err == nil {
		t.Fatal("no error")
	}
	want := "/home/feferoni/git/trackky/deploy/.env does not exist on the Pi, and setup does not create settings silently. Pick one:\n" +
		"1. Generate it with fresh secrets. A phone that is already set up then needs the new token: afterwards run mise run pi:qr and scan it.\n" +
		hint.Format(hint.PC(e.repo, "mise run pi:setup -- --generate-env")) + "\n" +
		"2. Write it yourself on the Pi (.env.example in the repo lists every key).\n" +
		hint.Format(hint.Pi("feferoni@192.168.1.250", "$EDITOR /home/feferoni/git/trackky/deploy/.env"))
	if err.Error() != want {
		t.Errorf("error:\n%s\nwant:\n%s", err, want)
	}
	if e.fake.Has("set -C") || e.fake.Has("cat > "+stack+"/.env") {
		t.Errorf("wrote an .env anyway: %v", e.sshCalls())
	}
}

func TestSetupGenerateEnvNeverOverwrites(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	e.cfg.GenerateEnv = true
	e.fake.Fail("test -f "+stack+"/.env", 1, "")
	if err := e.cfg.Setup(context.Background()); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	gen, ok := e.fake.Find("umask 077 && set -C && cat > " + stack + "/.env")
	if !ok || gen.Stdin == "" {
		t.Fatalf("no noclobber write: %v", e.sshCalls())
	}
	if !strings.Contains(e.out.String(), "new API token") {
		t.Errorf("no warning about the phone:\n%s", e.out)
	}
	// With the file present, --generate-env changes nothing.
	e2 := newEnv(t)
	setupFake(e2)
	e2.cfg.GenerateEnv = true
	if err := e2.cfg.Setup(context.Background()); err != nil {
		t.Fatal(err)
	}
	if e2.fake.Has("set -C") {
		t.Error("--generate-env wrote over an existing .env")
	}
}

func TestDeployNotesCheckoutDiffers(t *testing.T) {
	e := newEnv(t)
	e.fake.On("status --porcelain --untracked-files=no deploy/", runner.Result{Stdout: " M deploy/docker-compose.yml\n"})
	if err := e.cfg.Deploy(context.Background(), DeployOpts{Dirty: true, SkipTests: true}); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	out := e.out.String()
	if !strings.Contains(out, "the Pi's checkout differs from the deployed files. To make it match, run:\nOn the Pi (ssh feferoni@192.168.1.250):  git -C /home/feferoni/git/trackky pull") {
		t.Errorf("no checkout-differs line:\n%s", out)
	}
	if !e.fake.Has("git -C ~/git/trackky status --porcelain") {
		t.Errorf("status not asked in the checkout: %v", e.sshCalls())
	}
}

func TestDeployQuietWhenCheckoutMatches(t *testing.T) {
	e := newEnv(t)
	if err := e.cfg.Deploy(context.Background(), DeployOpts{Dirty: true, SkipTests: true}); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	if strings.Contains(e.out.String(), "differs") {
		t.Errorf("unexpected note:\n%s", e.out)
	}
}

func TestEveryRemoteCommandUsesTheDeployFolder(t *testing.T) {
	e := newEnv(t)
	if err := e.cfg.Deploy(context.Background(), DeployOpts{Dirty: true, SkipTests: true}); err != nil {
		t.Fatal(err)
	}
	rs, _ := e.fake.Find("rsync")
	if !strings.Contains(rs.Text, "feferoni@192.168.1.250:"+stack+"/") {
		t.Errorf("rsync target: %s", rs.Text)
	}
	assertComposeInDeployFolder(t, e)
	e = newEnv(t)
	setupFake(e)
	if err := e.cfg.Setup(context.Background()); err != nil {
		t.Fatal(err)
	}
	assertComposeInDeployFolder(t, e)
}

func assertComposeInDeployFolder(t *testing.T, e *env) {
	t.Helper()
	for _, l := range e.sshCalls() {
		if strings.HasSuffix(l, "docker compose version") {
			continue // the tool check, not a stack command
		}
		if strings.Contains(l, "docker compose") && !strings.Contains(l, "cd "+stack+" && docker compose") {
			t.Errorf("compose command not run from the deploy folder: %s", l)
		}
	}
}

func TestSetupInstallsBackupTimerPointingAtTheDeployFolder(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	if err := e.cfg.Setup(context.Background()); err != nil {
		t.Fatal(err)
	}
	ag, ok := e.fake.Find("cat > ~/.config/systemd/user/trackky-admin-agent.service")
	if !ok || !strings.Contains(ag.Stdin, "ExecStart=/home/feferoni/git/trackky/deploy/trk pi agent --dir /home/feferoni/git/trackky/deploy") || strings.Contains(ag.Stdin, "@STACK_DIR@") {
		t.Errorf("admin helper unit not written or not rendered: %q", ag.Stdin)
	}
	if !e.fake.Has("systemctl --user enable trackky-admin-agent.service") {
		t.Error("admin helper not enabled")
	}
	if !e.fake.Has("mkdir -p admin-spool/requests admin-spool/results admin-spool/link admin-state env-backups") {
		t.Error("spool directories not created")
	}
	svc, ok := e.fake.Find("cat > ~/.config/systemd/user/trackky-backup.service")
	if !ok {
		t.Fatalf("service unit not written: %v", e.sshCalls())
	}
	if !strings.Contains(svc.Stdin, "ExecStart=/home/feferoni/git/trackky/deploy/trk backup --dir /home/feferoni/git/trackky/deploy") || strings.Contains(svc.Stdin, "@STACK_DIR@") {
		t.Errorf("unit not rendered:\n%s", svc.Stdin)
	}
	if !e.fake.Has(`export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}"; systemctl --user daemon-reload && systemctl --user enable --now trackky-backup.timer`) {
		t.Error("timer not enabled")
	}
	if !e.fake.Has("cat > ~/.config/systemd/user/trackky-backup.timer") {
		t.Error("timer unit not written")
	}
}

func TestSetupTimerFailureIsAWarning(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	e.fake.Fail("systemctl --user", 1, "Failed to connect to bus")
	e.fake.Fail("loginctl", 1, "denied")
	if err := e.cfg.Setup(context.Background()); err != nil {
		t.Fatalf("setup failed on a timer problem: %v", err)
	}
	for _, want := range []string{"could not enable the backup timer", "to enable it by hand, run:\nOn the Pi (ssh feferoni@192.168.1.250):  export XDG_RUNTIME_DIR=",
		"On the Pi (ssh feferoni@192.168.1.250):  sudo loginctl enable-linger $USER", "To fix that, run:\nOn the Pi (ssh feferoni@192.168.1.250):  sudo loginctl enable-linger $USER"} {
		if !strings.Contains(e.out.String(), want) {
			t.Errorf("no warning %q:\n%s", want, e.out)
		}
	}
}

func TestSetupWarnsAboutOldSystemTimer(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	e.fake.Rules = append([]*runner.Rule{{Match: "systemctl is-enabled", Result: runner.Result{Stdout: "enabled\n"}}}, e.fake.Rules...)
	if err := e.cfg.Setup(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(e.out.String(), "older system-wide trackky-backup.timer") {
		t.Errorf("no warning:\n%s", e.out)
	}
}

func TestRenderUnit(t *testing.T) {
	got, err := RenderUnit("A=@STACK_DIR@ B=@STACK_DIR@/x", "/home/pi/git/trackky/deploy")
	if err != nil || got != "A=/home/pi/git/trackky/deploy B=/home/pi/git/trackky/deploy/x" {
		t.Errorf("got %q, %v", got, err)
	}
	for _, bad := range []string{"", "relative/dir", "/home/a b", "/home/a;x", "/home/$HOME"} {
		if _, err := RenderUnit("@STACK_DIR@", bad); err == nil {
			t.Errorf("dir %q accepted", bad)
		}
	}
}

func TestHostOf(t *testing.T) {
	for in, want := range map[string]string{"user@192.168.1.5": "192.168.1.5", "pi.local": "pi.local", "a@b@c": "b@c"} {
		if got := hostOf(in); got != want {
			t.Errorf("hostOf(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestPollTimesOut(t *testing.T) {
	e := newEnv(t)
	calls := 0
	err := e.cfg.poll(context.Background(), 10*time.Second, func() bool { calls++; return false })
	if !errors.Is(err, errTimeout) || calls < 3 || calls > 7 {
		t.Errorf("err = %v after %d calls", err, calls)
	}
}

func TestPollStopsOnCancel(t *testing.T) {
	e := newEnv(t)
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if err := e.cfg.poll(ctx, time.Hour, func() bool { return false }); !errors.Is(err, context.Canceled) {
		t.Errorf("err = %v", err)
	}
}

func TestPiSSHNotSetNamesThePCFile(t *testing.T) {
	e := newEnv(t)
	e.cfg.SSH = ""
	want := "PI_SSH is not set. Put it in the PC file " + e.repo + "/mise.local.toml (see mise.local.toml.example next to it):\n" +
		"  [env]\n  PI_SSH = \"user@pi-address\""
	if err := e.cfg.Setup(context.Background()); err == nil || err.Error() != want {
		t.Fatalf("err = %v\nwant %s", err, want)
	}
}

func TestDeployMissingEnvSaysRunSetupOnThePC(t *testing.T) {
	e := newEnv(t)
	e.fake.Fail("test -f ~/git/trackky/deploy/.env", 1, "")
	err := e.cfg.Deploy(context.Background(), DeployOpts{SkipTests: true})
	want := "/home/feferoni/git/trackky/deploy/.env does not exist on the Pi. Set the Pi up first:\nOn the PC (in " + e.repo + "):  mise run pi:setup"
	if err == nil || err.Error() != want {
		t.Fatalf("err = %v\nwant %s", err, want)
	}
}

func TestMissingPiToolsSaysWhereToInstall(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	e.fake.Fail("zstd --version", 1, "")
	err := e.cfg.Setup(context.Background())
	want := "missing on the Pi: zstd. Install them on the Pi (trk never runs sudo itself):\n" +
		"On the Pi (ssh feferoni@192.168.1.250):  sudo apt install -y zstd\n" +
		"Then run setup again:\nOn the PC (in " + e.repo + "):  mise run pi:setup"
	if err == nil || !strings.Contains(err.Error(), want) {
		t.Fatalf("err = %v\nwant %s", err, want)
	}
}

func TestNoOldStyleHintsLeft(t *testing.T) {
	var checked int
	err := filepath.WalkDir("..", func(path string, d os.DirEntry, err error) error {
		if err != nil || d.IsDir() || !strings.HasSuffix(path, ".go") || strings.HasSuffix(path, "_test.go") {
			return err
		}
		b, err := os.ReadFile(path)
		if err != nil {
			return err
		}
		checked++
		for _, old := range []string{"on the Pi run:", "Either run: trk", "run: trk ", "`trk pi", "`trk android"} {
			if strings.Contains(string(b), old) {
				t.Errorf("%s still has the hand-written hint %q: build it with the hint package", path, old)
			}
		}
		return nil
	})
	if err != nil || checked < 10 {
		t.Fatalf("checked %d files: %v", checked, err)
	}
}

func TestDeployAdminHelperRestartFailureIsAWarning(t *testing.T) {
	e := newEnv(t)
	e.fake.On("ssh -o BatchMode=yes -o ConnectTimeout=10 feferoni@192.168.1.250 cat ~/git/trackky/deploy/release.env", runner.Result{Stdout: "TRACKKY_TAG=old1111\n"})
	e.fake.Fail("trackky-admin-agent", 5, "Unit not found")
	if err := e.cfg.Deploy(context.Background(), DeployOpts{}); err != nil {
		t.Fatalf("deploy failed on a helper problem: %v\n%s", err, e.out)
	}
	if !strings.Contains(e.out.String(), "could not restart the admin helper") || !strings.Contains(e.out.String(), "deployed abc1234") {
		t.Errorf("no warning, or deploy did not finish:\n%s", e.out)
	}
}

func TestSetupAdminHelperEnableFailureIsAWarning(t *testing.T) {
	e := newEnv(t)
	setupFake(e)
	e.fake.Fail("enable trackky-admin-agent.service", 1, "Failed to connect to bus")
	if err := e.cfg.Setup(context.Background()); err != nil {
		t.Fatalf("setup failed on a helper problem: %v", err)
	}
	if !strings.Contains(e.out.String(), "could not enable the admin helper") {
		t.Errorf("no warning:\n%s", e.out)
	}
}
