package security

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/rsa"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"errors"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"trackky/tools/trk/internal/android"
	"trackky/tools/trk/internal/runner"
)

var testNow = time.Date(2026, 12, 20, 12, 0, 0, 0, time.UTC)

// Secrets the world knows. None of them may ever show up in a report.
var (
	secretToken    = strings.Repeat("ab12", 16)
	secretGrafana  = "Gr4fana-Secret-Passw0rd"
	secretKeystore = "ks-Secret-Passw0rd-xyz"
)

func allSecrets() []string { return []string{secretToken, secretGrafana, secretKeystore} }

func mkCert(t *testing.T, tmpl, parent *x509.Certificate, pub any, signer any) *x509.Certificate {
	t.Helper()
	der, err := x509.CreateCertificate(rand.Reader, tmpl, parent, pub, signer)
	if err != nil {
		t.Fatal(err)
	}
	c, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	return c
}

func pemOf(c *x509.Certificate) string {
	return string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: c.Raw}))
}

// world is a healthy trackky setup behind fakes. A test breaks one thing and runs the checks.
type world struct {
	t    *testing.T
	repo string
	home string
	sdk  string

	files map[string]string // tracked files, relative path -> content
	// ignored overrides what `git check-ignore` prints (nil: all samples)
	ignored []string

	propsMode, dirMode, jksMode os.FileMode
	noKeystore                  bool
	keystoreKey                 any // private key of the release certificate
	keystoreValidity            time.Duration

	rootNotAfter time.Duration
	leafNotAfter time.Duration
	root         *x509.Certificate
	rootKey      *ecdsa.PrivateKey
	leaf         *x509.Certificate
	servedCA     string // body of /trackky-ca.crt
	legacyTLS    bool
	remoteName   string
	leafNames    []string // names the leaf is valid for

	stat, keys, sshd, inspect, backup, funnel string
	sshProbe                                  string // what the no-auth ssh probe prints on stderr
	sshOK                                     bool
	redirect                                  HTTPResponse
	syncStatus, healthStatus                  int

	phone         bool
	installedPath string
	debuggable    bool
	debugApp      bool
	signerOverr   string

	releaseCert *x509.Certificate
	posts       int
}

const healthyBackup = "enabled\nLinger=yes\nResult=success\nExecMainExitTimestamp=Sun 2026-12-20 03:15:00 UTC\n" +
	"REASON=\nDOCKERGID=998\nMYGROUPS=1000 4 998\nMGRGROUPS=Groups:\t1000 4 998\n"

func newWorld(t *testing.T) *world {
	t.Helper()
	w := &world{
		t: t, repo: t.TempDir(), home: t.TempDir(), sdk: t.TempDir(),
		propsMode: 0o600, dirMode: 0o700, jksMode: 0o600, keystoreValidity: 30 * 365 * 24 * time.Hour,
		rootNotAfter: 8 * 365 * 24 * time.Hour, leafNotAfter: 11*time.Hour + 30*time.Minute, remoteName: "pi.tail1234.ts.net",
		sshOK: true, syncStatus: 401, healthStatus: 200, phone: true, installedPath: "package:/data/app/se.trackky-1/base.apk",
		redirect: HTTPResponse{Status: 308, Location: "https://192.168.1.250/"},
		files: map[string]string{
			"README.md": "hello\n", ".env.example": "API_TOKEN=\n", "contract/fixture.json": `{"token": "` + strings.Repeat("0", 64) + `"}`,
			"server/Dockerfile":         "FROM --platform=$BUILDPLATFORM golang:1@sha256:aa AS build\nFROM scratch\nFROM build\nFROM base@sha256:bb\n",
			"deploy/grafana/Dockerfile": "FROM grafana/grafana:13@sha256:cc\n",
		},
		stat:     "600 olle\nolle\n",
		keys:     "VALUE TRACKKY_HOST 192.168.1.250\nTOKEN 64 hex\nGRAFANA 24 ok\nVALUE TRACKKY_REMOTE_HOST pi.tail1234.ts.net\nKEY LOG_LEVEL\n",
		sshd:     "PasswordAuthentication no\n",
		backup:   healthyBackup,
		sshProbe: "u@pi: Permission denied (publickey).\n",
		funnel:   "No serve config\n",
	}
	w.leafNames = []string{"192.168.1.250", w.remoteName}
	w.inspect = w.healthyInspect()
	return w
}

