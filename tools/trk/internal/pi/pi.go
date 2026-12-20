// Package pi builds on the PC and ships to the Raspberry Pi over ssh: deploy, rollback, status,
// logs and first-time setup. Every remote action is one ssh command through the Runner.
package pi

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"trackky/tools/trk/internal/build"
	"trackky/tools/trk/internal/envfile"
	"trackky/tools/trk/internal/hint"
	"trackky/tools/trk/internal/runner"
	"trackky/tools/trk/internal/ui"
)

// Services whose logs are shown when a deploy fails.
var diagnoseServices = []string{"caddy-init", "trackky-server", "caddy", "grafana", "trackky-admin"}

// RollbackCommand is what a failed deploy tells the user to run.
const RollbackCommand = "mise run pi:rollback"

// Config is everything the Pi commands need.
type Config struct {
	Repo        string // repo checkout on this machine
	SSH         string // user@host of the Pi
	PiRepo      string // git checkout on the Pi (PI_REPO; ~ is expanded by the Pi's shell); the stack runs from PiRepo/deploy
	Host        string // TRACKKY_HOST for a newly generated .env (default: the host part of SSH)
	GenerateEnv bool   // setup: create the Pi's .env with fresh secrets when it is missing
	Wait        time.Duration

	R     runner.Runner
	UI    *ui.UI
	Out   io.Writer
	Sleep func(time.Duration)
	Now   func() time.Time
	Rand  io.Reader

	piHome string // the Pi's $HOME, read once (see absPiRepo)
}

var pathRe = regexp.MustCompile(`^[A-Za-z0-9@._:/~-]+$`)
var serviceRe = regexp.MustCompile(`^[a-z0-9-]+$`)

func (c *Config) validate() error {
	if c.SSH == "" {
		return fmt.Errorf("PI_SSH is not set. Put it in the PC file %s/mise.local.toml (see mise.local.toml.example next to it):\n  [env]\n  PI_SSH = \"user@pi-address\"", c.Repo)
	}
	if c.PiRepo == "" {
		return fmt.Errorf("PI_REPO is not set. It is set in the PC file %s/mise.toml; put it back there, or override it in mise.local.toml", c.Repo)
	}
	if strings.HasPrefix(c.SSH, "-") {
		return errors.New("PI_SSH must not start with '-'")
	}
	for name, v := range map[string]string{"PI_SSH": c.SSH, "PI_REPO": c.PiRepo} {
		if v != "" && !pathRe.MatchString(v) {
			return fmt.Errorf("%s contains unexpected characters", name)
		}
	}
	return nil
}

func (c *Config) ssh(ctx context.Context, script string, stdin io.Reader) (runner.Result, error) {
	return c.R.Run(ctx, runner.Cmd{Name: "ssh", Args: sshArgs(c.SSH, script), Stdin: stdin})
}

func sshArgs(target, script string) []string {
	return []string{"-o", "BatchMode=yes", "-o", "ConnectTimeout=10", target, script}
}

// stackDir is where the stack runs on the Pi: the deploy folder of the checkout. .env, release.env,
// docker-compose.yml and the Caddyfile live here and nowhere else.
func (c *Config) stackDir() string { return c.PiRepo + "/deploy" }

// pcLine and piLine are hint lines for this PC checkout and for the Pi.
func (c *Config) pcLine(cmd string) hint.Line { return hint.PC(c.Repo, cmd) }
func (c *Config) piLine(cmd string) hint.Line { return hint.Pi(c.SSH, cmd) }

// absPiRepo is PI_REPO with a leading ~ expanded to the Pi's home, for hints the user copies. The home is
// asked once over the existing ssh connection; if that fails the path is left as configured.
func (c *Config) absPiRepo(ctx context.Context) string {
	if c.PiRepo != "~" && !strings.HasPrefix(c.PiRepo, "~/") {
		return c.PiRepo
	}
	if c.piHome == "" {
		if res, err := c.ssh(ctx, "echo $HOME", nil); err == nil {
			c.piHome = strings.TrimSpace(res.Stdout)
		}
	}
	if c.piHome == "" {
		return c.PiRepo
	}
	return c.piHome + strings.TrimPrefix(c.PiRepo, "~")
}

func (c *Config) absStackDir(ctx context.Context) string { return c.absPiRepo(ctx) + "/deploy" }

// originURL is the PC checkout's origin, for the "clone it on the Pi" hint.
func (c *Config) originURL(ctx context.Context) string {
	res, err := c.R.Run(ctx, runner.Cmd{Name: "git", Args: []string{"-C", c.Repo, "remote", "get-url", "origin"}})
	if url := strings.TrimSpace(res.Stdout); err == nil && url != "" {
		return url
	}
	return "<the repo's git url>"
}

// composeBase is `docker compose` with the stack's files, to run inside the stack directory.
func (c *Config) composeBase() string {
	return "docker compose --env-file .env --env-file release.env -f docker-compose.yml"
}

