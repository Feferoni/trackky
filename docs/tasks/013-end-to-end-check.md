# 013 end-to-end-check

## Goal
Prove the whole system works together on the real phone and Pi, including the failure,
tracing and security paths.

## Scope
- In: `docs/e2e-checklist.md` (manual steps with expected results), fixes for any defects
  found (each with a regression test in the owning component).
- Out: new features.

## Acceptance criteria
- Happy path: a tap on the app, widget and tile each shows in Grafana within a minute, with
  the correct local day and hour.
- Offline: taps while away from home sync after returning; no duplicates.
- Tracing: break a sync on purpose (wrong token); the same request id appears in the app's
  Diagnostics, `docker compose logs trackky-server` and the `sync_log` Grafana panel.
- Security: wrong token rejected; `http://` refused unless opted in; replacing Caddy's cert
  makes the app refuse until re-pinned; ports other than 443/80 are closed from the LAN
  (`nmap`); the token is absent from shared logs.
- Backup restore performed once on the Pi.
- `./scripts/test-all.sh --smoke` passes on a machine with all tools.

## Verify
```
./scripts/test-all.sh --smoke
# then walk docs/e2e-checklist.md and record results in it
```

## Depends on
004, 010, 011, 012
