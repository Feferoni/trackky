package android

import (
	"bufio"
	"context"
	"crypto/rand"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
	"trackky/tools/trk/internal/hint"

	"trackky/tools/trk/internal/runner"
)

// DefaultAlias is the key alias inside the release keystore.
const DefaultAlias = "trackky"

// minPasswordLen is what we accept for a typed password (keytool itself needs 6).
const minPasswordLen = 8

// ConfigDir is where the release signing key and its settings live: never inside the repo.
func ConfigDir(home string) string { return filepath.Join(home, ".config", "trackky") }

// PropertiesPath is the file Gradle reads the signing settings from (mode 0600).
func PropertiesPath(home string) string { return filepath.Join(ConfigDir(home), "release.properties") }

// DefaultKeystorePath is where the keystore task puts the keystore.
func DefaultKeystorePath(home string) string {
	return filepath.Join(ConfigDir(home), "trackky-release.jks")
}

// Keystore creates the release keystore and the properties file Gradle reads.
type Keystore struct {
	R      runner.Runner
	Out    io.Writer
	Stdin  io.Reader // the password line when Prompt is set
	Rand   io.Reader // nil: crypto/rand
	Home   string
	Path   string // default: DefaultKeystorePath(Home)
	Alias  string // default: DefaultAlias
	Prompt bool   // read the password from Stdin instead of generating one
	// Algorithm is "RSA" (4096 bits) or "EC" (P-256, the default).
	Algorithm string
}

func (k *Keystore) keystorePath() string {
	if k.Path != "" {
		return k.Path
	}
	return DefaultKeystorePath(k.Home)
}

func (k *Keystore) alias() string {
	if k.Alias != "" {
		return k.Alias
	}
	return DefaultAlias
}

func (k *Keystore) password() (string, error) {
	if k.Prompt {
		line, err := bufio.NewReader(k.Stdin).ReadString('\n')
		if err != nil && (!errors.Is(err, io.EOF) || line == "") {
			return "", errors.New("--prompt: no password on stdin (pipe one line in, e.g. `read -rs p; echo \"$p\" | mise run android:keystore -- --prompt`)")
		}
		pw := strings.TrimRight(line, "\r\n")
		if len(pw) < minPasswordLen {
			return "", fmt.Errorf("the password must have at least %d characters", minPasswordLen)
		}
		if strings.ContainsAny(pw, "\x00\r\n") {
			return "", errors.New("the password must not contain control characters")
		}
		return pw, nil
	}
	r := k.Rand
	if r == nil {
		r = rand.Reader
	}
	b := make([]byte, 24)
	if _, err := io.ReadFull(r, b); err != nil {
		return "", fmt.Errorf("could not generate a password: %w", err)
	}
	return base64.RawURLEncoding.EncodeToString(b), nil
}

// propEscape escapes a value for a java .properties file.
func propEscape(v string) string {
	v = strings.ReplaceAll(v, `\`, `\\`)
	if strings.HasPrefix(v, " ") {
		v = `\` + v
	}
	return v
}

func (k *Keystore) keytoolArgs(path string) ([]string, error) {
	args := []string{
		"-genkeypair", "-keystore", path, "-storetype", "PKCS12", "-alias", k.alias(),
		"-validity", fmt.Sprint(30 * 366), // 30 years
		"-dname", "CN=trackky",
		"-storepass:env", "TRACKKY_KS_PASS", "-keypass:env", "TRACKKY_KS_PASS",
	}
	switch k.Algorithm {
	case "", "EC":
		return append(args, "-keyalg", "EC", "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA"), nil
	case "RSA":
		return append(args, "-keyalg", "RSA", "-keysize", "4096", "-sigalg", "SHA384withRSA"), nil
	}
	return nil, fmt.Errorf("unknown key algorithm %q (use EC or RSA)", k.Algorithm)
}

// Create makes the keystore and release.properties. It refuses to overwrite either, and never
// prints the password (it is also kept off keytool's command line).
func (k *Keystore) Create(ctx context.Context) error {
	if k.Home == "" {
		return errors.New("HOME is not set")
	}
	path := k.keystorePath()
	props := PropertiesPath(k.Home)
	for _, f := range []string{path, props} {
		if _, err := os.Lstat(f); err == nil {
			return fmt.Errorf("%s already exists: not overwriting it (a lost keystore means the app must be uninstalled to update; remove the file yourself if you are sure)", f)
		}
	}
	args, err := k.keytoolArgs(path)
	if err != nil {
		return err
	}
	pw, err := k.password()
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(props), 0o700); err != nil {
		return err
	}
	if _, err := k.R.Run(ctx, runner.Cmd{
		Name: "keytool", Args: args, Env: []string{"TRACKKY_KS_PASS=" + pw},
		Timeout: 2 * time.Minute, Secrets: []string{pw},
	}); err != nil {
		_ = os.Remove(path)
		return fmt.Errorf("keytool failed (it comes with the JDK; run via mise so JAVA_HOME is set): %w", err)
	}
	if err := os.Chmod(path, 0o600); err != nil {
		return err
	}
	content := fmt.Sprintf("# Written by `mise run android:keystore`. Keep it private (mode 600) and out of the repo.\nkeystore=%s\nalias=%s\nstorePassword=%s\nkeyPassword=%s\n",
		propEscape(path), propEscape(k.alias()), propEscape(pw), propEscape(pw))
	f, err := os.OpenFile(props, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return fmt.Errorf("the keystore %s was created but %s could not be: %w", path, props, err)
	}
	if _, err := io.WriteString(f, content); err != nil {
		_ = f.Close()
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	fmt.Fprintf(k.Out, "created %s and %s (mode 600). The password is inside; it is not printed.\n", path, props)
	fmt.Fprintf(k.Out, "BACK UP both files now (a password manager or an encrypted drive, never the repo): if the keystore is lost,\n"+
		"every release app on your phones must be uninstalled before an update with a new key can be installed.\n")
	return nil
}

// CheckReleaseSigning says early whether a release build can be signed: the TRACKKY_KEYSTORE environment
// variables, or a release.properties in ~/.config/trackky that only its owner can read. It looks at
// the file's existence and mode only, never at its content. Gradle does the full check.
func CheckReleaseSigning(repo, home string, getenv func(string) string) error {
	if getenv("TRACKKY_KEYSTORE") != "" {
		return nil
	}
	path := PropertiesPath(home)
	fi, err := os.Stat(path)
	if err != nil {
		return fmt.Errorf("no release signing config (%s is missing and TRACKKY_KEYSTORE is not set). Create the signing key once:\n%s", path, hint.Format(hint.PC(repo, "mise run android:keystore")))
	}
	if fi.Mode().Perm()&0o077 != 0 {
		return fmt.Errorf("%s is readable by others. Make it private:\n%s", path, hint.Format(hint.PC(repo, "chmod 600 "+path)))
	}
	return nil
}
