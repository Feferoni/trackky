package store

import (
	"context"
	"fmt"
	"log/slog"
	"time"

	"github.com/feferoni/trackky/server/internal/model"
)

// PurgeResult counts the rows physically removed by PurgeTombstones.
type PurgeResult struct {
	Trackers int64
	Events   int64
}

// PurgeTombstones physically removes trackers and events that were tombstoned (deleted = 1)
// more than retention ago, judged by updated_at against the store clock. A purged tracker
// takes all of its events with it, so nothing of a deleted tracker remains. The cutoff is
// exclusive: a tombstone exactly retention old is kept.
func (s *Store) PurgeTombstones(ctx context.Context, retention time.Duration) (PurgeResult, error) {
	var res PurgeResult
	cutoff := model.FormatTime(s.clock.Now().Add(-retention))
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return res, fmt.Errorf("begin: %w", err)
	}
	defer func() { _ = tx.Rollback() }()
	r, err := tx.ExecContext(ctx, `DELETE FROM events WHERE
		(deleted = 1 AND updated_at < ?)
		OR tracker_id IN (SELECT id FROM trackers WHERE deleted = 1 AND updated_at < ?)`, cutoff, cutoff)
	if err != nil {
		return res, fmt.Errorf("purge events: %w", err)
	}
	res.Events, _ = r.RowsAffected()
	r, err = tx.ExecContext(ctx, `DELETE FROM trackers WHERE deleted = 1 AND updated_at < ?`, cutoff)
	if err != nil {
		return res, fmt.Errorf("purge trackers: %w", err)
	}
	res.Trackers, _ = r.RowsAffected()
	if err := tx.Commit(); err != nil {
		return res, fmt.Errorf("commit: %w", err)
	}
	return res, nil
}

// RunCleanup purges once immediately, then on every value received from ticks, until ctx is
// done. Errors are logged, never fatal, and it runs in its own goroutine so it cannot block
// sync (SQLite serializes writers; the purge transaction is short).
func (s *Store) RunCleanup(ctx context.Context, log *slog.Logger, retention time.Duration, ticks <-chan time.Time) {
	run := func() {
		res, err := s.PurgeTombstones(ctx, retention)
		if err != nil {
			log.Error("tombstone cleanup failed", "error", err.Error())
			return
		}
		log.Info("tombstone cleanup", "retention_days", int(retention/(24*time.Hour)),
			"trackers_removed", res.Trackers, "events_removed", res.Events)
		icons, err := s.PurgeIcons(ctx, IconGrace)
		if err != nil {
			log.Error("icon cleanup failed", "error", err.Error())
			return
		}
		log.Info("icon cleanup", "icons_removed", icons)
	}
	run()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticks:
			run()
		}
	}
}
