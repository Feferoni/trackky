package adminweb

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"trackky/tools/trk/internal/agent"
)

const (
	uaAndroid = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36"
	uaWindows = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36"
	uaIPhone  = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 Safari/604.1"
	uaFirefox = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
	uaLinuxFx = "Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0"
	testFP    = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99"
)

func TestPlatformOrder(t *testing.T) {
	tests := []struct {
		name, ua string
		want     []string
	}{
		{"android", uaAndroid, []string{"android", "windows", "ios", "firefox"}},
		{"windows", uaWindows, []string{"windows", "android", "ios", "firefox"}},
		{"iphone", uaIPhone, []string{"ios", "android", "windows", "firefox"}},
		{"firefox on windows", uaFirefox, []string{"windows", "firefox", "android", "ios"}},
		{"firefox on linux", uaLinuxFx, []string{"windows", "firefox", "android", "ios"}},
		{"empty", "", []string{"windows", "android", "ios", "firefox"}},
	}
	for _, tt := range tests {
		got := platformOrder(tt.ua)
		if strings.Join(got, ",") != strings.Join(tt.want, ",") {
			t.Errorf("%s: %v, want %v", tt.name, got, tt.want)
		}
	}
}

func TestCAURL(t *testing.T) {
	tests := []struct {
		name, host string
		port       int
		reqHost    string
		want       string
	}{
		{"host and port", "192.168.1.50", 8443, "other:1", "https://192.168.1.50:8443/trackky-ca.crt"},
		{"default port", "pi.lan", 443, "", "https://pi.lan/trackky-ca.crt"},
		{"no port", "pi.lan", 0, "", "https://pi.lan/trackky-ca.crt"},
		{"ipv6", "fd00::1", 8443, "", "https://[fd00::1]:8443/trackky-ca.crt"},
		{"ipv6 default port", "fd00::1", 443, "", "https://[fd00::1]/trackky-ca.crt"},
		{"fallback request host", "", 0, "admin.test:9443", "https://admin.test:9443/trackky-ca.crt"},
		{"nothing known", "", 0, "", ""},
	}
	for _, tt := range tests {
		if got := caURL(tt.host, tt.port, tt.reqHost); got != tt.want {
			t.Errorf("%s: %q, want %q", tt.name, got, tt.want)
		}
	}
}

func TestCertificatePageWithoutLogin(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	e.writeLink(agent.LinkFile{Version: 1, Host: "192.168.1.50", Port: 8443, Token: testToken, CA: testFP,
		Link: "trackky://setup?host=192.168.1.50&token=" + testToken, GeneratedAt: "2026-12-20T12:00:00Z"})
	w := e.do("GET", Base+"/certificate", nil, "", map[string]string{"User-Agent": uaAndroid})
	body := w.Body.String()
	if w.Code != 200 {
		t.Fatalf("status %d\n%s", w.Code, body)
	}
	if !strings.Contains(body, `href="/trackky-ca.crt"`) || !strings.Contains(body, testFP) {
		t.Errorf("no download link or fingerprint:\n%s", body)
	}
	want, err := qrSVG("https://192.168.1.50:8443/trackky-ca.crt", "QR code for the certificate download link")
	if err != nil || !strings.Contains(body, string(want)) {
		t.Errorf("the QR code does not encode the absolute download URL (%v)", err)
	}
	if !strings.Contains(body, "https://192.168.1.50:8443/trackky-ca.crt") {
		t.Error("the absolute URL is not printed")
	}
	// The visitor's platform comes first.
	if a, wd := strings.Index(body, `id="android"`), strings.Index(body, `id="windows"`); a < 0 || wd < 0 || a > wd {
		t.Errorf("android is not before windows (%d, %d)", a, wd)
	}
	// No secret: not the token and not the setup link the file holds.
	for _, secret := range []string{testToken, "trackky://setup", "token="} {
		if strings.Contains(body, secret) {
			t.Errorf("the page contains %q", secret)
		}
	}
	if strings.Contains(w.Header().Get("Set-Cookie"), cookieName) {
		t.Error("the public page set a session cookie")
	}
}

