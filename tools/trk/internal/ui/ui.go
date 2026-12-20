// Package ui prints trk's progress: one line per step with duration and a ✓/✗ mark.
package ui

import (
	"fmt"
	"io"
	"time"
)

// UI prints steps to Out.
type UI struct {
	Out io.Writer
	Now func() time.Time
}

// New returns a UI using the wall clock.
func New(out io.Writer) *UI { return &UI{Out: out, Now: time.Now} }

// Step announces name, runs fn, then prints ✓ or ✗ with the duration. It returns fn's error.
func (u *UI) Step(name string, fn func() error) error {
	fmt.Fprintf(u.Out, "▶ %s\n", name)
	start := u.Now()
	err := fn()
	d := u.Now().Sub(start).Round(100 * time.Millisecond)
	if err != nil {
		fmt.Fprintf(u.Out, "✗ %s (%s): %v\n", name, d, err)
		return err
	}
	fmt.Fprintf(u.Out, "✓ %s (%s)\n", name, d)
	return nil
}

// Infof prints an indented informational line.
func (u *UI) Infof(format string, a ...any) { fmt.Fprintf(u.Out, "  "+format+"\n", a...) }

// Warnf prints a warning line.
func (u *UI) Warnf(format string, a ...any) { fmt.Fprintf(u.Out, "! "+format+"\n", a...) }
