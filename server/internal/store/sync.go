package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"

	"github.com/feferoni/trackky/server/internal/model"
)

// SyncInput is a validated sync request.
type SyncInput struct {
	DeviceID string
	Trackers []model.Tracker
	Events   []model.Event
	Since    int64 // decoded cursor; 0 = from the start
}

// SyncOutput is the result of applying a SyncInput.
type SyncOutput struct {
	AcceptedTrackerIDs []string
	AcceptedEventIDs   []string
	Trackers           []model.Tracker
	Events             []model.Event
	Cursor             int64
	HasMore            bool
	CursorReset        bool // Since was ahead of the server (e.g. DB restored); treated as 0
	Inserted           int
	Updated            int
}

// RefError reports a reference to a tracker that exists neither in the request nor in the DB.
type RefError struct {
	Field   string
	Message string
}

func (e *RefError) Error() string { return e.Field + ": " + e.Message }

// IsRefError reports whether err is (or wraps) a *RefError and returns it.
func IsRefError(err error) (*RefError, bool) {
	var re *RefError
	if errors.As(err, &re) {
		return re, true
	}
	return nil, false
}

type dbtx interface {
	QueryRowContext(ctx context.Context, q string, args ...any) *sql.Row
	QueryContext(ctx context.Context, q string, args ...any) (*sql.Rows, error)
	ExecContext(ctx context.Context, q string, args ...any) (sql.Result, error)
}

func nextSeq(ctx context.Context, tx dbtx) (int64, error) {
	var seq int64
	err := tx.QueryRowContext(ctx, `UPDATE server_state SET seq = seq + 1 WHERE id = 1 RETURNING seq`).Scan(&seq)
	return seq, err
}

