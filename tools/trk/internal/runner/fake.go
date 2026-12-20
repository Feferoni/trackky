package runner

import (
	"context"
	"io"
	"strings"
	"sync"
)

// Call is one recorded command (or pipeline) of a Fake.
type Call struct {
	Cmd      Cmd
	Pipeline []Cmd // set for Pipeline calls
	Started  bool  // set for Start calls
	Stdin    string
	Text     string // the command line(s), for matching
}

// Rule makes a Fake answer commands whose line contains Match.
type Rule struct {
	Match  string
	Result Result // ExitCode != 0 makes the call fail with *ExitError
	Err    error  // returned as is (command could not run)
	Fn     func(c Cmd) Result
	Times  int // how many times the rule applies; 0 means always
	used   int
}

// Fake is a Runner for tests: it records calls and answers them from rules.
type Fake struct {
	mu    sync.Mutex
	Calls []Call
	Rules []*Rule
}

// On adds a rule and returns it.
func (f *Fake) On(match string, r Result) *Rule {
	rule := &Rule{Match: match, Result: r}
	f.mu.Lock()
	f.Rules = append(f.Rules, rule)
	f.mu.Unlock()
	return rule
}

// Fail adds a rule that makes matching commands exit with code.
func (f *Fake) Fail(match string, code int, stderr string) *Rule {
	return f.On(match, Result{ExitCode: code, Stderr: stderr})
}

func (f *Fake) answer(c Cmd) (Result, error) {
	line := c.String()
	for _, r := range f.Rules {
		if !strings.Contains(line, r.Match) {
			continue
		}
		if r.Times > 0 && r.used >= r.Times {
			continue
		}
		r.used++
		if r.Err != nil {
			return Result{ExitCode: -1}, r.Err
		}
		res := r.Result
		if r.Fn != nil {
			res = r.Fn(c)
		}
		if res.ExitCode != 0 {
			return res, &ExitError{Cmd: line, Code: res.ExitCode, Stderr: c.mask(res.Stderr)}
		}
		return res, nil
	}
	return Result{}, nil
}

// Run implements Runner.
func (f *Fake) Run(_ context.Context, c Cmd) (Result, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	call := Call{Cmd: c, Text: c.String()}
	if c.Stdin != nil {
		b, _ := io.ReadAll(c.Stdin)
		call.Stdin = string(b)
	}
	f.Calls = append(f.Calls, call)
	res, err := f.answer(c)
	if c.Stdout != nil && res.Stdout != "" {
		_, _ = io.WriteString(c.Stdout, res.Stdout)
	}
	return res, err
}

// Pipeline implements Runner.
func (f *Fake) Pipeline(_ context.Context, cmds []Cmd) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	parts := make([]string, len(cmds))
	for i, c := range cmds {
		parts[i] = c.String()
	}
	line := strings.Join(parts, " | ")
	f.Calls = append(f.Calls, Call{Pipeline: cmds, Text: line})
	_, err := f.answer(Cmd{Name: line})
	return err
}

// Start implements Runner.
func (f *Fake) Start(_ context.Context, c Cmd) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.Calls = append(f.Calls, Call{Cmd: c, Started: true, Text: c.String()})
	_, err := f.answer(c)
	return err
}

// Lines returns the recorded command lines in order.
func (f *Fake) Lines() []string {
	f.mu.Lock()
	defer f.mu.Unlock()
	out := make([]string, len(f.Calls))
	for i, c := range f.Calls {
		out[i] = c.Text
	}
	return out
}

// Index is the position of the first call containing s, or -1.
func (f *Fake) Index(s string) int {
	for i, l := range f.Lines() {
		if strings.Contains(l, s) {
			return i
		}
	}
	return -1
}

// Has reports whether any call contains s.
func (f *Fake) Has(s string) bool { return f.Index(s) >= 0 }

// Find returns the first call containing s.
func (f *Fake) Find(s string) (Call, bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	for _, c := range f.Calls {
		if strings.Contains(c.Text, s) {
			return c, true
		}
	}
	return Call{}, false
}

// Count is the number of calls containing s.
func (f *Fake) Count(s string) int {
	n := 0
	for _, l := range f.Lines() {
		if strings.Contains(l, s) {
			n++
		}
	}
	return n
}