func (w *world) healthyInspect() string {
	ct := func(svc, user, image string, extra string) string {
		return `{"Name":"/trackky-` + svc + `-1","Config":{"User":"` + user + `","Image":"` + image + `","Labels":{"com.docker.compose.service":"` + svc + `"}},` +
			`"HostConfig":{"ReadonlyRootfs":true,"SecurityOpt":["no-new-privileges:true"],"CapDrop":["ALL"],"CapAdd":null,"PortBindings":` + extra + `},"Mounts":[` + w.mounts(svc) + `]}`
	}
	return "[" + strings.Join([]string{
		ct("caddy", "10001:10001", "caddy:2-alpine@sha256:003a", `{"8443/tcp":[{"HostPort":"443"}]}`),
		ct("trackky-server", "65532", "trackky-server:v1", `{}`),
		ct("grafana", "472:472", "trackky-grafana:v1", `{}`),
		strings.Replace(ct("caddy-init", "0:0", "caddy:2-alpine@sha256:003a", `{}`), `"CapAdd":null`, `"CapAdd":["CHOWN"]`, 1),
	}, ",") + "]"
}

func (w *world) mounts(svc string) string {
	if svc == "grafana" {
		return `{"Destination":"/data","RW":false},{"Destination":"/var/lib/grafana","RW":true}`
	}
	return ""
}

// build writes the files and wires the fakes.
func (w *world) build() (*Checker, *runner.Fake, *fakeNet) {
	t := w.t
	var tracked []string
	for p, content := range w.files {
		full := filepath.Join(w.repo, p)
		_ = os.MkdirAll(filepath.Dir(full), 0o755)
		if err := os.WriteFile(full, []byte(content), 0o644); err != nil {
			t.Fatal(err)
		}
		tracked = append(tracked, p)
	}
	if _, ok := w.files["android/gradle/verification-metadata.xml"]; !ok {
		_ = os.MkdirAll(filepath.Join(w.repo, "android", "gradle"), 0o755)
		_ = os.WriteFile(filepath.Join(w.repo, "android", "gradle", "verification-metadata.xml"), []byte("<verify-metadata>true</verify-metadata>"), 0o644)
	}
	// certificates
	w.rootKey, _ = ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tmplRoot := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "Caddy Local Authority"}, NotBefore: testNow.Add(-time.Hour),
		NotAfter: testNow.Add(w.rootNotAfter), IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
	// self-signed: parent is itself
	w.root = mkCert(t, tmplRoot, tmplRoot, &w.rootKey.PublicKey, w.rootKey)
	leafKey, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	ltmpl := &x509.Certificate{SerialNumber: big.NewInt(2), Subject: pkix.Name{CommonName: "leaf"}, NotBefore: testNow.Add(-time.Hour), NotAfter: testNow.Add(w.leafNotAfter),
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	for _, n := range w.leafNames {
		if ip := net.ParseIP(n); ip != nil {
			ltmpl.IPAddresses = append(ltmpl.IPAddresses, ip)
		} else {
			ltmpl.DNSNames = append(ltmpl.DNSNames, n)
		}
	}
	w.leaf = mkCert(t, ltmpl, w.root, &leafKey.PublicKey, w.rootKey)
	if w.servedCA == "" {
		w.servedCA = pemOf(w.root)
	}
	// release keystore
	if !w.noKeystore {
		dir := filepath.Join(w.home, ".config", "trackky")
		_ = os.MkdirAll(dir, 0o700)
		_ = os.Chmod(dir, w.dirMode)
		jks := filepath.Join(dir, "trackky-release.jks")
		_ = os.WriteFile(jks, []byte("x"), 0o600)
		_ = os.Chmod(jks, w.jksMode)
		props := filepath.Join(dir, "release.properties")
		_ = os.WriteFile(props, []byte("keystore="+jks+"\nalias=trackky\nstorePassword="+secretKeystore+"\nkeyPassword="+secretKeystore+"\n"), 0o600)
		_ = os.Chmod(props, w.propsMode)
		key := w.keystoreKey
		var pub any
		switch k := key.(type) {
		case nil:
			ek, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
			key, pub = ek, &ek.PublicKey
		case *rsa.PrivateKey:
			pub = &k.PublicKey
		case *ecdsa.PrivateKey:
			pub = &k.PublicKey
		}
		tm := &x509.Certificate{SerialNumber: big.NewInt(3), Subject: pkix.Name{CommonName: "trackky"}, NotBefore: testNow.Add(-time.Hour), NotAfter: testNow.Add(w.keystoreValidity)}
		w.releaseCert = mkCert(t, tm, tm, pub, key)
	}
	// sdk
	adb := filepath.Join(w.sdk, "platform-tools", "adb")
	_ = os.MkdirAll(filepath.Dir(adb), 0o755)
	_ = os.WriteFile(adb, []byte("#!/bin/sh\n"), 0o755)
	as := filepath.Join(w.sdk, "build-tools", "35.0.0", "apksigner")
	_ = os.MkdirAll(filepath.Dir(as), 0o755)
	_ = os.WriteFile(as, []byte("#!/bin/sh\n"), 0o755)

	f := &runner.Fake{}
	f.On("ls-files", runner.Result{Stdout: strings.Join(tracked, "\n") + "\n"})
	ign := w.ignored
	if ign == nil {
		ign = ignoredSamples
	}
	if len(ign) == 0 {
		f.Fail("check-ignore", 1, "")
	} else {
		f.On("check-ignore", runner.Result{Stdout: strings.Join(ign, "\n") + "\n"})
	}
	if w.releaseCert != nil {
		f.On("keytool", runner.Result{Stdout: pemOf(w.releaseCert)})
	}
	if w.sshOK {
		f.On("PreferredAuthentications=none", runner.Result{ExitCode: 255, Stderr: w.sshProbe})
		f.On("u@pi true", runner.Result{})
		f.On("stat -c", runner.Result{Stdout: w.stat})
		f.On("awk '/^[A-Za-z_]", runner.Result{Stdout: w.keys})
		f.On("sshd_config", runner.Result{Stdout: w.sshd})
		f.On("docker inspect", runner.Result{Stdout: w.inspect})
		f.On("exec -T caddy cat", runner.Result{Stdout: pemOf(w.root)})
		f.On("systemctl --user", runner.Result{Stdout: w.backup})
		f.On("tailscale", runner.Result{Stdout: w.funnel})
	} else {
		f.Fail("ssh", 255, "ssh: connect to host: Connection timed out "+secretToken)
	}
	if w.phone {
		f.On("adb devices", runner.Result{Stdout: "List of devices attached\n192.168.1.46:5555\tdevice\n"})
		f.On("pm path", runner.Result{Stdout: w.installedPath + "\n"})
		f.On("dumpsys package", runner.Result{Stdout: "pkgFlags=[ " + map[bool]string{true: "DEBUGGABLE ", false: ""}[w.debuggable] + "HAS_CODE ]\n"})
		f.On("list packages", runner.Result{Stdout: map[bool]string{true: "package:se.trackky.debug\n", false: ""}[w.debugApp]})
		f.On("pull", runner.Result{})
		digest := strings.Repeat("f", 64)
		if w.releaseCert != nil {
			digest = certSHA256(w.releaseCert)
		}
		if w.signerOverr != "" {
			digest = w.signerOverr
		}
		f.On("apksigner", runner.Result{Stdout: "Signer #1 certificate SHA-256 digest: " + digest + "\n"})
	} else {
		f.On("adb devices", runner.Result{Stdout: "List of devices attached\n"})
	}
	fn := &fakeNet{w: w}
	ph := &android.Phone{R: f, AndroidHome: w.sdk}
	c := &Checker{R: f, Net: fn, Repo: w.repo, Home: w.home, SSH: "u@pi", PiRepo: "~/git/trackky", AndroidHome: w.sdk,
		Getenv: func(string) string { return "" }, Now: func() time.Time { return testNow }, Phone: ph}
	return c, f, fn
}

