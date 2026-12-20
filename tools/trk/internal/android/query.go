package android

import (
	"context"

	"trackky/tools/trk/internal/runner"
)

// Attached reports whether adb sees a connected phone. It only asks; it never starts the adb
// server or connects to anything, so it is safe in read-only checks.
func (p *Phone) Attached(ctx context.Context) (bool, error) {
	if err := p.findAdb(); err != nil {
		return false, err
	}
	return p.hasDevice(ctx), nil
}

// AdbCmd is an adb command with the adb found for this Phone, for callers that run it themselves.
func (p *Phone) AdbCmd(args ...string) (runner.Cmd, error) {
	if err := p.findAdb(); err != nil {
		return runner.Cmd{}, err
	}
	return p.adbCmd(args...), nil
}
