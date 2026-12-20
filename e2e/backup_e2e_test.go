//go:build e2e

package e2e

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
	"time"
)

const coffeeTracker = "b2e4d6f8-1a3c-4e5b-9d7f-0a1b2c3d4e5f"

// seedRequest is a sync request with one extra tracker and n events from a second device.
func seedRequest(n int) []byte {
	events := make([]map[string]any, 0, n)
	for i := 1; i <= n; i++ {
		events = append(events, map[string]any{
			"id":                 fmt.Sprintf("e0000002-0000-4000-8000-%012d", i),
			"tracker_id":         coffeeTracker,
			"timestamp_utc":      fmt.Sprintf("2026-12-10T%02d:%02d:00.000Z", i/60+6, i%60),
			"utc_offset_minutes": 60, "source": "app", "deleted": false,
			"created_at": "2026-12-10T12:00:00.000Z", "updated_at": "2026-12-10T12:00:00.000Z",
		})
	}
	b, _ := json.Marshal(map[string]any{
		"device_id": "7d1c4a2e-9b3f-4c5d-8e6a-1f2b3c4d5e6f",
		"trackers": []map[string]any{{
			"id": coffeeTracker, "name": "Coffee", "icon": "coffee", "color": "#6D4C41", "sort_order": 1,
			"archived": false, "created_at": "2026-12-01T08:00:00.000Z", "updated_at": "2026-12-01T08:00:00.000Z",
		}},
		"events": events, "since": "",
	})
	return b
}

