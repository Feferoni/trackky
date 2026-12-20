// Package cli parses trk's command line and wires the commands to their packages.
package cli

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"

	"trackky/tools/trk/internal/android"
	"trackky/tools/trk/internal/backup"
	"trackky/tools/trk/internal/build"
	"trackky/tools/trk/internal/cainstall"
	"trackky/tools/trk/internal/dev"
	"trackky/tools/trk/internal/envfile"
	"trackky/tools/trk/internal/pi"
	"trackky/tools/trk/internal/runner"
	"trackky/tools/trk/internal/security"
	"trackky/tools/trk/internal/stack"
	"trackky/tools/trk/internal/ui"
)

// Env is everything trk takes from the outside world, so tests can replace it.
type Env struct {
	Getenv func(string) string
	Cwd    string
	Stdin  io.Reader
	Stdout io.Writer
	Stderr io.Writer
	Runner runner.Runner
	Now    func() time.Time
	Sleep  func(time.Duration)
	Rand   io.Reader    // nil: crypto/rand
	Net    security.Net // nil: the real network (security check)
	// ReadFile reads /proc/version to tell WSL; nil: os.ReadFile.
	ReadFile func(string) ([]byte, error)
}

// Exit codes.
const (
	ExitOK      = 0
	ExitFailure = 1
	ExitUsage   = 2
)

const usageText = `usage: trk [--verbose] <command>

Where it acts, what it does:
  pi deploy [--dirty] [--skip-tests]  build arm64 images here, ship them to the Pi, start them, check health
  pi rollback                         go back to the previous release on the Pi
  pi status | pi logs [service]       what runs on the Pi / its last 100 log lines
  pi ca                               SHA-256 fingerprint and expiry of Caddy's root CA (compare with the phone)
  pi qr [--show-link]                 QR code that sets the phone up (address, token, CA from the Pi's .env); the link only with --show-link
  pi setup [--generate-env] [--host H] first-time Pi setup (idempotent): checks, .env (kept; created only with --generate-env), backup timer
  pi agent [--dir D] | pi agent admin-password  the Pi admin helper (runs on the Pi, as a user service); admin-password reads a new admin page password from stdin
  env gen [--force] [--out F]         write .env with fresh secrets (never printed)
  backup | restore [--yes] <file>     database backup / restore in the compose stack (runs on the Pi too)
  docker build | build-pi | up | down | logs [service]
  android connect | install | logs    the phone over wireless adb (install/logs/setup: --release for the release app)
  android release                     signed, minified release APK (needs the keystore below)
  android keystore [--prompt] [--alg EC|RSA]  create the release keystore + ~/.config/trackky/release.properties
  android setup                       send the setup link to the phone over adb (same data as pi qr)
  android ca [--sha256 FP]            push the trackky root CA to the phone's Downloads and open its security settings
  ca windows [--sha256 FP]            from WSL: trust the trackky root CA in the Windows user's Trusted Root store (idempotent)
  full deploy --variant debug|release [--dirty] [--skip-tests]  phone + signing checks, pi deploy, then install the app
  security check [--only pc|pi|phone] [--json]  read-only PASS/WARN/FAIL report on the PC, the Pi and the phone (exit 1 on a FAIL)
  dev doctor [--offline] | dev deps   check this machine / report outdated dependencies

Settings come from the environment (mise sets them): PI_SSH, PI_REPO (the Pi's git checkout; the stack runs from PI_REPO/deploy), ANDROID_HOME.
--verbose prints every external command.
Exit codes: 0 ok, 1 failure, 2 usage.
`

type usageError struct{ msg string }

func (e usageError) Error() string { return e.msg }

func usagef(format string, a ...any) error { return usageError{fmt.Sprintf(format, a...)} }

// Run executes trk with args (without the program name) and returns the exit code.
func Run(args []string, env Env) int {
	if env.Getenv == nil {
		env.Getenv = func(string) string { return "" }
	}
	if env.Now == nil {
		env.Now = time.Now
	}
	args, verbose := stripVerbose(args)
	if env.Runner == nil {
		env.Runner = runner.Exec{}
	}
	if verbose {
		env.Runner = runner.Logging{Inner: env.Runner, W: env.Stderr}
	}
	err := dispatch(context.Background(), args, &env)
	switch {
	case err == nil:
		return ExitOK
	case errors.Is(err, flag.ErrHelp):
		fmt.Fprint(env.Stdout, usageText)
		return ExitOK
	}
	var ue usageError
	if errors.As(err, &ue) {
		fmt.Fprintf(env.Stderr, "trk: %v\n\n%s", ue, usageText)
		return ExitUsage
	}
	if !errors.Is(err, pi.ErrDeployFailed) && !errors.Is(err, dev.ErrChecksFailed) && !errors.Is(err, dev.ErrVulnerabilities) && !errors.Is(err, security.ErrFailed) {
		fmt.Fprintf(env.Stderr, "trk: %v\n", err)
	}
	return ExitFailure
}

