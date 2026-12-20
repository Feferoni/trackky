package store

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"time"

	"github.com/feferoni/trackky/server/internal/model"
)

// ErrIconNotFound is returned by GetIcon when no icon has that key.
var ErrIconNotFound = errors.New("icon not found")

// IconGrace is how long an unreferenced icon is kept: an app uploads an icon right after the sync
// that carried its tracker, so a young icon without a tracker is only a race, not garbage.
const IconGrace = 24 * time.Hour

// PutIcon stores png under key unless the key exists already (content-addressed, so the bytes
// would be the same). It reports whether a row was created.
func (s *Store) PutIcon(ctx context.Context, key string, png []byte) (bool, error) {
	r, err := s.db.ExecContext(ctx, `INSERT INTO icons (key, png, created_at) VALUES (?, ?, ?)
		ON CONFLICT (key) DO NOTHING`,
		key, png, model.FormatTime(s.clock.Now()))
	if err != nil {
		return false, fmt.Errorf("store icon: %w", err)
	}
	n, _ := r.RowsAffected()
	return n == 1, nil
}

// GetIcon returns the stored PNG, or ErrIconNotFound.
func (s *Store) GetIcon(ctx context.Context, key string) ([]byte, error) {
	var png []byte
	err := s.db.QueryRowContext(ctx, `SELECT png FROM icons WHERE key = ?`, key).Scan(&png)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, ErrIconNotFound
	}
	if err != nil {
		return nil, fmt.Errorf("read icon: %w", err)
	}
	return png, nil
}

// PurgeIcons deletes icons older than grace that no live (not deleted) tracker uses, and returns
// how many went.
func (s *Store) PurgeIcons(ctx context.Context, grace time.Duration) (int64, error) {
	cutoff := model.FormatTime(s.clock.Now().Add(-grace))
	r, err := s.db.ExecContext(ctx, `DELETE FROM icons WHERE created_at < ?
		AND key NOT IN (SELECT icon FROM trackers WHERE deleted = 0)`, cutoff)
	if err != nil {
		return 0, fmt.Errorf("purge icons: %w", err)
	}
	n, _ := r.RowsAffected()
	return n, nil
}
