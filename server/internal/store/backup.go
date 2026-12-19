package store

import (
	"context"
	"errors"
	"fmt"
	"os"
)

// ErrBackupExists is returned by Backup when the target path already exists.
var ErrBackupExists = errors.New("backup target already exists")

// Backup writes a consistent, compacted copy of the database to path using VACUUM INTO. It is
// safe while the server is running (WAL mode): the copy is one read snapshot, and writers are
// not blocked. The copy is written to path+".partial" and renamed only when complete, so a
// failed backup never leaves a file under the final name. An existing path is an error.
func (s *Store) Backup(ctx context.Context, path string) error {
	if path == "" {
		return errors.New("backup: empty path")
	}
	if _, err := os.Lstat(path); err == nil {
		return fmt.Errorf("backup %q: %w", path, ErrBackupExists)
	} else if !errors.Is(err, os.ErrNotExist) {
		return fmt.Errorf("backup %q: %w", path, err)
	}
	tmp := path + ".partial"
	_ = os.Remove(tmp)
	if _, err := s.db.ExecContext(ctx, "VACUUM INTO ?", tmp); err != nil {
		_ = os.Remove(tmp)
		return fmt.Errorf("backup %q: %w", path, err)
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return fmt.Errorf("backup %q: %w", path, err)
	}
	return nil
}
