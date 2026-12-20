package dev

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"trackky/tools/trk/internal/runner"
)

const catalog = `[versions]
agp = "9.5.3"
coreKtx = "1.19.0"
junit = "4.13.2"
timber = "5.0.1"
okhttp = "5.5.1"

[libraries]
androidx-core-ktx = { module = "androidx.core:core-ktx", version.ref = "coreKtx" }
androidx-compose-ui = { module = "androidx.compose.ui:ui" }
junit = { module = "junit:junit", version.ref = "junit" }
timber = { module = "com.jakewharton.timber:timber", version.ref = "timber" }
okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
`

const (
	oldDigest  = "sha256:1111111111111111111111111111111111111111111111111111111111111111"
	sameDigest = "sha256:2222222222222222222222222222222222222222222222222222222222222222"
	newDigest  = "sha256:3333333333333333333333333333333333333333333333333333333333333333"
)

func meta(vs ...string) string {
	var b strings.Builder
	b.WriteString("<metadata><versioning><versions>\n")
	for _, v := range vs {
		fmt.Fprintf(&b, "<version>%s</version>\n", v)
	}
	b.WriteString("</versions></versioning></metadata>\n")
	return b.String()
}

type depsEnv struct {
	d    *Deps
	fake *runner.Fake
	out  *bytes.Buffer
	root string
	urls []string
}

func newDeps(t *testing.T, online bool) *depsEnv {
	t.Helper()
	root := t.TempDir()
	write := func(p, c string) {
		full := filepath.Join(root, p)
		_ = os.MkdirAll(filepath.Dir(full), 0o755)
		if err := os.WriteFile(full, []byte(c), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	write("server/go.mod", "module x\n\ngo 1.27\n")
	write("android/gradle/libs.versions.toml", catalog)
	write("server/Dockerfile", "FROM --platform=$BUILDPLATFORM golang:1.27-alpine@"+oldDigest+" AS build\nFROM gcr.io/distroless/static-debian12:nonroot@"+sameDigest+"\n")
	write("deploy/docker-compose.yml", "services:\n  caddy:\n    image: caddy:2-alpine@"+sameDigest+"\n  s:\n    image: trackky-server:${TRACKKY_TAG:-local}\n")
	e := &depsEnv{fake: &runner.Fake{}, out: &bytes.Buffer{}, root: root}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		e.urls = append(e.urls, r.URL.Path)
		if !online {
			http.Error(w, "down", http.StatusServiceUnavailable)
			return
		}
		p := r.URL.Path
		switch {
		case strings.HasPrefix(p, "/g/androidx/core/core-ktx/"):
			fmt.Fprint(w, meta("1.18.0", "1.19.0", "1.20.0", "1.20.1", "1.21.0-alpha01", "1.21.0-rc01"))
		case strings.HasPrefix(p, "/c/junit/junit/"):
			fmt.Fprint(w, meta("4.12", "4.13.2", "5.0.0-M1"))
		case strings.Contains(p, "/jakewharton/timber/"):
			http.NotFound(w, r)
		case strings.HasPrefix(p, "/c/com/squareup/okhttp3/okhttp/"):
			fmt.Fprint(w, meta("5.5.0", "5.5.1", "5.6.0-beta01"))
		case strings.HasPrefix(p, "/g/com/android/application/"):
			fmt.Fprint(w, meta("9.5.3", "9.6.0-alpha02"))
		default:
			http.NotFound(w, r)
		}
	}))
	t.Cleanup(srv.Close)
	e.d = &Deps{
		R: e.fake, Out: e.out, Root: root, HTTP: srv.Client(),
		GoogleMaven: srv.URL + "/g", MavenCentral: srv.URL + "/c", PluginPortal: srv.URL + "/p",
		LookPath: func(string) (string, error) { return "/bin/x", nil },
	}
	if online {
		e.fake.On("govulncheck", runner.Result{Stdout: "No vulnerabilities found.\n"})
		e.fake.On("go list -m -u", runner.Result{Stdout: "modernc.org/sqlite v1.40.0 -> v1.41.2\ngithub.com/google/uuid v1.6.0\n"})
		e.fake.On("imagetools inspect golang:1.27-alpine", runner.Result{Stdout: "Name: x\nDigest:    " + newDigest + "\n"})
		e.fake.On("imagetools inspect", runner.Result{Stdout: "Name: x\nDigest:    " + sameDigest + "\n"})
		e.fake.On("mise outdated --bump", runner.Result{Stdout: "go  1.27.5  1.27.6\n"})
	} else {
		e.fake.Fail("go list", 1, "go: dial tcp: lookup proxy.golang.org: no such host")
		e.fake.Fail("imagetools", 1, "ERROR: failed to resolve: no such host")
	}
	return e
}

func TestParseCatalog(t *testing.T) {
	got := ParseCatalog(catalog)
	var names []string
	for _, e := range got {
		names = append(names, e.Kind+" "+e.Name+" "+e.Version)
	}
	want := "lib androidx.core:core-ktx 1.19.0,lib junit:junit 4.13.2,lib com.jakewharton.timber:timber 5.0.1,lib com.squareup.okhttp3:okhttp 5.5.1,plugin com.android.application 9.5.3"
	if strings.Join(names, ",") != want {
		t.Errorf("got\n%s\nwant\n%s", strings.Join(names, "\n"), want)
	}
}

