---
id: TASK-014
title: 014 dev-scripts
status: Done
assignee: []
created_date: '2026-12-20T13:54:56Z'
updated_date: '2026-12-20T13:58:04Z'
field_updated_at:
  labels: '2026-12-20T13:58:04.298Z'
  content: '2026-12-20T13:58:04.516Z'
labels:
  - deploy
  - docs
  - scripts
dependencies:
  - TASK-003
  - TASK-012
references:
  - docs/tasks/014-dev-scripts.md
ordinal: 80000
workflow_history:
  - at: '2026-12-20T13:54:56Z'
    status: Done
  - at: '2026-12-20T13:58:04Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
One command to install the latest app on the phone, and one to update the Pi's stack; fix
`caddy-init` so the stack also starts on an existing Caddy volume.

### Bug (found on the Pi)
`docker compose up` on an existing install: `caddy-init` fails with
`chown: /data/caddy/pki: Permission denied` and Caddy never starts. `chown -R` runs as root with only
`CHOWN`; Caddy's own dirs are 0700 uid 10001, and root without `DAC_READ_SEARCH` cannot traverse them.

### Scope
- In: `deploy/docker-compose.yml` (caddy-init only), `deploy/scripts/update.sh` (new),
  `scripts/phone.sh`, `scripts/pi.sh` (new), `scripts/local.conf.example` (new), `.gitignore`
  (add `scripts/local.conf`), `scripts/smoke.sh` and script tests under `scripts/`, `docs/pi-setup.md`
  (Updating section), `scripts/test-all.sh` (only to run the new script tests).
- Out: `android/` sources and Gradle files, `server/`, Caddyfile. Never read or create `deploy/.env`
  or `deploy/.env.example`.

### Verify
```sh
shellcheck scripts/*.sh deploy/scripts/*.sh
./scripts/test-phone.sh && ./scripts/test-pi.sh      # or the names you choose; listed in test-all.sh
./scripts/smoke.sh
```
(Do not run the Android Gradle suite: another agent is using it at the same time.)
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 caddy-init chowns only the volume root (non-recursive), still with only `CHOWN`. The smoke test starts the stack twice on the same volumes (second `up` must succeed and Caddy must serve) — this check fails before the fix.
- [x] #2 `scripts/phone.sh` — `connect`: if no adb server answers, start one with `adb nodaemon server` in the background (WSL mirrored networking makes `adb start-server` hang), with timeouts on every adb call; if no device is connected, find `_adb-tls-connect._tcp` via `adb mdns services` and `adb connect` it; clear error if the phone is not found (tell the user to turn on Wireless debugging).
- [x] #3 `scripts/phone.sh` — `install` (default): connect, `./gradlew installDebug`, launch `se.trackky`. `--release` is rejected with a message until a signing setup exists.
- [x] #4 `scripts/phone.sh` — `logs`: `adb logcat` filtered to the app's pid.
- [x] #5 `scripts/phone.sh` — `set -euo pipefail`, `--help`, exit codes, no secrets.
- [x] #6 `deploy/scripts/update.sh` (runs on the Pi, from the repo): refuses with a clear message on a dirty tree; `git pull --ff-only`; `docker compose up -d --build --remove-orphans`; waits (bounded) for `trackky-server` healthy and Caddy serving `/api/health` locally; prints `docker compose ps` and the health JSON; on failure prints the last 50 log lines of failing services and exits non-zero. Passes `VERSION`/`COMMIT` from git to the build. Never prints `.env` contents.
- [x] #7 `scripts/pi.sh` (runs on the PC): reads `PI_SSH` and `PI_REPO` from git-ignored `scripts/local.conf` (example file committed, with `PI_SSH=user@192.168.1.250`, `PI_REPO=~/git/trackky`). Commands: `update` (refuses if local `master` is ahead of `origin/master`: "push first"; then runs `update.sh` over ssh with `-o BatchMode=yes`), `status`, `logs [service]`. Never pushes.
- [x] #8 All scripts pass `shellcheck`. Tests use fake `adb`, `ssh`, `docker`, `git` on `PATH` and cover: adb server start path, mdns reconnect, phone not found, gradle failure propagated; update.sh dirty tree, pull failure, unhealthy service → logs + exit 1, success; pi.sh unpushed refusal, missing local.conf.
- [x] #9 `docs/pi-setup.md` Updating section uses `update.sh` / `pi.sh update`.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 54645b7
<!-- SECTION:FINAL_SUMMARY:END -->