// TestBackupRestore: seed -> backup (prune, log) -> failure paths -> delete the DB -> restore
// (from the backups volume, then from a host file) -> row counts equal -> sync still works.
// It drives `trk backup` and `trk restore` as black boxes against a throwaway project.
func TestBackupRestore(t *testing.T) {
	s := newStack(t, "backup")
	s.up()
	t.Logf("project=%s https=%d", s.project, s.httpsPort)
	fail := func(format string, a ...any) {
		t.Helper()
		s.dumpLogs("trackky-server")
		t.Fatalf(format, a...)
	}
	counts := func() (counts, error) {
		h, err := s.health()
		return h.Counts, err
	}
	post := func(body []byte) {
		t.Helper()
		r, err := s.sync(body, "", "")
		if err != nil || r.Code != 200 {
			fail("sync: %v %s", err, r)
		}
	}

	if err := s.waitHealth(90 * time.Second); err != nil {
		fail("server not reachable through Caddy: %v", err)
	}

	// The command backlog/docs/pi-setup.md gives for Caddy's root CA fingerprint must work.
	pem := s.mustDC(time.Minute, "exec", "-T", "caddy", "cat", "/data/caddy/pki/authorities/local/root.crt")
	if fp, err := certFingerprint(pem); err != nil {
		t.Errorf("Caddy root CA fingerprint not readable: %v", err)
	} else if !regexp.MustCompile(`^([0-9A-F]{2}:){31}[0-9A-F]{2}$`).MatchString(fp) {
		t.Errorf("odd fingerprint %q", fp)
	}

	// Seed: the contract fixture (2 trackers, 2 events) plus a tracker with 60 events.
	post(readContract(t, "sync_request.json"))
	post(seedRequest(60))
	before, err := counts()
	if want := (counts2(2, 62, 2)); err != nil || before != want {
		fail("seeded counts = %+v (%v), want %+v", before, err, want)
	}

	// Backup creates a copy, prunes to BACKUP_KEEP, logs a timestamped result.
	s.tools("touch /backups/trackky-20200101T000000Z.db /backups/trackky-20200102T000000Z.db /backups/trackky-20200103T000000Z.db")
	out, err := s.trk("", []string{"BACKUP_KEEP=2"}, "backup")
	if err != nil {
		fail("trk backup: %v\n%s", err, out)
	}
	if !regexp.MustCompile(`(?m)^\d{4}-\d{2}-\d{2}T[0-9:]+Z backup ok: trackky-[0-9TZ]+\.db$`).MatchString(out) {
		t.Errorf("backup did not log a timestamped result:\n%s", out)
	}
	list := strings.Fields(s.tools("ls -1 /backups"))
	if len(list) != 2 {
		t.Errorf("pruned to %d copies, want the newest 2: %v", len(list), list)
	}
	name := ""
	for _, f := range list {
		if strings.Contains(f, "20200101") || strings.Contains(f, "20200102") {
			t.Errorf("old copy %s was not pruned", f)
		}
		if !strings.Contains(f, "20200103") {
			name = f
		}
	}
	if !regexp.MustCompile(`^trackky-2\d+T\d+Z\.db$`).MatchString(name) {
		fail("new backup not present: %v", list)
	}
	if c, err := counts(); err != nil || c != before {
		t.Errorf("server affected by the backup: %+v (%v)", c, err)
	}

	// Backup fails (non-zero, "backup FAILED") when the server is not running.
	s.mustDC(time.Minute, "stop", "trackky-server")
	if out, err := s.trk("", nil, "backup"); err == nil || !strings.Contains(out, "backup FAILED") {
		t.Errorf("backup with the server down should fail with 'backup FAILED'; err=%v out=%s", err, out)
	}
	s.mustDC(time.Minute, "start", "trackky-server")
	if err := s.waitHealth(90 * time.Second); err != nil {
		fail("server did not come back: %v", err)
	}

	// A bad BACKUP_KEEP is rejected before anything runs.
	if out, err := s.trk("", []string{"BACKUP_KEEP=0"}, "backup"); err == nil || !strings.Contains(out, "BACKUP_KEEP") {
		t.Errorf("BACKUP_KEEP=0 should be rejected; err=%v out=%s", err, out)
	}

	// Restore failure paths leave the live DB alone.
	junk := filepath.Join(s.dir, "junk.db")
	if err := os.WriteFile(junk, []byte("not a database"), 0o600); err != nil {
		t.Fatal(err)
	}
	for label, c := range map[string]struct {
		stdin string
		args  []string
	}{
		"a missing backup":        {"", []string{"restore", "--yes", "trackky-does-not-exist.db"}},
		"a non-SQLite file":       {"", []string{"restore", "--yes", junk}},
		"a missing argument":      {"", []string{"restore"}},
		"an unconfirmed restore":  {"no\n", []string{"restore", name}},
		"a path-traversal name":   {"", []string{"restore", "--yes", "../data/trackky.db"}},
		"a name with a directory": {"", []string{"restore", "--yes", "x/y.db"}},
	} {
		if out, err := s.trk(c.stdin, nil, c.args...); err == nil {
			t.Errorf("restore should reject %s, but succeeded:\n%s", label, out)
		}
	}
	if c, err := counts(); err != nil || c != before {
		t.Errorf("failed restores changed the live data: %+v (%v)", c, err)
	}

	deleteDB := func() {
		t.Helper()
		s.mustDC(time.Minute, "stop", "trackky-server")
		s.tools("rm -f /data/trackky.db /data/trackky.db-wal /data/trackky.db-shm")
		s.mustDC(time.Minute, "start", "trackky-server")
		if err := s.waitHealth(90 * time.Second); err != nil {
			fail("server did not restart after deleting the DB: %v", err)
		}
		if c, err := counts(); err != nil || c != (counts2(0, 0, 0)) {
			fail("server did not come up empty: %+v (%v)", c, err)
		}
	}

	// Delete the DB, restore from the backups volume.
	deleteDB()
	out, err = s.trk("", nil, "restore", "--yes", name)
	if err != nil {
		fail("restore from the volume: %v\n%s", err, out)
	}
	if !strings.Contains(out, "restore ok") {
		t.Errorf("restore did not log a result:\n%s", out)
	}
	if c, err := counts(); err != nil || c != before {
		fail("counts after restore = %+v (%v), want %+v", c, err, before)
	}
	if h, err := s.health(); err != nil || !h.DBOK {
		t.Errorf("restored database not healthy: %+v (%v)", h, err)
	}

	// Again, from a file on the host (e.g. copied off the Pi).
	hostCopy := filepath.Join(s.dir, "host-copy.db")
	s.mustDC(time.Minute, "cp", "trackky-server:/backups/"+name, hostCopy)
	deleteDB()
	if out, err = s.trk("", nil, "restore", "--yes", hostCopy); err != nil {
		fail("restore from a host file: %v\n%s", err, out)
	}
	if c, err := counts(); err != nil || c != before {
		fail("counts after host-file restore = %+v (%v), want %+v", c, err, before)
	}

	// Sync still works on the restored DB (writable, not read-only).
	post(readContract(t, "sync_request.json"))
}

func counts2(trackers, events, syncLog int) counts {
	return counts{Trackers: trackers, Events: events, SyncLog: syncLog}
}
