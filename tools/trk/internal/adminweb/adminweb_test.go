package adminweb

import (
	"bytes"
	"crypto/pbkdf2"
	"crypto/sha256"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"testing"
	"time"

	"trackky/tools/trk/internal/agent"
)

const (
	testPassword = "correct-horse-battery-1"
	testToken    = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
)

type fakeClock struct {
	mu sync.Mutex
	t  time.Time
}

func (c *fakeClock) Now() time.Time { c.mu.Lock(); defer c.mu.Unlock(); return c.t }
func (c *fakeClock) Add(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.t = c.t.Add(d)
}

// counterRand yields different, reproducible bytes on every read.
type counterRand struct{ n byte }

func (r *counterRand) Read(p []byte) (int, error) {
	for i := range p {
		r.n = r.n*31 + 7
		p[i] = r.n ^ byte(i)
	}
	return len(p), nil
}

// hashFor builds a valid hash with few iterations, so tests stay fast under -race.
func hashFor(t *testing.T, pw string) string {
	t.Helper()
	salt := []byte("0123456789abcdef")
	key, err := pbkdf2.Key(sha256.New, pw, salt, 1000, 32)
	if err != nil {
		t.Fatal(err)
	}
	return "pbkdf2-sha256:1000:" + b64.EncodeToString(salt) + ":" + b64.EncodeToString(key)
}

type env struct {
	t     *testing.T
	srv   *Server
	clock *fakeClock
	dir   string
	logs  *bytes.Buffer
	hash  string
}

func newEnv(t *testing.T, hash string) *env {
	t.Helper()
	dir := t.TempDir()
	for _, d := range []string{"requests", "results", "link"} {
		if err := os.MkdirAll(filepath.Join(dir, d), 0o700); err != nil {
			t.Fatal(err)
		}
	}
	e := &env{t: t, dir: dir, clock: &fakeClock{t: time.Date(2026, 12, 20, 12, 0, 0, 0, time.UTC)}, logs: &bytes.Buffer{}, hash: hash}
	srv, err := New(Config{SpoolDir: dir, PasswordHash: hash, Clock: e.clock, Rand: &counterRand{},
		Log: newLog(e.logs)})
	if err != nil {
		t.Fatal(err)
	}
	e.srv = srv
	return e
}

func (e *env) do(method, path string, form url.Values, cookie string, hdr map[string]string) *httptest.ResponseRecorder {
	var body *strings.Reader
	if form != nil {
		body = strings.NewReader(form.Encode())
	} else {
		body = strings.NewReader("")
	}
	r := httptest.NewRequest(method, "https://admin.test"+path, body)
	r.RemoteAddr = "172.18.0.5:4000"
	if form != nil {
		r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	}
	if cookie != "" {
		r.AddCookie(&http.Cookie{Name: cookieName, Value: cookie})
	}
	for k, v := range hdr {
		r.Header.Set(k, v)
	}
	w := httptest.NewRecorder()
	e.srv.ServeHTTP(w, r)
	return w
}

var csrfRe = regexp.MustCompile(`name="csrf" value="([^"]+)"`)

func csrfOf(t *testing.T, w *httptest.ResponseRecorder) string {
	t.Helper()
	m := csrfRe.FindStringSubmatch(w.Body.String())
	if m == nil {
		t.Fatalf("no csrf field in the page:\n%s", w.Body.String())
	}
	return m[1]
}

func (e *env) loginForm(ip string) url.Values {
	e.t.Helper()
	w := e.do("GET", Base+"/login", nil, "", nil)
	return url.Values{"csrf": {csrfOf(e.t, w)}, "password": {testPassword}}
}

func (e *env) tryLogin(pw, ip string) *httptest.ResponseRecorder {
	e.t.Helper()
	f := e.loginForm(ip)
	f.Set("password", pw)
	return e.do("POST", Base+"/login", f, "", map[string]string{"X-Forwarded-For": ip})
}

// login signs in and returns the session cookie value and its CSRF token.
func (e *env) login() (cookie, csrf string) {
	e.t.Helper()
	w := e.tryLogin(testPassword, "192.168.1.20")
	if w.Code != http.StatusSeeOther {
		e.t.Fatalf("login = %d\n%s", w.Code, w.Body.String())
	}
	for _, c := range w.Result().Cookies() {
		if c.Name == cookieName {
			cookie = c.Value
		}
	}
	if cookie == "" {
		e.t.Fatal("no session cookie")
	}
	d := e.do("GET", Base+"/", nil, cookie, nil)
	if d.Code != 200 {
		e.t.Fatalf("dashboard = %d", d.Code)
	}
	return cookie, csrfOf(e.t, d)
}

func (e *env) requestFiles() []string {
	e.t.Helper()
	m, _ := filepath.Glob(filepath.Join(e.dir, "requests", "*"))
	return m
}

func (e *env) readRequest(path string) agent.Request {
	e.t.Helper()
	b, err := os.ReadFile(path)
	if err != nil {
		e.t.Fatal(err)
	}
	var r agent.Request
	if err := json.Unmarshal(b, &r); err != nil {
		e.t.Fatal(err)
	}
	return r
}

func (e *env) writeResult(id string, r agent.Result) {
	e.t.Helper()
	r.ID = id
	b, _ := json.Marshal(r)
	if err := os.WriteFile(filepath.Join(e.dir, "results", id+".json"), b, 0o600); err != nil {
		e.t.Fatal(err)
	}
}

