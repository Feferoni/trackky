// Package runner is the one way trk runs external programs (ssh, rsync, docker, adb, git,
// zstd, ...). Everything else depends on the Runner interface, so tests use Fake.
package runner

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"strings"
	"syscall"
	"time"
)

// Cmd describes one external command.
type Cmd struct {
	Name string
	Args []string
	Dir  string
	// Env holds extra KEY=VALUE entries added to the process environment.
	Env   []string
	Stdin io.Reader
	// Stdout and Stderr stream the output when set; otherwise it is captured in Result.
	Stdout  io.Writer
	Stderr  io.Writer
	Timeout time.Duration
	// Secrets are substrings of the arguments that must never be shown: String, errors and
	// --verbose output replace them with ***.
	Secrets []string
}

// String is the command as shown in verbose output, with Secrets masked.
func (c Cmd) String() string {
	parts := append([]string{c.Name}, c.Args...)
	return c.mask(strings.Join(parts, " "))
}

func (c Cmd) mask(s string) string {
	for _, sec := range c.Secrets {
		if sec != "" {
			s = strings.ReplaceAll(s, sec, "***")
		}
	}
	return s
}

// Result is the captured output of a finished command.
type Result struct {
	Stdout   string
	Stderr   string
	ExitCode int
}

// ExitError reports a command that ran and exited non-zero (or timed out).
type ExitError struct {
	Cmd      string
	Code     int
	Stderr   string
	TimedOut bool
}

func (e *ExitError) Error() string {
	msg := fmt.Sprintf("%s: exit status %d", e.Cmd, e.Code)
	if e.TimedOut {
		msg = fmt.Sprintf("%s: timed out", e.Cmd)
	}
	if s := strings.TrimSpace(e.Stderr); s != "" {
		msg += ": " + lastLines(s, 3)
	}
	return msg
}

func lastLines(s string, n int) string {
	lines := strings.Split(s, "\n")
	if len(lines) > n {
		lines = lines[len(lines)-n:]
	}
	return strings.Join(lines, " | ")
}

// Runner runs external commands.
type Runner interface {
	// Run runs one command to completion. A non-zero exit is returned as *ExitError.
	Run(ctx context.Context, c Cmd) (Result, error)
	// Pipeline runs cmds connected stdout to stdin (like a shell pipe) and waits for all.
	// The first command's Stdin and the last command's Stdout are honoured.
	Pipeline(ctx context.Context, cmds []Cmd) error
	// Start launches a command that keeps running after trk exits (output to c.Stdout).
	Start(ctx context.Context, c Cmd) error
}

// Exec runs real processes.
type Exec struct{}

func build(ctx context.Context, c Cmd) (*exec.Cmd, context.Context, context.CancelFunc) {
	cancel := func() {}
	if c.Timeout > 0 {
		ctx, cancel = context.WithTimeout(ctx, c.Timeout)
	}
	cmd := exec.CommandContext(ctx, c.Name, c.Args...)
	cmd.Dir = c.Dir
	if len(c.Env) > 0 {
		cmd.Env = append(os.Environ(), c.Env...)
	}
	cmd.WaitDelay = 2 * time.Second
	return cmd, ctx, cancel
}

// Run implements Runner.
func (Exec) Run(ctx context.Context, c Cmd) (Result, error) {
	cmd, cctx, cancel := build(ctx, c)
	defer cancel()
	var out, errb bytes.Buffer
	cmd.Stdin = c.Stdin
	if c.Stdout != nil {
		cmd.Stdout = c.Stdout
	} else {
		cmd.Stdout = &out
	}
	if c.Stderr != nil {
		cmd.Stderr = io.MultiWriter(c.Stderr, &errb)
	} else {
		cmd.Stderr = &errb
	}
	err := cmd.Run()
	res := Result{Stdout: out.String(), Stderr: errb.String()}
	if err == nil {
		return res, nil
	}
	var ee *exec.ExitError
	timedOut := errors.Is(cctx.Err(), context.DeadlineExceeded)
	switch {
	case timedOut:
		res.ExitCode = -1
		return res, &ExitError{Cmd: c.String(), Code: -1, Stderr: c.mask(res.Stderr), TimedOut: true}
	case errors.As(err, &ee):
		res.ExitCode = ee.ExitCode()
		return res, &ExitError{Cmd: c.String(), Code: res.ExitCode, Stderr: c.mask(res.Stderr)}
	default:
		res.ExitCode = -1
		return res, fmt.Errorf("%s: %w", c.Name, err)
	}
}

