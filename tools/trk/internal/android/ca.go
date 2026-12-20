package android

import (
	"context"
	"errors"
	"fmt"
	"os"
	"strings"

	"trackky/tools/trk/internal/hint"
)

// CAPhonePath is where the certificate lands on the phone: the Downloads folder, which the system certificate
// installer's file picker shows first.
const CAPhonePath = "/sdcard/Download/trackky-ca.crt"

// securitySettingsAction opens the phone's Security settings. Android has no intent that installs a CA without
// the user (that is by design), so the last taps stay with the user.
const securitySettingsAction = "android.settings.SECURITY_SETTINGS"

// PushCA (after Connect) copies the certificate (PEM) to the phone's Downloads, opens the security settings and
// prints the remaining taps. fingerprint is only printed, for comparison. Nothing secret is involved.
func (p *Phone) PushCA(ctx context.Context, pemData []byte, fingerprint string) error {
	if len(pemData) == 0 {
		return errors.New("no certificate to push")
	}
	if err := p.findAdb(); err != nil {
		return err
	}
	local, cleanup, err := p.caTempFile(pemData)
	if err != nil {
		return fmt.Errorf("cannot write the certificate to a temp file: %w", err)
	}
	defer cleanup()
	if _, err := p.R.Run(ctx, p.adbCmd("push", local, CAPhonePath)); err != nil {
		return fmt.Errorf("could not copy the certificate to the phone (%s): %w\n%s", CAPhonePath, err,
			hint.Format(hint.PC(p.Repo, "mise run android:connect")))
	}
	p.logf("copied the certificate to %s", CAPhonePath)
	res, err := p.R.Run(ctx, p.adbCmd("shell", "am", "start", "-a", securitySettingsAction))
	if err != nil || strings.Contains(res.Stdout, "Error") {
		p.logf("could not open the security settings by itself; open Settings, Security yourself")
	} else {
		p.logf("opened the security settings on the phone")
	}
	o := p.Out
	fmt.Fprintf(o, "SHA-256 of the certificate: %s\n", fingerprint)
	fmt.Fprintln(o, "On the phone, finish with these taps (Android asks for them by design):")
	fmt.Fprintln(o, "  1. Encryption and credentials (under Security, or Security and privacy > More security settings)")
	fmt.Fprintln(o, "  2. Install a certificate > CA certificate > Install anyway")
	fmt.Fprintln(o, "  3. Pick trackky-ca.crt from Downloads")
	fmt.Fprintln(o, "A screen lock must be set. Firefox on the phone has its own store (see the admin page's Certificate page).")
	return nil
}

func (p *Phone) caTempFile(data []byte) (path string, cleanup func(), err error) {
	if p.TempFile != nil {
		return p.TempFile(data)
	}
	f, err := os.CreateTemp("", "trackky-ca-*.crt")
	if err != nil {
		return "", nil, err
	}
	cleanup = func() { _ = os.Remove(f.Name()) }
	if _, err := f.Write(data); err != nil {
		_ = f.Close()
		cleanup()
		return "", nil, err
	}
	if err := f.Close(); err != nil {
		cleanup()
		return "", nil, err
	}
	return f.Name(), cleanup, nil
}