func (e *env) writeLink(l agent.LinkFile) {
	e.t.Helper()
	b, _ := json.Marshal(l)
	if err := os.WriteFile(filepath.Join(e.dir, "link", "setup-link.json"), b, 0o600); err != nil {
		e.t.Fatal(err)
	}
}

func TestLoginRefusedWithoutHash(t *testing.T) {
	e := newEnv(t, "")
	w := e.do("GET", Base+"/login", nil, "", nil)
	if w.Code != 200 || !strings.Contains(w.Body.String(), "admin-password") || strings.Contains(w.Body.String(), `name="password"`) {
		t.Fatalf("login page without a hash: %d\n%s", w.Code, w.Body.String())
	}
	// Even a hand-made POST with a valid form token and any password is refused.
	tok, _ := e.srv.tokens.issue(e.clock.Now(), &counterRand{})
	w = e.do("POST", Base+"/login", url.Values{"csrf": {tok}, "password": {""}}, "", nil)
	if w.Code != http.StatusForbidden || len(w.Result().Cookies()) != 0 {
		t.Fatalf("POST without a hash = %d", w.Code)
	}
}

func TestLoginUnusableHash(t *testing.T) {
	e := newEnv(t, "not-a-hash")
	w := e.tryLogin("whatever-whatever-12", "192.168.1.20")
	if w.Code != http.StatusServiceUnavailable || len(w.Result().Cookies()) != 0 {
		t.Fatalf("code = %d", w.Code)
	}
}

func TestLoginCookieAttributes(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	w := e.tryLogin(testPassword, "192.168.1.20")
	if w.Code != http.StatusSeeOther || w.Header().Get("Location") != Base+"/" {
		t.Fatalf("login = %d %s", w.Code, w.Header().Get("Location"))
	}
	var c *http.Cookie
	for _, x := range w.Result().Cookies() {
		if x.Name == cookieName {
			c = x
		}
	}
	if c == nil {
		t.Fatal("no cookie")
	}
	if !c.Secure || !c.HttpOnly || c.SameSite != http.SameSiteStrictMode || c.MaxAge != 900 || c.Path != Base {
		t.Errorf("cookie = %+v", c)
	}
}

func TestLoginFailures(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	good := e.loginForm("")
	tests := []struct {
		name string
		form url.Values
		hdr  map[string]string
		want int
	}{
		{"wrong password", url.Values{"csrf": {good.Get("csrf")}, "password": {"nope"}}, nil, 401},
		{"empty password", url.Values{"csrf": {good.Get("csrf")}}, nil, 401},
		{"missing csrf", url.Values{"password": {testPassword}}, nil, 403},
		{"forged csrf", url.Values{"csrf": {"1.2.3"}, "password": {testPassword}}, nil, 403},
		{"cross-origin", good, map[string]string{"Origin": "https://evil.example"}, 403},
		{"cross-site fetch", good, map[string]string{"Sec-Fetch-Site": "cross-site"}, 403},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			w := e.do("POST", Base+"/login", tt.form, "", tt.hdr)
			if w.Code != tt.want {
				t.Errorf("code = %d, want %d", w.Code, tt.want)
			}
			if len(w.Result().Cookies()) != 0 {
				t.Error("a cookie was set")
			}
		})
	}
}

func TestLoginExpiredFormToken(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	f := e.loginForm("")
	e.clock.Add(formTokenLife + time.Second)
	if w := e.do("POST", Base+"/login", f, "", nil); w.Code != 403 {
		t.Fatalf("expired form token accepted: %d", w.Code)
	}
}

func TestLoginRateLimitPerIP(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	for i := 0; i < loginFailMax; i++ {
		if w := e.tryLogin("wrong-wrong-wrong-1", "10.0.0.9"); w.Code != 401 {
			t.Fatalf("attempt %d = %d", i, w.Code)
		}
	}
	// The sixth attempt is blocked even with the right password.
	w := e.tryLogin(testPassword, "10.0.0.9")
	if w.Code != http.StatusTooManyRequests || w.Header().Get("Retry-After") == "" || len(w.Result().Cookies()) != 0 {
		t.Fatalf("blocked attempt = %d", w.Code)
	}
	// Another address is not affected, and X-Forwarded-For's last entry (Caddy's) is the one used.
	if w := e.tryLogin(testPassword, "evil-spoof, 10.0.0.10"); w.Code != http.StatusSeeOther {
		t.Fatalf("other ip = %d", w.Code)
	}
	if w := e.tryLogin(testPassword, "1.2.3.4, 10.0.0.9"); w.Code != http.StatusTooManyRequests {
		t.Fatalf("spoofed first entry escaped the limit: %d", w.Code)
	}
	// The window passes.
	e.clock.Add(loginFailWin + time.Second)
	if w := e.tryLogin(testPassword, "10.0.0.9"); w.Code != http.StatusSeeOther {
		t.Fatalf("after the window = %d", w.Code)
	}
}

