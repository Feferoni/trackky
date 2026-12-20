package android

import (
	"bytes"
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"trackky/tools/trk/internal/runner"
)

type zeroReader struct{ b byte }

func (z zeroReader) Read(p []byte) (int, error) {
	for i := range p {
		p[i] = z.b
	}
	return len(p), nil
}

// fakeKeytool makes a runner whose keytool "creates" the keystore file named after -keystore.
func fakeKeytool() *runner.Fake {
	f := &runner.Fake{}
	r := f.On("keytool", runner.Result{})
	r.Fn = func(c runner.Cmd) runner.Result {
		for i, a := range c.Args {
			if a == "-keystore" {
				_ = os.WriteFile(c.Args[i+1], []byte("ks"), 0o644)
			}
		}
		return runner.Result{}
	}
	return f
}

func newKeystore(t *testing.T) (*Keystore, *runner.Fake, *bytes.Buffer, string) {
	t.Helper()
	home := t.TempDir()
	f := fakeKeytool()
	out := &bytes.Buffer{}
	return &Keystore{R: f, Out: out, Home: home, Rand: zeroReader{7}}, f, out, home
}

func TestKeystoreCreatesKeyAndPropertiesWithoutPrintingThePassword(t *testing.T) {
	k, fake, out, home := newKeystore(t)
	if err := k.Create(context.Background()); err != nil {
		t.Fatal(err)
	}
	props := PropertiesPath(home)
	fi, err := os.Stat(props)
	if err != nil {
		t.Fatal(err)
	}
	if fi.Mode().Perm() != 0o600 {
		t.Errorf("properties mode %v", fi.Mode().Perm())
	}
	ks := DefaultKeystorePath(home)
	if fi, err := os.Stat(ks); err != nil || fi.Mode().Perm() != 0o600 {
		t.Errorf("keystore: %v %v", fi, err)
	}
	b, _ := os.ReadFile(props)
	text := string(b)
	for _, want := range []string{"keystore=" + ks, "alias=trackky", "storePassword=", "keyPassword="} {
		if !strings.Contains(text, want) {
			t.Errorf("properties lack %q:\n%s", want, text)
		}
	}
	var pw string
	for _, l := range strings.Split(text, "\n") {
		if v, ok := strings.CutPrefix(l, "storePassword="); ok {
			pw = v
		}
	}
	if len(pw) < 20 {
		t.Fatalf("generated password too short: %q", pw)
	}
	if strings.Contains(out.String(), pw) {
		t.Errorf("password printed: %s", out)
	}
	for _, c := range fake.Calls {
		if strings.Contains(c.Text, pw) {
			t.Errorf("password on the command line: %s", c.Text)
		}
		if !strings.Contains(strings.Join(c.Cmd.Env, " "), "TRACKKY_KS_PASS="+pw) {
			t.Errorf("password not passed through the environment: %v", c.Cmd.Env)
		}
		for _, want := range []string{"-genkeypair", "-validity 10980", "-keyalg EC", "-storepass:env"} {
			if !strings.Contains(c.Text, want) {
				t.Errorf("keytool line lacks %q: %s", want, c.Text)
			}
		}
	}
	if !strings.Contains(out.String(), "BACK UP") || !strings.Contains(out.String(), "uninstalled") {
		t.Errorf("no backup warning: %s", out)
	}
}

func TestKeystoreRSA(t *testing.T) {
	k, fake, _, _ := newKeystore(t)
	k.Algorithm = "RSA"
	if err := k.Create(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !fake.Has("-keyalg RSA -keysize 4096") {
		t.Errorf("calls: %v", fake.Lines())
	}
	k, fake, _, _ = newKeystore(t)
	k.Algorithm = "DSA"
	if err := k.Create(context.Background()); err == nil || fake.Has("keytool") {
		t.Errorf("unknown algorithm accepted: %v", err)
	}
}

func TestKeystoreRefusesToOverwrite(t *testing.T) {
	for _, existing := range []func(home string) string{DefaultKeystorePath, PropertiesPath} {
		k, fake, _, home := newKeystore(t)
		path := existing(home)
		if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte("precious"), 0o600); err != nil {
			t.Fatal(err)
		}
		err := k.Create(context.Background())
		if err == nil || !strings.Contains(err.Error(), "not overwriting") {
			t.Fatalf("err = %v", err)
		}
		if len(fake.Calls) != 0 {
			t.Errorf("keytool ran: %v", fake.Lines())
		}
		if b, _ := os.ReadFile(path); string(b) != "precious" {
			t.Errorf("%s was changed", path)
		}
	}
}

