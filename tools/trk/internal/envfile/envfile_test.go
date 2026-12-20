package envfile

import (
	"bytes"
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
)

// counter is a deterministic "random" source.
type counter struct{ n byte }

func (c *counter) Read(p []byte) (int, error) {
	for i := range p {
		c.n++
		p[i] = c.n
	}
	return len(p), nil
}

type failReader struct{}

func (failReader) Read([]byte) (int, error) { return 0, errors.New("no entropy") }

func TestGenerate(t *testing.T) {
	out, err := Generate("192.168.1.50", &counter{})
	if err != nil {
		t.Fatal(err)
	}
	m := Parse(strings.NewReader(out))
	for _, k := range Keys {
		if _, ok := m[k.Name]; !ok {
			t.Errorf("generated file lacks %s", k.Name)
		}
	}
	if m["TRACKKY_HOST"] != "192.168.1.50" {
		t.Errorf("host = %q", m["TRACKKY_HOST"])
	}
	if !regexp.MustCompile(`^[0-9a-f]{64}$`).MatchString(m["API_TOKEN"]) {
		t.Errorf("API_TOKEN is not 64 hex chars (32 bytes): len %d", len(m["API_TOKEN"]))
	}
	if len(m["GRAFANA_ADMIN_PASSWORD"]) < 32 || m["GRAFANA_ADMIN_PASSWORD"] == m["API_TOKEN"] {
		t.Errorf("grafana password too short or equal to the token")
	}
	for name, want := range map[string]string{"HTTPS_PORT": "443", "HTTP_PORT": "80", "BIND_ADDR": "0.0.0.0", "LOG_LEVEL": "info", "TOMBSTONE_RETENTION_DAYS": "30", "BACKUP_KEEP": "14"} {
		if m[name] != want {
			t.Errorf("%s = %q, want default %q", name, m[name], want)
		}
	}
}

func TestGenerateSecretsDifferBetweenRuns(t *testing.T) {
	a, _ := Generate("h", nil)
	b, _ := Generate("h", nil)
	if Parse(strings.NewReader(a))["API_TOKEN"] == Parse(strings.NewReader(b))["API_TOKEN"] {
		t.Error("two generated tokens are equal")
	}
}

func TestGenerateErrors(t *testing.T) {
	for _, host := range []string{"", "a b;c", "x$(y)", "a/b"} {
		if _, err := Generate(host, &counter{}); err == nil {
			t.Errorf("host %q accepted", host)
		}
	}
	if _, err := Generate("h", failReader{}); err == nil {
		t.Error("entropy failure not reported")
	}
}

func TestWrite(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, ".env")
	if err := Write(path, "A=1\n", false); err != nil {
		t.Fatal(err)
	}
	if fi, _ := os.Stat(path); fi.Mode().Perm() != 0o600 {
		t.Errorf("mode = %v, want 0600", fi.Mode().Perm())
	}
	// Refuses to overwrite, file untouched.
	err := Write(path, "A=2\n", false)
	if !errors.Is(err, ErrExists) {
		t.Fatalf("overwrite without force: err = %v", err)
	}
	if b, _ := os.ReadFile(path); string(b) != "A=1\n" {
		t.Errorf("file changed: %q", b)
	}
	// Force replaces it and keeps 0600.
	if err := Write(path, "A=3\n", true); err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(path); string(b) != "A=3\n" {
		t.Errorf("force did not replace: %q", b)
	}
	if fi, _ := os.Stat(path); fi.Mode().Perm() != 0o600 {
		t.Errorf("mode after force = %v", fi.Mode().Perm())
	}
	if entries, _ := os.ReadDir(dir); len(entries) != 1 {
		t.Errorf("temp files left behind: %v", entries)
	}
}