func stripVerbose(args []string) ([]string, bool) {
	var out []string
	verbose := false
	for _, a := range args {
		if a == "--verbose" {
			verbose = true
			continue
		}
		out = append(out, a)
	}
	return out, verbose
}

func dispatch(ctx context.Context, args []string, env *Env) error {
	if len(args) == 0 {
		return usagef("missing command")
	}
	group, rest := args[0], args[1:]
	switch group {
	case "-h", "--help", "help":
		return flag.ErrHelp
	case "pi":
		return runPi(ctx, rest, env)
	case "env":
		return runEnv(rest, env)
	case "backup":
		return runBackup(ctx, rest, env)
	case "restore":
		return runRestore(ctx, rest, env)
	case "docker":
		return runDocker(ctx, rest, env)
	case "android":
		return runAndroid(ctx, rest, env)
	case "dev":
		return runDev(ctx, rest, env)
	case "full":
		return runFull(ctx, rest, env)
	case "security":
		return runSecurity(ctx, rest, env)
	case "ca":
		return runCA(ctx, rest, env)
	}
	return usagef("unknown command %q", group)
}

// parse parses flags that may appear before or after positional arguments.
func parse(fs *flag.FlagSet, args []string) ([]string, error) {
	fs.SetOutput(io.Discard)
	var pos []string
	for {
		if err := fs.Parse(args); err != nil {
			if errors.Is(err, flag.ErrHelp) {
				return nil, err
			}
			return nil, usagef("%v", err)
		}
		args = fs.Args()
		if len(args) == 0 {
			return pos, nil
		}
		pos = append(pos, args[0])
		args = args[1:]
	}
}

func noArgs(pos []string, cmd string) error {
	if len(pos) > 0 {
		return usagef("%s takes no arguments, got %q", cmd, strings.Join(pos, " "))
	}
	return nil
}

// repoRoot finds the checkout from the working directory.
func (e *Env) repoRoot() (string, error) {
	dir := e.Cwd
	for {
		if exists(filepath.Join(dir, "mise.toml")) && exists(filepath.Join(dir, "tools", "trk", "go.mod")) {
			return dir, nil
		}
		parent := filepath.Dir(dir)
		if parent == dir {
			return "", fmt.Errorf("not inside the trackky repo (no mise.toml with tools/trk above %s)", e.Cwd)
		}
		dir = parent
	}
}

func exists(p string) bool {
	_, err := os.Stat(p)
	return err == nil
}

// workDir is --dir if given, else the repo root, else the current directory (on the Pi).
func (e *Env) workDir(flagDir string) string {
	if flagDir != "" {
		abs, err := filepath.Abs(flagDir)
		if err == nil {
			return abs
		}
		return flagDir
	}
	if root, err := e.repoRoot(); err == nil {
		return root
	}
	return e.Cwd
}

func (e *Env) ui() *ui.UI {
	u := ui.New(e.Stdout)
	u.Now = e.Now
	return u
}

// ---- pi

func (e *Env) piConfig(host string, generateEnv bool) (*pi.Config, error) {
	root, err := e.repoRoot()
	if err != nil {
		return nil, err
	}
	if e.Getenv("PI_DIR") != "" {
		return nil, errors.New("PI_DIR is no longer used: set PI_REPO (the Pi's git checkout; the stack runs from PI_REPO/deploy) and remove PI_DIR from mise.toml, mise.local.toml and your environment")
	}
	piRepo := e.Getenv("PI_REPO")
	if piRepo == "" {
		piRepo = "~/git/trackky"
	}
	wait := 120 * time.Second
	if v := e.Getenv("TRK_WAIT_SECONDS"); v != "" {
		var n int
		if _, err := fmt.Sscanf(v, "%d", &n); err != nil || n < 1 {
			return nil, fmt.Errorf("TRK_WAIT_SECONDS must be a positive integer, got %q", v)
		}
		wait = time.Duration(n) * time.Second
	}
	return &pi.Config{
		Repo: root, SSH: e.Getenv("PI_SSH"), PiRepo: piRepo, Host: host, GenerateEnv: generateEnv, Wait: wait,
		R: e.Runner, UI: e.ui(), Out: e.Stdout, Sleep: e.Sleep, Now: e.Now, Rand: e.Rand,
	}, nil
}

