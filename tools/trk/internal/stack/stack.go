// Package stack runs `docker compose` for trackky's compose project on this machine.
// Two layouts exist: the repo checkout (compose files under deploy/, settings in the root .env)
// and the Pi's install directory ($PI_REPO/deploy: docker-compose.yml, .env and release.env side by side).
package stack

import (
	"context"
	"fmt"
	"os"
	"path/filepath"

	"trackky/tools/trk/internal/runner"
)

// Stack is one compose project as seen from this machine.
type Stack struct {
	Dir      string // working directory for compose
	Files    []string
	EnvFiles []string
	Project  string // -p override; empty uses the compose file's name (trackky)
	R        runner.Runner
}

// Detect finds the compose files under dir. envFile and project override the defaults (tests
// run throwaway projects with their own env file).
func Detect(r runner.Runner, dir, envFile, project string) (Stack, error) {
	s := Stack{Dir: dir, Project: project, R: r}
	switch {
	case exists(filepath.Join(dir, "docker-compose.yml")): // Pi install directory
		s.Files = []string{filepath.Join(dir, "docker-compose.yml")}
		s.EnvFiles = []string{filepath.Join(dir, ".env")}
		if exists(filepath.Join(dir, "release.env")) {
			s.EnvFiles = append(s.EnvFiles, filepath.Join(dir, "release.env"))
		}
	case exists(filepath.Join(dir, "deploy", "docker-compose.yml")): // repo checkout
		s.Files = []string{filepath.Join(dir, "deploy", "docker-compose.yml")}
		if exists(filepath.Join(dir, "deploy", "docker-compose.build.yml")) {
			s.Files = append(s.Files, filepath.Join(dir, "deploy", "docker-compose.build.yml"))
		}
		s.EnvFiles = []string{filepath.Join(dir, ".env")}
	default:
		return Stack{}, fmt.Errorf("no docker-compose.yml in %s or %s/deploy", dir, dir)
	}
	if envFile != "" {
		s.EnvFiles = []string{envFile}
	}
	return s, nil
}

func exists(p string) bool {
	_, err := os.Stat(p)
	return err == nil
}

// Args returns the docker arguments for a compose invocation.
func (s Stack) Args(extra ...string) []string {
	args := []string{"compose"}
	if s.Project != "" {
		args = append(args, "-p", s.Project)
	}
	for _, e := range s.EnvFiles {
		args = append(args, "--env-file", e)
	}
	for _, f := range s.Files {
		args = append(args, "-f", f)
	}
	return append(args, extra...)
}

// Cmd builds the docker command for the given compose arguments.
func (s Stack) Cmd(extra ...string) runner.Cmd {
	return runner.Cmd{Name: "docker", Args: s.Args(extra...), Dir: s.Dir}
}

// Run runs a compose command and captures its output.
func (s Stack) Run(ctx context.Context, extra ...string) (runner.Result, error) {
	return s.R.Run(ctx, s.Cmd(extra...))
}

// EnvFileMissing reports a clear error when the main env file does not exist.
func (s Stack) EnvFileMissing() error {
	if len(s.EnvFiles) == 0 {
		return nil
	}
	if !exists(s.EnvFiles[0]) {
		return fmt.Errorf("%s does not exist (create it with: mise run env:gen)", s.EnvFiles[0])
	}
	return nil
}
