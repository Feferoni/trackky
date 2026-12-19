// Package store persists trackers, events and the sync log in SQLite.
package store

import (
	"context"
	"database/sql"
	"fmt"
	"net/url"

	_ "modernc.org/sqlite" // pure-Go SQLite driver

	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/model"
)

// DefaultPageSize is the maximum number of changed rows (per kind) returned by one sync.
const DefaultPageSize = 5000

// Store is the SQLite-backed repository.
type Store struct {
	db       *sql.DB
	clock    clock.Clock
	applied  []int
	pageSize int
}

func dsn(path string) string {
	q := url.Values{}
	q.Add("_pragma", "busy_timeout(5000)")
	q.Add("_pragma", "foreign_keys(1)")
	q.Add("_pragma", "journal_mode(WAL)")
	q.Add("_pragma", "synchronous(NORMAL)")
	q.Set("_txlock", "immediate")
	u := url.URL{Path: path}
	return "file:" + u.EscapedPath() + "?" + q.Encode()
}

// Open opens (creating if needed) the database at path and applies all migrations.
func Open(ctx context.Context, path string, clk clock.Clock) (*Store, error) {
	return openAt(ctx, path, clk, LatestVersion())
}

func openAt(ctx context.Context, path string, clk clock.Clock, upTo int) (*Store, error) {
	db, err := sql.Open("sqlite", dsn(path))
	if err != nil {
		return nil, fmt.Errorf("open database %q: %w", path, err)
	}
	if err := db.PingContext(ctx); err != nil {
		_ = db.Close()
		return nil, fmt.Errorf("open database %q: %w", path, err)
	}
	applied, err := migrate(ctx, db, upTo, func() string { return model.FormatTime(clk.Now()) })
	if err != nil {
		_ = db.Close()
		return nil, err
	}
	return &Store{db: db, clock: clk, applied: applied, pageSize: DefaultPageSize}, nil
}

// Close closes the database.
func (s *Store) Close() error { return s.db.Close() }

// Applied returns the migration versions applied when the store was opened.
func (s *Store) Applied() []int { return append([]int(nil), s.applied...) }

// Health summarizes database state for GET /api/health.
type Health struct {
	SchemaVersion int
	DBOK          bool
	Trackers      int64
	Events        int64
	SyncLog       int64
}

// Health pings the database and counts rows. Errors yield DBOK=false.
func (s *Store) Health(ctx context.Context) Health {
	h := Health{}
	if err := s.db.PingContext(ctx); err != nil {
		return h
	}
	err := s.db.QueryRowContext(ctx, `SELECT
		(SELECT COALESCE(MAX(version), 0) FROM schema_version),
		(SELECT COUNT(*) FROM trackers WHERE deleted = 0),
		(SELECT COUNT(*) FROM events WHERE deleted = 0),
		(SELECT COUNT(*) FROM sync_log)`).Scan(&h.SchemaVersion, &h.Trackers, &h.Events, &h.SyncLog)
	h.DBOK = err == nil
	return h
}

// SyncLogEntry is one row of sync_log.
type SyncLogEntry struct {
	ReceivedAt    string
	RequestID     string
	DeviceID      string // empty when unknown (e.g. the body could not be parsed)
	ClientVersion string
	TrackersIn    int
	EventsIn      int
	Inserted      int
	Updated       int
	Result        string // "ok" or "error"
	ErrorCode     string
	DurationMS    int64
}

// LogSync appends one sync_log row.
func (s *Store) LogSync(ctx context.Context, e SyncLogEntry) error {
	var dev, code any
	if e.DeviceID != "" {
		dev = e.DeviceID
	}
	if e.ErrorCode != "" {
		code = e.ErrorCode
	}
	_, err := s.db.ExecContext(ctx, `INSERT INTO sync_log
		(received_at, request_id, device_id, client_version, trackers_in, events_in, inserted, updated, result, error_code, duration_ms)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		e.ReceivedAt, e.RequestID, dev, e.ClientVersion, e.TrackersIn, e.EventsIn, e.Inserted, e.Updated, e.Result, code, e.DurationMS)
	return err
}