// Sync applies the request atomically (all or nothing) with last-write-wins on updated_at
// and returns the rows changed since in.Since.
func (s *Store) Sync(ctx context.Context, in SyncInput) (SyncOutput, error) {
	var out SyncOutput
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return out, fmt.Errorf("begin: %w", err)
	}
	defer func() { _ = tx.Rollback() }()

	var seqBefore int64
	if err := tx.QueryRowContext(ctx, `SELECT seq FROM server_state WHERE id = 1`).Scan(&seqBefore); err != nil {
		return out, fmt.Errorf("read seq: %w", err)
	}
	since := in.Since
	if since > seqBefore {
		since = 0
		out.CursorReset = true
	}

	out.AcceptedTrackerIDs = []string{}
	out.AcceptedEventIDs = []string{}
	var staleTrackers, staleEvents []string
	seen := map[string]bool{}

	for _, t := range in.Trackers {
		if !seen["t"+t.ID] {
			seen["t"+t.ID] = true
			out.AcceptedTrackerIDs = append(out.AcceptedTrackerIDs, t.ID)
		}
		var existing string
		var existingDeleted int
		err := tx.QueryRowContext(ctx, `SELECT updated_at, deleted FROM trackers WHERE id = ?`, t.ID).Scan(&existing, &existingDeleted)
		switch {
		case errors.Is(err, sql.ErrNoRows):
			seq, err := nextSeq(ctx, tx)
			if err != nil {
				return out, err
			}
			fieldsJSON, formulaJSON, err := costColumns(t)
			if err != nil {
				return out, err
			}
			if _, err := tx.ExecContext(ctx, `INSERT INTO trackers
				(id, name, icon, color, sort_order, archived, deleted, created_at, updated_at, device_id, server_seq, fields, cost_formula)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
				t.ID, t.Name, t.Icon, t.Color, t.SortOrder, b2i(t.Archived), b2i(t.Deleted), t.CreatedAt, t.UpdatedAt, in.DeviceID, seq, fieldsJSON, formulaJSON); err != nil {
				return out, fmt.Errorf("insert tracker: %w", err)
			}
			out.Inserted++
			if t.Deleted {
				if err := cascadeDelete(ctx, tx, t, in.DeviceID); err != nil {
					return out, err
				}
			}
		case err != nil:
			return out, fmt.Errorf("select tracker: %w", err)
		case existingDeleted != 0:
			// A tombstone is final: a non-deleted write (however new) or an older one is ignored
			// and the stored tombstone goes back so the client converges. A repeated tombstone
			// (equal or newer) changes nothing.
			if !t.Deleted || t.UpdatedAt < existing {
				staleTrackers = append(staleTrackers, t.ID)
			}
		case t.UpdatedAt > existing:
			seq, err := nextSeq(ctx, tx)
			if err != nil {
				return out, err
			}
			if _, err := tx.ExecContext(ctx, `UPDATE trackers SET name = ?, icon = ?, color = ?, sort_order = ?,
				archived = ?, deleted = ?, updated_at = ?, device_id = ?, server_seq = ? WHERE id = ?`,
				t.Name, t.Icon, t.Color, t.SortOrder, b2i(t.Archived), b2i(t.Deleted), t.UpdatedAt, in.DeviceID, seq, t.ID); err != nil {
				return out, fmt.Errorf("update tracker: %w", err)
			}
			// Only explicit keys replace the stored fields and formula (old clients omit them).
			if t.FieldsPresent || t.FormulaPresent {
				fieldsJSON, formulaJSON, err := costColumns(t)
				if err != nil {
					return out, err
				}
				if t.FieldsPresent {
					if _, err := tx.ExecContext(ctx, `UPDATE trackers SET fields = ? WHERE id = ?`, fieldsJSON, t.ID); err != nil {
						return out, fmt.Errorf("update tracker fields: %w", err)
					}
				}
				if t.FormulaPresent {
					if _, err := tx.ExecContext(ctx, `UPDATE trackers SET cost_formula = ? WHERE id = ?`, formulaJSON, t.ID); err != nil {
						return out, fmt.Errorf("update tracker formula: %w", err)
					}
				}
			}
			out.Updated++
			if t.Deleted {
				if err := cascadeDelete(ctx, tx, t, in.DeviceID); err != nil {
					return out, err
				}
			}
		case t.UpdatedAt < existing:
			staleTrackers = append(staleTrackers, t.ID)
		}
		// equal updated_at: tie, keep the existing row
	}

	for i, e := range in.Events {
		var trackerDeleted int
		err := tx.QueryRowContext(ctx, `SELECT deleted FROM trackers WHERE id = ?`, e.TrackerID).Scan(&trackerDeleted)
		if errors.Is(err, sql.ErrNoRows) {
			return out, &RefError{Field: fmt.Sprintf("events[%d].tracker_id", i), Message: "unknown tracker (send it in trackers[] or sync it first)"}
		} else if err != nil {
			return out, fmt.Errorf("check tracker: %w", err)
		}
		if trackerDeleted != 0 {
			e.Deleted = true // events of a deleted tracker are tombstones too
		}
		if !seen["e"+e.ID] {
			seen["e"+e.ID] = true
			out.AcceptedEventIDs = append(out.AcceptedEventIDs, e.ID)
		}
		var existing string
		err = tx.QueryRowContext(ctx, `SELECT updated_at FROM events WHERE id = ?`, e.ID).Scan(&existing)
		switch {
		case errors.Is(err, sql.ErrNoRows):
			seq, err := nextSeq(ctx, tx)
			if err != nil {
				return out, err
			}
			if _, err := tx.ExecContext(ctx, `INSERT INTO events
				(id, tracker_id, timestamp_utc, utc_offset_minutes, source, deleted, created_at, updated_at, device_id, server_seq, cost_micros, currency)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
				e.ID, e.TrackerID, e.TimestampUTC, e.UTCOffsetMinutes, e.Source, b2i(e.Deleted), e.CreatedAt, e.UpdatedAt, in.DeviceID, seq, e.CostMicros, e.Currency); err != nil {
				return out, fmt.Errorf("insert event: %w", err)
			}
			out.Inserted++
		case err != nil:
			return out, fmt.Errorf("select event: %w", err)
		case e.UpdatedAt > existing:
			seq, err := nextSeq(ctx, tx)
			if err != nil {
				return out, err
			}
			if _, err := tx.ExecContext(ctx, `UPDATE events SET tracker_id = ?, timestamp_utc = ?, utc_offset_minutes = ?,
				source = ?, deleted = ?, updated_at = ?, device_id = ?, server_seq = ? WHERE id = ?`,
				e.TrackerID, e.TimestampUTC, e.UTCOffsetMinutes, e.Source, b2i(e.Deleted), e.UpdatedAt, in.DeviceID, seq, e.ID); err != nil {
				return out, fmt.Errorf("update event: %w", err)
			}
			if e.CostPresent { // an old client's update keeps the stored cost
				if _, err := tx.ExecContext(ctx, `UPDATE events SET cost_micros = ?, currency = ? WHERE id = ?`, e.CostMicros, e.Currency, e.ID); err != nil {
					return out, fmt.Errorf("update event cost: %w", err)
				}
			}
			out.Updated++
		case e.UpdatedAt < existing:
			staleEvents = append(staleEvents, e.ID)
		}
	}

	var seqAfter int64
	if err := tx.QueryRowContext(ctx, `SELECT seq FROM server_state WHERE id = 1`).Scan(&seqAfter); err != nil {
		return out, fmt.Errorf("read seq: %w", err)
	}

	trs, err := queryTrackers(ctx, tx, `WHERE server_seq > ? AND server_seq <= ? ORDER BY server_seq LIMIT ?`, since, seqBefore, s.pageSize+1)
	if err != nil {
		return out, err
	}
	evs, err := queryEvents(ctx, tx, `WHERE server_seq > ? AND server_seq <= ? ORDER BY server_seq LIMIT ?`, since, seqBefore, s.pageSize+1)
	if err != nil {
		return out, err
	}
	cutoff := seqBefore
	if len(trs) > s.pageSize {
		cutoff = min(cutoff, trs[s.pageSize-1].seq)
		out.HasMore = true
	}
	if len(evs) > s.pageSize {
		cutoff = min(cutoff, evs[s.pageSize-1].seq)
		out.HasMore = true
	}
	inPage := map[string]bool{}
	out.Trackers = []model.Tracker{}
	for _, r := range trs {
		if r.seq <= cutoff {
			out.Trackers = append(out.Trackers, r.Tracker)
			inPage[r.ID] = true
		}
	}
	out.Events = []model.Event{}
	for _, r := range evs {
		if r.seq <= cutoff {
			out.Events = append(out.Events, r.Event)
			inPage[r.ID] = true
		}
	}
	// Rows the client sent with an older updated_at lost the conflict: send the winner back.
	for _, id := range staleTrackers {
		if inPage[id] {
			continue
		}
		inPage[id] = true
		rows, err := queryTrackers(ctx, tx, `WHERE id = ?`, id)
		if err != nil {
			return out, err
		}
		for _, r := range rows {
			out.Trackers = append(out.Trackers, r.Tracker)
		}
	}
	for _, id := range staleEvents {
		if inPage[id] {
			continue
		}
		inPage[id] = true
		rows, err := queryEvents(ctx, tx, `WHERE id = ?`, id)
		if err != nil {
			return out, err
		}
		for _, r := range rows {
			out.Events = append(out.Events, r.Event)
		}
	}
	if out.HasMore {
		out.Cursor = cutoff
	} else {
		out.Cursor = seqAfter
	}
	if err := tx.Commit(); err != nil {
		return out, fmt.Errorf("commit: %w", err)
	}
	return out, nil
}