func TestRoutesRequireLogin(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	for _, tt := range []struct{ method, path string }{
		{"GET", Base + "/"}, {"GET", Base + "/qr"}, {"GET", Base + "/form/set_ports"},
		{"GET", Base + "/result/5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70"},
		{"POST", Base + "/do/status"}, {"POST", Base + "/do/regen_token"}, {"POST", Base + "/logout"},
	} {
		w := e.do(tt.method, tt.path, url.Values{}, "", nil)
		if w.Code != http.StatusSeeOther || w.Header().Get("Location") != Base+"/login" {
			t.Errorf("%s %s = %d %s", tt.method, tt.path, w.Code, w.Header().Get("Location"))
		}
	}
	if n := len(e.requestFiles()); n != 0 {
		t.Errorf("%d request files written without a login", n)
	}
	if w := e.do("GET", "/admin", nil, "", nil); w.Code != http.StatusFound || w.Header().Get("Location") != Base+"/" {
		t.Errorf("/admin = %d %s", w.Code, w.Header().Get("Location"))
	}
	if w := e.do("GET", Base, nil, "", nil); w.Code != http.StatusFound {
		t.Errorf("%s = %d", Base, w.Code)
	}
	if w := e.do("GET", Base+"/healthz", nil, "", nil); w.Code != 200 {
		t.Errorf("healthz = %d", w.Code)
	}
}

func TestPostNeedsCSRF(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	cookie, csrf := e.login()
	tests := []struct {
		name string
		form url.Values
		hdr  map[string]string
	}{
		{"no token", url.Values{}, nil},
		{"wrong token", url.Values{"csrf": {csrf + "x"}}, nil},
		{"empty token", url.Values{"csrf": {""}}, nil},
		{"login form token", url.Values{"csrf": {e.loginForm("").Get("csrf")}}, nil},
		{"right token, foreign origin", url.Values{"csrf": {csrf}}, map[string]string{"Origin": "https://evil.example"}},
		{"right token, cross-site", url.Values{"csrf": {csrf}}, map[string]string{"Sec-Fetch-Site": "cross-site"}},
	}
	for _, action := range []string{"status", "confirm", "regen_token", "set_ports", "restart", "set_admin_password", "set_grafana_password", "publish_setup_link"} {
		for _, tt := range tests {
			t.Run(action+"/"+tt.name, func(t *testing.T) {
				if w := e.do("POST", Base+"/do/"+action, tt.form, cookie, tt.hdr); w.Code != http.StatusForbidden {
					t.Errorf("code = %d", w.Code)
				}
			})
		}
	}
	if w := e.do("POST", Base+"/logout", url.Values{}, cookie, nil); w.Code != 403 {
		t.Errorf("logout without csrf = %d", w.Code)
	}
	if n := len(e.requestFiles()); n != 0 {
		t.Errorf("%d request files written with a bad token", n)
	}
}

func TestActionsWriteRequests(t *testing.T) {
	const pw = "a-new-long-password-1"
	tests := []struct {
		name   string
		action string
		form   url.Values
		want   string // the request's args as JSON ("" = none)
	}{
		{"status", "status", url.Values{}, ""},
		{"confirm", "confirm", url.Values{}, ""},
		{"publish", "publish_setup_link", url.Values{}, ""},
		{"restart all", "restart", url.Values{"service": {""}}, ""},
		{"restart one", "restart", url.Values{"service": {"grafana"}}, `{"service":"grafana"}`},
		{"regen", "regen_token", url.Values{"confirm": {"yes"}}, ""},
		{"grafana password", "set_grafana_password", url.Values{"password": {pw}, "password2": {pw}, "confirm": {"yes"}}, `{"password":"` + pw + `"}`},
		{"admin password", "set_admin_password", url.Values{"current": {testPassword}, "password": {pw}, "password2": {pw}, "confirm": {"yes"}}, `{"password":"` + pw + `"}`},
		{"ports", "set_ports", url.Values{"https_port": {"8443"}, "bind_addr": {"127.0.0.1"}, "confirm": {"yes"}}, `{"https_port":8443,"bind_addr":"127.0.0.1"}`},
		{"hosts", "set_ports", url.Values{"host": {"pi.lan"}, "remote_host": {"pi.tail.ts.net"}, "confirm": {"yes"}}, `{"host":"pi.lan","remote_host":"pi.tail.ts.net"}`},
		{"clear remote", "set_ports", url.Values{"clear_remote": {"yes"}, "confirm": {"yes"}}, `{"remote_host":""}`},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			e := newEnv(t, hashFor(t, testPassword))
			cookie, csrf := e.login()
			tt.form.Set("csrf", csrf)
			w := e.do("POST", Base+"/do/"+tt.action, tt.form, cookie, nil)
			if w.Code != http.StatusSeeOther {
				t.Fatalf("code = %d\n%s", w.Code, w.Body.String())
			}
			files := e.requestFiles()
			if len(files) != 1 || strings.HasSuffix(files[0], ".tmp") {
				t.Fatalf("request files = %v", files)
			}
			req := e.readRequest(files[0])
			if req.Action != tt.action || !uuidRe.MatchString(req.ID) || filepath.Base(files[0]) != req.ID+".json" {
				t.Errorf("request = %+v (%s)", req, files[0])
			}
			if got := strings.TrimSpace(string(req.Args)); got != tt.want {
				t.Errorf("args = %s, want %s", got, tt.want)
			}
			if fi, _ := os.Stat(files[0]); fi.Mode().Perm() != 0o600 {
				t.Errorf("mode = %v", fi.Mode().Perm())
			}
			if w.Header().Get("Location") != Base+"/result/"+req.ID {
				t.Errorf("redirect = %s", w.Header().Get("Location"))
			}
			// The helper must accept what the page wrote.
			raw, _ := os.ReadFile(files[0])
			if _, err := agent.ParseRequest(raw); err != nil {
				t.Errorf("helper would reject the request: %v", err)
			}
		})
	}
}

