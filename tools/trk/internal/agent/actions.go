package agent

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"net"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"

	"trackky/tools/trk/internal/envfile"
	"trackky/tools/trk/internal/pi"
	"trackky/tools/trk/internal/runner"
	"trackky/tools/trk/internal/setuplink"
)

const (
	composeTimeout = 3 * time.Minute
	execTimeout    = time.Minute
)

// ---- docker compose

func (a *Agent) compose(ctx context.Context, timeout time.Duration, stdin io.Reader, args ...string) (runner.Result, error) {
	c := a.Stack.Cmd(args...)
	c.Timeout = timeout
	c.Stdin = stdin
	return a.Stack.R.Run(ctx, c)
}

// up recreates the services whose configuration changed.
func (a *Agent) up(ctx context.Context) error {
	_, err := a.compose(ctx, composeTimeout, nil, "up", "-d", "--remove-orphans")
	return err
}

// dockerFailed describes a failed docker command without its output (which could echo settings).
func dockerFailed(what string, err error) string {
	var ee *runner.ExitError
	switch {
	case errors.As(err, &ee) && ee.TimedOut:
		return what + " timed out"
	case errors.As(err, &ee):
		return fmt.Sprintf("%s failed (exit status %d)", what, ee.Code)
	}
	return what + " could not run"
}

// ---- .env

// readEnv returns the content of .env and its parsed values.
func (a *Agent) readEnv() (string, map[string]string, *Result) {
	b, err := a.fs().ReadFile(a.envPath())
	switch {
	case errors.Is(err, fs.ErrNotExist):
		r := fail("env_missing", ".env does not exist in the deploy directory; set the Pi up first (mise run pi:setup)")
		return "", nil, &r
	case err != nil:
		r := fail("env_unreadable", "cannot read .env")
		return "", nil, &r
	}
	return string(b), envfile.Parse(strings.NewReader(string(b))), nil
}

// changeEnv writes a dated backup of .env, then .env with updates applied (mode 0600). It returns
// the backup's path. If the backup cannot be written, .env is left alone.
func (a *Agent) changeEnv(updates map[string]string) (string, *Result) {
	content, _, errRes := a.readEnv()
	if errRes != nil {
		return "", errRes
	}
	backup, err := a.writeBackup(content)
	if err != nil {
		r := fail("backup_failed", "cannot write the .env backup; nothing was changed")
		a.log().Error("cannot write the .env backup", "error", err.Error())
		return "", &r
	}
	if err := a.fs().WriteFileAtomic(a.envPath(), []byte(envfile.Set(content, updates)), 0o600); err != nil {
		r := fail("env_write_failed", "cannot write .env; it was not changed")
		a.log().Error("cannot write .env", "error", err.Error())
		return "", &r
	}
	a.pruneBackups()
	return backup, nil
}

func (a *Agent) writeBackup(content string) (string, error) {
	stamp := a.Clock.Now().UTC().Format("20060102T150405Z")
	for i := 0; i < 100; i++ {
		name := ".env." + stamp + ".bak"
		if i > 0 {
			name = fmt.Sprintf(".env.%s-%d.bak", stamp, i)
		}
		p := filepath.Join(a.backupDir(), name)
		if _, err := os.Lstat(p); err == nil {
			continue
		}
		return p, a.fs().WriteFileAtomic(p, []byte(content), 0o600)
	}
	return "", errors.New("too many backups in the same second")
}

// pruneBackups keeps the newest keepBackups files.
func (a *Agent) pruneBackups() {
	entries, err := os.ReadDir(a.backupDir())
	if err != nil {
		return
	}
	var names []string
	for _, e := range entries {
		if strings.HasPrefix(e.Name(), ".env.") && strings.HasSuffix(e.Name(), ".bak") {
			names = append(names, e.Name())
		}
	}
	sort.Strings(names)
	for len(names) > keepBackups {
		_ = os.Remove(filepath.Join(a.backupDir(), names[0]))
		names = names[1:]
	}
}

