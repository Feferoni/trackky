package cainstall

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"errors"
	"math/big"
	"os"
	"strings"
	"testing"
	"time"

	"trackky/tools/trk/internal/pi"
	"trackky/tools/trk/internal/runner"
)

func testCert(t *testing.T, isCA bool) *x509.Certificate {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tpl := &x509.Certificate{
		SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "Test Local Authority - ECC Root"},
		NotBefore: time.Unix(0, 0), NotAfter: time.Unix(4_000_000_000, 0), IsCA: isCA,
		BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign,
	}
	der, err := x509.CreateCertificate(rand.Reader, tpl, tpl, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	c, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	return c
}

type fakeSource struct {
	cert *x509.Certificate
	err  error
}

func (f fakeSource) RootCA(context.Context) (*x509.Certificate, error) { return f.cert, f.err }

func TestFetch(t *testing.T) {
	cert := testCert(t, true)
	fp := pi.Fingerprint(cert)
	tests := []struct {
		name     string
		src      Source
		expected string
		wantErr  string
	}{
		{"ok, nothing expected", fakeSource{cert: cert}, "", ""},
		{"expected, exact", fakeSource{cert: cert}, fp, ""},
		{"expected, lowercase without colons", fakeSource{cert: cert}, strings.ToLower(strings.ReplaceAll(fp, ":", "")), ""},
		{"mismatch", fakeSource{cert: cert}, strings.Repeat("00:", 31) + "00", "fingerprint mismatch"},
		{"Pi unreachable", fakeSource{err: errors.New("ssh: connection refused")}, "", "connection refused"},
		{"not a CA", fakeSource{cert: testCert(t, false)}, "", "round-trip"},
	}
	for _, tt := range tests {
		c, err := Fetch(context.Background(), tt.src, tt.expected)
		if tt.wantErr != "" {
			if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
				t.Errorf("%s: err = %v, want %q", tt.name, err, tt.wantErr)
			}
			continue
		}
		if err != nil {
			t.Errorf("%s: %v", tt.name, err)
			continue
		}
		block, _ := pem.Decode(c.PEM)
		if block == nil || !bytes.Equal(block.Bytes, cert.Raw) || c.Fingerprint != fp || len(c.Thumbprint) != 40 {
			t.Errorf("%s: bad result %+v", tt.name, c)
		}
	}
}

func TestOnWSL(t *testing.T) {
	read := func(s string, err error) func(string) ([]byte, error) {
		return func(string) ([]byte, error) { return []byte(s), err }
	}
	env := func(m map[string]string) func(string) string { return func(k string) string { return m[k] } }
	tests := []struct {
		name string
		env  map[string]string
		proc func(string) ([]byte, error)
		want bool
	}{
		{"distro variable", map[string]string{"WSL_DISTRO_NAME": "Ubuntu"}, read("", os.ErrNotExist), true},
		{"interop variable", map[string]string{"WSL_INTEROP": "/run/WSL/1_interop"}, read("", os.ErrNotExist), true},
		{"kernel string", nil, read("Linux version 6.6.87.2-microsoft-standard-WSL2", nil), true},
		{"plain linux", nil, read("Linux version 6.8.0-generic (buildd)", nil), false},
		{"no proc", nil, read("", os.ErrNotExist), false},
	}
	for _, tt := range tests {
		if got := OnWSL(env(tt.env), tt.proc); got != tt.want {
			t.Errorf("%s: %v, want %v", tt.name, got, tt.want)
		}
	}
}

type winBed struct {
	w       *Windows
	fake    *runner.Fake
	out     *bytes.Buffer
	cert    *x509.Certificate
	written map[string][]byte
	removed []string
}

func newWin(t *testing.T) *winBed {
	t.Helper()
	b := &winBed{fake: &runner.Fake{}, out: &bytes.Buffer{}, cert: testCert(t, true), written: map[string][]byte{}}
	b.fake.On("cmd.exe /c echo %TEMP%", runner.Result{Stdout: "CMD.EXE was started with a UNC path.\r\nC:\\Users\\olle\\AppData\\Local\\Temp\r\n"})
	b.fake.On("wslpath -u C:\\Users\\olle\\AppData\\Local\\Temp", runner.Result{Stdout: "/mnt/c/Users/olle/AppData/Local/Temp\n"})
	b.fake.On("-user -store Root", runner.Result{ExitCode: 1, Stderr: "CertUtil: -store command FAILED: 0x80092004 (CRYPT_E_NOT_FOUND)"})
	b.w = &Windows{
		R: b.fake, Out: b.out, Src: fakeSource{cert: b.cert}, Repo: "/repo",
		Getenv:    func(k string) string { return map[string]string{"WSL_DISTRO_NAME": "Ubuntu"}[k] },
		ReadFile:  func(string) ([]byte, error) { return nil, os.ErrNotExist },
		WriteFile: func(p string, d []byte, _ os.FileMode) error { b.written[p] = d; return nil },
		Remove:    func(p string) error { b.removed = append(b.removed, p); return nil },
	}
	return b
}

