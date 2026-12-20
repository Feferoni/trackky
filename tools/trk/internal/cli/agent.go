package cli

import (
	"bufio"
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"trackky/tools/trk/internal/agent"
	"trackky/tools/trk/internal/stack"
)

type clockFunc func() time.Time

func (f clockFunc) Now() time.Time { return f() }

// runAgent is the helper command (the helper's service loop) and
// the admin-password subcommand (sets the admin page password from stdin, for the first
// password and for recovery over ssh). It runs on the Pi, not over ssh.
func runAgent(ctx context.Context, args []string, env *Env) error {
	fs := flag.NewFlagSet("pi agent", flag.ContinueOnError)
	dir := fs.String("dir", "", "the deploy directory with docker-compose.yml and .env (default: the current directory)")
	pos, err := parse(fs, args)
	if err != nil {
		return err
	}
	sub := ""
	switch {
	case len(pos) == 1 && pos[0] == "admin-password":
		sub = pos[0]
	case len(pos) > 0:
		return usagef("pi agent: expected no argument or `admin-password`, got %q", strings.Join(pos, " "))
	}
	st, err := stack.Detect(env.Runner, env.workDir(*dir), "", "")
	if err != nil {
		return err
	}
	a := &agent.Agent{
		Dir: st.Dir, Stack: st, Clock: clockFunc(env.Now), Rand: env.Rand,
		Log: slog.New(slog.NewJSONHandler(env.Stderr, &slog.HandlerOptions{Level: slog.LevelInfo})),
	}
	if sub == "admin-password" {
		return adminPassword(ctx, a, env.Stdin, env.Stdout)
	}
	ctx, stop := signal.NotifyContext(ctx, os.Interrupt, syscall.SIGTERM)
	defer stop()
	return a.Run(ctx, func(ctx context.Context, d time.Duration) {
		t := time.NewTimer(d)
		defer t.Stop()
		select {
		case <-ctx.Done():
		case <-t.C:
		}
	})
}

func adminPassword(ctx context.Context, a *agent.Agent, in io.Reader, out io.Writer) error {
	if err := a.Init(); err != nil {
		return err
	}
	line, err := bufio.NewReaderSize(io.LimitReader(in, 4096), 4096).ReadString('\n')
	if err != nil && !errors.Is(err, io.EOF) {
		return fmt.Errorf("reading the password from stdin: %w", err)
	}
	r := a.SetAdminPassword(ctx, strings.TrimRight(line, "\r\n"))
	if r.Status != agent.StatusOK {
		return errors.New(r.Message)
	}
	fmt.Fprintln(out, r.Message)
	return nil
}
