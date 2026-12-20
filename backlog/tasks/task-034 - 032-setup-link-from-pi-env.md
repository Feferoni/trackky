---
id: TASK-034
title: 032 setup-link-from-pi-env
status: Done
assignee: []
created_date: '2026-12-20T13:55:00Z'
updated_date: '2026-12-20T13:58:13Z'
field_updated_at:
  labels: '2026-12-20T13:58:13.418Z'
  content: '2026-12-20T13:58:13.665Z'
labels:
  - tools
  - docs
dependencies:
  - TASK-030
  - TASK-031
  - TASK-015
references:
  - docs/tasks/032-setup-link-from-pi-env.md
ordinal: 34000
workflow_history:
  - at: '2026-12-20T13:55:00Z'
    status: Done
  - at: '2026-12-20T13:58:13Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13], dod: [1]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
`trk pi qr` and `trk android setup` build the setup link from the **Pi's** `$PI_DIR/.env`, read over ssh, not the PC's
root `.env`. The Pi is the source of truth for `TRACKKY_HOST`, `API_TOKEN` and `HTTPS_PORT`. Today a PC with no or an
old `.env` fails with "has no [TRACKKY_HOST API_TOKEN]". Worse, the error tells the user to run `env:gen`, which would
make a token that doesn't match the Pi's.

### Scope
- In: `tools/trk/internal/pi/qr.go` and its tests, the part of `tools/trk/internal/cli` that wires `pi qr` and `android setup`
  (only the env-source flags and messages), and `docs/pi-setup.md` section 6.
- Out: everything else, including `env gen`'s behaviour.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 By default the values come from the Pi. One ssh command prints only those three keys: `grep -E '^(TRACKKY_HOST|API_TOKEN|HTTPS_PORT)=' "$PI_DIR/.env"`.
- [x] #2 By default the values come from the Pi. One ssh command... — Parsing follows the same quoting rules as `internal/envfile`.
- [x] #3 By default the values come from the Pi. One ssh command... — The token is registered as a runner `Secret`, so it never appears in verbose output, errors or logs.
- [x] #4 By default the values come from the Pi. One ssh command... — Nothing is written to disk.
- [x] #5 `--env-file <path>` still reads a local file instead (used by tests and offline use).
- [x] #6 Missing keys on the Pi give a clear error naming the Pi path and the missing keys, and pointing to `mise run pi:setup`. An error must never suggest `env:gen` when the source is the Pi.
- [x] #7 If the PC's `.env` is used (`--env-file`) and its token differs from the Pi's, nothing checks it (no extra ssh call); that's documented.
- [x] #8 Fake-runner tests — values from the Pi;
- [x] #9 Fake-runner tests — a missing key;
- [x] #10 Fake-runner tests — an ssh failure;
- [x] #11 Fake-runner tests — the token is absent from stdout, stderr and verbose output;
- [x] #12 Fake-runner tests — `--env-file` overrides the Pi;
- [x] #13 Fake-runner tests — `android setup` still checks the phone before contacting the Pi.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=6G ~/.local/bin/capped ~/.local/bin/mise run tools:test && ~/.local/bin/mise run tools:lint`
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 328ab78
<!-- SECTION:FINAL_SUMMARY:END -->
