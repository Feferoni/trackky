package backup

import (
	"bytes"
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"trackky/tools/trk/internal/runner"
	"trackky/tools/trk/internal/stack"
)

var fixedNow = func() time.Time { return time.Date(2026, 12, 19, 3, 15, 0, 0, time.UTC) }

func newCfg(f *runner.Fake, in string) (*Config, *bytes.Buffer) {
	out := &bytes.Buffer{}
	return &Config{
		Stack: stack.Stack{R: f, Project: "p"},
		Keep:  14, Now: fixedNow, Out: out, In: strings.NewReader(in), Sleep: func(time.Duration) {},
	}, out
}

func TestParseKeep(t *testing.T) {
	tests := []struct {
		in      string
		want    int
		wantErr bool
	}{
		{"", 14, false}, {"1", 1, false}, {"30", 30, false},
		{"0", 0, true}, {"-3", 0, true}, {"abc", 0, true}, {"2.5", 0, true}, {"+4", 0, true},
	}
	for _, tt := range tests {
		got, err := ParseKeep(tt.in)
		if (err != nil) != tt.wantErr || got != tt.want {
			t.Errorf("ParseKeep(%q) = %d, %v", tt.in, got, err)
		}
	}
}

func TestName(t *testing.T) {
	if got := Name(fixedNow()); got != "trackky-20261219T031500Z.db" {
		t.Errorf("name = %s", got)
	}
}

func TestBackup(t *testing.T) {
	f := &runner.Fake{}
	f.On("run --rm", runner.Result{Stdout: "pruned /backups/trackky-20200101T000000Z.db\nkept 2 backup(s)\n"})
	c, out := newCfg(f, "")
	c.Keep = 2
	if err := c.Backup(context.Background()); err != nil {
		t.Fatal(err)
	}
	lines := f.Lines()
	if len(lines) != 2 {
		t.Fatalf("calls: %v", lines)
	}
	if lines[0] != "docker compose -p p exec -T trackky-server /trackky-server -backup /backups/trackky-20261219T031500Z.db" {
		t.Errorf("backup call: %s", lines[0])
	}
	if !strings.Contains(lines[1], "run --rm --no-deps -T tools") {
		t.Errorf("verify call: %s", lines[1])
	}
	script := f.Calls[1].Cmd.Args[len(f.Calls[1].Cmd.Args)-1]
	for _, want := range []string{"f=/backups/trackky-20261219T031500Z.db", "SQLite format 3", "-v k=2", "rm -f --"} {
		if !strings.Contains(script, want) {
			t.Errorf("script lacks %q:\n%s", want, script)
		}
	}
	text := out.String()
	for _, want := range []string{"2026-12-19T03:15:00Z backup starting: trackky-20261219T031500Z.db", "pruned /backups/trackky-20200101T000000Z.db", "2026-12-19T03:15:00Z backup ok: trackky-20261219T031500Z.db"} {
		if !strings.Contains(text, want) {
			t.Errorf("output lacks %q:\n%s", want, text)
		}
	}
}

func TestBackupServerDown(t *testing.T) {
	f := &runner.Fake{}
	f.Fail("exec -T trackky-server", 1, "service \"trackky-server\" is not running")
	c, out := newCfg(f, "")
	err := c.Backup(context.Background())
	if err == nil || !strings.Contains(err.Error(), "backup FAILED") || !strings.Contains(err.Error(), "is trackky-server running") {
		t.Fatalf("err = %v", err)
	}
	if f.Has("tools") {
		t.Error("verification ran after a failed backup")
	}
	if strings.Contains(out.String(), "backup ok") {
		t.Error("logged success")
	}
}

func TestBackupVerificationFails(t *testing.T) {
	f := &runner.Fake{}
	f.Fail("run --rm", 1, "backup is not a SQLite file")
	c, out := newCfg(f, "")
	err := c.Backup(context.Background())
	if err == nil || !strings.Contains(err.Error(), "verification or pruning failed") {
		t.Fatalf("err = %v", err)
	}
	if strings.Contains(out.String(), "backup ok") {
		t.Error("logged success")
	}
}

func TestBackupRejectsBadKeepBeforeRunning(t *testing.T) {
	for _, keep := range []int{0, -1} {
		f := &runner.Fake{}
		c, _ := newCfg(f, "")
		c.Keep = keep
		if err := c.Backup(context.Background()); err == nil {
			t.Errorf("keep %d accepted", keep)
		}
		if len(f.Calls) != 0 {
			t.Errorf("ran commands with keep=%d", keep)
		}
	}
}

func TestRestoreFromVolumeName(t *testing.T) {
	f := &runner.Fake{}
	c, out := newCfg(f, "")
	if err := c.Restore(context.Background(), "trackky-20261219T031500Z.db", true); err != nil {
		t.Fatal(err)
	}
	lines := f.Lines()
	order := []string{"run --rm --no-deps -T tools", "stop trackky-server", "run --rm --no-deps -T tools", "start trackky-server", "exec -T trackky-server /trackky-server -healthcheck"}
	if len(lines) != len(order) {
		t.Fatalf("calls: %v", lines)
	}
	for i, want := range order {
		if !strings.Contains(lines[i], want) {
			t.Errorf("call %d = %s, want %s", i, lines[i], want)
		}
	}
	validate := f.Calls[0].Cmd.Args[len(f.Calls[0].Cmd.Args)-1]
	if !strings.Contains(validate, "'/backups/trackky-20261219T031500Z.db'") || !strings.Contains(validate, "SQLite format 3") {
		t.Errorf("validation script:\n%s", validate)
	}
	cp := f.Calls[2].Cmd.Args[len(f.Calls[2].Cmd.Args)-1]
	for _, want := range []string{"cp '/backups/trackky-20261219T031500Z.db' /data/trackky.db.restoring", "rm -f /data/trackky.db-wal /data/trackky.db-shm", "mv /data/trackky.db.restoring /data/trackky.db"} {
		if !strings.Contains(cp, want) {
			t.Errorf("copy script lacks %q:\n%s", want, cp)
		}
	}
	if !strings.Contains(out.String(), "restore ok: server healthy with backups volume: trackky-20261219T031500Z.db") {
		t.Errorf("output:\n%s", out)
	}
}

