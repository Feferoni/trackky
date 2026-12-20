# 028 icon-sync

## Goal
Sync uploaded tracker icons (task 024) through the server, so every device and Grafana-adjacent
tooling has the same images.

## Scope
- In: `server/**` (icon blob storage + endpoints), `docs/api.md`, `contract/**`, `android/**/sync/**`,
  `android/**/icons/**`, tests on both sides.
- Out: Caddy routes beyond adding the new path, Grafana.

## Acceptance criteria
- API: `PUT /api/icons/{key}` (PNG, ≤ 64 KB, 192×192, key `custom_<32 hex>`, bearer token) and
  `GET /api/icons/{key}`; content-addressed (key = hash of the bytes) so uploads are idempotent; PNG is
  decoded and re-encoded server-side (no ancillary chunks); stored in SQLite; documented in `docs/api.md`
  with contract fixtures; request ID / logging rules as for sync.
- Caddyfile routes `/api/icons/*` to the server.
- App: after a sync, upload local custom icons the server lacks, download icons referenced by trackers
  that are missing locally; failures are retried on the next sync and logged; the fallback icon shows
  until the file arrives.
- Icons of deleted trackers are removed by the server cleanup once no tracker references them.
- Tests: size / format / key validation, idempotent upload, auth, missing icon 404, app upload and
  download paths with MockWebServer, cleanup.

## Verify
```sh
mise run server:test && mise run server:lint && mise run android:test && mise run android:lint
mise run docker:test
```

## Depends on
024, 027b
