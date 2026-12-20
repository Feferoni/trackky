//go:build e2e

package e2e

import (
	"crypto/pbkdf2"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"testing"
	"time"

	"rsc.io/qr"
)

const (
	adminBase     = "/trackky-admin"
	adminPassword = "e2e-admin-password-0123"
	adminToken    = "feedfacefeedfacefeedfacefeedfacefeedfacefeedfacefeedfacefeedface"
	adminCA       = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99"
)

// adminHash is what the helper stores (pbkdf2-sha256:<iterations>:<salt>:<hash>), with few iterations.
func adminHash(t *testing.T, pw string) string {
	t.Helper()
	salt := []byte("e2e-admin-salt-1")
	key, err := pbkdf2.Key(sha256.New, pw, salt, 10000, 32)
	if err != nil {
		t.Fatal(err)
	}
	e := base64.RawURLEncoding
	return "pbkdf2-sha256:10000:" + e.EncodeToString(salt) + ":" + e.EncodeToString(key)
}

var adminCSRFRe = regexp.MustCompile(`name="csrf" value="([^"]+)"`)

func adminCSRF(t *testing.T, r httpResp) string {
	t.Helper()
	m := adminCSRFRe.FindSubmatch(r.Body)
	if m == nil {
		t.Fatalf("no csrf field in the page: %s", r)
	}
	return string(m[1])
}

func (s *stack) adminPost(path string, form url.Values, cookie string) (httpResp, error) {
	// What a browser sends on a same-origin form POST from this page (Referrer-Policy: same-origin).
	h := map[string]string{"Content-Type": "application/x-www-form-urlencoded", "Origin": s.base, "Sec-Fetch-Site": "same-origin"}
	if cookie != "" {
		h["Cookie"] = cookie
	}
	return doReq("POST", s.base+path, []byte(form.Encode()), h, "", "")
}

func (s *stack) adminGet(path, cookie string) (httpResp, error) {
	h := map[string]string{}
	if cookie != "" {
		h["Cookie"] = cookie
	}
	return doReq("GET", s.base+path, nil, h, "", "")
}

func spoolFiles(t *testing.T, dir string) []string {
	t.Helper()
	m, err := filepath.Glob(filepath.Join(dir, "*"))
	if err != nil {
		t.Fatal(err)
	}
	return m
}

