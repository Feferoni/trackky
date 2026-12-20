package security

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"

	"trackky/tools/trk/internal/envfile"
	"trackky/tools/trk/internal/hint"
	"trackky/tools/trk/internal/pi"
	"trackky/tools/trk/internal/runner"
)

// piIDs are the Pi checks in report order; when the Pi cannot be reached every one of them FAILs.
var piIDs = []string{
	"pi.env.exists", "pi.env.mode", "pi.env.keys", "pi.ssh.password", "pi.ca.root", "pi.ca.served", "pi.tls.chain",
	"pi.tls.version", "pi.http.redirect", "pi.api.auth", "pi.containers", "pi.backup", "pi.tailscale.funnel",
}

const sshTimeout = 30 * time.Second

// piRun runs one read-only script on the Pi.
func (c *Checker) piRun(ctx context.Context, script string) (string, error) {
	r, err := c.R.Run(ctx, runner.Cmd{Name: "ssh", Args: pi.SSHArgs(c.SSH, script), Timeout: sshTimeout})
	return r.Stdout, err
}

func (c *Checker) piConfig() *pi.Config {
	return &pi.Config{Repo: c.Repo, SSH: c.SSH, PiRepo: c.PiRepo}
}

// piEnv is the non-secret part of the Pi's .env.
type piEnv struct {
	host, remote, httpsPort, httpPort, suffix string
}

func (e piEnv) https() string { return e.host + ":" + e.httpsPort }

func (c *Checker) piChecks(ctx context.Context) []Result {
	fail := func(msg string) []Result {
		out := make([]Result, len(piIDs))
		for i, id := range piIDs {
			out[i] = res(Pi, id, Fail, msg, c.pcLine("mise run dev:doctor"))
		}
		return out
	}
	cfg := c.piConfig()
	if err := cfg.Validate(); err != nil {
		return fail("not checked: PI_SSH or PI_REPO is not set (see mise.local.toml)")
	}
	keyRes := c.sshKey(ctx)
	out := []Result{keyRes}
	if keyRes.Level != Pass {
		return append(out, fail("not checked: the Pi cannot be reached with an ssh key")...)
	}

	envPath := c.PiRepo + "/deploy/.env"
	exists, mode := c.envFile(ctx, envPath)
	out = append(out, exists, mode)
	keys, env := c.envKeys(ctx, envPath)
	out = append(out, keys, c.sshPassword(ctx))

	rootRes, root := c.caRoot(ctx)
	out = append(out, rootRes)
	if env.host == "" {
		msg := "not checked: TRACKKY_HOST is not readable from the Pi's .env"
		for _, id := range []string{"pi.ca.served", "pi.tls.chain", "pi.tls.version", "pi.http.redirect", "pi.api.auth"} {
			out = append(out, res(Pi, id, Fail, msg, c.piLine("$EDITOR "+envPath)))
		}
	} else {
		out = append(out, c.caServed(ctx, env, root), c.tlsChain(ctx, env, root), c.tlsVersion(ctx, env),
			c.httpRedirect(ctx, env), c.apiAuth(ctx, env, root))
	}
	out = append(out, c.containers(ctx), c.backup(ctx), c.funnel(ctx))
	return out
}

func (c *Checker) sshKey(ctx context.Context) Result {
	const id = "pc.ssh.key"
	if _, err := c.piRun(ctx, "true"); err != nil {
		return res(Pi, id, Warn, "ssh to "+c.SSH+" with a key did not work ("+why(err)+")",
			c.pcLine("ssh-copy-id "+c.SSH), c.pcLine("mise run dev:doctor"))
	}
	return pass(Pi, id, "ssh to the Pi works with a key (BatchMode, no password)")
}

// ---- .env