func TestWindowsInstall(t *testing.T) {
	b := newWin(t)
	if err := b.w.Install(context.Background()); err != nil {
		t.Fatalf("%v\n%s", err, b.out)
	}
	if len(b.written) != 1 {
		t.Fatalf("files written: %v", b.written)
	}
	var path string
	for p, d := range b.written {
		path = p
		if block, _ := pem.Decode(d); block == nil || !bytes.Equal(block.Bytes, b.cert.Raw) {
			t.Error("the written file is not the Pi's certificate")
		}
	}
	if !strings.HasPrefix(path, "/mnt/c/Users/olle/AppData/Local/Temp/trackky-ca-") || len(b.removed) != 1 || b.removed[0] != path {
		t.Errorf("temp file %q, removed %v", path, b.removed)
	}
	add := `certutil.exe -user -addstore Root C:\Users\olle\AppData\Local\Temp\trackky-ca-`
	if !b.fake.Has(add) {
		t.Errorf("no addstore call: %v", b.fake.Lines())
	}
	// The store is asked before the add; the Pi's fingerprint is shown.
	lines := b.fake.Lines()
	asked, added := -1, -1
	for i, l := range lines {
		if strings.Contains(l, "-user -store Root") {
			asked = i
		}
		if strings.Contains(l, "-addstore") {
			added = i
		}
	}
	if asked < 0 || added < asked || !strings.Contains(b.out.String(), pi.Fingerprint(b.cert)) {
		t.Errorf("order %v, output %s", lines, b.out)
	}
}

func TestWindowsIdempotent(t *testing.T) {
	b := newWin(t)
	b.fake.Rules = nil
	b.fake.On("-user -store Root", runner.Result{Stdout: "Root \"Trusted Root Certification Authorities\"\n"})
	if err := b.w.Install(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(b.out.String(), "Already installed") || b.fake.Has("-addstore") || len(b.written) != 0 {
		t.Errorf("output %s calls %v written %v", b.out, b.fake.Lines(), b.written)
	}
}

func TestWindowsFailurePaths(t *testing.T) {
	tests := []struct {
		name    string
		mutate  func(b *winBed)
		wantErr string
		noAdd   bool
	}{
		{"not WSL", func(b *winBed) {
			b.w.Getenv = func(string) string { return "" }
			b.w.ReadFile = func(string) ([]byte, error) { return []byte("Linux version 6.8.0-generic"), nil }
		}, "not WSL", true},
		{"Pi unreachable", func(b *winBed) { b.w.Src = fakeSource{err: errors.New("ssh: no route to host")} }, "no route to host", true},
		{"fingerprint mismatch", func(b *winBed) { b.w.Expected = strings.Repeat("AB", 32) }, "fingerprint mismatch", true},
		{"certutil cannot run", func(b *winBed) {
			b.fake.Rules = nil
			b.fake.On("certutil.exe", runner.Result{}).Err = errors.New("exec: certutil.exe: not found")
		}, "cannot run certutil.exe", true},
		{"certutil addstore fails", func(b *winBed) {
			b.fake.On("-addstore", runner.Result{ExitCode: 1, Stderr: "CertUtil: -addstore command FAILED: 0x800704c7"})
		}, "could not add the certificate", false},
		{"no cmd.exe", func(b *winBed) {
			b.fake.Rules = nil
			b.fake.On("-user -store Root", runner.Result{ExitCode: 1})
			b.fake.On("cmd.exe", runner.Result{}).Err = errors.New("not found")
		}, "temp folder", true},
		{"odd temp folder", func(b *winBed) {
			b.fake.Rules = nil
			b.fake.On("-user -store Root", runner.Result{ExitCode: 1})
			b.fake.On("cmd.exe", runner.Result{Stdout: "%TEMP%\r\n"})
		}, "unexpected Windows temp folder", true},
		{"wslpath fails", func(b *winBed) {
			b.fake.Rules = append([]*runner.Rule{{Match: "wslpath", Result: runner.Result{ExitCode: 1}}}, b.fake.Rules...)
		}, "cannot translate", true},
		{"cannot write", func(b *winBed) {
			b.w.WriteFile = func(string, []byte, os.FileMode) error { return errors.New("read-only") }
		}, "cannot write the certificate", true},
	}
	for _, tt := range tests {
		b := newWin(t)
		tt.mutate(b)
		err := b.w.Install(context.Background())
		if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
			t.Errorf("%s: err = %v, want %q", tt.name, err, tt.wantErr)
		}
		if tt.noAdd && b.fake.Has("-addstore") {
			t.Errorf("%s: ran addstore: %v", tt.name, b.fake.Lines())
		}
	}
}

func TestWindowsNotWSLRunsNothing(t *testing.T) {
	b := newWin(t)
	b.w.Getenv = func(string) string { return "" }
	b.w.ReadFile = func(string) ([]byte, error) { return nil, os.ErrNotExist }
	if err := b.w.Install(context.Background()); err == nil || len(b.fake.Calls) != 0 {
		t.Errorf("err %v calls %v", err, b.fake.Lines())
	}
}

func TestWindowsAddFailureStillRemovesTempFile(t *testing.T) {
	b := newWin(t)
	b.fake.On("-addstore", runner.Result{ExitCode: 1})
	_ = b.w.Install(context.Background())
	if len(b.written) != 1 || len(b.removed) != 1 {
		t.Errorf("written %v removed %v", b.written, b.removed)
	}
}