func runPi(ctx context.Context, args []string, env *Env) error {
	if len(args) == 0 {
		return usagef("pi: missing command (deploy, rollback, status, logs, ca, qr, setup, agent)")
	}
	sub, rest := args[0], args[1:]
	if sub == "agent" { // runs on the Pi itself, no ssh
		return runAgent(ctx, rest, env)
	}
	fs := flag.NewFlagSet("pi "+sub, flag.ContinueOnError)
	var (
		dirty, skipTests bool
		host             string
		showLink         bool
		envFile          string
		generateEnv      bool
	)
	switch sub {
	case "deploy":
		fs.BoolVar(&dirty, "dirty", false, "deploy an uncommitted tree (tag gets -dirty)")
		fs.BoolVar(&skipTests, "skip-tests", false, "do not run the unit tests first")
	case "setup":
		fs.StringVar(&host, "host", "", "TRACKKY_HOST for a newly generated .env (default: host part of PI_SSH)")
		fs.BoolVar(&generateEnv, "generate-env", false, "create PI_REPO/deploy/.env with fresh secrets when it is missing (never overwrites)")
	case "qr":
		fs.BoolVar(&showLink, "show-link", false, "also print the setup link (it contains the API token)")
		fs.StringVar(&envFile, "env-file", "", "read TRACKKY_HOST, HTTPS_PORT and API_TOKEN from this local file instead of the Pi's .env (its token is not checked against the Pi)")
	case "rollback", "status", "logs", "ca":
	default:
		return usagef("pi: unknown command %q", sub)
	}
	pos, err := parse(fs, rest)
	if err != nil {
		return err
	}
	if sub == "logs" {
		if len(pos) > 1 {
			return usagef("pi logs takes at most one service name")
		}
	} else if err := noArgs(pos, "pi "+sub); err != nil {
		return err
	}
	cfg, err := env.piConfig(host, generateEnv)
	if err != nil {
		return err
	}
	switch sub {
	case "deploy":
		return cfg.Deploy(ctx, pi.DeployOpts{Dirty: dirty, SkipTests: skipTests})
	case "rollback":
		return cfg.Rollback(ctx)
	case "status":
		return cfg.Status(ctx)
	case "ca":
		return cfg.CA(ctx)
	case "qr":
		return cfg.QR(ctx, envFile, showLink)
	case "logs":
		svc := ""
		if len(pos) == 1 {
			svc = pos[0]
		}
		return cfg.Logs(ctx, svc)
	default:
		return cfg.Setup(ctx)
	}
}

// ---- env

func runEnv(args []string, env *Env) error {
	if len(args) == 0 || args[0] != "gen" {
		return usagef("env: expected `env gen`")
	}
	fs := flag.NewFlagSet("env gen", flag.ContinueOnError)
	force := fs.Bool("force", false, "overwrite an existing file")
	out := fs.String("out", "", "file to write (default: .env in --dir)")
	dir := fs.String("dir", "", "directory of the .env (default: the repo root)")
	host := fs.String("host", "", "TRACKKY_HOST (default: this machine's first IP)")
	pos, err := parse(fs, args[1:])
	if err != nil {
		return err
	}
	if err := noArgs(pos, "env gen"); err != nil {
		return err
	}
	path := *out
	if path == "" {
		path = filepath.Join(env.workDir(*dir), ".env")
	}
	h := *host
	if h == "" {
		h = env.Getenv("TRACKKY_HOST")
	}
	if h == "" {
		if h = envfile.DetectHost(); h == "" {
			h = "192.168.1.50"
			fmt.Fprintf(env.Stderr, "env gen: could not detect this machine's IP; using placeholder %s, edit TRACKKY_HOST in %s\n", h, path)
		}
	}
	content, err := envfile.Generate(h, env.Rand)
	if err != nil {
		return err
	}
	if err := envfile.Write(path, content, *force); err != nil {
		return err
	}
	fmt.Fprintf(env.Stdout, "wrote %s (mode 600). Keys: %s\nAPI_TOKEN and GRAFANA_ADMIN_PASSWORD are inside; they are not printed.\n", path, strings.Join(envfile.Names(), ", "))
	return nil
}