func (c *Checker) envFile(ctx context.Context, path string) (Result, Result) {
	out, err := c.piRun(ctx, fmt.Sprintf("stat -c '%%a %%U' %s && id -un", path))
	f := strings.Fields(out)
	if err != nil || len(f) < 3 {
		msg := path + " does not exist on the Pi"
		h := c.pcLine("mise run pi:setup -- --generate-env")
		return res(Pi, "pi.env.exists", Fail, msg, h), res(Pi, "pi.env.mode", Fail, "not checked: no .env", h)
	}
	mode, owner, me := f[0], f[1], f[2]
	exists := pass(Pi, "pi.env.exists", path+" exists")
	var problems []string
	if mode != "600" {
		problems = append(problems, "mode is "+mode+", want 600")
	}
	if owner != me {
		problems = append(problems, "owned by "+owner+", not by "+me)
	}
	if len(problems) > 0 {
		return exists, res(Pi, "pi.env.mode", Fail, "the Pi's .env "+strings.Join(problems, " and "), c.piLine("chmod 600 "+path))
	}
	return exists, pass(Pi, "pi.env.mode", "mode 600, owned by "+owner)
}

// envAwk prints, for the Pi's .env, only: the length of the two secrets and whether they look right,
// the values of the non-secret settings, and the names of the other keys.
const envAwk = `awk '/^[A-Za-z_][A-Za-z0-9_]*=/ { k=$0; sub(/=.*/,"",k); v=$0; sub(/^[^=]*=/,"",v);` +
	` if (k=="API_TOKEN") print "TOKEN", length(v), (v ~ /^[0-9a-fA-F]+$/ ? "hex" : "nothex");` +
	` else if (k=="GRAFANA_ADMIN_PASSWORD") print "GRAFANA", length(v), (v=="admin" ? "isadmin" : "ok");` +
	` else if (k=="TRACKKY_HOST"||k=="TRACKKY_REMOTE_HOST"||k=="HTTPS_PORT"||k=="HTTP_PORT"||k=="TRACKKY_HTTPS_SUFFIX") print "VALUE", k, v;` +
	` else print "KEY", k }'`

var hostRe = regexp.MustCompile(`^[A-Za-z0-9._:-]+$`)

func (c *Checker) envKeys(ctx context.Context, path string) (Result, piEnv) {
	const id = "pi.env.keys"
	h := c.piLine("$EDITOR " + path)
	out, err := c.piRun(ctx, envAwk+" "+path)
	if err != nil {
		return res(Pi, id, Fail, "could not read the Pi's .env ("+why(err)+")", h), piEnv{}
	}
	m := map[string]string{}
	vals := map[string]string{}
	var problems []string
	for _, l := range strings.Split(out, "\n") {
		f := strings.Fields(l)
		switch {
		case len(f) == 3 && f[0] == "TOKEN":
			m["API_TOKEN"] = ""
			if n, _ := strconv.Atoi(f[1]); n > 0 {
				m["API_TOKEN"] = "set"
				if n != 64 || f[2] != "hex" {
					problems = append(problems, fmt.Sprintf("API_TOKEN must be exactly 64 hex characters (it has %d, hex: %s)", n, yesNo(f[2] == "hex")))
				}
			}
		case len(f) == 3 && f[0] == "GRAFANA":
			m["GRAFANA_ADMIN_PASSWORD"] = ""
			if n, _ := strconv.Atoi(f[1]); n > 0 {
				m["GRAFANA_ADMIN_PASSWORD"] = "set"
				if n < 16 {
					problems = append(problems, fmt.Sprintf("GRAFANA_ADMIN_PASSWORD has %d characters, want at least 16", n))
				}
				if f[2] == "isadmin" {
					problems = append(problems, "GRAFANA_ADMIN_PASSWORD is the default \"admin\"")
				}
			}
		case len(f) >= 2 && f[0] == "VALUE":
			v := ""
			if len(f) == 3 {
				v = f[2]
			}
			m[f[1]] = v
			vals[f[1]] = strings.Trim(v, `"'`)
		case len(f) == 2 && f[0] == "KEY":
			m[f[1]] = "set"
		}
	}
	rep := envfile.Check(m)
	if len(rep.Missing) > 0 {
		problems = append([]string{"required keys not set: " + strings.Join(rep.Missing, ", ")}, problems...)
	}
	env := piEnv{host: vals["TRACKKY_HOST"], remote: vals["TRACKKY_REMOTE_HOST"], httpsPort: vals["HTTPS_PORT"], httpPort: vals["HTTP_PORT"], suffix: vals["TRACKKY_HTTPS_SUFFIX"]}
	if env.httpsPort == "" {
		env.httpsPort = "443"
	}
	if env.httpPort == "" {
		env.httpPort = "80"
	}
	for _, v := range []string{env.host, env.remote} {
		if v != "" && !hostRe.MatchString(v) {
			env.host = ""
		}
	}
	if len(problems) > 0 {
		return res(Pi, id, Fail, strings.Join(problems, "; "), h, c.pcLine("mise run pi:setup -- --generate-env   # only if you accept new secrets")), env
	}
	return pass(Pi, id, "required keys set, API_TOKEN is 64 hex characters, Grafana password is strong"), env
}

