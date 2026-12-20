---
id: TASK-029
title: 028 icon-sync
status: Done
assignee: []
created_date: '2026-12-20T13:54:59Z'
updated_date: '2026-12-20T13:58:11Z'
field_updated_at:
  labels: '2026-12-20T13:58:11.140Z'
  content: '2026-12-20T13:58:11.385Z'
labels:
  - android
  - server
  - docs
dependencies:
  - TASK-024
  - TASK-028
references:
  - docs/tasks/028-icon-sync.md
ordinal: 29000
workflow_history:
  - at: '2026-12-20T13:54:59Z'
    status: Done
  - at: '2026-12-20T13:58:11Z'
    checked: {ac: [1, 2, 3, 4, 5]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Sync uploaded tracker icons (task 024) through the server, so every device and Grafana-adjacent
tooling has the same images.

### Scope
- In: `server/**` (icon blob storage + endpoints), `docs/api.md`, `contract/**`, `android/**/sync/**`,
  `android/**/icons/**`, tests on both sides.
- Out: Caddy routes beyond adding the new path, Grafana.

### Verify
```sh
mise run server:test && mise run server:lint && mise run android:test && mise run android:lint
mise run docker:test
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 API: `PUT /api/icons/{key}` (PNG, ≤ 64 KB, 192×192, key `custom_<32 hex>`, bearer token) and `GET /api/icons/{key}`; content-addressed (key = hash of the bytes) so uploads are idempotent; PNG is decoded and re-encoded server-side (no ancillary chunks); stored in SQLite; documented in `docs/api.md` with contract fixtures; request ID / logging rules as for sync.
- [x] #2 Caddyfile routes `/api/icons/*` to the server.
- [x] #3 App: after a sync, upload local custom icons the server lacks, download icons referenced by trackers that are missing locally; failures are retried on the next sync and logged; the fallback icon shows until the file arrives.
- [x] #4 Icons of deleted trackers are removed by the server cleanup once no tracker references them.
- [x] #5 Tests: size / format / key validation, idempotent upload, auth, missing icon 404, app upload and download paths with MockWebServer, cleanup.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 02dd182
<!-- SECTION:FINAL_SUMMARY:END -->