func TestActionValidationFailures(t *testing.T) {
	const pw = "a-new-long-password-1"
	tests := []struct {
		name   string
		action string
		form   url.Values
		want   string
	}{
		{"unknown service", "restart", url.Values{"service": {"docker"}}, "Choose one"},
		{"regen unconfirmed", "regen_token", url.Values{}, "Tick the box"},
		{"short password", "set_grafana_password", url.Values{"password": {"short"}, "password2": {"short"}, "confirm": {"yes"}}, "at least 16"},
		{"bad char", "set_grafana_password", url.Values{"password": {"has-a-dollar-$-in-it-1"}, "password2": {"has-a-dollar-$-in-it-1"}, "confirm": {"yes"}}, "visible ASCII"},
		{"mismatch", "set_grafana_password", url.Values{"password": {pw}, "password2": {pw + "x"}, "confirm": {"yes"}}, "differ"},
		{"grafana unconfirmed", "set_grafana_password", url.Values{"password": {pw}, "password2": {pw}}, "Tick the box"},
		{"wrong current", "set_admin_password", url.Values{"current": {"wrong-wrong-wrong-1"}, "password": {pw}, "password2": {pw}, "confirm": {"yes"}}, "current admin password is wrong"},
		{"port text", "set_ports", url.Values{"https_port": {"abc"}, "confirm": {"yes"}}, "1 to 65535"},
		{"port range", "set_ports", url.Values{"http_port": {"70000"}, "confirm": {"yes"}}, "1 to 65535"},
		{"ports empty", "set_ports", url.Values{"confirm": {"yes"}}, "at least one"},
		{"ports unconfirmed", "set_ports", url.Values{"https_port": {"8443"}}, "Tick the box"},
		{"unknown action", "rm_rf", url.Values{}, "no such action"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			e := newEnv(t, hashFor(t, testPassword))
			cookie, csrf := e.login()
			tt.form.Set("csrf", csrf)
			w := e.do("POST", Base+"/do/"+tt.action, tt.form, cookie, nil)
			if w.Code != http.StatusBadRequest && w.Code != http.StatusNotFound {
				t.Fatalf("code = %d", w.Code)
			}
			body := w.Body.String()
			if !strings.Contains(body, tt.want) {
				t.Errorf("page lacks %q:\n%s", tt.want, body)
			}
			if strings.Contains(body, pw) {
				t.Error("the page echoed the password")
			}
			if n := len(e.requestFiles()); n != 0 {
				t.Errorf("%d request files written", n)
			}
		})
	}
}

func TestWrongCurrentPasswordCountsAsFailure(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	cookie, csrf := e.login()
	form := func() url.Values {
		return url.Values{"csrf": {csrf}, "current": {"wrong-wrong-wrong-1"}, "password": {"a-new-long-password-1"}, "password2": {"a-new-long-password-1"}, "confirm": {"yes"}}
	}
	for i := 0; i < loginFailMax; i++ {
		e.do("POST", Base+"/do/set_admin_password", form(), cookie, nil)
	}
	f := form()
	f.Set("current", testPassword)
	w := e.do("POST", Base+"/do/set_admin_password", f, cookie, nil)
	if w.Code != http.StatusBadRequest || !strings.Contains(w.Body.String(), "Too many") || len(e.requestFiles()) != 0 {
		t.Fatalf("code = %d\n%s", w.Code, w.Body.String())
	}
}

func TestSpoolNotWritable(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	cookie, csrf := e.login()
	if err := os.RemoveAll(filepath.Join(e.dir, "requests")); err != nil {
		t.Fatal(err)
	}
	w := e.do("POST", Base+"/do/status", url.Values{"csrf": {csrf}}, cookie, nil)
	if w.Code != http.StatusServiceUnavailable || !strings.Contains(w.Body.String(), "nothing was sent") {
		t.Fatalf("code = %d\n%s", w.Code, w.Body.String())
	}
}

const resultID = "5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70"

