# 018 server-tracker-delete

## Goal
Let a tracker be deleted for good: the sync API carries a tracker tombstone, the server hides the
tracker and all its events from Grafana immediately, and a nightly cleanup removes tombstoned rows
(trackers and events) after a retention period, so nothing of a deleted tracker remains.

## Scope
- In: `server/**` (new migration `003_*.sql`, store, api, model, tests), `docs/api.md`, `contract/*.json`
  (new or updated fixtures), `deploy/grafana/dashboards/trackky.json` only if a query reads `trackers`
  without the new filter.
- Out: `android/` (the app side is task 020), Caddy, compose services. If the API change needs
  something else out of scope, stop and report.

## Acceptance criteria
- Trackers get `deleted` (boolean, omitted = false), with the same tombstone semantics as events:
  deleting is an update with `deleted: true` and a newer `updated_at`, merged last-write-wins; a
  tombstone is final (a later non-deleted write for the same id is rejected or ignored, documented
  and tested; pick one and document it in `docs/api.md`).
- Receiving a tracker tombstone also tombstones all of that tracker's events in the same
  transaction (with new `server_seq`), so other devices learn about them through normal pull.
- Pull returns tracker tombstones with `deleted: true`. `/api/health` counts exclude deleted trackers.
- Views (`events_local`, `daily_counts`, `last_event_per_day`) and any Grafana query exclude deleted
  trackers and their events.
- Cleanup: rows tombstoned longer than `TOMBSTONE_RETENTION_DAYS` (default 30, validated, masked config
  output unchanged otherwise) are deleted. Runs once at startup and every 24 h on an injected clock/ticker,
  logs how many rows it removed, never blocks sync. Documented in `docs/api.md` (a device offline longer than the
  retention may resurrect nothing: its pushes for a purged id are treated as new rows; document this).
- Migration `003` is forward-only and tested on a DB created by `001`+`002` with data.
- Contract fixtures include a tracker tombstone in a request and a response; Go contract tests pass.
- Tests: table-driven for tombstone merge (newer/older/equal timestamps, resurrect attempt), cascade
  to events, views exclusion, cleanup boundary (29/30/31 days with an injected clock), config validation.

## Verify
```sh
cd server && go vet ./... && go test -race ./... \
  && go run honnef.co/go/tools/cmd/staticcheck@latest ./... \
  && go run golang.org/x/vuln/cmd/govulncheck@latest ./...
cd .. && ./scripts/test-all.sh --smoke
```

## Depends on
002, 004
