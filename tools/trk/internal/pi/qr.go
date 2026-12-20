package pi

import (
	"context"
	"errors"
	"fmt"
	"strconv"

	"trackky/tools/trk/internal/envfile"
	"trackky/tools/trk/internal/qrterm"
	"trackky/tools/trk/internal/setuplink"
)

// SetupLink builds the phone setup link: host, port and token from the .env file at envPath
// (read here, never printed) and the root CA fingerprint read from the Pi over ssh like `pi ca`.
// The result contains the token; the caller decides where it goes.
func (c *Config) SetupLink(ctx context.Context, envPath string) (string, error) {
	m, err := envfile.ParseFile(envPath)
	if err != nil {
		return "", fmt.Errorf("cannot read %s: %w", envPath, err)
	}
	p := setuplink.Params{Host: m["TRACKKY_HOST"], Token: m["API_TOKEN"]}
	var missing []string
	for _, k := range []string{"TRACKKY_HOST", "API_TOKEN"} {
		if m[k] == "" {
			missing = append(missing, k)
		}
	}
	if len(missing) > 0 {
		return "", fmt.Errorf("%s has no %v (run `mise run env:gen` or edit it)", envPath, missing)
	}
	if v := m["HTTPS_PORT"]; v != "" {
		n, err := strconv.Atoi(v)
		if err != nil {
			return "", errors.New("HTTPS_PORT in " + envPath + " is not a number")
		}
		p.Port = n
	}
	cert, err := c.rootCert(ctx)
	if err != nil {
		return "", err
	}
	p.CA = Fingerprint(cert)
	return p.Link()
}

// QR prints the setup link as a QR code. The link itself is printed only with showLink.
func (c *Config) QR(ctx context.Context, envPath string, showLink bool) error {
	link, err := c.SetupLink(ctx, envPath)
	if err != nil {
		return err
	}
	art, err := qrterm.Render(link)
	if err != nil {
		return fmt.Errorf("cannot draw the QR code: %w", err)
	}
	fmt.Fprintln(c.Out, "Scan with the trackky app: Settings > Sync > Scan QR code.")
	fmt.Fprint(c.Out, art)
	fmt.Fprintln(c.Out, "The code holds the server address, the API token and the CA fingerprint: do not share a screenshot of it.")
	if showLink {
		fmt.Fprintln(c.Out, link)
	}
	return nil
}
