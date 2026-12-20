package security

import (
	"bufio"
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/hex"
	"encoding/pem"
	"errors"
	"fmt"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"trackky/tools/trk/internal/android"
	"trackky/tools/trk/internal/hint"
	"trackky/tools/trk/internal/runner"
)

func (c *Checker) pcChecks(ctx context.Context) []Result {
	files, listErr := c.trackedFiles(ctx)
	out := []Result{c.gitSecrets(files, listErr), c.gitTokens(files, listErr), c.gitignore(ctx), c.gradleVerification(), c.keystore(ctx)}
	return out
}

func (c *Checker) trackedFiles(ctx context.Context) ([]string, error) {
	r, err := c.R.Run(ctx, runner.Cmd{Name: "git", Args: []string{"-C", c.Repo, "ls-files"}, Timeout: 30 * time.Second})
	if err != nil {
		return nil, err
	}
	var files []string
	for _, l := range strings.Split(r.Stdout, "\n") {
		if l = strings.TrimSpace(l); l != "" {
			files = append(files, l)
		}
	}
	return files, nil
}

// secretName reports whether a tracked file name says "secret": settings, keystores, keys, signing config.
func secretName(p string) bool {
	base := path.Base(p)
	switch {
	case base == ".env":
		return true
	case strings.HasPrefix(base, ".env.") && base != ".env.example":
		return true
	case base == "release.properties", base == "local.properties":
		return true
	}
	for _, ext := range []string{".jks", ".keystore", ".pem", ".key"} {
		if strings.HasSuffix(base, ext) {
			return true
		}
	}
	return false
}

func (c *Checker) gitSecrets(files []string, err error) Result {
	const id = "pc.git.secrets"
	if err != nil {
		return res(PC, id, Fail, "git ls-files failed ("+why(err)+")", c.pcLine("git -C "+c.Repo+" status"))
	}
	var bad []string
	for _, f := range files {
		if secretName(f) {
			bad = append(bad, f)
		}
	}
	if len(bad) > 0 {
		return res(PC, id, Fail, "tracked files with secret names: "+strings.Join(bad, ", "),
			c.pcLine("git rm --cached "+bad[0]), c.pcLine("git commit -m 'Stop tracking secrets'"))
	}
	return pass(PC, id, fmt.Sprintf("none of %d tracked files is a secret by name", len(files)))
}

// tokenRe is a bare 64-hex string after TOKEN=, token: or Bearer. Only its position is ever reported.
var tokenRe = regexp.MustCompile(`(?i)(token\s*=|token\s*:|bearer\s+)\s*["']?[0-9a-f]{64}\b`)

// tokenAllowed lists tracked files that may hold obviously fake tokens: the shared contract fixtures and tests.
func tokenAllowed(p string) bool {
	return strings.HasPrefix(p, "contract/") || strings.HasSuffix(p, "_test.go") || strings.HasSuffix(p, "Test.kt") ||
		strings.Contains(p, "/src/test/") || p == ".env.example"
}

const maxScanBytes = 1 << 20

func (c *Checker) gitTokens(files []string, err error) Result {
	const id = "pc.git.tokens"
	if err != nil {
		return res(PC, id, Fail, "git ls-files failed ("+why(err)+")", c.pcLine("git -C "+c.Repo+" status"))
	}
	var hits []string
	for _, f := range files {
		if tokenAllowed(f) {
			continue
		}
		b, rerr := os.ReadFile(filepath.Join(c.Repo, f))
		if rerr != nil || len(b) > maxScanBytes || bytes.IndexByte(b, 0) >= 0 {
			continue
		}
		sc := bufio.NewScanner(bytes.NewReader(b))
		sc.Buffer(make([]byte, 0, 64<<10), maxScanBytes)
		for n := 1; sc.Scan(); n++ {
			if tokenRe.MatchString(sc.Text()) {
				hits = append(hits, fmt.Sprintf("%s:%d", f, n))
			}
		}
	}
	if len(hits) > 0 {
		return res(PC, id, Fail, "something that looks like an API token in: "+strings.Join(hits, ", "),
			c.pcLine("$EDITOR "+strings.SplitN(hits[0], ":", 2)[0]), c.pcLine("mise run env:gen -- --force   # if it was a real token, rotate it"))
	}
	return pass(PC, id, "no token-like string in tracked files")
}

// ignoredSamples are paths the .gitignore must cover.
var ignoredSamples = []string{".env", "android/release.jks", "release.properties", "deploy/release.env", "deploy/trk"}