// TestAdminPage drives the admin page through Caddy. No admin helper runs in this stack, so the
// test covers what the page does on its own: login, the wrong-password rate limit, CSRF, the
// request files it writes into the spool, and the QR page. The test plays the helper where the
// page needs an answer: it writes the setup-link file and a result file into the spool, exactly
// where the helper would (the page container reads them through its read-only mounts).
func TestAdminPage(t *testing.T) {
	hash := adminHash(t, adminPassword)
	s := newStackEnv(t, "admin", map[string]string{"ADMIN_PASSWORD_HASH": hash})
	addSecrets(adminPassword, hash, adminToken)
	link := map[string]any{"version": 1, "host": "127.0.0.1", "remote_host": "", "https_port": s.httpsPort, "token": adminToken,
		"ca_sha256": adminCA, "generated_at": "2026-12-20T12:00:00Z",
		"link": "https://127.0.0.1:" + strconv.Itoa(s.httpsPort) + "/setup?token=" + adminToken}
	lb, _ := json.Marshal(link)
	if err := os.WriteFile(filepath.Join(s.spool, "link", "setup-link.json"), lb, 0o600); err != nil {
		t.Fatal(err)
	}
	s.up()

	step := func(name string, fn func(t *testing.T)) {
		if !t.Run(name, fn) {
			s.dumpLogs("caddy", "trackky-admin")
			t.FailNow()
		}
	}
	var cookie, csrf string

	step("admin container healthy and routed", func(t *testing.T) {
		err := eventually(90*time.Second, func() error {
			in, err := s.inspect("trackky-admin")
			if err != nil {
				return err
			}
			if in.State.Health.Status != "healthy" {
				return fmt.Errorf("health status %q", in.State.Health.Status)
			}
			return nil
		})
		if err != nil {
			t.Fatal(err)
		}
		if err := s.waitStatus(adminBase+"/healthz", 200, 60*time.Second); err != nil {
			t.Fatal(err)
		}
	})

	step("/admin redirects, other routes keep working", func(t *testing.T) {
		r, err := s.get("/admin")
		if err != nil || r.Code != 302 || r.Header.Get("Location") != adminBase+"/" {
			t.Fatalf("/admin: %v %s %q", err, r, r.Header.Get("Location"))
		}
		if _, err := s.health(); err != nil {
			t.Fatalf("sync API: %v", err)
		}
		// Grafana owns /admin/...: it must not reach the admin page.
		r, err = s.get("/admin/users")
		if err != nil || strings.Contains(string(r.Body), "trackky admin") || strings.HasPrefix(r.Header.Get("Location"), adminBase) {
			t.Fatalf("/admin/users went to the admin page: %v %s", err, r)
		}
		if err := s.waitStatus("/login", 200, 60*time.Second); err != nil {
			t.Fatalf("Grafana: %v", err)
		}
	})

	step("everything needs a login", func(t *testing.T) {
		for _, p := range []string{"/", "/qr", "/form/set_ports", "/result/5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70"} {
			r, err := s.adminGet(adminBase+p, "")
			if err != nil || r.Code != 303 || r.Header.Get("Location") != adminBase+"/login" {
				t.Errorf("GET %s: %v %s", p, err, r)
			}
		}
		r, err := s.adminPost(adminBase+"/do/regen_token", url.Values{"confirm": {"yes"}}, "")
		if err != nil || r.Code != 303 {
			t.Errorf("POST without a session: %v %s", err, r)
		}
		if f := spoolFiles(t, filepath.Join(s.spool, "requests")); len(f) != 0 {
			t.Errorf("request files without a login: %v", f)
		}
	})

	step("icon and manifest load without login", func(t *testing.T) {
		for p, ct := range map[string]string{"/manifest.webmanifest": "application/manifest+json", "/apple-touch-icon.png": "image/png"} {
			r, err := s.adminGet(adminBase+p, "")
			if err != nil || r.Code != 200 || r.Header.Get("Content-Type") != ct || len(r.Body) == 0 {
				t.Errorf("GET %s: %v %s %q", p, err, r, r.Header.Get("Content-Type"))
			}
		}
	})

	step("login page, security headers", func(t *testing.T) {
		r, err := s.adminGet(adminBase+"/login", "")
		if err != nil || r.Code != 200 || !strings.Contains(string(r.Body), `name="password"`) {
			t.Fatalf("login page: %v %s", err, r)
		}
		csp := r.Header.Get("Content-Security-Policy")
		if !strings.Contains(csp, "frame-ancestors 'none'") || strings.Contains(csp, "http") || r.Header.Get("X-Frame-Options") != "DENY" || r.Header.Get("Cache-Control") != "no-store" {
			t.Errorf("headers: csp=%q xfo=%q cc=%q", csp, r.Header.Get("X-Frame-Options"), r.Header.Get("Cache-Control"))
		}
	})

	step("certificate page loads without login and its QR encodes the download URL", func(t *testing.T) {
		r, err := s.adminGet(adminBase+"/certificate", "")
		body := string(r.Body)
		if err != nil || r.Code != 200 || len(r.Header.Values("Set-Cookie")) != 0 {
			t.Fatalf("certificate page: %v %s", err, truncate(body, 300))
		}
		wantURL := "https://127.0.0.1:" + strconv.Itoa(s.httpsPort) + "/trackky-ca.crt"
		if !strings.Contains(body, `href="/trackky-ca.crt"`) || !strings.Contains(body, adminCA) || !strings.Contains(body, wantURL) {
			t.Fatalf("download link, fingerprint or URL missing: %s", truncate(body, 600))
		}
		for _, secret := range []string{adminToken, "token=", "trackky://setup"} {
			if strings.Contains(body, secret) {
				t.Errorf("the public certificate page contains %q", secret)
			}
		}
		if got := qrFromPage(t, body); got != qrMatrix(t, wantURL) {
			t.Errorf("the page's QR code does not encode %s", wantURL)
		}
		// The link on the page works, through the same proxy, without login.
		ca, err := s.get("/trackky-ca.crt")
		if err != nil || ca.Code != 200 || !strings.Contains(string(ca.Body), "BEGIN CERTIFICATE") {
			t.Errorf("GET /trackky-ca.crt: %v %s", err, ca)
		}
		// Linked from the login page.
		lp, err := s.adminGet(adminBase+"/login", "")
		if err != nil || !strings.Contains(string(lp.Body), adminBase+"/certificate") {
			t.Errorf("the login page does not link to the certificate page: %v", err)
		}
	})

	login := func(pw string) httpResp {
		page, err := s.adminGet(adminBase+"/login", "")
		if err != nil || page.Code != 200 {
			t.Fatalf("login page: %v %s", err, page)
		}
		r, err := s.adminPost(adminBase+"/login", url.Values{"csrf": {adminCSRF(t, page)}, "password": {pw}}, "")
		if err != nil {
			t.Fatal(err)
		}
		return r
	}

	step("wrong password and missing login token are refused", func(t *testing.T) {
		if r := login("not-the-password-0123"); r.Code != 401 || len((&http.Response{Header: r.Header}).Cookies()) != 0 {
			t.Fatalf("wrong password: %s", r)
		}
		r, err := s.adminPost(adminBase+"/login", url.Values{"password": {adminPassword}}, "")
		if err != nil || r.Code != 403 || len((&http.Response{Header: r.Header}).Cookies()) != 0 {
			t.Fatalf("login without a form token: %v %s", err, r)
		}
	})

	step("login sets a hardened cookie", func(t *testing.T) {
		r := login(adminPassword)
		if r.Code != 303 || r.Header.Get("Location") != adminBase+"/" {
			t.Fatalf("login: %s", r)
		}
		for _, c := range (&http.Response{Header: r.Header}).Cookies() {
			if c.Name != "trackky_admin" {
				continue
			}
			if !c.Secure || !c.HttpOnly || c.SameSite != http.SameSiteStrictMode || c.MaxAge <= 0 || c.MaxAge > 3600 {
				t.Errorf("cookie = %+v", c)
			}
			cookie = c.Name + "=" + c.Value
			addSecrets(c.Value)
		}
		if cookie == "" {
			t.Fatal("no session cookie")
		}
		d, err := s.adminGet(adminBase+"/", cookie)
		if err != nil || d.Code != 200 {
			t.Fatalf("dashboard: %v %s", err, d)
		}
		csrf = adminCSRF(t, d)
		addSecrets(csrf)
	})

	step("a POST without a valid CSRF token is rejected and writes nothing", func(t *testing.T) {
		for name, form := range map[string]url.Values{
			"missing": {"confirm": {"yes"}},
			"wrong":   {"csrf": {csrf + "x"}, "confirm": {"yes"}},
		} {
			r, err := s.adminPost(adminBase+"/do/regen_token", form, cookie)
			if err != nil || r.Code != 403 {
				t.Errorf("%s token: %v %s", name, err, r)
			}
		}
		if f := spoolFiles(t, filepath.Join(s.spool, "requests")); len(f) != 0 {
			t.Fatalf("request files written: %v", f)
		}
	})

	step("a valid POST writes one request file and shows the helper's result", func(t *testing.T) {
		r, err := s.adminPost(adminBase+"/do/status", url.Values{"csrf": {csrf}}, cookie)
		if err != nil || r.Code != 303 {
			t.Fatalf("status request: %v %s", err, r)
		}
		loc := r.Header.Get("Location")
		id := strings.TrimPrefix(loc, adminBase+"/result/")
		files := spoolFiles(t, filepath.Join(s.spool, "requests"))
		if len(files) != 1 || filepath.Base(files[0]) != id+".json" {
			t.Fatalf("request files = %v, want %s.json", files, id)
		}
		b, _ := os.ReadFile(files[0])
		var req struct{ ID, Action string }
		if err := json.Unmarshal(b, &req); err != nil || req.ID != id || req.Action != "status" {
			t.Fatalf("request = %s (%v)", b, err)
		}
		w, err := s.adminGet(loc, cookie)
		if err != nil || w.Code != 200 || !strings.Contains(string(w.Body), "Waiting for the helper") {
			t.Fatalf("result before the helper answers: %v %s", err, w)
		}
		res := fmt.Sprintf(`{"id":%q,"action":"status","status":"ok","code":"ok","message":"1 containers","finished_at":"2026-12-20T12:00:00Z",`+
			`"data":{"release":{"tag":"e2etag","previous":""},"containers":[{"service":"caddy","state":"running","health":"healthy","status":"Up","image":"caddy"}]}}`, id)
		if err := os.WriteFile(filepath.Join(s.spool, "results", id+".json"), []byte(res), 0o600); err != nil {
			t.Fatal(err)
		}
		w, err = s.adminGet(loc, cookie)
		if err != nil || w.Code != 200 || !strings.Contains(string(w.Body), "e2etag") || !strings.Contains(string(w.Body), "healthy") {
			t.Fatalf("result after the helper answers: %v %s", err, w)
		}
	})

	step("the QR page shows the code and link from the setup-link file", func(t *testing.T) {
		r, err := s.adminGet(adminBase+"/qr", cookie)
		body := string(r.Body)
		if err != nil || r.Code != 200 || !strings.Contains(body, "<svg") || !strings.Contains(body, adminCA) || !strings.Contains(body, "/setup?token=") {
			t.Fatalf("QR page: %v %s", err, truncate(body, 300))
		}
		if !strings.Contains(body, "scan this code again") {
			t.Error("the QR page does not warn about re-scanning")
		}
	})

	step("hardening: mounts, no docker socket, no .env, non-root", func(t *testing.T) {
		in, err := s.inspect("trackky-admin")
		if err != nil {
			t.Fatal(err)
		}
		want := map[string]bool{"/spool/requests": true, "/spool/results": false, "/spool/link": false}
		for _, m := range in.Mounts {
			rw, ok := want[m.Destination]
			if !ok {
				t.Errorf("unexpected mount %s <- %s", m.Destination, m.Source)
				continue
			}
			if m.RW != rw {
				t.Errorf("%s: rw = %v, want %v", m.Destination, m.RW, rw)
			}
			delete(want, m.Destination)
			if strings.Contains(m.Source, "docker.sock") || strings.HasSuffix(m.Source, ".env") {
				t.Errorf("forbidden source %s", m.Source)
			}
		}
		if len(want) != 0 {
			t.Errorf("missing mounts %v", want)
		}
		hc := in.HostConfig
		if !hc.ReadonlyRootfs || !contains(hc.CapDrop, "ALL") || len(hc.CapAdd) != 0 || len(hc.PortBindings) != 0 ||
			!(contains(hc.SecurityOpt, "no-new-privileges:true") || contains(hc.SecurityOpt, "no-new-privileges")) {
			t.Errorf("host config = %+v", hc)
		}
	})

	step("failed logins are rate limited per IP", func(t *testing.T) {
		for i := 0; i < 5; i++ {
			if r := login("still-not-the-password-1"); r.Code != 401 {
				t.Fatalf("attempt %d: %s", i, r)
			}
		}
		r := login(adminPassword)
		if r.Code != 429 || r.Header.Get("Retry-After") == "" || len((&http.Response{Header: r.Header}).Cookies()) != 0 {
			t.Fatalf("the sixth attempt was not blocked: %s", r)
		}
		// The signed-in session is untouched.
		if d, err := s.adminGet(adminBase+"/", cookie); err != nil || d.Code != 200 {
			t.Errorf("session after the limit: %v %s", err, d)
		}
	})

	step("logs hold no secrets", func(t *testing.T) {
		out := s.mustDC(time.Minute, "logs", "--no-color", "trackky-admin")
		if !strings.Contains(out, `"login failed"`) || !strings.Contains(out, `"request_id"`) {
			t.Errorf("expected log lines are missing:\n%s", tail(out, 20))
		}
		// runCmd redacts the registered secrets, so check the raw output for them.
		raw, err := runCmdRaw(time.Minute, s.args("logs", "--no-color", "trackky-admin"))
		if err != nil {
			t.Fatal(err)
		}
		for _, secret := range []string{adminPassword, hash, adminToken, cookie[strings.Index(cookie, "=")+1:], csrf, "still-not-the-password-1"} {
			if strings.Contains(raw, secret) {
				t.Error("a secret is in the admin page's logs")
			}
		}
	})
}