// ---- backup / restore

func backupFlagSet(fs *flag.FlagSet) *backupFlags {
	return &backupFlags{
		dir:     fs.String("dir", "", "directory with the compose project (default: repo root or current directory)"),
		envFile: fs.String("env-file", "", "env file to use instead of .env (tests)"),
		project: fs.String("project", "", "compose project name (tests)"),
		keep:    fs.String("keep", "", "how many backups to keep (default: BACKUP_KEEP or 14)"),
	}
}

type backupFlags struct{ dir, envFile, project, keep *string }

func (e *Env) backup(f *backupFlags) (*backup.Config, error) {
	st, err := stack.Detect(e.Runner, e.workDir(*f.dir), *f.envFile, *f.project)
	if err != nil {
		return nil, err
	}
	keepStr := *f.keep
	if keepStr == "" {
		keepStr = e.Getenv("BACKUP_KEEP")
	}
	if keepStr == "" && len(st.EnvFiles) > 0 {
		m, err := envfile.ParseFile(st.EnvFiles[0])
		if err != nil {
			return nil, err
		}
		keepStr = m["BACKUP_KEEP"]
	}
	keep, err := backup.ParseKeep(keepStr)
	if err != nil {
		return nil, err
	}
	return &backup.Config{Stack: st, Keep: keep, Now: e.Now, Out: e.Stdout, In: e.Stdin, Sleep: e.Sleep}, nil
}

func runBackup(ctx context.Context, args []string, env *Env) error {
	fs := flag.NewFlagSet("backup", flag.ContinueOnError)
	f := backupFlagSet(fs)
	pos, err := parse(fs, args)
	if err != nil {
		return err
	}
	if err := noArgs(pos, "backup"); err != nil {
		return err
	}
	cfg, err := env.backup(f)
	if err != nil {
		return err
	}
	return cfg.Backup(ctx)
}

func runRestore(ctx context.Context, args []string, env *Env) error {
	fs := flag.NewFlagSet("restore", flag.ContinueOnError)
	f := backupFlagSet(fs)
	yes := fs.Bool("yes", false, "do not ask for confirmation")
	pos, err := parse(fs, args)
	if err != nil {
		return err
	}
	if len(pos) != 1 {
		return usagef("usage: trk restore [--yes] <backup file or name in the backups volume>")
	}
	cfg, err := env.backup(f)
	if err != nil {
		return err
	}
	return cfg.Restore(ctx, pos[0], *yes)
}

// ---- docker

func runDocker(ctx context.Context, args []string, env *Env) error {
	if len(args) == 0 {
		return usagef("docker: missing command (build, build-pi, up, down, logs)")
	}
	sub, rest := args[0], args[1:]
	fs := flag.NewFlagSet("docker "+sub, flag.ContinueOnError)
	pos, err := parse(fs, rest)
	if err != nil {
		return err
	}
	root, err := env.repoRoot()
	if err != nil {
		return err
	}
	switch sub {
	case "build-pi":
		if err := noArgs(pos, "docker build-pi"); err != nil {
			return err
		}
		return buildPi(ctx, env, root)
	case "build", "up", "down", "logs":
		if sub != "logs" {
			if err := noArgs(pos, "docker "+sub); err != nil {
				return err
			}
		} else if len(pos) > 1 {
			return usagef("docker logs takes at most one service name")
		}
		return composeLocal(ctx, env, root, sub, pos)
	}
	return usagef("docker: unknown command %q", sub)
}