func yesNo(b bool) string {
	if b {
		return "yes"
	}
	return "no"
}

// ---- sshd

var sshDeniedRe = regexp.MustCompile(`Permission denied \(([^)]*)\)`)

// sshPassword asks sshd which authentication methods it offers. The probe offers none (PreferredAuthentications=none)
// and never asks for input (BatchMode=yes), so no password is sent: the refusal lists the methods the server accepts.
func (c *Checker) sshPassword(ctx context.Context) Result {
	const id = "pi.ssh.password"
	h := c.piLine("sudoedit /etc/ssh/sshd_config.d/10-trackky.conf   # PasswordAuthentication no")
	r, err := c.R.Run(ctx, runner.Cmd{Name: "ssh", Args: sshProbeArgs(c.SSH), Timeout: sshTimeout})
	text := r.Stderr + "\n" + r.Stdout
	var ee *runner.ExitError
	if errors.As(err, &ee) {
		text += "\n" + ee.Stderr
	}
	if m := sshDeniedRe.FindStringSubmatch(text); m != nil {
		var methods []string
		offersPassword := false
		for _, v := range strings.Split(m[1], ",") {
			v = strings.TrimSpace(v)
			if v == "" {
				continue
			}
			methods = append(methods, v)
			offersPassword = offersPassword || v == "password" || v == "keyboard-interactive"
		}
		if offersPassword {
			return res(Pi, id, Warn, "sshd allows password login (offered methods: "+strings.Join(methods, ", ")+")", h)
		}
		return pass(Pi, id, "sshd refuses password login (offered methods: "+strings.Join(methods, ", ")+")")
	}
	return c.sshPasswordFromConfig(ctx, h)
}

// sshProbeArgs are the arguments of the probe: no key, no password, never interactive.
func sshProbeArgs(target string) []string {
	return []string{"-o", "BatchMode=yes", "-o", "PreferredAuthentications=none", "-o", "ConnectTimeout=5", target, "true"}
}

// sshPasswordFromConfig is the fallback when the probe's answer cannot be parsed.
func (c *Checker) sshPasswordFromConfig(ctx context.Context, h hint.Line) Result {
	const id = "pi.ssh.password"
	// Drop-ins are read first, and the first value of a keyword wins in sshd.
	out, err := c.piRun(ctx, "cat /etc/ssh/sshd_config.d/*.conf /etc/ssh/sshd_config 2>/dev/null")
	if err != nil || strings.TrimSpace(out) == "" {
		return res(Pi, id, Warn, "unknown: the sshd configuration cannot be read without sudo", h)
	}
	for _, l := range strings.Split(out, "\n") {
		f := strings.Fields(l)
		if len(f) >= 2 && strings.EqualFold(f[0], "PasswordAuthentication") {
			if strings.EqualFold(f[1], "no") {
				return pass(Pi, id, "sshd refuses password login")
			}
			return res(Pi, id, Warn, "sshd allows password login", h)
		}
	}
	return res(Pi, id, Warn, "sshd allows password login (the default; PasswordAuthentication is not set)", h)
}

