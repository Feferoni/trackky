package api

import (
	"sync"
	"time"

	"github.com/feferoni/trackky/server/internal/clock"
)

// failureLimiter blocks an IP for the rest of a fixed window once it has caused max
// authentication failures within that window.
type failureLimiter struct {
	clk    clock.Clock
	max    int
	window time.Duration

	mu      sync.Mutex
	entries map[string]*failEntry
}

type failEntry struct {
	start time.Time
	count int
}

const maxTrackedIPs = 10000

func newFailureLimiter(clk clock.Clock, max int, window time.Duration) *failureLimiter {
	return &failureLimiter{clk: clk, max: max, window: window, entries: map[string]*failEntry{}}
}

// blocked reports whether ip is currently blocked and, if so, for how long.
func (l *failureLimiter) blocked(ip string) (bool, time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	e, ok := l.entries[ip]
	if !ok {
		return false, 0
	}
	now := l.clk.Now()
	if !now.Before(e.start.Add(l.window)) {
		delete(l.entries, ip)
		return false, 0
	}
	if e.count >= l.max {
		return true, e.start.Add(l.window).Sub(now)
	}
	return false, 0
}

// fail records one authentication failure for ip.
func (l *failureLimiter) fail(ip string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.clk.Now()
	if len(l.entries) >= maxTrackedIPs {
		for k, e := range l.entries {
			if !now.Before(e.start.Add(l.window)) {
				delete(l.entries, k)
			}
		}
		if len(l.entries) >= maxTrackedIPs {
			return // table full of live entries: refuse to grow (attacker cannot exhaust memory)
		}
	}
	e, ok := l.entries[ip]
	if !ok || !now.Before(e.start.Add(l.window)) {
		l.entries[ip] = &failEntry{start: now, count: 1}
		return
	}
	e.count++
}

// authLogInterval is the minimum spacing of sync_log rows per IP and error code for
// failed authentication attempts.
const authLogInterval = 10 * time.Second

// authLogGuard limits how often failed-auth attempts are written to sync_log, so
// unauthenticated traffic cannot grow the database quickly.
type authLogGuard struct {
	clk      clock.Clock
	interval time.Duration

	mu   sync.Mutex
	last map[string]time.Time
}

func newAuthLogGuard(clk clock.Clock, interval time.Duration) *authLogGuard {
	return &authLogGuard{clk: clk, interval: interval, last: map[string]time.Time{}}
}

// allow reports whether a row for (ip, code) may be written now, and if so records it.
func (g *authLogGuard) allow(ip, code string) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	now := g.clk.Now()
	key := code + "|" + ip
	if t, ok := g.last[key]; ok && now.Sub(t) < g.interval {
		return false
	}
	if len(g.last) >= maxTrackedIPs {
		for k, t := range g.last {
			if now.Sub(t) >= g.interval {
				delete(g.last, k)
			}
		}
		if len(g.last) >= maxTrackedIPs {
			return false // table full of live entries: skip the row rather than grow
		}
	}
	g.last[key] = now
	return true
}