func (c *Checker) gitignore(ctx context.Context) Result {
	const id = "pc.gitignore"
	args := append([]string{"-C", c.Repo, "check-ignore"}, ignoredSamples...)
	r, err := c.R.Run(ctx, runner.Cmd{Name: "git", Args: args, Timeout: 30 * time.Second})
	var ee *runner.ExitError
	if err != nil && !(errors.As(err, &ee) && ee.Code == 1) {
		return res(PC, id, Fail, "git check-ignore failed ("+why(err)+")", c.pcLine("git -C "+c.Repo+" status"))
	}
	got := map[string]bool{}
	for _, l := range strings.Split(r.Stdout, "\n") {
		got[strings.TrimSpace(l)] = true
	}
	var missing []string
	for _, s := range ignoredSamples {
		if !got[s] {
			missing = append(missing, s)
		}
	}
	if len(missing) > 0 {
		return res(PC, id, Fail, ".gitignore does not cover: "+strings.Join(missing, ", "), c.pcLine("$EDITOR "+filepath.Join(c.Repo, ".gitignore")))
	}
	return pass(PC, id, ".gitignore covers "+strings.Join(ignoredSamples, ", "))
}

var verifyRe = regexp.MustCompile(`<verify-metadata>\s*true\s*</verify-metadata>`)

func (c *Checker) gradleVerification() Result {
	const id = "pc.gradle.verification"
	p := filepath.Join(c.Repo, "android", "gradle", "verification-metadata.xml")
	b, err := os.ReadFile(p)
	if err != nil {
		return res(PC, id, Fail, "android/gradle/verification-metadata.xml is missing, so dependencies are not checked against hashes",
			c.pcLine("cd android && ./gradlew --write-verification-metadata sha256 help"))
	}
	if !verifyRe.Match(b) {
		return res(PC, id, Fail, "verification-metadata.xml does not set verify-metadata to true", c.pcLine("$EDITOR "+p))
	}
	return pass(PC, id, "Gradle verifies dependency hashes (verify-metadata is true)")
}

// ---- release keystore

// signing is what release.properties (or the TRACKKY_KEYSTORE variables) names.
type signing struct {
	keystore, alias, password string
	fromEnv                   bool
}

