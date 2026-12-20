// Package hint formats the "what to run, and where" lines that trk prints in warnings and errors.
// Every hint has one shape, so the reader never has to guess whether a command is for the PC or the Pi:
//
//	On the PC (in /home/u/git/trackky):  mise run pi:setup -- --generate-env
//	On the Pi (ssh 192.168.1.250):       $EDITOR /home/u/git/trackky/deploy/.env
package hint

import "strings"

// Line is one command and the machine it runs on.
type Line struct {
	where string
	cmd   string
}

// PC is a command to run on this machine, in the repo checkout. Hints name mise tasks, not trk subcommands.
func PC(repo, cmd string) Line { return Line{"On the PC (in " + repo + "):", cmd} }

// Pi is a command to run on the Pi, after `ssh sshTarget`.
func Pi(sshTarget, cmd string) Line { return Line{"On the Pi (ssh " + sshTarget + "):", cmd} }

// Format lays the lines out one per row with the commands in one column. There is no trailing newline.
func Format(lines ...Line) string {
	width := 0
	for _, l := range lines {
		width = max(width, len(l.where))
	}
	rows := make([]string, len(lines))
	for i, l := range lines {
		rows[i] = l.where + strings.Repeat(" ", width-len(l.where)+2) + l.cmd
	}
	return strings.Join(rows, "\n")
}
