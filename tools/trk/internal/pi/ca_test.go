package pi

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"fmt"
	"math/big"
	"strings"
	"testing"
	"time"

	"trackky/tools/trk/internal/runner"
)

func testRootPEM(t *testing.T, notAfter time.Time, isCA bool) (pemText string, der []byte) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tpl := &x509.Certificate{
		SerialNumber:          big.NewInt(1),
		Subject:               pkix.Name{CommonName: "Test Local Authority - ECC Root"},
		NotBefore:             notAfter.AddDate(-10, 0, 0),
		NotAfter:              notAfter,
		IsCA:                  isCA,
		BasicConstraintsValid: true,
		KeyUsage:              x509.KeyUsageCertSign,
	}
	der, err = x509.CreateCertificate(rand.Reader, tpl, tpl, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	return string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})), der
}

func TestCAPrintsFingerprintAndExpiry(t *testing.T) {
	e := newEnv(t)
	now := e.cfg.Now()
	pemText, der := testRootPEM(t, now.Add(100*24*time.Hour+time.Hour), true)
	e.fake.On("exec -T caddy cat /data/caddy/pki/authorities/local/root.crt", runner.Result{Stdout: pemText})
	if err := e.cfg.CA(context.Background()); err != nil {
		t.Fatal(err)
	}
	sum := sha256.Sum256(der)
	var want []string
	for _, b := range sum {
		want = append(want, fmt.Sprintf("%02X", b))
	}
	for _, s := range []string{strings.Join(want, ":"), "in 100 days", now.Add(100*24*time.Hour + time.Hour).UTC().Format("2006-01-02")} {
		if !strings.Contains(e.out.String(), s) {
			t.Errorf("output lacks %q:\n%s", s, e.out)
		}
	}
	// Read over ssh from the container, no network access to the Pi's HTTPS port.
	if !e.fake.Has("ssh ") || e.fake.Has("curl") || e.fake.Has("openssl") {
		t.Errorf("calls: %v", e.fake.Lines())
	}
}

func TestCAExpired(t *testing.T) {
	e := newEnv(t)
	pemText, _ := testRootPEM(t, e.cfg.Now().Add(-time.Hour), true)
	e.fake.On("exec -T caddy cat", runner.Result{Stdout: pemText})
	if err := e.cfg.CA(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(e.out.String(), "EXPIRED") {
		t.Errorf("no EXPIRED:\n%s", e.out)
	}
}

func TestCAErrors(t *testing.T) {
	notCA, _ := testRootPEM(t, time.Now().Add(time.Hour), false)
	for name, tc := range map[string]struct {
		res  runner.Result
		want string
	}{
		"ssh fails":    {runner.Result{ExitCode: 1, Stderr: "no such service: caddy"}, "cannot read Caddy's root CA"},
		"not pem":      {runner.Result{Stdout: "hello"}, "PEM certificate"},
		"empty":        {runner.Result{}, "PEM certificate"},
		"not a CA":     {runner.Result{Stdout: notCA}, "not a CA"},
		"private key":  {runner.Result{Stdout: "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n"}, "PEM certificate"},
		"bad der body": {runner.Result{Stdout: "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n"}, "not a valid certificate"},
	} {
		t.Run(name, func(t *testing.T) {
			e := newEnv(t)
			e.fake.On("exec -T caddy cat", tc.res)
			err := e.cfg.CA(context.Background())
			if err == nil || !strings.Contains(err.Error(), tc.want) {
				t.Fatalf("err = %v, want %q", err, tc.want)
			}
		})
	}
}

func TestCARequiresSSH(t *testing.T) {
	e := newEnv(t)
	e.cfg.SSH = ""
	if err := e.cfg.CA(context.Background()); err == nil {
		t.Fatal("no error without PI_SSH")
	}
	if len(e.fake.Calls) != 0 {
		t.Errorf("contacted something: %v", e.fake.Lines())
	}
}
