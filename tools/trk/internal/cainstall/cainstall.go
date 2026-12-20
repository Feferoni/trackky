// Package cainstall puts trackky's root CA (Caddy's `tls internal` root) into the Windows user's
// trust store from WSL. The certificate comes from the Pi over the trusted ssh path, never from
// the network; its fingerprint is checked before anything is installed. The Android side lives in
// package android (it needs the adb helpers).
package cainstall

import (
	"context"
	"crypto/sha1" //nolint:gosec // certutil finds a certificate by its SHA-1 thumbprint; the trust decision uses SHA-256
	"crypto/x509"
	"encoding/hex"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"trackky/tools/trk/internal/hint"
	"trackky/tools/trk/internal/pi"
	"trackky/tools/trk/internal/runner"
)

// Source gives the root CA; pi.Config does.
type Source interface {
	RootCA(ctx context.Context) (*x509.Certificate, error)
}

// Cert is a checked root certificate.
type Cert struct {
	PEM         []byte
	Fingerprint string // SHA-256, uppercase hex pairs with colons (as the app and `pi ca` show it)
	Thumbprint  string // SHA-1, lowercase hex, for certutil
}

// Fetch reads the root CA from src and checks it. expected, when not empty, is the SHA-256 fingerprint the
// user compared elsewhere (the admin page shows it); colons, spaces and case do not matter.
func Fetch(ctx context.Context, src Source, expected string) (*Cert, error) {
	cert, err := src.RootCA(ctx)
	if err != nil {
		return nil, err
	}
	data := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: cert.Raw})
	// What is installed must be what was checked: parse the bytes that will be written.
	block, _ := pem.Decode(data)
	back, perr := x509.ParseCertificate(block.Bytes)
	if perr != nil || !back.IsCA || !back.Equal(cert) {
		return nil, errors.New("the root CA from the Pi does not round-trip as a CA certificate; nothing was installed")
	}
	fp := pi.Fingerprint(back)
	if expected != "" && normalize(expected) != normalize(fp) {
		return nil, fmt.Errorf("fingerprint mismatch: the Pi's root CA is %s but you expected %s. Nothing was installed. "+
			"Check which Pi PI_SSH points at, or whether the CA changed (`mise run pi:ca`)", fp, expected)
	}
	sum := sha1.Sum(cert.Raw) //nolint:gosec // see import
	return &Cert{PEM: data, Fingerprint: fp, Thumbprint: hex.EncodeToString(sum[:])}, nil
}

var nonHex = regexp.MustCompile(`[^0-9A-Fa-f]`)

func normalize(fp string) string { return strings.ToUpper(nonHex.ReplaceAllString(fp, "")) }

// Windows installs the CA into the current user's Trusted Root Certification Authorities store.
type Windows struct {
	R        runner.Runner
	Out      io.Writer
	Src      Source
	Repo     string // the checkout, named in hints
	Expected string // optional SHA-256 to check (--sha256)

	// Overridable in tests.
	Getenv    func(string) string
	ReadFile  func(string) ([]byte, error)
	WriteFile func(string, []byte, os.FileMode) error
	Remove    func(string) error
}

// OnWSL reports whether this process runs inside WSL: the WSL environment variables, else the kernel version string.
func OnWSL(getenv func(string) string, readFile func(string) ([]byte, error)) bool {
	if getenv("WSL_DISTRO_NAME") != "" || getenv("WSL_INTEROP") != "" {
		return true
	}
	b, err := readFile("/proc/version")
	return err == nil && strings.Contains(strings.ToLower(string(b)), "microsoft")
}

var winPathRe = regexp.MustCompile(`^[A-Za-z]:\\[^"%<>|*?\r\n]*$`)

// certutilTimeout leaves room for the user to answer Windows' one confirmation dialog.
const certutilTimeout = 3 * time.Minute