func TestStableLatestAndCompare(t *testing.T) {
	if got := StableLatest(meta("1.9.0", "1.10.0", "1.10.1", "2.0.0-rc1", "2.0.0-beta")); got != "1.10.1" {
		t.Errorf("latest = %s (must sort numerically, ignore pre-releases)", got)
	}
	if StableLatest(meta("1.0-alpha")) != "" || StableLatest("") != "" {
		t.Error("expected empty")
	}
	for _, tt := range []struct {
		a, b string
		want int
	}{{"1.2", "1.10", -1}, {"2.0", "1.99", 1}, {"1.0", "1.0.0", 0}, {"4.13.2", "4.13.2", 0}} {
		if got := CompareVersions(tt.a, tt.b); got != tt.want {
			t.Errorf("Compare(%s,%s) = %d", tt.a, tt.b, got)
		}
	}
}

func TestDepsOnline(t *testing.T) {
	e := newDeps(t, true)
	before := snapshot(t, e.root)
	if err := e.d.Run(context.Background()); err != nil {
		t.Fatalf("%v\n%s", err, e.out)
	}
	text := e.out.String()
	for _, want := range []string{
		"↑ androidx.core:core-ktx 1.19.0 -> 1.20.1",
		"✓ junit:junit 4.13.2",
		"✓ com.squareup.okhttp3:okhttp 5.5.1",
		"✓ com.android.application 9.5.3",
		"✗ com.jakewharton.timber:timber 5.0.1: could not fetch",
		"↑ modernc.org/sqlite v1.40.0 -> v1.41.2",
		"No vulnerabilities found.",
		"↑ golang:1.27-alpine: tag now points at " + newDigest,
		"✓ caddy:2-alpine unchanged",
		"✓ gcr.io/distroless/static-debian12:nonroot unchanged",
		"go  1.27.5  1.27.6",
	} {
		if !strings.Contains(text, want) {
			t.Errorf("output lacks %q:\n%s", want, text)
		}
	}
	for _, never := range []string{"compose.ui", "uuid", "trackky-server:local", "1.21.0"} {
		if strings.Contains(text, never) {
			t.Errorf("output contains %q:\n%s", never, text)
		}
	}
	if !contains(e.urls, "/g/androidx/core/core-ktx/maven-metadata.xml") || !contains(e.urls, "/c/junit/junit/maven-metadata.xml") {
		t.Errorf("wrong repositories used: %v", e.urls)
	}
	if !e.fake.Has("docker buildx imagetools inspect golang:1.27-alpine") || e.fake.Has("imagetools inspect golang:1.27-alpine@") {
		t.Error("must inspect the tag, not the digest")
	}
	if after := snapshot(t, e.root); after != before {
		t.Error("report-only run changed files")
	}
}

func snapshot(t *testing.T, root string) string {
	t.Helper()
	var b strings.Builder
	_ = filepath.Walk(root, func(p string, fi os.FileInfo, err error) error {
		if err == nil && !fi.IsDir() {
			c, _ := os.ReadFile(p)
			fmt.Fprintf(&b, "%s:%s\n", p, c)
		}
		return nil
	})
	return b.String()
}

func contains(s []string, v string) bool {
	for _, x := range s {
		if x == v {
			return true
		}
	}
	return false
}

func TestDepsOfflineReportsEachItemAndContinues(t *testing.T) {
	e := newDeps(t, false)
	e.fake.On("govulncheck", runner.Result{Stdout: "No vulnerabilities found.\n"})
	if err := e.d.Run(context.Background()); err != nil {
		t.Fatalf("offline must not fail: %v", err)
	}
	text := e.out.String()
	for _, want := range []string{"✗ androidx.core:core-ktx 1.19.0: could not fetch", "✗ golang:1.27-alpine: inspect failed", "✗ go list failed", "== mise tools"} {
		if !strings.Contains(text, want) {
			t.Errorf("output lacks %q:\n%s", want, text)
		}
	}
}

func TestDepsVulnerabilitiesFail(t *testing.T) {
	e := newDeps(t, true)
	e.fake.Rules = append([]*runner.Rule{{Match: "govulncheck", Result: runner.Result{Stdout: "Vulnerability #1: GO-2026-0001\n", ExitCode: 3}}}, e.fake.Rules...)
	err := e.d.Run(context.Background())
	if !errors.Is(err, ErrVulnerabilities) {
		t.Fatalf("err = %v", err)
	}
	for _, want := range []string{"GO-2026-0001", "govulncheck exited 3", "== Docker images"} {
		if !strings.Contains(e.out.String(), want) {
			t.Errorf("output lacks %q:\n%s", want, e.out)
		}
	}
}

func TestDepsSkipsMissingTools(t *testing.T) {
	e := newDeps(t, true)
	e.d.LookPath = func(string) (string, error) { return "", errors.New("no") }
	if err := e.d.Run(context.Background()); err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"skipped: govulncheck not installed", "skipped: go or server/go.mod missing", "skipped: docker not installed", "skipped: mise not installed"} {
		if !strings.Contains(e.out.String(), want) {
			t.Errorf("output lacks %q:\n%s", want, e.out)
		}
	}
}

func TestDepsEmptyRepo(t *testing.T) {
	e := newDeps(t, true)
	e.d.Root = t.TempDir()
	if err := e.d.Run(context.Background()); err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"skipped: server/go.mod not found", "libs.versions.toml not found", "no digest-pinned images found"} {
		if !strings.Contains(e.out.String(), want) {
			t.Errorf("output lacks %q:\n%s", want, e.out)
		}
	}
}
