package build

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"trackky/tools/trk/internal/runner"
)

func TestGitInfo(t *testing.T) {
	tests := []struct {
		name       string
		status     string
		describe   string
		describeRC int
		wantTag    string
		wantVer    string
		wantDirty  bool
	}{
		{"clean", "", "v1-3-gabc1234", 0, "abc1234", "v1-3-gabc1234", false},
		{"dirty", " M server/main.go\n", "v1-3-gabc1234-dirty", 0, "abc1234-dirty", "v1-3-gabc1234-dirty", true},
		{"describe fails", "", "", 128, "abc1234", "abc1234", false},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			f := &runner.Fake{}
			f.On("status --porcelain", runner.Result{Stdout: tt.status})
			f.On("rev-parse --short HEAD", runner.Result{Stdout: "abc1234\n"})
			f.On("describe", runner.Result{Stdout: tt.describe, ExitCode: tt.describeRC})
			info, err := GitInfo(context.Background(), f, "/repo")
			if err != nil {
				t.Fatal(err)
			}
			if info.Tag != tt.wantTag || info.Version != tt.wantVer || info.Dirty != tt.wantDirty || info.Commit != "abc1234" {
				t.Errorf("got %+v", info)
			}
		})
	}
}

func TestGitInfoErrors(t *testing.T) {
	f := &runner.Fake{}
	f.Fail("status --porcelain", 128, "not a git repository")
	if _, err := GitInfo(context.Background(), f, "/x"); err == nil {
		t.Error("git status failure not reported")
	}
	f = &runner.Fake{}
	f.On("rev-parse", runner.Result{Stdout: "\n"})
	if _, err := GitInfo(context.Background(), f, "/x"); err == nil {
		t.Error("empty commit not reported")
	}
}

func TestValidTag(t *testing.T) {
	for _, ok := range []string{"abc1234", "abc1234-dirty", "v1.2_3"} {
		if !ValidTag(ok) {
			t.Errorf("%q rejected", ok)
		}
	}
	for _, bad := range []string{"", "-x", "a b", "a;rm", "a$(x)", "a/b", strings.Repeat("a", 200)} {
		if ValidTag(bad) {
			t.Errorf("%q accepted", bad)
		}
	}
}

func TestImageBuildCommands(t *testing.T) {
	f := &runner.Fake{}
	info := Info{Tag: "abc1234", Version: "v1", Commit: "abc1234"}
	if err := ServerArm64(context.Background(), f, "/repo", info); err != nil {
		t.Fatal(err)
	}
	if err := GrafanaArm64(context.Background(), f, "/repo", info); err != nil {
		t.Fatal(err)
	}
	if err := AdminArm64(context.Background(), f, "/repo", info); err != nil {
		t.Fatal(err)
	}
	lines := f.Lines()
	if want := "docker buildx build --platform linux/arm64 --load -f deploy/admin/Dockerfile -t trackky-admin:abc1234 ."; lines[2] != want {
		t.Errorf("admin build:\n got %s\nwant %s", lines[2], want)
	}
	wantServer := "docker buildx build --platform linux/arm64 --load -f server/Dockerfile --build-arg VERSION=v1 --build-arg COMMIT=abc1234 -t trackky-server:abc1234 ."
	wantGrafana := "docker buildx build --platform linux/arm64 --load -t trackky-grafana:abc1234 deploy/grafana"
	if lines[0] != wantServer {
		t.Errorf("server build:\n got %s\nwant %s", lines[0], wantServer)
	}
	if lines[1] != wantGrafana {
		t.Errorf("grafana build:\n got %s\nwant %s", lines[1], wantGrafana)
	}
	if f.Calls[0].Cmd.Dir != "/repo" {
		t.Errorf("dir = %q", f.Calls[0].Cmd.Dir)
	}
}

func TestBuildFailureIsReturned(t *testing.T) {
	f := &runner.Fake{}
	f.Fail("buildx build", 1, "boom")
	if err := ServerArm64(context.Background(), f, "/r", Info{Tag: "t"}); err == nil || !strings.Contains(err.Error(), "boom") {
		t.Errorf("err = %v", err)
	}
}

func TestBundle(t *testing.T) {
	repo := t.TempDir()
	for _, p := range []string{"deploy/docker-compose.yml", "deploy/Caddyfile", "deploy/systemd/trackky-backup.service", "deploy/systemd/trackky-backup.timer", "deploy/.env", "deploy/docker-compose.build.yml"} {
		full := filepath.Join(repo, p)
		_ = os.MkdirAll(filepath.Dir(full), 0o755)
		if err := os.WriteFile(full, []byte(p), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	out := t.TempDir()
	f := &runner.Fake{}
	if err := Bundle(context.Background(), f, repo, out); err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"docker-compose.yml", "Caddyfile", "systemd/trackky-backup.service", "systemd/trackky-backup.timer"} {
		if _, err := os.Stat(filepath.Join(out, want)); err != nil {
			t.Errorf("bundle lacks %s", want)
		}
	}
	for _, never := range []string{".env", "release.env", "docker-compose.build.yml"} {
		if _, err := os.Stat(filepath.Join(out, never)); err == nil {
			t.Errorf("bundle contains %s", never)
		}
	}
	call, ok := f.Find("go build")
	if !ok {
		t.Fatal("trk was not built")
	}
	if got := strings.Join(call.Cmd.Env, " "); got != "GOOS=linux GOARCH=arm64 CGO_ENABLED=0" {
		t.Errorf("env = %q", got)
	}
	if call.Cmd.Dir != filepath.Join(repo, "tools", "trk") || !strings.Contains(call.Text, "-o "+filepath.Join(out, "trk")) {
		t.Errorf("build call: %+v", call)
	}
}

func TestBundleMissingFile(t *testing.T) {
	if err := Bundle(context.Background(), &runner.Fake{}, t.TempDir(), t.TempDir()); err == nil {
		t.Error("missing compose file not reported")
	}
}

func TestLocalEnv(t *testing.T) {
	got := LocalEnv(Info{Version: "v", Commit: "c"})
	if strings.Join(got, ",") != "VERSION=v,COMMIT=c" {
		t.Error(got)
	}
}