// restoreEnv puts a backup back as .env.
func (a *Agent) restoreEnv(backup string) error {
	b, err := a.fs().ReadFile(backup)
	if err != nil {
		return err
	}
	return a.fs().WriteFileAtomic(a.envPath(), b, 0o600)
}

func (a *Agent) randHex(n int) (string, error) {
	r := a.Rand
	if r == nil {
		r = rand.Reader
	}
	buf := make([]byte, n)
	if _, err := io.ReadFull(r, buf); err != nil {
		return "", err
	}
	return hex.EncodeToString(buf), nil
}

// ---- actions

func (a *Agent) busy() *Result {
	if p, _ := a.loadPending(); p != nil {
		r := fail("change_pending", "a ports/hosts change waits for confirmation; confirm it or wait for the revert first")
		return &r
	}
	return nil
}

// undo restores .env from backup after a failed step and brings the stack back to it.
func (a *Agent) undo(ctx context.Context, backup string) {
	if err := a.restoreEnv(backup); err != nil {
		a.log().Error("cannot restore .env from the backup", "error", err.Error())
		return
	}
	if err := a.up(ctx); err != nil {
		a.log().Error("cannot restart the stack after restoring .env", "error", dockerFailed("docker compose up", err))
	}
}

func (a *Agent) regenToken(ctx context.Context) Result {
	if r := a.busy(); r != nil {
		return *r
	}
	token, err := a.randHex(32)
	if err != nil {
		return fail("random_failed", "cannot get random bytes")
	}
	backup, errRes := a.changeEnv(map[string]string{"API_TOKEN": token})
	if errRes != nil {
		return *errRes
	}
	if err := a.up(ctx); err != nil {
		a.undo(ctx, backup)
		return fail("docker_failed", "%s; the old token was restored", dockerFailed("restarting the stack", err))
	}
	msg := "the API token was regenerated; the phone must scan the setup code again"
	if err := a.publishLink(ctx); err != nil {
		msg += " (the setup link could not be refreshed: " + err.Error() + ")"
	}
	return ok("%s", msg)
}

func (a *Agent) setGrafanaPassword(ctx context.Context, password string) Result {
	if err := ValidPassword(password); err != nil {
		return fail("bad_args", "%v", err)
	}
	if r := a.busy(); r != nil {
		return *r
	}
	backup, errRes := a.changeEnv(map[string]string{"GRAFANA_ADMIN_PASSWORD": password})
	if errRes != nil {
		return *errRes
	}
	// Grafana ignores the env var after its first start, so set it in its database as well. The
	// password goes in on stdin, never on a command line.
	if _, err := a.compose(ctx, execTimeout, strings.NewReader(password+"\n"),
		"exec", "-T", "grafana", "grafana", "cli", "admin", "reset-admin-password", "--password-from-stdin"); err != nil {
		if rerr := a.restoreEnv(backup); rerr != nil {
			a.log().Error("cannot restore .env from the backup", "error", rerr.Error())
		}
		return fail("grafana_failed", "%s; the old password was kept", dockerFailed("setting the password in Grafana", err))
	}
	return ok("the Grafana admin password was changed")
}

// SetAdminPassword stores the hash of the admin page's password in .env and recreates the
// services that use it. It is also what the admin-password command of the helper runs for the first password
// and for recovery over ssh.
func (a *Agent) SetAdminPassword(ctx context.Context, password string) Result {
	if err := ValidPassword(password); err != nil {
		return fail("bad_args", "%v", err)
	}
	if r := a.busy(); r != nil {
		return *r
	}
	hash, err := HashPassword(password, a.Rand)
	if err != nil {
		return fail("random_failed", "cannot get random bytes")
	}
	backup, errRes := a.changeEnv(map[string]string{"ADMIN_PASSWORD_HASH": hash})
	if errRes != nil {
		return *errRes
	}
	if err := a.up(ctx); err != nil {
		a.undo(ctx, backup)
		return fail("docker_failed", "%s; the old admin password was restored", dockerFailed("restarting the stack", err))
	}
	return ok("the admin password was changed")
}

