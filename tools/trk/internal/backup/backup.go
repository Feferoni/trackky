// Package backup creates and restores backups of the trackky SQLite database in the compose
// stack: the server binary does the consistent copy (VACUUM INTO) into the backups volume, a
// one-shot "tools" container verifies and prunes, and restore copies a backup into the data volume.
package backup

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"

	"trackky/tools/trk/internal/stack"
)

// DefaultKeep is how many backups are kept when BACKUP_KEEP is unset.
const DefaultKeep = 14

// Config is what Backup and Restore need.
type Config struct {
	Stack stack.Stack
	Keep  int
	Now   func() time.Time
	Out   io.Writer
	In    io.Reader
	Sleep func(time.Duration)
}

// ParseKeep validates a BACKUP_KEEP value: a positive integer. Empty means DefaultKeep.
func ParseKeep(s string) (int, error) {
	if s == "" {
		return DefaultKeep, nil
	}
	n, err := strconv.Atoi(s)
	if err != nil || n < 1 || strings.TrimLeft(s, "0123456789") != "" {
		return 0, fmt.Errorf("BACKUP_KEEP must be a positive integer, got %q", s)
	}
	return n, nil
}

func (c *Config) logf(format string, a ...any) {
	fmt.Fprintf(c.Out, "%s %s\n", c.now().UTC().Format("2006-01-02T15:04:05Z"), fmt.Sprintf(format, a...))
}

func (c *Config) now() time.Time {
	if c.Now != nil {
		return c.Now()
	}
	return time.Now()
}

// Name is the file name of a backup taken at t.
func Name(t time.Time) string { return "trackky-" + t.UTC().Format("20060102T150405Z") + ".db" }

// tools runs a shell snippet in the one-shot tools service (data at /data, backups at /backups).
func (c *Config) tools(ctx context.Context, extra []string, script string) (string, error) {
	args := []string{"run", "--rm", "--no-deps", "-T"}
	args = append(args, extra...)
	args = append(args, "tools", script)
	res, err := c.Stack.Run(ctx, args...)
	return res.Stdout, err
}

// Backup takes one backup and prunes the volume to the newest Keep copies.
func (c *Config) Backup(ctx context.Context) error {
	if c.Keep < 1 {
		return errors.New("backup FAILED: BACKUP_KEEP must be a positive integer")
	}
	name := Name(c.now())
	c.logf("backup starting: %s", name)
	if _, err := c.Stack.Run(ctx, "exec", "-T", "trackky-server", "/trackky-server", "-backup", "/backups/"+name); err != nil {
		return fmt.Errorf("backup FAILED: server -backup returned an error (is trackky-server running?): %w", err)
	}
	// Check the copy: non-empty and a SQLite file. Then prune (keep the newest Keep).
	script := fmt.Sprintf(`
set -eu
f=/backups/%[1]s
[ -s "$f" ] || { echo 'backup file missing or empty' >&2; exit 1; }
[ "$(head -c 15 "$f")" = 'SQLite format 3' ] || { echo 'backup is not a SQLite file' >&2; exit 1; }
ls -1 /backups/trackky-*.db | sort | awk -v k=%[2]d '{a[NR]=$0} END {for (i = 1; i <= NR - k; i++) print a[i]}' | while read -r old; do
  echo "pruned $old"; rm -f -- "$old"
done
echo "kept $(ls -1 /backups/trackky-*.db | wc -l) backup(s), newest $f ($(wc -c < "$f") bytes)"
`, name, c.Keep)
	out, err := c.tools(ctx, nil, script)
	fmt.Fprint(c.Out, out)
	if err != nil {
		return fmt.Errorf("backup FAILED: verification or pruning failed: %w", err)
	}
	c.logf("backup ok: %s", name)
	return nil
}

var nameRe = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]*$`)

// Restore replaces the live database with a backup: src is a .db file on this machine or the
// name of a file in the backups volume. Unless yes is set it asks for confirmation first.
func (c *Config) Restore(ctx context.Context, src string, yes bool) error {
	if src == "" {
		return errors.New("usage: trk restore [--yes] <backup file or name>")
	}
	var extra []string
	var from, desc string
	if fi, err := os.Stat(src); err == nil && fi.Mode().IsRegular() {
		abs, err := filepath.Abs(src)
		if err != nil {
			return err
		}
		if strings.ContainsAny(abs, ":\n") {
			return fmt.Errorf("restore FAILED: %q contains a character docker cannot mount", abs)
		}
		extra = []string{"-v", abs + ":/restore/backup.db:ro"}
		from, desc = "/restore/backup.db", abs
	} else {
		if !nameRe.MatchString(src) || strings.Contains(src, "..") {
			return fmt.Errorf("restore FAILED: %q is neither a file nor a plain name in the backups volume", src)
		}
		from, desc = "/backups/"+src, "backups volume: "+src
	}
	// Validate before touching anything.
	check := fmt.Sprintf(`
[ -s '%[1]s' ] || { echo 'backup not found or empty' >&2; exit 1; }
[ "$(head -c 15 '%[1]s')" = 'SQLite format 3' ] || { echo 'not a SQLite database' >&2; exit 1; }
`, from)
	if _, err := c.tools(ctx, extra, check); err != nil {
		return fmt.Errorf("restore FAILED: cannot use backup (%s): %w", desc, err)
	}
	if !yes {
		fmt.Fprintf(c.Out, "This replaces the live trackky database with %s.\nThe server is stopped meanwhile. Type \"yes\" to continue: ", desc)
		var answer string
		if c.In != nil {
			answer, _ = bufio.NewReader(c.In).ReadString('\n')
		}
		if strings.TrimSpace(answer) != "yes" {
			return errors.New("aborted")
		}
	}
	c.logf("restore: stopping trackky-server")
	if _, err := c.Stack.Run(ctx, "stop", "trackky-server"); err != nil {
		return fmt.Errorf("restore FAILED: stopping the server: %w", err)
	}
	c.logf("restore: copying %s into the data volume", desc)
	cp := fmt.Sprintf(`
set -eu
cp '%s' /data/trackky.db.restoring
rm -f /data/trackky.db-wal /data/trackky.db-shm
mv /data/trackky.db.restoring /data/trackky.db
`, from)
	if _, err := c.tools(ctx, extra, cp); err != nil {
		return fmt.Errorf("restore FAILED: copy failed (server left stopped; fix and run: docker compose start trackky-server): %w", err)
	}
	c.logf("restore: starting trackky-server")
	if _, err := c.Stack.Run(ctx, "start", "trackky-server"); err != nil {
		return fmt.Errorf("restore FAILED: starting the server: %w", err)
	}
	for i := 0; i < 60; i++ {
		if _, err := c.Stack.Run(ctx, "exec", "-T", "trackky-server", "/trackky-server", "-healthcheck"); err == nil {
			c.logf("restore ok: server healthy with %s", desc)
			return nil
		}
		if c.Sleep != nil {
			c.Sleep(time.Second)
		} else {
			time.Sleep(time.Second)
		}
	}
	return errors.New("restore FAILED: server did not become healthy within 60 s (see: docker compose logs trackky-server)")
}