func TestResultPages(t *testing.T) {
	deadline := time.Date(2026, 12, 20, 12, 2, 0, 0, time.UTC).Format(time.RFC3339)
	tests := []struct {
		name    string
		res     *agent.Result
		wait    time.Duration // clock advance before viewing
		known   bool
		want    []string
		notWant []string
		code    int
	}{
		{name: "waiting", known: true, want: []string{`http-equiv="refresh"`, "Waiting for the helper"}, code: 200},
		{name: "no answer", known: true, wait: 6 * time.Minute, want: []string{"No answer from the helper", "systemctl --user status"}, notWant: []string{`http-equiv="refresh"`}, code: 200},
		{name: "unknown id", known: false, want: []string{"No answer from the helper"}, code: 200},
		{name: "ok", known: true, res: &agent.Result{Action: "restart", Status: "ok", Code: "ok", Message: "the stack was restarted"}, want: []string{"restart: ok", "the stack was restarted"}, code: 200},
		{name: "helper error", known: true, res: &agent.Result{Action: "restart", Status: "error", Code: "docker_failed", Message: "docker said no"}, want: []string{"docker_failed", "docker said no"}, code: 200},
		{name: "change pending", known: true, res: &agent.Result{Action: "set_ports", Status: "pending_confirm", Code: "ok", Message: "applied",
			Data: map[string]any{"deadline": deadline, "seconds": 120}}, want: []string{`data-left="120"`, "Keep the change", Base + "/do/confirm"}, code: 200},
		{name: "refused while pending", known: true, res: &agent.Result{Action: "set_ports", Status: "rejected", Code: "change_pending", Message: "a change is waiting"}, want: []string{"change_pending", "a change is waiting"}, code: 200},
		{name: "status", known: true, res: &agent.Result{Action: "status", Status: "ok", Code: "ok", Message: "2 containers", Data: map[string]any{
			"release":    map[string]any{"tag": "abc1234", "previous": "old1"},
			"containers": []map[string]any{{"service": "caddy", "state": "running", "health": "healthy", "status": "Up", "image": "caddy:2"}},
			"pending":    map[string]any{"action": "set_ports", "deadline": deadline}}}, want: []string{"caddy", "healthy", "abc1234", "waiting for confirmation"}, code: 200},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			e := newEnv(t, hashFor(t, testPassword))
			cookie, csrf := e.login()
			id := resultID
			if tt.known {
				w := e.do("POST", Base+"/do/status", url.Values{"csrf": {csrf}}, cookie, nil)
				id = strings.TrimPrefix(w.Header().Get("Location"), Base+"/result/")
			}
			if tt.res != nil {
				e.writeResult(id, *tt.res)
			}
			e.clock.Add(tt.wait)
			if tt.wait > time.Minute { // keep the session alive past the idle time
				cookie, csrf = e.login()
				_ = csrf
			}
			w := e.do("GET", Base+"/result/"+id, nil, cookie, nil)
			if w.Code != tt.code {
				t.Fatalf("code = %d", w.Code)
			}
			for _, s := range tt.want {
				if !strings.Contains(w.Body.String(), s) {
					t.Errorf("page lacks %q:\n%s", s, w.Body.String())
				}
			}
			for _, s := range tt.notWant {
				if strings.Contains(w.Body.String(), s) {
					t.Errorf("page has %q", s)
				}
			}
		})
	}
}

func TestResultPageRemainingSeconds(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	cookie, csrf := e.login()
	w := e.do("POST", Base+"/do/set_ports", url.Values{"csrf": {csrf}, "https_port": {"8443"}, "confirm": {"yes"}}, cookie, map[string]string{"Host": "192.168.1.50"})
	id := strings.TrimPrefix(w.Header().Get("Location"), Base+"/result/")
	e.writeResult(id, agent.Result{Action: "set_ports", Status: "pending_confirm", Code: "ok",
		Data: map[string]any{"deadline": e.clock.Now().Add(2 * time.Minute).Format(time.RFC3339), "seconds": 120}})
	e.clock.Add(50 * time.Second)
	body := e.do("GET", Base+"/result/"+id, nil, cookie, nil).Body.String()
	if !strings.Contains(body, `data-left="70"`) {
		t.Errorf("countdown not computed from the injected clock:\n%s", body)
	}
	if !strings.Contains(body, "https://admin.test:8443"+Base+"/") {
		t.Errorf("the new address is not shown:\n%s", body)
	}
}

func TestResultBadID(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	cookie, _ := e.login()
	for _, id := range []string{"x", "5C1D9F0E-7A43-4B0E-9D36-2F8B6A1C4E70", "5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70.json"} {
		if w := e.do("GET", Base+"/result/"+id, nil, cookie, nil); w.Code != http.StatusNotFound {
			t.Errorf("%q = %d", id, w.Code)
		}
	}
}

func TestResultUnreadable(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	cookie, _ := e.login()
	if err := os.WriteFile(filepath.Join(e.dir, "results", resultID+".json"), []byte("{not json"), 0o600); err != nil {
		t.Fatal(err)
	}
	if w := e.do("GET", Base+"/result/"+resultID, nil, cookie, nil); w.Code != http.StatusInternalServerError {
		t.Errorf("code = %d", w.Code)
	}
}

func TestNewTokenShownOnce(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	cookie, csrf := e.login()
	e.writeLink(agent.LinkFile{Version: 1, Host: "pi", Port: 443, Token: testToken, CA: "AB:CD", Link: "trackky://x?token=" + testToken})
	w := e.do("POST", Base+"/do/regen_token", url.Values{"csrf": {csrf}, "confirm": {"yes"}}, cookie, nil)
	id := strings.TrimPrefix(w.Header().Get("Location"), Base+"/result/")
	e.writeResult(id, agent.Result{Action: "regen_token", Status: "ok", Code: "ok", Message: "done"})
	first := e.do("GET", Base+"/result/"+id, nil, cookie, nil).Body.String()
	if !strings.Contains(first, testToken) || !strings.Contains(first, "shown once") {
		t.Fatalf("the new token was not shown:\n%s", first)
	}
	second := e.do("GET", Base+"/result/"+id, nil, cookie, nil).Body.String()
	if strings.Contains(second, testToken) || !strings.Contains(second, "already shown") {
		t.Errorf("the token was shown twice:\n%s", second)
	}
}

