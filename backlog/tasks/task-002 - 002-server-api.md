---
id: TASK-002
title: 002 server-api
status: Done
assignee: []
created_date: '2026-12-20T13:54:54Z'
updated_date: '2026-12-20T13:57:59Z'
field_updated_at:
  labels: '2026-12-20T13:57:59.216Z'
  content: '2026-12-20T13:57:59.434Z'
labels:
  - server
  - docs
dependencies:
  - TASK-001
references:
  - docs/tasks/002-server-api.md
ordinal: 87000
workflow_history:
  - at: '2026-12-20T13:54:54Z'
    status: Done
  - at: '2026-12-20T13:57:59Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
A Go HTTP server that stores trackers and events from the phone in SQLite via an idempotent
sync endpoint, with health reporting, structured logging and request tracing.

### Scope
- In: `server/**`, `docs/api.md`, `contract/*.json`.
- Out: Dockerfile and compose (003), Grafana (004), Android (005+).

### Design
- Module `github.com/feferoni/trackky/server`, `go 1.27`, `cmd/trackky-server/main.go`,
  packages under `internal/` (config, store, api, clock, logging). Pure-Go SQLite
  `modernc.org/sqlite`; WAL mode, `busy_timeout`, foreign keys on.
- Config from env: `LISTEN_ADDR` (default `:8080`), `DB_PATH`, `API_TOKEN` (required,
  >= 32 chars), `LOG_LEVEL`. Version/commit injected via `-ldflags`.
- Schema (embedded, versioned migrations, `schema_version` table):
  - `trackers(id TEXT PK uuid, name, icon, color, sort_order, archived, created_at, updated_at, device_id)`
  - `events(id TEXT PK uuid, tracker_id FK, timestamp_utc, utc_offset_minutes, source, deleted, created_at, updated_at, device_id, server_seq)`
  - `sync_log(id, received_at, request_id, device_id, client_version, events_in, inserted, updated, result, error_code, duration_ms)`
  - Views: `events_local` (non-deleted events with local datetime, date, hour, weekday),
    `daily_counts(tracker, date, count)`, `last_event_per_day(tracker, date, local_time)`.
    A local "day" runs from 00:00 to 24:00 in the event's own offset.
- Endpoints:
  - `GET /api/health` (no auth): `{status, version, commit, schema_version, db_ok, counts}`.
  - `POST /api/sync` (Bearer token): body `{device_id, trackers[], events[], since}`;
    upsert by id, last-write-wins on `updated_at` (ties: keep the existing row); response
    `{accepted_event_ids, accepted_tracker_ids, changes:{trackers, events}, cursor, request_id}`.
    The cursor is opaque and based on a monotonically increasing `server_seq`.
- Middleware: request ID (accept a valid incoming `X-Request-ID`, else generate one; echo it
  in the response header), slog access log, panic recovery -> 500 JSON, 1 MB body limit,
  constant-time token check, per-IP auth-failure rate limit, read/write/idle timeouts.
- Errors: `{error, code, request_id}`, codes such as `unauthorized`, `rate_limited`,
  `bad_request`, `validation_failed`, `payload_too_large`, `internal`.
- Validation: UUIDs, timestamp within [2020-01-01, now+1 day], offset within +/-14h, name 1-64
  chars, icon `[a-z0-9_]{1,64}`, color `#RRGGBB`, source in {app, widget, tile}, max 5000
  events per request.

### Verify
```
cd server && go vet ./... && go test -race ./... \
  && go test -run=^$ -fuzz=FuzzDecodeSync -fuzztime=30s ./internal/api \
  && (command -v staticcheck >/dev/null && staticcheck ./... || true) \
  && (command -v govulncheck >/dev/null && govulncheck ./... || true)
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 `docs/api.md` documents the endpoints, headers, error codes and conflict rules.
- [x] #2 `contract/` holds `sync_request.json`, `sync_response.json`, `error_*.json`; a Go test decodes and round-trips each one.
- [x] #3 Tests (table-driven, real temp SQLite, `httptest`, fake clock) — Happy-path sync; re-sending the same events inserts nothing new; updates (including soft delete) are applied; an older `updated_at` does not overwrite.
- [x] #4 Tests (table-driven, real temp SQLite, `httptest`, fake clock) — Cursor returns only rows changed since the last sync, including other devices' rows.
- [x] #5 Tests (table-driven, real temp SQLite, `httptest`, fake clock) — 401 for missing/wrong token, 429 after repeated failures, 413 over 1 MB, 400 for malformed JSON, 422 with field details for invalid values.
- [x] #6 Tests (table-driven, real temp SQLite, `httptest`, fake clock) — The request ID is echoed and logged; the token never appears in logs (capture the slog output and assert).
- [x] #7 Tests (table-driven, real temp SQLite, `httptest`, fake clock) — One `sync_log` row per attempt, including failures after authentication.
- [x] #8 Tests (table-driven, real temp SQLite, `httptest`, fake clock) — Migrations: a fresh DB and a DB at each previous version end at the same schema.
- [x] #9 Tests (table-driven, real temp SQLite, `httptest`, fake clock) — Views: midnight boundary, DST change in Europe/Stockholm, events with mixed offsets, and the last event of a day being at 23:59 vs 00:01.
- [x] #10 Tests (table-driven, real temp SQLite, `httptest`, fake clock) — Fuzz target for request decoding and validation (runs for 30 s in Verify).
- [x] #11 Startup fails with a clear message when `API_TOKEN` is missing or short; the config log masks the token.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 57afb31
<!-- SECTION:FINAL_SUMMARY:END -->
