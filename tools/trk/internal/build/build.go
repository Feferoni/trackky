// Package build builds trackky's images and the Pi-side trk binary from this checkout.
package build

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"

	"trackky/tools/trk/internal/runner"
)

// Platform is what the Pi runs.
const Platform = "linux/arm64"

// Info identifies the checkout being built.
type Info struct {
	Tag     string // image tag: short commit, plus -dirty for an unclean tree
	Version string // `git describe --tags --always --dirty`
	Commit  string // short commit
	Dirty   bool
}

var tagRe = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]*$`)

// ValidTag reports whether s is safe to use as an image tag in a remote shell command.
func ValidTag(s string) bool { return len(s) <= 128 && tagRe.MatchString(s) }

// ServerImage and GrafanaImage name the images for a tag.
func ServerImage(tag string) string  { return "trackky-server:" + tag }
func GrafanaImage(tag string) string { return "trackky-grafana:" + tag }

// AdminImage names the admin page's image for a tag.
func AdminImage(tag string) string { return "trackky-admin:" + tag }

// GitInfo reads the checkout's state with git.
func GitInfo(ctx context.Context, r runner.Runner, repo string) (Info, error) {
	git := func(args ...string) (string, error) {
		res, err := r.Run(ctx, runner.Cmd{Name: "git", Args: append([]string{"-C", repo}, args...)})
		return strings.TrimSpace(res.Stdout), err
	}
	status, err := git("status", "--porcelain")
	if err != nil {
		return Info{}, fmt.Errorf("git status: %w", err)
	}
	commit, err := git("rev-parse", "--short", "HEAD")
	if err != nil {
		return Info{}, fmt.Errorf("git rev-parse: %w", err)
	}
	if commit == "" {
		return Info{}, errors.New("git rev-parse printed no commit")
	}
	info := Info{Commit: commit, Dirty: status != "", Tag: commit}
	if info.Dirty {
		info.Tag += "-dirty"
	}
	if v, err := git("describe", "--tags", "--always", "--dirty"); err == nil && v != "" {
		info.Version = v
	} else {
		info.Version = info.Tag
	}
	if !ValidTag(info.Tag) {
		return Info{}, fmt.Errorf("unexpected image tag %q", info.Tag)
	}
	return info, nil
}

// ServerArm64 builds trackky-server:<tag> for the Pi (cross-compiled, no emulation).
func ServerArm64(ctx context.Context, r runner.Runner, repo string, info Info) error {
	_, err := r.Run(ctx, runner.Cmd{Name: "docker", Dir: repo, Args: []string{
		"buildx", "build", "--platform", Platform, "--load",
		"-f", "server/Dockerfile",
		"--build-arg", "VERSION=" + info.Version,
		"--build-arg", "COMMIT=" + info.Commit,
		"-t", ServerImage(info.Tag), ".",
	}})
	return err
}

// GrafanaArm64 builds trackky-grafana:<tag> (dashboards and provisioning baked in).
func GrafanaArm64(ctx context.Context, r runner.Runner, repo string, info Info) error {
	_, err := r.Run(ctx, runner.Cmd{Name: "docker", Dir: repo, Args: []string{
		"buildx", "build", "--platform", Platform, "--load",
		"-t", GrafanaImage(info.Tag), "deploy/grafana",
	}})
	return err
}

// AdminArm64 builds trackky-admin:<tag>, the admin page (cross-compiled, no emulation).
func AdminArm64(ctx context.Context, r runner.Runner, repo string, info Info) error {
	_, err := r.Run(ctx, runner.Cmd{Name: "docker", Dir: repo, Args: []string{
		"buildx", "build", "--platform", Platform, "--load",
		"-f", "deploy/admin/Dockerfile",
		"-t", AdminImage(info.Tag), ".",
	}})
	return err
}

// TrkArm64 cross-compiles this tool for the Pi into out.
func TrkArm64(ctx context.Context, r runner.Runner, repo, out string) error {
	_, err := r.Run(ctx, runner.Cmd{
		Name: "go", Dir: filepath.Join(repo, "tools", "trk"),
		Args: []string{"build", "-trimpath", "-ldflags", "-s -w", "-o", out, "."},
		Env:  []string{"GOOS=linux", "GOARCH=arm64", "CGO_ENABLED=0"},
	})
	return err
}

// Bundle assembles the files shipped to the Pi in dir: the compose file, Caddyfile, systemd
// unit templates and the trk binary. It never includes .env or release.env.
func Bundle(ctx context.Context, r runner.Runner, repo, dir string) error {
	files := map[string]string{
		"deploy/docker-compose.yml": "docker-compose.yml",
		"deploy/Caddyfile":          "Caddyfile",
	}
	for src, dst := range files {
		if err := copyFile(filepath.Join(repo, src), filepath.Join(dir, dst), 0o644); err != nil {
			return err
		}
	}
	units, err := filepath.Glob(filepath.Join(repo, "deploy", "systemd", "*"))
	if err != nil {
		return err
	}
	for _, u := range units {
		if err := copyFile(u, filepath.Join(dir, "systemd", filepath.Base(u)), 0o644); err != nil {
			return err
		}
	}
	return TrkArm64(ctx, r, repo, filepath.Join(dir, "trk"))
}

func copyFile(src, dst string, mode os.FileMode) error {
	b, err := os.ReadFile(src)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
		return err
	}
	return os.WriteFile(dst, b, mode)
}

// LocalEnv returns the VERSION and COMMIT variables for the local compose build.
func LocalEnv(info Info) []string {
	return []string{"VERSION=" + info.Version, "COMMIT=" + info.Commit}
}