func (a *Agent) restart(ctx context.Context, service string) Result {
	args := []string{"restart"}
	if service != "" {
		found := false
		for _, s := range Services {
			found = found || s == service
		}
		if !found {
			return fail("bad_args", "unknown service; use one of %s", strings.Join(Services, ", "))
		}
		args = append(args, service)
	}
	if _, err := a.compose(ctx, composeTimeout, nil, args...); err != nil {
		return fail("docker_failed", "%s", dockerFailed("restart", err))
	}
	if service == "" {
		return ok("the stack was restarted")
	}
	return ok("%s was restarted", service)
}

// statusData is Result.Data of the status action.
type statusData struct {
	Release    releaseInfo   `json:"release"`
	Containers []containerSt `json:"containers"`
	Pending    *pendingInfo  `json:"pending,omitempty"`
}

type releaseInfo struct {
	Tag      string `json:"tag"`
	Previous string `json:"previous"`
}

type containerSt struct {
	Service string `json:"service"`
	State   string `json:"state"`
	Health  string `json:"health"`
	Status  string `json:"status"`
	Image   string `json:"image"`
}

type pendingInfo struct {
	Action   string `json:"action"`
	Deadline string `json:"deadline"`
}

func (a *Agent) status(ctx context.Context) Result {
	res, err := a.compose(ctx, execTimeout, nil, "ps", "--all", "--format", "json")
	if err != nil {
		return fail("docker_failed", "%s", dockerFailed("docker compose ps", err))
	}
	cs, err := parsePS(res.Stdout)
	if err != nil {
		return fail("docker_failed", "cannot read the docker compose ps output")
	}
	d := statusData{Containers: cs}
	if b, err := a.fs().ReadFile(filepath.Join(a.Dir, "release.env")); err == nil {
		m := envfile.Parse(strings.NewReader(string(b)))
		d.Release = releaseInfo{Tag: m["TRACKKY_TAG"], Previous: m["PREVIOUS_TAG"]}
	}
	if p, _ := a.loadPending(); p != nil {
		d.Pending = &pendingInfo{Action: p.Action, Deadline: p.Deadline.UTC().Format(time.RFC3339)}
	}
	r := ok("%d containers", len(cs))
	r.Data = d
	return r
}

// parsePS reads `docker compose ps --format json`: one object per line, or one JSON array.
func parsePS(out string) ([]containerSt, error) {
	var rows []containerSt // docker's keys are capitalised; encoding/json matches them case-insensitively
	out = strings.TrimSpace(out)
	if strings.HasPrefix(out, "[") {
		if err := json.Unmarshal([]byte(out), &rows); err != nil {
			return nil, err
		}
	} else {
		for _, line := range strings.Split(out, "\n") {
			if strings.TrimSpace(line) == "" {
				continue
			}
			var r containerSt
			if err := json.Unmarshal([]byte(line), &r); err != nil {
				return nil, err
			}
			rows = append(rows, r)
		}
	}
	cs := rows
	sort.Slice(cs, func(i, j int) bool { return cs[i].Service < cs[j].Service })
	return cs, nil
}

// ---- ports and hosts, with auto-revert

// Pending is a ports/hosts change waiting for confirmation (state/pending.json).
type Pending struct {
	ChangeID    string    `json:"change_id"`
	Action      string    `json:"action"`
	Backup      string    `json:"backup"`
	Deadline    time.Time `json:"deadline"`
	EnvRestored bool      `json:"env_restored,omitempty"`
	RetryAt     time.Time `json:"retry_at,omitempty"`
}

func (a *Agent) pendingPath() string { return filepath.Join(a.stateDir(), "pending.json") }

