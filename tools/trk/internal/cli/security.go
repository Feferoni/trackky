package cli

import (
	"context"
	"flag"
	"fmt"

	"trackky/tools/trk/internal/security"
)

// checker is the security checker for this machine's checkout and the Pi from PI_SSH and PI_REPO.
func (e *Env) checker() (*security.Checker, error) {
	root, err := e.repoRoot()
	if err != nil {
		return nil, err
	}
	phone, err := e.phone()
	if err != nil {
		return nil, err
	}
	piRepo := e.Getenv("PI_REPO")
	if piRepo == "" {
		piRepo = "~/git/trackky"
	}
	n := e.Net
	if n == nil {
		n = security.RealNet{}
	}
	return &security.Checker{
		R: e.Runner, Net: n, Repo: root, Home: e.home(), SSH: e.Getenv("PI_SSH"), PiRepo: piRepo,
		AndroidHome: e.androidHome(), Getenv: e.Getenv, Now: e.Now, Phone: phone,
	}, nil
}

// runSecurity is `trk security check [--only pc|pi|phone] [--json]`.
func runSecurity(ctx context.Context, args []string, env *Env) error {
	if len(args) == 0 || args[0] != "check" {
		return usagef("security: expected `security check [--only pc|pi|phone] [--json]`")
	}
	fs := flag.NewFlagSet("security check", flag.ContinueOnError)
	only := fs.String("only", "", "run one section: pc, pi or phone")
	asJSON := fs.Bool("json", false, "print the results as JSON")
	pos, err := parse(fs, args[1:])
	if err != nil {
		return err
	}
	if err := noArgs(pos, "security check"); err != nil {
		return err
	}
	if o := *only; o != "" && o != security.PC && o != security.Pi && o != security.Phone {
		return usagef("security check: --only must be pc, pi or phone, got %q", o)
	}
	c, err := env.checker()
	if err != nil {
		return err
	}
	rs, err := c.Run(ctx, *only)
	if err != nil {
		return err
	}
	if *asJSON {
		if err := security.WriteJSON(env.Stdout, rs); err != nil {
			return err
		}
	} else {
		security.WriteText(env.Stdout, rs)
	}
	if security.Failed(rs) {
		return security.ErrFailed
	}
	return nil
}

// securityReport prints the whole check at the end of `full deploy`. It is a report only: nothing it
// finds changes the exit code of the deploy.
func securityReport(ctx context.Context, env *Env) {
	c, err := env.checker()
	if err != nil {
		fmt.Fprintf(env.Stdout, "\nSecurity check skipped: %v\n", err)
		return
	}
	rs, err := c.Run(ctx, "")
	if err != nil {
		return
	}
	fmt.Fprintf(env.Stdout, "\nSecurity check (report only; run it again with: mise run security:check)\n\n")
	security.WriteText(env.Stdout, rs)
}
