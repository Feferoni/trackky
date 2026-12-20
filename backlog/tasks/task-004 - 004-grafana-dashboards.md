---
id: TASK-004
title: 004 grafana-dashboards
status: Done
assignee: []
created_date: '2026-12-20T13:54:55Z'
updated_date: '2026-12-20T13:58:00Z'
field_updated_at:
  labels: '2026-12-20T13:58:00.098Z'
  content: '2026-12-20T13:58:00.313Z'
labels:
  - server
  - grafana
  - deploy
dependencies:
  - TASK-003
references:
  - docs/tasks/004-grafana-dashboards.md
ordinal: 81000
workflow_history:
  - at: '2026-12-20T13:54:55Z'
    status: Done
  - at: '2026-12-20T13:58:00Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Grafana starts with the SQLite datasource and a ready-made "trackky" dashboard that shows the
tracking data in several ways; every panel query is tested.

### Scope
- In: `deploy/grafana/provisioning/**`, `deploy/grafana/dashboards/trackky.json`,
  `deploy/docker-compose.yml` (Grafana service settings only), `server/internal/dashboardtest/**`,
  `server/cmd/seed/**` (sample data generator).
- Out: server API behavior (002), Caddy and the other compose services (003).

### Verify
```
cd server && go test -race ./internal/dashboardtest/...
python3 -m json.tool ../deploy/grafana/dashboards/trackky.json >/dev/null
./scripts/smoke.sh   # also checks Grafana API lists the datasource and dashboard
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 Datasource `frser-sqlite-datasource` (plugin version pinned) provisioned against the read-only DB mount; Grafana env: anonymous access off, sign-up off, admin password from `.env`, analytics/reporting off, plugin installed at build or start without internet at runtime if possible (document the choice).
- [x] #2 Dashboard variables: tracker (multi-select), time range. Panels — Today's count per tracker (stat)
- [x] #3 Dashboard variables: tracker (multi-select), time range. Panels — Per day (bar chart)
- [x] #4 Dashboard variables: tracker (multi-select), time range. Panels — By hour of day (bar chart)
- [x] #5 Dashboard variables: tracker (multi-select), time range. Panels — Weekday x hour heatmap
- [x] #6 Dashboard variables: tracker (multi-select), time range. Panels — Last event per day (time-of-day series plus a table)
- [x] #7 Dashboard variables: tracker (multi-select), time range. Panels — Time between events (histogram)
- [x] #8 Dashboard variables: tracker (multi-select), time range. Panels — 7-day rolling average (time series)
- [x] #9 Dashboard variables: tracker (multi-select), time range. Panels — Sync health: last sync per device, failures in the range (from `sync_log`)
- [x] #10 Queries use the views from 002, not raw tables, wherever possible.
- [x] #11 `server/cmd/seed` fills a DB with about 90 days of realistic events for two trackers (deterministic with `-seed`).
- [x] #12 A Go test parses `trackky.json`, pulls out every panel's SQL, substitutes the Grafana macros/variables used, runs each query against a seeded temp DB, and fails on any error or empty result where data is expected.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit b6856a6
<!-- SECTION:FINAL_SUMMARY:END -->
