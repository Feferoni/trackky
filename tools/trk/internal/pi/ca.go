package pi

import (
	"context"
	"crypto/sha256"
	"crypto/x509"
	"encoding/pem"
	"errors"
	"fmt"
	"strings"
	"time"
	"trackky/tools/trk/internal/hint"
)

// caRootPath is where Caddy's `tls internal` keeps its root inside the caddy container.
const caRootPath = "/data/caddy/pki/authorities/local/root.crt"

// CA prints the SHA-256 fingerprint and the expiry of Caddy's root CA. The certificate is read over
// ssh from the Pi's caddy container, not over the network, so it is what the phone should be shown.
// The fingerprint is formatted like the app shows it (`openssl x509 -fingerprint -sha256`).
func (c *Config) CA(ctx context.Context) error {
	cert, err := c.rootCert(ctx)
	if err != nil {
		return err
	}
	fmt.Fprintf(c.Out, "Caddy root CA of %s\n", c.SSH)
	fmt.Fprintf(c.Out, "  subject:     %s\n", cert.Subject)
	fmt.Fprintf(c.Out, "  SHA-256:     %s\n", Fingerprint(cert))
	fmt.Fprintf(c.Out, "  expires:     %s (%s)\n", cert.NotAfter.UTC().Format("2006-01-02"), expiresIn(cert.NotAfter, c.now()))
	fmt.Fprintln(c.Out, "Compare the SHA-256 with the one the app shows before you confirm it.")
	return nil
}

// rootCert reads Caddy's root certificate from the Pi over ssh.
func (c *Config) rootCert(ctx context.Context) (*x509.Certificate, error) {
	if err := c.validate(); err != nil {
		return nil, err
	}
	res, err := c.ssh(ctx, c.compose("exec -T caddy cat "+caRootPath), nil)
	if err != nil {
		return nil, fmt.Errorf("cannot read Caddy's root CA from the Pi: the stack is not running, or Caddy has never started. Deploy it, then try again:\n%s\n%w", hint.Format(c.pcLine("mise run pi:deploy")), err)
	}
	return parseRootCA(res.Stdout)
}

func parseRootCA(pemText string) (*x509.Certificate, error) {
	block, _ := pem.Decode([]byte(pemText))
	if block == nil || block.Type != "CERTIFICATE" {
		return nil, errors.New("the Pi did not return a PEM certificate for Caddy's root CA")
	}
	cert, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		return nil, fmt.Errorf("the root CA read from Caddy is not a valid certificate: %w", err)
	}
	if !cert.IsCA {
		return nil, errors.New("the certificate read from Caddy is not a CA certificate")
	}
	return cert, nil
}

// Fingerprint is the SHA-256 of the DER certificate as uppercase hex pairs separated by colons.
func Fingerprint(cert *x509.Certificate) string {
	sum := sha256.Sum256(cert.Raw)
	parts := make([]string, len(sum))
	for i, b := range sum {
		parts[i] = fmt.Sprintf("%02X", b)
	}
	return strings.Join(parts, ":")
}

func expiresIn(notAfter, now time.Time) string {
	if !notAfter.After(now) {
		return "EXPIRED"
	}
	days := int(notAfter.Sub(now).Hours() / 24)
	return fmt.Sprintf("in %d days", days)
}

// RootCA is Caddy's root certificate, read over ssh from the Pi's caddy container (the trusted path, not the
// network), for the commands that install it on a device.
func (c *Config) RootCA(ctx context.Context) (*x509.Certificate, error) { return c.rootCert(ctx) }
