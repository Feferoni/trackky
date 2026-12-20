package adminweb

import (
	"crypto/hmac"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"io"
	"strconv"
	"strings"
	"sync"
	"time"
)

var b64 = base64.RawURLEncoding

func randToken(r io.Reader, n int) (string, error) {
	b := make([]byte, n)
	if _, err := io.ReadFull(r, b); err != nil {
		return "", err
	}
	return b64.EncodeToString(b), nil
}

func sha(s string) string {
	h := sha256.Sum256([]byte(s))
	return hex.EncodeToString(h[:])
}

func constEq(a, b string) bool { return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1 }

type session struct {
	csrf    string
	created time.Time
	expires time.Time // idle expiry, slides
}

// sessions are in memory: a restart of the page (also after an admin password change) logs everyone out.
type sessions struct {
	mu   sync.Mutex
	m    map[string]*session // by sha256 of the cookie value
	idle time.Duration
	max  time.Duration
}

const maxSessions = 20

func newSessions(idle, max time.Duration) *sessions {
	return &sessions{m: map[string]*session{}, idle: idle, max: max}
}

// create stores a session and returns the cookie value and the session.
func (s *sessions) create(now time.Time, rnd io.Reader) (string, *session, error) {
	tok, err := randToken(rnd, 32)
	if err != nil {
		return "", nil, err
	}
	csrf, err := randToken(rnd, 32)
	if err != nil {
		return "", nil, err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.pruneLocked(now)
	for len(s.m) >= maxSessions { // drop the oldest
		var oldest string
		for k, v := range s.m {
			if oldest == "" || v.created.Before(s.m[oldest].created) {
				oldest = k
			}
		}
		delete(s.m, oldest)
	}
	se := &session{csrf: csrf, created: now, expires: now.Add(s.idle)}
	s.m[sha(tok)] = se
	return tok, se, nil
}

// get returns the live session of a cookie value and slides its idle expiry.
func (s *sessions) get(tok string, now time.Time) *session {
	if tok == "" {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	k := sha(tok)
	se := s.m[k]
	if se == nil {
		return nil
	}
	if !now.Before(se.expires) || !now.Before(se.created.Add(s.max)) {
		delete(s.m, k)
		return nil
	}
	se.expires = now.Add(s.idle)
	if limit := se.created.Add(s.max); se.expires.After(limit) {
		se.expires = limit
	}
	cp := *se
	return &cp
}

func (s *sessions) destroy(tok string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	delete(s.m, sha(tok))
}

func (s *sessions) pruneLocked(now time.Time) {
	for k, v := range s.m {
		if !now.Before(v.expires) || !now.Before(v.created.Add(s.max)) {
			delete(s.m, k)
		}
	}
}

// limiter counts failed logins per client IP in a sliding window.
type limiter struct {
	mu     sync.Mutex
	max    int
	window time.Duration
	fails  map[string][]time.Time
}

func newLimiter(max int, window time.Duration) *limiter {
	return &limiter{max: max, window: window, fails: map[string][]time.Time{}}
}

func (l *limiter) prune(ip string, now time.Time) []time.Time {
	keep := l.fails[ip][:0:0]
	for _, t := range l.fails[ip] {
		if now.Sub(t) < l.window {
			keep = append(keep, t)
		}
	}
	if len(keep) == 0 {
		delete(l.fails, ip)
	} else {
		l.fails[ip] = keep
	}
	return keep
}

// allowed reports whether ip may try a password now.
func (l *limiter) allowed(ip string, now time.Time) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	return len(l.prune(ip, now)) < l.max
}

func (l *limiter) fail(ip string, now time.Time) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if len(l.fails) > 10000 { // Caddy is the only client, so this is a runaway: start over
		l.fails = map[string][]time.Time{}
	}
	l.fails[ip] = append(l.prune(ip, now), now)
}

func (l *limiter) reset(ip string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	delete(l.fails, ip)
}

// formTokens are the signed CSRF tokens of the login form (there is no session yet): ts.nonce.mac.
type formTokens struct {
	key []byte
	ttl time.Duration
}

func (f formTokens) mac(msg string) string {
	h := hmac.New(sha256.New, f.key)
	h.Write([]byte(msg))
	return b64.EncodeToString(h.Sum(nil))
}

func (f formTokens) issue(now time.Time, rnd io.Reader) (string, error) {
	nonce, err := randToken(rnd, 16)
	if err != nil {
		return "", err
	}
	msg := strconv.FormatInt(now.Unix(), 10) + "." + nonce
	return msg + "." + f.mac(msg), nil
}

func (f formTokens) valid(tok string, now time.Time) bool {
	parts := strings.Split(tok, ".")
	if len(parts) != 3 {
		return false
	}
	ts, err := strconv.ParseInt(parts[0], 10, 64)
	if err != nil {
		return false
	}
	age := now.Sub(time.Unix(ts, 0))
	if age < -time.Minute || age > f.ttl {
		return false
	}
	return constEq(parts[2], f.mac(parts[0]+"."+parts[1]))
}