func propUnescape(v string) string {
	v = strings.TrimPrefix(v, `\ `)
	return strings.ReplaceAll(v, `\\`, `\`)
}

func parseProperties(text string) map[string]string {
	m := map[string]string{}
	for _, l := range strings.Split(text, "\n") {
		l = strings.TrimRight(l, "\r")
		if strings.HasPrefix(strings.TrimSpace(l), "#") {
			continue
		}
		if k, v, ok := strings.Cut(l, "="); ok {
			m[strings.TrimSpace(k)] = propUnescape(v)
		}
	}
	return m
}

// releaseCertificate exports the release certificate with keytool. The password goes through the
// environment, never the command line, and is masked in verbose output.
func (c *Checker) exportCert(ctx context.Context, s signing) (*x509.Certificate, error) {
	r, err := c.R.Run(ctx, runner.Cmd{
		Name: "keytool", Args: []string{"-exportcert", "-rfc", "-alias", s.alias, "-keystore", s.keystore, "-storepass:env", "TRACKKY_KS_PASS"},
		Env: []string{"TRACKKY_KS_PASS=" + s.password}, Secrets: []string{s.password}, Timeout: 30 * time.Second,
	})
	if err != nil {
		return nil, fmt.Errorf("keytool could not read the keystore (%s)", why(err))
	}
	block, _ := pem.Decode([]byte(r.Stdout))
	if block == nil {
		return nil, fmt.Errorf("keytool printed no certificate")
	}
	return x509.ParseCertificate(block.Bytes)
}

// signingConfig finds the signing settings the way Gradle does. exists is false when there are none.
func (c *Checker) signingConfig() (s signing, problems []string, exists bool) {
	if ks := c.getenv("TRACKKY_KEYSTORE"); ks != "" {
		s = signing{keystore: ks, alias: c.getenv("TRACKKY_KEY_ALIAS"), password: c.getenv("TRACKKY_KEYSTORE_PASSWORD"), fromEnv: true}
		if s.alias == "" {
			s.alias = android.DefaultAlias
		}
		return s, nil, true
	}
	props := android.PropertiesPath(c.Home)
	fi, err := os.Stat(props)
	if err != nil {
		return s, nil, false
	}
	if m := fi.Mode().Perm(); m != 0o600 {
		problems = append(problems, fmt.Sprintf("release.properties has mode %03o, want 600", m))
	}
	if di, err := os.Stat(filepath.Dir(props)); err == nil && di.Mode().Perm() != 0o700 {
		problems = append(problems, fmt.Sprintf("%s has mode %03o, want 700", filepath.Dir(props), di.Mode().Perm()))
	}
	b, err := os.ReadFile(props)
	if err != nil {
		return s, append(problems, "release.properties cannot be read"), true
	}
	m := parseProperties(string(b))
	s = signing{keystore: m["keystore"], alias: m["alias"], password: m["storePassword"]}
	if s.keystore == "" || s.password == "" || s.alias == "" {
		problems = append(problems, "release.properties lacks keystore, alias or storePassword")
	}
	return s, problems, true
}

// releaseCert is the PC's release certificate, read once. It is nil when there is no usable keystore.
func (c *Checker) loadReleaseCert(ctx context.Context) (*x509.Certificate, []string, bool) {
	s, problems, exists := c.signingConfig()
	if !exists {
		return nil, nil, false
	}
	if s.keystore == "" || s.password == "" {
		return nil, problems, true
	}
	if fi, err := os.Stat(s.keystore); err != nil {
		problems = append(problems, "the keystore file named in release.properties does not exist")
		return nil, problems, true
	} else if !s.fromEnv && fi.Mode().Perm() != 0o600 {
		problems = append(problems, fmt.Sprintf("the keystore file has mode %03o, want 600", fi.Mode().Perm()))
	}
	cert, err := c.exportCert(ctx, s)
	if err != nil {
		return nil, append(problems, err.Error()), true
	}
	return cert, problems, true
}

// keyProblem says what is wrong with the release key, or "".
func keyProblem(cert *x509.Certificate, now time.Time) []string {
	var p []string
	switch k := cert.PublicKey.(type) {
	case *ecdsa.PublicKey:
		if k.Curve != elliptic.P256() {
			p = append(p, "the EC key is not P-256")
		}
	case *rsa.PublicKey:
		if k.N.BitLen() < 3072 {
			p = append(p, fmt.Sprintf("the RSA key has %d bits, want at least 3072", k.N.BitLen()))
		}
	default:
		p = append(p, "the key is neither EC P-256 nor RSA")
	}
	if left := cert.NotAfter.Sub(now); left <= 5*365*24*time.Hour {
		p = append(p, "the certificate is valid for less than 5 more years (until "+cert.NotAfter.UTC().Format("2006-01-02")+")")
	}
	return p
}

func describeKey(cert *x509.Certificate) string {
	switch k := cert.PublicKey.(type) {
	case *ecdsa.PublicKey:
		return "EC " + k.Curve.Params().Name
	case *rsa.PublicKey:
		return fmt.Sprintf("RSA %d", k.N.BitLen())
	}
	return "unknown key"
}

func (c *Checker) keystore(ctx context.Context) Result {
	const id = "pc.keystore"
	cert, problems, exists := c.releaseOnce(ctx)
	if !exists {
		return res(PC, id, Warn, "no release keystore yet (only needed for the release app)", c.pcLine("mise run android:keystore"))
	}
	if cert != nil {
		problems = append(problems, keyProblem(cert, c.now())...)
	}
	if len(problems) > 0 {
		return res(PC, id, Fail, strings.Join(problems, "; "), c.pcLine("chmod 600 "+android.PropertiesPath(c.Home)+" && chmod 700 "+android.ConfigDir(c.Home)),
			hint.PC(c.Repo, "mise run android:keystore   # only for a new key; a lost key means uninstalling the app"))
	}
	return pass(PC, id, fmt.Sprintf("%s key, valid until %s, files private", describeKey(cert), cert.NotAfter.UTC().Format("2006-01-02")))
}

func (c *Checker) releaseOnce(ctx context.Context) (*x509.Certificate, []string, bool) {
	if !c.releaseDone {
		cert, problems, exists := c.loadReleaseCert(ctx)
		c.releaseCert, c.releaseDone = cert, true
		c.releaseProblems, c.releaseExists = problems, exists
	}
	return c.releaseCert, append([]string(nil), c.releaseProblems...), c.releaseExists
}

func certSHA256(cert *x509.Certificate) string {
	sum := sha256.Sum256(cert.Raw)
	return hex.EncodeToString(sum[:])
}