func buildPi(ctx context.Context, env *Env, root string) error {
	u := env.ui()
	info, err := build.GitInfo(ctx, env.Runner, root)
	if err != nil {
		return err
	}
	u.Infof("tag %s (version %s)", info.Tag, info.Version)
	steps := []struct {
		name string
		fn   func() error
	}{
		{"build trackky-server for " + build.Platform, func() error { return build.ServerArm64(ctx, env.Runner, root, info) }},
		{"build trackky-grafana for " + build.Platform, func() error { return build.GrafanaArm64(ctx, env.Runner, root, info) }},
		{"build trackky-admin for " + build.Platform, func() error { return build.AdminArm64(ctx, env.Runner, root, info) }},
	}
	for _, s := range steps {
		if err := u.Step(s.name, s.fn); err != nil {
			return err
		}
	}
	for _, ref := range []string{build.ServerImage(info.Tag), build.GrafanaImage(info.Tag), build.AdminImage(info.Tag)} {
		res, err := env.Runner.Run(ctx, runner.Cmd{Name: "docker", Args: []string{"image", "inspect", "--format", "{{.Architecture}}", ref}})
		if err != nil {
			return fmt.Errorf("inspect %s: %w", ref, err)
		}
		u.Infof("%s architecture: %s", ref, strings.TrimSpace(res.Stdout))
	}
	return nil
}

// composeLocal runs compose for the repo checkout with the build override, so every up rebuilds.
func composeLocal(ctx context.Context, env *Env, root, sub string, pos []string) error {
	st, err := stack.Detect(env.Runner, root, "", "")
	if err != nil {
		return err
	}
	if err := st.EnvFileMissing(); err != nil {
		return err
	}
	info, err := build.GitInfo(ctx, env.Runner, root)
	if err != nil {
		return err
	}
	var extra []string
	switch sub {
	case "build":
		extra = []string{"build"}
	case "up":
		extra = []string{"up", "-d", "--remove-orphans"}
	case "down":
		extra = []string{"down"}
	case "logs":
		extra = append([]string{"logs", "--follow", "--tail", "100"}, pos...)
	}
	cmd := st.Cmd(extra...)
	cmd.Env = build.LocalEnv(info)
	cmd.Stdout, cmd.Stderr = env.Stdout, env.Stderr
	if _, err := env.Runner.Run(ctx, cmd); err != nil {
		return err
	}
	if sub == "up" {
		fmt.Fprintf(env.Stdout, "stack is up (version %s). Status: docker compose --env-file .env -f deploy/docker-compose.yml ps\n", info.Version)
	}
	return nil
}

// ---- android

// androidHome is $ANDROID_HOME with a leading ~ expanded (mise.local.toml values are literal).
func (e *Env) androidHome() string {
	h := e.Getenv("ANDROID_HOME")
	if rest, ok := strings.CutPrefix(h, "~/"); ok {
		if home := e.Getenv("HOME"); home != "" {
			return filepath.Join(home, rest)
		}
	}
	return h
}

func (e *Env) home() string {
	if h := e.Getenv("HOME"); h != "" {
		return h
	}
	h, _ := os.UserHomeDir()
	return h
}

func (e *Env) phone() (*android.Phone, error) {
	root, err := e.repoRoot()
	if err != nil {
		return nil, err
	}
	return &android.Phone{
		R: e.Runner, Out: e.Stdout, Err: e.Stderr, AndroidHome: e.androidHome(),
		AndroidDir: filepath.Join(root, "android"), Repo: root, Sleep: e.Sleep,
	}, nil
}

func runAndroid(ctx context.Context, args []string, env *Env) error {
	if len(args) == 0 {
		return usagef("android: missing command (connect, install, logs, setup, release, keystore)")
	}
	sub, rest := args[0], args[1:]
	fs := flag.NewFlagSet("android "+sub, flag.ContinueOnError)
	release := fs.Bool("release", false, "act on the release app (install, logs, setup)")
	prompt := fs.Bool("prompt", false, "keystore: read the password from stdin instead of generating one")
	alg := fs.String("alg", "EC", "keystore: key algorithm, EC (P-256) or RSA (4096)")
	sha := fs.String("sha256", "", "ca: refuse unless the Pi's root CA has this SHA-256 fingerprint (the admin page shows it)")
	envFile := fs.String("env-file", "", "setup: read TRACKKY_HOST, HTTPS_PORT and API_TOKEN from this local file instead of the Pi's .env (its token is not checked against the Pi)")
	pos, err := parse(fs, rest)
	if err != nil {
		return err
	}
	if err := noArgs(pos, "android "+sub); err != nil {
		return err
	}
	switch sub {
	case "connect", "install", "logs", "setup", "release", "keystore", "ca":
	default:
		return usagef("android: unknown command %q", sub)
	}
	if *sha != "" && sub != "ca" {
		return usagef("--sha256 only applies to android ca")
	}
	if *release && (sub == "connect" || sub == "release" || sub == "keystore" || sub == "ca") {
		return usagef("--release only applies to android install, logs and setup")
	}
	if (*prompt || *alg != "EC") && sub != "keystore" {
		return usagef("--prompt and --alg only apply to android keystore")
	}
	if sub == "keystore" {
		return (&android.Keystore{
			R: env.Runner, Out: env.Stdout, Stdin: env.Stdin, Rand: env.Rand, Home: env.home(),
			Prompt: *prompt, Algorithm: *alg,
		}).Create(ctx)
	}
	p, err := env.phone()
	if err != nil {
		return err
	}
	p.Release = *release
	switch sub {
	case "connect":
		return p.Connect(ctx)
	case "setup":
		return androidSetup(ctx, env, p, *envFile)
	case "ca":
		return androidCA(ctx, env, p, *sha)
	case "install":
		return p.Install(ctx)
	case "release":
		return p.BuildRelease(ctx)
	default:
		return p.Logs(ctx)
	}
}