type fakeNet struct {
	w     *world
	calls []string
}

func (n *fakeNet) Dial(_ context.Context, addr string, cfg *tls.Config) (tls.ConnectionState, error) {
	n.calls = append(n.calls, "dial "+addr)
	if cfg.MaxVersion != 0 && cfg.MaxVersion <= tls.VersionTLS11 {
		if n.w.legacyTLS {
			return tls.ConnectionState{Version: cfg.MaxVersion}, nil
		}
		return tls.ConnectionState{}, errors.New("protocol version not supported")
	}
	for _, name := range n.w.leafNames {
		if name == cfg.ServerName {
			return tls.ConnectionState{Version: tls.VersionTLS13, PeerCertificates: []*x509.Certificate{n.w.leaf}}, nil
		}
	}
	return tls.ConnectionState{Version: tls.VersionTLS13, PeerCertificates: []*x509.Certificate{n.w.leaf}}, nil
}

func (n *fakeNet) Do(_ context.Context, r HTTPRequest) (HTTPResponse, error) {
	n.calls = append(n.calls, r.Method+" "+r.URL)
	switch {
	case strings.HasSuffix(r.URL, "/trackky-ca.crt"):
		return HTTPResponse{Status: 200, Body: []byte(n.w.servedCA)}, nil
	case strings.HasPrefix(r.URL, "http://"):
		return n.w.redirect, nil
	case strings.HasSuffix(r.URL, "/api/sync"):
		n.w.posts++
		return HTTPResponse{Status: n.w.syncStatus}, nil
	case strings.HasSuffix(r.URL, "/api/health"):
		return HTTPResponse{Status: n.w.healthStatus}, nil
	}
	return HTTPResponse{}, errors.New("unexpected request " + r.URL)
}

func (w *world) run(only string) (map[string]Result, []Result) {
	c, _, _ := w.build()
	rs, err := c.Run(context.Background(), only)
	if err != nil {
		w.t.Fatal(err)
	}
	m := map[string]Result{}
	for _, r := range rs {
		m[r.ID] = r
	}
	return m, rs
}