// Pipeline implements Runner.
func (Exec) Pipeline(ctx context.Context, cmds []Cmd) error {
	if len(cmds) == 0 {
		return errors.New("empty pipeline")
	}
	procs := make([]*exec.Cmd, len(cmds))
	errs := make([]*bytes.Buffer, len(cmds))
	cancels := make([]context.CancelFunc, len(cmds))
	for i, c := range cmds {
		procs[i], _, cancels[i] = build(ctx, c)
		errs[i] = &bytes.Buffer{}
		procs[i].Stderr = errs[i]
	}
	defer func() {
		for _, cancel := range cancels {
			cancel()
		}
	}()
	procs[0].Stdin = cmds[0].Stdin
	for i := 0; i < len(procs)-1; i++ {
		pipe, err := procs[i].StdoutPipe()
		if err != nil {
			return err
		}
		procs[i+1].Stdin = pipe
	}
	procs[len(procs)-1].Stdout = cmds[len(cmds)-1].Stdout
	started := 0
	var startErr error
	for i, p := range procs {
		if err := p.Start(); err != nil {
			startErr = fmt.Errorf("%s: %w", cmds[i].Name, err)
			break
		}
		started++
	}
	if startErr != nil {
		for i := 0; i < started; i++ {
			_ = procs[i].Process.Kill()
			_ = procs[i].Wait()
		}
		return startErr
	}
	var first error
	for i, p := range procs {
		if err := p.Wait(); err != nil && first == nil {
			var ee *exec.ExitError
			code := -1
			if errors.As(err, &ee) {
				code = ee.ExitCode()
			}
			first = &ExitError{Cmd: cmds[i].String(), Code: code, Stderr: errs[i].String()}
		}
	}
	return first
}

// Start implements Runner. The process gets its own session so it survives trk.
func (Exec) Start(_ context.Context, c Cmd) error {
	cmd := exec.Command(c.Name, c.Args...)
	cmd.Dir = c.Dir
	if len(c.Env) > 0 {
		cmd.Env = append(os.Environ(), c.Env...)
	}
	cmd.Stdout = c.Stdout
	cmd.Stderr = c.Stdout
	cmd.SysProcAttr = &syscall.SysProcAttr{Setsid: true}
	if err := cmd.Start(); err != nil {
		return fmt.Errorf("%s: %w", c.Name, err)
	}
	return cmd.Process.Release()
}

// Logging prints every command to W before delegating (the --verbose flag).
type Logging struct {
	Inner Runner
	W     io.Writer
}

// Run implements Runner.
func (l Logging) Run(ctx context.Context, c Cmd) (Result, error) {
	fmt.Fprintf(l.W, "    $ %s\n", c.String())
	return l.Inner.Run(ctx, c)
}

// Pipeline implements Runner.
func (l Logging) Pipeline(ctx context.Context, cmds []Cmd) error {
	parts := make([]string, len(cmds))
	for i, c := range cmds {
		parts[i] = c.String()
	}
	fmt.Fprintf(l.W, "    $ %s\n", strings.Join(parts, " | "))
	return l.Inner.Pipeline(ctx, cmds)
}

// Start implements Runner.
func (l Logging) Start(ctx context.Context, c Cmd) error {
	fmt.Fprintf(l.W, "    $ %s &\n", c.String())
	return l.Inner.Start(ctx, c)
}
