package api

import (
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"log/slog"
	"net"
	"net/http"
	"runtime/debug"
	"strconv"
	"strings"
	"time"

	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/model"
	"github.com/feferoni/trackky/server/internal/store"
)

// Options configures the HTTP handler.
type Options struct {
	Token      string
	Version    string
	Commit     string
	TrustProxy bool
	// MaxBodyBytes caps request bodies (default 1 MiB).
	MaxBodyBytes int64
	// AuthFailureLimit failures within AuthFailureWindow block an IP (defaults 5 / 1 minute).
	AuthFailureLimit  int
	AuthFailureWindow time.Duration
}

// Server is the HTTP API.
type Server struct {
	opts      Options
	tokenHash [sha256.Size]byte
	store     *store.Store
	log       *slog.Logger
	clock     clock.Clock
	limiter   *failureLimiter
	authLog   *authLogGuard
}

// New builds the full handler (routing plus middleware).
func New(opts Options, st *store.Store, log *slog.Logger, clk clock.Clock) http.Handler {
	if opts.MaxBodyBytes <= 0 {
		opts.MaxBodyBytes = 1 << 20
	}
	if opts.AuthFailureLimit <= 0 {
		opts.AuthFailureLimit = 5
	}
	if opts.AuthFailureWindow <= 0 {
		opts.AuthFailureWindow = time.Minute
	}
	s := &Server{
		opts:      opts,
		tokenHash: sha256.Sum256([]byte(opts.Token)),
		store:     st,
		log:       log,
		clock:     clk,
		limiter:   newFailureLimiter(clk, opts.AuthFailureLimit, opts.AuthFailureWindow),
		authLog:   newAuthLogGuard(clk, authLogInterval),
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/api/health", s.handleHealth)
	mux.HandleFunc("/api/sync", s.handleSync)
	mux.HandleFunc("/api/icons/", s.handleIcon)
	mux.HandleFunc("/", s.handleNotFound)
	return s.requestID(s.accessLog(s.recoverPanic(mux)))
}

// ---- request-scoped info ----

type ctxKey struct{}

// reqInfo is filled in by handlers and read by the access log.
type reqInfo struct {
	requestID  string
	device     string
	errCode    string
	trackersIn int
	eventsIn   int
	inserted   int
	updated    int
	clientIP   string
	iconBytes  int
}

func infoFrom(ctx context.Context) *reqInfo {
	if v, ok := ctx.Value(ctxKey{}).(*reqInfo); ok {
		return v
	}
	return &reqInfo{}
}

// ---- middleware ----

func (s *Server) requestID(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		id := r.Header.Get("X-Request-ID")
		if !model.IsUUID(id) {
			id = model.NewUUID()
		}
		info := &reqInfo{requestID: id, clientIP: s.clientIP(r)}
		w.Header().Set("X-Request-ID", id)
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		next.ServeHTTP(w, r.WithContext(context.WithValue(r.Context(), ctxKey{}, info)))
	})
}

type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (r *statusRecorder) WriteHeader(code int) {
	if r.status == 0 {
		r.status = code
	}
	r.ResponseWriter.WriteHeader(code)
}

func (r *statusRecorder) Write(b []byte) (int, error) {
	if r.status == 0 {
		r.status = http.StatusOK
	}
	return r.ResponseWriter.Write(b)
}

func (r *statusRecorder) Unwrap() http.ResponseWriter { return r.ResponseWriter }

func (s *Server) accessLog(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := s.clock.Now()
		rec := &statusRecorder{ResponseWriter: w}
		next.ServeHTTP(rec, r)
		if rec.status == 0 {
			rec.status = http.StatusOK
		}
		info := infoFrom(r.Context())
		attrs := []any{
			"request_id", info.requestID,
			"method", r.Method,
			"path", r.URL.Path,
			"status", rec.status,
			"duration_ms", s.clock.Now().Sub(start).Milliseconds(),
			"remote_ip", info.clientIP,
		}
		if info.device != "" {
			attrs = append(attrs, "device", info.device)
		}
		if r.URL.Path == "/api/sync" {
			attrs = append(attrs, "trackers_in", info.trackersIn, "events_in", info.eventsIn,
				"inserted", info.inserted, "updated", info.updated)
		}
		if strings.HasPrefix(r.URL.Path, "/api/icons/") {
			attrs = append(attrs, "icon_bytes", info.iconBytes)
		}
		if info.errCode != "" {
			attrs = append(attrs, "error_code", info.errCode)
		}
		level := slog.LevelInfo
		switch {
		case rec.status >= 500:
			level = slog.LevelError
		case rec.status >= 400:
			level = slog.LevelWarn
		case r.URL.Path == "/api/health":
			level = slog.LevelDebug // health checks poll frequently
		}
		s.log.Log(r.Context(), level, "request", attrs...)
	})
}

