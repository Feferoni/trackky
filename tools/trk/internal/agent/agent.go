// Package agent is the Pi admin helper: a small unprivileged service on the Pi (outside Docker)
// that carries out requests from the admin web page. The page can only drop a JSON request file
// into a spool directory; the helper validates it and runs one of a fixed list of actions. It is
// the only component with docker and .env power, and it never runs anything it was not built to.
//
// Layout under the deploy directory (all owned by the helper's user, directories 0700, files 0600):
//
//	admin-spool/requests/<uuid>.json   written by the page (write <uuid>.json.tmp, then rename)
//	admin-spool/results/<uuid>.json    written by the helper, one per request
//	admin-spool/link/setup-link.json   phone setup data, for the page's QR code
//	admin-state/pending.json           an unconfirmed ports/hosts change (survives restarts)
//	admin-state/seen.log               ids already handled (replay protection)
//	env-backups/.env.<time>.bak        a dated copy of .env before every change (mode 0600)
//
// Requests and results never contain secrets in the result; the request file is deleted as soon
// as it is read, and nothing logs a request body.
package agent

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log/slog"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"syscall"
	"time"

	"trackky/tools/trk/internal/stack"
)

// Clock is the helper's source of time.
type Clock interface{ Now() time.Time }

// FS is the file access that can fail in ways worth testing (disk full, unreadable .env).
type FS interface {
	ReadFile(path string) ([]byte, error)
	// WriteFileAtomic writes data to a temp file in the same directory and renames it into place.
	WriteFileAtomic(path string, data []byte, perm os.FileMode) error
}

// Defaults.
const (
	RevertAfter  = 2 * time.Minute
	PollInterval = 2 * time.Second
	maxPerTick   = 20
	keepBackups  = 30
	maxSeen      = 5000
)

// Agent processes the spool of one deploy directory.
type Agent struct {
	Dir         string // the deploy directory (docker-compose.yml, .env)
	Stack       stack.Stack
	Clock       Clock
	Rand        io.Reader // crypto/rand when nil
	FS          FS        // the real file system when nil
	Log         *slog.Logger
	RevertAfter time.Duration // RevertAfter when zero

	seen    map[string]bool
	seenLen int
}

// Result is the JSON in <spool>/results/<id>.json. It never carries a secret.
type Result struct {
	ID         string `json:"id"`
	Action     string `json:"action"`
	Status     string `json:"status"`
	Code       string `json:"code"`
	Message    string `json:"message"`
	Data       any    `json:"data,omitempty"`
	FinishedAt string `json:"finished_at"`
}

// Result statuses.
const (
	StatusOK            = "ok"
	StatusError         = "error"
	StatusRejected      = "rejected"
	StatusPendingChange = "pending_confirm"
	StatusConfirmed     = "confirmed"
	StatusReverted      = "reverted"
	StatusRevertFailed  = "revert_failed"
)

func (a *Agent) spool() string    { return filepath.Join(a.Dir, "admin-spool") }
func (a *Agent) requests() string { return filepath.Join(a.spool(), "requests") }
func (a *Agent) results() string  { return filepath.Join(a.spool(), "results") }
func (a *Agent) linkDir() string  { return filepath.Join(a.spool(), "link") }

// LinkPath is where the setup-link data is published.
func (a *Agent) LinkPath() string { return filepath.Join(a.linkDir(), "setup-link.json") }
func (a *Agent) stateDir() string { return filepath.Join(a.Dir, "admin-state") }
func (a *Agent) backupDir() string {
	return filepath.Join(a.Dir, "env-backups")
}
func (a *Agent) envPath() string { return filepath.Join(a.Dir, ".env") }

func (a *Agent) fs() FS {
	if a.FS != nil {
		return a.FS
	}
	return osFS{}
}

func (a *Agent) revertAfter() time.Duration {
	if a.RevertAfter > 0 {
		return a.RevertAfter
	}
	return RevertAfter
}

func (a *Agent) log() *slog.Logger {
	if a.Log != nil {
		return a.Log
	}
	return slog.New(slog.NewJSONHandler(io.Discard, nil))
}

// Init creates the spool and state directories (mode 0700) and loads the handled-request ledger.
func (a *Agent) Init() error {
	for _, d := range []string{a.requests(), a.results(), a.linkDir(), a.stateDir(), a.backupDir()} {
		if err := os.MkdirAll(d, 0o700); err != nil {
			return err
		}
		if err := os.Chmod(d, 0o700); err != nil {
			return err
		}
	}
	if err := os.Chmod(a.spool(), 0o700); err != nil {
		return err
	}
	a.seen = map[string]bool{}
	f, err := os.Open(filepath.Join(a.stateDir(), "seen.log"))
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	defer f.Close()
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		if id := strings.TrimSpace(sc.Text()); uuidRe.MatchString(id) {
			a.seen[id] = true
			a.seenLen++
		}
	}
	return sc.Err()
}