func TestNewTokenMissingLinkFile(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	cookie, csrf := e.login()
	w := e.do("POST", Base+"/do/regen_token", url.Values{"csrf": {csrf}, "confirm": {"yes"}}, cookie, nil)
	id := strings.TrimPrefix(w.Header().Get("Location"), Base+"/result/")
	e.writeResult(id, agent.Result{Action: "regen_token", Status: "ok", Code: "ok", Message: "done"})
	body := e.do("GET", Base+"/result/"+id, nil, cookie, nil).Body.String()
	if !strings.Contains(body, "Refresh setup link") {
		t.Errorf("no hint:\n%s", body)
	}
}

func TestQRPage(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	cookie, _ := e.login()
	if w := e.do("GET", Base+"/qr", nil, cookie, nil); w.Code != 200 || !strings.Contains(w.Body.String(), "has not published") || strings.Contains(w.Body.String(), "<svg") {
		t.Fatalf("without a link file: %d\n%s", w.Code, w.Body.String())
	}
	e.writeLink(agent.LinkFile{Version: 1, Host: "192.168.1.50", Remote: "pi.tail.ts.net", Port: 8443, Token: testToken, CA: "AB:CD:EF",
		Link: "https://192.168.1.50:8443/setup?token=" + testToken, GeneratedAt: "2026-12-20T12:00:00Z"})
	w := e.do("GET", Base+"/qr", nil, cookie, nil)
	body := w.Body.String()
	for _, want := range []string{"<svg", "AB:CD:EF", "192.168.1.50", "pi.tail.ts.net", "8443", testToken, "scan this code again"} {
		if !strings.Contains(body, want) {
			t.Errorf("QR page lacks %q", want)
		}
	}
	if err := os.WriteFile(filepath.Join(e.dir, "link", "setup-link.json"), []byte("garbage"), 0o600); err != nil {
		t.Fatal(err)
	}
	if w := e.do("GET", Base+"/qr", nil, cookie, nil); !strings.Contains(w.Body.String(), "could not be read") || strings.Contains(w.Body.String(), "garbage") {
		t.Errorf("unreadable link file:\n%s", w.Body.String())
	}
}

func TestSecurityHeaders(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	w := e.do("GET", Base+"/login", nil, "", nil)
	h := w.Header()
	csp := h.Get("Content-Security-Policy")
	for _, want := range []string{"default-src 'none'", "frame-ancestors 'none'", "form-action 'self'", "base-uri 'none'"} {
		if !strings.Contains(csp, want) {
			t.Errorf("CSP %q lacks %q", csp, want)
		}
	}
	if strings.Contains(csp, "http:") || strings.Contains(csp, "https:") || strings.Contains(csp, "unsafe") || strings.Contains(csp, "*") {
		t.Errorf("CSP allows external or unsafe sources: %s", csp)
	}
	nonce := regexp.MustCompile(`nonce="([^"]+)"`).FindStringSubmatch(w.Body.String())
	if nonce == nil || !strings.Contains(csp, "'nonce-"+nonce[1]+"'") {
		t.Errorf("style nonce does not match the CSP")
	}
	for k, v := range map[string]string{"X-Frame-Options": "DENY", "X-Content-Type-Options": "nosniff", "Referrer-Policy": "same-origin", "Cache-Control": "no-store"} {
		if h.Get(k) != v {
			t.Errorf("%s = %q", k, h.Get(k))
		}
	}
	if !uuidRe.MatchString(h.Get("X-Request-ID")) {
		t.Errorf("X-Request-ID = %q", h.Get("X-Request-ID"))
	}
	if strings.Contains(w.Body.String(), "http://") || strings.Contains(w.Body.String(), "https://") {
		t.Error("the page references an external URL")
	}
}

func TestSessionExpiryAndLogout(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	cookie, _ := e.login()
	// Activity slides the idle expiry.
	for i := 0; i < 3; i++ {
		e.clock.Add(10 * time.Minute)
		if w := e.do("GET", Base+"/", nil, cookie, nil); w.Code != 200 {
			t.Fatalf("active session expired after %d steps: %d", i, w.Code)
		}
	}
	// But not past the absolute limit (2 h from the login).
	for e.clock.Now().Before(time.Date(2026, 12, 20, 14, 5, 0, 0, time.UTC)) {
		e.clock.Add(10 * time.Minute)
		e.do("GET", Base+"/", nil, cookie, nil)
	}
	if w := e.do("GET", Base+"/", nil, cookie, nil); w.Code != http.StatusSeeOther {
		t.Errorf("session lived past the absolute limit: %d", w.Code)
	}
	// Idle expiry.
	cookie, _ = e.login()
	e.clock.Add(16 * time.Minute)
	if w := e.do("GET", Base+"/", nil, cookie, nil); w.Code != http.StatusSeeOther {
		t.Errorf("idle session still valid: %d", w.Code)
	}
	// Logout.
	cookie, csrf := e.login()
	w := e.do("POST", Base+"/logout", url.Values{"csrf": {csrf}}, cookie, nil)
	if w.Code != http.StatusSeeOther {
		t.Fatalf("logout = %d", w.Code)
	}
	if w := e.do("GET", Base+"/", nil, cookie, nil); w.Code != http.StatusSeeOther {
		t.Errorf("the session survived logout: %d", w.Code)
	}
}

