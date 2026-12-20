// Package adminweb is the Pi admin page: a small server-rendered web page that runs in its own
// hardened container behind Caddy. It never acts itself. It writes request files into the spool
// directory, shows the results the admin helper (package agent) writes, and renders the phone
// setup QR code from the setup-link file the helper publishes. It has no Docker access and does
// not see .env.
//
// Everything lives under Base ("/trackky-admin"); "/admin" redirects there (Grafana's own server
// admin pages use /admin/..., so Caddy does not send that prefix to this page).
package adminweb

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"html/template"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"trackky/tools/trk/internal/agent"
)

// Base is the path prefix of every page.
const Base = "/trackky-admin"

const (
	cookieName    = "trackky_admin"
	loginFailMax  = 5
	loginFailWin  = time.Minute
	maxBody       = 64 << 10
	formTokenLife = 15 * time.Minute
)

// Clock is the page's source of time.
type Clock interface{ Now() time.Time }

// Config is everything the page needs.
type Config struct {
	SpoolDir     string // contains requests/ (read-write), results/ and link/ (read-only)
	PasswordHash string // ADMIN_PASSWORD_HASH; empty refuses every login
	Clock        Clock
	Rand         io.Reader // crypto/rand when nil
	Log          *slog.Logger
	SessionIdle  time.Duration // default 15 minutes
	SessionMax   time.Duration // default 2 hours
	ResultWait   time.Duration // how long a page waits for the helper; default 5 minutes
}

// Server is the http.Handler of the page.
type Server struct {
	cfg      Config
	spool    spool
	sess     *sessions
	lim      *limiter
	tokens   formTokens
	mux      *http.ServeMux
	tmpl     *template.Template
	mu       sync.Mutex
	pending  map[string]pendingReq // request id -> what was asked (memory only)
	revealed map[string]bool       // request ids whose new token was shown
}

type pendingReq struct {
	at     time.Time
	action string
	newURL string
}

// New builds the server.
func New(cfg Config) (*Server, error) {
	if cfg.Clock == nil {
		return nil, errors.New("adminweb: a clock is required")
	}
	if cfg.Rand == nil {
		cfg.Rand = rand.Reader
	}
	if cfg.Log == nil {
		cfg.Log = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	if cfg.SessionIdle <= 0 {
		cfg.SessionIdle = 15 * time.Minute
	}
	if cfg.SessionMax <= 0 {
		cfg.SessionMax = 2 * time.Hour
	}
	if cfg.ResultWait <= 0 {
		cfg.ResultWait = 5 * time.Minute
	}
	key := make([]byte, 32)
	if _, err := io.ReadFull(cfg.Rand, key); err != nil {
		return nil, err
	}
	t, err := template.New("page").Parse(pageHTML)
	if err != nil {
		return nil, err
	}
	s := &Server{
		cfg: cfg, spool: spool{dir: cfg.SpoolDir},
		sess:     newSessions(cfg.SessionIdle, cfg.SessionMax),
		lim:      newLimiter(loginFailMax, loginFailWin),
		tokens:   formTokens{key: key, ttl: formTokenLife},
		tmpl:     t,
		pending:  map[string]pendingReq{},
		revealed: map[string]bool{},
	}
	s.routes()
	return s, nil
}

func (s *Server) now() time.Time { return s.cfg.Clock.Now() }

func (s *Server) routes() {
	m := http.NewServeMux()
	m.HandleFunc("GET /admin", func(w http.ResponseWriter, r *http.Request) { http.Redirect(w, r, Base+"/", http.StatusFound) })
	m.HandleFunc("GET "+Base, func(w http.ResponseWriter, r *http.Request) { http.Redirect(w, r, Base+"/", http.StatusFound) })
	m.HandleFunc("GET "+Base+"/healthz", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		_, _ = io.WriteString(w, "ok\n")
	})
	s.registerAssets(m)
	m.HandleFunc("GET "+Base+"/certificate", s.certificatePage) // public: the CA certificate is not secret
	m.HandleFunc("GET "+Base+"/login", s.loginPage)
	m.HandleFunc("POST "+Base+"/login", s.loginPost)
	m.HandleFunc("GET "+Base+"/{$}", s.auth(s.dashboard))
	m.HandleFunc("POST "+Base+"/logout", s.auth(s.logout))
	m.HandleFunc("GET "+Base+"/qr", s.auth(s.qrPage))
	m.HandleFunc("GET "+Base+"/form/{action}", s.auth(s.formPage))
	m.HandleFunc("POST "+Base+"/do/{action}", s.auth(s.doAction))
	m.HandleFunc("GET "+Base+"/result/{id}", s.auth(s.resultPage))
	s.mux = m
}

