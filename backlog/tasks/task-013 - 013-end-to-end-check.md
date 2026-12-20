---
id: TASK-013
title: 013 end-to-end-check
status: To Do
assignee: []
created_date: '2026-12-20T13:54:56Z'
updated_date: '2026-12-20T14:57:33Z'
field_updated_at:
  labels: '2026-12-20T13:58:04.084Z'
  content: '2026-12-20T14:57:33.045Z'
labels:
  - docs
dependencies:
  - TASK-004
  - TASK-010
  - TASK-011
  - TASK-012
references:
  - docs/tasks/013-end-to-end-check.md
ordinal: 13000
workflow_history:
  - at: '2026-12-20T13:54:56Z'
    status: To Do
  - at: '2026-12-20T14:57:30Z'
    checked: {ac: [4]}
  - at: '2026-12-20T14:57:33Z'
    unchecked: {ac: [4]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Prove the whole system works together on the real phone and Pi, including the failure,
tracing and security paths.

### Scope
- In: `docs/e2e-checklist.md` (manual steps with expected results), fixes for any defects
  found (each with a regression test in the owning component).
- Out: new features.

### Verify
```
./scripts/test-all.sh --smoke
# then walk docs/e2e-checklist.md and record results in it
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [ ] #1 Happy path: a tap on the app, widget and tile each shows in Grafana within a minute, with the correct local day and hour.
- [ ] #2 Offline: taps while away from home sync after returning; no duplicates.
- [ ] #3 Tracing: break a sync on purpose (wrong token); the same request id appears in the app's Diagnostics, `docker compose logs trackky-server` and the `sync_log` Grafana panel.
- [ ] #4 Security: wrong token rejected; `http://` refused unless opted in; replacing Caddy's cert makes the app refuse until re-pinned; ports other than 443/80 are closed from the LAN (`nmap`); the token is absent from shared logs.
- [ ] #5 Backup restore performed once on the Pi.
- [ ] #6 `./scripts/test-all.sh --smoke` passes on a machine with all tools.
<!-- AC:END -->