// ---- certificates

func (c *Checker) caRoot(ctx context.Context) (Result, *x509.Certificate) {
	const id = "pi.ca.root"
	h := c.pcLine("mise run pi:deploy")
	out, err := c.piRun(ctx, c.piConfig().Compose("exec -T caddy cat "+pi.CARootPath))
	if err != nil {
		return res(Pi, id, Fail, "cannot read Caddy's root CA: the stack is not running or Caddy never started ("+why(err)+")", h), nil
	}
	cert, err := pi.ParseRootCA(out)
	if err != nil {
		return res(Pi, id, Fail, "the Pi did not return a usable root CA", h), nil
	}
	left := cert.NotAfter.Sub(c.now())
	day := 24 * time.Hour
	switch {
	case left <= 365*day:
		return res(Pi, id, Fail, "Caddy's root CA expires within a year ("+cert.NotAfter.UTC().Format("2006-01-02")+")", c.pcLine("mise run pi:ca")), cert
	case left <= 2*365*day:
		return res(Pi, id, Warn, "Caddy's root CA expires within 2 years ("+cert.NotAfter.UTC().Format("2006-01-02")+")", c.pcLine("mise run pi:ca")), cert
	}
	return pass(Pi, id, "Caddy's root CA is valid until "+cert.NotAfter.UTC().Format("2006-01-02")), cert
}

func (c *Checker) skipNoRoot(id string) Result {
	return res(Pi, id, Fail, "not checked: Caddy's root CA could not be read", c.pcLine("mise run pi:deploy"))
}

func (c *Checker) caServed(ctx context.Context, e piEnv, root *x509.Certificate) Result {
	const id = "pi.ca.served"
	if root == nil {
		return c.skipNoRoot(id)
	}
	h := c.pcLine("mise run pi:deploy")
	r, err := c.Net.Do(ctx, HTTPRequest{Method: "GET", URL: "https://" + e.https() + "/trackky-ca.crt", Insecure: true})
	if err != nil || r.Status != 200 {
		return res(Pi, id, Fail, "/trackky-ca.crt is not served over HTTPS", h)
	}
	block, _ := pem.Decode(r.Body)
	if block == nil {
		return res(Pi, id, Fail, "/trackky-ca.crt does not serve a PEM certificate", h)
	}
	cert, err := x509.ParseCertificate(block.Bytes)
	if err != nil || certSHA256(cert) != certSHA256(root) {
		return res(Pi, id, Fail, "/trackky-ca.crt serves a different certificate than Caddy's root CA", h, c.pcLine("mise run pi:ca"))
	}
	return pass(Pi, id, "/trackky-ca.crt serves exactly Caddy's root (SHA-256 matches)")
}

func (c *Checker) tlsChain(ctx context.Context, e piEnv, root *x509.Certificate) Result {
	const id = "pi.tls.chain"
	if root == nil {
		return c.skipNoRoot(id)
	}
	pool := x509.NewCertPool()
	pool.AddCert(root)
	names := []string{e.host}
	if e.remote != "" && e.remote != "localhost" {
		names = append(names, e.remote)
	}
	var problems []string
	var shortest time.Duration
	for _, name := range names {
		st, err := c.Net.Dial(ctx, e.https(), &tls.Config{ServerName: name, InsecureSkipVerify: true, MinVersion: tls.VersionTLS12}) //nolint:gosec // verified below against the root
		if err != nil || len(st.PeerCertificates) == 0 {
			problems = append(problems, "no TLS handshake for "+name)
			continue
		}
		leaf := st.PeerCertificates[0]
		inter := x509.NewCertPool()
		for _, ic := range st.PeerCertificates[1:] {
			inter.AddCert(ic)
		}
		if _, err := leaf.Verify(x509.VerifyOptions{Roots: pool, Intermediates: inter, DNSName: name, CurrentTime: c.now()}); err != nil {
			problems = append(problems, "the certificate for "+name+" does not verify against Caddy's root")
			continue
		}
		// Caddy's internal leaf certificates last 12 hours and renew themselves at about two thirds of that,
		// so only a leaf that is nearly out of time means renewal has stopped.
		left := leaf.NotAfter.Sub(c.now())
		if left < time.Hour {
			problems = append(problems, "the certificate for "+name+" has less than 1 hour left, so Caddy's renewal has stopped")
			continue
		}
		if shortest == 0 || left < shortest {
			shortest = left
		}
	}
	if len(problems) > 0 {
		return res(Pi, id, Fail, strings.Join(problems, "; "), c.pcLine("mise run pi:status"), c.pcLine("mise run pi:deploy"))
	}
	return pass(Pi, id, fmt.Sprintf("the leaf certificate verifies for %s, valid for %d h more, renewed by Caddy", strings.Join(names, " and "), int(shortest.Hours())))
}