// ServeHTTP adds the security headers, a request id and one JSON log line per request.
func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	start := s.now()
	rid, err := newUUID(s.cfg.Rand)
	if err != nil {
		http.Error(w, "internal error", http.StatusInternalServerError)
		return
	}
	nonce, err := randToken(s.cfg.Rand, 16)
	if err != nil {
		http.Error(w, "internal error", http.StatusInternalServerError)
		return
	}
	h := w.Header()
	h.Set("X-Request-ID", rid)
	h.Set("Content-Security-Policy", "default-src 'none'; style-src 'nonce-"+nonce+"'; script-src 'nonce-"+nonce+
		"'; img-src 'self'; manifest-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
	h.Set("X-Frame-Options", "DENY")
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Referrer-Policy", "same-origin")
	h.Set("Cache-Control", "no-store")
	h.Set("Cross-Origin-Opener-Policy", "same-origin")
	h.Set("Cross-Origin-Resource-Policy", "same-origin")
	h.Set("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
	r.Body = http.MaxBytesReader(w, r.Body, maxBody)
	r = r.WithContext(context.WithValue(r.Context(), ctxKey{}, reqInfo{id: rid, nonce: nonce}))
	rec := &statusRecorder{ResponseWriter: w, code: http.StatusOK}
	defer func() {
		if p := recover(); p != nil {
			s.cfg.Log.Error("panic in handler", "request_id", rid)
			if !rec.wrote {
				http.Error(rec, "internal error", http.StatusInternalServerError)
			}
			rec.code = http.StatusInternalServerError
		}
		s.cfg.Log.Info("request", "request_id", rid, "method", r.Method, "path", r.URL.Path, "status", rec.code,
			"duration_ms", s.now().Sub(start).Milliseconds(), "client", clientIP(r))
	}()
	s.mux.ServeHTTP(rec, r)
}

type ctxKey struct{}
type reqInfo struct{ id, nonce string }

func info(r *http.Request) reqInfo { v, _ := r.Context().Value(ctxKey{}).(reqInfo); return v }

type statusRecorder struct {
	http.ResponseWriter
	code  int
	wrote bool
}

func (r *statusRecorder) WriteHeader(c int) {
	if !r.wrote {
		r.code, r.wrote = c, true
	}
	r.ResponseWriter.WriteHeader(c)
}

func (r *statusRecorder) Write(b []byte) (int, error) {
	r.wrote = true
	return r.ResponseWriter.Write(b)
}

// clientIP is the address Caddy put last in X-Forwarded-For (Caddy is the only client); without
// the header (health checks) it is the connection's peer.
func clientIP(r *http.Request) string {
	if xff := r.Header.Get("X-Forwarded-For"); xff != "" {
		parts := strings.Split(xff, ",")
		if ip := net.ParseIP(strings.TrimSpace(parts[len(parts)-1])); ip != nil {
			return ip.String()
		}
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

// ---- views

type statusView struct {
	Release struct {
		Tag      string `json:"tag"`
		Previous string `json:"previous"`
	} `json:"release"`
	Containers []struct {
		Service string `json:"service"`
		State   string `json:"state"`
		Health  string `json:"health"`
		Status  string `json:"status"`
		Image   string `json:"image"`
	} `json:"containers"`
	Pending *struct {
		Action   string `json:"action"`
		Deadline string `json:"deadline"`
	} `json:"pending"`
}

type view struct {
	Nonce, CSRF, Base, Page, Title string
	Error, Notice                  string
	NoHash                         bool
	LoginToken                     string
	Link                           *agent.LinkFile
	LinkErr                        string
	QR                             template.HTML
	Action                         string
	Services                       []string
	Res                            *agent.Result
	ResultID                       string
	Waiting, Stale                 bool
	Status                         *statusView
	Remaining                      int
	NewURL                         string
	NewToken                       string
	TokenGone                      bool
	Form                           map[string]string
	Cert                           *certView
}

func (s *Server) render(w http.ResponseWriter, r *http.Request, code int, v view) {
	v.Nonce, v.Base = info(r).nonce, Base
	var buf bytes.Buffer
	if err := s.tmpl.Execute(&buf, v); err != nil {
		s.cfg.Log.Error("render failed", "request_id", info(r).id, "page", v.Page, "error", err.Error())
		http.Error(w, "internal error", http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.WriteHeader(code)
	_, _ = w.Write(buf.Bytes())
}

// ---- login

func (s *Server) loginView(r *http.Request) (view, error) {
	tok, err := s.tokens.issue(s.now(), s.cfg.Rand)
	return view{Page: "login", Title: "Sign in", LoginToken: tok, NoHash: s.cfg.PasswordHash == ""}, err
}

func (s *Server) loginPage(w http.ResponseWriter, r *http.Request) {
	v, err := s.loginView(r)
	if err != nil {
		http.Error(w, "internal error", http.StatusInternalServerError)
		return
	}
	s.render(w, r, http.StatusOK, v)
}

func (s *Server) loginFail(w http.ResponseWriter, r *http.Request, code int, msg string) {
	v, err := s.loginView(r)
	if err != nil {
		http.Error(w, "internal error", http.StatusInternalServerError)
		return
	}
	v.Error = msg
	if code == http.StatusTooManyRequests {
		w.Header().Set("Retry-After", strconv.Itoa(int(loginFailWin.Seconds())))
	}
	s.render(w, r, code, v)
}

func (s *Server) loginPost(w http.ResponseWriter, r *http.Request) {
	ip := clientIP(r)
	if !sameOrigin(r) {
		s.loginFail(w, r, http.StatusForbidden, "The request did not come from this page.")
		return
	}
	if err := r.ParseForm(); err != nil {
		s.loginFail(w, r, http.StatusBadRequest, "The form could not be read.")
		return
	}
	if !s.tokens.valid(r.PostForm.Get("csrf"), s.now()) {
		s.cfg.Log.Warn("login rejected", "request_id", info(r).id, "client", ip, "reason", "csrf")
		s.loginFail(w, r, http.StatusForbidden, "The form expired or is invalid. Try again.")
		return
	}
	if s.cfg.PasswordHash == "" {
		s.cfg.Log.Warn("login refused: no admin password is set", "request_id", info(r).id)
		s.loginFail(w, r, http.StatusForbidden, "")
		return
	}
	if !s.lim.allowed(ip, s.now()) {
		s.cfg.Log.Warn("login rate limited", "request_id", info(r).id, "client", ip)
		s.loginFail(w, r, http.StatusTooManyRequests, "Too many failed attempts. Wait a minute and try again.")
		return
	}
	good, err := s.checkPassword(r.PostForm.Get("password"))
	if err != nil {
		s.cfg.Log.Error("admin password hash is unusable", "request_id", info(r).id)
		s.loginFail(w, r, http.StatusServiceUnavailable, "Login is unavailable: the stored admin password hash is not usable. Set a new one over ssh (see the setup docs).")
		return
	}
	if !good {
		s.lim.fail(ip, s.now())
		s.cfg.Log.Warn("login failed", "request_id", info(r).id, "client", ip)
		s.loginFail(w, r, http.StatusUnauthorized, "Wrong password.")
		return
	}
	s.lim.reset(ip)
	tok, _, err := s.sess.create(s.now(), s.cfg.Rand)
	if err != nil {
		http.Error(w, "internal error", http.StatusInternalServerError)
		return
	}
	http.SetCookie(w, s.cookie(tok, int(s.cfg.SessionIdle.Seconds())))
	s.cfg.Log.Info("login", "request_id", info(r).id, "client", ip)
	http.Redirect(w, r, Base+"/", http.StatusSeeOther)
}

func (s *Server) checkPassword(pw string) (bool, error) {
	if len(pw) > 1024 {
		pw = pw[:1024]
	}
	return agent.VerifyPassword(s.cfg.PasswordHash, pw)
}

func (s *Server) cookie(value string, maxAge int) *http.Cookie {
	return &http.Cookie{Name: cookieName, Value: value, Path: Base, MaxAge: maxAge, HttpOnly: true, Secure: true, SameSite: http.SameSiteStrictMode}
}

// sameOrigin rejects a cross-site POST: Sec-Fetch-Site and Origin, when the browser sends them,
// must say this site. (The CSRF token is the real check; this is a second layer.)
func sameOrigin(r *http.Request) bool {
	if v := r.Header.Get("Sec-Fetch-Site"); v != "" && v != "same-origin" && v != "none" {
		return false
	}
	if o := r.Header.Get("Origin"); o != "" {
		u, err := url.Parse(o)
		if err != nil || !strings.EqualFold(u.Host, r.Host) {
			return false
		}
	}
	return true
}

// ---- authenticated pages

type authed func(w http.ResponseWriter, r *http.Request, se *session)

// auth requires a live session; a POST also needs the session's CSRF token.
func (s *Server) auth(next authed) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		var se *session
		if c, err := r.Cookie(cookieName); err == nil {
			se = s.sess.get(c.Value, s.now())
		}
		if se == nil {
			http.Redirect(w, r, Base+"/login", http.StatusSeeOther)
			return
		}
		if r.Method == http.MethodPost {
			if !sameOrigin(r) || r.ParseForm() != nil || !constEq(r.PostForm.Get("csrf"), se.csrf) {
				s.cfg.Log.Warn("post rejected", "request_id", info(r).id, "path", r.URL.Path, "reason", "csrf")
				s.render(w, r, http.StatusForbidden, view{Page: "error", Title: "Request rejected", CSRF: se.csrf,
					Error: "The security token of the form is missing or wrong. Go back to the page and try again."})
				return
			}
		}
		next(w, r, se)
	}
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request, se *session) {
	if c, err := r.Cookie(cookieName); err == nil {
		s.sess.destroy(c.Value)
	}
	http.SetCookie(w, s.cookie("", -1))
	http.Redirect(w, r, Base+"/login", http.StatusSeeOther)
}

func (s *Server) dashboard(w http.ResponseWriter, r *http.Request, se *session) {
	s.render(w, r, http.StatusOK, view{Page: "dashboard", Title: "Admin", CSRF: se.csrf, Services: agent.Services})
}

func (s *Server) qrPage(w http.ResponseWriter, r *http.Request, se *session) {
	v := view{Page: "qr", Title: "Phone setup", CSRF: se.csrf}
	l, err := s.spool.link()
	switch {
	case err != nil:
		s.cfg.Log.Error("setup link unreadable", "request_id", info(r).id)
		v.LinkErr = "The setup link file could not be read."
	case l == nil || l.Link == "":
		v.LinkErr = "The helper has not published the setup link yet."
	default:
		svg, qerr := qrSVG(l.Link, "QR code for the phone setup link")
		if qerr != nil {
			v.LinkErr = "The QR code could not be drawn."
		} else {
			v.Link, v.QR = l, svg
		}
	}
	s.render(w, r, http.StatusOK, v)
}

func (s *Server) formPage(w http.ResponseWriter, r *http.Request, se *session) {
	action := r.PathValue("action")
	switch action {
	case agent.ActRegenToken, agent.ActGrafanaPass, agent.ActAdminPass, agent.ActSetPorts, agent.ActRestart:
	default:
		s.render(w, r, http.StatusNotFound, view{Page: "error", Title: "Not found", CSRF: se.csrf, Error: "There is no such form."})
		return
	}
	v := view{Page: "form", Title: "Change", CSRF: se.csrf, Action: action, Services: agent.Services, Form: map[string]string{}}
	if action == agent.ActSetPorts {
		if l, err := s.spool.link(); err == nil && l != nil {
			v.Form["host"], v.Form["remote_host"], v.Form["https_port"] = l.Host, l.Remote, strconv.Itoa(l.Port)
		}
	}
	s.render(w, r, http.StatusOK, v)
}

// ---- actions

func (s *Server) formError(w http.ResponseWriter, r *http.Request, se *session, action, msg string) {
	f := map[string]string{}
	for _, k := range []string{"host", "remote_host", "https_port", "http_port", "bind_addr", "service"} { // never passwords
		f[k] = r.PostForm.Get(k)
	}
	s.render(w, r, http.StatusBadRequest, view{Page: "form", Title: "Change", CSRF: se.csrf, Action: action, Services: agent.Services, Form: f, Error: msg})
}

func (s *Server) doAction(w http.ResponseWriter, r *http.Request, se *session) {
	action := r.PathValue("action")
	var args any
	var newURL string
	switch action {
	case agent.ActStatus, agent.ActConfirm, agent.ActPublishLink:
	case agent.ActRestart:
		svc := r.PostForm.Get("service")
		if svc != "" && !contains(agent.Services, svc) {
			s.formError(w, r, se, action, "Choose one of the listed services.")
			return
		}
		if svc != "" {
			args = agent.RestartArgs{Service: svc}
		}
	case agent.ActRegenToken:
		if r.PostForm.Get("confirm") != "yes" {
			s.formError(w, r, se, action, "Tick the box to confirm.")
			return
		}
	case agent.ActGrafanaPass, agent.ActAdminPass:
		pw := r.PostForm.Get("password")
		switch {
		case r.PostForm.Get("confirm") != "yes":
			s.formError(w, r, se, action, "Tick the box to confirm.")
			return
		case pw != r.PostForm.Get("password2"):
			s.formError(w, r, se, action, "The two passwords differ.")
			return
		}
		if err := agent.ValidPassword(pw); err != nil {
			s.formError(w, r, se, action, err.Error())
			return
		}
		if action == agent.ActAdminPass {
			if !s.lim.allowed(clientIP(r), s.now()) {
				s.formError(w, r, se, action, "Too many failed attempts. Wait a minute and try again.")
				return
			}
			if good, err := s.checkPassword(r.PostForm.Get("current")); err != nil || !good {
				s.lim.fail(clientIP(r), s.now())
				s.formError(w, r, se, action, "The current admin password is wrong.")
				return
			}
		}
		args = agent.PasswordArgs{Password: pw}
	case agent.ActSetPorts:
		a, msg := portsArgs(r)
		if msg != "" {
			s.formError(w, r, se, action, msg)
			return
		}
		args = a
		newURL = newAddress(r, a)
	default:
		s.render(w, r, http.StatusNotFound, view{Page: "error", Title: "Not found", CSRF: se.csrf, Error: "There is no such action."})
		return
	}
	id, err := newUUID(s.cfg.Rand)
	if err == nil {
		err = s.spool.submit(id, action, args)
	}
	if err != nil {
		s.cfg.Log.Error("cannot write the request", "request_id", info(r).id, "action", action, "error", err.Error())
		s.render(w, r, http.StatusServiceUnavailable, view{Page: "error", Title: "Not sent", CSRF: se.csrf,
			Error: "The request could not be written to the spool, so nothing was sent to the helper."})
		return
	}
	s.mu.Lock()
	if len(s.pending) > 200 {
		s.pending = map[string]pendingReq{}
	}
	s.pending[id] = pendingReq{at: s.now(), action: action, newURL: newURL}
	s.mu.Unlock()
	s.cfg.Log.Info("request sent to the helper", "request_id", info(r).id, "helper_request_id", id, "action", action)
	http.Redirect(w, r, Base+"/result/"+id, http.StatusSeeOther)
}

func portsArgs(r *http.Request) (agent.PortsArgs, string) {
	var a agent.PortsArgs
	for _, p := range []struct {
		field string
		dst   **int
	}{{"https_port", &a.HTTPSPort}, {"http_port", &a.HTTPPort}} {
		if v := strings.TrimSpace(r.PostForm.Get(p.field)); v != "" {
			n, err := strconv.Atoi(v)
			if err != nil || n < 1 || n > 65535 {
				return a, "Ports are numbers from 1 to 65535."
			}
			*p.dst = &n
		}
	}
	for _, p := range []struct {
		field string
		dst   **string
	}{{"bind_addr", &a.BindAddr}, {"host", &a.Host}, {"remote_host", &a.RemoteHost}} {
		if v := strings.TrimSpace(r.PostForm.Get(p.field)); v != "" {
			*p.dst = &v
		}
	}
	if r.PostForm.Get("clear_remote") == "yes" && a.RemoteHost == nil {
		empty := ""
		a.RemoteHost = &empty
	}
	if a.HTTPSPort == nil && a.HTTPPort == nil && a.BindAddr == nil && a.Host == nil && a.RemoteHost == nil {
		return a, "Fill in at least one field."
	}
	if r.PostForm.Get("confirm") != "yes" {
		return a, "Tick the box to confirm."
	}
	return a, ""
}

// newAddress is where the page will be after a port or host change, for the "open this" hint.
func newAddress(r *http.Request, a agent.PortsArgs) string {
	host, port, err := net.SplitHostPort(r.Host)
	if err != nil {
		host, port = r.Host, "443"
	}
	if a.Host != nil {
		host = *a.Host
	}
	if a.HTTPSPort != nil {
		port = strconv.Itoa(*a.HTTPSPort)
	}
	if strings.Contains(host, ":") {
		host = "[" + host + "]"
	}
	if port == "443" {
		return "https://" + host + Base + "/"
	}
	return "https://" + host + ":" + port + Base + "/"
}

func contains(l []string, s string) bool {
	for _, x := range l {
		if x == s {
			return true
		}
	}
	return false
}

// ---- results

func (s *Server) resultPage(w http.ResponseWriter, r *http.Request, se *session) {
	id := r.PathValue("id")
	if !uuidRe.MatchString(id) {
		s.render(w, r, http.StatusNotFound, view{Page: "error", Title: "Not found", CSRF: se.csrf, Error: "There is no such result."})
		return
	}
	v := view{Page: "result", Title: "Result", CSRF: se.csrf, ResultID: id}
	res, err := s.spool.result(id)
	if err != nil {
		s.cfg.Log.Error("result unreadable", "request_id", info(r).id, "helper_request_id", id)
		v.Error = "The helper's result could not be read."
		s.render(w, r, http.StatusInternalServerError, v)
		return
	}
	s.mu.Lock()
	p, known := s.pending[id]
	s.mu.Unlock()
	if res == nil {
		v.Waiting = true
		if !known || s.now().Sub(p.at) > s.cfg.ResultWait {
			v.Waiting, v.Stale = false, true
		}
		s.render(w, r, http.StatusOK, v)
		return
	}
	v.Res, v.NewURL = res, p.newURL
	if raw, err := json.Marshal(res.Data); err == nil && res.Data != nil {
		var sv statusView
		if json.Unmarshal(raw, &sv) == nil && (len(sv.Containers) > 0 || sv.Release.Tag != "") {
			v.Status = &sv
		}
		var pc struct {
			Deadline string `json:"deadline"`
		}
		if res.Status == agent.StatusPendingChange && json.Unmarshal(raw, &pc) == nil {
			if d, err := time.Parse(time.RFC3339, pc.Deadline); err == nil {
				v.Remaining = max(0, int(d.Sub(s.now()).Seconds()))
			}
		}
	}
	if res.Action == agent.ActRegenToken && res.Status == agent.StatusOK {
		s.revealToken(&v, id)
	}
	s.render(w, r, http.StatusOK, v)
}

// revealToken shows the new API token on the first view of a regen_token result only.
func (s *Server) revealToken(v *view, id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.revealed[id] {
		v.TokenGone = true
		return
	}
	l, err := s.spool.link()
	if err != nil || l == nil || l.Token == "" {
		v.Error = "The new token is not in the setup link file yet. Press \"Refresh setup link\" on the dashboard, then open the phone setup page."
		return
	}
	if len(s.revealed) > 200 {
		s.revealed = map[string]bool{}
	}
	s.revealed[id] = true
	v.NewToken = l.Token
}