var qrPathRe = regexp.MustCompile(`M(\d+) (\d+)h(\d+)v1h-\d+z`)

// qrMatrix is the expected code for text as rows of "0"/"1" (without the quiet zone), joined by newlines.
func qrMatrix(t *testing.T, text string) string {
	t.Helper()
	code, err := qr.Encode(text, qr.M)
	if err != nil {
		t.Fatal(err)
	}
	var b strings.Builder
	for y := 0; y < code.Size; y++ {
		for x := 0; x < code.Size; x++ {
			if code.Black(x, y) {
				b.WriteByte('1')
			} else {
				b.WriteByte('0')
			}
		}
		b.WriteByte('\n')
	}
	return b.String()
}

// qrFromPage reads the page's inline SVG QR code back into the same form as qrMatrix. The page draws
// the code with a quiet zone of 4 modules, one rectangle path per run of dark modules.
func qrFromPage(t *testing.T, body string) string {
	t.Helper()
	const quiet = 4
	vb := regexp.MustCompile(`viewBox="0 0 (\d+) (\d+)"`).FindStringSubmatch(body)
	if vb == nil {
		t.Fatalf("no QR svg on the page: %s", truncate(body, 300))
	}
	n, _ := strconv.Atoi(vb[1])
	size := n - 2*quiet
	rows := make([][]byte, size)
	for i := range rows {
		rows[i] = []byte(strings.Repeat("0", size))
	}
	for _, m := range qrPathRe.FindAllStringSubmatch(body, -1) {
		x, _ := strconv.Atoi(m[1])
		y, _ := strconv.Atoi(m[2])
		w, _ := strconv.Atoi(m[3])
		for i := 0; i < w; i++ {
			rows[y-quiet][x-quiet+i] = '1'
		}
	}
	var b strings.Builder
	for _, r := range rows {
		b.Write(r)
		b.WriteByte('\n')
	}
	return b.String()
}