func (s *Server) recoverPanic(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		defer func() {
			if rec := recover(); rec != nil {
				if rec == http.ErrAbortHandler { //nolint:errorlint // sentinel value by contract
					panic(rec)
				}
				info := infoFrom(r.Context())
				s.log.Error("panic in handler", "request_id", info.requestID, "panic", rec, "stack", string(debug.Stack()))
				s.writeError(w, r, http.StatusInternalServerError, model.CodeInternal, "internal server error", nil)
			}
		}()
		next.ServeHTTP(w, r)
	})
}

// clientIP returns the address used for rate limiting.
func (s *Server) clientIP(r *http.Request) string {
	if s.opts.TrustProxy {
		if xff := r.Header.Get("X-Forwarded-For"); xff != "" {
			parts := strings.Split(xff, ",")
			if ip := strings.TrimSpace(parts[len(parts)-1]); net.ParseIP(ip) != nil {
				return ip
			}
		}
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

// ---- responses ----

func (s *Server) writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	if err := json.NewEncoder(w).Encode(v); err != nil {
		s.log.Warn("write response failed", "error", err.Error())
	}
}

func (s *Server) writeError(w http.ResponseWriter, r *http.Request, status int, code, msg string, details []model.FieldError) {
	info := infoFrom(r.Context())
	info.errCode = code
	s.writeJSON(w, status, model.ErrorBody{Error: msg, Code: code, RequestID: info.requestID, Details: details})
}

// ---- auth ----

// authenticate checks the bearer token. On failure it writes the response and returns false.
func (s *Server) authenticate(w http.ResponseWriter, r *http.Request) bool {
	info := infoFrom(r.Context())
	if blocked, wait := s.limiter.blocked(info.clientIP); blocked {
		secs := int((wait + time.Second - 1) / time.Second)
		w.Header().Set("Retry-After", strconv.Itoa(max(secs, 1)))
		s.logAuthFailure(r, info, model.CodeRateLimited)
		s.writeError(w, r, http.StatusTooManyRequests, model.CodeRateLimited, "too many failed authentication attempts; try again later", nil)
		return false
	}
	tok, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	got := sha256.Sum256([]byte(tok))
	// Compare fixed-size digests in constant time; always evaluate it, even without a header.
	match := subtle.ConstantTimeCompare(got[:], s.tokenHash[:]) == 1
	if !ok || !match {
		s.limiter.fail(info.clientIP)
		w.Header().Set("WWW-Authenticate", `Bearer realm="trackky"`)
		s.logAuthFailure(r, info, model.CodeUnauthorized)
		s.writeError(w, r, http.StatusUnauthorized, model.CodeUnauthorized, "missing or invalid API token", nil)
		return false
	}
	return true
}

// logAuthFailure records a 401/429 attempt in sync_log, at most once per IP and error code
// per authLogInterval. It never reads the body and stores neither the token nor the IP.
func (s *Server) logAuthFailure(r *http.Request, info *reqInfo, code string) {
	if !s.authLog.allow(info.clientIP, code) {
		return
	}
	ctx, cancel := context.WithTimeout(context.WithoutCancel(r.Context()), 5*time.Second)
	defer cancel()
	err := s.store.LogSync(ctx, store.SyncLogEntry{
		ReceivedAt:    model.FormatTime(s.clock.Now()),
		RequestID:     info.requestID,
		ClientVersion: sanitizeClientVersion(r.Header.Get("X-Client-Version")),
		Result:        "error",
		ErrorCode:     code,
	})
	if err != nil {
		s.log.Error("write sync_log failed", "request_id", info.requestID, "error", err.Error())
	}
}

// ---- handlers ----

func (s *Server) handleNotFound(w http.ResponseWriter, r *http.Request) {
	s.writeError(w, r, http.StatusNotFound, model.CodeNotFound, "no such endpoint", nil)
}

func (s *Server) methodNotAllowed(w http.ResponseWriter, r *http.Request, allow string) {
	w.Header().Set("Allow", allow)
	s.writeError(w, r, http.StatusMethodNotAllowed, model.CodeMethodNotAllowed, "method not allowed", nil)
}

type healthBody struct {
	Status        string       `json:"status"`
	Version       string       `json:"version"`
	Commit        string       `json:"commit"`
	SchemaVersion int          `json:"schema_version"`
	DBOK          bool         `json:"db_ok"`
	Counts        healthCounts `json:"counts"`
}

type healthCounts struct {
	Trackers int64 `json:"trackers"`
	Events   int64 `json:"events"`
	SyncLog  int64 `json:"sync_log"`
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		s.methodNotAllowed(w, r, "GET, HEAD")
		return
	}
	h := s.store.Health(r.Context())
	body := healthBody{
		Status: "ok", Version: s.opts.Version, Commit: s.opts.Commit,
		SchemaVersion: h.SchemaVersion, DBOK: h.DBOK,
		Counts: healthCounts{Trackers: h.Trackers, Events: h.Events, SyncLog: h.SyncLog},
	}
	status := http.StatusOK
	if !h.DBOK {
		body.Status = "degraded"
		status = http.StatusServiceUnavailable
		infoFrom(r.Context()).errCode = "db_unavailable"
	}
	s.writeJSON(w, status, body)
}