func TestCertificatePagePlatformFirst(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	for _, tt := range []struct{ ua, first, second string }{
		{uaWindows, "windows", "android"},
		{uaIPhone, "ios", "android"},
		{uaFirefox, "windows", "firefox"},
	} {
		body := e.do("GET", Base+"/certificate", nil, "", map[string]string{"User-Agent": tt.ua}).Body.String()
		if a, b := strings.Index(body, `id="`+tt.first+`"`), strings.Index(body, `id="`+tt.second+`"`); a < 0 || b < 0 || a > b {
			t.Errorf("%q: %s should come before %s", tt.ua, tt.first, tt.second)
		}
	}
}

func TestCertificatePageFallbacks(t *testing.T) {
	tests := []struct {
		name  string
		setup func(e *env)
		want  []string
		deny  []string
	}{
		{"no link file: request host, no fingerprint", func(e *env) {},
			[]string{"https://admin.test/trackky-ca.crt", "fingerprint is not known yet", "<svg"}, []string{testFP}},
		{"link without fingerprint", func(e *env) { e.writeLink(agent.LinkFile{Host: "pi.lan", Port: 8443}) },
			[]string{"https://pi.lan:8443/trackky-ca.crt", "fingerprint is not known yet"}, nil},
		{"unreadable link file", func(e *env) {
			if err := os.WriteFile(filepath.Join(e.dir, "link", "setup-link.json"), []byte("garbage"), 0o600); err != nil {
				t.Fatal(err)
			}
		}, []string{"https://admin.test/trackky-ca.crt", "fingerprint is not known yet", `href="/trackky-ca.crt"`}, nil},
	}
	for _, tt := range tests {
		e := newEnv(t, hashFor(t, testPassword))
		tt.setup(e)
		w := e.do("GET", Base+"/certificate", nil, "", nil)
		if w.Code != 200 {
			t.Errorf("%s: status %d", tt.name, w.Code)
		}
		for _, s := range tt.want {
			if !strings.Contains(w.Body.String(), s) {
				t.Errorf("%s: page lacks %q", tt.name, s)
			}
		}
		for _, s := range tt.deny {
			if strings.Contains(w.Body.String(), s) {
				t.Errorf("%s: page has %q", tt.name, s)
			}
		}
	}
}

func TestCertificateLinkedFromLoginAndDashboard(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	if b := e.do("GET", Base+"/login", nil, "", nil).Body.String(); !strings.Contains(b, Base+"/certificate") {
		t.Error("the login page does not link to the certificate page")
	}
	cookie, _ := e.login()
	if b := e.do("GET", Base+"/", nil, cookie, nil).Body.String(); strings.Count(b, Base+"/certificate") < 2 {
		t.Error("the dashboard does not link to the certificate page (nav and box)")
	}
	// Signed in, the page keeps the navigation bar (and still shows no secret).
	e.writeLink(agent.LinkFile{Host: "pi.lan", Port: 8443, Token: testToken, CA: testFP})
	b := e.do("GET", Base+"/certificate", nil, cookie, nil).Body.String()
	if !strings.Contains(b, "<nav>") || strings.Contains(b, testToken) {
		t.Error("signed-in certificate page: no nav or a secret")
	}
}

func TestCertificatePageKeepsStrictCSP(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	w := e.do("GET", Base+"/certificate", nil, "", nil)
	csp := w.Header().Get("Content-Security-Policy")
	if !strings.Contains(csp, "default-src 'none'") || strings.Contains(csp, "unsafe") || strings.Contains(w.Body.String(), "<script") {
		t.Errorf("csp %q or inline script on the page", csp)
	}
	if w.Header().Get("Cache-Control") != "no-store" {
		t.Error("the page is cacheable")
	}
}

func TestCertificateOnlyGet(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	if w := e.do("POST", Base+"/certificate", nil, "", nil); w.Code != 405 {
		t.Errorf("POST = %d, want 405", w.Code)
	}
}