// Run polls the spool until ctx ends. sleep waits for d or until ctx ends. (Polling, not a systemd
// path unit: one process owns the timer for pending changes too, and a path unit could not
// restart it when the helper is down.)
func (a *Agent) Run(ctx context.Context, sleep func(context.Context, time.Duration)) error {
	if err := a.Init(); err != nil {
		return err
	}
	a.log().Info("admin helper started", "dir", a.Dir)
	for ctx.Err() == nil {
		a.Tick(ctx)
		sleep(ctx, PollInterval)
	}
	return nil
}

// Tick does one pass: reverts an overdue change, then handles the waiting requests.
func (a *Agent) Tick(ctx context.Context) {
	if a.seen == nil {
		if err := a.Init(); err != nil {
			a.log().Error("cannot prepare the spool", "error", err.Error())
			return
		}
	}
	a.checkPending(ctx)
	entries, err := os.ReadDir(a.requests())
	if err != nil {
		a.log().Error("cannot read the request directory", "error", err.Error())
		return
	}
	names := make([]string, 0, len(entries))
	for _, e := range entries {
		names = append(names, e.Name())
	}
	sort.Strings(names)
	n := 0
	for _, name := range names {
		if n >= maxPerTick || ctx.Err() != nil {
			return
		}
		if strings.HasPrefix(name, ".") || strings.HasSuffix(name, ".tmp") {
			continue // still being written by the page
		}
		n++
		a.handleFile(ctx, name)
	}
}

func (a *Agent) handleFile(ctx context.Context, name string) {
	path := filepath.Join(a.requests(), name)
	if !requestRe.MatchString(name) {
		a.log().Warn("rejected request file", "code", "invalid_name", "name_length", len(name))
		_ = os.Remove(path)
		return
	}
	id := strings.TrimSuffix(name, ".json")
	start := a.Clock.Now()
	body, code, err := readRequestFile(path)
	_ = os.Remove(path) // the request may hold a password: it does not stay on disk
	if err != nil {
		a.reject(id, "", code, err.Error())
		return
	}
	if a.seen[id] || a.resultExists(id) {
		a.log().Warn("rejected replayed request", "request_id", id, "code", "replayed")
		if !a.resultExists(id) {
			a.writeResult(Result{ID: id, Status: StatusRejected, Code: "replayed", Message: "this request id was already handled"})
		}
		return
	}
	req, err := ParseRequest(body)
	if err == nil && req.ID != id {
		err = errors.New("id does not match the file name")
	}
	a.markSeen(id)
	if err != nil {
		code := "bad_request"
		if errors.Is(err, errUnknownAction) {
			code = "unknown_action"
		}
		a.reject(id, req.Action, code, err.Error())
		return
	}
	res := a.execute(ctx, req)
	res.ID, res.Action = id, req.Action
	a.writeResult(res)
	a.log().Info("request handled", "request_id", id, "action", req.Action, "status", res.Status, "code", res.Code,
		"duration_ms", a.Clock.Now().Sub(start).Milliseconds())
}

func (a *Agent) reject(id, action, code, msg string) {
	a.log().Warn("rejected request", "request_id", id, "code", code)
	a.writeResult(Result{ID: id, Action: knownAction(action), Status: StatusRejected, Code: code, Message: msg})
}

func knownAction(a string) string {
	switch a {
	case ActStatus, ActRestart, ActRegenToken, ActGrafanaPass, ActAdminPass, ActSetPorts, ActConfirm, ActPublishLink:
		return a
	}
	return ""
}