func (c *Checker) tlsVersion(ctx context.Context, e piEnv) Result {
	const id = "pi.tls.version"
	h := c.pcLine("mise run pi:status")
	var problems []string
	for _, v := range []struct {
		name string
		ver  uint16
	}{{"1.0", tls.VersionTLS10}, {"1.1", tls.VersionTLS11}} {
		cfg := &tls.Config{ServerName: e.host, InsecureSkipVerify: true, MinVersion: v.ver, MaxVersion: v.ver} //nolint:gosec // only the version is probed
		if _, err := c.Net.Dial(ctx, e.https(), cfg); err == nil {
			problems = append(problems, "TLS "+v.name+" is accepted")
		}
	}
	if _, err := c.Net.Dial(ctx, e.https(), &tls.Config{ServerName: e.host, InsecureSkipVerify: true, MinVersion: tls.VersionTLS12}); err != nil { //nolint:gosec // only the version is probed
		problems = append(problems, "TLS 1.2+ does not work")
	}
	if len(problems) > 0 {
		return res(Pi, id, Fail, strings.Join(problems, "; "), h)
	}
	return pass(Pi, id, "TLS 1.0 and 1.1 are refused, TLS 1.2+ works")
}

// ---- HTTP

func (c *Checker) httpRedirect(ctx context.Context, e piEnv) Result {
	const id = "pi.http.redirect"
	h := c.piLine("$EDITOR " + c.PiRepo + "/deploy/.env   # HTTP_PORT, HTTPS_PORT, TRACKKY_HTTPS_SUFFIX")
	r, err := c.Net.Do(ctx, HTTPRequest{Method: "GET", URL: "http://" + net.JoinHostPort(e.host, e.httpPort) + "/"})
	if err != nil {
		return res(Pi, id, Warn, "the HTTP port "+e.httpPort+" did not answer", h)
	}
	want := "https://" + e.host + e.suffix + "/"
	if r.Status < 300 || r.Status > 399 || !strings.HasPrefix(r.Location, want) {
		return res(Pi, id, Warn, "the HTTP port does not redirect to "+want, h)
	}
	if e.httpsPort != "443" && e.suffix != ":"+e.httpsPort {
		return res(Pi, id, Warn, "HTTPS_PORT is "+e.httpsPort+" but TRACKKY_HTTPS_SUFFIX is not :"+e.httpsPort, h)
	}
	return pass(Pi, id, fmt.Sprintf("HTTP %d redirects to %s", r.Status, want))
}

func (c *Checker) apiAuth(ctx context.Context, e piEnv, root *x509.Certificate) Result {
	const id = "pi.api.auth"
	if root == nil {
		return c.skipNoRoot(id)
	}
	pool := x509.NewCertPool()
	pool.AddCert(root)
	base := "https://" + e.https()
	h := c.pcLine("mise run pi:status")
	// One unauthenticated request only, so the server's auth-failure rate limit is not tripped.
	r, err := c.Net.Do(ctx, HTTPRequest{Method: "POST", URL: base + "/api/sync", Body: []byte("{}"), Roots: pool})
	if err != nil {
		return res(Pi, id, Fail, "POST /api/sync could not be sent", h)
	}
	var problems []string
	if r.Status != 401 {
		problems = append(problems, fmt.Sprintf("POST /api/sync without a token returned %d, want 401", r.Status))
	}
	hr, err := c.Net.Do(ctx, HTTPRequest{Method: "GET", URL: base + "/api/health", Roots: pool})
	if err != nil || hr.Status != 200 {
		problems = append(problems, "GET /api/health is not 200")
	}
	if len(problems) > 0 {
		return res(Pi, id, Fail, strings.Join(problems, "; "), h)
	}
	return pass(Pi, id, "/api/sync without a token is 401, /api/health is 200")
}