func (c *Config) compose(args string) string {
	return fmt.Sprintf("cd %s && %s %s", c.stackDir(), c.composeBase(), args)
}

func (c *Config) now() time.Time {
	if c.Now != nil {
		return c.Now()
	}
	return time.Now()
}

func (c *Config) sleep(d time.Duration) {
	if c.Sleep != nil {
		c.Sleep(d)
		return
	}
	time.Sleep(d)
}

func (c *Config) wait() time.Duration {
	if c.Wait > 0 {
		return c.Wait
	}
	return 120 * time.Second
}

// ---- release.env

// ParseRelease returns TRACKKY_TAG and PREVIOUS_TAG from release.env content.
func ParseRelease(content string) (tag, prev string) {
	m := envfile.Parse(strings.NewReader(content))
	return m["TRACKKY_TAG"], m["PREVIOUS_TAG"]
}

// NextRelease returns release.env content for deploying newTag on top of current. The tag that
// was live before becomes PREVIOUS_TAG; redeploying the live tag keeps the old PREVIOUS_TAG.
func NextRelease(current, newTag string) string {
	tag, prev := ParseRelease(current)
	if tag != "" && tag != newTag {
		prev = tag
	}
	out := "TRACKKY_TAG=" + newTag + "\n"
	if prev != "" {
		out += "PREVIOUS_TAG=" + prev + "\n"
	}
	return out
}

func (c *Config) readRelease(ctx context.Context) (string, error) {
	res, err := c.ssh(ctx, fmt.Sprintf("cat %s/release.env 2>/dev/null || true", c.stackDir()), nil)
	return res.Stdout, err
}

func (c *Config) writeRelease(ctx context.Context, content string) error {
	_, err := c.ssh(ctx, fmt.Sprintf("cat > %[1]s/release.env.tmp && mv %[1]s/release.env.tmp %[1]s/release.env", c.stackDir()), strings.NewReader(content))
	return err
}

// ---- deploy

// DeployOpts are the flags of `pi deploy`.
type DeployOpts struct {
	Dirty     bool
	SkipTests bool
}

// ErrDeployFailed is returned (after diagnostics were printed) when the new release is not healthy.
var ErrDeployFailed = errors.New("deploy failed")

// Deploy builds arm64 images here, ships them and the deploy bundle to the Pi, and starts them.
func (c *Config) Deploy(ctx context.Context, o DeployOpts) error {
	if err := c.validate(); err != nil {
		return err
	}
	var info build.Info
	if err := c.UI.Step("check the working tree", func() (err error) {
		info, err = build.GitInfo(ctx, c.R, c.Repo)
		if err != nil {
			return err
		}
		if info.Dirty && !o.Dirty {
			return fmt.Errorf("the working tree has uncommitted changes. Commit them, or deploy them anyway (the image tag gets -dirty):\n%s", hint.Format(c.pcLine("mise run pi:deploy -- --dirty")))
		}
		c.UI.Infof("tag %s, version %s", info.Tag, info.Version)
		return nil
	}); err != nil {
		return err
	}
	if !o.SkipTests {
		for _, task := range []string{"server:test", "tools:test"} {
			if err := c.UI.Step("unit tests ("+task+")", func() error { return c.runTask(ctx, task) }); err != nil {
				return err
			}
		}
	}
	if err := c.UI.Step("check the Pi is set up", func() error {
		if _, err := c.ssh(ctx, fmt.Sprintf("test -f %s/.env", c.stackDir()), nil); err != nil {
			var ee *runner.ExitError
			if errors.As(err, &ee) && ee.Code == 1 {
				return fmt.Errorf("%s/.env does not exist on the Pi. Set the Pi up first:\n%s", c.absStackDir(ctx), hint.Format(c.pcLine("mise run pi:setup")))
			}
			return fmt.Errorf("cannot reach the Pi over ssh (%s): %w", c.SSH, err)
		}
		return nil
	}); err != nil {
		return err
	}
	if err := c.UI.Step("build trackky-server for "+build.Platform, func() error { return build.ServerArm64(ctx, c.R, c.Repo, info) }); err != nil {
		return err
	}
	if err := c.UI.Step("build trackky-grafana for "+build.Platform, func() error { return build.GrafanaArm64(ctx, c.R, c.Repo, info) }); err != nil {
		return err
	}
	if err := c.UI.Step("build trackky-admin for "+build.Platform, func() error { return build.AdminArm64(ctx, c.R, c.Repo, info) }); err != nil {
		return err
	}
	for _, ref := range []string{build.ServerImage(info.Tag), build.GrafanaImage(info.Tag), build.AdminImage(info.Tag)} {
		if err := c.UI.Step("ship "+ref, func() error { return c.shipImage(ctx, ref) }); err != nil {
			return err
		}
	}
	if err := c.UI.Step("ship the deploy bundle to "+c.stackDir(), func() error { return c.shipBundle(ctx) }); err != nil {
		return err
	}
	if err := c.UI.Step("set release "+info.Tag, func() error {
		cur, err := c.readRelease(ctx)
		if err != nil {
			return err
		}
		return c.writeRelease(ctx, NextRelease(cur, info.Tag))
	}); err != nil {
		return err
	}
	if err := c.startAndVerify(ctx, info.Tag); err != nil {
		return err
	}
	c.restartAgent(ctx)
	c.noteCheckoutDiffers(ctx)
	return nil
}