func TestWriteRefusesSymlinkEvenWithForce(t *testing.T) {
	dir := t.TempDir()
	target := filepath.Join(dir, "real")
	if err := os.WriteFile(target, []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(dir, "link")
	if err := os.Symlink(target, link); err != nil {
		t.Skip("no symlinks")
	}
	for _, force := range []bool{false, true} {
		if err := Write(link, "y", force); err == nil {
			t.Errorf("wrote through a symlink (force=%v)", force)
		}
	}
	if b, _ := os.ReadFile(target); string(b) != "x" {
		t.Error("symlink target modified")
	}
}

func TestWriteMissingDir(t *testing.T) {
	if err := Write(filepath.Join(t.TempDir(), "no", "dir", ".env"), "a", false); err == nil {
		t.Error("missing directory not reported")
	}
}

func TestParseAndCheck(t *testing.T) {
	m := Parse(strings.NewReader("# c\n\nAPI_TOKEN=abc\nexport TRACKKY_HOST=\"h\"\nGRAFANA_ADMIN_PASSWORD=\nVERSION=dev\nnonsense\nBACKUP_KEEP='3'\n"))
	if m["TRACKKY_HOST"] != "h" || m["BACKUP_KEEP"] != "3" || m["API_TOKEN"] != "abc" {
		t.Fatalf("parse: %v", m)
	}
	rep := Check(m)
	if strings.Join(rep.Missing, ",") != "GRAFANA_ADMIN_PASSWORD" {
		t.Errorf("missing = %v", rep.Missing)
	}
	if strings.Join(rep.Unknown, ",") != "VERSION" {
		t.Errorf("unknown = %v", rep.Unknown)
	}
	if strings.Join(rep.Present, ",") != "TRACKKY_HOST,API_TOKEN,BACKUP_KEEP" {
		t.Errorf("present = %v", rep.Present)
	}
}

func TestParseFileMissing(t *testing.T) {
	m, err := ParseFile(filepath.Join(t.TempDir(), "nope"))
	if err != nil || len(m) != 0 {
		t.Errorf("got %v, %v", m, err)
	}
}

// The compose file must agree with the key list: every required compose variable is a key,
// and every key is used by compose unless it is read by trk itself.
func TestKeysMatchComposeFile(t *testing.T) {
	b, err := os.ReadFile("../../../../deploy/docker-compose.yml")
	if err != nil {
		t.Skip("compose file not found: " + err.Error())
	}
	compose := string(b)
	req := regexp.MustCompile(`\$\{([A-Z_]+):\?`).FindAllStringSubmatch(compose, -1)
	if len(req) == 0 {
		t.Fatal("no required variables found in the compose file")
	}
	for _, m := range req {
		k, ok := Lookup(m[1])
		if !ok || !k.Required {
			t.Errorf("compose requires %s but it is not a required key", m[1])
		}
	}
	for _, k := range Keys {
		if k.NotCompose {
			continue
		}
		if !regexp.MustCompile(`\$\{` + k.Name + `[:}-]`).MatchString(compose) {
			t.Errorf("key %s is not referenced by the compose file", k.Name)
		}
		if k.Required && !regexp.MustCompile(`\$\{`+k.Name+`:\?`).MatchString(compose) {
			t.Errorf("required key %s has no ${%s:?} check in compose", k.Name, k.Name)
		}
	}
}

func TestDetectHostIsValidOrEmpty(t *testing.T) {
	if h := DetectHost(); h != "" && !ValidHost(h) {
		t.Errorf("detected host %q is invalid", h)
	}
}

func TestNames(t *testing.T) {
	var buf bytes.Buffer
	buf.WriteString(strings.Join(Names(), ","))
	if !strings.HasPrefix(buf.String(), "TRACKKY_HOST,API_TOKEN") {
		t.Error(buf.String())
	}
}

func TestRemoteHostIsOptionalAndDocumented(t *testing.T) {
	k, ok := Lookup("TRACKKY_REMOTE_HOST")
	if !ok || k.Required || k.Default != "" || k.Doc == "" {
		t.Fatalf("key = %+v, found %v", k, ok)
	}
	out, err := Generate("192.168.1.50", nil)
	if err != nil {
		t.Fatal(err)
	}
	m := Parse(strings.NewReader(out))
	if v, present := m["TRACKKY_REMOTE_HOST"]; !present || v != "" {
		t.Errorf("generated TRACKKY_REMOTE_HOST = %q (present %v), want empty", v, present)
	}
	if rep := Check(Parse(strings.NewReader("TRACKKY_HOST=h\nAPI_TOKEN=a\nGRAFANA_ADMIN_PASSWORD=g\n"))); len(rep.Missing) != 0 {
		t.Errorf("remote host reported missing: %v", rep.Missing)
	}
}

func TestSet(t *testing.T) {
	tests := []struct {
		name, in string
		upd      map[string]string
		want     string
	}{
		{"replace keeps comments and order", "# c\nA=1\nB=2\n", map[string]string{"A": "9"}, "# c\nA=9\nB=2\n"},
		{"append missing", "A=1\n", map[string]string{"B": "2"}, "A=1\nB=2\n"},
		{"append after missing newline", "A=1", map[string]string{"B": "2"}, "A=1\nB=2\n"},
		{"empty file", "", map[string]string{"B": "2"}, "B=2\n"},
		{"export prefix kept", "export A=1\n", map[string]string{"A": "2"}, "export A=2\n"},
		{"commented key is not replaced", "# A=1\n", map[string]string{"A": "2"}, "# A=1\nA=2\n"},
		{"empty value", "A=1\n", map[string]string{"A": ""}, "A=\n"},
		{"several, appended sorted", "A=1\n", map[string]string{"Z": "z", "B": "b"}, "A=1\nB=b\nZ=z\n"},
		{"only the first duplicate", "A=1\nA=2\n", map[string]string{"A": "3"}, "A=3\nA=2\n"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := Set(tt.in, tt.upd); got != tt.want {
				t.Errorf("Set = %q, want %q", got, tt.want)
			}
		})
	}
}

func TestAdminPasswordHashKeyIsOptional(t *testing.T) {
	k, ok := Lookup("ADMIN_PASSWORD_HASH")
	if !ok || k.Required || k.Default != "" {
		t.Fatalf("key = %+v, found %v", k, ok)
	}
}