func TestKeystoreKeytoolFailureLeavesNothingBehind(t *testing.T) {
	k, fake, _, home := newKeystore(t)
	fake.Rules = nil
	fake.Fail("keytool", 1, "keytool error")
	err := k.Create(context.Background())
	if err == nil || !strings.Contains(err.Error(), "keytool failed") {
		t.Fatalf("err = %v", err)
	}
	if _, err := os.Stat(PropertiesPath(home)); err == nil {
		t.Error("properties written after a failure")
	}
}

func TestKeystorePrompt(t *testing.T) {
	for name, tc := range map[string]struct {
		in, want string // want: error text, "" for success
	}{
		"ok":         {"correct horse battery\n", ""},
		"no newline": {"correct horse battery", ""},
		"too short":  {"abc\n", "at least"},
		"empty":      {"", "no password on stdin"},
	} {
		t.Run(name, func(t *testing.T) {
			k, fake, out, home := newKeystore(t)
			k.Prompt = true
			k.Stdin = strings.NewReader(tc.in)
			err := k.Create(context.Background())
			if tc.want != "" {
				if err == nil || !strings.Contains(err.Error(), tc.want) {
					t.Fatalf("err = %v", err)
				}
				if len(fake.Calls) != 0 {
					t.Error("keytool ran")
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			b, _ := os.ReadFile(PropertiesPath(home))
			if !strings.Contains(string(b), "storePassword=correct horse battery\n") {
				t.Errorf("properties: %s", b)
			}
			if strings.Contains(out.String(), "horse") {
				t.Error("password printed")
			}
		})
	}
}

func TestPropEscape(t *testing.T) {
	for in, want := range map[string]string{`a\b`: `a\\b`, " lead": `\ lead`, "plain": "plain"} {
		if got := propEscape(in); got != want {
			t.Errorf("propEscape(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestCheckReleaseSigning(t *testing.T) {
	env := func(m map[string]string) func(string) string { return func(k string) string { return m[k] } }
	write := func(t *testing.T, mode os.FileMode) string {
		home := t.TempDir()
		_ = os.MkdirAll(ConfigDir(home), 0o700)
		if err := os.WriteFile(PropertiesPath(home), []byte("x"), mode); err != nil {
			t.Fatal(err)
		}
		return home
	}
	tests := []struct {
		name    string
		home    func(t *testing.T) string
		env     map[string]string
		wantErr string
	}{
		{"file, mode 600", func(t *testing.T) string { return write(t, 0o600) }, nil, ""},
		{"missing", func(t *testing.T) string { return t.TempDir() }, nil, "Create the signing key once:\nOn the PC (in /repo):  mise run android:keystore"},
		{"group readable", func(t *testing.T) string { return write(t, 0o640) }, nil, "Make it private:\nOn the PC (in /repo):  chmod 600 "},
		{"env wins over a missing file", func(t *testing.T) string { return t.TempDir() }, map[string]string{"TRACKKY_KEYSTORE": "/k"}, ""},
	}
	for _, tt := range tests {
		err := CheckReleaseSigning("/repo", tt.home(t), env(tt.env))
		if tt.wantErr == "" && err != nil || tt.wantErr != "" && (err == nil || !strings.Contains(err.Error(), tt.wantErr)) {
			t.Errorf("%s: %v, want %q", tt.name, err, tt.wantErr)
		}
	}
}
