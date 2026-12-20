// Command trk is trackky's build, deploy and developer tool: everything that used to be shell
// scripts, with tests. Run `trk --help`, or use the mise tasks (`mise tasks`).
package main

import (
	"os"

	"trackky/tools/trk/internal/cli"
)

func main() {
	cwd, err := os.Getwd()
	if err != nil {
		cwd = "."
	}
	os.Exit(cli.Run(os.Args[1:], cli.Env{
		Getenv: os.Getenv, Cwd: cwd, Stdin: os.Stdin, Stdout: os.Stdout, Stderr: os.Stderr,
	}))
}