// restartAgent (re)starts the admin helper on the new binary. A problem is a warning: the stack is healthy.
func (c *Config) restartAgent(ctx context.Context) {
	if _, err := c.ssh(ctx, restartAgent, nil); err != nil {
		c.UI.Warnf("could not restart the admin helper (is it installed? run pi:setup): %v", err)
	}
}

// noteCheckoutDiffers prints one info line when the deploy overwrote tracked files of the Pi's
// checkout. Not an error: the files are the ones this PC just built from.
func (c *Config) noteCheckoutDiffers(ctx context.Context) {
	res, err := c.ssh(ctx, fmt.Sprintf("git -C %s status --porcelain --untracked-files=no deploy/", c.PiRepo), nil)
	if err != nil || strings.TrimSpace(res.Stdout) == "" {
		return
	}
	c.UI.Infof("the Pi's checkout differs from the deployed files. To make it match, run:\n%s", hint.Format(c.piLine("git -C "+c.absPiRepo(ctx)+" pull")))
}

func (c *Config) runTask(ctx context.Context, task string) error {
	var buf bytes.Buffer
	_, err := c.R.Run(ctx, runner.Cmd{Name: "mise", Args: []string{"run", task}, Dir: c.Repo, Stdout: &buf, Stderr: &buf})
	if err != nil {
		fmt.Fprint(c.Out, tail(buf.String(), 40))
		return fmt.Errorf("mise run %s failed. Fix the tests, or deploy without them:\n%s", task, hint.Format(c.pcLine("mise run pi:deploy -- --skip-tests")))
	}
	return nil
}

func tail(s string, n int) string {
	lines := strings.Split(strings.TrimRight(s, "\n"), "\n")
	if len(lines) > n {
		lines = lines[len(lines)-n:]
	}
	return strings.Join(lines, "\n") + "\n"
}

func (c *Config) localImageID(ctx context.Context, ref string) (string, error) {
	res, err := c.R.Run(ctx, runner.Cmd{Name: "docker", Args: []string{"image", "inspect", "--format", "{{.Id}}", ref}})
	return strings.TrimSpace(res.Stdout), err
}

func (c *Config) remoteImageID(ctx context.Context, ref string) (string, error) {
	res, err := c.ssh(ctx, fmt.Sprintf("docker image inspect --format '{{.Id}}' %s", ref), nil)
	return strings.TrimSpace(res.Stdout), err
}

// shipImage copies a local image to the Pi unless the Pi already has that exact image ID.
func (c *Config) shipImage(ctx context.Context, ref string) error {
	local, err := c.localImageID(ctx, ref)
	if err != nil {
		return fmt.Errorf("image %s not found locally: %w", ref, err)
	}
	if local == "" {
		return fmt.Errorf("image %s has no ID", ref)
	}
	if remote, err := c.remoteImageID(ctx, ref); err == nil && remote == local {
		c.UI.Infof("the Pi already has %s (%s), skipping", ref, shortID(local))
		return nil
	}
	err = c.R.Pipeline(ctx, []runner.Cmd{
		{Name: "docker", Args: []string{"save", ref}},
		{Name: "zstd", Args: []string{"-T0", "-q"}},
		{Name: "ssh", Args: sshArgs(c.SSH, "zstd -d -q | docker load")},
	})
	if err != nil {
		return fmt.Errorf("docker save | zstd | ssh docker load: %w", err)
	}
	if _, err := c.remoteImageID(ctx, ref); err != nil {
		return fmt.Errorf("%s is not on the Pi after the transfer: %w", ref, err)
	}
	return nil
}

func shortID(id string) string {
	id = strings.TrimPrefix(id, "sha256:")
	if len(id) > 12 {
		return id[:12]
	}
	return id
}

