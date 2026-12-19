package store

import (
	"context"
	"database/sql"
	"path/filepath"
	"reflect"
	"strings"
	"testing"

	"github.com/feferoni/trackky/server/internal/clock"
)

func dumpSchema(t *testing.T, db *sql.DB) []string {
	t.Helper()
	rows, err := db.Query(`SELECT type || '|' || name || '|' || tbl_name || '|' || COALESCE(sql, '') FROM sqlite_master ORDER BY type, name`)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = rows.Close() }()
	var out []string
	for rows.Next() {
		var s string
		if err := rows.Scan(&s); err != nil {
			t.Fatal(err)
		}
		out = append(out, s)
	}
	return out
}

func TestMigrationsFreshAndFromEveryPreviousVersionConverge(t *testing.T) {
	ctx := context.Background()
	clk := clock.NewFake(testNow)
	fresh, err := Open(ctx, filepath.Join(t.TempDir(), "fresh.db"), clk)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = fresh.Close() }()
	want := dumpSchema(t, fresh.db)
	if got := fresh.Applied(); len(got) != LatestVersion() {
		t.Fatalf("fresh applied %v, want %d migrations", got, LatestVersion())
	}

	for v := 0; v < LatestVersion(); v++ {
		t.Run("from_v"+string(rune('0'+v)), func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "old.db")
			old, err := openAt(ctx, path, clk, v)
			if err != nil {
				t.Fatal(err)
			}
			if len(old.Applied()) != v {
				t.Fatalf("applied %v, want %d", old.Applied(), v)
			}
			_ = old.Close()
			up, err := Open(ctx, path, clk)
			if err != nil {
				t.Fatal(err)
			}
			defer func() { _ = up.Close() }()
			if len(up.Applied()) != LatestVersion()-v {
				t.Fatalf("upgrade applied %v, want %d", up.Applied(), LatestVersion()-v)
			}
			if got := dumpSchema(t, up.db); !reflect.DeepEqual(got, want) {
				t.Fatalf("schema differs from fresh DB:\n got: %v\nwant: %v", got, want)
			}
		})
	}
}

func TestReopenAppliesNothing(t *testing.T) {
	s, path := newStore(t)
	_ = s.Close()
	s2, err := Open(context.Background(), path, clock.NewFake(testNow))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = s2.Close() }()
	if len(s2.Applied()) != 0 {
		t.Fatalf("second open applied %v", s2.Applied())
	}
	if h := s2.Health(context.Background()); h.SchemaVersion != LatestVersion() || !h.DBOK {
		t.Fatalf("health = %+v", h)
	}
}

func TestOpenRefusesNewerSchema(t *testing.T) {
	s, path := newStore(t)
	if _, err := s.db.Exec(`INSERT INTO schema_version (version, name, applied_at) VALUES (999, 'future', 'x')`); err != nil {
		t.Fatal(err)
	}
	_ = s.Close()
	_, err := Open(context.Background(), path, clock.NewFake(testNow))
	if err == nil || !strings.Contains(err.Error(), "newer") {
		t.Fatalf("err = %v, want 'newer than this server supports'", err)
	}
}

func TestOpenBadPath(t *testing.T) {
	_, err := Open(context.Background(), filepath.Join(t.TempDir(), "no", "such", "dir", "x.db"), clock.NewFake(testNow))
	if err == nil {
		t.Fatal("expected error for unwritable path")
	}
}

func TestLoadMigrationsNumbering(t *testing.T) {
	m, err := loadMigrations()
	if err != nil {
		t.Fatal(err)
	}
	if len(m) < 2 {
		t.Fatalf("expected at least 2 migrations, got %d", len(m))
	}
}
