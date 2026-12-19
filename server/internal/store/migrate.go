package store

import (
	"context"
	"database/sql"
	"embed"
	"fmt"
	"sort"
	"strconv"
	"strings"
)

//go:embed migrations/*.sql
var migrationFS embed.FS

type migration struct {
	version int
	name    string
	sql     string
}

// loadMigrations reads the embedded NNN_name.sql files and checks the numbering is 1..N.
func loadMigrations() ([]migration, error) {
	entries, err := migrationFS.ReadDir("migrations")
	if err != nil {
		return nil, err
	}
	var out []migration
	for _, e := range entries {
		name := e.Name()
		numStr, rest, ok := strings.Cut(strings.TrimSuffix(name, ".sql"), "_")
		n, convErr := strconv.Atoi(numStr)
		if !ok || convErr != nil || !strings.HasSuffix(name, ".sql") {
			return nil, fmt.Errorf("bad migration file name %q (want NNN_name.sql)", name)
		}
		b, err := migrationFS.ReadFile("migrations/" + name)
		if err != nil {
			return nil, err
		}
		out = append(out, migration{version: n, name: rest, sql: string(b)})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].version < out[j].version })
	for i, m := range out {
		if m.version != i+1 {
			return nil, fmt.Errorf("migration numbering gap: expected %03d, found %03d", i+1, m.version)
		}
	}
	return out, nil
}

// LatestVersion is the schema version produced by all embedded migrations.
func LatestVersion() int {
	m, err := loadMigrations()
	if err != nil {
		panic(err) // embedded files are fixed at build time; covered by tests
	}
	return len(m)
}

// migrate applies embedded migrations with version <= upTo that are not yet applied, each in
// its own transaction, and returns the versions applied by this call.
func migrate(ctx context.Context, db *sql.DB, upTo int, nowFn func() string) ([]int, error) {
	migs, err := loadMigrations()
	if err != nil {
		return nil, err
	}
	if _, err := db.ExecContext(ctx, `CREATE TABLE IF NOT EXISTS schema_version (
		version    INTEGER PRIMARY KEY,
		name       TEXT NOT NULL,
		applied_at TEXT NOT NULL
	)`); err != nil {
		return nil, fmt.Errorf("create schema_version: %w", err)
	}
	var cur int
	if err := db.QueryRowContext(ctx, `SELECT COALESCE(MAX(version), 0) FROM schema_version`).Scan(&cur); err != nil {
		return nil, fmt.Errorf("read schema_version: %w", err)
	}
	if cur > len(migs) {
		return nil, fmt.Errorf("database schema version %d is newer than this server supports (%d); refusing to start", cur, len(migs))
	}
	var applied []int
	for _, m := range migs {
		if m.version <= cur || m.version > upTo {
			continue
		}
		if err := applyOne(ctx, db, m, nowFn()); err != nil {
			return applied, fmt.Errorf("migration %03d_%s: %w", m.version, m.name, err)
		}
		applied = append(applied, m.version)
	}
	return applied, nil
}

func applyOne(ctx context.Context, db *sql.DB, m migration, now string) error {
	tx, err := db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	if _, err := tx.ExecContext(ctx, m.sql); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO schema_version (version, name, applied_at) VALUES (?, ?, ?)`,
		m.version, m.name, now); err != nil {
		return err
	}
	return tx.Commit()
}
