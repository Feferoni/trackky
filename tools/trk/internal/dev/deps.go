package dev

import (
	"context"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"trackky/tools/trk/internal/runner"
)

// Deps is the report-only dependency check: it never edits files.
//  1. govulncheck on the server
//  2. newer versions of the server's direct Go modules
//  3. newer stable versions for android/gradle/libs.versions.toml (Google Maven, Maven Central,
//     Gradle plugin portal, plain HTTP)
//  4. whether the tag of each docker image pinned by digest now points at another digest
//  5. mise outdated --bump
//
// A failed lookup is reported for that item and does not stop the others.
type Deps struct {
	R    runner.Runner
	Out  io.Writer
	Root string
	HTTP *http.Client

	GoogleMaven  string
	MavenCentral string
	PluginPortal string
	LookPath     func(string) (string, error)
}

// ErrVulnerabilities is returned when govulncheck exits non-zero.
var ErrVulnerabilities = errors.New("govulncheck reported vulnerabilities (or could not reach its database)")

func (d *Deps) have(name string) bool {
	look := d.LookPath
	if look == nil {
		look = exec.LookPath
	}
	_, err := look(name)
	return err == nil
}

func (d *Deps) printf(format string, a ...any) { fmt.Fprintf(d.Out, format+"\n", a...) }
func (d *Deps) section(title string)           { fmt.Fprintf(d.Out, "\n== %s\n", title) }

func indent(s string) string {
	s = strings.TrimRight(s, "\n")
	if s == "" {
		return ""
	}
	return "  " + strings.ReplaceAll(s, "\n", "\n  ") + "\n"
}

func (d *Deps) client() *http.Client {
	if d.HTTP != nil {
		return d.HTTP
	}
	return &http.Client{Timeout: 20 * time.Second}
}

// Run prints the report. It returns ErrVulnerabilities if govulncheck failed.
func (d *Deps) Run(ctx context.Context) error {
	var result error
	serverDir := filepath.Join(d.Root, "server")
	_, goModErr := os.Stat(filepath.Join(serverDir, "go.mod"))
	hasMod := goModErr == nil

	d.section("Go vulnerabilities (govulncheck)")
	switch {
	case !hasMod:
		d.printf("  skipped: server/go.mod not found")
	case !d.have("govulncheck"):
		d.printf("  skipped: govulncheck not installed (mise install)")
	default:
		res, err := d.R.Run(ctx, runner.Cmd{Name: "govulncheck", Args: []string{"./..."}, Dir: serverDir})
		fmt.Fprint(d.Out, indent(res.Stdout+res.Stderr))
		if err != nil {
			d.printf("  ✗ govulncheck exited %d (vulnerabilities found, or the vulnerability database could not be reached)", res.ExitCode)
			result = ErrVulnerabilities
		}
	}

	d.section("Go module updates (direct dependencies)")
	if !hasMod || !d.have("go") {
		d.printf("  skipped: go or server/go.mod missing")
	} else {
		res, err := d.R.Run(ctx, runner.Cmd{Name: "go", Dir: serverDir, Args: []string{
			"list", "-m", "-u", "-f", `{{if and (not .Indirect) (not .Main)}}{{.Path}} {{.Version}}{{if .Update}} -> {{.Update.Version}}{{end}}{{end}}`, "all",
		}})
		if err != nil {
			d.printf("  ✗ go list failed (offline?): %s", lastLine(res.Stdout+res.Stderr))
		} else {
			n := 0
			for _, l := range strings.Split(res.Stdout, "\n") {
				if strings.Contains(l, "->") {
					d.printf("  ↑ %s", strings.TrimSpace(l))
					n++
				}
			}
			if n == 0 {
				d.printf("  ✓ all direct modules are current")
			}
		}
	}

	d.section("Android dependencies (libs.versions.toml, stable versions only)")
	tomlPath := filepath.Join(d.Root, "android", "gradle", "libs.versions.toml")
	if b, err := os.ReadFile(tomlPath); err != nil {
		d.printf("  skipped: %s not found", tomlPath)
	} else {
		d.checkAndroid(ctx, string(b))
	}

	d.section("Docker images pinned by digest")
	if !d.have("docker") {
		d.printf("  skipped: docker not installed")
	} else {
		d.checkImages(ctx)
	}

	d.section("mise tools (mise outdated --bump)")
	if !d.have("mise") {
		d.printf("  skipped: mise not installed")
	} else {
		res, _ := d.R.Run(ctx, runner.Cmd{Name: "mise", Args: []string{"outdated", "--bump"}, Dir: d.Root})
		fmt.Fprint(d.Out, indent(res.Stdout+res.Stderr))
	}
	return result
}

