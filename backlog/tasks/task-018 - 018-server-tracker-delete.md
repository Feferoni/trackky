---
id: TASK-018
title: 018 server-tracker-delete
status: Done
assignee: []
created_date: '2026-12-20T13:54:57Z'
updated_date: '2026-12-20T13:58:06Z'
field_updated_at:
  labels: '2026-12-20T13:58:06.120Z'
  content: '2026-12-20T13:58:06.350Z'
labels:
  - server
  - grafana
  - docs
dependencies:
  - TASK-002
  - TASK-004
references:
  - docs/tasks/018-server-tracker-delete.md
ordinal: 18000
workflow_history:
  - at: '2026-12-20T13:54:57Z'
    status: Done
  - at: '2026-12-20T13:58:06Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Let a tracker be deleted for good: the sync API carries a tracker tombstone, the server hides the
tracker and all its events from Grafana immediately, and a nightly cleanup removes tombstoned rows
(trackers and events) after a retention period, so nothing of a deleted tracker remains.

### Scope
- In: `server/**` (new migration `003_*.sql`, store, api, model, tests), `docs/api.md`, `contract/*.json`
  (new or updated fixtures), `deploy/grafana/dashboards/trackky.json` only if a query reads `trackers`
  without the new filter.
- Out: `android/` (the app side is task 020), Caddy, compose services. If the API change needs
  something else out of scope, stop and report.

### Verify
```sh
cd server && go vet ./... && go test -race ./... \
  && go run honnef.co/go/tools/cmd/staticcheck@latest ./... \
  && go run golang.org/x/vuln/cmd/govulncheck@latest ./...
cd .. && ./scripts/test-all.sh --smoke
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 Trackers get `deleted` (boolean, omitted = false), with the same tombstone semantics as events: deleting is an update with `deleted: true` and a newer `updated_at`, merged last-write-wins; a tombstone is final (a later non-deleted write for the same id is rejected or ignored, documented and tested; pick one and document it in `docs/api.md`).
- [x] #2 Receiving a tracker tombstone also tombstones all of that tracker's events in the same transaction (with new `server_seq`), so other devices learn about them through normal pull.
- [x] #3 Pull returns tracker tombstones with `deleted: true`. `/api/health` counts exclude deleted trackers.
- [x] #4 Views (`events_local`, `daily_counts`, `last_event_per_day`) and any Grafana query exclude deleted trackers and their events.
- [x] #5 Cleanup: rows tombstoned longer than `TOMBSTONE_RETENTION_DAYS` (default 30, validated, masked config output unchanged otherwise) are deleted. Runs once at startup and every 24 h on an injected clock/ticker, logs how many rows it removed, never blocks sync. Documented in `docs/api.md` (a device offline longer than the retention may resurrect nothing: its pushes for a purged id are treated as new rows; document this).
- [x] #6 Migration `003` is forward-only and tested on a DB created by `001`+`002` with data.
- [x] #7 Contract fixtures include a tracker tombstone in a request and a response; Go contract tests pass.
- [x] #8 Tests: table-driven for tombstone merge (newer/older/equal timestamps, resurrect attempt), cascade to events, views exclusion, cleanup boundary (29/30/31 days with an injected clock), config validation.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit d5befb9
<!-- SECTION:FINAL_SUMMARY:END -->