// ---- containers

type inspected struct {
	Name   string
	Config struct {
		User   string
		Image  string
		Labels map[string]string
	}
	HostConfig struct {
		ReadonlyRootfs bool
		SecurityOpt    []string
		CapDrop        []string
		CapAdd         []string
		PortBindings   map[string]json.RawMessage
	}
	Mounts []struct {
		Destination string
		RW          bool
	}
}

func rootUser(u string) bool {
	name, _, _ := strings.Cut(u, ":")
	return name == "" || name == "0" || name == "root"
}

func has(list []string, want string) bool {
	for _, v := range list {
		if strings.EqualFold(strings.TrimPrefix(v, "CAP_"), want) {
			return true
		}
	}
	return false
}

func (c *Checker) containers(ctx context.Context) Result {
	const id = "pi.containers"
	h := c.pcLine("mise run pi:deploy")
	ps := c.piConfig().Compose("ps -aq")
	out, err := c.piRun(ctx, "docker inspect $("+ps+")")
	if err != nil {
		return res(Pi, id, Fail, "docker inspect of the trackky containers failed ("+why(err)+")", h)
	}
	var cs []inspected
	if err := json.Unmarshal([]byte(out), &cs); err != nil || len(cs) == 0 {
		return res(Pi, id, Fail, "no trackky containers found on the Pi", h)
	}
	var problems []string
	for _, ct := range cs {
		svc := ct.Config.Labels["com.docker.compose.service"]
		if svc == "" {
			svc = strings.TrimPrefix(ct.Name, "/")
		}
		add := func(s string) { problems = append(problems, svc+": "+s) }
		initOnly := svc == "caddy-init" // documented exception: root with only CHOWN, runs once
		if rootUser(ct.Config.User) && !initOnly {
			add("runs as root")
		}
		if !ct.HostConfig.ReadonlyRootfs {
			add("root filesystem is writable")
		}
		if !has(ct.HostConfig.SecurityOpt, "no-new-privileges") && !hasPrefix(ct.HostConfig.SecurityOpt, "no-new-privileges") {
			add("no-new-privileges is off")
		}
		if !has(ct.HostConfig.CapDrop, "ALL") {
			add("does not drop ALL capabilities")
		}
		if len(ct.HostConfig.CapAdd) > 0 && !(initOnly && len(ct.HostConfig.CapAdd) == 1 && has(ct.HostConfig.CapAdd, "CHOWN")) {
			add("adds capabilities")
		}
		if len(ct.HostConfig.PortBindings) > 0 && svc != "caddy" {
			add("publishes ports")
		}
		if svc == "grafana" {
			for _, m := range ct.Mounts {
				if m.Destination == "/data" && m.RW {
					add("the database mount is read-write")
				}
			}
		}
		if !strings.HasPrefix(ct.Config.Image, "trackky-") && !strings.Contains(ct.Config.Image, "@sha256:") {
			add("image is not pinned by digest")
		}
	}
	problems = append(problems, c.dockerfilePins()...)
	if len(problems) > 0 {
		return res(Pi, id, Fail, strings.Join(problems, "; "), c.pcLine("$EDITOR "+filepath.Join(c.Repo, "deploy", "docker-compose.yml")), h)
	}
	return pass(Pi, id, fmt.Sprintf("%d containers: non-root, read-only, no-new-privileges, caps dropped, only Caddy publishes ports, images pinned", len(cs)))
}