// ---- Android

// Entry is one dependency taken from libs.versions.toml.
type Entry struct{ Kind, Name, Version string }

var (
	sectionRe = regexp.MustCompile(`^\[([^\]]+)\]`)
	versionKV = regexp.MustCompile(`^([A-Za-z0-9_.-]+)\s*=\s*"([^"]*)"`)
	moduleRe  = regexp.MustCompile(`module\s*=\s*"([^"]*)"`)
	idRe      = regexp.MustCompile(`\bid\s*=\s*"([^"]*)"`)
	refRe     = regexp.MustCompile(`version\.ref\s*=\s*"([^"]*)"`)
)

// ParseCatalog returns the libraries and plugins that have a version.ref.
func ParseCatalog(toml string) []Entry {
	versions := map[string]string{}
	var raw []Entry // Version holds the ref until resolved
	section := ""
	for _, line := range strings.Split(toml, "\n") {
		t := strings.TrimSpace(line)
		if t == "" || strings.HasPrefix(t, "#") {
			continue
		}
		if m := sectionRe.FindStringSubmatch(t); m != nil {
			section = m[1]
			continue
		}
		switch section {
		case "versions":
			if m := versionKV.FindStringSubmatch(t); m != nil {
				versions[m[1]] = m[2]
			}
		case "libraries", "plugins":
			var name, kind string
			if section == "libraries" {
				if m := moduleRe.FindStringSubmatch(t); m != nil {
					name, kind = m[1], "lib"
				}
			} else if m := idRe.FindStringSubmatch(t); m != nil {
				name, kind = m[1], "plugin"
			}
			if r := refRe.FindStringSubmatch(t); name != "" && r != nil {
				raw = append(raw, Entry{Kind: kind, Name: name, Version: r[1]})
			}
		}
	}
	var out []Entry
	for _, e := range raw {
		if v, ok := versions[e.Version]; ok {
			out = append(out, Entry{e.Kind, e.Name, v})
		}
	}
	return out
}

var (
	versionTag = regexp.MustCompile(`<version>([^<]+)</version>`)
	stableRe   = regexp.MustCompile(`^[0-9]+(\.[0-9]+)*$`)
)

// StableLatest is the highest all-numeric version in a maven-metadata.xml document.
func StableLatest(xml string) string {
	var vs []string
	for _, m := range versionTag.FindAllStringSubmatch(xml, -1) {
		if stableRe.MatchString(m[1]) {
			vs = append(vs, m[1])
		}
	}
	if len(vs) == 0 {
		return ""
	}
	sort.Slice(vs, func(i, j int) bool { return CompareVersions(vs[i], vs[j]) < 0 })
	return vs[len(vs)-1]
}

// CompareVersions compares dotted numeric versions like `sort -V`.
func CompareVersions(a, b string) int {
	as, bs := strings.Split(a, "."), strings.Split(b, ".")
	for i := 0; i < len(as) || i < len(bs); i++ {
		var x, y int
		if i < len(as) {
			x, _ = strconv.Atoi(as[i])
		}
		if i < len(bs) {
			y, _ = strconv.Atoi(bs[i])
		}
		if x != y {
			if x < y {
				return -1
			}
			return 1
		}
	}
	return 0
}

func (d *Deps) fetch(ctx context.Context, url string) (string, bool) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return "", false
	}
	resp, err := d.client().Do(req)
	if err != nil {
		return "", false
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return "", false
	}
	b, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	return string(b), err == nil
}

