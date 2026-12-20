package cli

import (
	"context"
	"flag"
	"fmt"

	"trackky/tools/trk/internal/android"
	"trackky/tools/trk/internal/build"
	"trackky/tools/trk/internal/hint"
	"trackky/tools/trk/internal/pi"
)

// runFull is `trk full deploy --variant debug|release [--dirty] [--skip-tests]`: the phone and signing
// checks first (so nothing is touched when they fail), then pi deploy, then the app install, strictly
// in that order. The first failure stops everything and names the step.
func runFull(ctx context.Context, args []string, env *Env) error {
	if len(args) == 0 || args[0] != "deploy" {
		return usagef("full: expected `full deploy --variant debug|release`")
	}
	fs := flag.NewFlagSet("full deploy", flag.ContinueOnError)
	variant := fs.String("variant", "", "debug or release (required)")
	dirty := fs.Bool("dirty", false, "pi deploy: deploy an uncommitted tree")
	skipTests := fs.Bool("skip-tests", false, "pi deploy: do not run the unit tests first")
	pos, err := parse(fs, args[1:])
	if err != nil {
		return err
	}
	if err := noArgs(pos, "full deploy"); err != nil {
		return err
	}
	if *variant != "debug" && *variant != "release" {
		return usagef("full deploy: --variant must be debug or release, got %q", *variant)
	}
	release := *variant == "release"

	p, err := env.phone()
	if err != nil {
		return err
	}
	p.Release = release
	cfg, err := env.piConfig("", false)
	if err != nil {
		return err
	}

	// fail names the step that stopped the run and what to run to fix it. Every step is run from the PC.
	fail := func(step string, err error) error {
		again := "mise run full:deploy:" + *variant
		fix := map[string]string{
			"check the phone is reachable over adb": "mise run android:connect",
			"check the release signing config":      "mise run android:keystore",
			"pi:deploy":                             "mise run pi:status",
			"android:install:" + *variant:           "mise run android:install:" + *variant,
		}[step]
		lines := []hint.Line{}
		if fix != "" {
			lines = append(lines, hint.PC(cfg.Repo, fix))
		}
		lines = append(lines, hint.PC(cfg.Repo, again))
		what := "To fix it, then run it all again:"
		if step == "pi:deploy" {
			what = "To see what state the Pi is in, then run it all again:"
		}
		fmt.Fprintf(env.Stderr, "trk: full deploy stopped: step %q failed. %s\n%s\n", step, what, hint.Format(lines...))
		return err
	}
	var info build.Info
	steps := []struct {
		name string
		fn   func() error
	}{
		{"check the phone is reachable over adb", func() error { return p.Connect(ctx) }},
		{"check the release signing config", func() error {
			if !release {
				return nil
			}
			return android.CheckReleaseSigning(cfg.Repo, env.home(), env.Getenv)
		}},
		{"pi:deploy", func() error {
			var err error
			if info, err = build.GitInfo(ctx, env.Runner, cfg.Repo); err != nil {
				return err
			}
			return cfg.Deploy(ctx, pi.DeployOpts{Dirty: *dirty, SkipTests: *skipTests})
		}},
		{"android:install:" + *variant, func() error { return p.Install(ctx) }},
	}
	for _, s := range steps {
		if err := s.fn(); err != nil {
			return fail(s.name, err)
		}
	}
	version, err := p.VersionName(ctx)
	if err != nil {
		return fail("read the installed version", err)
	}
	u := env.ui()
	u.Infof("full deploy (%s) done", *variant)
	fmt.Fprintf(env.Stdout, "  deployed tag:  %s (Pi %s)\n  health:        healthy (server container and /api/health)\n  installed app: %s versionName %s\n",
		info.Tag, env.Getenv("PI_SSH"), p.PackageID(), version)
	securityReport(ctx, env)
	return nil
}