// syncResult is what handleSync decided to send; it is logged to sync_log before writing.
type syncResult struct {
	status  int
	code    string
	msg     string
	details []model.FieldError
	ok      *model.SyncResponse
}

var clientVersionOK = func(v string) bool {
	if v == "" || len(v) > 64 {
		return false
	}
	for i := 0; i < len(v); i++ {
		c := v[i]
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '.' || c == '-' || c == '_' || c == '+') {
			return false
		}
	}
	return true
}

func sanitizeClientVersion(cv string) string {
	switch {
	case cv == "":
		return "unknown"
	case !clientVersionOK(cv):
		return "invalid"
	}
	return cv
}

func (s *Server) handleSync(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		s.methodNotAllowed(w, r, "POST")
		return
	}
	if !s.authenticate(w, r) {
		return
	}
	info := infoFrom(r.Context())
	start := s.clock.Now()
	cv := sanitizeClientVersion(r.Header.Get("X-Client-Version"))

	res := s.processSync(w, r, info)

	entry := store.SyncLogEntry{
		ReceivedAt:    model.FormatTime(start),
		RequestID:     info.requestID,
		DeviceID:      info.device,
		ClientVersion: cv,
		TrackersIn:    info.trackersIn,
		EventsIn:      info.eventsIn,
		Inserted:      info.inserted,
		Updated:       info.updated,
		Result:        "ok",
		DurationMS:    s.clock.Now().Sub(start).Milliseconds(),
	}
	if res.ok == nil {
		entry.Result = "error"
		entry.ErrorCode = res.code
	}
	// Log with a fresh context: the client may have gone away, but the attempt still counts.
	logCtx, cancel := context.WithTimeout(context.WithoutCancel(r.Context()), 5*time.Second)
	defer cancel()
	if err := s.store.LogSync(logCtx, entry); err != nil {
		s.log.Error("write sync_log failed", "request_id", info.requestID, "error", err.Error())
	}

	if res.ok != nil {
		s.writeJSON(w, http.StatusOK, res.ok)
		return
	}
	s.writeError(w, r, res.status, res.code, res.msg, res.details)
}

func (s *Server) processSync(w http.ResponseWriter, r *http.Request, info *reqInfo) syncResult {
	fail := func(status int, code, msg string, details []model.FieldError) syncResult {
		return syncResult{status: status, code: code, msg: msg, details: details}
	}
	tooLarge := fail(http.StatusRequestEntityTooLarge, model.CodePayloadTooLarge,
		"request body exceeds the "+strconv.FormatInt(s.opts.MaxBodyBytes, 10)+" byte limit", nil)
	if r.ContentLength > s.opts.MaxBodyBytes {
		return tooLarge
	}
	r.Body = http.MaxBytesReader(w, r.Body, s.opts.MaxBodyBytes)
	req, err := DecodeSync(r.Body)
	switch {
	case errors.Is(err, errTooLarge):
		return tooLarge
	case err != nil:
		return fail(http.StatusBadRequest, model.CodeBadRequest, err.Error(), nil)
	}
	if model.IsUUID(req.DeviceID) {
		info.device = req.DeviceID
	}
	info.trackersIn, info.eventsIn = len(req.Trackers), len(req.Events)
	if details := Validate(&req, s.clock.Now()); len(details) > 0 {
		return fail(http.StatusUnprocessableEntity, model.CodeValidationFailed, "request failed validation", details)
	}
	var since int64
	if req.Since != nil {
		since, _ = ParseCursor(*req.Since) // validated above
	}
	out, err := s.store.Sync(r.Context(), store.SyncInput{DeviceID: req.DeviceID, Trackers: req.Trackers, Events: req.Events, Since: since})
	if re, ok := store.IsRefError(err); ok {
		return fail(http.StatusUnprocessableEntity, model.CodeValidationFailed, "request failed validation",
			[]model.FieldError{{Field: re.Field, Message: re.Message}})
	}
	if err != nil {
		s.log.Error("sync failed", "request_id", info.requestID, "device", info.device, "error", err.Error())
		return fail(http.StatusInternalServerError, model.CodeInternal, "internal server error", nil)
	}
	info.inserted, info.updated = out.Inserted, out.Updated
	if out.CursorReset {
		s.log.Warn("client cursor ahead of server, resending everything", "request_id", info.requestID, "device", info.device)
	}
	return syncResult{ok: &model.SyncResponse{
		AcceptedEventIDs:   out.AcceptedEventIDs,
		AcceptedTrackerIDs: out.AcceptedTrackerIDs,
		Changes:            model.Changes{Trackers: out.Trackers, Events: out.Events},
		Cursor:             EncodeCursor(out.Cursor),
		HasMore:            out.HasMore,
		ServerTime:         model.FormatTime(s.clock.Now()),
		RequestID:          info.requestID,
	}}
}