func hasPrefix(list []string, prefix string) bool {
	for _, v := range list {
		if strings.HasPrefix(v, prefix) {
			return true
		}
	}
	return false
}

// dockerfilePins checks the base images of the images we build ourselves: every FROM names a digest.
func (c *Checker) dockerfilePins() []string {
	var out []string
	for _, rel := range []string{"server/Dockerfile", "deploy/grafana/Dockerfile"} {
		b, err := os.ReadFile(filepath.Join(c.Repo, rel))
		if err != nil {
			out = append(out, rel+" is missing")
			continue
		}
		stages := map[string]bool{"scratch": true}
		for _, l := range strings.Split(string(b), "\n") {
			f := strings.Fields(l)
			if len(f) < 2 || !strings.EqualFold(f[0], "FROM") {
				continue
			}
			var rest []string
			for _, a := range f[1:] {
				if !strings.HasPrefix(a, "--") {
					rest = append(rest, a)
				}
			}
			if len(rest) == 0 {
				continue
			}
			if !stages[rest[0]] && !strings.Contains(rest[0], "@sha256:") {
				out = append(out, rel+": base image "+rest[0]+" is not pinned by digest")
			}
			if len(rest) >= 3 && strings.EqualFold(rest[1], "AS") {
				stages[rest[2]] = true
			}
		}
	}
	return out
}

// ---- backup and tailscale

var backupTimeRe = regexp.MustCompile(`^[A-Za-z]{3} (\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}) (\S+)$`)

const maxReason = 200

var secretAssignRe = regexp.MustCompile(`(?i)^[^=\s]*(pass|token|secret|key|auth)[^=\s]*=.+$`)

// backupReason cuts the last "trk:" line of the service's status to one line of at most 200 characters and masks
// anything that looks like a secret: key=value pairs for secret-like keys, and long words with a digit in them.
func backupReason(line string) string {
	i := strings.Index(line, "trk:")
	if i < 0 {
		return ""
	}
	words := strings.Fields(line[i:])
	for k, w := range words {
		switch {
		case secretAssignRe.MatchString(w):
			words[k] = w[:strings.Index(w, "=")+1] + "***"
		case len(w) >= 20 && !strings.Contains(w, "/") && strings.ContainsAny(w, "0123456789"):
			words[k] = "***"
		}
	}
	out := strings.Map(func(r rune) rune {
		if r < ' ' || r == 0x7f {
			return -1
		}
		return r
	}, strings.Join(words, " "))
	if r := []rune(out); len(r) > maxReason {
		out = string(r[:maxReason-3]) + "..."
	}
	return out
}

// hasGID reports whether the space separated list of gids contains gid.
func hasGID(list, gid string) bool {
	for _, g := range strings.Fields(list) {
		if g == gid {
			return true
		}
	}
	return false
}