func (a *Agent) loadPending() (*Pending, error) {
	b, err := os.ReadFile(a.pendingPath())
	if errors.Is(err, fs.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	var p Pending
	if err := json.Unmarshal(b, &p); err != nil {
		return nil, err
	}
	return &p, nil
}

func (a *Agent) savePending(p Pending) error {
	b, err := json.Marshal(p)
	if err != nil {
		return err
	}
	return a.fs().WriteFileAtomic(a.pendingPath(), append(b, '\n'), 0o600)
}

func intOr(m map[string]string, key string, def int) int {
	if n, err := strconv.Atoi(m[key]); err == nil {
		return n
	}
	return def
}

func (a *Agent) setPorts(ctx context.Context, reqID string, args PortsArgs) Result {
	if args.HTTPSPort == nil && args.HTTPPort == nil && args.BindAddr == nil && args.Host == nil && args.RemoteHost == nil {
		return fail("bad_args", "give at least one of https_port, http_port, bind_addr, host, remote_host")
	}
	if r := a.busy(); r != nil {
		return *r
	}
	_, cur, errRes := a.readEnv()
	if errRes != nil {
		return *errRes
	}
	https, http := intOr(cur, "HTTPS_PORT", 443), intOr(cur, "HTTP_PORT", 80)
	updates := map[string]string{}
	if args.HTTPSPort != nil {
		https = *args.HTTPSPort
		updates["HTTPS_PORT"] = strconv.Itoa(https)
		suffix := ""
		if https != 443 {
			suffix = ":" + strconv.Itoa(https)
		}
		updates["TRACKKY_HTTPS_SUFFIX"] = suffix
	}
	if args.HTTPPort != nil {
		http = *args.HTTPPort
		updates["HTTP_PORT"] = strconv.Itoa(http)
	}
	if !validPort(https) || !validPort(http) {
		return fail("bad_args", "ports must be between 1 and 65535")
	}
	if https == http {
		return fail("bad_args", "https_port and http_port must differ")
	}
	if args.BindAddr != nil {
		if net.ParseIP(*args.BindAddr) == nil {
			return fail("bad_args", "bind_addr must be an IP address")
		}
		updates["BIND_ADDR"] = *args.BindAddr
	}
	if args.Host != nil {
		if !validAddr(*args.Host) {
			return fail("bad_args", "host must be a host name or an IP address")
		}
		updates["TRACKKY_HOST"] = *args.Host
	}
	if args.RemoteHost != nil {
		if *args.RemoteHost != "" && !validAddr(*args.RemoteHost) {
			return fail("bad_args", "remote_host must be empty, a host name or an IP address")
		}
		updates["TRACKKY_REMOTE_HOST"] = *args.RemoteHost
	}
	backup, errRes := a.changeEnv(updates)
	if errRes != nil {
		return *errRes
	}
	if err := a.up(ctx); err != nil {
		a.undo(ctx, backup)
		return fail("docker_failed", "%s; the old settings were restored", dockerFailed("restarting the stack", err))
	}
	deadline := a.Clock.Now().Add(a.revertAfter())
	if err := a.savePending(Pending{ChangeID: reqID, Action: ActSetPorts, Backup: backup, Deadline: deadline}); err != nil {
		a.log().Error("cannot record the pending change", "error", err.Error())
		a.undo(ctx, backup)
		return fail("state_failed", "cannot record the pending change; the old settings were restored")
	}
	if err := a.publishLink(ctx); err != nil {
		a.log().Warn("setup link not refreshed", "error", err.Error())
	}
	r := Result{Status: StatusPendingChange, Code: "pending_confirm", Message: "applied; confirm within 2 minutes or it is reverted",
		Data: map[string]any{"deadline": deadline.UTC().Format(time.RFC3339), "seconds": int(a.revertAfter().Seconds())}}
	return r
}

// checkPending reverts an overdue change: .env from its backup, then the stack. It survives a
// restart because everything it needs is in state/pending.json; a failed step is retried later.
func (a *Agent) checkPending(ctx context.Context) {
	p, err := a.loadPending()
	if err != nil {
		a.log().Error("cannot read the pending change", "error", err.Error())
		return
	}
	now := a.Clock.Now()
	if p == nil || now.Before(p.Deadline) || (!p.RetryAt.IsZero() && now.Before(p.RetryAt)) {
		return
	}
	retry := func(msg string) {
		p.RetryAt = now.Add(30 * time.Second)
		if err := a.savePending(*p); err != nil {
			a.log().Error("cannot record the pending change", "error", err.Error())
		}
		a.updateResult(p.ChangeID, p.Action, StatusRevertFailed, "revert_failed", msg)
		a.log().Error("revert failed", "request_id", p.ChangeID, "reason", msg)
	}
	if !p.EnvRestored {
		if err := a.restoreEnv(p.Backup); err != nil {
			retry("cannot restore .env from the backup; trying again")
			return
		}
		p.EnvRestored = true
	}
	if err := a.up(ctx); err != nil {
		retry(dockerFailed("restarting the stack to revert", err) + "; .env is restored, trying again")
		return
	}
	if err := os.Remove(a.pendingPath()); err != nil && !errors.Is(err, fs.ErrNotExist) {
		a.log().Error("cannot clear the pending change", "error", err.Error())
	}
	a.updateResult(p.ChangeID, p.Action, StatusReverted, "reverted", "not confirmed in time: the previous settings were restored")
	a.log().Warn("change reverted", "request_id", p.ChangeID)
	if err := a.publishLink(ctx); err != nil {
		a.log().Warn("setup link not refreshed", "error", err.Error())
	}
}

func (a *Agent) confirm(ctx context.Context) Result {
	p, err := a.loadPending()
	if err != nil {
		return fail("state_failed", "cannot read the pending change")
	}
	if p == nil {
		return fail("nothing_pending", "no change waits for confirmation")
	}
	if !a.Clock.Now().Before(p.Deadline) {
		return fail("expired", "the time to confirm ran out; the change is being reverted")
	}
	if err := os.Remove(a.pendingPath()); err != nil {
		return fail("state_failed", "cannot clear the pending change")
	}
	a.updateResult(p.ChangeID, p.Action, StatusConfirmed, "confirmed", "the change was confirmed and stays")
	if err := a.publishLink(ctx); err != nil {
		a.log().Warn("setup link not refreshed", "error", err.Error())
	}
	return ok("the change was confirmed")
}

// updateResult rewrites the result of an earlier request (a pending change) with its outcome.
func (a *Agent) updateResult(id, action, status, code, msg string) {
	r := Result{ID: id, Action: action}
	if b, err := os.ReadFile(a.resultPath(id)); err == nil {
		_ = json.Unmarshal(b, &r)
	}
	r.Status, r.Code, r.Message, r.Data = status, code, msg, nil
	r.FinishedAt = ""
	a.writeResult(r)
}

// ---- setup link

// LinkFile is the JSON in admin-spool/link/setup-link.json. It holds the token: the file is 0600
// and only the admin page (which runs as the helper's uid) can read it.
type LinkFile struct {
	Version     int    `json:"version"`
	Host        string `json:"host"`
	Remote      string `json:"remote_host"`
	Port        int    `json:"https_port"`
	Token       string `json:"token"`
	CA          string `json:"ca_sha256"`
	Link        string `json:"link"`
	GeneratedAt string `json:"generated_at"`
}

func (a *Agent) publishLink(ctx context.Context) error {
	_, m, errRes := a.readEnv()
	if errRes != nil {
		return errors.New(errRes.Message)
	}
	res, err := a.compose(ctx, execTimeout, nil, "exec", "-T", "caddy", "cat", pi.CARootPath)
	if err != nil {
		return errors.New(dockerFailed("reading Caddy's root CA", err))
	}
	cert, err := pi.ParseRootCA(res.Stdout)
	if err != nil {
		return errors.New("the root CA read from Caddy is not usable")
	}
	p := setuplink.Params{Host: m["TRACKKY_HOST"], Port: intOr(m, "HTTPS_PORT", 443), Remote: m["TRACKKY_REMOTE_HOST"],
		Token: m["API_TOKEN"], CA: pi.Fingerprint(cert)}
	link, err := p.Link()
	if err != nil {
		return err
	}
	b, err := json.Marshal(LinkFile{Version: 1, Host: p.Host, Remote: p.Remote, Port: p.Port, Token: p.Token, CA: p.CA, Link: link,
		GeneratedAt: a.Clock.Now().UTC().Format(time.RFC3339)})
	if err != nil {
		return err
	}
	if err := a.fs().WriteFileAtomic(a.LinkPath(), append(b, '\n'), 0o600); err != nil {
		return errors.New("cannot write the setup link file")
	}
	return nil
}
