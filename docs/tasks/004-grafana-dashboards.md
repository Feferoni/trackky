# 004 grafana-dashboards

## Goal
Grafana starts with the SQLite datasource and a ready-made "trackky" dashboard that shows the
tracking data in several ways; every panel query is tested.

## Scope
- In: `deploy/grafana/provisioning/**`, `deploy/grafana/dashboards/trackky.json`,
  `deploy/docker-compose.yml` (Grafana service settings only), `server/internal/dashboardtest/**`,
  `server/cmd/seed/**` (sample data generator).
- Out: server API behavior (002), Caddy and the other compose services (003).

## Acceptance criteria
- Datasource `frser-sqlite-datasource` (plugin version pinned) provisioned against the
  read-only DB mount; Grafana env: anonymous access off, sign-up off, admin password from
  `.env`, analytics/reporting off, plugin installed at build or start without internet at
  runtime if possible (document the choice).
- Dashboard variables: tracker (multi-select), time range. Panels:
  - Today's count per tracker (stat)
  - Per day (bar chart)
  - By hour of day (bar chart)
  - Weekday x hour heatmap
  - Last event per day (time-of-day series plus a table)
  - Time between events (histogram)
  - 7-day rolling average (time series)
  - Sync health: last sync per device, failures in the range (from `sync_log`)
- Queries use the views from 002, not raw tables, wherever possible.
- `server/cmd/seed` fills a DB with about 90 days of realistic events for two trackers
  (deterministic with `-seed`).
- A Go test parses `trackky.json`, pulls out every panel's SQL, substitutes the Grafana
  macros/variables used, runs each query against a seeded temp DB, and fails on any error or
  empty result where data is expected.

## Verify
```
cd server && go test -race ./internal/dashboardtest/...
python3 -m json.tool ../deploy/grafana/dashboards/trackky.json >/dev/null
./scripts/smoke.sh   # also checks Grafana API lists the datasource and dashboard
```

## Depends on
003
