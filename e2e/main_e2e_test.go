//go:build e2e

package e2e

import (
	"context"
	"flag"
	"fmt"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"sync"
	"syscall"
	"testing"
	"time"
)

// Shared state set up once by TestMain.
var (
	repoDir   string // repository root
	tmpRoot   string // parent of every temp dir the tests create (removed at the end)
	trkBin    string // the trk binary built from tools/trk
	imageTag  string // TRACKKY_TAG of the images built for this run
	buildEnv  string // env file used to build the images
	buildProj string
)

// registry of compose projects to tear down when the process ends early (Ctrl-C, timeout).
var (
	regMu    sync.Mutex
	projects = map[string][]string{} // project name -> docker args to take it down
)

func registerProject(name string, downArgs []string) {
	regMu.Lock()
	defer regMu.Unlock()
	projects[name] = downArgs
}

func unregisterProject(name string) {
	regMu.Lock()
	defer regMu.Unlock()
	delete(projects, name)
}

// cleanupAll takes down every registered project. It is idempotent and has its own deadline.
func cleanupAll() {
	regMu.Lock()
	all := make(map[string][]string, len(projects))
	for k, v := range projects {
		all[k] = v
	}
	regMu.Unlock()
	for name, args := range all {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
		_, _ = runCmd(ctx, cmdSpec{Name: "docker", Args: args})
		cancel()
		unregisterProject(name)
	}
}

func TestMain(m *testing.M) {
	os.Exit(realMain(m))
}

func realMain(m *testing.M) (code int) {
	flag.Parse()
	var err error
	if repoDir, err = findRepo(); err != nil {
		fmt.Fprintln(os.Stderr, "e2e:", err)
		return 1
	}
	if tmpRoot, err = os.MkdirTemp("", "trackky-e2e-"); err != nil {
		fmt.Fprintln(os.Stderr, "e2e:", err)
		return 1
	}
	defer os.RemoveAll(tmpRoot)
	defer cleanupAll()

	// Ctrl-C / kill: tear the stacks down before exiting.
	sig := make(chan os.Signal, 1)
	signal.Notify(sig, os.Interrupt, syscall.SIGTERM)
	go func() {
		s := <-sig
		fmt.Fprintf(os.Stderr, "e2e: %v: cleaning up\n", s)
		cleanupAll()
		removeImages()
		_ = os.RemoveAll(tmpRoot)
		os.Exit(130)
	}()
	// `go test -timeout` panics without running t.Cleanup; clean up shortly before it fires.
	if f := flag.Lookup("test.timeout"); f != nil {
		if d, err := time.ParseDuration(f.Value.String()); err == nil && d > time.Minute {
			time.AfterFunc(d-40*time.Second, func() {
				fmt.Fprintln(os.Stderr, "e2e: about to hit the test timeout: cleaning up")
				cleanupAll()
				removeImages()
				_ = os.RemoveAll(tmpRoot)
				os.Exit(2)
			})
		}
	}

	if err := setupBuild(); err != nil {
		fmt.Fprintln(os.Stderr, "e2e: setup failed:", err)
		return 1
	}
	defer removeImages()
	return m.Run()
}

// setupBuild builds trk and the three images once, under a tag that is unique to this run.
func setupBuild() error {
	trkBin = filepath.Join(tmpRoot, "trk")
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Minute)
	defer cancel()
	out, err := runCmd(ctx, cmdSpec{Name: "go", Args: []string{"build", "-o", trkBin, "."}, Dir: filepath.Join(repoDir, "tools", "trk")})
	if err != nil {
		return fmt.Errorf("building tools/trk: %w\n%s", err, out)
	}
	imageTag = "e2e-" + strconv.Itoa(os.Getpid())
	buildProj = "trackky-e2e-build-" + strconv.Itoa(os.Getpid())
	dir := filepath.Join(tmpRoot, "build")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	buildEnv = filepath.Join(dir, "build.env")
	if _, err := genEnv(buildEnv, map[string]string{"TRACKKY_TAG": imageTag, "VERSION": "e2e", "COMMIT": "e2e"}); err != nil {
		return err
	}
	bctx, bcancel := context.WithTimeout(context.Background(), 15*time.Minute)
	defer bcancel()
	out, err = runCmd(bctx, cmdSpec{Name: "docker", Args: []string{
		"compose", "-p", buildProj, "--env-file", buildEnv,
		"-f", filepath.Join(repoDir, "deploy", "docker-compose.yml"),
		"-f", filepath.Join(repoDir, "deploy", "docker-compose.build.yml"),
		"build",
	}})
	if err != nil {
		return fmt.Errorf("building the images: %w\n%s", err, tail(out, 40))
	}
	return nil
}

func removeImages() {
	if imageTag == "" {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	_, _ = runCmd(ctx, cmdSpec{Name: "docker", Args: []string{"image", "rm", "trackky-server:" + imageTag, "trackky-grafana:" + imageTag, "trackky-admin:" + imageTag}})
}