func (c *Config) shipBundle(ctx context.Context) error {
	stage, err := os.MkdirTemp("", "trk-bundle-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(stage)
	if err := build.Bundle(ctx, c.R, c.Repo, stage); err != nil {
		return err
	}
	const sshOpts = "ssh -o BatchMode=yes -o ConnectTimeout=10"
	if _, err = c.R.Run(ctx, runner.Cmd{Name: "rsync", Args: []string{
		"-a", "--exclude=.env", "--exclude=release.env", "--exclude=/Caddyfile",
		"-e", sshOpts,
		stage + "/", c.SSH + ":" + c.stackDir() + "/",
	}}); err != nil {
		return err
	}
	// The Caddyfile is bind-mounted into the caddy container as a single file. A normal rsync
	// replaces it with a new file (rename), and the container keeps seeing the old one. --inplace
	// rewrites the same file, so the running container sees the new content.
	_, err = c.R.Run(ctx, runner.Cmd{Name: "rsync", Args: []string{
		"-a", "--inplace", "-e", sshOpts,
		stage + "/Caddyfile", c.SSH + ":" + c.stackDir() + "/Caddyfile",
	}})
	return err
}

// caddyApplied is the file in the stack directory that holds the fingerprint of the Caddy config
// that was last loaded successfully.
const caddyApplied = ".caddy-applied"

var fingerprintRe = regexp.MustCompile(`^[0-9a-f]{64}$`)

// caddyFingerprintScript prints the fingerprint of the Caddy config as shipped, then the one last applied.
func (c *Config) caddyFingerprintScript() string {
	return `cd ` + c.stackDir() + ` && fp=$(sha256sum Caddyfile | cut -d' ' -f1); ` +
		`echo "$fp"; cat ` + caddyApplied + ` 2>/dev/null; echo`
}

// caddyReloadScript makes the running Caddy use the shipped config. Compose only recreates a
// container when its own config changes, so a changed Caddyfile is never picked up by `up -d`.
// Normally the container sees the new file and a validated reload applies it without dropping
// connections. If the container still sees an older file, it is restarted instead.
func (c *Config) caddyReloadScript() string {
	return `host=$(cd ` + c.stackDir() + ` && sha256sum Caddyfile | cut -d' ' -f1); ` +
		`seen=$(` + c.compose("exec -T caddy sha256sum /etc/caddy/Caddyfile") + ` | cut -d' ' -f1); ` +
		`if [ -n "$host" ] && [ "$host" = "$seen" ]; then ` +
		c.compose("exec -T caddy caddy reload --config /etc/caddy/Caddyfile") + ` >/dev/null && echo reloaded; ` +
		`else ` + c.compose("restart caddy") + ` >/dev/null && echo restarted; fi`
}

// reloadCaddy loads the shipped Caddy config when it differs from the one last applied.
func (c *Config) reloadCaddy(ctx context.Context) error {
	res, err := c.ssh(ctx, c.caddyFingerprintScript(), nil)
	if err != nil {
		return fmt.Errorf("cannot read the Caddy config fingerprint: %w", err)
	}
	lines := strings.Split(res.Stdout, "\n")
	fp := strings.TrimSpace(lines[0])
	if !fingerprintRe.MatchString(fp) {
		return fmt.Errorf("unexpected Caddy config fingerprint %q", truncate(fp))
	}
	if len(lines) > 1 && strings.TrimSpace(lines[1]) == fp {
		c.UI.Infof("caddy config unchanged")
		return nil
	}
	var how, last string
	if err := c.poll(ctx, 30*time.Second, func() bool {
		r, err := c.ssh(ctx, c.caddyReloadScript(), nil)
		how = strings.TrimSpace(r.Stdout)
		if err != nil || (how != "reloaded" && how != "restarted") {
			last = "no confirmation"
			if err != nil {
				last = truncate(err.Error())
			}
			return false
		}
		return true
	}); err != nil {
		return fmt.Errorf("caddy did not accept its new config (last: %s)", last)
	}
	if _, err := c.ssh(ctx, "printf %s "+fp+" > "+c.stackDir()+"/"+caddyApplied, nil); err != nil {
		return fmt.Errorf("cannot record the applied Caddy config: %w", err)
	}
	c.UI.Infof("caddy config changed: %s", how)
	return nil
}

// startAndVerify runs `compose up -d` on the Pi and waits for the release to be healthy.
func (c *Config) startAndVerify(ctx context.Context, tag string) error {
	if err := c.UI.Step("start the stack on the Pi", func() error {
		_, err := c.ssh(ctx, c.compose("up -d --remove-orphans"), nil)
		return err
	}); err != nil {
		return c.fail(ctx, err)
	}
	if err := c.UI.Step("reload caddy if its config changed", func() error { return c.reloadCaddy(ctx) }); err != nil {
		return c.fail(ctx, err)
	}
	var health string
	if err := c.UI.Step("wait for healthy (up to "+c.wait().String()+")", func() (err error) {
		health, err = c.waitHealthy(ctx)
		return err
	}); err != nil {
		return c.fail(ctx, err)
	}
	res, _ := c.ssh(ctx, c.compose("ps"), nil)
	fmt.Fprint(c.Out, res.Stdout)
	fmt.Fprintln(c.Out, strings.TrimSpace(health))
	fmt.Fprintf(c.Out, "deployed %s to %s\n", tag, c.SSH)
	return nil
}

// fail prints the logs of the services and the rollback command, then returns ErrDeployFailed.
func (c *Config) fail(ctx context.Context, cause error) error {
	fmt.Fprintf(c.Out, "\ndeploy failed: %v\n", cause)
	if res, err := c.ssh(ctx, c.compose("ps -a"), nil); err == nil {
		fmt.Fprint(c.Out, res.Stdout)
	}
	for _, svc := range diagnoseServices {
		fmt.Fprintf(c.Out, "--- last 50 log lines: %s ---\n", svc)
		res, _ := c.ssh(ctx, c.compose("logs --no-color --tail 50 "+svc), nil)
		fmt.Fprint(c.Out, res.Stdout)
	}
	fmt.Fprintf(c.Out, "\nto go back to the previous release: %s\n", RollbackCommand)
	return fmt.Errorf("%w: %v", ErrDeployFailed, cause)
}

// waitHealthy waits for the server container to be healthy and Caddy to serve /api/health,
// and returns the health JSON.
func (c *Config) waitHealthy(ctx context.Context) (string, error) {
	start := c.now()
	serverScript := c.compose("ps -q trackky-server") + ` | head -n 1 | xargs -r docker inspect -f '{{.State.Health.Status}}'`
	if err := c.poll(ctx, c.wait(), func() bool {
		res, err := c.ssh(ctx, serverScript, nil)
		return err == nil && strings.TrimSpace(res.Stdout) == "healthy"
	}); err != nil {
		return "", fmt.Errorf("trackky-server did not become healthy within %s", c.wait())
	}
	// Whatever is left of the overall budget, but at least 30 s.
	budget := c.wait() - c.now().Sub(start)
	if budget < 30*time.Second {
		budget = 30 * time.Second
	}
	var health, last string
	var noHost bool
	if err := c.poll(ctx, budget, func() bool {
		res, err := c.ssh(ctx, c.caddyScript("TRACKKY_HOST"), nil)
		if err != nil {
			last = "ssh error: " + truncate(err.Error())
			return false
		}
		r := parseCaddyProbe(res.Stdout)
		last = r.last
		if r.noHost {
			noHost = true
			return true
		}
		health = r.body
		return r.ok
	}); err != nil {
		return "", fmt.Errorf("caddy is not serving /api/health on the Pi (last: %s)", last)
	}
	if noHost {
		return "", errors.New("TRACKKY_HOST is not set in " + c.stackDir() + "/.env on the Pi")
	}
	return health, nil
}

// xdgRuntimeDir lets `systemctl --user` find the user bus in a non-interactive ssh session.
const xdgRuntimeDir = `export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}"; `

const userSystemctl = xdgRuntimeDir + "systemctl --user daemon-reload && systemctl --user enable --now trackky-backup.timer"

// caddyScript probes /api/health through Caddy on the Pi. Caddy only has sites for TRACKKY_HOST and
// TRACKKY_REMOTE_HOST, so the request carries that host (curl --resolve) while still connecting to
// loopback. key is the .env key holding the host. Output: "nohost" (key unset), or "rc=<curl exit>",
// "http=<code>" and then the body. Only that one key is read from the Pi's .env.
func (c *Config) caddyScript(key string) string {
	return `host=$(sed -n 's/^` + key + `=//p' ` + c.stackDir() + `/.env | head -n 1 | tr -d '"\r '); ` +
		`if [ -z "$host" ]; then echo nohost; exit 0; fi; ` +
		c.compose("port caddy 8443") + ` | sed 's/.*://' | { read -r p; p=${p:-443}; t=$(mktemp); ` +
		`code=$(curl -sk --max-time 3 -o "$t" -w '%{http_code}' --resolve "$host:$p:127.0.0.1" "https://$host:$p/api/health"); rc=$?; ` +
		`printf 'rc=%s\nhttp=%s\n' "$rc" "$code"; head -c 400 "$t"; rm -f "$t"; }`
}

type caddyProbe struct {
	ok, noHost bool
	body, last string
}

func parseCaddyProbe(out string) caddyProbe {
	if strings.TrimSpace(out) == "nohost" {
		return caddyProbe{noHost: true, last: "TRACKKY_HOST missing"}
	}
	lines := strings.SplitN(out, "\n", 3)
	if len(lines) < 3 || !strings.HasPrefix(lines[0], "rc=") || !strings.HasPrefix(lines[1], "http=") {
		return caddyProbe{last: "unexpected output: " + truncate(out)}
	}
	rc, code, body := strings.TrimPrefix(lines[0], "rc="), strings.TrimPrefix(lines[1], "http="), strings.TrimSpace(lines[2])
	if rc != "0" {
		return caddyProbe{last: "curl exit " + rc}
	}
	if code == "200" && strings.Contains(body, `"status":"ok"`) {
		return caddyProbe{ok: true, body: body}
	}
	if body == "" {
		body = "empty body"
	} else {
		body = "body " + truncate(body)
	}
	return caddyProbe{last: "HTTP " + code + ", " + body}
}

func truncate(s string) string {
	s = strings.TrimSpace(s)
	if len(s) > 200 {
		return s[:200]
	}
	return s
}

var errTimeout = errors.New("timeout")

func (c *Config) poll(ctx context.Context, limit time.Duration, ok func() bool) error {
	deadline := c.now().Add(limit)
	// Bounded even if the clock never advances (a broken fake clock must not hang forever).
	maxTries := int(limit/time.Second) + 10
	for try := 0; ; try++ {
		if ok() {
			return nil
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if !c.now().Before(deadline) || try >= maxTries {
			return errTimeout
		}
		c.sleep(2 * time.Second)
	}
}

// ---- rollback, status, logs

// Rollback switches release.env back to PREVIOUS_TAG and restarts the stack.
func (c *Config) Rollback(ctx context.Context) error {
	if err := c.validate(); err != nil {
		return err
	}
	var cur, target string
	if err := c.UI.Step("read the release history", func() error {
		content, err := c.readRelease(ctx)
		if err != nil {
			return err
		}
		cur, target = ParseRelease(content)
		if target == "" {
			return errors.New("no previous release is recorded on the Pi (release.env has no PREVIOUS_TAG)")
		}
		if !build.ValidTag(target) || (cur != "" && !build.ValidTag(cur)) {
			return fmt.Errorf("release.env has an unusable tag")
		}
		return nil
	}); err != nil {
		return err
	}
	if err := c.UI.Step("check the images of "+target+" are on the Pi", func() error {
		for _, ref := range []string{build.ServerImage(target), build.GrafanaImage(target), build.AdminImage(target)} {
			if _, err := c.remoteImageID(ctx, ref); err != nil {
				return fmt.Errorf("%s is not on the Pi (it was removed?): %w", ref, err)
			}
		}
		return nil
	}); err != nil {
		return err
	}
	if err := c.UI.Step("set release "+target, func() error {
		content := "TRACKKY_TAG=" + target + "\n"
		if cur != "" {
			content += "PREVIOUS_TAG=" + cur + "\n"
		}
		return c.writeRelease(ctx, content)
	}); err != nil {
		return err
	}
	return c.startAndVerify(ctx, target)
}

// Status prints the release tags and `docker compose ps` of the Pi.
func (c *Config) Status(ctx context.Context) error {
	if err := c.validate(); err != nil {
		return err
	}
	rel, err := c.readRelease(ctx)
	if err != nil {
		return err
	}
	tag, prev := ParseRelease(rel)
	fmt.Fprintf(c.Out, "release: %s (previous: %s)\n", orDash(tag), orDash(prev))
	res, err := c.ssh(ctx, c.compose("ps"), nil)
	fmt.Fprint(c.Out, res.Stdout)
	// Health through each host name Caddy serves. A failing probe is reported, not an error of status itself.
	for _, h := range []struct{ label, key string }{{"home", "TRACKKY_HOST"}, {"remote", "TRACKKY_REMOTE_HOST"}} {
		pr, perr := c.ssh(ctx, c.caddyScript(h.key), nil)
		if perr != nil {
			fmt.Fprintf(c.Out, "health (%s): ssh error: %s\n", h.label, truncate(perr.Error()))
			continue
		}
		r := parseCaddyProbe(pr.Stdout)
		switch {
		case r.noHost && h.key == "TRACKKY_REMOTE_HOST":
			fmt.Fprintln(c.Out, "health (remote): not configured (TRACKKY_REMOTE_HOST unset)")
		case r.noHost:
			fmt.Fprintf(c.Out, "health (%s): %s is not set in %s/.env on the Pi\n", h.label, h.key, c.stackDir())
		case r.ok:
			fmt.Fprintf(c.Out, "health (%s): ok %s\n", h.label, r.body)
		default:
			fmt.Fprintf(c.Out, "health (%s): FAILED (%s)\n", h.label, r.last)
		}
	}
	return err
}

func orDash(s string) string {
	if s == "" {
		return "-"
	}
	return s
}

// Logs prints the last 100 log lines of one service, or all.
func (c *Config) Logs(ctx context.Context, service string) error {
	if err := c.validate(); err != nil {
		return err
	}
	if service != "" && !serviceRe.MatchString(service) {
		return fmt.Errorf("bad service name %q", service)
	}
	res, err := c.ssh(ctx, c.compose(strings.TrimSpace("logs --no-color --tail 100 "+service)), nil)
	fmt.Fprint(c.Out, res.Stdout)
	return err
}

// ---- setup

// Setup prepares the Pi for deploys. It is safe to run again.
func (c *Config) Setup(ctx context.Context) error {
	if err := c.validate(); err != nil {
		return err
	}
	if err := c.UI.Step("check the Pi has the tools deploys need", func() error { return c.checkTools(ctx) }); err != nil {
		return err
	}
	if err := c.UI.Step("check "+c.stackDir()+" exists", func() error {
		if _, err := c.ssh(ctx, fmt.Sprintf("test -d %s", c.stackDir()), nil); err != nil {
			return fmt.Errorf("%s does not exist on the Pi. Clone the repo there first, then run setup again:\n%s",
				c.absStackDir(ctx), hint.Format(c.piLine("git clone "+c.originURL(ctx)+" "+c.absPiRepo(ctx)), c.pcLine("mise run pi:setup")))
		}
		return nil
	}); err != nil {
		return err
	}
	if err := c.UI.Step("settings file "+c.stackDir()+"/.env", func() error { return c.ensureEnv(ctx) }); err != nil {
		return err
	}
	if err := c.UI.Step("release.env", func() error {
		_, err := c.ssh(ctx, fmt.Sprintf("test -f %[1]s/release.env || : > %[1]s/release.env", c.stackDir()), nil)
		return err
	}); err != nil {
		return err
	}
	if err := c.UI.Step("backup timer", func() error { return c.installTimer(ctx) }); err != nil {
		return err
	}
	fmt.Fprintf(c.Out, "\nPi is ready. Next: mise run pi:deploy\n")
	return nil
}

type tool struct{ name, check, pkg string }

var requiredTools = []tool{
	{"docker", "docker --version", ""},
	{"docker compose", "docker compose version", "docker-compose-plugin"},
	{"zstd", "zstd --version", "zstd"},
	{"rsync", "rsync --version", "rsync"},
	{"curl", "curl --version", "curl"},
}

func (c *Config) checkTools(ctx context.Context) error {
	if _, err := c.ssh(ctx, "true", nil); err != nil {
		return fmt.Errorf("cannot ssh to %s with a key (BatchMode). Check that this works on the PC without a password prompt: ssh %s: %w", c.SSH, c.SSH, err)
	}
	var missing, pkgs []string
	for _, t := range requiredTools {
		if _, err := c.ssh(ctx, t.check, nil); err != nil {
			missing = append(missing, t.name)
			if t.pkg != "" {
				pkgs = append(pkgs, t.pkg)
			}
		}
	}
	if len(missing) == 0 {
		return nil
	}
	msg := "missing on the Pi: " + strings.Join(missing, ", ") + ". Install them on the Pi (trk never runs sudo itself):"
	var lines []hint.Line
	if len(pkgs) > 0 {
		lines = append(lines, c.piLine("sudo apt install -y "+strings.Join(pkgs, " ")))
	}
	if contains(missing, "docker") {
		lines = append(lines, c.piLine("curl -fsSL https://get.docker.com | sudo sh && sudo usermod -aG docker $USER"))
	}
	return errors.New(msg + "\n" + hint.Format(lines...) + "\nThen run setup again:\n" + hint.Format(c.pcLine("mise run pi:setup")))
}

func contains(s []string, v string) bool {
	for _, x := range s {
		if x == v {
			return true
		}
	}
	return false
}

// keysScript prints the names of the keys set in an env file, "NAME=" when the value is empty.
const keysAwk = `awk '/^[A-Za-z_][A-Za-z0-9_]*=/ { k=$0; sub(/=.*/, "", k); v=$0; sub(/^[^=]*=/, "", v); print k (v == "" ? "=" : "") }'`

func (c *Config) envKeys(ctx context.Context, path string) (envfile.Report, error) {
	res, err := c.ssh(ctx, fmt.Sprintf("%s %s", keysAwk, path), nil)
	if err != nil {
		return envfile.Report{}, err
	}
	m := map[string]string{}
	for _, line := range strings.Fields(res.Stdout) {
		if name, empty := strings.CutSuffix(line, "="); empty {
			m[name] = ""
		} else {
			m[line] = "set"
		}
	}
	return envfile.Check(m), nil
}

func (c *Config) ensureEnv(ctx context.Context) error {
	envPath := c.stackDir() + "/.env"
	_, err := c.ssh(ctx, "test -f "+envPath, nil)
	switch {
	case err == nil:
		c.UI.Infof("%s exists, keeping it", envPath)
	case !c.GenerateEnv:
		abs := c.absStackDir(ctx) + "/.env"
		return fmt.Errorf("%s does not exist on the Pi, and setup does not create settings silently. Pick one:\n"+
			"1. Generate it with fresh secrets. A phone that is already set up then needs the new token: afterwards run mise run pi:qr and scan it.\n%s\n"+
			"2. Write it yourself on the Pi (.env.example in the repo lists every key).\n%s",
			abs, hint.Format(c.pcLine("mise run pi:setup -- --generate-env")), hint.Format(c.piLine("$EDITOR "+abs)))
	default:
		c.UI.Warnf("generating fresh secrets: a phone that is already set up will need the new API token (mise run pi:qr shows it)")
		host := c.Host
		if host == "" {
			host = hostOf(c.SSH)
		}
		content, gerr := envfile.Generate(host, c.Rand)
		if gerr != nil {
			return gerr
		}
		if _, err := c.ssh(ctx, fmt.Sprintf("umask 077 && set -C && cat > %s", envPath), strings.NewReader(content)); err != nil {
			return fmt.Errorf("writing %s: %w", envPath, err)
		}
		c.UI.Infof("generated %s (mode 600) for host %s; API_TOKEN and GRAFANA_ADMIN_PASSWORD are inside, not printed", envPath, host)
		c.UI.Infof("to put the token into the app, show the setup QR code:\n%s", hint.Format(c.pcLine("mise run pi:qr")))
	}
	rep, err := c.envKeys(ctx, envPath)
	if err != nil {
		return err
	}
	c.UI.Infof("keys set: %s", strings.Join(rep.Present, ", "))
	if len(rep.Unknown) > 0 {
		c.UI.Warnf("keys trackky does not use (ignored): %s", strings.Join(rep.Unknown, ", "))
	}
	if len(rep.Missing) > 0 {
		return fmt.Errorf("%s lacks required keys: %s", envPath, strings.Join(rep.Missing, ", "))
	}
	return nil
}

func hostOf(sshTarget string) string {
	if _, h, ok := strings.Cut(sshTarget, "@"); ok {
		return h
	}
	return sshTarget
}

// ---- backup timer

var absRe = regexp.MustCompile(`^/[A-Za-z0-9._/-]+$`)

// RenderUnit fills the @STACK_DIR@ placeholder of a systemd unit template.
func RenderUnit(template, absDir string) (string, error) {
	if !absRe.MatchString(absDir) {
		return "", fmt.Errorf("stack directory %q has characters a systemd unit cannot take", absDir)
	}
	return strings.ReplaceAll(template, "@STACK_DIR@", absDir), nil
}

var unitFiles = []string{"trackky-backup.service", "trackky-backup.timer", agentUnit}

// agentUnit is the Pi admin helper's service unit (see internal/agent).
const agentUnit = "trackky-admin-agent.service"

// agentSystemctl enables the helper at login. It is started by pi:deploy, which ships the binary it runs.
const agentSystemctl = xdgRuntimeDir + "systemctl --user enable " + agentUnit

// restartAgent restarts the helper so it runs the binary that was just shipped.
const restartAgent = xdgRuntimeDir + "systemctl --user restart " + agentUnit

func (c *Config) installTimer(ctx context.Context) error {
	res, err := c.ssh(ctx, fmt.Sprintf("cd %s && pwd", c.stackDir()), nil)
	if err != nil {
		return err
	}
	absDir := strings.TrimSpace(res.Stdout)
	rendered := map[string]string{}
	for _, name := range unitFiles {
		b, err := os.ReadFile(filepath.Join(c.Repo, "deploy", "systemd", name))
		if err != nil {
			return err
		}
		if rendered[name], err = RenderUnit(string(b), absDir); err != nil {
			return err
		}
	}
	if _, err := c.ssh(ctx, "mkdir -p ~/.config/systemd/user", nil); err != nil {
		return err
	}
	for _, name := range unitFiles {
		if _, err := c.ssh(ctx, "cat > ~/.config/systemd/user/"+name, strings.NewReader(rendered[name])); err != nil {
			return err
		}
	}
	if _, err := c.ssh(ctx, userSystemctl, nil); err != nil {
		c.UI.Warnf("could not enable the backup timer (no user systemd session over ssh?): %v", err)
		lines := []hint.Line{c.piLine(userSystemctl)}
		if strings.Contains(err.Error(), "No medium found") || strings.Contains(err.Error(), "Failed to connect to bus") {
			lines = append(lines, c.piLine("sudo loginctl enable-linger $USER"))
		}
		c.UI.Warnf("to enable it by hand, run:\n%s", hint.Format(lines...))
	} else {
		c.UI.Infof("backup timer installed (user unit, nightly 03:15; runs %s/trk backup)", absDir)
	}
	if _, err := c.ssh(ctx, fmt.Sprintf("cd %s && umask 077 && mkdir -p admin-spool/requests admin-spool/results admin-spool/link admin-state env-backups", c.stackDir()), nil); err != nil {
		return err
	}
	if _, err := c.ssh(ctx, agentSystemctl, nil); err != nil {
		c.UI.Warnf("could not enable the admin helper (no user systemd session over ssh?): %v", err)
		c.UI.Warnf("to enable it by hand, run:\n%s", hint.Format(c.piLine(agentSystemctl)))
	} else {
		c.UI.Infof("admin helper installed (user unit %s; pi:deploy starts it)", agentUnit)
	}
	if _, err := c.ssh(ctx, `loginctl enable-linger "$USER"`, nil); err != nil {
		c.UI.Warnf("could not enable lingering, so the timer only runs while you are logged in. To fix that, run:\n%s", hint.Format(c.piLine("sudo loginctl enable-linger $USER")))
	}
	if _, err := c.ssh(ctx, "systemctl is-enabled trackky-backup.timer", nil); err == nil {
		c.UI.Warnf("an older system-wide trackky-backup.timer is enabled too, so backups would run twice. To turn it off, run:\n%s", hint.Format(c.piLine("sudo systemctl disable --now trackky-backup.timer")))
	}
	return nil
}