type trackerRow struct {
	model.Tracker
	seq int64
}

type eventRow struct {
	model.Event
	seq int64
}

func queryTrackers(ctx context.Context, tx dbtx, where string, args ...any) ([]trackerRow, error) {
	rows, err := tx.QueryContext(ctx, `SELECT id, name, icon, color, sort_order, archived, deleted, created_at, updated_at, device_id, server_seq, fields, cost_formula FROM trackers `+where, args...)
	if err != nil {
		return nil, fmt.Errorf("query trackers: %w", err)
	}
	defer func() { _ = rows.Close() }()
	var out []trackerRow
	for rows.Next() {
		var r trackerRow
		var archived, deleted int
		var fieldsJSON string
		var formulaJSON sql.NullString
		if err := rows.Scan(&r.ID, &r.Name, &r.Icon, &r.Color, &r.SortOrder, &archived, &deleted, &r.CreatedAt, &r.UpdatedAt, &r.DeviceID, &r.seq, &fieldsJSON, &formulaJSON); err != nil {
			return nil, err
		}
		if err := json.Unmarshal([]byte(fieldsJSON), &r.Fields); err != nil {
			return nil, fmt.Errorf("stored fields of %s: %w", r.ID, err)
		}
		if r.Fields == nil {
			r.Fields = []model.Field{}
		}
		if formulaJSON.Valid {
			r.CostFormula = &model.Group{}
			if err := json.Unmarshal([]byte(formulaJSON.String), r.CostFormula); err != nil {
				return nil, fmt.Errorf("stored cost formula of %s: %w", r.ID, err)
			}
		}
		r.Archived = archived != 0
		r.Deleted = deleted != 0
		out = append(out, r)
	}
	return out, rows.Err()
}