func TestLogsContainNoSecrets(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	e.writeLink(agent.LinkFile{Version: 1, Host: "pi", Port: 443, Token: testToken, CA: "AB", Link: "trackky://x?token=" + testToken})
	e.tryLogin("a-wrong-password-123", "10.1.1.1")
	cookie, csrf := e.login()
	const pw = "a-new-long-password-1"
	e.do("POST", Base+"/do/set_grafana_password", url.Values{"csrf": {csrf}, "password": {pw}, "password2": {pw}, "confirm": {"yes"}}, cookie, nil)
	w := e.do("POST", Base+"/do/regen_token", url.Values{"csrf": {csrf}, "confirm": {"yes"}}, cookie, nil)
	id := strings.TrimPrefix(w.Header().Get("Location"), Base+"/result/")
	e.writeResult(id, agent.Result{Action: "regen_token", Status: "ok", Code: "ok", Message: "done"})
	e.do("GET", Base+"/result/"+id, nil, cookie, nil)
	e.do("GET", Base+"/qr", nil, cookie, nil)
	logs := e.logs.String()
	if logs == "" {
		t.Fatal("no log lines")
	}
	for _, secret := range []string{testPassword, "a-wrong-password-123", pw, testToken, e.hash, cookie, csrf} {
		if strings.Contains(logs, secret) {
			t.Errorf("a secret is in the logs")
		}
	}
	for _, line := range strings.Split(strings.TrimSpace(logs), "\n") {
		var m map[string]any
		if err := json.Unmarshal([]byte(line), &m); err != nil {
			t.Fatalf("log line is not JSON: %s", line)
		}
	}
	if !strings.Contains(logs, `"request_id"`) || !strings.Contains(logs, `"login failed"`) {
		t.Errorf("expected log fields missing:\n%s", logs)
	}
}

func TestClientIP(t *testing.T) {
	tests := []struct {
		xff, remote, want string
	}{
		{"192.168.1.5", "172.18.0.2:5555", "192.168.1.5"},
		{"1.1.1.1, 192.168.1.5", "172.18.0.2:5555", "192.168.1.5"},
		{"", "172.18.0.2:5555", "172.18.0.2"},
		{"not-an-ip", "172.18.0.2:5555", "172.18.0.2"},
		{"fe80::1", "172.18.0.2:5555", "fe80::1"},
	}
	for _, tt := range tests {
		r := httptest.NewRequest("GET", "/", nil)
		r.RemoteAddr = tt.remote
		if tt.xff != "" {
			r.Header.Set("X-Forwarded-For", tt.xff)
		}
		if got := clientIP(r); got != tt.want {
			t.Errorf("clientIP(%q) = %q, want %q", tt.xff, got, tt.want)
		}
	}
}

func TestQRSVG(t *testing.T) {
	svg, err := qrSVG("https://192.168.1.50:8443/setup?token=abc", "test code")
	if err != nil || !strings.HasPrefix(string(svg), "<svg") || !strings.Contains(string(svg), "<path") {
		t.Fatalf("svg = %.80s err = %v", svg, err)
	}
}

func TestNewRequiresClock(t *testing.T) {
	if _, err := New(Config{SpoolDir: t.TempDir()}); err == nil {
		t.Error("New without a clock succeeded")
	}
}

// browserOrigin is the Origin header a browser puts on a same-origin form POST from a page served
// with the given Referrer-Policy: Chrome and Firefox send "null" under no-referrer, else the origin.
func browserOrigin(policy string) string {
	if policy == "no-referrer" {
		return "null"
	}
	return "https://admin.test"
}

// TestBrowserFormPosts does what a browser does: it reads the page's own Referrer-Policy, sends
// the Origin that policy produces plus Sec-Fetch-Site: same-origin, on the login and on a form POST.
func TestBrowserFormPosts(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	page := e.do("GET", Base+"/login", nil, "", nil)
	origin := browserOrigin(page.Header().Get("Referrer-Policy"))
	hdr := map[string]string{"Origin": origin, "Sec-Fetch-Site": "same-origin"}

	f := url.Values{"csrf": {csrfOf(t, page)}, "password": {testPassword}}
	w := e.do("POST", Base+"/login", f, "", hdr)
	if w.Code != http.StatusSeeOther {
		t.Fatalf("browser login (Origin %q) = %d", origin, w.Code)
	}
	var cookie string
	for _, c := range w.Result().Cookies() {
		if c.Name == cookieName {
			cookie = c.Value
		}
	}
	csrf := csrfOf(t, e.do("GET", Base+"/", nil, cookie, nil))
	if w := e.do("POST", Base+"/do/status", url.Values{"csrf": {csrf}}, cookie, hdr); w.Code == http.StatusForbidden {
		t.Errorf("browser form POST (Origin %q) refused: %d", origin, w.Code)
	}
}

func TestOriginNullRefused(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	w := e.do("POST", Base+"/login", e.loginForm(""), "", map[string]string{"Origin": "null"})
	if w.Code != 403 {
		t.Errorf("Origin null = %d, want 403", w.Code)
	}
}