func (d *Deps) bases(e Entry) []string {
	google, central, portal := d.GoogleMaven, d.MavenCentral, d.PluginPortal
	if google == "" {
		google = "https://dl.google.com/dl/android/maven2"
	}
	if central == "" {
		central = "https://repo.maven.apache.org/maven2"
	}
	if portal == "" {
		portal = "https://plugins.gradle.org/m2"
	}
	if e.Kind == "lib" {
		group, _, _ := strings.Cut(e.Name, ":")
		for _, p := range []string{"androidx.", "com.android.", "com.google.android."} {
			if strings.HasPrefix(group, p) {
				return []string{google, central}
			}
		}
		return []string{central, google}
	}
	if strings.HasPrefix(e.Name, "com.android.") {
		return []string{google, portal}
	}
	return []string{portal, central}
}

func artifactPath(e Entry) string {
	if e.Kind == "lib" {
		group, artifact, _ := strings.Cut(e.Name, ":")
		return strings.ReplaceAll(group, ".", "/") + "/" + artifact
	}
	return strings.ReplaceAll(e.Name, ".", "/") + "/" + e.Name + ".gradle.plugin"
}

func (d *Deps) checkAndroid(ctx context.Context, toml string) {
	seen := map[Entry]bool{}
	for _, e := range ParseCatalog(toml) {
		if seen[e] {
			continue
		}
		seen[e] = true
		found := false
		for _, base := range d.bases(e) {
			body, ok := d.fetch(ctx, base+"/"+artifactPath(e)+"/maven-metadata.xml")
			if !ok {
				continue
			}
			found = true
			latest := StableLatest(body)
			switch {
			case latest == "":
				d.printf("  ? %s %s: no stable version in the metadata", e.Name, e.Version)
			case latest != e.Version && CompareVersions(latest, e.Version) > 0:
				d.printf("  ↑ %s %s -> %s", e.Name, e.Version, latest)
			default:
				d.printf("  ✓ %s %s", e.Name, e.Version)
			}
			break
		}
		if !found {
			d.printf("  ✗ %s %s: could not fetch version metadata (offline, or not published where expected)", e.Name, e.Version)
		}
	}
}

// ---- Docker

var pinnedRe = regexp.MustCompile(`[A-Za-z0-9._/-]+(:[A-Za-z0-9._-]+)?@sha256:[0-9a-f]{64}`)

// PinnedImages returns the digest-pinned image references in the Dockerfiles and compose files
// under deploy/ and server/.
func PinnedImages(root string) []string {
	set := map[string]bool{}
	for _, dir := range []string{"deploy", "server"} {
		_ = filepath.WalkDir(filepath.Join(root, dir), func(path string, de fs.DirEntry, err error) error {
			if err != nil || de.IsDir() {
				return nil
			}
			n := de.Name()
			if !(strings.HasPrefix(n, "Dockerfile") || (strings.HasPrefix(n, "docker-compose") && strings.HasSuffix(n, ".yml"))) {
				return nil
			}
			if b, err := os.ReadFile(path); err == nil {
				for _, m := range pinnedRe.FindAllString(string(b), -1) {
					set[m] = true
				}
			}
			return nil
		})
	}
	out := make([]string, 0, len(set))
	for r := range set {
		out = append(out, r)
	}
	sort.Strings(out)
	return out
}

func (d *Deps) checkImages(ctx context.Context) {
	refs := PinnedImages(d.Root)
	if len(refs) == 0 {
		d.printf("  no digest-pinned images found")
		return
	}
	for _, ref := range refs {
		tagref, pinned, _ := strings.Cut(ref, "@")
		res, err := d.R.Run(ctx, runner.Cmd{Name: "docker", Args: []string{"buildx", "imagetools", "inspect", tagref}})
		if err != nil {
			d.printf("  ✗ %s: inspect failed (offline?): %s", tagref, lastLine(res.Stdout+res.Stderr))
			continue
		}
		current := ""
		for _, l := range strings.Split(res.Stdout, "\n") {
			if strings.HasPrefix(l, "Digest:") {
				current = strings.TrimSpace(strings.TrimPrefix(l, "Digest:"))
				break
			}
		}
		switch {
		case current == "":
			d.printf("  ✗ %s: no digest in the inspect output", tagref)
		case current == pinned:
			d.printf("  ✓ %s unchanged", tagref)
		default:
			d.printf("  ↑ %s: tag now points at %s (pinned %s)", tagref, current, pinned)
		}
	}
}
