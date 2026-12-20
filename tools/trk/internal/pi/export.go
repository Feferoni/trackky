package pi

import "crypto/x509"

// SSHArgs are the arguments of the ssh command that runs script on target without ever prompting.
func SSHArgs(target, script string) []string { return sshArgs(target, script) }

// Validate reports a missing or malformed PI_SSH or PI_REPO.
func (c *Config) Validate() error { return c.validate() }

// Compose is the shell command that runs `docker compose args` in the Pi's stack directory.
func (c *Config) Compose(args string) string { return c.compose(args) }

// CARootPath is where Caddy keeps its root certificate inside the caddy container.
const CARootPath = caRootPath

// ParseRootCA parses the PEM text of Caddy's root CA and checks it is a CA certificate.
func ParseRootCA(pemText string) (*x509.Certificate, error) { return parseRootCA(pemText) }