func (c *Checker) backup(ctx context.Context) Result {
	const id = "pi.backup"
	h := c.pcLine("mise run pi:setup")
	const rt = `export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}"; `
	// The last lines: why the last run failed, and the docker group as the ssh session, and the systemd user manager,
	// see it (a manager that started before the user joined the group keeps the old groups until it restarts).
	out, err := c.piRun(ctx, rt+`LC_ALL=C systemctl --user is-enabled trackky-backup.timer; `+
		`LC_ALL=C loginctl show-user $(id -un) -p Linger; `+
		`LC_ALL=C systemctl --user show trackky-backup.service -p Result -p ExecMainExitTimestamp; `+
		`echo "REASON=$(LC_ALL=C systemctl --user status trackky-backup.service --no-pager -n 20 2>&1 | grep 'trk:' | tail -n 1)"; `+
		`echo "DOCKERGID=$(getent group docker | cut -d: -f3)"; `+
		`echo "MYGROUPS=$(id -G)"; `+
		`echo "MGRGROUPS=$(grep '^Groups:' /proc/$(systemctl show user@$(id -u).service -p MainPID --value)/status 2>/dev/null)"`)
	lines := strings.Split(out, "\n")
	if err != nil && len(lines) < 2 {
		return res(Pi, id, Warn, "cannot read the backup timer ("+why(err)+")", h)
	}
	var problems []string
	var hints []hint.Line
	level := Warn
	enabled, linger, result, stamp, reason := false, false, "", "", ""
	dockerGID, myGroups, mgrGroups, mgrKnown := "", "", "", false
	for _, l := range lines {
		l = strings.TrimSpace(l)
		switch {
		case l == "enabled":
			enabled = true
		case l == "Linger=yes":
			linger = true
		case strings.HasPrefix(l, "Result="):
			result = strings.TrimPrefix(l, "Result=")
		case strings.HasPrefix(l, "ExecMainExitTimestamp="):
			stamp = strings.TrimPrefix(l, "ExecMainExitTimestamp=")
		case strings.HasPrefix(l, "REASON="):
			reason = backupReason(strings.TrimPrefix(l, "REASON="))
		case strings.HasPrefix(l, "DOCKERGID="):
			dockerGID = strings.TrimSpace(strings.TrimPrefix(l, "DOCKERGID="))
		case strings.HasPrefix(l, "MYGROUPS="):
			myGroups = strings.TrimPrefix(l, "MYGROUPS=")
		case strings.HasPrefix(l, "MGRGROUPS=Groups:"):
			mgrGroups, mgrKnown = strings.TrimPrefix(l, "MGRGROUPS=Groups:"), true
		}
	}
	if !enabled {
		problems = append(problems, "the backup timer is not enabled")
	}
	if !linger {
		problems = append(problems, "linger is off, so the timer stops when nobody is logged in")
		hints = append(hints, c.piLine("loginctl enable-linger $(id -un)"))
	}
	if dockerGID != "" && mgrKnown && hasGID(myGroups, dockerGID) && !hasGID(mgrGroups, dockerGID) {
		level = Fail
		problems = append(problems, "the systemd user manager started before you joined the docker group, so timer backups can't reach Docker")
		hints = append([]hint.Line{c.piLine("sudo systemctl restart user@$(id -u).service   # or reboot")}, hints...)
	}
	age := "no backup run recorded"
	if m := backupTimeRe.FindStringSubmatch(stamp); m != nil {
		if t, perr := time.ParseInLocation("2006-01-02 15:04:05", m[1], time.UTC); perr == nil {
			d := c.now().Sub(t)
			age = fmt.Sprintf("last backup run %d h ago", int(d.Hours()))
			if result != "success" {
				msg := "the last backup run failed"
				if reason != "" {
					msg += ": " + reason
				}
				problems = append(problems, msg)
			}
			if d > 48*time.Hour {
				problems = append(problems, fmt.Sprintf("the newest backup is older than 48 hours (%d h ago)", int(d.Hours())))
			}
		}
	} else {
		problems = append(problems, "the backup service has never run")
	}
	if len(problems) > 0 {
		return res(Pi, id, level, strings.Join(problems, "; "), append([]hint.Line{h}, hints...)...)
	}
	return pass(Pi, id, "backup timer enabled, linger on, "+age)
}

func (c *Checker) funnel(ctx context.Context) Result {
	const id = "pi.tailscale.funnel"
	out, err := c.piRun(ctx, "command -v tailscale >/dev/null 2>&1 && tailscale funnel status || echo NO_TAILSCALE")
	switch {
	case strings.Contains(out, "NO_TAILSCALE"):
		return pass(Pi, id, "tailscale is not installed, so nothing is public")
	case err != nil:
		return res(Pi, id, Fail, "could not read the Tailscale funnel status ("+why(err)+")", c.piLine("tailscale funnel status"))
	case strings.Contains(strings.ToLower(out), "funnel on"):
		return res(Pi, id, Fail, "Tailscale funnel is ON: part of trackky is public", c.piLine("tailscale funnel reset"))
	}
	return pass(Pi, id, "Tailscale funnel is off")
}