// readRequestFile reads a regular file of at most MaxRequestBytes without following symlinks.
func readRequestFile(path string) ([]byte, string, error) {
	f, err := os.OpenFile(path, os.O_RDONLY|syscall.O_NOFOLLOW|syscall.O_NONBLOCK, 0)
	if err != nil {
		return nil, "unreadable", errors.New("the request file cannot be read")
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil || !fi.Mode().IsRegular() {
		return nil, "unreadable", errors.New("the request is not a regular file")
	}
	if fi.Size() > MaxRequestBytes {
		return nil, "too_large", fmt.Errorf("the request is larger than %d bytes", MaxRequestBytes)
	}
	b, err := io.ReadAll(io.LimitReader(f, MaxRequestBytes+1))
	if err != nil {
		return nil, "unreadable", errors.New("the request file cannot be read")
	}
	if len(b) > MaxRequestBytes {
		return nil, "too_large", fmt.Errorf("the request is larger than %d bytes", MaxRequestBytes)
	}
	return b, "", nil
}

func (a *Agent) resultPath(id string) string { return filepath.Join(a.results(), id+".json") }

func (a *Agent) resultExists(id string) bool {
	_, err := os.Lstat(a.resultPath(id))
	return err == nil
}

func (a *Agent) markSeen(id string) {
	a.seen[id] = true
	p := filepath.Join(a.stateDir(), "seen.log")
	if a.seenLen >= maxSeen { // keep the newest half
		ids := make([]string, 0, len(a.seen))
		for k := range a.seen {
			ids = append(ids, k)
		}
		sort.Strings(ids)
		ids = ids[len(ids)/2:]
		a.seen = map[string]bool{}
		for _, k := range ids {
			a.seen[k] = true
		}
		a.seen[id] = true
		_ = a.fs().WriteFileAtomic(p, []byte(strings.Join(append(ids, id), "\n")+"\n"), 0o600)
		a.seenLen = len(a.seen)
		return
	}
	f, err := os.OpenFile(p, os.O_WRONLY|os.O_CREATE|os.O_APPEND, 0o600)
	if err != nil {
		a.log().Error("cannot record the request id", "error", err.Error())
		return
	}
	_, _ = f.WriteString(id + "\n")
	_ = f.Close()
	a.seenLen++
}

// writeResult stores r (mode 0600) for r.ID.
func (a *Agent) writeResult(r Result) {
	if r.FinishedAt == "" {
		r.FinishedAt = a.Clock.Now().UTC().Format(time.RFC3339)
	}
	b, err := json.Marshal(r)
	if err == nil {
		err = a.fs().WriteFileAtomic(a.resultPath(r.ID), append(b, '\n'), 0o600)
	}
	if err != nil {
		a.log().Error("cannot write the result", "request_id", r.ID, "error", err.Error())
	}
}

func fail(code, format string, args ...any) Result {
	return Result{Status: StatusError, Code: code, Message: fmt.Sprintf(format, args...)}
}

func ok(format string, args ...any) Result {
	return Result{Status: StatusOK, Code: "ok", Message: fmt.Sprintf(format, args...)}
}

// execute runs the fixed action of a validated request.
func (a *Agent) execute(ctx context.Context, req Request) Result {
	switch req.Action {
	case ActStatus:
		var none struct{}
		if err := decodeArgs(req.Args, &none); err != nil {
			return fail("bad_args", "%v", err)
		}
		return a.status(ctx)
	case ActRestart:
		var args RestartArgs
		if err := decodeArgs(req.Args, &args); err != nil {
			return fail("bad_args", "%v", err)
		}
		return a.restart(ctx, args.Service)
	case ActRegenToken:
		var none struct{}
		if err := decodeArgs(req.Args, &none); err != nil {
			return fail("bad_args", "%v", err)
		}
		return a.regenToken(ctx)
	case ActGrafanaPass, ActAdminPass:
		var args PasswordArgs
		if err := decodeArgs(req.Args, &args); err != nil {
			return fail("bad_args", "%v", err)
		}
		if req.Action == ActGrafanaPass {
			return a.setGrafanaPassword(ctx, args.Password)
		}
		return a.SetAdminPassword(ctx, args.Password)
	case ActSetPorts:
		var args PortsArgs
		if err := decodeArgs(req.Args, &args); err != nil {
			return fail("bad_args", "%v", err)
		}
		return a.setPorts(ctx, req.ID, args)
	case ActConfirm:
		var none struct{}
		if err := decodeArgs(req.Args, &none); err != nil {
			return fail("bad_args", "%v", err)
		}
		return a.confirm(ctx)
	case ActPublishLink:
		var none struct{}
		if err := decodeArgs(req.Args, &none); err != nil {
			return fail("bad_args", "%v", err)
		}
		if err := a.publishLink(ctx); err != nil {
			return fail("publish_failed", "%v", err)
		}
		return ok("setup link published")
	}
	return fail("unknown_action", "unknown action") // unreachable: ParseRequest checks
}

// osFS is the real file system.
type osFS struct{}

func (osFS) ReadFile(p string) ([]byte, error) { return os.ReadFile(p) }

func (osFS) WriteFileAtomic(path string, data []byte, perm os.FileMode) error {
	if fi, err := os.Lstat(path); err == nil && fi.Mode()&os.ModeSymlink != 0 {
		return fmt.Errorf("%s is a symlink; not writing through it", filepath.Base(path))
	}
	tmp, err := os.CreateTemp(filepath.Dir(path), ".tmp-*")
	if err != nil {
		return err
	}
	name := tmp.Name()
	cleanup := func(e error) error { _ = tmp.Close(); _ = os.Remove(name); return e }
	if err := tmp.Chmod(perm); err != nil {
		return cleanup(err)
	}
	if _, err := tmp.Write(data); err != nil {
		return cleanup(err)
	}
	if err := tmp.Sync(); err != nil {
		return cleanup(err)
	}
	if err := tmp.Close(); err != nil {
		_ = os.Remove(name)
		return err
	}
	if err := os.Rename(name, path); err != nil {
		_ = os.Remove(name)
		return err
	}
	return nil
}