func TestPublicAssets(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	for _, tt := range []struct{ path, ctype string }{
		{"/icon.svg", "image/svg+xml"}, {"/icon-32.png", "image/png"}, {"/apple-touch-icon.png", "image/png"},
		{"/icon-192.png", "image/png"}, {"/icon-512.png", "image/png"},
		{"/manifest.webmanifest", "application/manifest+json"},
	} {
		for _, method := range []string{"GET", "HEAD"} {
			w := e.do(method, Base+tt.path, nil, "", nil)
			if w.Code != 200 || w.Header().Get("Content-Type") != tt.ctype {
				t.Errorf("%s %s = %d %q", method, tt.path, w.Code, w.Header().Get("Content-Type"))
			}
			if !strings.Contains(w.Header().Get("Cache-Control"), "max-age") ||
				w.Header().Get("X-Content-Type-Options") != "nosniff" || w.Header().Get("Content-Security-Policy") == "" {
				t.Errorf("%s %s headers: %v", method, tt.path, w.Header())
			}
			if method == "GET" && w.Body.Len() == 0 {
				t.Errorf("GET %s empty", tt.path)
			}
			if method == "HEAD" && w.Body.Len() != 0 {
				t.Errorf("HEAD %s has a body", tt.path)
			}
		}
		if w := e.do("POST", Base+tt.path, url.Values{}, "", nil); w.Code != http.StatusMethodNotAllowed {
			t.Errorf("POST %s = %d", tt.path, w.Code)
		}
	}
	if w := e.do("GET", Base+"/icon.svg", nil, "", nil); !strings.Contains(w.Body.String(), "<svg") {
		t.Error("icon.svg is not an svg")
	}
	if w := e.do("GET", Base+"/icon-512.png", nil, "", nil); !strings.HasPrefix(w.Body.String(), "\x89PNG") {
		t.Error("icon-512.png is not a PNG")
	}
}

func TestManifest(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	w := e.do("GET", Base+"/manifest.webmanifest", nil, "", nil)
	var m struct {
		Name      string `json:"name"`
		ShortName string `json:"short_name"`
		StartURL  string `json:"start_url"`
		Scope     string `json:"scope"`
		Display   string `json:"display"`
		Icons     []struct{ Src, Sizes, Type, Purpose string }
	}
	if err := json.Unmarshal(w.Body.Bytes(), &m); err != nil {
		t.Fatal(err)
	}
	if m.ShortName != "trackky admin" || m.StartURL != Base+"/" || m.Scope != Base+"/" || m.Display != "standalone" || len(m.Icons) != 2 {
		t.Errorf("manifest = %+v", m)
	}
	for _, ic := range m.Icons {
		if ic.Purpose != "any" {
			t.Errorf("icon %+v purpose", ic)
		}
		if r := e.do("GET", ic.Src, nil, "", nil); r.Code != 200 || r.Header().Get("Content-Type") != ic.Type {
			t.Errorf("icon %s = %d %q", ic.Src, r.Code, r.Header().Get("Content-Type"))
		}
	}
}

func TestPagesLinkIconsAndCSPAllowsManifest(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	w := e.do("GET", Base+"/login", nil, "", nil)
	body := w.Body.String()
	for _, want := range []string{
		`<link rel="icon" type="image/svg+xml" href="` + Base + `/icon.svg">`,
		`<link rel="icon" type="image/png" sizes="32x32" href="` + Base + `/icon-32.png">`,
		`<link rel="apple-touch-icon" href="` + Base + `/apple-touch-icon.png">`,
		`<link rel="manifest" href="` + Base + `/manifest.webmanifest">`,
	} {
		if !strings.Contains(body, want) {
			t.Errorf("login page lacks %s", want)
		}
	}
	csp := w.Header().Get("Content-Security-Policy")
	if !strings.Contains(csp, "manifest-src 'self'") || !strings.Contains(csp, "default-src 'none'") {
		t.Errorf("CSP = %s", csp)
	}
	cookie, _ := e.login()
	if d := e.do("GET", Base+"/", nil, cookie, nil).Body.String(); !strings.Contains(d, `rel="manifest"`) || !strings.Contains(d, `rel="apple-touch-icon"`) {
		t.Error("dashboard lacks the icon links")
	}
}

func TestLoginFormOffersPasswordSaving(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	body := e.do("GET", Base+"/login", nil, "", nil).Body.String()
	for _, want := range []string{
		`name="username" type="text" autocomplete="username"`,
		`name="password" type="password" autocomplete="current-password"`,
	} {
		if !strings.Contains(body, want) {
			t.Errorf("login page lacks %s", want)
		}
	}
	if strings.Contains(body, `autocomplete="off"`) {
		t.Error("login page still has autocomplete=off")
	}
}

func TestLoginIgnoresUsername(t *testing.T) {
	e := newEnv(t, hashFor(t, testPassword))
	for _, user := range []string{"admin", "someone-else"} {
		f := e.loginForm("")
		f.Set("username", user)
		if w := e.do("POST", Base+"/login", f, "", nil); w.Code != http.StatusSeeOther {
			t.Errorf("user %q, right password: %d", user, w.Code)
		}
		f = e.loginForm("")
		f.Set("username", user)
		f.Set("password", "wrong")
		if w := e.do("POST", Base+"/login", f, "", nil); w.Code != 401 {
			t.Errorf("user %q, wrong password: %d", user, w.Code)
		}
	}
}