// androidSetup sends the setup link to the phone: the device is checked first, so a missing
// phone fails before anything is read from the Pi.
func androidSetup(ctx context.Context, env *Env, p *android.Phone, envFile string) error {
	if err := p.Connect(ctx); err != nil {
		return err
	}
	cfg, err := env.piConfig("", false)
	if err != nil {
		return err
	}
	link, token, err := cfg.SetupLinkToken(ctx, envFile)
	if err != nil {
		return err
	}
	return p.SendSetupLink(ctx, link, token)
}

// androidCA pushes the root CA to the phone. Like setup, the device is checked first, so a missing phone fails
// before anything is read from the Pi.
func androidCA(ctx context.Context, env *Env, p *android.Phone, expected string) error {
	if err := p.Connect(ctx); err != nil {
		return err
	}
	cfg, err := env.piConfig("", false)
	if err != nil {
		return err
	}
	c, err := cainstall.Fetch(ctx, cfg, expected)
	if err != nil {
		return err
	}
	return p.PushCA(ctx, c.PEM, c.Fingerprint)
}

// ---- ca

func runCA(ctx context.Context, args []string, env *Env) error {
	if len(args) == 0 {
		return usagef("ca: missing command (windows)")
	}
	sub, rest := args[0], args[1:]
	if sub != "windows" {
		return usagef("ca: unknown command %q", sub)
	}
	fs := flag.NewFlagSet("ca "+sub, flag.ContinueOnError)
	sha := fs.String("sha256", "", "refuse unless the Pi's root CA has this SHA-256 fingerprint (the admin page shows it)")
	pos, err := parse(fs, rest)
	if err != nil {
		return err
	}
	if err := noArgs(pos, "ca "+sub); err != nil {
		return err
	}
	cfg, err := env.piConfig("", false)
	if err != nil {
		return err
	}
	return (&cainstall.Windows{
		R: env.Runner, Out: env.Stdout, Src: cfg, Repo: cfg.Repo, Expected: *sha,
		Getenv: env.Getenv, ReadFile: env.ReadFile,
	}).Install(ctx)
}

// ---- dev

func runDev(ctx context.Context, args []string, env *Env) error {
	if len(args) == 0 {
		return usagef("dev: missing command (doctor, deps)")
	}
	sub, rest := args[0], args[1:]
	fs := flag.NewFlagSet("dev "+sub, flag.ContinueOnError)
	offline := fs.Bool("offline", false, "skip the phone and Pi checks (doctor)")
	if sub != "doctor" && sub != "deps" {
		return usagef("dev: unknown command %q", sub)
	}
	pos, err := parse(fs, rest)
	if err != nil {
		return err
	}
	if err := noArgs(pos, "dev "+sub); err != nil {
		return err
	}
	if *offline && sub != "doctor" {
		return usagef("--offline only applies to dev doctor")
	}
	root, err := env.repoRoot()
	if err != nil {
		return err
	}
	if sub == "deps" {
		return (&dev.Deps{R: env.Runner, Out: env.Stdout, Root: root}).Run(ctx)
	}
	phone, err := env.phone()
	if err != nil {
		return err
	}
	d := &dev.Doctor{
		R: env.Runner, Out: env.Stdout, Root: root, AndroidHome: env.androidHome(),
		PiSSH: env.Getenv("PI_SSH"), Offline: *offline, PhoneConnect: phone.Connect,
	}
	return d.Run(ctx)
}
