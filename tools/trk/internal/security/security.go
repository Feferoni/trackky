// Package security is `trk security check`: one read-only pass over the security setup of the PC,
// the Pi and the phone. Every check has a stable id, a level when it fails and a hint saying where to
// fix it. It changes nothing, and it prints lengths, modes and yes/no answers, never a secret: command
// output is parsed, never echoed, and error text from a failed command is reduced to an exit code.
package security

import (
	"context"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"strings"
	"time"

	"trackky/tools/trk/internal/android"
	"trackky/tools/trk/internal/hint"
	"trackky/tools/trk/internal/runner"
)

// Level is the outcome of one check.
type Level int

// The outcomes. Only Fail makes the run fail.
const (
	Pass Level = iota
	Warn
	Fail
)

func (l Level) String() string { return [...]string{"PASS", "WARN", "FAIL"}[l] }

// MarshalJSON writes the level as its name.
func (l Level) MarshalJSON() ([]byte, error) { return json.Marshal(l.String()) }

// Sections, in the order they run.
const (
	PC    = "pc"
	Pi    = "pi"
	Phone = "phone"
)

// ErrFailed is returned when at least one check failed (the report was printed).
var ErrFailed = errors.New("security check failed")

// Result is one line of the report.
type Result struct {
	ID      string `json:"id"`
	Section string `json:"section"`
	Level   Level  `json:"level"`
	Message string `json:"message"`
	Hint    string `json:"hint,omitempty"`
}

// Summary counts the levels of results.
type Summary struct {
	Passed   int `json:"passed"`
	Warnings int `json:"warnings"`
	Failed   int `json:"failed"`
}

// Summarize counts results by level.
func Summarize(rs []Result) Summary {
	var s Summary
	for _, r := range rs {
		switch r.Level {
		case Pass:
			s.Passed++
		case Warn:
			s.Warnings++
		default:
			s.Failed++
		}
	}
	return s
}

func (s Summary) String() string {
	return fmt.Sprintf("%d passed, %d warnings, %d failed", s.Passed, s.Warnings, s.Failed)
}

// Checker holds what the checks need. Everything outside the process goes through R, Net, Now and Getenv.
type Checker struct {
	R           runner.Runner
	Net         Net
	Repo        string // the checkout on this PC
	Home        string // this PC's home, where ~/.config/trackky lives
	SSH         string // PI_SSH
	PiRepo      string // PI_REPO, the Pi's checkout
	AndroidHome string
	Getenv      func(string) string
	Now         func() time.Time
	Phone       *android.Phone

	// filled while running, shared between checks
	releaseCert     *x509.Certificate
	releaseDone     bool
	releaseProblems []string
	releaseExists   bool
}

func (c *Checker) now() time.Time {
	if c.Now != nil {
		return c.Now()
	}
	return time.Now()
}

func (c *Checker) getenv(k string) string {
	if c.Getenv == nil {
		return ""
	}
	return c.Getenv(k)
}

func (c *Checker) pcLine(cmd string) hint.Line { return hint.PC(c.Repo, cmd) }
func (c *Checker) piLine(cmd string) hint.Line { return hint.Pi(c.SSH, cmd) }

func res(section, id string, level Level, msg string, lines ...hint.Line) Result {
	r := Result{ID: id, Section: section, Level: level, Message: msg}
	if level != Pass && len(lines) > 0 {
		r.Hint = hint.Format(lines...)
	}
	return r
}

func pass(section, id, msg string) Result { return res(section, id, Pass, msg) }

// why turns a command error into text that is safe to print: the exit code, never the command's output.
func why(err error) string {
	var ee *runner.ExitError
	switch {
	case err == nil:
		return "ok"
	case errors.As(err, &ee) && ee.TimedOut:
		return "timed out"
	case errors.As(err, &ee):
		return fmt.Sprintf("exit status %d", ee.Code)
	}
	return "could not run"
}

// Run runs the given sections (nil or empty: all of them) in order PC, Pi, phone.
func (c *Checker) Run(ctx context.Context, only string) ([]Result, error) {
	if only != "" && only != PC && only != Pi && only != Phone {
		return nil, fmt.Errorf("unknown section %q (use pc, pi or phone)", only)
	}
	var out []Result
	if only == "" || only == PC {
		out = append(out, c.pcChecks(ctx)...)
	}
	if only == "" || only == Pi {
		// Includes pc.ssh.key, which is listed in the Pi group because it needs the Pi (--only pc stays offline).
		out = append(out, c.piChecks(ctx)...)
	}
	if only == "" || only == Phone {
		out = append(out, c.phoneChecks(ctx)...)
	}
	return out, nil
}

// WriteText prints the report: one line per check, grouped by section, hints under FAILs and WARNs.
func WriteText(w io.Writer, rs []Result) {
	last := ""
	for _, r := range rs {
		if r.Section != last {
			if last != "" {
				fmt.Fprintln(w)
			}
			fmt.Fprintf(w, "%s\n", sectionTitle(r.Section))
			last = r.Section
		}
		fmt.Fprintf(w, "%s  %-24s %s\n", r.Level, r.ID, r.Message)
		if r.Hint != "" {
			for _, l := range strings.Split(r.Hint, "\n") {
				fmt.Fprintf(w, "      %s\n", l)
			}
		}
	}
	fmt.Fprintf(w, "\n%s\n", Summarize(rs))
}

func sectionTitle(s string) string {
	return map[string]string{PC: "PC", Pi: "Pi", Phone: "Phone"}[s]
}

// WriteJSON prints the same results, and the summary, as JSON.
func WriteJSON(w io.Writer, rs []Result) error {
	if rs == nil {
		rs = []Result{}
	}
	enc := json.NewEncoder(w)
	enc.SetIndent("", "  ")
	return enc.Encode(struct {
		Results []Result `json:"results"`
		Summary
	}{rs, Summarize(rs)})
}

// Failed reports whether any check failed.
func Failed(rs []Result) bool { return Summarize(rs).Failed > 0 }
