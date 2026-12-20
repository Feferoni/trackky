---
id: TASK-031
title: 030 deploy-health-host
status: Done
assignee: []
created_date: '2026-12-20T13:54:59Z'
updated_date: '2026-12-20T13:58:36Z'
field_updated_at:
  labels: '2026-12-20T13:58:12.131Z'
  content: '2026-12-20T13:58:36.348Z'
labels:
  - tools
dependencies:
  - TASK-027
references:
  - docs/tasks/030-deploy-health-host.md
ordinal: 31000
workflow_history:
  - at: '2026-12-20T13:54:59Z'
    status: Done
  - at: '2026-12-20T13:58:36Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10], dod: [1, 2]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
`trk pi deploy` must report a healthy release as healthy. Today its Caddy check curls
`https://127.0.0.1:<port>/api/health`. Caddy only has a site for `TRACKKY_HOST` (e.g. `192.168.1.250`), so a request for
host `127.0.0.1` gets an empty 200. `curl -f` exits 0 with no body, and the check fails after 30 s with
"caddy is not serving /api/health on the Pi", even though the stack is fine. This was seen on the first real deploy of
91a2f9c on 2026-12-20.

### Scope
- In: `tools/trk/internal/pi/pi.go` (`waitHealthy`) and `tools/trk/internal/pi/pi_test.go` (or a new
  `health_test.go` in the same package).
- Out: everything else. Task 015 is editing other parts of `tools/trk` at the same time: do not touch `internal/cli`,
  `internal/android`, `internal/runner` or `mise.toml`.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 The Caddy check sends the request with the real site host and still connects to loopback on the Pi. Use `curl --resolve "$host:$port:127.0.0.1" "https://$host:$port/api/health"`. Get the host on the Pi from `TRACKKY_HOST` in `$PI_DIR/.env` (read it with grep/sed in the remote script, or source nothing). `trk` must not read the PC's `.env` for this and must not print any other `.env` value.
- [x] #2 The check is successful only if the body is the health JSON with `"status":"ok"`. An empty body or a 200 without that string is a failure.
- [x] #3 The Caddy wait uses whatever is left of the overall `c.wait()` budget, at least 30 s, not a fixed 30 s.
- [x] #4 On failure the error says what the last attempt saw: the HTTP code and the first ~200 bytes of the body or the curl error, e.g. `caddy is not serving /api/health on the Pi (last: HTTP 200, empty body)`.
- [x] #5 Table-driven tests with the fake runner — success;
- [x] #6 Table-driven tests with the fake runner — an empty-body 200 keeps polling, then fails with that message;
- [x] #7 Table-driven tests with the fake runner — a curl error;
- [x] #8 Table-driven tests with the fake runner — a missing `TRACKKY_HOST` gives a clear error;
- [x] #9 Table-driven tests with the fake runner — the remote script contains `--resolve` and the host.
- [x] #10 The polls stay bounded with a fake clock that does not move (see `poll`'s `maxTries`).
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=6G ~/.local/bin/capped ~/.local/bin/mise run tools:test`
- [x] #2 `~/.local/bin/mise run tools:lint`
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit ef175f4
<!-- SECTION:FINAL_SUMMARY:END -->