func queryEvents(ctx context.Context, tx dbtx, where string, args ...any) ([]eventRow, error) {
	rows, err := tx.QueryContext(ctx, `SELECT id, tracker_id, timestamp_utc, utc_offset_minutes, source, deleted, created_at, updated_at, device_id, server_seq, cost_micros, currency FROM events `+where, args...)
	if err != nil {
		return nil, fmt.Errorf("query events: %w", err)
	}
	defer func() { _ = rows.Close() }()
	var out []eventRow
	for rows.Next() {
		var r eventRow
		var deleted int
		var micros sql.NullInt64
		var currency sql.NullString
		if err := rows.Scan(&r.ID, &r.TrackerID, &r.TimestampUTC, &r.UTCOffsetMinutes, &r.Source, &deleted, &r.CreatedAt, &r.UpdatedAt, &r.DeviceID, &r.seq, &micros, &currency); err != nil {
			return nil, err
		}
		if micros.Valid {
			r.CostMicros = &micros.Int64
		}
		if currency.Valid {
			r.Currency = &currency.String
		}
		r.Deleted = deleted != 0
		out = append(out, r)
	}
	return out, rows.Err()
}

// costColumns is the JSON text stored for a tracker's fields and cost formula: [] and NULL when absent.
func costColumns(t model.Tracker) (fields string, formula any, err error) {
	fs := t.Fields
	if fs == nil {
		fs = []model.Field{}
	}
	b, err := json.Marshal(fs)
	if err != nil {
		return "", nil, fmt.Errorf("encode fields: %w", err)
	}
	if t.CostFormula == nil {
		return string(b), nil, nil
	}
	fb, err := json.Marshal(t.CostFormula)
	if err != nil {
		return "", nil, fmt.Errorf("encode cost formula: %w", err)
	}
	return string(b), string(fb), nil
}

func b2i(b bool) int {
	if b {
		return 1
	}
	return 0
}

// cascadeDelete tombstones every live event of the (just tombstoned) tracker t, giving each a
// new server_seq so other devices receive them through a normal pull. The event's updated_at
// becomes the tracker's tombstone time unless the event is already newer.
func cascadeDelete(ctx context.Context, tx dbtx, t model.Tracker, deviceID string) error {
	rows, err := tx.QueryContext(ctx, `SELECT id, updated_at FROM events WHERE tracker_id = ? AND deleted = 0`, t.ID)
	if err != nil {
		return fmt.Errorf("cascade select: %w", err)
	}
	type ev struct{ id, updated string }
	var evs []ev
	for rows.Next() {
		var e ev
		if err := rows.Scan(&e.id, &e.updated); err != nil {
			_ = rows.Close()
			return err
		}
		evs = append(evs, e)
	}
	if err := rows.Close(); err != nil {
		return err
	}
	if err := rows.Err(); err != nil {
		return err
	}
	for _, e := range evs {
		seq, err := nextSeq(ctx, tx)
		if err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, `UPDATE events SET deleted = 1, updated_at = ?, device_id = ?, server_seq = ? WHERE id = ?`,
			max(e.updated, t.UpdatedAt), deviceID, seq, e.id); err != nil {
			return fmt.Errorf("cascade update: %w", err)
		}
	}
	return nil
}