func TestRestoreFromHostFileMountsItReadOnly(t *testing.T) {
	dir := t.TempDir()
	file := filepath.Join(dir, "copy.db")
	if err := os.WriteFile(file, []byte("SQLite format 3\x00"), 0o600); err != nil {
		t.Fatal(err)
	}
	f := &runner.Fake{}
	c, _ := newCfg(f, "")
	if err := c.Restore(context.Background(), file, true); err != nil {
		t.Fatal(err)
	}
	for _, i := range []int{0, 2} {
		if !strings.Contains(f.Calls[i].Text, "-v "+file+":/restore/backup.db:ro tools") {
			t.Errorf("call %d does not mount the file read-only: %s", i, f.Calls[i].Text)
		}
	}
	cp := f.Calls[2].Cmd.Args[len(f.Calls[2].Cmd.Args)-1]
	if !strings.Contains(cp, "cp '/restore/backup.db'") {
		t.Errorf("copy script:\n%s", cp)
	}
}

func TestRestoreRejectsBadSources(t *testing.T) {
	for _, src := range []string{"", "sub/dir.db", "../x.db", "a..b", "x;rm -rf /", "$(id)", "-rf", "a b.db"} {
		f := &runner.Fake{}
		c, _ := newCfg(f, "yes\n")
		if err := c.Restore(context.Background(), src, true); err == nil {
			t.Errorf("source %q accepted", src)
		}
		if len(f.Calls) != 0 {
			t.Errorf("source %q: ran commands %v", src, f.Lines())
		}
	}
}

func TestRestoreMissingOrNonSQLiteBackupLeavesServerRunning(t *testing.T) {
	f := &runner.Fake{}
	f.Fail("run --rm", 1, "not a SQLite database")
	c, _ := newCfg(f, "")
	err := c.Restore(context.Background(), "trackky-nope.db", true)
	if err == nil || !strings.Contains(err.Error(), "cannot use backup") {
		t.Fatalf("err = %v", err)
	}
	if f.Has("stop") {
		t.Error("stopped the server although the backup is unusable")
	}
}

func TestRestoreConfirmation(t *testing.T) {
	tests := []struct {
		name    string
		in      string
		wantRun bool
	}{
		{"yes", "yes\n", true},
		{"yes with spaces", "  yes  \n", true},
		{"no", "no\n", false},
		{"empty", "\n", false},
		{"EOF", "", false},
		{"y", "y\n", false},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			f := &runner.Fake{}
			c, out := newCfg(f, tt.in)
			err := c.Restore(context.Background(), "trackky-a.db", false)
			if tt.wantRun != (err == nil) {
				t.Fatalf("err = %v", err)
			}
			if tt.wantRun != f.Has("stop trackky-server") {
				t.Errorf("stop called = %v", f.Has("stop trackky-server"))
			}
			if !strings.Contains(out.String(), "Type \"yes\" to continue") {
				t.Errorf("no prompt:\n%s", out)
			}
			if !tt.wantRun && !strings.Contains(err.Error(), "aborted") {
				t.Errorf("err = %v", err)
			}
		})
	}
}

func TestRestoreCopyFailureLeavesServerStoppedWithHint(t *testing.T) {
	f := &runner.Fake{}
	n := 0
	f.On("run --rm", runner.Result{}).Fn = func(runner.Cmd) runner.Result {
		n++
		if n == 2 {
			return runner.Result{ExitCode: 1, Stderr: "no space left"}
		}
		return runner.Result{}
	}
	c, _ := newCfg(f, "")
	err := c.Restore(context.Background(), "trackky-a.db", true)
	if err == nil || !strings.Contains(err.Error(), "server left stopped") {
		t.Fatalf("err = %v", err)
	}
	if f.Has("start trackky-server") {
		t.Error("started the server after a failed copy")
	}
}

func TestRestoreServerNeverHealthy(t *testing.T) {
	f := &runner.Fake{}
	f.Fail("-healthcheck", 1, "")
	c, _ := newCfg(f, "")
	slept := 0
	c.Sleep = func(time.Duration) { slept++ }
	err := c.Restore(context.Background(), "trackky-a.db", true)
	if err == nil || !strings.Contains(err.Error(), "did not become healthy") {
		t.Fatalf("err = %v", err)
	}
	if f.Count("-healthcheck") != 60 || slept != 60 {
		t.Errorf("healthchecks=%d sleeps=%d, want 60 each", f.Count("-healthcheck"), slept)
	}
}

func TestRestoreHealthyAfterRetries(t *testing.T) {
	f := &runner.Fake{}
	f.Fail("-healthcheck", 1, "").Times = 3
	c, _ := newCfg(f, "")
	if err := c.Restore(context.Background(), "trackky-a.db", true); err != nil {
		t.Fatal(err)
	}
	if f.Count("-healthcheck") != 4 {
		t.Errorf("healthchecks = %d", f.Count("-healthcheck"))
	}
}