// Install runs the whole flow. It prints what it does.
func (w *Windows) Install(ctx context.Context) error {
	getenv, readFile, write, remove := w.Getenv, w.ReadFile, w.WriteFile, w.Remove
	if getenv == nil {
		getenv = os.Getenv
	}
	if readFile == nil {
		readFile = os.ReadFile
	}
	if write == nil {
		write = os.WriteFile
	}
	if remove == nil {
		remove = os.Remove
	}
	if !OnWSL(getenv, readFile) {
		return errors.New("this command installs the certificate into Windows from WSL, and this is not WSL. " +
			"On Windows itself open the admin page's Certificate page (/trackky-admin/certificate) and follow its Windows steps")
	}
	c, err := Fetch(ctx, w.Src, w.Expected)
	if err != nil {
		return err
	}
	fmt.Fprintf(w.Out, "trackky root CA, SHA-256 %s\n", c.Fingerprint)

	installed, err := w.installed(ctx, c)
	if err != nil {
		return err
	}
	if installed {
		fmt.Fprintln(w.Out, "Already installed in your Windows user's Trusted Root store. Nothing to do.")
		return nil
	}

	winDir, err := w.winTemp(ctx)
	if err != nil {
		return err
	}
	res, err := w.R.Run(ctx, runner.Cmd{Name: "wslpath", Args: []string{"-u", winDir}})
	if err != nil {
		return fmt.Errorf("cannot translate the Windows temp folder %s: %w", winDir, err)
	}
	linDir := strings.TrimSpace(res.Stdout)
	if linDir == "" || !strings.HasPrefix(linDir, "/") {
		return fmt.Errorf("wslpath gave no usable path for %s", winDir)
	}
	name := "trackky-ca-" + c.Thumbprint[:8] + ".crt"
	linFile := filepath.Join(linDir, name)
	if err := write(linFile, c.PEM, 0o600); err != nil {
		return fmt.Errorf("cannot write the certificate to the Windows temp folder: %w", err)
	}
	defer func() { _ = remove(linFile) }()

	fmt.Fprintln(w.Out, "Adding it to the Trusted Root store (current user). Windows asks once: answer Yes.")
	_, err = w.R.Run(ctx, runner.Cmd{Name: "certutil.exe", Args: []string{"-user", "-addstore", "Root", winDir + `\` + name}, Timeout: certutilTimeout})
	if err != nil {
		return fmt.Errorf("certutil.exe could not add the certificate (did you answer No to the Windows dialog?): %w", err)
	}
	fmt.Fprintln(w.Out, "Installed. Restart the browser, then open the admin page: it should show no warning.")
	fmt.Fprintln(w.Out, "Firefox has its own store: see the Firefox steps on the admin page's Certificate page.")
	return nil
}

// installed asks the user's Root store for the certificate by thumbprint. certutil exits non-zero when it is not
// there; failing to run certutil.exe at all is an error.
func (w *Windows) installed(ctx context.Context, c *Cert) (bool, error) {
	_, err := w.R.Run(ctx, runner.Cmd{Name: "certutil.exe", Args: []string{"-user", "-store", "Root", c.Thumbprint}, Timeout: time.Minute})
	if err == nil {
		return true, nil
	}
	var ee *runner.ExitError
	if errors.As(err, &ee) {
		return false, nil
	}
	return false, fmt.Errorf("cannot run certutil.exe from WSL (is Windows interop on? `cat /proc/sys/fs/binfmt_misc/WSLInterop`): %w\n%s",
		err, hint.Format(hint.PC(w.Repo, "mise run ca:install:windows")))
}

// winTemp is the Windows user's %TEMP% as a Windows path, from cmd.exe. cmd.exe may print a warning about a UNC
// working directory, so the last non-empty line counts.
func (w *Windows) winTemp(ctx context.Context) (string, error) {
	res, err := w.R.Run(ctx, runner.Cmd{Name: "cmd.exe", Args: []string{"/c", "echo", "%TEMP%"}, Timeout: 30 * time.Second})
	if err != nil {
		return "", fmt.Errorf("cannot ask Windows for its temp folder (cmd.exe): %w", err)
	}
	lines := strings.Split(strings.ReplaceAll(res.Stdout, "\r", ""), "\n")
	for i := len(lines) - 1; i >= 0; i-- {
		if l := strings.TrimSpace(lines[i]); l != "" {
			if !winPathRe.MatchString(l) {
				return "", fmt.Errorf("unexpected Windows temp folder %q", l)
			}
			return strings.TrimRight(l, `\`), nil
		}
	}
	return "", errors.New("no Windows temp folder from cmd.exe")
}
